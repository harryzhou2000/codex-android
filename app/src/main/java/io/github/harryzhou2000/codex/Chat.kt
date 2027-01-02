package io.github.harryzhou2000.codex

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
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
    var following by mutableStateOf(false)
        private set
    var sending by mutableStateOf(false)
    var cursor by mutableStateOf("")
    var active by mutableStateOf("")
    private var progressItem = ""
    private var progress by mutableStateOf("")
    private data class Summary(val turn: String, val id: String, val index: Int, val text: String)
    private var summary by mutableStateOf<Summary?>(null)
    private fun summaryOf(data: Json, turn: String): Summary? {
        if (data.str("type") != "reasoning") return null
        val parts = data.optJSONArray("summary")?.strings().orEmpty()
        return Summary(turn, data.str("id"), parts.lastIndex, parts.lastOrNull().orEmpty().takeLast(512))
    }
    val activity: String? get() {
        if (!state.online && !state.demo || active.isBlank()) return null
        if (row.status == "active · approval") return "Waiting for approval"
        if (row.status == "active · input") return "Waiting for input"
        if (progress.isNotBlank()) return progress
        summary?.takeIf { it.turn == active }?.let {
            return it.text.lineSequence().lastOrNull { line -> line.isNotBlank() }
                ?.trim('*', ' ')?.take(160)?.ifBlank { "Thinking" } ?: "Thinking"
        }
        val latest = messages.lastOrNull { it.turn == active }
        return when {
            latest?.role == "command" && latest.inProgress -> "Running ${latest.text}"
            latest?.role == "tool" && latest.inProgress -> toolActivity(latest.text).take(160)
            latest != null && latest.inProgress && latest.isAction -> latest.actionTitle().take(160)
            else -> "Thinking"
        }
    }
    var stoppedTurn by mutableStateOf<Json?>(null)
        private set
    private var turnVersion = 0
    private var composer by mutableStateOf(state.vault.draft(id))
    val editor = TextFieldState(composer.text)
    var preparingImages by mutableIntStateOf(0)
    init { composer.files.forEach(state.vault::hold) }
    var draft: String
        get() = editor.text.toString()
        set(value) { updateComposer(composer.copy(text = value)) }
    var files: List<Asset>
        get() = composer.files
        set(value) { updateComposer(Draft(draft, value)) }

    fun syncDraft() {
        if (draft != composer.text) updateComposer(composer.copy(text = draft))
    }

    private fun updateComposer(value: Draft) {
        if (draft != value.text) editor.setTextAndPlaceCursorAtEnd(value.text)
        if (composer == value) return
        composer = value
        state.saveDraft(id, value)
    }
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
    var expandedActions by mutableStateOf(emptySet<String>())
    var firstVisible = 0
    var firstOffset = 0
    private var saved: Job? = null
    private var queueRequest = 0
    private var opened = false
    private var inMutation = false
    val locked get() = state.locks[id] == true
    val writable get() = state.demo || (state.online && joined && !locked && !row.restricted)
    val canQueue get() = state.demo || (state.online && state.queueEnabled && !row.restricted && !state.archived)
    val canSteerWithoutJoin get() = !joined && !state.demo && state.online && !row.restricted &&
        !state.archived && validSteerTarget(id) && state.steering?.check?.ready == true
    val canSteer get() = canSteerWithoutJoin || (writable && active.isNotBlank())
    val viewing get() = !writable && (canQueue || canSteerWithoutJoin)
    internal var steerReceipt by mutableStateOf<SteerReceipt?>(null)
    var queuedRemotely by mutableStateOf(false)
        private set
    private fun canSubmit(mode: String) = when (mode) {
        "Queue" -> canQueue
        "Steer" -> canSteer
        "Send" -> writable
        else -> false
    }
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
        else -> "Viewing only"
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
            identifyTurn()
        }
        loadGoal()
        loadQueue()
    }

    private suspend fun latestTurn() = request("thread/turns/list",
        obj("limit" to 1, "sortDirection" to "desc", "itemsView" to "notLoaded")).entries().firstOrNull()

    private fun updateTurn(turn: Json?) {
        // A reconnect can re-read the same stopped turn while Resume checks it.
        // A duplicate observation must not invalidate that check.
        val stopped = stoppedTurn
        if (active.isBlank() && stopped != null && turn != null && turn.str("id") == stopped.str("id") &&
            turn.str("status") == stopped.str("status")) {
            stoppedTurn = turn
            return
        }
        turnVersion++
        val next = turn?.takeIf { it.str("status") == "inProgress" }?.str("id").orEmpty()
        if (active != next || next.isEmpty()) {
            progressItem = ""
            progress = ""
            if (next.isEmpty() || summary?.turn != next) summary = null
        }
        active = next
        stoppedTurn = turn?.takeIf { it.str("status") in setOf("interrupted", "failed") }
    }

    private suspend fun identifyTurn() {
        val version = turnVersion
        val source = state.remote
        val latest = latestTurn()
        if (version == turnVersion && state.remote === source) updateTurn(latest)
    }

    private var ownerCheck: Job? = null
    fun followOwner() {
        if (joined || !state.online || state.remote == null || sending || loading || ownerCheck?.isActive == true) return
        loadQueue()
        ownerCheck = state.job {
            identifyTurn()
            if (!joined && state.chat === this@Chat) history(older = false, follow = true)
        }
    }

    // A continuation is a new, user-requested turn. It must never consume the current draft.
    val continuation = "Continue from where you stopped. Check the current state before repeating any work."
    fun resumeWork(expected: String) = mutate {
        val version = turnVersion
        val connection = state.remote
        val latest = latestTurn()
        check(version == turnVersion && latest?.str("id") == expected &&
            latest.str("status") in setOf("interrupted", "failed") && active.isBlank() &&
            stoppedTurn?.str("id") == expected && writable && state.chat === this@Chat &&
            state.remote === connection) { "The turn changed. Refresh before resuming." }
        val args = obj("clientUserMessageId" to UUID.randomUUID().toString(),
            "input" to JSONArray().put(textPart(continuation)))
        val result = try { request("turn/start", args) }
        catch (e: RpcError) { throw e }
        catch (e: Exception) {
            state.app.notice = "Resume delivery unknown. Check history before retrying."
            return@mutate
        }
        if (version == turnVersion) updateTurn(result.getJSONObject("turn"))
    }

    private var turnPages = false
    private suspend fun historyPage(older: Boolean, limit: Int = 40): Json {
        val params = obj("limit" to limit, "sortDirection" to "desc",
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

    fun history(older: Boolean = true, follow: Boolean = false) {
        if (loading || !state.online || (older && cursor.isEmpty())) return
        following = follow
        loading = true
        state.job {
            try {
                // Probe just the last item while waiting for a different writer.
                if (follow && !turnPages) {
                    val latest = historyPage(false, 1).entries().firstOrNull() ?: return@job
                    val item = latest.getJSONObject("item")
                    if (summary?.id == item.str("id") && summary?.turn == active && latest.str("turnId") == active &&
                        item.str("type") == "reasoning") {
                        summary = summaryOf(item, active)
                        return@job
                    }
                    val tail = messages.lastOrNull()
                    if (tail != null && latest.str("turnId") == tail.turn && item.str("id") == tail.id &&
                        item.str("status") == tail.delivery && (!item.has("text") || item.str("text").trim() == tail.text)) return@job
                }
                val page = historyPage(older)
                val loaded = withContext(Dispatchers.Default) {
                    page.entries().asReversed().mapNotNull {
                        parser.parse(it.getJSONObject("item"), it.str("turnId"), it)?.copy(deferred = it.optBoolean("outputDeferred"))
                    }
                }
                if (follow && (joined || sending || state.chat !== this@Chat)) return@job
                // Another writer may own the stream. Only its newest item can
                // describe current work. Paging backwards never changes it.
                if (!older && progressItem.isEmpty()) {
                    summary = page.entries().firstOrNull()?.takeIf {
                        it.str("turnId") == active || (active.isBlank() && row.active)
                    }?.let { summaryOf(it.getJSONObject("item"), it.str("turnId")) }
                }
                val before = messages
                if (follow && loaded.isEmpty() && before.isNotEmpty()) return@job
                // A different server owns the event stream. Keep paged history and its
                // cursor when the new page overlaps, otherwise start at the newest page.
                val overlap = if (follow) before.indexOfFirst { it.timelineKey == loaded.firstOrNull()?.timelineKey } else -1
                messages = if (older) {
                    val known = before.map { it.turn to it.id }.toSet()
                    loaded.filterNot { (it.turn to it.id) in known } + before
                } else {
                    val pending = before.filter { it.client.isNotBlank() && it.delivery.isNotBlank() }
                    val merged = if (joined) before.filter { it.turn == active && active.isNotEmpty() } else emptyList()
                    val pageItems = if (overlap < 0) loaded else before.take(overlap) + loaded
                    (pending + merged).fold(pageItems) { acc, it ->
                        if (acc.any { m -> m.id == it.id || it.client.isNotBlank() && m.client == it.client }) acc else acc + it
                    }
                }
                if (overlap < 0) cursor = page.str("nextCursor")
                if (before != messages) snapshot()
            } finally { loading = false; following = false }
        }
    }

    fun expand(message: Message) {
        if (!message.deferred || !state.online) return
        state.job {
            val full = request("thread/items/read", obj("turnId" to message.turn, "itemIds" to JSONArray(listOf(message.id))))
            val entry = full.entries().firstOrNull() ?: return@job
            parser.parse(entry.getJSONObject("item"), message.turn, entry)?.let { messages = messages.merge(it) }
            snapshot()
        }
    }

    private fun accept(result: Json) {
        settings = result
        joined = true
        steerReceipt = null
        queuedRemotely = false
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
        if (!row.active) state.job { identifyTurn() }
        history(false)
    }
    var leaving = false
        private set
    fun detach() = mutate(false) {
        leaving = true
        try {
            request("thread/unsubscribe")
            joined = false
            active = ""
        } finally { leaving = false }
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
                state.app.notice = when {
                    canSteerWithoutJoin && canQueue -> "Another client owns this session. Use the arrow beside the send button to queue or steer without joining."
                    canSteerWithoutJoin -> "Another client owns this session. You can steer it without joining."
                    canQueue -> "Another client owns this session. Type a follow-up and tap Queue. Join is only needed for direct control."
                    else -> "Another client owns this session. Retry once it releases the session."
                }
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

    suspend fun related() {
        val found = mutableListOf<ThreadRow>()
        var partial = !state.online || !state.experimental
        if (!partial) {
            val connection = state.wire
            for (field in listOf("parentThreadId", "attachedToThreadId")) {
                var cursor = ""
                var count = 0
                try {
                    do {
                        val page = connection.call("thread/list", relatedQuery(field, id, cursor))
                        val rows = page.entries().map(ThreadRow::from)
                        if (rows.any { (if (field == "parentThreadId") it.parent else it.attached) != id }) {
                            partial = true
                            break
                        }
                        found += rows
                        count += rows.size
                        cursor = page.str("nextCursor")
                    } while (cursor.isNotBlank() && count < 500 && rows.isNotEmpty())
                    if (cursor.isNotBlank()) partial = true
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    partial = true
                }
            }
            if (connection !== state.remote?.wire) return
        }
        val cached = if (partial) state.rows + relations else emptyList()
        relations = (found + cached).filter { it.parent == id || it.attached == id }.distinctBy { it.id }
        relationNote = if (partial) "Some related chats may be unavailable." else ""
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
        if (!canSubmit(mode) || sending || inMutation || preparingImages > 0 || (draft.isBlank() && files.isEmpty())) return
        val helper = if (mode == "Steer" && canSteerWithoutJoin) state.steering else null
        val target = active
        val connection = state.remote
        val text = draft
        val selected = files
        val bundle = try { selected.documentFolder() } catch (e: IllegalArgumentException) {
            state.app.notice = e.display()
            return
        }
        val client = UUID.randomUUID().toString()
        val caps = capabilities
        val pending = Message(client, "user", listOfNotNull(text.takeIf { it.isNotBlank() }?.let { Part(it) }) +
            selected.map { asset ->
                val path = bundle?.let { "${if (state.demo) "/example" else (connection?.uploadDirectory ?: state.host.upload).trimEnd('/', '\\')}/$it/${asset.name}" }
                Part(asset = asset, ref = path.orEmpty())
            }, client = client, delivery = if (selected.isEmpty()) "Sending" else "Uploading")
        state.app.transfer(if (selected.isEmpty()) "Sending" else "Uploading") {
            var submitted = false
            sending = true
            steerReceipt = null
            messages = messages + pending
            try {
                val input = JSONArray()
                if (text.isNotBlank()) input.put(textPart(text))
                if (!state.demo) {
                    selected.forEachIndexed { i, asset ->
                        val path = withContext(Dispatchers.IO) {
                            checkNotNull(connection).upload(asset, state.vault, bundle) { sent ->
                                ensureActive()
                                state.app.transfer = "File ${i + 1}/${selected.size} · ${sent * 100 / asset.size.coerceAtLeast(1)}%"
                            }
                        }
                        val kind = asset.mime.substringBefore('/')
                        if (helper == null && kind in caps && kind in setOf("image", "audio")) {
                            input.put(obj("type" to if (kind == "image") "localImage" else "localAudio", "path" to path))
                        } else {
                            val link = android.net.Uri.encode(path.replace('\\', '/'), "/:").replace(")", "%29").replace("(", "%28")
                            val label = asset.name.replace("[", "\\[").replace("]", "\\]")
                            val embed = if (kind in setOf("image", "video", "audio")) "!" else ""
                            input.put(textPart("\n$embed[$label]($link)"))
                        }
                    }
                    check(canSubmit(mode) && state.remote === connection && state.chat == this@Chat && caps == capabilities) { "Destination changed. Review draft." }
                }
                if (helper != null) {
                    // The helper owns the entire hook → queue decision. No thread/resume,
                    // interrupt, turn/steer or second submission on any outcome.
                    state.app.transfer = "Checking hook trust"
                    val body = input.objects().joinToString("") { it.str("text") }
                    val receipt = helper.send(id, body) {
                        check(canSteerWithoutJoin && state.steering === helper && state.remote === connection &&
                            state.chat === this@Chat && state.app.session === state) { "Destination changed. Review draft." }
                        state.app.transfer = "Waiting for remote steering"
                        submitted = true
                    }
                    messages = messages.filterNot { it.id == client }
                    steerReceipt = receipt
                    queuedRemotely = receipt.queued
                    if (state.remote === connection && state.online && connection != null) loadQueue()
                } else if (!state.demo) {
                    check(mode != "Steer" || joined) { "Session changed. Review your draft." }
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
                    val sentVersion = turnVersion
                    val result = request(method, args)
                    if (mode == "Queue") {
                        messages = messages.filterNot { it.id == client }
                        queuedRemotely = !joined
                        android.widget.Toast.makeText(state.app.getApplication<android.app.Application>(),
                            "Queued on host", android.widget.Toast.LENGTH_SHORT).show()
                        loadQueue()
                    } else {
                        result.optJSONObject("turn")?.let { if (sentVersion == turnVersion) updateTurn(it) }
                        messages = messages.map { if (it.id == client) it.copy(delivery = "") else it }
                    }
                } else {
                    if (bundle != null) withContext(Dispatchers.IO) {
                        selected.forEach { state.vault.bind("/example/$bundle/${it.name}", it) }
                    }
                    messages = messages.merge(pending.copy(delivery = "Local"))
                }
                updateComposer(Draft(if (draft == text) "" else draft, files.drop(selected.size)))
                selected.forEach(state.vault::release)
            } catch (e: Exception) {
                val unknown = submitted && e !is RpcError && e !is SteerRejected
                messages = if (unknown && helper == null) messages.map { if (it.id == client) it.copy(delivery = "Delivery unknown") else it }
                    else messages.filterNot { it.id == client }
                if (unknown && helper != null) state.app.notice =
                    "Steering delivery is uncertain. Your draft is saved. Check the thread and host queue before resending."
                else if (unknown) state.app.notice = "Delivery unknown. Check history before retrying."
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
        if (turn.isNotEmpty() && active == turn) {
            val data = p.optJSONObject("item")
            when (method) {
                "item/started" -> {
                    progressItem = data?.str("id").orEmpty()
                    summary = data?.let { summaryOf(it, turn) }
                    progress = when (data?.str("type")) {
                        "commandExecution" -> "Running " + data.str("command").lineSequence().first().take(100)
                        "fileChange" -> "Editing files"
                        "imageView" -> "Viewing image"
                        "webSearch" -> "Searching the web"
                        "mcpToolCall", "dynamicToolCall" -> toolActivity(data.str("tool")).take(80)
                        "agentMessage", "plan" -> "Writing"
                        "collabAgentToolCall" -> "Working with agents"
                        else -> ""
                    }
                }
                "item/mcpToolCall/progress" -> if (item == progressItem)
                    progress = p.str("message").trim().take(140)
                "item/reasoning/summaryTextDelta" -> if (item.isNotBlank() && (progressItem.isEmpty() || item == progressItem)) {
                    val index = p.optInt("summaryIndex")
                    val previous = summary?.takeIf { it.turn == turn && it.id == item && it.index == index }
                    progressItem = item
                    summary = Summary(turn, item, index, (previous?.text.orEmpty() + p.str("delta")).takeLast(512))
                }
                "item/completed" -> if (data != null && (data.str("id") == progressItem || progressItem.isEmpty())) {
                    if (data.str("type") == "reasoning") {
                        val final = summaryOf(data, turn)
                        if (!final?.text.isNullOrBlank()) summary = final
                    }
                    progressItem = ""
                    progress = ""
                }
            }
        }
        when (method) {
            "thread/closed" -> { joined = false; active = ""; summary = null }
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
            "turn/started" -> {
                updateTurn(p.getJSONObject("turn"))
                state.includeRunningSessions()
                rerouted = ""
            }
            "turn/completed" -> {
                val result = p.getJSONObject("turn")
                if (active.isBlank() || result.str("id") == active) updateTurn(result)
                loadQueue()
                if (goalError.isNotBlank()) loadGoal()
                if (state.rows.none { it.id == id }) state.refresh()
                snapshot()
            }
            "item/started", "item/completed" -> {
                val data = p.getJSONObject("item")
                withContext(Dispatchers.Default) { parser.parse(data, turn, p) }?.let {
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

// Unfiltered thread/list defaults to interactive sources and can hide spawned agents.
internal fun allThreadSources() = JSONArray(listOf("cli", "vscode", "exec", "appServer", "subAgent",
    "subAgentReview", "subAgentCompact", "subAgentThreadSpawn", "subAgentOther", "unknown"))

internal fun relatedQuery(field: String, id: String, cursor: String) = obj(
    field to id, "modelProviders" to JSONArray(), "currentAccountOnly" to true,
    "sourceKinds" to allThreadSources(), "sortKey" to "recency_at", "sortDirection" to "desc",
    "limit" to 60, "cursor" to cursor.ifBlank { null })
