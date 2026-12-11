package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import com.lumi.agentpocket.skin.glass.resolveGlassUiSkinTokens
import com.lumi.agentpocket.skin.paper.resolvePaperUiSkinTokens
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

class StreamBadgeContrastInteractionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun approvalInkStaysReadableOverLightImagesCodeAndNightCanvas() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val label = context.getString(R.string.platform_badge_approval_pending)
        val badge = MessageMetaBadge(label, MessageMetaBadge.BadgeTone.WARN)
        val backdrops = mapOf(
            "light-image" to Color(0xFFFAFBFC),
            "code-panel" to Color(0xFF202734),
            "night-canvas" to buildDreamAgslSpec("mint", true).worstCaseBackdropSamples().first()
        )
        val backdrop = mutableStateOf(backdrops.values.first())
        val paper = mutableStateOf(false)
        val night = mutableStateOf(false)
        compose.setContent {
            val activeTokens = if (paper.value) {
                resolvePaperUiSkinTokens(night = night.value, palette = "mint")
            } else {
                resolveGlassUiSkinTokens(night = night.value, palette = "mint")
            }
            val activeProvider = BuiltInSkinsBootstrap.resolveProvider(if (paper.value) "paper_journal" else "liquid_glass")
            CompositionLocalProvider(
                LocalPaperJournal provides paper.value,
                LocalUiSkinTokens provides activeTokens,
                LocalUiSurfaceProvider provides activeProvider,
            ) {
                AgentPocketTheme(night.value) {
                    Box(Modifier.testTag("badge-on-backdrop").background(backdrop.value).padding(16.dp)) {
                        if (paper.value) {
                            JournalMetaStamp(badge, night.value, activeTokens.colors.accent, activeTokens.colors.inkPrimary)
                        } else {
                            PlatformMetaBadgePill(badge, night.value, activeTokens.colors.accent, activeTokens.colors.inkSecondary)
                        }
                    }
                }
            }
        }
        val samples = JSONArray()
        for ((name, color) in backdrops) for (isPaper in listOf(false, true)) for (isNight in listOf(false, true)) {
            compose.runOnIdle {
                backdrop.value = color
                paper.value = isPaper
                night.value = isNight
            }
            compose.waitForIdle()
            val sampleName = "approval-$name-${if (isPaper) "paper" else "glass"}-${if (isNight) "night" else "day"}.png"
            val sample = compose.onNodeWithTag("badge-on-backdrop").captureToImage().asAndroidBitmap()
            try {
                context.openFileOutput(sampleName, 0).use {
                    check(sample.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { sample.recycle() }
            val bitmap = compose.onNodeWithText(label).captureToImage().asAndroidBitmap()
            val counts = mutableMapOf<Int, Int>()
            try {
                // The text node excludes the capsule edge. Sample its interior to avoid rounded corners.
                for (y in 1 until bitmap.height - 1) for (x in 2 until bitmap.width - 2) {
                    val pixel = bitmap.getPixel(x, y)
                    counts[pixel] = counts.getOrDefault(pixel, 0) + 1
                }
            } finally { bitmap.recycle() }
            val background = counts.maxBy { it.value }.key
            val ink = counts.filterValues { it >= 8 }.keys.maxBy { ContrastGuard.contrastRatio(it, background) }
            val ratio = ContrastGuard.contrastRatio(ink, background)
            assertTrue("$name paper=$isPaper night=$isNight contrast=$ratio", ratio >= ContrastGuard.MIN_BODY_RATIO)
            samples.put(JSONObject().put("backdrop", name).put("paper", isPaper).put("night", isNight)
                .put("screenshot", sampleName).put("ink", Integer.toHexString(ink)).put("background", Integer.toHexString(background)).put("ratio", ratio))
        }
        context.openFileOutput("stream-badge-optics.json", 0).bufferedWriter().use { it.write(samples.toString(2)) }
    }
}
