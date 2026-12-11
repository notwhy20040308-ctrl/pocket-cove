package com.lumi.agentpocket.ui.components.controls

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceRole
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

/**
 * Semantic surface container backed strictly by [UiSurfaceRole] (`CHROME`, `CARD`, `INSET`, `MODAL`)
 * via [LocalUiSurfaceProvider.surfaceRole]. Replaces raw Material3 `Surface(...)` calls.
 */
@Composable
public fun PocketSurface(
    modifier: Modifier = Modifier,
    role: UiSurfaceRole = UiSurfaceRole.CARD,
    shape: Shape? = null,
    tint: Color = Color.Unspecified,
    active: Boolean = false,
    contentColor: Color = LocalUiSkinTokens.current.colors.inkPrimary,
    contentAlignment: Alignment = Alignment.TopStart,
    content: @Composable BoxScope.() -> Unit,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val surfaceMod = with(provider) {
        Modifier.surfaceRole(
            role = role,
            tokens = tokens,
            shape = shape,
            tint = tint,
            active = active,
        )
    }
    CompositionLocalProvider(LocalContentColor provides contentColor) {
        Box(
            modifier = modifier.then(surfaceMod),
            contentAlignment = contentAlignment,
            content = content,
        )
    }
}
