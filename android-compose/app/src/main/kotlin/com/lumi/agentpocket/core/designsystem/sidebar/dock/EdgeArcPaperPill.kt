package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.skin.paper.PaperMaterialSource

@Composable
internal fun PaperEdgeArcPill(
    armed: Boolean,
    night: Boolean,
    palette: String,
    goalVariant: Boolean = false,
    goalActive: Boolean = false,
    scheduledVariant: Boolean = false,
    docsVariant: Boolean = false,
    compactHeight: Boolean = false,
    label: String? = null,
) {
    val goalSpec = remember(night, palette, goalVariant, goalActive, scheduledVariant, docsVariant, armed) {
        when {
            scheduledVariant -> resolveEdgeArcScheduledPillVisualSpec(
                paper = true,
                night = night,
                palette = palette,
                armed = armed,
            )
            docsVariant -> resolveEdgeArcDocsPillVisualSpec(
                paper = true,
                night = night,
                palette = palette,
                armed = armed,
            )
            goalVariant -> resolveEdgeArcGoalPillVisualSpec(
                paper = true,
                night = night,
                palette = palette,
                goalModeActive = goalActive,
                armed = armed,
            )
            else -> null
        }
    }
    val paperStock = PaperMaterialSource.resolve(night)
    val stamp = paperStock.stamp(palette)
    val ink = paperStock.ink
    val onSeal = paperStock.onSeal
    val pillShape = RoundedCornerShape(10.dp)
    val labelColor = goalSpec?.labelColor ?: if (armed) onSeal else ink
    val iconColor = goalSpec?.iconColor ?: if (armed) onSeal else stamp
    val armedFill = goalSpec?.surfaceFill ?: stamp
    val borderColor = goalSpec?.borderColor ?: lerp(stamp, onSeal, 0.36f).copy(alpha = 0.84f)
    val borderWidthDp = goalSpec?.borderWidthDp ?: 1.1f
    val accentEdge = when {
        armed -> armedFill
        goalSpec != null && goalSpec.useActiveGoalAccent -> goalSpec.borderColor
        else -> null
    }
    val bevelColor = if (night) Color(0xFFFFF6E5).copy(alpha = 0.14f) else Color(0xFFFFFDF8).copy(alpha = 0.72f)
    val curlShadow = paperStock.shadow.copy(alpha = if (armed) 0.24f else 0.16f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                val corner = 10.dp.toPx()
                drawRoundRect(
                    color = curlShadow,
                    topLeft = Offset(0f, if (armed) 3.dp.toPx() else 2.dp.toPx()),
                    size = size,
                    cornerRadius = CornerRadius(corner),
                )
            }
            .journalCard(
                night = night,
                cornerRadius = 10.dp,
                note = !armed,
                accentEdge = accentEdge,
                stackedShadow = true,
            )
            .drawWithCache {
                val outline = pillShape.createOutline(size, layoutDirection, this)
                val topRimBrush = Brush.verticalGradient(
                    0.00f to bevelColor,
                    0.42f to Color.Transparent,
                )
                val topRimStroke = Stroke(width = 0.75.dp.toPx())
                onDrawWithContent {
                    drawContent()
                    drawOutline(outline = outline, brush = topRimBrush, style = topRimStroke)
                }
            }
            .then(
                when {
                    armed -> Modifier
                        .clip(pillShape)
                        .background(armedFill)
                        .border(borderWidthDp.dp, borderColor, pillShape)
                    goalSpec != null -> Modifier.border(borderWidthDp.dp, borderColor, pillShape)
                    else -> Modifier
                }
            ),
        contentAlignment = Alignment.Center,
    ) {
        EdgeHubPillContent(
            iconColor = iconColor,
            labelColor = labelColor,
            armed = armed,
            goalVariant = goalVariant,
            scheduledVariant = scheduledVariant,
            docsVariant = docsVariant,
            compactHeight = compactHeight,
            label = label,
        )
    }
}
