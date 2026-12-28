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

import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable fun WorkspaceScreen(state: SessionState) {
    val chat = state.chat
    var files by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    fun openFiles(row: ThreadRow?) {
        state.fileProject = row
        files = true
    }
    var options by remember { mutableStateOf(false) }
    var create by remember { mutableStateOf(false) }
    val context = LocalContext.current
    BackHandler { when {
        files -> { files = false; state.fileProject = null }
        chat != null -> state.pop()
        else -> state.app.disconnect()
    } }
    if (!state.online && state.connectionStatus.isNotBlank()) {
        var unlock by remember { mutableStateOf(false) }
        Line(Modifier.background(colors.surfaceContainer).padding(horizontal = 16.dp, vertical = 5.dp)) {
            if (state.reconnecting) CircularProgressIndicator(Modifier.padding(end = 10.dp).size(16.dp), strokeWidth = 2.dp)
            Text(state.connectionStatus, Modifier.weight(1f), fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (state.identityChanged) TextButton(state.app::disconnect) { Text("Hosts") }
            else if (!state.reconnecting) TextButton({
                if (state.needsPassphrase) unlock = true else state.reconnect(immediate = true)
            }) { Text("Reconnect") }
        }
        if (unlock) Panel("Unlock imported key", { unlock = false }) {
            var secret by remember { mutableStateOf("") }
            Field(secret, "Passphrase", secret = true) { secret = it }
            Button({ state.reconnect(secret.toByteArray(), immediate = true); unlock = false }) { Text("Reconnect") }
        }
    }
    state.forward?.let { (target, port) ->
        val link = target.forwarded(port)
        Line(Modifier.background(colors.primaryContainer).padding(start = 16.dp)) {
            Sub(link, Modifier.weight(1f).clickable { context.copyValue(link) })
            TextButton({ context.openUrl(link) }) { Text("Open") }
            TextButton({ context.copyValue(link) }) { Text("Copy URL") }
            Glyph(IconSet.Close, "Stop forwarding") { state.stopRelay() }
        }
    }
    if (files) Explorer(state, state.fileProject) { files = false; state.fileProject = null }
    else if (chat != null) key(chat.id) {
        Conversation(chat, { state.pop() }, { openFiles(chat.row) }, { options = true })
    } else {
        Column(Modifier.fillMaxSize()) {
            Line(Modifier.padding(horizontal = 8.dp)) {
                Glyph(IconSet.ArrowBack, "All hosts") { state.app.disconnect() }
                Column(Modifier.weight(1f)) {
                    Title(if (state.demo) "Sample workspace" else state.host.display)
                    Sub(if (state.online) "Connected · ${state.os}" else "Offline")
                }
                if (state.online) Glyph(IconSet.Refresh, "Refresh sessions") { state.refresh() }
                Glyph(IconSet.Settings, "Host options") { options = true }
            }
            Line(Modifier.padding(start = 18.dp, end = 12.dp, top = 12.dp)) {
                Text("Sessions", Modifier.weight(1f), fontSize = 28.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-.8).sp)
                if (state.online) Action("+  New", true) { create = true }
            }
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Search(state.search, if (state.contentSearch) "Search messages" else "Search sessions") { state.search = it }
                Spacer(Modifier.height(6.dp))
                Strip {
                    var orderMenu by remember { mutableStateOf(false) }
                    Box {
                        Action(state.order.label + " ▾") { orderMenu = true }
                        DropdownMenu(orderMenu, { orderMenu = false }) {
                            Order.entries.forEach { order ->
                                DropdownMenuItem({ Text(order.label) }, { state.order = order; orderMenu = false; state.refresh() })
                            }
                        }
                    }
                    if (state.online) {
                        Action("Archived", state.archived) { state.archived = !state.archived; state.refresh() }
                        if (state.experimental) Action("Full text", state.contentSearch) { state.contentSearch = !state.contentSearch; state.refresh() }
                        Action("Files") { openFiles(null) }
                    }
                }
            }
            LaunchedEffect(state.search) {
                if (state.search.isNotBlank()) delay(320)
                state.refresh()
            }
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            val collapsed = remember { mutableStateMapOf<String, Boolean>() }
            val ordered = when (state.order) {
                Order.Name -> state.rows.sortedBy { it.title.lowercase() }
                Order.Recent, Order.Updated -> state.rows.sortedByDescending { it.updated }
                Order.Oldest -> state.rows.sortedBy { it.created }
                Order.Created -> state.rows.sortedByDescending { it.created }
            }
            val groups = ordered.groupBy(state.projects::key)
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 28.dp)) {
                groups.forEach { (id, rows) ->
                    val project = state.project(rows.first())
                    item("project/$id") {
                        Line(Modifier.clickable { collapsed[id] = collapsed[id] != true }.padding(start = 15.dp, end = 20.dp, top = 14.dp, bottom = 9.dp)) {
                            Icon(if (collapsed[id] == true) IconSet.KeyboardArrowRight else IconSet.KeyboardArrowDown, "Toggle project", Modifier.size(20.dp))
                            Text(project, Modifier.weight(1f).padding(horizontal = 5.dp), color = colors.onSurfaceVariant, fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Sub(rows.size.toString())
                            if (state.online) TextButton({ openFiles(rows.first()) }) { Text("Files") }
                        }
                    }
                    if (collapsed[id] != true) items(rows, key = { it.id }) { row ->
                        Line(Modifier.clickable { state.enter(row) }.padding(horizontal = 24.dp, vertical = 11.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(row.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 16.sp)
                                val tag = when {
                                    state.locks[row.id] == true -> "Locked elsewhere"
                                    row.restricted -> "Input restricted"
                                    row.side -> "Side chat"
                                    row.parent.isNotBlank() -> "Subagent"
                                    else -> ""
                                }
                                if (tag.isNotBlank() || row.active) Sub(listOf(tag, row.status.takeIf { row.active }.orEmpty())
                                    .filter(String::isNotBlank).joinToString(" · "), color = colors.primary)
                            }
                            if (row.updated > 0) Sub(SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(row.updated * 1000)), Modifier.padding(start = 8.dp))
                        }
                    }
                }
                if (!state.busy && ordered.isEmpty()) item { Sub("No sessions here", Modifier.padding(24.dp)) }
                if (state.next.isNotEmpty() && !state.busy) item {
                    TextButton({ state.refresh(true) }, Modifier.fillMaxWidth()) { Text("Load more sessions") }
                }
            }
        }
    }
    if (options) Panel("Host options", { options = false }) {
        Sub(if (state.demo) "Offline sample" else "${state.host.display} · ${state.os}")
        if (!state.demo) {
            Text("Remote Codex account", fontWeight = FontWeight.SemiBold)
            val account = state.account
            if (!state.online || account == null) Sub("Connect to view account details")
            else {
                Text(listOf(account.provider, account.plan).filter { it.isNotBlank() }.joinToString(" · "))
                if (account.email.isNotBlank()) Sub(account.email)
                if (account.workspace.isNotBlank()) Sub("Workspace · ${account.workspace}")
            }
            HorizontalDivider()
        }
        Text("Send during a running turn", fontWeight = FontWeight.SemiBold)
        Line {
            listOf("Queue", "Steer").forEach { mode ->
                Action(mode, state.defaultMode == mode) { state.chooseDefault(mode) }
                Spacer(Modifier.width(8.dp))
            }
        }
        Sub("Hold Send to choose once. Queue waits for the turn to finish. Steer adds input now and may interrupt generation.")
        if (chat?.joined == true) {
            LaunchedEffect(chat) { chat.readInterruptSetting() }
            val status = when (chat.instantInterrupt) { true -> "On"; false -> "Off"; null -> "Unknown" }
            Sub("Instant interrupt · $status · controlled by the host")
        }
        AccentPicker(state.app)
        var size by remember { mutableLongStateOf(0L) }
        LaunchedEffect(Unit) { size = withContext(Dispatchers.IO) { state.vault.bytes() } }
        Sub("Media cache · ${size.pretty()} of 512 MiB")
        if (!state.demo) {
            Text("Readable folders", fontWeight = FontWeight.SemiBold)
            Sub(state.host.root.ifBlank { "Current project, session, uploads and generated images" })
            state.extraFolders.forEach { folder ->
                Line {
                    Sub(RemotePath.native(folder), Modifier.weight(1f))
                    TextButton({ state.forgetFolder(folder) }) { Text("Revoke") }
                }
            }
        }
        if (state.online) {
            var url by remember { mutableStateOf("") }
            Field(url, "http://localhost:3000/path") { url = it }
            Button({ state.app.linkPrompt = url.trim(); options = false }, enabled = runCatching { LocalUrl.parse(url) }.isSuccess) { Text("Forward port") }
        }
        OutlinedButton({ state.app.disconnect() }) { Text("Return to hosts") }
    }
    if (create) {
        var cwd by remember { mutableStateOf("") }
        var project by remember { mutableStateOf<Project?>(null) }
        var selecting by remember { mutableStateOf(false) }
        Panel("New session", { create = false }) {
            if (state.projects.all.isNotEmpty()) {
                Box {
                    OutlinedButton({ selecting = true }) {
                        Text(project?.name ?: "Choose project")
                        Icon(IconSet.ArrowDropDown, null)
                    }
                    DropdownMenu(selecting, { selecting = false }, Modifier.heightIn(max = 350.dp)) {
                        DropdownMenuItem({ Text("No project") }, { project = null; cwd = ""; selecting = false })
                        state.projects.all.forEach { entry ->
                            DropdownMenuItem({ Text(entry.name) }, {
                                project = entry
                                cwd = entry.roots.firstOrNull().orEmpty()
                                selecting = false
                            })
                        }
                    }
                }
                if ((project?.roots?.size ?: 0) > 1) Strip {
                    project?.roots?.forEach { path -> Action(path, path == cwd) { cwd = path } }
                }
            }
            Field(cwd, "Working directory (optional)") { cwd = it }
            Button({ state.create(cwd.trim(), project?.id.orEmpty()); create = false }) { Text("Start session") }
        }
    }
}

@Composable fun Search(value: String, label: String, edit: (String) -> Unit) {
    Line(Modifier.clip(CircleShape).background(colors.surfaceContainer).padding(horizontal = 16.dp).height(46.dp)) {
        Icon(IconSet.Search, null, Modifier.size(20.dp), colors.onSurfaceVariant)
        BasicTextField(value, edit, Modifier.weight(1f).padding(horizontal = 10.dp), singleLine = true,
            textStyle = LocalTextStyle.current.copy(color = colors.onSurface), cursorBrush = SolidColor(colors.primary),
            decorationBox = { inner -> if (value.isBlank()) Text(label, color = colors.onSurfaceVariant, fontSize = 15.sp); inner() })
        if (value.isNotBlank()) Glyph(IconSet.Clear, "Clear") { edit("") }
    }
}

fun Long.pretty() = when {
    this >= 1048576 -> "%.1f MiB".format(this / 1048576.0)
    this >= 1024 -> "${this / 1024} KiB"
    else -> "$this B"
}

@Composable fun Explorer(state: SessionState, project: ThreadRow?, close: () -> Unit) {
    val allowed = runCatching { RemotePath.absolute(state.host.root) }.getOrNull()?.takeUnless { it == "/" }
    val candidate = project?.let { state.projects.fileRoot(it) }
    val root = if (project == null) allowed else
        allowed?.let { state.projects.fileRoot(project, it) }
            ?: candidate?.takeIf { state.readable(it) }
    var current by remember(root) { mutableStateOf(root.orEmpty()) }
    fun navigate(path: String) {
        if (root != null && RemotePath.within(root, path)) {
            current = path
            if (state.online) state.browse(path)
        }
    }
    var query by remember(state.folder) { mutableStateOf("") }
    fun up() {
        if (current == root || current.isBlank()) close()
        else navigate(current.substringBeforeLast('/').let { if (it == root?.trimEnd('/')) root else it })
    }
    BackHandler { up() }
    LaunchedEffect(root, state.online) { navigate(current) }
    Column(Modifier.fillMaxSize()) {
        Line(Modifier.padding(horizontal = 6.dp)) {
            Glyph(IconSet.ArrowBack, "Up") { up() }
            Column(Modifier.weight(1f)) {
                Title(project?.let(state::project) ?: "Files")
                Sub(state.host.display)
            }
            if (root != null && current != root) Action("Root") { navigate(root) }
            if (root != null) Glyph(IconSet.Refresh, "Reload directory", state.online) { navigate(current) }
            Glyph(IconSet.Close, "Exit files", onClick = close)
        }
        if (root == null) {
            if (state.online && candidate != null) {
                Column(Modifier.padding(20.dp)) {
                    Sub(RemotePath.native(candidate))
                    Button({ state.requestFolder(candidate) }) { Text("Open project folder") }
                }
                return
            }
            Sub(if (allowed == null) "Set an absolute readable directory in the host profile to browse via SFTP."
                else "Project outside the readable directory. Check the host profile for ${project?.cwd}.", Modifier.padding(20.dp))
            return
        }
        Column(Modifier.padding(16.dp)) {
            Sub(RemotePath.native(current), Modifier.padding(bottom = 12.dp))
            Search(query, "Filter this directory") { query = it }
        }
        if (state.folder != current) return
        if (state.directoryBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(Modifier.fillMaxSize()) {
            items(state.entries.filter { it.path.cleanName().contains(query, true) }, key = { it.path }) { file ->
                Line(Modifier.clickable {
                    if (file.folder) navigate(file.path) else state.link(file.path, root, force = state.online)
                }.padding(horizontal = 18.dp, vertical = 12.dp)) {
                    Icon(if (file.folder) IconSet.KeyboardArrowRight else IconSet.List, null,
                        Modifier.size(20.dp), if (file.folder) colors.primary else colors.onSurfaceVariant)
                    Text(file.path.substringAfterLast('/'), Modifier.weight(1f).padding(horizontal = 10.dp),
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (!file.folder) Sub(file.size.pretty())
                }
            }
            if (state.entries.size == 5000) item { Sub("Showing the first 5,000 entries.") }
        }
    }
}
