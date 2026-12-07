package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
internal fun PadTopologyGraphGlyph(
    tint: Color,
    size: Dp = 17.dp,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = (w * 0.105f).coerceAtLeast(1.4f)
        val top = Offset(w * 0.50f, h * 0.22f)
        val left = Offset(w * 0.22f, h * 0.74f)
        val right = Offset(w * 0.78f, h * 0.74f)
        drawLine(tint.copy(alpha = 0.78f), top, left, sw, StrokeCap.Round)
        drawLine(tint.copy(alpha = 0.78f), top, right, sw, StrokeCap.Round)
        drawLine(tint.copy(alpha = 0.52f), left, right, sw * 0.85f, StrokeCap.Round)
        val r = w * 0.13f
        drawCircle(color = tint, radius = r, center = top)
        drawCircle(color = tint, radius = r * 0.88f, center = left)
        drawCircle(color = tint, radius = r * 0.88f, center = right)
    }
}

@Composable
internal fun PadSplitPaneGlyph(
    tint: Color,
    size: Dp = 17.dp,
    active: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = (w * 0.105f).coerceAtLeast(1.4f)
        val stroke = Stroke(width = sw, cap = StrokeCap.Round)
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.12f, h * 0.16f),
            size = Size(w * 0.76f, h * 0.68f),
            cornerRadius = CornerRadius(w * 0.14f, h * 0.14f),
            style = stroke,
        )
        drawLine(
            color = tint,
            start = Offset(w * 0.50f, h * 0.18f),
            end = Offset(w * 0.50f, h * 0.82f),
            strokeWidth = sw,
            cap = StrokeCap.Round,
        )
        if (active) {
            drawRoundRect(
                color = tint.copy(alpha = 0.28f),
                topLeft = Offset(w * 0.53f, h * 0.21f),
                size = Size(w * 0.30f, h * 0.58f),
                cornerRadius = CornerRadius(w * 0.08f, h * 0.08f),
            )
        }
    }
}

@Composable
internal fun PadInspectorDrawerGlyph(
    tint: Color,
    size: Dp = 18.dp,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = (w * 0.105f).coerceAtLeast(1.4f)
        val stroke = Stroke(width = sw, cap = StrokeCap.Round)
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.12f, h * 0.16f),
            size = Size(w * 0.76f, h * 0.68f),
            cornerRadius = CornerRadius(w * 0.14f, h * 0.14f),
            style = stroke,
        )
        drawLine(tint, Offset(w * 0.62f, h * 0.18f), Offset(w * 0.62f, h * 0.82f), sw, StrokeCap.Round)
        drawLine(tint.copy(alpha = 0.75f), Offset(w * 0.70f, h * 0.36f), Offset(w * 0.80f, h * 0.36f), sw, StrokeCap.Round)
        drawLine(tint.copy(alpha = 0.75f), Offset(w * 0.70f, h * 0.52f), Offset(w * 0.80f, h * 0.52f), sw, StrokeCap.Round)
    }
}
