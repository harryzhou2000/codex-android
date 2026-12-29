package io.github.harryzhou2000.codex

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReaderTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun verifyAndDeduplicate() {
        val vault = Vault(temp.root, 10)
        val a = vault.document("hello", "a.md")
        val b = vault.document("hello", "b.md")
        assertEquals(a.digest, b.digest)
        assertEquals(5L, vault.bytes())
        vault.pin(a, true)
        assertTrue(runCatching { vault.document("longer", "c.md") }.isFailure)
        assertTrue(runCatching { vault.ingest("bad".byteInputStream(), "y", expected = a.digest) }.isFailure)
        assertEquals("hello", Vault(temp.root, 10).resolve(b)!!.readText())
        assertEquals(5L, vault.bytes())
    }

    @Test fun outgoingAcknowledgement() {
        val a = Message("draft", "user", listOf(Part("same")), client = "one")
        val b = a.copy(id = "saved", turn = "t")
        assertEquals(listOf(b), listOf(a).merge(b))
        assertEquals(2, listOf(b).merge(b.copy(id = "another", client = "two")).size)
    }

    @Test fun forwardTargets() {
        assertEquals("http://127.0.0.1:31415/path%20a?q=9#id",
            LocalUrl.parse("http://localhost:8312/path%20a?q=9#id").forwarded(31415))
        assertEquals("::1", LocalUrl.parse("https://[::1]").host)
        listOf("http://localhost.evil", "http://localhost@127.0.0.1", "file:///etc",
            "https://192.168.1.2", "http://0.0.0.0:345", "http://127.1").forEach {
            assertTrue(it, runCatching { LocalUrl.parse(it) }.isFailure)
        }
    }

    @Test fun realDaemonReadOnly() {
        val exe = System.getenv("CODEX_TEST_EXE")
        assumeTrue(!exe.isNullOrBlank())
        val process = ProcessBuilder(exe, "app-server", "proxy").start()
        try {
            Wire(process.inputStream, process.outputStream).use { wire ->
                runBlocking {
                    val server = wire.initialize()
                    assertTrue(server.has("platformOs"))
                    if (System.getenv("CODEX_TEST_STEER_READY") == "1") {
                        val windows = server.str("platformOs") == "windows"
                        val doctor = ProcessBuilder(localSteerCommand(windows, null, "codex")).start()
                        try {
                            doctor.outputStream.close()
                            assertTrue(doctor.waitFor(20, java.util.concurrent.TimeUnit.SECONDS))
                            val report = SteerReply(doctor.exitValue(), doctor.inputStream.bufferedReader().readText())
                            val check = parseDoctor(report, server.str("codexHome"), windows)
                            assertEquals(SteerStatus.Ready, check.status)
                        } finally { doctor.destroyForcibly() }
                    }
                    val rows = wire.call("thread/list", obj("limit" to 1, "currentAccountOnly" to true,
                        "modelProviders" to org.json.JSONArray(), "sortKey" to "recency_at", "sortDirection" to "desc"))
                    assertTrue(rows.has("data"))
                    assertTrue(wire.call("project/list", obj("limit" to 1)).has("data"))
                    rows.entries().firstOrNull()?.let { row ->
                        val id = row.getString("id")
                        assertEquals(id, wire.call("thread/read", obj("threadId" to id)).getJSONObject("thread").getString("id"))
                        val history = wire.call("thread/items/list", obj("threadId" to id, "limit" to 2,
                            "sortDirection" to "desc", "deferImages" to true))
                        assertTrue(history.has("data"))
                        for (field in listOf("parentThreadId", "attachedToThreadId")) {
                            val children = wire.call("thread/list", relatedQuery(field, id, "").put("limit", 2))
                            assertTrue(children.entries().all { it.str(field) == id })
                        }
                    }
                }
            }
        } finally { process.destroy() }
    }
}
