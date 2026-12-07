package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassUserBubbleContrastTest {
    @Test
    fun daytimePalettesStayVividlyDistinctAndNeverCollapseToCharcoal() {
        val mint = resolveGlassUserBubbleMaterial(night = false, accent = DreamColors.themeAccent("mint", false)).bottom
        val sky = resolveGlassUserBubbleMaterial(night = false, accent = DreamColors.themeAccent("sky", false)).bottom
        val cream = resolveGlassUserBubbleMaterial(night = false, accent = DreamColors.themeAccent("cream", false)).bottom
        assertTrue("Mint must remain emerald green-tinted: $mint", mint.green > mint.red && mint.green >= mint.blue * 0.98f)
        assertTrue("Sky must remain sapphire blue-tinted: $sky", sky.blue > sky.red && sky.blue > sky.green)
        assertTrue("Cream must remain warm apricot-tinted: $cream", cream.red > cream.blue && cream.red >= cream.green)
    }

    @Test
    fun defaultAndGlassIslandSelectTheGlassPairOnGlassSkin() {
        for (style in listOf(null, ChatPackBubbleStyle.fromWire("glass_island"))) {
            assertTrue(style.userUsesAccentSurface(paper = false))
            assertFalse(style.userUsesAccentSurface(paper = true))
        }
        assertFalse(ChatPackBubbleStyle.PaperNote.userUsesAccentSurface(paper = false))
        assertFalse(ChatPackBubbleStyle.MinimalFlat.userUsesAccentSurface(paper = false))
    }

    @Test
    fun nativeAndPreviewAccentsKeepPlainTextAndInlineCodeReadable() {
        for (night in listOf(false, true)) {
            for (palette in listOf("mint", "sky", "cream")) {
                val nativeAccent = DreamColors.themeAccent(palette, night)
                val image = Color(0xFFFFF8E3)
                val code = Color(0xFF131820)
                val nightCanvas = DreamColors.agslSpec(palette, true).worstCaseBackdropSamples()
                val nativeCanvas = DreamColors.agslSpec(palette, night).worstCaseBackdropSamples()
                val backgroundGroups = mapOf(
                    "bright image" to listOf(image, Color.White),
                    "code and inset" to listOf(code, Color.Black),
                    "silk canvas" to nightCanvas + nativeCanvas
                )
                for (accent in listOf(nativeAccent, Color.Black, Color.White, Color.Green, Color.Red, Color.Blue)) {
                    for ((group, backdrops) in backgroundGroups) {
                        for (backdrop in backdrops) {
                            assertReadable(night, accent, backdrop, "$palette $group")
                        }
                    }
                }
            }
        }
    }

    @Test
    fun nativeGlassPairAndPreviewRecipeInkEachReadOverTheirOwnPaint() {
        val preferred = Color(0xFF7040FF)
        for (dark in listOf(false, true)) {
            val ink = glassUserMessageInk(dark)
            val recipe = PocketMaterialRecipe(
                base = PocketMaterialBase.Flat,
                radiusDp = 18f,
                snapMotion = false,
                layers = listOf(PocketMaterialLayer.Gradient(Color.Black, Color.White)),
                wasm = true
            )
            val reading = resolveMaterialReading(
                recipe = recipe,
                background = if (dark) Color(0xFF101A26) else Color(0xFFF4F6FA),
                nativeInk = ink,
                preferredInk = preferred,
                preferredMuted = preferred,
                dark = dark
            )
            for (authorPixel in listOf(Color.Black, Color(0xFFDF21E4), Color.White)) {
                val recipePixel = reading.veil.compositeOver(authorPixel)
                assertContrast(reading.ink, recipePixel, "preview using the active recipe as the text plane")
                assertReadable(dark, preferred, recipePixel, "native glass capsule over active recipe")
            }
        }
    }

    private fun assertReadable(night: Boolean, accent: Color, backdrop: Color, label: String) {
        val ink = glassUserMessageInk(night)
        val glass = resolveGlassUserBubbleMaterial(night, accent)
        val markdown = resolveMarkdownBodyInkSpec(ink, night, paper = false, onAccentSurface = true)
        val touch = resolveGlassTouchLumenSpec(night)
        val touchScale = GLASS_USER_NIGHT_TOUCH_SCALE
        val touchColors = listOf(
            Color.Transparent,
            Color.White.copy(alpha = touch.coreAlpha * touchScale),
            glass.bottom.copy(alpha = touch.haloAlpha * touchScale)
        )
        val washes = listOf(
            Color.Transparent, Color.White.copy(alpha = glass.domeAlpha),
            glass.selectionTop, glass.selectionBottom
        )
        val sheens = listOf(0f, glass.topSheenAlpha, glass.bottomSheenAlpha)
        // The text starts inside the thin rim. Color and alpha across each gradient are bounded by its stops.
        for (fill in listOf(glass.top, glass.bottom)) {
            for (wash in washes) for (sheen in sheens) for (lumen in touchColors) {
                val base = fill.compositeOver(backdrop)
                val lit = Color.White.copy(alpha = sheen).compositeOver(wash.compositeOver(base))
                val bg = lumen.compositeOver(lit)
                assertContrast(ink, bg, "$label night=$night plain")
                assertContrast(markdown.inlineCodeInk, markdown.inlineCodeBg.compositeOver(bg), "$label night=$night inline")
            }
        }
    }

    private fun assertContrast(ink: Color, background: Color, label: String, minRatio: Double = 4.8) {
        val ratio = ContrastGuard.contrastRatio(ink.toArgb(), background.toArgb())
        assertTrue("$label ink=${ink.toArgb()} background=${background.toArgb()} contrast=$ratio", ratio >= minRatio)
    }
}
