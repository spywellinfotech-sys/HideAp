package com.spywell.photohider

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.LruCache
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

/** One hidden photo: id is the file stem inside the private vault folder. */
data class Hidden(val id: String, val addedAt: Long)

class HideResult(val hidden: Int, val failed: Int, val notRemoved: Int)

/**
 * Hidden photos live only in the app's private storage, encrypted with an
 * AES-256-GCM key kept in the Android Keystore. The PIN is stored as a salted hash.
 */
object Vault {
    private const val ALIAS = "photohider_key"
    private const val PREFS = "photohider"

    /** True while the app is unlocked; reset when the app goes to background. */
    @Volatile var unlocked = false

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

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    private fun dir(ctx: Context) = File(ctx.filesDir, "vault").apply { mkdirs() }

    /** Writes IV (12 bytes) then the encrypted stream. */
    private fun encryptTo(file: File, block: (DataOutputStream) -> Unit) {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        file.outputStream().use { raw ->
            raw.write(c.iv)
            DataOutputStream(CipherOutputStream(raw, c).buffered()).use(block)
        }
    }

    private fun <T> decryptFrom(file: File, block: (DataInputStream) -> T): T {
        file.inputStream().use { raw ->
            val iv = ByteArray(12)
            DataInputStream(raw).readFully(iv)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            return DataInputStream(CipherInputStream(raw, c).buffered()).use(block)
        }
    }

    // ---------- listing ----------

    fun list(ctx: Context): List<Hidden> =
        (dir(ctx).listFiles { f -> f.extension == "pv" } ?: emptyArray())
            .map { Hidden(it.nameWithoutExtension, it.lastModified()) }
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
                val thumb = makeThumb(ctx, uri)
                encryptTo(File(dir(ctx), "$id.pv")) { out ->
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
        val bytes = decryptFrom(File(dir(ctx), "$id.pv")) {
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

    /** Saves the original back to Pictures/PhotoHider and removes it from the vault. */
    fun restore(ctx: Context, id: String): Boolean = try {
        val file = File(dir(ctx), "$id.pv")
        val values = ContentValues()
        decryptFrom(file) { input ->
            val name = input.readUTF()
            val mime = input.readUTF()
            values.put(MediaStore.Images.Media.DISPLAY_NAME, name)
            values.put(MediaStore.Images.Media.MIME_TYPE, mime)
            values.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/PhotoHider")
            values.put(MediaStore.Images.Media.IS_PENDING, 1)
            val target = ctx.contentResolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
            ) ?: throw IllegalStateException("insert failed")
            ctx.contentResolver.openOutputStream(target)!!.use { input.copyTo(it) }
            val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            ctx.contentResolver.update(target, done, null, null)
        }
        delete(ctx, id)
        true
    } catch (_: Exception) { false }

    fun delete(ctx: Context, id: String) {
        File(dir(ctx), "$id.pv").delete()
        File(dir(ctx), "$id.th").delete()
        thumbs.remove(id)
    }
}
