package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verification suite for Wave 22 ISS-155 (IDEA-021 + IDEA-022):
 * - Unified 5-tier Liquid Glass Material Token system (`GlassMaterialTier` / `resolveGlassMaterialSpec`)
 * - Edge ear-tab `< |` Floating Gem material binding & contrast
 * - Static Backdrop Light Rig across all 4 themes (mint / sky / cream / night)
 * - Strict Paper Journal 0-GlassProbe isolation
 * - Iconification regression guard for high-frequency Chinese-text-as-icon controls
 */
class MaterialTokenSystemTest {

    private data class ThemeCase(val palette: String, val night: Boolean)

    private val fourThemes = listOf(
        ThemeCase("mint", false),
        ThemeCase("sky", false),
        ThemeCase("cream", false),
        ThemeCase("mint", true)
    )

    private fun linearize(c: Float): Double =
        if (c <= 0.03928f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    private fun relativeLuminance(color: Color): Double =
        0.2126 * linearize(color.red) +
            0.7152 * linearize(color.green) +
            0.0722 * linearize(color.blue)

    private fun compositeOver(fg: Color, bg: Color): Color {
        val a = fg.alpha.coerceIn(0f, 1f)
        val inv = 1f - a
        return Color(
            red = (fg.red * a + bg.red * inv).coerceIn(0f, 1f),
            green = (fg.green * a + bg.green * inv).coerceIn(0f, 1f),
            blue = (fg.blue * a + bg.blue * inv).coerceIn(0f, 1f),
            alpha = 1f
        )
    }

    private fun contrastRatio(fg: Color, bg: Color): Double {
        val effFg = if (fg.alpha < 0.999f) compositeOver(fg, bg) else fg
        val l1 = relativeLuminance(effFg)
        val l2 = relativeLuminance(bg)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    @Test
    fun fiveTierMaterialTokensPreserveOpticalHierarchyAndIss148And147Invariants() {
        assertEquals(
            setOf(
                GlassMaterialTier.FLOATING_ISLAND,
                GlassMaterialTier.FLOATING_GEM,
                GlassMaterialTier.FROSTED_SHEET,
                GlassMaterialTier.CONTENT_CARD,
                GlassMaterialTier.INLAY_CONTROL
            ),
            GlassMaterialTier.entries.toSet()
        )

        val defaultUi = UiRemoteConfig()
        for ((palette, night) in fourThemes) {
            val island = resolveGlassMaterialSpec(GlassMaterialTier.FLOATING_ISLAND, night, palette, defaultUi)
            val gem = resolveGlassMaterialSpec(GlassMaterialTier.FLOATING_GEM, night, palette, defaultUi)
            val sheet = resolveGlassMaterialSpec(GlassMaterialTier.FROSTED_SHEET, night, palette, defaultUi)
            val card = resolveGlassMaterialSpec(GlassMaterialTier.CONTENT_CARD, night, palette, defaultUi)
            val inlay = resolveGlassMaterialSpec(GlassMaterialTier.INLAY_CONTROL, night, palette, defaultUi)

            // 1. FLOATING_ISLAND: large panel, zero chromatic aberration, crisp 14/22dp bevel
            assertTrue(island.usesBackdropSampling)
            assertFalse(island.allowsSecondLayerBlur)
            assertFalse(island.chromaticAberration)
            assertEquals(14f, island.refractionHeightDp, 0.01f)
            assertEquals(22f, island.refractionAmountDp, 0.01f)
            assertEquals(LiquidGlassStyle.DOCK, island.style)
            assertEquals(GlassSurfaceTier.LARGE_PANEL, island.surfaceTier)

            // 2. FLOATING_GEM: compact crystal jewel with chromatic dispersion & balanced 12/19dp lens
            assertTrue(gem.usesBackdropSampling)
            assertFalse(gem.allowsSecondLayerBlur)
            assertTrue(gem.chromaticAberration)
            assertEquals(12f, gem.refractionHeightDp, 0.01f)
            assertEquals(19f, gem.refractionAmountDp, 0.01f)
            assertEquals(LiquidGlassStyle.DOCK, gem.style)
            assertEquals(GlassSurfaceTier.GLASS_GEM, gem.surfaceTier)

            // 3. FROSTED_SHEET: preserves ISS-147 quarter-res 20dp blur & theme-tinted translucent veil
            assertTrue(sheet.usesBackdropSampling)
            assertFalse(sheet.allowsSecondLayerBlur)
            assertFalse(sheet.chromaticAberration)
            assertEquals(20f, sheet.blurRadiusDp, 0.01f)
            assertEquals(0f, sheet.refractionHeightDp, 0.01f)
            assertTrue(sheet.sheetVeilMid.alpha in 0.74f..0.85f)

            // 4. CONTENT_CARD: 120Hz cached canvas, no live backdrop recursion
            assertFalse(card.usesBackdropSampling)
            assertFalse(card.allowsSecondLayerBlur)
            assertFalse(card.chromaticAberration)
            assertEquals(0f, card.elevationDp, 0.01f)

            // 5. INLAY_CONTROL: strict zero-second-layer-blur & zero heavy border (anti Glass-on-Glass)
            assertFalse(inlay.usesBackdropSampling)
            assertFalse(inlay.allowsSecondLayerBlur)
            assertEquals(0f, inlay.blurRadiusDp, 0.01f)
            assertEquals(0f, inlay.refractionHeightDp, 0.01f)
            assertEquals(0f, inlay.refractionAmountDp, 0.01f)
            assertEquals(0f, inlay.borderWidthDp, 0.01f)
            assertEquals(0f, inlay.elevationDp, 0.01f)
            assertTrue("Inlay fill must stay subtle translucent (${inlay.inlayFill.alpha})", inlay.inlayFill.alpha in 0.04f..0.12f)
        }
    }

    @Test
    fun allFourThemesMeetWcagContrastAcrossTiersAndEarTabGemSurface() {
        assertEquals(GlassMaterialTier.FLOATING_GEM, resolveEarTabGlassMaterialTier())

        for ((palette, night) in fourThemes) {
            val inkMain = DreamColors.inkPrimary(night, palette)
            val inkSub = DreamColors.inkSecondary(night, palette)
            val accent = DreamColors.themeAccent(palette, night)
            val backdrops = DreamColors.agslSpec(palette, night).worstCaseBackdropSamples()

            val sheetSpec = resolveGlassMaterialSpec(GlassMaterialTier.FROSTED_SHEET, night, palette)
            val inlaySpec = resolveGlassMaterialSpec(GlassMaterialTier.INLAY_CONTROL, night, palette)
            val panelCore = DreamColors.chatPanelCore(night, accent)
            val earCore = resolveEarTabGemCore(night, palette)

            assertTrue("Ear tab gem core must stay genuinely translucent (${earCore.alpha})", earCore.alpha in 0.22f..0.52f)
            if (night) {
                assertTrue(
                    "Night ear tab core must carry luminous theme tint rather than dead gray/black",
                    earCore.blue > earCore.red
                )
            }

            for (bg in backdrops) {
                // Frosted sheet veil readability
                val sheetSurface = compositeOver(sheetSpec.sheetVeilMid, bg)
                assertTrue(
                    "$palette night=$night frosted sheet primary contrast >= 7.0",
                    contrastRatio(inkMain, sheetSurface) >= 7.0
                )
                assertTrue(
                    "$palette night=$night frosted sheet secondary contrast >= 4.5",
                    contrastRatio(inkSub, sheetSurface) >= 4.5
                )

                // Inlay control inside floating chrome island
                val islandSurface = compositeOver(panelCore, bg)
                val inlayIdle = compositeOver(inlaySpec.inlayFill, islandSurface)
                val inlayActive = compositeOver(inlaySpec.inlayActiveFill, islandSurface)
                assertTrue(
                    "$palette night=$night inlay idle contrast >= 7.0",
                    contrastRatio(inkMain, inlayIdle) >= 7.0
                )
                assertTrue(
                    "$palette night=$night inlay active contrast >= 7.0",
                    contrastRatio(inkMain, inlayActive) >= 7.0
                )

                // Edge `< |` ear tab chevron legibility over gem core
                val earSurface = compositeOver(earCore, bg)
                val chevronColor = inkMain.copy(alpha = if (night) 0.92f else 0.88f)
                assertTrue(
                    "$palette night=$night ear tab chevron contrast >= 7.0 (got ${contrastRatio(chevronColor, earSurface)})",
                    contrastRatio(chevronColor, earSurface) >= 7.0
                )
            }
        }
    }

    @Test
    fun backdropLightRigDefinesStaticObliqueKeyAndDiagonalDepthGlowAcrossFourThemes() {
        val src = SilkMeshBackdropShader.SOURCE
        assertTrue("AGSL shader must include oblique top-left keyLight", src.contains("keyLight"))
        assertTrue("AGSL shader must include diagonal lower-right diagDepth glow", src.contains("diagDepth"))
        assertFalse("Backdrop Light Rig must remain strictly static with zero uTime clock", src.contains("uTime"))
        assertTrue("AGSL shader must keep TPDF dithering", src.contains("1.5 / 255.0"))

        for ((palette, night) in fourThemes) {
            val rig = DreamColors.lightRigSpec(palette, night)
            assertTrue("Top-left key light X must sit in upper-left quadrant", rig.keyLightCenterX in 0.05f..0.25f)
            assertTrue("Top-left key light Y must sit in upper-left quadrant", rig.keyLightCenterY in 0.05f..0.25f)
            assertTrue("Diagonal depth glow X must sit in lower-right quadrant", rig.diagonalAccentCenterX in 0.75f..0.95f)
            assertTrue("Diagonal depth glow Y must sit in lower-right quadrant", rig.diagonalAccentCenterY in 0.75f..0.95f)
            if (night) {
                assertTrue("Night key light must stay restrained (<= 0.22)", rig.keyLightIntensity <= 0.22f)
                assertTrue("Night diagonal depth glow must stay restrained (<= 0.20)", rig.diagonalAccentIntensity <= 0.20f)
            } else {
                assertTrue("Day key light must provide clean luminous lift (>= 0.28)", rig.keyLightIntensity >= 0.28f)
                assertTrue("Day diagonal depth glow must provide subtle theme refraction (>= 0.18)", rig.diagonalAccentIntensity >= 0.18f)
            }
        }
    }

    @Test
    fun pureTokenResolversAndPaperPathsTriggerZeroGlassProbeHits() {
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for ((palette, night) in fourThemes) {
                for (tier in GlassMaterialTier.entries) {
                    resolveGlassMaterialSpec(tier, night, palette)
                }
                resolveEarTabGlassMaterialTier()
                resolveEarTabGemCore(night, palette)
                DreamColors.lightRigSpec(palette, night)
                JournalPaper.note(night)
                JournalPaper.noteEdge(night)
                JournalPaper.stamp(palette, night)
            }
            assertEquals("Pure token resolvers and paper paths must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }
    }

    @Test
    fun highFrequencyTextAsIconLabelsAreEliminatedInTargetControls() {
        val root = File("src/main/kotlin/com/lumi/agentpocket")
        val comments = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
        fun readCode(relPath: String): String = File(root, relPath).readText().replace(comments, "")

        val outlineSrc = readCode("feature/workbench/OutlineContents.kt")
        assertFalse("OutlineContents must replace text '⤒ 顶' with pure icon button", outlineSrc.contains("⤒ 顶"))
        assertFalse("OutlineContents must replace text '⤓ 底' with pure icon button", outlineSrc.contains("⤓ 底"))
        assertFalse("OutlineContents must replace text badge '附' with vector paperclip", outlineSrc.contains("text = \"附\""))

        val jumpActionSrc = readCode("feature/workbench/JumpOutlineAction.kt")
        assertFalse("JumpOutlineAction must replace '☰ 目录' with vector icon", jumpActionSrc.contains("☰ 目录"))

        val streamWidgetsSrc = readCode("feature/map/chat/ArchipelagoStreamWidgets.kt")
        assertFalse("Floating jump capsule must replace '↑ 上一问' with vector icon", streamWidgetsSrc.contains("↑ 上一问"))
        assertFalse("Floating jump capsule must replace '↓ 最新' with vector icon", streamWidgetsSrc.contains("↓ 最新"))
        assertFalse("Floating jump capsule must replace '↓ 有新回复' with vector icon + dot", streamWidgetsSrc.contains("↓ 有新回复"))
        assertFalse("Paper bookmark jump tab must replace '↓ 有新笔录' with vector icon + dot", streamWidgetsSrc.contains("↓ 有新笔录"))

        val chromeSrc = readCode("feature/workbench/WorkbenchChatChrome.kt")
        assertFalse("WorkbenchChatChrome must replace fallback text pill '状态' with vector pulse icon", chromeSrc.contains("else -> \"状态\""))

        val journalTelemetrySrc = readCode("feature/journal/chat/JournalTelemetryRuleBar.kt")
        assertFalse("JournalTelemetryRuleBar must replace fallback text '状态' with vector pulse icon", journalTelemetrySrc.contains("else -> \"状态\""))

        val runProgressSrc = readCode("feature/workbench/progress/WorkbenchRunProgress.kt")
        assertFalse("StreamingProgressBar must replace '全屏 ↗' with vector icon button", runProgressSrc.contains("全屏 ↗"))
        assertFalse("StreamingProgressBar must replace '收起 ▴' with vector icon button", runProgressSrc.contains("收起 ▴"))
        assertFalse("StreamingProgressBar must replace '展开 ▾' with vector icon button", runProgressSrc.contains("展开 ▾"))

        val subagentSrc = readCode("feature/workbench/SubagentRatioText.kt")
        assertFalse("SubagentRatioText header must replace dry '子代理 ' prefix with SubagentClusterIcon", subagentSrc.contains("\"子代理 \""))
        assertTrue("SubagentRatioText must define SubagentClusterIcon vector", subagentSrc.contains("fun SubagentClusterIcon("))
    }

    @Test
    fun chatTopBarSecondRowStaysFramelessWithHairlineDividersAndMeetsWcagContrast() {
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for ((palette, night) in fourThemes) {
                val accent = DreamColors.themeAccent(palette, night)
                val inkMain = DreamColors.inkPrimary(night, palette)
                val islandCore = resolveChatFloatingIslandCore(night = night, palette = palette)
                val backdrops = DreamColors.agslSpec(palette, night).worstCaseBackdropSamples()

                // 1. Calm state: zero nested grey pill boxes for model, idle subagent, or calm context
                val calmGlass = resolveChatTopSummaryStripSurfaceSpec(
                    night = night,
                    palette = palette,
                    paper = false,
                    ctxElevated = false,
                    ctxColor = accent
                )
                assertEquals(Color.Transparent, calmGlass.modelContainerFill)
                assertEquals(0f, calmGlass.modelBorderWidthDp, 0.001f)
                assertEquals(Color.Transparent, calmGlass.contextContainerFill)
                assertEquals(0f, calmGlass.contextBorderWidthDp, 0.001f)
                assertTrue(calmGlass.usesHairlineDividers)
                assertTrue(calmGlass.dividerColor.alpha in 0.08f..0.20f)

                val idleSubagentSurface = SubagentRatioDisplay.resolveSurfaceSpec(
                    counts = SubagentCounts(active = 0, total = 90),
                    night = night,
                    paper = false,
                    ink = inkMain
                )
                assertEquals(Color.Transparent, idleSubagentSurface.containerFill)
                assertEquals(0f, idleSubagentSurface.borderWidthDp, 0.001f)

                // 2. Elevated context (>= 90% danger) lifts with restrained semantic wash
                val elevatedGlass = resolveChatTopSummaryStripSurfaceSpec(
                    night = night,
                    palette = palette,
                    paper = false,
                    ctxElevated = true,
                    ctxColor = DreamColors.Danger
                )
                assertTrue(elevatedGlass.contextContainerFill.alpha in 0.07f..0.16f)

                // 3. Paper Journal stays crisp and strictly zero GlassProbe
                val calmPaper = resolveChatTopSummaryStripSurfaceSpec(
                    night = night,
                    palette = palette,
                    paper = true,
                    ctxElevated = false,
                    ctxColor = JournalPaper.stamp(palette, night)
                )
                assertEquals(Color.Transparent, calmPaper.modelContainerFill)
                assertEquals(Color.Transparent, calmPaper.contextContainerFill)

                // 4. WCAG contrast verification over unified top floating island
                val idleSpec = SubagentRatioDisplay.resolveTextSpec(SubagentCounts(0, 90), night, paper = false, ink = inkMain)
                val activeSpec = SubagentRatioDisplay.resolveTextSpec(SubagentCounts(2, 90), night, paper = false, ink = inkMain)
                val activeSurfaceSpec = SubagentRatioDisplay.resolveSurfaceSpec(SubagentCounts(2, 90), night, paper = false, ink = inkMain)
                for (bg in backdrops) {
                    val islandSurface = compositeOver(islandCore, bg)
                    assertTrue(
                        "$palette night=$night idle subagent count contrast >= 4.5 (got ${contrastRatio(idleSpec.totalColor, islandSurface)})",
                        contrastRatio(idleSpec.totalColor, islandSurface) >= 4.5
                    )
                    val activePillSurface = compositeOver(activeSurfaceSpec.containerFill, islandSurface)
                    assertTrue(
                        "$palette night=$night active subagent emerald contrast >= 4.5 (got ${contrastRatio(activeSpec.activeColor, activePillSurface)})",
                        contrastRatio(activeSpec.activeColor, activePillSurface) >= 4.5
                    )
                }
            }
            assertEquals("Top bar second-row surface resolvers must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }
    }
}
