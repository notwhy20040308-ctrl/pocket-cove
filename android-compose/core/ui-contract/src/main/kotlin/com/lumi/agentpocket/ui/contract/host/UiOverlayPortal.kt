package com.lumi.agentpocket.ui.contract.host

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.ui.contract.render.LocalUiRenderPolicy
import kotlin.math.roundToInt

/**
 * Pure deterministic anchor-placement math for in-window floating menus hosted inside
 * [UiOverlayPortalHost]. Matches Material 3 dropdown edge clamping & vertical flip semantics
 * without spawning an OS PopupWindow (zero skin/blur dependency).
 */
@Immutable
public data class UiAnchoredOverlayPlacement(
    val offset: IntOffset,
    val transformOrigin: TransformOrigin,
)

public object UiOverlayAnchorMath {
    public fun resolvePlacement(
        anchorLeftPx: Float,
        anchorTopPx: Float,
        anchorRightPx: Float,
        anchorBottomPx: Float,
        portalOriginX: Float,
        portalOriginY: Float,
        portalWidthPx: Int,
        portalHeightPx: Int,
        menuWidthPx: Int,
        menuHeightPx: Int,
        offsetXPx: Float,
        offsetYPx: Float,
        edgeMarginPx: Int,
    ): UiAnchoredOverlayPlacement {
        val localLeft = anchorLeftPx - portalOriginX
        val localTop = anchorTopPx - portalOriginY
        val localRight = anchorRightPx - portalOriginX
        val localBottom = anchorBottomPx - portalOriginY

        val maxX = (portalWidthPx - menuWidthPx - edgeMarginPx).coerceAtLeast(edgeMarginPx)
        val rawStartX = (localLeft + offsetXPx).roundToInt()
        val rawEndX = (localRight - menuWidthPx + offsetXPx).roundToInt()
        val alignEnd = rawStartX + menuWidthPx > portalWidthPx - edgeMarginPx
        val x = (if (alignEnd) rawEndX else rawStartX).coerceIn(edgeMarginPx, maxX)

        val maxY = (portalHeightPx - menuHeightPx - edgeMarginPx).coerceAtLeast(edgeMarginPx)
        val belowY = (localBottom + offsetYPx).roundToInt()
        val aboveY = (localTop - menuHeightPx - offsetYPx).roundToInt()
        val spaceBelow = portalHeightPx - edgeMarginPx - belowY
        val spaceAbove = localTop - edgeMarginPx
        val placeAbove = spaceBelow < menuHeightPx && spaceAbove > spaceBelow
        val y = (if (placeAbove) aboveY else belowY).coerceIn(edgeMarginPx, maxY)

        val pivotX = if (alignEnd) 0.92f else 0.08f
        val pivotY = if (placeAbove) 1f else 0f
        return UiAnchoredOverlayPlacement(
            offset = IntOffset(x, y),
            transformOrigin = TransformOrigin(pivotX, pivotY),
        )
    }
}

@Stable
public class UiOverlayPortalEntry(
    public val id: String,
    anchorBoundsInRoot: Rect?,
    offset: DpOffset,
    onDismiss: () -> Unit,
    fullscreenModal: Boolean = false,
    content: @Composable () -> Unit,
) {
    public var anchorBoundsInRoot: Rect? by mutableStateOf(anchorBoundsInRoot)
    public var offset: DpOffset by mutableStateOf(offset)
    public var onDismiss: () -> Unit by mutableStateOf(onDismiss)
    public var fullscreenModal: Boolean by mutableStateOf(fullscreenModal)
    public var content: @Composable () -> Unit by mutableStateOf(content)
}

@Stable
public class UiOverlayPortalState {
    public val entries: androidx.compose.runtime.snapshots.SnapshotStateList<UiOverlayPortalEntry> =
        mutableStateListOf()
    public var portalOriginInRoot: Offset by mutableStateOf(Offset.Zero)
    public var portalSize: IntSize by mutableStateOf(IntSize.Zero)

    public fun upsert(entry: UiOverlayPortalEntry) {
        val idx = entries.indexOfFirst { it.id == entry.id }
        if (idx >= 0) {
            entries[idx] = entry
        } else {
            entries.add(entry)
        }
    }

    public fun remove(id: String) {
        entries.removeAll { it.id == id }
    }
}

public val LocalUiOverlayPortal = staticCompositionLocalOf<UiOverlayPortalState?> { null }

/**
 * Pure, skin-agnostic in-window overlay host rendered as the top-most sibling inside a screen's
 * overlay layer. Keeps anchored menus and sheets in the same Activity window so the active skin's
 * backdrop pipeline applies uniformly with zero OS PopupWindow/Dialog incompatibilities.
 */
@Composable
public fun UiOverlayPortalHost(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val portalState = remember { UiOverlayPortalState() }
    val density = LocalDensity.current
    val edgeMarginPx = with(density) { 8.dp.roundToPx() }

    CompositionLocalProvider(LocalUiOverlayPortal provides portalState) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .onGloballyPositioned { coords ->
                    portalState.portalOriginInRoot = coords.positionInRoot()
                    portalState.portalSize = coords.size
                },
        ) {
            content()

            portalState.entries.forEach { entry ->
                if (entry.fullscreenModal) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        entry.content()
                    }
                } else {
                    val reduceMotion = LocalUiRenderPolicy.current.reduceMotion
                    var appeared by remember(entry.id) { mutableStateOf(false) }
                    DisposableEffect(entry.id) {
                        appeared = true
                        onDispose { }
                    }
                    val progress by animateFloatAsState(
                        targetValue = if (appeared) 1f else 0f,
                        animationSpec = tween(
                            durationMillis = if (reduceMotion) 0 else 150,
                            easing = FastOutSlowInEasing,
                        ),
                        label = "uiOverlayPortalEntryProgress",
                    )
                    BackHandler(enabled = true) { entry.onDismiss() }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clickable(
                                interactionSource = remember(entry.id) { MutableInteractionSource() },
                                indication = null,
                                onClick = { entry.onDismiss() },
                            ),
                    )
                    val offsetXPx = with(density) { entry.offset.x.toPx() }
                    val offsetYPx = with(density) { entry.offset.y.toPx() }
                    val anchor = entry.anchorBoundsInRoot
                    val origin = portalState.portalOriginInRoot
                    Layout(
                        content = {
                            Box(
                                modifier = Modifier
                                    .graphicsLayer {
                                        val s = 0.94f + 0.06f * progress
                                        scaleX = s
                                        scaleY = s
                                        alpha = progress
                                    }
                                    .clickable(
                                        interactionSource = remember(entry.id) { MutableInteractionSource() },
                                        indication = null,
                                        onClick = {},
                                    ),
                            ) {
                                entry.content()
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    ) { measurables, constraints ->
                        val maxW = constraints.maxWidth.coerceAtLeast(1)
                        val maxH = constraints.maxHeight.coerceAtLeast(1)
                        val loose = Constraints(
                            minWidth = 0,
                            maxWidth = (maxW - edgeMarginPx * 2).coerceAtLeast(1),
                            minHeight = 0,
                            maxHeight = (maxH - edgeMarginPx * 2).coerceAtLeast(1),
                        )
                        val placeable = measurables.first().measure(loose)
                        val placement = if (anchor != null) {
                            UiOverlayAnchorMath.resolvePlacement(
                                anchorLeftPx = anchor.left,
                                anchorTopPx = anchor.top,
                                anchorRightPx = anchor.right,
                                anchorBottomPx = anchor.bottom,
                                portalOriginX = origin.x,
                                portalOriginY = origin.y,
                                portalWidthPx = maxW,
                                portalHeightPx = maxH,
                                menuWidthPx = placeable.width,
                                menuHeightPx = placeable.height,
                                offsetXPx = offsetXPx,
                                offsetYPx = offsetYPx,
                                edgeMarginPx = edgeMarginPx,
                            )
                        } else {
                            UiAnchoredOverlayPlacement(
                                offset = IntOffset(
                                    x = ((maxW - placeable.width) / 2).coerceAtLeast(edgeMarginPx),
                                    y = ((maxH - placeable.height) / 2).coerceAtLeast(edgeMarginPx),
                                ),
                                transformOrigin = TransformOrigin.Center,
                            )
                        }
                        layout(maxW, maxH) {
                            placeable.placeWithLayer(placement.offset.x, placement.offset.y) {
                                transformOrigin = placement.transformOrigin
                            }
                        }
                    }
                }
            }
        }
    }
}
