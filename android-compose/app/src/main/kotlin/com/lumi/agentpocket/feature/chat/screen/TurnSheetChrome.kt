package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val VISIBLE_TURN_STATUSES = setOf(
    "running",
    "streaming",
    "waiting",
    "queued",
    "accepted",
    "applied",
    "uncertain",
    "failed",
    "cancelled",
    "rejected",
    "error",
    "unknown",
)

private fun turnInspectorStatusLabel(norm: String): String = when (norm) {
    "running", "streaming" -> "运行中"
    "unknown" -> "状态待同步"
    "waiting" -> "等待中"
    "accepted" -> "已到 PC"
    "queued" -> "等待发送"
    "applied" -> "窗口接手"
    "uncertain" -> "结果待核对"
    "failed" -> "发送失败"
    "cancelled" -> "已撤回"
    "rejected", "error" -> "异常"
    else -> ""
}

/**
 * Formats turn header metadata using an explicit active/pending/error whitelist so completed or
 * idle turns never leak fallback "空闲" labels next to the turn badge.
 */
internal fun formatTurnInspectorMeta(status: String, displayRef: String): String {
    val norm = status.trim().lowercase()
    val statusPart = if (norm in VISIBLE_TURN_STATUSES) turnInspectorStatusLabel(norm) else ""
    return buildString {
        if (statusPart.isNotEmpty()) append(statusPart)
        if (displayRef.isNotEmpty()) {
            if (isNotEmpty()) append(" · ")
            append(displayRef)
        }
    }
}

internal data class TurnDockItem(
    val label: String,
    val tint: Color,
    val icon: @Composable (Color) -> Unit,
    val onClick: () -> Unit,
)

@Composable
internal fun TurnInspectorDockRow(
    items: List<TurnDockItem>,
    dividerColor: Color,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(38.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        items.forEachIndexed { idx, item ->
            if (idx > 0) {
                Box(
                    modifier = Modifier
                        .width(0.6.dp)
                        .height(18.dp)
                        .background(dividerColor)
                )
            }
            TurnInspectorDockCell(item)
        }
    }
}

@Composable
private fun RowScope.TurnInspectorDockCell(item: TurnDockItem) {
    Row(
        modifier = Modifier
            .weight(1f)
            .height(38.dp)
            .clickable(onClick = item.onClick)
            .padding(horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        item.icon(item.tint)
        Text(
            text = item.label,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = item.tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun TurnCopyIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(13.5.dp)) {
        val stroke = Stroke(width = 1.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val w = size.width
        val h = size.height
        val r = CornerRadius(2.dp.toPx(), 2.dp.toPx())
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.32f, h * 0.28f),
            size = Size(w * 0.56f, h * 0.62f),
            cornerRadius = r,
            style = stroke
        )
        val backPath = Path().apply {
            moveTo(w * 0.68f, h * 0.26f)
            lineTo(w * 0.68f, h * 0.14f)
            lineTo(w * 0.16f, h * 0.14f)
            lineTo(w * 0.16f, h * 0.72f)
            lineTo(w * 0.30f, h * 0.72f)
        }
        drawPath(backPath, color = tint, style = stroke)
    }
}

@Composable
internal fun TurnQuoteIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(13.5.dp)) {
        val stroke = Stroke(width = 1.45.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val w = size.width
        val h = size.height
        drawLine(tint, Offset(w * 0.16f, h * 0.20f), Offset(w * 0.16f, h * 0.80f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.38f, h * 0.30f), Offset(w * 0.86f, h * 0.30f), strokeWidth = stroke.width, cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.38f, h * 0.56f), Offset(w * 0.76f, h * 0.56f), strokeWidth = stroke.width, cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.38f, h * 0.80f), Offset(w * 0.60f, h * 0.80f), strokeWidth = stroke.width, cap = StrokeCap.Round)
    }
}

@Composable
internal fun TurnProcessIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(13.5.dp)) {
        val sw = 1.4.dp.toPx()
        val w = size.width
        val h = size.height
        val r = 1.8.dp.toPx()
        drawCircle(tint, radius = r, center = Offset(w * 0.26f, h * 0.24f), style = Stroke(sw))
        drawCircle(tint, radius = r, center = Offset(w * 0.26f, h * 0.76f), style = Stroke(sw))
        drawLine(tint, Offset(w * 0.26f, h * 0.38f), Offset(w * 0.26f, h * 0.62f), strokeWidth = sw, cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.48f, h * 0.24f), Offset(w * 0.86f, h * 0.24f), strokeWidth = sw, cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.48f, h * 0.76f), Offset(w * 0.80f, h * 0.76f), strokeWidth = sw, cap = StrokeCap.Round)
    }
}

@Composable
internal fun TurnRetryIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(13.dp)) {
        val sw = 1.45.dp.toPx()
        val pad = size.width * 0.14f
        drawArc(
            color = tint,
            startAngle = -55f,
            sweepAngle = 290f,
            useCenter = false,
            topLeft = Offset(pad, pad),
            size = Size(size.width - pad * 2f, size.height - pad * 2f),
            style = Stroke(width = sw, cap = StrokeCap.Round)
        )
        val arrow = Path().apply {
            moveTo(size.width * 0.64f, size.height * 0.12f)
            lineTo(size.width * 0.86f, size.height * 0.24f)
            lineTo(size.width * 0.68f, size.height * 0.40f)
        }
        drawPath(arrow, color = tint, style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
internal fun TurnEditIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(13.dp)) {
        val sw = 1.4.dp.toPx()
        val w = size.width
        val h = size.height
        val pen = Path().apply {
            moveTo(w * 0.20f, h * 0.80f)
            lineTo(w * 0.26f, h * 0.58f)
            lineTo(w * 0.68f, h * 0.16f)
            lineTo(w * 0.84f, h * 0.32f)
            lineTo(w * 0.42f, h * 0.74f)
            close()
        }
        drawPath(pen, color = tint, style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
internal fun TurnRollbackIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(13.dp)) {
        val sw = 1.45.dp.toPx()
        val w = size.width
        val h = size.height
        val arrow = Path().apply {
            moveTo(w * 0.38f, h * 0.20f)
            lineTo(w * 0.16f, h * 0.40f)
            lineTo(w * 0.38f, h * 0.60f)
        }
        drawPath(arrow, color = tint, style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        val curve = Path().apply {
            moveTo(w * 0.18f, h * 0.40f)
            lineTo(w * 0.62f, h * 0.40f)
            quadraticTo(w * 0.86f, h * 0.40f, w * 0.86f, h * 0.62f)
            quadraticTo(w * 0.86f, h * 0.82f, w * 0.60f, h * 0.82f)
            lineTo(w * 0.38f, h * 0.82f)
        }
        drawPath(curve, color = tint, style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
