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
import com.lumi.agentpocket.ui.components.sheet.PocketBottomSheetHost
import com.lumi.agentpocket.ui.contract.sheet.UiBottomSheetSpec
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

/**
 * Single skin-driven surface primitives for pending interaction cards, option rows,
 * free-text inputs, detail boxes, chips, home banners, and modal sheets.
 * Routes 100% of surface material through [LocalUiSurfaceProvider] and [LocalUiSkinTokens].
 */
@Composable
internal fun PendingCardSurface(
    spec: PendingInteractionSurfaceSpec,
    emphasizedAccent: Color,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .let { mod ->
                with(provider) {
                    mod.floatingOverlaySurface(
                        tokens = tokens,
                        tint = emphasizedAccent,
                        shape = tokens.shapes.card,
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
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val shape = tokens.shapes.input
    val tone = accentOverride ?: tokens.colors.accent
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
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val shape = tokens.shapes.input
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
                if (active) Modifier.border(1.2.dp, tokens.colors.accent, shape)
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
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .let { mod ->
                with(provider) {
                    mod.codeBlockSurface(
                        tokens = tokens,
                        shape = tokens.shapes.input,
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
    val tokens = LocalUiSkinTokens.current
    val active = enabled || busy
    val shape = tokens.shapes.chip
    val activeFill = if (danger) tokens.colors.danger else tokens.colors.accent
    val fill = if (active) activeFill else tokens.colors.pillIdleBg
    val fg = if (active) tokens.colors.onAccent else tokens.colors.inkSecondary.copy(alpha = 0.65f)
    val borderColor = if (active) activeFill else tokens.colors.divider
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
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val tone = accentOverride ?: tokens.colors.accent
    val surfaceMod = with(provider) {
        if (selected) {
            Modifier.tintedBadgeSurface(
                tokens = tokens,
                tone = tone,
                selected = true,
                shape = tokens.shapes.chip,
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
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .let { mod ->
                with(provider) {
                    mod.cardSurfaceWithNote(
                        tokens = tokens,
                        elevated = true,
                        accentEdge = tokens.colors.sealAccent,
                        shape = tokens.shapes.card,
                        note = true,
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
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    PocketBottomSheetHost(
        onDismiss = onDismissRequest,
        spec = UiBottomSheetSpec(
            cornerRadius = tokens.shapes.sheetTopCorner,
            contentColor = tokens.colors.inkPrimary,
            animateEntrance = !LocalReduceMotion.current,
            windowBlur = provider.supportsLiveBackdrop,
        ),
        tokens = tokens,
        provider = provider,
        content = content,
    )
}
