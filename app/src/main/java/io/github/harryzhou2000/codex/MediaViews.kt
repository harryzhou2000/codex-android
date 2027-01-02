package io.github.harryzhou2000.codex

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.ViewGroup.LayoutParams
import android.webkit.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.webkit.WebViewAssetLoader
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable fun PhotoStrip(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        content()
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

@Composable fun Picture(file: File, alt: String, full: Boolean, modifier: Modifier, thumbnail: Boolean = false) {
    var failed by remember(file) { mutableStateOf(false) }
    val image by produceState<Bitmap?>(null, file, full, thumbnail) {
        value = withContext(Dispatchers.IO) { decode(file, when { full -> 3072; thumbnail -> 256; else -> 480 }) }
        failed = value == null
    }
    val bmp = image
    if (bmp == null) Box(if (full) modifier else modifier.size(108.dp).background(colors.surfaceContainer),
        contentAlignment = Alignment.Center) {
        if (failed) Sub("Image unavailable") else CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
    } else if (full) ZoomablePicture(bmp, alt, modifier)
    else Image(bmp.asImageBitmap(), alt, if (thumbnail) modifier else modifier
        .widthIn(max = 136.dp).heightIn(max = 112.dp)
        .aspectRatio((bmp.width.toFloat() / bmp.height).coerceIn(.64f, 2.2f)), contentScale = ContentScale.Crop)
}

@Composable internal fun ZoomablePicture(bmp: Bitmap, alt: String, modifier: Modifier) {
    var scale by remember(bmp) { mutableFloatStateOf(1f) }
    var x by remember(bmp) { mutableFloatStateOf(0f) }
    var y by remember(bmp) { mutableFloatStateOf(0f) }
    Image(bmp.asImageBitmap(), alt, modifier.pointerInput(bmp) {
        detectTransformGestures { _, pan, zoom, _ ->
            scale = (scale * zoom).coerceIn(1f, 7f)
            val maxX = size.width * (scale - 1) / 2
            val maxY = size.height * (scale - 1) / 2
            x = (x + pan.x).coerceIn(-maxX, maxX)
            y = (y + pan.y).coerceIn(-maxY, maxY)
        }
    }.graphicsLayer(scaleX = scale, scaleY = scale, translationX = x, translationY = y), contentScale = ContentScale.Fit)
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
    val kind = if ((asset?.mime ?: mediaType(ref)) == "image/svg+xml") "file"
        else asset?.mime?.substringBefore('/') ?: when (part.type) {
        "image", "audio", "video" -> part.type
        else -> (path?.let { fileMediaType(it) } ?: mediaType(ref)).substringBefore('/')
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
                    part.type == "image" || fileMediaType(path).startsWith("image/"))) {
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
        state.show(it, path.orEmpty(), play = autoPlay, link = sourceLink(ref, path))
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
    val doc = opened.report
    var pinned by remember(opened) { mutableStateOf(if (doc) state.vault.pinnedPage(asset, opened.origin) else state.vault.pinned(asset)) }
    var dependencies by remember(opened) { mutableStateOf<List<Asset>?>(null) }
    var source by remember(opened) { mutableStateOf(false) }
    val context = LocalContext.current
    val close = { state.app.viewer = opened.parent; Unit }
    DisposableEffect(asset) { state.vault.hold(asset); onDispose { state.vault.release(asset) } }
    Dialog(close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().enterPage()) {
                Line(Modifier.background(colors.surfaceContainer).padding(horizontal = 6.dp, vertical = 3.dp)) {
                    Glyph(IconSet.Close, "Close viewer", onClick = close)
                    Title(asset.name, Modifier.weight(1f))
                    if (doc) TextButton({ source = !source }) { Text(if (source) "Preview" else "Source") }
                    IconToggleButton(pinned, { keep ->
                        pinned = keep
                        if (doc) state.vault.savePage(asset, opened.origin, dependencies.orEmpty(), pinned)
                        else state.vault.pin(asset, pinned)
                    }, enabled = !doc || dependencies != null || pinned) {
                        Icon(if (pinned) IconSet.Favorite else IconSet.FavoriteBorder, "Keep offline", Modifier.size(22.dp))
                    }
                }
                if (state.app.viewer === opened && state.app.transfer.isNotBlank()) {
                    Line(Modifier.padding(horizontal = 16.dp)) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Sub(state.app.transfer, Modifier.weight(1f).padding(start = 10.dp))
                        TextButton(state.app::cancelTransfer) { Text("Cancel") }
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth().clip(androidx.compose.ui.graphics.RectangleShape),
                    contentAlignment = Alignment.Center) {
                    if (file == null) Text("File no longer cached")
                    else when {
                        asset.mime == "image/svg+xml" -> SvgPreview(state, opened)
                        asset.mime.startsWith("image/") -> Picture(file, asset.name, true, Modifier.fillMaxSize())
                        asset.mime.startsWith("audio/") || asset.mime.startsWith("video/") ->
                            MediaCard(state, asset, opened.origin, asset.name, asset.mime.startsWith("video/"),
                                start = opened.play, expanded = true)
                        asset.mime == "application/pdf" || fileMediaType(asset.name) == "application/pdf" -> PdfPreview(file)
                        else -> FilePreview(state, opened, file, doc && !source) { loaded ->
                            dependencies = loaded
                            if (pinned) state.vault.savePage(asset, opened.origin, loaded, true)
                        }
                    }
                }
                Line(Modifier.background(colors.surfaceContainer).padding(start = 14.dp, end = 5.dp, top = 4.dp, bottom = 4.dp)) {
                    Column(Modifier.weight(1f).clickable(onClickLabel = "Copy SHA-256") { context.copyValue(asset.digest) }) {
                        Sub(asset.size.pretty() + if (pinned) " · Kept offline" else "")
                        Text("SHA-256 ${asset.digest.take(12)}…", maxLines = 1, overflow = TextOverflow.Ellipsis,
                            fontSize = 12.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant)
                    }
                    opened.link?.let { link ->
                        TextButton({ context.copyValue(link) }) { Text("Copy link") }
                    }
                    TextButton({ state.download = asset }, enabled = file != null) { Text("Download") }
                    if (state.online && opened.link != null)
                        Glyph(IconSet.Refresh, "Reload file") { state.link(opened.link, "", force = true) }
                }
            }
        }
    }
}

private data class Preview(val text: String = "", val pdf: Boolean = false, val error: String = "")

private fun readPreview(file: File): Preview = file.inputStream().buffered().use { stream ->
    // Old cache entries or extensionless downloads may have no usable MIME type.
    val header = ByteArray(1024)
    stream.mark(header.size)
    val size = stream.read(header).coerceAtLeast(0)
    if (String(header, 0, size, Charsets.ISO_8859_1).trimStart().startsWith("%PDF-")) return Preview(pdf = true)
    if ((0 until size).any { header[it] == 0.toByte() })
        return Preview(error = "No preview for this file type. Download it to open in another app.")
    if (file.length() > 4_194_304) return Preview(error = "File too large for text preview")
    stream.reset()
    Preview(stream.reader().readText())
}

@Composable private fun FilePreview(state: SessionState, opened: Opened, file: File, renderDocument: Boolean,
                                    readyAssets: (List<Asset>) -> Unit) {
    val preview by produceState<Preview?>(null, file) {
        value = withContext(Dispatchers.IO) {
            try { readPreview(file) } catch (_: java.io.IOException) { Preview(error = "Couldn’t read the cached file.") }
        }
    }
    val content = preview ?: return
    when {
        content.pdf -> PdfPreview(file)
        content.error.isNotBlank() -> Text(content.error, Modifier.padding(20.dp))
        renderDocument -> Document(state, opened, content.text, readyAssets)
        else -> {
            // Avoid a single unbounded text layout for very long logs and source files.
            val lines = remember(content) {
                content.text.take(300000).lineSequence().flatMap {
                    it.ifEmpty { " " }.chunked(2048)
                }.toList()
            }
            androidx.compose.foundation.text.selection.SelectionContainer {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(14.dp)) {
                    items(lines) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 13.sp) }
                    if (content.text.length > 300000) item { Sub("Preview truncated. Download to read the full file.") }
                }
            }
        }
    }
}

@Composable private fun Document(state: SessionState, opened: Opened, text: String, readyAssets: (List<Asset>) -> Unit) {
    var failed by remember(opened) { mutableStateOf(false) }
    val page by produceState<Reader.Page?>(null, text) {
        try { value = withContext(Dispatchers.Default) { Reader.page(text, opened.asset.mime == "text/markdown") } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    if (failed) Text("Couldn’t display this document. Try Source or Download.", Modifier.padding(20.dp))
    val document = page ?: return
    val objects = remember(document) { document.resources.associateWith { CompletableDeferred<ReportFile?>() } }
    val held = remember(document) { mutableListOf<Asset>() }
    val resources = remember(document) { ReportResources(state, opened) { state.vault.hold(it); held.add(it) } }
    DisposableEffect(objects) {
        onDispose { objects.values.forEach { it.complete(null) } }
    }
    var count by remember { mutableIntStateOf(0) }
    var missing by remember { mutableIntStateOf(document.omitted) }
    // Stream the page immediately. Only embedded assets enter the queue, in
    // document order, and each WebView worker waits for just its own entry.
    LaunchedEffect(objects) {
        try {
            withContext(Dispatchers.IO) {
                for ((key, result) in objects) {
                    ensureActive()
                    val file = try { resources.prepare(document.refs.getValue(key)) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { null }
                    if (file == null) missing++
                    result.complete(file)
                    count++
                }
            }
            missing += resources.missing
            opened.resourcesLoaded = true
            readyAssets(held.toList())
            awaitCancellation()
        } finally {
            objects.values.forEach { it.complete(null) }
            held.forEach(state.vault::release)
        }
    }
    Column(Modifier.fillMaxSize()) {
        if (count < objects.size) LinearProgressIndicator(
            progress = { count.toFloat() / objects.size }, modifier = Modifier.fillMaxWidth())
        else if (missing > 0) Sub("$missing unavailable · Open a file to check access or retry",
            Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
        ReportWebView(state, opened, document) { key ->
            objects[key]?.let { runBlocking { it.await() } } ?: resources.nested[key]
        }
    }
}

@Composable private fun SvgPreview(state: SessionState, opened: Opened) {
    // Load as an image subresource, never as a top-level interactive SVG document.
    val page = remember { Reader.page("""<style>body{margin:0}img{display:block;width:100%;height:100vh;object-fit:contain}</style>
        <img src="picture.svg" alt="Vector image">""", false).copy(refs = emptyMap()) }
    ReportWebView(state, opened, page) { if (it in page.resources) ReportFile(opened.asset) else null }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable private fun ReportWebView(state: SessionState, opened: Opened, document: Reader.Page,
                                      resource: (String) -> ReportFile?) {
    AndroidView(factory = { context ->
        val loader = WebViewAssetLoader.Builder().addPathHandler("/report/") { path ->
            if (path == "index.html") WebResourceResponse("text/html", "utf-8", document.html.byteInputStream()) else null
        }.addPathHandler("/asset/") { path ->
            // WebView calls shouldInterceptRequest on a worker thread.
            val result = resource("/asset/$path") ?: return@addPathHandler null
            result.stylesheet?.let { return@addPathHandler WebResourceResponse("text/css", "UTF-8", it.inputStream()) }
            val asset = result.asset
            val file = state.vault.resolve(asset) ?: return@addPathHandler null
            WebResourceResponse(asset.mime, null, file.inputStream())
        }.build()
        WebView(context).apply {
            // WebView uses the Android layout parameters to size the CSS viewport,
            // even when Compose has measured the containing dialog at full size.
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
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
                override fun onPageFinished(view: WebView, url: String) {
                    if (opened.scrollY > 0) view.post { view.scrollTo(0, opened.scrollY) }
                }
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                    runCatching { loader.shouldInterceptRequest(request.url) }.getOrNull()
                        ?: WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(byteArrayOf()))
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (request.url.toString().startsWith(Reader.ORIGIN + "/report/index.html#")) return false
                    val path = request.url.path ?: return true
                    if (request.isForMainFrame && request.hasGesture() &&
                        request.url.toString() == Reader.ORIGIN + path)
                        document.refs[path]?.let { state.link(it, opened.directory, fromReport = true) }
                    return true
                }
            }
            loadUrl(Reader.ORIGIN + "/report/index.html")
        }
    }, modifier = Modifier.fillMaxSize(), onRelease = {
        opened.scrollY = it.scrollY
        it.stopLoading()
        it.destroy()
    })
}
