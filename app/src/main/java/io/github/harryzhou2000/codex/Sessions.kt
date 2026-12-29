package io.github.harryzhou2000.codex

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
                DropdownMenu(copy, { copy = false }) {
                    DropdownMenuItem({ Text("Copy phone URL") }, { context.copyValue(link); copy = false })
                    DropdownMenuItem({ Text("Copy original link") }, { context.copyValue(target.url.toString()); copy = false })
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
    this >= (1L shl 30) -> "%.2f GiB".format(this / 1073741824.0)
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
                    if (file.folder) navigate(file.path)
                    else state.link(android.net.Uri.encode(file.path, "/:"), root, force = state.online)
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
