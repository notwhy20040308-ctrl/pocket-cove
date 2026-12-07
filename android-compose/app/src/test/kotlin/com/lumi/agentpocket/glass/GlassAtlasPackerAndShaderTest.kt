package com.lumi.agentpocket.glass

import com.lumi.agentpocket.core.designsystem.glass.v2.AtlasRenderCommand
import com.lumi.agentpocket.core.designsystem.glass.v2.CaptureFrameStamp
import com.lumi.agentpocket.core.designsystem.glass.v2.GlassAtlasPacker
import com.lumi.agentpocket.core.designsystem.glass.v2.GlassGlThreadEngine
import com.lumi.agentpocket.core.designsystem.glass.v2.GlassIslandRequest
import com.lumi.agentpocket.core.designsystem.glass.v2.GlassKawaseShaders
import com.lumi.agentpocket.core.designsystem.glass.v2.GlassRendererV2State
import com.lumi.agentpocket.core.designsystem.glass.v2.GlassSlotRing
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassAtlasPackerAndShaderTest {

    @Test
    fun pack_DBYW09ChromeIslands_packsWithoutOverflowAndPreservesMargins() {
        val density = 2.0f // Huawei MatePad 11 xhdpi (320dpi)
        val requests = listOf(
            GlassIslandRequest("topbar_left", 24f, 40f, 360f, 96f, 48f),
            GlassIslandRequest("topbar_center", 780f, 40f, 420f, 96f, 48f),
            GlassIslandRequest("topbar_right", 2100f, 40f, 436f, 96f, 48f),
            GlassIslandRequest("composer", 340f, 1380f, 1880f, 144f, 56f),
            GlassIslandRequest("jump_pill", 2260f, 1240f, 220f, 88f, 44f),
        )

        val layout = GlassAtlasPacker.pack(islands = requests, density = density)

        assertEquals(emptyList<String>(), layout.overflowedIds)
        assertEquals(requests.size, layout.slots.size)
        for (req in requests) {
            val slot = layout.slotsById[req.id]!!
            assertTrue(slot.atlasX >= 0 && slot.atlasY >= 0)
            assertTrue(slot.atlasX + slot.atlasWidth <= layout.atlasWidth)
            assertTrue(slot.atlasY + slot.atlasHeight <= layout.atlasHeight)
            assertTrue(slot.padPx >= 2)
            assertTrue(slot.recordedShadowMarginPx > 0f)
        }
        // Verify slots never overlap in the packed Atlas
        for (i in layout.slots.indices) {
            val a = layout.slots[i]
            for (j in i + 1 until layout.slots.size) {
                val b = layout.slots[j]
                val separatedX = (a.atlasX + a.atlasWidth <= b.atlasX) || (b.atlasX + b.atlasWidth <= a.atlasX)
                val separatedY = (a.atlasY + a.atlasHeight <= b.atlasY) || (b.atlasY + b.atlasHeight <= a.atlasY)
                assertTrue("Slots ${a.id} and ${b.id} overlap", separatedX || separatedY)
            }
        }
    }

    @Test
    fun pack_fullTabletWidthBar_scalesDownUniformlyInsteadOfOverflowing() {
        val requests = listOf(
            GlassIslandRequest("full_width_bar", 0f, 1400f, 2560f, 160f, 32f),
        )
        val layout = GlassAtlasPacker.pack(islands = requests, density = 2.0f)

        assertEquals(emptyList<String>(), layout.overflowedIds)
        assertEquals(1, layout.slots.size)
        val slot = layout.slots.first()
        assertTrue(slot.atlasWidth <= layout.atlasWidth)
        assertTrue(slot.slotScale < GlassAtlasPacker.DEFAULT_SCALE)
    }

    @Test
    fun pack_tooManyLargeSlabs_reportsOverflowCleanlyWithoutThrowing() {
        val hugeBars = (0 until 12).map { idx ->
            GlassIslandRequest("slab_$idx", 0f, idx * 200f, 1800f, 300f, 24f)
        }
        val layout = GlassAtlasPacker.pack(
            islands = hugeBars,
            density = 2.0f,
            atlasWidth = 1024,
            atlasHeight = 320,
        )
        assertTrue(layout.overflowedIds.isNotEmpty())
        assertTrue(layout.slots.size + layout.overflowedIds.size == hugeBars.size)
    }

    @Test
    fun computeBlitPatches_sameSizeEmitsSinglePatch_resizedEmitsNineSlicePreservingCaps() {
        val layout = GlassAtlasPacker.pack(
            islands = listOf(GlassIslandRequest("composer", 200f, 1300f, 900f, 120f, 36f)),
            density = 2.0f,
        )
        val slot = layout.slotsById["composer"]!!

        val exactPatches = GlassAtlasPacker.computeBlitPatches(slot, 900f, 120f)
        assertTrue(GlassAtlasPacker.isEqualSizeFastPath(slot, 900f, 120f))
        assertTrue(GlassAtlasPacker.isEqualSizeFastPath(slot, 901.5f, 118.5f))
        assertFalse(GlassAtlasPacker.isEqualSizeFastPath(slot, 900f, 280f))
        assertEquals(1, exactPatches.size)
        assertEquals(slot.atlasX, exactPatches[0].srcX)
        assertEquals(slot.atlasY, exactPatches[0].srcY)
        assertEquals(slot.atlasWidth, exactPatches[0].srcWidth)
        assertEquals(slot.atlasHeight, exactPatches[0].srcHeight)

        // Grow height to 280px (multi-line composer wrap): must emit 3x3 patches with unstretched corner caps
        val grownPatches = GlassAtlasPacker.computeBlitPatches(slot, 900f, 280f)
        assertEquals(9, grownPatches.size)
        val totalDstWidth = grownPatches.filter { it.dstY == grownPatches.first().dstY }.sumOf { it.dstWidth }
        val expectedOuterW = (900f + slot.recordedShadowMarginPx * 2f).toInt()
        assertTrue(abs(totalDstWidth - expectedOuterW) <= 2)
        // Corner patches retain exact source cap pixels
        assertEquals(slot.capXPx, grownPatches.first().srcWidth)
        assertEquals(slot.capYPx, grownPatches.first().srcHeight)
        assertEquals(slot.capXPx, grownPatches.last().srcWidth)
        assertEquals(slot.capYPx, grownPatches.last().srcHeight)
    }

    @Test
    fun slotRing_enforcesKMinus2EvictionOrderAndClearAll() {
        val closed = mutableListOf<String>()
        val ring = GlassSlotRing<String>(maxRetained = 2) { closed.add(it) }

        ring.push("frame_1")
        ring.push("frame_2")
        assertEquals(emptyList<String>(), closed)
        assertEquals(2, ring.size)

        ring.push("frame_3")
        assertEquals(listOf("frame_1"), closed)
        assertEquals(2, ring.size)

        ring.push("frame_4")
        assertEquals(listOf("frame_1", "frame_2"), closed)

        ring.clearAll()
        assertEquals(listOf("frame_1", "frame_2", "frame_3", "frame_4"), closed)
        assertEquals(0, ring.size)
    }

    @Test
    fun shaders_areValidGles300EsProgramsWithBalancedBracesAndUniforms() {
        val programs = listOf(
            GlassKawaseShaders.FULLSCREEN_QUAD_VS,
            GlassKawaseShaders.OES_COPY_FS,
            GlassKawaseShaders.BASE_COPY_FS,
            GlassKawaseShaders.PROXY_RECT_VS,
            GlassKawaseShaders.PROXY_RECT_FS,
            GlassKawaseShaders.KAWASE_FIRST_DOWN_FS,
            GlassKawaseShaders.KAWASE_DOWN_FS,
            GlassKawaseShaders.KAWASE_UP_FS,
            GlassKawaseShaders.ATLAS_ISLAND_VS,
            GlassKawaseShaders.ATLAS_ISLAND_FS,
            GlassKawaseShaders.MODAL_QUAD_VS,
            GlassKawaseShaders.MODAL_FINISH_FS,
        )
        for (src in programs) {
            val trimmed = src.trimStart()
            assertTrue("Missing GLES 3.00 header", trimmed.startsWith("#version 300 es"))
            assertTrue("Missing float precision qualifier", "precision " in src)
            assertEquals("Unbalanced braces", src.count { it == '{' }, src.count { it == '}' })
            assertTrue("Missing main()", "void main()" in src)
        }
        assertTrue("samplerExternalOES" in GlassKawaseShaders.OES_COPY_FS)
        assertTrue("uStMatrix" in GlassKawaseShaders.OES_COPY_FS)
        assertTrue("uRefractScaleUv" in GlassKawaseShaders.ATLAS_ISLAND_FS)
        assertTrue("uBlurredTex" in GlassKawaseShaders.ATLAS_ISLAND_FS)
        assertTrue("uVibrancy" in GlassKawaseShaders.KAWASE_FIRST_DOWN_FS)
        assertTrue("uHighlightKnee" in GlassKawaseShaders.KAWASE_FIRST_DOWN_FS)
        assertTrue("FragColor" in GlassKawaseShaders.ATLAS_ISLAND_FS)
    }

    @Test
    fun scrollCadenceFloor_enforces30HzMinimumAndStaleFrameValidationDiscardsMismatches() {
        assertTrue(
            "V2 scroll cadence floor must stay >= 33ms",
            GlassRendererV2State.MIN_SCROLL_CAPTURE_INTERVAL_MS >= 33L,
        )
        assertEquals(110L, GlassRendererV2State.SETTLE_CONFIRM_DELAY_MS)

        val layout = GlassAtlasPacker.pack(
            islands = listOf(GlassIslandRequest("topbar", 24f, 40f, 360f, 96f, 48f)),
            density = 2.0f,
        )
        val liveCmd = AtlasRenderCommand(
            revision = 4L,
            baseBitmap = null,
            baseRevision = 1,
            fallbackBgArgb = 0xFF10141C.toInt(),
            viewportWidthPx = 2560f,
            viewportHeightPx = 1600f,
            density = 2.0f,
            night = true,
            islands = emptyList(),
            proxyRects = emptyList(),
            packedLayout = layout,
            hasLiveOesFrame = true,
            captureLeftPx = 0f,
            captureTopPx = 0f,
            captureWidthPx = 2560f,
            captureHeightPx = 1600f,
            captureBufWidth = 512,
            captureBufHeight = 320,
            captureOwnerId = 2,
            captureGeneration = 10L,
            captureSurfaceGeneration = 3,
        )

        // Exact matching owner, generation, and buffer size -> fresh
        assertFalse(
            GlassGlThreadEngine.isAtlasCommandStale(
                liveCmd,
                CaptureFrameStamp(ownerId = 2, generation = 10L, bufWidth = 512, bufHeight = 320),
            ),
        )
        // Owner switched while command was queued -> stale
        assertTrue(
            GlassGlThreadEngine.isAtlasCommandStale(
                liveCmd,
                CaptureFrameStamp(ownerId = 3, generation = 10L, bufWidth = 512, bufHeight = 320),
            ),
        )
        // Newer capture generation posted -> stale
        assertTrue(
            GlassGlThreadEngine.isAtlasCommandStale(
                liveCmd,
                CaptureFrameStamp(ownerId = 2, generation = 11L, bufWidth = 512, bufHeight = 320),
            ),
        )
        // Capture buffer resized -> stale
        assertTrue(
            GlassGlThreadEngine.isAtlasCommandStale(
                liveCmd,
                CaptureFrameStamp(ownerId = 2, generation = 10L, bufWidth = 320, bufHeight = 512),
            ),
        )
        // Proxy fallback command stays valid on same owner even as capture generation advances,
        // but is discarded if active capture owner changed.
        val proxyCmd = liveCmd.copy(hasLiveOesFrame = false)
        assertFalse(
            GlassGlThreadEngine.isAtlasCommandStale(
                proxyCmd,
                CaptureFrameStamp(ownerId = 2, generation = 11L, bufWidth = 512, bufHeight = 320),
            ),
        )
        assertTrue(
            GlassGlThreadEngine.isAtlasCommandStale(
                proxyCmd,
                CaptureFrameStamp(ownerId = 3, generation = 11L, bufWidth = 512, bufHeight = 320),
            ),
        )
    }
}
