package com.lumi.agentpocket.ui.components.controls

import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Immutable
public data class PocketSwitchPalette(
    val checkedThumb: Color,
    val checkedTrack: Color,
    val checkedBorder: Color,
    val uncheckedThumb: Color,
    val uncheckedTrack: Color,
    val uncheckedBorder: Color,
    val disabledCheckedThumb: Color,
    val disabledCheckedTrack: Color,
    val disabledUncheckedThumb: Color,
    val disabledUncheckedTrack: Color,
    val disabledUncheckedBorder: Color,
)

public fun resolvePocketSwitchPalette(
    tokens: UiSkinTokens,
    accentOverride: Color? = null,
): PocketSwitchPalette {
    val accent = accentOverride ?: tokens.colors.accent
    val onAccent = tokens.colors.onAccent
    val subtleSurface = tokens.colors.insetBg
    val subtleBorder = tokens.colors.divider
    val mutedThumb = tokens.colors.inkSecondary
    return PocketSwitchPalette(
        checkedThumb = onAccent,
        checkedTrack = accent,
        checkedBorder = accent,
        uncheckedThumb = mutedThumb,
        uncheckedTrack = subtleSurface,
        uncheckedBorder = subtleBorder,
        disabledCheckedThumb = onAccent.copy(alpha = 0.72f),
        disabledCheckedTrack = accent.copy(alpha = 0.38f),
        disabledUncheckedThumb = mutedThumb.copy(alpha = 0.42f),
        disabledUncheckedTrack = subtleSurface.copy(alpha = 0.55f),
        disabledUncheckedBorder = subtleBorder.copy(alpha = 0.55f),
    )
}

/**
 * Skin-agnostic toggle switch bound strictly to [LocalUiSkinTokens].
 */
@Composable
public fun PocketSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accentColor: Color? = null,
) {
    val tokens = LocalUiSkinTokens.current
    val palette = resolvePocketSwitchPalette(tokens = tokens, accentOverride = accentColor)
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedThumbColor = palette.checkedThumb,
            checkedTrackColor = palette.checkedTrack,
            checkedBorderColor = palette.checkedBorder,
            uncheckedThumbColor = palette.uncheckedThumb,
            uncheckedTrackColor = palette.uncheckedTrack,
            uncheckedBorderColor = palette.uncheckedBorder,
            disabledCheckedThumbColor = palette.disabledCheckedThumb,
            disabledCheckedTrackColor = palette.disabledCheckedTrack,
            disabledCheckedBorderColor = palette.disabledCheckedTrack,
            disabledUncheckedThumbColor = palette.disabledUncheckedThumb,
            disabledUncheckedTrackColor = palette.disabledUncheckedTrack,
            disabledUncheckedBorderColor = palette.disabledUncheckedBorder,
        ),
    )
}
