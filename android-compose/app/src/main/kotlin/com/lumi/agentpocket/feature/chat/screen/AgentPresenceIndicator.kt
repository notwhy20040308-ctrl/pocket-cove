package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Slim, lightweight frameless back chevron for the chat top bar (ISS-261).
 * Pure Canvas geometry with zero backdrop or skin-boolean dependencies.
 */
@Composable
internal fun ChatTopBarBackChevronIcon(
    tint: Color,
    size: Dp = 16.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val sw = 1.8.dp.toPx()
        val path = Path().apply {
            moveTo(this@Canvas.size.width * 0.66f, this@Canvas.size.height * 0.16f)
            lineTo(this@Canvas.size.width * 0.30f, this@Canvas.size.height * 0.50f)
            lineTo(this@Canvas.size.width * 0.66f, this@Canvas.size.height * 0.84f)
        }
        drawPath(
            path = path,
            color = tint,
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}
