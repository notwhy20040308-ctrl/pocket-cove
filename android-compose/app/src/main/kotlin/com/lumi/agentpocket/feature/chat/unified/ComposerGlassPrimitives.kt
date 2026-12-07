package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp

/**
 * Shared optical rim, core color, and pure-vector icon primitives used across
 * unified chat composer, send-mode controls, progress cards, and pending overlays.
 */
internal fun resolveComposerCapsuleCore(night: Boolean, palette: String, focused: Boolean): Color =
    resolveChatFloatingIslandCore(night = night, palette = palette)

internal fun resolveComposerOrbCore(
    night: Boolean,
    palette: String,
    active: Boolean,
    danger: Boolean = false,
): Color {
    val tokens = PocketSkinRegistry.resolveTokens(skinId = "liquid_glass", night = night, palette = palette)
    val accent = tokens.accent
    return when {
        danger -> lerp(tokens.danger, Color(0xFF1A070A), if (night) 0.26f else 0.32f)
            .copy(alpha = if (night) 0.86f else 0.90f)
        active -> lerp(accent, Color(0xFF080E18), if (night) 0.32f else 0.35f)
            .copy(alpha = if (night) 0.86f else 0.90f)
        night -> lerp(Color(0xFF0B1324), accent, 0.15f).copy(alpha = 0.74f)
        else -> lerp(Color.White, accent, 0.055f).copy(alpha = 0.70f)
    }
}

internal fun resolveComposerFloatingSurfaceCore(
    night: Boolean,
    palette: String,
    tint: Color? = null,
): Color {
    val accent = tint ?: PocketSkinRegistry.resolveTokens(skinId = "liquid_glass", night = night, palette = palette).accent
    return if (night) {
        lerp(Color(0xFF09101E), accent, 0.14f).copy(alpha = 0.78f)
    } else {
        lerp(Color.White, accent, 0.065f).copy(alpha = 0.74f)
    }
}

internal fun resolveComposerToolbarIconCore(
    night: Boolean,
    palette: String,
    active: Boolean = false,
): Color {
    val inkMain = PocketSkinRegistry.resolveTokens(skinId = "liquid_glass", night = night, palette = palette).inkPrimary
    return when {
        active -> resolveComposerOrbCore(night = night, palette = palette, active = true)
        // Translucent crystal well so scrolled text & images beneath the bar shine through each icon lens
        night -> Color.White.copy(alpha = 0.07f)
        else -> lerp(Color.White, inkMain, 0.02f).copy(alpha = 0.18f)
    }
}

internal fun Modifier.composerSubtleTopRim(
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

internal fun Modifier.composerTopSpecularRim(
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

@Composable
internal fun ComposerPauseEditIcon(
    tint: Color,
    modifier: Modifier = Modifier.size(13.5.dp),
) {
    Canvas(modifier) {
        val sw = 1.45.dp.toPx()
        val w = size.width
        val h = size.height
        val pen = Path().apply {
            moveTo(w * 0.22f, h * 0.78f)
            lineTo(w * 0.26f, h * 0.60f)
            lineTo(w * 0.68f, h * 0.18f)
            lineTo(w * 0.84f, h * 0.34f)
            lineTo(w * 0.42f, h * 0.76f)
            close()
        }
        drawPath(pen, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        val recall = Path().apply {
            moveTo(w * 0.42f, h * 0.18f)
            lineTo(w * 0.18f, h * 0.18f)
            lineTo(w * 0.18f, h * 0.40f)
        }
        drawPath(recall, tint, style = Stroke(sw * 0.92f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
internal fun ComposerExpandIcon(
    tint: Color,
    modifier: Modifier = Modifier.size(ComposerToolbarMetrics.EXPAND_ICON_SIZE_DP.dp),
) {
    Canvas(modifier) {
        val sw = 1.6.dp.toPx()
        val p = size.width * 0.16f
        val q = size.width * 0.84f
        val arm = size.width * 0.30f
        drawLine(tint, Offset(q - arm, p), Offset(q, p), sw, cap = StrokeCap.Round)
        drawLine(tint, Offset(q, p), Offset(q, p + arm), sw, cap = StrokeCap.Round)
        drawLine(tint, Offset(size.width * 0.54f, size.height * 0.46f), Offset(q, p), sw, cap = StrokeCap.Round)
        drawLine(tint, Offset(p, q - arm), Offset(p, q), sw, cap = StrokeCap.Round)
        drawLine(tint, Offset(p, q), Offset(p + arm, q), sw, cap = StrokeCap.Round)
        drawLine(tint, Offset(size.width * 0.46f, size.height * 0.54f), Offset(p, q), sw, cap = StrokeCap.Round)
    }
}
