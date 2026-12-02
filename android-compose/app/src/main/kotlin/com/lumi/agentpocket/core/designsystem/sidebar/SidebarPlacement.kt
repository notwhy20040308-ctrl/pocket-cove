package com.lumi.agentpocket

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal data class SidebarPlacement(
    val height: Dp,
    val panelTop: Dp,
    val handleTop: Dp,
    val handleTravel: Dp
)

// Chat's jump capsule is 38–41 dp tall. Leave room for its rim and the drawer shadow.
internal val SidebarJumpCapsuleClearance = 56.dp
internal val SidebarMinimumBottomClearance = 116.dp

// Top-tucked R14 ear tab occupies statusBarTop + 14..68 dp (54 dp Liquid Glass hit zone).
// Reserve an 8 dp gap below it whenever the P14 handle docks on the same physical edge.
internal val EdgeHandleTopEarClearance = 76.dp

// The right-docked restore tab is 54 dp tall and sits 56 dp above the navigation bar.
internal fun sidebarComposerClearance(navigationBottom: Dp): Dp =
    navigationBottom + SidebarMinimumBottomClearance

internal fun sidebarDrawerBottomInset(chatBottom: Dp, navigationBottom: Dp): Dp =
    maxOf(sidebarComposerClearance(navigationBottom), chatBottom + SidebarJumpCapsuleClearance)

internal fun resolveEdgeHandleTopClearance(
    baseTop: Dp,
    statusBarTop: Dp,
    handleLeft: Boolean,
    topTuckedSide: ChromeTuckSide,
): Dp {
    val sameSideAsTopEar = (topTuckedSide == ChromeTuckSide.LEFT && handleLeft) ||
        (topTuckedSide == ChromeTuckSide.RIGHT && !handleLeft)
    return if (sameSideAsTopEar) {
        maxOf(baseTop, statusBarTop + EdgeHandleTopEarClearance)
    } else {
        baseTop
    }
}

internal fun placeSidebar(viewport: Dp, topInset: Dp, bottomInset: Dp, fraction: Float): SidebarPlacement {
    val top = topInset.coerceIn(0.dp, viewport)
    val usable = (viewport - top - bottomInset).coerceAtLeast(0.dp)
    val handleHeight = usable.coerceAtMost(56.dp)
    val handleTravel = usable - handleHeight
    val handleOffset = handleTravel * fraction.coerceIn(0f, 1f)
    return SidebarPlacement(usable, top, top + handleOffset, handleTravel)
}
