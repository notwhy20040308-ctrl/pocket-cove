package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Applies signed hot-reload per-skin day/night color overrides (`layout.skinTokenOverrides`)
 * cleanly atop resolved [PocketSkinTokens] without mutating built-in presets or rebuilding APK.
 */
internal fun applyHotReloadPocketSkinOverrides(
    tokens: PocketSkinTokens,
    uiConfig: UiRemoteConfig,
): PocketSkinTokens {
    val overrides = uiConfig.skinColorOverrides(tokens.skinId, tokens.night) ?: return tokens
    return tokens.copy(
        inkPrimary = overrides.inkPrimary?.let(::Color) ?: tokens.inkPrimary,
        inkSecondary = overrides.inkSecondary?.let(::Color) ?: tokens.inkSecondary,
        accent = overrides.accent?.let(::Color) ?: tokens.accent,
        cardBg = overrides.cardBg?.let(::Color) ?: tokens.cardBg,
        insetBg = overrides.insetBg?.let(::Color) ?: tokens.insetBg,
        divider = overrides.divider?.let(::Color) ?: tokens.divider,
    )
}

/**
 * Applies signed hot-reload per-skin day/night color overrides directly to [UiSkinTokens]
 * (for plugin skins such as `brushed_metal`).
 */
internal fun applyHotReloadUiSkinOverrides(
    tokens: UiSkinTokens,
    uiConfig: UiRemoteConfig,
): UiSkinTokens {
    val overrides = uiConfig.skinColorOverrides(tokens.skinId, tokens.night) ?: return tokens
    val c = tokens.colors
    return tokens.copy(
        colors = c.copy(
            inkPrimary = overrides.inkPrimary?.let(::Color) ?: c.inkPrimary,
            inkSecondary = overrides.inkSecondary?.let(::Color) ?: c.inkSecondary,
            accent = overrides.accent?.let(::Color) ?: c.accent,
            cardBg = overrides.cardBg?.let(::Color) ?: c.cardBg,
            insetBg = overrides.insetBg?.let(::Color) ?: c.insetBg,
            divider = overrides.divider?.let(::Color) ?: c.divider,
        ),
    )
}
