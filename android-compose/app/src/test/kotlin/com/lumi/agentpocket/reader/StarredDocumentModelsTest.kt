package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StarredDocumentModelsTest {

    private fun mention(
        sessionId: String,
        title: String,
        path: String = "docs/specs/module-interfaces.md",
        fileName: String = "module-interfaces.md",
        msgId: String = "m1",
        refIndex: Int = 0,
        ts: Long = 1_000L,
    ) = SessionDocumentMention(
        docKey = buildStarredDocKey(path, fileName, sessionId),
        fileName = fileName,
        displayPath = path,
        docKind = "markdown",
        sessionId = sessionId,
        sessionTitle = title,
        projectKey = "backlund",
        messageId = msgId,
        refIndex = refIndex,
        timestampMs = ts,
    )

    @Test
    fun firstStarBindsPlannerAndCrossSessionMentionAttachesExecutor() {
        val plannerMention = mention("codex:main", "Backlund · 主统筹", msgId = "m1", ts = 1_000L)
        val afterStar = StarredDocumentReducer.toggleStar(
            records = emptyList(),
            mention = plannerMention,
            hasMermaid = true,
            nowMs = 2_000L,
        )
        assertEquals(1, afterStar.size)
        val rec1 = afterStar.first()
        assertEquals("codex:main", rec1.plannerSession.sessionId)
        assertEquals(StarredDocumentRole.PLANNER, rec1.roleOf("codex:main"))
        assertTrue(rec1.executorSessions.isEmpty())
        assertTrue(rec1.hasMermaid)

        // Another session references the same normalized path -> attaches as Executor
        val execMention = mention(
            sessionId = "codex:worker-1",
            title = "PrintStreet · 窗扇装配",
            path = "\\docs\\specs\\module-interfaces.md",
            msgId = "m9",
            refIndex = 2,
            ts = 3_000L,
        )
        val afterExec = StarredDocumentReducer.observeMention(
            records = afterStar,
            mention = execMention,
            nowMs = 3_000L,
        )
        val rec2 = afterExec.first()
        assertEquals("codex:main", rec2.plannerSession.sessionId)
        assertEquals(1, rec2.executorSessions.size)
        assertEquals("codex:worker-1", rec2.executorSessions.first().sessionId)
        assertEquals(StarredDocumentRole.EXECUTOR, rec2.roleOf("codex:worker-1"))
        assertEquals(StarredDocumentRole.NONE, rec2.roleOf("codex:unrelated"))
    }

    @Test
    fun promoteExecutorSwapsPlannerAndPreservesPreviousPlannerAsExecutor() {
        val m1 = mention("codex:main", "主统筹", msgId = "m1", ts = 1_000L)
        val m2 = mention("codex:exec1", "窗扇装配", msgId = "m2", ts = 2_000L)
        val m3 = mention("codex:exec2", "验片队列", msgId = "m3", ts = 3_000L)

        var list = StarredDocumentReducer.toggleStar(emptyList(), m1, nowMs = 1_000L)
        list = StarredDocumentReducer.observeMention(list, m2, nowMs = 2_000L)
        list = StarredDocumentReducer.observeMention(list, m3, nowMs = 3_000L)

        val key = list.first().docKey
        val promoted = StarredDocumentReducer.promoteExecutorToPlanner(list, key, "codex:exec1", nowMs = 4_000L)
        val rec = promoted.first()
        assertEquals("codex:exec1", rec.plannerSession.sessionId)
        assertEquals(listOf("codex:main", "codex:exec2"), rec.executorSessions.map { it.sessionId })
    }

    @Test
    fun jsonRoundTripPreservesPlannerExecutorsAndDeduplication() {
        val m1 = mention("codex:main", "主统筹", msgId = "m1")
        val m2 = mention("codex:exec1", "执行者A", msgId = "m2")
        var list = StarredDocumentReducer.toggleStar(emptyList(), m1, hasMermaid = true, nowMs = 5_000L)
        list = StarredDocumentReducer.observeMention(list, m2, nowMs = 6_000L)

        val json = StarredDocumentReducer.serialize(list)
        val restored = StarredDocumentReducer.deserialize(json)
        assertEquals(1, restored.size)
        val rec = restored.first()
        assertEquals("module-interfaces.md", rec.fileName)
        assertEquals("codex:main", rec.plannerSession.sessionId)
        assertEquals(1, rec.executorSessions.size)
        assertEquals("codex:exec1", rec.executorSessions.first().sessionId)
        assertTrue(rec.hasMermaid)

        // Toggle star again removes it cleanly
        val afterUnstar = StarredDocumentReducer.toggleStar(restored, m2, nowMs = 7_000L)
        assertTrue(afterUnstar.isEmpty())
        assertNull(StarredDocumentReducer.findByKeyOrPath(afterUnstar, rec.docKey, rec.displayPath))
        assertNotNull(StarredDocumentReducer.findByKeyOrPath(restored, rec.docKey, rec.displayPath))
    }
}
