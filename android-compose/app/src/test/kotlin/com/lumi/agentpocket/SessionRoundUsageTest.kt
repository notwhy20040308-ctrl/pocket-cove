package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SessionRoundUsageTest {
    private val session = "codex:main/owner"
    private val agent = "codex:sub+tool"
    private val cursor = "r:2+/="
    private val partial: (String) -> String = { "$it partial" }

    @Test fun usageAndAgentCursorsAreIndependentAndScopesAreEncoded() {
        assertEquals(
            "/api/agents/sessions/codex%3Amain%2Fowner/telemetry?include=rounds&agentScope=codex%3Asub%2Btool&beforeRound=r%3A2%2B%2F%3D",
            roundUsagePath(session, RoundUsagePart.Rounds, agent, cursor)
        )
        assertEquals(
            "/api/agents/sessions/codex%3Amain%2Fowner/telemetry?include=roundAgents&beforeAgent=r%3A2%2B%2F%3D",
            roundUsagePath(session, RoundUsagePart.Agents, agent, cursor)
        )
    }

    @Test fun wireRowsKeepSegmentIdentityAndMeasuredZeroDistinctFromUnknown() {
        val body = JSONObject("""
            {"sessionId":"$session","agentScope":"$agent","roundsPage":{"schemaVersion":1,"status":"ready",
            "revision":"rev-2","next":"$cursor","epochs":[{"epochId":"e1","startedAt":null,"inheritedTokens":0}],
            "items":[{"epochId":"e1","turnId":"t5","ordinal":1,"continuation":true,"status":"interrupted",
            "title":"查库存导出 🧾","metrics":{"userTokens":{"value":0,"basis":"measured"},
            "intermediateTokens":{"value":32,"basis":"estimated"},"outputTokens":{"value":45,"basis":"partial"},
            "finalTokens":{"value":null,"basis":"unknown"}}}]}}
        """.trimIndent())
        val response = parseRoundUsageResponse(body, session, agent, RoundUsagePart.Rounds, "etag-2")
        val page = requireNotNull(response.page)
        val row = page.rounds.single()
        assertTrue(row.continuation)
        assertEquals("interrupted", row.status)
        assertEquals("rev-2", page.revision)
        assertEquals(cursor, page.next)
        assertEquals("etag-2", response.etag)
        assertEquals("0", page.epochs.single().inheritedTokens?.display(partial))
        assertEquals("0", row.metrics["userTokens"]?.display(partial))
        assertEquals("≈32", row.metrics["intermediateTokens"]?.display(partial))
        assertEquals("45 partial", row.metrics["outputTokens"]?.display(partial))
        assertEquals("—", row.metrics["finalTokens"]?.display(partial))
        assertFalse(row.key == row.copy(epochId = "e0").key)
        assertThrows(IllegalArgumentException::class.java) {
            parseRoundUsageResponse(body, session, MAIN_ROUND_AGENT, RoundUsagePart.Rounds, "")
        }
    }

    @Test fun olderGatewayAndPartialIndexDoNotLookLikeAuthoritativeEmptyPages() {
        val body = JSONObject().put("sessionId", session).put("agentScope", agent)
        assertEquals(RoundPageStatus.Unsupported, parseRoundUsageResponse(body, session, agent, RoundUsagePart.Rounds, "").status)
        val wire = JSONObject().put("schemaVersion", 1).put("status", "building").put("items", org.json.JSONArray())
        body.put("roundsPage", wire)
        assertEquals(RoundPageStatus.Building, parseRoundUsageResponse(body, session, agent, RoundUsagePart.Rounds, "").status)
        wire.put("status", "ready")
        assertThrows(IllegalArgumentException::class.java) {
            parseRoundUsageResponse(body, session, agent, RoundUsagePart.Rounds, "")
        }
        wire.put("revision", "empty-revision")
        assertEquals(RoundPageStatus.Ready, parseRoundUsageResponse(body, session, agent, RoundUsagePart.Rounds, "").status)
    }

    private val mainKey = RoundPageKey(RoundSessionKey("gateway-a", session), RoundUsagePart.Rounds, MAIN_ROUND_AGENT)

    private fun page(revision: String, next: String?, vararg ordinals: Int) = RoundUsagePage(
        revision, next, rounds = ordinals.map { UsageRound("e", "t$it", it) }
    )

    private val saved = RoundUsageSnapshot(listOf(
        RoundCachedPage(null, "head-etag", page("old", "old-cursor", 6, 5)),
        RoundCachedPage("old-cursor", "tail-etag", page("old", null, 4, 3))
    ), 1000)

    @Test fun notModifiedKeepsAllSuccessfulPagesAndSavedTime() {
        val calls = mutableListOf<Triple<RoundPageKey, String?, String?>>()
        val paging = RoundUsagePaging { key, before, etag -> calls += Triple(key, before, etag); null }
        val result = paging.reload(mainKey, saved, saved.content().rounds.last().key)
        assertSame(saved, result.snapshot)
        assertEquals(listOf(Triple(mainKey, null, "head-etag")), calls)
        assertEquals(1000L, result.snapshot?.updatedAt)
    }

    @Test fun refreshRebuildsTheSameGenerationThroughTheVisibleTailBeforeReplacingSavedPages() {
        val calls = mutableListOf<String?>()
        val paging = RoundUsagePaging { _, before, _ ->
            calls += before
            val wire = when (before) {
                null -> page("new", "p2", 8, 7)
                "p2" -> page("new", "p3", 6, 5)
                "p3" -> page("new", null, 4, 3)
                else -> error("wrong cursor")
            }
            RoundUsageResponse(RoundPageStatus.Ready, wire)
        }
        val fresh = paging.reload(mainKey, saved, saved.content().rounds.last().key).snapshot
        assertEquals(listOf(null, "p2", "p3"), calls)
        assertEquals(listOf(8, 7, 6, 5, 4, 3), fresh?.content()?.rounds?.map { it.ordinal })
    }

    @Test fun incompleteReplacementCannotOverwritePreviouslySuccessfulCoverage() {
        val paging = RoundUsagePaging { _, before, _ ->
            if (before == null) RoundUsageResponse(RoundPageStatus.Ready, page("next", "p2", 8, 7))
            else RoundUsageResponse(RoundPageStatus.Building, page("next", null, 6))
        }
        val result = paging.reload(mainKey, saved, saved.content().rounds.last().key)
        assertNull(result.snapshot)
        assertEquals(RoundPageStatus.Building, result.status)
    }

    @Test fun staleCursorReloadIsScopedAndAuthorityMayClearOldRows() {
        val calls = mutableListOf<Triple<RoundPageKey, String?, String?>>()
        val paging = RoundUsagePaging { key, before, etag ->
            calls += Triple(key, before, etag)
            if (before != null) throw PocketHttp.ApiError(409, JSONObject())
            RoundUsageResponse(RoundPageStatus.Ready, page("empty", null))
        }
        val withNext = saved.copy(pages = saved.pages.take(1))
        val result = paging.append(mainKey, withNext, saved.content().rounds.first().key)
        assertEquals(listOf(Triple(mainKey, "old-cursor", null), Triple(mainKey, null, null)), calls)
        assertEquals(emptyList<UsageRound>(), result.snapshot?.content()?.rounds)
        assertNull(result.snapshot?.next)
    }

    @Test fun quickSwitchUsesTheThreeMostRecentActiveAgentsWithStableTies() {
        val same = "2026-12-01T12:00:00Z"
        val agents = listOf(mainRoundAgent,
            RoundAgent("b", "subagent", "second", same),
            RoundAgent("a", "subagent", "first", same),
            RoundAgent("c", "subagent", "third", "2026-12-01T12:00:01Z"),
            RoundAgent("inactive", "subagent", "", null),
            RoundAgent("old", "subagent", "", "2026-12-01T11:00:00Z")
        )
        assertEquals(listOf("c", "a", "b"), recentRoundAgents(agents).map { it.agentId })
    }
}
