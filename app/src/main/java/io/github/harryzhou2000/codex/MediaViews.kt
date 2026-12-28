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
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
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
    }, modifier = Modifier.fillMaxWidth(), update = {
        it.setTextColor(fg)
        it.setLinkTextColor(tint)
        if (it.tag !== spanned) { it.text = spanned; it.tag = spanned }
    })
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
    blocks.forEach { block ->
        when (block) {
            is Block.Rich -> Rich(block.html) { state.link(it, chat.row.cwd, chat.id) }
            is Block.Media -> Embed(chat, Part(ref = block.ref), block.title)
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
        value = withContext(Dispatchers.IO) { decode(file, if (full) 3072 else 1024) }
        failed = value == null
    }
    val bmp = image
    if (bmp == null) Sub(if (failed) "Unsupported or corrupt image" else "Loading image…")
    else Image(bmp.asImageBitmap(), alt, if (!full) modifier else modifier.pointerInput(file) {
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

private var activePlayback by mutableStateOf<String?>(null)
private val positions = mutableMapOf<String, Long>()

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable fun Playback(file: File, asset: Asset, expanded: Boolean = false, start: Boolean = false) {
    val context = LocalContext.current
    val token = remember(file) { java.util.UUID.randomUUID().toString() }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val audio = asset.mime.startsWith("audio/")
    var problem by remember(file) { mutableStateOf("") }
    LaunchedEffect(token, start) {
        if (start && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
            activePlayback = token
    }
    if (activePlayback != token) {
        Line(Modifier.clip(shape).background(colors.surfaceContainer).clickable { activePlayback = token }.padding(14.dp)) {
            Icon(IconSet.PlayArrow, "Play", tint = colors.primary)
            Text(if (audio) "Play audio" else "Play video", Modifier.padding(start = 6.dp))
        }
        return
    }
    val player = remember(file) {
        ExoPlayer.Builder(context).build().apply {
            setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT, true)
            setHandleAudioBecomingNoisy(true)
            setMediaItem(MediaItem.Builder().setUri(Uri.fromFile(file)).setMimeType(asset.mime).build())
            addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) { problem = "Playback unavailable · " + error.errorCodeName }
            })
            prepare()
            seekTo(positions[file.path] ?: 0L)
            playWhenReady = true
        }
    }
    DisposableEffect(file, lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) player.pause()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            positions[file.path] = player.currentPosition
            player.release()
            if (activePlayback == token) activePlayback = null
        }
    }
    AndroidView(factory = { PlayerView(it).apply {
        this.player = player
        controllerShowTimeoutMs = if (audio) 0 else 4000
        showController()
    } }, modifier = Modifier.fillMaxWidth().then(when {
        audio -> Modifier.height(116.dp)
        expanded -> Modifier.fillMaxHeight(.72f)
        else -> Modifier.aspectRatio(16f / 9f)
    }))
    if (problem.isNotBlank()) Sub(problem)
}

private val downloadIcon = ImageVector.Builder("Download", 24.dp, 24.dp, 24f, 24f).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(11f, 3f); horizontalLineTo(13f); verticalLineTo(13f)
        lineTo(17f, 9f); lineTo(18.5f, 10.5f); lineTo(12f, 17f)
        lineTo(5.5f, 10.5f); lineTo(7f, 9f); lineTo(11f, 13f); close()
        moveTo(4f, 16f); horizontalLineTo(6f); verticalLineTo(19f); horizontalLineTo(18f)
        verticalLineTo(16f); horizontalLineTo(20f); verticalLineTo(21f); horizontalLineTo(4f); close()
    }
}.build()

private val expandIcon = ImageVector.Builder("Expand", 24.dp, 24.dp, 24f, 24f).apply {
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
    val kind = if (part.type in setOf("image", "audio", "video")) part.type
        else mediaType(path ?: ref).substringBefore('/')
    val inline = kind in setOf("image", "audio", "video")
    var error by remember(ref) { mutableStateOf("") }
    val opened = state.app.viewer?.takeIf { it.origin == path }?.asset
    val allowed = path != null && (path.startsWith("image-ref:") || state.remote?.readRoot(path) != null)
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
    if (current == null || file == null) {
        fun load(action: String) {
            when {
                ref.startsWith("data:") -> state.app.notice = "Unsupported embedded file"
                !state.online && path != null -> state.app.notice = "This file is not cached."
                else -> state.link(ref, base, chat.id) { loaded ->
                    asset = loaded
                    when (action) {
                        "inline" -> play = kind == "audio" || kind == "video"
                        "download" -> state.download = loaded
                        else -> { activePlayback = null; state.show(loaded, path.orEmpty()) }
                    }
                }
            }
        }
        val playable = kind == "audio" || kind == "video"
        Surface(shape = shape, color = colors.surfaceContainer) {
            Line {
                Row(Modifier.weight(1f).clickable { load(if (inline) "inline" else "open") }.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (playable) Icon(IconSet.PlayArrow, null, Modifier.padding(end = 8.dp), tint = colors.primary)
                    Column {
                        Text(caption.ifBlank { if (ref.startsWith("image-ref:") || ref.startsWith("data:")) "Embedded media" else ref.cleanName() }, maxLines = 2)
                        Sub(error.ifBlank { when {
                            busy -> "Loading…"
                            !state.online -> "Unavailable offline"
                            playable -> "Play $kind"
                            inline -> "Show image"
                            else -> "Open file"
                        } })
                    }
                }
                if (state.online && path != null && inline) {
                    Glyph(downloadIcon, "Download file") { load("download") }
                    Glyph(expandIcon, "Expand file") { load("open") }
                }
            }
        }
        return
    }
    DisposableEffect(current) { state.vault.hold(current); onDispose { state.vault.release(current) } }
    fun expand() { activePlayback = null; state.show(current, path.orEmpty()) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        when (current.mime.substringBefore('/')) {
            "image" -> Picture(file, caption.ifBlank { current.name }, false, Modifier.fillMaxWidth()
                .heightIn(min = 54.dp, max = 290.dp).clip(shape).clickable { expand() })
            "audio", "video" -> Playback(file, current, start = play)
        }
        Line(Modifier.clip(RoundedCornerShape(12.dp)).clickable { expand() }.padding(vertical = 8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(caption.ifBlank { current.name }, fontSize = 14.sp, color = colors.primary, maxLines = 2)
                Sub(current.size.pretty() + " · " + current.mime)
            }
            Glyph(downloadIcon, "Download file") { state.download = current }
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
                        asset.mime.startsWith("audio/") || asset.mime.startsWith("video/") -> Playback(file, asset, true)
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
