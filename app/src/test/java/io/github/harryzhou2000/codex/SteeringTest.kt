package io.github.harryzhou2000.codex

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64
import java.util.concurrent.TimeUnit

internal fun localSteerCommand(windows: Boolean, id: String?, launcher: String): List<String> {
    val cmd = steerCommand(windows, id, launcher)
    return if (windows) cmd.split(" ") else listOf("/bin/sh", "-c", cmd)
}

class SteeringTest {
    @get:Rule val temp = TemporaryFolder()
    private val home = "/home/dev/.codex"
    private val thread = "01234567-1234-abcd-abcd-123456789abc"

    private fun doctor(): Json {
        val hooks = Json()
        for (event in steerEvents) hooks.put(event, obj("config" to "configured", "trust" to "trusted", "enabled" to true))
        return obj("ok" to true, "ready" to true, "version" to "0.2.0", "home" to home, "hooks" to hooks)
    }

    @Test fun requireExplicitTrustOnEveryHookAndMatchingHome() {
        fun parse(data: Json, exit: Int = 0) = parseDoctor(SteerReply(exit, data.toString()), home, false)
        assertTrue(parse(doctor()).ready)
        for (name in steerEvents) {
            for (value in listOf("untrusted", "modified", "unchecked")) {
                val doc = doctor()
                doc.getJSONObject("hooks").getJSONObject(name).put("trust", value)
                assertEquals(SteerStatus.Trust, parse(doc, 3).status)
                assertEquals(listOf(name), parse(doc).affected)
            }
            val disabled = doctor()
            disabled.getJSONObject("hooks").getJSONObject(name).put("enabled", false)
            assertEquals(SteerStatus.Disabled, parse(disabled).status)
            val missing = doctor()
            missing.getJSONObject("hooks").remove(name)
            assertEquals(SteerStatus.Setup, parse(missing).status)
        }
        assertFalse(parse(doctor(), 3).ready)
        assertFalse(parse(doctor().put("ready", "true")).ready)
        assertFalse(parse(doctor().put("ok", false)).ready)
        assertEquals(SteerStatus.WrongHome, parse(doctor().put("home", "/another")).status)
        assertTrue(parseDoctor(SteerReply(0, doctor().put("home", "C:\\Users\\User Name\\.codex").toString()),
            "/c:/users/user name/.codex/", true).ready)
        assertEquals(SteerStatus.Missing, parseDoctor(SteerReply(127, ""), home, false).status)
        assertEquals(SteerStatus.Error, parseDoctor(SteerReply(0, "login banner"), home, false).status)
        val inaccessible = SteerReply(2, obj("ok" to false, "error" to "[WinError 448] private path").toString())
        val check = parseDoctor(inaccessible, home, true)
        assertEquals(SteerStatus.ManagedPath, check.status)
        assertFalse(check.ready)
        assertFalse(check.help.contains("private path"))
        assertEquals(SteerStatus.Error, parseDoctor(inaccessible, home, false).status)
    }

    @Test fun commandsUseStdinAndRejectShellInput() {
        for (windows in listOf(false, true)) {
            for (bad in listOf("", "-x", "123 456", "a&b", "a'c", "id;echo", "id\nextra", "a$(dir)")) {
                assertThrows(IllegalArgumentException::class.java) { steerCommand(windows, bad, "codex") }
                assertThrows(IllegalArgumentException::class.java) { steerCommand(windows, thread, bad) }
            }
            val raw = steerCommand(windows, thread, "codex")
            val decoded = if (windows) String(Base64.getDecoder().decode(raw.substringAfterLast(' ')), Charsets.UTF_16LE) else raw
            assertTrue(decoded.contains("send --session $thread --stdin --json --timeout 60"))
            assertFalse(decoded.contains("--urgent"))
            assertFalse(decoded.contains("--message"))
        }
    }

    @Test fun distinguishHookQueueAndUncertainOutcomes() {
        val data = obj("ok" to true, "route" to "hook", "thread" to thread, "status" to "delivered", "event" to "PostToolUse")
        fun parsed(exit: Int = 0) = parseSteerReceipt(SteerReply(exit, data.toString()), thread)
        assertFalse(parsed().queued)
        data.put("event", "Stop")
        assertFalse(parsed().queued)
        assertThrows(IllegalStateException::class.java) { parsed(1) }
        data.put("thread", "different")
        assertThrows(IllegalStateException::class.java) { parsed() }
        data.put("thread", thread).put("route", "queue").put("status", "queued").put("resume_requested", true)
        assertTrue(parsed().queued)
        data.put("warning", "failed to resume")
        assertTrue(parsed().warning)
        data.put("ok", false).put("exit_code", 4)
        assertThrows(SteerRejected::class.java) { parsed(4) }
        assertThrows(IllegalStateException::class.java) { parsed(124) }
    }

    @Test fun revokedTrustStopsBeforeStdinAndMissingCliIsOptional() = runBlocking {
        var reply = doctor()
        val client = Steering(home, false) { id, input ->
            assertNull(id)
            assertTrue(input.isEmpty())
            SteerReply(0, reply.toString())
        }
        assertTrue(client.verify().ready)
        reply = doctor().put("ready", false)
        val error = runCatching { client.send(thread, "must stay private") { fail() } }.exceptionOrNull()
        assertTrue(error is SteerRejected)
        assertFalse(client.check.ready)
        val failed = Steering(home, false) { _, _ -> error("channel unavailable") }
        assertEquals(SteerStatus.Error, failed.verify().status)
    }

    @Test fun verifyPackagedCommandsWithIsolatedHome() {
        val exe = System.getenv("CODEX_TEST_STEER").orEmpty()
        assumeTrue(exe.isNotEmpty())
        val codex = checkNotNull(System.getenv("CODEX_TEST_EXE"))
        val windows = File.separatorChar == '\\'
        val root = temp.newFolder("Home & O'Brien \$test")
        fun start(argv: List<String>, input: String = ""): Process {
            val builder = ProcessBuilder(argv).directory(root)
            val env = builder.environment()
            env.keys.removeAll { it.startsWith("CODEX_") || it.startsWith("OPENAI_") }
            env["CODEX_HOME"] = root.absolutePath
            env["CODEX_STEER_DIR"] = File(root, "steer").absolutePath
            return builder.start().apply { outputStream.use { it.write(input.toByteArray(Charsets.UTF_8)) } }
        }
        fun finish(process: Process): SteerReply {
            try {
                assertTrue("Command timeout", process.waitFor(22, TimeUnit.SECONDS))
                return SteerReply(process.exitValue(), process.inputStream.bufferedReader().readText())
            } finally { process.destroyForcibly() }
        }
        fun cli(vararg args: String, input: String = ""): Json {
            val result = finish(start(listOf(exe) + args, input))
            assertEquals(result.output, 0, result.exit)
            return Json(result.output)
        }
        fun command(id: String?) = localSteerCommand(windows, id, codex)
        if (windows) assertEquals(127, finish(start(command(null))).exit)
        cli("install", "--json")
        val report = finish(start(command(null)))
        assertEquals(report.output, 3, report.exit)
        assertEquals(SteerStatus.Trust, parseDoctor(report, root.absolutePath, windows).status)
        val payload = obj("session_id" to thread, "turn_id" to "t", "hook_event_name" to "UserPromptSubmit")
        cli("hook", input = payload.toString())
        val text = "  Line one & \"test\"\nNext · 你好 🎧\r\n"
        val sending = start(command(thread), text)
        try {
            val limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
            while (cli("pending", "--json").entries("messages").isEmpty()) {
                assertTrue("No pending entry", System.nanoTime() < limit && sending.isAlive)
                Thread.sleep(50)
            }
            val result = cli("hook", input = payload.put("hook_event_name", "PostToolUse").toString())
            assertTrue(result.getJSONObject("hookSpecificOutput").str("additionalContext").endsWith(text))
            assertFalse(parseSteerReceipt(finish(sending), thread).queued)
        } finally { sending.destroyForcibly() }
    }
}
