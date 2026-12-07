package com.lumi.agentpocket.ui.contract

import com.lumi.agentpocket.ui.contract.backdrop.UiBackdropGlowOverlay
import com.lumi.agentpocket.ui.contract.backdrop.UiBackdropImageScale
import com.lumi.agentpocket.ui.contract.backdrop.UiBackdropLayerSpec
import com.lumi.agentpocket.ui.contract.backdrop.UiBackdropSource
import com.lumi.agentpocket.ui.contract.catalog.AiSurfaceAction
import com.lumi.agentpocket.ui.contract.catalog.AiSurfaceAdapter
import com.lumi.agentpocket.ui.contract.catalog.AiSurfaceBlock
import com.lumi.agentpocket.ui.contract.catalog.AiSurfaceSlotSpec
import com.lumi.agentpocket.ui.contract.catalog.AiSurfaceTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class UiBackdropAndAiSurfaceContractTest {

    @Test
    fun backdropLayerSupportsImagePlusLuminousOverlayAndClampsBounds() {
        val raw = UiBackdropLayerSpec(
            source = UiBackdropSource.ImageAsset(
                uri = "content://theme/aurora-photo.webp",
                scaleMode = UiBackdropImageScale.COVER,
                blurRadiusDp = 12f,
            ),
            glowOverlay = UiBackdropGlowOverlay.AmbientGlow(
                anchorX = 1.4f,
                anchorY = -0.2f,
                intensity = 3.5f,
            ),
            scrimAlpha = 1.2f,
        )
        val normalized = raw.normalized()
        assertEquals(0.85f, normalized.scrimAlpha, 0.0001f)
        val glow = normalized.glowOverlay as UiBackdropGlowOverlay.AmbientGlow
        assertEquals(1.0f, glow.anchorX, 0.0001f)
        assertEquals(0.0f, glow.anchorY, 0.0001f)
        assertEquals(2.0f, glow.intensity, 0.0001f)
    }

    @Test
    fun aiSurfaceAdapterTranslatesProtocolPayloadsIntoSkinAgnosticCatalogBlocks() {
        val adapter = object : AiSurfaceAdapter<Map<String, String>> {
            override val protocolId: String = "a2ui-v1-stub"
            override fun decode(payload: Map<String, String>): AiSurfaceSlotSpec? {
                val id = payload["surfaceId"] ?: return null
                return AiSurfaceSlotSpec(
                    surfaceId = id,
                    title = payload["title"],
                    protocolTag = protocolId,
                    blocks = listOf(
                        AiSurfaceBlock.StatusBanner(
                            title = payload["status"] ?: "Ready",
                            tone = AiSurfaceTone.LIVE,
                        ),
                        AiSurfaceBlock.ActionRow(
                            actions = listOf(AiSurfaceAction(actionId = "approve", label = "确认", tone = AiSurfaceTone.ACCENT)),
                        ),
                    ),
                )
            }
        }

        assertNull(adapter.decode(emptyMap()))
        val spec = adapter.decode(mapOf("surfaceId" to "card-1", "title" to "发布审批", "status" to "待确认"))
        assertNotNull(spec)
        assertEquals("a2ui-v1-stub", spec!!.protocolTag)
        assertEquals(2, spec.blocks.size)
    }
}
