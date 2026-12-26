package com.lumi.agentpocket

import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PendingInteractionsTest {
    private val fixture = JSONObject(generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "tests/fixtures/pending-answer-contract.json") }.first(File::isFile).readText())

    private fun card(section: String = "choice", id: String = "pi_test", rev: Long = 2): PendingInteraction =
        decodePendingCard(JSONObject(fixture.getJSONObject(section).toString())
            .put("schemaVersion", 1).put("interactionId", id).put("revision", rev)
            .put("sessionId", "qa:$id").put("platform", "qa").put("state", "pending")
            .put("availability", "available").put("canAnswer", true))

    private fun draft(field: PendingField) = PendingDraft(2, fields = mapOf("format" to field))

    private class Cache : PendingCache {
        val files = mutableMapOf<String, String>()
        override fun restore(scopeId: String): PendingProjection =
            files[scopeId]?.let { pendingJson.decodeFromString(it) } ?: PendingProjection()
        override fun store(scopeId: String, data: PendingProjection) { files[scopeId] = pendingJson.encodeToString(data) }
    }

    private class Endpoint(val card: PendingInteraction) : PendingEndpoint {
        override var first = PendingPage("feed", 10, listOf(card.copy(approval = null, question = null)), null)
        override var scopeId = "qa"
        override var access = listOf("question", "approval").associate { ("qa" to it) to PendingAccess(true, true) }
        var details = mutableMapOf(card.interactionId to card)
        var next: (String) -> PendingPage = { error("unexpected cursor") }
        var send: (String, String) -> JSONObject = { _, body ->
            JSONObject().put("operationId", JSONObject(body).getString("operationId")).put("state", "reconciling")
        }
        var read: (String) -> JSONObject = { throw failure(404, "OPERATION_NOT_FOUND") }
        val posts = mutableListOf<String>()
        val lookups = AtomicInteger()
        var streaming: (String, PocketStreamClient.StreamHandle, PocketStreamClient.SseListener) -> Unit = { _, handle, _ ->
            while (!handle.isClosed) Thread.sleep(10)
        }
        override fun page(cursor: String?) = if (cursor == null) first else next(cursor)
        override fun detail(id: String) = details[id] ?: throw failure(404, "INTERACTION_NOT_FOUND")
        override fun answer(id: String, envelope: String): JSONObject { posts += envelope; return send(id, envelope) }
        val dismissals = mutableListOf<String>()
        override fun dismiss(id: String, envelope: String): JSONObject { dismissals += envelope; return send(id, envelope) }
        override fun receipt(operationId: String): JSONObject { lookups.incrementAndGet(); return read(operationId) }
        override fun stream(cursor: String, handle: PocketStreamClient.StreamHandle, listener: PocketStreamClient.SseListener) =
            streaming(cursor, handle, listener)
    }
    companion object {
        private fun failure(status: Int, code: String, op: String? = null, card: PendingInteraction? = null): PocketHttp.ApiError =
            PocketHttp.ApiError(status, JSONObject().put("error", code).put("operationId", op)
                .put("interaction", card?.let { JSONObject(pendingJson.encodeToString(it)) }))
    }
    private fun machine(cache: Cache, ep: Endpoint) = PendingInteractionsMachine(cache, {}).apply { snapshot(ep); detail(ep.card.interactionId) }
    private fun fill(m: PendingInteractionsMachine, c: PendingInteraction, text: String = "备注"): PendingCardRef {
        val ref = m.state.ref(c)
        m.edit(ref) { _, _ -> draft(PendingField(listOf("a"), text)) }
        return ref
    }
    private fun completed(op: String, card: PendingInteraction) = JSONObject().put("ok", true).put("operationId", op)
        .put("interaction", JSONObject(pendingJson.encodeToString(card.copy(state = "answered", revision = card.revision + 1))))

    @Test fun dismissRetryKeepsModeAndOperationAfterRestartEvenOnReadOnlyQuestion() {
        for (mode in PendingDismissMode.entries) {
            val c = card().copy(canAnswer = false)
            val ep = Endpoint(c)
            val cache = Cache()
            val first = machine(cache, ep)
            ep.send = { _, _ -> throw java.io.IOException() }
            first.submit(first.state.ref(c), mode)
            val request = JSONObject(ep.dismissals.single())
            val op = request.getString("operationId")
            assertEquals(mode.wire, request.getString("mode"))
            assertFalse(request.has("answer"))
            val restarted = machine(cache, ep)
            ep.send = { _, _ -> completed(op, c).apply { getJSONObject("interaction").put("state", mode.terminal) } }
            restarted.retry(c.interactionId, op)
            assertEquals(ep.dismissals.first(), ep.dismissals.last())
            assertEquals(2, ep.dismissals.size)
            assertTrue(ep.posts.isEmpty())
            assertTrue(cache.restore(ep.scopeId).cards.isEmpty())
            assertTrue(cache.restore(ep.scopeId).operations.isEmpty())
        }
    }

    @Test fun nativeApprovalRequiresOfferedDecisionAndPersistentScope() {
        val c = card("approval")
        assertEquals(4, c.decisions.size)
        for (d in c.decisions) assertEquals(d.id, JSONObject(PendingDraft(2, d.id).answer(c).toString()).getString("decision"))
        val reduced = c.copy(approval = c.approval!!.copy(decisions = listOf(
            PendingDecision("allow_always", "始终允许", "  "), PendingDecision("later", "稍后"), c.decisions[1])))
        assertEquals(listOf("deny"), reduced.decisions.map { it.id })
        assertNull(PendingDraft(2, "allow_always").answer(reduced))
        assertNull(PendingDraft(2, "allow_once").answer(reduced))
        assertNull(PendingDraft(2).answer(c))
    }

    @Test fun codexDetailsAreFetchedOnDemandAndOnlySummariesSurviveRestart() {
        fun withPayload(base: PendingInteraction, edit: (JSONObject) -> Unit): PendingInteraction {
            val body = JSONObject(pendingJson.encodeToString(base))
            edit(body)
            return decodePendingCard(body)
        }
        val approval = card("approval")
        val command = withPayload(approval) {
            it.getJSONObject("approval").put("command", "qa-tool --verify").put("cwd", "/qa/project")
                .put("subject", "qa-tool --verify").put("reason", "工作目录 /qa/project")
        }
        val diff = "@@ -1 +1 @@\n-old\n+新内容\n"
        val files = withPayload(approval.copy(interactionId = "pi_files")) {
            val change = JSONObject().put("path", "old.txt").put("diff", diff)
                .put("kind", JSONObject().put("type", "update").put("move_path", "new.txt"))
            it.getJSONObject("approval").put("preview", "complete").put("changes", org.json.JSONArray().put(change))
        }
        val question = withPayload(card(id = "pi_question")) {
            val q = it.getJSONObject("question").getJSONArray("items").getJSONObject(0)
            q.put("header", "格式说明").getJSONArray("options").getJSONObject(1).put("description", "保留单位")
        }
        val ep = Endpoint(command)
        val cache = Cache()
        val m = machine(cache, ep)
        assertEquals("qa-tool --verify", m.state.items().single().approval?.command)
        assertEquals("/qa/project", m.state.items().single().approval?.cwd)

        ep.details.putAll(listOf(files, question).associateBy { it.interactionId })
        ep.first = PendingPage("feed", 11, ep.details.values.map { it.summaryOnly() }, null)
        val event = JSONObject().put("schemaVersion", 1).put("feedId", "feed").put("seq", 11)
            .put("interactionId", files.interactionId).put("revision", files.revision)
        assertTrue(m.event("pending_interaction.upsert", "feed:11", event))
        assertNull(m.state.data.cards.getValue(files.interactionId).approval)
        m.detail(files.interactionId)
        val loaded = m.state.data.cards.getValue(files.interactionId).approval!!
        assertEquals("complete", loaded.preview)
        val change = loaded.changes!!.single()
        assertTrue(change.reviewable)
        assertEquals(listOf("old.txt", "update", "new.txt", diff), listOf(change.path, change.kind?.type, change.kind?.movePath, change.diff))
        assertTrue(loaded.decisions.any { it.id == "allow_once" })
        val unknown = withPayload(files) {
            it.getJSONObject("approval").getJSONArray("changes").getJSONObject(0).getJSONObject("kind").put("type", "future")
        }
        assertEquals("future", unknown.approval!!.changes!!.single().kind?.type)
        assertEquals(listOf("deny"), unknown.approval.decisions.map { it.id })
        assertEquals(listOf("deny"), withPayload(files) { it.getJSONObject("approval").put("preview", "missing") }.decisions.map { it.id })
        m.detail(question.interactionId)
        val q = m.state.data.cards.getValue(question.interactionId).question!!.items.single()
        assertEquals("格式说明", q.header)
        assertEquals("保留单位", q.options.last().description)

        val ref = m.state.ref(question)
        m.edit(ref) { _, _ -> draft(PendingField(listOf("b"), "我的备注")) }
        for (token in listOf("qa-tool", "/qa/project", "old.txt", "new.txt", "新内容", "格式说明", "保留单位")) {
            assertFalse(cache.files.getValue("qa").contains(token))
        }
        // Older caches included subject/reason, which can themselves contain the full command and cwd.
        cache.store("qa", m.state.data)
        val restored = PendingInteractionsMachine(cache, {}).apply { restore("qa") }.state.data
        assertFalse(cache.files.getValue("qa").contains("qa-tool"))
        assertTrue(restored.cards.values.none { it.hasDetail })
        assertEquals("我的备注", restored.drafts.getValue(question.interactionId).fields.getValue("format").customText)
    }

    @Test fun independentTextAndChoicesMatchAllThreeFrozenWireAnswers() {
        val c = card()
        val answers = fixture.getJSONArray("answers")
        listOf(PendingField(listOf("a")), PendingField(listOf("b"), "附上单位"), PendingField(customText = "按时间轴整理"))
            .forEachIndexed { i, field ->
                assertEquals(pendingJson.parseToJsonElement(answers.getJSONObject(i).toString()), draft(field).answer(c))
            }
    }

    @Test fun rejectsInvalidCombinationSizeSkippedAndSensitiveAnswers() {
        val c = card()
        val q = c.question!!.items.single()
        fun accept(field: PendingField, question: PendingQuestion = q) =
            draft(field).answer(c.copy(question = PendingQuestions(listOf(question)))) != null
        assertFalse(accept(PendingField()))
        assertFalse(accept(PendingField(listOf("a", "b"))))
        assertFalse(accept(PendingField(listOf("a", "a")), q.copy(mode = "multi")))
        assertFalse(accept(PendingField(listOf("unknown"))))
        assertFalse(accept(PendingField(listOf("a"), "x"), q.copy(textPolicy = "alternative")))
        assertFalse(accept(PendingField(customText = "x"), q.copy(textPolicy = "none")))
        assertFalse(accept(PendingField(customText = "字".repeat(2731))))
        assertFalse(accept(PendingField(skipped = true)))
        assertTrue(accept(PendingField(skipped = true), q.copy(skippable = true)))
        assertFalse(accept(PendingField(listOf("a"), skipped = true), q.copy(skippable = true)))
        assertFalse(accept(PendingField(customText = "private"), q.copy(sensitive = true)))
        assertFalse(accept(PendingField(listOf("a")), q.copy(mode = "future")))
        assertTrue(accept(PendingField(listOf("a", "b"), "note"), q.copy(mode = "multi", minSelections = 2)))
        assertFalse(accept(PendingField(listOf("a", "b")), q.copy(mode = "multi", maxSelections = 1)))
        assertTrue(accept(PendingField(customText = "x"), q.copy(mode = "text", options = emptyList(), textPolicy = "required")))
    }

    @Test fun persistsBeforePostAndOnlyExplicitRetryReusesExactEnvelope() {
        val cache = Cache()
        val ep = Endpoint(card())
        val m = machine(cache, ep)
        ep.send = { id, body ->
            assertEquals(body, cache.restore("qa").operations.getValue(id).body)
            throw IOException("lost ACK")
        }
        val ref = fill(m, ep.card)
        m.submit(ref)
        m.submit(ref)
        assertEquals(1, ep.posts.size)
        val restored = machine(cache, ep)
        val op = restored.state.data.operations.getValue(ref.interactionId)
        assertEquals("备注", restored.state.data.drafts.getValue(ref.interactionId).fields.getValue("format").customText)
        restored.readReceipt(ref.interactionId, op.operationId)
        assertEquals(1, ep.posts.size)
        ep.send = { _, _ -> completed(op.operationId, ep.card) }
        restored.retry(ref.interactionId, op.operationId)
        assertEquals(listOf(op.body, op.body), ep.posts)
        assertTrue(cache.restore("qa").operations.isEmpty())
        val boot = PendingInteractionsMachine(cache, {}).apply { restore("qa") }
        assertEquals(op.operationId, boot.state.outcomes.getValue(ref.interactionId).operationId)
        assertTrue(restored.state.items().isEmpty())
        assertEquals("answered", restored.state.outcomes.getValue(ref.interactionId).terminalState)
    }

    @Test fun priorCasAndDesktopResolutionUseCanonicalCard() {
        for (resolved in listOf(false, true)) {
            val ep = Endpoint(card())
            val m = machine(Cache(), ep)
            val ref = fill(m, ep.card)
            ep.send = { _, body ->
                val latest = ep.card.copy(revision = 3, state = if (resolved) "dismissed_on_desktop" else "pending")
                throw failure(409, if (resolved) "INTERACTION_RESOLVED" else "INTERACTION_CHANGED",
                    JSONObject(body).getString("operationId"), latest)
            }
            m.submit(ref)
            m.submit(ref)
            assertEquals(1, ep.posts.size)
            assertTrue(m.state.data.operations.isEmpty())
            assertTrue(m.state.data.drafts.isEmpty())
            if (resolved) assertEquals("dismissed_on_desktop", m.state.outcomes[ref.interactionId]?.terminalState)
            else assertEquals(3L, m.state.items().single().revision)
        }
    }

    @Test fun unsupportedReadonlyAndSensitiveCannotDispatchOrCacheSensitiveInput() {
        val cache = Cache()
        val c = card()
        for (item in listOf(c.copy(canAnswer = false), c.copy(kind = "future"),
            c.copy(question = PendingQuestions(c.question!!.items.map { it.copy(sensitive = true) })), c)) {
            val ep = Endpoint(item)
            if (item == c) ep.access = mapOf(("qa" to "question") to PendingAccess(true, false))
            val m = machine(cache, ep)
            val ref = fill(m, item, if (item.question?.items?.any { it.sensitive } == true) "private-value" else "")
            m.submit(ref)
            assertTrue(ep.posts.isEmpty())
            assertFalse(cache.files.values.any { "private-value" in it })
        }
    }

    @Test fun feedAndPairChangesCannotReuseDraftOrAnswerFromOldCard() {
        val cache = Cache()
        val ep = Endpoint(card())
        val m = machine(cache, ep)
        val ref = fill(m, ep.card)
        ep.scopeId = "other"
        m.snapshot(ep)
        m.detail(ep.card.interactionId)
        m.submit(ref)
        assertTrue(m.state.data.drafts.isEmpty())
        assertTrue(ep.posts.isEmpty())
        ep.scopeId = "qa"
        m.snapshot(ep)
        assertEquals("备注", m.state.data.drafts.getValue(ref.interactionId).fields.getValue("format").customText)
        assertNotEquals(pendingScope("g", "f", "k", "pair"), pendingScope("g", "f", "k", "new"))
        assertNotEquals(pendingScope("g", "f", "k", "pair"), pendingScope("g", "new", "k", "pair"))
    }

    @Test fun pagedSnapshotIsAtomicAndMissingCardsAreCheckedById() {
        val cache = Cache()
        val ep = Endpoint(card())
        val m = machine(cache, ep)
        val other = card(id = "pi_other")
        val before = cache.files.toMap()
        ep.first = PendingPage("feed", 11, listOf(other), "cursor")
        ep.next = { throw failure(409, "SNAPSHOT_EXPIRED") }
        assertThrows(PocketHttp.ApiError::class.java) { m.snapshot(ep) }
        assertEquals(before, cache.files)
        ep.next = { cursor -> assertEquals("cursor", cursor); PendingPage("feed", 11, emptyList(), null) }
        m.snapshot(ep)
        assertEquals(2, m.state.items().size)
        assertEquals(listOf(other), m.state.items(other.sessionId))
        ep.details.remove(ep.card.interactionId)
        m.snapshot(ep)
        assertEquals(listOf(other), m.state.items())
    }

    @Test fun streamDuplicatesResetGapsAndTerminalRevisions() {
        val ep = Endpoint(card())
        val cache = Cache()
        val m = machine(cache, ep)
        val ref = fill(m, ep.card)
        ep.details[ref.interactionId] = ep.card.copy(revision = 3)
        fun event(name: String, seq: Long, revision: Long): Boolean = m.event("pending_interaction.$name", "feed:$seq",
            JSONObject().put("feedId", "feed").put("schemaVersion", 1).put("seq", seq)
                .put("interactionId", ref.interactionId).put("revision", revision))
        assertTrue(event("upsert", 11, 3))
        assertTrue(m.state.data.drafts.isEmpty())
        assertTrue(event("cleared", 11, 2))
        assertTrue(event("resolved", 12, 2))
        assertEquals(3L, m.state.items().single().revision)
        assertFalse(event("reset", 22, 4))
        assertFalse(event("resolved", 14, 4))
        assertEquals(12L, cache.restore("qa").seq)
        assertTrue(event("resolved", 13, 4))
        assertTrue(cache.restore("qa").cards.isEmpty())
    }

    @Test fun conflictAndReadonlyKeepTheOriginalOperationUntilExplicitRecovery() {
        val ep = Endpoint(card())
        val m = machine(Cache(), ep)
        val ref = fill(m, ep.card)
        m.submit(ref)
        val op = m.state.data.operations.getValue(ref.interactionId)
        ep.details[ref.interactionId] = ep.card.copy(canAnswer = false)
        m.retry(ref.interactionId, op.operationId)
        assertEquals(1, ep.posts.size)
        assertEquals(op, m.state.data.operations[ref.interactionId])
        ep.details[ref.interactionId] = ep.card
        ep.send = { _, _ -> throw failure(409, "OPERATION_CONFLICT") }
        m.retry(ref.interactionId, op.operationId)
        assertEquals(listOf(op.body, op.body), ep.posts)
        ep.read = { completed(it, ep.card) }
        m.retry(ref.interactionId, op.operationId)
        assertTrue(m.state.data.operations.getValue(ref.interactionId).conflict)
        m.reopenAfterConflict(ref, op.operationId)
        m.submit(ref)
        assertEquals(2, ep.posts.size)
        assertTrue(m.state.data.drafts.isEmpty())
        assertTrue(m.state.data.operations.isEmpty())
    }

    @Test fun negativeReceiptAndDiskFailureCannotProduceASuccessOrUntrackedPost() {
        val ep = Endpoint(card())
        val cache = Cache()
        val m = PendingInteractionsMachine(object : PendingCache by cache {
            override fun store(scopeId: String, data: PendingProjection) {
                if (data.operations.isNotEmpty()) throw IOException("disk full")
                cache.store(scopeId, data)
            }
        }, {})
        m.snapshot(ep)
        m.detail(ep.card.interactionId)
        val ref = fill(m, ep.card)
        assertThrows(IOException::class.java) { m.submit(ref) }
        assertTrue(ep.posts.isEmpty())
        val restored = machine(cache, ep)
        ep.send = { _, body -> throw failure(422, "NATIVE_REJECTED", JSONObject(body).getString("operationId")) }
        restored.submit(ref)
        restored.submit(ref)
        assertEquals(1, ep.posts.size)
        assertEquals("NATIVE_REJECTED", restored.state.outcomes[ref.interactionId]?.code)
        assertEquals(ep.card, restored.state.items().single())
    }

    @Test fun compoundFormIncludesEveryItemOnceWithIndependentMultiSelectionAndText() {
        val c = card()
        val first = c.question!!.items.single()
        val second = first.copy(id = "extras", mode = "multi", skippable = true)
        val group = c.copy(question = PendingQuestions(listOf(first, second)))
        val partial = draft(PendingField(listOf("b")))
        assertNull(partial.answer(group))
        val both = partial.copy(fields = partial.fields + ("extras" to PendingField(listOf("a", "b"), "additional")))
        val rows = JSONObject(both.answer(group).toString()).getJSONArray("items")
        assertEquals(2, rows.length())
        assertEquals("extras", rows.getJSONObject(1).getString("id"))
        assertEquals(2, rows.getJSONObject(1).getJSONArray("optionIds").length())
        assertEquals("additional", rows.getJSONObject(1).getString("text"))
    }

    @Test fun resetCanRestoreAnEarlierAuthoritativeHeadWithoutRevivingOldChoices() {
        val ep = Endpoint(card())
        val m = machine(Cache(), ep)
        val ref = fill(m, ep.card)
        val rewound = ep.card.copy(revision = 1)
        ep.first = PendingPage("feed", 4, listOf(rewound), null)
        m.snapshot(ep)
        assertEquals(1L, m.state.items().single().revision)
        assertTrue(m.state.data.drafts.isEmpty())
        m.submit(ref)
        assertTrue(ep.posts.isEmpty())
    }

    @Test fun sameScopeSnapshotExpiryAndStreamResetRestartAtCommittedCursor() = runBlocking {
        val ep = Endpoint(card())
        val called = AtomicInteger()
        val snapshots = AtomicInteger()
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ep.next = { throw failure(409, "SNAPSHOT_EXPIRED") }
        ep.streaming = { cursor, handle, listener ->
            if (called.incrementAndGet() == 1) {
                assertEquals("feed:12", cursor)
                listener.onEvent("pending_interaction.reset", "feed:14", JSONObject().put("seq", 14))
            } else {
                assertEquals("feed:14", cursor)
                while (!handle.isClosed) Thread.sleep(10)
            }
        }
        val controller = PendingInteractionsController(owner, Cache(), {
            ep.first = when (snapshots.incrementAndGet()) {
                1 -> PendingPage("feed", 10, emptyList(), "expired")
                2 -> PendingPage("feed", 12, listOf(ep.card), null)
                else -> PendingPage("feed", 14, emptyList(), null)
            }
            if (snapshots.get() > 2) ep.details.clear()
            ep
        }, { "" }, {})
        try {
            controller.resume()
            withTimeout(12000) { controller.state.first { it.ready && it.data.seq == 14L } }
            assertTrue(controller.state.value.items().isEmpty())
            assertTrue(ep.posts.isEmpty())
        } finally { controller.close(); owner.cancel() }
        Unit
    }

    @Test fun gatewayPathsCapabilitiesAndFeedBindingGuardTheExactEnvelope() {
        val c = card()
        val grant = JSONObject().put("observe", true).put("answer", true)
        val caps = JSONObject().put("pendingInteractions", JSONObject().put("question", grant))
        val gatewayId = java.util.UUID.randomUUID().toString()
        val health = JSONObject().put("gatewayId", gatewayId)
            .put("adapters", JSONObject().put("qa", JSONObject().put("capabilities", caps)))
        val page = JSONObject().put("schemaVersion", 1).put("pendingRevision", 5).put("feedId", "one")
            .put("items", org.json.JSONArray().put(JSONObject(pendingJson.encodeToString(c))))
        val gets = mutableListOf<String>()
        val posts = mutableListOf<Pair<String, String>>()
        var matches = true
        fun endpoint() = PendingGatewayEndpoint("paired", get = { path ->
            gets += path
            when (path) {
                "/api/health" -> health
                "/api/pending-interactions", "/api/pending-interactions?limit=1",
                "/api/pending-interactions?cursor=a%2Bb%2Fc" -> page
                "/api/pending-interactions/pi_test" -> JSONObject().put("interaction", JSONObject(pendingJson.encodeToString(c)))
                "/api/pending-interactions/operations/mobile-qa" -> JSONObject().put("state", "reconciling")
                else -> error(path)
            }
        }, post = { path, body -> posts += (path to body); JSONObject() },
            verifyPairing = { matches && it == gatewayId }, subscribe = { _, _, _ -> })
        val ep = endpoint()
        assertEquals(PendingAccess(true, true), ep.access["qa" to "question"])
        assertEquals(PendingAccess(false, false), ep.access["qa" to "approval"])
        assertEquals(c.summaryOnly(), ep.page("a+b/c").rows.single())
        assertEquals(c, ep.detail("pi_test"))
        val body = JSONObject().put("operationId", "mobile-qa").put("answer", fixture.getJSONArray("answers").get(1)).toString()
        ep.answer("pi_test", body)
        assertEquals("reconciling", ep.receipt("mobile-qa").getString("state"))
        matches = false
        assertThrows(IllegalStateException::class.java) { ep.answer("pi_test", body) }
        matches = true
        page.put("feedId", "two")
        assertThrows(IllegalStateException::class.java) { ep.answer("pi_test", body) }
        assertEquals(listOf("/api/pending-interactions/pi_test/answer" to body), posts)
        health.put("sessionWritesHeld", true)
        assertEquals(PendingAccess(true, false), endpoint().access["qa" to "question"])
    }

    @Test fun signedRelayAnswerRouteIsExact() {
        for (action in listOf("answer", "dismiss")) {
            val path = "/api/pending-interactions/pi_test/$action"
            assertTrue(PocketRelay.isAllowedPostTarget(path))
            listOf("$path?channel=dev", "$path/", path.replace("pi_test", "../test"))
                .forEach { assertFalse(PocketRelay.isAllowedPostTarget(it)) }
        }
    }

    @Test fun publicActionsForegroundReceiptAndRestartNeverAutoSubmit() = runBlocking {
        val ep = Endpoint(card())
        val cache = Cache()
        var alias = ""
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        fun controller() = PendingInteractionsController(owner, cache, { ep }, { alias }, { alias = it })
        val first = controller()
        val second = controller()
        try {
            withTimeout(8000) {
                first.resume()
                first.state.first { it.ready }
                first.openDetail(ep.card.interactionId).join()
                val ref = first.state.value.ref(first.state.value.items().single())
                first.setOptions(ref, "format", listOf("b")).join()
                first.setCustomText(ref, "format", "附上单位").join()
                assertTrue(first.state.value.canSubmit(ep.card))
                assertEquals(0, ep.posts.size)
                first.submit(ref).join()
                first.submit(ref).join()
                val body = JSONObject(ep.posts.single())
                assertEquals(pendingJson.parseToJsonElement(fixture.getJSONArray("answers").getJSONObject(1).toString()),
                    pendingJson.parseToJsonElement(body.getJSONObject("answer").toString()))
                first.pause()
                ep.read = { completed(it, ep.card) }
                second.resume()
                second.state.first { it.outcomes[ref.interactionId]?.code == "ANSWERED" }
                assertEquals(1, ep.posts.size)
                assertTrue(second.state.value.items().isEmpty())
                assertTrue(ep.lookups.get() > 0)
            }
        } finally { first.pause(); second.pause(); owner.cancel() }
        Unit
    }

    @Test fun staleRevisionBumpDuringInFlightSubmitPreservesDraftAndResolvedSseClearsOperation() {
        val ep = Endpoint(card())
        val cache = Cache()
        val m = machine(cache, ep)
        val ref = fill(m, ep.card, "提交保留")
        m.submit(ref)
        val op = m.state.data.operations.getValue(ref.interactionId)
        assertEquals("RECONCILING", m.state.outcomes[ref.interactionId]?.code)

        // Gateway marks card stale at rev+1 while op is reconciling -> user draft must stay intact.
        val staleCard = ep.card.copy(revision = ep.card.revision + 1, availability = "stale", canAnswer = false)
        ep.details[ref.interactionId] = staleCard
        assertTrue(
            m.event(
                "pending_interaction.upsert",
                "feed:11",
                JSONObject().put("feedId", "feed").put("schemaVersion", 1).put("seq", 11)
                    .put("interactionId", ref.interactionId).put("revision", staleCard.revision)
            )
        )
        val activeDraft = m.state.activeDraft(m.state.items().single())
        assertNotNull(activeDraft)
        assertEquals(listOf("a"), activeDraft!!.fields.getValue("format").optionIds)
        assertEquals("提交保留", activeDraft.fields.getValue("format").customText)

        // Gateway resolves card via SSE -> card AND operation clear immediately with ANSWERED outcome.
        assertTrue(
            m.event(
                "pending_interaction.resolved",
                "feed:12",
                JSONObject().put("feedId", "feed").put("schemaVersion", 1).put("seq", 12)
                    .put("interactionId", ref.interactionId).put("revision", staleCard.revision + 1)
                    .put("state", "answered")
            )
        )
        assertTrue(m.state.items().isEmpty())
        assertTrue(m.state.data.operations.isEmpty())
        assertEquals("ANSWERED", m.state.outcomes[ref.interactionId]?.code)
        assertEquals(op.operationId, m.state.outcomes[ref.interactionId]?.operationId)
        assertEquals("answered", m.state.outcomes[ref.interactionId]?.terminalState)
    }

    @Test fun draftEditsApplySynchronouslyWithoutDiskWriteAndPersistAtomicallyBeforeSubmit() = runBlocking {
        val ep = Endpoint(card())
        val storeWrites = AtomicInteger()
        val cache = object : PendingCache {
            val inner = Cache()
            override fun restore(scopeId: String) = inner.restore(scopeId)
            override fun store(scopeId: String, data: PendingProjection) {
                storeWrites.incrementAndGet()
                inner.store(scopeId, data)
            }
        }
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val controller = PendingInteractionsController(owner, cache, { ep }, { "" }, {})
        try {
            withTimeout(8000) {
                controller.resume()
                controller.state.first { it.ready }
                controller.openDetail(ep.card.interactionId).join()
                val writesBeforeEdit = storeWrites.get()
                val ref = controller.state.value.ref(controller.state.value.items().single())

                // Atomic compound updates reflect immediately on caller thread without blocking on disk store.
                controller.updateQuestionText(ref, "format", "草稿内容", clearOptions = false)
                assertEquals("草稿内容", controller.state.value.data.drafts[ref.interactionId]?.fields?.get("format")?.customText)
                controller.selectQuestionOptions(ref, "format", listOf("b"), clearCustomText = true)
                val field = controller.state.value.data.drafts[ref.interactionId]?.fields?.get("format")
                assertEquals(listOf("b"), field?.optionIds)
                assertEquals("", field?.customText)
                assertEquals(writesBeforeEdit, storeWrites.get())

                // submit() persists the updated draft + operation envelope before calling endpoint.answer().
                ep.send = { id, body ->
                    val saved = cache.restore(ep.scopeId)
                    assertEquals(body, saved.operations.getValue(id).body)
                    assertEquals(listOf("b"), saved.drafts.getValue(id).fields.getValue("format").optionIds)
                    completed(JSONObject(body).getString("operationId"), ep.card)
                }
                controller.submit(ref).join()
                assertEquals(1, ep.posts.size)
                assertTrue(controller.state.value.items().isEmpty())
            }
        } finally {
            controller.pause()
            owner.cancel()
        }
        Unit
    }
}
