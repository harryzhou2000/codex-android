package io.github.harryzhou2000.codex

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.net.Uri
import android.text.SpannableStringBuilder
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.URLSpan
import android.view.View
import android.webkit.*
import android.widget.TextView
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.text.HtmlCompat
import androidx.webkit.WebViewAssetLoader
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap

@Composable fun Rich(html: String, link: (String) -> Unit) {
    val onLink by rememberUpdatedState(link)
    val fg = colors.onSurface.toArgb()
    val tint = colors.primary.toArgb()
    val spanned = remember(html) {
        val content = SpannableStringBuilder(HtmlCompat.fromHtml(html, HtmlCompat.FROM_HTML_MODE_COMPACT))
        while (content.isNotEmpty() && content.last() == '\n') content.delete(content.length - 1, content.length)
        content.getSpans(0, content.length, URLSpan::class.java).forEach { span ->
            val start = content.getSpanStart(span)
            val end = content.getSpanEnd(span)
            content.removeSpan(span)
            content.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) = onLink(span.url)
            }, start, end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        content
    }
    AndroidView(factory = { context ->
        TextView(context).apply {
            textSize = 16f
            setTextIsSelectable(true)
            setLineSpacing(0f, 1.16f)
            movementMethod = LinkMovementMethod.getInstance()
            includeFontPadding = false
        }
    }, update = {
        it.setTextColor(fg)
        it.setLinkTextColor(tint)
        if (it.tag !== spanned) { it.text = spanned; it.tag = spanned }
    })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable fun PhotoStrip(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        content()
    }
}

@Composable fun Markdown(chat: Chat, text: String) {
    val blocks by produceState<List<Block>>(emptyList(), text) {
        value = withContext(Dispatchers.Default) {
            runCatching { Reader.blocks(text) }.getOrElse { listOf(Block.Code("text", text)) }
        }
    }
    val state = chat.state
    val context = LocalContext.current
    if (blocks.isEmpty() && text.isNotBlank()) Text(text)
    var skip = 0
    blocks.forEachIndexed { index, block ->
        if (index < skip) return@forEachIndexed
        when (block) {
            is Block.Rich -> Rich(block.html) { state.link(it, chat.row.cwd, chat.id) }
            is Block.Media -> if (mediaType(block.ref).startsWith("image/")) {
                var end = index + 1
                while ((blocks.getOrNull(end) as? Block.Media)?.let { mediaType(it.ref).startsWith("image/") } == true) end++
                skip = end
                PhotoStrip {
                    for (i in index until end) {
                        val photo = blocks[i] as Block.Media
                        Embed(chat, Part(ref = photo.ref, type = "image"), photo.title)
                    }
                }
            } else Embed(chat, Part(ref = block.ref), block.title)
            is Block.Table -> Surface(shape = RoundedCornerShape(12.dp), color = colors.surfaceContainer) {
                Column(Modifier.horizontalScroll(rememberScrollState())) {
                    block.rows.forEachIndexed { i, cells ->
                        if (i > 0) HorizontalDivider()
                        Row { cells.forEach { Text(it, Modifier.width(150.dp).padding(10.dp), fontSize = 14.sp,
                            fontWeight = if (i == 0) FontWeight.SemiBold else FontWeight.Normal) } }
                    }
                }
            }
            is Block.Code -> Surface(shape = RoundedCornerShape(12.dp), color = colors.surfaceContainer) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    Line {
                        Sub(block.lang.ifBlank { "Code" }, Modifier.weight(1f))
                        if (block.lang.lowercase() in setOf("html", "md", "markdown")) TextButton({
                            state.job {
                                val asset = withContext(Dispatchers.IO) {
                                    state.vault.document(block.source, if (block.lang == "html") "preview.html" else "preview.md")
                                }
                                state.show(asset, chat.row.cwd + "/inline")
                            }
                        }) { Text("Preview") }
                        TextButton({ context.copyValue(block.source) }) { Text("Copy") }
                    }
                    Text(block.source, Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 14.dp),
                        fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp)
                }
            }
        }
    }
}

private fun decode(file: File, maxSide: Int): Bitmap? {
    val spec = BitmapFactory.Options().apply { inJustDecodeBounds = true; inSampleSize = 1 }
    BitmapFactory.decodeFile(file.path, spec)
    if (spec.outWidth < 1 || spec.outHeight < 1) return null
    while (maxOf(spec.outWidth, spec.outHeight) / spec.inSampleSize > maxSide) spec.inSampleSize *= 2
    spec.inJustDecodeBounds = false
    return BitmapFactory.decodeFile(file.path, spec)
}

@Composable fun Picture(file: File, alt: String, full: Boolean, modifier: Modifier) {
    var scale by remember(file) { mutableFloatStateOf(1f) }
    var x by remember(file) { mutableFloatStateOf(0f) }
    var y by remember(file) { mutableFloatStateOf(0f) }
    var failed by remember(file) { mutableStateOf(false) }
    val image by produceState<Bitmap?>(null, file, full) {
        value = withContext(Dispatchers.IO) { decode(file, if (full) 3072 else 480) }
        failed = value == null
    }
    val bmp = image
    if (bmp == null) Box(if (full) modifier else modifier.size(108.dp).background(colors.surfaceContainer),
        contentAlignment = Alignment.Center) {
        if (failed) Sub("Image unavailable") else CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
    } else Image(bmp.asImageBitmap(), alt, if (!full) modifier
        .widthIn(max = 136.dp).heightIn(max = 112.dp)
        .aspectRatio((bmp.width.toFloat() / bmp.height).coerceIn(.64f, 2.2f))
        else modifier.pointerInput(file) {
        detectTransformGestures { _, pan, zoom, _ ->
            scale = (scale * zoom).coerceIn(1f, 7f)
            val maxX = size.width * (scale - 1) / 2
            val maxY = size.height * (scale - 1) / 2
            x = (x + pan.x).coerceIn(-maxX, maxX)
            y = (y + pan.y).coerceIn(-maxY, maxY)
        }
    }.graphicsLayer(scaleX = scale, scaleY = scale, translationX = x, translationY = y), contentScale = if (full) ContentScale.Fit else ContentScale.Crop)
}

@Composable fun DownloadFile(state: SessionState, asset: Asset) {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(asset.mime)) { uri ->
        state.download = null
        if (uri != null) state.app.task {
            state.vault.hold(asset)
            try {
                withContext(Dispatchers.IO) {
                    val source = checkNotNull(state.vault.resolve(asset)) { "File no longer cached. Reload and try again." }
                    checkNotNull(context.contentResolver.openOutputStream(uri, "w")) { "Cannot write the selected file" }.use { out ->
                        source.inputStream().use { it.copyTo(out) }
                    }
                }
                android.widget.Toast.makeText(context, "File saved", android.widget.Toast.LENGTH_SHORT).show()
            } finally { state.vault.release(asset) }
        }
    }
    DisposableEffect(asset) {
        state.vault.hold(asset)
        onDispose { state.vault.release(asset) }
    }
    var launched by androidx.compose.runtime.saveable.rememberSaveable(asset.digest) { mutableStateOf(false) }
    LaunchedEffect(asset) {
        if (!launched) {
            launched = true
            try { picker.launch(asset.name.cleanName()) }
            catch (e: Exception) { state.download = null; state.app.notice = e.display() }
        }
    }
}

internal val downloadIcon = ImageVector.Builder("Download", 24.dp, 24.dp, 24f, 24f).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(11f, 3f); horizontalLineTo(13f); verticalLineTo(13f)
        lineTo(17f, 9f); lineTo(18.5f, 10.5f); lineTo(12f, 17f)
        lineTo(5.5f, 10.5f); lineTo(7f, 9f); lineTo(11f, 13f); close()
        moveTo(4f, 16f); horizontalLineTo(6f); verticalLineTo(19f); horizontalLineTo(18f)
        verticalLineTo(16f); horizontalLineTo(20f); verticalLineTo(21f); horizontalLineTo(4f); close()
    }
}.build()

internal val expandIcon = ImageVector.Builder("Expand", 24.dp, 24.dp, 24f, 24f).apply {
    path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f) {
        moveTo(4f, 10f); verticalLineTo(4f); horizontalLineTo(10f)
        moveTo(14f, 4f); horizontalLineTo(20f); verticalLineTo(10f)
        moveTo(20f, 14f); verticalLineTo(20f); horizontalLineTo(14f)
        moveTo(10f, 20f); horizontalLineTo(4f); verticalLineTo(14f)
    }
}.build()

@Composable fun Embed(chat: Chat, part: Part, caption: String = "") {
    val state = chat.state
    val ref = part.ref
    val base = chat.row.cwd
    val path = remember(ref, base) { runCatching { state.resolve(ref, base) }.getOrNull() }
    var asset by remember(path, ref, part.asset) { mutableStateOf(part.asset) }
    var play by remember(path, ref) { mutableStateOf(false) }
    val kind = asset?.mime?.substringBefore('/') ?: when (part.type) {
        "image", "audio", "video" -> part.type
        else -> mediaType(path ?: ref).substringBefore('/')
    }
    var error by remember(ref) { mutableStateOf("") }
    val opened = state.app.viewer?.takeIf { it.origin.isNotBlank() && it.origin == path }?.asset
    val allowed = path != null && (path.startsWith("image-ref:") || state.readable(path))
    var busy by remember(ref) { mutableStateOf(false) }
    LaunchedEffect(path, allowed, opened, part.asset, state.online) {
        if (opened != null) { asset = opened; return@LaunchedEffect }
        if (asset?.let(state.vault::resolve) != null) return@LaunchedEffect
        error = ""
        if (ref.startsWith("data:")) {
            asset = withContext(Dispatchers.IO) { chat.parser.media(ref, "attachment").asset }
            if (asset == null) error = "Unsupported embedded file"
            return@LaunchedEffect
        }
        if (path == null || ref.isEmpty()) return@LaunchedEffect
        busy = true
        try {
            val cached = withContext(Dispatchers.IO) { state.vault.lookup(path) }
            if (cached != null) asset = cached
            else if (state.online && allowed && (path.startsWith("image-ref:") ||
                    part.type == "image" || mediaType(path).startsWith("image/"))) {
                asset = state.fetch(ref, base, chat.id)
            }
        } catch (e: Exception) { error = e.display() }
        finally { busy = false }
    }
    val current = asset
    val file = current?.let(state.vault::resolve)
    val cached = current?.takeIf { file != null }
    if (cached != null) DisposableEffect(cached) {
        state.vault.hold(cached)
        onDispose { state.vault.release(cached) }
    }
    fun load(ready: (Asset) -> Unit) {
        when {
            cached != null -> ready(cached)
            ref.startsWith("data:") -> state.app.notice = "Unsupported embedded file"
            !state.online && path != null -> state.app.notice = "This file is not cached."
            else -> state.link(ref, base, chat.id) { loaded -> asset = loaded; ready(loaded) }
        }
    }
    fun expand(autoPlay: Boolean = false) = load {
        activePlayback = null
        state.show(it, path.orEmpty(), play = autoPlay)
    }
    val label = caption.ifBlank { cached?.name ?: ref.cleanName() }
    when (kind) {
        "audio", "video" -> MediaCard(state, cached, path, label, kind == "video", play,
            load = { load { play = true } }, download = { load { state.download = it } }, expand = ::expand)
        "image" -> if (file != null) {
            Picture(file, label, false, Modifier.clip(RoundedCornerShape(12.dp)).clickable { expand() })
        } else {
            Box(Modifier.size(100.dp).clip(RoundedCornerShape(12.dp)).background(colors.surfaceContainer)
                .clickable(enabled = !busy) { load { } }, contentAlignment = Alignment.Center) {
                if (busy || error.isEmpty() && state.online && allowed)
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                else Sub(when {
                    !state.online -> "Offline"
                    error.isNotBlank() -> "Retry image"
                    path == null -> "Open image"
                    else -> "Allow folder"
                }, Modifier.padding(8.dp))
            }
        }
        else -> Line(Modifier.clip(shape).background(colors.surfaceContainer).clickable { expand() }
            .padding(start = 12.dp, end = 4.dp)) {
            Column(Modifier.weight(1f)) {
                Text(label, fontSize = 14.sp, color = colors.primary, maxLines = 2)
                if (cached != null) Sub(cached.size.pretty() + " · " + cached.mime)
                else if (error.isNotBlank()) Sub(error)
            }
            Glyph(downloadIcon, "Download file") { load { state.download = it } }
            Glyph(expandIcon, "Expand file") { expand() }
        }
    }
}

@Composable fun Viewer(state: SessionState, opened: Opened) {
    val asset = opened.asset
    val file = remember(asset) { state.vault.resolve(asset) }
    val doc = asset.mime in setOf("text/markdown", "text/html")
    var pinned by remember(opened) { mutableStateOf(if (doc) state.vault.pinnedPage(asset, opened.origin) else state.vault.pinned(asset)) }
    var dependencies by remember(opened) { mutableStateOf<List<Asset>?>(null) }
    var source by remember(opened) { mutableStateOf(false) }
    val context = LocalContext.current
    val close = { state.app.viewer = null; Unit }
    DisposableEffect(asset) { state.vault.hold(asset); onDispose { state.vault.release(asset) } }
    Dialog(close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding()) {
                Line(Modifier.padding(horizontal = 6.dp)) {
                    Glyph(IconSet.Close, "Close viewer", onClick = close)
                    Title(asset.name, Modifier.weight(1f))
                    if (doc) TextButton({ source = !source }) { Text(if (source) "Preview" else "Source") }
                    Glyph(if (pinned) IconSet.Favorite else IconSet.FavoriteBorder, "Keep offline", !doc || dependencies != null || pinned) {
                        pinned = !pinned
                        if (doc) state.vault.savePage(asset, opened.origin, dependencies.orEmpty(), pinned)
                        else state.vault.pin(asset, pinned)
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (file == null) Text("File no longer cached")
                    else when {
                        asset.mime.startsWith("image/") -> Picture(file, asset.name, true, Modifier.fillMaxSize())
                        asset.mime.startsWith("audio/") || asset.mime.startsWith("video/") ->
                            MediaCard(state, asset, opened.origin, asset.name, asset.mime.startsWith("video/"),
                                start = opened.play, expanded = true)
                        asset.size > 4_194_304 -> Text("File too large for text preview")
                        else -> {
                            val text by produceState("", file) { value = withContext(Dispatchers.IO) { file.readText() } }
                            if (doc && !source && text.isNotEmpty()) key(opened) {
                                Document(state, opened, text) { loaded ->
                                    dependencies = loaded
                                    if (pinned) state.vault.savePage(asset, opened.origin, loaded, true)
                                }
                            }
                            else androidx.compose.foundation.text.selection.SelectionContainer {
                                Text(text.take(300000), Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
                                    fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                            }
                        }
                    }
                }
                Line(Modifier.padding(horizontal = 12.dp)) {
                    Sub("${asset.size.pretty()} · SHA-256 ${asset.digest.take(12)}…",
                        Modifier.weight(1f).clickable { context.copyValue(asset.digest) })
                    TextButton({ state.download = asset }, enabled = file != null) { Text("Download") }
                    if (state.online && opened.origin.isNotBlank() && !opened.origin.startsWith("image-ref:"))
                        Glyph(IconSet.Refresh, "Reload file") { state.link(opened.origin, "", force = true) }
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable private fun Document(state: SessionState, opened: Opened, text: String, readyAssets: (List<Asset>) -> Unit) {
    val page by produceState<Reader.Page?>(null, text) {
        value = withContext(Dispatchers.Default) { Reader.page(text, opened.asset.mime == "text/markdown") }
    }
    val document = page ?: return
    val dir = opened.origin.substringBeforeLast('/', "")
    val objects = remember(document, dir) { ConcurrentHashMap<String, Asset>() }
    var ready by remember(document, dir) { mutableStateOf(false) }
    LaunchedEffect(document, dir) {
        withContext(Dispatchers.IO) {
            var remaining = 24L * 1024 * 1024
            document.refs.forEach { (key, ref) ->
                if (dir.isBlank()) return@forEach
                val mime = mediaType(ref)
                if (!mime.startsWith("image/") && !mime.startsWith("video/") && !mime.startsWith("audio/") && mime != "text/css") return@forEach
                val asset = runCatching {
                    val path = state.resolve(ref, dir)
                    val baseKey = "manifest/${opened.asset.digest}/$dir/$path"
                    val cached = state.vault.lookup(baseKey) ?: state.vault.lookup(path)
                    val resolved = if ((cached == null || opened.revision != 0L) && state.online && remaining > 0) {
                        runCatching { state.fetch(ref, dir, "", opened.revision != 0L, remaining) }.getOrNull() ?: cached
                    } else cached
                    resolved?.also { state.vault.bind(baseKey, it) }
                }.getOrNull() ?: return@forEach
                remaining -= asset.size
                objects[key.removePrefix("/asset/")] = asset
            }
        }
        readyAssets(objects.values.toList())
        ready = true
    }
    if (!ready) { CircularProgressIndicator(); return }
    AndroidView(factory = { context ->
        val loader = WebViewAssetLoader.Builder().addPathHandler("/report/") { path ->
            if (path == "index.html") WebResourceResponse("text/html", "utf-8", document.html.byteInputStream()) else null
        }.addPathHandler("/asset/") { path ->
            val asset = objects[path] ?: return@addPathHandler null
            val file = state.vault.resolve(asset) ?: return@addPathHandler null
            WebResourceResponse(asset.mime, if (asset.mime == "text/css") "UTF-8" else null, file.inputStream())
        }.build()
        WebView(context).apply {
            settings.javaScriptEnabled = false
            settings.domStorageEnabled = false
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.blockNetworkLoads = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            settings.setSupportZoom(true)
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                    runCatching { loader.shouldInterceptRequest(request.url) }.getOrNull()
                        ?: WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(byteArrayOf()))
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val path = request.url.path ?: return true
                    if (request.hasGesture() && request.url.host == "appassets.androidplatform.net")
                        document.refs[path]?.let { state.link(it, dir) }
                    return true
                }
            }
            loadUrl(Reader.ORIGIN + "/report/index.html")
        }
    }, modifier = Modifier.fillMaxSize(), onRelease = { it.stopLoading(); it.destroy() })
}
