package com.lumi.agentpocket.ui.components.chrome

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiBackdropRole
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

/**
 * Thin floating-island chrome container whose surface material is delegated strictly to
 * [LocalUiSurfaceProvider.floatingIslandSurface].
 */
@Composable
public fun PocketFloatingIsland(
    modifier: Modifier = Modifier,
    focused: Boolean = false,
    backdropRole: UiBackdropRole = UiBackdropRole.CONSUMER,
    contentPadding: PaddingValues = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
    content: @Composable BoxScope.() -> Unit,
) {
    val tokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .let { mod ->
                with(surfaceProvider) {
                    mod.floatingIslandSurface(
                        tokens = tokens,
                        focused = focused,
                        backdropRole = backdropRole,
                    )
                }
            }
            .padding(contentPadding),
        content = content,
    )
}
