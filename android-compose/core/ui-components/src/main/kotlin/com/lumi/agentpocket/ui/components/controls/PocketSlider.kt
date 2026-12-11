package com.lumi.agentpocket.ui.components.controls

import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Immutable
public data class PocketSliderPalette(
    val thumb: Color,
    val activeTrack: Color,
    val activeTick: Color,
    val inactiveTrack: Color,
    val inactiveTick: Color,
    val disabledThumb: Color,
    val disabledActiveTrack: Color,
    val disabledInactiveTrack: Color,
)

public fun resolvePocketSliderPalette(
    tokens: UiSkinTokens,
    accentOverride: Color? = null,
): PocketSliderPalette {
    val accent = accentOverride ?: tokens.colors.accent
    val divider = tokens.colors.divider
    val onAccent = tokens.colors.onAccent
    return PocketSliderPalette(
        thumb = accent,
        activeTrack = accent,
        activeTick = onAccent.copy(alpha = 0.72f),
        inactiveTrack = divider,
        inactiveTick = tokens.colors.inkSecondary.copy(alpha = 0.35f),
        disabledThumb = accent.copy(alpha = 0.38f),
        disabledActiveTrack = accent.copy(alpha = 0.35f),
        disabledInactiveTrack = divider.copy(alpha = 0.55f),
    )
}

/**
 * Skin-agnostic continuous or stepped slider bound strictly to [LocalUiSkinTokens].
 */
@Composable
public fun PocketSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
    accentColor: Color? = null,
) {
    val tokens = LocalUiSkinTokens.current
    val palette = resolvePocketSliderPalette(tokens = tokens, accentOverride = accentColor)
    Slider(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        valueRange = valueRange,
        steps = steps,
        onValueChangeFinished = onValueChangeFinished,
        colors = SliderDefaults.colors(
            thumbColor = palette.thumb,
            activeTrackColor = palette.activeTrack,
            activeTickColor = palette.activeTick,
            inactiveTrackColor = palette.inactiveTrack,
            inactiveTickColor = palette.inactiveTick,
            disabledThumbColor = palette.disabledThumb,
            disabledActiveTrackColor = palette.disabledActiveTrack,
            disabledInactiveTrackColor = palette.disabledInactiveTrack,
        ),
    )
}
