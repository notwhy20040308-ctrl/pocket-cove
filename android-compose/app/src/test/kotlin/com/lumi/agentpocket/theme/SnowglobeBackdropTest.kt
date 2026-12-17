package com.lumi.agentpocket

import com.lumi.agentpocket.skin.glass.GlassMaterialSource
import com.lumi.agentpocket.skin.glass.GlassSkinManifest
import com.lumi.agentpocket.skin.glass.snowglobe.FrozenGlassIceShader
import com.lumi.agentpocket.skin.glass.snowglobe.SNOWGLOBE_DEFAULT_FPS
import com.lumi.agentpocket.skin.glass.snowglobe.SNOWGLOBE_TABLET_API31_MAX_FPS
import com.lumi.agentpocket.skin.glass.snowglobe.SnowglobeFrostRect
import com.lumi.agentpocket.skin.glass.snowglobe.allocateStableFrostInstance
import com.lumi.agentpocket.skin.glass.snowglobe.isSnowglobeSeasonalBackdrop
import com.lumi.agentpocket.skin.glass.snowglobe.resolveSnowglobeFrostDrawPlan
import com.lumi.agentpocket.skin.glass.snowglobe.resolveSnowglobeTargetFps
import com.lumi.agentpocket.skin.glass.snowglobe.resolveStableFrostMode
import com.lumi.agentpocket.skin.glass.snowglobe.shouldPauseSnowglobeParticleTick
import com.lumi.agentpocket.ui.contract.render.UiSurfaceMotionGovernor
import com.lumi.agentpocket.ui.contract.render.UiSurfaceRenderState
import com.lumi.agentpocket.ui.contract.render.UiSurfaceRoleId
import com.lumi.agentpocket.ui.contract.render.resolveResponsiveFrostIntensity
import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SnowglobeBackdropTest {

    @Test
    fun glassManifestExposesSnowglobeInBothDayAndNightWithDistinctSeasonalLabelsAndRecipes() {
        val dayOption = GlassSkinManifest.meta.dayPalettes.firstOrNull { it.id == SNOWGLOBE_PALETTE_ID }
        val nightOption = GlassSkinManifest.meta.nightPalettes.firstOrNull { it.id == SNOWGLOBE_PALETTE_ID }
        assertTrue("Day palettes must include snowglobe", dayOption != null)
        assertTrue("Night palettes must include snowglobe", nightOption != null)
        assertNotEquals(dayOption!!.label, nightOption!!.label)

        val dayRecipe = GlassMaterialSource.resolve(night = false, palette = SNOWGLOBE_PALETTE_ID)
        val nightRecipe = GlassMaterialSource.resolve(night = true, palette = SNOWGLOBE_PALETTE_ID)
        assertNotEquals(dayRecipe.backdropBaseTop, nightRecipe.backdropBaseTop)
        assertNotEquals(dayRecipe.accent, GlassMaterialSource.resolve(night = false, palette = "mint").accent)
        assertNotEquals(nightRecipe.accent, GlassMaterialSource.resolve(night = true, palette = "sky").accent)
        val glass = com.lumi.agentpocket.skin.glass.GlassSkinManifest.resolvedMeta()
        assertEquals("Winter Snow", glass.palette(SNOWGLOBE_PALETTE_ID, false)?.labelFor("en"))
        assertEquals("圣诞水晶球", glass.palette(SNOWGLOBE_PALETTE_ID, true)?.labelFor("zh"))
    }

    @Test
    fun pureCodeSnowglobeShadersAndLivingParticlesStayBoundedAcrossDayAndNight() {
        val nightProfile = resolveSnowglobeSnowProfile(nightMode = true)
        val dayProfile = resolveSnowglobeSnowProfile(nightMode = false)

        assertTrue("Day winter snow should fall faster than calm night snowglobe swirl", dayProfile.baseFallSpeedNorm > nightProfile.baseFallSpeedNorm)
        assertTrue("Day winter snow should have stronger diagonal wind drift", dayProfile.baseWindXNorm > nightProfile.baseWindXNorm * 3f)
        assertTrue("Night snowglobe should have drifting bokeh orbs", nightProfile.warmOrbCount > dayProfile.warmOrbCount)

        for (profile in listOf(nightProfile, dayProfile)) {
            val kindsSeen = mutableSetOf<SnowFlakeKind>()
            for (t in listOf(0f, 1.5f, 12.75f, 600f, 3599.9f)) {
                for (i in 0 until profile.flakeCount) {
                    val p = evaluateSnowParticle(index = i, timeSec = t, profile = profile)
                    kindsSeen.add(p.kind)
                    assertTrue("x in [0,1)", p.x in 0f..1f && !p.x.isNaN())
                    assertTrue("y in [0,1)", p.y in 0f..1f && !p.y.isNaN())
                    assertTrue("alpha bounded", p.alpha in 0.1f..1f)
                    assertTrue("size positive", p.sizeDp > 1f)
                    assertTrue("tumbleScaleX bounded", p.tumbleScaleX in 0.40f..1.0f)
                }
                for (j in 0 until profile.warmOrbCount) {
                    val orb = evaluateBokehOrb(index = j, timeSec = t, nightMode = profile.nightMode)
                    assertTrue("orb x bounded", orb.x in 0f..1f && !orb.x.isNaN())
                    assertTrue("orb y in lower band", orb.y in 0.65f..0.96f && !orb.y.isNaN())
                    assertTrue("orb alpha restrained for text legibility", orb.alpha in 0f..0.40f)
                }
                for (k in 0 until profile.fairyLightCount) {
                    val light = evaluateFairyLight(index = k, timeSec = t, nightMode = profile.nightMode)
                    assertTrue("fairy x bounded", light.x in 0f..1f)
                    assertTrue("fairy avoids center reading zone", light.y < 0.12f || light.y > 0.80f)
                    assertTrue("fairy intensity bounded", light.intensity in 0.10f..0.65f)
                }
            }
            assertEquals(
                "All 4 physical snow morphologies must be present",
                setOf(SnowFlakeKind.DENDRITE, SnowFlakeKind.HEX_PLATE, SnowFlakeKind.FLURRY, SnowFlakeKind.DIAMOND_DUST),
                kindsSeen,
            )
        }
        val modes = setOf(
            resolveAsymmetricFrostMode(360f, 72f),
            resolveAsymmetricFrostMode(360f, 180f),
            resolveAsymmetricFrostMode(180f, 140f),
            resolveAsymmetricFrostMode(390f, 240f),
        )
        assertTrue("Asymmetric frost modes should vary across card dimensions", modes.size >= 2)
    }

    @Test
    fun stableFrostIdentityAndSurfaceRenderContextStayInvariantAcrossResizes() {
        val instanceA = allocateStableFrostInstance()
        val instanceB = allocateStableFrostInstance()
        assertNotEquals("Each composable instance gets a distinct stable frost seed", instanceA.seed, instanceB.seed)

        // Modal, chrome, input, and snowLip surfaces lock cleanly to top-right (0) regardless of anchor override
        assertEquals(0, resolveStableFrostMode(instanceA, snowLip = false, UiSurfaceRoleId.MODAL, "bottom-right"))
        assertEquals(0, resolveStableFrostMode(instanceA, snowLip = false, UiSurfaceRoleId.CHROME, "bottom-right"))
        assertEquals(0, resolveStableFrostMode(instanceA, snowLip = false, UiSurfaceRoleId.INPUT, "bottom-right"))
        assertEquals(0, resolveStableFrostMode(instanceA, snowLip = true, UiSurfaceRoleId.CARD, "bottom-right"))

        // Cards/bubbles honor hot-reloaded frostAnchor deterministically without height hashing
        assertEquals(0, resolveStableFrostMode(instanceA, snowLip = false, UiSurfaceRoleId.CARD, "top-right"))
        assertEquals(1, resolveStableFrostMode(instanceA, snowLip = false, UiSurfaceRoleId.CARD, "bottom-right"))
        assertEquals(instanceA.autoMode, resolveStableFrostMode(instanceA, snowLip = false, UiSurfaceRoleId.BUBBLE, "auto"))

        // Smooth IME / focus frost damping stays monotonic and bounded
        val idle = resolveResponsiveFrostIntensity(0.80f, UiSurfaceRenderState(), imeFrostFade = 0.25f)
        val focusedOnly = resolveResponsiveFrostIntensity(0.80f, UiSurfaceRenderState(focused = 1f), imeFrostFade = 0.25f)
        val imeOpen = resolveResponsiveFrostIntensity(0.80f, UiSurfaceRenderState(imeOpen = 1f), imeFrostFade = 0.25f)
        assertEquals(0.80f, idle, 0.0001f)
        assertTrue("Focus should softly fade frost", focusedOnly < idle && focusedOnly > imeOpen)
        assertEquals(0.60f, imeOpen, 0.0001f)

        // Built-in FrozenGlassIceShader exposes standard SurfaceRenderContext uniforms & corner-anchored coordinates
        assertTrue(FrozenGlassIceShader.SOURCE.contains("uniform float uSurfaceRole;"))
        assertTrue(FrozenGlassIceShader.SOURCE.contains("uniform float4 uInteraction;"))
        assertTrue(FrozenGlassIceShader.SOURCE.contains("uniform float uResizeVel;"))
        assertTrue(FrozenGlassIceShader.SOURCE.contains("float shapeAA"))
        assertTrue(FrozenGlassIceShader.SOURCE.contains("frostCoord"))

        // Motion governor supports idempotent token leases AND legacy ref-counts without leaks or underflow
        UiSurfaceMotionGovernor.resetForTest()
        assertFalse(UiSurfaceMotionGovernor.isAnySurfaceResizing)
        assertEquals(0, UiSurfaceMotionGovernor.activeResizeCount)
        val tokenA = Any()
        val tokenB = Any()
        UiSurfaceMotionGovernor.acquireResize(tokenA)
        UiSurfaceMotionGovernor.acquireResize(tokenA) // idempotent for same token
        assertEquals(1, UiSurfaceMotionGovernor.activeResizeCount)
        assertTrue(UiSurfaceMotionGovernor.isAnySurfaceResizing)
        UiSurfaceMotionGovernor.acquireResize(tokenB)
        assertEquals(2, UiSurfaceMotionGovernor.activeResizeCount)
        UiSurfaceMotionGovernor.releaseResize(tokenA)
        assertEquals(1, UiSurfaceMotionGovernor.activeResizeCount)
        assertTrue(UiSurfaceMotionGovernor.isAnySurfaceResizing)
        UiSurfaceMotionGovernor.releaseResize(tokenA) // duplicate release is safe no-op
        assertEquals(1, UiSurfaceMotionGovernor.activeResizeCount)
        UiSurfaceMotionGovernor.releaseResize(tokenB)
        assertEquals(0, UiSurfaceMotionGovernor.activeResizeCount)
        assertFalse(UiSurfaceMotionGovernor.isAnySurfaceResizing)

        UiSurfaceMotionGovernor.beginResize()
        UiSurfaceMotionGovernor.beginResize()
        assertTrue(UiSurfaceMotionGovernor.isAnySurfaceResizing)
        UiSurfaceMotionGovernor.endResize()
        assertTrue(UiSurfaceMotionGovernor.isAnySurfaceResizing)
        UiSurfaceMotionGovernor.endResize()
        assertFalse(UiSurfaceMotionGovernor.isAnySurfaceResizing)
        UiSurfaceMotionGovernor.endResize()
        assertFalse(UiSurfaceMotionGovernor.isAnySurfaceResizing)
    }

    @Test
    fun frozenGlassCornerQuadPlanCoversEveryActiveShaderPixelWithZeroOverlapAndSafeFallback() {
        // 1. Short cards (< 220dp), snowLip bars, custom shaders, and tiny sizes fall back to single drawRoundRect.
        assertTrue(resolveSnowglobeFrostDrawPlan(1000f, 540f, density = 3f, mode = 0, snowLip = false).useFullRoundRect)
        assertTrue(resolveSnowglobeFrostDrawPlan(1000f, 650f, density = 3f, mode = 1, snowLip = false).useFullRoundRect)
        assertTrue(resolveSnowglobeFrostDrawPlan(1000f, 1800f, density = 3f, mode = 0, snowLip = true).useFullRoundRect)
        assertTrue(
            resolveSnowglobeFrostDrawPlan(1000f, 1800f, density = 3f, mode = 0, snowLip = false, hasCustomShader = true)
                .useFullRoundRect,
        )
        assertTrue(resolveSnowglobeFrostDrawPlan(0f, 0f, density = 3f, mode = 0, snowLip = false).useFullRoundRect)
        assertTrue(resolveSnowglobeFrostDrawPlan(1000f, 1800f, density = 0f, mode = 0, snowLip = false).useFullRoundRect)

        // 2. Tall AI bubbles and medium cards emit disjoint corner quads/strips covering 100% of active pixels.
        data class BubbleCase(val w: Float, val h: Float, val density: Float, val radiusDp: Float, val maxAreaFraction: Float)
        val cases = listOf(
            BubbleCase(w = 1000f, h = 1800f, density = 3f, radiusDp = 22f, maxAreaFraction = 0.34f),
            BubbleCase(w = 1020f, h = 2400f, density = 3f, radiusDp = 22f, maxAreaFraction = 0.26f),
            BubbleCase(w = 840f, h = 1200f, density = 3f, radiusDp = 22f, maxAreaFraction = 0.56f),
            BubbleCase(w = 1020f, h = 810f, density = 3f, radiusDp = 20f, maxAreaFraction = 0.72f),
            BubbleCase(w = 1440f, h = 2600f, density = 4f, radiusDp = 22f, maxAreaFraction = 0.34f),
        )
        for (c in cases) {
            for (mode in listOf(0, 1)) {
                val plan = resolveSnowglobeFrostDrawPlan(
                    widthPx = c.w,
                    heightPx = c.h,
                    density = c.density,
                    mode = mode,
                    snowLip = false,
                    surfaceRoleShaderValue = UiSurfaceRoleId.BUBBLE.shaderValue,
                )
                assertFalse("Expected corner-quad optimization for $c mode=$mode", plan.useFullRoundRect)
                assertTrue("Expected 2..3 disjoint rects, got ${plan.rects.size}", plan.rects.size in 2..3)

                // Zero pairwise overlap and strictly inside [0..w] x [0..h].
                for (i in plan.rects.indices) {
                    val a = plan.rects[i]
                    assertTrue("Rect $i positive size", a.width > 0f && a.height > 0f)
                    assertTrue("Rect $i inside bounds", a.left >= 0f && a.top >= 0f && a.right <= c.w && a.bottom <= c.h)
                    for (j in i + 1 until plan.rects.size) {
                        assertTrue(
                            "Rects $i and $j overlap for $c mode=$mode: $a vs ${plan.rects[j]}",
                            frostRectsDoNotOverlap(a, plan.rects[j]),
                        )
                    }
                }

                // Significant GPU fragment area reduction verified.
                val areaRatio = plan.rects.sumOf { it.area.toDouble() }.toFloat() / (c.w * c.h)
                assertTrue(
                    "Expected areaRatio ($areaRatio) <= ${c.maxAreaFraction} for $c mode=$mode",
                    areaRatio <= c.maxAreaFraction,
                )

                // Exhaustive grid check against FrozenGlassIceShader's exact active support equations.
                val dp = c.density.coerceAtLeast(1f)
                val sDpX = c.w / dp
                val sDpY = c.h / dp
                val halfW = c.w * 0.5f
                val halfH = c.h * 0.5f
                val radPx = (c.radiusDp * dp).coerceIn(4f, minOf(halfW, halfH))
                val lowerMode = mode == 1
                val shortTaper = smoothstepUnit(28f, 110f, sDpY)
                val reach = (sDpX * 0.52f).coerceIn(52f, 140f) * (0.68f + 0.32f * shortTaper)
                val c2X = minOf(sDpX * 0.28f, 108f)
                val warmAnchorX = if (lowerMode) minOf(sDpX * 0.18f, 56f) else minOf(sDpX * 0.14f, 52f)
                val warmAnchorY = if (lowerMode) minOf(sDpY * 0.16f, 44f) else maxOf(sDpY - minOf(sDpY * 0.16f, 48f), 0f)
                val warmReachX = (sDpX * 0.54f).coerceIn(42f, 175f)
                val warmReachY = (sDpY * 0.58f).coerceIn(36f, 160f)

                val step = 6
                var y = 0
                while (y < c.h.toInt()) {
                    val py = y + 0.5f
                    val pDpY = py / dp
                    var x = 0
                    while (x < c.w.toInt()) {
                        val px = x + 0.5f
                        val qx = abs(px - halfW) - (halfW - radPx)
                        val qy = abs(py - halfH) - (halfH - radPx)
                        val sd = hypot(maxOf(qx, 0f), maxOf(qy, 0f)) + minOf(maxOf(qx, qy), 0f) - radPx
                        if (sd <= 1.0f) {
                            val edgeDepthDp = maxOf(0f, -sd) / dp
                            val pDpX = px / dp
                            val frostX = sDpX - pDpX
                            val frostY = if (lowerMode) sDpY - pDpY else pDpY
                            val d1 = hypot(frostX / (reach * 1.22f), frostY / (reach * 0.86f))
                            val d2 = hypot((frostX - c2X) / (reach * 0.94f), frostY / (reach * 0.72f))
                            val dWarm = hypot((pDpX - warmAnchorX) / warmReachX, (pDpY - warmAnchorY) / warmReachY)
                            val inActivePixel = (d1 <= 1.32f || d2 <= 1.22f) || (dWarm <= 1.08f && edgeDepthDp <= 42.0f)
                            if (inActivePixel) {
                                val covered = plan.rects.any { px >= it.left && px < it.right && py >= it.top && py < it.bottom }
                                assertTrue(
                                    "Active FrozenGlassIceShader pixel ($px,$py) missed for $c mode=$mode " +
                                        "(d1=$d1 d2=$d2 dWarm=$dWarm edgeDepthDp=$edgeDepthDp)",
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
    }

    @Test
    fun snowglobeSplitPreservesTargetFpsAndScrollPauseAcrossPhoneAndTablet() {
        assertEquals(SNOWGLOBE_DEFAULT_FPS, resolveSnowglobeTargetFps(isTablet = false, sdkInt = 35))
        assertEquals(SNOWGLOBE_TABLET_API31_MAX_FPS, resolveSnowglobeTargetFps(isTablet = true, sdkInt = 35))
        assertEquals(SNOWGLOBE_TABLET_API31_MAX_FPS, resolveSnowglobeTargetFps(isTablet = false, sdkInt = 31))
        assertTrue(isSnowglobeSeasonalBackdrop(nightMode = true, palette = SNOWGLOBE_PALETTE_ID))
        assertFalse(shouldPauseSnowglobeParticleTick(pauseOnResize = true, isResizing = false, isScrolling = true))
        assertFalse(shouldPauseSnowglobeParticleTick(pauseOnResize = true, isResizing = false, isScrolling = false))
        assertTrue(shouldPauseSnowglobeParticleTick(pauseOnResize = true, isResizing = true, isScrolling = false))
    }

    private fun frostRectsDoNotOverlap(a: SnowglobeFrostRect, b: SnowglobeFrostRect): Boolean =
        a.right <= b.left || b.right <= a.left || a.bottom <= b.top || b.bottom <= a.top

    private fun smoothstepUnit(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
