package com.spywell.photohider

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec

/** One hidden photo: id is the file stem inside the private vault folder. */
data class Hidden(val id: String, val addedAt: Long, val isVideo: Boolean = false)

class HideResult(val hidden: Int, val failed: Int, val notRemoved: Int)

/**
 * Hidden photos live only in the app's private storage, encrypted with an
 * AES-256-GCM key kept in the Android Keystore. The PIN is stored as a salted hash.
 */
object Vault {
    private const val ALIAS = "photohider_key"
    private const val PREFS = "photohider"

    /** True while the app is unlocked; reset when the app goes to background. */
    var unlocked by mutableStateOf(false)

    /** Set while the system picker is open so leaving the app does not lock it. */
    @Volatile var picking = false

    private val thumbs = object : LruCache<String, Bitmap>(60) {}

    // ---------- PIN ----------

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun hasPin(ctx: Context) = prefs(ctx).contains("pin_hash")

    private fun hash(salt: String, pin: String): String =
        MessageDigest.getInstance("SHA-256").digest((salt + pin).toByteArray())
            .joinToString("") { "%02x".format(it) }

    fun setPin(ctx: Context, pin: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it) }
        prefs(ctx).edit().putString("pin_salt", salt).putString("pin_hash", hash(salt, pin)).apply()
    }

    fun checkPin(ctx: Context, pin: String): Boolean {
        val p = prefs(ctx)
        val salt = p.getString("pin_salt", null) ?: return false
        return hash(salt, pin) == p.getString("pin_hash", null)
    }

    // ---------- crypto ----------

    /** Photos use AES-GCM; videos use AES-CTR so they can be decrypted as a stream. */
    private fun key(ctr: Boolean): SecretKey {
        val alias = if (ctr) ALIAS + "_ctr" else ALIAS
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(if (ctr) KeyProperties.BLOCK_MODE_CTR else KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    private fun dir(ctx: Context) = File(ctx.filesDir, "vault").apply { mkdirs() }

    private fun cipherName(ctr: Boolean) = if (ctr) "AES/CTR/NoPadding" else "AES/GCM/NoPadding"

    /** Writes the IV first, then the encrypted stream. */
    private fun encryptTo(file: File, ctr: Boolean = false, block: (DataOutputStream) -> Unit) {
        val c = Cipher.getInstance(cipherName(ctr))
        c.init(Cipher.ENCRYPT_MODE, key(ctr))
        file.outputStream().use { raw ->
            raw.write(c.iv)
            DataOutputStream(CipherOutputStream(raw, c).buffered()).use(block)
        }
    }

    private fun <T> decryptFrom(file: File, ctr: Boolean = false, block: (DataInputStream) -> T): T {
        file.inputStream().use { raw ->
            val iv = ByteArray(if (ctr) 16 else 12)
            DataInputStream(raw).readFully(iv)
            val c = Cipher.getInstance(cipherName(ctr))
            if (ctr) c.init(Cipher.DECRYPT_MODE, key(true), IvParameterSpec(iv))
            else c.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, iv))
            return DataInputStream(CipherInputStream(raw, c).buffered()).use(block)
        }
    }

    private fun vfile(ctx: Context, id: String): File {
        val v = File(dir(ctx), "$id.pvc")
        return if (v.exists()) v else File(dir(ctx), "$id.pv")
    }

    // ---------- listing ----------

    fun list(ctx: Context): List<Hidden> =
        (dir(ctx).listFiles { f -> f.extension == "pv" || f.extension == "pvc" } ?: emptyArray())
            .map { Hidden(it.nameWithoutExtension, it.lastModified(), it.extension == "pvc") }
            .sortedByDescending { it.addedAt }

    // ---------- hide ----------

    private fun displayName(ctx: Context, uri: Uri): String {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) return it.getString(0) ?: "photo.jpg" }
        return "photo.jpg"
    }

    private fun makeThumb(ctx: Context, uri: Uri): ByteArray? {
        val cr = ctx.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        if (longest <= 0) return null
        var sample = 1
        while (longest / (sample * 2) >= 360) sample *= 2
        val bmp = cr.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 80, out)
        return out.toByteArray()
    }

    private fun makeVideoThumb(ctx: Context, uri: Uri): ByteArray? = try {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(ctx, uri)
            val frame = r.getFrameAtTime(0) ?: return null
            val longest = maxOf(frame.width, frame.height)
            val scale = if (longest > 360) 360f / longest else 1f
            val small = if (scale < 1f)
                Bitmap.createScaledBitmap(frame, (frame.width * scale).toInt().coerceAtLeast(1), (frame.height * scale).toInt().coerceAtLeast(1), true)
            else frame
            val out = ByteArrayOutputStream()
            small.compress(Bitmap.CompressFormat.JPEG, 80, out)
            out.toByteArray()
        } finally { r.release() }
    } catch (_: Exception) { null }

    private fun removeOriginal(ctx: Context, uri: Uri): Boolean {
        val cr = ctx.contentResolver
        try {
            if (DocumentsContract.isDocumentUri(ctx, uri) && DocumentsContract.deleteDocument(cr, uri)) return true
        } catch (_: Exception) {
        }
        return try { cr.delete(uri, null, null) > 0 } catch (_: Exception) { false }
    }

    fun hide(ctx: Context, uris: List<Uri>): HideResult {
        var ok = 0
        var failed = 0
        var kept = 0
        for (uri in uris) {
            try {
                val id = System.currentTimeMillis().toString() + "_" + (1000..9999).random()
                val name = displayName(ctx, uri)
                val mime = ctx.contentResolver.getType(uri) ?: "image/jpeg"
                val video = mime.startsWith("video/")
                val thumb = if (video) makeVideoThumb(ctx, uri) else makeThumb(ctx, uri)
                encryptTo(File(dir(ctx), if (video) "$id.pvc" else "$id.pv"), ctr = video) { out ->
                    out.writeUTF(name)
                    out.writeUTF(mime)
                    ctx.contentResolver.openInputStream(uri)!!.use { it.copyTo(out) }
                }
                if (thumb != null) {
                    encryptTo(File(dir(ctx), "$id.th")) { it.write(thumb) }
                }
                ok++
                if (!removeOriginal(ctx, uri)) kept++
            } catch (e: Exception) {
                failed++
            }
        }
        return HideResult(ok, failed, kept)
    }

    // ---------- view ----------

    fun thumb(ctx: Context, id: String): Bitmap? {
        thumbs.get(id)?.let { return it }
        val f = File(dir(ctx), "$id.th")
        val bmp = try {
            if (f.exists()) {
                val bytes = decryptFrom(f) { it.readBytes() }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } else null
        } catch (_: Exception) { null }
        if (bmp != null) thumbs.put(id, bmp)
        return bmp
    }

    /** Decodes the full photo, scaled so it never exceeds maxSide pixels. */
    fun full(ctx: Context, id: String, maxSide: Int = 2048): Bitmap? = try {
        val bytes = decryptFrom(vfile(ctx, id)) {
            it.readUTF(); it.readUTF(); it.readBytes()
        }
        val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, b)
        var sample = 1
        while (maxOf(b.outWidth, b.outHeight) / (sample * 2) >= maxSide) sample *= 2
        BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }
        )
    } catch (_: Exception) { null }

    // ---------- unhide / delete ----------

    /** Saves the original back to Pictures/PhotoHider or Movies/PhotoHider and removes it from the vault. */
    fun restore(ctx: Context, id: String): Boolean = try {
        val file = vfile(ctx, id)
        val video = file.extension == "pvc"
        val collection = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val values = ContentValues()
        decryptFrom(file, ctr = video) { input ->
            val name = input.readUTF()
            val mime = input.readUTF()
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            values.put(MediaStore.MediaColumns.MIME_TYPE, mime)
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, if (video) "Movies/PhotoHider" else "Pictures/PhotoHider")
            values.put(MediaStore.MediaColumns.IS_PENDING, 1)
            val target = ctx.contentResolver.insert(collection, values)
                ?: throw IllegalStateException("insert failed")
            ctx.contentResolver.openOutputStream(target)!!.use { input.copyTo(it) }
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            ctx.contentResolver.update(target, done, null, null)
        }
        delete(ctx, id)
        true
    } catch (_: Exception) { false }

    fun delete(ctx: Context, id: String) {
        File(dir(ctx), "$id.pv").delete()
        File(dir(ctx), "$id.pvc").delete()
        File(dir(ctx), "$id.th").delete()
        thumbs.remove(id)
    }

    // ---------- video playback ----------

    private fun playDir(ctx: Context) = File(ctx.cacheDir, "play").apply { mkdirs() }

    /** Decrypts a hidden video to a temporary file for playback. Call clearPlay when done. */
    fun prepareVideo(ctx: Context, id: String): File? = try {
        val out = File(playDir(ctx), "$id.mp4")
        if (!out.exists()) {
            decryptFrom(vfile(ctx, id), ctr = true) { input ->
                input.readUTF(); input.readUTF()
                out.outputStream().use { input.copyTo(it) }
            }
        }
        out
    } catch (_: Exception) { null }

    fun clearPlay(ctx: Context) {
        File(ctx.cacheDir, "play").listFiles()?.forEach { it.delete() }
    }
}
