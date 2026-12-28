package io.github.harryzhou2000.codex

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import java.io.File

private suspend fun Wire.readAccount() =
    RemoteAccount.from(call("account/read", obj("refreshToken" to false)))

class Workspace(app: Application) : AndroidViewModel(app) {
    val keys = Keys(app)
    private val prefs = app.getSharedPreferences("workspace", 0)
    private val storage = File(app.noBackupFilesDir, "hosts")
    private val resolver = app.contentResolver
    var accent by mutableIntStateOf(prefs.getInt("accent", 0))
    var hosts by mutableStateOf(JSONArray(prefs.getString("hosts", "[]")).objects().map(Host::from))
    var notice by mutableStateOf("")
    var pinCheck by mutableStateOf<Pair<Host, HostCheck>?>(null)
    var pending by mutableStateOf(false)
    var session by mutableStateOf<SessionState?>(null)
    var linkPrompt by mutableStateOf("")
    var external by mutableStateOf("")
    var viewer by mutableStateOf<Opened?>(null)
    var deviceKey by mutableStateOf("")
    var transfer by mutableStateOf("")
    private var connectionJob: Job? = null
    private var transferJob: Job? = null

    fun sendDefault(host: Host) = prefs.getString("send/${host.id}", null) ?: "Queue"
    fun saveDefault(host: Host, mode: String) {
        require(mode == "Queue" || mode == "Steer")
        prefs.edit().putString("send/${host.id}", mode).apply()
    }
    fun chooseColor(i: Int) {
        accent = i
        prefs.edit().putInt("accent", i).apply()
    }
    private fun persist(host: Host) {
        hosts = listOf(host) + hosts.filterNot { it.id == host.id }
        prefs.edit().putString("hosts", JSONArray(hosts.map(Host::json)).toString()).apply()
    }
    fun forget(host: Host) {
        if (host.id == session?.host?.id) disconnect()
        hosts = hosts.filterNot { it.id == host.id }
        prefs.edit().remove(host.id.digest()).remove("send/${host.id}")
            .putString("hosts", JSONArray(hosts.map(Host::json)).toString()).apply()
        task {
            withContext(Dispatchers.IO) {
                keys.delete(host.id)
                storage.resolve(host.id.digest()).deleteRecursively()
            }
        }
    }
    fun task(action: suspend CoroutineScope.() -> Unit) = viewModelScope.launch {
        try { action() } catch (e: CancellationException) { throw e }
        catch (e: Exception) { notice = e.display() }
    }
    fun publicKey(id: String) {
        deviceKey = ""
        task { deviceKey = withContext(Dispatchers.IO) { keys.publicLine(id) } }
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
        pending = true
        connectionJob = task {
            var remote: Remote? = null
            try {
                require(host.port in 1..65535 && host.user.isNotBlank() && host.address.isNotBlank())
                val result = withContext(Dispatchers.IO) {
                    if (offline) null else Remote(host) { keys.attach(it, host, password) }.also { remote = it }.connect()
                }
                val profile = host.id.digest()
                val owner = if (result != null) remote!!.wire.readAccount() else null
                val scope = if (result != null) {
                    listOf(host.user, host.address, host.port, host.fingerprint, result.str("codexHome"), owner?.scope).joinToString("\u0000").digest()
                        .also { prefs.edit().putString(profile, it).apply() }
                } else prefs.getString(profile, "offline")!!
                val vault = withContext(Dispatchers.IO) { Vault(storage.resolve(profile).resolve(scope)) }
                val opened = SessionState(this@Workspace, host, remote, vault, result?.str("platformOs").orEmpty(), owner)
                session = opened
                if (!offline) persist(host)
                opened.load()
                remote = null
            } catch (e: HostCheck) {
                pinCheck = host to e
            } finally {
                pending = false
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
        pending = false
    }
    fun sample() {
        disconnect()
        val host = Host("demo", "Sample workspace", 22, "local", "")
        val vault = Vault(storage.resolve("demo"))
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
    fun pick(chat: Chat, uris: List<Uri>) = transfer("Preparing attachments") {
        uris.forEach { uri ->
            val asset = withContext(Dispatchers.IO) {
                val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                } ?: "attachment"
                checkNotNull(resolver.openInputStream(uri)).use {
                    chat.state.vault.ingest(it, name, resolver.getType(uri).orEmpty()) { ensureActive() }
                }
            }
            chat.state.vault.hold(asset)
            chat.files = chat.files + asset
        }
    }
    override fun onCleared() { disconnect() }
}

fun Exception.display() = (message ?: javaClass.simpleName).take(400)
data class Opened(val asset: Asset, val origin: String, val revision: Long = 0)
data class Approval(val id: Any, val method: String, val params: Json)

class SessionState(
    val app: Workspace, val host: Host, val remote: Remote?, val vault: Vault, val os: String,
    initialAccount: RemoteAccount? = null
) {
    var account by mutableStateOf(initialAccount)
        private set
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var online by mutableStateOf(remote != null)
    val demo = host.id == "demo"
    val experimental = remote?.experimental == true
    val wire get() = checkNotNull(remote?.wire?.takeIf { online }) { "Offline" }
    var rows by mutableStateOf(listOf<ThreadRow>())
    var projects by mutableStateOf(Projects())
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
    var directoryBusy by mutableStateOf(false)
    var forward by mutableStateOf<Pair<LocalUrl, Int>?>(null)
    var approvals by mutableStateOf(listOf<Approval>())
    var defaultMode by mutableStateOf(app.sendDefault(host))
        private set
    fun chooseDefault(mode: String) {
        app.saveDefault(host, mode)
        defaultMode = mode
    }
    var queueEnabled by mutableStateOf(experimental)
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
        try { action() } catch (e: TimeoutCancellationException) { app.notice = "Request timed out. Check the thread before retrying." }
        catch (e: CancellationException) { throw e } catch (e: Exception) { app.notice = e.display() }
    }
    fun load() {
        job {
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
        if (remote != null) job {
            try {
                for (event in remote.wire.events) {
                    try {
                        val method = event.str("method")
                        val p = event.optJSONObject("params") ?: continue
                        if (event.has("id")) {
                            if (method in setOf("item/commandExecution/requestApproval", "item/fileChange/requestApproval", "item/tool/requestUserInput"))
                                approvals = approvals + Approval(event.get("id"), method, p)
                            else remote.wire.unsupported(event.get("id"))
                            continue
                        }
                        val id = p.str("threadId", p.optJSONObject("thread")?.str("id").orEmpty())
                        when (method) {
                            "project/changed" -> loadProjects()
                            "thread/project/updated" -> index[id]?.let {
                                remember(ThreadRow.from(Json(it.raw.toString()).put("projectId", p.opt("projectId"))))
                            }
                            "account/updated" -> if (account != null) {
                                val next = remote.wire.readAccount()
                                if (next.scope != account?.scope) {
                                    app.disconnect()
                                    app.notice = "Host account changed. Reconnect to open its separate local history."
                                    return@job
                                }
                                account = next
                            }
                            "thread/status/changed" -> index[id]?.let {
                                remember(ThreadRow.from(Json(it.raw.toString()).put("status", p.get("status"))))
                            }
                            "thread/name/updated" -> index[id]?.let {
                                remember(ThreadRow.from(Json(it.raw.toString()).put("name", p.str("threadName", p.str("name")))))
                            }
                            "serverRequest/resolved" -> approvals = approvals.filterNot { it.id.toString() == p.str("requestId") }
                        }
                        chats[id]?.event(method, p)
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { app.notice = e.display() }
                }
            } finally {
                online = false
                forward = null
                approvals = emptyList()
                chats.values.forEach { it.joined = false; it.active = "" }
                if (isActive) app.notice = "Connection closed. Cached history is available."
                withContext(NonCancellable + Dispatchers.IO) { remote.close() }
            }
        }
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

    fun refresh(more: Boolean = false) {
        val serial = ++request
        val term = search.trim()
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
                    "cursor" to cursor.ifBlank { null }, "sortKey" to order.key,
                    "sortDirection" to order.dir)
                val page = wire.call(if (full) "thread/search" else "thread/list", args)
                if (serial != request) return@job
                val data = page.entries().map { ThreadRow.from(it.optJSONObject("thread") ?: it) }
                data.forEach(::remember)
                rows = ((if (more) rows else emptyList()) + data).distinctBy { it.id }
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
    fun create(cwd: String, projectId: String = "") = job {
        val result = wire.call("thread/start", obj("cwd" to cwd.ifBlank { null }, "projectId" to projectId.ifBlank { null }))
        enter(ThreadRow.from(result.getJSONObject("thread")), joined = result, fresh = true)
    }

    fun browse(directory: String) = job {
        val path = RemotePath.absolute(directory)
        folder = path
        entries = emptyList()
        directoryBusy = true
        try {
            val data = withContext(Dispatchers.IO) { checkNotNull(remote).list(path) }
            if (folder == path) entries = data
        } finally { if (folder == path) directoryBusy = false }
    }
    fun relay(link: String) = job {
        val target = LocalUrl.parse(link)
        stopRelay()
        val port = withContext(Dispatchers.IO) { checkNotNull(remote).forward(target) }
        forward = target to port
        timer = job { delay(10 * 60 * 1000L); stopRelay() }
    }
    fun stopRelay() {
        timer?.cancel()
        val port = forward?.second ?: return
        forward = null
        job { withContext(Dispatchers.IO) { remote?.stopForward(port) } }
    }
    fun close() {
        scope.cancel()
        online = false
        remote?.let { r -> Thread { runCatching { r.close() } }.start() }
    }
    fun show(asset: Asset, origin: String = "", refresh: Boolean = false) {
        app.viewer = Opened(asset, origin, if (refresh) System.nanoTime() else 0)
    }

    fun resolve(ref: String, cwd: String): String {
        if (ref.startsWith("image-ref:") || ref.startsWith("sample:")) return ref
        val decoded = Uri.decode(ref.substringBefore('#').substringBefore('?'))
        return RemotePath.join(cwd, decoded)
    }

    suspend fun fetch(ref: String, cwd: String, id: String, force: Boolean = false,
                      maxSize: Long = 512L shl 20): Asset = withContext(Dispatchers.IO) {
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
                        .fetch(key, vault, maxSize) { ensureActive() }
                }
            }
            vault.bind(key, asset)
            asset
        }
    }
    fun link(ref: String, base: String, id: String = "", force: Boolean = false) {
        if (runCatching { LocalUrl.parse(ref) }.isSuccess) { app.linkPrompt = ref; return }
        if (ref.startsWith("https://") || ref.startsWith("http://")) { app.external = ref; return }
        app.transfer("Opening file") { show(fetch(ref, base, id, force), resolve(ref, base), force) }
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
