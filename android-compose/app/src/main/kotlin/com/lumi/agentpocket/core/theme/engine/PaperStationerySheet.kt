@file:JvmName("PaperStationerySheetKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.skin.paper.PaperUiSurfaceProvider
import com.lumi.agentpocket.skin.paper.resolvePaperUiSkinTokens
import com.lumi.agentpocket.ui.components.sheet.PocketBottomSheetHost
import com.lumi.agentpocket.ui.contract.sheet.UiBottomSheetSpec

/**
 * Pure Paper Stationery pull-up folio sheet (zero Liquid Glass / GlassProbe dependency).
 * Delegates directly to the unified [PocketBottomSheetHost] backed by `:skins:skin-paper`'s
 * authoritative [PaperUiSurfaceProvider].
 */
@Composable
internal fun JournalBottomSheet(
    onDismissRequest: () -> Unit,
    night: Boolean,
    palette: String = "mint",
    fullBleedTop: Boolean = false,
    interceptBackPress: Boolean = false,
    onBackPress: (() -> Unit)? = null,
    animateEntrance: Boolean = true,
    entranceTravel: Dp? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val uiTokens = remember(night, palette) {
        resolvePaperUiSkinTokens(night = night, palette = palette)
    }
    val spec = UiBottomSheetSpec(
        cornerRadius = 14.dp,
        contentColor = uiTokens.colors.inkPrimary,
        fullBleedTop = fullBleedTop,
        interceptBackPress = interceptBackPress,
        onBackPress = onBackPress,
        animateEntrance = animateEntrance && !LocalReduceMotion.current,
        entranceTravel = entranceTravel,
        windowBlur = false,
    )
    PocketBottomSheetHost(
        onDismiss = onDismissRequest,
        spec = spec,
        tokens = uiTokens,
        provider = PaperUiSurfaceProvider,
        content = content,
    )
}

@Composable
internal fun JournalCloseButton(
    night: Boolean,
    onClick: () -> Unit,
) {
    val uiTokens = remember(night) {
        resolvePaperUiSkinTokens(night = night, palette = "mint")
    }
    PaperUiSurfaceProvider.SheetCloseButton(
        tokens = uiTokens,
        contentDescription = stringResource(R.string.common_close_panel),
        onClick = onClick,
    )
}
