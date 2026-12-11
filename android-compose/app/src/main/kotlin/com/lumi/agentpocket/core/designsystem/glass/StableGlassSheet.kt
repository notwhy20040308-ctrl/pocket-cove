package com.lumi.agentpocket

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.skin.glass.GlassUiSurfaceProvider
import com.lumi.agentpocket.skin.glass.resolveGlassUiSkinTokens
import com.lumi.agentpocket.skin.glass.surface.toUiSheetPreset
import com.lumi.agentpocket.ui.components.sheet.PocketBottomSheetHost
import com.lumi.agentpocket.ui.contract.sheet.UiBottomSheetSpec
import com.lumi.agentpocket.ui.contract.sheet.UiSheetPreset

/**
 * Compatibility entry point delegating directly to the unified [PocketBottomSheetHost]
 * backed by `:skins:skin-glass`'s authoritative [GlassUiSurfaceProvider].
 */
@Composable
fun StableGlassBottomSheet(
    onDismissRequest: () -> Unit,
    night: Boolean,
    palette: String,
    cornerRadius: Dp = 28.dp,
    contentColor: Color = resolveGlassUiSkinTokens(night = night, palette = palette).colors.inkPrimary,
    peekFraction: Float? = null,
    fullBleedTop: Boolean = false,
    animateEntrance: Boolean = true,
    highLegibility: Boolean = false,
    preset: GlassSheetPreset = GlassSheetPreset.DENSE_READER,
    containerColor: Color = Color.Unspecified,
    entranceTravel: Dp? = null,
    windowBlur: Boolean = true,
    padMaxWidthDp: Dp = 640.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val uiTokens = remember(night, palette) {
        resolveGlassUiSkinTokens(night = night, palette = palette)
    }
    val effectivePreset = if (highLegibility) UiSheetPreset.DENSE_READER else preset.toUiSheetPreset()
    val spec = UiBottomSheetSpec(
        cornerRadius = cornerRadius,
        contentColor = contentColor,
        peekFraction = peekFraction,
        fullBleedTop = fullBleedTop,
        animateEntrance = animateEntrance && !LocalReduceMotion.current,
        preset = effectivePreset,
        containerColor = containerColor,
        entranceTravel = entranceTravel,
        windowBlur = windowBlur,
        padMaxWidthDp = padMaxWidthDp,
    )
    PocketBottomSheetHost(
        onDismiss = onDismissRequest,
        spec = spec,
        tokens = uiTokens,
        provider = GlassUiSurfaceProvider,
        content = content,
    )
}

@Composable
fun SheetCloseButton(
    night: Boolean,
    inkMain: Color,
    onClick: () -> Unit,
) {
    val tokens = remember(night, inkMain) {
        val base = resolveGlassUiSkinTokens(night = night, palette = "mint")
        base.copy(colors = base.colors.copy(inkPrimary = inkMain))
    }
    GlassUiSurfaceProvider.SheetCloseButton(
        tokens = tokens,
        contentDescription = stringResource(R.string.common_close_panel),
        onClick = onClick,
    )
}
