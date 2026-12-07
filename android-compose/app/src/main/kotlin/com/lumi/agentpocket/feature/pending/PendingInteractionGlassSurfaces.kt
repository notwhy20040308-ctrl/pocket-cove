package com.lumi.agentpocket

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Compatibility shims delegating directly to the unified skin-driven pending surfaces
 * in [PendingInteractionSurfaces].
 */
@Composable
internal fun GlassPendingCardSurface(
    spec: PendingInteractionSurfaceSpec,
    modifier: Modifier = Modifier,
    emphasizedAccent: Color = spec.accent,
    content: @Composable ColumnScope.() -> Unit,
) = PendingCardSurface(
    spec = spec,
    emphasizedAccent = emphasizedAccent,
    modifier = modifier,
    content = content,
)

@Composable
internal fun GlassPendingOptionRowSurface(
    spec: PendingInteractionSurfaceSpec,
    selected: Boolean,
    enabled: Boolean,
    accentOverride: Color? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) = PendingOptionRowSurface(
    spec = spec,
    selected = selected,
    enabled = enabled,
    accentOverride = accentOverride,
    onClick = onClick,
    modifier = modifier,
    content = content,
)

@Composable
internal fun GlassPendingInputSurface(
    spec: PendingInteractionSurfaceSpec,
    focused: Boolean,
    hasText: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) = PendingInputSurface(
    spec = spec,
    focused = focused,
    hasText = hasText,
    modifier = modifier,
    content = content,
)

@Composable
internal fun GlassPendingDetailBox(
    spec: PendingInteractionSurfaceSpec,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) = PendingDetailBox(
    spec = spec,
    modifier = modifier,
    content = content,
)

@Composable
internal fun GlassPendingPrimaryButton(
    spec: PendingInteractionSurfaceSpec,
    label: String,
    enabled: Boolean,
    danger: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
) = PendingPrimaryButton(
    spec = spec,
    label = label,
    enabled = enabled,
    danger = danger,
    busy = busy,
    onClick = onClick,
    modifier = modifier,
    leading = leading,
)

@Composable
internal fun GlassPendingChip(
    spec: PendingInteractionSurfaceSpec,
    selected: Boolean = false,
    accentOverride: Color? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    horizontalPadding: Dp = 9.dp,
    verticalPadding: Dp = 4.dp,
    content: @Composable RowScope.() -> Unit,
) = PendingChip(
    spec = spec,
    selected = selected,
    accentOverride = accentOverride,
    enabled = enabled,
    onClick = onClick,
    horizontalPadding = horizontalPadding,
    verticalPadding = verticalPadding,
    content = content,
)

@Composable
internal fun GlassPendingHomeBannerSurface(
    spec: PendingInteractionSurfaceSpec,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) = PendingHomeBannerSurface(
    spec = spec,
    onClick = onClick,
    modifier = modifier,
    content = content,
)

@Composable
internal fun GlassPendingModalSheet(
    night: Boolean,
    palette: String,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) = PendingModalSheet(
    paper = false,
    night = night,
    palette = palette,
    onDismissRequest = onDismissRequest,
    content = content,
)
