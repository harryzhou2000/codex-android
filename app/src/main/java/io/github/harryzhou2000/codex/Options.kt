package io.github.harryzhou2000.codex

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable fun OptionsPage(app: Workspace, state: SessionState?, close: () -> Unit) {
    BackHandler { close() }
    val context = LocalContext.current
    val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
    Column(Modifier.fillMaxSize()) {
        Line(Modifier.padding(horizontal = 6.dp)) {
            Glyph(IconSet.ArrowBack, "Close options") { close() }
            Title("Options")
        }
        HorizontalDivider()
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            state?.let {
                if (!it.demo) {
                    Title(it.host.title)
                    Sub("${it.host.display} · ${it.os}")
                    Text("Remote Codex account", fontWeight = FontWeight.Medium)
                    val account = it.account
                    if (!it.online || account == null) Sub("Connect to view account details")
                    else {
                        Text(listOf(account.provider, account.plan).filter { value -> value.isNotBlank() }.joinToString(" · "))
                        if (account.email.isNotBlank()) Sub(account.email)
                        if (account.workspace.isNotBlank()) Sub("Workspace · ${account.workspace}")
                    }
                    HorizontalDivider()
                }
                Title("Send during a running turn")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Queue", "Steer").forEach { mode ->
                        Action(mode, state.defaultMode == mode) { state.chooseDefault(mode) }
                    }
                }
                Sub("Hold Send to choose once. Queue waits for the current turn. Steer adds input immediately and may interrupt generation.")
                state.chat?.takeIf { chat -> chat.joined }?.let { chat ->
                    LaunchedEffect(chat) { chat.readInterruptSetting() }
                    val status = when (chat.instantInterrupt) { true -> "On"; false -> "Off"; null -> "Unknown" }
                    Sub("Instant interrupt · $status · controlled by the host")
                }
                HorizontalDivider()
            }
            Title("File cache")
            var used by remember { mutableStateOf<Long?>(null) }
            val limit = app.cacheLimit
            LaunchedEffect(state, app.cacheRevision) {
                used = withContext(Dispatchers.IO) { state?.vault?.bytes() }
            }
            Text((used?.let { "${it.pretty()} used · " } ?: "") + "${limit.pretty()} per remote account")
            var custom by remember { mutableStateOf(false) }
            Strip {
                for (gib in listOf(1L, 2L, 4L, 8L, 16L)) {
                    Action("$gib GiB", limit == (gib shl 30)) { app.changeCacheLimit(gib shl 30) }
                }
            }
            OutlinedButton({ custom = true }) { Text("Custom size") }
            if (custom) Panel("File cache limit", { custom = false }) {
                var value by remember { mutableStateOf((limit shr 20).toString()) }
                Field(value, "Size in MiB") { value = it.filter(Char::isDigit).take(7) }
                Sub("64 to 1,048,576 MiB · 4 GiB by default")
                Button({ app.changeCacheLimit(value.toLong() shl 20); custom = false },
                    enabled = (value.toLongOrNull() ?: 0L) in 64L..1048576L) { Text("Apply") }
            }
            Sub("Reducing the limit removes older cached files. Pinned files, open media and drafts are protected and can exceed the limit.")
            HorizontalDivider()
            Title("Appearance")
            AccentPicker(app)
            HorizontalDivider()
            Title("SSH device key")
            DeviceKeyInfo(app)
            Sub("Forgetting a remote keeps the device key. Uninstalling the app removes it.")
            if (state != null && !state.demo) {
                HorizontalDivider()
                Title("Remote files")
                Text("Uploads", fontWeight = FontWeight.Medium)
                Sub(state.remote?.uploadDirectory?.takeIf { it.isNotBlank() }
                    ?: state.host.upload.ifBlank { "Remote Codex home / $UPLOAD_FOLDER" })
                Text("Readable folders", fontWeight = FontWeight.Medium)
                Sub(state.host.root.ifBlank { "Current project, session, uploads and generated images" })
                state.extraFolders.forEach { folder ->
                    Line {
                        Sub(RemotePath.native(folder), Modifier.weight(1f))
                        TextButton({ state.forgetFolder(folder) }) { Text("Revoke") }
                    }
                }
                if (state.online) {
                    HorizontalDivider()
                    Title("Port forwarding")
                    var url by remember { mutableStateOf("") }
                    Field(url, "http://localhost:3000/path") { url = it }
                    Button({ app.linkPrompt = url.trim(); close() },
                        enabled = runCatching { LocalUrl.parse(url) }.isSuccess) { Text("Forward port") }
                }
            }
            HorizontalDivider()
            Title("About")
            Text("Codex Remote · $version")
            Sub("An independent Android client for Codex. Uses SSH, SFTP and the app-server daemon. Not affiliated with OpenAI.")
            TextButton({ context.openUrl("https://github.com/harryzhou2000/codex-android") }) { Text("Source and documentation") }
            if (state != null) OutlinedButton({ close(); app.stopRemote() }, enabled = app.transfer.isBlank()) {
                Text(if (state.demo) "Exit preview" else "Disconnect")
            }
        }
    }
}
