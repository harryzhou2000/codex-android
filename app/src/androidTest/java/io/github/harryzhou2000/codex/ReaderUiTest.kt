package io.github.harryzhou2000.codex

import android.graphics.Bitmap
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.graphics.pdf.PdfDocument
import android.provider.MediaStore
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.semantics.SemanticsActions
import kotlinx.coroutines.runBlocking
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream

internal fun samplePdf(): ByteArray {
    val output = ByteArrayOutputStream()
    val doc = PdfDocument()
    try {
        for (i in 1..2) {
            val page = doc.startPage(PdfDocument.PageInfo.Builder(612, 792, i).create())
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            paint.color = Color.rgb(29, 63, 128)
            page.canvas.drawRect(42f, 44f, 570f, 50f, paint)
            paint.textSize = 30f
            page.canvas.drawText("Field notes  /  0$i", 42f, 105f, paint)
            paint.textSize = 16f
            paint.color = Color.DKGRAY
            page.canvas.drawText("Site observations and survey measurements", 42f, 139f, paint)
            doc.finishPage(page)
        }
        doc.writeTo(output)
    } finally { doc.close() }
    return output.toByteArray()
}

class ReaderUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private fun start(): Chat {
        ui.onNodeWithText("Try the offline reader").performClick()
        val app = ui.runOnIdle { ViewModelProvider(ui.activity)[Workspace::class.java] }
        ui.waitUntil(10000) { app.session?.chat?.messages?.isNotEmpty() == true }
        val chat = app.session!!.chat!!
        ui.runOnIdle { chat.messages = chat.messages.filter { it.id == "sample-start" } }
        return chat
    }
    private fun waitFor(matcher: SemanticsMatcher) {
        ui.waitUntil(10000) { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun checkCopy(expected: String, label: String = "Copy link") {
        waitFor(hasText(label))
        ui.onAllNodesWithText(label).onLast().performClick()
        val clipboard = ui.activity.getSystemService(android.content.ClipboardManager::class.java)
        ui.waitUntil(3000) { clipboard.primaryClip?.getItemAt(0)?.text?.toString() == expected }
    }

    private fun snapshot(name: String) {
        if (InstrumentationRegistry.getArguments().getString("screenshots") != "1") return
        ui.mainClock.advanceTimeBy(500)
        ui.waitForIdle()
        // Android window animations run outside Compose's test clock.
        android.os.SystemClock.sleep(450)
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        ui.activity.cacheDir.resolve("$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun projectHome() {
        val state = start().state
        ui.runOnIdle { state.pop() }
        ui.onNodeWithText("Offline projects").assertIsDisplayed()
        // Populate only in-memory demo rows. No saved profile or external SSH connection.
        ui.runOnIdle {
            state.app.hosts = listOf(state.host.copy(nickname = "Desktop"),
                state.host.copy(id = "secondary", nickname = "Linux"), state.host.copy(id = "portable", nickname = "Laptop"))
            state.rows = listOf("Review the project timeline", "Prepare a new build", "Check the mobile layout",
                "Add offline playback", "Compare the preview with the original design", "Improve image thumbnails",
                "Update the release notes", "Render the lighting study").mapIndexed { n, name ->
                val project = when (n) { in 0..2 -> "Studio"; in 3..6 -> "Android"; else -> "Graphics" }
                ThreadRow.from(obj("id" to "sample-$n", "name" to name, "projectName" to project, "cwd" to "/work/$project",
                    "recencyAt" to System.currentTimeMillis() / 1000 - (n * n * 640L + 120),
                    "status" to obj("type" to if (n == 0) "active" else "idle")))
            }
            state.online = true
        }
        ui.onNodeWithText("Projects").assertIsDisplayed()
        ui.onNodeWithText("New session").assertIsDisplayed()
        ui.onNodeWithText("Desktop").assertIsDisplayed()
        ui.onNodeWithText("Running").assertIsDisplayed()
        snapshot("projects")
        if (android.animation.ValueAnimator.areAnimatorsEnabled() && state.projectScroll.canScrollForward) {
            val first = ui.onNodeWithText("Studio")
            val top = first.getUnclippedBoundsInRoot().top.value
            first.performTouchInput { down(center); moveBy(Offset(0f, 210f), 120) }
            ui.waitForIdle()
            val held = first.getUnclippedBoundsInRoot().top.value - top
            assertTrue("Edge displacement $held dp", held > 0f && held <= 53f)
            first.performTouchInput { advanceEventTime(150); up() }
            ui.waitForIdle()
            assertEquals(top, first.getUnclippedBoundsInRoot().top.value, 1f)
        }
        ui.onNodeWithText("Studio").performClick()
        ui.onNodeWithText("Prepare a new build").assertDoesNotExist()
        ui.onNodeWithText("Studio").performClick()
        ui.onNodeWithText("Prepare a new build").assertIsDisplayed()
        ui.onNodeWithContentDescription("More options").performClick()
        ui.onNodeWithText("Manage remotes").assertExists()
        ui.onNodeWithText("Add remote").assertExists()
        ui.onNodeWithText("Archived sessions").assertExists()
        snapshot("menu")
        ui.runOnIdle { state.online = false }
    }

    @Test fun elasticEdgeUsesOnlyUnconsumedInput() {
        for (horizontal in listOf(true, false)) {
            val edge = ElasticEdge(horizontal, 80f)
            val delta = if (horizontal) Offset(100f, 0f) else Offset(0f, 100f)
            val user = NestedScrollSource.UserInput
            assertEquals(delta, edge.applyToScroll(delta, user) { it })
            assertFalse(edge.isInProgress)
            assertEquals(Offset.Zero, edge.applyToScroll(delta, NestedScrollSource.SideEffect) { Offset.Zero })
            assertFalse(edge.isInProgress)
            assertEquals(delta, edge.applyToScroll(delta, user) { it * .5f })
            assertTrue(edge.isInProgress)
            repeat(10) { edge.applyToScroll(delta, user) { Offset.Zero } }
            var forwarded = Offset.Zero
            edge.applyToScroll(-delta, user) { forwarded = it; it }
            assertTrue(forwarded.getDistance() in 20f..60f)
            assertFalse(edge.isInProgress)
        }
    }

    @Test fun remoteOrderPersistsAndResets() {
        val app = ui.runOnIdle { ViewModelProvider(ui.activity)[Workspace::class.java] }
        assumeTrue(app.hosts.isEmpty())
        val hosts = listOf("Desktop", "Linux", "Laptop", "Studio").map {
            Host(java.util.UUID.randomUUID().toString(), "127.0.0.1", 1, "demo", "", nickname = it)
        }
        fun attempt(host: Host) {
            ui.runOnIdle { app.open(host) }
            ui.waitUntil(18000) { !app.pending }
            ui.runOnIdle { app.notice = "" }
        }
        fun order() = ui.runOnIdle { Workspace(ui.activity.application).orderedHosts.map { it.title } }
        fun manage() {
            ui.onNodeWithContentDescription("More options").performClick()
            ui.onNodeWithText("Manage remotes").performClick()
            ui.onNodeWithText("Reorder").performClick()
        }
        try {
            snapshot("welcome")
            hosts.take(3).forEach(::attempt)
            attempt(hosts[1])
            assertEquals(listOf("Desktop", "Linux", "Laptop"), order())
            manage()
            ui.onNodeWithContentDescription("Move Desktop up").assertIsNotEnabled()
            ui.onNodeWithContentDescription("Move Linux up").performClick()
            assertEquals(listOf("Linux", "Desktop", "Laptop"), order())
            ui.waitForIdle()
            snapshot("order")
            val handle = ui.onNodeWithContentDescription("Drag Laptop")
            val distance = handle.fetchSemanticsNode().boundsInRoot.top -
                ui.onNodeWithContentDescription("Drag Desktop").fetchSemanticsNode().boundsInRoot.top
            handle.performTouchInput {
                down(center)
                moveBy(androidx.compose.ui.geometry.Offset(0f, -distance * 1.1f))
            }
            ui.waitUntil(3000) { app.orderedHosts[1].title == "Laptop" }
            handle.performTouchInput { up() }
            ui.onNodeWithContentDescription("Close").performClick()
            attempt(hosts[0].copy(nickname = "Work"))
            attempt(hosts.last())
            assertEquals(listOf("Linux", "Laptop", "Work", "Studio"), order())
            ui.runOnIdle { app.forget(hosts[1]) }
            assertEquals(listOf("Laptop", "Work", "Studio"), order())
            manage()
            ui.onNodeWithText("Reset to order added").performClick()
            assertEquals(listOf("Work", "Laptop", "Studio"), order())
        } finally {
            ui.runOnIdle { app.hosts.forEach(app::forget); app.resetRemoteOrder() }
        }
    }

    @Test fun markdownAndLinks() {
        val chat = start()
        val text = "## Offline playback\n\nThe **player** now looks up each clip by its `SHA-256` digest before opening a connection.\n\n" +
            "- [x] Keep the original audio track\n- [ ] Check the subtitles on a phone\n\n" +
            "> Pinned clips stay available when the cache is full.\n\n" +
            "| Format | Playback | Size |\n| --- | --- | ---: |\n| MP4 | Inline | 8.2 MiB |\n| WAV | Inline | 320 KiB |\n\n" +
            "[Open report](report.html)"
        ui.runOnIdle { chat.messages = listOf(Message("reader", "assistant", listOf(Part(text)))) }
        waitFor(hasText("Open report"))
        ui.onNodeWithContentDescription("Completed").assertExists()
        ui.onNodeWithContentDescription("Pending").assertExists()
        ui.onNodeWithText("Offline playback").assertExists()
        ui.onNodeWithText("8.2 MiB").assertIsDisplayed()
        snapshot("markdown")
        ui.onNodeWithText("Open report").performClick()
        waitFor(hasContentDescription("Close viewer"))
        checkCopy("/example/report.html")
        ui.onNodeWithContentDescription("Close viewer").performClick()
        val code = "### Verify the build\n\n1. Open the project directory.\n2. Run the checks below.\n\n" +
            "```kotlin\nval cached = cache.find(digest)\nif (cached != null) {\n    player.open(cached)\n}\n```\n\n" +
            "The _full_ report is in `results.md`."
        ui.runOnIdle { chat.messages = listOf(Message("code", "assistant", listOf(Part(code)))) }
        waitFor(hasText("kotlin"))
        ui.onNodeWithText("2.").assertIsDisplayed()
        snapshot("code")
        ui.onNodeWithText("Copy").performClick()
        waitFor(hasText("Copied"))
    }

    @Test fun relatedTabsAndActivity() {
        val demo = start().state
        val now = System.currentTimeMillis() / 1000
        val app = demo.app
        ui.runOnIdle {
            val state = SessionState(app, demo.host.copy(id = "temp", address = "Desktop"), null, demo.vault, "Demo")
            app.disconnect()
            app.session = state
            state.enter(ThreadRow.from(obj("id" to "root", "name" to "Review the release", "cwd" to "/app",
                "model" to "gpt-5.5", "reasoningEffort" to "high")), fresh = true)
            state.chat!!.joined = true
            state.online = true
            fun child(name: String, age: Int, side: Boolean, active: Boolean) = ThreadRow.from(obj("id" to name,
                "name" to name, "recencyAt" to now - age, "parentThreadId" to "root",
                "attachedToThreadId" to if (side) "root" else null,
                "threadSource" to if (side) "tui_side_chat" else null,
                "status" to obj("type" to if (active) "active" else "idle")))
            state.rows = listOf(child("Check media links", 3600, true, false), child("Run unit tests", 1200, false, false),
                child("Review player controls", 120, false, true), child("Release notes", 60, true, true))
        }
        ui.onNodeWithContentDescription("Related chats").performClick()
        waitFor(hasText("Review player controls"))
        ui.onNodeWithText("Running").assertIsDisplayed()
        ui.onNodeWithText("Release notes").assertDoesNotExist()
        fun above(first: String, second: String) = assertTrue(ui.onNodeWithText(first).getUnclippedBoundsInRoot().top <
            ui.onNodeWithText(second).getUnclippedBoundsInRoot().top)
        above("Review player controls", "Run unit tests")
        snapshot("agents")
        ui.onNodeWithText("Side chats", substring = true).performClick()
        ui.waitForIdle()
        ui.onNodeWithText("Review player controls").assertDoesNotExist()
        ui.onNodeWithText("Running").assertIsDisplayed()
        above("Release notes", "Check media links")
        snapshot("side")
        ui.runOnIdle {
            val chat = app.session!!.chat!!
            chat.relations = chat.relations.map { row ->
                if (row.title == "Release notes") row.copy(status = "active · approval")
                else if (row.title == "Check media links") row.copy(status = "active · input")
                else row
            }
        }
        ui.onNodeWithText("Needs approval").assertIsDisplayed()
        ui.onNodeWithText("Needs input").assertIsDisplayed()
        ui.onNodeWithText("Release notes").performClick()
        ui.waitUntil(5000) { app.session?.chat?.id == "Release notes" }
        ui.runOnIdle { app.session!!.online = false }
    }

    @Test fun conversationControlsAndToolDetails() {
        val demo = start().state
        val app = demo.app
        val chat = ui.runOnIdle {
            val state = SessionState(app, demo.host.copy(id = "display", nickname = "Desktop"), null, demo.vault, "Demo")
            app.disconnect()
            app.session = state
            state.enter(ThreadRow.from(obj("id" to "example-65f421c9", "name" to "Offline video playback",
                "projectName" to "Studio", "cwd" to "/studio", "model" to "gpt-5.5", "reasoningEffort" to "high")), fresh = true)
            state.online = true
            state.chat!!.apply {
                joined = true
                usage = Usage(48000, 192000, 126000)
                goal = obj("status" to "active", "objective" to "Check offline video playback")
                state.queueEnabled = true
                active = "work"
                messages = listOf(
                    Message("question", "user", listOf(Part("Can I play a saved clip offline?")), "work"),
                    Message("reply", "assistant", listOf(Part("Yes. Open a clip and tap the **heart** to keep it offline.")),
                        "work", timeMs = System.currentTimeMillis()),
                    Message("cmd", "command", listOf(Part("./gradlew test")), "work", delivery = "completed", detail = "BUILD SUCCESSFUL"),
                    Message("edit", "changes", emptyList(), "work", delivery = "completed",
                        links = listOf("/studio/Player.kt"), detail = "- player.stream(url)\n+ player.open(cached)"),
                    Message("tool", "tool", listOf(Part("read_file")), "work", delivery = "inProgress", detail = "Player.kt"))
            }
        }
        try {
            ui.onNodeWithText("Context 25%").assertIsDisplayed()
            ui.onNodeWithText("Reading file").assertIsDisplayed()
            ui.onNodeWithContentDescription("Stop active turn").assertIsDisplayed()
            ui.onNodeWithContentDescription("Expand actions").performClick()
            ui.onNodeWithText("Edited 1 file").performClick()
            ui.onNodeWithText("Copy diff").assertIsDisplayed()
            snapshot("tools")
            ui.onNodeWithContentDescription("Collapse actions").performScrollTo().performClick()
            ui.runOnIdle { chat.draft = "Check the audio track too." }
            snapshot("chat")
            ui.onNodeWithContentDescription("Add files and options").performClick()
            ui.onNodeWithText("Photos and videos").assertIsDisplayed()
            snapshot("attach")
            ui.onNodeWithText("Manage goal").performClick()
            ui.onNodeWithText("Active").assertExists()
            ui.onNodeWithContentDescription("Close").performClick()
            ui.onNodeWithText("Context 25%").performClick()
            ui.onNodeWithText("Copy thread ID").assertExists()
            snapshot("details")
            ui.onNodeWithContentDescription("Close").performClick()
            ui.runOnIdle { chat.joined = false; chat.state.locks[chat.id] = true }
            ui.onNodeWithText("Locked").assertIsDisplayed()
            ui.onNodeWithText("Queue").assertIsEnabled()
            ui.onNodeWithText("Retry join").assertIsDisplayed()
            snapshot("locked")
            ui.onNodeWithText("Retry join").performClick()
            ui.onNodeWithText("Join session").assertExists()
            ui.onNodeWithContentDescription("Close").performClick()
        } finally {
            ui.runOnIdle { chat.draft = ""; chat.state.online = false }
        }
    }

    @Test fun trustedSteeringWithoutJoining() {
        val demo = start().state
        val app = demo.app
        val state = SessionState(app, demo.host.copy(id = "test-steer", nickname = "Desktop"), null, demo.vault, "windows")
        val originalMode = state.defaultMode
        val received = mutableListOf<Pair<String, String>>()
        val home = "/work/.codex"
        val id = "example-aac5357b"
        var trusted = false
        var mode = "hook"
        val client = Steering(home, false) { session, input ->
            if (session == null) {
                val hooks = Json()
                for (event in steerEvents) hooks.put(event, obj("config" to "configured", "enabled" to true,
                    "trust" to if (trusted || event != "Stop") "trusted" else "modified"))
                SteerReply(if (trusted) 0 else 3, obj("ok" to trusted, "version" to "0.2.0", "home" to home,
                    "ready" to trusted, "hooks" to hooks).toString())
            } else {
                received += session to input
                when (mode) {
                    "queue" -> SteerReply(0, obj("ok" to true, "route" to "queue", "thread" to session,
                        "status" to "queued", "resume_requested" to true, "warning" to "failed to resume").toString())
                    "unknown" -> SteerReply(1, "")
                    else -> SteerReply(0, obj("ok" to true, "route" to "hook", "thread" to session,
                        "status" to "delivered", "event" to "PostToolUse").toString())
                }
            }
        }
        val draft = "Please run the audio checks too.\nKeep the current build."
        val chat = ui.runOnIdle {
            app.disconnect()
            app.session = state
            state.enter(ThreadRow.from(obj("id" to id, "name" to "Offline video playback",
                "projectName" to "Studio", "cwd" to "/studio")), fresh = true)
            state.online = true
            state.steering = client
            state.chooseDefault("Queue")
            state.queueEnabled = true
            state.locks[id] = true
            state.checkSteering()
            state.chat!!.apply {
                active = "testing"
                messages = listOf(
                    Message("prompt", "user", listOf(Part("Can you verify offline playback?")), active),
                    Message("reply", "assistant", listOf(Part("I’m checking the saved video with networking disabled.")), active))
                this.draft = draft
            }
        }
        try {
            ui.onNodeWithContentDescription("Choose how to send").assertDoesNotExist()
            ui.onNodeWithContentDescription("Thread menu").performClick()
            ui.onNodeWithText("Options").performClick()
            ui.onNodeWithText("Check again").performScrollTo()
            ui.onNodeWithText("Trust required").assertIsDisplayed()
            ui.onNodeWithText("Stop").assertIsDisplayed()
            ui.runOnIdle { trusted = true }
            ui.onNodeWithText("Check again").performClick()
            ui.onNodeWithText("All five hooks trusted").assertIsDisplayed()
            snapshot("steer-trust")
            ui.onNodeWithContentDescription("Close options").performClick()
            ui.onNodeWithContentDescription("Stop active turn").assertDoesNotExist()
            ui.runOnIdle { state.chooseDefault("Steer") }
            ui.onNodeWithText("Steer").assertIsEnabled()
            ui.runOnIdle { state.chooseDefault("Queue") }
            ui.onNodeWithText("Queue").performTouchInput { longClick() }
            ui.onNodeWithText("Steer without joining").assertIsDisplayed()
            snapshot("steer-choices")
            ui.onNodeWithText("Steer without joining").performClick()
            ui.onNodeWithText("Delivered through the remote hook").assertIsDisplayed()
            assertEquals(listOf(id to draft), received)
            assertTrue(chat.locked && !chat.joined && chat.draft.isEmpty())
            ui.runOnIdle {
                state.chooseDefault("Steer")
                mode = "queue"
                chat.draft = "Test idle fallback"
                chat.active = ""
            }
            ui.onNodeWithText("Queue").assertIsEnabled()
            ui.onNodeWithContentDescription("Choose how to send").performClick()
            ui.onNodeWithText("Steer without joining").performClick()
            ui.onNodeWithText("Queued on host · check resume").assertIsDisplayed()
            assertEquals(2, received.size)
            assertTrue(chat.queuedRemotely && chat.draft.isEmpty() && !chat.joined)
            ui.runOnIdle { mode = "unknown"; chat.draft = "Keep this draft"; chat.submit("Steer") }
            ui.onNodeWithText("Steering delivery is uncertain.", substring = true).assertIsDisplayed()
            ui.onNodeWithText("OK").performClick()
            assertEquals("Keep this draft", chat.draft)
            ui.runOnIdle { trusted = false; chat.submit("Steer") }
            ui.onNodeWithText("Trust required.", substring = true).assertIsDisplayed()
            ui.onNodeWithText("OK").performClick()
            ui.onNodeWithContentDescription("Choose how to send").assertDoesNotExist()
            assertEquals("Keep this draft", chat.draft)
            assertEquals(3, received.size)
            ui.runOnIdle {
                trusted = true
                state.checkSteering()
                state.queueEnabled = false
                assertTrue(chat.canSteerWithoutJoin)
                state.archived = true
                assertFalse(chat.canSteerWithoutJoin)
                state.archived = false
                chat.row = chat.row.copy(restricted = true)
                assertFalse(chat.canSteerWithoutJoin)
                chat.row = chat.row.copy(restricted = false)
                chat.joined = true
                assertFalse(chat.canSteerWithoutJoin)
                chat.joined = false
                state.online = false
                assertFalse(chat.canSteerWithoutJoin)
            }
        } finally {
            ui.runOnIdle { chat.draft = ""; state.chooseDefault(originalMode); state.online = false; state.close() }
        }
    }

    @Test fun migrateAndRetainDeviceKeyAcrossRemotes() {
        val token = java.util.UUID.randomUUID().toString()
        val context = object : android.content.ContextWrapper(ui.activity) {
            override fun getSharedPreferences(name: String, mode: Int) =
                super.getSharedPreferences("$token-$name", mode)
        }
        val prefs = context.getSharedPreferences("wrapped-keys", 0)
        val first = Host("first-$token", "one", 22, "me", "pin", legacyDeviceKey = true)
        val second = first.copy(id = "second-$token", address = "two")
        val fresh = first.copy(id = "fresh-$token", address = "three", legacyDeviceKey = false)
        fun seed(host: Host): String {
            prefs.edit().putString("device-key-alias", "remote.${host.id}").commit()
            return Keys(context).publicLine()
        }
        fun identities(keys: Keys, host: Host): List<String> {
            val ssh = com.jcraft.jsch.JSch()
            keys.attach(ssh, host, byteArrayOf())
            return ssh.identityRepository.identities.map { it.publicKeyBlob.base64() }
        }
        val store = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        try {
            val primary = seed(first)
            val fallback = seed(second)
            assertNotEquals(primary, fallback)
            prefs.edit().clear().commit()
            val keys = Keys(context, listOf(first, second))
            assertEquals(primary, keys.publicLine())
            val blob = primary.split(' ')[1]
            assertEquals(listOf(blob), identities(keys, first))
            assertEquals(listOf(blob, fallback.split(' ')[1]), identities(keys, second))
            assertEquals(listOf(blob), identities(keys, fresh))
            assertFalse(store.containsAlias("remote.${fresh.id}"))
            keys.delete(first.id)
            val restarted = Keys(context, listOf(second))
            assertEquals(primary, restarted.publicLine())
            restarted.delete(second.id)
            assertFalse(store.containsAlias("remote.${second.id}"))
            assertEquals(listOf(blob), identities(restarted, fresh))
        } finally {
            for (host in listOf(first, second, fresh)) store.deleteEntry("remote.${host.id}")
            context.deleteSharedPreferences("$token-wrapped-keys")
        }
    }

    @Test fun failedSetupKeepsProfileAndDeviceKey() {
        val app = ui.runOnIdle { ViewModelProvider(ui.activity)[Workspace::class.java] }
        val name = "Offline fixture"
        ui.onNodeWithContentDescription("More options").performClick()
        ui.onNodeWithText("Add remote").performClick()
        fun fill(label: String, input: String) {
            ui.onNode(hasSetTextAction() and hasText(label)).performScrollTo().performTextReplacement(input)
        }
        fill("Remote name (optional)", name)
        fill("Host or IP", "127.0.0.1")
        fill("Port", "1")
        fill("Username", "test")
        ui.onNodeWithText("Folders and Codex executable").performScrollTo().performClick()
        fill("Readable folder", "d:\\Media")
        ui.onNodeWithText("Add").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        fill("Readable folder", "D:/media/")
        ui.onNodeWithText("Add").assertIsNotEnabled()
        fill("Readable folder", "E:")
        ui.onNodeWithText("Add").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        ui.onNodeWithContentDescription("Remove D:\\Media").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        fill("Readable folder", "C:/Work/Photos")
        ui.waitUntil(8000) { app.deviceKey.isNotBlank() }
        val key = app.deviceKey
        ui.onNodeWithText("Save and connect").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        ui.waitUntil(20000) { !app.pending }
        assertTrue("Failed connection must show an error when the spinner stops", app.notice.isNotBlank())
        val host = app.hosts.single { it.title == name }
        try {
            assertEquals("", host.fingerprint)
            assertEquals(1, host.port)
            assertEquals(listOf("/E:/", "/C:/Work/Photos"), host.readable.configured)
            assertTrue(host.readable.defaults)
            val reopened = ui.runOnIdle { Workspace(ui.activity.application) }
            assertEquals(host, reopened.hosts.single { it.id == host.id })
            assertEquals(key, reopened.keys.publicLine())
            ui.onNodeWithText("OK").performClick()
            ui.onNodeWithText(name).assertExists()
            ui.onNodeWithContentDescription("More options").performClick()
            ui.onNodeWithText("Manage remotes").performClick()
            ui.onNodeWithContentDescription("Edit remote").performClick()
            ui.onNodeWithText("127.0.0.1").assertExists()
            ui.onNodeWithContentDescription("Close").performClick()
        } finally {
            ui.runOnIdle { app.forget(host) }
        }
        ui.onNodeWithContentDescription("More options").performClick()
        ui.onNodeWithText("Options").performClick()
        ui.onNodeWithText("Copy public key").performScrollTo()
        checkCopy(key, "Copy public key")
    }

    @Test fun homeAndOptions() {
        val app = ui.runOnIdle { ViewModelProvider(ui.activity)[Workspace::class.java] }
        val original = app.cacheLimit
        ui.onNodeWithContentDescription("More options").performClick()
        ui.onNodeWithText("Add remote").assertExists()
        ui.onNodeWithText("Options").performClick()
        try {
            ui.onNodeWithText("4 GiB").performScrollTo().performClick()
            assertEquals(DEFAULT_CACHE_BYTES, app.cacheLimit)
            snapshot("options")
            ui.onNodeWithText("Custom size").performScrollTo().performClick()
            val editor = ui.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
            editor.performTextReplacement("63")
            ui.onNodeWithText("Apply").assertIsNotEnabled()
            editor.performTextReplacement("768")
            ui.onNodeWithText("Apply").performScrollTo().performClick()
            assertEquals(768L shl 20, app.cacheLimit)
            assertEquals(768L shl 20, ui.runOnIdle { Workspace(ui.activity.application).cacheLimit })
            ui.onNodeWithText("About").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Source and documentation").performScrollTo().assertIsDisplayed()
            ui.onNodeWithContentDescription("Close options").performClick()
            val state = start().state
            assertEquals(768L shl 20, state.vault.budget)
        } finally {
            ui.runOnIdle { app.changeCacheLimit(original) }
        }
    }

    @Test fun questionAndOverlappingRequests() {
        val chat = start()
        val inbox = chat.state.inbox
        val sent = mutableListOf<Json>()
        val questions = JSONArray()
            .put(obj("id" to "build", "header" to "Build", "question" to "Which build should I use?",
                "options" to JSONArray().put(obj("label" to "Preview", "description" to "Minified for testing"))
                    .put(obj("label" to "Debug", "description" to "Includes debugging tools"))))
            .put(obj("id" to "label", "header" to "Label", "question" to "How should I name it?",
                "isOther" to true, "options" to JSONArray().put(obj("label" to "Latest"))))
        val question = Approval(0, QUESTION, obj("threadId" to chat.id, "questions" to questions)) { sent.add(it) }
        ui.runOnIdle { inbox.receive(question) }
        ui.onNodeWithText("Next").assertIsNotEnabled()
        ui.onNodeWithText("Minified for testing").performClick()
        snapshot("question")
        ui.onNodeWithText("Next").performClick()
        ui.onNodeWithText("Write another answer").performClick()
        ui.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput("Trial")
        ui.onNodeWithText("Back").performScrollTo().performClick()
        ui.onNodeWithText("Next").performScrollTo().performClick()
        ui.onNodeWithText("Trial").assertExists()
        ui.runOnIdle {
            inbox.receive(Approval(1, COMMAND, obj("threadId" to "another", "command" to "pwd")) { sent.add(it) })
        }
        ui.onNodeWithText("Review later").performScrollTo().performClick()
        ui.onNodeWithText("pwd").assertIsDisplayed()
        ui.runOnIdle { inbox.resolve(1, "another") }
        ui.onNodeWithText("Review").performClick()
        ui.onNodeWithText("Send answers").performScrollTo().performClick()
        ui.waitForIdle()
        val data = sent.single().getJSONObject("answers")
        assertEquals("Preview", data.getJSONObject("build").getJSONArray("answers").getString(0))
        assertEquals("Trial", data.getJSONObject("label").getJSONArray("answers").getString(0))
        assertTrue(inbox.pending.isEmpty())
    }

    @Test fun approvalsAndPermissions() {
        val chat = start()
        val inbox = chat.state.inbox
        val sent = mutableListOf<Json>()
        fun prompt(id: Int, method: String, p: Json) = ui.runOnIdle {
            inbox.receive(Approval(id, method, p.put("threadId", chat.id)) { sent.add(it) })
        }
        prompt(1, COMMAND, obj("reason" to "Run tests?", "command" to "./gradlew test", "cwd" to "/example",
            "availableDecisions" to JSONArray().put("accept").put("decline")))
        ui.onNodeWithText("Run tests?").assertIsDisplayed()
        snapshot("approval")
        ui.onNodeWithText("Allow for session").assertDoesNotExist()
        ui.onNodeWithText("Allow once").performClick()
        ui.runOnIdle {
            chat.messages = listOf(Message("edit", "changes", listOf(Part("Edited a file")), "change", detail = "+line added"))
        }
        prompt(2, FILES, obj("turnId" to "change", "itemId" to "edit", "grantRoot" to "/docs"))
        ui.onNodeWithText("+line added").assertIsDisplayed()
        ui.onNodeWithText("Allow write access").performScrollTo().performClick()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Decline").performScrollTo().performClick()
        prompt(3, PERMISSIONS, obj("permissions" to obj("network" to obj("enabled" to true))))
        ui.onNodeWithText("Allow for session").performScrollTo().performClick()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Allow for session").performScrollTo().performClick()
        ui.onNodeWithText("Confirm").performClick()
        ui.waitForIdle()
        assertEquals(3, sent.size)
        assertEquals("accept", sent[0].getString("decision"))
        assertEquals("decline", sent[1].getString("decision"))
        assertEquals("session", sent[2].getString("scope"))
        assertTrue(sent[2].getJSONObject("permissions").getJSONObject("network").getBoolean("enabled"))
    }

    @Test fun toolFormValidatesTypedAnswers() {
        val chat = start()
        val schema = obj("type" to "object", "required" to JSONArray().put("platform").put("count"),
            "properties" to obj("platform" to obj("type" to "array", "minItems" to 1, "maxItems" to 2,
                "items" to obj("enum" to JSONArray().put("Android").put("Linux"))),
                "count" to obj("type" to "integer", "minimum" to 1, "maximum" to 3)))
        val sent = mutableListOf<Json>()
        ui.runOnIdle {
            chat.state.inbox.receive(Approval(9, ELICIT, obj("threadId" to chat.id, "serverName" to "builder",
                "mode" to "form", "requestedSchema" to schema)) { sent.add(it) })
        }
        ui.onNodeWithText("Send to tool").assertIsNotEnabled()
        ui.onNodeWithText("Android").performClick()
        val input = ui.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        input.performTextReplacement("6")
        ui.onNodeWithText("Send to tool").assertIsNotEnabled()
        input.performTextReplacement("2")
        ui.onNodeWithText("Send to tool").performScrollTo().performClick()
        ui.waitForIdle()
        val content = sent.single().getJSONObject("content")
        assertEquals(listOf("Android"), content.getJSONArray("platform").strings())
        assertEquals(2L, content.get("count"))
    }

    @Test fun sendAndInspectTools() {
        val chat = start()
        val text = "**Test** " + System.nanoTime()
        ui.onNode(hasSetTextAction()).performTextReplacement(text)
        ui.runOnIdle { assertEquals(text, chat.draft) }
        // The IME can move the composer between an injected pointer down and up.
        ui.onNodeWithContentDescription("Send message").assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
        ui.waitUntil(6000) { chat.messages.lastOrNull()?.text == text }
        ui.runOnIdle {
            ui.activity.currentFocus?.let { view ->
                view.context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                    .hideSoftInputFromWindow(view.windowToken, 0)
                view.clearFocus()
            }
        }
        val bytes = ByteArrayOutputStream()
        val bmp = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.GREEN)
        bmp.compress(Bitmap.CompressFormat.PNG, 100, bytes)
        val asset = chat.state.vault.ingest(bytes.toByteArray().inputStream(), "plot.png")
        val image = Message("test-view", "image", listOf(Part(ref = "/example/plot.png", asset = asset)), detail = "/example/plot.png")
        val changes = Message("test-edit", "changes", listOf(Part("Edited 1 file")), detail = "+added")
        ui.runOnIdle { chat.messages = listOf(image, changes) }
        waitFor(hasText("View image", substring = true))
        ui.onNodeWithText("Edited 1 file").performClick()
        waitFor(hasText("+added", substring = true))
        ui.onNodeWithText("View image", substring = true).performClick()
        waitFor(hasContentDescription("plot.png"))
        ui.onNodeWithContentDescription("plot.png").performClick()
        waitFor(hasContentDescription("Close viewer"))
        ui.onNodeWithContentDescription("Close viewer").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithContentDescription("Close viewer").fetchSemanticsNodes().isEmpty() }
        ui.waitForIdle()
        ui.onNodeWithText("View image", substring = true).performScrollTo().performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithContentDescription("plot.png").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun pdfPagesAndDamagedFileStayInTheViewer() {
        val state = start().state
        val asset = state.vault.ingest(samplePdf().inputStream(), "survey.pdf")
        ui.runOnIdle { state.show(asset.copy(mime = "application/octet-stream"), "/example/survey.pdf") }
        waitFor(hasContentDescription("PDF page 1"))
        ui.onNodeWithText("Previous").assertIsNotEnabled()
        ui.onNodeWithText("Next").performClick()
        waitFor(hasContentDescription("PDF page 2"))
        ui.onNodeWithText("Next").assertIsNotEnabled()
        snapshot("pdf")
        ui.onNodeWithText("Previous").performClick()
        waitFor(hasContentDescription("PDF page 1"))
        ui.onNodeWithContentDescription("Close viewer").performClick()
        // Generic downloads with no file extension must use the PDF header.
        val unknown = asset.copy(name = "download", mime = "application/octet-stream")
        ui.runOnIdle { state.show(unknown, "/example/download") }
        waitFor(hasContentDescription("PDF page 1"))
        ui.onNodeWithContentDescription("Close viewer").performClick()
        val broken = state.vault.document("%PDF-1.7\u0000broken", "bad.pdf")
        ui.runOnIdle { state.show(broken, "/example/bad.pdf") }
        waitFor(hasText("Can’t preview this PDF", substring = true))
        ui.onNodeWithText("Download").assertIsDisplayed()
        ui.onNodeWithContentDescription("Close viewer").performClick()
        ui.onNodeWithContentDescription("Add files and options").assertIsDisplayed()
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test fun pasteSeveralImagesAndPlainText() {
        val chat = start()
        val resolver = ui.activity.contentResolver
        val clipboard = ui.activity.getSystemService(ClipboardManager::class.java)
        val photos = mutableListOf<android.net.Uri>()
        try {
            for ((i, color) in listOf(Color.RED, Color.BLUE).withIndex()) {
                val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, "paste-$i.png")
                        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }))
                photos += uri
                checkNotNull(resolver.openOutputStream(uri)).use {
                    val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(color)
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
                resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            }
            val clip = ClipData.newUri(resolver, "Photos", photos.first()).apply {
                addItem(resolver, ClipData.Item(photos.last()))
            }
            val field = ui.onNode(hasSetTextAction())
            ui.runOnIdle { chat.draft = "Compare "; clipboard.setPrimaryClip(clip) }
            field.performClick()
            field.performSemanticsAction(SemanticsActions.PasteText)
            ui.waitUntil(15000) { chat.files.size == 2 }
            assertEquals("Compare ", chat.draft)
            assertEquals(2, chat.files.map { it.digest }.distinct().size)
            chat.files.forEach { waitFor(hasContentDescription("Preview ${it.name}")) }
            ui.runOnIdle { clipboard.setPrimaryClip(ClipData.newPlainText("Example", "test")) }
            field.performSemanticsAction(SemanticsActions.PasteText)
            ui.waitUntil(5000) { "test" in chat.draft }
            ui.runOnIdle { clipboard.setPrimaryClip(clip) }
            ui.onNodeWithContentDescription("Add files and options").performClick()
            ui.onNodeWithText("Paste images").performClick()
            ui.waitUntil(15000) { chat.files.size == 4 }
            assertEquals(4, chat.files.map { it.name }.distinct().size)
            assertEquals(chat.files.take(2).map { it.digest }, chat.files.drop(2).map { it.digest })
            assertEquals(4, chat.state.vault.draft(chat.id).files.size)
        } finally {
            ui.runOnIdle {
                clipboard.clearPrimaryClip()
                while (chat.files.isNotEmpty()) chat.removeFile(0)
                chat.draft = ""
            }
            photos.forEach { resolver.delete(it, null, null) }
        }
    }

    @Test fun compactComposerPreviewsBeforeSending() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("fixtures") == "1")
        val chat = start()
        val files = listOf("coast.jpg", "landscape.jpg", "notes.txt").map { name ->
            ui.activity.cacheDir.resolve(name).inputStream().use { chat.state.vault.ingest(it, name) }
        }
        val field = ui.onNode(hasSetTextAction())
        try {
            ui.runOnIdle {
                files.forEach(chat.state.vault::hold)
                chat.files = files
                chat.draft = "Compare these photos.\nFocus on the horizon.\nWhich one is clearer?"
            }
            waitFor(hasContentDescription("Preview coast.jpg"))
            waitFor(hasContentDescription("Preview landscape.jpg"))
            ui.onNodeWithContentDescription("Preview coast.jpg").assertIsDisplayed()
            ui.onNodeWithContentDescription("Remove notes.txt").assertIsDisplayed()
            snapshot("composer")
            val height = field.fetchSemanticsNode().size.height
            ui.runOnIdle { chat.draft += "\nFour\nFive\nSix\nSeven" }
            assertEquals(height, field.fetchSemanticsNode().size.height)
            ui.onNodeWithContentDescription("Preview coast.jpg").performClick()
            waitFor(hasContentDescription("Close viewer"))
            ui.onNodeWithContentDescription("Close viewer").performClick()
            ui.onNodeWithContentDescription("Remove coast.jpg").performClick()
            ui.onNodeWithContentDescription("Preview coast.jpg").assertDoesNotExist()
            assertEquals(files.drop(1), chat.files)
        } finally {
            ui.runOnIdle {
                while (chat.files.isNotEmpty()) chat.removeFile(0)
                chat.draft = ""
            }
        }
    }

    @Test fun sentImageIsInline() {
        val chat = start()
        val bytes = ByteArrayOutputStream()
        Bitmap.createBitmap(36, 36, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, bytes)
        val asset = chat.state.vault.ingest(bytes.toByteArray().inputStream(), "sent.png")
        ui.runOnIdle {
            chat.state.vault.hold(asset)
            chat.messages = emptyList()
            chat.files = listOf(asset)
        }
        waitFor(hasContentDescription("Preview sent.png"))
        ui.onNodeWithContentDescription("Send message").performClick()
        waitFor(hasContentDescription("sent.png"))
        ui.onNodeWithContentDescription("Preview sent.png").assertDoesNotExist()
        ui.onNodeWithContentDescription("sent.png").assertIsDisplayed()
        ui.onNodeWithContentDescription("Download file").assertDoesNotExist()
        ui.onNodeWithContentDescription("sent.png").performClick()
        waitFor(hasContentDescription("Close viewer"))
        ui.onNodeWithText("Download").assertIsDisplayed()
    }

    @Test fun thinkingIsLiveOnlyAndRepliesHaveTimes() {
        val chat = start()
        val time = System.currentTimeMillis()
        val reasoning = obj("type" to "reasoning", "id" to "r")
        val reply = obj("type" to "agentMessage", "id" to "answer", "text" to "Finished the check.")
        fun emit(method: String, data: Json) = ui.runOnIdle {
            runBlocking { chat.event(method, data.put("turnId", "work")) }
        }
        ui.runOnIdle { chat.messages = emptyList(); chat.active = "work" }
        emit("item/started", obj("item" to reasoning))
        emit("item/reasoning/summaryTextDelta", obj("itemId" to "r", "delta" to "**Checking "))
        emit("item/reasoning/summaryTextDelta", obj("itemId" to "r", "delta" to "previews**"))
        ui.onNodeWithText("Checking previews").assertIsDisplayed()
        emit("item/completed", obj("item" to reasoning.put("summary", JSONArray(listOf("Checking previews")))))
        emit("item/started", obj("item" to reply, "startedAtMs" to time - 1000))
        emit("item/agentMessage/delta", obj("itemId" to "answer", "delta" to " More"))
        assertEquals(time - 1000, chat.messages.single().timeMs)
        emit("item/completed", obj("item" to reply, "completedAtMs" to time))
        ui.runOnIdle { chat.active = "" }
        assertEquals(time, chat.messages.single().timeMs)
        ui.onNodeWithText("Reasoning summary").assertDoesNotExist()
        ui.onNodeWithText("Checking previews").assertDoesNotExist()
        ui.onNodeWithContentDescription("Message time ", substring = true).assertIsDisplayed()
    }

    @Test fun foldedActionsKeepTheirDetails() {
        val chat = start()
        ui.runOnIdle {
            chat.messages = listOf(
                Message("cmd", "command", listOf(Part("build")), detail = "build output"),
                Message("edit", "changes", listOf(Part("Edited main.kt")), detail = "+line"),
                Message("img", "image", listOf(Part(ref = "/example/plot.png"))))
        }
        ui.onNodeWithText("3 actions").assertExists()
        ui.onNodeWithText("Edited main.kt").assertDoesNotExist()
        ui.onNodeWithContentDescription("Expand actions").performClick()
        ui.onNodeWithText("Edited main.kt").performClick()
        waitFor(hasText("+line", substring = true))
        ui.onNodeWithContentDescription("Collapse actions").performScrollTo().performClick()
        ui.onNodeWithText("Edited main.kt").assertDoesNotExist()
    }

    @Test fun sendPreferenceAndOneShotOverride() {
        val chat = start()
        val state = chat.state
        val original = state.defaultMode
        try {
            ui.runOnIdle { state.chooseDefault("Queue"); chat.active = "test-turn" }
            ui.onNodeWithContentDescription("Add files and options").performClick()
            ui.onNodeWithText("Send settings").performClick()
            ui.onNodeWithText("Steer").performClick()
            ui.onNodeWithContentDescription("Close options").performClick()
            assertEquals("Steer", state.app.sendDefault(state.host))
            ui.onNode(hasSetTextAction()).performTextInput("follow up")
            ui.onNodeWithContentDescription("Steer message").performTouchInput { longClick() }
            ui.onNodeWithText("Queue after turn").performClick()
            ui.waitUntil(6000) { chat.draft.isEmpty() }
            assertEquals("Steer", state.defaultMode)
            ui.onNodeWithContentDescription("Stop active turn").assertExists()
        } finally {
            ui.runOnIdle { state.chooseDefault(original) }
        }
    }

    private fun web(view: View): android.webkit.WebView? {
        if (view is android.webkit.WebView) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) {
            web(view.getChildAt(i))?.let { return it }
        }
        return null
    }

    @Test fun copyExternalAndForwardedLinks() {
        val state = start().state
        val local = "http://localhost:2017/a%20b?x=42#part"
        for (url in listOf("https://example.org/page?a=1&b=2#section", local)) {
            ui.runOnIdle { state.link(url, "") }
            checkCopy(url)
            ui.onNodeWithText("Cancel").performClick()
        }
        val target = LocalUrl.parse(local)
        ui.runOnIdle { state.forward = target to 12345 }
        ui.onNodeWithText("Copy URL").performClick()
        checkCopy(target.forwarded(12345), "Copy phone URL")
        ui.onNodeWithText("Copy URL").performClick()
        checkCopy(local, "Copy original link")
        ui.runOnIdle { state.forward = null }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test fun galleryImageOpensAndReturnsToReport() {
        val state = start().state
        val dir = "/example/review/site"
        val path = "/example/results/one #2.png"
        val ref = "../../results/one%20%232.png?rev=3#detail"
        val markup = """<style>body{margin:0}img{display:block;width:100%;height:220px}</style>
            <a href="$ref"><img src="$ref"></a>""" + "<p>Details</p>".repeat(100)
        val report = state.vault.document(markup, "gallery.html")
        val bytes = ByteArrayOutputStream().also {
            val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.MAGENTA)
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        val photo = state.vault.ingest(bytes.inputStream(), path)
        state.vault.bind(path, photo)
        state.vault.bind("/private/hidden.png", photo)
        val opened = Opened(report, "$dir/gallery.html")
        assertNull(runBlocking { ReportResources(state, opened).read("%2e%2e/../../private/hidden.png") })
        assertEquals(path, state.resolve(ref, dir))
        ui.runOnIdle { state.app.viewer = opened }
        fun view() = android.view.inspector.WindowInspector.getGlobalWindowViews().firstNotNullOfOrNull(::web)
        ui.waitUntil(15000) { ui.runOnUiThread { view()?.let { it.progress == 100 && it.contentHeight > 900 } == true } }
        assertEquals(photo, state.vault.lookup("manifest/${report.digest}/$dir/$path"))
        // Opening a pinned version must match the thumbnail even if the host
        // path has since been rebound to a newer digest.
        state.vault.bind(path, state.vault.document("new version", "replacement.txt"))
        val original = ui.runOnUiThread { view()!! }
        checkCopy("$dir/gallery.html")
        val at = IntArray(2)
        ui.runOnUiThread { original.getLocationOnScreen(at) }
        val now = android.os.SystemClock.uptimeMillis()
        for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
            val event = android.view.MotionEvent.obtain(now, android.os.SystemClock.uptimeMillis(), action,
                at[0] + 100f, at[1] + 90f, 0)
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            InstrumentationRegistry.getInstrumentation().sendPointerSync(event)
            event.recycle()
        }
        ui.waitUntil(8000) { state.app.viewer?.asset == photo }
        checkCopy("/example/results/one%20%232.png?rev=3#detail")
        ui.onAllNodesWithContentDescription("Close viewer").onLast().performClick()
        ui.waitUntil(5000) { state.app.viewer == opened }
        ui.runOnIdle { assertSame(original, view()) }
        ui.onNodeWithContentDescription("Close viewer").performClick()
    }

    @Test fun nestedSvgPaintsInFullViewer() {
        val state = start().state
        val svg = state.vault.document("""<svg xmlns="http://www.w3.org/2000/svg" width="8" height="8">
            <rect width="8" height="8" fill="blue"/></svg>""", "blue #1.svg")
        state.vault.bind("/example/blue #1.svg", svg)
        val ref = "blue%20%231.svg"
        val page = Opened(state.vault.document("![Sample]($ref)", "intro.md"), "/example/intro.md")
        ui.runOnIdle { state.app.viewer = page }
        ui.waitUntil(15000) { ui.runOnUiThread { page.resourcesLoaded } }
        ui.runOnIdle { state.link(ref, page.directory, fromReport = true) }
        waitFor(hasText("blue #1.svg"))
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        // A successful link lookup alone does not establish that WebView painted
        // the image in the second dialog. Check the actual composited pixels.
        ui.waitUntil(20000) {
            android.os.SystemClock.sleep(250)
            val screen = automation.takeScreenshot()
            try {
                val pixel = screen.getPixel(screen.width / 2, screen.height / 2)
                Color.blue(pixel) > 200 && Color.red(pixel) < 50 && Color.green(pixel) < 50
            } finally { screen.recycle() }
        }
        snapshot("expanded-svg")
        ui.onAllNodesWithContentDescription("Close viewer").onLast().performClick()
        ui.runOnIdle { assertSame(page, state.app.viewer) }
        ui.onNodeWithContentDescription("Close viewer").performClick()
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test fun offlineDocument() {
        val chat = start()
        for ((name, content) in listOf("report.html" to "<h1>Report</h1>".repeat(30),
            "readme.md" to "# Offline heading\n\n".repeat(30))) {
            val asset = chat.state.vault.document(content, name)
            ui.runOnIdle { chat.state.show(asset, "/docs/$name") }
            ui.waitUntil(20000) {
                ui.runOnUiThread {
                    val viewer = android.view.inspector.WindowInspector.getGlobalWindowViews().firstNotNullOfOrNull(::web)
                    viewer != null && viewer.progress == 100 && viewer.url == Reader.ORIGIN + "/report/index.html" &&
                        viewer.contentHeight > 900 && !viewer.settings.javaScriptEnabled && viewer.settings.blockNetworkLoads
                }
            }
            ui.onNodeWithContentDescription("Close viewer").performClick()
            ui.waitUntil(5000) { ui.onAllNodesWithContentDescription("Close viewer").fetchSemanticsNodes().isEmpty() }
        }
    }

    // Run in separate instrumentation processes with a force-stop between phases.
    @Test fun draftRestart() {
        val phase = InstrumentationRegistry.getArguments().getString("draftPhase")
        assumeTrue(phase != null)
        val chat = start()
        val text = "Draft with **media**"
        if (phase == "save") {
            val attachment = chat.state.vault.document("Saved file", "draft.md")
            ui.runOnIdle {
                chat.state.vault.hold(attachment)
                chat.files = listOf(attachment)
            }
            ui.onNode(hasSetTextAction()).performTextInput(text)
            ui.activityRule.scenario.close()
        } else {
            assertEquals(text, chat.draft)
            assertEquals("Saved file", chat.state.vault.resolve(chat.files.single())?.readText())
            ui.onNodeWithContentDescription("Send message").performClick()
            ui.waitUntil(5000) { chat.files.isEmpty() && chat.draft.isEmpty() }
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test fun linkedDocuments() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("media") == "1")
        val chat = start()
        val assets = listOf("coast.jpg", "landscape.jpg", "music.mp3", "color.mp4", "demo.mp4", "readme.md", "report.html")
            .map { name -> ui.activity.cacheDir.resolve(name).inputStream().use { chat.state.vault.ingest(it, name) } }
        ui.runOnIdle {
            assets.forEach(chat.state.vault::hold)
            chat.files = assets
            chat.draft = "Local **report**"
        }
        ui.onNodeWithContentDescription("Send message").performClick()
        ui.waitUntil(8000) { chat.files.isEmpty() && !chat.sending }
        for (asset in assets.takeLast(2)) {
            val path = chat.messages.last().parts.first { it.asset == asset }.ref
            ui.runOnIdle { chat.state.link(path, "") }
            waitFor(hasContentDescription("Keep offline"))
            ui.waitUntil(15000) {
                ui.onAllNodes(hasContentDescription("Keep offline") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            val base = path.substringBeforeLast('/')
            for (image in assets.take(2)) {
                val manifest = "manifest/${asset.digest}/$base/$base/${image.name}"
                assertEquals(image, chat.state.vault.lookup(manifest))
            }
            ui.onNodeWithContentDescription("Close viewer").performClick()
            ui.waitUntil(5000) { ui.onAllNodesWithContentDescription("Close viewer").fetchSemanticsNodes().isEmpty() }
        }
    }

    @Test fun compactMediaAndActivity() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("media") == "1")
        val chat = start()
        val vault = chat.state.vault
        for (name in listOf("landscape.jpg", "coast.jpg", "demo.mp4", "music.mp3")) {
            val asset = ui.activity.cacheDir.resolve(name).inputStream().use { vault.ingest(it, name) }
            vault.bind("/example/$name", asset)
        }
        val markdown = "![Video](demo.mp4)\n\n![music.mp3](music.mp3)\n\n" +
            "![First photo](landscape.jpg)\n\n![Second photo](coast.jpg)"
        fun event(method: String, params: Json) = ui.runOnIdle { runBlocking { chat.event(method, params) } }
        ui.runOnIdle { chat.messages = listOf(Message("demo", "assistant", listOf(Part(markdown)), "work")) }
        event("turn/started", obj("turn" to obj("id" to "work", "status" to "inProgress")))
        waitFor(hasText("Thinking"))
        waitFor(hasContentDescription("Video thumbnail"))
        waitFor(hasContentDescription("First photo"))
        waitFor(hasContentDescription("Second photo"))
        ui.onAllNodesWithContentDescription("Expand file").assertCountEquals(2)
        ui.onAllNodesWithContentDescription("Download file").assertCountEquals(2)
        for ((i, name) in listOf("demo.mp4", "music.mp3").withIndex()) {
            ui.onAllNodesWithContentDescription("Expand file")[i].performScrollTo().performClick()
            checkCopy("/example/$name")
            ui.onNodeWithContentDescription("Close viewer").performClick()
            ui.waitUntil(5000) { chat.state.app.viewer == null }
        }
        val first = ui.onNodeWithContentDescription("First photo").getUnclippedBoundsInRoot()
        val second = ui.onNodeWithContentDescription("Second photo").getUnclippedBoundsInRoot()
        assertEquals(first.top, second.top)
        assertTrue(second.left > first.right)
        ui.onRoot().captureToImage().asAndroidBitmap().let { bitmap ->
            ui.activity.cacheDir.resolve("media-layout.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        event("item/started", obj("turnId" to "work", "item" to obj("id" to "cmd",
            "type" to "commandExecution", "status" to "inProgress", "command" to "test")))
        waitFor(hasText("Running test"))
        event("turn/completed", obj("turn" to obj("id" to "work", "status" to "completed")))
        ui.onNodeWithText("Running test").assertDoesNotExist()
        ui.onNodeWithText("Thinking").assertDoesNotExist()
    }

    @Test fun mediaPlayback() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("fixtures") == "1")
        val chat = start()
        val extra = InstrumentationRegistry.getArguments().getString("media") == "1"
        for (name in if (extra) listOf("demo.mp4", "color.mp4", "music.mp3") else listOf("video.mp4", "audio.wav")) {
            val input = ui.activity.cacheDir.resolve(name)
            val asset = input.inputStream().use { chat.state.vault.ingest(it, name) }
            ui.runOnIdle {
                chat.state.vault.hold(asset)
                chat.messages = emptyList()
                chat.files = listOf(asset)
                chat.draft = "**Media**"
            }
            ui.onNodeWithContentDescription("Send message").performClick()
            val label = if (name.endsWith(".mp4")) "Play video" else "Play audio"
            waitFor(hasContentDescription(label))
            if (name.endsWith(".mp4")) waitFor(hasContentDescription("Video thumbnail"))
            ui.onNodeWithContentDescription("Download file").assertExists()
            ui.onNodeWithContentDescription("Expand file").assertExists()
            ui.onNodeWithContentDescription(label).performScrollTo().performClick()
            ui.waitUntil(14000) {
                if (name.endsWith(".mp4")) ui.runOnUiThread {
                    val player = findPlayer(ui.activity.window.decorView)?.player
                    player?.playbackState == Player.STATE_READY && player.currentPosition > 0L
                } else ui.onAllNodesWithText("0:01 /", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
        }
    }

    private fun findPlayer(view: View): PlayerView? {
        if (view is PlayerView) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) {
            findPlayer(view.getChildAt(i))?.let { return it }
        }
        return null
    }
}
