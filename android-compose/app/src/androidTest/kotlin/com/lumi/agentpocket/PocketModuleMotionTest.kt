package com.lumi.agentpocket

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.lumi.pocket.theme.ScalarWasm
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PocketModuleMotionTest {
    // Keep the Compose animator scale positive while toggling the separate host policy.
    @get:Rule val compose = createComposeRule(effectContext = object : MotionDurationScale {
        override val scaleFactor = 1f
    })

    @Test
    fun hostAndCrispSnapStopAndRestartPhaseInTheDefaultRenderer() {
        val spring = motionPack("glass_spring")
        val snap = motionPack("crisp_snap")
        var hostReduceMotion by mutableStateOf(true)
        var pack by mutableStateOf(spring)

        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(
                LocalReduceMotion provides hostReduceMotion,
                LocalPocketPack provides pack,
                LocalPocketRenderer provides DefaultPocketSurfaceRenderer
            ) {
                PocketPackSurface(
                    projection = PackSlotProjection(PocketSlot.Loading),
                    dark = false,
                    modifier = Modifier.size(96.dp, 72.dp).testTag("module surface"),
                    content = {}
                )
            }
        }

        assertStaticPhase()
        compose.runOnIdle { hostReduceMotion = false }
        assertMovingPhase()
        compose.runOnIdle { hostReduceMotion = true }
        assertStaticPhase()
        compose.runOnIdle { hostReduceMotion = false }
        assertMovingPhase()

        compose.runOnIdle { pack = snap }
        assertStaticPhase()
        compose.runOnIdle { pack = spring }
        assertMovingPhase()
    }

    private fun assertStaticPhase() {
        repeat(3) {
            compose.mainClock.advanceTimeBy(160)
            // The dark phase-zero cell at 22/255 opacity over the white material is #e9e9e9.
            assertEquals(233f / 255f, sampleSurface().red, 1f / 255f)
        }
    }

    private fun assertMovingPhase() {
        compose.waitUntil(5_000) {
            compose.mainClock.advanceTimeBy(160)
            val sample = sampleSurface()
            sample.red > 0.99f && sample.green < 0.95f
        }
    }

    private fun sampleSurface(): Color {
        val pixels = compose.onNodeWithTag("module surface").captureToImage().toPixelMap()
        return pixels[pixels.width / 2, pixels.height / 2]
    }

    private fun motionPack(motion: String): PocketPack {
        // surface(column, row, phase, state) returns black at phase zero and red otherwise.
        val module = ScalarWasm.load(
            byteArrayOf(
                0, 0x61, 0x73, 0x6d, 1, 0, 0, 0,
                1, 9, 1, 0x60, 4, 0x7f, 0x7f, 0x7f, 0x7f, 1, 0x7f,
                3, 2, 1, 0,
                7, 11, 1, 7, 0x73, 0x75, 0x72, 0x66, 0x61, 0x63, 0x65, 0, 0,
                10, 19, 1, 17, 0,
                0x41, 0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x78,
                0x41, 0x80.toByte(), 0x80.toByte(), 0x7c,
                0x20, 2, 0x41, 0, 0x46, 0x1b, 0x0b
            )
        )
        val palette = JSONObject().put("panelSurface", "#FFFFFF").put("ink", "#000000").put("muted", "#000000")
        val tokens = JSONObject()
            .put("motion", motion)
            .put("light", palette)
            .put("surfaces", JSONObject().put("loading", "phase"))
            .put("materials", JSONObject().put("phase", JSONObject().put("base", "flat").put("wasm", true)))
        return PocketPack(
            PackIdentity("phase", "Phase", "1", "liquid_glass"), motion, PackOrigin.Personal,
            JSONObject(), tokens, JSONObject(), emptyMap(), module, byteArrayOf()
        )
    }
}
