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

import org.json.JSONArray

@Composable fun ThreadPanel(chat: Chat, panel: String, close: () -> Unit) {
    val state = chat.state
    val context = LocalContext.current
    Panel(panel, close) {
        if (panel !in listOf("Details", "Related chats")) Sub("${state.host.display} · ${chat.row.title.take(65)}")
        when (panel) {
            "Details" -> {
                Sub("Thread ID")
                Text(chat.id, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                Action("Copy thread ID") { context.copyValue(chat.id) }
                Text(chat.badge)
                Text(state.project(chat.row))
                Sub(chat.row.cwd)
                if (chat.active.isNotBlank()) Sub("Turn  ${chat.active}")
                Text("Context", fontWeight = FontWeight.SemiBold)
                val u = chat.usage
                if (u == null) Sub("Waiting for token usage")
                else {
                    if (u.window > 0) LinearProgressIndicator({ (u.used.toFloat() / u.window).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
                    Text("${u.used} / ${u.window.takeIf { it > 0 } ?: "unknown"}  ·  ${u.label}")
                    Sub("Cumulative usage  ${u.total} tokens")
                }
                Sub("${chat.row.provider} · ${chat.model} · ${chat.effort}")
                if (chat.rerouted.isNotEmpty()) Sub("This turn was routed to ${chat.rerouted}")
                Sub("Access  ${chat.permission.ifBlank { "Unknown" }}")
            }
            "Join" -> {
                Text("Join this session on the host? Resuming can dispatch queued messages or restart an active goal.")
                if (chat.locked) Sub("A previous join found another writer. This will retry without removing any locks.")
                Button({ chat.join(); close() }) { Text("Join session") }
            }
            "Fork", "Restore", "Archive" -> {
                Text(when (panel) {
                    "Fork" -> "Create a new thread with this conversation’s history?"
                    "Restore" -> "Move this session back to the active list?"
                    else -> "Move this session to the archive? You can restore it from Archived."
                })
                Button({
                    chat.manage(if (panel == "Restore") "unarchive" else panel.lowercase())
                    close()
                }) { Text(panel) }
            }
            "Rename" -> {
                var name by remember { mutableStateOf(chat.row.title) }
                Field(name, "Session name") { name = it }
                Button({ chat.manage("rename", name); close() }, enabled = name.isNotBlank()) { Text("Save") }
            }
            "Resume" -> {
                val target = remember { chat.stoppedTurn?.str("id") }
                Text("Start a new turn in this chat with the following message?")
                Text(chat.continuation, fontWeight = FontWeight.Medium)
                Sub("Your draft and attachments will stay in the composer.")
                Button({ chat.resumeWork(checkNotNull(target)); close() }, enabled = target != null &&
                    chat.stoppedTurn?.str("id") == target && chat.active.isBlank() && chat.writable && !chat.sending) {
                    Text("Resume work")
                }
            }
            "Interrupt" -> {
                val target = remember { chat.active }
                Text("Stop the running turn? Queued messages may still be pending.")
                Button({ chat.interrupt(target); close() }, enabled = target == chat.active) { Text("Stop turn") }
            }
            "Related chats" -> {
                LaunchedEffect(Unit) { chat.related() }
                listOf("Parent" to chat.row.parent, "Owner" to chat.row.attached, "Forked from" to chat.row.forked).forEach { (label, id) ->
                    if (id.isNotBlank()) TextButton({ state.enterId(id); close() }) { Text("$label · ${id.takeLast(12)}") }
                }
                listOf("Subagents" to chat.relations.filter { it.parent == chat.id },
                    "Side chats" to chat.relations.filter { it.attached == chat.id && it.side },
                    "Attached threads" to chat.relations.filter { it.attached == chat.id && !it.side }).forEach { (name, rows) ->
                    if (rows.isNotEmpty()) {
                        Sub(name)
                        rows.forEach { row ->
                            Line(Modifier.clickable { state.enter(row, true); close() }.padding(vertical = 7.dp)) {
                                Text(row.title, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Icon(IconSet.KeyboardArrowRight, null)
                            }
                        }
                    }
                }
                Sub(chat.relationNote)
            }
            "Model & permissions" -> SettingsPanel(chat, close)
            "Goal" -> GoalPanel(chat, close)
            "Queue" -> QueuePanel(chat)
            "Request" -> RequestPanel(chat, close)
        }
    }
}

@Composable private fun SettingsPanel(chat: Chat, close: () -> Unit) {
    LaunchedEffect(Unit) { chat.loadSettings() }
    var model by remember { mutableStateOf(chat.model) }
    var effort by remember { mutableStateOf(chat.effort) }
    var permission by remember { mutableStateOf(chat.permission) }
    val oldPolicy = chat.settings.str("approvalPolicy")
    var approval by remember { mutableStateOf(oldPolicy) }
    var current by remember { mutableStateOf(false) }
    val target = remember { chat.active }
    var confirm by remember { mutableStateOf(false) }
    val selected = chat.models.firstOrNull { it.str("model") == model || it.str("id") == model }
    var picker by remember { mutableStateOf(false) }
    val enabled = chat.writable && chat.state.experimental
    if (!enabled) Sub(if (!chat.joined) "Join to edit settings" else "Independent settings updates unavailable")
    Strip {
        Action("Future turns", !current) { current = false }
        if (target.isNotBlank()) Action("This turn", current) { current = true }
    }
    Sub("Model")
    Box {
        OutlinedButton({ picker = true }, enabled = enabled && chat.models.isNotEmpty()) {
            Text(model.ifBlank { "Choose model" }); Icon(IconSet.ArrowDropDown, null)
        }
        DropdownMenu(picker, { picker = false }, modifier = Modifier.heightIn(max = 330.dp)) {
            chat.models.forEach { entry ->
                DropdownMenuItem({ Text(entry.str("displayName", entry.str("model"))) }, {
                    model = entry.str("model", entry.str("id"))
                    if (entry.entries("supportedReasoningEfforts").none { it.str("reasoningEffort") == effort }) effort = entry.str("defaultReasoningEffort")
                    picker = false
                })
            }
        }
    }
    Sub("Reasoning effort")
    Strip {
        val efforts = selected?.entries("supportedReasoningEfforts").orEmpty()
        if (efforts.isEmpty()) Text(effort.ifEmpty { "Default" })
        efforts.forEach { entry ->
            val name = entry.str("reasoningEffort")
            Action(name, name == effort, enabled) { effort = name }
        }
    }
    if (!current) {
        HorizontalDivider()
        Sub("Permission mode · ${chat.permission.ifBlank { "Unknown" }}")
        val sandbox = chat.settings.optJSONObject("sandboxPolicy") ?: chat.settings.optJSONObject("sandbox")
        sandbox?.let { Sub(it.toString(2)) }
        chat.profiles.forEach { p ->
            val name = p.str("id")
            val allowed = enabled && p.optBoolean("allowed")
            Line(Modifier.clickable(enabled = allowed) { permission = name }) {
                RadioButton(permission == name, { permission = name }, enabled = allowed)
                Column {
                    Text(name)
                    Sub(if (allowed) p.str("description") else "Unavailable")
                }
            }
        }
        Sub("Approval requests · ${oldPolicy.ifBlank { "Unknown" }}")
        Sub("Reviewer · ${chat.settings.str("approvalsReviewer", "Default")}")
        val allowed = chat.policy.optJSONArray("allowedApprovalPolicies")?.strings()
        Strip {
            listOf("untrusted", "on-request", "never").filter { allowed == null || it in allowed }.forEach {
                Action(it, approval == it, enabled) { approval = it }
            }
        }
    }
    val change = obj("model" to model.takeIf { it.isNotBlank() && it != chat.model },
        "effort" to effort.takeIf { it.isNotBlank() && it != chat.effort },
        "permissions" to permission.takeIf { !current && it != chat.permission },
        "approvalPolicy" to approval.takeIf { !current && it != oldPolicy })
    Button({ confirm = true }, enabled = enabled && change.length() > 0 && (!current || chat.active == target)) { Text("Review changes") }
    if (confirm) Confirm("Apply changes?", buildString {
        appendLine(if (current) "Current turn only" else "Future turns in this session")
        appendLine()
        if (change.has("model")) appendLine("${chat.model} → $model")
        if (change.has("effort")) appendLine("${chat.effort} → $effort")
        if (change.has("permissions")) appendLine("${chat.permission} → $permission")
        if (change.has("approvalPolicy")) appendLine("$oldPolicy → $approval")
        if (change.has("permissions") || change.has("approvalPolicy")) append("This may grant more host access or reduce confirmation prompts.")
    }, "Apply", { confirm = false }) { chat.change(change, if (current) target else ""); close() }
}

@Composable private fun GoalPanel(chat: Chat, close: () -> Unit) {
    val goal = chat.goal
    var objective by remember(goal?.str("objective")) { mutableStateOf(goal?.str("objective").orEmpty()) }
    var budget by remember(goal?.str("tokenBudget")) { mutableStateOf(goal?.str("tokenBudget").orEmpty()) }
    var command by remember { mutableStateOf("") }
    val enabled = chat.writable && chat.goalError.isBlank()
    if (chat.goalError.isNotBlank()) Sub(chat.goalError)
    if (goal != null) {
        Title(goal.str("status"))
        Sub("${goal.optLong("tokensUsed")} tokens used · ${goal.optLong("timeUsedSeconds")} seconds")
    }
    Field(objective, "Objective", lines = 6) { objective = it }
    Field(budget, "Token budget (optional)") { budget = it.filter(Char::isDigit) }
    Sub(if (!chat.writable) "Join this session to manage goals" else "An active goal can start work immediately.")
    Strip {
        Action(if (goal == null) "Start" else "Save & activate", true, enabled && objective.isNotBlank()) { command = "active" }
        if (goal != null) {
            Action("Pause", enabled = enabled) { command = "paused" }
            Action("Complete", enabled = enabled) { command = "complete" }
            Action("Clear", enabled = enabled) { command = "clear" }
        }
    }
    if (command.isNotBlank()) Confirm("Set goal · $command?", objective, "Confirm", { command = "" }) {
        if (command == "active") chat.updateGoal(command, objective, budget.toLongOrNull())
        else chat.updateGoal(command)
        close()
    }
}

@Composable private fun QueuePanel(chat: Chat) {
    LaunchedEffect(Unit) { chat.loadQueue() }
    if (!chat.state.queueEnabled) Sub("The daemon does not offer a queue.")
    else if (chat.queue.isEmpty()) Sub("No queued submissions")
    if (chat.queueOnly) Sub("Type in the chat and tap Queue. The host can run it as soon as the current turn ends. With no active client, it may wait until the session resumes.")
    chat.queue.forEachIndexed { i, item -> key(item.str("id")) {
        val parts = item.entries("input")
        val text = parts.joinToString("\n") { it.str("text") }
        var edit by remember { mutableStateOf(false) }
        var draft by remember(text) { mutableStateOf(text) }
        var confirm by remember { mutableStateOf("") }
        Sub("Queued · ${i + 1}")
        if (edit) {
            Field(draft, "Message", lines = 6) { draft = it }
            Action("Save", true, draft.isNotBlank()) { chat.queueAction("update", item, draft); edit = false }
        } else {
            parts.forEach { input ->
                val part by produceState<Part?>(null, input) { value = withContext(Dispatchers.IO) { chat.parser.content(input) } }
                part?.let { if (it.text.isNotBlank()) Markdown(chat, it.text) else Embed(chat, it) }
            }
            if (chat.writable) Strip {
                if (chat.active.isBlank()) Action("Run") { confirm = "start" }
                if (i > 0) Action("Move first") { chat.queueAction("reorder", item) }
                if (parts.all { it.str("type") == "text" }) Action("Edit") { edit = true }
                Action("Remove") { confirm = "delete" }
            }
        }
        if (confirm.isNotBlank()) Confirm("$confirm queued message?", text, "Confirm", { confirm = "" }) {
            chat.queueAction(confirm, item); confirm = ""
        }
        HorizontalDivider()
    } }
}

@Composable private fun RequestPanel(chat: Chat, close: () -> Unit) {
    val state = chat.state
    val req = state.approvals.firstOrNull { it.params.str("threadId") == chat.id }
    if (req == null) { Sub("Already resolved"); return }
    key(req.id) {
        fun reply(result: Json) {
            if (req in state.approvals && state.online) {
                state.wire.answer(req.id, result)
                state.approvals = state.approvals - req
            }
            close()
        }
        if (req.method == "item/tool/requestUserInput") {
            val inputs = remember { mutableStateMapOf<String, String>() }
            val questions = req.params.entries("questions")
            questions.forEach { q ->
                val key = q.str("id")
                Text(q.str("question"))
                q.entries("options").forEach { choice ->
                    val label = choice.str("label")
                    TextButton({ inputs[key] = label }) { Text(label) }
                    Sub(choice.str("description"))
                }
                Field(inputs[key].orEmpty(), q.str("header"), q.optBoolean("isSecret"), 3) { inputs[key] = it }
            }
            Button({
                val answers = Json()
                inputs.forEach { (key, value) -> answers.put(key, obj("answers" to JSONArray(listOf(value)))) }
                reply(obj("answers" to answers))
            }, enabled = questions.all { !inputs[it.str("id")].isNullOrBlank() }) { Text("Send answers") }
        } else {
            Text(req.method)
            Text(req.params.toString(2), fontFamily = FontFamily.Monospace, fontSize = 13.sp)
            Strip {
                Action("Decline") { reply(obj("decision" to "decline")) }
                Action("Allow once", true) { reply(obj("decision" to "accept")) }
            }
        }
    }
}
