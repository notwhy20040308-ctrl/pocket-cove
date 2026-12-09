package com.lumi.agentpocket

import com.lumi.agentpocket.skin.glass.GlassMaterialSource
import com.lumi.agentpocket.skin.glass.GlassSkinManifest
import org.junit.Assert.assertEquals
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
}
