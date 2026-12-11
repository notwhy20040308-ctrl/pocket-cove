package com.lumi.agentpocket.ui.contract.sheet

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Authoritative density / translucency preset for modal bottom sheets across all skins.
 * - [LIGHT_ACTION]: compact action pickers & quick selectors.
 * - [DENSE_READER]: info-dense sheets (telemetry, subagents, readers, editors, project hub).
 */
public enum class UiSheetPreset {
    LIGHT_ACTION,
    DENSE_READER,
}

/**
 * Skin-agnostic bottom sheet behavioral & layout contract passed into `PocketBottomSheetHost`
 * and skin appearance hooks on `UiSurfaceProvider`.
 */
@Immutable
public data class UiBottomSheetSpec(
    val cornerRadius: Dp = Dp.Unspecified,
    val contentColor: Color = Color.Unspecified,
    val peekFraction: Float? = null,
    val fullBleedTop: Boolean = false,
    val interceptBackPress: Boolean = false,
    val onBackPress: (() -> Unit)? = null,
    val animateEntrance: Boolean = true,
    val preset: UiSheetPreset = UiSheetPreset.DENSE_READER,
    val containerColor: Color = Color.Unspecified,
    val entranceTravel: Dp? = null,
    val windowBlur: Boolean = true,
    val padMaxWidthDp: Dp = 640.dp,
)

/**
 * Skin-resolved chrome metrics controlling scrim appearance, default top corner radius,
 * Pad floating-card eligibility, and in-window overlay portal preference.
 */
@Immutable
public data class UiSheetChromeSpec(
    val scrimColor: Color,
    val maxScrimAlpha: Float,
    val defaultTopCorner: Dp,
    val supportsPadFloatingCard: Boolean = true,
    val preferOverlayPortal: Boolean = false,
    val topInsetPadding: Dp = 12.dp,
)
