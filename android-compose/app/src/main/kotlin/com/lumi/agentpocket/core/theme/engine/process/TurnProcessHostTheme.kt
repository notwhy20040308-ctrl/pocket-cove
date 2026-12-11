package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Host-resolved skin material, colors, and surface provider injected into [TurnProcessPage]
 * so the process page itself never branches on fixed skin IDs or queries skin registries directly.
 */
@Immutable
internal data class TurnProcessHostTheme(
    val tokens: UiSkinTokens,
    val surfaceProvider: UiSurfaceProvider,
) {
    val uiTokens: UiSkinTokens
        get() = tokens

    val uiSurfaceProvider: UiSurfaceProvider
        get() = surfaceProvider

    val isEditorialPaper: Boolean
        get() = !tokens.capabilities.floatingChrome
}

internal fun resolveTurnProcessHostTheme(
    surfaceProvider: UiSurfaceProvider,
    night: Boolean,
    palette: String,
    baseTokens: UiSkinTokens? = null,
    inkOverride: Color? = null,
    mutedOverride: Color? = null,
    accentOverride: Color? = null,
): TurnProcessHostTheme {
    val resolvedTokens = baseTokens
        ?.takeIf { it.skinId == surfaceProvider.skinId && it.night == night && it.palette == palette }
        ?: surfaceProvider.resolveTokens(night = night, palette = palette)
    val effectiveTokens = if (inkOverride == null && mutedOverride == null && accentOverride == null) {
        resolvedTokens
    } else {
        resolvedTokens.copy(
            colors = resolvedTokens.colors.copy(
                inkPrimary = inkOverride ?: resolvedTokens.colors.inkPrimary,
                inkSecondary = mutedOverride ?: resolvedTokens.colors.inkSecondary,
                accent = accentOverride ?: resolvedTokens.colors.accent,
            ),
        )
    }
    return TurnProcessHostTheme(
        tokens = effectiveTokens,
        surfaceProvider = surfaceProvider,
    )
}

@Composable
internal fun rememberTurnProcessHostTheme(
    night: Boolean,
    palette: String,
    surfaceProvider: UiSurfaceProvider = LocalUiSurfaceProvider.current,
    inkOverride: Color? = null,
    mutedOverride: Color? = null,
    accentOverride: Color? = null,
): TurnProcessHostTheme {
    val activeTokens = LocalUiSkinTokens.current
    return remember(
        surfaceProvider,
        night,
        palette,
        activeTokens,
        inkOverride,
        mutedOverride,
        accentOverride,
    ) {
        val matchingActiveTokens = activeTokens.takeIf {
            it.skinId == surfaceProvider.skinId && it.night == night && it.palette == palette
        }
        resolveTurnProcessHostTheme(
            surfaceProvider = surfaceProvider,
            night = night,
            palette = palette,
            baseTokens = matchingActiveTokens,
            inkOverride = inkOverride,
            mutedOverride = mutedOverride,
            accentOverride = accentOverride,
        )
    }
}
