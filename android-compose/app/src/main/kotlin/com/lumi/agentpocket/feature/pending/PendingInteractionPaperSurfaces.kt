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
internal fun PaperPendingCardSurface(
    spec: PendingInteractionSurfaceSpec,
    modifier: Modifier = Modifier,
    emphasizedAccent: Color = spec.sealAccent,
    content: @Composable ColumnScope.() -> Unit,
) = PendingCardSurface(
    spec = spec,
    emphasizedAccent = emphasizedAccent,
    modifier = modifier,
    content = content,
)

@Composable
internal fun PaperPendingOptionRowSurface(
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
internal fun PaperPendingInputSurface(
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
internal fun PaperPendingDetailBox(
    spec: PendingInteractionSurfaceSpec,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) = PendingDetailBox(
    spec = spec,
    modifier = modifier,
    content = content,
)

@Composable
internal fun PaperPendingPrimaryButton(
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
internal fun PaperPendingChip(
    spec: PendingInteractionSurfaceSpec,
    selected: Boolean = false,
    accentOverride: Color? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    horizontalPadding: Dp = 8.dp,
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
internal fun PaperPendingHomeBannerSurface(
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
internal fun PaperPendingModalSheet(
    night: Boolean,
    palette: String,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) = PendingModalSheet(
    paper = true,
    night = night,
    palette = palette,
    onDismissRequest = onDismissRequest,
    content = content,
)
