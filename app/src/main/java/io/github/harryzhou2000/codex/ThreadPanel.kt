package io.github.harryzhou2000.codex

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext


@Composable fun ThreadPanel(chat: Chat, panel: String, close: () -> Unit) {
    val state = chat.state
    val context = LocalContext.current
    if (panel == "Related chats") {
        RelatedChats(chat, close)
        return
    }
    Panel(panel, close) {
        if (panel != "Details") Sub("${state.host.display} · ${chat.row.title.take(65)}")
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
            "Model & permissions" -> SettingsPanel(chat, close)
            "Goal" -> GoalPanel(chat, close)
            "Queue" -> QueuePanel(chat)
        }
    }
}

@Composable internal fun RelatedChats(chat: Chat, close: () -> Unit) {
    val state = chat.state
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var loading by remember(chat) { mutableStateOf(chat.relations.isEmpty()) }
    LaunchedEffect(chat, lifecycle, state.online) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            do {
                chat.related()
                loading = false
                if (!state.online || !state.experimental) break
                delay(12_000)
            } while (true)
        }
    }
    val groups = remember(chat.relations) { chat.relations.relatedGroups(chat.id) }
    val kinds = RelatedKind.entries.filter { it != RelatedKind.Other || it in groups }
    var choice by rememberSaveable(chat.id) { mutableStateOf<RelatedKind?>(null) }
    val selected = choice?.takeIf { it in kinds } ?: kinds.firstOrNull { it in groups } ?: kinds.first()
    val maxHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() * .76f }
    Dialog(close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(14.dp).widthIn(max = 540.dp).fillMaxWidth()
            .heightIn(max = maxHeight),
            shape = RoundedCornerShape(24.dp), color = colors.surfaceContainerLow,
            contentColor = colors.onSurface, border = BorderStroke(1.dp, colors.outlineVariant)) {
            Column {
                Line(Modifier.padding(start = 20.dp, end = 8.dp, top = 8.dp)) {
                    Title("Related chats", Modifier.weight(1f))
                    Glyph(IconSet.Close, "Close", onClick = close)
                }
                val links = listOf("Parent" to chat.row.parent, "Owner" to chat.row.attached, "Forked from" to chat.row.forked)
                    .filter { it.second.isNotBlank() }.distinctBy { it.second }
                if (links.isNotEmpty()) Strip {
                    Spacer(Modifier.width(9.dp))
                    links.forEach { (label, id) ->
                        Action("$label · ${id.takeLast(8)}") { state.enterId(id); close() }
                    }
                }
                Strip {
                    Spacer(Modifier.width(9.dp))
                    kinds.forEach { kind ->
                        val count = groups[kind]?.size ?: 0
                        Action(kind.label + if (loading) "" else "  $count", kind == selected) { choice = kind }
                    }
                }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth()) else HorizontalDivider()
                Crossfade(selected, Modifier.weight(1f, fill = false).animateContentSize(tween(180)),
                    animationSpec = tween(150), label = "Related group") { kind ->
                    val rows = groups[kind].orEmpty()
                    LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 8.dp)) {
                        if (!loading && rows.isEmpty()) item {
                            Sub("No ${kind.label.lowercase()} here", Modifier.padding(20.dp))
                        }
                        items(rows, key = { it.id }) { row ->
                            SessionLine(state, row, related = true) { state.enter(row, true); close() }
                        }
                    }
                }
                if (chat.relationNote.isNotBlank()) Sub(chat.relationNote, Modifier.padding(16.dp))
            }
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
