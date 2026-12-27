package com.lumi.agentpocket

import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectBoardStoreAndPolicyTest {

    private class InMemoryBoardPrefs : ProjectBoardPrefsBacking {
        private val map = LinkedHashMap<String, String>()
        override fun getString(key: String, fallback: String?): String? = map[key] ?: fallback
        override fun putString(key: String, value: String) {
            map[key] = value
        }
        override fun remove(key: String) {
            map.remove(key)
        }
    }

    private fun samplePayload(html: String, truncated: Boolean = false, rev: String = "rev-1"): MarkdownDocPayload =
        MarkdownDocPayload(
            fileName = "index.html",
            content = html,
            truncated = truncated,
            revision = rev,
            displayPath = "Releases/Board/index.html",
            title = "项目成果看板",
            docKind = ReaderDocumentKind.HTML,
        )

    @Test
    fun scopeRefusesBlankComponentsWithoutDefaultFallback() {
        assertNull(ProjectBoardScope.createOrNull("", "gw-1", "auth-1"))
        assertNull(ProjectBoardScope.createOrNull("host-a", "", "auth-1"))
        assertNull(ProjectBoardScope.createOrNull("host-a", "gw-1", ""))

        val scopeA = ProjectBoardScope.createOrNull("host-a", "gw-1", "auth-1")
        val scopeB = ProjectBoardScope.createOrNull("host-b", "gw-1", "auth-1")
        val scopeGw2 = ProjectBoardScope.createOrNull("host-a", "gw-2", "auth-1")
        assertNotNull(scopeA)
        assertNotNull(scopeB)
        assertNotNull(scopeGw2)
        assertNotEquals(scopeA!!.storageKey, scopeB!!.storageKey)
        assertNotEquals(scopeA.storageKey, scopeGw2!!.storageKey)
    }

    @Test
    fun diskCacheIsolatesScopesPreservesGoodSnapshotOnTruncationAndDeletesOnRevocation() {
        val dir = Files.createTempDirectory("board-cache-test-").toFile()
        try {
            val cache = ProjectBoardDiskCache(dir)
            val boardId = "brd_0123456789abcdef"
            val scopeA = ProjectBoardScope.createOrNull("host-a", "gw-a", "auth-a")!!
            val scopeB = ProjectBoardScope.createOrNull("host-b", "gw-b", "auth-b")!!

            val goodHtml = "<!doctype html><html><body><h1>Good V1</h1></body></html>"
            val wroteGood = cache.writeIfValid(
                scope = scopeA,
                boardId = boardId,
                subPath = "",
                etag = "\"etag-v1\"",
                contentRevision = "rev-v1",
                mtimeMs = 1_735_300_000_000L,
                payload = samplePayload(goodHtml, truncated = false, rev = "rev-v1"),
                bindingGeneration = 2,
            )
            assertTrue(wroteGood)
            assertEquals("rev-v1", cache.readCachedRevision(scopeA, boardId))

            // Cross-host / null scope MUST NOT read scopeA's snapshot
            assertNull(cache.read(null, boardId))
            assertNull(cache.read(scopeB, boardId))

            val hitA = cache.read(scopeA, boardId)
            assertNotNull(hitA)
            assertEquals("rev-v1", hitA!!.contentRevision)
            assertEquals(2, hitA.bindingGeneration)
            assertTrue(hitA.payload.content.contains("Good V1"))

            // Revocation fence returning false MUST abort write and preserve existing generation
            val blockedByFence = cache.writeIfValid(
                scope = scopeA,
                boardId = boardId,
                subPath = "",
                etag = "\"etag-v2\"",
                contentRevision = "rev-v2",
                mtimeMs = 1_735_300_020_000L,
                payload = samplePayload("<!doctype html><html><body><h1>Blocked</h1></body></html>", rev = "rev-v2"),
                bindingGeneration = 3,
                shouldCommit = { false },
            )
            assertFalse(blockedByFence)
            assertEquals("rev-v1", cache.read(scopeA, boardId)?.contentRevision)

            // Truncated incoming update MUST NOT overwrite good snapshot (P-7YN)
            val truncHtml = "<!doctype html><html><body><h1>Partial"
            val wroteTrunc = cache.writeIfValid(
                scope = scopeA,
                boardId = boardId,
                subPath = "",
                etag = "\"etag-v2\"",
                contentRevision = "rev-v2",
                mtimeMs = 1_735_300_050_000L,
                payload = samplePayload(truncHtml, truncated = true, rev = "rev-v2"),
            )
            assertFalse(wroteTrunc)
            val preserved = cache.read(scopeA, boardId)
            assertNotNull(preserved)
            assertEquals("rev-v1", preserved!!.contentRevision)
            assertTrue(preserved.payload.content.contains("Good V1"))

            // Corrupting the immutable HTML file fails SHA-256 integrity verification cleanly
            val htmlFiles = dir.listFiles().orEmpty().filter { it.name.endsWith(".html") }
            assertEquals(1, htmlFiles.size)
            htmlFiles.first().writeText("<!doctype html><html><body><h1>Tampered</h1></body></html>")
            assertNull(cache.read(scopeA, boardId))

            // Explicit revocation deletes all manifests and HTML generations immediately
            cache.deleteBoard(scopeA, boardId)
            assertNull(cache.read(scopeA, boardId))
            assertTrue(dir.listFiles().orEmpty().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun parseMarkdownDocResponseReadsTopLevelContentRevisionForProjectBoards() {
        val boardResponse = JSONObject().apply {
            put("ok", true)
            put("docKind", "html")
            put("title", "项目成果看板")
            put("displayPath", "Releases/Board/index.html")
            put("content", "<!doctype html><html><body>board</body></html>")
            put("contentRevision", "rev_board_top_99")
            put("bindingGeneration", 4)
        }
        val parsed = parseMarkdownDocResponse(boardResponse, "index.html")
        assertNotNull(parsed)
        assertEquals("rev_board_top_99", parsed!!.revision)
        assertTrue(parsed.isHtml)
    }

    @Test
    fun unreadDotComparesDisplayedContentRevisionOnly() {
        val prefs = InMemoryBoardPrefs()
        val stateStore = ProjectBoardStateStore(prefs)
        val scope = ProjectBoardScope.createOrNull("host-a", "gw-a", "auth-a")!!
        val boardId = "brd_fedcba9876543210"
        val boardV1 = ProjectBoardSummary(
            boardId = boardId,
            projectId = "alpha",
            title = "Alpha 看板",
            displayPath = "Board/index.html",
            sourceSessionId = "codex:1",
            feedbackSessionId = "",
            pinned = true,
            available = true,
            reason = "",
            truncated = false,
            mtimeMs = 1000L,
            byteLength = 512L,
            contentRevision = "rev-001",
            bindingGeneration = 1,
            coverMedia = null,
            updatedAtMs = 1000L,
        )

        // Never viewed -> unread
        assertTrue(stateStore.hasUnreadUpdate(boardV1, stateStore.loadViewedRevisions(scope)))

        // Marking displayed revision clears unread dot
        val afterView = stateStore.markDisplayedRevision(scope, boardId, "rev-001")
        assertFalse(stateStore.hasUnreadUpdate(boardV1, afterView))

        // Newer contentRevision lights unread dot again
        val boardV2 = boardV1.copy(contentRevision = "rev-002", mtimeMs = 2000L)
        assertTrue(stateStore.hasUnreadUpdate(boardV2, afterView))

        // Unavailable board never shows false unread dot
        assertFalse(stateStore.hasUnreadUpdate(boardV2.copy(available = false), afterView))
    }

    private fun makeSession(
        id: String,
        agent: String,
        title: String,
        archived: Boolean = false,
        writable: Boolean = true,
    ): PocketModels.SessionItem = PocketModels.SessionItem().apply {
        this.id = id
        this.agent = agent
        this.displayTitle = title
        this.archived = archived
        this.writable = writable
    }

    @Test
    fun feedbackTargetPrefersSameHostCoordinatorThenWritableSourceAndPreservesDraft() {
        val coordSession = makeSession(
            id = "codex:coord-1",
            agent = "codex",
            title = "Alpha · 主统筹",
        )
        val sourceSession = makeSession(
            id = "antigravity:src-1",
            agent = "antigravity",
            title = "Alpha · 来源会话",
        )
        val archivedSource = makeSession(
            id = "antigravity:src-1",
            agent = "antigravity",
            title = "Alpha · 来源会话",
            archived = true,
        )
        val coordinators = ProjectCoordinators.Registered(
            contacts = mapOf(
                "alpha" to ProjectCoordinatorBinding("alpha", coordSession.id, coordSession.displayTitle),
            ),
        )

        val resolvedCoord = resolveProjectBoardFeedbackTarget(
            projectId = "alpha",
            feedbackSessionId = "",
            sourceSessionId = sourceSession.id,
            coordinators = coordinators,
            sessions = listOf(coordSession, sourceSession),
        )
        assertNotNull(resolvedCoord)
        assertEquals(coordSession.id, resolvedCoord!!.sessionId)
        assertTrue(resolvedCoord.isCoordinator)

        // No coordinator -> falls back to writable source session with honest isCoordinator=false
        val resolvedSource = resolveProjectBoardFeedbackTarget(
            projectId = "alpha",
            feedbackSessionId = "",
            sourceSessionId = sourceSession.id,
            coordinators = ProjectCoordinators.Local,
            sessions = listOf(sourceSession),
        )
        assertNotNull(resolvedSource)
        assertEquals(sourceSession.id, resolvedSource!!.sessionId)
        assertFalse(resolvedSource.isCoordinator)

        // Archived source session without coordinator -> null (never writes to archived session)
        val resolvedArchived = resolveProjectBoardFeedbackTarget(
            projectId = "alpha",
            feedbackSessionId = "",
            sourceSessionId = archivedSource.id,
            coordinators = ProjectCoordinators.Local,
            sessions = listOf(archivedSource),
        )
        assertNull(resolvedArchived)

        // Draft formatting & non-destructive merge
        val snippet = formatBoardFeedbackDraft(
            BoardFeedbackContext(
                boardTitle = "Alpha 成果看板",
                projectId = "alpha",
                contentRevision = "abcdef1234567890",
                anchorTitle = "声音试听",
                mediaTitle = "主题配乐",
                mediaTimeSec = 75,
            ),
        )
        assertTrue(snippet.contains("Alpha 成果看板"))
        assertTrue(snippet.contains("声音试听"))
        assertTrue(snippet.contains("主题配乐 @ 01:15"))
        assertTrue(snippet.contains("版 abcdef12"))

        val merged = mergeBoardFeedbackDraft("我刚才记了一点想法", snippet)
        assertTrue(merged.startsWith("我刚才记了一点想法\n\n"))
        assertTrue(merged.endsWith(snippet))
        // Idempotent when called twice
        assertEquals(merged, mergeBoardFeedbackDraft(merged, snippet))
    }

    @Test
    fun boardMediaPathRoutesToBoardEndpointAndRejectsTraversalSubPaths() {
        val boardId = "brd_0123456789abcdef"
        val scopeId = boardMediaScopeId(boardId)
        assertEquals(
            "/api/workbench/boards/$boardId/media/AbCdEfGhIjKlMnOpQrStUv/thumb",
            RichMediaClient.buildMediaPath(scopeId, "AbCdEfGhIjKlMnOpQrStUv", RichMediaVariant.THUMB),
        )
        assertEquals(
            "/api/workbench/boards/$boardId/media/AbCdEfGhIjKlMnOpQrStUv/audio",
            RichMediaClient.buildMediaPath(scopeId, "AbCdEfGhIjKlMnOpQrStUv", RichMediaVariant.AUDIO),
        )
        assertEquals("", normalizeBoardSubPath("../../etc/passwd"))
        assertEquals("sub/detail.html", normalizeBoardSubPath("./sub/detail.html#show"))
    }
}
