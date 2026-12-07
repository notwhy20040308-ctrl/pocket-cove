package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamScrollAnchorTest {

    private data class FakeTurn(val id: String, val status: String, val text: String)

    @Test
    fun `bottom pin detection respects slop threshold`() {
        assertTrue(StreamScrollAnchor.isAtBottom(0, 0))
        assertTrue(StreamScrollAnchor.isAtBottom(0, 48))
        assertFalse(StreamScrollAnchor.isAtBottom(0, 49))
        assertFalse(StreamScrollAnchor.isAtBottom(1, 0))
    }

    @Test
    fun `frozen stream keeps bottom bubble motionless while surfacing hidden delta updates`() {
        val frozen = listOf(
            FakeTurn("m1", "final", "hi"),
            FakeTurn("m2", "streaming", "part 1")
        )
        val live = listOf(
            FakeTurn("m1", "final", "hi"),
            FakeTurn("m2", "streaming", "part 1 + part 2 + part 3")
        )
        val res = StreamScrollAnchor.resolveFrozenStream(
            frozen = frozen,
            live = live,
            idOf = { it.id },
            contentSignatureOf = { "${it.status}:${it.text.length}" }
        )
        assertEquals(frozen, res.displayed)
        assertTrue(res.hasHiddenUpdates)
        assertEquals(0, res.hiddenNewCount)
    }

    @Test
    fun `frozen stream merges older history prepends while blocking bottom appends`() {
        val frozen = listOf(
            FakeTurn("m2", "final", "q1"),
            FakeTurn("m3", "streaming", "a1")
        )
        val live = listOf(
            FakeTurn("m0", "final", "older-0"),
            FakeTurn("m1", "final", "older-1"),
            FakeTurn("m2", "final", "q1"),
            FakeTurn("m3", "final", "a1 done"),
            FakeTurn("m4", "streaming", "new reply")
        )
        val res = StreamScrollAnchor.resolveFrozenStream(
            frozen = frozen,
            live = live,
            idOf = { it.id },
            contentSignatureOf = { "${it.status}:${it.text.length}" }
        )
        assertEquals(listOf("m0", "m1", "m2", "m3"), res.displayed.map { it.id })
        assertEquals("a1", res.displayed.last().text)
        assertTrue(res.hasHiddenUpdates)
        assertEquals(1, res.hiddenNewCount)
    }

    @Test
    fun `frozen stream reports no hidden updates when nothing changed at bottom`() {
        val frozen = listOf(
            FakeTurn("m1", "final", "hi"),
            FakeTurn("m2", "final", "done")
        )
        val res = StreamScrollAnchor.resolveFrozenStream(
            frozen = frozen,
            live = frozen,
            idOf = { it.id },
            contentSignatureOf = { "${it.status}:${it.text.length}" }
        )
        assertEquals(frozen, res.displayed)
        assertFalse(res.hasHiddenUpdates)
        assertEquals(0, res.hiddenNewCount)
    }

    @Test
    fun `frozen stream applies older messageCorrection in place while keeping bottom bubble frozen`() {
        val frozen = listOf(
            FakeTurn("m1", "final", "truncated older reply"),
            FakeTurn("m2", "final", "follow up question"),
            FakeTurn("m3", "streaming", "streaming tail v1")
        )
        val live = listOf(
            FakeTurn("m1", "final", "truncated older reply + full repaired markdown body"),
            FakeTurn("m2", "final", "follow up question"),
            FakeTurn("m3", "streaming", "streaming tail v1 + more tokens")
        )
        val res = StreamScrollAnchor.resolveFrozenStream(
            frozen = frozen,
            live = live,
            idOf = { it.id },
            contentSignatureOf = { "${it.status}:${it.text.length}:${it.text.hashCode()}" }
        )
        assertEquals(listOf("m1", "m2", "m3"), res.displayed.map { it.id })
        assertEquals("truncated older reply + full repaired markdown body", res.displayed[0].text)
        assertEquals("follow up question", res.displayed[1].text)
        assertEquals("streaming tail v1", res.displayed[2].text)
        assertTrue(res.hasHiddenUpdates)
        assertEquals(0, res.hiddenNewCount)
    }

    @Test
    fun `frozen stream merges older prepend and non-bottom correction while blocking bottom append`() {
        val frozen = listOf(
            FakeTurn("m2", "final", "short"),
            FakeTurn("m3", "streaming", "tail-frozen")
        )
        val live = listOf(
            FakeTurn("m1", "final", "older-prepended"),
            FakeTurn("m2", "final", "short -> repaired full text"),
            FakeTurn("m3", "final", "tail-updated"),
            FakeTurn("m4", "streaming", "brand-new-bottom")
        )
        val res = StreamScrollAnchor.resolveFrozenStream(
            frozen = frozen,
            live = live,
            idOf = { it.id },
            contentSignatureOf = { "${it.status}:${it.text.length}:${it.text.hashCode()}" }
        )
        assertEquals(listOf("m1", "m2", "m3"), res.displayed.map { it.id })
        assertEquals("short -> repaired full text", res.displayed[1].text)
        assertEquals("tail-frozen", res.displayed[2].text)
        assertTrue(res.hasHiddenUpdates)
        assertEquals(1, res.hiddenNewCount)
    }

    @Test
    fun `frozen stream applies older correction without false hidden-update badge when bottom unchanged`() {
        val frozen = listOf(
            FakeTurn("m1", "final", "old-v1"),
            FakeTurn("m2", "final", "bottom-stable")
        )
        val live = listOf(
            FakeTurn("m1", "final", "old-v2"),
            FakeTurn("m2", "final", "bottom-stable")
        )
        val res = StreamScrollAnchor.resolveFrozenStream(
            frozen = frozen,
            live = live,
            idOf = { it.id },
            contentSignatureOf = { "${it.status}:${it.text.length}:${it.text.hashCode()}" }
        )
        assertEquals("old-v2", res.displayed[0].text)
        assertEquals("bottom-stable", res.displayed[1].text)
        assertFalse(res.hasHiddenUpdates)
        assertEquals(0, res.hiddenNewCount)
    }

    @Test
    fun `parses single and multi attachment ids from issue evidence_ref`() {
        assertEquals(
            listOf("att-20261126-abc", "att-20261126-def"),
            BacklogModels.parseAttachmentIds("att-20261126-abc, att-20261126-def")
        )
        assertEquals(
            listOf("att-20261126-xyz"),
            BacklogModels.parseAttachmentIds("/api/attachments/att-20261126-xyz")
        )
        assertEquals(emptyList<String>(), BacklogModels.parseAttachmentIds("commit:b93a69c"))
        assertEquals(emptyList<String>(), BacklogModels.parseAttachmentIds(null))
    }
}
