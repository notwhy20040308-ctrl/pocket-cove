package com.lumi.agentpocket.ui.components.navigation

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Immutable
public data class PocketTabItem<K>(
    val key: K,
    val label: String,
    val badgeCount: Int = 0,
)

public fun formatPocketTabBadgeCount(badgeCount: Int): String? = when {
    badgeCount <= 0 -> null
    badgeCount > 99 -> "99+"
    else -> badgeCount.toString()
}

/**
 * Controlled, skin-agnostic sliding tab strip rendered through [LocalUiSkinTokens] and
 * [LocalUiSurfaceProvider]. Does not couple callers to any pager state.
 */
@Composable
public fun <K> PocketSlidingTabBar(
    tabs: List<PocketTabItem<K>>,
    selectedKey: K,
    onSelect: (K) -> Unit,
    modifier: Modifier = Modifier,
    accentColor: Color = LocalUiSkinTokens.current.colors.accent,
) {
    if (tabs.isEmpty()) return

    val tokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val density = LocalDensity.current
    val trackShape = if (tokens.capabilities.floatingChrome) {
        tokens.shapes.chip
    } else {
        tokens.shapes.input
    }
    val selectedIndex = tabs.indexOfFirst { it.key == selectedKey }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clip(trackShape)
            .background(tokens.colors.insetBg)
            .border(0.75.dp, tokens.colors.divider, trackShape)
            .padding(3.dp),
    ) {
        val slotWidth = maxWidth / tabs.size
        var rowHeightPx by remember { mutableIntStateOf(0) }
        val indicatorHeight = if (rowHeightPx > 0) {
            with(density) { rowHeightPx.toDp() }
        } else {
            36.dp
        }
        val indicatorOffset by animateDpAsState(
            targetValue = slotWidth * selectedIndex.coerceAtLeast(0),
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
            label = "pocketSlidingTabOffset",
        )

        Box(modifier = Modifier.fillMaxWidth()) {
            if (selectedIndex >= 0) {
                Box(
                    modifier = Modifier
                        .offset { IntOffset(x = indicatorOffset.roundToPx(), y = 0) }
                        .width(slotWidth)
                        .height(indicatorHeight)
                        .let { mod ->
                            with(surfaceProvider) {
                                mod.chipSurface(
                                    tokens = tokens,
                                    tint = accentColor,
                                    selected = true,
                                )
                            }
                        },
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .onSizeChanged { rowHeightPx = it.height },
            ) {
                tabs.forEach { tab ->
                    key(tab.key) {
                        val isSelected = tab.key == selectedKey
                        val textColor by animateColorAsState(
                            targetValue = if (isSelected) accentColor else tokens.colors.inkSecondary,
                            animationSpec = tween(160),
                            label = "pocketSlidingTabTextColor",
                        )
                        val badgeText = formatPocketTabBadgeCount(tab.badgeCount)

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 36.dp)
                                .clip(tokens.shapes.chip)
                                .semantics {
                                    role = Role.Tab
                                    selected = isSelected
                                }
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { onSelect(tab.key) },
                                )
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = tab.label,
                                color = textColor,
                                fontSize = 12.5.sp,
                                fontFamily = tokens.typography.metaFont,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (badgeText != null) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .clip(tokens.shapes.badge)
                                        .background(
                                            if (isSelected) accentColor.copy(alpha = 0.16f)
                                            else tokens.colors.badgeBacking,
                                        )
                                        .padding(horizontal = 5.dp, vertical = 1.dp),
                                ) {
                                    Text(
                                        text = badgeText,
                                        color = if (isSelected) accentColor else tokens.colors.inkSecondary,
                                        fontSize = 10.sp,
                                        fontFamily = tokens.typography.metaFont,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
