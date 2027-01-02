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
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.semantics.*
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
    if (android.os.Build.VERSION.SDK_INT < 33) Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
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
@Composable fun Strip(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState(), overscrollEffect = rememberEdge(true)).padding(vertical = 2.dp),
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
        Surface(Modifier.imePadding().padding(14.dp).enterPage().widthIn(max = 540.dp).fillMaxWidth().heightIn(max = 720.dp),
            shape = RoundedCornerShape(24.dp), color = colors.surfaceContainerLow,
            contentColor = colors.onSurface, border = BorderStroke(1.dp, colors.outlineVariant)) {
            Column {
                Line(Modifier.background(colors.surfaceContainer).padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp)) {
                    Title(title, Modifier.weight(1f).semantics { heading() })
                    Glyph(IconSet.Close, "Close", onClick = close)
                }
                HorizontalDivider()
                key(page) {
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState(), overscrollEffect = rememberEdge())
                        .padding(horizontal = 20.dp, vertical = 16.dp),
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
        Column(Modifier.verticalScroll(rememberScrollState(), overscrollEffect = rememberEdge())) {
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
    val bg = if (dark) Color(0xff101114) else Color(0xfffcfcfd)
    val fg = if (dark) Color(0xfff2f3f6) else Color(0xff191c22)
    val muted = if (dark) Color(0xffb1b5bf) else Color(0xff606571)
    val raised = if (dark) Color(0xff1c1e23) else Color.White
    val panel = if (dark) Color(0xff24272e) else Color(0xfff2f4f7)
    val control = if (dark) Color(0xff2e3139) else Color(0xffe9edf2)
    val ink = remember(tint, dark) {
        var result = tint
        // The same custom accent must remain legible on the page and on controls.
        repeat(12) {
            if (androidx.core.graphics.ColorUtils.calculateContrast(result.toArgb(), control.toArgb()) < 4.8)
                result = androidx.compose.ui.graphics.lerp(result, fg, .12f)
        }
        result
    }
    val primary by animateColorAsState(ink, tween(180), label = "Accent")
    val tintSurface = androidx.compose.ui.graphics.lerp(bg, primary, if (dark) .18f else .095f)
    val context = LocalContext.current
    val type = remember { Typography(bodyLarge = androidx.compose.ui.text.TextStyle(fontSize = 16.sp,
        lineHeight = 23.sp, letterSpacing = 0.sp), bodyMedium = androidx.compose.ui.text.TextStyle(
        fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp)) }
    MaterialTheme(typography = type, colorScheme = base.copy(background = bg, surface = bg,
        surfaceContainerLowest = if (dark) Color(0xff0d0f12) else Color(0xfff0f2f6),
        surfaceContainerLow = raised, surfaceContainer = panel,
        surfaceContainerHigh = control, surfaceContainerHighest = control, surfaceVariant = panel,
        onSurface = fg, onBackground = fg, onSurfaceVariant = muted, onPrimaryContainer = primary,
        outline = muted.copy(alpha = .6f), outlineVariant = muted.copy(alpha = .18f), primary = primary,
        secondary = primary, onPrimary = bg, surfaceTint = primary, primaryContainer = tintSurface,
        secondaryContainer = tintSurface, onSecondaryContainer = primary)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().imePadding()) {
                if (app.transfer.isNotBlank()) Line(Modifier.background(colors.surfaceContainer).padding(horizontal = 16.dp)) {
                    CircularProgressIndicator(Modifier.padding(end = 10.dp).size(16.dp), strokeWidth = 2.dp)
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
                        // Keep only the immediate report mounted behind a media
                        // viewer. Older documents retain their file and offset.
                        val primary = if (opened.report) opened else opened.parent ?: opened
                        generateSequence(primary.parent) { it.parent }.forEach { ancestor ->
                            DisposableEffect(ancestor) {
                                session.vault.hold(ancestor.asset)
                                onDispose { session.vault.release(ancestor.asset) }
                            }
                        }
                        key(primary) { Viewer(session, primary) }
                        if (primary !== opened) key(opened) { Viewer(session, opened) }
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
    val choices = listOf("Jade", "Blue", "Violet", "Coral", "Ochre")
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState(), overscrollEffect = rememberEdge(true)),
        horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        for (i in 0..tones.size) {
            val isCustom = i == tones.size
            val current = if (isCustom) app.accent < 0 else app.accent == i
            val sample = if (isCustom) {
                if (current) colors.primary else colors.surfaceContainerHigh
            } else Color(tones[i])
            Box(Modifier.size(48.dp).clip(CircleShape).semantics {
                contentDescription = choices.getOrNull(i) ?: "Custom color"
                selected = current
            }.clickable { if (isCustom) custom = true else app.chooseColor(i) }, contentAlignment = Alignment.Center) {
                if (current) Box(Modifier.size(44.dp).border(2.dp, colors.primary, CircleShape))
                Box(Modifier.size(35.dp).background(sample, CircleShape), contentAlignment = Alignment.Center) {
                    if (current || isCustom) Icon(if (isCustom) IconSet.Add else IconSet.Check, null,
                        Modifier.size(20.dp), tint = if (isCustom) {
                            if (current) colors.onPrimary else colors.onSurface
                        } else Color.White)
                }
            }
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

internal class LocationEditor(private val initial: ReadLocations) {
    var defaults by mutableStateOf(initial.defaults)
    var paths by mutableStateOf(initial.paths)
        private set
    var input by mutableStateOf("")
    val candidate get() = RemotePath.location(input)
    val error: String? get() {
        if (input.isBlank()) return null
        val path = candidate ?: return "Enter an absolute path, such as D:\\Work or /srv/projects."
        if (paths.any { RemotePath.location(it)?.let(RemotePath::key) == RemotePath.key(path) })
            return "This folder is already in the list."
        return null
    }
    fun add() {
        val path = candidate ?: return
        if (error == null) {
            paths = paths + RemotePath.native(path)
            input = ""
        }
    }
    fun remove(index: Int) { paths = paths.filterIndexed { i, _ -> i != index } }
    // Saving with a valid last path still in the field should include it.
    fun settings(): ReadLocations = ReadLocations(paths + listOfNotNull(candidate?.let(RemotePath::native)), defaults)
}

@Composable internal fun LocationFields(editor: LocationEditor) {
    Line {
        Text("Include standard locations", Modifier.weight(1f), fontWeight = FontWeight.Medium)
        Switch(editor.defaults, { editor.defaults = it })
    }
    Sub(if (editor.defaults) "Read all Windows drives, or / and your SSH home on Linux and macOS. Add shortcuts below."
        else "Only folders listed here and folders you explicitly allow are readable.")
    editor.paths.forEachIndexed { index, path ->
        Line(Modifier.clip(RoundedCornerShape(12.dp)).background(colors.surfaceContainer).padding(start = 12.dp)) {
            val normalized = RemotePath.location(path)
            Text(normalized?.let(RemotePath::native) ?: path, Modifier.weight(1f), fontSize = 14.sp,
                color = if (normalized == null) colors.error else colors.onSurface)
            Glyph(IconSet.Close, "Remove $path") { editor.remove(index) }
        }
    }
    Line {
        Box(Modifier.weight(1f)) { Field(editor.input, "Readable folder") { editor.input = it } }
        TextButton(editor::add, enabled = editor.candidate != null && editor.error == null) { Text("Add") }
    }
    editor.error?.let { Text(it, color = colors.error, fontSize = 13.sp) }
}

@Composable fun HostForm(app: Workspace, original: Host, close: () -> Unit) {
    var nickname by remember { mutableStateOf(original.nickname) }
    var address by remember { mutableStateOf(original.address) }
    var user by remember { mutableStateOf(original.user) }
    var port by remember { mutableStateOf(original.port.toString()) }
    val read = remember(original) { LocationEditor(original.readable) }
    var upload by remember { mutableStateOf(original.upload) }
    var command by remember { mutableStateOf(original.launcher) }
    var imported by remember { mutableStateOf(original.imported) }
    var secret by remember { mutableStateOf("") }
    var reset by remember { mutableStateOf(false) }
    val destination = RemotePath.location(upload)?.let(RemotePath::grantable)
    val uploadValid = upload.isBlank() || destination != null
    var advanced by remember { mutableStateOf(!read.defaults || read.paths.isNotEmpty() || upload.isNotBlank() || command != "codex") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { app.importKey(original.id, it) { imported = true } }
    }
    Panel(if (original.address.isBlank()) "Add remote" else "Edit remote", close, secure = imported) {
        Field(nickname, "Remote name (optional)") { nickname = it }
        Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Box(Modifier.weight(1f)) { Field(address, "Host or IP") { address = it.trim() } }
            Box(Modifier.width(94.dp)) { Field(port, "Port") { port = it.filter(Char::isDigit) } }
        }
        Field(user, "Username") { user = it }
        HorizontalDivider()
        Text("Authentication", fontWeight = FontWeight.SemiBold)
        Strip {
            Action("Device key", !imported, choice = true) { imported = false }
            Action("Import key", imported, choice = true) { picker.launch(arrayOf("*/*")) }
        }
        if (imported) {
            Field(secret, "Key passphrase (never saved)", secret = true) { secret = it }
            Sub("Imported key bytes are encrypted using Android Keystore.")
        } else DeviceKeyInfo(app)
        Line(Modifier.clip(RoundedCornerShape(14.dp)).background(colors.surfaceContainer)
            .clickable { advanced = !advanced }.padding(13.dp)) {
            Text("Folders and Codex executable", Modifier.weight(1f), fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Icon(if (advanced) IconSet.KeyboardArrowUp else IconSet.KeyboardArrowDown,
                if (advanced) "Collapse" else "Expand", Modifier.size(20.dp))
        }
        AnimatedVisibility(advanced) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LocationFields(read)
                HorizontalDivider()
                Field(upload, "Upload folder override (optional)") { upload = it }
                if (!uploadValid) Text("Choose an absolute subfolder, or leave blank.", color = colors.error, fontSize = 13.sp)
                else Sub("When you send a message, attachments go to $UPLOAD_FOLDER in the remote Codex home or your chosen private folder.")
                Field(command, "Codex executable on host") { command = it }
                Sub("If SSH cannot find codex, the app also tries ~/.local/bin/codex. Enter an absolute path to override.")
            }
        }
        if (original.fingerprint.isNotBlank()) {
            Sub(original.fingerprint)
            Line { Checkbox(reset, { reset = it }); Sub("Verify a replacement host key") }
        }
        Button({
            val pin = if (address != original.address || port != original.port.toString() || reset) "" else original.fingerprint
            app.open(original.copy(nickname = nickname.trim(), address = address, user = user.trim(), port = port.toInt(),
                readable = read.settings(), upload = destination?.let(RemotePath::native).orEmpty(),
                launcher = command.trim().ifBlank { "codex" }, imported = imported, fingerprint = pin,
                legacyDeviceKey = original.legacyDeviceKey && !imported && pin.isNotBlank() && user.trim() == original.user),
                secret.toByteArray())
            secret = ""
            close()
        }, Modifier.fillMaxWidth(), enabled = address.isNotBlank() && user.isNotBlank() && (port.toIntOrNull() ?: 0) in 1..65535 &&
            read.error == null && uploadValid) {
            Text("Save and connect")
        }
    }
}
