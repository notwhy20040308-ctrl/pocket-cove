package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit & regression suite for ISS-282:
 * 1. Harmonized night blur & restrained orb refraction in [resolveLiquidGlassOpticalSpec].
 * 2. Unified [GlassSheetPreset] (`LIGHT_ACTION` vs `DENSE_READER`) optical bounds & dialog blur-behind.
 * 3. [GlassTouchLumenSpec] legibility ceilings & strict zero-effect / zero-GlassProbe isolation on Paper Journal.
 * 4. Redundant Home bell removal in both skins, opaque attachment ListItem removal, and upgraded FloatingJumpPill.
 */
class LiquidGlassShaderAndLumenTest {

    private val kotlinRoot = File("src/main/kotlin/com/lumi/agentpocket")
    private val commentRegex = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")

    private fun readCode(relPath: String): String {
        val file = File(kotlinRoot, relPath)
        assertTrue("Expected source file at ${file.absolutePath}", file.isFile)
        return file.readText(Charsets.UTF_8).replace(commentRegex, "")
    }

    @Test
    fun homeOrbsAndDockHarmonizeNightBlurAndRestrainConvexLensMagnification() {
        val nightLarge = resolveLiquidGlassOpticalSpec(LiquidGlassStyle.DOCK, GlassSurfaceTier.LARGE_PANEL, night = true)
        val nightGem = resolveLiquidGlassOpticalSpec(LiquidGlassStyle.DOCK, GlassSurfaceTier.GLASS_GEM, night = true)
        val nightActiveLarge = resolveLiquidGlassOpticalSpec(LiquidGlassStyle.ACTIVE_LENS, GlassSurfaceTier.LARGE_PANEL, night = true)
        val nightActiveGem = resolveLiquidGlassOpticalSpec(LiquidGlassStyle.ACTIVE_LENS, GlassSurfaceTier.GLASS_GEM, night = true)

        assertTrue("DOCK LARGE_PANEL night blur (${nightLarge.blurRadiusDp}) must be >= 9.0dp", nightLarge.blurRadiusDp >= 9.0f)
        assertTrue("DOCK GLASS_GEM night blur (${nightGem.blurRadiusDp}) must be >= 9.0dp", nightGem.blurRadiusDp >= 9.0f)
        assertEquals("Home pill and orbs should share harmonized night blur", nightLarge.blurRadiusDp, nightGem.blurRadiusDp, 0.01f)
        assertTrue("ACTIVE_LENS LARGE_PANEL night blur (${nightActiveLarge.blurRadiusDp}) must be >= 9.0dp", nightActiveLarge.blurRadiusDp >= 9.0f)
        assertTrue("ACTIVE_LENS GLASS_GEM night blur (${nightActiveGem.blurRadiusDp}) must be >= 9.0dp", nightActiveGem.blurRadiusDp >= 9.0f)

        for (night in listOf(false, true)) {
            val dockGem = resolveLiquidGlassOpticalSpec(LiquidGlassStyle.DOCK, GlassSurfaceTier.GLASS_GEM, night = night)
            val activeGem = resolveLiquidGlassOpticalSpec(LiquidGlassStyle.ACTIVE_LENS, GlassSurfaceTier.GLASS_GEM, night = night)
            for (gem in listOf(dockGem, activeGem)) {
                assertTrue("Orb refractionHeight (${gem.refractionHeightDp}) must stay bounded <= 12.5dp", gem.refractionHeightDp <= 12.5f)
                assertTrue("Orb refractionAmount (${gem.refractionAmountDp}) must stay bounded in 17..20dp", gem.refractionAmountDp in 17f..20f)
                assertTrue("Orb keeps subtle RGB prism dispersion", gem.chromaticAberration)
                assertTrue("Orb keeps crisp specular highlight", gem.highlightAlpha >= 0.80f)
            }
        }
    }

    @Test
    fun glassSheetPresetsEnforceAiryActionVsDeepReaderBoundsWithZeroGlassProbeOnResolvers() {
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (palette in listOf("mint", "sky", "cream")) {
                for (night in listOf(false, true)) {
                    val light = resolveGlassSheetOpticalSpec(GlassSheetPreset.LIGHT_ACTION, night, palette)
                    val dense = resolveGlassSheetOpticalSpec(GlassSheetPreset.DENSE_READER, night, palette)

                    assertEquals(16f, light.blurRadiusDp, 0.01f)
                    assertEquals(16f, light.dialogBlurBehindDp, 0.01f)
                    assertEquals(24f, dense.blurRadiusDp, 0.01f)
                    assertEquals(24f, dense.dialogBlurBehindDp, 0.01f)
                    assertTrue("Dense reader blur must exceed light action blur", dense.blurRadiusDp > light.blurRadiusDp)
                    assertTrue("Vibrancy saturation must gently lift colors (> 1.0)", light.vibrancySaturation > 1.0f && dense.vibrancySaturation > 1.0f)

                    if (night) {
                        assertTrue("LIGHT_ACTION night veilMid (${light.veilMidAlpha}) in 0.60..0.70", light.veilMidAlpha in 0.60f..0.70f)
                        assertTrue("DENSE_READER night veilMid (${dense.veilMidAlpha}) in 0.84..0.90", dense.veilMidAlpha in 0.84f..0.90f)
                    } else {
                        assertTrue("LIGHT_ACTION day veilMid (${light.veilMidAlpha}) in 0.66..0.76", light.veilMidAlpha in 0.66f..0.76f)
                        assertTrue("DENSE_READER day veilMid (${dense.veilMidAlpha}) in 0.86..0.92", dense.veilMidAlpha in 0.86f..0.92f)
                    }
                    assertTrue("Dense reader veil must stay more legible than light action", dense.veilMidAlpha > light.veilMidAlpha)
                }
            }
            assertEquals("Pure GlassSheetPreset resolver must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }
    }

    @Test
    fun glassTouchLumenEnforcesLegibilityCeilingAndZeroEffectWhenDisabledOrPaper() {
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                val active = resolveGlassTouchLumenSpec(night = night, enabled = true, paper = false)
                assertTrue("Liquid Glass lumen must be enabled", active.enabled)
                assertTrue("Surface micro-glow coreAlpha (${active.coreAlpha}) must stay <= 0.24f for legibility", active.coreAlpha in 0.08f..0.24f)
                assertTrue("Surface haloAlpha (${active.haloAlpha}) must stay subtle <= 0.14f", active.haloAlpha in 0.04f..0.14f)
                assertTrue("Specular rim catchlight must be visible and bounded", active.rimCoreAlpha in 0.30f..0.55f)
                assertTrue("Press-in animation must feel immediate (<= 140ms)", active.pressInMs in 60..140)
                assertTrue("Release fade-out must linger gracefully (>= 240ms)", active.releaseOutMs in 240..420)

                val disabled = resolveGlassTouchLumenSpec(night = night, enabled = false, paper = false)
                assertFalse(disabled.enabled)
                assertEquals(0f, disabled.coreAlpha, 0.0001f)
                assertEquals(0f, disabled.haloAlpha, 0.0001f)
                assertEquals(0f, disabled.rimCoreAlpha, 0.0001f)

                val paper = resolveGlassTouchLumenSpec(night = night, enabled = true, paper = true)
                assertFalse("Paper Journal must completely disable GlassTouchLumen", paper.enabled)
                assertEquals(0f, paper.coreAlpha, 0.0001f)
                assertEquals(0f, paper.haloAlpha, 0.0001f)
                assertEquals(0f, paper.rimCoreAlpha, 0.0001f)
            }
            assertEquals("Pure GlassTouchLumen resolver must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }
    }

    @Test
    fun sourceGuardsVerifyBellRemovalUnifiedSheetsJumpPillAndPaperRedlines() {
        // 1. Both Home headers remove redundant NotificationBellLineIcon
        val glassHeader = readCode("feature/workbench/directory/WorkbenchHomeHeader.kt")
        val paperHeader = readCode("feature/journal/directory/JournalDirectoryMasthead.kt")
        assertFalse("WorkbenchHomeHeader must not render NotificationBellLineIcon", glassHeader.contains("NotificationBellLineIcon"))
        assertFalse("JournalDirectoryMasthead must not render NotificationBellLineIcon", paperHeader.contains("NotificationBellLineIcon"))

        // 2. Attachment sheet uses LIGHT_ACTION and eliminates opaque Material ListItem
        val attachSheets = readCode("feature/map/chat/ArchipelagoChatSheets.kt")
        assertTrue("Attachment sheet must use GlassSheetPreset.LIGHT_ACTION", attachSheets.contains("GlassSheetPreset.LIGHT_ACTION"))
        assertFalse("Attachment sheet must not use opaque Material ListItem(", attachSheets.contains("ListItem("))

        // 3. StableGlassSheet enables FLAG_BLUR_BEHIND unconditionally on Dialog path & keeps frostedBackdrop opt-in (null default prevents nested Column inline mounting)
        val stableSheet = readCode("core/designsystem/StableGlassSheet.kt")
        assertTrue("StableGlassBottomSheet must default frostedBackdrop to null so nested callers always open a modal Dialog", stableSheet.contains("frostedBackdrop: Backdrop? = null"))
        assertTrue("StableGlassBottomSheet Dialog must enable FLAG_BLUR_BEHIND", stableSheet.contains("FLAG_BLUR_BEHIND"))
        assertFalse("FLAG_BLUR_BEHIND must not be gated behind highLegibility only", stableSheet.contains("if (highLegibility && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S"))

        // 4. FloatingJumpPill upgraded to FLOATING_ISLAND + real combined backdrop + GlassTouchLumen
        val jumpSpecNight = resolveFloatingJumpPillGlassSpec(night = true, palette = "sky")
        val jumpSpecDay = resolveFloatingJumpPillGlassSpec(night = false, palette = "mint")
        assertEquals(GlassMaterialTier.FLOATING_ISLAND, jumpSpecNight.tier)
        assertEquals(GlassMaterialTier.FLOATING_ISLAND, jumpSpecDay.tier)
        assertEquals(Color.Unspecified, jumpSpecNight.surfaceCore)
        assertEquals(Color.Unspecified, jumpSpecDay.surfaceCore)
        assertTrue("Jump pill dividers must stay whisper-soft", jumpSpecNight.dividerAlpha <= 0.16f && jumpSpecDay.dividerAlpha <= 0.14f)

        val streamSrc = readCode("feature/map/ArchipelagoMessageStream.kt")
        assertTrue("ArchipelagoMessageStream must capture streamBackdrop for FloatingJumpPill", streamSrc.contains("rememberCombinedBackdrop("))
        val widgetsSrc = readCode("feature/map/chat/ArchipelagoStreamWidgets.kt")
        val glassPillSection = widgetsSrc.substringAfter("internal fun FloatingJumpPill(").substringBefore("internal data class FloatingJumpPillGlassSpec(")
        val paperPillSection = widgetsSrc.substringAfter("internal fun PaperBookmarkJumpTab(").substringBefore("internal fun FloatingJumpPill(")
        assertTrue("FloatingJumpPill must attach glassTouchLumen", glassPillSection.contains(".glassTouchLumen("))
        assertFalse("PaperBookmarkJumpTab must have 0 glassTouchLumen", paperPillSection.contains("glassTouchLumen"))

        // 5. Chat bubbles wire glassTouchLumen cleanly without breaking Paper
        val bubbleSrc = readCode("feature/map/chat/ArchipelagoMessageBubble.kt")
        assertTrue("ArchipelagoMessageBubble must attach glassTouchLumen", bubbleSrc.contains(".glassTouchLumen("))

        // 6. Paper Journal redlines across touched/guarded files
        val emojiPattern = Regex("[\\uD83C-\\uDBFF][\\uDC00-\\uDFFF]")
        for (paperRel in listOf(
            "feature/journal/directory/JournalDirectoryMasthead.kt",
            "core/theme/sheet/PaperSettingsPage.kt"
        )) {
            val code = readCode(paperRel)
            assertFalse("$paperRel must have 0 GlassProbe", code.contains("GlassProbe"))
            assertFalse("$paperRel must have 0 LiquidGlass", code.contains("LiquidGlass"))
            assertFalse("$paperRel must have 0 glassTouchLumen", code.contains("glassTouchLumen"))
            assertFalse("$paperRel must have 0 ContinuousCapsule", code.contains("ContinuousCapsule"))
            assertFalse("$paperRel must have 0 surfaceVariant", code.contains("surfaceVariant"))
            assertFalse("$paperRel must have 0 emoji", emojiPattern.containsMatchIn(code))
        }
    }
}
