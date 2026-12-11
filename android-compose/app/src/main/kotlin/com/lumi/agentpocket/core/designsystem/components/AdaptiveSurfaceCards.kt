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
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.ZeroCornerSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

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

internal fun hubDividerColor(night: Boolean, theme: UiSkinTokens): Color =
    theme.colors.divider.copy(alpha = if (night) 0.72f else 0.68f)

internal fun hubContainerBorderColor(
    @Suppress("UNUSED_PARAMETER") night: Boolean,
    theme: UiSkinTokens
): Color = theme.colors.divider

internal fun hubContainerFillColor(
    @Suppress("UNUSED_PARAMETER") night: Boolean,
    theme: UiSkinTokens
): Color = theme.colors.cardBg

@Composable
internal fun HubInsetDivider(
    night: Boolean,
    theme: UiSkinTokens,
    startInset: Dp = 30.dp,
    endInset: Dp = 14.dp
) {
    HorizontalDivider(
        modifier = Modifier.padding(start = startInset, end = endInset),
        thickness = 0.5.dp,
        color = hubDividerColor(night, theme)
    )
}

@Composable
internal fun Modifier.hubGroupSurface(
    night: Boolean,
    theme: UiSkinTokens,
    @Suppress("UNUSED_PARAMETER") glassCorner: Dp = 18.dp,
    @Suppress("UNUSED_PARAMETER") paperCorner: Dp = 8.dp
): Modifier {
    val provider = LocalUiSurfaceProvider.current
    val tokens = if (theme.night == night) {
        theme
    } else {
        remember(provider, night, theme.palette) {
            provider.resolveTokens(night = night, palette = theme.palette)
        }
    }
    return with(provider) {
        this@hubGroupSurface.groupedContainerSurface(
            tokens = tokens,
            cornerDp = Dp.Unspecified,
        )
    }
}

@Composable
internal fun HubGroupCard(
    night: Boolean,
    theme: UiSkinTokens,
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

private fun groupedRowShape(position: HubGroupPosition, baseShape: Shape): Shape = when (position) {
    HubGroupPosition.FIRST -> when (baseShape) {
        is CornerBasedShape -> baseShape.copy(bottomStart = ZeroCornerSize, bottomEnd = ZeroCornerSize)
        else -> RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)
    }
    HubGroupPosition.LAST -> when (baseShape) {
        is CornerBasedShape -> baseShape.copy(topStart = ZeroCornerSize, topEnd = ZeroCornerSize)
        else -> RoundedCornerShape(bottomStart = 12.dp, bottomEnd = 12.dp)
    }
    HubGroupPosition.MIDDLE -> RectangleShape
    HubGroupPosition.SINGLE,
    HubGroupPosition.IN_CONTAINER -> baseShape
}

@Composable
internal fun Modifier.hubGroupedRowSurface(
    position: HubGroupPosition,
    night: Boolean,
    theme: UiSkinTokens,
    dividerStartInset: Dp = 30.dp
): Modifier {
    if (position == HubGroupPosition.IN_CONTAINER) return this
    if (position == HubGroupPosition.SINGLE) {
        return this.hubGroupSurface(night = night, theme = theme)
    }
    val activeTokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val tokens = when {
        activeTokens.night == night -> activeTokens
        theme.night == night -> theme
        else -> remember(provider, night, activeTokens.palette) {
            provider.resolveTokens(night = night, palette = activeTokens.palette)
        }
    }
    val rowShape = remember(position, tokens.shapes.card) {
        groupedRowShape(position = position, baseShape = tokens.shapes.card)
    }
    val rowFill = tokens.colors.cardBg
    val borderColor = tokens.colors.divider.copy(alpha = if (night) 0.56f else 0.60f)
    val divCol = hubDividerColor(night, theme)
    val clipped = if (position == HubGroupPosition.MIDDLE) this else this.clip(rowShape)
    return clipped.drawWithCache {
        val strokePx = 0.75.dp.toPx()
        val halfStroke = strokePx * 0.5f
        val outline = if (position != HubGroupPosition.MIDDLE) {
            rowShape.createOutline(size, layoutDirection, this)
        } else null
        // Clipped rows hide the outer half of a centered outline stroke, so 2x renders an exact 0.75dp hairline inward.
        val borderStroke = if (outline != null) Stroke(width = strokePx * 2f) else null
        onDrawWithContent {
            drawRect(rowFill)
            drawContent()
            when (position) {
                HubGroupPosition.FIRST -> {
                    val cutY = (size.height - strokePx).coerceAtLeast(0f)
                    clipRect(left = 0f, top = 0f, right = size.width, bottom = cutY) {
                        drawOutline(outline = outline!!, color = borderColor, style = borderStroke!!)
                    }
                    if (cutY < size.height) {
                        drawLine(borderColor, Offset(halfStroke, cutY), Offset(halfStroke, size.height), strokeWidth = strokePx)
                        drawLine(borderColor, Offset(size.width - halfStroke, cutY), Offset(size.width - halfStroke, size.height), strokeWidth = strokePx)
                    }
                }
                HubGroupPosition.LAST -> {
                    val cutY = strokePx.coerceAtMost(size.height)
                    clipRect(left = 0f, top = cutY, right = size.width, bottom = size.height) {
                        drawOutline(outline = outline!!, color = borderColor, style = borderStroke!!)
                    }
                    if (cutY > 0f) {
                        drawLine(borderColor, Offset(halfStroke, 0f), Offset(halfStroke, cutY), strokeWidth = strokePx)
                        drawLine(borderColor, Offset(size.width - halfStroke, 0f), Offset(size.width - halfStroke, cutY), strokeWidth = strokePx)
                    }
                }
                HubGroupPosition.MIDDLE -> {
                    drawLine(borderColor, Offset(halfStroke, 0f), Offset(halfStroke, size.height), strokeWidth = strokePx)
                    drawLine(borderColor, Offset(size.width - halfStroke, 0f), Offset(size.width - halfStroke, size.height), strokeWidth = strokePx)
                }
                HubGroupPosition.SINGLE,
                HubGroupPosition.IN_CONTAINER -> Unit
            }
            if (position == HubGroupPosition.FIRST || position == HubGroupPosition.MIDDLE) {
                val divY = size.height - 0.25.dp.toPx()
                val startX = dividerStartInset.toPx().coerceAtMost(size.width * 0.5f)
                val endX = (size.width - 14.dp.toPx()).coerceAtLeast(startX)
                drawLine(divCol, Offset(startX, divY), Offset(endX, divY), strokeWidth = 0.5.dp.toPx())
            }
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
    theme: UiSkinTokens,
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
                fontFamily = theme.typography.titleFont,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.35.sp,
                color = theme.colors.inkPrimary.copy(alpha = 0.74f)
            )
            Text(
                text = "· $count",
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
                color = theme.colors.inkSecondary.copy(alpha = 0.78f)
            )
            HubDisclosureArrow(expanded, theme.colors.inkSecondary.copy(alpha = 0.62f), size = 14.dp)
        }
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            Text(
                text = actionLabel,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
                color = theme.colors.accent,
                maxLines = 1,
                modifier = Modifier
                    .clip(theme.shapes.chip)
                    .clickable(onClick = onAction)
                    .padding(horizontal = 6.dp, vertical = 3.dp)
            )
        }
    }
}

@Composable
internal fun OverviewEmptyRow(label: String, theme: UiSkinTokens) {
    Text(
        text = label,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 14.dp),
        color = theme.colors.inkSecondary,
        fontSize = 12.sp,
        lineHeight = 17.sp
    )
}
