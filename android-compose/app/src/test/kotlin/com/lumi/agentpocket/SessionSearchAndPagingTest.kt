package com.lumi.agentpocket

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit & architectural redline tests for P-1QP & P-1QQ:
 * - Home directory pagination beyond 60 sessions up to 300 (aligned with local LRU cache)
 * - Dual-skin Home session search (instant local matching + remote full-search merge & dedup)
 * - Dual-skin In-Chat message search (local indexing, prev/next wrap-around, remote snippet parsing)
 * - Paper Journal & shared file craft invariants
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
    fun resolveLimitsKeepFastInitial60AndCapAt300() {
        assertEquals(60, SessionDirectoryPaging.resolveRefreshLimit(0))
        assertEquals(60, SessionDirectoryPaging.resolveRefreshLimit(18))
        assertEquals(120, SessionDirectoryPaging.resolveRefreshLimit(120))
        assertEquals(300, SessionDirectoryPaging.resolveRefreshLimit(450))

        assertEquals(60, SessionDirectoryPaging.resolveNextPageLimit(60))
        assertEquals(60, SessionDirectoryPaging.resolveNextPageLimit(240))
        assertEquals(20, SessionDirectoryPaging.resolveNextPageLimit(280))
        assertEquals(0, SessionDirectoryPaging.resolveNextPageLimit(300))
        assertEquals(0, SessionDirectoryPaging.resolveNextPageLimit(340))
    }

    @Test
    fun parsePageMetaHandlesNewGatewayOldGatewayAnd300Cap() {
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

        // Cap at HOME_SESSIONS_MAX_LOADED (300) even when gateway says more exist
        val hugeBody = JSONObject().apply {
            put("total", 520)
            put("offset", 240)
            put("limit", 60)
            put("hasMore", true)
        }
        val metaCapped = SessionDirectoryPaging.parsePageMeta(hugeBody, loadedCountAfterMerge = 300, offset = 240, requestedLimit = 60)
        assertEquals(520, metaCapped.total)
        assertFalse("Must stop paginating once 300-session cache cap is reached", metaCapped.hasMore)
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
    fun paperJournalSearchAndPagingFilesEnforceStrictSkinRedlines() {
        val kotlinRoot = File("src/main/kotlin/com/lumi/agentpocket")
        val paperFiles = listOf(
            "feature/journal/directory/JournalHomeSearchAndPaging.kt",
            "feature/journal/directory/JournalDirectoryMasthead.kt",
            "feature/journal/JournalDirectoryScreen.kt",
            "feature/journal/JournalChatScreen.kt",
            "feature/journal/chat/JournalChatTopBar.kt",
            "feature/journal/chat/JournalMessageStream.kt"
        )
        val blockComment = Regex("/\\*[\\s\\S]*?\\*/")
        val lineComment = Regex("//[^\\n]*")
        for (rel in paperFiles) {
            val file = File(kotlinRoot, rel)
            assertTrue("Missing file: $rel", file.isFile)
            val raw = file.readText(Charsets.UTF_8)
            val code = raw.replace(blockComment, "").replace(lineComment, "")
            assertFalse("$rel must have 0 GlassProbe references", code.contains("GlassProbe"))
            assertFalse("$rel must have 0 LiquidGlass references", code.contains("LiquidGlass"))
            assertFalse("$rel must have 0 ContinuousCapsule references", code.contains("ContinuousCapsule"))
            assertFalse("$rel must have 0 surfaceVariant references", code.contains("surfaceVariant"))
            assertFalse("$rel must have 0 LocalPaperJournal.current references", code.contains("LocalPaperJournal.current"))
            val hasEmoji = code.codePoints().anyMatch { cp ->
                cp in 0x1F300..0x1FAFF || cp in 0x2600..0x27BF
            }
            assertFalse("$rel must have 0 emoji characters", hasEmoji)
        }
    }
}
