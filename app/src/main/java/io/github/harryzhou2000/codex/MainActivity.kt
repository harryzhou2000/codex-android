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
import androidx.compose.ui.graphics.toArgb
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

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import java.util.UUID

class MainActivity : ComponentActivity() {
    private val workspace by viewModels<Workspace>()
    private val lockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    if (workspace.pending) workspace.disconnect() else workspace.session?.screenOff()
                }
                Intent.ACTION_USER_PRESENT -> workspace.session?.unlocked()
            }
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        registerReceiver(lockReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_USER_PRESENT) })
        setContent { RemoteApp(workspace) }
    }
    override fun onResume() {
        super.onResume()
        if (!getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked) workspace.session?.unlocked()
    }
    override fun onStop() {
        workspace.session?.flushDrafts()
        super.onStop()
    }
    override fun onDestroy() {
        unregisterReceiver(lockReceiver)
        super.onDestroy()
    }
}

val colors @Composable get() = MaterialTheme.colorScheme
val shape = RoundedCornerShape(18.dp)
val tones = listOf(0xff12745b, 0xff245fbe, 0xff7a4cb1, 0xffb04133, 0xff815619)
val IconSet = Icons.Filled
fun Context.copyValue(value: String) {
    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Codex Remote", value))
    Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
}
fun Context.openUrl(link: String) {
    val uri = Uri.parse(link)
    if (uri.scheme in listOf("http", "https")) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)) }
            .onFailure { copyValue(link) }
    }
}

@Composable fun Glyph(vector: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick, enabled = enabled) { Icon(vector, label, Modifier.size(22.dp)) }
}
@Composable fun Sub(text: String, modifier: Modifier = Modifier, color: Color = colors.onSurfaceVariant) {
    Text(text, modifier, color, fontSize = 13.sp, lineHeight = 18.sp)
}
@Composable fun Title(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
}
@Composable fun Line(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, content = content)
}
@Composable fun Action(label: String, selected: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Surface(onClick, enabled = enabled, shape = CircleShape,
        color = if (selected) colors.primary else colors.surfaceContainer,
        contentColor = when { !enabled -> colors.onSurfaceVariant.copy(alpha = .5f); selected -> colors.onPrimary; else -> colors.onSurface }) {
        Text(label, Modifier.padding(horizontal = 14.dp, vertical = 9.dp), fontSize = 13.sp,
            lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
    }
}
@Composable fun Strip(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically, content = content)
}
@Composable fun Field(value: String, label: String, secret: Boolean = false, lines: Int = 1, edit: (String) -> Unit) {
    OutlinedTextField(value, edit, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = lines == 1,
        maxLines = lines, shape = RoundedCornerShape(13.dp),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None)
}
@Composable fun Panel(title: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.imePadding().padding(14.dp).widthIn(max = 540.dp).fillMaxWidth().heightIn(max = 720.dp),
            shape = RoundedCornerShape(24.dp), color = colors.surface) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
                Line { Title(title, Modifier.weight(1f)); Glyph(IconSet.Close, "Close", onClick = close) }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
            }
        }
    }
}

@Composable fun Confirm(title: String, message: String, label: String, close: () -> Unit, accept: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text(title) }, text = {
        Text(message, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(accept) { Text(label) } },
        dismissButton = { TextButton(close) { Text("Cancel") } })
}

@Composable fun RemoteApp(app: Workspace) {
    val dark = isSystemInDarkTheme()
    val tint = if (app.accent < 0) Color(app.accent) else Color(tones.getOrElse(app.accent) { tones.first() })
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val bg = if (dark) Color(0xff171717) else Color.White
    val fg = if (dark) Color(0xffeeeeee) else Color(0xff1e1f21)
    val muted = if (dark) Color(0xffb4b4b4) else Color(0xff67696e)
    val panel = if (dark) Color(0xff272729) else Color(0xfff3f4f5)
    var primary = tint
    repeat(5) {
        val contrast = androidx.core.graphics.ColorUtils.calculateContrast(
            primary.toArgb(), bg.toArgb())
        if (contrast < 4.5) primary = androidx.compose.ui.graphics.lerp(primary, fg, .22f)
    }
    val context = LocalContext.current
    MaterialTheme(colorScheme = base.copy(background = bg, surface = bg, surfaceContainer = panel,
        surfaceContainerHigh = panel, surfaceVariant = panel, onSurface = fg, onBackground = fg, onSurfaceVariant = muted,
        outline = muted.copy(alpha = .55f), outlineVariant = muted.copy(alpha = .17f), primary = primary,
        secondary = primary, onPrimary = bg, surfaceTint = primary, primaryContainer = primary.copy(alpha = .12f))) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().imePadding()) {
                if (app.pending) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (app.transfer.isNotBlank()) Line(Modifier.padding(horizontal = 16.dp)) {
                    Sub(app.transfer, Modifier.weight(1f))
                    TextButton(app::cancelTransfer) { Text("Cancel") }
                }
                val session = app.session
                if (session == null) HostList(app) else key(session) {
                    WorkspaceScreen(session)
                    session.download?.let { DownloadFile(session, it) }
                    app.viewer?.let { Viewer(session, it) }
                    session.folderRequest?.let { request ->
                        Confirm("Read host folder?",
                            "${session.host.display}\n${RemotePath.native(request.path)}\n\nRemember this folder and its subfolders for this host and account. Revoke access in Host options. Cached files remain available.",
                            "Allow folder", session::dismissFolder, request.accept)
                    }
                }
            }
            app.pinCheck?.let { (host, check) ->
                var passphrase by remember { mutableStateOf("") }
                var unlock by remember { mutableStateOf(false) }
                if (unlock) Panel("Unlock imported key", { app.pinCheck = null }) {
                    Field(passphrase, "Passphrase", secret = true) { passphrase = it }
                    Button({
                        app.open(host.copy(fingerprint = check.actual), passphrase.toByteArray())
                        passphrase = ""
                    }) { Text("Connect") }
                } else
                Confirm(if (check.changed) "Host key changed" else "Verify host key",
                    "${host.display}:${host.port}\n\n${check.actual}\n\nCompare with the host administrator’s fingerprint before trusting." +
                        if (check.changed) "\n\nPrevious pin\n${host.fingerprint}\n\nThe connection was refused. Re-enroll only after verifying the new identity." else "",
                    if (check.changed) "Dismiss" else "Trust and connect", { app.pinCheck = null }) {
                    when {
                        check.changed -> app.pinCheck = null
                        host.imported -> unlock = true
                        else -> app.open(host.copy(fingerprint = check.actual))
                    }
                }
            }
            if (app.linkPrompt.isNotEmpty()) Confirm("Forward host port?",
                "${app.session?.host?.display}\n${app.linkPrompt}\n\nOther phone apps can use this loopback port until you stop it, switch off the screen or disconnect. It expires after 10 minutes. HTTPS may require the original hostname.",
                "Forward", { app.linkPrompt = "" }) { app.session?.relay(app.linkPrompt); app.linkPrompt = "" }
            if (app.external.isNotEmpty()) Confirm("Open in browser?", app.external, "Open", { app.external = "" }) {
                context.openUrl(app.external)
                app.external = ""
            }
            if (app.notice.isNotBlank()) AlertDialog(onDismissRequest = { app.notice = "" },
                text = { Text(app.notice) }, confirmButton = { TextButton({ app.notice = "" }) { Text("OK") } })
        }
    }
}

@Composable fun AccentPicker(app: Workspace) {
    var custom by remember { mutableStateOf(false) }
    var value by remember { mutableStateOf("") }
    Sub("Accent color")
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        tones.forEachIndexed { i, tone ->
            Box(Modifier.size(38.dp).clip(CircleShape).background(Color(tone)).clickable { app.chooseColor(i) },
                contentAlignment = Alignment.Center) {
                if (app.accent == i) Icon(IconSet.Check, "Selected", tint = Color.White)
            }
        }
        Box(Modifier.size(38.dp).clip(CircleShape).background(if (app.accent < 0) colors.primary else colors.surfaceContainer)
            .clickable { custom = true }, contentAlignment = Alignment.Center) {
            Icon(IconSet.Add, "Custom color", tint = if (app.accent < 0) colors.onPrimary else colors.onSurface)
        }
    }
    if (custom) Panel("Custom accent", { custom = false }) {
        Field(value, "Hex color e.g. #2864DC") { value = it.trim() }
        Sub("Adjusted for readable contrast in light and dark mode.")
        val hex = value.removePrefix("#")
        Button({ app.chooseColor(0xff000000.toInt() or hex.toInt(16)); custom = false },
            enabled = hex.matches(Regex("[A-Fa-f0-9]{6}"))) { Text("Apply color") }
    }
}

@Composable fun HostList(app: Workspace) {
    var edit by remember { mutableStateOf<Host?>(null) }
    var remove by remember { mutableStateOf<Host?>(null) }
    var password by remember { mutableStateOf<Host?>(null) }
    fun newHost() { edit = Host(UUID.randomUUID().toString(), "", 22, "", "") }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(22.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Spacer(Modifier.height(18.dp))
            Surface(shape = shape, color = colors.primary, contentColor = colors.onPrimary) {
                Text(">_", Modifier.padding(horizontal = 14.dp, vertical = 10.dp), fontFamily = FontFamily.Monospace,
                    fontSize = 23.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(24.dp))
            Text("Codex Remote", fontSize = 30.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-1).sp)
            Spacer(Modifier.height(6.dp))
            Text("Connect to your Codex sessions over SSH.", color = colors.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
        }
        items(app.hosts, key = { it.id }) { h ->
            Surface(shape = shape, color = colors.surfaceContainer) {
                Column(Modifier.padding(14.dp)) {
                    Line {
                        Title(h.display, Modifier.weight(1f))
                        Glyph(IconSet.Edit, "Edit host") { edit = h }
                        Glyph(IconSet.Delete, "Forget host") { remove = h }
                    }
                    Strip {
                        Action("Connect", true, !app.pending) { if (h.imported) password = h else app.open(h) }
                        Action("Offline", enabled = !app.pending) { app.open(h, offline = true) }
                    }
                }
            }
        }
        item {
            Button(::newHost, Modifier.fillMaxWidth().height(52.dp), enabled = !app.pending) {
                Icon(IconSet.Add, null); Spacer(Modifier.width(6.dp)); Text("Add SSH host")
            }
            Spacer(Modifier.height(12.dp))
            OutlinedButton(app::sample, Modifier.fillMaxWidth().height(52.dp), enabled = !app.pending) { Text("Try the offline reader") }
            if (app.pending) TextButton(app::disconnect) { Text("Cancel connection") }
        }
        item {
            Spacer(Modifier.height(12.dp))
            HorizontalDivider()
            Spacer(Modifier.height(24.dp))
            AccentPicker(app)
            Spacer(Modifier.height(28.dp))
            Sub("Requires an SSH account and a running Codex app-server daemon. Host keys are pinned on this device.")
        }
    }
    edit?.let { h -> HostForm(app, h) { edit = null } }
    remove?.let { h -> Confirm("Forget ${h.address}?", "Remove the key, offline files and history from this device. Remove the public key from the host separately.", "Forget", { remove = null }) {
        app.forget(h); remove = null
    } }
    password?.let { h ->
        var secret by remember { mutableStateOf("") }
        Panel("Unlock imported key", { password = null }) {
            Field(secret, "Passphrase", secret = true) { secret = it }
            Button({ app.open(h, secret.toByteArray()); secret = ""; password = null }) { Text("Connect") }
        }
    }
}

@Composable fun HostForm(app: Workspace, original: Host, close: () -> Unit) {
    var address by remember { mutableStateOf(original.address) }
    var user by remember { mutableStateOf(original.user) }
    var port by remember { mutableStateOf(original.port.toString()) }
    var read by remember { mutableStateOf(original.root) }
    var upload by remember { mutableStateOf(original.upload) }
    var command by remember { mutableStateOf(original.launcher) }
    var imported by remember { mutableStateOf(original.imported) }
    var secret by remember { mutableStateOf("") }
    var reset by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { app.importKey(original.id, it) { imported = true } }
    }
    LaunchedEffect(original.id) { app.publicKey(original.id) }
    Panel("SSH connection", close) {
        Field(address, "Host or IP") { address = it.trim() }
        Field(port, "Port") { port = it.filter(Char::isDigit) }
        Field(user, "Username") { user = it }
        Sub("Authentication")
        Strip {
            Action("Device key", !imported) { imported = false }
            Action("Import key", imported) { picker.launch(arrayOf("*/*")) }
        }
        if (imported) {
            Field(secret, "Key passphrase (never saved)", secret = true) { secret = it }
            Sub("Imported key bytes are encrypted using Android Keystore.")
        } else {
            Sub("Add this device’s public key to authorized_keys on the host.")
            OutlinedButton({ context.copyValue(app.deviceKey) }, enabled = app.deviceKey.isNotEmpty()) { Text("Copy public key") }
        }
        Field(read, "Readable directory on host (optional)") { read = it }
        Field(upload, "Private upload directory (optional)") { upload = it }
        Sub("Leave the readable directory blank for project and session files. Set an absolute path to limit automatic reads. Both features use SFTP.")
        Field(command, "Codex executable on host") { command = it }
        if (original.fingerprint.isNotBlank()) {
            Sub(original.fingerprint)
            Line { Checkbox(reset, { reset = it }); Sub("Verify a replacement host key") }
        }
        Button({
            val pin = if (address != original.address || port != original.port.toString() || reset) "" else original.fingerprint
            app.open(original.copy(address = address, user = user.trim(), port = port.toInt(), root = read.trim(),
                upload = upload.trim(), launcher = command.trim(), imported = imported, fingerprint = pin), secret.toByteArray())
            secret = ""
            close()
        }, Modifier.fillMaxWidth(), enabled = address.isNotBlank() && user.isNotBlank() && (port.toIntOrNull() ?: 0) in 1..65535) {
            Text("Connect and save")
        }
    }
}
