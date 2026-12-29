package io.github.harryzhou2000.codex

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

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
        workspace.restoreRemote()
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
    val uri = Uri.parse(link).normalizeScheme()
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
        keyboardOptions = if (secret) androidx.compose.foundation.text.KeyboardOptions(
            keyboardType = androidx.compose.ui.text.input.KeyboardType.Password, autoCorrectEnabled = false
        ) else androidx.compose.foundation.text.KeyboardOptions.Default,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None)
}
@Composable fun Panel(title: String, close: () -> Unit, secure: Boolean = false, page: Int? = null,
                      content: @Composable ColumnScope.() -> Unit) {
    val policy = if (secure) androidx.compose.ui.window.SecureFlagPolicy.SecureOn else androidx.compose.ui.window.SecureFlagPolicy.Inherit
    Dialog(close, properties = DialogProperties(usePlatformDefaultWidth = false, securePolicy = policy)) {
        Surface(Modifier.imePadding().padding(14.dp).widthIn(max = 540.dp).fillMaxWidth().heightIn(max = 720.dp),
            shape = RoundedCornerShape(24.dp), color = colors.surfaceContainerLow,
            contentColor = colors.onSurface, border = BorderStroke(1.dp, colors.outlineVariant)) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
                Line { Title(title, Modifier.weight(1f)); Glyph(IconSet.Close, "Close", onClick = close) }
                key(page) {
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
                }
            }
        }
    }
}

@Composable fun Confirm(title: String, message: String, label: String, close: () -> Unit,
                        link: String? = null, accept: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(onDismissRequest = close, title = { Text(title) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(message)
            if (link != null) TextButton({ context.copyValue(link) }) { Text("Copy link") }
        } },
        confirmButton = { TextButton(accept) { Text(label) } },
        dismissButton = { TextButton(close) { Text("Cancel") } })
}

@Composable fun RemoteApp(app: Workspace) {
    val dark = isSystemInDarkTheme()
    val tint = if (app.accent < 0) Color(app.accent) else Color(tones.getOrElse(app.accent) { tones.first() })
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val bg = if (dark) Color(0xff080808) else Color.White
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
        surfaceContainerLow = if (dark) Color(0xff171719) else bg, surfaceContainerHigh = panel,
        surfaceVariant = panel, onSurface = fg, onBackground = fg, onSurfaceVariant = muted, onPrimaryContainer = fg,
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
                var options by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
                if (session != null) RequestBanner(session)
                when {
                    options -> OptionsPage(app, session) { options = false }
                    session == null -> SessionHome(app, null, { options = true }, {})
                    else -> key(session) { WorkspaceScreen(session) { options = true } }
                }
                if (session != null) key(session) {
                    session.download?.let { DownloadFile(session, it) }
                    app.viewer?.let { opened ->
                        val primary = opened.parent ?: opened
                        key(primary) { Viewer(session, primary) }
                        if (opened.parent != null) key(opened) { Viewer(session, opened) }
                    }
                    session.folderRequest?.let { request ->
                        Confirm("Read host folder?",
                            "${session.host.display}\n${RemotePath.native(request.path)}\n\nRemember this folder and its subfolders for this host and account. Revoke access in Options. Cached files remain available.",
                            "Allow folder", session::dismissFolder, accept = request.accept)
                    }
                }
            }
            app.pinCheck?.let { (host, check) ->
                var passphrase by remember { mutableStateOf("") }
                var unlock by remember { mutableStateOf(false) }
                if (unlock) Panel("Unlock imported key", { app.pinCheck = null }, secure = true) {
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
                "Forward", { app.linkPrompt = "" }, app.linkPrompt) { app.session?.relay(app.linkPrompt); app.linkPrompt = "" }
            if (app.external.isNotEmpty()) Confirm("Open in browser?", app.external, "Open", { app.external = "" }, app.external) {
                context.openUrl(app.external)
                app.external = ""
            }
            app.session?.let { RequestPopup(it) }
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

@Composable fun DeviceKeyInfo(app: Workspace) {
    val context = LocalContext.current
    LaunchedEffect(app) { app.publicKey() }
    Sub("This installation uses one device key for all remotes. Add the public key to ~/.ssh/authorized_keys on each host.")
    OutlinedButton({ context.copyValue(app.deviceKey) }, enabled = app.deviceKey.isNotEmpty()) { Text("Copy public key") }
}

@Composable fun HostForm(app: Workspace, original: Host, close: () -> Unit) {
    var nickname by remember { mutableStateOf(original.nickname) }
    var address by remember { mutableStateOf(original.address) }
    var user by remember { mutableStateOf(original.user) }
    var port by remember { mutableStateOf(original.port.toString()) }
    var read by remember { mutableStateOf(original.root) }
    var upload by remember { mutableStateOf(original.upload) }
    var command by remember { mutableStateOf(original.launcher) }
    var imported by remember { mutableStateOf(original.imported) }
    var secret by remember { mutableStateOf("") }
    var reset by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { app.importKey(original.id, it) { imported = true } }
    }
    Panel("SSH connection", close, secure = imported) {
        Field(nickname, "Remote name (optional)") { nickname = it }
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
        } else DeviceKeyInfo(app)
        Field(read, "Readable directory on host (optional)") { read = it }
        Field(upload, "Upload folder override (optional)") { upload = it }
        Sub("Leave both blank to read project files and create $UPLOAD_FOLDER inside the remote Codex home on first upload. Overrides use absolute paths.")
        Field(command, "Codex executable on host") { command = it }
        Sub("If SSH cannot find codex, the app also tries ~/.local/bin/codex. Enter an absolute path to override.")
        if (original.fingerprint.isNotBlank()) {
            Sub(original.fingerprint)
            Line { Checkbox(reset, { reset = it }); Sub("Verify a replacement host key") }
        }
        Button({
            val pin = if (address != original.address || port != original.port.toString() || reset) "" else original.fingerprint
            app.open(original.copy(nickname = nickname.trim(), address = address, user = user.trim(), port = port.toInt(), root = read.trim(),
                upload = upload.trim(), launcher = command.trim().ifBlank { "codex" }, imported = imported, fingerprint = pin,
                legacyDeviceKey = original.legacyDeviceKey && !imported && pin.isNotBlank() && user.trim() == original.user),
                secret.toByteArray())
            secret = ""
            close()
        }, Modifier.fillMaxWidth(), enabled = address.isNotBlank() && user.isNotBlank() && (port.toIntOrNull() ?: 0) in 1..65535) {
            Text("Save and connect")
        }
    }
}
