package io.github.harryzhou2000.codex

import android.net.Uri
import android.view.LayoutInflater
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay

internal var activePlayback by mutableStateOf<Any?>(null)
private val positions = object : LinkedHashMap<String, Long>(32, .75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > 100
}
private val pauseIcon = ImageVector.Builder("Pause", 24.dp, 24.dp, 24f, 24f).apply {
    path(fill = SolidColor(Color.Black)) {
        for (x in listOf(6f, 14f)) {
            moveTo(x, 5f); horizontalLineTo(x + 4f); verticalLineTo(19f); horizontalLineTo(x); close()
        }
    }
}.build()

private fun Long.clockLabel(): String {
    val seconds = coerceAtLeast(0) / 1000
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun Scrubber(position: Long, duration: Long, player: Player?) {
    var drag by remember(player) { mutableStateOf<Float?>(null) }
    val ratio = (position.toFloat() / duration.coerceAtLeast(1L)).coerceIn(0f, 1f)
    Line(Modifier.padding(horizontal = 12.dp)) {
        Slider(value = drag ?: ratio, onValueChange = { drag = it },
            onValueChangeFinished = {
                drag?.let { player?.seekTo((duration * it).toLong()) }
                drag = null
            }, enabled = player != null && duration > 0,
            modifier = Modifier.weight(1f).height(34.dp).semantics { contentDescription = "Playback progress" },
            thumb = { Spacer(Modifier.size(10.dp)) },
            track = { slider ->
                val accent = colors.primary
                val rail = colors.outlineVariant
                Canvas(Modifier.fillMaxWidth().height(10.dp)) {
                    val left = androidx.compose.ui.geometry.Offset(0f, center.y)
                    val end = androidx.compose.ui.geometry.Offset(size.width, center.y)
                    val thumb = end.copy(x = size.width * slider.value)
                    drawLine(rail, left, end, 3.dp.toPx())
                    drawLine(accent, left, thumb, 3.dp.toPx())
                    drawCircle(accent, 5.dp.toPx(), thumb)
                }
            })
        Text("${(drag?.let { (duration * it).toLong() } ?: position).clockLabel()} / ${duration.clockLabel()}",
            Modifier.padding(start = 10.dp), fontSize = 11.sp, color = colors.onSurfaceVariant, maxLines = 1)
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable internal fun MediaCard(
    state: SessionState, asset: Asset?, path: String?, title: String, video: Boolean, start: Boolean,
    expanded: Boolean = false, load: () -> Unit = {}, download: () -> Unit = {}, expand: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val token = remember(path, asset?.digest) { Any() }
    val file = asset?.let(state.vault::resolve)
    val canRead = path != null && state.readable(path)
    val preview by produceState<MediaPreview?>(null, asset, path, canRead, state.online) {
        value = try { state.preview(path, asset, video) } catch (_: Exception) { null }
    }
    val frame = preview?.poster
    var playing by remember(token) { mutableStateOf(false) }
    var position by remember(token) { mutableLongStateOf(positions[asset?.digest] ?: 0L) }
    var duration by remember(token) { mutableLongStateOf(0L) }
    var problem by remember(token) { mutableStateOf("") }
    val selected = activePlayback === token
    LaunchedEffect(token, state.app.viewer) {
        if (!expanded && !selected && state.app.viewer == null && asset != null)
            position = positions[asset.digest] ?: position
    }
    LaunchedEffect(token, start) {
        if (start && file != null && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) activePlayback = token
    }
    val player = if (selected && file != null) remember(token) {
        ExoPlayer.Builder(context).build().apply {
            setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT, true)
            setHandleAudioBecomingNoisy(true)
            setMediaItem(MediaItem.Builder().setUri(Uri.fromFile(file)).setMimeType(asset.mime).build())
            addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    problem = "Playback unavailable · ${error.errorCodeName}"
                }
            })
            prepare()
            val end = preview?.duration ?: 0L
            seekTo(if (end > 0L && position >= end - 100) 0L else position)
            playWhenReady = true
        }
    } else null
    if (player != null) {
        DisposableEffect(player, lifecycle) {
            val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) player.pause() }
            lifecycle.addObserver(observer)
            onDispose {
                lifecycle.removeObserver(observer)
                if (asset != null) positions[asset.digest] = player.currentPosition
                player.release()
                if (activePlayback === token) activePlayback = null
                playing = false
            }
        }
        LaunchedEffect(player) {
            while (true) {
                position = player.currentPosition
                duration = player.duration.coerceAtLeast(0L)
                playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED && player.playerError == null
                delay(200)
            }
        }
    }
    fun toggle() {
        when {
            file == null -> load()
            player == null -> activePlayback = token
            playing -> player.pause()
            else -> {
                if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                if (player.playerError != null) { problem = ""; player.prepare() }
                player.play()
            }
        }
    }
    val label = (if (playing) "Pause " else "Play ") + if (video) "video" else "audio"
    val width = if (expanded) Modifier.fillMaxWidth() else Modifier.widthIn(max = if (video) 268.dp else 310.dp)
    Surface(width, shape = RoundedCornerShape(14.dp), color = colors.surface, border = BorderStroke(1.dp, colors.outlineVariant)) {
        Column {
            if (video) {
                val aspect = frame?.let { it.width.toFloat() / it.height } ?: (16f / 9f)
                val viewport = if (expanded) Modifier.fillMaxHeight(.72f)
                    else Modifier.aspectRatio(aspect.coerceIn(1.35f, 2.1f))
                Box(Modifier.fillMaxWidth().then(viewport).background(Color.Black)
                    .clickable { toggle() }, contentAlignment = Alignment.Center) {
                    if (player != null) {
                        AndroidView(factory = {
                            LayoutInflater.from(it).inflate(R.layout.inline_player, android.widget.FrameLayout(it), false) as PlayerView
                        }, update = { it.player = player }, onRelease = { it.player = null }, modifier = Modifier.fillMaxSize())
                    } else if (frame != null) {
                        Image(frame.asImageBitmap(), "Video thumbnail", Modifier.fillMaxSize(),
                            contentScale = if (expanded) ContentScale.Fit else ContentScale.Crop)
                    } else Icon(IconSet.PlayArrow, null, Modifier.size(38.dp), tint = Color.White)
                }
            }
            Line(Modifier.padding(start = 6.dp, end = 2.dp)) {
                if (!video) {
                    val accent = colors.primary
                    Canvas(Modifier.padding(horizontal = 5.dp).size(30.dp).background(colors.primaryContainer, shape)
                        .padding(6.dp)) {
                        val heights = listOf(.3f, .75f, 1f, .55f, .32f)
                        heights.forEachIndexed { i, h ->
                            val x = size.width * (i + .5f) / heights.size
                            drawLine(accent, androidx.compose.ui.geometry.Offset(x, size.height * (1 - h) / 2),
                                androidx.compose.ui.geometry.Offset(x, size.height * (1 + h) / 2), 1.6.dp.toPx())
                        }
                    }
                    Column(Modifier.weight(1f).padding(start = 4.dp)) {
                        Text(title, fontSize = 14.sp, lineHeight = 18.sp, maxLines = 1,
                            fontWeight = FontWeight.Medium, overflow = TextOverflow.Ellipsis)
                        Text((asset?.name ?: path.orEmpty()).substringAfterLast('.', "").uppercase().take(6) + " audio",
                            color = colors.onSurfaceVariant, fontSize = 11.sp, lineHeight = 14.sp)
                    }
                }
                IconButton(::toggle, modifier = Modifier.size(42.dp)) {
                    Icon(if (playing) pauseIcon else IconSet.PlayArrow, label, Modifier.size(22.dp))
                }
                if (video) {
                    Text(title, Modifier.weight(1f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (!expanded) {
                    IconButton(download, modifier = Modifier.size(42.dp)) {
                        Icon(downloadIcon, "Download file", Modifier.size(19.dp))
                    }
                    IconButton({
                        if (player != null && asset != null) positions[asset.digest] = player.currentPosition
                        expand(playing)
                    }, modifier = Modifier.size(42.dp)) {
                        Icon(expandIcon, "Expand file", Modifier.size(19.dp))
                    }
                }
            }
            Scrubber(position, duration.takeIf { it > 0L } ?: preview?.duration ?: 0L, player)
            if (problem.isNotBlank()) Sub(problem, Modifier.padding(8.dp))
        }
    }
}
