package com.lumi.agentpocket

import androidx.compose.ui.graphics.TransformOrigin
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PocketOverlayPortalAndDiffCountsTest {

    @Test
    fun topRightOverflowAnchorClampsInsidePortalAndAlignsEnd() {
        val placement = PocketOverlayAnchorMath.resolvePlacement(
            anchorLeftPx = 1000f,
            anchorTopPx = 120f,
            anchorRightPx = 1060f,
            anchorBottomPx = 180f,
            portalOriginX = 0f,
            portalOriginY = 0f,
            portalWidthPx = 1080,
            portalHeightPx = 2400,
            menuWidthPx = 600,
            menuHeightPx = 900,
            offsetXPx = 0f,
            offsetYPx = 0f,
            edgeMarginPx = 24,
        )
        assertEquals(456, placement.offset.x)
        assertEquals(180, placement.offset.y)
        assertEquals(TransformOrigin(0.92f, 0f), placement.transformOrigin)
    }

    @Test
    fun bottomAnchorFlipsAboveAndRespectsNonZeroSplitPanePortalOrigin() {
        val placement = PocketOverlayAnchorMath.resolvePlacement(
            anchorLeftPx = 1320f,
            anchorTopPx = 1480f,
            anchorRightPx = 1400f,
            anchorBottomPx = 1540f,
            portalOriginX = 1280f,
            portalOriginY = 80f,
            portalWidthPx = 1280,
            portalHeightPx = 1520,
            menuWidthPx = 420,
            menuHeightPx = 500,
            offsetXPx = 0f,
            offsetYPx = 0f,
            edgeMarginPx = 20,
        )
        assertEquals(40, placement.offset.x)
        assertEquals(900, placement.offset.y)
        assertEquals(TransformOrigin(0.08f, 1f), placement.transformOrigin)
    }

    @Test
    fun syntheticAntigravityEditChildExtractsInlineDiffLineCounts() {
        val response = JSONObject(
            """
            {
              "sessionId": "s-1",
              "activity": {
                "id": "call-1",
                "name": "edit_file",
                "input": "PocketDiagnosticsSheet.kt",
                "hasDiff": true,
                "output": "Made 1 replacement in PocketDiagnosticsSheet.kt starting at line 450 (+12/-1 lines)."
              }
            }
            """.trimIndent(),
        )
        val detail = parseToolActivityDetail(response, sessionId = "s-1", activityId = "call-1")
        assertEquals(1, detail.children.size)
        val child = detail.children.first()
        assertEquals(ToolActivityChildStatusKind.FileDiffCounts, child.statusKind)
        assertEquals(12, child.added)
        assertEquals(1, child.removed)
        assertNull(parseInlineDiffLineCounts("no diff counts here"))
    }
}
