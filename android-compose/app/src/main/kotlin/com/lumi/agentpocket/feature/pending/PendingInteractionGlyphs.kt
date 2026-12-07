package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

@Composable
internal fun PendingRadioGlyph(
    selected: Boolean,
    tint: Color,
    mutedTint: Color,
    modifier: Modifier = Modifier.size(17.dp)
) {
    Canvas(modifier) {
        val sw = 1.6.dp.toPx()
        val r = (size.minDimension - sw) * 0.5f
        val center = Offset(size.width * 0.5f, size.height * 0.5f)
        drawCircle(
            color = if (selected) tint else mutedTint,
            radius = r,
            center = center,
            style = Stroke(width = sw)
        )
        if (selected) {
            drawCircle(
                color = tint,
                radius = r * 0.52f,
                center = center
            )
        }
    }
}

@Composable
internal fun PendingCheckBoxGlyph(
    selected: Boolean,
    tint: Color,
    mutedTint: Color,
    modifier: Modifier = Modifier.size(17.dp)
) {
    Canvas(modifier) {
        val sw = 1.55.dp.toPx()
        val inset = sw * 0.5f
        val cr = CornerRadius(4.dp.toPx(), 4.dp.toPx())
        val boxSize = Size(size.width - sw, size.height - sw)
        if (selected) {
            drawRoundRect(color = tint, topLeft = Offset(inset, inset), size = boxSize, cornerRadius = cr)
            val tick = Path().apply {
                moveTo(size.width * 0.26f, size.height * 0.52f)
                lineTo(size.width * 0.44f, size.height * 0.70f)
                lineTo(size.width * 0.76f, size.height * 0.34f)
            }
            drawPath(
                path = tick,
                color = Color.White,
                style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        } else {
            drawRoundRect(
                color = mutedTint,
                topLeft = Offset(inset, inset),
                size = boxSize,
                cornerRadius = cr,
                style = Stroke(width = sw)
            )
        }
    }
}

@Composable
internal fun PendingTinyCheckGlyph(
    tint: Color,
    modifier: Modifier = Modifier.size(10.dp)
) {
    Canvas(modifier) {
        val tick = Path().apply {
            moveTo(size.width * 0.16f, size.height * 0.52f)
            lineTo(size.width * 0.42f, size.height * 0.78f)
            lineTo(size.width * 0.86f, size.height * 0.24f)
        }
        drawPath(
            path = tick,
            color = tint,
            style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

@Composable
internal fun PendingOpinionQuillGlyph(
    tint: Color,
    modifier: Modifier = Modifier.size(16.dp)
) {
    Canvas(modifier) {
        val sw = 1.4.dp.toPx()
        val w = size.width
        val h = size.height
        val nib = Path().apply {
            moveTo(w * 0.20f, h * 0.80f)
            lineTo(w * 0.26f, h * 0.58f)
            lineTo(w * 0.68f, h * 0.16f)
            lineTo(w * 0.84f, h * 0.32f)
            lineTo(w * 0.42f, h * 0.74f)
            close()
        }
        drawPath(nib, tint, style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawLine(
            color = tint,
            start = Offset(w * 0.20f, h * 0.86f),
            end = Offset(w * 0.82f, h * 0.86f),
            strokeWidth = sw * 0.9f,
            cap = StrokeCap.Round
        )
    }
}

@Composable
internal fun PendingShieldGlyph(
    tint: Color,
    modifier: Modifier = Modifier.size(13.dp)
) {
    Canvas(modifier) {
        val sw = 1.35.dp.toPx()
        val w = size.width
        val h = size.height
        val shield = Path().apply {
            moveTo(w * 0.50f, h * 0.10f)
            lineTo(w * 0.86f, h * 0.24f)
            lineTo(w * 0.82f, h * 0.56f)
            quadraticTo(w * 0.72f, h * 0.80f, w * 0.50f, h * 0.92f)
            quadraticTo(w * 0.28f, h * 0.80f, w * 0.18f, h * 0.56f)
            lineTo(w * 0.14f, h * 0.24f)
            close()
        }
        drawPath(shield, tint, style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
internal fun PendingLockGlyph(
    tint: Color,
    modifier: Modifier = Modifier.size(12.5.dp)
) {
    Canvas(modifier) {
        val sw = 1.3.dp.toPx()
        val w = size.width
        val h = size.height
        val shackle = Path().apply {
            moveTo(w * 0.32f, h * 0.46f)
            lineTo(w * 0.32f, h * 0.32f)
            quadraticTo(w * 0.32f, h * 0.14f, w * 0.50f, h * 0.14f)
            quadraticTo(w * 0.68f, h * 0.14f, w * 0.68f, h * 0.32f)
            lineTo(w * 0.68f, h * 0.46f)
        }
        drawPath(shackle, tint, style = Stroke(width = sw, cap = StrokeCap.Round))
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.20f, h * 0.46f),
            size = Size(w * 0.60f, h * 0.42f),
            cornerRadius = CornerRadius(2.2.dp.toPx(), 2.2.dp.toPx()),
            style = Stroke(width = sw)
        )
    }
}
