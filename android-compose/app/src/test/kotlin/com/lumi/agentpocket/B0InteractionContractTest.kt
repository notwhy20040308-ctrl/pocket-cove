package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class B0InteractionContractTest {

    @Test
    fun contrastGuardRescuesUnreadableThemeInkToWcagAa() {
        val darkSurface = Color(0xFF1A1F29)
        val unreadableInk = Color(0xFF232834)
        val tokens = ThemeTokens(
            light = null,
            dark = ThemePaletteOverrides(
                surface = 0xFF1A1F29.toInt(),
                ink = 0xFF232834.toInt(),
                muted = 0xFF262B38.toInt(),
                accent = 0xFF60A5FA.toInt(),
                divider = 0xFF2D3646.toInt()
            ),
            titleSp = null, bodySp = null, insetDp = null, gapDp = null, radiusDp = null,
            treatment = null, transition = null, openMs = null, closeMs = null
        )
        val resolved = ContrastGuard.resolveB0PanelSurface(
            baseSurface = Color(0xFF0B1324),
            baseInk = unreadableInk,
            baseMuted = unreadableInk,
            baseAccent = Color(0xFF60A5FA),
            baseDivider = Color(0xFF2D3646),
            paperMaterial = false,
            night = true,
            tokens = tokens
        )
        assertEquals(0xFF1A1F29.toInt(), resolved.backgroundArgb)
        assertTrue(ContrastGuard.contrastRatio(resolved.inkArgb, darkSurface.value.shr(32).toInt()) >= 4.5)
        assertTrue(ContrastGuard.contrastRatio(resolved.mutedInkArgb, resolved.backgroundArgb) >= 4.5)
    }

    @Test
    fun scopedIntentBusEnforcesScopeDraftIdempotencyAndQuickCapture() {
        val bound = B0Scope("agent-pocket", "sess-1", 10L)
        var live = bound
        var draft = "hello "
        val inserted = mutableListOf<String>()
        val captured = mutableListOf<Triple<String, String, String>>()

        val bus = ScopedUiIntentBus(
            boundScope = bound,
            currentScope = { live },
            canInsertDraft = { true },
            currentDraftText = { draft },
            onInsertText = { text ->
                draft += text
                inserted += text
                true
            },
            onQuickCaptureIdea = { proj, title, notes, _ ->
                captured += Triple(proj, title, notes)
                true
            }
        )

        val req1 = B0RequestId("r-1")
        val ins = B0Intent.Insert(B0Payload.Text("world"), expectedDraftSnapshot = "hello ")
        assertEquals(B0Receipt.Applied(req1), bus.submit(req1, ins))
        assertEquals(listOf("world"), inserted)
        // Idempotent replay
        assertEquals(B0Receipt.Applied(req1), bus.submit(req1, ins))
        assertEquals(1, inserted.size)
        // Conflict on different payload with same requestId
        assertEquals(
            B0Receipt.Rejected(B0Refusal.CONFLICT),
            bus.submit(req1, B0Intent.Insert(B0Payload.Text("other"), expectedDraftSnapshot = draft))
        )
        // Stale draft rejection
        assertEquals(
            B0Receipt.Rejected(B0Refusal.STALE_DRAFT),
            bus.submit(B0RequestId("r-2"), B0Intent.Insert(B0Payload.Text("x"), expectedDraftSnapshot = "outdated"))
        )
        // Quick capture happy path + blank invalid
        assertEquals(
            B0Receipt.Rejected(B0Refusal.INVALID),
            bus.submit(B0RequestId("r-3"), B0Intent.QuickCaptureIdea("   "))
        )
        assertEquals(
            B0Receipt.Applied(B0RequestId("r-4")),
            bus.submit(B0RequestId("r-4"), B0Intent.QuickCaptureIdea("侧栏随手记灵感", "来源会话"))
        )
        assertEquals(listOf(Triple("agent-pocket", "侧栏随手记灵感", "来源会话")), captured)
        // Session switch triggers STALE_SCOPE rejection
        live = B0Scope("agent-pocket", "sess-2", 10L)
        assertEquals(
            B0Receipt.Rejected(B0Refusal.STALE_SCOPE),
            bus.submit(B0RequestId("r-5"), B0Intent.Insert(B0Payload.Text("late"), expectedDraftSnapshot = draft))
        )
    }

    @Test
    fun gestureArenaPrioritizesZoomOverSidebarAndYieldsOnCancel() {
        val arena = DefaultB0GestureArena()
        val hits = listOf(
            B0SpatialAffordance("scroll", B0Gesture.CONTENT_SCROLL, setOf(B0Axis.Y), depth = 1),
            B0SpatialAffordance("handle", B0Gesture.HANDLE, setOf(B0Axis.X), depth = 2),
            B0SpatialAffordance("canvas", B0Gesture.CANVAS_ZOOM, setOf(B0Axis.PINCH, B0Axis.X, B0Axis.Y), depth = 3)
        )
        arena.begin(hits)
        assertEquals(B0Ownership.Pending, arena.update(B0InputSample(pointers = 1, dxDp = 3f, dyDp = 2f)))
        assertEquals(B0Ownership.Captured("canvas"), arena.update(B0InputSample(pointers = 2, dxDp = 2f, dyDp = 2f)))
        assertEquals(B0Ownership.Yield, arena.update(B0InputSample(pointers = 1, dxDp = 30f, dyDp = 0f, cancelled = true)))

        arena.begin(
            listOf(
                B0SpatialAffordance("scroll", B0Gesture.CONTENT_SCROLL, setOf(B0Axis.Y), depth = 2),
                B0SpatialAffordance("handle", B0Gesture.HANDLE, setOf(B0Axis.X), depth = 1)
            )
        )
        assertEquals(B0Ownership.Captured("handle"), arena.update(B0InputSample(pointers = 1, dxDp = 18f, dyDp = 2f)))
    }
}
