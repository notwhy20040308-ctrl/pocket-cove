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
 * Host-resolved skin material, colors, and surface providers injected into [TurnProcessPage]
 * and [PaperTurnProcessPage] so the process page itself never branches on fixed skin IDs or
 * queries [PocketSkinRegistry] directly.
 */
@Immutable
internal data class TurnProcessHostTheme(
    val tokens: PocketSkinTokens,
    val surfaceProvider: PocketSurfaceProvider,
    val uiTokens: UiSkinTokens,
    val uiSurfaceProvider: UiSurfaceProvider,
) {
    val isEditorialPaper: Boolean
        get() = !tokens.floatingChrome
}

internal fun resolveTurnProcessHostTheme(
    surfaceProvider: PocketSurfaceProvider,
    night: Boolean,
    palette: String,
    baseTokens: PocketSkinTokens? = null,
    uiSurfaceProvider: UiSurfaceProvider? = null,
    inkOverride: Color? = null,
    mutedOverride: Color? = null,
    accentOverride: Color? = null,
): TurnProcessHostTheme {
    val resolvedTokens = baseTokens
        ?.takeIf { it.skinId == surfaceProvider.skinId && it.night == night && it.palette == palette }
        ?: surfaceProvider.resolveTokens(night = night, palette = palette)
    val baseUiTokens = resolvedTokens.toUiSkinTokens()
    val effectiveUiTokens = if (inkOverride == null && mutedOverride == null && accentOverride == null) {
        baseUiTokens
    } else {
        baseUiTokens.copy(
            colors = baseUiTokens.colors.copy(
                inkPrimary = inkOverride ?: baseUiTokens.colors.inkPrimary,
                inkSecondary = mutedOverride ?: baseUiTokens.colors.inkSecondary,
                accent = accentOverride ?: baseUiTokens.colors.accent,
            ),
        )
    }
    val effectiveUiProvider = uiSurfaceProvider
        ?.takeIf { it.skinId == surfaceProvider.skinId }
        ?: PocketSurfaceToUiAdapter(surfaceProvider)
    return TurnProcessHostTheme(
        tokens = resolvedTokens,
        surfaceProvider = surfaceProvider,
        uiTokens = effectiveUiTokens,
        uiSurfaceProvider = effectiveUiProvider,
    )
}

@Composable
internal fun rememberTurnProcessHostTheme(
    night: Boolean,
    palette: String,
    surfaceProvider: PocketSurfaceProvider = LocalPocketSurfaceProvider.current,
    inkOverride: Color? = null,
    mutedOverride: Color? = null,
    accentOverride: Color? = null,
): TurnProcessHostTheme {
    val activeTokens = LocalPocketSkinTokens.current
    val activeUiProvider = LocalUiSurfaceProvider.current
    val activeUiTokens = LocalUiSkinTokens.current
    val uiAdapter = if (activeUiProvider.skinId == surfaceProvider.skinId) {
        activeUiProvider
    } else {
        rememberUiSurfaceProviderAdapter(surfaceProvider)
    }
    return remember(
        surfaceProvider,
        night,
        palette,
        activeTokens,
        activeUiTokens,
        uiAdapter,
        inkOverride,
        mutedOverride,
        accentOverride,
    ) {
        val matchingActiveTokens = activeTokens.takeIf {
            it.skinId == surfaceProvider.skinId && it.night == night && it.palette == palette
        }
        val base = resolveTurnProcessHostTheme(
            surfaceProvider = surfaceProvider,
            night = night,
            palette = palette,
            baseTokens = matchingActiveTokens,
            uiSurfaceProvider = uiAdapter,
            inkOverride = inkOverride,
            mutedOverride = mutedOverride,
            accentOverride = accentOverride,
        )
        if (matchingActiveTokens != null &&
            activeUiTokens.skinId == surfaceProvider.skinId &&
            activeUiTokens.night == night &&
            activeUiTokens.palette == palette &&
            inkOverride == null &&
            mutedOverride == null &&
            accentOverride == null
        ) {
            base.copy(uiTokens = activeUiTokens)
        } else {
            base
        }
    }
}
