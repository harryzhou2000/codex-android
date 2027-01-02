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
        context.filesDir.resolve("smoke.pub").writeText(Keys(context).publicLine())
        if (args.getString("pdf") == "1") context.filesDir.resolve("smoke.pdf").writeBytes(samplePdf())
    }
    @Test fun previewHost() {
        assumeTrue(args.getString("preview") == "1")
        check(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.MODEL.contains("sdk", true))
        val host = Host(id, "127.0.0.1", args.getString("sshPort")!!.toInt(), "test",
            args.getString("pin")!!, nickname = "Test computer")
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
            context.filesDir.resolve("smoke.pdf").delete()
        }
        check(prefs.edit().remove("launchRemote").putString("hosts", updated.toString()).commit())
    }
    @Test fun linkedReports() {
        val root = args.getString("reportRoot") ?: return
        val host = Host(id, "127.0.0.1", args.getString("sshPort")!!.toInt(), "test", args.getString("pin")!!,
            ReadLocations(listOf(root)))
        val keys = Keys(context)
        val cache = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "linked").toFile()
        try {
            runBlocking {
                Remote(host) { keys.attach(it, host, byteArrayOf()) }.use { ssh ->
                    val server = ssh.connect()
                    val vault = Vault(cache)
                    val entries = ssh.list("$root/html", listOf(root))
                    assertTrue(entries.all { it.modified > 0 })
                    assertEquals("css", FileOrder.Recent.sorted(entries).first().name)
                    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                        lateinit var session: SessionState
                        scenario.onActivity { activity ->
                            val app = ViewModelProvider(activity)[Workspace::class.java]
                            session = SessionState(app, host, ssh, vault, server.str("platformOs"))
                            app.session = session
                            session.link("html/index.html", root, force = true)
                        }
                        suspend fun loaded(name: String): Opened = withTimeout(60000) {
                            while (true) {
                                check(session.app.notice.isEmpty()) { session.app.notice }
                                val viewer = session.app.viewer
                                if (viewer != null && viewer.asset.name == name && (!viewer.report || viewer.resourcesLoaded)) break
                                delay(100)
                            }
                            checkNotNull(session.app.viewer)
                        }
                        fun follow(parent: Opened, ref: String) {
                            val raw = vault.resolve(parent.asset)!!.readText()
                            val page = Reader.page(raw, parent.asset.mime == "text/markdown")
                            assertTrue(ref, ref in page.refs.values)
                            scenario.onActivity { session.link(ref, parent.directory, fromReport = true) }
                        }
                        val top = loaded("index.html")
                        val image = "$root/static/blue #1.svg"
                        val graphic = checkNotNull(vault.lookup(top.manifestKey(image)))
                        assertNotNull(vault.lookup(top.manifestKey("$root/html/css/theme/colors.css")))
                        assertNull(vault.lookup("$root/docs/intro.md"))
                        follow(top, "../docs/intro.md")
                        val chapter = loaded("intro.md")
                        assertSame(top, chapter.parent)
                        assertEquals(graphic, vault.lookup(chapter.manifestKey(image)))
                        follow(chapter, "../html/notes.html")
                        val notes = loaded("notes.html")
                        follow(notes, "../docs/data.txt")
                        val text = loaded("data.txt")
                        assertEquals("Nested report attachment", vault.resolve(text.asset)!!.readText())
                        assertSame(notes, text.parent)
                        assertSame(chapter, notes.parent)
                        scenario.onActivity { session.app.viewer = chapter }
                        follow(chapter, "../html/index.html")
                        assertSame(top, loaded("index.html"))
                        scenario.onActivity { session.app.disconnect() }
                    }
                }
            }
        } finally {
            cache.deleteRecursively()
            context.filesDir.resolve("smoke.pub").delete()
        }
    }

    @Test fun gallery() {
        assumeTrue(args.containsKey("galleryRoot"))
        val root = args.getString("galleryRoot")!!
        val host = Host(id, "127.0.0.1", args.getString("sshPort")!!.toInt(), "test", args.getString("pin")!!,
            ReadLocations(listOf(root)))
        val keys = Keys(context)
        val cache = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "gallery").toFile()
        try {
            runBlocking {
                Remote(host) { keys.attach(it, host, byteArrayOf()) }.use { ssh ->
                    val server = ssh.connect()
                    val vault = Vault(cache)
                    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                        lateinit var session: SessionState
                        val dir = "$root/reports/site"
                        scenario.onActivity { activity ->
                            val app = ViewModelProvider(activity)[Workspace::class.java]
                            session = SessionState(app, host, ssh, vault, server.str("platformOs"))
                            app.session = session
                            session.link("$dir/index.html", "")
                        }
                        // A loaded emulator can take more than a second per SSH
                        // channel. Bound each resource wait as well as the run.
                        withTimeout(300_000) {
                            while (session.app.viewer == null) {
                                check(session.app.notice.isBlank()) { session.app.notice }
                                delay(100)
                            }
                            val report = session.app.viewer!!.asset
                            val page = Reader.page(vault.resolve(report)!!.readText(), false)
                            assertEquals(91, page.resources.size)
                            var total = 0L
                            for (key in page.resources) {
                                val path = session.resolve(page.refs.getValue(key), dir)
                                val manifest = "manifest/${report.digest}/$dir/$path"
                                val asset = withTimeout(25_000) {
                                    while (vault.lookup(manifest) == null) delay(100)
                                    checkNotNull(vault.lookup(manifest))
                                }
                                total += asset.size
                            }
                            assertTrue(total > (24L shl 20))
                            assertNull(ReportResources(session, session.app.viewer!!).read("../../../outside.png"))
                        }
                        scenario.onActivity { session.app.disconnect() }
                    }
                }
            }
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test fun exercise() {
        val pin = args.getString("pin")
        assumeTrue(!pin.isNullOrBlank())
        val automatic = args.getString("autoUpload") == "1"
        val root = args.getString("mediaRoot") ?: "/files"
        val folder = if (automatic) root.substringBeforeLast('/') + "/isolated/$UPLOAD_FOLDER" else root
        val host = Host(id, "127.0.0.1", args.getString("sshPort")!!.toInt(), "test", pin!!, ReadLocations(listOf(folder)),
            if (automatic) "" else folder)
        val keys = Keys(context)
        fun remote(h: Host) = Remote(h) { keys.attach(it, h, byteArrayOf()) }
        try {
            runBlocking {
                if (args.getString("sandbox") == "1") failedSetup(host)
                val refused = runCatching { remote(host.copy(fingerprint = "incorrect")).use { it.connect() } }.exceptionOrNull()
                assertTrue(refused.toString(), refused is HostCheck && refused.actual == pin)
                remote(host).use { ssh ->
                    val server = ssh.connect()
                    assertTrue(server.has("platformOs"))
                    assertTrue(ssh.wire.call("thread/list", obj("limit" to 1, "currentAccountOnly" to true)).has("data"))
                    val vault = Vault(context.cacheDir.resolve("test-vault"))
                    val doc = vault.document("sample", "test.md")
                    assertEquals(folder, RemotePath.absolute(ssh.uploadDirectory))
                    val path = ssh.upload(doc, vault) {}
                    assertEquals(path, ssh.upload(doc, vault) {})
                    val allowed = host.readable.configured
                    assertEquals(doc.digest, ssh.fetch(path, vault, folders = allowed).digest)
                    assertNull(RemotePath.readRoot("/other/secret.png", allowed))
                    assertNull(RemotePath.readRoot("${folder}2/sibling.png", allowed))
                    val extra = allowed + "/other/images"
                    assertEquals("/other/images", RemotePath.readRoot("/other/images/a.png", extra))
                    assertNull(RemotePath.readRoot("/other/secret.png", extra))
                    assertNull(RemotePath.readRoot("/other/images2/a.png", extra))
                    assertTrue(ssh.list(folder, allowed).any { RemotePath.native(it.path) == path })
                    assertTrue(runCatching { ssh.list(folder, listOf("/other")) }.isFailure)
                    val windows = server.str("platformOs") == "windows"
                    val roots = ssh.discoverLocations(windows, server.str("codexHome"))
                    if (windows) assertTrue(roots.any(RemotePath::isDrive)) else {
                        assertTrue("/" in roots)
                        assertTrue(ssh.list("/", roots).any { it.path == "/files" })
                    }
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

    private suspend fun failedSetup(host: Host) {
        val draft = host.copy(id = java.util.UUID.randomUUID().toString(), fingerprint = "",
            launcher = "missing-fixture-executable")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var app: Workspace
            scenario.onActivity { activity ->
                app = ViewModelProvider(activity)[Workspace::class.java]
                app.open(draft)
            }
            try {
                withTimeout(20000) { while (app.pending) delay(50) }
                assertEquals(draft, app.hosts.single { it.id == draft.id })
                val check = checkNotNull(app.pinCheck)
                assertEquals(host.fingerprint, check.second.actual)
                val trusted = draft.copy(fingerprint = check.second.actual)
                scenario.onActivity { app.open(trusted) }
                withTimeout(20000) { while (app.pending) delay(50) }
                assertNull(app.session)
                assertTrue(app.notice, app.notice.startsWith("SSH connected"))
                scenario.onActivity { activity ->
                    val saved = Workspace(activity.application)
                    assertEquals(trusted, saved.hosts.single { it.id == draft.id })
                    saved.restoreRemote()
                    assertFalse(saved.pending)
                }
            } finally {
                scenario.onActivity { app.forget(draft) }
            }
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
        suspend fun waitForListedStatus(active: Boolean) = withTimeout(1800) {
            // The initial index entry can arrive after the turn/start acknowledgement.
            do {
                val live = wire.call("thread/list", obj("includedThreadIds" to JSONArray().put(id),
                    "currentAccountOnly" to true, "modelProviders" to JSONArray(), "sourceKinds" to allThreadSources()))
                val row = live.entries().firstOrNull { it.str("id") == id }?.let(ThreadRow::from)
                if (row?.active == active) break
                delay(60)
            } while (true)
        }
        waitForListedStatus(true)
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
        waitForListedStatus(false)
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
            suspend fun waitFor(timeout: Long = 15_000, condition: () -> Boolean) {
                withTimeout(timeout) {
                    while (!condition()) {
                        check(session.app.notice.isBlank()) { session.app.notice }
                        delay(100)
                    }
                }
            }
            waitFor { session.chat?.messages?.isNotEmpty() == true }
            chat = session.chat!!
            assertFalse(chat.joined)
            val helper = checkNotNull(session.steering)
            val steering = args.getString("steer") == "1"
            val expected = if (steering) SteerStatus.Ready else SteerStatus.Missing
            waitFor { helper.check.status != SteerStatus.Unchecked }
            assertEquals(expected, helper.check.status)
            assertEquals(steering, chat.canSteerWithoutJoin)
            if (steering) {
                val input = "  Line one & \"test\"\nNext · 你好 🎧\r\n"
                scenario.onActivity {
                    chat.draft = input
                    chat.submit("Steer")
                }
                waitFor { !chat.sending && chat.steerReceipt != null }
                assertEquals(SteerReceipt(queued = false), chat.steerReceipt)
                assertFalse(chat.joined)
                assertEquals("", chat.draft)
                assertFalse(chat.messages.any { it.text == input })
                assertTrue(ssh.wire.call("thread/queue/list", obj("threadId" to thread)).entries().isEmpty())
                scenario.onActivity {
                    chat.draft = "WakeFromPhone"
                    chat.submit("Steer")
                }
                waitFor { !chat.sending && chat.steerReceipt?.queued == true }
                assertFalse(chat.joined)
                assertEquals("", chat.draft)
                waitFor { chat.active.isBlank() && chat.messages.any { it.text == "WakeFromPhone" } }
                assertEquals(1, chat.messages.count { it.text == "WakeFromPhone" })
                assertFalse(chat.joined)
            }
            scenario.onActivity { chat.join() }
            waitFor { chat.joined && chat.models.isNotEmpty() && !chat.loading && chat.instantInterrupt != null }
            assertFalse(chat.canSteerWithoutJoin)
            scenario.onActivity {
                session.browse(ssh.host.readable.configured.single())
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
                assertNotSame(helper, session.steering)
                waitFor { session.steering?.check?.status == expected }
                assertSame(chat, session.chat)
                assertEquals("Unsent draft", chat.draft)
                assertFalse(chat.messages.any { it.text == chat.draft })
                scenario.onActivity {
                    session.screenOff()
                    assertFalse(session.online)
                    assertNull(session.steering)
                    assertSame(session, session.app.session)
                    session.unlocked()
                }
                waitFor { session.online && chat.joined && !chat.loading }
                waitFor { session.steering?.check?.status == expected }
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
                }
                // Exercise the actual composer. One press must be enough to upload.
                val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
                fun clickSend(node: android.view.accessibility.AccessibilityNodeInfo): Boolean {
                    if (node.contentDescription?.toString() == "Send message") {
                        val button = generateSequence(node) { it.parent }.firstOrNull { it.isClickable }
                        return button?.isEnabled == true &&
                            button.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
                    }
                    return (0 until node.childCount).any { node.getChild(it)?.let(::clickSend) == true }
                }
                waitFor {
                    automation.rootInActiveWindow?.let(::clickSend) == true
                }
                waitFor(120_000) { !chat.sending && chat.files.isEmpty() && chat.active.isBlank() }
                val connection = checkNotNull(session.remote)
                val dir = "${session.locations.single()}/${sent.documentFolder()}"
                assertEquals(sent.size, connection.list(dir, session.locations).size)
                for (file in sent) {
                    val path = "$dir/${file.name}"
                    assertEquals(file.digest, connection.fetch(path, vault, folders = session.locations).digest)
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
            verifyPrompts(session)
            scenario.onActivity { session.app.disconnect() }
        }
    }

    private suspend fun verifyPrompts(session: SessionState) {
        val rpc = session.wire
        // Only the disposable model knows these markers. Never run the proposed command.
        for (question in listOf(true, false)) {
            val thread = rpc.call("thread/start", obj("approvalPolicy" to "on-request"))
            check(thread.str("modelProvider") == "fixture")
            val id = thread.getJSONObject("thread").getString("id")
            val input = if (question) "QuestionFixture" else "ApprovalFixture"
            val mode = if (question) obj("mode" to "plan", "settings" to obj("model" to "gpt-5.5")) else null
            val started = rpc.call("turn/start", obj("threadId" to id, "collaborationMode" to mode,
                "input" to JSONArray().put(obj("type" to "text", "text" to input))))
            val turn = started.getJSONObject("turn").getString("id")
            withTimeout(15000) {
                while (session.inbox.visible == null) delay(100)
                withContext(Dispatchers.Main) {
                    val request = checkNotNull(session.inbox.visible)
                    assertEquals(id, request.thread)
                    assertEquals(turn, request.params.str("turnId"))
                    if (question) {
                        assertEquals(QUESTION, request.method)
                        assertEquals("build", request.questions.single().str("id"))
                        request.answers["build"] = "Debug"
                        session.inbox.reply(request, request.answerResult())
                    } else {
                        assertEquals(COMMAND, request.method)
                        assertTrue(request.params.str("command").contains("echo Fixture"))
                        session.inbox.reply(request, request.decisions.single { it.label == "Stop turn" }.result)
                    }
                }
                while (true) {
                    delay(150)
                    val status = rpc.call("thread/read", obj("threadId" to id, "includeTurns" to true))
                        .getJSONObject("thread").entries("turns").lastOrNull { it.str("id") == turn } ?: continue
                    if (status.str("status") == "inProgress") continue
                    if (question) assertEquals("completed", status.str("status"))
                    else assertEquals("interrupted", status.str("status"))
                    break
                }
                assertTrue(session.inbox.pending.isEmpty())
            }
        }
    }
}
