package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HistoryRefreshPageTest {
    private fun row(id: String, text: String = id, status: String = "final") =
        JSONObject().put("id", id).put("text", text).put("status", status).put("role", "assistant")

    @Test fun resumeRetainsEarlierPageAndStreamingTextButAcceptsFinalCorrection() {
        val visible = listOf(row("older"), row("local-1"), row("anchor"), row("live", "abcdef", "streaming"))
        val page = historyRefreshPage(visible, listOf(row("anchor"), row("live", "abc", "streaming")), true, true)
        assertEquals(listOf("older", "anchor", "live"), page.messages.map { it.getString("id") })
        assertEquals("abcdef", page.messages.last().getString("text"))
        assertTrue(page.retainedOlderPage)
        val final = historyRefreshPage(page.messages, listOf(row("live", "ab")), false, true)
        assertEquals("ab", final.messages.single().getString("text"))
        assertFalse(final.retainedOlderPage)
    }

    @Test fun sparseIntermediatePageRetainsContentButAuthoritativeEmptyAndSourceChangeClearIt() {
        val visible = mutableListOf(row("formal"), row("pending-X"))
        val sparse = historyRefreshPage(visible, emptyList(), true, true)
        assertTrue(historyRefreshPage(visible, emptyList(), false, true).messages.isEmpty())
        assertTrue(historyRefreshPage(visible, emptyList(), true, false).messages.isEmpty())
        assertFalse(historyRefreshPage(visible, listOf(row("unrelated")), true, true).retainedOlderPage)
        visible.clear()
        assertEquals("formal", sparse.messages.single().getString("id"))
    }
}
