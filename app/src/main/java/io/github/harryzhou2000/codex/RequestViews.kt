package io.github.harryzhou2000.codex

import android.net.Uri
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject

@Composable fun RequestBanner(state: SessionState) {
    val inbox = state.inbox
    val pending = inbox.pending
    if (pending.isEmpty() || inbox.visible != null) return
    val request = pending.firstOrNull { it.thread == state.chat?.id } ?: pending.first()
    Surface({ inbox.show(request) }, color = colors.primaryContainer) {
        Line(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Text("${pending.size} pending · ${request.title}", Modifier.weight(1f), fontSize = 14.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("Review", color = colors.primary, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable fun RequestPopup(state: SessionState) {
    val inbox = state.inbox
    val req = inbox.visible ?: return
    key(req) {
        var problem by remember { mutableStateOf("") }
        fun reply(data: Json) {
            try { inbox.reply(req, data) }
            catch (e: Exception) { problem = "Could not send the response. ${e.display()}" }
        }
        val later = { inbox.later(req) }
        Panel(req.title, later, secure = req.method == ELICIT || req.questions.any { it.optBoolean("isSecret") },
            page = req.page) {
            Column {
                Sub(state.host.display)
                Text(state.requestThread(req), maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
            }
            if (inbox.pending.size > 1) Strip {
                inbox.pending.forEachIndexed { i, other ->
                    Action("${i + 1} · ${other.title}", other === req, choice = true) { inbox.show(other) }
                }
            }
            HorizontalDivider()
            when (req.method) {
                QUESTION -> Questions(req, ::reply)
                ELICIT -> ToolForm(req, ::reply)
                else -> ApprovalChoices(req, state.requestDetails(req), ::reply)
            }
            if (problem.isNotEmpty()) Text(problem, color = colors.error)
            TextButton(later) { Text("Review later") }
        }
    }
}

@Composable private fun Questions(request: Approval, reply: (Json) -> Unit) {
    val questions = request.questions
    val index = request.page
    val q = questions.getOrNull(index)
    if (q == null || questions.any { it.str("id").isBlank() } ||
        questions.map { it.str("id") }.distinct().size != questions.size) {
        Sub("This question format is unavailable. Review it on the host.")
        return
    }
    val id = q.str("id")
    val answer = request.answers[id].orEmpty()
    val choices = q.entries("options")
    val custom = choices.isEmpty() || request.other[id] == true
    key(id) {
        if (questions.size > 1) LinearProgressIndicator(progress = { (index + 1f) / questions.size },
            modifier = Modifier.fillMaxWidth(), trackColor = colors.surfaceContainerHigh)
        Sub(listOf("${index + 1} of ${questions.size}", q.str("header")).filter { it.isNotBlank() }.joinToString(" · "))
        Text(q.str("question"), fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
        choices.forEach { option ->
            val label = option.str("label")
            val selected = !custom && answer == label
            val fill by animateColorAsState(if (selected) colors.primaryContainer else colors.surfaceContainer,
                tween(140), label = "Answer")
            Surface({
                request.other[id] = false
                request.answers[id] = label
            }, modifier = Modifier.semantics { this.selected = selected; role = Role.RadioButton },
                shape = RoundedCornerShape(14.dp), color = fill, contentColor = colors.onSurface,
                border = if (selected) BorderStroke(1.dp, colors.primary) else null) {
                Line(Modifier.heightIn(min = 48.dp).padding(end = 12.dp, top = 10.dp, bottom = 10.dp)) {
                    RadioButton(selected, null, Modifier.padding(horizontal = 12.dp))
                    Column {
                        Text(label, fontWeight = FontWeight.Medium)
                        if (option.str("description").isNotBlank()) Sub(option.str("description"))
                    }
                }
            }
        }
        if (q.optBoolean("isOther") && choices.isNotEmpty() && !custom)
            OutlinedButton({ request.other[id] = true; request.answers.remove(id) }) { Text("Write another answer") }
        if (custom) Field(answer, "Your answer", q.optBoolean("isSecret"), if (q.optBoolean("isSecret")) 1 else 4) {
            request.answers[id] = it
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End)) {
            if (index > 0) OutlinedButton({ request.page-- }) { Text("Back") }
            if (index < questions.lastIndex) Button({ request.page++ }, enabled = answer.isNotBlank()) { Text("Next") }
            else Button({ reply(request.answerResult()) },
                enabled = questions.all { !request.answers[it.str("id")].isNullOrBlank() }) { Text("Send answers") }
        }
    }
}

@Composable internal fun CodeBox(value: String) {
    Surface(color = colors.surfaceContainer, shape = RoundedCornerShape(12.dp)) {
        SelectionContainer {
            Text(value, Modifier.fillMaxWidth().heightIn(max = 230.dp).verticalScroll(rememberScrollState()).padding(12.dp),
                fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 18.sp)
        }
    }
}

@Composable private fun ApprovalChoices(req: Approval, detail: String?, reply: (Json) -> Unit) {
    val p = req.params
    var confirm by remember { mutableStateOf<Decision?>(null) }
    var details by remember { mutableStateOf(false) }
    if (p.str("reason").isNotBlank()) Text(p.str("reason"), fontWeight = FontWeight.Medium)
    if (p.str("environmentId").isNotBlank()) Sub("Environment · ${p.str("environmentId")}")
    p.optJSONObject("networkApprovalContext")?.let { Text("${it.str("protocol")} · ${it.str("host")}") }
    if (p.str("command").isNotBlank()) CodeBox(p.str("command"))
    if (p.str("cwd").isNotBlank()) Sub("Working directory · ${p.str("cwd")}")
    if (req.method == FILES || req.method == LEGACY_PATCH) {
        val diff = p.optJSONObject("fileChanges")?.toString(2) ?: detail
        if (!diff.isNullOrBlank()) CodeBox(diff) else Sub("The host did not include a diff. Check the edit in the session.")
        if (p.str("grantRoot").isNotBlank()) Text("Requested write access under ${p.str("grantRoot")}", color = colors.error)
    }
    for (field in listOf("permissions", "additionalPermissions")) p.optJSONObject(field)?.let { permissions ->
        Sub("Requested access")
        CodeBox(permissions.accessSummary())
    }
    TextButton({ details = !details }) { Text(if (details) "Hide details" else "Request details") }
    AnimatedVisibility(details, enter = expandVertically(tween(170)) + fadeIn(tween(120)),
        exit = shrinkVertically(tween(140)) + fadeOut(tween(90))) { CodeBox(p.toString(2)) }
    if (req.decisions.isEmpty()) Sub("Review this request on the host. The offered decisions are unavailable here.")
    req.decisions.forEach { decision ->
        val act = { if (decision.confirm != null) confirm = decision else reply(decision.result) }
        if (decision.label in listOf("Allow once", "Allow for this turn"))
            Button(act, Modifier.fillMaxWidth()) { Text(decision.label) }
        else if (decision.label == "Stop turn")
            OutlinedButton(act, Modifier.fillMaxWidth()) { Text(decision.label, color = colors.error) }
        else OutlinedButton(act, Modifier.fillMaxWidth()) { Text(decision.label) }
    }
    confirm?.let { choice ->
        Confirm(choice.label, choice.confirm.orEmpty(), "Confirm", { confirm = null }) {
            confirm = null
            reply(choice.result)
        }
    }
}

internal fun Json.accessSummary(): String {
    val lines = linkedSetOf<String>()
    if (keys().asSequence().any { it !in setOf("network", "fileSystem") }) return toString(2)
    optJSONObject("network")?.let { network ->
        if (network.keys().asSequence().any { it != "enabled" }) return toString(2)
        when (network.opt("enabled")) {
            true -> lines.add("Network access")
            false -> lines.add("Disable network access")
        }
    }
    optJSONObject("fileSystem")?.let { fs ->
        if (fs.keys().asSequence().any { it !in setOf("read", "write", "entries", "globScanMaxDepth") }) return toString(2)
        for (mode in listOf("read", "write")) {
            fs.optJSONArray(mode)?.strings()?.forEach { path -> lines.add("${mode.replaceFirstChar(Char::uppercase)} · $path") }
        }
        for (entry in fs.entries("entries")) {
            val path = entry.optJSONObject("path") ?: return toString(2)
            val target = when (path.str("type")) {
                "path" -> path.str("path")
                "glob_pattern" -> path.str("pattern")
                "special" -> path.optJSONObject("value")?.let { special ->
                    val name = when (special.str("kind")) {
                        "root" -> "Filesystem root"
                        "project_roots" -> "Project roots"
                        "tmpdir" -> "Temporary directory"
                        "slash_tmp" -> "/tmp"
                        else -> return toString(2)
                    }
                    name + special.str("subpath").let { if (it.isBlank()) "" else "/$it" }
                }.orEmpty()
                else -> return toString(2)
            }
            if (target.isBlank()) return toString(2)
            lines.add("${entry.str("access").replaceFirstChar(Char::uppercase)} · $target")
        }
        if (fs.has("globScanMaxDepth")) lines.add("Scan depth · ${fs.str("globScanMaxDepth")}")
    }
    return lines.joinToString("\n").ifBlank { toString(2) }
}

@Composable private fun ToolForm(request: Approval, reply: (Json) -> Unit) {
    val p = request.params
    val context = LocalContext.current
    val schema = p.optJSONObject("requestedSchema")
    val properties = schema?.optJSONObject("properties")
    val required = schema?.optJSONArray("required")?.strings().orEmpty()
    val content = Json()
    var valid = true
    fun respond(action: String, data: Json? = null) =
        reply(obj("action" to action, "content" to (data ?: JSONObject.NULL), "_meta" to JSONObject.NULL))
    Text(p.str("message", p.str("description")))
    if (p.str("mode") == "url" && Uri.parse(p.str("url")).scheme == "https") {
        CodeBox(p.str("url"))
        OutlinedButton({ context.openUrl(p.str("url")) }) { Text("Open in browser") }
        Button({ respond("accept") }) { Text("I completed this step") }
    } else if (properties != null && schema.str("type") == "object" &&
        p.str("mode") in setOf("form", "openai/form", "openaiForm")) {
        for (name in properties.keys()) {
            val field = properties.optJSONObject(name)
            if (field == null) {
                valid = false
                Sub("Complete this form on the host.")
                continue
            }
            val value = request.answers[name].orEmpty()
            val type = field.str("type")
            Text(field.str("title", name) + if (name in required) " *" else "")
            if (field.str("description").isNotBlank()) Sub(field.str("description"))
            if (type == "array") {
                val items = field.optJSONObject("items")
                val options = items?.entries("anyOf").orEmpty()
                val values = items?.optJSONArray("enum")?.strings() ?: options.map { it.str("const") }
                val checked = request.selections[name].orEmpty()
                val min = field.optInt("minItems", 0)
                val max = field.optInt("maxItems", values.size)
                if (values.isEmpty() || values.any { it.isBlank() }) {
                    valid = false
                    Sub("Complete this field on the host.")
                    continue
                }
                Sub("Select $min to $max")
                values.forEachIndexed { i, item ->
                    val selected = item in checked
                    val enabled = checked.size < max || selected
                    Line(Modifier.clickable(enabled = enabled) {
                        request.selections[name] = if (selected) checked - item else checked + item
                    }.heightIn(min = 42.dp)) {
                        Checkbox(selected, null, Modifier.padding(end = 10.dp), enabled)
                        Text(options.getOrNull(i)?.str("title", item) ?: item)
                    }
                }
                if (checked.isEmpty() && name !in required) continue
                if (checked.size !in min..max) valid = false
                else content.put(name, JSONArray(checked.toList()))
                continue
            }
            val choices = when {
                type == "boolean" -> listOf("true", "false")
                field.has("enum") -> field.optJSONArray("enum")?.strings().orEmpty()
                else -> field.entries("oneOf").map { it.str("const") }
            }
            when {
                choices.isNotEmpty() -> choices.forEachIndexed { i, option ->
                    val label = field.entries("oneOf").getOrNull(i)?.str("title")
                        ?: field.optJSONArray("enumNames")?.optString(i)
                    Action(label?.ifBlank { option } ?: option, value == option) {
                        if (name !in required && value == option) request.answers.remove(name)
                        else request.answers[name] = option
                    }
                }
                type in setOf("string", "integer", "number") ->
                    Field(value, "Answer", field.str("format") == "password") { request.answers[name] = it }
                else -> { valid = false; Sub("Complete this field on the host.") }
            }
            if (value.isBlank() && name !in required) continue
            val typed = when (type) {
                "boolean" -> value.toBooleanStrictOrNull()
                "integer" -> value.toLongOrNull()
                "number" -> value.toDoubleOrNull()?.takeIf { it.isFinite() }
                else -> value.takeIf { it.isNotBlank() }
            }
            when {
                typed == null -> valid = false
                typed is Number && typed.toDouble() !in
                    field.optDouble("minimum", Double.NEGATIVE_INFINITY)..field.optDouble("maximum", Double.POSITIVE_INFINITY) -> {
                    valid = false
                    Sub("Outside the allowed range · ${field.str("minimum", "−∞")} to ${field.str("maximum", "∞")}")
                }
                typed is String && typed.codePointCount(0, typed.length) !in
                    field.optInt("minLength", 0)..field.optInt("maxLength", Int.MAX_VALUE) -> {
                    valid = false
                    Sub("Use ${field.str("minLength", "0")} to ${field.str("maxLength", "∞")} characters")
                }
                else -> content.put(name, typed)
            }
        }
        Button({ respond("accept", content) }, enabled = valid && required.all(content::has)) { Text("Send to tool") }
    } else Sub("Complete this request in the originating client.")
    OutlinedButton({ respond("decline") }) { Text("Decline") }
}
