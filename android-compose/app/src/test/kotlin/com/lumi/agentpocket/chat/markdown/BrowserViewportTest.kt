package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BrowserViewportTest {
    private val id = "codex:abc"
    private fun state() = JSONObject().put("sessionId", id).put("active", true).put("frameSeq", 7)
        .put("pageUrlRedacted", "https://example.org").put("sourceKind", "artifact_snapshot")

    @Test fun snapshotUsesSessionAndOrigin() {
        val result = BrowserViewport.read(id, state())!!
        assertEquals("example.org", result.domain)
        assertEquals(7L, result.frameSeq)
        assertTrue(result.snapshot)
    }
    @Test fun staleOtherSessionAndInactiveAreCleared() {
        assertNull(BrowserViewport.read("antigravity:abc", state()))
        assertNull(BrowserViewport.read(id, state().put("active", false)))
        assertNull(BrowserViewport.read(id, state().put("frameSeq", 0)))
    }
    @Test fun rejectsUrlWithPrivateComponents() {
        for (url in listOf("https://example.org/private", "https://u@example.org", "https://example.org?q=secret",
            "https://example.org#token", "file:///private")) {
            assertNull(BrowserViewport.read(id, state().put("pageUrlRedacted", url)))
        }
    }
}
