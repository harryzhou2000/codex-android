package io.github.harryzhou2000.codex

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable fun WorkspaceScreen(state: SessionState, options: () -> Unit) {
    val chat = state.chat
    var files by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    fun openFiles(row: ThreadRow?) {
        state.fileProject = row
        files = true
    }
    val context = LocalContext.current
    BackHandler(enabled = files || chat != null || state.demo) { when {
        files -> { files = false; state.fileProject = null }
        chat != null -> state.pop()
        else -> state.app.disconnect()
    } }
    if (!state.online && state.connectionStatus.isNotBlank()) {
        var unlock by remember { mutableStateOf(false) }
        Line(Modifier.background(colors.surfaceContainer).padding(horizontal = 16.dp, vertical = 5.dp)) {
            if (state.reconnecting) CircularProgressIndicator(Modifier.padding(end = 10.dp).size(16.dp), strokeWidth = 2.dp)
            Text(state.connectionStatus, Modifier.weight(1f), fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (state.identityChanged) TextButton(state.app::stopRemote) { Text("Remotes") }
            else if (!state.reconnecting) TextButton({
                if (state.needsPassphrase) unlock = true else state.reconnect(immediate = true)
            }) { Text("Reconnect") }
        }
        if (unlock) Panel("Unlock imported key", { unlock = false }, secure = true) {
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
            Box {
                var copy by remember(link) { mutableStateOf(false) }
                TextButton({ copy = true }) { Text("Copy URL") }
                PopupMenu(copy, { copy = false }) {
                    MenuEntry("Copy phone URL", copyIcon) { context.copyValue(link); copy = false }
                    MenuEntry("Copy original link", copyIcon) { context.copyValue(target.url.toString()); copy = false }
                }
            }
            Glyph(IconSet.Close, "Stop forwarding") { state.stopRelay() }
        }
    }
    if (files) Explorer(state, state.fileProject) { files = false; state.fileProject = null }
    else if (chat != null) key(chat.id) {
        Conversation(chat, { state.pop() }, { openFiles(chat.row) }, options)
    } else SessionHome(state.app, state, options, ::openFiles)
}

@Composable fun Search(value: String, label: String, modifier: Modifier = Modifier, edit: (String) -> Unit) {
    Line(Modifier.clip(CircleShape).background(colors.surfaceContainer).padding(horizontal = 16.dp).height(46.dp)) {
        Icon(IconSet.Search, null, Modifier.size(20.dp), colors.onSurfaceVariant)
        BasicTextField(value, edit, modifier.weight(1f).padding(horizontal = 10.dp), singleLine = true,
            textStyle = LocalTextStyle.current.copy(color = colors.onSurface), cursorBrush = SolidColor(colors.primary),
            decorationBox = { inner -> if (value.isBlank()) Text(label, color = colors.onSurfaceVariant, fontSize = 15.sp); inner() })
        if (value.isNotEmpty()) Glyph(IconSet.Clear, "Clear search") { edit("") }
    }
}

fun Long.pretty() = when {
    this >= (1L shl 30) -> "%.2f GiB".format(this / 1073741824.0)
    this >= 1048576 -> "%.1f MiB".format(this / 1048576.0)
    this >= 1024 -> "${this / 1024} KiB"
    else -> "$this B"
}

@Composable fun Explorer(state: SessionState, project: ThreadRow?, close: () -> Unit) {
    val context = LocalContext.current
    var selected by rememberSaveable(state.host.id) { mutableStateOf<String?>(null) }
    val candidate = project?.let { state.projects.fileRoot(it) }
    val root = if (project == null) selected?.takeIf { it in state.locations } else
        candidate?.takeIf { state.readable(it) }
            ?: state.locations.firstNotNullOfOrNull { state.projects.fileRoot(project, it) }
    var current by rememberSaveable(root) { mutableStateOf(root.orEmpty()) }
    fun navigate(path: String) {
        if (root != null && RemotePath.within(root, path)) {
            val safe = runCatching { RemotePath.absolute(path) }.getOrElse {
                state.app.notice = "This folder name isn't supported over SFTP."
                return
            }
            current = safe
            if (state.online) state.browse(safe)
        }
    }
    var query by remember(current) { mutableStateOf("") }
    fun up() {
        when {
            root == null -> close()
            current != root -> navigate(RemotePath.parent(current))
            project == null -> selected = null
            else -> close()
        }
    }
    BackHandler { up() }
    LaunchedEffect(root, state.online) { navigate(current) }
    Column(Modifier.fillMaxSize().enterPage()) {
        Line(Modifier.background(colors.surfaceContainer).padding(horizontal = 6.dp, vertical = 6.dp)) {
            Glyph(Icons.AutoMirrored.Filled.ArrowBack, if (root == null || current == root) "Back" else "Parent folder") { up() }
            Column(Modifier.weight(1f)) {
                Title(project?.let(state::project) ?: "Files")
                Text(state.host.title, color = colors.onSurfaceVariant, fontSize = 13.sp, lineHeight = 18.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (root != null && current != root) Glyph(folderIcon, "Go to root folder", state.online) { navigate(root) }
            if (root != null) Glyph(IconSet.Refresh, "Reload directory", state.online) { navigate(current) }
            else if (project == null && state.host.readable.defaults)
                Glyph(IconSet.Refresh, "Refresh locations", state.online && !state.discovering) { state.refreshLocations() }
            Glyph(IconSet.Close, "Exit files", onClick = close)
        }
        if (project == null && root == null) {
            if (state.discovering) LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyColumn(Modifier.fillMaxSize(), overscrollEffect = rememberEdge(),
                contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Sub("Locations", Modifier.padding(horizontal = 6.dp, vertical = 4.dp)) }
                if (!state.online) item { Sub("Reconnect to browse remote files.") }
                if (state.locations.isEmpty() && !state.discovering) item {
                    Sub("Add a readable folder in Options → Remote files.")
                }
                items(state.locations, key = { it }) { path ->
                    Surface({ selected = path }, enabled = state.online, shape = RoundedCornerShape(16.dp),
                        color = colors.surfaceContainer, contentColor = colors.onSurface) {
                        Line(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                            Icon(folderIcon, null, Modifier.size(23.dp), colors.primary)
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                val name = when {
                                    RemotePath.isDrive(path) -> "Drive ${path[1]}"
                                    path == "/" -> "File system"
                                    path in state.host.readable.configured || path in state.extraFolders -> path.substringAfterLast('/')
                                    else -> "Home"
                                }
                                Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Sub(RemotePath.native(path))
                            }
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(18.dp), colors.onSurfaceVariant)
                        }
                    }
                }
            }
            return
        }
        if (root == null) {
            if (state.online && candidate != null) {
                Column(Modifier.padding(20.dp)) {
                    Sub(RemotePath.native(candidate))
                    Button({ state.requestFolder(candidate) }) { Text("Open project folder") }
                }
                return
            }
            Sub(when {
                !state.online -> "Reconnect to browse remote files."
                else -> "Check the project path and readable folders in Options."
            }, Modifier.padding(20.dp))
            return
        }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Line {
                Line(Modifier.weight(1f).clickable(onClickLabel = "Copy folder path") { context.copyValue(RemotePath.native(current)) }
                    .heightIn(min = 48.dp)) {
                    Sub(RemotePath.native(current), Modifier.weight(1f))
                    Icon(copyIcon, null, Modifier.padding(start = 8.dp).size(16.dp), colors.onSurfaceVariant)
                }
                Box {
                    var sorting by remember { mutableStateOf(false) }
                    TextButton({ sorting = true }) {
                        Text(state.fileOrder.label, fontSize = 13.sp)
                        Icon(IconSet.ArrowDropDown, "Sort files", Modifier.size(18.dp))
                    }
                    PopupMenu(sorting, { sorting = false }) {
                        FileOrder.entries.forEach { order ->
                            DropdownMenuItem({ Text(order.description) }, { state.sortFiles(order); sorting = false },
                                trailingIcon = { if (state.fileOrder == order) Icon(IconSet.Check, "Selected", tint = colors.primary) })
                        }
                    }
                }
            }
            Search(query, "Filter this folder") { query = it }
        }
        if (!state.online) Sub("Reconnect to browse folders. Cached files can still open.", Modifier.padding(horizontal = 20.dp))
        if (state.folder != current) return
        if (state.directoryBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
        val sorted = remember(state.entries, state.fileOrder) { state.fileOrder.sorted(state.entries) }
        val entries = remember(sorted, query) { sorted.filter { it.name.contains(query, true) } }
        val scroll = rememberLazyListState()
        LaunchedEffect(current, query, state.fileOrder) { scroll.scrollToItem(0) }
        LazyColumn(Modifier.fillMaxSize(), state = scroll, overscrollEffect = rememberEdge(),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
            if (entries.isEmpty() && !state.directoryBusy) item {
                Sub(if (query.isEmpty()) "This folder is empty." else "No matching files or folders.", Modifier.padding(16.dp))
            }
            items(entries, key = { it.path }) { file ->
                Line(Modifier.clip(RoundedCornerShape(12.dp)).clickable(enabled = !file.folder || state.online) {
                    if (file.folder) navigate(file.path)
                    else state.link(android.net.Uri.encode(file.path, "/:"), root, force = state.online)
                }.heightIn(min = 50.dp).padding(horizontal = 12.dp, vertical = 9.dp)) {
                    Icon(if (file.folder) folderIcon else fileIcon, if (file.folder) "Folder" else "File",
                        Modifier.size(20.dp), if (file.folder && state.online) colors.primary else colors.onSurfaceVariant)
                    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                        Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (file.modified > 0 && (state.fileOrder == FileOrder.Recent || state.fileOrder == FileOrder.Oldest)) {
                            Sub(android.text.format.DateUtils.formatDateTime(context, file.modified * 1000L,
                                android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_TIME or
                                    android.text.format.DateUtils.FORMAT_ABBREV_MONTH))
                        }
                    }
                    if (file.folder) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(18.dp), colors.onSurfaceVariant)
                    else Sub(file.size.pretty())
                }
            }
            if (state.entries.size == 5000) item { Sub("Showing the first 5,000 entries.") }
        }
    }
}
