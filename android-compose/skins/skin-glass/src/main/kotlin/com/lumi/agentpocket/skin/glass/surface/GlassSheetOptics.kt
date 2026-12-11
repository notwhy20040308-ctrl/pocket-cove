package com.lumi.agentpocket.skin.glass.surface

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.skin.glass.GlassLiveOverrides
import com.lumi.agentpocket.skin.glass.GlassMaterialSource
import com.lumi.agentpocket.skin.glass.resolveGlassUiSkinTokens
import com.lumi.agentpocket.ui.contract.sheet.UiSheetPreset

/**
 * Authoritative optical presets for all Liquid Glass bottom sheets (ISS-282):
 * - [LIGHT_ACTION]: short quick pickers — airy physical frosted glass.
 * - [DENSE_READER]: info-dense sheets — deep, high-legibility physical frosted glass with
 *   vibrancy & curved top-bevel skylight.
 */
public enum class GlassSheetPreset {
    LIGHT_ACTION,
    DENSE_READER,
}

public fun GlassSheetPreset.toUiSheetPreset(): UiSheetPreset = when (this) {
    GlassSheetPreset.LIGHT_ACTION -> UiSheetPreset.LIGHT_ACTION
    GlassSheetPreset.DENSE_READER -> UiSheetPreset.DENSE_READER
}

public fun UiSheetPreset.toGlassSheetPreset(): GlassSheetPreset = when (this) {
    UiSheetPreset.LIGHT_ACTION -> GlassSheetPreset.LIGHT_ACTION
    UiSheetPreset.DENSE_READER -> GlassSheetPreset.DENSE_READER
}

/**
 * Pure deterministic optical parameter bundle resolved for ([GlassSheetPreset], [night], [palette]).
 * Zero diagnostic hits so unit tests can assert blur & translucency bounds directly.
 */
public data class GlassSheetOpticalSpec(
    val preset: GlassSheetPreset,
    val blurRadiusDp: Float,
    val dialogBlurBehindDp: Float,
    val vibrancySaturation: Float,
    val veilTop: Color,
    val veilMid: Color,
    val veilBottom: Color,
    val veilTopAlpha: Float,
    val veilMidAlpha: Float,
    val veilBottomAlpha: Float,
    val topSheenAlpha: Float,
    val rimHighlightAlpha: Float,
    val scrimMaxAlpha: Float,
)

public fun resolveGlassSheetOpticalSpec(
    preset: GlassSheetPreset,
    night: Boolean,
    palette: String = "mint",
): GlassSheetOpticalSpec {
    val recipe = GlassMaterialSource.resolve(night = night, palette = palette)
    val liveMode = GlassLiveOverrides.modeFor(palette = palette, night = night)
    val baseTop = recipe.sheetTop
    val baseMid = recipe.sheetMid
    val baseBot = recipe.sheetBottom
    val liveBlurDp = liveMode?.modalBlurDp?.coerceIn(4f, 36f)
    return when (preset) {
        GlassSheetPreset.LIGHT_ACTION -> {
            val topA = liveMode?.modalAlphaTop?.coerceIn(0.15f, 0.96f) ?: if (night) 0.64f else 0.58f
            val midA = liveMode?.modalAlphaMid?.coerceIn(0.15f, 0.96f) ?: if (night) 0.58f else 0.52f
            val botA = liveMode?.modalAlphaBot?.coerceIn(0.15f, 0.96f) ?: if (night) 0.64f else 0.56f
            val blur = liveBlurDp ?: 16f
            GlassSheetOpticalSpec(
                preset = preset,
                blurRadiusDp = blur,
                dialogBlurBehindDp = blur,
                vibrancySaturation = if (night) 1.24f else 1.18f,
                veilTop = baseTop.copy(alpha = topA),
                veilMid = baseMid.copy(alpha = midA),
                veilBottom = baseBot.copy(alpha = botA),
                veilTopAlpha = topA,
                veilMidAlpha = midA,
                veilBottomAlpha = botA,
                topSheenAlpha = recipe.sheetTopSheenAlpha,
                rimHighlightAlpha = recipe.sheetRimHighlightAlpha,
                scrimMaxAlpha = if (night) 0.46f else 0.18f,
            )
        }
        GlassSheetPreset.DENSE_READER -> {
            val topA = liveMode?.modalAlphaTop?.coerceIn(0.15f, 0.96f) ?: if (night) 0.78f else 0.70f
            val midA = liveMode?.modalAlphaMid?.coerceIn(0.15f, 0.96f) ?: if (night) 0.72f else 0.62f
            val botA = liveMode?.modalAlphaBot?.coerceIn(0.15f, 0.96f) ?: if (night) 0.78f else 0.68f
            val blur = liveBlurDp ?: 24f
            GlassSheetOpticalSpec(
                preset = preset,
                blurRadiusDp = blur,
                dialogBlurBehindDp = blur,
                vibrancySaturation = if (night) 1.28f else 1.20f,
                veilTop = baseTop.copy(alpha = topA),
                veilMid = baseMid.copy(alpha = midA),
                veilBottom = baseBot.copy(alpha = botA),
                veilTopAlpha = topA,
                veilMidAlpha = midA,
                veilBottomAlpha = botA,
                topSheenAlpha = recipe.sheetTopSheenAlpha,
                rimHighlightAlpha = recipe.sheetRimHighlightAlpha,
                scrimMaxAlpha = if (night) 0.64f else 0.22f,
            )
        }
    }
}

public fun resolveBlurredDialogVeilStops(
    spec: GlassSheetOpticalSpec,
): Triple<Color, Color, Color> = Triple(
    spec.veilTop.copy(alpha = spec.veilTopAlpha),
    spec.veilMid.copy(alpha = spec.veilMidAlpha),
    spec.veilBottom.copy(alpha = spec.veilBottomAlpha),
)

public fun resolveUnblurredDialogVeilStops(
    night: Boolean,
    spec: GlassSheetOpticalSpec,
): Triple<Color, Color, Color> {
    val (topA, midA, botA) = unblurredModalVeilAlpha(night)
    return Triple(
        spec.veilTop.copy(alpha = topA),
        spec.veilMid.copy(alpha = midA),
        spec.veilBottom.copy(alpha = botA),
    )
}

public fun Modifier.dialogGlassSheetSurface(
    night: Boolean,
    @Suppress("UNUSED_PARAMETER") accent: Color,
    spec: GlassSheetOpticalSpec,
    windowBlur: AppliedGlassWindowBlur?,
): Modifier = drawWithCache {
    val (topColor, midColor, botColor) = if (windowBlur != null) {
        resolveBlurredDialogVeilStops(spec = spec)
    } else {
        resolveUnblurredDialogVeilStops(night = night, spec = spec)
    }
    val veil = Brush.verticalGradient(
        0f to topColor,
        0.50f to midColor,
        1f to botColor,
    )
    onDrawBehind {
        drawRect(veil)
    }
}

public fun resolveComposerOrbCore(
    night: Boolean,
    palette: String,
    active: Boolean,
    danger: Boolean = false,
): Color {
    val tokens = resolveGlassUiSkinTokens(night = night, palette = palette)
    val accent = tokens.colors.accent
    return when {
        danger -> lerp(tokens.colors.danger, Color(0xFF1A070A), if (night) 0.26f else 0.32f)
            .copy(alpha = if (night) 0.86f else 0.90f)
        active -> lerp(accent, Color(0xFF080E18), if (night) 0.32f else 0.35f)
            .copy(alpha = if (night) 0.86f else 0.90f)
        night -> lerp(Color(0xFF0B1324), accent, 0.15f).copy(alpha = 0.74f)
        else -> lerp(Color.White, accent, 0.055f).copy(alpha = 0.70f)
    }
}

public fun resolveComposerFloatingSurfaceCore(
    night: Boolean,
    palette: String,
    tint: Color? = null,
): Color {
    val accent = tint ?: resolveGlassUiSkinTokens(night = night, palette = palette).colors.accent
    return if (night) {
        lerp(Color(0xFF09101E), accent, 0.14f).copy(alpha = 0.78f)
    } else {
        lerp(Color.White, accent, 0.065f).copy(alpha = 0.74f)
    }
}

public fun resolveComposerToolbarIconCore(
    night: Boolean,
    palette: String,
    active: Boolean = false,
): Color {
    val inkMain = resolveGlassUiSkinTokens(night = night, palette = palette).colors.inkPrimary
    return when {
        active -> resolveComposerOrbCore(night = night, palette = palette, active = true)
        night -> Color.White.copy(alpha = 0.07f)
        else -> lerp(Color.White, inkMain, 0.02f).copy(alpha = 0.18f)
    }
}

public fun Modifier.composerSubtleTopRim(
    shape: Shape,
    night: Boolean,
    accent: Color = Color.Unspecified,
    emphasized: Boolean = false,
): Modifier {
    val fastShape = resolveFastGlassShape(shape = shape, fallbackCornerDp = 18.dp)
    return drawWithCache {
        val outline = fastShape.createOutline(size, layoutDirection, this)
        val rimBrush = Brush.verticalGradient(
            0.00f to Color.White.copy(alpha = if (night) (if (emphasized) 0.56f else 0.28f) else (if (emphasized) 0.92f else 0.78f)),
            0.48f to if (emphasized && accent != Color.Unspecified) accent.copy(alpha = if (night) 0.28f else 0.24f) else Color.Transparent,
            1.00f to Color.White.copy(alpha = if (night) 0.06f else 0.18f),
        )
        val stroke = Stroke(width = if (emphasized) 0.75.dp.toPx() else 0.5.dp.toPx())
        onDrawWithContent {
            drawContent()
            drawOutline(outline = outline, brush = rimBrush, style = stroke)
        }
    }
}

public fun Modifier.composerTopSpecularRim(
    shape: Shape,
    night: Boolean,
    accent: Color,
    emphasized: Boolean = false,
): Modifier {
    val fastShape = resolveFastGlassShape(shape = shape, fallbackCornerDp = 24.dp)
    return drawWithCache {
        val outline = fastShape.createOutline(size, layoutDirection, this)
        val rimBrush = Brush.verticalGradient(
            0.00f to Color.White.copy(alpha = if (night) (if (emphasized) 0.62f else 0.44f) else (if (emphasized) 0.96f else 0.86f)),
            0.38f to accent.copy(alpha = if (emphasized) (if (night) 0.42f else 0.34f) else (if (night) 0.14f else 0.12f)),
            0.78f to Color.Transparent,
            1.00f to Color.White.copy(alpha = if (night) 0.12f else 0.26f),
        )
        val stroke = Stroke(width = 0.85.dp.toPx())
        onDrawWithContent {
            drawContent()
            drawOutline(outline = outline, brush = rimBrush, style = stroke)
        }
    }
}
