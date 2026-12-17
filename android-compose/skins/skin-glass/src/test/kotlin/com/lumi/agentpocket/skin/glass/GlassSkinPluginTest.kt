package com.lumi.agentpocket.skin.glass

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.skin.glass.backdrop.shouldUseOffscreenChromeContentFade
import com.lumi.agentpocket.skin.glass.snowglobe.SNOWGLOBE_DEFAULT_FPS
import com.lumi.agentpocket.skin.glass.snowglobe.SNOWGLOBE_PALETTE_ID
import com.lumi.agentpocket.skin.glass.snowglobe.SNOWGLOBE_TABLET_API31_FRAME_STEP_NANOS
import com.lumi.agentpocket.skin.glass.snowglobe.SNOWGLOBE_TABLET_API31_MAX_FPS
import com.lumi.agentpocket.skin.glass.snowglobe.isSnowglobeSeasonalBackdrop
import com.lumi.agentpocket.skin.glass.snowglobe.resolveEffectiveSnowProfile
import com.lumi.agentpocket.skin.glass.snowglobe.resolveSnowglobeSnowProfile
import com.lumi.agentpocket.skin.glass.snowglobe.resolveSnowglobeTargetFps
import com.lumi.agentpocket.skin.glass.snowglobe.shouldPauseSnowglobeParticleTick
import com.lumi.agentpocket.skin.glass.surface.BoundedGlassShaderPool
import com.lumi.agentpocket.skin.glass.surface.GlassHazeSourceBackingMode
import com.lumi.agentpocket.skin.glass.surface.GlassScrollMotionGate
import com.lumi.agentpocket.skin.glass.surface.GlassSheetPreset
import com.lumi.agentpocket.skin.glass.surface.HazeScrollBlurStateMachine
import com.lumi.agentpocket.skin.glass.surface.HazeScrollTransitionAction
import com.lumi.agentpocket.skin.glass.surface.PerimeterStripRect
import com.lumi.agentpocket.skin.glass.surface.PocketHazeDefaults
import com.lumi.agentpocket.skin.glass.surface.UnifiedGlassLevel
import com.lumi.agentpocket.skin.glass.surface.chatBubbleGlass
import com.lumi.agentpocket.skin.glass.surface.exteriorDropShadow
import com.lumi.agentpocket.skin.glass.surface.glassCurvedBevelFinish
import com.lumi.agentpocket.skin.glass.surface.resolveBlurredDialogVeilStops
import com.lumi.agentpocket.skin.glass.surface.resolveCornerSafePerimeterStripPx
import com.lumi.agentpocket.skin.glass.surface.resolveDayGlassEdgeColor
import com.lumi.agentpocket.skin.glass.surface.resolveDaySurfaceCrystalStops
import com.lumi.agentpocket.skin.glass.surface.resolveExteriorDropShadowBands
import com.lumi.agentpocket.skin.glass.surface.resolveGlassChromeOpticalPreset
import com.lumi.agentpocket.skin.glass.surface.resolveGlassEdgeTransitionSpec
import com.lumi.agentpocket.skin.glass.surface.resolveGlassHazeSourceBacking
import com.lumi.agentpocket.skin.glass.surface.resolveGlassSheetOpticalSpec
import com.lumi.agentpocket.skin.glass.surface.resolveHazeInputScale
import com.lumi.agentpocket.skin.glass.surface.resolveHazeScrollFallbackTint
import com.lumi.agentpocket.skin.glass.surface.resolveLiveHazeDayTint
import com.lumi.agentpocket.skin.glass.surface.resolvePerimeterStripRects
import com.lumi.agentpocket.skin.glass.surface.resolveReducedDayGlassBevelBands
import com.lumi.agentpocket.skin.glass.surface.resolveSafeGlassBevelPx
import com.lumi.agentpocket.skin.glass.surface.resolveShellBackdropReplayOffset
import com.lumi.agentpocket.skin.glass.surface.resolveUnblurredChromeCrystalStops
import com.lumi.agentpocket.skin.glass.surface.resolveUnblurredDialogVeilStops
import com.lumi.agentpocket.skin.glass.surface.shouldAllocateGlassTouchLumen
import com.lumi.agentpocket.skin.glass.surface.shouldEmbedAnimatedParticlesInBackdropCapture
import com.lumi.agentpocket.skin.glass.surface.shouldEnableLiveHazeBackdrop
import com.lumi.agentpocket.skin.glass.surface.shouldObserveGlassScrollMotionGate
import com.lumi.agentpocket.skin.glass.surface.shouldSplitKyantStaticSkyAndContent
import com.lumi.agentpocket.skin.glass.surface.shouldSuspendLiveHazeDuringScroll
import com.lumi.agentpocket.skin.glass.surface.shouldUseKyantOpticalBackdrop
import com.lumi.agentpocket.skin.glass.surface.shouldUseScrollingSurfaceWallpaperLens
import com.lumi.agentpocket.skin.glass.surface.unblurredModalVeilAlpha
import com.lumi.agentpocket.ui.contract.host.UiSkinDiagnosticHook
import com.lumi.agentpocket.ui.contract.host.UiSkinDiagnostics
import com.lumi.agentpocket.ui.contract.registry.UiSkinRegistry
import com.lumi.agentpocket.ui.contract.render.UiRenderTier
import com.lumi.agentpocket.ui.contract.render.resolveUiRenderPolicy
import com.lumi.agentpocket.ui.contract.sheet.UiBottomSheetSpec
import com.lumi.agentpocket.ui.contract.sheet.UiSheetPreset
import com.lumi.agentpocket.ui.contract.tokens.QuotaLayoutMode
import androidx.compose.ui.graphics.compositeOver
import dev.chrisbanes.haze.HazeTint
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassSkinPluginTest {
    @Test
    fun api31UsesAnalyticRoundedAndCircleShapesWhileApi33UsesContinuousSquircle() {
        val api31 = resolveGlassUiSkinTokens(night = false, palette = "mint", sdkInt = 31)
        assertTrue(api31.shapes.island is RoundedCornerShape)
        assertTrue(api31.shapes.card is RoundedCornerShape)
        assertTrue(api31.shapes.dialog is RoundedCornerShape)
        assertTrue(api31.shapes.input is RoundedCornerShape)
        assertEquals(CircleShape, api31.shapes.control)
        assertEquals(CircleShape, api31.shapes.chip)
        assertEquals(CircleShape, api31.shapes.badge)

        val api33 = resolveGlassUiSkinTokens(night = false, palette = "mint", sdkInt = 33)
        assertTrue(api33.shapes.island is ContinuousRoundedRectangle)
        assertTrue(api33.shapes.card is ContinuousRoundedRectangle)
        assertTrue(api33.shapes.dialog is ContinuousRoundedRectangle)
        assertTrue(api33.shapes.input is ContinuousRoundedRectangle)
        assertEquals(CircleShape, api33.shapes.control)
        assertEquals(ContinuousCapsule, api33.shapes.chip)
        assertEquals(ContinuousCapsule, api33.shapes.badge)
    }

    @Test
    fun registersIntoUiSkinRegistryAndResolvesLiquidGlassPlugin() {
        GlassSkinManifest.register()
        assertTrue(UiSkinRegistry.isRegistered(GlassSkinManifest.SKIN_ID))
        assertSame(GlassSkinPlugin, UiSkinRegistry.resolve("liquid_glass"))
        assertSame(GlassUiSurfaceProvider, UiSkinRegistry.resolveProvider("liquid_glass"))
        assertTrue(GlassUiSurfaceProvider.supportsLiveBackdrop)
        val tokens = GlassUiSurfaceProvider.resolveTokens(night = false, palette = "mint")
        assertEquals("liquid_glass", tokens.skinId)
        assertTrue(tokens.capabilities.floatingChrome)
        assertTrue(tokens.capabilities.supportsLiveBackdrop)
        assertFalse(tokens.capabilities.showEditorialDateDividers)
        assertEquals(QuotaLayoutMode.BENTO_RINGS, tokens.capabilities.quotaLayout)
    }

    @Test
    fun glassSkinManifestDeclaresIndependentDayAndNightPalettes() {
        val meta = GlassSkinManifest.meta
        assertTrue(meta.supportsDayMode)
        assertTrue(meta.supportsNightMode)
        assertTrue(meta.supportsMode(night = false))
        assertTrue(meta.supportsMode(night = true))
        assertTrue(meta.supportsPaletteSwitching(night = false))
        assertTrue(meta.supportsPaletteSwitching(night = true))
        assertEquals(meta.dayPalettes, meta.palettesFor(night = false))
        assertEquals(meta.nightPalettes, meta.palettesFor(night = true))
        assertTrue(meta.dayPalettes.size >= 3)
        assertTrue(meta.nightPalettes.size >= 3)
    }

    @Test
    fun glassModuleOwnsRealSheetOpticsChromePresetsSnowglobeAndDiagnosticsHook() {
        val dayTokens = GlassUiSurfaceProvider.resolveTokens(night = false, palette = "mint")
        val nightTokens = GlassUiSurfaceProvider.resolveTokens(night = true, palette = "mint")

        val lightAction = GlassUiSurfaceProvider.resolveSheetChromeSpec(
            dayTokens,
            UiBottomSheetSpec(preset = UiSheetPreset.LIGHT_ACTION),
        )
        assertEquals(0.18f, lightAction.maxScrimAlpha, 0.001f)
        assertTrue(lightAction.preferOverlayPortal)
        assertTrue(lightAction.supportsPadFloatingCard)
        assertEquals(28.dp, lightAction.defaultTopCorner)

        val denseNight = GlassUiSurfaceProvider.resolveSheetChromeSpec(
            nightTokens,
            UiBottomSheetSpec(preset = UiSheetPreset.DENSE_READER),
        )
        assertEquals(
            resolveGlassSheetOpticalSpec(GlassSheetPreset.DENSE_READER, night = true, palette = "mint").scrimMaxAlpha,
            denseNight.maxScrimAlpha,
            0.001f,
        )

        val chromePreset = resolveGlassChromeOpticalPreset(
            level = UnifiedGlassLevel.CHROME,
            night = false,
            overTextOverlay = true,
        )
        assertTrue(chromePreset.chromaticAberration)
        assertTrue(chromePreset.depthEffect)
        assertTrue(chromePreset.blurDp in 4.5f..8.0f)
        assertTrue(chromePreset.lensAmountDp >= 28f)

        val snowNight = resolveSnowglobeSnowProfile(nightMode = true)
        assertTrue(snowNight.flakeCount > 0)
        assertTrue(snowNight.fairyLightCount > 0)

        val hits = mutableListOf<String>()
        val prevHook = UiSkinDiagnostics.hook
        try {
            UiSkinDiagnostics.hook = UiSkinDiagnosticHook { hits.add(it) }
            Modifier.chatBubbleGlass(CircleShape, night = false, isUser = false, accent = Color.Blue)
            assertEquals(listOf("chatBubbleGlass"), hits)
        } finally {
            UiSkinDiagnostics.hook = prevHook
        }
    }

    @Test
    fun dialogGlassSheetVeilStopsPreserveActivePaletteTintAndUnblurredDensityGuard() {
        val mintSpec = resolveGlassSheetOpticalSpec(GlassSheetPreset.DENSE_READER, night = false, palette = "mint")
        val skySpec = resolveGlassSheetOpticalSpec(GlassSheetPreset.DENSE_READER, night = false, palette = "sky")
        val creamSpec = resolveGlassSheetOpticalSpec(GlassSheetPreset.DENSE_READER, night = false, palette = "cream")

        val mintBlurred = resolveBlurredDialogVeilStops(spec = mintSpec)
        val skyBlurred = resolveBlurredDialogVeilStops(spec = skySpec)
        val creamBlurred = resolveBlurredDialogVeilStops(spec = creamSpec)

        // Must carry active palette tint (never hardcoded pure Color.White).
        assertFalse(mintBlurred.first.copy(alpha = 1f) == Color.White)
        assertFalse(mintBlurred.first.copy(alpha = 1f) == skyBlurred.first.copy(alpha = 1f))
        assertFalse(skyBlurred.first.copy(alpha = 1f) == creamBlurred.first.copy(alpha = 1f))
        assertEquals(mintSpec.veilTopAlpha, mintBlurred.first.alpha, 0.005f)
        assertEquals(mintSpec.veilMidAlpha, mintBlurred.second.alpha, 0.005f)
        assertEquals(mintSpec.veilBottomAlpha, mintBlurred.third.alpha, 0.005f)

        // Unblurred fallback keeps active palette tint while strictly preserving anti-bleed density.
        val mintUnblurred = resolveUnblurredDialogVeilStops(night = false, spec = mintSpec)
        val expectedDayUnblurred = unblurredModalVeilAlpha(night = false)
        assertEquals(mintSpec.veilTop.copy(alpha = 1f), mintUnblurred.first.copy(alpha = 1f))
        assertEquals(expectedDayUnblurred.first, mintUnblurred.first.alpha, 0.005f)
        assertEquals(expectedDayUnblurred.second, mintUnblurred.second.alpha, 0.005f)
        assertEquals(expectedDayUnblurred.third, mintUnblurred.third.alpha, 0.005f)

        val nightSpec = resolveGlassSheetOpticalSpec(GlassSheetPreset.DENSE_READER, night = true, palette = "snowglobe")
        val nightUnblurred = resolveUnblurredDialogVeilStops(night = true, spec = nightSpec)
        val expectedNightUnblurred = unblurredModalVeilAlpha(night = true)
        assertEquals(nightSpec.veilTop.copy(alpha = 1f), nightUnblurred.first.copy(alpha = 1f))
        assertEquals(expectedNightUnblurred.first, nightUnblurred.first.alpha, 0.005f)
    }

    @Test
    fun modalLiveThemeOverridesUpdateSheetOpticsWhileKeepingUnblurredDensityGuard() {
        try {
            val customTop = Color(0xFF1A2B3C)
            val customMid = Color(0xFF223344)
            val customBot = Color(0xFF102030)
            GlassLiveOverrides.update(
                GlassLiveThemeBundle(
                    revision = "test-modal-live",
                    palettes = mapOf(
                        "mint" to GlassLivePaletteOverride(
                            id = "mint",
                            day = GlassLiveModeOverride(
                                sheetTop = customTop,
                                sheetMid = customMid,
                                sheetBottom = customBot,
                                modalAlphaTop = 0.61f,
                                modalAlphaMid = 0.53f,
                                modalAlphaBot = 0.59f,
                                modalBlurDp = 19f,
                                sheetTopSheenAlpha = 0.34f,
                                sheetRimHighlightAlpha = 0.82f,
                            ),
                        ),
                    ),
                ),
            )
            val spec = resolveGlassSheetOpticalSpec(GlassSheetPreset.DENSE_READER, night = false, palette = "mint")
            assertEquals(19f, spec.blurRadiusDp, 0.01f)
            assertEquals(19f, spec.dialogBlurBehindDp, 0.01f)
            assertEquals(0.61f, spec.veilTopAlpha, 0.005f)
            assertEquals(0.53f, spec.veilMidAlpha, 0.005f)
            assertEquals(0.59f, spec.veilBottomAlpha, 0.005f)
            assertEquals(customTop.copy(alpha = 1f), spec.veilTop.copy(alpha = 1f))
            assertEquals(customMid.copy(alpha = 1f), spec.veilMid.copy(alpha = 1f))
            assertEquals(customBot.copy(alpha = 1f), spec.veilBottom.copy(alpha = 1f))
            assertEquals(0.34f, spec.topSheenAlpha, 0.005f)
            assertEquals(0.82f, spec.rimHighlightAlpha, 0.005f)

            // Unblurred fallback MUST still honor the ISS-390 opaque-legibility floor.
            val unblurred = resolveUnblurredDialogVeilStops(night = false, spec = spec)
            val floor = unblurredModalVeilAlpha(night = false)
            assertEquals(floor.first, unblurred.first.alpha, 0.005f)
            assertEquals(floor.second, unblurred.second.alpha, 0.005f)
            assertEquals(floor.third, unblurred.third.alpha, 0.005f)
        } finally {
            GlassLiveOverrides.reset()
        }
    }

    @Test
    fun hazeSourceBackingGuaranteesOpaqueBackdropAcrossPhoneAndTabletShellHosts() {
        // Phone / standalone screen owns its backdrop directly inside hazeSource.
        assertEquals(
            GlassHazeSourceBackingMode.EMBED_SCREEN_BACKDROP,
            resolveGlassHazeSourceBacking(
                hazeEnabled = true,
                provideScreenBackdrop = true,
                backdropProvidedByShell = false,
                hasShellBackdropLayer = false,
            ),
        )
        // Tablet PadHomeDashboard & UnifiedChatScreen (shell hoisted ScreenBackdrop) replay the shared root layer.
        assertEquals(
            GlassHazeSourceBackingMode.REPLAY_SHELL_BACKDROP_LAYER,
            resolveGlassHazeSourceBacking(
                hazeEnabled = true,
                provideScreenBackdrop = true,
                backdropProvidedByShell = true,
                hasShellBackdropLayer = true,
            ),
        )
        // Tablet modal ViewportBackdropHost (provideScreenBackdrop = false) also replays the shared root layer.
        assertEquals(
            GlassHazeSourceBackingMode.REPLAY_SHELL_BACKDROP_LAYER,
            resolveGlassHazeSourceBacking(
                hazeEnabled = true,
                provideScreenBackdrop = false,
                backdropProvidedByShell = true,
                hasShellBackdropLayer = true,
            ),
        )
        // Defensive fallback if haze is active without an enclosing shell backdrop layer.
        assertEquals(
            GlassHazeSourceBackingMode.FALLBACK_PALETTE_GRADIENT,
            resolveGlassHazeSourceBacking(
                hazeEnabled = true,
                provideScreenBackdrop = false,
                backdropProvidedByShell = false,
                hasShellBackdropLayer = false,
            ),
        )
        // Disabled haze on shell-hosted pane avoids redundant background draws.
        assertEquals(
            GlassHazeSourceBackingMode.NONE,
            resolveGlassHazeSourceBacking(
                hazeEnabled = false,
                provideScreenBackdrop = false,
                backdropProvidedByShell = true,
                hasShellBackdropLayer = true,
            ),
        )
        // Split-pane replay offset aligns right pane pixels seamlessly to continuous shell backdrop.
        val rightPaneShift = resolveShellBackdropReplayOffset(
            shellRootOrigin = androidx.compose.ui.geometry.Offset(0f, 0f),
            hostRootOrigin = androidx.compose.ui.geometry.Offset(1280f, 84f),
        )
        assertEquals(-1280f, rightPaneShift.x, 0.001f)
        assertEquals(-84f, rightPaneShift.y, 0.001f)
    }

    @Test
    fun hazeInputScaleUsesQuarterScaleOnTabletsAndApiBelow33AndHalfScaleOnApi33PlusPhones() {
        assertEquals(0.25f, PocketHazeDefaults.TABLET_SAFE_INPUT_SCALE, 0.0001f)
        assertEquals(0.50f, PocketHazeDefaults.THERMAL_SAFE_INPUT_SCALE, 0.0001f)

        // API 31/32 tablets and phones both drop to 0.25f (4x fewer pixels than 0.5f)
        assertEquals(0.25f, resolveHazeInputScale(isTablet = true, sdkInt = 31), 0.0001f)
        assertEquals(0.25f, resolveHazeInputScale(isTablet = true, sdkInt = 32), 0.0001f)
        assertEquals(0.25f, resolveHazeInputScale(isTablet = false, sdkInt = 31), 0.0001f)
        assertEquals(0.25f, resolveHazeInputScale(isTablet = false, sdkInt = 32), 0.0001f)

        // API 33+ tablets also stay at 0.25f due to high 4MP+ canvas area
        assertEquals(0.25f, resolveHazeInputScale(isTablet = true, sdkInt = 33), 0.0001f)
        assertEquals(0.25f, resolveHazeInputScale(isTablet = true, sdkInt = 35), 0.0001f)

        // API 33+ phones keep 0.5f thermal-safe crispness
        assertEquals(0.50f, resolveHazeInputScale(isTablet = false, sdkInt = 33), 0.0001f)
        assertEquals(0.50f, resolveHazeInputScale(isTablet = false, sdkInt = 35), 0.0001f)
    }

    @Test
    fun reducedDayGlassBevelBandsHalvesStrokesOnTabletsAndApiBelow33() {
        assertTrue(resolveReducedDayGlassBevelBands(isTablet = true, sdkInt = 31))
        assertTrue(resolveReducedDayGlassBevelBands(isTablet = true, sdkInt = 33))
        assertTrue(resolveReducedDayGlassBevelBands(isTablet = true, sdkInt = 35))
        assertTrue(resolveReducedDayGlassBevelBands(isTablet = false, sdkInt = 31))
        assertTrue(resolveReducedDayGlassBevelBands(isTablet = false, sdkInt = 32))
        assertFalse(resolveReducedDayGlassBevelBands(isTablet = false, sdkInt = 33))
        assertFalse(resolveReducedDayGlassBevelBands(isTablet = false, sdkInt = 35))
    }

    @Test
    fun hardwareExteriorDropShadowBandsStayStrictlyOutsideShapeAndRespectDirectionalLighting() {
        assertTrue(resolveExteriorDropShadowBands(blurPx = 0f, offsetYPx = 6f, baseAlpha = 0.45f).isEmpty())
        assertTrue(resolveExteriorDropShadowBands(blurPx = 20f, offsetYPx = 6f, baseAlpha = 0.002f).isEmpty())

        val cases = listOf(
            Triple(20f, 6f, 0.12f),  // Day CHROME
            Triple(20f, 6f, 0.45f),  // Night CHROME
            Triple(36f, 12f, 0.12f), // Day MODAL
            Triple(36f, 12f, 0.45f), // Night MODAL
            Triple(8f, 24f, 0.30f),  // Extreme offsetY clamp safety
        )
        for ((blurPx, offsetYPx, baseAlpha) in cases) {
            val bands = resolveExteriorDropShadowBands(blurPx = blurPx, offsetYPx = offsetYPx, baseAlpha = baseAlpha)
            assertTrue("Expected non-empty bands for blur=$blurPx", bands.size >= 4)
            var prevSideOuter = 0f
            var prevBottomOuter = 0f
            var transmittance = 1f
            for ((index, band) in bands.withIndex()) {
                assertTrue(
                    "Band $index side inner edge must stay strictly exterior (>= 0)",
                    band.sideInnerClearancePx >= -0.001f,
                )
                assertTrue(
                    "Band $index bottom inner edge must stay strictly exterior (>= 0)",
                    band.bottomInnerClearancePx >= -0.001f,
                )
                assertTrue("Band $index side outer reach must expand monotonically", band.sideOuterReachPx > prevSideOuter)
                assertTrue("Band $index bottom outer reach must expand monotonically", band.bottomOuterReachPx > prevBottomOuter)
                if (index > 0) {
                    assertTrue(
                        "Band $index must overlap previous band on bottom with zero seam gap",
                        band.bottomInnerClearancePx <= prevBottomOuter,
                    )
                }
                assertTrue(
                    "Positive offsetY must bias shadow brighter at bottom than top",
                    band.bottomAlpha > band.topAlpha,
                )
                transmittance *= (1f - band.bottomAlpha)
                prevSideOuter = band.sideOuterReachPx
                prevBottomOuter = band.bottomOuterReachPx
            }
            val cumulativeBottomAlpha = 1f - transmittance
            assertTrue(
                "Cumulative bottom shadow alpha ($cumulativeBottomAlpha) should stay soft and proportional to $baseAlpha",
                cumulativeBottomAlpha in (baseAlpha * 0.45f)..(baseAlpha * 0.80f),
            )
        }

        // Zero vertical offset produces symmetric ambient elevation (topAlpha == bottomAlpha, bottomExtraPx == 0)
        val symmetric = resolveExteriorDropShadowBands(blurPx = 20f, offsetYPx = 0f, baseAlpha = 0.25f)
        for (band in symmetric) {
            assertEquals(0f, band.bottomExtraPx, 0.0001f)
            assertEquals(band.bottomAlpha, band.topAlpha, 0.0001f)
        }

        // Modifier short-circuits cleanly on zero blur or transparent alpha and attaches draw node otherwise.
        val base = Modifier
        assertSame(base, base.exteriorDropShadow(RoundedCornerShape(20.dp), 0.dp, 3.dp, Color.Black.copy(alpha = 0.4f)))
        assertSame(base, base.exteriorDropShadow(RoundedCornerShape(20.dp), 10.dp, 3.dp, Color.Transparent))
        assertNotSame(base, base.exteriorDropShadow(RoundedCornerShape(20.dp), 10.dp, 3.dp, Color.Black.copy(alpha = 0.4f)))
    }

    @Test
    fun offscreenChromeContentFadeSkipsApiBelow33AndTabletsWhilePreservingApi33PlusPhones() {
        assertFalse(shouldUseOffscreenChromeContentFade(sdkInt = 30, isTablet = false))
        assertFalse(shouldUseOffscreenChromeContentFade(sdkInt = 31, isTablet = false))
        assertFalse(shouldUseOffscreenChromeContentFade(sdkInt = 31, isTablet = true))
        assertFalse(shouldUseOffscreenChromeContentFade(sdkInt = 32, isTablet = false))
        assertFalse(shouldUseOffscreenChromeContentFade(sdkInt = 32, isTablet = true))
        assertFalse(shouldUseOffscreenChromeContentFade(sdkInt = 33, isTablet = true))
        assertFalse(shouldUseOffscreenChromeContentFade(sdkInt = 35, isTablet = true))

        assertTrue(shouldUseOffscreenChromeContentFade(sdkInt = 33, isTablet = false))
        assertTrue(shouldUseOffscreenChromeContentFade(sdkInt = 34, isTablet = false))
        assertTrue(shouldUseOffscreenChromeContentFade(sdkInt = 35, isTablet = false))

        // On JVM (SDK_INT = 0 < 33), GlassUiSurfaceProvider.chromeContentFadeMask must bypass Offscreen FBO.
        val base = Modifier
        val masked = with(GlassUiSurfaceProvider) {
            base.chromeContentFadeMask(
                statusTopDp = 28.dp,
                topEnabled = true,
                navBottomDp = 16.dp,
                bottomEnabled = true,
                topChromeHeightPx = { 200 },
                bottomChromeHeightPx = { 220 },
            )
        }
        assertSame(base, masked)
    }

    @Test
    fun snowglobeFpsCapsTo20FpsOnTabletsAndApiBelow33WithoutRaisingLowerOverrides() {
        assertEquals(SNOWGLOBE_TABLET_API31_MAX_FPS, resolveSnowglobeTargetFps(SNOWGLOBE_DEFAULT_FPS, isTablet = true, sdkInt = 31))
        assertEquals(SNOWGLOBE_TABLET_API31_MAX_FPS, resolveSnowglobeTargetFps(60, isTablet = true, sdkInt = 35))
        assertEquals(SNOWGLOBE_TABLET_API31_MAX_FPS, resolveSnowglobeTargetFps(30, isTablet = false, sdkInt = 31))
        assertEquals(SNOWGLOBE_TABLET_API31_MAX_FPS, resolveSnowglobeTargetFps(30, isTablet = false, sdkInt = 32))
        assertEquals(12, resolveSnowglobeTargetFps(12, isTablet = true, sdkInt = 31))
        assertEquals(30, resolveSnowglobeTargetFps(30, isTablet = false, sdkInt = 33))
        assertEquals(60, resolveSnowglobeTargetFps(60, isTablet = false, sdkInt = 35))

        val api31TabletProfile = resolveEffectiveSnowProfile(
            nightMode = true,
            liveMode = null,
            isTablet = true,
            sdkInt = 31,
        )
        assertEquals(SNOWGLOBE_TABLET_API31_FRAME_STEP_NANOS, api31TabletProfile.frameStepNanos)

        val api35PhoneProfile = resolveEffectiveSnowProfile(
            nightMode = true,
            liveMode = null,
            isTablet = false,
            sdkInt = 35,
        )
        assertEquals(33_333_333L, api35PhoneProfile.frameStepNanos)
    }

    @Test
    fun scrollHazeSuspensionActivatesOnTabletsAndApiBelow33WhilePreservingApi33PlusPhones() {
        // MatePad 11 (API 31 tablet) & API 31/32 phones suspend per-frame RenderEffect blur during scroll (ISS-356)
        assertTrue(shouldSuspendLiveHazeDuringScroll(isTablet = true, sdkInt = 31))
        assertTrue(shouldSuspendLiveHazeDuringScroll(isTablet = true, sdkInt = 32))
        assertTrue(shouldSuspendLiveHazeDuringScroll(isTablet = false, sdkInt = 31))
        assertTrue(shouldSuspendLiveHazeDuringScroll(isTablet = false, sdkInt = 32))
        // High-res API 33+ tablets also suspend during active fling
        assertTrue(shouldSuspendLiveHazeDuringScroll(isTablet = true, sdkInt = 33))
        assertTrue(shouldSuspendLiveHazeDuringScroll(isTablet = true, sdkInt = 35))
        // API 33+ phones keep continuous live blur during scroll
        assertFalse(shouldSuspendLiveHazeDuringScroll(isTablet = false, sdkInt = 33))
        assertFalse(shouldSuspendLiveHazeDuringScroll(isTablet = false, sdkInt = 35))
    }

    @Test
    fun scrollBlurStateMachineHandlesFlingDebouncedSettleAndInterruptedResumeWithoutThrash() {
        val sm = HazeScrollBlurStateMachine()
        assertFalse(sm.isScrolling)
        assertFalse(sm.blurSuspended)
        assertEquals(HazeScrollTransitionAction.NONE, sm.onScrollChanged(false))

        // First scroll start suspends blur immediately
        assertEquals(HazeScrollTransitionAction.SUSPEND_BLUR, sm.onScrollChanged(true))
        assertTrue(sm.isScrolling)
        assertTrue(sm.blurSuspended)

        // Repeated active-scroll callbacks produce zero redundant churn
        assertEquals(HazeScrollTransitionAction.NONE, sm.onScrollChanged(true))
        assertEquals(HazeScrollTransitionAction.NONE, sm.onScrollChanged(true))

        // Scroll stops -> schedules settle debounce while keeping blur suspended
        assertEquals(HazeScrollTransitionAction.SCHEDULE_RESUME_BLUR, sm.onScrollChanged(false))
        assertFalse(sm.isScrolling)
        assertTrue(sm.blurSuspended)
        assertEquals(HazeScrollTransitionAction.NONE, sm.onScrollChanged(false))

        // Chained fling starts BEFORE settle timer fires -> cancels resume, stale timer must NOT restore blur
        assertEquals(HazeScrollTransitionAction.SUSPEND_BLUR, sm.onScrollChanged(true))
        assertTrue(sm.isScrolling)
        assertTrue(sm.blurSuspended)
        assertFalse(sm.onSettleTimerFired())
        assertTrue(sm.blurSuspended)

        // Final settle -> debounce timer fires -> blur cleanly restores
        assertEquals(HazeScrollTransitionAction.SCHEDULE_RESUME_BLUR, sm.onScrollChanged(false))
        assertTrue(sm.onSettleTimerFired())
        assertFalse(sm.blurSuspended)
        assertFalse(sm.onSettleTimerFired())
    }

    @Test
    fun scrollMotionGateRefcountsMultiPaneScrollingAndClampsUnderflow() {
        GlassScrollMotionGate.reset()
        try {
            assertFalse(GlassScrollMotionGate.isScrolling)
            assertEquals(0, GlassScrollMotionGate.activeCount())

            // Primary and secondary split panes scroll concurrently
            assertEquals(1, GlassScrollMotionGate.beginScroll())
            assertTrue(GlassScrollMotionGate.isScrolling)
            assertEquals(2, GlassScrollMotionGate.beginScroll())
            assertTrue(GlassScrollMotionGate.isScrolling)

            // Primary settles while secondary is still flinging -> backdrop stays paused
            assertEquals(1, GlassScrollMotionGate.endScroll())
            assertTrue(GlassScrollMotionGate.isScrolling)

            // Both panes settled -> resumes cleanly
            assertEquals(0, GlassScrollMotionGate.endScroll())
            assertFalse(GlassScrollMotionGate.isScrolling)

            // Extra endScroll never goes negative
            assertEquals(0, GlassScrollMotionGate.endScroll())
            assertFalse(GlassScrollMotionGate.isScrolling)
        } finally {
            GlassScrollMotionGate.reset()
        }
    }

    @Test
    fun bubbleTouchLumenAllocationGateSkipsApiBelow33LightweightAndPaper() {
        // MatePad 11 API 31 (both LIGHTWEIGHT_FROST and forced FULL_OPTICAL) skips per-bubble touch lumen churn
        assertFalse(shouldAllocateGlassTouchLumen(enabled = true, paper = false, sdkInt = 31, fullOpticalBackdrop = false))
        assertFalse(shouldAllocateGlassTouchLumen(enabled = true, paper = false, sdkInt = 31, fullOpticalBackdrop = true))
        assertFalse(shouldAllocateGlassTouchLumen(enabled = true, paper = false, sdkInt = 32, fullOpticalBackdrop = true))
        // API 33+ tablet in BALANCED (LIGHTWEIGHT_FROST) skips allocation; API 33+ phone FULL_OPTICAL keeps lumen
        assertFalse(shouldAllocateGlassTouchLumen(enabled = true, paper = false, sdkInt = 35, fullOpticalBackdrop = false))
        assertTrue(shouldAllocateGlassTouchLumen(enabled = true, paper = false, sdkInt = 33, fullOpticalBackdrop = true))
        assertTrue(shouldAllocateGlassTouchLumen(enabled = true, paper = false, sdkInt = 35, fullOpticalBackdrop = true))
        // Disabled or Paper ALWAYS false
        assertFalse(shouldAllocateGlassTouchLumen(enabled = false, paper = false, sdkInt = 35, fullOpticalBackdrop = true))
        assertFalse(shouldAllocateGlassTouchLumen(enabled = true, paper = true, sdkInt = 35, fullOpticalBackdrop = true))
    }

    @Test
    fun liveHazeBackdropGateKeepsLightweightTiersAndPaperFreeOfLiveBlurWhileEnablingBalancedAndQuality() {
        // MatePad 11 API 31 Tablet across all 4 tiers (ISS-379 lightweight tier invariant)
        val padSmooth = resolveUiRenderPolicy(UiRenderTier.SMOOTH_FIRST, supportsLiveBackdrop = true, sdkInt = 31, smallestScreenWidthDp = 800)
        val padBattery = resolveUiRenderPolicy(UiRenderTier.BATTERY_SAVER, supportsLiveBackdrop = true, sdkInt = 31, smallestScreenWidthDp = 800)
        val padBalanced = resolveUiRenderPolicy(UiRenderTier.BALANCED, supportsLiveBackdrop = true, sdkInt = 31, smallestScreenWidthDp = 800)
        val padQuality = resolveUiRenderPolicy(UiRenderTier.QUALITY_FIRST, supportsLiveBackdrop = true, sdkInt = 31, smallestScreenWidthDp = 800)
        val padBalancedOff = resolveUiRenderPolicy(
            UiRenderTier.BALANCED,
            supportsLiveBackdrop = true,
            sdkInt = 31,
            smallestScreenWidthDp = 800,
            downsampledBackdropEnabled = false,
        )

        assertFalse(shouldEnableLiveHazeBackdrop(true, floatingChrome = true, supportsLiveBackdrop = true, renderPolicy = padSmooth, sdkInt = 31))
        assertFalse(shouldEnableLiveHazeBackdrop(true, floatingChrome = true, supportsLiveBackdrop = true, renderPolicy = padBattery, sdkInt = 31))
        assertFalse(shouldEnableLiveHazeBackdrop(true, floatingChrome = true, supportsLiveBackdrop = true, renderPolicy = padBalancedOff, sdkInt = 31))
        assertTrue(shouldEnableLiveHazeBackdrop(true, floatingChrome = true, supportsLiveBackdrop = true, renderPolicy = padBalanced, sdkInt = 31))
        assertTrue(shouldEnableLiveHazeBackdrop(true, floatingChrome = true, supportsLiveBackdrop = true, renderPolicy = padQuality, sdkInt = 31))

        // API 35 Phone: BALANCED & QUALITY_FIRST keep live blur, SMOOTH_FIRST stays free of live blur
        val phoneBalanced = resolveUiRenderPolicy(UiRenderTier.BALANCED, supportsLiveBackdrop = true, sdkInt = 35, smallestScreenWidthDp = 390)
        val phoneSmooth = resolveUiRenderPolicy(UiRenderTier.SMOOTH_FIRST, supportsLiveBackdrop = true, sdkInt = 35, smallestScreenWidthDp = 390)
        assertTrue(shouldEnableLiveHazeBackdrop(true, floatingChrome = true, supportsLiveBackdrop = true, renderPolicy = phoneBalanced, sdkInt = 35))
        assertFalse(shouldEnableLiveHazeBackdrop(true, floatingChrome = true, supportsLiveBackdrop = true, renderPolicy = phoneSmooth, sdkInt = 35))

        // Paper skin & API 30 NEVER enable live blur
        val paperPolicy = resolveUiRenderPolicy(UiRenderTier.QUALITY_FIRST, supportsLiveBackdrop = false, sdkInt = 35, smallestScreenWidthDp = 800)
        assertFalse(shouldEnableLiveHazeBackdrop(true, floatingChrome = false, supportsLiveBackdrop = false, renderPolicy = paperPolicy, sdkInt = 35))
        assertFalse(shouldEnableLiveHazeBackdrop(true, floatingChrome = true, supportsLiveBackdrop = true, renderPolicy = padQuality, sdkInt = 30))
    }

    @Test
    fun tabletShellHostedTopBarCrystalOpticsBleedWallpaperCleanlyInDayAndNightWithZeroWhiteSlab() {
        val dayPalettes = listOf("mint", "sky", "cream", "snowglobe", GlassSkinManifest.RIVER)
        val nightPalettes = listOf("mint", "sky", "cream", "snowglobe")

        // 1. Tablet backdropProvidedByShell = true routing contract across live vs lightweight tiers
        val padQuality = resolveUiRenderPolicy(UiRenderTier.QUALITY_FIRST, supportsLiveBackdrop = true, sdkInt = 31, smallestScreenWidthDp = 800)
        val padSmooth = resolveUiRenderPolicy(UiRenderTier.SMOOTH_FIRST, supportsLiveBackdrop = true, sdkInt = 31, smallestScreenWidthDp = 800)
        val liveHazeOn = shouldEnableLiveHazeBackdrop(true, floatingChrome = true, supportsLiveBackdrop = true, renderPolicy = padQuality, sdkInt = 31)
        val lightweightHazeOn = shouldEnableLiveHazeBackdrop(true, floatingChrome = true, supportsLiveBackdrop = true, renderPolicy = padSmooth, sdkInt = 31)
        assertTrue(liveHazeOn)
        assertFalse(lightweightHazeOn)
        assertEquals(
            GlassHazeSourceBackingMode.REPLAY_SHELL_BACKDROP_LAYER,
            resolveGlassHazeSourceBacking(
                hazeEnabled = liveHazeOn,
                provideScreenBackdrop = true,
                backdropProvidedByShell = true,
                hasShellBackdropLayer = true,
            ),
        )
        assertEquals(
            GlassHazeSourceBackingMode.FALLBACK_PALETTE_GRADIENT,
            resolveGlassHazeSourceBacking(
                hazeEnabled = liveHazeOn,
                provideScreenBackdrop = true,
                backdropProvidedByShell = true,
                hasShellBackdropLayer = false,
            ),
        )
        assertEquals(
            GlassHazeSourceBackingMode.NONE,
            resolveGlassHazeSourceBacking(
                hazeEnabled = lightweightHazeOn,
                provideScreenBackdrop = true,
                backdropProvidedByShell = true,
                hasShellBackdropLayer = false,
            ),
        )

        // 2. Day mode (all palettes): unblurred CHROME pills (PadHomeCommandBar overTextOverlay=true & bars)
        //    and scroll-suspended Haze fallbackTint MUST stay palette-harmonized & translucent (never opaque Color.White)
        //    while maintaining WCAG AAA (>= 7.0:1) contrast over worst-case pure black text underneath.
        val dayMidRgbByPalette = mutableMapOf<String, Color>()
        for (palette in dayPalettes) {
            val recipe = GlassMaterialSource.resolve(night = false, palette = palette)
            val inkPrimary = resolveGlassUiSkinTokens(night = false, palette = palette, sdkInt = 31).colors.inkPrimary
            for (overText in listOf(false, true)) {
                val stops = resolveUnblurredChromeCrystalStops(
                    night = false,
                    palette = palette,
                    overTextOverlay = overText,
                )
                assertTrue("Day $palette top must stay translucent (< 0.85), got ${stops.top.alpha}", stops.top.alpha <= 0.84f)
                assertTrue("Day $palette mid must let >= 24% wallpaper bleed through, got ${stops.mid.alpha}", stops.mid.alpha <= 0.76f)
                assertTrue("Day $palette bottom must stay translucent (< 0.84), got ${stops.bottom.alpha}", stops.bottom.alpha <= 0.82f)
                assertNotEquals("Day $palette mid must carry wallpaper hue, never raw Color.White", Color.White, stops.mid.copy(alpha = 1f))
                val worstCaseBg = stops.mid.compositeOver(Color.Black)
                val ratio = wcagContrastRatio(inkPrimary, worstCaseBg)
                assertTrue("Day $palette overText=$overText WCAG contrast ($ratio) must be >= 7.0", ratio >= 7.0)

                val fallbackTint = resolveHazeScrollFallbackTint(
                    night = false,
                    bodyMid = recipe.bodyMid,
                    backdropMid = recipe.backdropBaseMid,
                    overTextOverlay = overText,
                    isModal = false,
                )
                val style = PocketHazeDefaults.resolveStyle(
                    night = false,
                    backgroundColor = Color.Transparent,
                    tintColor = Color.White.copy(alpha = 0.14f),
                    blurRadiusDp = 15.5.dp,
                    fallbackTint = fallbackTint,
                )
                assertEquals(Color.Transparent, style.backgroundColor)
                assertEquals(HazeTint(fallbackTint), style.fallbackTint)
                assertNotEquals("Day $palette scroll fallbackTint must not be raw Color.White", Color.White, fallbackTint.copy(alpha = 1f))
                assertTrue("Day $palette scroll fallbackTint must remain translucent (< 0.82)", fallbackTint.alpha <= 0.80f)
                val scrollWorstBg = fallbackTint.compositeOver(Color.Black)
                val scrollRatio = wcagContrastRatio(inkPrimary, scrollWorstBg)
                assertTrue("Day $palette scroll fallback WCAG contrast ($scrollRatio) must be >= 7.0", scrollRatio >= 7.0)
            }
            dayMidRgbByPalette[palette] = resolveUnblurredChromeCrystalStops(
                night = false,
                palette = palette,
                overTextOverlay = true,
            ).mid.copy(alpha = 1f)
        }
        assertNotEquals(dayMidRgbByPalette["mint"], dayMidRgbByPalette["sky"])
        assertNotEquals(dayMidRgbByPalette["sky"], dayMidRgbByPalette["cream"])
        assertNotEquals(dayMidRgbByPalette["mint"], dayMidRgbByPalette["cream"])

        // 3. Night mode (all palettes): translucent obsidian crystal pills with WCAG AAA (>= 7.0:1) over worst-case white
        for (palette in nightPalettes) {
            val recipe = GlassMaterialSource.resolve(night = true, palette = palette)
            val inkPrimary = resolveGlassUiSkinTokens(night = true, palette = palette, sdkInt = 31).colors.inkPrimary
            for (overText in listOf(false, true)) {
                val stops = resolveUnblurredChromeCrystalStops(
                    night = true,
                    palette = palette,
                    overTextOverlay = overText,
                )
                assertTrue("Night $palette top must stay translucent (< 0.86)", stops.top.alpha <= 0.85f)
                assertTrue("Night $palette mid must let >= 18% wallpaper bleed through", stops.mid.alpha <= 0.82f)
                val worstCaseBg = stops.mid.compositeOver(Color.White)
                val ratio = wcagContrastRatio(inkPrimary, worstCaseBg)
                assertTrue("Night $palette overText=$overText WCAG contrast ($ratio) must be >= 7.0", ratio >= 7.0)

                val fallbackTint = resolveHazeScrollFallbackTint(
                    night = true,
                    bodyMid = recipe.bodyMid,
                    backdropMid = recipe.backdropBaseMid,
                    overTextOverlay = overText,
                    isModal = false,
                )
                val style = PocketHazeDefaults.resolveStyle(
                    night = true,
                    backgroundColor = Color.Transparent,
                    tintColor = recipe.bodyMid.copy(alpha = 0.24f),
                    blurRadiusDp = 15.dp,
                    fallbackTint = fallbackTint,
                )
                assertEquals(Color.Transparent, style.backgroundColor)
                assertEquals(HazeTint(fallbackTint), style.fallbackTint)
                val scrollWorstBg = fallbackTint.compositeOver(Color.White)
                val scrollRatio = wcagContrastRatio(inkPrimary, scrollWorstBg)
                assertTrue("Night $palette scroll fallback WCAG contrast ($scrollRatio) must be >= 7.0", scrollRatio >= 7.0)
            }
        }

        // 4. MODAL anti-bleed guard remains strictly >= 0.97f (ISS-390 untouched)
        assertTrue(unblurredModalVeilAlpha(night = false).second >= 0.985f)
        assertTrue(unblurredModalVeilAlpha(night = true).second >= 0.97f)

        // 5. Pure optical resolvers emit 0 diagnostic hits (Paper isolation invariant)
        val hits = mutableListOf<String>()
        val prevHook = UiSkinDiagnostics.hook
        try {
            UiSkinDiagnostics.hook = UiSkinDiagnosticHook { hits.add(it) }
            resolveUnblurredChromeCrystalStops(night = false, palette = "mint", overTextOverlay = true)
            resolveUnblurredChromeCrystalStops(night = true, palette = "sky", overTextOverlay = true)
            assertFalse(shouldAllocateGlassTouchLumen(enabled = true, paper = true, sdkInt = 35, fullOpticalBackdrop = true))
            assertTrue("Pure optical resolvers must emit 0 GlassProbe hits, got $hits", hits.isEmpty())
        } finally {
            UiSkinDiagnostics.hook = prevHook
        }
    }

    @Test
    fun unifiedGlassEdgeTransitionCoversAllLevelsWithoutDarkGrooveOrDoubleColorCard() {
        val dayPalettes = listOf("mint", "sky", "cream", "snowglobe", GlassSkinManifest.RIVER)

        // 1. Every level (SURFACE, CHROME, MODAL), Day & Night, live & unblurred, Phone & Tablet
        //    shares one smooth multi-band curved edge transition with continuous 360° rim wrap.
        for (level in UnifiedGlassLevel.entries) {
            for (night in listOf(false, true)) {
                for (hasLiveBlur in listOf(true, false)) {
                    for (emphasized in listOf(false, true)) {
                        val phoneSpec = resolveGlassEdgeTransitionSpec(
                            level = level,
                            night = night,
                            hasLiveBlur = hasLiveBlur,
                            emphasized = emphasized,
                            isTablet = false,
                            sdkInt = 35,
                        )
                        val tabletSpec = resolveGlassEdgeTransitionSpec(
                            level = level,
                            night = night,
                            hasLiveBlur = hasLiveBlur,
                            emphasized = emphasized,
                            isTablet = true,
                            sdkInt = 31,
                        )
                        assertTrue("$level/$night phone bevel must be >= 10dp", phoneSpec.bevelDp >= 10.0f)
                        assertTrue("$level/$night tablet bevel must be >= 10dp", tabletSpec.bevelDp >= 10.0f)
                        assertTrue("$level/$night API33+ phone must activate continuous AGSL SDF shader", phoneSpec.useContinuousAgslShader)
                        assertFalse("$level/$night API31 tablet must stay on lightweight non-AGSL fallback", tabletSpec.useContinuousAgslShader)
                        assertTrue("$level/$night phone must use >= 4 fallback bands", phoneSpec.cushionBands >= 4)
                        assertTrue("$level/$night tablet must use >= 2 fallback bands", tabletSpec.cushionBands >= 2)
                        assertTrue("$level/$night tablet must reduce overdraw vs phone", tabletSpec.cushionBands < phoneSpec.cushionBands)
                        assertTrue("$level/$night crystal bevel cushion must stay silky and translucent (0.08..0.20)", phoneSpec.cushionPeakAlpha in 0.08f..0.20f)
                        assertTrue("$level/$night directional Fresnel grazing floor must taper organically (0.03..0.10, never closed white box)", phoneSpec.rimMinGrazingFactor in 0.03f..0.10f)
                        assertTrue("$level/$night curvature shade must stay whisper-subtle (<= 0.05 Day, 0 Night)", if (night) phoneSpec.curvatureShadeAlpha == 0f else phoneSpec.curvatureShadeAlpha in 0.02f..0.05f)
                        assertEquals("$level/$night pure colorless crystal glass must NOT paint fixed pigment trenches", 0f, phoneSpec.chromaticDepth, 0.0001f)
                    }
                }
            }
        }

        // 1b. Optical backdrop routing: API 33+ Phones use real kyant-backdrop lens+colorControls;
        //     Tablets, API < 33, and disabled-backdrop tiers stay on Haze / lightweight fallback.
        assertTrue(shouldUseKyantOpticalBackdrop(liveBackdropEnabled = true, isTablet = false, sdkInt = 33))
        assertTrue(shouldUseKyantOpticalBackdrop(liveBackdropEnabled = true, isTablet = false, sdkInt = 35))
        assertFalse(shouldUseKyantOpticalBackdrop(liveBackdropEnabled = false, isTablet = false, sdkInt = 35))
        assertFalse(shouldUseKyantOpticalBackdrop(liveBackdropEnabled = true, isTablet = true, sdkInt = 35))
        assertFalse(shouldUseKyantOpticalBackdrop(liveBackdropEnabled = true, isTablet = true, sdkInt = 31))
        assertFalse(shouldUseKyantOpticalBackdrop(liveBackdropEnabled = true, isTablet = false, sdkInt = 31))
        assertFalse(shouldUseKyantOpticalBackdrop(liveBackdropEnabled = true, isTablet = false, sdkInt = 32))

        // 2. Daylight Beer-Lambert edge hue stays jewel-saturated & deeper than its source accent
        //    (preventing flat-color-to-white cliffs while staying richly colored, never dead black).
        for (palette in dayPalettes) {
            val accent = GlassMaterialSource.resolve(night = false, palette = palette).accent
            val edge = resolveDayGlassEdgeColor(accent)
            val luma = relativeLuminance(edge)
            assertTrue("Day $palette Beer-Lambert edge luminance ($luma) must stay richly translucent (0.04..0.25)", luma in 0.04..0.25)
            assertTrue("Day $palette Beer-Lambert edge must deepen vs source accent", luma < relativeLuminance(accent))
            if (palette == "mint") {
                assertTrue("Mint edge must preserve green-dominant hue", edge.green > edge.red && edge.green > edge.blue)
            } else if (palette == "sky" || palette == GlassSkinManifest.RIVER) {
                assertTrue("$palette edge must preserve blue-dominant hue", edge.blue > edge.red && edge.blue > edge.green)
            } else if (palette == "cream") {
                assertTrue("Cream edge must preserve warm red-dominant hue", edge.red > edge.green && edge.red > edge.blue)
            }
        }
        assertTrue(relativeLuminance(resolveDayGlassEdgeColor(Color.Unspecified)) in 0.14..0.26)

        // 3. Day live Haze tint avoids double-tinting a flat color card underneath dayGlassSurface's dome veil.
        for (overText in listOf(false, true)) {
            val preset = resolveGlassChromeOpticalPreset(UnifiedGlassLevel.CHROME, night = false, overTextOverlay = overText)
            val recipe = GlassMaterialSource.resolve(night = false, palette = "mint")
            val hazeTint = resolveLiveHazeDayTint(recipe.backdropBaseMid, preset, isModal = false)
            assertTrue("Day live CHROME hazeTint alpha (${hazeTint.alpha}) must stay <= 0.065", hazeTint.alpha <= 0.065f)
            val domeCenterAlpha = preset.dayCoreAlpha * 0.44f
            val combinedCenterAlpha = 1f - (1f - hazeTint.alpha) * (1f - domeCenterAlpha)
            assertTrue("Combined Day CHROME center veil ($combinedCenterAlpha) must stay airy (<= 0.14)", combinedCenterAlpha <= 0.14f)
        }

        // 4. Day SURFACE stops softly harmonize with each wallpaper while keeping WCAG AAA/AA readability.
        for (palette in dayPalettes) {
            val recipe = GlassMaterialSource.resolve(night = false, palette = palette)
            val tokens = resolveGlassUiSkinTokens(night = false, palette = palette, sdkInt = 35)
            val stops = resolveDaySurfaceCrystalStops(palette = palette)
            assertNotEquals("Day $palette SURFACE mid must harmonize with backdrop", Color.White, stops.second.copy(alpha = 1f))
            assertTrue("Day $palette SURFACE center alpha (${stops.second.alpha}) must stay crystalline (<= 0.30)", stops.second.alpha <= 0.30f)
            for (bg in listOf(recipe.backdropBaseTop, recipe.backdropBaseMid, recipe.backdropBaseBottom)) {
                val surfaceBg = stops.second.compositeOver(bg)
                val primaryRatio = wcagContrastRatio(tokens.colors.inkPrimary, surfaceBg)
                assertTrue("Day $palette SURFACE primary ink contrast ($primaryRatio) must be >= 7.0", primaryRatio >= 7.0)
                val secondaryInk = tokens.colors.inkSecondary.compositeOver(surfaceBg)
                val secondaryRatio = wcagContrastRatio(secondaryInk, surfaceBg)
                assertTrue("Day $palette SURFACE secondary ink contrast ($secondaryRatio) must be >= 4.5", secondaryRatio >= 4.5)
            }
        }

        // 5. Pure unified optical resolvers emit 0 GlassProbe hits (strict Paper isolation).
        val hits = mutableListOf<String>()
        val prevHook = UiSkinDiagnostics.hook
        try {
            UiSkinDiagnostics.hook = UiSkinDiagnosticHook { hits.add(it) }
            resolveGlassEdgeTransitionSpec(UnifiedGlassLevel.SURFACE, night = false, hasLiveBlur = false)
            resolveDayGlassEdgeColor(Color(0xFF188668))
            resolveLiveHazeDayTint(
                Color(0xFFD6F6EB),
                resolveGlassChromeOpticalPreset(UnifiedGlassLevel.CHROME, night = false, overTextOverlay = false),
                isModal = false,
            )
            resolveDaySurfaceCrystalStops("mint")
            assertTrue("Unified edge optical resolvers must emit 0 GlassProbe hits, got $hits", hits.isEmpty())
        } finally {
            UiSkinDiagnostics.hook = prevHook
        }
    }

    @Test
    fun dayLiquidGlassRimsAndNestedInlaysNeverClipToOpaqueWhiteWireframes() {
        val dayPalettes = listOf("mint", "sky", "cream", "snowglobe", GlassSkinManifest.RIVER)

        // 1. All CHROME & MODAL optical presets keep SrcOver rimPeakAlpha <= 0.64 so even peak 45° corners
        //    over bright pastel backdrops preserve background translucency and never clip to opaque #FFFFFF.
        for (level in UnifiedGlassLevel.entries) {
            for (night in listOf(false, true)) {
                for (overText in listOf(false, true)) {
                    val preset = resolveGlassChromeOpticalPreset(level = level, night = night, overTextOverlay = overText)
                    assertTrue(
                        "$level/$night/overText=$overText rimPeakAlpha (${preset.rimPeakAlpha}) must stay unclipped (<= 0.64)",
                        preset.rimPeakAlpha in 0.35f..0.64f,
                    )
                }
            }
        }

        // 2. Peak 45° white specular composited via SrcOver over bright Day Mint/Sky/Snowglobe backdrops
        //    must stay strictly below pure-white saturation (at least one RGB channel < 0.97) while still
        //    clearly lifting above the backdrop luminance.
        for (palette in listOf("mint", "sky", "snowglobe")) {
            val recipe = GlassMaterialSource.resolve(night = false, palette = palette)
            val dockPreset = resolveGlassChromeOpticalPreset(UnifiedGlassLevel.CHROME, night = false, overTextOverlay = true)
            val peakPixel = Color.White.copy(alpha = dockPreset.rimPeakAlpha).compositeOver(recipe.backdropBaseTop)
            assertTrue(
                "Day $palette peak rim must preserve chroma translucency instead of clipping to solid #FFFFFF ($peakPixel)",
                minOf(peakPixel.red, peakPixel.green, peakPixel.blue) < 0.96f,
            )
            assertTrue(
                "Day $palette peak rim must visibly catch light above backdrop",
                relativeLuminance(peakPixel) > relativeLuminance(recipe.backdropBaseTop) + 0.08,
            )
        }

        // 3. Day nested inlays (e.g. Antigravity -> Gemini / Claude PoolDualGaugeTile) and dividers
        //    stay translucent (no opaque White@0.90 wireframe boxes) while preserving >= 7.0:1 ink contrast.
        for (palette in dayPalettes) {
            val recipe = GlassMaterialSource.resolve(night = false, palette = palette)
            val tokens = resolveGlassUiSkinTokens(night = false, palette = palette, sdkInt = 35)
            assertTrue(
                "Day $palette borderColor/divider alpha (${recipe.borderColor.alpha}) must stay translucent (<= 0.45)",
                recipe.borderColor.alpha in 0.25f..0.45f,
            )
            assertTrue(
                "Day $palette insetBg alpha (${recipe.insetBg.alpha}) must stay sheer (<= 0.22)",
                recipe.insetBg.alpha in 0.10f..0.22f,
            )
            val insetOnSheet = recipe.insetBg.compositeOver(recipe.sheetSolid.copy(alpha = 1f))
            val contrast = wcagContrastRatio(tokens.colors.inkPrimary, insetOnSheet)
            assertTrue("Day $palette inset primary ink contrast ($contrast) must be >= 7.0", contrast >= 7.0)
        }
    }

    @Test
    fun resolveSafeGlassBevelPxNeverThrowsOnZeroOrTinyComponents() {
        // Exact 1.0.436 launch crash repro: 450dpi phone (2.5dp = 7.03125px) on 21px tall pill (21 * 0.28 = 5.88px).
        assertEquals(5.88f, resolveSafeGlassBevelPx(requestedPx = 30.9375f, minBevelPx = 7.03125f, minDimensionPx = 21f), 0.001f)
        // Zero and sub-pixel initial layout frames must never throw IllegalArgumentException.
        assertEquals(1f, resolveSafeGlassBevelPx(requestedPx = 30f, minBevelPx = 7.5f, minDimensionPx = 0f), 0.001f)
        assertEquals(1f, resolveSafeGlassBevelPx(requestedPx = 30f, minBevelPx = 7.5f, minDimensionPx = 2f), 0.001f)
        // Normal sized card honors requested bevel when <= 28% of minDimension, and caps smoothly when tighter.
        assertEquals(28f, resolveSafeGlassBevelPx(requestedPx = 31f, minBevelPx = 7.5f, minDimensionPx = 100f), 0.001f)
        assertEquals(29.5f, resolveSafeGlassBevelPx(requestedPx = 29.5f, minBevelPx = 7.5f, minDimensionPx = 300f), 0.001f)
    }

    @Test
    fun perimeterStripRasterizationCoversFullRoundedRingWithZeroOverlapAndSafeTinyFallback() {
        // 1. Tiny, zero, and narrow widgets fall back cleanly to null (single drawRect) with zero crash.
        assertEquals(null, resolvePerimeterStripRects(widthPx = 0f, heightPx = 0f, stripPx = 20f))
        assertEquals(null, resolvePerimeterStripRects(widthPx = 21f, heightPx = 21f, stripPx = 12f))
        assertEquals(null, resolvePerimeterStripRects(widthPx = 100f, heightPx = 40f, stripPx = 20f))
        assertEquals(null, resolvePerimeterStripRects(widthPx = 500f, heightPx = 500f, stripPx = 0f))
        assertEquals(null, resolvePerimeterStripRects(widthPx = -10f, heightPx = 100f, stripPx = 10f))
        assertEquals(null, resolvePerimeterStripRects(widthPx = 2.25f, heightPx = 2.25f, stripPx = 1f))

        // 2. Exhaustive SDF corner-arc coverage & strict pairwise disjointness across real bubble/card sizes.
        data class Case(val w: Float, val h: Float, val cornerR: Float, val reachPx: Float, val maxAreaFraction: Float)
        val cases = listOf(
            // Giant 1000x1800 AI chat bubble (density 3x): rim (~18px) & bevel (~95px), 22dp corner = 66px
            Case(w = 1000f, h = 1800f, cornerR = 66f, reachPx = 18f, maxAreaFraction = 0.14f),
            Case(w = 1000f, h = 1800f, cornerR = 66f, reachPx = 95f, maxAreaFraction = 0.34f),
            // Medium card (1000x520, 20dp corner = 60px)
            Case(w = 1000f, h = 520f, cornerR = 60f, reachPx = 22f, maxAreaFraction = 0.28f),
            // Large circle / capsule (500x500, r = 250px)
            Case(w = 500f, h = 500f, cornerR = 250f, reachPx = 20f, maxAreaFraction = 0.65f),
            // Sharp rectangle (800x1200, r = 0px)
            Case(w = 800f, h = 1200f, cornerR = 0f, reachPx = 24f, maxAreaFraction = 0.16f),
        )
        for (c in cases) {
            val stripPx = resolveCornerSafePerimeterStripPx(reachPx = c.reachPx, maxCornerRadiusPx = c.cornerR)
            val strips = resolvePerimeterStripRects(widthPx = c.w, heightPx = c.h, stripPx = stripPx)
            assertTrue("Expected 4 perimeter strips for $c (stripPx=$stripPx)", strips != null && strips.size == 4)
            val rects = strips!!

            // Pairwise disjoint + strictly positive dimensions within bounds.
            for (i in rects.indices) {
                val a = rects[i]
                assertTrue("Strip $i must have positive width & height", a.width > 0f && a.height > 0f)
                assertTrue("Strip $i must lie inside [0..w]x[0..h]", a.left >= 0f && a.top >= 0f && a.right <= c.w && a.bottom <= c.h)
                for (j in i + 1 until rects.size) {
                    assertTrue(
                        "Strips $i and $j must not overlap for $c: $a vs ${rects[j]}",
                        perimeterRectsDisjoint(a, rects[j]),
                    )
                }
            }

            // Area savings verification.
            val coveredArea = rects.sumOf { it.area.toDouble() }.toFloat()
            val fraction = coveredArea / (c.w * c.h)
            assertTrue(
                "Expected perimeter strip area fraction ($fraction) <= ${c.maxAreaFraction} for $c",
                fraction <= c.maxAreaFraction,
            )

            // Every pixel inside the rounded rect with depthIn <= reachPx (including 45° corners!) must be covered.
            val halfW = c.w * 0.5f
            val halfH = c.h * 0.5f
            val r = c.cornerR.coerceIn(0f, minOf(halfW, halfH))
            val step = 4
            var y = 0
            while (y < c.h.toInt()) {
                val py = y + 0.5f
                var x = 0
                while (x < c.w.toInt()) {
                    val px = x + 0.5f
                    val qx = abs(px - halfW) - (halfW - r)
                    val qy = abs(py - halfH) - (halfH - r)
                    val sd = hypot(maxOf(qx, 0f), maxOf(qy, 0f)) + minOf(maxOf(qx, qy), 0f) - r
                    if (sd <= 0.75f) {
                        val depthIn = maxOf(-sd, 0f)
                        if (depthIn <= c.reachPx) {
                            val covered = rects.any { px >= it.left && px < it.right && py >= it.top && py < it.bottom }
                            assertTrue(
                                "Active perimeter/corner pixel ($px,$py) with depthIn=$depthIn <= ${c.reachPx} missed in $c",
                                covered,
                            )
                        }
                    }
                    x += step
                }
                y += step
            }
        }
    }

    @Test
    fun decoupledSnowglobeParticlesKeepFlowingDuringScrollAndOnlyPauseOnResize() {
        // API 33+ Phones keep live kyant-backdrop glass and decoupled particles flowing smoothly during
        // scroll without observing Haze scroll suspension; Tablets/API 31-32 still observe Haze scroll gate.
        assertFalse(shouldSuspendLiveHazeDuringScroll(isTablet = false, sdkInt = 35))
        assertFalse(shouldObserveGlassScrollMotionGate(suspendHazeOnScroll = false, useKyantOptical = true))
        assertTrue(shouldObserveGlassScrollMotionGate(suspendHazeOnScroll = true, useKyantOptical = false))
        assertFalse(shouldObserveGlassScrollMotionGate(suspendHazeOnScroll = false, useKyantOptical = false))

        // Snowglobe particle tick keeps flowing during normal scroll (P-46I) and pauses only on surface resize.
        GlassScrollMotionGate.reset()
        try {
            assertFalse(
                shouldPauseSnowglobeParticleTick(
                    pauseOnResize = true,
                    isResizing = false,
                    isScrolling = GlassScrollMotionGate.isScrolling,
                ),
            )
            GlassScrollMotionGate.beginScroll()
            assertFalse(
                shouldPauseSnowglobeParticleTick(
                    pauseOnResize = true,
                    isResizing = false,
                    isScrolling = GlassScrollMotionGate.isScrolling,
                ),
            )
            GlassScrollMotionGate.endScroll()
            assertFalse(
                shouldPauseSnowglobeParticleTick(
                    pauseOnResize = true,
                    isResizing = false,
                    isScrolling = GlassScrollMotionGate.isScrolling,
                ),
            )
            assertTrue(
                shouldPauseSnowglobeParticleTick(
                    pauseOnResize = true,
                    isResizing = true,
                    isScrolling = false,
                ),
            )
            assertFalse(
                shouldPauseSnowglobeParticleTick(
                    pauseOnResize = false,
                    isResizing = true,
                    isScrolling = false,
                ),
            )
        } finally {
            GlassScrollMotionGate.reset()
        }

        // Seasonal backdrop classifier splits Snowglobe sky + particle overlay cleanly from static silk palettes.
        assertTrue(isSnowglobeSeasonalBackdrop(nightMode = true, palette = SNOWGLOBE_PALETTE_ID, liveMode = null))
        assertTrue(isSnowglobeSeasonalBackdrop(nightMode = false, palette = SNOWGLOBE_PALETTE_ID, liveMode = null))
        assertFalse(isSnowglobeSeasonalBackdrop(nightMode = true, palette = "mint", liveMode = null))
        assertFalse(isSnowglobeSeasonalBackdrop(nightMode = false, palette = "sky", liveMode = null))
        assertTrue(
            isSnowglobeSeasonalBackdrop(
                nightMode = true,
                palette = "mint",
                liveMode = GlassLiveModeOverride(particles = GlassLiveParticleConfig(enabled = true)),
            ),
        )
    }

    @Test
    fun zeroCascadeViewportTopologyAndBoundedShaderPoolPreventIdleAndLongSessionJank() {
        // 1. Phone API 33+ embedded backdrop MUST split static sky (bgKyantBackdrop) and transparent
        //    content (contentKyantBackdrop) so animated Snowglobe/River particles sit between them
        //    without invalidating either LayerBackdrop (ISS-445).
        assertTrue(
            shouldSplitKyantStaticSkyAndContent(
                useKyantOptical = true,
                backingMode = GlassHazeSourceBackingMode.EMBED_SCREEN_BACKDROP,
            ),
        )
        assertFalse(
            shouldSplitKyantStaticSkyAndContent(
                useKyantOptical = false,
                backingMode = GlassHazeSourceBackingMode.EMBED_SCREEN_BACKDROP,
            ),
        )
        assertFalse(
            shouldSplitKyantStaticSkyAndContent(
                useKyantOptical = true,
                backingMode = GlassHazeSourceBackingMode.REPLAY_SHELL_BACKDROP_LAYER,
            ),
        )
        assertFalse(shouldEmbedAnimatedParticlesInBackdropCapture())
        assertFalse(shouldUseScrollingSurfaceWallpaperLens())

        // 2. BoundedGlassShaderPool reuses shaders LIFO and caps native capacity strictly.
        val pool = BoundedGlassShaderPool<String>(maxSize = 2)
        assertEquals(0, pool.size)
        assertEquals(null, pool.acquire())
        assertTrue(pool.release("shader-a"))
        assertTrue(pool.release("shader-b"))
        assertFalse("Pool must drop excess releases beyond cap", pool.release("shader-c"))
        assertEquals(2, pool.size)
        assertEquals("shader-b", pool.acquire())
        assertEquals("shader-a", pool.acquire())
        assertEquals(null, pool.acquire())
        pool.release("shader-d")
        pool.clear()
        assertEquals(0, pool.size)

        val zeroCap = BoundedGlassShaderPool<String>(maxSize = 0)
        assertFalse(zeroCap.release("shader-x"))
        assertEquals(0, zeroCap.size)

        // 3. Equivalent glassCurvedBevelFinish modifiers compare equal so Compose keeps the same
        //    attached Modifier.Node and pooled RuntimeShader pair across recompositions.
        val m1 = Modifier.glassCurvedBevelFinish(
            shape = ContinuousCapsule,
            night = true,
            rimColor = Color.White,
            edgeTint = Color.Cyan,
            bevelDp = 10.5f,
            rimWidthDp = 1.45f,
            rimPeak = 0.46f,
            cushionPeak = 0.095f,
            curvatureShadeAlpha = 0f,
            outerSealAlpha = 0.20f,
            skylightPeak = 0.05f,
        )
        val m2 = Modifier.glassCurvedBevelFinish(
            shape = ContinuousCapsule,
            night = true,
            rimColor = Color.White,
            edgeTint = Color.Cyan,
            bevelDp = 10.5f,
            rimWidthDp = 1.45f,
            rimPeak = 0.46f,
            cushionPeak = 0.095f,
            curvatureShadeAlpha = 0f,
            outerSealAlpha = 0.20f,
            skylightPeak = 0.05f,
        )
        val m3 = Modifier.glassCurvedBevelFinish(
            shape = ContinuousCapsule,
            night = false,
            rimColor = Color.White,
            edgeTint = Color.Cyan,
            bevelDp = 10.5f,
            rimWidthDp = 1.45f,
            rimPeak = 0.46f,
            cushionPeak = 0.095f,
            curvatureShadeAlpha = 0f,
            outerSealAlpha = 0.20f,
            skylightPeak = 0.05f,
        )
        assertEquals(m1, m2)
        assertNotEquals(m1, m3)
    }

    private fun perimeterRectsDisjoint(a: PerimeterStripRect, b: PerimeterStripRect): Boolean =
        a.right <= b.left || b.right <= a.left || a.bottom <= b.top || b.bottom <= a.top

    private fun wcagContrastRatio(fg: Color, bg: Color): Double {
        val l1 = relativeLuminance(fg)
        val l2 = relativeLuminance(bg)
        val bright = maxOf(l1, l2)
        val dark = minOf(l1, l2)
        return (bright + 0.05) / (dark + 0.05)
    }

    private fun relativeLuminance(color: Color): Double {
        fun lin(c: Float): Double {
            val d = c.toDouble().coerceIn(0.0, 1.0)
            return if (d <= 0.03928) d / 12.92 else ((d + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * lin(color.red) + 0.7152 * lin(color.green) + 0.0722 * lin(color.blue)
    }
}
