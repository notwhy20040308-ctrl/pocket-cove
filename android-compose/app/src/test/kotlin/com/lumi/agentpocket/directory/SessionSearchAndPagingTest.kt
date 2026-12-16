package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Search and paging behavior across home and chat:
 * - Home directory pagination beyond 60 sessions up to 300 (aligned with local LRU cache)
 * - Dual-skin Home session search (instant local matching + remote full-search merge & dedup)
 * - Dual-skin In-Chat message search (local indexing, prev/next wrap-around, remote snippet parsing)
 */
class SessionSearchAndPagingTest {

    private fun sessionProjection(
        id: String,
        title: String,
        agent: String = "codex",
        cwd: String = "/workspace/demo",
        projectName: String = "Demo",
        preview: String = "Latest status",
        status: String = "idle",
        timestampMs: Long = 1_000L
    ): SessionProjection = SessionProjection(
        id = id,
        agent = agent,
        displayTitle = title,
        preview = preview,
        status = status,
        updatedAt = "2026-12-01T10:00:00Z",
        accountRef = "$agent:local",
        runHeadline = "",
        turnStartedAt = "",
        sessionKind = "primary",
        modelId = "gpt-5.4",
        timestampMs = timestampMs,
        writable = true,
        capabilities = setOf("read", "send"),
        subagentCount = 0,
        activeSubagentCount = 0,
        projectId = projectName.lowercase(),
        projectName = projectName,
        cwd = cwd
    )

    private fun turnNode(
        id: String,
        index: Int,
        role: String,
        text: String
    ): PocketModels.TurnNode = PocketModels.TurnNode().apply {
        this.id = id
        this.turnIndex = index
        this.role = role
        this.fullText = text
        this.shortLabel = text.take(48)
    }

    @Test
    fun resolveLimitsKeepFastInitial60AndCapAt800() {
        assertEquals(60, SessionDirectoryPaging.resolveRefreshLimit(0))
        assertEquals(60, SessionDirectoryPaging.resolveRefreshLimit(18))
        assertEquals(120, SessionDirectoryPaging.resolveRefreshLimit(120))
        assertEquals(800, SessionDirectoryPaging.resolveRefreshLimit(950))

        assertEquals(60, SessionDirectoryPaging.resolveNextPageLimit(60))
        assertEquals(60, SessionDirectoryPaging.resolveNextPageLimit(740))
        assertEquals(20, SessionDirectoryPaging.resolveNextPageLimit(780))
        assertEquals(0, SessionDirectoryPaging.resolveNextPageLimit(800))
        assertEquals(0, SessionDirectoryPaging.resolveNextPageLimit(840))
    }

    @Test
    fun parsePageMetaHandlesNewGatewayOldGatewayAnd800Cap() {
        // New gateway with explicit total & hasMore
        val newBody = JSONObject().apply {
            put("total", 142)
            put("offset", 0)
            put("limit", 60)
            put("hasMore", true)
        }
        val metaNew = SessionDirectoryPaging.parsePageMeta(newBody, loadedCountAfterMerge = 60, offset = 0, requestedLimit = 60)
        assertEquals(142, metaNew.total)
        assertTrue(metaNew.hasMore)

        // Old gateway omitting total & hasMore -> degrades gracefully to hasMore=false
        val oldBody = JSONObject().apply {
            put("sessions", JSONArray())
        }
        val metaOld = SessionDirectoryPaging.parsePageMeta(oldBody, loadedCountAfterMerge = 60, offset = 0, requestedLimit = 60)
        assertEquals(60, metaOld.total)
        assertFalse(metaOld.hasMore)

        // Cap at HOME_SESSIONS_MAX_LOADED (800) even when gateway says more exist
        val hugeBody = JSONObject().apply {
            put("total", 1020)
            put("offset", 740)
            put("limit", 60)
            put("hasMore", true)
        }
        val metaCapped = SessionDirectoryPaging.parsePageMeta(hugeBody, loadedCountAfterMerge = 800, offset = 740, requestedLimit = 60)
        assertEquals(1020, metaCapped.total)
        assertFalse("Must stop paginating once 800-session cache cap is reached", metaCapped.hasMore)
    }

    @Test
    fun mergeRawSessionPagesAndProjectionsDeduplicateAndRespectCap() {
        val page1 = JSONArray().apply {
            put(JSONObject().put("id", "s1").put("title", "First"))
            put(JSONObject().put("id", "s2").put("title", "Second"))
        }
        val page2 = JSONArray().apply {
            put(JSONObject().put("id", "s2").put("title", "Second Updated"))
            put(JSONObject().put("id", "s3").put("title", "Third"))
            put(JSONObject().put("id", "s4").put("title", "Fourth"))
        }
        val mergedRaw = SessionDirectoryPaging.mergeRawSessionPages(page1, page2, maxCount = 3)
        assertEquals(3, mergedRaw.length())
        assertEquals("s1", mergedRaw.getJSONObject(0).getString("id"))
        assertEquals("Second Updated", mergedRaw.getJSONObject(1).getString("title"))
        assertEquals("s3", mergedRaw.getJSONObject(2).getString("id"))

        val mergedProj = SessionDirectoryPaging.mergeSessionProjections(
            existing = listOf(
                sessionProjection("s1", "Alpha"),
                sessionProjection("s2", "Beta")
            ),
            incoming = listOf(
                sessionProjection("s2", "Beta Refresh"),
                sessionProjection("s3", "Gamma")
            ),
            maxCount = 10
        )
        assertEquals(listOf("s1", "s2", "s3"), mergedProj.map { it.id })
        assertEquals("Beta Refresh", mergedProj[1].displayTitle)
    }

    @Test
    fun homeSessionSearchMatchesFieldsAndMergesRemoteBeyond60() {
        val local = listOf(
            sessionProjection(
                id = "codex:1",
                title = "Gateway Pagination",
                cwd = "/repo/backend-api",
                projectName = "Server",
                preview = "Added offset and limit",
                timestampMs = 3_000L
            ),
            sessionProjection(
                id = "antigravity:2",
                title = "Liquid Glass Polish",
                cwd = "/repo/android-compose",
                projectName = "Mobile",
                preview = "Adjusted capsule blur",
                timestampMs = 2_000L
            )
        )
        val remote = listOf(
            // Duplicate of local session -> must not duplicate
            sessionProjection(
                id = "codex:1",
                title = "Gateway Pagination",
                cwd = "/repo/backend-api",
                projectName = "Server",
                preview = "Added offset and limit",
                timestampMs = 3_000L
            ),
            // Older session beyond initial 60 page -> must merge seamlessly
            sessionProjection(
                id = "codex:88",
                title = "Legacy Pagination Cleanup",
                cwd = "/repo/legacy-tools",
                projectName = "Archive",
                preview = "Removed old cursor",
                timestampMs = 1_500L
            )
        )

        // Matches title, cwd, id, project, preview (case-insensitive)
        assertTrue(HomeSessionSearchEngine.matches(local[0], "PAGINATION"))
        assertTrue(HomeSessionSearchEngine.matches(local[0], "backend-api"))
        assertTrue(HomeSessionSearchEngine.matches(local[0], "codex:1"))
        assertTrue(HomeSessionSearchEngine.matches(local[0], "server"))
        assertTrue(HomeSessionSearchEngine.matches(local[0], "offset"))
        assertFalse(HomeSessionSearchEngine.matches(local[0], "capsule"))

        val merged = HomeSessionSearchEngine.filterAndMerge(local, remote, "pagination")
        assertEquals(listOf("codex:1", "codex:88"), merged.map { it.id })
    }

    @Test
    fun inChatSearchFindsMatchesWrapsNavigationAndParsesRemotePayload() {
        val turns = listOf(
            turnNode("m1", 0, "user", "Please inspect the cache retention budget."),
            turnNode("m2", 1, "assistant", "Checked SessionCacheRetention: cap is 300."),
            turnNode("m3", 2, "user", "Great, now verify cache persistence on restart.")
        )

        val matches = ChatMessageSearchEngine.findLocalMatches(turns, "CACHE")
        assertEquals(listOf("m1", "m2", "m3"), matches.map { it.messageId })
        assertEquals(2, ChatMessageSearchEngine.initialMatchIndex(matches.size))
        assertEquals(-1, ChatMessageSearchEngine.initialMatchIndex(0))

        // Wrap-around stepping: newest(2) -> next(+1) wraps to oldest(0); oldest(0) -> prev(-1) wraps to newest(2)
        assertEquals(0, ChatMessageSearchEngine.stepMatchIndex(2, 3, +1))
        assertEquals(1, ChatMessageSearchEngine.stepMatchIndex(0, 3, +1))
        assertEquals(2, ChatMessageSearchEngine.stepMatchIndex(0, 3, -1))
        assertEquals(1, ChatMessageSearchEngine.stepMatchIndex(2, 3, -1))
        assertEquals(-1, ChatMessageSearchEngine.stepMatchIndex(0, 0, +1))

        val payload = JSONObject().apply {
            put("ok", true)
            put("sessionId", "codex:abc")
            put("query", "cache")
            put("totalMatched", 12)
            put("truncated", false)
            put(
                "matches",
                JSONArray().put(
                    JSONObject().apply {
                        put("messageId", "m0")
                        put("role", "assistant")
                        put("createdAt", "2026-11-30T08:15:00Z")
                        put("snippet", "...updated the cache limit to 300 headers...")
                        put("matchStart", 15)
                        put("matchLength", 5)
                    }
                )
            )
        }
        val parsed = ChatMessageSearchEngine.parseRemoteSearchResponse(payload)
        assertEquals("codex:abc", parsed.sessionId)
        assertEquals(12, parsed.totalMatched)
        assertEquals(1, parsed.matches.size)
        assertEquals("m0", parsed.matches[0].messageId)
        assertEquals(15, parsed.matches[0].matchStart)
        assertEquals(5, parsed.matches[0].matchLength)

        val snippet = ChatMessageSearchEngine.buildSnippetWithSpan(
            text = "Prefix text before the keyword appears in a long paragraph to test snippet centering with PaginationToken inside it and trailing details.",
            rawQuery = "paginationtoken",
            maxLength = 60
        )
        assertNotNull(snippet)
        val (text, start, len) = snippet!!
        assertEquals("PaginationToken", text.substring(start, start + len))
        assertNull(ChatMessageSearchEngine.buildSnippetWithSpan("Nothing here", "missing"))
    }

    @Test
    fun homeSessionSearchPreservesGatewayFullTextBodyMatchesAndSurfacesSnippet() {
        // 1. Parse gateway full-text search JSON where neither title nor latest preview contains "土豆"
        val remoteJson = JSONObject().apply {
            put("id", "codex:body-hit-1")
            put("agent", "codex")
            put("title", "日常架构讨论")
            put("preview", "已完成最终验证")
            put("status", "idle")
            put("updatedAt", "2026-12-09T12:00:00Z")
            put("timestampMs", 5_000L)
            put("searchMatchedIn", "body")
            put("searchSnippet", "…土豆姐之前提到的方案已经合入…")
        }
        val remoteItem = PocketModels.SessionItem().apply {
            id = remoteJson.getString("id")
            agent = remoteJson.getString("agent")
            displayTitle = remoteJson.getString("title")
            preview = remoteJson.getString("preview")
            status = remoteJson.getString("status")
            updatedAt = remoteJson.getString("updatedAt")
            timestampMs = remoteJson.getLong("timestampMs")
            raw = remoteJson
        }
        PocketModels.parseSessionSearchFields(remoteJson, remoteItem)
        val parsedRemote = remoteItem.forTheme()
        assertEquals("body", parsedRemote.searchMatchedIn)
        assertEquals("…土豆姐之前提到的方案已经合入…", parsedRemote.searchSnippet)

        val local = listOf(
            sessionProjection(
                id = "codex:unrelated",
                title = "其他话题",
                preview = "没有任何关键词",
                timestampMs = 4_000L
            ),
            sessionProjection(
                id = "codex:both-hit",
                title = "土豆食谱整理",
                preview = "最后一条普通回复",
                timestampMs = 6_000L
            )
        )
        val overlappingRemote = sessionProjection(
            id = "codex:both-hit",
            title = "土豆食谱整理",
            preview = "最后一条普通回复",
            timestampMs = 6_000L
        ).copy(
            searchMatchedIn = "body",
            searchSnippet = "…土豆炖牛腩步骤…"
        )

        // 2. HomeSessionSearchEngine.filterAndMerge preserves body-only remote hit AND enriches overlapping hit
        val merged = HomeSessionSearchEngine.filterAndMerge(
            loaded = local,
            remote = listOf(parsedRemote, overlappingRemote),
            rawQuery = "土豆"
        )
        assertEquals(listOf("codex:both-hit", "codex:body-hit-1"), merged.map { it.id })
        val bodyHit = merged.first { it.id == "codex:body-hit-1" }
        assertEquals("body", bodyHit.searchMatchedIn)
        assertEquals("土豆", checkNotNull(bodyHit.searchExcerpt).highlightedWord())
        val enrichedLocal = merged.first { it.id == "codex:both-hit" }
        assertEquals("土豆", checkNotNull(enrichedLocal.searchExcerpt).highlightedWord())

        // 3. Pad Home search (filterPadHomeSessions) also preserves body-only remote hits
        val padMerged = filterPadHomeSessions(
            sortedSessions = local,
            remoteSearchResults = listOf(parsedRemote),
            platformFilter = null,
            searchQuery = "土豆"
        )
        assertEquals(listOf("codex:both-hit", "codex:body-hit-1"), padMerged.map { it.id })

        // 4. Home directory row preview prefers searchSnippet when non-blank
        assertEquals(
            "…土豆姐之前提到的方案已经合入…",
            HomeSessionSearchEngine.resolveRowPreview(
                session = bodyHit,
                isRunning = false,
                runningFallback = "运行中"
            )
        )
        assertEquals(
            "没有任何关键词",
            HomeSessionSearchEngine.resolveRowPreview(
                session = local[0],
                isRunning = false,
                runningFallback = "运行中"
            )
        )
    }

    @Test
    fun localOnlyHomeSearchHighlightsLiteralKeywordNearStartOfSingleLinePreview() {
        val preview = "跨端兼容检查确认" + "👩‍💻".repeat(14) + "İ 这次修复 Foo_Bar*[x].? 的匹配逻辑"
        val local = sessionProjection(id = "codex:local", title = "回归测试", preview = preview)
        val row = HomeSessionSearchEngine.currentResults(
            listOf(local), emptyList(), "  foo_bar*[X].?  ", loading = true
        ).single()

        val excerpt = checkNotNull(row.searchExcerpt)
        assertTrue(excerpt.text.startsWith("…"))
        assertTrue(excerpt.matchStart in 1..12)
        assertEquals("Foo_Bar*[x].?", excerpt.highlightedWord())
    }

    @Test
    fun metadataOnlyMatchRetainsPreviewWithoutInventingHighlight() {
        val local = sessionProjection(id = "codex:local", title = "修复土豆同步", preview = "Latest status")
        val row = HomeSessionSearchEngine.filterAndMerge(listOf(local), emptyList(), "土豆").single()
        assertNull(row.searchExcerpt)
        assertEquals("Latest status", HomeSessionSearchEngine.resolveRowPreview(row, false, "正在运行"))
    }

    @Test
    fun historySearchKeepsUnloadedAnchorsAndDeduplicatesDirectoryRows() = runBlocking {
        val page = ChatRemoteSearchState(
            sessionId = "codex:1",
            query = "土",
            totalMatched = 4,
            truncated = true,
            matches = listOf(
                ChatRemoteSearchMatch("m-local", "user", "", "已加载的土豆消息", 4, 1),
                ChatRemoteSearchMatch("m-older", "assistant", "", "更早历史的土豆姐方案", 5, 1),
                ChatRemoteSearchMatch("m-older", "assistant", "", "更早历史的土豆姐方案", 5, 1),
            )
        )
        val result = searchOutlineHistory("codex:1", "土") { query ->
            assertEquals("土", query)
            page
        } as OutlineHistoryResult.Loaded

        assertEquals(listOf("m-older"), result.additionalMatches(setOf("m-local")).map { it.messageId })
        assertTrue(result.page.truncated)
        assertEquals(OutlineHistoryResult.Failed, searchOutlineHistory("codex:2", "土") { page })
        assertEquals(OutlineHistoryResult.Failed, searchOutlineHistory("codex:1", "豆") { page })
    }

    @Test
    fun historySearchDistinguishesEmptyUnavailableAndFailedAndPropagatesCancellation() = runBlocking {
        val empty = ChatRemoteSearchState("codex:1", "土豆")
        assertEquals(OutlineHistoryResult.Loaded(empty), searchOutlineHistory("codex:1", "土豆") { empty })
        assertEquals(OutlineHistoryResult.Unavailable, searchOutlineHistory("codex:1", "土豆") { null })
        assertEquals(
            OutlineHistoryResult.Unavailable,
            searchOutlineHistory("codex:1", "土豆") { throw PocketHttp.ApiError(404, JSONObject()) }
        )
        assertEquals(
            OutlineHistoryResult.Failed,
            searchOutlineHistory("codex:1", "土豆") { throw PocketHttp.ApiError(503, JSONObject()) }
        )
        val cancelled = runCatching {
            searchOutlineHistory("codex:1", "土豆") { throw CancellationException() }
        }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
    }

    private fun SearchExcerpt.highlightedWord(): String {
        val rendered = highlighted(Color.Black)
        val span = rendered.spanStyles.single()
        return rendered.text.substring(span.start, span.end)
    }
}
