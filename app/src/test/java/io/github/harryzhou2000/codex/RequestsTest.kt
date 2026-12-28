package io.github.harryzhou2000.codex

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RequestsTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun resolvesOnlyLiveMatchingRequests() {
        val inbox = RequestInbox()
        val sent = mutableListOf<String>()
        fun request(id: Any, thread: String) = Approval(id, COMMAND, obj("threadId" to thread)) { sent += thread }
        val first = request(5, "one")
        val next = request("5", "two")
        inbox.receive(first)
        inbox.receive(first)
        inbox.receive(next)
        assertEquals(2, inbox.pending.size)
        inbox.resolve(5, "two")
        assertSame(first, inbox.visible)
        inbox.resolve(5, "one")
        assertSame(next, inbox.visible)
        inbox.reply(first, Json())
        inbox.reply(next, Json())
        inbox.reply(next, Json())
        assertEquals(listOf("two"), sent)
        inbox.receive(first)
        inbox.clear()
        val replacement = request(5, "three")
        inbox.receive(replacement)
        inbox.reply(first, Json())
        assertSame(replacement, inbox.visible)
        assertEquals(1, sent.size)
    }

    @Test fun questionsAndDeferral() {
        val q = Approval(1, QUESTION, obj("isBlocking" to false, "questions" to JSONArray()
            .put(obj("id" to "choice", "options" to JSONArray().put(obj("label" to "Run"))))
            .put(obj("id" to "note", "isSecret" to true)))) {}
        val inbox = RequestInbox()
        inbox.receive(q)
        assertNull(inbox.visible)
        inbox.show(q)
        q.answers["choice"] = "Run"
        assertTrue(runCatching { q.answerResult() }.isFailure)
        q.answers["note"] = "test"
        inbox.later(q)
        assertNull(inbox.visible)
        inbox.show(q)
        val result = q.answerResult().getJSONObject("answers")
        assertEquals("Run", result.getJSONObject("choice").getJSONArray("answers").getString(0))
        assertEquals("test", result.getJSONObject("note").getJSONArray("answers").getString(0))
        q.answers["choice"] = "unexpected"
        assertTrue(runCatching { q.answerResult() }.isFailure)
        inbox.clear()
        assertTrue(q.answers.isEmpty())
    }

    @Test fun decisionsUseTheServerSchema() {
        val offered = JSONArray().put("decline").put("acceptForSession")
        val cmd = Approval(1, COMMAND, obj("availableDecisions" to offered)) {}
        assertEquals(listOf("decline", "acceptForSession"), cmd.decisions.map { it.result.getString("decision") })
        assertNotNull(cmd.decisions.last().confirm)
        val network = obj("network" to obj("enabled" to true))
        val perms = Approval(2, PERMISSIONS, obj("permissions" to network)) {}
        assertEquals("turn", perms.decisions.first().result.str("scope"))
        assertEquals(network.toString(), perms.decisions.first().result.getJSONObject("permissions").toString())
        assertEquals(0, perms.decisions.last().result.getJSONObject("permissions").length())
        assertEquals("accept", Approval(3, FILES, Json()) {}.decisions.first().result.str("decision"))
        assertEquals("approved", Approval(4, LEGACY_COMMAND, Json()) {}.decisions.first().result.str("decision"))
    }

    @Test fun persistentRulesAndFileAccessAreExplicit() {
        val grant = Approval(1, FILES, obj("grantRoot" to "/output")) {}.decisions.first()
        assertTrue(grant.confirm.orEmpty().contains("/output"))
        val amend = obj("applyNetworkPolicyAmendment" to obj("network_policy_amendment" to
            obj("host" to "build.example", "action" to "deny")))
        val command = Approval(2, COMMAND, obj("availableDecisions" to JSONArray().put(amend))) {}
        val rule = command.decisions.single()
        assertTrue(rule.label.startsWith("Block"))
        assertTrue(rule.confirm.orEmpty().contains("build.example"))
        assertSame(amend, rule.result.getJSONObject("decision"))
        val details = obj("fileSystem" to obj("read" to JSONArray().put("/source"),
            "entries" to JSONArray().put(obj("path" to obj("type" to "path", "path" to "/output"), "access" to "write"))))
        assertEquals("Read · /source\nWrite · /output", details.accessSummary())
    }

    @Test fun failedResponseStaysPendingAndCannotCrossReconnect() {
        val inbox = RequestInbox()
        val request = Approval(8, QUESTION, obj("threadId" to "t")) { error("Connection closed") }
        inbox.receive(request)
        request.answers["field"] = "draft"
        assertTrue(runCatching { inbox.reply(request, Json()) }.isFailure)
        assertSame(request, inbox.visible)
        assertEquals("draft", request.answers["field"])
        inbox.clear()
        assertTrue(request.answers.isEmpty())
        assertNull(inbox.visible)
        assertTrue(inbox.pending.isEmpty())
    }

    @Test fun resizingCacheProtectsPinnedAndDraftFiles() {
        val vault = Vault(temp.root)
        assertEquals(4294967296L, vault.budget)
        val pinned = vault.document("first", "pinned")
        val draft = vault.document("second", "draft")
        val old = vault.document("remove me", "old")
        vault.pin(pinned, true)
        vault.updateDraft("t", Draft("", listOf(draft)))
        vault.resize(6)
        assertNull(vault.resolve(old))
        assertNotNull(vault.resolve(pinned))
        assertNotNull(vault.resolve(draft))
        assertTrue(runCatching { vault.document("full", "new") }.isFailure)
        vault.resize(100)
        assertNotNull(vault.document("fits", "new"))
    }
}
