package io.github.harryzhou2000.codex

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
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
    Column(Modifier.fillMaxSize().enterPage()) {
        Line(Modifier.padding(horizontal = 6.dp)) {
            Glyph(Icons.AutoMirrored.Filled.ArrowBack, "Close options") { close() }
            Title("Options")
        }
        HorizontalDivider()
        Column(Modifier.weight(1f).background(colors.surfaceContainerLowest)
            .verticalScroll(rememberScrollState(), overscrollEffect = rememberEdge())
            .padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (state != null && !state.demo) OptionGroup("Remote Codex account", IconSet.AccountCircle) {
                Sub(listOf(state.host.title, state.os).filter(String::isNotBlank).joinToString(" · "))
                val account = state.account
                if (!state.online || account == null) Sub("Connect to view account details")
                else {
                    Text(listOf(account.provider, account.plan).filter(String::isNotBlank).joinToString(" · "))
                    if (account.email.isNotBlank()) Sub(account.email)
                    if (account.workspace.isNotBlank()) Sub("Workspace · ${account.workspace}")
                }
            }
            if (state != null) OptionGroup("During a turn", queueIcon) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (mode in listOf("Queue", "Steer")) {
                        Action(mode, state.defaultMode == mode, choice = true) { state.chooseDefault(mode) }
                    }
                }
                Sub(if (state.defaultMode == "Queue") "Queue waits for the turn to finish. Hold Send to steer once."
                    else "Steer sends input now and may interrupt generation. Hold Send to queue once.")
                state.chat?.takeIf { it.joined }?.let { chat ->
                    LaunchedEffect(chat) { chat.readInterruptSetting() }
                    val status = when (chat.instantInterrupt) { true -> "On"; false -> "Off"; null -> "Unknown" }
                    Sub("Instant interrupt on host · $status")
                }
            }
            CacheSettings(app, state)
            OptionGroup("Appearance", IconSet.Settings) { AccentPicker(app) }
            OptionGroup("SSH device key", IconSet.Lock) {
                DeviceKeyInfo(app)
                Sub("Forgetting a remote keeps your key. Uninstalling the app removes it.")
            }
            if (state != null && !state.demo) {
                OptionGroup("Remote files", folderIcon) {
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
                }
                if (state.online) OptionGroup("Port forwarding", laptop) {
                    var url by remember { mutableStateOf("") }
                    Sub("Open a localhost page from this remote on your phone.")
                    Field(url, "http://localhost:3000/path") { url = it }
                    Button({ app.linkPrompt = url.trim(); close() },
                        enabled = runCatching { LocalUrl.parse(url) }.isSuccess) { Text("Forward port") }
                }
            }
            OptionGroup("About", IconSet.Info) {
                Text("Codex Remote · $version")
                Sub("An independent Android client for Codex. Uses SSH, SFTP and the app-server daemon. Not affiliated with OpenAI.")
                TextButton({ context.openUrl("https://github.com/harryzhou2000/codex-android") }) { Text("Source and documentation") }
            }
            if (state != null) OutlinedButton({ close(); app.stopRemote() }, enabled = app.transfer.isBlank()) {
                Text(if (state.demo) "Exit preview" else "Disconnect")
            }
        }
    }
}

@Composable private fun CacheSettings(app: Workspace, state: SessionState?) {
    val limit = app.cacheLimit
    val used by produceState<Long?>(null, state, app.cacheRevision) {
        value = withContext(Dispatchers.IO) { state?.vault?.bytes() }
    }
    var custom by remember { mutableStateOf(false) }
    OptionGroup("File cache", downloadIcon) {
        Sub((used?.let { "${it.pretty()} used of " } ?: "") + "${limit.pretty()} per remote account")
        if (used != null) LinearProgressIndicator(progress = { ((used ?: 0L).toFloat() / limit).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(), trackColor = colors.surfaceContainerHigh)
        Strip {
            for (gib in listOf(1L, 2L, 4L, 8L, 16L)) {
                Action("$gib GiB", limit == (gib shl 30), choice = true) { app.changeCacheLimit(gib shl 30) }
            }
        }
        OutlinedButton({ custom = true }) { Text("Custom size") }
        Sub("Older files are removed first. Offline files, open media and drafts can exceed the limit.")
    }
    if (custom) Panel("File cache limit", { custom = false }) {
        var value by remember { mutableStateOf((limit shr 20).toString()) }
        Field(value, "Size in MiB") { value = it.filter(Char::isDigit).take(7) }
        Sub("64 to 1,048,576 MiB · 4 GiB by default")
        Button({ app.changeCacheLimit(value.toLong() shl 20); custom = false },
            enabled = (value.toLongOrNull() ?: 0L) in 64L..1048576L) { Text("Apply") }
    }
}
