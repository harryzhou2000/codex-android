package io.github.harryzhou2000.codex

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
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
    var menu by remember { mutableStateOf(false) }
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
    Column(Modifier.fillMaxSize()) {
        Line(Modifier.padding(horizontal = 4.dp)) {
            Glyph(IconSet.ArrowBack, "Back", onClick = back)
            Column(Modifier.weight(1f).clickable { panel = "Details" }.padding(vertical = 6.dp)) {
                Text(chat.row.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (state.demo) "Local preview" else "${state.host.address}  /  ${state.project(chat.row)}",
                    fontSize = 12.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant)
            }
            if (!state.demo) Glyph(IconSet.List, "Related chats") { panel = "Related chats" }
            Box {
                Glyph(IconSet.MoreVert, "Thread menu") { menu = true }
                DropdownMenu(menu, { menu = false }, offset = DpOffset(0.dp, 4.dp)) {
                    val items = buildList {
                        add("Details")
                        if (!state.demo) {
                            add("Model & permissions")
                            if (chat.writable && chat.active.isNotBlank()) add("Interrupt")
                            add("Goal")
                            add("Queue")
                            if (state.online) {
                                add("Refresh")
                                add("Files")
                                add("Rename")
                                add("Fork")
                                add(if (state.archived) "Restore" else "Archive")
                                if (chat.joined) add("Leave session")
                            }
                        }
                        add("Options")
                    }
                    items.forEach { label -> DropdownMenuItem({ Text(label) }, {
                        menu = false
                        when (label) {
                            "Options" -> options()
                            "Refresh" -> chat.refresh()
                            "Files" -> browse()
                            "Leave session" -> chat.detach()
                            else -> panel = label
                        }
                    }) }
                }
            }
        }
        if (!state.demo) {
            Strip {
                Spacer(Modifier.width(6.dp))
                Action(chat.id.takeLast(8)) { panel = "Details" }
                Action(chat.usage?.label ?: "Context —") { panel = "Details" }
                Action("Goal", chat.goal != null) { panel = "Goal" }
                Action("Queue · ${chat.queue.size}") { panel = "Queue" }
                Spacer(Modifier.width(6.dp))
            }
        }
        HorizontalDivider()
        if (chat.loading && !chat.following) LinearProgressIndicator(Modifier.fillMaxWidth())
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (!chat.loading && chat.messages.isEmpty()) Text("What should we work on?", Modifier.align(Alignment.Center),
                fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            LazyColumn(Modifier.fillMaxSize(), state = list, reverseLayout = true,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(13.dp, Alignment.Top)) {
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
        chat.activity?.let { label ->
            Text(label, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                color = colors.onSurfaceVariant, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
        if (chat.writable || chat.queueOnly) Composer(chat, browse, options) { panel = it }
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
    val failed = group.count { it.delivery in setOf("failed", "declined", "cancelled") }
    val running = group.any { it.delivery == "inProgress" }
    val counts = group.groupingBy { it.role }.eachCount()
    val description = counts.entries.joinToString(" · ") { (kind, count) ->
        val label = when (kind) {
            "changes" -> "edit"
            "image" -> "image"
            "agents" -> "agent"
            "summary" -> "summary"
            "search" -> "search"
            "command" -> "command"
            else -> "tool"
        }
        val plural = when {
            count == 1 -> label
            label == "summary" -> "summaries"
            label == "search" -> "searches"
            else -> label + "s"
        }
        "$count $plural"
    }
    Line(Modifier.clip(RoundedCornerShape(12.dp)).clickable {
        chat.expandedActions = if (expanded) chat.expandedActions - group.map { it.timelineKey }.toSet()
            else chat.expandedActions + group.last().timelineKey
    }.padding(vertical = 10.dp)) {
        Disclosure(expanded, if (expanded) "Collapse actions" else "Expand actions")
        Text("${group.size} actions", fontSize = 14.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 6.dp))
        Text(description, Modifier.weight(1f), fontSize = 13.sp, maxLines = 1,
            overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant)
        if (failed > 0) Text("$failed failed", color = colors.error, fontSize = 13.sp)
        if (running) CircularProgressIndicator(Modifier.padding(start = 6.dp).size(14.dp), strokeWidth = 2.dp)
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
    var menu by remember { mutableStateOf(false) }
    val first = message.parts.firstOrNull()
    if (action) {
        Column {
            Line(Modifier.clip(RoundedCornerShape(10.dp)).clickable {
                expanded = !expanded
                if (expanded) chat.expand(message)
            }.padding(vertical = 9.dp)) {
                Disclosure(expanded, if (expanded) "Collapse action" else "Expand action")
                val label = when (message.role) {
                    "image" -> "View image · ${first?.ref?.cleanName().orEmpty()}"
                    "command" -> "Ran  ${message.text}"
                    "tool" -> "Used  ${message.text}"
                    "agents" -> "Agent · ${message.text}"
                    "search" -> "Searched · ${message.text}"
                    else -> message.text
                }
                Text(label, Modifier.weight(1f).padding(horizontal = 5.dp), color = colors.onSurfaceVariant,
                    fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (message.delivery.isNotBlank()) Sub(message.delivery)
            }
            AnimatedVisibility(expanded,
                enter = fadeIn(tween(150)) + expandVertically(tween(180), expandFrom = Alignment.Top),
                exit = fadeOut(tween(100)) + shrinkVertically(tween(150), shrinkTowards = Alignment.Top)) {
                Column {
                    if (message.role == "agents" || message.role == "changes") message.links.forEach { ref ->
                        TextButton({
                            if (message.role == "agents") state.enterId(ref)
                            else state.link(ref, chat.row.cwd, chat.id, force = state.online)
                        }) { Text(ref, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                    }
                    if (message.detail.isNotBlank()) {
                        Surface(color = colors.surfaceContainer, shape = RoundedCornerShape(12.dp)) {
                            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                                SelectionContainer {
                                    val text = if (message.role == "changes") androidx.compose.ui.text.buildAnnotatedString {
                                        message.detail.lineSequence().take(4000).forEach { line ->
                                            val start = length
                                            appendLine(line)
                                            if (line.startsWith("+") || line.startsWith("-")) addStyle(
                                                androidx.compose.ui.text.SpanStyle(color = if (line.startsWith("+")) Color(0xff209764) else Color(0xffd85850)), start, length)
                                        }
                                    } else androidx.compose.ui.text.AnnotatedString(message.detail.take(64000))
                                    Text(text, Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                                        fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp)
                                }
                                TextButton({ context.copyValue(message.detail) }) { Text("Copy details") }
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
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (user) Arrangement.End else Arrangement.Start) {
        Column(Modifier.fillMaxWidth(if (user) .90f else 1f),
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
            Row(Modifier.align(if (user) Alignment.End else Alignment.Start)) {
                if (!user && message.text.isNotBlank()) Icon(copyIcon, "Copy response",
                    Modifier.size(30.dp).clip(CircleShape).clickable { context.copyValue(message.text) }.padding(7.dp),
                    tint = colors.onSurfaceVariant)
                Box {
                    Icon(IconSet.MoreVert, "Message options", Modifier.size(30.dp).clip(CircleShape)
                        .clickable { menu = true }.padding(6.dp), tint = colors.onSurfaceVariant)
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("Copy Markdown") }, { context.copyValue(message.text); menu = false })
                        if (message.text.isNotEmpty()) DropdownMenuItem({ Text("Open as document") }, {
                            menu = false
                            state.job {
                                val file = withContext(Dispatchers.IO) { state.vault.document(message.text, "message.md") }
                                state.show(file, chat.row.cwd + "/message.md", link = null)
                            }
                        })
                        if (state.online && message.turn.isNotEmpty() && message.turn != chat.active)
                            DropdownMenuItem({ Text("Fork through this turn") }, { menu = false; chat.manage("fork", message.turn) })
                    }
                }
            }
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

@OptIn(ExperimentalFoundationApi::class)
@Composable fun Composer(chat: Chat, browse: () -> Unit, options: () -> Unit, sheet: (String) -> Unit) {
    val state = chat.state
    var confirm by remember { mutableStateOf<Pair<String, String>?>(null) }
    var choosing by remember(chat.active, chat.row.active) { mutableStateOf(false) }
    fun send(mode: String) {
        choosing = false
        if (!state.demo && chat.files.isNotEmpty()) confirm = mode to chat.active
        else chat.submit(mode)
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        if (it.isNotEmpty()) chat.state.app.pick(chat, it)
    }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) {
        if (it.isNotEmpty()) chat.state.app.pick(chat, it)
    }
    val running = chat.active.isNotEmpty() || chat.row.active
    val intent = if (chat.queueOnly) "Queue" else if (running) state.defaultMode else "Send"
    var add by remember { mutableStateOf(false) }
    val ready = (chat.draft.isNotBlank() || chat.files.isNotEmpty()) && !chat.sending
    val canQueue = chat.canQueue
    val canSteer = chat.writable && chat.active.isNotBlank()
    val available = when (intent) { "Queue" -> canQueue; "Steer" -> canSteer; else -> true }
    var focused by remember { mutableStateOf(false) }
    val divider by animateColorAsState(if (focused) colors.primary.copy(alpha = .48f) else colors.outlineVariant,
        tween(180), label = "Composer focus")
    val sendColor by animateColorAsState(if (ready) colors.primary else colors.surfaceContainer,
        tween(150), label = "Send availability")
    val controlColor = colors.surfaceContainer
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(bottom = 7.dp)) {
        HorizontalDivider(Modifier.padding(horizontal = 5.dp), color = divider)
        Column(Modifier.padding(top = 3.dp)) {
            AnimatedVisibility(chat.files.isNotEmpty(), enter = expandVertically(tween(160)) + fadeIn(tween(130)),
                exit = shrinkVertically(tween(140)) + fadeOut(tween(90))) {
                Strip {
                    chat.files.forEachIndexed { i, file ->
                        Action("${file.name.take(20)}  ×", enabled = !chat.sending) { chat.removeFile(i) }
                    }
                }
            }
            BasicTextField(chat.draft, { chat.draft = it }, Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }
                .padding(horizontal = 6.dp, vertical = 10.dp),
                textStyle = LocalTextStyle.current.copy(color = colors.onSurface, fontSize = 16.sp,
                    lineHeight = 24.sp, letterSpacing = 0.sp), enabled = !chat.sending, maxLines = 6,
                cursorBrush = SolidColor(colors.primary), decorationBox = { inner ->
                    if (chat.draft.isEmpty()) Text(if (chat.state.demo) "Write Markdown or add media…" else if (chat.queueOnly) "Queue a follow-up…" else "Ask a follow-up…", color = colors.onSurfaceVariant)
                    inner()
                })
            Line {
                Box {
                    IconButton({ add = true }, Modifier.drawBehind { drawCircle(controlColor, 19.dp.toPx()) },
                        enabled = !chat.sending) { Icon(IconSet.Add, "Add files and options", Modifier.size(22.dp)) }
                    DropdownMenu(add, { add = false }) {
                        DropdownMenuItem({ Text("Photos and videos") }, {
                            add = false; photoPicker.launch(androidx.activity.result.PickVisualMediaRequest())
                        })
                        DropdownMenuItem({ Text("Audio and files") }, { add = false; picker.launch(arrayOf("*/*")) })
                        HorizontalDivider()
                        if (!state.demo) {
                            DropdownMenuItem({ Text("Explore files") }, { add = false; browse() })
                            DropdownMenuItem({ Text("Manage goal") }, { add = false; sheet("Goal") })
                            DropdownMenuItem({ Text("View queue") }, { add = false; sheet("Queue") })
                        }
                        DropdownMenuItem({ Text("Send settings") }, { add = false; options() })
                    }
                }
                if (state.demo) Sub("Local only", Modifier.weight(1f).padding(start = 9.dp))
                else if (chat.queueOnly) {
                    Column(Modifier.weight(1f)) {
                        Sub(if (chat.locked) "Locked elsewhere" else "Queue only")
                        Text(if (chat.locked) "Retry join" else "Join", color = colors.primary,
                            modifier = Modifier.clickable(enabled = !chat.sending) { sheet("Join") }.padding(vertical = 4.dp))
                    }
                } else {
                    val full = chat.permission.contains("full", true) || chat.permission.contains("danger", true)
                    IconButton({ sheet("Model & permissions") }) {
                        Icon(if (full) IconSet.Warning else IconSet.Lock,
                            "Permissions · ${chat.permission.ifBlank { "Unknown" }}",
                            tint = if (full) colors.error else colors.onSurfaceVariant)
                    }
                    Row(Modifier.weight(1f).clip(CircleShape).clickable { sheet("Model & permissions") }
                        .padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(chat.model.ifBlank { "Model" }, Modifier.weight(1f, fill = false),
                            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                        Text("  " + chat.effort.ifBlank { "Default" }.replaceFirstChar { it.uppercase() },
                            color = colors.onSurfaceVariant, fontSize = 13.sp, maxLines = 1)
                        Icon(IconSet.ArrowDropDown, null, Modifier.size(18.dp))
                    }
                }
                if (chat.queueOnly) {
                    Button({ send("Queue") }, enabled = ready) { Text("Queue") }
                } else if (canSteer && !ready && !chat.sending) {
                    FilledIconButton({ sheet("Interrupt") }) { Icon(IconSet.Clear, "Stop active turn") }
                } else Box {
                    Box(Modifier.size(46.dp).clip(CircleShape)
                        .drawBehind { drawCircle(sendColor, 20.dp.toPx()) }
                        .combinedClickable(enabled = ready, role = androidx.compose.ui.semantics.Role.Button,
                            onLongClickLabel = if (running) "Choose Queue or Steer" else null,
                            onLongClick = if (running) ({ choosing = true }) else null,
                            onClick = { if (available) send(intent) else choosing = true }),
                        contentAlignment = Alignment.Center) {
                        Icon(sendArrow, "$intent message",
                            tint = if (ready) colors.onPrimary else colors.onSurfaceVariant)
                    }
                    DropdownMenu(choosing, { choosing = false }) {
                        DropdownMenuItem({ Text("Queue after turn") }, { send("Queue") }, enabled = canQueue)
                        DropdownMenuItem({ Text("Steer current turn") }, { send("Steer") }, enabled = canSteer)
                    }
                }
            }
        }
    }
    confirm?.let { (requested, target) ->
        val detail = chat.files.joinToString("\n") {
            val kind = it.mime.substringBefore('/')
            val direct = kind in listOf("image", "audio") && kind in chat.capabilities
            it.name + " · " + if (direct) "Model input" else "Host file link only"
        }
        val linked = if (chat.files.any { it.mime == "text/html" || it.mime == "text/markdown" })
            "\n\nSelect sibling files together to preserve relative links. Filenames will be kept." else ""
        Confirm("Upload and ${requested.lowercase()}?", "${chat.state.host.display}\n${chat.row.title}\n\n$detail$linked\n\nFiles stay in ${state.remote?.uploadDirectory ?: state.host.upload}. File links do not send the media as model input.", "Continue", { confirm = null }) {
            confirm = null
            if (target == chat.active) chat.submit(requested)
            else chat.state.app.notice = "Turn changed. Review the draft."
        }
    }
}
