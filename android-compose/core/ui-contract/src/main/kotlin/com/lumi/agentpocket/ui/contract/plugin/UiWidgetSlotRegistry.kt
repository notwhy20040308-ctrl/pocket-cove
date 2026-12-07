package com.lumi.agentpocket.ui.contract.plugin

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Composable slot overrides that let skin packs or feature plugins customize or decorate
 * shared `:core:ui-components` Lego widgets without duplicating component source code.
 */
@Immutable
public data class UiWidgetSlotOverrides(
    val cardHeaderAccessory: (@Composable (tokens: UiSkinTokens) -> Unit)? = null,
    val dialogHeaderAccessory: (@Composable (tokens: UiSkinTokens) -> Unit)? = null,
    val emptyStateIllustration: (@Composable (tokens: UiSkinTokens) -> Unit)? = null,
    val statusBadgeDecorator: (@Composable (label: String, tint: Color, tokens: UiSkinTokens) -> Unit)? = null,
    val codeBlockHeaderAccessory: (@Composable (language: String, tokens: UiSkinTokens) -> Unit)? = null,
) {
    public fun mergeWith(other: UiWidgetSlotOverrides): UiWidgetSlotOverrides = UiWidgetSlotOverrides(
        cardHeaderAccessory = other.cardHeaderAccessory ?: cardHeaderAccessory,
        dialogHeaderAccessory = other.dialogHeaderAccessory ?: dialogHeaderAccessory,
        emptyStateIllustration = other.emptyStateIllustration ?: emptyStateIllustration,
        statusBadgeDecorator = other.statusBadgeDecorator ?: statusBadgeDecorator,
        codeBlockHeaderAccessory = other.codeBlockHeaderAccessory ?: codeBlockHeaderAccessory,
    )

    public companion object {
        public val Empty: UiWidgetSlotOverrides = UiWidgetSlotOverrides()
    }
}

public val LocalUiWidgetSlots = staticCompositionLocalOf<UiWidgetSlotOverrides> {
    UiWidgetSlotOverrides.Empty
}
