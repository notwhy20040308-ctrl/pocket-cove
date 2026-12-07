package com.lumi.agentpocket.ui.components.controls

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiColorBudgetPolicy
import com.lumi.agentpocket.ui.contract.tokens.UiStatusTone

/**
 * Pure, skin-agnostic UI components compiled strictly against `:core:ui-contract`.
 * Zero imports of concrete skin implementations are permitted by Gradle.
 */
@Composable
public fun PocketSectionCard(
    modifier: Modifier = Modifier,
    elevated: Boolean = false,
    accentEdge: Color? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .let { mod ->
                with(provider) {
                    mod.cardSurface(tokens = tokens, elevated = elevated, accentEdge = accentEdge)
                }
            },
        content = content,
    )
}

@Composable
public fun PocketSectionEyebrow(
    text: String,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalUiSkinTokens.current
    Text(
        text = text,
        fontSize = 11.sp,
        fontFamily = tokens.typography.metaFont,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.6.sp,
        color = tokens.colors.inkSecondary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

@Composable
public fun PocketToggleControlRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
) {
    val tokens = LocalUiSkinTokens.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        if (leading != null) {
            Box(contentAlignment = Alignment.Center) { leading() }
            Spacer(Modifier.width(12.dp))
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontFamily = tokens.typography.bodyFont,
                fontWeight = FontWeight.Medium,
                color = tokens.colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 11.5.sp,
                    fontFamily = tokens.typography.metaFont,
                    color = tokens.colors.inkSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = tokens.colors.onAccent,
                checkedTrackColor = tokens.colors.accent,
                uncheckedThumbColor = tokens.colors.inkSecondary,
                uncheckedTrackColor = tokens.colors.insetBg,
            ),
        )
    }
}

/**
 * Semantic status chip bound strictly to [UiStatusTone] (v3.1 B0).
 * Informational labels (live sync, permissions, cache hit, metadata) use [UiStatusTone.NEUTRAL];
 * active tab/selection uses [UiStatusTone.SELECTED_ACCENT]; actionable failures use [UiStatusTone.ACTIONABLE_ERROR].
 */
@Composable
public fun PocketStatusChip(
    label: String,
    tone: UiStatusTone,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val selected = tone == UiStatusTone.SELECTED_ACCENT
    val ink = UiColorBudgetPolicy.resolveStatusInk(tone, tokens)
    val chipTint = when (tone) {
        UiStatusTone.NEUTRAL -> tokens.colors.inkSecondary
        UiStatusTone.SELECTED_ACCENT -> tokens.colors.accent
        UiStatusTone.ACTIONABLE_ERROR -> tokens.colors.danger
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .heightIn(min = 30.dp)
            .clip(tokens.shapes.chip)
            .let { mod ->
                with(provider) {
                    mod.chipSurface(tokens = tokens, tint = chipTint, selected = selected)
                }
            }
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontFamily = tokens.typography.metaFont,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
public fun PocketStatusChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = LocalUiSkinTokens.current.colors.accent,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .heightIn(min = 34.dp)
            .clip(tokens.shapes.chip)
            .let { mod ->
                with(provider) {
                    mod.chipSurface(tokens = tokens, tint = tint, selected = selected)
                }
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontFamily = tokens.typography.metaFont,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) tint else tokens.colors.inkPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
