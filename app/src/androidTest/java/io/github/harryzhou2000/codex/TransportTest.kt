package io.github.harryzhou2000.codex

import androidx.test.platform.app.InstrumentationRegistry
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
            args.getString("pin")!!, "", "/files")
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
        val folder = args.getString("mediaRoot") ?: "/files"
        val host = Host(id, "127.0.0.1", args.getString("sshPort")!!.toInt(), "test", pin!!, folder, folder)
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
                    assertNull(ssh.readRoot("/other/secret.png"))
                    assertNull(ssh.readRoot("${folder}2/sibling.png"))
                    val extra = setOf("/other/images")
                    assertEquals("/other/images", ssh.readRoot("/other/images/a.png", extra))
                    assertNull(ssh.readRoot("/other/secret.png", extra))
                    assertNull(ssh.readRoot("/other/images2/a.png", extra))
                    assertTrue(ssh.list(folder).any { RemotePath.native(it.path) == path })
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
                        appFlow(ssh, thread, vault, server)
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

    private suspend fun appFlow(ssh: Remote, thread: String, vault: Vault, server: Json) {
        val account = ssh.wire.readAccount()
        val platform = server.str("platformOs")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var session: SessionState
            lateinit var chat: Chat
            scenario.onActivity { activity ->
                val app = ViewModelProvider(activity)[Workspace::class.java]
                session = SessionState(app, ssh.host, ssh, vault, platform, account, server.str("codexHome"))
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
                session.browse(ssh.host.root)
                chat.draft = "Android **message**"
                chat.submit("Send")
            }
            waitFor { chat.active.isNotBlank() && !chat.sending }
            // Drive the active turn directly on the UI thread. ActivityScenario
            // can wait for a quiet frame until after a fast turn has finished.
            withContext(Dispatchers.Main) {
                assertFalse(chat.activity.isNullOrBlank())
                chat.draft = "From Android"
                chat.submit("Steer")
            }
            waitFor { !chat.sending && chat.active.isBlank() && session.entries.isNotEmpty() }
            assertNull(chat.activity)
            assertTrue(chat.messages.any { it.text.contains("Android **message**") })
            assertTrue(chat.messages.any { it.text.contains("Fixture **reply**") })
            assertTrue(chat.messages.none { it.delivery == "Delivery unknown" })
            assertEquals("", session.app.notice)
            if (platform == "windows") {
                scenario.onActivity {
                    chat.draft = "Interrupt fixture"
                    chat.submit("Send")
                }
                waitFor { chat.active.isNotBlank() && !chat.sending }
                withContext(Dispatchers.Main) { chat.interrupt(chat.active) }
                waitFor { chat.stoppedTurn?.str("status") == "interrupted" }
                scenario.onActivity { chat.draft = "Unsent draft" }
                ssh.wire.close()
                waitFor { session.remote !== ssh && session.online && chat.joined && !chat.loading }
                assertSame(chat, session.chat)
                assertEquals("Unsent draft", chat.draft)
                assertFalse(chat.messages.any { it.text == chat.draft })
                scenario.onActivity {
                    session.screenOff()
                    assertFalse(session.online)
                    assertSame(session, session.app.session)
                    session.unlocked()
                }
                waitFor { session.online && chat.joined && !chat.loading }
                assertEquals("Unsent draft", chat.draft)
                assertEquals(1, chat.messages.count { it.text == "Android **message**" })
            }
            if (platform == "windows") {
                waitFor { chat.stoppedTurn?.str("status") == "interrupted" }
                scenario.onActivity { chat.resumeWork(chat.stoppedTurn!!.getString("id")) }
                waitFor { chat.active.isNotBlank() }
                waitFor { chat.active.isBlank() && chat.stoppedTurn == null }
                assertEquals("Unsent draft", chat.draft)
                assertEquals(1, chat.messages.count { it.text == chat.continuation })
            }
            if (args.getString("media") == "1") {
                val pagePort = args.getString("pagePort")!!.toInt()
                val sent = listOf("readme.md", "report.html", "coast.jpg", "landscape.jpg", "demo.mp4",
                    "color.mp4", "music.mp3", "notes.txt").map { name ->
                    context.cacheDir.resolve(name).inputStream().use { vault.ingest(it, name) }
                }
                val caption = "Check **these files**"
                scenario.onActivity {
                    sent.forEach(vault::hold)
                    chat.files = sent
                    chat.draft = caption
                    chat.submit("Send")
                }
                waitFor { !chat.sending && chat.files.isEmpty() && chat.active.isBlank() }
                val connection = checkNotNull(session.remote)
                val dir = "${ssh.host.root}/${sent.documentFolder()}"
                assertEquals(sent.size, connection.list(dir).size)
                for (file in sent) {
                    val path = "$dir/${file.name}"
                    assertEquals(file.digest, connection.fetch(path, vault).digest)
                }
                val messages = connection.wire.call("thread/items/list",
                    obj("threadId" to thread, "limit" to 15, "sortDirection" to "desc", "deferImages" to true))
                val content = messages.entries().map { it.getJSONObject("item") }
                    .first { it.str("type") == "userMessage" && it.toString().contains(caption) }.entries("content")
                for (file in sent.filterNot { it.mime.startsWith("image/") }) {
                    assertTrue(file.name, content.any { it.str("text").contains(file.name) })
                }
                val embeds = content.flatMap { Reader.blocks(it.str("text")).filterIsInstance<Block.Media>() }
                for (video in sent.filter { it.mime.startsWith("video/") })
                    assertTrue(embeds.any { it.ref.endsWith(video.name) })
                assertFalse(embeds.any { it.ref.endsWith(".md") || it.ref.endsWith(".html") })
                val photos = content.count { it.has("imageRef") || it.str("type") in setOf("image", "localImage") }
                val shape = "${chat.model} ${chat.capabilities} " + content.map { it.str("type") + "/" + it.keys().asSequence().toList() }
                assertTrue(shape, "image" in chat.capabilities)
                assertEquals(shape, 2, photos)
                if (pagePort > 0) {
                    val url = "http://localhost:$pagePort/"
                    scenario.onActivity {
                        chat.draft = "[Host page]($url)"
                        chat.submit("Send")
                    }
                    waitFor { !chat.sending && chat.active.isBlank() && chat.messages.any { it.text.contains(url) } }
                    scenario.onActivity {
                        session.link(url, chat.row.cwd)
                        assertEquals(url, session.app.linkPrompt)
                        session.relay(url)
                        session.app.linkPrompt = ""
                    }
                    waitFor { session.forward != null }
                    Socket("127.0.0.1", session.forward!!.second).use { socket ->
                        socket.soTimeout = 5000
                        socket.getOutputStream().write("GET / HTTP/1.1\r\nHost: 127.0.0.1:${session.forward!!.second}\r\nConnection: close\r\n\r\n".toByteArray())
                        val status = socket.getInputStream().bufferedReader().readLine()
                        assertTrue(status, status.contains(" 200 "))
                    }
                    scenario.onActivity { session.stopRelay() }
                }
            }
            scenario.onActivity { session.app.disconnect() }
        }
    }
}
