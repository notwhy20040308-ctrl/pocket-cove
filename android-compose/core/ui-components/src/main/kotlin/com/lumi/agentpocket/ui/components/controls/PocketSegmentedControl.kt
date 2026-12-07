package com.lumi.agentpocket.ui.components.controls

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

/**
 * Skin-agnostic segmented pill selector with full custom item rendering and optional [leading] /
 * [trailing] extension slots.
 */
@Composable
public fun <T> PocketSegmentedControl(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = Color.Unspecified,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    itemContent: @Composable RowScope.(option: T, isSelected: Boolean) -> Unit,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val resolvedTint = if (tint != Color.Unspecified) tint else tokens.colors.accent
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(tokens.shapes.chip)
            .background(tokens.colors.insetBg)
            .border(0.75.dp, tokens.colors.divider, tokens.shapes.chip)
            .padding(3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        if (leading != null) leading()
        options.forEach { option ->
            val isSelected = option == selected
            val itemMod = with(provider) {
                Modifier
                    .weight(1f)
                    .then(
                        if (isSelected) {
                            Modifier.controlPillSurface(
                                tokens = tokens,
                                shape = tokens.shapes.chip,
                                active = true,
                                tint = resolvedTint,
                            )
                        } else {
                            Modifier.clip(tokens.shapes.chip)
                        }
                    )
                    .selectable(selected = isSelected, role = Role.RadioButton) {
                        onSelect(option)
                    }
                    .padding(horizontal = 10.dp, vertical = 7.dp)
            }
            Row(
                modifier = itemMod,
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                itemContent(option, isSelected)
            }
        }
        if (trailing != null) trailing()
    }
}

/**
 * Skin-agnostic input / search container with [leading], [content], and [trailing] slots.
 */
@Composable
public fun PocketInputContainer(
    modifier: Modifier = Modifier,
    focused: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val containerMod = with(provider) {
        modifier
            .fillMaxWidth()
            .inputFieldSurface(tokens = tokens, focused = focused)
            .padding(horizontal = 12.dp, vertical = 8.dp)
    }
    Row(
        modifier = containerMod,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (leading != null) leading()
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
        if (trailing != null) trailing()
    }
}

/**
 * Skin-agnostic status / alert / empty-state banner with [icon], [title], [subtitle], and [action] slots.
 */
@Composable
public fun PocketStatusBanner(
    modifier: Modifier = Modifier,
    tint: Color = Color.Unspecified,
    onClick: (() -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    subtitle: (@Composable () -> Unit)? = null,
    action: (@Composable () -> Unit)? = null,
    title: @Composable () -> Unit,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val resolvedTint = if (tint != Color.Unspecified) tint else tokens.colors.accent
    val bannerMod = with(provider) {
        modifier
            .fillMaxWidth()
            .floatingOverlaySurface(
                tokens = tokens,
                tint = resolvedTint,
                shape = tokens.shapes.card,
            )
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    }
    Row(
        modifier = bannerMod,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (icon != null) Box(contentAlignment = Alignment.Center) { icon() }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            title()
            if (subtitle != null) subtitle()
        }
        if (action != null) action()
    }
}
