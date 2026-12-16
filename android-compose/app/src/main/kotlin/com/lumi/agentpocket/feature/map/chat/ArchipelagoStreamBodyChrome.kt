package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

internal data class JumpPillNavigationState(
    val showPill: Boolean,
    val prevUserRevIdx: Int?,
    val nextUserRevIdx: Int? = null,
)

internal val LocalGlassJumpPillTransition = compositionLocalOf<Transition<Boolean>?> { null }

internal fun shouldCaptureJumpPillBackdrop(
    currentVisible: Boolean,
    targetVisible: Boolean,
    transitionRunning: Boolean,
): Boolean = currentVisible || targetVisible || transitionRunning

@Composable
internal fun JumpPillVisibilityContainer(
    visible: Boolean,
    bottomPadding: Dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val reduceMotion = LocalReduceMotion.current
    val enter = if (reduceMotion) fadeIn(tween(90)) else fadeIn(tween(160)) + slideInVertically(tween(180)) { it / 2 }
    val exit = if (reduceMotion) fadeOut(tween(80)) else fadeOut(tween(130)) + slideOutVertically(tween(150)) { it / 2 }
    val paddedModifier = modifier.padding(end = 12.dp, bottom = bottomPadding)
    val glassTransition = LocalGlassJumpPillTransition.current
    if (glassTransition == null) {
        AnimatedVisibility(visible = visible, enter = enter, exit = exit, modifier = paddedModifier) {
            content()
        }
    } else {
        glassTransition.AnimatedVisibility(visible = { it }, enter = enter, exit = exit, modifier = paddedModifier) {
            content()
        }
    }
}

@Composable
internal fun FloatingJumpPillActionRow(
    navState: JumpPillNavigationState,
    jumpSpec: FloatingJumpPillGlassSpec,
    hasHiddenUpdates: Boolean,
    nightMode: Boolean,
    inkMain: Color,
    inkSub: Color,
    onOpenOutline: () -> Unit,
    onJumpPrevUser: (Int) -> Unit,
    onJumpLatest: () -> Unit,
) {
    val skinTokens = LocalUiSkinTokens.current
    CompositionLocalProvider(LocalIndication provides GlassChromeIndication(if (nightMode) Color.Black else Color.White)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(
                horizontal = jumpSpec.horizontalPaddingDp.dp,
                vertical = jumpSpec.verticalPaddingDp.dp,
            ),
        ) {
            JumpPrevTurnAction(
                enabled = navState.prevUserRevIdx != null,
                tint = inkMain,
                disabledTint = inkSub.copy(alpha = 0.36f),
                onClick = { navState.prevUserRevIdx?.let(onJumpPrevUser) },
            )
            Box(
                modifier = Modifier
                    .width(jumpSpec.dividerWidthDp.dp)
                    .height(jumpSpec.dividerHeightDp.dp)
                    .background(inkSub.copy(alpha = jumpSpec.dividerAlpha)),
            )
            JumpOutlineAction(ink = inkMain, onOpenOutline = onOpenOutline)
            Box(
                modifier = Modifier
                    .width(jumpSpec.dividerWidthDp.dp)
                    .height(jumpSpec.dividerHeightDp.dp)
                    .background(inkSub.copy(alpha = jumpSpec.dividerAlpha)),
            )
            JumpNextTurnAction(
                enabled = navState.nextUserRevIdx != null,
                tint = inkMain,
                disabledTint = inkSub.copy(alpha = 0.36f),
                onClick = { navState.nextUserRevIdx?.let(onJumpPrevUser) },
            )
            Box(
                modifier = Modifier
                    .width(jumpSpec.dividerWidthDp.dp)
                    .height(jumpSpec.dividerHeightDp.dp)
                    .background(inkSub.copy(alpha = jumpSpec.dividerAlpha)),
            )
            JumpLatestAction(
                hasHiddenUpdates = hasHiddenUpdates,
                tint = inkMain,
                badgeColor = skinTokens.colors.live,
                onClick = onJumpLatest,
            )
        }
    }
}

@Composable
internal fun rememberJumpPillVisible(
    listState: LazyListState,
    hasHiddenUpdates: Boolean,
    suppressBottomOffsetPill: Boolean,
): Boolean {
    val visible by remember(listState, hasHiddenUpdates, suppressBottomOffsetPill) {
        derivedStateOf {
            ReverseStreamExpandCompensation.shouldShowJumpPill(
                hasHiddenUpdates = hasHiddenUpdates,
                firstVisibleItemIndex = listState.firstVisibleItemIndex,
                firstVisibleItemScrollOffsetPx = listState.firstVisibleItemScrollOffset,
                suppressBottomOffsetOnly = suppressBottomOffsetPill,
            )
        }
    }
    return visible
}

internal fun resolveJumpPillTurnTargets(
    hierarchy: TurnHierarchy,
    visibleIndices: List<Int>,
    visibleOffsetsPx: List<Int>,
    firstVisibleItemIndex: Int,
): Pair<Int?, Int?> {
    val topVisibleIdx = visibleIndices.lastOrNull() ?: firstVisibleItemIndex
    val prevUserRevIdx = hierarchy.previousMainReverseIndex(topVisibleIdx)
        ?: hierarchy.previousMainReverseIndex(firstVisibleItemIndex)
    // In a reverseLayout LazyColumn, items ordered bottom -> top have increasing index.
    // Anchoring "next question" on the bottommost item whose bottom edge is clear of the composer
    // (offset >= 0, falling back to firstVisibleItemIndex for a single tall item) prevents
    // re-targeting a question already visible in the middle of the viewport.
    val bottomAnchorIdx = visibleIndices.indices
        .firstOrNull { i -> visibleOffsetsPx.getOrElse(i) { 0 } >= 0 }
        ?.let { visibleIndices[it] }
        ?: firstVisibleItemIndex
    val nextUserRevIdx = hierarchy.nextMainReverseIndex(bottomAnchorIdx)
    return prevUserRevIdx to nextUserRevIdx
}

internal fun resolveJumpPillTurnTargets(
    hierarchy: TurnHierarchy,
    visibleItems: List<LazyListItemInfo>,
    firstVisibleItemIndex: Int,
): Pair<Int?, Int?> {
    val topVisibleIdx = if (visibleItems.isNotEmpty()) {
        visibleItems[visibleItems.lastIndex].index
    } else {
        firstVisibleItemIndex
    }
    val prevUserRevIdx = hierarchy.previousMainReverseIndex(topVisibleIdx)
        ?: hierarchy.previousMainReverseIndex(firstVisibleItemIndex)
    var bottomAnchorIdx = firstVisibleItemIndex
    for (i in visibleItems.indices) {
        val item = visibleItems[i]
        if (item.offset >= 0) {
            bottomAnchorIdx = item.index
            break
        }
    }
    val nextUserRevIdx = hierarchy.nextMainReverseIndex(bottomAnchorIdx)
    return prevUserRevIdx to nextUserRevIdx
}

@Composable
internal fun rememberJumpPillNavigationState(
    listState: LazyListState,
    reversedTurns: List<PocketModels.TurnNode>,
    hasHiddenUpdates: Boolean,
    suppressBottomOffsetPill: Boolean,
    renderer: PlatformRenderer = GenericFallbackRenderer
): JumpPillNavigationState {
    val showPill = LocalGlassJumpPillTransition.current?.targetState
        ?: rememberJumpPillVisible(listState, hasHiddenUpdates, suppressBottomOffsetPill)
    val hierarchy = remember(reversedTurns, renderer) {
        TurnHierarchy.build(reversedTurns.asReversed().map { it.toHierarchyMessage(renderer) })
    }
    val turnTargets by remember(listState, hierarchy) {
        derivedStateOf {
            resolveJumpPillTurnTargets(
                hierarchy = hierarchy,
                visibleItems = listState.layoutInfo.visibleItemsInfo,
                firstVisibleItemIndex = listState.firstVisibleItemIndex,
            )
        }
    }
    return JumpPillNavigationState(
        showPill = showPill,
        prevUserRevIdx = turnTargets.first,
        nextUserRevIdx = turnTargets.second,
    )
}

internal fun resolveFloatingJumpPillGlassSpec(
    night: Boolean,
    palette: String,
): FloatingJumpPillGlassSpec = FloatingJumpPillGlassSpec(
    tier = GlassMaterialTier.FLOATING_ISLAND,
    elevationDp = if (night) 10f else 12f,
    usesOpaquePanelCore = false,
    surfaceCore = Color.Unspecified,
    horizontalPaddingDp = 5f,
    verticalPaddingDp = 3f,
    dividerWidthDp = 0.5f,
    dividerHeightDp = 13f,
    dividerAlpha = if (night) 0.14f else 0.12f,
    palette = palette,
    accentTint = BuiltInSkinsBootstrap.resolveTokens(skinId = "liquid_glass", night = night, palette = palette).colors.accent,
)

@Composable
internal fun PlatformMetaBadgePill(
    badge: MessageMetaBadge,
    nightMode: Boolean,
    accent: Color,
    inkSub: Color,
) {
    if (TRACE_GLASS) GlassProbe.hit("PlatformMetaBadgePill")
    val skinTokens = LocalUiSkinTokens.current
    val col = when (badge.tone) {
        MessageMetaBadge.BadgeTone.ACCENT -> accent
        MessageMetaBadge.BadgeTone.WARN -> skinTokens.colors.warn
        MessageMetaBadge.BadgeTone.LIVE -> skinTokens.colors.live
        MessageMetaBadge.BadgeTone.DANGER -> skinTokens.colors.danger
        MessageMetaBadge.BadgeTone.NEUTRAL -> inkSub
    }
    val baseFill = if (nightMode) Color(0xFF0E1116).copy(alpha = 0.80f) else Color.White.copy(alpha = 0.82f)
    val fill = if (nightMode) baseFill else col.copy(alpha = 0.06f).compositeOver(baseFill)
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(fill)
            .border(0.65.dp, col.copy(alpha = if (nightMode) 0.34f else 0.24f), CircleShape)
            .padding(horizontal = 6.5.dp, vertical = 1.5.dp),
    ) {
        Text(
            text = badge.localizedLabel(),
            fontSize = 9.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = ContrastGuard.badgeInk(col, fill, nightMode),
            maxLines = 1,
        )
    }
}
