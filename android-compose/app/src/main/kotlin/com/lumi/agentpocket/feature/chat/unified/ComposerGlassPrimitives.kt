package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.skin.glass.surface.resolveComposerFloatingSurfaceCore as skinResolveComposerFloatingSurfaceCore

/**
 * Pure-vector composer toolbar icons and thin surface-core delegate (optical glass rim/orb
 * primitives now live exclusively in `:skins:skin-glass`).
 */
internal fun resolveComposerFloatingSurfaceCore(
    night: Boolean,
    palette: String,
    tint: Color? = null,
): Color = skinResolveComposerFloatingSurfaceCore(night = night, palette = palette, tint = tint)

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
