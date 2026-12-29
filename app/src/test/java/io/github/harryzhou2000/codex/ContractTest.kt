package io.github.harryzhou2000.codex

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ContractTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun toolAndStatusLabels() {
        assertEquals("Run command", toolName("functions · exec_command"))
        assertEquals("View image", toolName("mcp__tools__view_image"))
        assertEquals("Read file", toolName("readFile"))
        assertEquals("Extra high", effortLabel("xhigh"))
        val edit = Message("id", "changes", emptyList(), links = listOf("app.kt"), delivery = "inProgress")
        assertEquals("Running", edit.actionState)
        assertEquals("Editing 1 file", edit.actionTitle())
        val done = edit.copy(links = listOf("app.kt", "test.kt"), delivery = "completed")
        assertEquals("Edited 2 files", done.actionTitle())
        val failed = done.copy(delivery = "failed")
        assertEquals("Failed", failed.actionState)
        assertEquals("Edit 2 files", failed.actionTitle())
        assertEquals("Canceled", done.copy(delivery = "cancelled").actionState)
        assertEquals("Start subagent", Message("id", "agents", listOf(Part("spawnAgent"))).actionTitle())
    }

    @Test fun agesHandleBoundaryValuesAndBadTimestamps() {
        assertEquals("Now", shortAge(90, 100))
        assertEquals("1m", shortAge(40, 100))
        assertEquals("2h", shortAge(2800, 10000))
        assertEquals("1d", shortAge(100, 86500))
        assertEquals("", shortAge(Long.MIN_VALUE))
        assertEquals("", shortAge(Long.MAX_VALUE))
    }

    @Test fun remoteDisplayOrderIsIndependentOfConnectionAndRename() {
        val a = Host("a", "work", 22, "me", "")
        val b = a.copy(id = "b")
        val c = a.copy(id = "c")
        val saved = listOf(a, b).withProfile(a.copy(nickname = "Lab")).withProfile(c)
        assertEquals(listOf("a", "b", "c"), saved.map { it.id })
        assertEquals("Lab", saved.first().title)
        assertEquals(listOf("b", "a", "c"), saved.orderedByIds(listOf("b", "removed", "b")).map { it.id })
        assertEquals(saved, saved.orderedByIds(emptyList()))
    }

    @Test fun onlyPreUpgradeDeviceProfilesAreEligibleForLegacyAuthentication() {
        val fresh = Host("id", "host", 22, "user", "pin")
        assertFalse(Host.from(fresh.json()).legacyDeviceKey)
        val old = fresh.json().apply { remove("legacyDeviceKey") }
        assertTrue(Host.from(old).legacyDeviceKey)
        assertFalse(Host.from(old.put("imported", true)).legacyDeviceKey)
    }

    @Test fun distinguishMissingExecutableFromUnavailableDaemon() {
        fun missing(text: String, exit: Int = -1) = ProxyDiagnostics().apply { write(text.toByteArray()) }.missingCommand(exit)
        assertTrue(missing("zsh:1: command not found: codex\n"))
        assertTrue(missing("sh: 1: codex: not found"))
        assertTrue(missing("", 127))
        assertFalse(missing("Error: cannot connect to daemon socket: No such file or directory", 1))
        assertFalse(missing("x".repeat(2048) + "codex: command not found", 1))
    }

    @Test fun accountDisplaysOnlyRelevantFieldsAndPreservesCacheScope() {
        val profile = obj("type" to "chatgpt", "email" to "a@example.org", "planType" to "plus", "workspaceName" to "Studio")
        val data = obj("userId" to "u", "account" to profile)
        val account = RemoteAccount.from(data)
        assertEquals("ChatGPT", account.provider)
        assertEquals("a@example.org", account.email)
        assertEquals("Studio", account.workspace)
        assertEquals("Plus", account.plan)
        assertEquals("u\u0000chatgpt\u0000a@example.org\u0000Studio".digest(), account.scope)
        profile.put("planType", "pro")
        assertEquals(account.scope, RemoteAccount.from(data).scope)
        profile.put("workspaceName", "Another")
        assertNotEquals(account.scope, RemoteAccount.from(data).scope)
        profile.put("type", "apiKey")
        val key = RemoteAccount.from(data)
        assertEquals("API key", key.provider)
        assertTrue(listOf(key.email, key.workspace, key.plan).all { it.isEmpty() })
        assertEquals("Signed out", RemoteAccount.from(obj("requiresOpenaiAuth" to true)).provider)
        assertEquals("No account reported", RemoteAccount.from(Json()).provider)
    }

    @Test fun formatInlineBothDirections() {
        val body = "**Overview**\n\n![Preview](chart.png)\n\n[Track](mix.wav)\n\n[Watch](vid.mp4)\n\n" +
            "```html\n<img src=\"code.png\">\n```\n\n|Time|Value|\n|---|---|\n|1|2|"
        val parser = HistoryParser(Vault(temp.root))
        val user = parser.parse(obj("id" to "one", "type" to "userMessage",
            "content" to JSONArray().put(obj("type" to "text", "text" to body))), "turn")!!
        val reply = parser.parse(obj("id" to "two", "type" to "agentMessage", "text" to body), "turn")!!
        val blocks = Reader.blocks(user.text)
        assertEquals(blocks, Reader.blocks(reply.text))
        assertEquals(listOf("chart.png"), blocks.filterIsInstance<Block.Media>().map { it.ref })
        val links = blocks.filterIsInstance<Block.Rich>().flatMap { it.runs }.mapNotNull { it.link }
        assertEquals(listOf("mix.wav", "vid.mp4"), links)
        val media = "![Track](mix.wav) ![Watch](vid.mp4) [Photo](chart.png)"
        assertEquals(listOf("mix.wav", "vid.mp4"), Reader.blocks(media).filterIsInstance<Block.Media>().map { it.ref })
        val page = Reader.page(media, true)
        assertTrue(page.html.contains("<audio") && page.html.contains("<video") && page.html.contains("<a href="))
        assertEquals("2", blocks.filterIsInstance<Block.Table>().single().rows.last().last().body.filterIsInstance<Block.Rich>().single().text)
        assertTrue(blocks.filterIsInstance<Block.Code>().single().source.contains("code.png"))
    }

    @Test fun cannotRunRemoteMarkup() {
        val report = Reader.page("""<script>alert(1)</script><iframe src="file:///priv"></iframe>
            <img src="../outside.png" onerror="steal()"><img src="https://localhost:5000/go">
            <a href="javascript:evil()">x</a><img src="plot.png">""", false)
        for (bad in listOf("alert(", "steal(", "<iframe", "javascript:", "https://localhost")) {
            assertFalse(bad, report.html.contains(bad))
        }
        assertTrue(report.refs.containsValue("plot.png"))
        assertTrue(runCatching { RemotePath.join("/root/report", "../outside.png") }.isFailure)
    }

    @Test fun galleryKeepsEveryImageAndSeparatesNavigationFromResources() {
        val body = (0 until 98).joinToString("") { i ->
            val ref = "../../images/frame-${i % 91}.png"
            """<a href="$ref"><img src="$ref"></a>"""
        }
        val page = Reader.page("""<title>Page title</title><nav><a href="#frames">Jump</a></nav>
            <a href="../details.md">Notes</a><a href="https://example.org/x?q=y#part">Site</a>
            <a href="http://localhost:2017/">Local</a><a href="clip.mp4">Movie</a>
            <div id="frames">$body</div>""", false)
        assertEquals(0, page.omitted)
        assertEquals(91, page.resources.size)
        assertEquals(95, page.refs.size)
        val doc = org.jsoup.Jsoup.parse(page.html)
        assertFalse(doc.body().text().contains("Page title"))
        assertEquals(98, doc.select("img[src]").size)
        assertEquals("#frames", doc.selectFirst("nav a")!!.attr("href"))
        doc.select("img[src]").forEach {
            assertEquals(it.attr("src"), it.parent()!!.attr("href"))
            assertTrue(it.attr("src").removePrefix(Reader.ORIGIN) in page.resources)
        }
        assertTrue(page.refs.containsValue("https://example.org/x?q=y#part"))
        assertFalse(page.html.contains("example.org"))
        assertTrue(page.resources.all { page.refs.getValue(it).endsWith(".png") })
    }

    @Test fun documentMediaOpensWithoutAllowingNetworkResources() {
        val media = Reader.page("""<img src="photo.png"><video><source src="clip.mp4"></video>
            <audio src="recording.wav"></audio><img src="https://example.org/blocked.png">
            <a href="image-ref:secrets">Private</a><a href="//example.org/">Host</a>
            <a href="intent:app">Intent</a><a href="DATA:payload">Data</a>""", false)
        assertEquals(listOf("photo.png", "clip.mp4", "recording.wav"), media.refs.values.toList())
        val doc = org.jsoup.Jsoup.parse(media.html)
        assertEquals(3, doc.select("a[href]").size)
        assertEquals(1, doc.select("a img[src]").size)
        assertEquals(3, media.resources.size)
        val large = Reader.page((1..2050).joinToString("") { "<img src='$it.png'>" }, false)
        assertEquals(2048, large.resources.size)
        assertEquals(2, large.omitted)
    }

    @Test fun linkResolutionNormalizesBeforePermissionChecksAndPreservesDriveBoundaries() {
        val base = "D:\\work\\site\\galleries\\review"
        val image = RemotePath.resolveLink(base, "../../runs/./test/../frame.png")
        assertEquals("/D:/work/site/runs/frame.png", image)
        assertTrue(RemotePath.within("/D:/work/site", image))
        assertFalse(RemotePath.within("/D:/work/site/galleries", image))
        assertEquals(image, RemotePath.resolveLink(base, "..\\..\\runs\\frame.png"))
        assertEquals("/site/a.png", RemotePath.resolveLink("/site/reports/", "../a.png"))
        assertEquals("/D:/site/report.md", RemotePath.resolveLink("", "D:/site/inner/../report.md"))
        assertFalse(RemotePath.within("/site", RemotePath.resolveLink("/site/docs", "../../secret.png")))
        listOf("../../../secret", "//server/share", "\\\\server\\share", "*/../frame", "x:y", "./other:foo",
            "x\u0000/../a", "D:/../secret", "/../secret", "../D:/data", "file://server/path").forEach { ref ->
            assertTrue(ref, runCatching { RemotePath.resolveLink("D:/site/docs", ref) }.isFailure)
        }
    }

    @Test fun pinnedDocumentsKeepSharedResources() {
        val storage = Vault(temp.root, 14)
        val report = storage.document("source", "index.html")
        val picture = storage.document("picture", "plot.png")
        storage.savePage(report, "/one", listOf(picture), true)
        storage.savePage(report, "/two", listOf(picture), true)
        storage.savePage(report, "/one", emptyList(), false)
        val reopened = Vault(temp.root, 14)
        assertTrue(reopened.pinnedPage(report, "/two"))
        assertTrue(runCatching { reopened.document("oversize", "a") }.isFailure)
        assertNotNull(reopened.resolve(picture))
        val page = Reader.page("<style>p{color:blue}</style><link rel=stylesheet href=theme.css><p>Hi</p>", false)
        assertTrue(page.html.contains("p{color:blue}"))
        assertTrue(page.refs.containsValue("theme.css"))
    }
    @Test fun pathsAreHostNativeAndBounded() {
        assertEquals("C:\\Work\\图.png", RemotePath.native(RemotePath.join("C:\\Work","图.png")))
        assertEquals("/work/dir/file", RemotePath.join("/work/dir","./file"))
        assertFalse(RemotePath.within("/work","/work2/x"))
        assertFalse(RemotePath.within("/","/sensitive"))
        listOf("/work/../file", "\\\\server\\share", "/a:b", "/root/*").forEach { ref ->
            assertTrue(runCatching { RemotePath.absolute(ref) }.isFailure)
        }
    }

    @Test fun folderAccessRequiresAnAbsoluteSubdirectory() {
        for (unsafe in listOf("", "/", "D:/", "/D:/", "D:", "/x/../y", "//server/share", "relative", "/work/*")) {
            assertNull(unsafe, RemotePath.grantable(unsafe))
        }
        assertEquals("/D:/Work/Media", RemotePath.grantable("\\\\?\\D:\\Work\\Media\\"))
        assertEquals("/D:/", RemotePath.absolute(RemotePath.absolute("D:/")))
        assertEquals("/work", RemotePath.grantable("/work/"))
        assertFalse(RemotePath.within("/D:/media", "/D:/media2/file.jpg"))
    }

    @Test fun projectDefaultsAndExtraFoldersStayScoped() {
        val host = Host("a", "example", 22, "me", "key", upload = "/upload")
        val row = ThreadRow.from(obj("id" to "thread", "cwd" to "/work/app/src"))
        val projects = Projects(listOf(Project("one", "Mobile", listOf("/work/app"))))
        assertEquals(setOf("/work/app", "/work/app/src", "/upload", "/home/me/.codex/generated_images"),
            projects.defaultFolders(row, host, "/home/me/.codex"))
        assertEquals(setOf("/work/app", "/work/app/src", "/custom/.android-uploads", "/custom/generated_images"),
            projects.defaultFolders(row, host.copy(upload = ""), "/custom"))
        val restricted = host.copy(root = "/only")
        assertTrue(projects.defaultFolders(row, restricted, null).isEmpty())
        Vault(temp.root).saveFolders(host, setOf("/media", "/", "/work/../secret"))
        val reopened = Vault(temp.root)
        assertEquals(setOf("/media"), reopened.folders(host))
        assertTrue(reopened.folders(restricted).isEmpty())
        reopened.saveFolders(host, emptySet())
        assertTrue(Vault(temp.root).folders(host).isEmpty())
    }

    @Test fun projectFilesChooseApprovedRoot() {
        val index = Projects(listOf(
            Project("one", "Mobile", listOf("/srv/app", "/srv/app/android", "D:\\Work\\Mobile")),
            Project("two", "Site", listOf("/srv/site"))))
        fun root(path: String, project: String = "", allowed: String = "/srv") = index.fileRoot(
            ThreadRow.from(obj("id" to "thread", "cwd" to path, "projectId" to project)), allowed)
        assertEquals("/srv/app/android", root("/srv/app/android/src"))
        assertEquals("/srv/site", root("/srv/app/android", "two"))
        assertEquals("/srv/unmapped", root("/srv/unmapped"))
        assertEquals("/D:/work/Mobile", root("d:/WORK/mobile/src", "one", "/D:/work"))
        assertEquals("/srv/app/android", root("/srv/app/android/src", "one", "/srv/app/android"))
        assertNull(root("/srv2/app"))
        assertNull(root("/srv/../secret"))
    }

    @Test fun actionGroupsAreLazyAndRespectTurnAndMessageBoundaries() {
        fun row(i: Int, turn: String = "t", role: String = "command") = Message("$i", role, emptyList(), turn)
        val actions = (1..100).map { row(it) }
        val rows = listOf(row(0, "earlier")) + actions + row(101, role = "assistant") + row(102)
        val folded = rows.timeline(emptySet())
        assertEquals(4, folded.size)
        assertEquals(100, folded[2].group!!.size)
        assertEquals(104, rows.timeline(setOf("t/40")).size)
        assertEquals(folded[2].key, actions.takeLast(4).timeline(emptySet()).single().key)
        assertEquals(2, actions.take(2).timeline(emptySet()).size)
    }

    @Test fun draftsSurviveRestartAndProtectFilesUntilCleared() {
        val first = Vault(temp.root, 8)
        val asset = first.document("picture", "pic.jpg")
        first.updateDraft("one", Draft("notes", listOf(asset)))
        first.flushDrafts()
        val next = Vault(temp.root, 8)
        assertEquals(Draft("notes", listOf(asset)), next.draft("one"))
        assertEquals(Draft(), next.draft("two"))
        assertTrue(runCatching { next.document("test", "another") }.isFailure)
        next.updateDraft("one", Draft())
        next.flushDrafts()
        next.document("test", "another")
        assertEquals(Draft(), Vault(temp.root).draft("one"))
    }

    @Test fun documentUploadsKeepSafeNamesAndUniqueVersions() {
        val a = Asset("a", "Index.html", "text/html", 1)
        val b = Asset("b", "photo.png", "image/png", 1)
        assertNull(listOf(b).documentFolder())
        assertEquals(listOf(a,b).documentFolder(), listOf(b,a).documentFolder())
        assertNotEquals(listOf(a,b).documentFolder(), listOf(a,b.copy(digest = "c")).documentFolder())
        for (name in listOf("index.html", "../other", "con.txt", "x\\y"))
            assertTrue(runCatching { listOf(a, b.copy(name = name)).documentFolder() }.isFailure)
        val doc = Reader.page("""<img src="file:///D:/work/test.png"><img src="file://example.com/test.jpg">""", false)
        assertEquals(listOf("file:///D:/work/test.png"), doc.refs.values.toList())
        assertTrue(Reader.blocks("http://localhost:2017/").filterIsInstance<Block.Rich>().any {
            it.runs.any { run -> run.link == "http://localhost:2017/" }
        })
    }

    @Test fun toolDetails() {
        val parser = HistoryParser(Vault(temp.root))
        val changes = JSONArray().put(obj("path" to "app/main.kt", "diff" to "-old\n+new", "kind" to obj("type" to "update")))
        val row = parser.parse(obj("type" to "fileChange", "id" to "f", "changes" to changes), "turn")!!
        assertEquals(listOf("app/main.kt"), row.links)
        assertTrue(row.detail.contains("+new"))
        val view = parser.parse(obj("id" to "v", "type" to "imageView", "path" to "/tmp/a.png"), "t")!!
        assertEquals("image", view.role)
        assertEquals("/tmp/a.png", view.parts.single().ref)
    }

    @Test fun usageAndWriterErrors() {
        val usage = Usage.from(obj("last" to obj("totalTokens" to 48000), "total" to obj("totalTokens" to 750000), "modelContextWindow" to 200000))!!
        assertEquals("24% used", usage.label)
        val conflict = RpcError(-32600,"thread t already has an active writer")
        assertTrue(conflict.writerConflict("t"))
        assertFalse(conflict.writerConflict("another"))
        assertFalse(RpcError(-32600,"invalid input").writerConflict("t"))
    }

    @Test fun projectNamesSurviveOfflineAndRespectExplicitAssignments() {
        val projects = listOf(Project("one", "Desktop", listOf("C:\\Work")),
            Project("two", "Android", listOf("C:\\Work\\client", "/Users/alex/src")),
            Project("three", "Android", listOf("/srv/app")))
        val index = Projects(JSONArray(JSONArray(projects.map(Project::json)).toString()).objects().map(Project::from))
        fun row(path: String, project: String = "") =
            ThreadRow.from(obj("id" to "thread", "cwd" to path, "projectId" to project))
        assertEquals("Android", index.title(row("c:/WORK/client/tests")))
        assertEquals("Desktop", index.title(row("c:/Work/client/tests", "one")))
        assertEquals("Android", index.title(row("/Users/alex/src/sub")))
        assertEquals("src2", index.title(row("/Users/alex/src2")))
        assertNotEquals(index.key(row("/Users/alex/src")), index.key(row("/srv/app")))
        assertEquals(index.key(row("C:/Work/client", "two")), index.key(row("/Users/alex/src/sub")))
    }
}
