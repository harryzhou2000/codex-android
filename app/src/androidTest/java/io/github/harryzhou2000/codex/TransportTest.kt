package io.github.harryzhou2000.codex

import androidx.test.platform.app.InstrumentationRegistry
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.Socket

/** Opt-in only, run through tools/transport_smoke.py on an emulator. */
class TransportTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val id = "instrumentation-temporary"
    @Test fun provision() {
        assumeTrue(args.getString("smoke") == "1")
        context.filesDir.resolve("smoke.pub").writeText(Keys(context).publicLine(id))
    }
    @Test fun previewHost() {
        assumeTrue(args.getString("preview") == "1")
        check(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.MODEL.contains("sdk", true))
        val host = Host(id, "127.0.0.1", args.getString("sshPort")!!.toInt(), "test",
            args.getString("pin")!!, "/files", "/files")
        val prefs = context.getSharedPreferences("workspace", android.content.Context.MODE_PRIVATE)
        val original = JSONArray(prefs.getString("hosts", "[]"))
        val updated = JSONArray(original.objects().filterNot { it.str("id") == id })
        if (args.getString("remove") != "1") {
            check(updated.length() == 0) { "Preview tests require an emulator without other saved hosts" }
            updated.put(host.json())
        }
        else {
            Keys(context).delete(id)
            context.filesDir.resolve("smoke.pub").delete()
        }
        check(prefs.edit().putString("hosts", updated.toString()).commit())
    }
    @Test fun exercise() {
        val pin = args.getString("pin")
        assumeTrue(!pin.isNullOrBlank())
        val host = Host(id, "127.0.0.1", args.getString("sshPort")!!.toInt(), "test", pin!!, "/files", "/files")
        val keys = Keys(context)
        fun remote(h: Host) = Remote(h) { keys.attach(it, h, byteArrayOf()) }
        try {
            runBlocking {
                val refused = runCatching { remote(host.copy(fingerprint = "incorrect")).use { it.connect() } }.exceptionOrNull()
                assertTrue(refused.toString(), refused is HostCheck && refused.actual == pin)
                remote(host).use { ssh ->
                    val server = ssh.connect()
                    assertTrue(server.has("platformOs"))
                    assertTrue(ssh.wire.call("thread/list", obj("limit" to 1, "currentAccountOnly" to true)).has("data"))
                    val vault = Vault(context.cacheDir.resolve("test-vault"))
                    val doc = vault.document("sample", "test.md")
                    val path = ssh.upload(doc, vault) {}
                    assertEquals(path, ssh.upload(doc, vault) {})
                    assertEquals(doc.digest, ssh.fetch(path, vault).digest)
                    assertTrue(ssh.list("/files").any { it.path == path })
                    val target = LocalUrl.parse("http://127.0.0.1:${args.getString("echoPort")}/path")
                    val port = ssh.forward(target)
                    Socket("127.0.0.1", port).use {
                        it.soTimeout = 6000
                        it.getOutputStream().write(71)
                        assertEquals(71, it.getInputStream().read())
                    }
                    ssh.stopForward(port)
                    if (args.getString("sandbox") == "1") {
                        check(server.str("codexHome").endsWith("isolated"))
                        // The Windows fixture shares one socket across proxy processes.
                        // The WSL fixture spins up a separate isolated server per SSH exec.
                        val thread = if (server.str("platformOs") == "windows") {
                            remote(host).use { peer ->
                                assertEquals(server.str("codexHome"), peer.connect().str("codexHome"))
                                writes(ssh.wire, peer.wire)
                            }
                        } else writes(ssh.wire)
                        appFlow(ssh, thread, vault, server.str("platformOs"))
                    }
                }
            }
        } finally {
            keys.delete(id)
            context.filesDir.resolve("smoke.pub").delete()
        }
    }

    private suspend fun writes(wire: Wire, peer: Wire? = null): String {
        val created = wire.call("thread/start")
        check(created.str("modelProvider") == "fixture")
        val id = created.getJSONObject("thread").getString("id")
        suspend fun rpc(method: String, params: Json = Json()) =
            wire.call(method, params.put("threadId", id))
        fun input(text: String) = obj("clientUserMessageId" to java.util.UUID.randomUUID().toString(),
            "input" to JSONArray().put(obj("type" to "text", "text" to text, "text_elements" to JSONArray())))
        suspend fun event(name: String) = withTimeout(20000) {
            var next: Json
            do {
                next = wire.events.receive()
                if (next.str("method") == "error") error(next.getJSONObject("params").toString().take(360))
            } while (next.str("method") != name)
            next.getJSONObject("params")
        }
        val running = rpc("turn/start", input("Hello")).getJSONObject("turn").getString("id")
        val queued = rpc("thread/queue/add", input("Later")).getJSONObject("queuedSubmission").getString("id")
        assertEquals(1, rpc("thread/queue/list").entries().size)
        rpc("thread/queue/delete", obj("queuedSubmissionId" to queued))
        if (peer != null) {
            val thread = peer.call("thread/resume", obj("threadId" to id, "excludeTurns" to true)).getJSONObject("thread")
            assertEquals(id, thread.str("id"))
            assertEquals("active", thread.getJSONObject("status").str("type"))
        }
        val steering = input("One more detail").put("threadId", id).put("expectedTurnId", running)
        assertEquals(running, (peer ?: wire).call("turn/steer", steering).str("turnId"))
        assertEquals("completed", event("turn/completed").getJSONObject("turn").getString("status"))
        rpc("thread/name/set", obj("name" to "Mobile fixture"))
        rpc("thread/settings/update", obj("effort" to "medium"))
        val goal = rpc("thread/goal/set", obj("origin" to "user", "objective" to "Review demo", "status" to "paused"))
        assertEquals("paused", goal.getJSONObject("goal").str("status"))
        rpc("thread/goal/clear", obj("origin" to "user"))
        val recent = rpc("thread/items/list", obj("limit" to 1, "sortDirection" to "desc", "deferImages" to true))
        assertTrue(recent.str("nextCursor").isNotEmpty())
        val prior = rpc("thread/items/list", obj("limit" to 1, "sortDirection" to "desc", "deferImages" to true,
            "cursor" to recent.str("nextCursor")))
        assertNotEquals(recent.entries().first().getJSONObject("item").str("id"),
            prior.entries().first().getJSONObject("item").str("id"))
        val fork = rpc("thread/fork", obj("excludeTurns" to true)).getJSONObject("thread")
        assertNotEquals(id, fork.str("id"))
        rpc("thread/archive")
        rpc("thread/unarchive")
        delay(200)
        assertEquals(id, rpc("thread/resume", obj("excludeTurns" to true)).getJSONObject("thread").str("id"))
        return id
    }

    private suspend fun appFlow(ssh: Remote, thread: String, vault: Vault, platform: String) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var session: SessionState
            lateinit var chat: Chat
            scenario.onActivity { activity ->
                val app = ViewModelProvider(activity)[Workspace::class.java]
                session = SessionState(app, ssh.host, ssh, vault, platform)
                app.session = session
                session.load()
                session.enterId(thread)
            }
            suspend fun waitFor(condition: () -> Boolean) {
                withTimeout(15000) {
                    while (!condition()) {
                        check(session.app.notice.isBlank()) { session.app.notice }
                        delay(100)
                    }
                }
            }
            waitFor { session.chat?.messages?.isNotEmpty() == true }
            chat = session.chat!!
            assertFalse(chat.joined)
            scenario.onActivity { chat.join() }
            waitFor { chat.joined && chat.models.isNotEmpty() && !chat.loading && chat.instantInterrupt != null }
            scenario.onActivity {
                session.browse("/files")
                chat.draft = "Android **message**"
                chat.submit("Send")
            }
            waitFor { chat.active.isNotBlank() && !chat.sending }
            scenario.onActivity {
                chat.draft = "From Android"
                chat.submit("Steer")
            }
            waitFor { !chat.sending && chat.active.isBlank() && session.entries.isNotEmpty() }
            assertTrue(chat.messages.any { it.text.contains("Android **message**") })
            assertTrue(chat.messages.any { it.text.contains("Fixture **reply**") })
            assertTrue(chat.messages.none { it.delivery == "Delivery unknown" })
            assertEquals("", session.app.notice)
            scenario.onActivity { session.app.disconnect() }
        }
    }
}
