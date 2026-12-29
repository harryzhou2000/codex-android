package io.github.harryzhou2000.codex

private val wordBoundary = Regex("(?<=[a-z])[A-Z](?=[a-z])")
private val separators = Regex("[._/-]+")
internal fun String.words() = replace(wordBoundary) { " " + it.value.lowercase() }.replace(separators, " ").trim()
    .replaceFirstChar { it.uppercase() }

internal fun effortLabel(value: String) = when (value) {
    "xhigh" -> "Extra high"
    else -> value.words()
}

internal fun policyLabel(value: String) = when (value) {
    "untrusted" -> "Untrusted commands"
    "on-request" -> "On request"
    "never" -> "Never"
    else -> value.ifBlank { "Unknown" }
}

internal fun toolName(raw: String): String {
    val name = raw.substringAfterLast(" · ").substringAfterLast("__").trim()
    return when (name) {
        "exec_command" -> "Run command"
        "write_stdin" -> "Terminal input"
        "apply_patch" -> "Apply patch"
        "view_image" -> "View image"
        "mcpToolCall", "dynamicToolCall", "" -> "Tool call"
        "functionCallOutput" -> "Tool output"
        else -> name.words()
    }
}

internal fun toolActivity(raw: String) = when (val name = toolName(raw)) {
    "Run command" -> "Running command"
    "Read file" -> "Reading file"
    "View image" -> "Viewing image"
    "Apply patch" -> "Applying patch"
    "Tool call" -> "Running tool"
    else -> "Tool · $name"
}

internal val Message.inProgress get() = delivery == "inProgress" || delivery == "running" || delivery == "started"
internal val Message.failed get() = delivery == "failed" || delivery == "error"
internal val Message.actionState: String get() = when {
    inProgress -> "Running"
    failed -> "Failed"
    delivery in setOf("completed", "success", "succeeded", "done") -> "Done"
    delivery in setOf("cancelled", "canceled") -> "Canceled"
    else -> delivery.words()
}

internal fun Message.actionTitle(): String {
    val content = text.lineSequence().firstOrNull().orEmpty().trim()
    val ref = parts.firstOrNull()?.ref.orEmpty()
    return when (role) {
        "image" -> if (ref.isBlank() || ref.startsWith("image-ref:")) "View image" else "View image · ${ref.cleanName()}"
        "command" -> content.ifBlank { "Shell command" }
        "tool" -> toolName(content)
        "agents" -> when (content) {
            "spawnAgent", "spawn_agent" -> "Start subagent"
            "wait", "waitAgent", "wait_agent" -> "Wait for subagents"
            "sendInput", "send_input" -> "Send instructions"
            "closeAgent", "close_agent" -> "Close subagent"
            else -> "Subagent · ${content.words()}"
        }
        "changes" -> {
            if (links.isEmpty()) return if (content == "Edited 1 file(s)") "Edited 1 file" else content.replace("file(s)", "files")
            val count = if (links.size == 1) "1 file" else "${links.size} files"
            when {
                inProgress -> "Editing $count"
                actionState in setOf("Done", "") -> "Edited $count"
                else -> "Edit $count"
            }
        }
        "search" -> if (content.isBlank()) "Web search" else "Web search · $content"
        else -> content
    }
}
