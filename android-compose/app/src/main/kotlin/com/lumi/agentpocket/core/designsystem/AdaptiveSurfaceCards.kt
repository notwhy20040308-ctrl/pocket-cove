package com.lumi.agentpocket

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle

/**
 * App-wide four-state adaptive surface & grouping primitives shared across Liquid Glass (day/night)
 * and Paper Journal (day/night) skins.
 */
internal enum class HubGroupPosition {
    IN_CONTAINER,
    SINGLE,
    FIRST,
    MIDDLE,
    LAST
}

internal fun hubPositionFor(index: Int, total: Int): HubGroupPosition = when {
    total <= 1 -> HubGroupPosition.SINGLE
    index == 0 -> HubGroupPosition.FIRST
    index == total - 1 -> HubGroupPosition.LAST
    else -> HubGroupPosition.MIDDLE
}

internal fun hubDividerColor(night: Boolean, theme: AdaptiveSheetTokens): Color = when {
    theme.paper -> JournalPaper.rule(night).copy(alpha = if (night) 0.78f else 0.72f)
    night -> Color.White.copy(alpha = 0.08f)
    else -> theme.inkMain.copy(alpha = 0.075f)
}

internal fun hubContainerBorderColor(night: Boolean, theme: AdaptiveSheetTokens): Color = when {
    theme.paper -> JournalPaper.rule(night)
    night -> Color.White.copy(alpha = 0.20f)
    else -> Color.White.copy(alpha = 0.78f)
}

internal fun hubContainerFillColor(night: Boolean, theme: AdaptiveSheetTokens): Color = when {
    theme.paper -> JournalPaper.card(night)
    night -> Color(0xFF0C1322).copy(alpha = 0.50f)
    else -> Color.White.copy(alpha = 0.40f)
}

@Composable
internal fun HubInsetDivider(
    night: Boolean,
    theme: AdaptiveSheetTokens,
    startInset: Dp = 30.dp,
    endInset: Dp = 14.dp
) {
    HorizontalDivider(
        modifier = Modifier.padding(start = startInset, end = endInset),
        thickness = 0.5.dp,
        color = hubDividerColor(night, theme)
    )
}

internal fun Modifier.hubGroupSurface(
    night: Boolean,
    theme: AdaptiveSheetTokens,
    glassCorner: Dp = 18.dp,
    paperCorner: Dp = 8.dp
): Modifier {
    if (theme.paper) {
        val shape = RoundedCornerShape(paperCorner)
        val shadowCol = JournalPaper.shadow(night)
        val bg = JournalPaper.card(night)
        val borderCol = JournalPaper.rule(night)
        val grain = PaperTextureCache.overlayBrush(night)
        return this
            .drawBehind {
                val r = paperCorner.toPx()
                val off = 2.5.dp.toPx()
                drawRoundRect(
                    color = shadowCol,
                    topLeft = Offset(off, off),
                    size = size,
                    cornerRadius = CornerRadius(r, r)
                )
            }
            .clip(shape)
            .drawWithContent {
                drawRect(color = bg)
                if (grain != null) drawRect(brush = grain)
                drawContent()
                val outline = shape.createOutline(size, layoutDirection, this)
                drawOutline(outline = outline, color = borderCol, style = Stroke(width = 1.dp.toPx()))
            }
    }
    val shape = ContinuousRoundedRectangle(glassCorner)
    val borderCol = hubContainerBorderColor(night, theme)
    return this
        .clip(shape)
        .drawWithContent {
            val w = size.width.coerceAtLeast(1f)
            val h = size.height.coerceAtLeast(1f)
            val outline = shape.createOutline(size, layoutDirection, this)
            val bodyBrush = if (night) {
                Brush.verticalGradient(
                    0.00f to Color(0xFF121B2E).copy(alpha = 0.56f),
                    0.50f to Color(0xFF090F1D).copy(alpha = 0.44f),
                    1.00f to Color(0xFF0D1526).copy(alpha = 0.50f)
                )
            } else {
                Brush.verticalGradient(
                    0.00f to Color.White.copy(alpha = 0.46f),
                    0.48f to Color.White.copy(alpha = 0.30f),
                    1.00f to Color(0xFFF5FAFF).copy(alpha = 0.40f)
                )
            }
            drawOutline(outline = outline, brush = bodyBrush)
            val sheenH = minOf(h, 42.dp.toPx())
            val sheenStop = (sheenH / h).coerceIn(0.05f, 1f)
            drawOutline(
                outline = outline,
                brush = Brush.verticalGradient(
                    0.00f to Color.White.copy(alpha = if (night) 0.14f else 0.44f),
                    sheenStop to Color.Transparent,
                    0.82f to Color.Transparent,
                    1.00f to Color(0xFFE0F2FE).copy(alpha = if (night) 0.08f else 0.22f)
                )
            )
            drawContent()
            drawOutline(
                outline = outline,
                brush = Brush.linearGradient(
                    0.00f to Color.White.copy(alpha = if (night) 0.46f else 0.96f),
                    0.42f to theme.accent.copy(alpha = if (night) 0.30f else 0.28f),
                    0.78f to Color(0xFF7DD3FC).copy(alpha = if (night) 0.22f else 0.34f),
                    1.00f to borderCol,
                    start = Offset(0f, 0f),
                    end = Offset(w * 0.90f, h)
                ),
                style = Stroke(width = 1.0.dp.toPx())
            )
        }
}

@Composable
internal fun HubGroupCard(
    night: Boolean,
    theme: AdaptiveSheetTokens,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .hubGroupSurface(night = night, theme = theme),
        content = content
    )
}

internal fun Modifier.hubGroupedRowSurface(
    position: HubGroupPosition,
    night: Boolean,
    theme: AdaptiveSheetTokens,
    dividerStartInset: Dp = 30.dp
): Modifier {
    if (position == HubGroupPosition.IN_CONTAINER) return this
    val corner = if (theme.paper) 8.dp else 18.dp
    val shape = when (position) {
        HubGroupPosition.SINGLE -> if (theme.paper) RoundedCornerShape(corner) else ContinuousRoundedRectangle(corner)
        HubGroupPosition.FIRST -> if (theme.paper) {
            RoundedCornerShape(topStart = corner, topEnd = corner, bottomStart = 0.dp, bottomEnd = 0.dp)
        } else {
            ContinuousRoundedRectangle(topStart = corner, topEnd = corner, bottomStart = 0.dp, bottomEnd = 0.dp)
        }
        HubGroupPosition.LAST -> if (theme.paper) {
            RoundedCornerShape(topStart = 0.dp, topEnd = 0.dp, bottomStart = corner, bottomEnd = corner)
        } else {
            ContinuousRoundedRectangle(topStart = 0.dp, topEnd = 0.dp, bottomStart = corner, bottomEnd = corner)
        }
        HubGroupPosition.MIDDLE, HubGroupPosition.IN_CONTAINER -> RoundedCornerShape(0.dp)
    }
    val fill = hubContainerFillColor(night, theme)
    val borderCol = hubContainerBorderColor(night, theme)
    val divCol = hubDividerColor(night, theme)
    val strokeDp = if (theme.paper) 1.dp else 0.75.dp
    val paperGrain = if (theme.paper) PaperTextureCache.overlayBrush(night) else null

    return this
        .clip(shape)
        .drawWithContent {
            val w = size.width
            val h = size.height
            val r = corner.toPx().coerceAtMost(minOf(w, h) * 0.5f)
            val strokePx = strokeDp.toPx()
            val half = strokePx * 0.5f

            drawRect(color = fill)
            if (paperGrain != null) {
                drawRect(brush = paperGrain)
            } else if (position == HubGroupPosition.SINGLE || position == HubGroupPosition.FIRST) {
                val sheenH = minOf(h, 30.dp.toPx())
                drawRect(
                    brush = Brush.verticalGradient(
                        0.0f to Color.White.copy(alpha = if (night) 0.075f else 0.34f),
                        1.0f to Color.Transparent,
                        startY = 0f,
                        endY = sheenH
                    ),
                    size = Size(w, sheenH)
                )
            }

            drawContent()

            when (position) {
                HubGroupPosition.SINGLE -> {
                    val outline = shape.createOutline(size, layoutDirection, this)
                    drawOutline(outline = outline, color = borderCol, style = Stroke(width = strokePx))
                }
                HubGroupPosition.FIRST -> {
                    val path = Path().apply {
                        moveTo(half, h)
                        lineTo(half, r)
                        arcTo(Rect(half, half, r * 2 - half, r * 2 - half), 180f, 90f, false)
                        lineTo(w - r, half)
                        arcTo(Rect(w - r * 2 + half, half, w - half, r * 2 - half), 270f, 90f, false)
                        lineTo(w - half, h)
                    }
                    drawPath(path = path, color = borderCol, style = Stroke(width = strokePx))
                }
                HubGroupPosition.MIDDLE -> {
                    drawLine(borderCol, Offset(half, 0f), Offset(half, h), strokeWidth = strokePx)
                    drawLine(borderCol, Offset(w - half, 0f), Offset(w - half, h), strokeWidth = strokePx)
                }
                HubGroupPosition.LAST -> {
                    val path = Path().apply {
                        moveTo(half, 0f)
                        lineTo(half, h - r)
                        arcTo(Rect(half, h - r * 2 + half, r * 2 - half, h - half), 180f, -90f, false)
                        lineTo(w - r, h - half)
                        arcTo(Rect(w - r * 2 + half, h - r * 2 + half, w - half, h - half), 90f, -90f, false)
                        lineTo(w - half, 0f)
                    }
                    drawPath(path = path, color = borderCol, style = Stroke(width = strokePx))
                }
                HubGroupPosition.IN_CONTAINER -> Unit
            }

            if (position == HubGroupPosition.FIRST || position == HubGroupPosition.MIDDLE) {
                val divY = h - 0.25.dp.toPx()
                val startX = dividerStartInset.toPx().coerceAtMost(w * 0.5f)
                val endX = (w - 14.dp.toPx()).coerceAtLeast(startX)
                drawLine(divCol, Offset(startX, divY), Offset(endX, divY), strokeWidth = 0.5.dp.toPx())
            }
        }
}

@Composable
internal fun HubDisclosureArrow(expanded: Boolean, color: Color, size: Dp = 15.dp) {
    val rotation by animateFloatAsState(if (expanded) 180f else 0f, tween(200), label = "展开方向")
    Icon(Icons.Rounded.KeyboardArrowDown, null, Modifier.size(size).rotate(rotation), tint = color)
}

@Composable
internal fun HubGroupHeading(
    title: String,
    count: Int,
    expanded: Boolean,
    theme: AdaptiveSheetTokens,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    toggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(6.dp))
                .clickable(onClick = toggle)
                .padding(vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text(
                text = title,
                fontSize = 12.5.sp,
                lineHeight = 16.sp,
                fontWeight = if (theme.paper) FontWeight.Bold else FontWeight.SemiBold,
                letterSpacing = 0.35.sp,
                color = theme.inkMain.copy(alpha = 0.74f)
            )
            Text(
                text = "· $count",
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
                color = theme.inkSub.copy(alpha = 0.78f)
            )
            HubDisclosureArrow(expanded, theme.inkSub.copy(alpha = 0.62f), size = 14.dp)
        }
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            Text(
                text = actionLabel,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
                color = theme.accent,
                maxLines = 1,
                modifier = Modifier
                    .clip(ContinuousCapsule)
                    .clickable(onClick = onAction)
                    .padding(horizontal = 6.dp, vertical = 3.dp)
            )
        }
    }
}

@Composable
internal fun OverviewEmptyRow(label: String, theme: AdaptiveSheetTokens) {
    Text(
        text = label,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 14.dp),
        color = theme.inkSub,
        fontSize = 12.sp,
        lineHeight = 17.sp
    )
}
