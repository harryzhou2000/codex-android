package io.github.harryzhou2000.codex

import androidx.compose.runtime.*
import org.json.JSONArray
import org.json.JSONObject

const val QUESTION = "item/tool/requestUserInput"
const val COMMAND = "item/commandExecution/requestApproval"
const val FILES = "item/fileChange/requestApproval"
const val PERMISSIONS = "item/permissions/requestApproval"
const val ELICIT = "mcpServer/elicitation/request"
const val LEGACY_COMMAND = "execCommandApproval"
const val LEGACY_PATCH = "applyPatchApproval"

class Approval(val id: Any, val method: String, val params: Json, val send: (Json) -> Unit) {
    val thread = params.str("threadId", params.str("conversationId"))
    val title = when (method) {
        QUESTION -> "Questions"
        FILES, LEGACY_PATCH -> "Review file changes"
        PERMISSIONS -> "Review permissions"
        ELICIT -> "Request from " + params.str("serverName", "tool")
        else -> when {
            params.has("networkApprovalContext") && !params.isNull("networkApprovalContext") -> "Review network access"
            params.str("kind") == "writeStdin" -> "Review terminal input"
            else -> "Review command"
        }
    }
    // Keep unfinished answers only for this live callback, including when minimized.
    val answers = mutableStateMapOf<String, String>()
    val selections = mutableStateMapOf<String, Set<String>>()
    val other = mutableStateMapOf<String, Boolean>()
    var page by mutableIntStateOf(0)
    val questions = params.entries("questions")
    val decisions: List<Decision> = decisionsFor(method, params)
    fun clearAnswers() {
        answers.clear()
        selections.clear()
        other.clear()
    }

    fun answerResult(): Json {
        require(method == QUESTION && questions.isNotEmpty())
        val data = Json()
        for (q in questions) {
            val key = q.getString("id")
            val value = answers[key].orEmpty()
            require(value.isNotBlank() && !data.has(key))
            val choices = q.entries("options")
            require(choices.isEmpty() || q.optBoolean("isOther") || choices.any { it.str("label") == value })
            data.put(key, obj("answers" to JSONArray().put(value)))
        }
        return obj("answers" to data)
    }
}

data class Decision(val label: String, val result: Json, val confirm: String? = null)

private fun decisionsFor(method: String, p: Json): List<Decision> {
    if (method == PERMISSIONS) {
        val grant = Json()
        val requested = p.optJSONObject("permissions")
        for (field in listOf("network", "fileSystem"))
            requested?.optJSONObject(field)?.let { grant.put(field, it) }
        return buildList {
            if (grant.length() > 0) {
                add(Decision("Allow for this turn", obj("scope" to "turn", "permissions" to grant)))
                add(Decision("Allow for session", obj("scope" to "session", "permissions" to grant),
                    "Grant the displayed permissions for the remainder of this session?"))
            }
            add(Decision("Decline", obj("scope" to "turn", "permissions" to Json())))
        }
    }
    if (method == ELICIT || method == QUESTION) return emptyList()
    val legacy = method in setOf(LEGACY_COMMAND, LEGACY_PATCH)
    val offered = p.optJSONArray("availableDecisions")
    val choices = if (offered == null) listOf("accept", "decline", "cancel")
        else (0 until offered.length()).map { offered.get(it) }
    return choices.mapNotNull { choice ->
        fun result(value: Any = choice) = obj("decision" to value)
        when (choice) {
            "accept" -> {
                val allow = result(if (legacy) "approved" else choice)
                val root = p.str("grantRoot")
                if (root.isBlank()) Decision("Allow once", allow)
                else Decision("Allow write access", allow,
                    "This may allow further writes under $root for the rest of the session. Continue?")
            }
            "acceptForSession" -> Decision("Allow for session", result(if (legacy) "approved_for_session" else choice),
                "Allow this action for the remainder of the session?")
            "decline" -> Decision("Decline", result(if (legacy) obj("denied" to obj("rejection" to "Declined by user")) else choice))
            "cancel" -> Decision("Stop turn", result(if (legacy) "abort" else choice), "Cancel this request and stop the turn?")
            is JSONObject -> when {
                choice.has("acceptWithExecpolicyAmendment") -> {
                    val args = choice.optJSONObject("acceptWithExecpolicyAmendment")
                        ?.optJSONArray("execpolicy_amendment") ?: return@mapNotNull null
                    if (args.length() == 0) return@mapNotNull null
                    Decision("Allow and save rule", result(),
                        "Run this command and allow future commands beginning with these arguments?\n\n$args")
                }
                choice.has("applyNetworkPolicyAmendment") -> {
                    val rule = choice.optJSONObject("applyNetworkPolicyAmendment")
                        ?.optJSONObject("network_policy_amendment") ?: return@mapNotNull null
                    val verb = when (rule.str("action")) {
                        "allow" -> "Allow"
                        "deny" -> "Block"
                        else -> return@mapNotNull null
                    }
                    val host = rule.str("host").ifBlank { return@mapNotNull null }
                    Decision("$verb host and save rule", result(), "$verb future network access to $host?")
                }
                else -> null
            }
            else -> null
        }
    }
}

class RequestInbox {
    var pending by mutableStateOf(emptyList<Approval>())
        private set
    var visible by mutableStateOf<Approval?>(null)
        private set
    private val deferred = mutableSetOf<Approval>()

    fun receive(request: Approval): Boolean {
        if (request.method !in setOf(QUESTION, COMMAND, FILES, PERMISSIONS, ELICIT, LEGACY_COMMAND, LEGACY_PATCH)) return false
        if (pending.any { it.id == request.id }) return true
        pending = pending + request
        if (request.method == QUESTION && request.params.opt("isBlocking") == false) deferred += request
        if (visible == null) advance()
        return true
    }

    private fun advance() { visible = pending.firstOrNull { it !in deferred } }
    fun show(request: Approval) {
        if (request in pending) { deferred.remove(request); visible = request }
    }
    fun later(request: Approval) {
        if (request !== visible) return
        deferred += request
        advance()
    }
    fun resolve(id: Any?, thread: String = "") {
        val request = pending.firstOrNull { it.id == id && (thread.isBlank() || thread == it.thread) } ?: return
        pending = pending - request
        deferred.remove(request)
        request.clearAnswers()
        if (visible === request) advance()
    }
    fun clear() {
        pending.forEach { it.clearAnswers() }
        pending = emptyList()
        deferred.clear()
        visible = null
    }
    fun reply(request: Approval, result: Json) {
        if (request !== visible || request !in pending) return
        request.send(result)
        resolve(request.id)
    }
}
