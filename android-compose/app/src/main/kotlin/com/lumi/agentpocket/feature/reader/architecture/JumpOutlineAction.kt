package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

internal fun ChatContinuity.openOutline(fetchOutline: () -> Unit) {
    if (showOutlineSheet.value) return
    showOutlineSheet.value = true
    fetchOutline()
}

/**
 * Compact pure-vector previous-user-turn jump action (IDEA-022 / P-S8).
 * Zero `GlassProbe` hits so Liquid Glass and Paper Journal capsules share identical crisp geometry.
 */
@Composable
internal fun JumpPrevTurnAction(
    enabled: Boolean,
    tint: Color,
    disabledTint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val iconColor = if (enabled) tint else disabledTint
    val desc = stringResource(R.string.chat_jump_prev_turn)
    val chipShape = LocalUiSkinTokens.current.shapes.chip
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(width = 42.dp, height = 40.dp)
            .clip(chipShape)
            .semantics { contentDescription = desc }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    ) {
        Canvas(Modifier.size(15.5.dp)) {
            val sw = 1.65.dp.toPx()
            val cx = size.width * 0.50f
            drawLine(
                color = iconColor,
                start = Offset(cx, size.height * 0.80f),
                end = Offset(cx, size.height * 0.22f),
                strokeWidth = sw,
                cap = StrokeCap.Round
            )
            val chevron = Path().apply {
                moveTo(size.width * 0.22f, size.height * 0.46f)
                lineTo(cx, size.height * 0.20f)
                lineTo(size.width * 0.78f, size.height * 0.46f)
            }
            drawPath(
                path = chevron,
                color = iconColor,
                style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        }
    }
}

/**
 * Compact pure-vector next-user-turn jump action (P-2D6).
 * Steps forward one main question without jumping straight to the bottom of the stream.
 */
@Composable
internal fun JumpNextTurnAction(
    enabled: Boolean,
    tint: Color,
    disabledTint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val iconColor = if (enabled) tint else disabledTint
    val desc = stringResource(R.string.chat_jump_next_turn)
    val chipShape = LocalUiSkinTokens.current.shapes.chip
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(width = 42.dp, height = 40.dp)
            .clip(chipShape)
            .semantics { contentDescription = desc }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    ) {
        Canvas(Modifier.size(15.5.dp)) {
            val sw = 1.65.dp.toPx()
            val cx = size.width * 0.50f
            drawLine(
                color = iconColor,
                start = Offset(cx, size.height * 0.20f),
                end = Offset(cx, size.height * 0.78f),
                strokeWidth = sw,
                cap = StrokeCap.Round
            )
            val chevron = Path().apply {
                moveTo(size.width * 0.22f, size.height * 0.54f)
                lineTo(cx, size.height * 0.80f)
                lineTo(size.width * 0.78f, size.height * 0.54f)
            }
            drawPath(
                path = chevron,
                color = iconColor,
                style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        }
    }
}

/**
 * Compact pure-vector Session Outline index trigger inside the floating jump capsule (IDEA-022 / P-S8).
 * Renders a crisp bulleted-outline vector glyph with full accessibility semantics.
 */
@Composable
internal fun JumpOutlineAction(
    ink: Color,
    onOpenOutline: () -> Unit,
    modifier: Modifier = Modifier
) {
    val desc = stringResource(R.string.chat_jump_open_outline)
    val chipShape = LocalUiSkinTokens.current.shapes.chip
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(width = 42.dp, height = 40.dp)
            .clip(chipShape)
            .semantics { contentDescription = desc }
            .clickable(role = Role.Button, onClick = onOpenOutline)
    ) {
        Canvas(Modifier.size(15.5.dp)) {
            val sw = 1.65.dp.toPx()
            val dotR = 1.10.dp.toPx()
            val dotX = size.width * 0.18f
            val lineStart = size.width * 0.36f
            val ys = floatArrayOf(0.24f, 0.50f, 0.76f)
            val ends = floatArrayOf(0.86f, 0.86f, 0.70f)
            for (i in ys.indices) {
                val y = size.height * ys[i]
                drawCircle(color = ink, radius = dotR, center = Offset(dotX, y))
                drawLine(
                    color = ink,
                    start = Offset(lineStart, y),
                    end = Offset(size.width * ends[i], y),
                    strokeWidth = sw,
                    cap = StrokeCap.Round
                )
            }
        }
    }
}

/**
 * Compact pure-vector jump-to-latest action with an optional unread-reply live dot badge (IDEA-022 / P-S8).
 */
@Composable
internal fun JumpLatestAction(
    hasHiddenUpdates: Boolean,
    tint: Color,
    badgeColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val desc = stringResource(if (hasHiddenUpdates) R.string.chat_jump_latest_unread else R.string.chat_jump_latest)
    val chipShape = LocalUiSkinTokens.current.shapes.chip
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(width = 42.dp, height = 40.dp)
            .clip(chipShape)
            .semantics { contentDescription = desc }
            .clickable(role = Role.Button, onClick = onClick)
    ) {
        Canvas(Modifier.size(15.5.dp)) {
            val sw = 1.65.dp.toPx()
            val cx = size.width * 0.50f
            drawLine(
                color = tint,
                start = Offset(cx, size.height * 0.16f),
                end = Offset(cx, size.height * 0.66f),
                strokeWidth = sw,
                cap = StrokeCap.Round
            )
            val chevron = Path().apply {
                moveTo(size.width * 0.24f, size.height * 0.44f)
                lineTo(cx, size.height * 0.68f)
                lineTo(size.width * 0.76f, size.height * 0.44f)
            }
            drawPath(
                path = chevron,
                color = tint,
                style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
            drawLine(
                color = tint,
                start = Offset(size.width * 0.22f, size.height * 0.85f),
                end = Offset(size.width * 0.78f, size.height * 0.85f),
                strokeWidth = sw,
                cap = StrokeCap.Round
            )
        }
        if (hasHiddenUpdates) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = (-9).dp, y = 8.dp)
                    .size(5.5.dp)
                    .clip(CircleShape)
                    .background(badgeColor)
            )
        }
    }
}
