package com.lumi.agentpocket

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnSheetChromeTest {

    @Test
    fun formatTurnInspectorMeta_suppressesQuietIdleStatusesAndKeepsRefOrActiveState() {
        assertEquals("", formatTurnInspectorMeta("idle", ""))
        assertEquals("", formatTurnInspectorMeta("done", ""))
        assertEquals("", formatTurnInspectorMeta("completed", ""))
        assertEquals("", formatTurnInspectorMeta("final", ""))
        assertEquals("", formatTurnInspectorMeta("ok", ""))
        assertEquals("", formatTurnInspectorMeta("synced", ""))
        assertEquals("P-1XH", formatTurnInspectorMeta("idle", "P-1XH"))
        assertEquals("P-1XH", formatTurnInspectorMeta("final", "P-1XH"))
        assertEquals("P-1XH", formatTurnInspectorMeta("ok", "P-1XH"))
        assertEquals("P-1XH", formatTurnInspectorMeta("", "P-1XH"))

        val queuedMeta = formatTurnInspectorMeta("queued", "P-1XF")
        assertTrue("Expected queued label + ref, got: $queuedMeta", queuedMeta.contains("P-1XF") && queuedMeta.contains("·"))

        val runningMeta = formatTurnInspectorMeta("running", "")
        assertTrue("Expected non-empty running label", runningMeta.isNotEmpty())
    }

}
