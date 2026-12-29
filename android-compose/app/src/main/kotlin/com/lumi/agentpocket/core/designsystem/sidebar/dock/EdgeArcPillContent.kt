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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R

@Composable
internal fun EdgeHubPillContent(
    iconColor: Color,
    labelColor: Color,
    armed: Boolean,
    goalVariant: Boolean = false,
    scheduledVariant: Boolean = false,
    docsVariant: Boolean = false,
    compactHeight: Boolean = false,
    label: String? = null,
) {
    val iconSize = if (compactHeight) 13.dp else 15.dp
    Row(
        modifier = Modifier.padding(horizontal = if (compactHeight) 10.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compactHeight) 5.dp else 6.dp),
    ) {
        when {
            scheduledVariant -> ScheduledClockIcon(tint = iconColor, sizeDp = if (compactHeight) 13.dp else 14.5.dp, strokeWidthDp = 1.4.dp)
            docsVariant -> EdgeDocsPageIcon(tint = iconColor, sizeDp = iconSize)
            goalVariant -> EdgeGoalTargetIcon(tint = iconColor, sizeDp = iconSize)
            else -> EdgeHubGridIcon(tint = iconColor, sizeDp = iconSize)
        }
        Text(
            text = label ?: stringResource(R.string.chat_edge_hub_pull),
            color = labelColor,
            fontSize = if (compactHeight) 11.5.sp else 13.sp,
            lineHeight = if (compactHeight) 14.sp else 17.sp,
            fontWeight = if (armed) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
internal fun EdgeDocsPageIcon(
    tint: Color,
    sizeDp: Dp = 15.dp,
) {
    Canvas(Modifier.size(sizeDp)) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = 1.45.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val insetX = w * 0.16f
        val insetY = h * 0.10f
        val pageW = w - insetX * 2f
        val pageH = h - insetY * 2f
        drawRoundRect(
            color = tint,
            topLeft = Offset(insetX, insetY),
            size = Size(pageW, pageH),
            cornerRadius = CornerRadius(2.2.dp.toPx()),
            style = stroke,
        )
        val lineLeft = insetX + pageW * 0.22f
        val lineRight = insetX + pageW * 0.78f
        val shortRight = insetX + pageW * 0.58f
        val lineStroke = 1.3.dp.toPx()
        drawLine(tint, Offset(lineLeft, insetY + pageH * 0.34f), Offset(lineRight, insetY + pageH * 0.34f), lineStroke, StrokeCap.Round)
        drawLine(tint, Offset(lineLeft, insetY + pageH * 0.54f), Offset(lineRight, insetY + pageH * 0.54f), lineStroke, StrokeCap.Round)
        drawLine(tint, Offset(lineLeft, insetY + pageH * 0.74f), Offset(shortRight, insetY + pageH * 0.74f), lineStroke, StrokeCap.Round)
    }
}

@Composable
private fun EdgeGoalTargetIcon(
    tint: Color,
    sizeDp: Dp = 15.dp,
) {
    GoalFlagIcon(
        tint = tint,
        fillTint = tint,
        sizeDp = sizeDp,
        strokeWidthDp = 1.4.dp
    )
}

@Composable
private fun EdgeHubGridIcon(
    tint: Color,
    sizeDp: Dp = 15.dp,
) {
    Canvas(Modifier.size(sizeDp)) {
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
