package com.lumi.agentpocket.ui.components.data

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiColorBudgetPolicy

/**
 * Strictly neutral monochrome progress bar for context window occupancy and similar
 * informational ratios (v3.1 B0). Never turns amber or red at 80%/90%/100%.
 */
@Composable
public fun PocketNeutralProgressBar(
    fraction: Float,
    modifier: Modifier = Modifier,
    thresholdFraction: Float? = null,
    height: Dp = 8.5.dp,
    description: String? = null,
) {
    val tokens = LocalUiSkinTokens.current
    val clamped = fraction.coerceIn(0f, 1f)
    val clampedTick = thresholdFraction?.coerceIn(0.05f, 0.98f)
    val trackColor = UiColorBudgetPolicy.resolveContextProgressTrack(tokens)
    val fillColor = UiColorBudgetPolicy.resolveContextProgressFill(tokens)
    val tickColor = UiColorBudgetPolicy.resolveContextThresholdTick(tokens)
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .then(if (!description.isNullOrBlank()) Modifier.semantics { contentDescription = description } else Modifier),
    ) {
        val radius = CornerRadius(size.height / 2f, size.height / 2f)
        drawRoundRect(color = trackColor, cornerRadius = radius)
        if (clamped > 0f) {
            drawRoundRect(
                color = fillColor,
                size = Size((size.width * clamped).coerceAtLeast(size.height), size.height),
                cornerRadius = radius,
            )
        }
        if (clampedTick != null) {
            val x = size.width * clampedTick
            drawLine(
                color = tickColor,
                start = Offset(x, 0f),
                end = Offset(x, size.height),
                strokeWidth = 2.dp.toPx(),
            )
        }
    }
}
