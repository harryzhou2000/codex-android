package io.github.harryzhou2000.codex

import android.graphics.Bitmap
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream

class ReaderUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private fun start(): Chat {
        ui.onNodeWithText("Try the offline reader").performScrollTo().performClick()
        val app = ui.runOnIdle { ViewModelProvider(ui.activity)[Workspace::class.java] }
        ui.waitUntil(10000) { app.session?.chat?.messages?.isNotEmpty() == true }
        val chat = app.session!!.chat!!
        ui.runOnIdle { chat.messages = chat.messages.filter { it.id == "sample-start" } }
        return chat
    }
    private fun waitFor(matcher: SemanticsMatcher) {
        ui.waitUntil(10000) { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun sendAndInspectTools() {
        val chat = start()
        val text = "**Test** " + System.nanoTime()
        ui.onNode(hasSetTextAction()).performTextInput(text)
        ui.onNodeWithContentDescription("Send message").performClick()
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
        ui.onNodeWithContentDescription("Send message").performClick()
        waitFor(hasContentDescription("sent.png"))
        ui.onNodeWithContentDescription("sent.png").assertIsDisplayed()
        ui.onNodeWithContentDescription("Download file").assertIsDisplayed()
        ui.onNodeWithContentDescription("Expand file").performClick()
        waitFor(hasContentDescription("Close viewer"))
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
            ui.onNodeWithContentDescription("Close").performClick()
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

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test fun offlineDocument() {
        val chat = start()
        fun web(view: View): android.webkit.WebView? {
            if (view is android.webkit.WebView) return view
            if (view is ViewGroup) for (i in 0 until view.childCount) {
                web(view.getChildAt(i))?.let { return it }
            }
            return null
        }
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
            waitFor(hasText(label))
            ui.onAllNodesWithText(label).onFirst().performScrollTo().performClick()
            ui.waitUntil(14000) {
                ui.runOnUiThread {
                    val player = findPlayer(ui.activity.window.decorView)?.player
                    player?.playbackState == Player.STATE_READY && player.currentPosition > 0L
                }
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
