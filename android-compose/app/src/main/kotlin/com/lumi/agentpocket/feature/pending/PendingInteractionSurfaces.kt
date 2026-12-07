package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Single skin-driven surface primitives for pending interaction cards, option rows,
 * free-text inputs, detail boxes, chips, home banners, and modal sheets.
 * Routes 100% of surface material through [LocalPocketSurfaceProvider] and [LocalPocketSkinTokens].
 */
@Composable
internal fun PendingCardSurface(
    spec: PendingInteractionSurfaceSpec,
    emphasizedAccent: Color,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalPocketSkinTokens.current
    val provider = LocalPocketSurfaceProvider.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .let { mod ->
                with(provider) {
                    mod.floatingOverlaySurface(
                        tokens = tokens,
                        tint = emphasizedAccent,
                        shape = tokens.cardShape,
                    )
                }
            }
            .padding(horizontal = 13.dp, vertical = 11.dp),
        content = content,
    )
}

@Composable
internal fun PendingOptionRowSurface(
    spec: PendingInteractionSurfaceSpec,
    selected: Boolean,
    enabled: Boolean,
    accentOverride: Color? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val tokens = LocalPocketSkinTokens.current
    val provider = LocalPocketSurfaceProvider.current
    val shape = tokens.inputShape
    val tone = accentOverride ?: tokens.accent
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .let { mod ->
                with(provider) {
                    if (selected) {
                        mod.tintedBadgeSurface(
                            tokens = tokens,
                            tone = tone,
                            selected = true,
                            shape = shape,
                        )
                    } else {
                        mod.controlPillSurface(
                            tokens = tokens,
                            shape = shape,
                            active = false,
                            tint = tone,
                        )
                    }
                }
            }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        content = content,
    )
}

@Composable
internal fun PendingInputSurface(
    spec: PendingInteractionSurfaceSpec,
    focused: Boolean,
    hasText: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val tokens = LocalPocketSkinTokens.current
    val provider = LocalPocketSurfaceProvider.current
    val shape = tokens.inputShape
    val active = focused || hasText
    Row(
        verticalAlignment = Alignment.Top,
        modifier = modifier
            .fillMaxWidth()
            .let { mod ->
                with(provider) {
                    mod.codeBlockSurface(
                        tokens = tokens,
                        shape = shape,
                    )
                }
            }
            .then(
                if (active) Modifier.border(1.2.dp, tokens.accent, shape)
                else Modifier
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        content = content,
    )
}

@Composable
internal fun PendingDetailBox(
    spec: PendingInteractionSurfaceSpec,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalPocketSkinTokens.current
    val provider = LocalPocketSurfaceProvider.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .let { mod ->
                with(provider) {
                    mod.codeBlockSurface(
                        tokens = tokens,
                        shape = tokens.inputShape,
                    )
                }
            }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        content = content,
    )
}

@Composable
internal fun PendingPrimaryButton(
    spec: PendingInteractionSurfaceSpec,
    label: String,
    enabled: Boolean,
    danger: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
) {
    val tokens = LocalPocketSkinTokens.current
    val active = enabled || busy
    val shape = tokens.chipShape
    val activeFill = if (danger) tokens.danger else tokens.accent
    val fill = if (active) activeFill else tokens.pillIdleBg
    val fg = if (active) tokens.onAccent else tokens.inkSecondary.copy(alpha = 0.65f)
    val borderColor = if (active) activeFill else tokens.divider
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .clip(shape)
            .background(fill, shape)
            .border(if (active) 1.dp else 0.75.dp, borderColor, shape)
            .clickable(enabled = enabled && !busy, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        if (leading != null) leading()
        Text(
            text = label,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Bold,
            color = fg,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
internal fun PendingChip(
    spec: PendingInteractionSurfaceSpec,
    selected: Boolean = false,
    accentOverride: Color? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    horizontalPadding: Dp = 8.dp,
    verticalPadding: Dp = 4.dp,
    content: @Composable RowScope.() -> Unit,
) {
    val tokens = LocalPocketSkinTokens.current
    val provider = LocalPocketSurfaceProvider.current
    val tone = accentOverride ?: tokens.accent
    val surfaceMod = with(provider) {
        if (selected) {
            Modifier.tintedBadgeSurface(
                tokens = tokens,
                tone = tone,
                selected = true,
                shape = tokens.chipShape,
            )
        } else {
            Modifier.chipSurface(
                tokens = tokens,
                tint = tone,
                selected = false,
            )
        }
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .then(surfaceMod)
            .then(
                if (onClick != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                else Modifier
            )
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
        content = content,
    )
}

@Composable
internal fun PendingHomeBannerSurface(
    spec: PendingInteractionSurfaceSpec,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val tokens = LocalPocketSkinTokens.current
    val provider = LocalPocketSurfaceProvider.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .let { mod ->
                with(provider) {
                    mod.cardSurface(
                        tokens = tokens,
                        note = true,
                        accentEdge = tokens.sealAccent,
                        stackedShadow = true,
                    )
                }
            }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 10.dp),
        content = content,
    )
}

@Composable
internal fun PendingModalSheet(
    paper: Boolean,
    night: Boolean,
    palette: String,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalPocketSkinTokens.current
    val provider = LocalPocketSurfaceProvider.current
    provider.BottomSheet(
        onDismiss = onDismissRequest,
        tokens = tokens,
        content = content,
    )
}
