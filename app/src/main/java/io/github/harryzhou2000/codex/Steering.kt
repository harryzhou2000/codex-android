package io.github.harryzhou2000.codex

import androidx.compose.runtime.*
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.Session
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream
import java.io.OutputStream

internal val steerEvents = listOf("SessionStart", "UserPromptSubmit", "PreToolUse", "PostToolUse", "Stop")
private val threadId = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")
internal fun validSteerTarget(id: String) = threadId.matches(id)

internal enum class SteerStatus(val label: String) {
    Unchecked("Not checked"), Ready("All five hooks trusted"), Missing("codex-steer not found"),
    Setup("Hooks need setup"), Disabled("Hooks disabled"), Trust("Trust required"),
    WrongHome("Different Codex home"), ManagedPath("SSH can’t access the managed Codex executable"),
    Error("Couldn’t verify hooks")
}

internal data class SteerCheck(
    val status: SteerStatus, val version: String = "", val affected: List<String> = emptyList()
) {
    val ready get() = status == SteerStatus.Ready
    val help get() = when (status) {
        SteerStatus.Ready -> "Choose Steer from the send menu. If the session is idle, codex-steer queues your message and requests a resume."
        SteerStatus.Missing -> "Install codex-steer on this remote as the same SSH user."
        SteerStatus.Setup -> "Run codex-steer install on the remote, then review the five commands in Codex."
        SteerStatus.Disabled, SteerStatus.Trust ->
            "Enable and trust codex-steer in Desktop Settings → Hooks or CLI /hooks. Reopen the remote session and check again."
        SteerStatus.WrongHome -> "Use the same CODEX_HOME for the SSH login and the app-server daemon."
        SteerStatus.ManagedPath -> "Update codex-steer to 0.2.2 or later and make Codex available on the SSH user’s PATH. Then check again."
        SteerStatus.Error -> "Run codex-steer doctor --json as this SSH user and check the Codex executable and hook settings."
        SteerStatus.Unchecked -> "Connect to verify the remote CLI and hook trust."
    }
}

internal data class SteerReply(val exit: Int, val output: String)

internal fun parseDoctor(reply: SteerReply, home: String, windows: Boolean): SteerCheck {
    if (reply.exit == 127) return SteerCheck(SteerStatus.Missing)
    if (windows && reply.exit != 0 && "[WinError 448]" in reply.output) return SteerCheck(SteerStatus.ManagedPath)
    val failed = SteerCheck(SteerStatus.Error)
    if (reply.exit != 0 && reply.exit != 3) return failed
    val result = runCatching { Json(reply.output) }.getOrNull() ?: return failed
    val version = result.str("version").takeIf { it.matches(Regex("[0-9][A-Za-z0-9.+_-]{0,29}")) } ?: return failed
    val reported = RemotePath.grantable(result.str("home")) ?: return failed
    if (!reported.equals(RemotePath.grantable(home), ignoreCase = windows)) {
        return SteerCheck(SteerStatus.WrongHome, version)
    }
    val hooks = result.optJSONObject("hooks") ?: return failed
    val issues = steerEvents.mapNotNull { event ->
        val row = hooks.optJSONObject(event)
        val issue = when {
            row == null || row.str("config") != "configured" -> SteerStatus.Setup
            row.opt("enabled") != true -> SteerStatus.Disabled
            row.str("trust") != "trusted" -> SteerStatus.Trust
            else -> return@mapNotNull null
        }
        event to issue
    }
    if (issues.isNotEmpty()) {
        val status = if (issues.any { it.second == SteerStatus.Setup }) SteerStatus.Setup else issues.first().second
        return SteerCheck(status, version, issues.map { it.first })
    }
    if (reply.exit != 0 || result.opt("ok") != true || result.opt("ready") != true) return failed
    return SteerCheck(SteerStatus.Ready, version)
}

internal data class SteerReceipt(val queued: Boolean, val warning: Boolean = false) {
    val label get() = when {
        !queued -> "Delivered through the remote hook"
        warning -> "Queued on host · check resume"
        else -> "Queued on host · resume requested"
    }
}

internal class SteerRejected(message: String) : Exception(message)

internal fun parseSteerReceipt(reply: SteerReply, id: String): SteerReceipt {
    val data = Json(reply.output)
    if (data.opt("ok") == false && data.opt("exit_code") == reply.exit && reply.exit in listOf(2, 4)) {
        throw SteerRejected(if (reply.exit == 4) "Steering was cancelled on the host. Your draft is saved."
            else "The host rejected this steering request. Your draft is saved.")
    }
    check(reply.exit == 0 && data.opt("ok") == true && data.str("thread") == id)
    return when (data.str("route")) {
        "hook" -> {
            check(data.str("status") == "delivered" && data.str("event") in listOf("PostToolUse", "Stop"))
            SteerReceipt(queued = false)
        }
        "queue" -> {
            check(data.str("status") == "queued" && data.opt("resume_requested") == true)
            SteerReceipt(queued = true, warning = data.str("warning").isNotBlank())
        }
        else -> error("Unrecognized delivery receipt")
    }
}

// One per SSH connection. A background probe never blocks the session list.
// The sender repeats the check before handing over any message bytes.
internal class Steering(
    private val home: String, private val windows: Boolean,
    private val invoke: suspend (String?, String) -> SteerReply
) {
    private val lock = Mutex()
    var check by mutableStateOf(SteerCheck(SteerStatus.Unchecked))
        private set
    var checking by mutableStateOf(false)
        private set

    suspend fun verify(): SteerCheck = lock.withLock {
        checking = true
        try {
            check = try { parseDoctor(invoke(null, ""), home, windows) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { SteerCheck(SteerStatus.Error) }
            check
        } finally { checking = false }
    }

    suspend fun send(id: String, message: String, beforeSend: () -> Unit): SteerReceipt {
        require(validSteerTarget(id) && message.isNotBlank() && '\u0000' !in message) { "Invalid steering input." }
        val current = verify()
        if (!current.ready) throw SteerRejected("${current.status.label}. ${current.help}")
        currentCoroutineContext().ensureActive()
        beforeSend()
        return parseSteerReceipt(invoke(id, message), id)
    }
}

// Only fixed arguments and an allowlisted thread ID enter the SSH command.
// Resolve the owning account's installation in its login environment. Verify
// the returned home against initialize before sending any draft on that host.
internal fun steerCommand(windows: Boolean, id: String?, launcher: String): String {
    require(id == null || validSteerTarget(id))
    val args = if (id == null) "doctor --json" else "send --session $id --stdin --json --timeout 60"
    val custom = launcher != "codex" && launcher != USER_CODEX
    if (custom) require(validLauncher(launcher))
    val bin = when {
        !windows && launcher == USER_CODEX -> " --codex-bin \"\$HOME/.local/bin/codex\""
        custom -> " --codex-bin '$launcher'"
        else -> ""
    }
    if (!windows) {
        val script = """tool="${'$'}{CODEX_HOME:-${'$'}HOME/.codex}/bin/codex-steer"
            |if [ -x "${'$'}tool" ]; then exec "${'$'}tool" "${'$'}@"; fi
            |if command -v codex-steer >/dev/null 2>&1; then exec codex-steer "${'$'}@"; fi
            |exit 127""".trimMargin()
        return "sh -c '$script' codex-steer $args$bin"
    }
    // SSH can start cmd, PowerShell, or Git Bash. PowerShell's UTF-16 command
    // form keeps the fixed script independent of the outer shell's quoting.
    val script = """${'$'}dir = if (${'$'}env:CODEX_HOME) { ${'$'}env:CODEX_HOME } else { Join-Path ${'$'}HOME '.codex' }
        |${'$'}exe = Join-Path ${'$'}dir 'bin\codex-steer.exe'
        |${'$'}pyz = Join-Path ${'$'}dir 'bin\codex-steer.pyz'
        |if (Test-Path -LiteralPath ${'$'}exe -PathType Leaf) { & ${'$'}exe $args$bin }
        |elseif (Test-Path -LiteralPath ${'$'}pyz -PathType Leaf) { & python -I ${'$'}pyz $args$bin }
        |else { exit 127 }
        |exit ${'$'}LASTEXITCODE""".trimMargin()
    return "powershell.exe -NoLogo -NoProfile -NonInteractive -EncodedCommand " +
        script.toByteArray(Charsets.UTF_16LE).base64()
}

private class LimitedOutput : OutputStream() {
    private val data = ByteArrayOutputStream()
    @Volatile var overflow = false
    @Synchronized override fun write(b: Int) {
        if (data.size() < LIMIT) data.write(b) else overflow = true
    }
    @Synchronized override fun write(b: ByteArray, off: Int, len: Int) {
        if (data.size() + len > LIMIT) overflow = true else data.write(b, off, len)
    }
    @Synchronized fun result() = data.toString("UTF-8").trim().removePrefix("\ufeff")
    companion object { const val LIMIT = 64 * 1024 }
}

internal suspend fun Session.runSteering(command: String, input: String, sending: Boolean): SteerReply =
    withContext(Dispatchers.IO) {
        val channel = openChannel("exec") as ChannelExec
        val stdout = LimitedOutput()
        try {
            channel.setPty(false)
            channel.setCommand(command)
            channel.setInputStream(input.byteInputStream(Charsets.UTF_8))
            channel.setOutputStream(stdout)
            channel.setErrStream(object : OutputStream() {
                override fun write(b: Int) = Unit
                override fun write(b: ByteArray, off: Int, len: Int) = Unit
            })
            withTimeoutOrNull(if (sending) 75_000L else 20_000L) {
                channel.connect(8_000)
                while (!channel.isClosed && !stdout.overflow) delay(40)
                check(!stdout.overflow)
                SteerReply(channel.exitStatus, stdout.result())
            } ?: error("Remote steering command timed out")
        } finally {
            if (sending && channel.isConnected && !channel.isClosed) runCatching { channel.sendSignal("INT") }
            channel.disconnect()
        }
    }
