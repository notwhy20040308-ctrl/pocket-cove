package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import com.lumi.agentpocket.skin.glass.GlassLiveOverrides
import com.lumi.agentpocket.skin.glass.GlassMaterialSource
import com.lumi.agentpocket.skin.glass.GlassSkinManifest
import com.lumi.agentpocket.skin.glass.GlassSkinPlugin
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GlassLiveThemeHotReloadTest {

    @Before
    fun setUp() {
        V3CatalogRuntime.resetForTest()
    }

    @After
    fun tearDown() {
        V3CatalogRuntime.resetForTest()
    }

    @Test
    fun incomingV3CatalogHotOverridesSnowglobeAndAddsDynamicPaletteThenRevertsCleanly() {
        val builtInAccent = GlassMaterialSource.resolve(night = true, palette = "snowglobe").accent
        assertFalse(GlassSkinPlugin.meta.nightPalettes.any { it.id == "starlight" })

        val catalogJson = JSONObject().apply {
            put("schemaVersion", 3)
            put("revision", "v3-live-test-1")
            put("themes", JSONArray())
            put(
                "blocks",
                JSONArray().put(
                    JSONObject().apply {
                        put("id", "glass-live-themes")
                        put("slot", "glass-live-themes")
                        put("version", "1.0.0")
                        put(
                            "card",
                            JSONObject().apply {
                                put("revision", "glass-20261209-1")
                                put(
                                    "palettes",
                                    JSONObject().apply {
                                        put(
                                            "snowglobe",
                                            JSONObject().apply {
                                                put("nightLabel", "冬夜琉璃")
                                                put(
                                                    "night",
                                                    JSONObject().apply {
                                                        put("accent", "#7CD4FF")
                                                        put("bodyTop", "#203B60")
                                                        put("surfaceAlphaMid", 0.12)
                                                        put("chromeAlphaMid", 0.10)
                                                        put("assistantBubbleAlphaMid", 0.28)
                                                        put("snowLip", false)
                                                        put(
                                                            "backdropAgsl",
                                                            "uniform float2 uSize; uniform float uTime; half4 main(float2 p) { return half4(0.1, 0.2, 0.4, 1.0); }",
                                                        )
                                                        put(
                                                            "particles",
                                                            JSONObject().apply {
                                                                put("enabled", true)
                                                                put("style", "snow")
                                                                put("dendriteCount", 14)
                                                                put("flakeAlphaScale", 1.25)
                                                            },
                                                        )
                                                    },
                                                )
                                            },
                                        )
                                        put(
                                            "starlight",
                                            JSONObject().apply {
                                                put("addToPaletteBar", true)
                                                put("dayLabel", "晨曦星河")
                                                put("nightLabel", "流动星河")
                                                put("nightSwatch", "#8AB4FF")
                                                put(
                                                    "night",
                                                    JSONObject().apply {
                                                        put("accent", "#8AB4FF")
                                                        put(
                                                            "backdropAgsl",
                                                            "uniform float2 uSize; uniform float uTime; half4 main(float2 p) { return half4(0.05, 0.1, 0.25, 1.0); }",
                                                        )
                                                        put(
                                                            "particles",
                                                            JSONObject().apply {
                                                                put("enabled", true)
                                                                put("style", "starlight")
                                                                put("diamondDustCount", 42)
                                                            },
                                                        )
                                                    },
                                                )
                                            },
                                        )
                                    },
                                )
                            },
                        )
                    },
                ),
            )
        }

        V3CatalogRuntime.applyIncomingCatalogJson(catalogJson, persist = false)

        assertEquals("glass-20261209-1", V3CatalogRuntime.glassLiveRevisionFlow.value)
        assertEquals("glass-20261209-1", GlassLiveOverrides.composeRevision)

        // Built-in snowglobe recipe reflects live hex accent & body override immediately
        val liveRecipe = GlassMaterialSource.resolve(night = true, palette = "snowglobe")
        assertEquals(Color(0xFF7CD4FF), liveRecipe.accent)
        assertEquals(Color(0xFF203B60), liveRecipe.bodyTop)

        val snowMode = GlassLiveOverrides.modeFor("snowglobe", night = true)
        assertNotNull(snowMode)
        assertEquals(0.12f, snowMode!!.surfaceAlphaMid!!, 0.001f)
        assertEquals(0.10f, snowMode.chromeAlphaMid!!, 0.001f)
        assertEquals(0.28f, snowMode.assistantBubbleAlphaMid!!, 0.001f)
        assertEquals(false, snowMode.snowLip)
        assertTrue(snowMode.hasCustomBackdrop)

        val effectiveSnow = resolveEffectiveSnowProfile(nightMode = true, liveMode = snowMode)
        assertEquals(14, effectiveSnow.dendriteCount)

        // Brand-new hot-added palette appears live in GlassSkinPlugin.meta
        val nightPalettes = GlassSkinPlugin.meta.nightPalettes
        assertEquals("冬夜琉璃", nightPalettes.first { it.id == "snowglobe" }.label)
        val starlight = nightPalettes.firstOrNull { it.id == "starlight" }
        assertNotNull(starlight)
        assertEquals("流动星河", starlight!!.label)
        assertEquals(Color(0xFF8AB4FF), starlight.swatchColor)

        val starlightProfile = resolveEffectiveSnowProfile(
            nightMode = true,
            liveMode = GlassLiveOverrides.modeFor("starlight", night = true),
        )
        assertEquals(0, starlightProfile.dendriteCount)
        assertEquals(42, starlightProfile.diamondDustCount)

        // Removing the live block cleanly reverts everything back to compiled built-in defaults
        val emptyCatalog = JSONObject().apply {
            put("schemaVersion", 3)
            put("revision", "v3-empty")
            put("themes", JSONArray())
            put("blocks", JSONArray())
        }
        V3CatalogRuntime.applyIncomingCatalogJson(emptyCatalog, persist = false)

        assertEquals("builtin", V3CatalogRuntime.glassLiveRevisionFlow.value)
        assertEquals(builtInAccent, GlassMaterialSource.resolve(night = true, palette = "snowglobe").accent)
        assertFalse(GlassSkinPlugin.meta.nightPalettes.any { it.id == "starlight" })
        assertEquals(
            GlassSkinManifest.meta.nightPalettes.first { it.id == "snowglobe" }.label,
            GlassSkinPlugin.meta.nightPalettes.first { it.id == "snowglobe" }.label,
        )
    }

    @Test
    fun sanitizerRejectsMalformedOrEmptyAgslAndInvalidColorsSafely() {
        assertNull(GlassLiveThemeParser.sanitizeAgsl(""))
        assertNull(GlassLiveThemeParser.sanitizeAgsl("float x = 1.0;"))
        assertNull(GlassLiveThemeParser.sanitizeAgsl("half4 main(float2 p) { return half4(0); }\u0000"))
        assertNotNull(GlassLiveThemeParser.sanitizeAgsl("half4 main(float2 p) { return half4(1.0); }"))

        assertEquals(Color(0xFF336699), GlassLiveThemeParser.parseColorOrNull("#369"))
        assertEquals(Color(0xFF1A2B3C), GlassLiveThemeParser.parseColorOrNull("#1A2B3C"))
        assertEquals(Color(0x801A2B3C), GlassLiveThemeParser.parseColorOrNull("#801A2B3C"))
        assertNull(GlassLiveThemeParser.parseColorOrNull("not-a-color"))
    }

    @Test
    fun motionTokensV3HotReloadParsesAndClampsSafely() {
        val card = JSONObject().apply {
            put("revision", "glass-motion-test-1")
            put(
                "palettes",
                JSONObject().apply {
                    put(
                        "snowglobe",
                        JSONObject().apply {
                            put(
                                "night",
                                JSONObject().apply {
                                    put(
                                        "motion",
                                        JSONObject().apply {
                                            put("frostAnchor", "bottom-right")
                                            put("imeFrostFade", 0.35)
                                            put("focusTransitionMs", 320)
                                            put("resizeDampMs", 180)
                                            put("pauseBackdropOnResize", false)
                                        },
                                    )
                                },
                            )
                            put(
                                "day",
                                JSONObject().apply {
                                    put(
                                        "motion",
                                        JSONObject().apply {
                                            put("frostAnchor", "invalid-anchor")
                                            put("imeFrostFade", 9.0)
                                            put("focusTransitionMs", 12)
                                            put("resizeDampMs", 9999)
                                        },
                                    )
                                },
                            )
                        },
                    )
                },
            )
        }
        val bundle = GlassLiveThemeParser.parseBundle(card)
        val nightMotion = bundle.palettes["snowglobe"]?.night?.motion
        assertNotNull(nightMotion)
        assertEquals("bottom-right", nightMotion!!.frostAnchor)
        assertEquals(0.35f, nightMotion.imeFrostFade, 0.0001f)
        assertEquals(320, nightMotion.focusTransitionMs)
        assertEquals(180, nightMotion.resizeDampMs)
        assertFalse(nightMotion.pauseBackdropOnResize)

        val dayMotion = bundle.palettes["snowglobe"]?.day?.motion
        assertNotNull(dayMotion)
        assertEquals("top-right", dayMotion!!.frostAnchor)
        assertEquals(0.85f, dayMotion.imeFrostFade, 0.0001f)
        assertEquals(80, dayMotion.focusTransitionMs)
        assertEquals(400, dayMotion.resizeDampMs)
        assertTrue(dayMotion.pauseBackdropOnResize)
    }
}
