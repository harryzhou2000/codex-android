package io.github.harryzhou2000.codex

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.UserInfo
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID

const val UPLOAD_FOLDER = ".android-uploads"
internal const val USER_CODEX = "~/.local/bin/codex"
internal fun validLauncher(value: String) =
    value.matches(Regex("""[a-zA-Z0-9_./:\\][a-zA-Z0-9_@./:\\-]*"""))

// Only classify startup failures. Keep stderr out of the WebSocket stream,
// the UI and persistent logs, even if a shell emits sensitive diagnostics.
internal class ProxyDiagnostics : OutputStream() {
    private val prefix = ByteArrayOutputStream()
    @Synchronized override fun write(value: Int) {
        if (prefix.size() < 1024) prefix.write(value)
    }
    @Synchronized override fun write(bytes: ByteArray, offset: Int, length: Int) {
        prefix.write(bytes, offset, minOf(length, 1024 - prefix.size()))
    }
    @Synchronized fun missingCommand(exit: Int): Boolean {
        val error = prefix.toString("UTF-8").lowercase()
        return exit == 127 || "command not found: codex" in error || "codex: command not found" in error ||
            "codex: not found" in error || "bin/codex: not found" in error ||
            "no such file or directory: " in error && error.trimEnd().endsWith("/codex") ||
            "'codex' is not recognized" in error
    }
}

class HostCheck(val actual: String, val changed: Boolean) : Exception("Verify SSH server fingerprint")
data class Entry(val path: String, val folder: Boolean, val size: Long = 0, val modified: Long = 0) {
    val name = path.substringAfterLast('/')
}

enum class FileOrder(val label: String, val description: String) {
    Name("Name ↑", "Name · A to Z"), Reverse("Name ↓", "Name · Z to A"),
    Recent("Modified ↓", "Newest first"), Oldest("Modified ↑", "Oldest first"),
    Largest("Size ↓", "Largest first"), Smallest("Size ↑", "Smallest first"),
    Type("Type ↑", "File type · A to Z");

    fun sorted(files: List<Entry>): List<Entry> {
        val names = compareBy<Entry, String>(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy { it.name }
        val order = when (this) {
            Name -> names
            Reverse -> names.reversed()
            Recent -> compareByDescending<Entry> { it.modified }
            Oldest -> compareBy<Entry> { it.modified }
            Largest -> compareByDescending<Entry> { if (it.folder) 0L else it.size }
            Smallest -> compareBy<Entry> { if (it.folder) 0L else it.size }
            Type -> compareBy<Entry, String>(String.CASE_INSENSITIVE_ORDER) {
                if (it.folder) "" else it.name.substringAfterLast('.', "")
            }
        }
        return files.sortedWith(compareByDescending<Entry> { it.folder }.then(order).then(names))
    }
}

private class Pin(private val expected: String) : HostKeyRepository {
    var mismatch: HostCheck? = null
    override fun check(host: String, key: ByteArray): Int {
        val actual = "SHA256:" + MessageDigest.getInstance("SHA-256").digest(key).base64().trimEnd('=')
        if (expected == actual) return HostKeyRepository.OK
        mismatch = HostCheck(actual, expected.isNotBlank())
        return HostKeyRepository.NOT_INCLUDED
    }
    override fun add(hostkey: HostKey, ui: UserInfo?) = Unit
    override fun remove(host: String?, type: String?) = Unit
    override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
    override fun getKnownHostsRepositoryID() = "Device pins"
    override fun getHostKey() = emptyArray<HostKey>()
    override fun getHostKey(host: String?, type: String?) = emptyArray<HostKey>()
}

object RemotePath {
    private val drive = Regex("^/?[a-zA-Z]:(?:/|$)")
    private val separators = Regex("/{2,}")
    fun absolute(value: String): String {
        val raw = value.replace('\\', '/').let {
            if (it.startsWith("//?/") && drive.containsMatchIn(it.drop(4))) it.drop(4) else it
        }
        require((raw.startsWith('/') || drive.containsMatchIn(raw)) && !raw.startsWith("//")) { "Use an absolute host path" }
        val windows = drive.containsMatchIn(raw)
        val s = if (windows) "/" + raw.trimStart('/').replaceFirstChar { it.uppercaseChar() } else raw
        require(s.split('/').drop(1).withIndex().none { (i, p) ->
            p == ".." || p == "." || p.any { it in "*?[]\u0000" || it.code < 32 } ||
                (windows && (p.endsWith(' ') || p.endsWith('.') || p.any { it in "\"<>|" })) ||
                (':' in p && !(i == 0 && windows))
        }) { "Unsafe host path" }
        val trimmed = s.trimEnd('/').ifEmpty { "/" }.replace(separators, "/")
        return if (windows && trimmed.length == 3) "$trimmed/" else trimmed
    }
    // Strip clipboard quoting only for typed settings, never for SFTP filenames.
    fun location(input: String): String? = runCatching {
        absolute(input.trim().removeSurrounding("\"").removeSurrounding("'"))
    }.getOrNull()

    fun key(path: String) = if (drive.containsMatchIn(path)) path.lowercase() else path
    fun isDrive(path: String) = drive.containsMatchIn(path) && path.trim('/').length == 2
    fun parent(path: String): String {
        val current = absolute(path)
        if (isDrive(current)) return current
        return absolute(current.substringBeforeLast('/').ifEmpty { "/" })
    }
    fun grantable(folder: String): String? = runCatching { absolute(folder) }.getOrNull()
        ?.takeUnless { it == "/" || isDrive(it) }

    fun within(root: String, path: String): Boolean {
        if (root == "/") return path.startsWith('/') && !path.startsWith("//") && !drive.containsMatchIn(path)
        val r = root.trimEnd('/')
        val windows = drive.containsMatchIn(root)
        return r.isNotEmpty() && (path.equals(r, ignoreCase = windows) || path.startsWith("$r/", ignoreCase = windows))
    }
    fun readRoot(path: String, folders: Collection<String>): String? =
        folders.firstOrNull { within(it, path) }

    fun join(base: String, relative: String): String {
        val name = relative.replace('\\', '/').removePrefix("./")
        return absolute(if (name.startsWith('/') || drive.containsMatchIn(name)) name else "${base.trimEnd('/', '\\')}/$name")
    }
    // Only links have URL-style dot segments. Roots and SFTP operations still
    // require strict absolute paths, and access is checked on the final target.
    fun resolveLink(base: String, decoded: String): String {
        val name = decoded.replace('\\', '/')
        require(name.isNotBlank() && !name.startsWith("//")) { "Invalid host link" }
        val target = when {
            name.startsWith('/') -> name
            drive.containsMatchIn(name) -> "/$name"
            else -> absolute(base).trimEnd('/') + "/" + name
        }
        val floor = if (drive.containsMatchIn(target)) 1 else 0
        val parts = mutableListOf<String>()
        for (segment in target.drop(1).split('/')) when (segment) {
            "", "." -> Unit
            ".." -> {
                require(parts.size > floor) { "Link goes above the host filesystem root" }
                parts.removeAt(parts.lastIndex)
            }
            else -> {
                require(segment.none { it in "*?[]" || it.code < 32 } &&
                    (':' !in segment || floor == 1 && parts.isEmpty())) { "Unsafe host path" }
                parts.add(segment)
            }
        }
        return if (parts.isEmpty()) "/" else absolute(parts.joinToString("/", prefix = "/", postfix = "/"))
    }
    fun native(path: String) = if (drive.containsMatchIn(path)) path.removePrefix("/").replace('/', '\\') else path
}

internal fun standardLocations(windows: Boolean, sshHome: String?, codexHome: String?,
                               drives: Iterable<String> = emptyList()): List<String> {
    val home = sshHome?.let(RemotePath::location)
    if (!windows) return listOfNotNull(home, "/").distinct()
    // Some SFTP servers cannot enumerate "/" but still expose the login and daemon drives.
    val known = listOfNotNull(home, codexHome?.let(RemotePath::location))
        .filter { it.getOrNull(2) == ':' }.map { it.take(4) }
    return (known + drives.mapNotNull(RemotePath::location).filter(RemotePath::isDrive)).distinct().sorted()
}

class Remote(val host: Host, private val configure: (JSch) -> Unit) : Closeable {
    private val ssh = JSch()
    private val session: Session = ssh.getSession(host.user, host.address, host.port)
    private var channel: ChannelExec? = null
    private var launcher = host.launcher.ifBlank { "codex" }
    lateinit var wire: Wire
        private set
    var experimental = true
        private set
    internal var steering: Steering? = null
        private set

    var uploadDirectory: String = RemotePath.location(host.upload)?.let(RemotePath::native) ?: host.upload
        private set

    suspend fun connect(): Json {
        val pin = Pin(host.fingerprint)
        ssh.hostKeyRepository = pin
        configure(ssh)
        session.setConfig("StrictHostKeyChecking", "yes")
        session.setConfig("PreferredAuthentications", "publickey")
        session.setConfig("ForwardAgent", "no")
        session.serverAliveInterval = 20_000
        session.serverAliveCountMax = 3
        try { session.connect(15_000) } catch (e: Exception) { throw pin.mismatch ?: e }
        return try { initialize(true) } catch (e: RpcError) {
            if (e.code !in setOf(-32602, -32600)) throw e
            wire.close()
            channel?.disconnect()
            initialize(false)
        }
    }

    private suspend fun initialize(optIn: Boolean): Json {
        experimental = optIn
        require(launcher == USER_CODEX || validLauncher(launcher)) {
            "Use codex or an executable path without spaces"
        }
        val exec = session.openChannel("exec") as ChannelExec
        channel = exec
        exec.setPty(false)
        val diagnostics = ProxyDiagnostics()
        exec.setErrStream(diagnostics)
        exec.setCommand("$launcher app-server proxy")
        wire = Wire(exec.inputStream, exec.outputStream)
        exec.connect(12_000)
        val result = try {
            wire.initialize(optIn)
        } catch (e: ProxyUnavailable) {
            if (diagnostics.missingCommand(exec.exitStatus)) {
                if (launcher == "codex") {
                    wire.close()
                    exec.disconnect()
                    launcher = USER_CODEX
                    return initialize(optIn)
                }
                error("SSH connected but couldn't find Codex. Set the absolute Codex executable path in Manage remotes.")
            }
            error("SSH connected but the Codex proxy didn't open. Check '$launcher app-server daemon version' under this SSH login. If stopped, run '$launcher app-server daemon start'.")
        }
        return result.also {
            val home = RemotePath.grantable(result.str("codexHome"))
            val windows = result.str("platformOs").equals("windows", ignoreCase = true)
            steering = Steering(result.str("codexHome"), windows) { id, input ->
                session.runSteering(steerCommand(windows, id, launcher), input, id != null)
            }
            if (host.upload.isBlank() && home != null) uploadDirectory = RemotePath.native("$home/$UPLOAD_FOLDER")
        }
    }

    fun forward(target: LocalUrl): Int = session.setPortForwardingL("127.0.0.1", 0, target.host, target.port)
    fun stopForward(port: Int) = session.delPortForwardingL("127.0.0.1", port)

    private fun <T> sftp(action: ChannelSftp.() -> T): T {
        val channel = session.openChannel("sftp") as ChannelSftp
        try {
            channel.connect(15_000)
            return channel.action()
        } finally { channel.disconnect() }
    }

    fun discoverLocations(windows: Boolean, codexHome: String?): List<String> = sftp {
        val drives = if (windows) try { ls("/").map { it.filename } }
            catch (_: SftpException) { emptyList() } else emptyList()
        standardLocations(windows, home, codexHome, drives)
    }

    fun list(path: String, folders: Collection<String>): List<Entry> = sftp {
        val folder = RemotePath.absolute(path)
        val root = requireNotNull(RemotePath.readRoot(folder, folders)) { "Outside the readable folders" }
        val actual = realpath(folder)
        require(RemotePath.within(realpath(root), actual)) { "Link leaves the approved directory" }
        val files = mutableListOf<Entry>()
        ls(actual) { e ->
            if (e.filename !in setOf(".", "..") && e.filename.none { it == '/' || it == '\\' } &&
                !e.attrs.isLink && (e.attrs.isDir || e.attrs.isReg)) {
                files += Entry("${folder.trimEnd('/')}/${e.filename}", e.attrs.isDir, e.attrs.size,
                    e.attrs.mTime.toLong() and 0xffffffffL)
            }
            if (files.size < 5000) ChannelSftp.LsEntrySelector.CONTINUE else ChannelSftp.LsEntrySelector.BREAK
        }
        files
    }

    fun preview(path: String, video: Boolean, folders: Collection<String>, checkActive: () -> Unit): MediaPreview = sftp {
        val selected = RemotePath.absolute(path)
        val root = requireNotNull(RemotePath.readRoot(selected, folders))
        val actual = realpath(selected)
        require(RemotePath.within(realpath(root), actual)) { "Link leaves the approved directory" }
        val attrs = lstat(actual)
        require(attrs.isReg)
        PreviewSource(this, actual, attrs.size, checkActive).use { source ->
            MediaPreview.extract(video) { setDataSource(source) }
        }
    }

    fun fetch(path: String, vault: Vault, maxSize: Long = vault.budget,
              folders: Collection<String>, progress: (Long) -> Unit = {}): Asset = sftp {
        val selected = RemotePath.absolute(path)
        val root = requireNotNull(RemotePath.readRoot(selected, folders)) { "Outside the readable folders" }
        val actual = realpath(selected)
        require(RemotePath.within(realpath(root), actual)) { "Link leaves the approved directory" }
        val attrs = lstat(actual)
        require(attrs.isReg && attrs.size <= maxSize) { "File exceeds the preview limit or is not a regular file" }
        val asset = get(actual).use { vault.ingest(it, selected, length = attrs.size, progress = progress) }
        val after = lstat(actual)
        check(after.size == attrs.size && after.mTime == attrs.mTime && realpath(selected) == actual) { "File changed. Reload." }
        vault.bind(selected, asset)
        asset
    }

    private fun ChannelSftp.verify(path: String, asset: Asset): Boolean {
        val attrs = try { lstat(path) } catch (e: SftpException) {
            if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) return false
            throw e
        }
        check(attrs.isReg && attrs.size == asset.size) { "Unexpected upload destination" }
        val md = MessageDigest.getInstance("SHA-256")
        get(path).use { stream ->
            val bytes = ByteArray(65536)
            var seen = 0L
            while (true) {
                val n = stream.read(bytes)
                if (n < 0) break
                seen += n
                check(seen <= asset.size)
                md.update(bytes, 0, n)
            }
        }
        check(md.digest().hex() == asset.digest) { "Upload verification failed" }
        return true
    }

    fun upload(asset: Asset, vault: Vault, bundle: String? = null, progress: (Long) -> Unit): String = sftp {
        val folder = requireNotNull(RemotePath.grantable(uploadDirectory)) { "The daemon did not report a usable Codex home. Set an upload folder in Edit remote." }
        if (host.upload.isBlank()) {
            val parent = folder.substringBeforeLast('/')
            try { lstat(folder) } catch (e: SftpException) {
                if (e.id != ChannelSftp.SSH_FX_NO_SUCH_FILE) throw e
                mkdir(folder)
            }
            val attrs = lstat(folder)
            check(attrs.isDir && !attrs.isLink && realpath(folder) == realpath(parent).trimEnd('/') + "/$UPLOAD_FOLDER") {
                "Unexpected upload destination. Check the Codex home."
            }
            if (!folder.matches(Regex("^/[A-Za-z]:/.*")) && (attrs.permissions and 511) != 448) {
                chmod(448, folder)
                check((lstat(folder).permissions and 511) == 448) { "Upload directory must be private" }
            }
        } else require(stat(folder).isDir) { "Clear the upload folder override or choose an existing directory" }
        val ext = asset.name.substringAfterLast('.', "").lowercase().takeIf { it.matches(Regex("[a-z0-9]{1,10}")) } ?: "bin"
        val dest = if (bundle == null) "$folder/${asset.digest}.$ext" else {
            require(bundle.matches(Regex("docs-[a-f0-9]{64}")))
            val dir = "$folder/$bundle"
            val path = RemotePath.absolute("$dir/${asset.name}")
            require(path.substringBeforeLast('/') == dir)
            try { lstat(dir) } catch (e: SftpException) {
                if (e.id != ChannelSftp.SSH_FX_NO_SUCH_FILE) throw e
                mkdir(dir)
                if (!folder.matches(Regex("^/[A-Za-z]:/.*"))) chmod(448, dir)
            }
            val attrs = lstat(dir)
            require(attrs.isDir && !attrs.isLink && RemotePath.within(realpath(folder), realpath(dir))) {
                "Unexpected document destination"
            }
            path
        }
        if (!verify(dest, asset)) {
            val tmp = "$folder/.mobile-${UUID.randomUUID()}.partial"
            val file = checkNotNull(vault.resolve(asset)) { "Missing attachment" }
            var published = false
            try {
                file.inputStream().use { input ->
                    put(tmp).use { output ->
                        val bytes = ByteArray(65536)
                        var sent = 0L
                        while (true) {
                            val n = input.read(bytes)
                            if (n < 0) break
                            output.write(bytes, 0, n)
                            sent += n
                            progress(sent)
                        }
                    }
                }
                if (!folder.matches(Regex("^/[A-Za-z]:/.*"))) chmod(384, tmp)
                check(verify(tmp, asset))
                if (!verify(dest, asset)) {
                    rename(tmp, dest)
                    published = true
                }
            } finally { if (!published) runCatching { rm(tmp) } }
        }
        vault.bind(dest, asset)
        RemotePath.native(dest)
    }

    override fun close() {
        if (::wire.isInitialized) wire.close()
        channel?.disconnect()
        session.disconnect()
        ssh.removeAllIdentity()
    }
}
