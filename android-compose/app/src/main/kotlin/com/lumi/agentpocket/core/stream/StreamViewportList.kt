package com.lumi.agentpocket

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

internal class StreamStickyMarginAnchor {
    var viewportTopInRootPx by mutableFloatStateOf(Float.NaN)
    var stickyTopInsetPx by mutableFloatStateOf(0f)
}

internal val LocalStreamStickyMarginAnchor = staticCompositionLocalOf<StreamStickyMarginAnchor?> { null }

@Composable
internal fun StreamViewportList(
    viewport: StreamViewportController,
    continuity: ChatContinuity,
    sessionId: String,
    chatOpenNonce: Long,
    resources: ChatResources,
    nightMode: Boolean,
    palette: String,
    pureReadingMode: Boolean,
    messageGutter: Dp,
    nativeSpacingDp: Int,
    topContentPadding: Dp,
    bottomContentPadding: Dp,
    stickyHost: StickyThoughtsHost,
    modifier: Modifier = Modifier,
    alignTucksByRole: Boolean = false,
    olderContent: (@Composable () -> Unit)? = null,
    renderRow: @Composable (
        index: Int,
        node: PocketModels.TurnNode,
        older: PocketModels.TurnNode?,
        quoteJump: (String) -> Unit
    ) -> Unit
) {
    val rows = viewport.rows
    val tucks = rememberMessageTucks(sessionId, chatOpenNonce)
    val tuckHintGate = rememberOneShotTuckHintGate(resources)
    DisposableEffect(continuity, tucks) {
        continuity.messageTucks = tucks
        onDispose { if (continuity.messageTucks === tucks) continuity.messageTucks = null }
    }
    val policy = StreamPolicy.Native
    val spacing = remember(policy, nativeSpacingDp, pureReadingMode) {
        streamViewportSpacing(policy, nativeSpacingDp, pureReadingMode)
    }
    val expandCompensator = rememberReverseStreamExpandCompensator(
        viewport.listState, topContentPadding, bottomContentPadding, viewport::onReadingShift
    )
    val reduceMotion = LocalReduceMotion.current
    val view = LocalView.current
    val density = LocalDensity.current
    val stickyMarginAnchor = remember { StreamStickyMarginAnchor() }
    stickyMarginAnchor.stickyTopInsetPx = with(density) { (topContentPadding + 6.dp).toPx() }
    var expiredToggleAtMs by remember { mutableLongStateOf(0L) }
    val latestToggleAtMs = viewport.lastProcessToggleAtMs
    val processTransitionActive = !reduceMotion &&
        latestToggleAtMs > 0L &&
        expiredToggleAtMs != latestToggleAtMs
    LaunchedEffect(latestToggleAtMs) {
        if (latestToggleAtMs > 0L) {
            delay(420L)
            expiredToggleAtMs = latestToggleAtMs
        }
    }
    val userScrollObserver = remember(viewport) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) {
                    viewport.beginUserScrollMeasurement()
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput) {
                    viewport.onUserScrollDelta(consumed.y != 0f)
                }
                return Offset.Zero
            }
        }
    }
    CompositionLocalProvider(
        LocalStreamViewport provides viewport,
        LocalReverseStreamExpandCompensator provides expandCompensator,
        LocalStickyThoughtsHost provides stickyHost,
        LocalStreamStickyMarginAnchor provides stickyMarginAnchor,
    ) {
        LazyColumn(
            state = viewport.listState,
            reverseLayout = true,
            modifier = modifier.fillMaxSize()
                .nestedScroll(userScrollObserver)
                .drawWithContent {
                    viewport.observeViewportDraw()
                    drawContent()
                    viewport.onViewportDrawn(view)
                }
                .layout { measurable, constraints ->
                    // Read the paragraph coordinates before LazyColumn measures at the new width.
                    val trackWidth = !isLookingAhead && constraints.hasFixedWidth
                    if (trackWidth) viewport.beforeWidthMeasure(constraints.maxWidth, bottomContentPadding.toPx())
                    val placeable = measurable.measure(constraints)
                    layout(placeable.width, placeable.height) {
                        placeable.placeRelative(0, 0)
                        if (trackWidth) viewport.onWidthPlaced(placeable.width)
                    }
                }
                .onPlaced { coordinates ->
                    viewport.markers.viewport = coordinates
                    expandCompensator.updateViewportCoordinates(coordinates)
                    stickyHost.updateViewportCoordinates(coordinates)
                    stickyMarginAnchor.viewportTopInRootPx = coordinates.positionInRoot().y
                },
            verticalArrangement = Arrangement.spacedBy(spacing.itemDp.dp, Alignment.Bottom),
            contentPadding = PaddingValues(top = topContentPadding, bottom = bottomContentPadding)
        ) {
            itemsIndexed(rows, key = { _, node -> node.streamRowKey() }, contentType = { _, node ->
                // LazyColumn only needs a reuse hint. The row renderer interprets the content.
                val meta = node.meta ?: node.raw?.optJSONObject("meta")
                when {
                    meta?.optJSONObject("questionAnswer") != null -> "question_answer"
                    node.attachments.isNotEmpty() || node.richRefs.isNotEmpty() -> "media"
                    node.role == "user" -> "user"
                    else -> "assistant"
                }
            }) { index, node ->
                val older = rows.getOrNull(index + 1)
                val gap = viewport.gapBefore(spacing, node, older)
                val topBanner = viewport.topBanner(node.id)?.takeIf { it.count >= 2 }
                val ownerId = viewport.projection.hierarchy.ownerOf(node.id)
                val isProcessChild = ownerId != null && ownerId != node.id
                // Keep fadeIn/fadeOut animation nodes attached to expanded process children
                // regardless of how long they stayed open so collapse always fades out smoothly
                // (P-2LV P2), while gating placementSpec on processTransitionActive so normal
                // scrolling / pagination / session switches never animate placement.
                val rowMod = if (!reduceMotion && (processTransitionActive || isProcessChild)) {
                    Modifier
                        .fillMaxWidth()
                        .animateItem(
                            fadeInSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                            placementSpec = if (processTransitionActive) {
                                tween(durationMillis = 260, easing = FastOutSlowInEasing)
                            } else {
                                null
                            },
                            fadeOutSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                        )
                } else {
                    Modifier.fillMaxWidth()
                }
                Column(rowMod) {
                    if (gap > 0) Spacer(Modifier.height(gap.dp))
                    if (topBanner != null) {
                        ExpandedProcessTopPill(
                            count = topBanner.count, night = nightMode, palette = palette,
                            horizontalPadding = messageGutter,
                            onCollapse = { viewport.collapse(topBanner, false) }
                        )
                    }
                    val quoteJump: (String) -> Unit = remember(viewport, node.id) {
                        { snippet -> viewport.quote(node.id, snippet) }
                    }
                    MessageSideTuck(
                        node, tucks, nightMode, palette, messageGutter,
                        sessionId = sessionId, allowPackProcess = !pureReadingMode,
                        horizontalAlignment = if (alignTucksByRole && node.role == "user") Alignment.End else Alignment.Start,
                        hintGate = tuckHintGate,
                    ) { renderRow(index, node, older, quoteJump) }
                }
            }
            if (olderContent != null) item("older") { olderContent() }
        }
    }
}
