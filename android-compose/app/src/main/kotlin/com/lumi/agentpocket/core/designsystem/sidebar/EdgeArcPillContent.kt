package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R

@Composable
internal fun EdgeHubPillContent(
    iconColor: Color,
    labelColor: Color,
    armed: Boolean,
    goalVariant: Boolean = false,
    label: String? = null,
) {
    Row(
        modifier = Modifier.padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (goalVariant) {
            EdgeGoalTargetIcon(tint = iconColor)
        } else {
            EdgeHubGridIcon(tint = iconColor)
        }
        Text(
            text = label ?: stringResource(R.string.chat_edge_hub_pull),
            color = labelColor,
            fontSize = 13.sp,
            lineHeight = 17.sp,
            fontWeight = if (armed) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun EdgeGoalTargetIcon(
    tint: Color,
) {
    Canvas(Modifier.size(15.dp)) {
        val center = Offset(size.width * 0.5f, size.height * 0.5f)
        drawCircle(
            color = tint.copy(alpha = 0.92f),
            radius = size.minDimension * 0.40f,
            center = center,
            style = Stroke(width = 1.45.dp.toPx()),
        )
        drawCircle(
            color = tint,
            radius = size.minDimension * 0.16f,
            center = center,
        )
    }
}

@Composable
private fun EdgeHubGridIcon(
    tint: Color,
) {
    Canvas(Modifier.size(15.dp)) {
        val w = size.width
        val stroke = Stroke(width = 1.55.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val cell = w * 0.33f
        val r = CornerRadius(1.8.dp.toPx())
        val gap = w * 0.14f
        val inset = (w - cell * 2f - gap) / 2f
        drawRoundRect(tint, Offset(inset, inset), Size(cell, cell), r, style = stroke)
        drawRoundRect(tint, Offset(inset + cell + gap, inset), Size(cell, cell), r, style = stroke)
        drawRoundRect(tint, Offset(inset, inset + cell + gap), Size(cell, cell), r, style = stroke)
        drawRoundRect(tint, Offset(inset + cell + gap, inset + cell + gap), Size(cell, cell), r, style = stroke)
    }
}
