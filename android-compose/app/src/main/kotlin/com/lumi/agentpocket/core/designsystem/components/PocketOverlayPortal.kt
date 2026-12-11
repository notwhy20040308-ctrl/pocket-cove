package com.lumi.agentpocket

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.lumi.agentpocket.ui.contract.host.LocalUiOverlayPortal
import com.lumi.agentpocket.ui.contract.host.UiAnchoredOverlayPlacement
import com.lumi.agentpocket.ui.contract.host.UiOverlayAnchorMath
import com.lumi.agentpocket.ui.contract.host.UiOverlayPortalEntry
import com.lumi.agentpocket.ui.contract.host.UiOverlayPortalHost
import com.lumi.agentpocket.ui.contract.host.UiOverlayPortalState

internal typealias AnchoredOverlayPlacement = UiAnchoredOverlayPlacement
internal typealias PocketOverlayAnchorMath = UiOverlayAnchorMath
internal typealias PocketOverlayPortalEntry = UiOverlayPortalEntry
internal typealias PocketOverlayPortalState = UiOverlayPortalState

internal val LocalPocketOverlayPortal = LocalUiOverlayPortal

@Composable
internal fun PocketOverlayPortalHost(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    UiOverlayPortalHost(
        modifier = modifier,
        content = content,
    )
}
