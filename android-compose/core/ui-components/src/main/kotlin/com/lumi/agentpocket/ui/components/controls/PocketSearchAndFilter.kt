package com.lumi.agentpocket.ui.components.controls

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

/**
 * Skin-driven single-line search bar backed by [LocalUiSurfaceProvider.inputFieldSurface] and
 * [BasicTextField] with [LocalUiSkinTokens.colors] accent cursor and clear affordance.
 */
@Composable
public fun PocketSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    onClear: (() -> Unit)? = null,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    var focused by remember { mutableStateOf(false) }

    val containerMod = with(provider) {
        modifier
            .fillMaxWidth()
            .heightIn(min = 42.dp)
            .inputFieldSurface(tokens = tokens, focused = focused)
            .padding(horizontal = 12.dp, vertical = 8.dp)
    }

    Row(
        modifier = containerMod,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = if (focused) tokens.colors.accent else tokens.colors.inkSecondary,
            modifier = Modifier.size(18.dp),
        )
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            singleLine = true,
            textStyle = TextStyle(
                color = tokens.colors.inkPrimary,
                fontSize = 13.5.sp,
                fontFamily = tokens.typography.bodyFont,
            ),
            cursorBrush = SolidColor(tokens.colors.accent),
            modifier = Modifier
                .weight(1f)
                .onFocusChanged { focused = it.isFocused },
            decorationBox = { innerTextField ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) {
                        Text(
                            text = placeholder,
                            color = tokens.colors.inkSecondary,
                            fontSize = 13.5.sp,
                            fontFamily = tokens.typography.bodyFont,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    innerTextField()
                }
            },
        )
        if (query.isNotEmpty()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(24.dp)
                    .clip(tokens.shapes.control)
                    .clickable {
                        if (onClear != null) {
                            onClear()
                        } else {
                            onQueryChange("")
                        }
                    },
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Clear",
                    tint = tokens.colors.inkSecondary,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
        if (trailing != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                content = trailing,
            )
        }
    }
}

/**
 * Horizontal scrollable row of skin-driven [LocalUiSurfaceProvider.controlPillSurface] filter pills
 * with optional per-item badge text and custom accent tint.
 */
@Composable
public fun <T> PocketFilterBar(
    items: List<T>,
    selectedKey: Any?,
    keySelector: (T) -> Any,
    labelSelector: (T) -> String,
    badgeSelector: ((T) -> String?)? = null,
    accentSelector: ((T) -> Color?)? = null,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return

    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current

    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items.forEach { item ->
            val itemKey = keySelector(item)
            key(itemKey) {
                val selected = itemKey == selectedKey
                val tint = accentSelector?.invoke(item)?.takeIf { it != Color.Unspecified }
                    ?: tokens.colors.accent
                val badge = badgeSelector?.invoke(item)?.takeIf { it.isNotBlank() }

                val pillMod = with(provider) {
                    Modifier
                        .heightIn(min = 34.dp)
                        .clip(tokens.shapes.chip)
                        .controlPillSurface(
                            tokens = tokens,
                            shape = tokens.shapes.chip,
                            active = selected,
                            tint = tint,
                        )
                        .clickable { onSelect(item) }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                }

                Row(
                    modifier = pillMod,
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = labelSelector(item),
                        fontSize = 12.sp,
                        fontFamily = tokens.typography.metaFont,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) tint else tokens.colors.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (badge != null) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .clip(tokens.shapes.badge)
                                .background(
                                    if (selected) tint.copy(alpha = 0.16f)
                                    else tokens.colors.badgeBacking,
                                )
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                        ) {
                            Text(
                                text = badge,
                                fontSize = 10.sp,
                                fontFamily = tokens.typography.metaFont,
                                fontWeight = FontWeight.SemiBold,
                                color = if (selected) tint else tokens.colors.inkSecondary,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}
