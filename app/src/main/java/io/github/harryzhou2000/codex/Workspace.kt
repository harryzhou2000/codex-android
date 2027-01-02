package io.github.harryzhou2000.codex

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.*
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import java.io.File

private fun Host.cacheScope(home: String, owner: RemoteAccount) =
    listOf(user, address, port, fingerprint, home, owner.scope).joinToString("\u0000").digest()

internal suspend fun Wire.readAccount() =
    RemoteAccount.from(call("account/read", obj("refreshToken" to false)))

class Workspace(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("workspace", 0)
    private val storage = File(app.noBackupFilesDir, "hosts")
    private val resolver = app.contentResolver
    var accent by mutableIntStateOf(prefs.getInt("accent", 0))
    var hosts by mutableStateOf(JSONArray(prefs.getString("hosts", "[]")).objects().map(Host::from))
    val keys = Keys(app, hosts)
    private var remoteOrder by mutableStateOf(JSONArray(prefs.getString("remoteOrder", "[]")).strings())
    val orderedHosts by derivedStateOf { hosts.orderedByIds(remoteOrder) }
    val customOrder get() = orderedHosts != hosts
    val remoteScroll = androidx.compose.foundation.lazy.LazyListState()

    private fun saveOrder(ids: List<String>) {
        remoteOrder = if (ids == hosts.map { it.id }) emptyList() else ids
        prefs.edit().putString("remoteOrder", JSONArray(remoteOrder).toString()).apply()
    }
    fun resetRemoteOrder() = saveOrder(emptyList())
    fun moveRemote(id: String, destination: Int) {
        val ids = orderedHosts.map { it.id }.toMutableList()
        val from = ids.indexOf(id)
        if (from < 0 || destination !in ids.indices || from == destination) return
        ids.add(destination, ids.removeAt(from))
        saveOrder(ids)
    }
    var cacheLimit by mutableLongStateOf(prefs.getLong("cacheLimit", DEFAULT_CACHE_BYTES))
        private set
    var cacheRevision by mutableIntStateOf(0)
        private set
    private val resizeLock = Mutex()
    fun changeCacheLimit(bytes: Long) {
        require(bytes in (64L shl 20)..(1024L shl 30))
        cacheLimit = bytes
        prefs.edit().putLong("cacheLimit", bytes).apply()
        val vault = session?.vault ?: return
        task {
            resizeLock.withLock {
                withContext(Dispatchers.IO) { vault.resize(cacheLimit) }
                cacheRevision++
            }
        }
    }
    var notice by mutableStateOf("")
    var pinCheck by mutableStateOf<Pair<Host, HostCheck>?>(null)
    var connecting by mutableStateOf<Host?>(null)
        private set
    val pending get() = connecting != null
    var session by mutableStateOf<SessionState?>(null)
    var linkPrompt by mutableStateOf("")
    var external by mutableStateOf("")
    var viewer by mutableStateOf<Opened?>(null)
    var deviceKey by mutableStateOf("")
    var transfer by mutableStateOf("")
    private var connectionJob: Job? = null
    private var transferJob: Job? = null

    private var restored = false
    fun restoreRemote() {
        if (restored) return
        restored = true
        val id = prefs.getString("launchRemote", hosts.firstOrNull()?.id)
        val host = hosts.find { it.id == id && !it.imported && it.fingerprint.isNotBlank() } ?: return
        open(host)
    }
    fun stopRemote() {
        prefs.edit().putString("launchRemote", "").apply()
        disconnect()
    }
    fun sendDefault(host: Host) = prefs.getString("send/${host.id}", null) ?: "Queue"
    fun saveDefault(host: Host, mode: String) {
        require(mode == "Queue" || mode == "Steer")
        prefs.edit().putString("send/${host.id}", mode).apply()
    }
    fun chooseColor(i: Int) {
        accent = i
        prefs.edit().putInt("accent", i).apply()
    }
    internal fun persist(host: Host) {
        val previous = hosts.find { it.id == host.id }
        val edit = prefs.edit()
        if (previous == null || previous.address != host.address || previous.port != host.port ||
            previous.user != host.user || previous.fingerprint != host.fingerprint) {
            // Never relabel another login's offline history or auto-connect to
            // an untested endpoint. Success below sets both mappings again.
            edit.remove(host.id.digest())
            if (prefs.getString("launchRemote", null) == host.id || !prefs.contains("launchRemote"))
                edit.putString("launchRemote", "")
        }
        hosts = hosts.withProfile(host)
        edit.putString("hosts", JSONArray(hosts.map(Host::json)).toString()).apply()
    }
    fun forget(host: Host) {
        if (host.id == session?.host?.id) disconnect()
        hosts = hosts.filterNot { it.id == host.id }
        if (host.id in remoteOrder) saveOrder(remoteOrder - host.id)
        prefs.edit().remove(host.id.digest()).remove("send/${host.id}").remove("files/${host.id}")
            .putString("hosts", JSONArray(hosts.map(Host::json)).toString()).apply()
        task {
            withContext(Dispatchers.IO) {
                keys.delete(host.id)
                storage.resolve(host.id.digest()).deleteRecursively()
            }
        }
    }
    fun fileOrder(id: String): FileOrder {
        val saved = prefs.getString("files/$id", null)
        return FileOrder.entries.firstOrNull { it.name == saved } ?: FileOrder.Name
    }
    fun saveFileOrder(id: String, order: FileOrder) {
        prefs.edit { putString("files/$id", order.name) }
    }
    fun task(action: suspend CoroutineScope.() -> Unit) = viewModelScope.launch {
        try { action() } catch (e: CancellationException) { throw e }
        catch (e: Exception) { notice = e.display() }
    }
    fun publicKey() {
        if (deviceKey.isBlank()) task { deviceKey = withContext(Dispatchers.IO) { keys.publicLine() } }
    }
    fun importKey(id: String, uri: Uri, done: () -> Unit) = task {
        withContext(Dispatchers.IO) {
            val bytes = checkNotNull(resolver.openInputStream(uri)).use { input ->
                val data = ByteArray(65537)
                var n = 0
                while (n < data.size) {
                    val r = input.read(data, n, data.size - n)
                    if (r < 0) break
                    n += r
                }
                data.copyOf(n).also { data.fill(0) }
            }
            keys.import(id, bytes)
        }
        done()
    }
    fun open(host: Host, password: ByteArray = byteArrayOf(), offline: Boolean = false) {
        disconnect()
        connecting = host
        connectionJob = task {
            var remote: Remote? = null
            try {
                require(host.port in 1..65535 && host.user.isNotBlank() && host.address.isNotBlank())
                if (!offline) persist(host)
                val result = withContext(Dispatchers.IO) {
                    if (offline) null else Remote(host) { keys.attach(it, host, password) }.also { remote = it }.connect()
                }
                val profile = host.id.digest()
                val owner = if (result != null) remote!!.wire.readAccount() else null
                val scope = if (result != null) {
                    host.cacheScope(result.str("codexHome"), checkNotNull(owner))
                        .also { prefs.edit().putString(profile, it).apply() }
                } else prefs.getString(profile, "offline")!!
                val vault = withContext(Dispatchers.IO) { Vault(storage.resolve(profile).resolve(scope), cacheLimit).also { it.resize(cacheLimit) } }
                val opened = SessionState(this@Workspace, host, remote, vault, result?.str("platformOs").orEmpty(), owner, result?.str("codexHome"))
                session = opened
                prefs.edit().putString("launchRemote", if (offline) "" else host.id).apply()
                opened.load()
                remote = null
            } catch (e: HostCheck) {
                if (isActive) pinCheck = host to e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Publish the failure before clearing pending. Closing SSH can
                // suspend and the user may start another connection meanwhile.
                if (isActive) notice = e.display()
            } finally {
                if (isActive) connecting = null
                password.fill(0)
                remote?.let { r -> withContext(NonCancellable + Dispatchers.IO) { r.close() } }
            }
        }
    }

    fun disconnect() {
        connectionJob?.cancel()
        transferJob?.cancel()
        pinCheck = null
        viewer = null
        linkPrompt = ""
        external = ""
        session?.close()
        session = null
        connecting = null
    }
    fun sample() {
        disconnect()
        val host = Host("demo", "Sample workspace", 22, "local", "")
        val vault = Vault(storage.resolve("demo"), cacheLimit).also { it.resize(cacheLimit) }
        val state = SessionState(this, host, null, vault, "Demo")
        session = state
        state.sample()
    }
    fun transfer(label: String, work: suspend CoroutineScope.() -> Unit) {
        if (transferJob?.isActive == true) { notice = "Finish the current transfer first"; return }
        transferJob = task {
            transfer = label
            try { work() } finally { transfer = "" }
        }
    }
    fun cancelTransfer() { transferJob?.cancel() }
    private suspend fun attach(chat: Chat, uri: Uri, imageOnly: Boolean) {
        val asset = withContext(Dispatchers.IO) {
            val type = resolver.getType(uri).orEmpty()
            val display = try {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            } catch (_: IllegalArgumentException) { null }
            val name = display.orEmpty().ifBlank { "attachment" }
            if (imageOnly) require(type.startsWith("image/") || fileMediaType(name).startsWith("image/"))
            val ext = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(type)
            val filename = if (ext != null && '.' !in name) "$name.$ext" else name
            checkNotNull(resolver.openInputStream(uri)).use {
                chat.state.vault.ingest(it, filename, type) { ensureActive() }
            }
        }
        // Clipboard providers often reuse "image.png" for every item. Preserve
        // distinct names when the images accompany a document upload.
        var attachment = asset
        if (imageOnly) {
            val names = chat.files.map { it.name.lowercase() }.toSet()
            val stem = asset.name.substringBeforeLast('.')
            val suffix = asset.name.removePrefix(stem)
            var n = 2
            while (attachment.name.lowercase() in names) {
                attachment = asset.copy(name = "$stem (${n++})$suffix")
            }
        }
        chat.state.vault.hold(attachment)
        chat.files = chat.files + attachment
    }
    fun pick(chat: Chat, uris: List<Uri>) = transfer("Preparing attachments") {
        uris.forEach { attach(chat, it, false) }
    }

    // Keyboards can commit several separate clips before the first image
    // finishes copying. Keep both the clips and each clip's items in order.
    private val pasteLock = Mutex()
    fun pasteImages(chat: Chat, uris: List<Uri>, grant: Any? = null) {
        if (chat.sending) return
        if (uris.isEmpty()) { notice = "No images on the clipboard."; return }
        chat.state.job {
            chat.preparingImages++
            try {
                pasteLock.withLock {
                    var skipped = 0
                    for (uri in uris) {
                        if (uri.scheme != "content") { skipped++; continue }
                        try { attach(chat, uri, true) }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { skipped++ }
                    }
                    if (skipped > 0) notice = "Couldn’t paste $skipped of ${uris.size} items. Select the images with Photos and videos to retry."
                }
            } finally {
                // Some IMEs tie temporary read access to the committed content.
                java.lang.ref.Reference.reachabilityFence(grant)
                chat.preparingImages--
            }
        }
    }
    override fun onCleared() { disconnect() }
}

fun Exception.display() = (message ?: javaClass.simpleName).take(400)
// Keep the original URL (including escapes and fragments) separate from the
// normalized host path used for SFTP, cache keys and document-relative links.
internal fun sourceLink(ref: String, path: String?): String? {
    if (ref.isBlank() || ref.startsWith("image-ref:") || ref.startsWith("sample:") ||
        ref.startsWith("data:", true)) return null
    if (ref.startsWith("http://", true) || ref.startsWith("https://", true) ||
        ref.startsWith("file:///", true)) return ref
    if (path.isNullOrBlank()) return null
    if ((ref.startsWith('/') && ref.getOrNull(2) != ':') || ref.getOrNull(1) == ':') return ref
    val hostPath = if (path.getOrNull(2) == ':') path.drop(1) else path
    val suffix = ref.indexOfAny(charArrayOf('?', '#')).takeIf { it >= 0 && ref != path }?.let { ref.substring(it) }.orEmpty()
    return Uri.encode(hostPath, "/:") + suffix
}

class Opened(val asset: Asset, val origin: String, val revision: Long = 0, val play: Boolean = false,
             val link: String? = sourceLink(origin, origin), val parent: Opened? = null) {
    val report = asset.mime == "text/html" || asset.mime == "text/markdown"
    var scrollY = 0
    var resourcesLoaded = false
}

class SessionState(
    val app: Workspace, host: Host, initialRemote: Remote?, val vault: Vault, val os: String,
    initialAccount: RemoteAccount? = null, private val initialHome: String? = null
) {
    var host by mutableStateOf(host)
        private set
    var remote by mutableStateOf(initialRemote)
        private set
    private val expectedScope = if (initialAccount != null && initialHome != null)
        host.cacheScope(initialHome, initialAccount) else null
    var connectionStatus by mutableStateOf("")
        private set
    var reconnecting by mutableStateOf(false)
        private set
    var needsPassphrase by mutableStateOf(false)
        private set
    var identityChanged by mutableStateOf(false)
        private set
    private var suspended = false
    private var retry: Job? = null
    private var listener: Job? = null
    private var rejoin: Chat? = null
    var account by mutableStateOf(initialAccount)
        private set
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var online by mutableStateOf(remote != null)
    val demo = host.id == "demo"
    val experimental get() = remote?.experimental == true
    val wire get() = checkNotNull(remote?.wire?.takeIf { online }) { "Offline" }
    var rows by mutableStateOf(listOf<ThreadRow>())
    var projects by mutableStateOf(Projects())
    val collapsedProjects = mutableStateMapOf<String, Boolean>()
    val projectScroll = androidx.compose.foundation.lazy.LazyListState()
    private var projectLoad: Job? = null
    var search by mutableStateOf("")
    var contentSearch by mutableStateOf(false)
    var order by mutableStateOf(Order.Recent)
    var archived by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var next by mutableStateOf("")
    var chat by mutableStateOf<Chat?>(null)
    var folder by mutableStateOf("")
    var entries by mutableStateOf(listOf<Entry>())
    var fileOrder by mutableStateOf(app.fileOrder(host.id))
        private set
    fun sortFiles(order: FileOrder) {
        fileOrder = order
        app.saveFileOrder(host.id, order)
    }
    var directoryBusy by mutableStateOf(false)
    var fileProject by mutableStateOf<ThreadRow?>(null)
    var extraFolders by mutableStateOf(emptySet<String>())
        private set
    private val folderLock = Mutex()
    private val windows = os.equals("windows", ignoreCase = true)
    private var discovered by mutableStateOf(
        if (initialRemote == null) emptyList() else standardLocations(windows, null, initialHome))
    private var discovery: Job? = null
    var discovering by mutableStateOf(false)
        private set
    val locations by derivedStateOf {
        val settings = this.host.readable
        (settings.configured + (if (settings.defaults) discovered else emptyList()) + extraFolders)
            .distinctBy(RemotePath::key)
    }
    private val folders by derivedStateOf {
        locations + projects.defaultFolders(fileProject ?: chat?.row, this.host, initialHome)
    }
    fun readable(path: String) = online && RemotePath.readRoot(path, folders) != null
    internal fun canPreview(path: String, dir: String): Boolean = if (online) readable(path) else
        RemotePath.within(dir, path) || RemotePath.readRoot(path, folders) != null

    fun refreshLocations() {
        discovery?.cancel()
        discovering = false
        val connection = remote ?: return
        if (!host.readable.defaults) return
        discovering = true
        discovery = job {
            try {
                val result = withContext(Dispatchers.IO) { connection.discoverLocations(windows, initialHome) }
                if (remote === connection) discovered = result
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // An unavailable SFTP subsystem must not block chat or the proxy.
                if (remote === connection) discovered = standardLocations(windows, null, initialHome)
            } finally {
                if (isActive) discovering = false
            }
        }
    }
    fun setLocations(settings: ReadLocations) = job {
        folderLock.withLock {
            val updated = host.copy(readable = settings)
            val saved = withContext(Dispatchers.IO) { vault.folders(updated) }
            if (app.session !== this@SessionState) return@job
            app.persist(updated)
            host = updated
            extraFolders = saved
            dismissFolder()
            refreshLocations()
        }
    }
    private suspend fun updateFolders(change: (Set<String>) -> Set<String>) {
        folderLock.withLock {
            val next = change(extraFolders)
            withContext(Dispatchers.IO) { vault.saveFolders(host, next) }
            extraFolders = next
        }
    }
    fun forgetFolder(path: String) = job { updateFolders { it - path } }
    data class FolderRequest(val path: String, val accept: () -> Unit)
    var folderRequest by mutableStateOf<FolderRequest?>(null)
        private set
    fun dismissFolder() { folderRequest = null }
    fun requestFolder(directory: String, next: () -> Unit = {}) {
        val connection = remote ?: return
        val safe = RemotePath.grantable(directory)
        if (safe == null) {
            app.notice = "Choose a file in a subfolder or configure a readable directory in the host profile."
            return
        }
        folderRequest = FolderRequest(safe) {
            dismissFolder()
            if (connection === remote && online) {
                job {
                    updateFolders { it + safe }
                    if (safe in extraFolders && connection === remote && online) next()
                }
            }
        }
    }
    var forward by mutableStateOf<Pair<LocalUrl, Int>?>(null)
    val inbox = RequestInbox()
    fun requestThread(request: Approval) = chats[request.thread]?.row?.title ?: index[request.thread]?.title
        ?: request.thread.ifBlank { "Remote session" }
    fun requestDetails(request: Approval): String? = chats[request.thread]?.messages?.lastOrNull {
        it.id == request.params.str("itemId") && it.turn == request.params.str("turnId")
    }?.detail?.takeIf { it.isNotBlank() }
    var defaultMode by mutableStateOf(app.sendDefault(host))
        private set
    fun chooseDefault(mode: String) {
        app.saveDefault(host, mode)
        defaultMode = mode
    }
    var queueEnabled by mutableStateOf(experimental)
    internal var steering by mutableStateOf(initialRemote?.steering)
    internal fun checkSteering() {
        val client = steering ?: return
        if (online && !client.checking) job { client.verify() }
    }
    val locks = mutableStateMapOf<String, Boolean>()
    private var request = 0
    private var index = linkedMapOf<String, ThreadRow>()
    private val chats = mutableMapOf<String, Chat>()
    private val back = mutableListOf<Chat>()
    private var timer: Job? = null
    private var saveIndex: Job? = null
    private val mediaTransfers = Semaphore(2)
    private val mediaLocks = Array(64) { Mutex() }

    fun job(action: suspend CoroutineScope.() -> Unit) = scope.launch {
        val source = remote
        try { action() }
        catch (e: TimeoutCancellationException) { app.notice = "Request timed out. Check the thread before retrying." }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            // A single lost transport may fail several pending reads. The connection banner covers those.
            if (source === remote && source?.wire?.closed != true) app.notice = e.display()
        }
    }
    fun load() {
        checkSteering()
        job {
            folderLock.withLock {
                extraFolders = withContext(Dispatchers.IO) { vault.folders(host) }
            }
            projects = withContext(Dispatchers.IO) {
                Projects(vault.read("projects")?.let { JSONArray(it).objects().map(Project::from) }.orEmpty())
            }
            val cache = withContext(Dispatchers.IO) { vault.read("threads")?.let { JSONArray(it).objects().map(ThreadRow::from) }.orEmpty() }
            cache.forEach { index[it.id] = it }
            rows = cache
            if (!online) return@job
            refresh()
            loadProjects()
        }
        remote?.let(::listen)
    }

    private fun listen(connection: Remote) {
        refreshLocations()
        listener = job {
            try {
                for (event in connection.wire.events) {
                    try {
                        val method = event.str("method")
                        val p = event.optJSONObject("params") ?: continue
                        if (event.has("id")) {
                            if (remote !== connection) continue
                            val key = event.get("id")
                            val request = Approval(key, method, p) { response ->
                                check(remote === connection && online && !connection.wire.closed) { "The request connection closed." }
                                connection.wire.answer(key, response)
                            }
                            if (!inbox.receive(request)) connection.wire.unsupported(key)
                            continue
                        }
                        val id = p.str("threadId", p.optJSONObject("thread")?.str("id").orEmpty())
                        when (method) {
                            "project/changed" -> loadProjects()
                            "thread/project/updated" -> index[id]?.let {
                                remember(ThreadRow.from(Json(it.raw.toString()).put("projectId", p.opt("projectId"))))
                            }
                            "account/updated" -> if (account != null) {
                                val next = connection.wire.readAccount()
                                if (next.scope != account?.scope) {
                                    app.disconnect()
                                    app.notice = "Host account changed. Reconnect to open its separate local history."
                                    return@job
                                }
                                account = next
                            }
                            "thread/status/changed" -> {
                                fun updated(row: ThreadRow) = ThreadRow.from(Json(row.raw.toString()).put("status", p.get("status")))
                                index[id]?.let { remember(updated(it)) }
                                chats.values.forEach { owner ->
                                    if (owner.relations.any { it.id == id }) owner.relations = owner.relations.map {
                                        if (it.id == id) updated(it) else it
                                    }
                                }
                            }
                            "thread/name/updated" -> index[id]?.let {
                                remember(ThreadRow.from(Json(it.raw.toString()).put("name", p.str("threadName", p.str("name")))))
                            }
                            "serverRequest/resolved" -> inbox.resolve(p.opt("requestId"), id)
                        }
                        chats[id]?.event(method, p)
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { app.notice = e.display() }
                }
            } finally {
                if (remote === connection) {
                    dropConnection()
                    if (isActive && !suspended) reconnect()
                }
            }
        }
    }

    private fun dropConnection() {
        val old = remote ?: return
        remote = null
        steering = null
        dismissFolder()
        online = false
        timer?.cancel()
        forward = null
        inbox.clear()
        rejoin = chat?.takeIf { it.joined && !it.leaving }
        chats.values.forEach { it.joined = false; it.active = "" }
        app.cancelTransfer()
        Thread { runCatching { old.close() } }.start()
    }

    fun screenOff() {
        if (expectedScope == null) return
        suspended = true
        flushDrafts()
        retry?.cancel()
        dropConnection()
        listener?.cancel()
    }

    fun unlocked() {
        if (!suspended) return
        suspended = false
        if (!needsPassphrase && !identityChanged) reconnect(immediate = true)
    }

    fun reconnect(password: ByteArray = byteArrayOf(), immediate: Boolean = false) {
        if (expectedScope == null || online || suspended || identityChanged || !scope.isActive) {
            password.fill(0)
            return
        }
        retry?.cancel()
        reconnecting = true
        needsPassphrase = false
        retry = scope.launch {
            try {
                for ((index, wait) in listOf(if (immediate) 0L else 750L, 2000L, 5000L, 10000L).withIndex()) {
                    connectionStatus = "Reconnecting · ${index + 1}/4"
                    delay(wait)
                    var unlocking = false
                    val candidate = Remote(host) {
                        unlocking = host.imported
                        app.keys.attach(it, host, password)
                        unlocking = false
                    }
                    var installed = false
                    try {
                        val result = withContext(Dispatchers.IO) { candidate.connect() }
                        val owner = candidate.wire.readAccount()
                        check(!candidate.wire.closed) { "Connection closed during sign-in" }
                        ensureActive()
                        if (expectedScope != host.cacheScope(result.str("codexHome"), owner)) {
                            identityChanged = true
                            connectionStatus = "Host account or Codex home changed. Reopen the host."
                            return@launch
                        }
                        remote = candidate
                        installed = true
                        account = owner
                        queueEnabled = experimental
                        online = true
                        steering = candidate.steering
                        checkSteering()
                        connectionStatus = ""
                        reconnecting = false
                        refresh()
                        loadProjects()
                        val current = chat
                        val resume = rejoin
                        rejoin = null
                        if (current != null && current === resume && !current.row.restricted && !current.locked)
                            current.join()
                        else current?.refresh()
                        listen(candidate)
                        return@launch
                    } catch (e: HostCheck) {
                        identityChanged = true
                        connectionStatus = "SSH host key changed. Verify it in Manage remotes."
                        return@launch
                    } catch (e: Exception) {
                        ensureActive()
                        if (installed) throw e
                        if (unlocking) {
                            needsPassphrase = true
                            connectionStatus = "Reconnect with imported key"
                            return@launch
                        }
                        if (index == 3) connectionStatus = "Offline · ${e.display()}"
                    } finally {
                        if (!installed) withContext(NonCancellable + Dispatchers.IO) { candidate.close() }
                    }
                }
            } finally {
                password.fill(0)
                if (isActive) reconnecting = false
            }
        }
    }

    private var draftSave: Job? = null
    fun saveDraft(id: String, draft: Draft) {
        vault.updateDraft(id, draft)
        draftSave?.cancel()
        draftSave = job {
            if (draft.text.isNotBlank() && draft.files.isEmpty()) delay(120)
            withContext(Dispatchers.IO) { vault.flushDrafts() }
        }
    }
    fun flushDrafts() {
        chats.values.forEach(Chat::syncDraft)
        try { vault.flushDrafts() } catch (e: Exception) { app.notice = "Draft save failed. ${e.display()}" }
    }

    fun remember(row: ThreadRow) {
        index[row.id] = row
        chats[row.id]?.row = row
        if (rows.any { it.id == row.id }) rows = rows.map { if (it.id == row.id) row else it }
        saveIndex?.cancel()
        saveIndex = job {
            delay(350)
            val data = index.values.toList().takeLast(10000).map { it.raw }
            withContext(Dispatchers.IO) { vault.save("threads", JSONArray(data).toString()) }
        }
    }

    private fun loadProjects() {
        if (!experimental) return
        projectLoad?.cancel()
        projectLoad = job {
            val catalog = mutableListOf<Project>()
            var cursor = ""
            try {
                do {
                    val page = wire.call("project/list", obj("cursor" to cursor.ifEmpty { null }, "limit" to 100))
                    catalog += page.entries().map(Project::from)
                    cursor = page.str("nextCursor")
                } while (cursor.isNotBlank())
            } catch (_: RpcError) { return@job }
            projects = Projects(catalog)
            withContext(Dispatchers.IO) { vault.save("projects", JSONArray(catalog.map(Project::json)).toString()) }
        }
    }
    fun project(row: ThreadRow) = projects.title(row)
    fun running(row: ThreadRow) = row.active || chats[row.id]?.let { it.joined && it.active.isNotBlank() } == true

    // A turn can be live before its first item reaches the daemon's persisted listing.
    // Keep only joined main sessions in the unfiltered home during that gap.
    fun includeRunningSessions() {
        if (!online || archived || search.isNotBlank()) return
        val missing = chats.values.filter { c ->
            c.joined && c.active.isNotBlank() && c.row.kind == null && rows.none { it.id == c.id }
        }
        if (missing.isNotEmpty()) rows = missing.map { it.row } + rows
    }

    // Limit foreground refreshes to visible rows. Preserve the current scroll anchor and pagination.
    suspend fun refreshVisible(visible: Set<String>) {
        val source = remote ?: return
        if (busy || !experimental || visible.isEmpty()) return
        val serial = request
        val ids = visible.take(100)
        val page = try {
            source.wire.call("thread/list", obj("includedThreadIds" to JSONArray(ids), "limit" to ids.size,
                "currentAccountOnly" to true, "archived" to archived, "sourceKinds" to allThreadSources(),
                "modelProviders" to JSONArray()))
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            return
        }
        if (source !== remote || serial != request) return
        for (data in page.entries()) {
            val row = ThreadRow.from(data)
            val previous = index[row.id] ?: continue
            if (row.id in visible && (row.status != previous.status || row.recent != previous.recent ||
                row.updated != previous.updated || row.title != previous.title)) remember(row)
        }
    }

    var lastSearch = ""
        private set
    fun refresh(more: Boolean = false) {
        val serial = ++request
        val term = search.trim()
        lastSearch = term
        if (!online) {
            rows = index.values.filter { it.title.contains(term, true) || project(it).contains(term, true) ||
                it.cwd.contains(term, true) || it.preview.contains(term, true) }
            return
        }
        val cursor = if (more) next else ""
        busy = true
        job {
            try {
                val full = term.isNotBlank() && contentSearch && experimental
                val args = obj("currentAccountOnly" to true, "modelProviders" to if (!full) JSONArray() else null,
                    "limit" to 30, "archived" to archived, "searchTerm" to term.ifBlank { null },
                    "includeAttachedThreads" to (experimental && term.isNotBlank()).takeIf { it },
                    "sourceKinds" to if (experimental && term.isNotBlank()) allThreadSources() else null,
                    "cursor" to cursor.ifBlank { null }, "sortKey" to order.key,
                    "sortDirection" to order.dir)
                val page = wire.call(if (full) "thread/search" else "thread/list", args)
                if (serial != request) return@job
                val data = page.entries().map { ThreadRow.from(it.optJSONObject("thread") ?: it) }
                data.forEach(::remember)
                rows = ((if (more) rows else emptyList()) + data).distinctBy { it.id }
                includeRunningSessions()
                next = page.str("nextCursor")
            } finally { if (serial == request) busy = false }
        }
    }

    fun enter(row: ThreadRow, child: Boolean = false, joined: Json? = null, fresh: Boolean = false) {
        if (child && chat?.row?.id != row.id) chat?.let { back.add(it) }
        if (!child) back.clear()
        remember(row)
        val current = chats.getOrPut(row.id) { Chat(this, row) }
        chat = current
        current.open(joined, fresh)
    }
    fun enterId(id: String) = job {
        val row = index[id] ?: ThreadRow.from(wire.call("thread/read", obj("threadId" to id)).getJSONObject("thread"))
        enter(row, true)
    }
    fun pop() { chat = back.removeLastOrNull() }
    var creating by mutableStateOf(false)
        private set
    fun create(cwd: String, projectId: String = "") = job {
        if (creating) return@job
        creating = true
        try {
            val result = wire.call("thread/start", obj("cwd" to cwd.ifBlank { null }, "projectId" to projectId.ifBlank { null }))
            enter(ThreadRow.from(result.getJSONObject("thread")), joined = result, fresh = true)
            refresh()
        } finally { creating = false }
    }

    private var browseRequest = 0
    fun browse(directory: String) = job {
        val connection = checkNotNull(remote)
        val serial = ++browseRequest
        val path = RemotePath.absolute(directory)
        folder = path
        entries = emptyList()
        directoryBusy = true
        try {
            val data = withContext(Dispatchers.IO) { connection.list(path, folders) }
            if (serial == browseRequest && remote === connection) entries = data
        } finally { if (serial == browseRequest) directoryBusy = false }
    }
    fun relay(link: String) = job {
        val target = LocalUrl.parse(link)
        stopRelay()
        val source = checkNotNull(remote)
        val port = withContext(Dispatchers.IO) { source.forward(target) }
        if (source !== remote) return@job
        forward = target to port
        timer = job { delay(10 * 60 * 1000L); stopRelay() }
    }
    fun stopRelay() {
        timer?.cancel()
        val port = forward?.second ?: return
        forward = null
        val source = remote
        job { withContext(Dispatchers.IO) { source?.stopForward(port) } }
    }
    fun close() {
        flushDrafts()
        suspended = true
        dropConnection()
        scope.cancel()
    }
    fun show(asset: Asset, origin: String = "", refresh: Boolean = false, play: Boolean = false,
             link: String? = sourceLink(origin, origin), parent: Opened? = null) {
        app.viewer = Opened(asset, origin, if (refresh) System.nanoTime() else 0, play, link, parent)
    }

    fun resolve(ref: String, cwd: String): String {
        if (ref.startsWith("image-ref:") || ref.startsWith("sample:")) return ref
        val local = when {
            ref.startsWith("file:///", true) -> ref.drop(7)
            ref.startsWith("\\\\?\\") || ref.startsWith("//?/") -> ref.drop(4)
            else -> ref
        }
        val decoded = Uri.decode(local.substringBefore('#').substringBefore('?'))
        return RemotePath.resolveLink(cwd, decoded)
    }

    suspend fun fetch(ref: String, cwd: String, id: String, force: Boolean = false,
                      maxSize: Long = vault.budget): Asset = withContext(Dispatchers.IO) {
        val key = resolve(ref, cwd)
        if (!force) vault.lookup(key)?.let { return@withContext it }
        mediaLocks[key.hashCode() and 63].withLock {
            if (!force) vault.lookup(key)?.let { return@withContext it }
            val asset = mediaTransfers.withPermit {
                if (key.startsWith("image-ref:")) {
                    val meta = Json(key.removePrefix("image-ref:"))
                    val params = obj("threadId" to id, "turnId" to meta.getString("turnId"),
                        "itemId" to meta.getString("itemId"), "index" to meta.getInt("index"),
                        "sourceKey" to meta.str("sourceKey").ifBlank { null })
                    val response = wire.call("thread/images/read", params)
                    val url = response.str("url", "data:image/png;base64," + response.str("result"))
                    checkNotNull(HistoryParser(vault).media(url, "image").asset)
                } else {
                    checkNotNull(remote?.takeIf { online }) { "Offline and not yet cached" }
                        .fetch(key, vault, maxSize, folders) { ensureActive() }
                }
            }
            vault.bind(key, asset)
            asset
        }
    }
    suspend fun preview(path: String?, asset: Asset?, video: Boolean): MediaPreview? = withContext(Dispatchers.IO) {
        val key = asset?.digest ?: path ?: return@withContext null
        mediaLocks[key.hashCode() and 63].withLock {
            MediaPreview.cached(vault, key)?.let { return@withContext it }
            mediaTransfers.withPermit {
                val local = asset?.let(vault::resolve)
                val info = if (local != null) MediaPreview.extract(video) { setDataSource(local.path) }
                    else if (path != null && online && readable(path))
                        remote?.preview(path, video, folders) { ensureActive() }
                    else null
                if (info != null && (!video || info.poster != null)) info.cache(vault, key)
                info
            }
        }
    }

    var download by mutableStateOf<Asset?>(null)

    fun link(ref: String, base: String, id: String = "", force: Boolean = false, fromReport: Boolean = false,
             onLoaded: ((Asset) -> Unit)? = null) {
        if (runCatching { LocalUrl.parse(ref) }.isSuccess) { app.linkPrompt = ref; return }
        if (ref.startsWith("https://", true) || ref.startsWith("http://", true)) { app.external = ref; return }
        val current = app.viewer
        app.transfer("Opening file") {
            val path = resolve(ref, base)
            if (fromReport && !force && current != null) {
                val previous = generateSequence(current) { it.parent }
                    .firstOrNull { RemotePath.key(it.origin) == RemotePath.key(path) }
                if (previous != null) {
                    app.viewer = previous
                    return@transfer
                }
            }
            fun display(asset: Asset) {
                if (current !== app.viewer) return
                val parent = when {
                    fromReport -> current
                    force -> current?.parent
                    else -> null
                }
                if (onLoaded != null) onLoaded(asset)
                else show(asset, path, force, link = sourceLink(ref, path), parent = parent)
            }
            if (!force) {
                val cached = withContext(Dispatchers.IO) {
                    val saved = if (fromReport && current != null) vault.lookup(current.manifestKey(path)) else null
                    saved ?: vault.lookup(path)
                }
                if (cached != null) { display(cached); return@transfer }
            }
            if (online && !path.startsWith("image-ref:") && !readable(path)) {
                requestFolder(path.substringBeforeLast('/', "")) { link(ref, base, id, force, fromReport, onLoaded) }
                return@transfer
            }
            try {
                display(fetch(ref, base, id, force))
            } catch (e: com.jcraft.jsch.SftpException) {
                error("Could not read ${RemotePath.native(path)} via SFTP. ${e.display()} Check the file and SSH account permissions.")
            }
        }
    }
    fun sample() {
        val row = ThreadRow.from(obj("id" to "welcome", "name" to "Reader preview", "cwd" to "/example", "preview" to "Markdown, documents and media"))
        val report = vault.document("<h1>Offline report</h1><p>This document is stored by its SHA-256 digest.</p><table><tr><th>Format</th><th>State</th></tr><tr><td>HTML</td><td>Available offline</td></tr></table>", "report.html")
        vault.bind("/example/report.html", report)
        index[row.id] = row
        rows = listOf(row)
        val first = Message("sample-start", "assistant", listOf(Part("## Reader preview\n\nThis local thread stays on your phone. Try **Markdown**, attach an image, audio clip or video, or open the report below.\n\n[Offline report](report.html)\n\n| Format | Viewer |\n|---|---|\n| Markdown | Inline |\n| HTML | WebView |")))
        val previous = vault.history(row.id)
        vault.persist(row.id, listOf(first) + previous.filterNot { it.id == first.id })
        enter(row)
    }
}
