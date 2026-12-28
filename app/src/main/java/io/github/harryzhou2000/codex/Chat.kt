package io.github.harryzhou2000.codex

import androidx.compose.runtime.*
import kotlinx.coroutines.*
import org.json.JSONArray
import java.util.UUID

class Chat(val state: SessionState, initial: ThreadRow) {
    val id = initial.id
    val parser = HistoryParser(state.vault)
    var row by mutableStateOf(initial)
    var messages by mutableStateOf(listOf<Message>())
    var joined by mutableStateOf(false)
    var loading by mutableStateOf(false)
    var sending by mutableStateOf(false)
    var cursor by mutableStateOf("")
    var active by mutableStateOf("")
    var draft by mutableStateOf("")
    var files by mutableStateOf(listOf<Asset>())
    var queue by mutableStateOf(listOf<Json>())
    var goal by mutableStateOf<Json?>(null)
    var goalError by mutableStateOf("")
    var settings by mutableStateOf(Json())
    var instantInterrupt by mutableStateOf<Boolean?>(null)
        private set
    fun readInterruptSetting() {
        if (!joined || !state.online) return
        state.job {
            instantInterrupt = try {
                request("experimentalFeature/list", obj("names" to JSONArray().put("instant_interrupt")))
                    .entries().firstOrNull { it.str("name") == "instant_interrupt" }?.opt("enabled") as? Boolean
            } catch (_: RpcError) { null }
        }
    }
    var profiles by mutableStateOf(listOf<Json>())
    var models by mutableStateOf(listOf<Json>())
    var policy by mutableStateOf(Json())
    var usage by mutableStateOf<Usage?>(null)
    var rerouted by mutableStateOf("")
    var relations by mutableStateOf(listOf<ThreadRow>())
    var relationNote by mutableStateOf("")
    var firstVisible = 0
    var firstOffset = 0
    private var saved: Job? = null
    private var queueRequest = 0
    private var opened = false
    private var inMutation = false
    val locked get() = state.locks[id] == true
    val writable get() = state.demo || (state.online && joined && !locked && !row.restricted)
    val model get() = settings.str("model", row.model)
    val effort get() = settings.str("effort", settings.str("reasoningEffort", row.effort))
    val permission get() = settings.optJSONObject("activePermissionProfile")?.str("id")
        ?: (settings.optJSONObject("sandboxPolicy") ?: settings.optJSONObject("sandbox"))?.str("type").orEmpty()
    val capabilities get() = models.find { it.str("model") == model || it.str("id") == model }
        ?.optJSONArray("inputModalities")?.strings().orEmpty()
    val badge get() = when {
        state.demo -> "Local preview"
        !state.online -> "Offline"
        locked -> "Locked elsewhere"
        row.restricted -> "Input restricted"
        joined -> if (active.isNotBlank()) "Running" else "Joined"
        else -> "Read only · lock unchecked"
    }
    private suspend fun request(name: String, args: Json = Json()) = state.wire.call(name, args.put("threadId", id))
    private fun snapshot() {
        saved?.cancel()
        saved = state.job {
            delay(180)
            val data = messages
            withContext(Dispatchers.IO) { state.vault.persist(id, data) }
        }
    }

    fun open(resume: Json?, fresh: Boolean) {
        resume?.let { accept(it) }
        if (opened) return
        opened = true
        // A newly created thread has no persisted history until the first input.
        if (fresh) return
        state.job {
            val history = withContext(Dispatchers.IO) { state.vault.history(id) }
            if (messages.isEmpty()) messages = history
            if (state.online) refresh()
        }
    }

    fun refresh() {
        if (!state.online) return
        history(false)
        state.job {
            state.remember(ThreadRow.from(request("thread/read").getJSONObject("thread")))
            if (row.active) identifyTurn()
        }
        loadGoal()
        loadQueue()
    }

    private suspend fun identifyTurn() {
        val latest = request("thread/turns/list", obj("limit" to 2, "sortDirection" to "desc", "itemsView" to "notLoaded"))
        active = latest.entries().firstOrNull { it.str("status") == "inProgress" }?.str("id").orEmpty()
    }

    private var turnPages = false
    private suspend fun historyPage(older: Boolean): Json {
        val params = obj("limit" to 40, "sortDirection" to "desc",
            "cursor" to cursor.takeIf { older }, "deferImages" to state.experimental.takeIf { it })
        if (!turnPages) {
            try { return request("thread/items/list", params) }
            catch (e: RpcError) {
                if (e.code != -32601 && !e.message.contains("not supported")) throw e
                turnPages = true
                params.remove("cursor")
            }
        }
        val turns = request("thread/turns/list", params.put("limit", 6).put("itemsView", "full"))
        val items = JSONArray()
        turns.entries().forEach { turn ->
            turn.entries("items").asReversed().forEach { item ->
                items.put(obj("turnId" to turn.str("id"), "item" to item))
            }
        }
        return obj("data" to items, "nextCursor" to turns.str("nextCursor"))
    }

    fun history(older: Boolean = true) {
        if (loading || !state.online || (older && cursor.isEmpty())) return
        loading = true
        state.job {
            try {
                val page = historyPage(older)
                val loaded = withContext(Dispatchers.Default) {
                    page.entries().asReversed().mapNotNull {
                        parser.parse(it.getJSONObject("item"), it.str("turnId"))?.copy(deferred = it.optBoolean("outputDeferred"))
                    }
                }
                val before = messages
                messages = if (older) {
                    val known = before.map { it.turn to it.id }.toSet()
                    loaded.filterNot { (it.turn to it.id) in known } + before
                } else {
                    val pending = before.filter { it.client.isNotBlank() && it.delivery.isNotBlank() }
                    val merged = if (joined) before.filter { it.turn == active && active.isNotEmpty() } else emptyList()
                    (pending + merged).fold(loaded) { acc, it ->
                        if (acc.any { m -> m.id == it.id || it.client.isNotBlank() && m.client == it.client }) acc else acc + it
                    }
                }
                cursor = page.str("nextCursor")
                snapshot()
            } finally { loading = false }
        }
    }

    fun expand(message: Message) {
        if (!message.deferred || !state.online) return
        state.job {
            val full = request("thread/items/read", obj("turnId" to message.turn, "itemIds" to JSONArray(listOf(message.id))))
            val entry = full.entries().firstOrNull() ?: return@job
            parser.parse(entry.getJSONObject("item"), message.turn)?.let { messages = messages.merge(it) }
            snapshot()
        }
    }

    private fun accept(result: Json) {
        settings = result
        joined = true
        readInterruptSetting()
        state.locks.remove(id)
        state.remember(ThreadRow.from(result.getJSONObject("thread")))
        loadSettings()
        loadQueue()
        loadGoal()
        if (row.active) state.job { identifyTurn() }
    }
    fun join() = mutate(false) {
        if (joined) return@mutate
        val result = request("thread/resume", obj("excludeTurns" to true))
        accept(result)
        history(false)
    }
    fun detach() = mutate(false) {
        request("thread/unsubscribe")
        joined = false
        active = ""
    }
    private fun mutate(needsJoin: Boolean = true, operation: suspend () -> Unit) = state.job {
        check(!inMutation && !sending) { "Wait for the previous change" }
        check(!needsJoin || writable) { "Join before changing the session" }
        inMutation = true
        try { operation() }
        catch (e: RpcError) {
            if (e.writerConflict(id)) {
                state.locks[id] = true
                joined = false
                state.app.notice = "Another writer owns this thread. Its history stays readable."
            } else throw e
        } finally { inMutation = false }
    }

    fun manage(action: String, value: String = "") = mutate(false) {
        when (action) {
            "rename" -> {
                require(value.isNotBlank())
                request("thread/name/set", obj("name" to value.trim()))
                state.remember(ThreadRow.from(Json(row.raw.toString()).put("name", value.trim())))
            }
            "fork" -> {
                val response = request("thread/fork", obj("excludeTurns" to true, "lastTurnId" to value.ifBlank { null }))
                state.enter(ThreadRow.from(response.getJSONObject("thread")), true, response)
            }
            "archive", "unarchive" -> {
                request("thread/$action")
                if (state.chat == this) state.pop()
                joined = false
            }
        }
        state.refresh()
    }

    fun related() = state.job {
        val found = mutableListOf<ThreadRow>()
        var missing = false
        if (state.online && state.experimental) {
            for (field in listOf("parentThreadId", "attachedToThreadId")) {
                var next = ""
                try {
                    do {
                        val page = state.wire.call("thread/list", obj(field to id, "modelProviders" to JSONArray(),
                            "currentAccountOnly" to true, "limit" to 60, "cursor" to next.ifBlank { null }))
                        val data = page.entries()
                        if (data.any { it.str(field) != id }) { missing = true; break }
                        found += data.map(ThreadRow::from)
                        next = page.str("nextCursor")
                    } while (next.isNotBlank() && found.size < 500)
                } catch (_: RpcError) { missing = true }
            }
        } else missing = true
        relations = (found + state.rows.filter { it.parent == id || it.attached == id }).distinctBy { it.id }
        relationNote = if (missing) "Showing available links only" else if (relations.isEmpty()) "No saved children" else ""
    }

    private suspend fun pages(method: String, args: Json): List<Json> {
        val result = mutableListOf<Json>()
        var cursor = ""
        do {
            val page = state.wire.call(method, args.put("cursor", cursor.ifBlank { null }))
            result += page.entries()
            cursor = page.str("nextCursor")
        } while (cursor.isNotEmpty() && result.size < 1000)
        return result
    }
    fun loadSettings() {
        if (!state.online) return
        state.job { models = pages("model/list", obj("modelProvider" to row.provider.ifBlank { null })) }
        state.job { profiles = pages("permissionProfile/list", obj("cwd" to row.cwd.ifBlank { null })) }
        state.job { policy = state.wire.call("configRequirements/read").optJSONObject("requirements") ?: Json() }
    }
    fun change(args: Json, target: String) = mutate {
        require(state.experimental)
        if (target.isNotBlank()) {
            require(target == active && !args.has("permissions") && !args.has("approvalPolicy"))
            val status = request("turn/settings/update", args.put("turnId", target)).str("status")
            check(status == "applied") { "The selected turn is no longer available" }
            state.app.notice = "Applied to the current turn"
        } else {
            request("thread/settings/update", args)
            state.app.notice = "Future settings requested"
        }
    }

    private fun loadGoal() = state.job {
        try {
            goal = request("thread/goal/get").optJSONObject("goal")
            goalError = ""
        } catch (e: RpcError) { goalError = e.display() }
    }
    fun updateGoal(status: String, objective: String? = null, budget: Long? = null) = mutate {
        val args = obj("origin" to "user")
        if (status == "clear") request("thread/goal/clear", args)
        else {
            objective?.let { require(it.isNotBlank()); args.put("objective", it.trim()) }
            budget?.let { require(it > 0); args.put("tokenBudget", it) }
            request("thread/goal/set", args.put("status", status))
        }
        loadGoal()
    }

    fun loadQueue() {
        if (!state.queueEnabled) return
        val n = ++queueRequest
        state.job {
            try {
                val data = pages("thread/queue/list", obj("threadId" to id))
                if (n == queueRequest) queue = data
            } catch (e: RpcError) {
                if (e.code == -32601 || e.message.contains("queue is unavailable")) state.queueEnabled = false
            }
        }
    }
    fun queueAction(action: String, item: Json, text: String = "") = mutate {
        val key = item.str("id")
        val args = obj("queuedSubmissionId" to key)
        when (action) {
            "update" -> {
                require(text.isNotBlank() && item.entries("input").all { it.str("type") == "text" })
                args.put("input", JSONArray().put(textPart(text)))
            }
            "reorder" -> {
                val ids = queue.map { it.str("id") }.toMutableList()
                require(ids.remove(key))
                ids.add(0, key)
                args.remove("queuedSubmissionId")
                args.put("queuedSubmissionIds", JSONArray(ids))
            }
            "start" -> check(active.isBlank())
            "delete" -> Unit
            else -> error("Unknown queue action")
        }
        try { request("thread/queue/$action", args) } finally { loadQueue() }
    }
    fun interrupt(turn: String) = mutate {
        check(turn.isNotEmpty() && turn == active)
        request("turn/interrupt", obj("turnId" to turn))
        loadQueue()
    }
    fun removeFile(index: Int) {
        val updated = files.toMutableList()
        state.vault.release(updated.removeAt(index))
        files = updated
    }
    private fun textPart(text: String) = obj("type" to "text", "text" to text, "text_elements" to JSONArray())
    fun submit(mode: String) {
        if (!writable || sending || inMutation || (draft.isBlank() && files.isEmpty())) return
        val target = active
        val text = draft
        val selected = files
        val client = UUID.randomUUID().toString()
        val caps = capabilities
        val pending = Message(client, "user", listOfNotNull(text.takeIf { it.isNotBlank() }?.let { Part(it) }) +
            selected.map { Part(asset = it) }, client = client, delivery = if (selected.isEmpty()) "Sending" else "Uploading")
        state.app.transfer(if (selected.isEmpty()) "Sending" else "Uploading") {
            var submitted = false
            sending = true
            messages = messages + pending
            try {
                val input = JSONArray()
                if (text.isNotBlank()) input.put(textPart(text))
                if (!state.demo) {
                    selected.forEachIndexed { i, asset ->
                        val path = withContext(Dispatchers.IO) {
                            checkNotNull(state.remote).upload(asset, state.vault) { sent ->
                                ensureActive()
                                state.app.transfer = "File ${i + 1}/${selected.size} · ${sent * 100 / asset.size.coerceAtLeast(1)}%"
                            }
                        }
                        val kind = asset.mime.substringBefore('/')
                        if (kind in caps && kind in setOf("image", "audio")) {
                            input.put(obj("type" to if (kind == "image") "localImage" else "localAudio", "path" to path))
                        } else {
                            val link = path.replace('\\', '/').replace(" ", "%20").replace(")", "%29").replace("(", "%28")
                            input.put(textPart("\n[$kind file]($link)"))
                        }
                    }
                    check(writable && state.chat == this@Chat && caps == capabilities) { "Destination changed. Review draft." }
                    val args = obj("clientUserMessageId" to client, "input" to input)
                    val method = when (mode) {
                        "Steer" -> {
                            require(target.isNotBlank() && target == active) { "Turn changed. Review your draft." }
                            args.put("expectedTurnId", target)
                            "turn/steer"
                        }
                        "Queue" -> "thread/queue/add"
                        else -> {
                            require(active.isBlank() && !row.active) { "A turn is running. Choose Queue or Steer." }
                            "turn/start"
                        }
                    }
                    submitted = true
                    val result = request(method, args)
                    if (mode == "Queue") {
                        messages = messages.filterNot { it.id == client }
                        loadQueue()
                    } else {
                        result.optJSONObject("turn")?.let { active = it.str("id") }
                        messages = messages.map { if (it.id == client) it.copy(delivery = "") else it }
                    }
                } else messages = messages.merge(pending.copy(delivery = "Local"))
                if (draft == text) draft = ""
                selected.forEach(state.vault::release)
                files = files.drop(selected.size)
            } catch (e: Exception) {
                val unknown = submitted && e !is RpcError
                messages = if (unknown) messages.map { if (it.id == client) it.copy(delivery = "Delivery unknown") else it }
                    else messages.filterNot { it.id == client }
                if (unknown) state.app.notice = "Delivery unknown. Check history before retrying."
                else throw e
            } finally {
                sending = false
                snapshot()
            }
        }
    }

    suspend fun event(method: String, p: Json) {
        val turn = p.str("turnId")
        val item = p.str("itemId")
        when (method) {
            "thread/closed" -> { joined = false; active = "" }
            "thread/settings/updated" -> {
                val updated = p.getJSONObject("threadSettings")
                if (updated.str("model") != model) usage = null
                settings = updated
            }
            "model/rerouted" -> { rerouted = p.str("toModel"); usage = null }
            "thread/tokenUsage/updated" -> usage = p.optJSONObject("tokenUsage")?.let(Usage::from)
            "thread/goal/updated" -> { goal = p.optJSONObject("goal"); goalError = "" }
            "thread/goal/cleared" -> goal = null
            "thread/queue/changed" -> loadQueue()
            "thread/compacted" -> usage = null
            "turn/started" -> { active = p.getJSONObject("turn").str("id"); rerouted = "" }
            "turn/completed" -> {
                val result = p.getJSONObject("turn")
                if (result.str("id") == active) active = ""
                result.optJSONObject("error")?.let { state.app.notice = it.str("message") }
                loadQueue()
                if (goalError.isNotBlank()) loadGoal()
                if (state.rows.none { it.id == id }) state.refresh()
                snapshot()
            }
            "item/started", "item/completed" -> {
                val data = p.getJSONObject("item")
                withContext(Dispatchers.Default) { parser.parse(data, turn) }?.let {
                    messages = messages.merge(it)
                    if (method == "item/completed") snapshot()
                }
            }
            "item/agentMessage/delta", "item/plan/delta" -> {
                val prev = messages.lastOrNull { it.id == item && it.turn == turn }
                val text = prev?.text.orEmpty()
                messages = messages.merge(Message(item, "assistant", listOf(Part((prev?.parts?.firstOrNull()?.text ?: text) + p.str("delta"))), turn))
            }
            "item/commandExecution/outputDelta" -> messages.lastOrNull { it.id == item && it.turn == turn }?.let {
                messages = messages.merge(it.copy(detail = (it.detail + p.str("delta")).takeLast(256_000)))
            }
            "item/fileChange/patchUpdated" -> parser.parse(obj("id" to item, "type" to "fileChange",
                "changes" to p.optJSONArray("changes"), "status" to "inProgress"), turn)?.let { messages = messages.merge(it) }
        }
    }
}
