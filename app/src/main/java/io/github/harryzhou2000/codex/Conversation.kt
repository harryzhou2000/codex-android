package io.github.harryzhou2000.codex

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable fun Conversation(chat: Chat, back: () -> Unit, browse: () -> Unit, options: () -> Unit) {
    val state = chat.state
    var panel by remember { mutableStateOf("") }
    val timeline = remember(chat.messages, chat.expandedActions) { chat.messages.timeline(chat.expandedActions) }
    val list = rememberLazyListState(chat.firstVisible, chat.firstOffset)
    DisposableEffect(chat) {
        onDispose { chat.firstVisible = list.firstVisibleItemIndex; chat.firstOffset = list.firstVisibleItemScrollOffset }
    }
    // Reverse layout keeps the newest item at index zero and preserves the anchor as history grows.
    LaunchedEffect(list, chat.cursor, chat.loading, timeline.size) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }.distinctUntilChanged().collect {
            if (it >= 0 && it >= timeline.size - 5 && chat.cursor.isNotBlank() && !chat.loading) chat.history()
        }
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(chat, lifecycle, state.online, chat.joined) {
        if (state.online && !chat.joined) {
            lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                while (true) {
                    delay(6000)
                    if (state.app.viewer == null) chat.followOwner()
                }
            }
        }
    }
    val scope = rememberCoroutineScope()
    val latest = chat.messages.lastOrNull()
    var atEnd by remember(chat) { mutableStateOf(chat.firstVisible == 0 && chat.firstOffset == 0) }
    LaunchedEffect(list) {
        snapshotFlow { list.isScrollInProgress }.collect { scrolling ->
            if (!scrolling) atEnd = list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0
        }
    }
    LaunchedEffect(latest?.id) {
        if (latest?.role == "user" && latest.client.isNotBlank() && latest.delivery.isNotBlank() ||
            atEnd && !list.isScrollInProgress) list.scrollToItem(0)
    }
    Column(Modifier.fillMaxSize().enterPage()) {
        ChatHeader(chat, back, browse, options) { panel = it }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (!chat.loading && chat.messages.isEmpty()) Text("What should we work on?", Modifier.align(Alignment.Center),
                fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            LazyColumn(Modifier.fillMaxSize(), state = list, reverseLayout = true, overscrollEffect = rememberEdge(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Top)) {
                items(timeline, key = { it.key }) { row ->
                    if (row.group == null) MessageRow(chat, row.message)
                    else ActionSummary(chat, row.group)
                }
                if (chat.cursor.isNotBlank()) item {
                    TextButton({ chat.history() }, Modifier.fillMaxWidth()) { Text("Load older messages") }
                }
            }
            val away by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 200 } }
            androidx.compose.animation.AnimatedVisibility(away, Modifier.align(Alignment.BottomCenter).padding(6.dp),
                enter = fadeIn(tween(140)) + slideInVertically(tween(180)) { it / 3 },
                exit = fadeOut(tween(100)) + slideOutVertically(tween(130)) { it / 3 }) {
                Surface({ scope.launch { list.animateScrollToItem(0) } }, shape = CircleShape,
                    color = colors.surfaceContainerLow, contentColor = colors.onSurface,
                    border = BorderStroke(1.dp, colors.outlineVariant), shadowElevation = 2.dp) {
                    Icon(IconSet.KeyboardArrowDown, "Latest", Modifier.padding(10.dp))
                }
            }
        }
        val activity = chat.activity
        AnimatedVisibility(activity != null, enter = expandVertically(tween(150)) + fadeIn(tween(140)),
            exit = shrinkVertically(tween(140)) + fadeOut(tween(90))) {
            if (activity != null) Line(Modifier.padding(horizontal = 18.dp, vertical = 7.dp)) {
                RunningIndicator()
                Spacer(Modifier.width(8.dp))
                Text(activity, color = colors.onSurfaceVariant, fontSize = 14.sp, lineHeight = 19.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
        }
        if (chat.writable && chat.active.isBlank()) chat.stoppedTurn?.let { stopped ->
            Line(Modifier.padding(horizontal = 16.dp, vertical = 2.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(if (stopped.str("status") == "failed") "Turn failed" else "Turn interrupted",
                        fontWeight = FontWeight.Medium)
                    stopped.optJSONObject("error")?.str("message")?.takeIf { it.isNotBlank() }?.let { Sub(it.take(200)) }
                }
                Action("Resume", true, !chat.sending) { panel = "Resume" }
            }
        }
        chat.steerReceipt?.let { receipt ->
            Line(Modifier.padding(horizontal = 14.dp, vertical = 4.dp).clip(RoundedCornerShape(14.dp))
                .background(colors.surfaceContainer).padding(start = 12.dp)) {
                Icon(if (receipt.warning) IconSet.Warning else if (receipt.queued) queueIcon else IconSet.Check,
                    null, Modifier.size(17.dp), if (receipt.warning) colors.error else colors.primary)
                Sub(receipt.label, Modifier.weight(1f).padding(horizontal = 8.dp))
                Glyph(IconSet.Close, "Dismiss steering receipt") { chat.steerReceipt = null }
            }
        }
        if (chat.writable || chat.viewing) Composer(chat, browse, options) { panel = it }
        else Line(Modifier.background(colors.surfaceContainer).padding(horizontal = 14.dp, vertical = 10.dp)) {
            Icon(IconSet.Lock, null, Modifier.size(17.dp))
            Sub(chat.badge, Modifier.weight(1f).padding(horizontal = 8.dp))
            if (state.online && !chat.row.restricted) Action(if (chat.locked) "Retry join" else "Join", true) { panel = "Join" }
        }
    }
    if (panel.isNotBlank()) ThreadPanel(chat, panel) { panel = "" }
}

@Composable private fun Disclosure(expanded: Boolean, label: String) {
    val angle by animateFloatAsState(if (expanded) 0f else -90f, tween(170), label = "Action disclosure")
    Icon(IconSet.KeyboardArrowDown, label, Modifier.size(18.dp).rotate(angle), tint = colors.onSurfaceVariant)
}

@Composable private fun ActionSummary(chat: Chat, group: List<Message>) {
    val expanded = group.any { it.timelineKey in chat.expandedActions }
    val failed = group.count { it.failed }
    val running = group.any { it.inProgress }
    val counts = group.groupingBy { it.role }.eachCount()
    val description = counts.entries.joinToString(" · ") { (kind, count) ->
        val label = when (kind) {
            "changes" -> "edit"
            "image" -> "image"
            "agents" -> "agent"
            "search" -> "search"
            "command" -> "command"
            else -> "tool"
        }
        val plural = when {
            count == 1 -> label
            label == "search" -> "searches"
            else -> label + "s"
        }
        "$count $plural"
    }
    val fill by animateColorAsState(if (expanded) colors.surfaceContainerHigh else colors.surfaceContainer,
        tween(150), label = "Action group")
    Line(Modifier.clip(RoundedCornerShape(14.dp)).background(fill).clickable {
        chat.expandedActions = if (expanded) chat.expandedActions - group.map { it.timelineKey }.toSet()
            else chat.expandedActions + group.last().timelineKey
    }.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 7.dp)) {
        if (running && !expanded) RunningIndicator() else Icon(terminalIcon, null, Modifier.size(17.dp), colors.onSurfaceVariant)
        Text("${group.size} actions", fontSize = 14.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 9.dp))
        Text(description, Modifier.weight(1f), fontSize = 13.sp, lineHeight = 18.sp, maxLines = 1,
            overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant)
        if (failed > 0) Text("$failed failed", color = colors.error, fontSize = 13.sp)
        Spacer(Modifier.width(6.dp))
        Disclosure(expanded, if (expanded) "Collapse actions" else "Expand actions")
    }
}

internal val copyIcon = androidx.compose.ui.graphics.vector.ImageVector.Builder("Copy", 24.dp, 24.dp, 24f, 24f).apply {
    path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.7f) {
        moveTo(9f, 7f); lineTo(19f, 7f); lineTo(19f, 21f); lineTo(7f, 21f); lineTo(7f, 7f); close()
        moveTo(4f, 16f); lineTo(3f, 16f); lineTo(3f, 3f); lineTo(15f, 3f); lineTo(15f, 4f)
    }
}.build()

@Composable fun MessageRow(chat: Chat, message: Message) {
    val state = chat.state
    val user = message.role == "user"
    val action = message.isAction
    val context = LocalContext.current
    var expanded by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    if (action) {
        val canOpen = message.deferred || message.detail.isNotBlank() || message.links.isNotEmpty() ||
            message.parts.any { it.ref.isNotBlank() || it.asset != null }
        val icon = when (message.role) {
            "command" -> terminalIcon
            "image" -> photoIcon
            "agents" -> branchIcon
            "changes" -> fileIcon
            "search" -> IconSet.Search
            else -> IconSet.Build
        }
        val fill by animateColorAsState(if (expanded) colors.surfaceContainer else Color.Transparent,
            tween(140), label = "Tool background")
        Column(Modifier.clip(RoundedCornerShape(14.dp)).background(fill)) {
            Line(Modifier.then(if (canOpen) Modifier.clickable {
                expanded = !expanded
                if (expanded) chat.expand(message)
            } else Modifier).heightIn(min = 48.dp).padding(horizontal = 10.dp, vertical = 7.dp)) {
                Icon(icon, null, Modifier.size(17.dp), tint = if (message.failed) colors.error else colors.onSurfaceVariant)
                Text(message.actionTitle(), Modifier.weight(1f).padding(horizontal = 9.dp),
                    color = if (expanded) colors.onSurface else colors.onSurfaceVariant,
                    fontFamily = if (message.role == "command") FontFamily.Monospace else FontFamily.Default,
                    fontSize = if (message.role == "command") 13.sp else 14.sp, lineHeight = 20.sp,
                    maxLines = if (expanded) 3 else 1, overflow = TextOverflow.Ellipsis)
                when {
                    message.inProgress -> RunningIndicator()
                    message.actionState == "Done" -> Icon(IconSet.Check, "Done", Modifier.size(16.dp), colors.primary)
                    message.actionState.isNotEmpty() -> Text(message.actionState, Modifier.widthIn(max = 98.dp),
                        fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (message.failed) colors.error else colors.onSurfaceVariant)
                }
                if (canOpen) {
                    Spacer(Modifier.width(5.dp))
                    Disclosure(expanded, if (expanded) "Collapse action" else "Expand action")
                }
            }
            AnimatedVisibility(expanded,
                enter = fadeIn(tween(150)) + expandVertically(tween(180), expandFrom = Alignment.Top),
                exit = fadeOut(tween(100)) + shrinkVertically(tween(150), shrinkTowards = Alignment.Top)) {
                Column(Modifier.padding(start = 9.dp, end = 9.dp, bottom = 9.dp)) {
                    if (message.role == "tool" && message.text.isNotBlank()) Sub(message.text, Modifier.padding(5.dp))
                    if (message.role == "agents" || message.role == "changes") message.links.forEach { ref ->
                        TextButton({
                            if (message.role == "agents") state.enterId(ref)
                            else state.link(ref, chat.row.cwd, chat.id, force = state.online)
                        }) {
                            Icon(if (message.role == "agents") branchIcon else fileIcon, null, Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            val label = if (message.role == "agents") chat.relations.find { it.id == ref }?.title
                                ?: "Open subagent · ${ref.takeLast(8)}"
                            else ref.replace('\\', '/').removePrefix(chat.row.cwd.replace('\\', '/').trimEnd('/') + "/")
                            Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (message.detail.isNotBlank()) {
                        Surface(color = colors.surfaceContainerLow, shape = RoundedCornerShape(11.dp), contentColor = colors.onSurface) {
                            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                                SelectionContainer {
                                    val plus = if (colors.surface.luminance() < .5f) Color(0xff78d9a8) else Color(0xff116640)
                                    val minus = colors.error
                                    val text = remember(message.detail, plus, minus) {
                                        if (message.role == "changes") androidx.compose.ui.text.buildAnnotatedString {
                                            message.detail.lineSequence().take(4000).forEach { line ->
                                                val start = length
                                                appendLine(line)
                                                if (line.startsWith("+") || line.startsWith("-")) addStyle(
                                                    androidx.compose.ui.text.SpanStyle(color = if (line.startsWith("+")) plus else minus), start, length)
                                            }
                                        } else androidx.compose.ui.text.AnnotatedString(message.detail.take(64000))
                                    }
                                    Text(text, Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState(), overscrollEffect = rememberEdge()),
                                        fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp)
                                }
                                TextButton({ context.copyValue(message.detail) }) {
                                    Icon(copyIcon, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text(if (message.role == "changes") "Copy diff" else "Copy details")
                                }
                                val urls = remember(message.detail) {
                                    Regex("""https?://(?:localhost|127\.0\.0\.1|\[::1])(?::\d+)?(?:/[^\s<>"']*)?""")
                                        .findAll(message.detail).map { it.value }.distinct().take(5).toList()
                                }
                                if (state.online) urls.forEach { url ->
                                    TextButton({ state.app.linkPrompt = url }) {
                                        Text("Forward $url", maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                    message.parts.filter { it.ref.isNotBlank() || it.asset != null }.forEach { Embed(chat, it) }
                }
            }
        }
        return
    }
    val showMenu = message.text.isNotBlank() || state.online && message.turn.isNotEmpty() && message.turn != chat.active
    val beside = user && showMenu && message.parts.none { it.asset != null || it.ref.isNotBlank() }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (user) Arrangement.End else Arrangement.Start) {
        if (beside) MessageMenu(chat, message)
        Column(if (beside) Modifier.weight(1f, fill = false) else Modifier.fillMaxWidth(if (user) .90f else 1f),
            horizontalAlignment = if (user) Alignment.End else Alignment.Start) {
            val photos = if (user) message.parts.filter { it.isPhoto } else emptyList()
            if (photos.isNotEmpty()) {
                PhotoStrip { photos.forEach { Embed(chat, it) } }
                if (photos.size < message.parts.size) Spacer(Modifier.height(6.dp))
            }
            val body = message.parts.filterNot { user && it.isPhoto }
            val bubble = user && body.any { it.text.isNotBlank() }
            Column(if (bubble) Modifier.clip(shape).background(colors.surfaceContainer)
                .padding(horizontal = 14.dp, vertical = 10.dp) else Modifier,
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                body.forEach { part ->
                    if (part.text.isNotBlank()) Markdown(chat, part.text)
                    if (part.ref.isNotBlank() || part.asset != null) Embed(chat, part)
                }
                if (message.delivery.isNotEmpty()) Sub(message.delivery)
            }
            if (!beside) Row(verticalAlignment = Alignment.CenterVertically) {
                if (!user && message.text.isNotBlank()) IconButton({ context.copyValue(message.text) }) {
                    Icon(copyIcon, "Copy response", Modifier.size(17.dp), tint = colors.onSurfaceVariant)
                }
                if (showMenu) MessageMenu(chat, message)
                if (!user) MessageTime(message)
            }
        }
    }
}

@Composable private fun MessageTime(message: Message) {
    val context = LocalContext.current
    val time = message.timeMs ?: remember(message.turn) { message.approximateTime() } ?: return
    val label = remember(time, androidx.compose.ui.platform.LocalConfiguration.current) {
        val date = if (android.text.format.DateUtils.isToday(time)) 0 else
            android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_ABBREV_MONTH
        android.text.format.DateUtils.formatDateTime(context, time, android.text.format.DateUtils.FORMAT_SHOW_TIME or date)
    }
    val approximate = message.timeMs == null
    Text(if (approximate) "≈ $label" else label, Modifier.padding(horizontal = 6.dp).clearAndSetSemantics {
        contentDescription = if (approximate) "Turn started around $label" else "Message time $label"
    }, color = colors.onSurfaceVariant, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable private fun MessageMenu(chat: Chat, message: Message) {
    val context = LocalContext.current
    val state = chat.state
    var menu by remember { mutableStateOf(false) }
    Box {
        IconButton({ menu = true }, Modifier.size(48.dp)) {
            Icon(IconSet.MoreVert, "Message options", Modifier.size(19.dp), tint = colors.onSurfaceVariant)
        }
        PopupMenu(menu, { menu = false }) {
            if (message.text.isNotBlank()) MenuEntry("Copy Markdown", copyIcon) { context.copyValue(message.text); menu = false }
            if (message.text.isNotBlank()) MenuEntry("Open as document", fileIcon) {
                menu = false
                state.job {
                    val file = withContext(Dispatchers.IO) { state.vault.document(message.text, "message.md") }
                    state.show(file, chat.row.cwd + "/message.md", link = null)
                }
            }
            if (state.online && message.turn.isNotEmpty() && message.turn != chat.active)
                MenuEntry("Fork from here", branchIcon) { menu = false; chat.manage("fork", message.turn) }
        }
    }
}

private val sendArrow = ImageVector.Builder("Send", 24.dp, 24.dp, 24f, 24f).apply {
    path(stroke = SolidColor(Color.Black), strokeLineWidth = 2.1f,
        strokeLineCap = androidx.compose.ui.graphics.StrokeCap.Round,
        strokeLineJoin = androidx.compose.ui.graphics.StrokeJoin.Round) {
        moveTo(12f, 20f); verticalLineTo(4f)
        moveTo(5f, 11f); lineTo(12f, 4f); lineTo(19f, 11f)
    }
}.build()

@Composable private fun DraftPhoto(chat: Chat, asset: Asset, index: Int) {
    val file = remember(chat.state.vault, asset) { chat.state.vault.resolve(asset) }
    Box(Modifier.size(70.dp)) {
        val thumb = Modifier.align(Alignment.BottomStart).size(62.dp).clip(RoundedCornerShape(14.dp))
            .background(colors.surfaceContainerLow)
        if (file != null) {
            Picture(file, "Preview ${asset.name}", false, thumb.clickable(role = Role.Button,
                onClickLabel = "Open preview") { chat.state.show(asset) }, thumbnail = true)
        } else Box(thumb, contentAlignment = Alignment.Center) {
            Icon(photoIcon, "Missing ${asset.name}", tint = colors.onSurfaceVariant)
        }
        Box(Modifier.align(Alignment.TopEnd).size(34.dp).clip(CircleShape)
            .clickable(enabled = !chat.sending, role = Role.Button) { chat.removeFile(index) },
            contentAlignment = Alignment.Center) {
            Icon(IconSet.Close, "Remove ${asset.name}", Modifier.size(23.dp)
                .background(colors.surfaceContainerLow, CircleShape).border(1.dp, colors.outlineVariant, CircleShape)
                .padding(4.dp), tint = colors.onSurface)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable fun Composer(chat: Chat, browse: () -> Unit, options: () -> Unit, sheet: (String) -> Unit) {
    val state = chat.state
    val context = LocalContext.current
    LaunchedEffect(chat) { snapshotFlow { chat.editor.text }.collect { chat.syncDraft() } }
    DisposableEffect(chat) { onDispose { chat.syncDraft() } }
    var choosing by remember(chat.active, chat.row.active, chat.joined, chat.canSteerWithoutJoin) { mutableStateOf(false) }
    fun send(mode: String) {
        choosing = false
        chat.submit(mode)
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        if (it.isNotEmpty()) chat.state.app.pick(chat, it)
    }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) {
        if (it.isNotEmpty()) chat.state.app.pick(chat, it)
    }
    val running = chat.active.isNotEmpty() || chat.row.active
    val intent = when {
        chat.viewing && !chat.canQueue -> "Steer"
        chat.viewing && !chat.canSteerWithoutJoin -> "Queue"
        running -> state.defaultMode
        chat.viewing -> "Queue"
        else -> "Send"
    }
    var add by remember { mutableStateOf(false) }
    val ready = (chat.draft.isNotBlank() || chat.files.isNotEmpty()) && !chat.sending && chat.preparingImages == 0
    val canQueue = chat.canQueue
    val canSteer = chat.canSteer
    val available = when (intent) { "Queue" -> canQueue; "Steer" -> canSteer; else -> true }
    var focused by remember { mutableStateOf(false) }
    val outline by animateColorAsState(if (focused) colors.primary.copy(alpha = .74f) else colors.outlineVariant,
        tween(180), label = "Composer focus")
    val composerColor = lerp(colors.surfaceContainer, colors.primary, .075f)
    val controlColor = colors.surfaceContainerLow
    val sendColor by animateColorAsState(if (ready) colors.primary else controlColor,
        tween(150), label = "Send availability")
    Surface(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
        shape = RoundedCornerShape(25.dp), color = composerColor, contentColor = colors.onSurface,
        border = BorderStroke(1.dp, outline)) {
        Column(Modifier.padding(horizontal = 7.dp, vertical = 4.dp)) {
            AnimatedVisibility(chat.files.isNotEmpty(), enter = expandVertically(tween(160)) + fadeIn(tween(130)),
                exit = shrinkVertically(tween(140)) + fadeOut(tween(90))) {
                LazyRow(contentPadding = PaddingValues(horizontal = 6.dp, vertical = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    itemsIndexed(chat.files) { i, file ->
                        if (file.mime.startsWith("image/")) {
                            DraftPhoto(chat, file, i)
                            return@itemsIndexed
                        }
                        Surface({ chat.removeFile(i) }, enabled = !chat.sending, shape = RoundedCornerShape(12.dp),
                            color = controlColor, contentColor = colors.onSurface) {
                            Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp).clearAndSetSemantics {
                                contentDescription = "Remove ${file.name}"
                            }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                Icon(fileIcon, null, Modifier.size(17.dp), tint = colors.onSurfaceVariant)
                                Text(file.name, Modifier.widthIn(max = 165.dp), maxLines = 1, fontSize = 14.sp,
                                    overflow = TextOverflow.Ellipsis)
                                Icon(IconSet.Close, null, Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
            if (chat.preparingImages > 0) Sub("Preparing images…", Modifier.padding(horizontal = 10.dp))
            BasicTextField(chat.editor, Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }
                .contentReceiver { content ->
                    val images = mutableListOf<android.net.Uri>()
                    val remaining = content.consume { item ->
                        val uri = item.uri
                        if (uri?.scheme == "content" && !chat.sending) images.add(uri) else false
                    }
                    if (images.isNotEmpty()) state.app.pasteImages(chat, images, content)
                    remaining // Let the text field insert any plain-text items normally.
                }
                .padding(start = 10.dp, end = 10.dp, top = 9.dp, bottom = 7.dp),
                textStyle = LocalTextStyle.current.copy(color = colors.onSurface, fontSize = 16.sp,
                    lineHeight = 23.sp, letterSpacing = 0.sp), enabled = !chat.sending,
                lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 3),
                cursorBrush = SolidColor(colors.primary), decorator = { inner ->
                    if (chat.draft.isEmpty()) Text(when {
                        state.demo -> "Write Markdown or add media…"
                        chat.canSteerWithoutJoin -> "Send without joining…"
                        chat.viewing -> "Queue a follow-up…"
                        chat.messages.isEmpty() -> "Ask Codex…"
                        else -> "Ask a follow-up…"
                    }, color = colors.onSurfaceVariant)
                    inner()
                })
            Line {
                Box {
                    IconButton({ add = true }, Modifier.drawBehind { drawCircle(controlColor, 19.dp.toPx()) },
                        enabled = !chat.sending) { Icon(IconSet.Add, "Add files and options", Modifier.size(22.dp)) }
                    PopupMenu(add, { add = false }) {
                        MenuEntry("Photos and videos", photoIcon) {
                            add = false; photoPicker.launch(androidx.activity.result.PickVisualMediaRequest())
                        }
                        MenuEntry("Paste images", copyIcon) {
                            add = false
                            val clip = try {
                                context.getSystemService(android.content.ClipboardManager::class.java).primaryClip
                            } catch (_: SecurityException) { null }
                            val uris = clip?.let { data ->
                                (0 until data.itemCount).mapNotNull { data.getItemAt(it).uri?.takeIf { u -> u.scheme == "content" } }
                            }.orEmpty()
                            state.app.pasteImages(chat, uris)
                        }
                        MenuEntry("Audio and files", fileIcon) { add = false; picker.launch(arrayOf("*/*")) }
                        MenuRule()
                        if (!state.demo) {
                            MenuEntry("Project files", folderIcon) { add = false; browse() }
                            MenuEntry("Manage goal", goalIcon) { add = false; sheet("Goal") }
                            MenuEntry("Message queue", queueIcon) { add = false; sheet("Queue") }
                            MenuRule()
                        }
                        MenuEntry("Send settings", IconSet.Settings) { add = false; options() }
                    }
                }
                if (state.demo) Sub("Local only", Modifier.weight(1f).padding(start = 9.dp))
                else if (chat.viewing) {
                    BoxWithConstraints(Modifier.weight(1f)) {
                        val compact = maxWidth < (if (chat.locked) 142.dp else 112.dp) * androidx.compose.ui.platform.LocalDensity.current.fontScale
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (chat.locked) Icon(IconSet.Lock, if (compact) chat.badge else null, Modifier.size(15.dp), colors.onSurfaceVariant)
                            if (!compact) Text(if (chat.locked) "Locked" else "Viewing", Modifier.padding(start = 5.dp)
                                .semantics { stateDescription = chat.badge }, fontSize = 13.sp, lineHeight = 17.sp,
                                color = colors.onSurfaceVariant, maxLines = 1)
                            TextButton({ sheet("Join") }, enabled = !chat.sending, contentPadding = PaddingValues(horizontal = 9.dp)) {
                                Text(if (chat.locked) "Retry join" else "Join")
                            }
                        }
                    }
                } else {
                    val full = chat.permission.contains("full", true) || chat.permission.contains("danger", true)
                    IconButton({ sheet("Model & permissions") }) {
                        Icon(if (full) IconSet.Warning else IconSet.Lock,
                            "Permissions · ${chat.permission.ifBlank { "Unknown" }}",
                            tint = if (full) colors.error else colors.onSurfaceVariant)
                    }
                    ModelControl(chat, Modifier.weight(1f)) { sheet("Model & permissions") }
                }
                if (chat.sending) {
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(23.dp).semantics { contentDescription = "Sending message" },
                            strokeWidth = 2.5.dp)
                    }
                } else if (chat.viewing && !chat.canSteerWithoutJoin) {
                    Button({ send("Queue") }, enabled = ready, contentPadding = PaddingValues(horizontal = 17.dp)) { Text("Queue") }
                } else if (chat.viewing) {
                    Box {
                        Row(Modifier.heightIn(min = 48.dp).padding(vertical = 4.dp)
                            .clip(CircleShape).background(sendColor), verticalAlignment = Alignment.CenterVertically) {
                            Text(intent, Modifier.combinedClickable(enabled = ready, role = Role.Button,
                                onClick = { send(intent) }, onLongClickLabel = "Choose how to send",
                                onLongClick = { choosing = true }).padding(start = 16.dp, end = 9.dp, top = 10.dp, bottom = 10.dp),
                                color = if (ready) colors.onPrimary else colors.onSurfaceVariant,
                                fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
                            VerticalDivider(Modifier.height(18.dp), color = if (ready) colors.onPrimary.copy(alpha = .4f) else colors.outlineVariant)
                            IconButton({ choosing = true }, Modifier.size(40.dp)) {
                                Icon(IconSet.ArrowDropDown, "Choose how to send", Modifier.size(20.dp),
                                    tint = if (ready) colors.onPrimary else colors.onSurfaceVariant)
                            }
                        }
                        PopupMenu(choosing, { choosing = false }) {
                            if (canQueue) MenuEntry("Queue", queueIcon, ready,
                                hint = "Wait for the current client") { send("Queue") }
                            MenuEntry("Steer without joining", sendArrow, ready,
                                hint = "Use the hook or wake an idle session") { send("Steer") }
                        }
                    }
                } else if (canSteer && !ready) {
                    FilledIconButton({ sheet("Interrupt") }, colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = colors.onSurface, contentColor = colors.surface)) {
                        Icon(stopIcon, "Stop active turn")
                    }
                } else Box {
                    val showMode = running && ready
                    Row(Modifier.heightIn(min = 48.dp).clip(CircleShape)
                        .combinedClickable(enabled = ready, role = Role.Button,
                            onLongClickLabel = if (running) "Choose Queue or Steer" else null,
                            onLongClick = if (running) ({ choosing = true }) else null,
                            onClick = { if (available) send(intent) else choosing = true })
                        .padding(4.dp).background(sendColor, CircleShape).animateContentSize(tween(145))
                        .heightIn(min = 40.dp).padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (showMode) Text(intent, Modifier.padding(start = 3.dp, end = 4.dp), fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold, color = colors.onPrimary)
                        Icon(if (showMode && !available) IconSet.ArrowDropDown else sendArrow, "$intent message",
                            Modifier.size(20.dp), tint = if (ready) colors.onPrimary else colors.onSurfaceVariant)
                    }
                    PopupMenu(choosing, { choosing = false }) {
                        MenuEntry("Queue after turn", queueIcon, canQueue,
                            hint = if (canQueue) "Wait for this turn to finish" else "Queue unavailable on this host") { send("Queue") }
                        MenuEntry("Steer current turn", sendArrow, canSteer,
                            hint = if (canSteer) "Send input now" else "No turn available to steer") { send("Steer") }
                    }
                }
            }
        }
    }
}

@Composable private fun ModelControl(chat: Chat, modifier: Modifier, open: () -> Unit) {
    val model = chat.model.ifBlank { "Model" }
    val effort = effortLabel(chat.effort.ifBlank { "Default" })
    BoxWithConstraints(modifier.clip(RoundedCornerShape(12.dp))
        .clickable(role = Role.Button, onClickLabel = "Model and permissions", onClick = open)
        .heightIn(min = 48.dp).padding(horizontal = 3.dp), contentAlignment = Alignment.CenterStart) {
        val compact = maxWidth < ((model.length + effort.length) * 7 + 32).dp * androidx.compose.ui.platform.LocalDensity.current.fontScale
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Column(Modifier.weight(1f, fill = false)) {
                Text(model, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontSize = 14.sp, lineHeight = 18.sp)
                if (compact) Text(effort, color = colors.onSurfaceVariant, fontSize = 12.sp, lineHeight = 16.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!compact) Text(effort, color = colors.onSurfaceVariant, fontSize = 13.sp, maxLines = 1)
            Icon(IconSet.ArrowDropDown, null, Modifier.size(18.dp))
        }
    }
}
