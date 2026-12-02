package com.spywell.photohider

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Bg = Color(0xFF0E1621)
private val Card = Color(0xFF16222F)
private val Muted = Color(0xFF9FB0C3)
private val Accent = Color(0xFF4FA3FF)
private val Danger = Color(0xFFFF6B6B)
private val Scheme = darkColorScheme(
    primary = Accent,
    background = Bg,
    surface = Card,
    onSurface = Color.White,
    onBackground = Color.White,
)

/** Same picker as OpenMultipleDocuments, but asks for write access so the original can be removed. */
private class PickPhotos : ActivityResultContracts.OpenMultipleDocuments() {
    override fun createIntent(context: android.content.Context, input: Array<String>): Intent =
        super.createIntent(context, input).addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
}

@Composable
fun PhotoHiderApp() {
    val ctx = LocalContext.current
    var hasPin by remember { mutableStateOf(Vault.hasPin(ctx)) }
    // Vault.unlocked is Compose state, so the screen locks the moment the app is minimised.
    val unlocked = Vault.unlocked

    MaterialTheme(colorScheme = Scheme) {
        Surface(modifier = Modifier.fillMaxSize(), color = Bg) {
            Box(Modifier.systemBarsPadding()) {
                when {
                    !hasPin -> SetPinScreen {
                        Vault.setPin(ctx, it)
                        hasPin = true
                        Vault.unlocked = true
                    }
                    !unlocked -> LockScreen { Vault.unlocked = true }
                    else -> GalleryScreen(onLock = { Vault.unlocked = false })
                }
            }
        }
    }
}

@Composable
private fun Header(title: String, sub: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        Text("🔒", fontSize = 48.sp)
        Spacer(Modifier.height(8.dp))
        Text(title, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(sub, color = Muted, fontSize = 14.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun PinField(value: String, label: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { v -> onChange(v.filter { it.isDigit() }.take(8)) },
        label = { Text(label) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun SetPinScreen(onDone: (String) -> Unit) {
    var pin by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var err by remember { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Header("PIN बनाओ", "छुपी हुई फोटो खोलने के लिए यही PIN लगेगा।\nPIN भूल गए तो फोटो वापस नहीं मिलेंगी।")
        Spacer(Modifier.height(24.dp))
        PinField(pin, "नया PIN (4 से 8 अंक)") { pin = it; err = "" }
        Spacer(Modifier.height(12.dp))
        PinField(again, "PIN दोबारा डालो") { again = it; err = "" }
        if (err.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(err, color = Danger, fontSize = 13.sp)
        }
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = {
                when {
                    pin.length < 4 -> err = "PIN कम से कम 4 अंक का रखो"
                    pin != again -> err = "दोनों PIN एक जैसे नहीं हैं"
                    else -> onDone(pin)
                }
            },
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) { Text("PIN सेव करो") }
        Spacer(Modifier.height(16.dp))
        Text("v${BuildConfig.VERSION_NAME}", color = Muted, fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
    }
}

@Composable
private fun LockScreen(onOpen: () -> Unit) {
    val ctx = LocalContext.current
    var pin by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Header("5G", "अपना PIN डालो")
        Spacer(Modifier.height(24.dp))
        PinField(pin, "PIN") { pin = it; wrong = false }
        if (wrong) {
            Spacer(Modifier.height(8.dp))
            Text("PIN गलत है", color = Danger, fontSize = 13.sp)
        }
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = {
                if (Vault.checkPin(ctx, pin)) onOpen() else { wrong = true; pin = "" }
            },
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) { Text("खोलो") }
        Spacer(Modifier.height(16.dp))
        Text("v${BuildConfig.VERSION_NAME}", color = Muted, fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GalleryScreen(onLock: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val photos = remember { mutableStateListOf<Hidden>().apply { addAll(Vault.list(ctx)) } }
    val selected = remember { mutableStateListOf<String>() }
    var viewing by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var changePin by remember { mutableStateOf(false) }

    fun refresh() {
        photos.clear(); photos.addAll(Vault.list(ctx)); selected.clear()
    }

    val picker = rememberLauncherForActivityResult(PickPhotos()) { uris ->
        Vault.picking = false
        if (uris.isNotEmpty()) {
            busy = true
            scope.launch {
                val r = withContext(Dispatchers.IO) { Vault.hide(ctx, uris) }
                refresh()
                busy = false
                val msg = buildString {
                    append("${r.hidden} फाइल छुपा दीं")
                    if (r.notRemoved > 0) append("\n${r.notRemoved} फाइल की असली कॉपी गैलरी में रह गई — उसे हाथ से डिलीट कर दो")
                    if (r.failed > 0) append("\n${r.failed} फाइल नहीं छुप पाईं")
                }
                Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    BackHandler(enabled = viewing != null) { viewing = null }
    BackHandler(enabled = viewing == null && selected.isNotEmpty()) { selected.clear() }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            // top bar
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (selected.isEmpty()) "छुपी हुई फोटो / वीडियो" else "${selected.size} चुनी",
                        fontSize = 20.sp, fontWeight = FontWeight.Bold,
                    )
                    Text("${photos.size} फाइल  •  v${BuildConfig.VERSION_NAME}", color = Muted, fontSize = 12.sp)
                }
                TextButton(onClick = { changePin = true }) { Text("PIN बदलो") }
                TextButton(onClick = onLock) { Text("लॉक") }
            }

            if (photos.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(
                        "अभी कुछ भी छुपा नहीं है।\nनीचे \"फोटो / वीडियो छुपाओ\" दबाओ।",
                        color = Muted, textAlign = TextAlign.Center,
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(photos, key = { it.id }) { h ->
                        val isSel = h.id in selected
                        val bmp by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, h.id) {
                            value = withContext(Dispatchers.IO) { Vault.thumb(ctx, h.id)?.asImageBitmap() }
                        }
                        Box(
                            Modifier
                                .aspectRatio(1f)
                                .clip(MaterialTheme.shapes.small)
                                .background(Card)
                                .then(if (isSel) Modifier.border(3.dp, Accent, MaterialTheme.shapes.small) else Modifier)
                                .combinedClickable(
                                    onClick = {
                                        if (selected.isNotEmpty()) {
                                            if (isSel) selected.remove(h.id) else selected.add(h.id)
                                        } else viewing = photos.indexOf(h)
                                    },
                                    onLongClick = { if (!isSel) selected.add(h.id) },
                                ),
                        ) {
                            bmp?.let {
                                Image(
                                    it, null, Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop,
                                )
                            }
                            if (h.isVideo) {
                                Text("▶", fontSize = 22.sp, color = Color.White, modifier = Modifier.align(Alignment.Center))
                            }
                            if (isSel) {
                                Box(
                                    Modifier.align(Alignment.TopEnd).padding(6.dp)
                                        .clip(MaterialTheme.shapes.extraLarge).background(Accent)
                                        .padding(horizontal = 6.dp),
                                ) { Text("✓", fontSize = 14.sp, color = Color.White) }
                            }
                        }
                    }
                }
            }

            // bottom bar
            Row(
                Modifier.fillMaxWidth().padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (selected.isEmpty()) {
                    Button(
                        onClick = { Vault.picking = true; picker.launch(arrayOf("image/*", "video/*")) },
                        modifier = Modifier.weight(1f).height(52.dp),
                    ) { Text("+ फोटो / वीडियो छुपाओ") }
                } else {
                    Button(
                        onClick = {
                            val ids = selected.toList()
                            busy = true
                            scope.launch {
                                val ok = withContext(Dispatchers.IO) { ids.count { Vault.restore(ctx, it) } }
                                refresh(); busy = false
                                Toast.makeText(ctx, "$ok फाइल गैलरी में वापस आ गईं (PhotoHider फोल्डर)", Toast.LENGTH_LONG).show()
                            }
                        },
                        modifier = Modifier.weight(1f).height(52.dp),
                    ) { Text("वापस गैलरी में") }
                    OutlinedButton(
                        onClick = { confirmDelete = true },
                        modifier = Modifier.weight(1f).height(52.dp),
                    ) { Text("डिलीट", color = Danger) }
                }
            }
        }

        if (busy) {
            Box(
                Modifier.fillMaxSize().background(Color(0xAA000000)),
                contentAlignment = Alignment.Center,
            ) { CircularProgressIndicator() }
        }

        viewing?.let { start ->
            Viewer(photos.toList(), start) { viewing = null }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("पक्का डिलीट करें?") },
            text = { Text("${selected.size} फाइल हमेशा के लिए हट जाएँगी, वापस नहीं आएँगी।") },
            confirmButton = {
                TextButton(onClick = {
                    selected.toList().forEach { Vault.delete(ctx, it) }
                    refresh(); confirmDelete = false
                }) { Text("डिलीट", color = Danger) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("रहने दो") } },
        )
    }

    if (changePin) ChangePinDialog { changePin = false }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Viewer(list: List<Hidden>, start: Int, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val pager = rememberPagerState(initialPage = start.coerceIn(0, (list.size - 1).coerceAtLeast(0))) { list.size }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
            val item = list[page]
            if (item.isVideo) {
                val file by produceState<java.io.File?>(null, item.id) {
                    value = withContext(Dispatchers.IO) { Vault.prepareVideo(ctx, item.id) }
                }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    val f = file
                    if (f == null) CircularProgressIndicator()
                    else androidx.compose.ui.viewinterop.AndroidView(
                        factory = { c ->
                            android.widget.VideoView(c).apply {
                                val mc = android.widget.MediaController(c)
                                mc.setAnchorView(this)
                                setMediaController(mc)
                                setVideoPath(f.absolutePath)
                                setOnPreparedListener { start() }
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            } else {
                val bmp by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, item.id) {
                    value = withContext(Dispatchers.IO) { Vault.full(ctx, item.id)?.asImageBitmap() }
                }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    bmp?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                        ?: CircularProgressIndicator()
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onClose) { Text("← वापस") }
            Spacer(Modifier.weight(1f))
            Text("${pager.currentPage + 1} / ${list.size}", color = Muted, fontSize = 13.sp)
            Spacer(Modifier.height(0.dp))
        }
    }
}

@Composable
private fun ChangePinDialog(onClose: () -> Unit) {
    val ctx = LocalContext.current
    var old by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var err by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("PIN बदलो") },
        text = {
            Column {
                PinField(old, "पुराना PIN") { old = it; err = "" }
                Spacer(Modifier.height(8.dp))
                PinField(new, "नया PIN (4 से 8 अंक)") { new = it; err = "" }
                if (err.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(err, color = Danger, fontSize = 13.sp)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                when {
                    !Vault.checkPin(ctx, old) -> err = "पुराना PIN गलत है"
                    new.length < 4 -> err = "नया PIN कम से कम 4 अंक का रखो"
                    else -> {
                        Vault.setPin(ctx, new)
                        Toast.makeText(ctx, "PIN बदल गया", Toast.LENGTH_SHORT).show()
                        onClose()
                    }
                }
            }) { Text("सेव") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("रहने दो") } },
    )
}
