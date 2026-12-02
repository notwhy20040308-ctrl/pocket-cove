package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Optical contrast, AGSL silk-fold backdrop, two-tier Kyant lens hierarchy, progressive scroll edge,
 * de-boxed assistant reading veil, and Paper Journal isolation regression tests (ISS-110 + ISS-112).
 */
class LiquidGlassOpticalTest {

    private data class PaletteCase(val palette: String, val night: Boolean)

    private val allPalettes = listOf(
        PaletteCase("sky", false),
        PaletteCase("mint", false),
        PaletteCase("cream", false),
        PaletteCase("mint", true),
        PaletteCase("cream", true),
        PaletteCase("sky", true)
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

    private fun saturation(color: Color): Float {
        val hi = max(color.red, max(color.green, color.blue))
        val lo = min(color.red, min(color.green, color.blue))
        return if (hi <= 0.0001f) 0f else (hi - lo) / hi
    }

    private fun hueDegrees(color: Color): Float {
        val hi = max(color.red, max(color.green, color.blue))
        val lo = min(color.red, min(color.green, color.blue))
        val delta = hi - lo
        if (delta <= 0.0001f) return 0f
        val raw = when (hi) {
            color.red -> 60f * (((color.green - color.blue) / delta) % 6f)
            color.green -> 60f * (((color.blue - color.red) / delta) + 2f)
            else -> 60f * (((color.red - color.green) / delta) + 4f)
        }
        return if (raw < 0f) raw + 360f else raw
    }

    private fun circularHueDiff(a: Float, b: Float): Float {
        val d = abs(a - b) % 360f
        return if (d > 180f) 360f - d else d
    }

    @Test
    fun allFourPalettesHaveRealVisualDepthAndCurvedSilkRibbons() {
        for (case in allPalettes) {
            val spec = DreamColors.backdropSpec(case.palette, case.night)
            assertTrue("${spec.key} must have at least 3 base gradient stops", spec.baseGradient.size >= 3)
            assertTrue("${spec.key} must have at least 4 sculpted light lobes", spec.orbs.size >= 4)
            assertTrue("${spec.key} must have at least 2 curved silk light ribbons", spec.ribbons.size >= 2)

            val baseLums = spec.baseGradient.map(::relativeLuminance)
            val baseSpread = baseLums.max() - baseLums.min()

            // Composite each orb peak over darkest/brightest base stops to measure full-canvas dynamic range
            val sampledColors = buildList {
                addAll(spec.baseGradient)
                for (base in spec.baseGradient) {
                    for (orb in spec.orbs) {
                        add(compositeOver(orb.color, base))
                    }
                }
            }
            val allLums = sampledColors.map(::relativeLuminance)
            val canvasLumSpread = allLums.max() - allLums.min()

            if (!case.night) {
                // Day palettes must NOT be washed-out near-white paper (luminance uniformity > 0.88)
                assertTrue(
                    "Day palette ${spec.key} base luminance spread ($baseSpread) must create real tonal depth",
                    baseSpread >= 0.18
                )
                assertTrue(
                    "Day palette ${spec.key} canvas luminance spread ($canvasLumSpread) must feed glass refraction",
                    canvasLumSpread >= 0.38
                )
                assertTrue(
                    "Day palette ${spec.key} darkest base stop must not be washed-out white paper",
                    baseLums.min() <= 0.62
                )
                val peakOrbSat = spec.orbs.maxOf { saturation(it.color) }
                assertTrue(
                    "Day palette ${spec.key} must include vivid high-saturation fluid lobes (got $peakOrbSat)",
                    peakOrbSat >= 0.55f
                )
            } else {
                // Night palette preserves deep OLED carbon base while providing crisp aurora refraction contrast
                assertTrue(
                    "Night OLED base must stay deep obsidian (minLum=${baseLums.min()})",
                    baseLums.min() <= 0.005
                )
                assertTrue(
                    "Night aurora light pools must supply real luminance spread ($canvasLumSpread)",
                    canvasLumSpread >= 0.03
                )
            }

            for (ribbon in spec.ribbons) {
                assertTrue("Silk ribbon halo must be wide and feathered", ribbon.haloWidthDp >= 36f)
                assertTrue("Silk ribbon specular core must be crisp (2..6dp)", ribbon.coreWidthDp in 2.0f..6.0f)
            }
        }
    }

    @Test
    fun staticAgslSilkMeshShaderIsValidZeroAnimationAndSafelyDegrades() {
        val src = SilkMeshBackdropShader.SOURCE
        assertTrue("AGSL source must be non-blank", src.isNotBlank())
        assertTrue("AGSL source must define half4 main(float2 fragCoord)", src.contains("half4 main(float2 fragCoord)"))
        for (uniform in listOf("uSize", "uBase", "uColor0", "uColor1", "uColor2", "uColor3", "uSheen", "uNight", "uGlowScale")) {
            assertTrue("AGSL shader must declare uniform $uniform", src.contains(uniform))
        }
        assertFalse("Static AGSL backdrop must NOT include any per-frame animation clock uniform", src.contains("uTime"))
        assertTrue("AGSL shader must include TPDF IGN micro-dithering (±1.5/255.0)", src.contains("1.5 / 255.0"))

        // API < 33 and faulty GPU shader environments must degrade cleanly to null without throwing
        assertNull("Pre-Android 13 must return null shader for Canvas fallback", SilkMeshBackdropShader.createShaderOrNull(sdkInt = 31))
        assertNull("API 32 must return null shader for Canvas fallback", SilkMeshBackdropShader.createShaderOrNull(sdkInt = 32))
        assertNull(
            "GPU shader compilation failure must be caught and degrade cleanly to null",
            SilkMeshBackdropShader.createShaderOrNull(sdkInt = 33) { throw IllegalStateException("Simulated AGSL compile error") }
        )
        // Must never throw even when invoked against default Android SDK stubs on API 33+
        SilkMeshBackdropShader.createShaderOrNull(sdkInt = 33)
    }

    @Test
    fun allFourAgslSilkPalettesAndDeBoxedReadingVeilMeetWcagContrast() {
        for (case in allPalettes) {
            val agslSpec = DreamColors.agslSpec(case.palette, case.night)
            val inkPrimary = DreamColors.inkPrimary(case.night, case.palette)
            val inkSecondary = DreamColors.inkSecondary(case.night, case.palette)
            val samples = agslSpec.worstCaseBackdropSamples()
            assertTrue("AGSL palette ${agslSpec.key} must expose representative samples", samples.size >= 5)

            // Verify both general glass cards AND the lighter de-boxed AI gossamer reading veil
            val surfaces = listOf(
                "glassCard" to DreamColors.glassCard(case.night),
                "assistantVeil" to AssistantBubbleOpticalTokens.representativeFill(case.night)
            )
            for ((surfaceName, fill) in surfaces) {
                var worstPrimary = Double.MAX_VALUE
                var worstSecondary = Double.MAX_VALUE
                for (bg in samples) {
                    val composited = compositeOver(fill, bg)
                    worstPrimary = min(worstPrimary, contrastRatio(inkPrimary, composited))
                    worstSecondary = min(worstSecondary, contrastRatio(inkSecondary, composited))
                }
                assertTrue(
                    "AGSL ${agslSpec.key} over $surfaceName inkPrimary worst contrast ($worstPrimary) must be >= 7.0:1",
                    worstPrimary >= 7.0
                )
                assertTrue(
                    "AGSL ${agslSpec.key} over $surfaceName inkSecondary worst contrast ($worstSecondary) must be >= 4.5:1",
                    worstSecondary >= 4.5
                )
            }
        }
        assertTrue(
            "De-boxed AI assistant hairline must be ultra-delicate (<= 0.55dp)",
            AssistantBubbleOpticalTokens.HAIRLINE_STROKE_DP <= 0.55f
        )
    }

    @Test
    fun largeGlassPanelDisablesChromaticAberrationWhileSmallGemsPreserveDispersion() {
        for (night in listOf(false, true)) {
            val largePanel = resolveLiquidGlassOpticalSpec(
                style = LiquidGlassStyle.DOCK,
                tier = GlassSurfaceTier.LARGE_PANEL,
                night = night
            )
            assertFalse("Large panel (night=$night) must disable chromaticAberration for crisp edge typography", largePanel.chromaticAberration)
            assertEquals("Large panel refractionHeight should focus on 14dp SDF bevel", 14f, largePanel.refractionHeightDp, 0.01f)
            assertEquals("Large panel refractionAmount should stay clean at 22dp", 22f, largePanel.refractionAmountDp, 0.01f)

            val smallGem = resolveLiquidGlassOpticalSpec(
                style = LiquidGlassStyle.DOCK,
                tier = GlassSurfaceTier.GLASS_GEM,
                night = night
            )
            assertTrue("Compact floating glass gem (night=$night) must enable chromaticAberration", smallGem.chromaticAberration)
            assertEquals("Compact gem refractionHeight should be 12dp", 12f, smallGem.refractionHeightDp, 0.01f)
            assertTrue("Compact gem refractionAmount (${smallGem.refractionAmountDp}) must be within 18..20dp", smallGem.refractionAmountDp in 18f..20f)
            assertTrue("Large panel blur (${largePanel.blurRadiusDp}) should stay calmer than or equal to gem blur (${smallGem.blurRadiusDp})", largePanel.blurRadiusDp >= smallGem.blurRadiusDp)

            // Explicit override must take precedence when callers request a custom dispersion flag
            val overridden = resolveLiquidGlassOpticalSpec(
                style = LiquidGlassStyle.DOCK,
                tier = GlassSurfaceTier.LARGE_PANEL,
                night = night,
                chromaticAberrationOverride = true
            )
            assertTrue("Explicit chromaticAberrationOverride=true must override tier default", overridden.chromaticAberration)
        }
    }

    @Test
    fun panelAndGemKeepCompactOpticalBevels() {
        for (night in listOf(true, false)) {
            val panel = resolveLiquidGlassOpticalSpec(LiquidGlassStyle.DOCK, GlassSurfaceTier.LARGE_PANEL, night)
            val gem = resolveLiquidGlassOpticalSpec(LiquidGlassStyle.DOCK, GlassSurfaceTier.GLASS_GEM, night)
            assertTrue(panel.bevelWidthDp > gem.bevelWidthDp)
            for (spec in listOf(panel, gem)) {
                // Crisp Apple iOS 26 specular catchlight: thin & razor-sharp, never a wide blurry white fog halo.
                assertTrue("Specular highlight blur (${spec.highlightBlurDp}) must stay razor-sharp (<= 0.45dp)", spec.highlightBlurDp <= 0.45f)
                assertTrue("Specular highlight width (${spec.highlightWidthDp}) must stay thin (0.9..1.2dp)", spec.highlightWidthDp in 0.90f..1.20f)
                assertTrue("Specular highlight falloff (${spec.highlightFalloff}) must curve tightly (>= 1.10)", spec.highlightFalloff >= 1.10f)
                assertTrue("Bevel width (${spec.bevelWidthDp}) must stay compact (<= 5dp)", spec.bevelWidthDp <= 5.0f)
            }
        }
    }

    @Test
    fun frostedOutlineVeilIsThemeTintedTranslucentAndMeetsWcagContrast() {
        for (case in allPalettes) {
            val top = DreamColors.frostedSheetTop(case.night, case.palette)
            val mid = DreamColors.frostedSheetMid(case.night, case.palette)
            val bot = DreamColors.frostedSheetBottom(case.night, case.palette)
            val inkPrimary = DreamColors.inkPrimary(case.night, case.palette)
            val inkSecondary = DreamColors.inkSecondary(case.night, case.palette)
            val backgrounds = DreamColors.agslSpec(case.palette, case.night).worstCaseBackdropSamples() +
                listOf(Color.White, Color.Black)

            for (veil in listOf(top, mid, bot)) {
                assertTrue(
                    "Frosted sheet veil alpha (${veil.alpha}) must stay translucent (0.74..0.85), never dead opaque stock",
                    veil.alpha in 0.74f..0.85f
                )
                for (bg in backgrounds) {
                    val composited = compositeOver(veil, bg)
                    val pRatio = contrastRatio(inkPrimary, composited)
                    val sRatio = contrastRatio(inkSecondary, composited)
                    assertTrue(
                        "Frosted outline ${case.palette} night=${case.night} primary contrast ($pRatio) must be >= 7.0:1",
                        pRatio >= 7.0
                    )
                    assertTrue(
                        "Frosted outline ${case.palette} night=${case.night} secondary contrast ($sRatio) must be >= 4.5:1",
                        sRatio >= 4.5
                    )
                }
            }
        }
        // Day palettes must visibly carry their own theme tint rather than identical flat white
        val mintMid = DreamColors.frostedSheetMid(false, "mint")
        val skyMid = DreamColors.frostedSheetMid(false, "sky")
        val creamMid = DreamColors.frostedSheetMid(false, "cream")
        assertTrue("Mint frosted sheet must tint greener than sky", mintMid.green > skyMid.green)
        assertTrue("Sky frosted sheet must tint bluer than cream", skyMid.blue > creamMid.blue)
        assertTrue("Cream frosted sheet must tint warmer than mint", creamMid.red > mintMid.red)
    }

    @Test
    fun stackedAbsorptionPreservesTheClearCoreAndAccumulatesAtTheRim() {
        assertEquals(0f, absorptionAlpha(0f), 0f)
        val inner = absorptionAlpha(0.12f)
        val outer = absorptionAlpha(0.48f)
        val combined = absorptionAlpha(0.60f)
        assertTrue(inner > 0f && inner < outer && outer < combined && combined < 1f)
        assertEquals(1f - combined, (1f - inner) * (1f - outer), 0.0001f)
    }

    @Test
    fun chatTextAndIconsStayLegibleAcrossIdleSelectedFocusedAndSendStates() {
        for ((palette, night) in allPalettes) {
            val main = DreamColors.inkPrimary(night, palette)
            val sub = DreamColors.chatSecondary(night, palette)
            val accent = DreamColors.themeAccent(palette, night)
            val backgrounds = DreamColors.agslSpec(palette, night).worstCaseBackdropSamples() +
                listOf(Color.White, Color.Black)
            val panel = DreamColors.chatPanelCore(night, accent)
            for (backdrop in backgrounds) {
                val surface = compositeOver(panel, backdrop)
                val well = compositeOver(DreamColors.chatWell(night), surface)
                val track = compositeOver(main.copy(alpha = if (night) 0.065f else 0.055f), surface)
                val selected = compositeOver(accent.copy(alpha = if (night) 0.18f else 0.14f), track)
                val focused = compositeOver(accent.copy(alpha = 0.18f), surface)
                val send = compositeOver(DreamColors.chatActionFill(accent, night), surface)
                for (bg in listOf(surface, well, selected, focused, send)) {
                    assertTrue("$palette night=$night primary text and icons " + contrastRatio(main, bg), contrastRatio(main, bg) >= 7.0)
                    assertTrue("$palette night=$night sub " + contrastRatio(sub, bg), contrastRatio(sub, bg) >= 4.5)
                }
            }
        }
    }

    @Test
    fun progressiveScrollEdgeProducesSmoothExponentialDecayAndCompactTuckHeight() {
        for (night in listOf(false, true)) {
            for (blur in listOf(false, true)) {
                val expanded = ProgressiveScrollEdgeMath.resolveTopSpec(compact = false, night = night, hasOpticalBlur = blur)
                val compact = ProgressiveScrollEdgeMath.resolveTopSpec(compact = true, night = night, hasOpticalBlur = blur)

                assertEquals(14f, expanded.extensionDp, 0.01f)
                assertEquals(10f, compact.extensionDp, 0.01f)
                assertEquals("Top edge must rely on Layer-B DstIn fade mask with zero status-bar blur smear", 0f, expanded.blurRadiusDp, 0.001f)
                assertEquals("Top status bar must be 100% pure transparent (zero veil tint, zero black bar)", 0f, expanded.peakVeilAlpha, 0.0001f)
                assertTrue("All top edge veil stops must stay pure 0.0 transparent", expanded.stopAlphas.all { it == 0f })
            }

            val bottomCompact = ProgressiveScrollEdgeMath.resolveBottomSpec(compact = true, night = night)
            assertEquals("Bottom progressive edge must start at 0.0 transparent", 0f, bottomCompact.stopAlphas.first(), 0.0001f)
            assertTrue("Bottom compact edge must cleanly soften gesture bar without opaque block", bottomCompact.stopAlphas.last() in 0.45f..0.80f)
            for (i in 1 until bottomCompact.stopAlphas.size) {
                assertTrue(
                    "Bottom progressive edge stops must rise strictly monotonically",
                    bottomCompact.stopAlphas[i] > bottomCompact.stopAlphas[i - 1]
                )
            }
        }
    }

    @Test
    fun liquidGlassDaySurfacesAreGenuinelyTranslucentNotOpaquePaper() {
        val dayCard = DreamColors.glassCard(nightMode = false)
        val dayPill = DreamColors.glassPillIdle(nightMode = false)
        val dayInset = DreamColors.glassInset(nightMode = false)
        val daySheet = DreamColors.glassSheet(nightMode = false, palette = "sky")

        assertTrue("Day glassCard alpha (${dayCard.alpha}) must be <= 0.48f", dayCard.alpha <= 0.48f)
        assertTrue("Day glassCard alpha (${dayCard.alpha}) must still keep legibility (>= 0.32f)", dayCard.alpha >= 0.32f)
        assertTrue("Day glassPillIdle alpha (${dayPill.alpha}) must be <= 0.42f", dayPill.alpha <= 0.42f)
        assertTrue("Day glassInset alpha (${dayInset.alpha}) must be <= 0.38f", dayInset.alpha <= 0.38f)
        assertTrue("Day glassSheet alpha (${daySheet.alpha}) must be translucent crystal (<= 0.86f)", daySheet.alpha <= 0.86f)
    }

    @Test
    fun primaryAndSecondaryInkMeetWcagContrastAcrossAllFourPalettesAndWorstCaseBackdropStops() {
        for (case in allPalettes) {
            val spec = DreamColors.backdropSpec(case.palette, case.night)
            val cardFill = DreamColors.glassCard(case.night)
            val inkPrimary = DreamColors.inkPrimary(case.night, case.palette)
            val inkSecondary = DreamColors.inkSecondary(case.night, case.palette)

            // Build all candidate backdrop regions: pure base stops AND each orb peak over each base stop
            val backdropSamples = buildList {
                addAll(spec.baseGradient)
                for (base in spec.baseGradient) {
                    for (orb in spec.orbs) {
                        add(compositeOver(orb.color, base))
                    }
                }
            }

            var worstPrimary = Double.MAX_VALUE
            var worstSecondary = Double.MAX_VALUE
            for (bg in backdropSamples) {
                val surface = compositeOver(cardFill, bg)
                worstPrimary = min(worstPrimary, contrastRatio(inkPrimary, surface))
                worstSecondary = min(worstSecondary, contrastRatio(inkSecondary, surface))
            }

            assertTrue(
                "Palette ${spec.key} inkPrimary worst-case contrast ($worstPrimary) must be >= 7.0:1",
                worstPrimary >= 7.0
            )
            assertTrue(
                "Palette ${spec.key} inkSecondary worst-case contrast ($worstSecondary) must be >= 4.5:1",
                worstSecondary >= 4.5
            )
        }
    }

    @Test
    fun paperJournalTokensRemainStrictlyIsolatedWithZeroGlassProbeHits() {
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }

            // Exercise Paper Journal tokens & adaptive hub surface tokens in paper mode — must NEVER hit GlassProbe
            val dayPage = JournalPaper.page(false)
            val nightPage = JournalPaper.page(true)
            val dayCard = JournalPaper.card(false)
            val nightCard = JournalPaper.card(true)
            val paperTheme = AdaptiveSheetTokens(
                paper = true,
                inkMain = JournalPaper.ink(false),
                inkSub = JournalPaper.inkMuted(false),
                accent = JournalPaper.stamp("mint", false),
                edge = JournalPaper.rule(false),
                cardBg = dayCard,
                insetBg = JournalPaper.inset(false),
                pillIdleBg = dayCard
            )
            assertEquals(dayCard, hubContainerFillColor(false, paperTheme))
            assertEquals(JournalPaper.rule(false), hubContainerBorderColor(false, paperTheme))
            assertTrue(abs(relativeLuminance(dayPage) - relativeLuminance(nightPage)) > 0.4)
            assertTrue(dayCard.alpha >= 0.99f && nightCard.alpha >= 0.99f)
            assertEquals("Paper Journal tokens must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }
    }

    @Test
    fun dayGlassEdgePreservesFourThemeHuesWithoutGreenLeakage() {
        val mintAccent = DreamColors.themeAccent("mint", false)
        val skyAccent = DreamColors.themeAccent("sky", false)
        val creamAccent = DreamColors.themeAccent("cream", false)
        val nightAccent = DreamColors.themeAccent("mint", true)

        val mintEdge = resolveDayGlassEdgeColor(mintAccent)
        val skyEdge = resolveDayGlassEdgeColor(skyAccent)
        val creamEdge = resolveDayGlassEdgeColor(creamAccent)
        val neutralEdge = resolveDayGlassEdgeColor(Color.Unspecified)
        val neutralPigment = resolveDayGlassPigment(Color.Unspecified)

        // Mint keeps emerald jade dominance (green > blue > red)
        assertTrue("Mint day glass edge must remain emerald green (r=${mintEdge.red}, g=${mintEdge.green}, b=${mintEdge.blue})",
            mintEdge.green > mintEdge.blue && mintEdge.green > mintEdge.red * 2f)

        // Sky keeps pure sapphire azure dominance (blue >> green > red, zero green cast)
        assertTrue("Sky day glass edge must remain clear blue without green cast (r=${skyEdge.red}, g=${skyEdge.green}, b=${skyEdge.blue})",
            skyEdge.blue > skyEdge.green * 1.8f && skyEdge.blue > skyEdge.red * 3f)

        // Cream (暖阳) keeps warm peach/amber dominance (red >> green > blue, zero teal/green cast!)
        assertTrue("Cream day glass edge must remain warm amber-peach without green cast (r=${creamEdge.red}, g=${creamEdge.green}, b=${creamEdge.blue})",
            creamEdge.red > creamEdge.green * 1.8f && creamEdge.green > creamEdge.blue)

        // Untinted fallback must be neutral cool silver-slate rather than hardcoded teal #638386 / #133136
        assertTrue("Untinted pigment must stay neutral without green bias", abs(neutralPigment.green - neutralPigment.red) < 0.08f)
        assertTrue("Untinted edge must stay neutral without green bias", abs(neutralEdge.green - neutralEdge.red) < 0.08f)

        // All 4 themes resolve distinct accent hues in resolveGlassMaterialSpec
        val fourSpecs = listOf(
            resolveGlassMaterialSpec(GlassMaterialTier.FLOATING_ISLAND, false, "mint"),
            resolveGlassMaterialSpec(GlassMaterialTier.FLOATING_ISLAND, false, "sky"),
            resolveGlassMaterialSpec(GlassMaterialTier.FLOATING_ISLAND, false, "cream"),
            resolveGlassMaterialSpec(GlassMaterialTier.FLOATING_ISLAND, true, "mint")
        )
        assertEquals(4, fourSpecs.map { it.accentTint }.toSet().size)
        assertEquals(nightAccent, fourSpecs[3].accentTint)
        assertTrue("Night accent must keep cool indigo/blue dominance", nightAccent.blue > nightAccent.green && nightAccent.blue > nightAccent.red)
    }

    @Test
    fun topBarAndLiquidGlassPropagateThemePaletteWithoutGreenLeakage() {
        val root = File("src/main/kotlin/com/lumi/agentpocket")
        val comments = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
        fun readCode(relPath: String): String = File(root, relPath).readText().replace(comments, "")

        val meniscusSrc = readCode("core/designsystem/GlassMeniscus.kt")
        assertFalse("GlassMeniscus must not hardcode teal 0xFF638386", meniscusSrc.contains("0xFF638386"))
        assertFalse("GlassMeniscus must not hardcode teal 0xFF133136", meniscusSrc.contains("0xFF133136"))

        val topBarSrc = readCode("feature/map/chat/ArchipelagoChatTopBar.kt")
        assertTrue("Top bar glass island must always tint with theme accent", topBarSrc.contains("surfaces.bar(night, accent, composer = false)"))
        assertFalse("Top bar must not tint whole glass bar with status activeTint", topBarSrc.contains("surfaces.bar(night, activeTint"))

        val liquidGlassSrc = readCode("core/designsystem/LiquidGlass.kt")
        assertTrue("liquidGlass() must forward palette into resolveGlassMaterialSpec", liquidGlassSrc.contains("palette = palette"))
        assertTrue("liquidGlass() must default palette to LocalThemePalette.current", liquidGlassSrc.contains("palette: String = LocalThemePalette.current"))
    }

    @Test
    fun deBoxedComposerTokensMeetWcagAcrossFourThemesAndKeepPaperAndIconificationClean() {
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }

            for (case in allPalettes) {
                val inkMain = DreamColors.inkPrimary(case.night, case.palette)
                val inkSub = DreamColors.chatSecondary(case.night, case.palette)
                val backdrops = DreamColors.agslSpec(case.palette, case.night).worstCaseBackdropSamples()

                val idleCapsule = resolveComposerCapsuleCore(case.night, case.palette, focused = false)
                val focusedCapsule = resolveComposerCapsuleCore(case.night, case.palette, focused = true)
                val idleOrb = resolveComposerOrbCore(case.night, case.palette, active = false)
                val activeSendOrb = resolveComposerOrbCore(case.night, case.palette, active = true)
                val dangerStopOrb = resolveComposerOrbCore(case.night, case.palette, active = true, danger = true)
                val floatingPill = resolveComposerFloatingSurfaceCore(case.night, case.palette)

                // Genuine translucency (never dead opaque stickers)
                assertTrue("Composer capsule core must stay translucent", idleCapsule.alpha in 0.62f..0.82f)
                assertTrue("Composer orb idle core must stay translucent", idleOrb.alpha in 0.62f..0.82f)

                for (bg in backdrops) {
                    for (core in listOf(idleCapsule, focusedCapsule, idleOrb, floatingPill)) {
                        val surface = compositeOver(core, bg)
                        assertTrue(
                            "${case.palette} night=${case.night} composer primary contrast >= 7.0 (got ${contrastRatio(inkMain, surface)})",
                            contrastRatio(inkMain, surface) >= 7.0
                        )
                        assertTrue(
                            "${case.palette} night=${case.night} composer secondary contrast >= 4.5 (got ${contrastRatio(inkSub, surface)})",
                            contrastRatio(inkSub, surface) >= 4.5
                        )
                    }
                    // Active Send & Danger Stop orbs render crisp white icons with high contrast
                    val sendSurface = compositeOver(activeSendOrb, bg)
                    val stopSurface = compositeOver(dangerStopOrb, bg)
                    assertTrue(
                        "${case.palette} night=${case.night} active send orb white icon contrast >= 5.5 (got ${contrastRatio(Color.White, sendSurface)})",
                        contrastRatio(Color.White, sendSurface) >= 5.5
                    )
                    assertTrue(
                        "${case.palette} night=${case.night} stop orb white icon contrast >= 5.5 (got ${contrastRatio(Color.White, stopSurface)})",
                        contrastRatio(Color.White, stopSurface) >= 5.5
                    )
                }
            }

            // Pure composer token resolvers & Paper Journal stationery paths must never trip GlassProbe
            JournalPaper.card(false)
            JournalPaper.card(true)
            JournalPaper.inset(false)
            JournalPaper.stamp("cream", false)
            assertEquals("Pure composer resolvers and Paper Journal paths must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }

        // Source checks: de-boxed glass composer + pure-icon pause-edit & stop buttons in both skins
        val root = File("src/main/kotlin/com/lumi/agentpocket")
        val comments = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
        fun readCode(relPath: String): String = File(root, relPath).readText().replace(comments, "")

        val surfacesSrc = readCode("core/theme/ChatSurfaces.kt")
        assertTrue("GlassChatSurfaces.bar must de-box composer = true", surfacesSrc.contains("if (composer) Modifier"))

        val glassComposerSrc = readCode("feature/map/chat/ArchipelagoChatComposer.kt")
        assertFalse("Glass composer must replace text '✎ 暂停改写' with pure vector icon", glassComposerSrc.contains("暂停改写"))
        assertFalse("Glass composer must replace text '■ 停止' with pure vector icon", glassComposerSrc.contains("■ 停止"))
        assertTrue("Glass composer must use ContinuousRoundedRectangle(24.dp) unified dual-zone card", glassComposerSrc.contains("ContinuousRoundedRectangle(24.dp)"))
        assertTrue("Glass composer must support 1..5 line natural growth", glassComposerSrc.contains("maxLines = 5"))
        assertTrue(
            "Glass composer toolbar must include attachment icon accessibility label",
            glassComposerSrc.contains("R.string.chat_composer_attach_desc") || glassComposerSrc.contains("contentDescription = \"添加附件\""),
        )
        assertTrue(
            "Glass composer toolbar must include slash icon accessibility label",
            glassComposerSrc.contains("R.string.chat_composer_slash_desc") || glassComposerSrc.contains("contentDescription = \"斜杠命令\""),
        )
        assertTrue(
            "Glass composer toolbar must include expand icon accessibility label",
            glassComposerSrc.contains("R.string.chat_composer_expand_editor_desc") || glassComposerSrc.contains("contentDescription = \"长文编辑\""),
        )

        val decorationSection = glassComposerSrc.substringAfter("decorationBox = { innerTextField ->").substringBefore("innerTextField()")
        assertFalse("Glass composer upper writing zone must not nest a second liquidGlass layer", decorationSection.contains("liquidGlass"))
        assertFalse("Glass composer upper writing zone must not draw a dead opaque/blue inner background box", decorationSection.contains(".background("))
        assertFalse("Glass composer upper writing zone must not draw an inner border box", decorationSection.contains(".border("))

        val paperComposerSrc = readCode("feature/journal/chat/JournalChatComposer.kt")
        assertFalse("Paper composer must replace text '✎ 暂停改写' with pure vector icon", paperComposerSrc.contains("暂停改写"))
        assertFalse("Paper composer must replace text '■ 停止' with pure vector icon", paperComposerSrc.contains("■ 停止"))
        assertFalse("Paper composer must remain strictly free of liquidGlass calls", paperComposerSrc.contains("liquidGlass"))
        assertTrue("Paper composer must pass pause-edit action to StreamingProgressBar", paperComposerSrc.contains("onPauseAndEdit ="))
    }

    @Test
    fun wideComposerSendModeToggleEnforcesAsymmetricMotionContrastAndPaperZeroGlass() {
        // 1. Accessibility & toast labels
        assertEquals("排队等待", SendModeMotionSpec.contentDescriptionFor(WorkbenchModels.SendActionKind.QUEUE))
        assertEquals("即时插入", SendModeMotionSpec.contentDescriptionFor(WorkbenchModels.SendActionKind.STEER))

        // 2. Asymmetric semantic physics: Queue -> Steer snaps fast; Steer -> Queue glides leisurely with 180° flip
        val steerPhysics = SendModeMotionSpec.slidePhysicsFor(WorkbenchModels.SendActionKind.STEER)
        val queuePhysics = SendModeMotionSpec.slidePhysicsFor(WorkbenchModels.SendActionKind.QUEUE)
        assertEquals(0.68f, steerPhysics.dampingRatio, 0.001f)
        assertEquals(1150f, steerPhysics.stiffness, 0.1f)
        assertEquals(1.22f, SendModeMotionSpec.STEER_PULSE_PEAK_SCALE, 0.001f)
        assertEquals(0.96f, queuePhysics.dampingRatio, 0.001f)
        assertEquals(135f, queuePhysics.stiffness, 0.1f)
        assertEquals(180f, SendModeMotionSpec.QUEUE_FLIP_DEGREES, 0.01f)
        assertTrue("Steer transition must be dramatically snappier than Queue return", steerPhysics.stiffness > queuePhysics.stiffness * 6f)
        assertTrue("Queue return must be calmer / closer to critical damping than Steer", queuePhysics.dampingRatio > steerPhysics.dampingRatio)

        // 3. Visibility gating: hidden when session does not support queue/steer switching
        val queueOnly = WorkbenchModels.SendControlMatrix(
            canQueue = true, queueReason = "", canSteer = false, canSelectSteer = false,
            steerDeclared = false, steerReason = "", canInterruptTurn = false,
            canEmergencyStop = false, canCancelQueued = false, expectedTurnId = ""
        )
        val dualMode = queueOnly.copy(steerDeclared = true, canSelectSteer = true)
        assertFalse("Mode toggle must hide on queue-only sessions", SendModeMotionSpec.shouldShowModeToggle(queueOnly))
        assertTrue("Mode toggle must appear on sessions supporting steer/queue switching", SendModeMotionSpec.shouldShowModeToggle(dualMode))

        // 4. Dual-skin contrast & strict zero GlassProbe hits on pure resolvers + Paper Journal tokens
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (case in allPalettes) {
                val inkMain = DreamColors.inkPrimary(case.night, case.palette)
                val cardCore = resolveComposerCapsuleCore(case.night, case.palette, focused = false)
                val toolCore = resolveComposerToolbarIconCore(case.night, case.palette, active = false)
                val modeColors = SendModeMotionSpec.resolveGlassColors(case.night, case.palette)
                val backdrops = DreamColors.agslSpec(case.palette, case.night).worstCaseBackdropSamples()

                for (bg in backdrops) {
                    val cardSurface = compositeOver(cardCore, bg)
                    val toolSurface = compositeOver(toolCore, cardSurface)
                    val trackSurface = compositeOver(modeColors.trackFill, cardSurface)
                    val queueActiveSurface = compositeOver(modeColors.queueActiveFill, trackSurface)
                    val steerActiveSurface = compositeOver(modeColors.steerActiveFill, trackSurface)

                    assertTrue(
                        "${case.palette} night=${case.night} toolbar icon contrast >= 7.0 (got ${contrastRatio(inkMain, toolSurface)})",
                        contrastRatio(inkMain, toolSurface) >= 7.0
                    )
                    assertTrue(
                        "${case.palette} night=${case.night} hourglass active contrast >= 7.0 (got ${contrastRatio(modeColors.queueActiveIcon, queueActiveSurface)})",
                        contrastRatio(modeColors.queueActiveIcon, queueActiveSurface) >= 7.0
                    )
                    assertTrue(
                        "${case.palette} night=${case.night} lightning active contrast >= 5.5 (got ${contrastRatio(modeColors.steerActiveIcon, steerActiveSurface)})",
                        contrastRatio(modeColors.steerActiveIcon, steerActiveSurface) >= 5.5
                    )
                }

                // Queue (⏳) active state must use warm sand-gold / amber (never neutral disabled grey)
                assertTrue(
                    "Glass ${case.palette} night=${case.night} queue icon must be warm amber-gold (sat=${saturation(modeColors.queueActiveIcon)}, hue=${hueDegrees(modeColors.queueActiveIcon)})",
                    saturation(modeColors.queueActiveIcon) >= 0.40f && hueDegrees(modeColors.queueActiveIcon) in 26f..48f
                )
                assertTrue(
                    "Glass ${case.palette} night=${case.night} queue fill must carry warm amber tint (sat=${saturation(modeColors.queueActiveFill)}, hue=${hueDegrees(modeColors.queueActiveFill)})",
                    saturation(modeColors.queueActiveFill) >= 0.18f && hueDegrees(modeColors.queueActiveFill) in 24f..50f
                )
                assertTrue(
                    "Glass ${case.palette} night=${case.night} queue amber hue must clearly separate from steer accent hue",
                    circularHueDiff(hueDegrees(modeColors.queueActiveIcon), hueDegrees(modeColors.steerActiveFill)) >= 16f
                )

                // Paper Journal active queue (warm ochre-gold) & steer (theme seal) icon contrast & hue separation
                val paperMode = SendModeMotionSpec.resolvePaperColors(case.night, case.palette)
                val paperQueueContrast = contrastRatio(paperMode.queueActiveIcon, paperMode.queueActiveFill)
                val paperSteerContrast = contrastRatio(paperMode.steerActiveIcon, paperMode.steerActiveFill)
                assertTrue("Paper ${case.palette} night=${case.night} active hourglass warm-gold contrast >= 7.0 (got $paperQueueContrast)", paperQueueContrast >= 7.0)
                assertTrue("Paper ${case.palette} night=${case.night} active lightning contrast >= 7.0 (got $paperSteerContrast)", paperSteerContrast >= 7.0)
                assertTrue(
                    "Paper ${case.palette} night=${case.night} queue icon must be warm ochre-gold (sat=${saturation(paperMode.queueActiveIcon)}, hue=${hueDegrees(paperMode.queueActiveIcon)})",
                    saturation(paperMode.queueActiveIcon) >= 0.40f && hueDegrees(paperMode.queueActiveIcon) in 26f..48f
                )
                assertTrue(
                    "Paper ${case.palette} night=${case.night} queue ochre-gold hue must clearly separate from steer stamp hue",
                    circularHueDiff(hueDegrees(paperMode.queueActiveIcon), hueDegrees(paperMode.steerActiveFill)) >= 18f
                )
            }
            assertEquals("SendModeMotionSpec & Paper mode tokens must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }

        // 5. Source regression guards for zero-text mode icons, zero idle infinite animations, and progress-bar pause-edit
        val root = File("src/main/kotlin/com/lumi/agentpocket")
        val comments = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
        fun readCode(relPath: String): String = File(root, relPath).readText().replace(comments, "")

        val chromeSrc = readCode("feature/workbench/chrome/SendModeChrome.kt")
        val sendModeBlock = chromeSrc.substringAfter("internal fun SendModeChoices(")
        assertTrue("SendModeChoices must draw custom hourglass vector", sendModeBlock.contains("SendModeHourglassIcon("))
        assertTrue("SendModeChoices must draw custom lightning vector", sendModeBlock.contains("SendModeLightningIcon("))
        assertFalse("SendModeChoices must not render uiCfg.sendModeQueue text label", sendModeBlock.contains("sendModeQueue"))
        assertFalse("SendModeChoices must not run infinite idle transitions", sendModeBlock.contains("rememberInfiniteTransition"))

        val paperStripSrc = readCode("core/theme/sheet/PaperSendModeStrip.kt")
        assertTrue("PaperSendModeStrip must draw custom hourglass vector", paperStripSrc.contains("SendModeHourglassIcon("))
        assertTrue("PaperSendModeStrip must draw custom lightning vector", paperStripSrc.contains("SendModeLightningIcon("))
        assertFalse("PaperSendModeStrip must not render Chinese text '等待'", paperStripSrc.contains("\"等待\""))
        assertFalse("PaperSendModeStrip must not render Chinese text '即时'", paperStripSrc.contains("\"即时\""))
        assertFalse("PaperSendModeStrip must not invoke liquidGlass", paperStripSrc.contains("liquidGlass"))
        assertFalse("PaperSendModeStrip must not run infinite idle transitions", paperStripSrc.contains("rememberInfiniteTransition"))

        val progressSrc = readCode("feature/workbench/progress/WorkbenchRunProgress.kt")
        assertTrue("StreamingProgressBar must host ComposerPauseEditIcon on the right", progressSrc.contains("ComposerPauseEditIcon("))

        assertEquals(24f, ProgressiveScrollEdgeMath.BOTTOM_EXPANDED_EXTENSION_DP, 0.01f)
    }

    @Test
    fun topAndBottomChatIslandsShareIdenticalFloatingIslandMaterialAnd38dpMicroTooltipSpec() {
        // 1. Top bar and bottom wide composer card resolve 100% identical FLOATING_ISLAND parameters across all 4 themes
        val uiCfg = UiRemoteConfig()
        for (case in allPalettes) {
            val accent = DreamColors.themeAccent(case.palette, case.night)
            val topIsland = resolveChatFloatingIslandSpec(
                night = case.night,
                palette = case.palette,
                tint = accent,
                uiConfig = uiCfg,
            )
            val composerIsland = resolveChatFloatingIslandSpec(
                night = case.night,
                palette = case.palette,
                tint = Color.Unspecified,
                uiConfig = uiCfg,
            )
            assertEquals("Top and bottom chat islands must match 100% on ${case.palette} night=${case.night}", topIsland, composerIsland)
            assertEquals(GlassMaterialTier.FLOATING_ISLAND, topIsland.tier)
            assertEquals(24f, topIsland.shapeCornerDp, 0.001f)
            assertFalse("Large chat islands must disable chromaticAberration", topIsland.chromaticAberration)
            assertEquals(
                "Composer capsule core must equal unified FLOATING_ISLAND core",
                topIsland.surfaceCore,
                resolveComposerCapsuleCore(case.night, case.palette, focused = false),
            )
            assertEquals(
                "Focused composer core must keep unified FLOATING_ISLAND core without color drift",
                topIsland.surfaceCore,
                resolveComposerCapsuleCore(case.night, case.palette, focused = true),
            )

            // Contrast verification on unified FLOATING_ISLAND core over worst-case backdrops
            val inkMain = DreamColors.inkPrimary(case.night, case.palette)
            val inkSub = DreamColors.chatSecondary(case.night, case.palette)
            val backdrops = DreamColors.agslSpec(case.palette, case.night).worstCaseBackdropSamples() +
                listOf(Color.White, Color.Black)
            for (bg in backdrops) {
                val surface = compositeOver(topIsland.surfaceCore, bg)
                assertTrue(
                    "${case.palette} night=${case.night} unified island primary contrast >= 7.0 (got ${contrastRatio(inkMain, surface)})",
                    contrastRatio(inkMain, surface) >= 7.0,
                )
                assertTrue(
                    "${case.palette} night=${case.night} unified island secondary contrast >= 4.5 (got ${contrastRatio(inkSub, surface)})",
                    contrastRatio(inkSub, surface) >= 4.5,
                )
            }
        }

        // 2. Spacious 38dp toolbar metrics + elongated 102dp [⏳ ━━━ ⚡] runway capsule (ISS-164 + ISS-165)
        assertEquals(38, ComposerToolbarMetrics.ICON_BUTTON_SIZE_DP)
        assertEquals(8, ComposerToolbarMetrics.LEFT_GROUP_SPACING_DP)
        assertEquals(8, ComposerToolbarMetrics.RIGHT_GROUP_SPACING_DP)
        assertEquals(38, ComposerToolbarMetrics.MODE_TOGGLE_HEIGHT_DP)
        assertEquals(40, ComposerToolbarMetrics.MODE_TOGGLE_ITEM_WIDTH_DP)
        assertTrue(ComposerToolbarMetrics.MODE_TOGGLE_RUNWAY_GAP_DP in 16..20)
        assertTrue(ComposerToolbarMetrics.MODE_TOGGLE_TOTAL_WIDTH_DP in 96..104)
        assertTrue(ComposerToolbarMetrics.MODE_ICON_SIZE_DP in 17f..18.5f)
        assertTrue(ComposerToolbarMetrics.ADD_ICON_SIZE_DP in 18f..19.5f)
        assertTrue(ComposerToolbarMetrics.EXPAND_ICON_SIZE_DP in 18f..19f)
        assertEquals(12, ComposerToolbarMetrics.TOOLBAR_HORIZONTAL_PADDING_DP)
        assertEquals(8, ComposerToolbarMetrics.TOOLBAR_VERTICAL_PADDING_DP)

        // 3. Long-press micro-tooltip copy mapping, auto-dismiss timing, WCAG contrast, and Paper 0-GlassProbe
        assertEquals(1800L, ComposerMicroTooltipSpec.AUTO_DISMISS_MS)
        assertEquals("添加附件", ComposerMicroTooltipSpec.labelFor(ComposerActionHint.ATTACH))
        assertEquals("斜杠命令", ComposerMicroTooltipSpec.labelFor(ComposerActionHint.SLASH))
        assertEquals("长文编辑", ComposerMicroTooltipSpec.labelFor(ComposerActionHint.EXPAND_EDITOR))
        assertEquals("排队等待 · 本轮结束后自动发送", ComposerMicroTooltipSpec.labelForSendMode(WorkbenchModels.SendActionKind.QUEUE))
        assertEquals("即时插入 · 立刻引导当前思考", ComposerMicroTooltipSpec.labelForSendMode(WorkbenchModels.SendActionKind.STEER))
        assertEquals("发送消息", ComposerMicroTooltipSpec.labelFor(ComposerActionHint.SEND_MESSAGE))
        assertEquals("停止生成", ComposerMicroTooltipSpec.labelFor(ComposerActionHint.STOP_TURN))

        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (case in allPalettes) {
                val backdrops = DreamColors.agslSpec(case.palette, case.night).worstCaseBackdropSamples()
                val glassTip = ComposerMicroTooltipSpec.resolveColors(paper = false, night = case.night, palette = case.palette)
                val paperTip = ComposerMicroTooltipSpec.resolveColors(paper = true, night = case.night, palette = case.palette)
                for (bg in backdrops) {
                    val glassSurface = compositeOver(glassTip.container, bg)
                    assertTrue(
                        "${case.palette} night=${case.night} glass micro-tooltip contrast >= 7.0 (got ${contrastRatio(glassTip.text, glassSurface)})",
                        contrastRatio(glassTip.text, glassSurface) >= 7.0,
                    )
                }
                val paperContrast = contrastRatio(paperTip.text, paperTip.container)
                assertTrue(
                    "${case.palette} night=${case.night} paper micro-tooltip contrast >= 7.0 (got $paperContrast)",
                    paperContrast >= 7.0,
                )
            }
            assertEquals("Unified island & micro-tooltip pure resolvers must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }

        // 4. Source regression guards: unified chatFloatingIslandGlass, zero onToast in mode toggles, zero onDoubleClick
        val root = File("src/main/kotlin/com/lumi/agentpocket")
        val comments = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
        fun readCode(relPath: String): String = File(root, relPath).readText().replace(comments, "")

        val surfacesSrc = readCode("core/theme/ChatSurfaces.kt")
        val glassComposerSrc = readCode("feature/map/chat/ArchipelagoChatComposer.kt")
        val paperComposerSrc = readCode("feature/journal/chat/JournalChatComposer.kt")
        val chromeSrc = readCode("feature/workbench/WorkbenchChatChrome.kt")
        val sendModeChromeSrc = readCode("feature/workbench/chrome/SendModeChrome.kt")
        val tooltipChromeSrc = readCode("feature/workbench/chrome/ComposerMicroTooltip.kt")
        val paperStripSrc = readCode("core/theme/sheet/PaperSendModeStrip.kt")

        assertTrue("GlassChatSurfaces.bar must route top bar through chatFloatingIslandGlass", surfacesSrc.contains("Modifier.chatFloatingIslandGlass("))
        assertTrue("ArchipelagoChatComposer must route wide card through chatFloatingIslandGlass", glassComposerSrc.contains(".chatFloatingIslandGlass("))

        val sendModeBlock = sendModeChromeSrc.substringAfter("internal fun SendModeChoices(")
        assertFalse("SendModeChoices must not trigger Android Toast on toggle", sendModeBlock.contains("onToast"))
        assertFalse("PaperSendModeStrip must not trigger Android Toast on toggle", paperStripSrc.contains("onToast"))

        for ((name, src) in listOf(
            "WorkbenchChatChrome" to chromeSrc,
            "SendModeChrome" to sendModeChromeSrc,
            "ComposerMicroTooltip" to tooltipChromeSrc,
            "ArchipelagoChatComposer" to glassComposerSrc,
            "JournalChatComposer" to paperComposerSrc,
            "PaperSendModeStrip" to paperStripSrc,
        )) {
            assertFalse("$name must never attach onDoubleClick (causes ~300ms tap delay)", src.contains("onDoubleClick"))
        }
    }
}
