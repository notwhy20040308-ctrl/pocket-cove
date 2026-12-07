@file:JvmName("PaperStationerySheetKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.core.theme.keepSheetOnStatusBarSwipe
import com.lumi.agentpocket.core.theme.PocketDialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.lumi.agentpocket.core.theme.ProvideAppLanguageLocals
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Pure Paper Stationery pull-up folio sheet (zero Liquid Glass / GlassProbe dependency).
 * Keeps the same smooth nested-scroll drag-to-dismiss & IME keyboard stability as StableGlassBottomSheet,
 * rendered with procedural cotton paper texture, editorial binding stripe, and crisp ink framing.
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
    content: @Composable ColumnScope.() -> Unit
) {
    val material = rememberPocketDrawerMaterial(
        dark = night,
        defaultRadius = 14.dp,
        shape = { radius -> RoundedCornerShape(topStart = radius, topEnd = radius) },
        nativeGlass = false
    )
    val reduceMotion by rememberUpdatedState(LocalReduceMotion.current || material?.recipe?.snapMotion == true)
    val scope = rememberCoroutineScope()
    val latestOnDismiss by rememberUpdatedState(onDismissRequest)
    val latestInterceptBack by rememberUpdatedState(interceptBackPress)
    val latestOnBackPress by rememberUpdatedState(onBackPress)
    val animateEntranceOnMount = remember { animateEntrance && !reduceMotion }
    val entranceTravelPx = with(LocalDensity.current) { entranceTravel?.toPx() }
    var sheetHeightPx by remember { mutableFloatStateOf(0f) }
    var offsetPx by remember { mutableFloatStateOf(if (animateEntranceOnMount) Float.NaN else 0f) }
    var awaitingFirstDraw by remember { mutableStateOf(false) }
    var entryTint by remember { mutableFloatStateOf(1f) }
    var entryAlpha by remember { mutableFloatStateOf(1f) }
    var closing by remember { mutableStateOf(false) }
    var settleJob by remember { mutableStateOf<Job?>(null) }

    fun animateOffsetTo(
        target: Float,
        initialVelocity: Float = 0f,
        waitForFirstDraw: Boolean = false,
        shortEntry: Boolean = false,
        onFinished: (() -> Unit)? = null
    ) {
        settleJob?.cancel()
        val maxH = if (sheetHeightPx > 1f) sheetHeightPx else 1200f
        val start = if (offsetPx.isNaN()) maxH else offsetPx.coerceIn(0f, maxH)
        val clampedTarget = target.coerceIn(0f, maxH)
        if (reduceMotion) {
            awaitingFirstDraw = false
            offsetPx = clampedTarget
            onFinished?.invoke()
            return
        }
        awaitingFirstDraw = waitForFirstDraw
        if (shortEntry) {
            entryTint = enteringPanelTint(0f)
            entryAlpha = enteringPanelContentAlpha(0f)
        }
        settleJob = scope.launch {
            try {
                val effectiveMaxH: Float
                val effectiveStart: Float
                val effectiveTarget: Float
                if (waitForFirstDraw) {
                    // Park offscreen across 2 vsyncs so Dialog creation, first layout, and GPU upload
                    // complete before the entrance spring starts ticking at a clean t = 0 frame.
                    withFrameNanos { }
                    withFrameNanos { }
                    awaitingFirstDraw = false
                    val readyHeight = if (sheetHeightPx > 1f) sheetHeightPx else start
                    effectiveMaxH = readyHeight
                    effectiveStart = readyHeight
                    effectiveTarget = 0f
                    offsetPx = readyHeight
                } else {
                    effectiveMaxH = maxH
                    effectiveStart = start
                    effectiveTarget = clampedTarget
                }
                animate(
                    initialValue = effectiveStart,
                    targetValue = effectiveTarget,
                    initialVelocity = initialVelocity,
                    animationSpec = if (onFinished != null) {
                        tween(durationMillis = 200, easing = FastOutSlowInEasing)
                    } else if (shortEntry) {
                        panelEntryAnimation
                    } else {
                        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
                    }
                ) { value, _ ->
                    val currentMax = if (sheetHeightPx > 1f) sheetHeightPx else effectiveMaxH
                    offsetPx = value.coerceIn(0f, currentMax)
                    if (shortEntry && effectiveStart > effectiveTarget) {
                        val p = (effectiveStart - value) / (effectiveStart - effectiveTarget)
                        entryTint = enteringPanelTint(p)
                        entryAlpha = enteringPanelContentAlpha(p)
                    }
                }
            } finally {
                if (shortEntry) {
                    entryTint = 1f
                    entryAlpha = 1f
                }
                if (waitForFirstDraw) awaitingFirstDraw = false
                onFinished?.invoke()
            }
        }
    }

    fun dismissWithAnimation(initialVelocity: Float = 0f) {
        if (closing) return
        closing = true
        val target = if (sheetHeightPx > 1f) sheetHeightPx else 1200f
        animateOffsetTo(target, initialVelocity.coerceAtLeast(0f)) { latestOnDismiss() }
    }

    fun settleSheet(velocityY: Float) {
        if (closing || sheetHeightPx <= 1f || offsetPx.isNaN()) return
        val cur = offsetPx.coerceIn(0f, sheetHeightPx)
        when {
            velocityY > 1400f -> dismissWithAnimation(velocityY)
            velocityY < -900f -> animateOffsetTo(0f, velocityY)
            cur > sheetHeightPx * 0.28f -> dismissWithAnimation(velocityY)
            else -> animateOffsetTo(0f, velocityY)
        }
    }

    val sheetNestedScroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (closing || sheetHeightPx <= 1f || offsetPx.isNaN() || source != NestedScrollSource.UserInput) return Offset.Zero
                val dy = available.y
                if (offsetPx > 0.5f) {
                    awaitingFirstDraw = false
                    settleJob?.cancel()
                    val next = (offsetPx + dy).coerceIn(0f, sheetHeightPx)
                    val consumed = next - offsetPx
                    offsetPx = next
                    return Offset(0f, consumed)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (closing || sheetHeightPx <= 1f || offsetPx.isNaN() || source != NestedScrollSource.UserInput) return Offset.Zero
                val dy = available.y
                if (dy > 0f) {
                    settleJob?.cancel()
                    val next = (offsetPx + dy).coerceAtMost(sheetHeightPx)
                    val consumedY = next - offsetPx
                    offsetPx = next
                    return Offset(0f, consumedY)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (!closing && sheetHeightPx > 1f && !offsetPx.isNaN() && offsetPx > 0.5f) {
                    settleSheet(available.y)
                    return Velocity(0f, available.y)
                }
                return Velocity.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (!closing && sheetHeightPx > 1f && !offsetPx.isNaN() && offsetPx > 0.5f) {
                    settleSheet(available.y)
                    return Velocity(0f, available.y)
                }
                return Velocity.Zero
            }
        }
    }

    val handleDragState = rememberDraggableState { delta ->
        if (closing || sheetHeightPx <= 1f || offsetPx.isNaN()) return@rememberDraggableState
        awaitingFirstDraw = false
        settleJob?.cancel()
        offsetPx = (offsetPx + delta).coerceIn(0f, sheetHeightPx)
    }

    val maxScrimAlpha = if (night) 0.62f else 0.34f
    val sheetShape = material?.shape ?: RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)
    val stampAccent = material?.accent ?: JournalPaper.stamp(palette, night)
    val ruleCol = material?.divider ?: JournalPaper.rule(night)

    PocketDialog(
        onDismissRequest = {
            if (latestInterceptBack && latestOnBackPress != null) {
                latestOnBackPress?.invoke()
            } else {
                dismissWithAnimation()
            }
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false
        )
    ) {
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            if (dialogWindow != null) {
                if (dialogWindow.attributes.dimAmount != 0f) dialogWindow.setDimAmount(0f)
                if (dialogWindow.attributes.windowAnimations != 0) dialogWindow.setWindowAnimations(0)
            }
        }
        ProvideAppLanguageLocals {
        Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val fraction = when {
                            sheetHeightPx > 1f && !offsetPx.isNaN() -> (1f - (offsetPx / sheetHeightPx)).coerceIn(0f, 1f)
                            !animateEntranceOnMount -> 1f
                            else -> 0f
                        }
                        alpha = maxScrimAlpha * fraction * entryTint
                    }
                    .background(material?.scrim ?: Color(0xFF14110E))
                    .keepSheetOnStatusBarSwipe()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { dismissWithAnimation() }
                    )
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .then(if (fullBleedTop) Modifier.fillMaxHeight() else Modifier.padding(top = 14.dp))
                    .imePadding()
            ) {
                Surface(
                    shape = sheetShape,
                    color = if (material == null) JournalPaper.page(night) else Color.Transparent,
                    contentColor = material?.ink ?: JournalPaper.ink(night),
                    tonalElevation = 0.dp,
                    shadowElevation = 0.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .onSizeChanged { sz ->
                            val h = sz.height.toFloat()
                            if (h <= 1f) return@onSizeChanged
                            val oldHeight = sheetHeightPx
                            val firstMeasure = oldHeight <= 1f || offsetPx.isNaN()
                            sheetHeightPx = h
                            if (firstMeasure) {
                                if (animateEntranceOnMount) {
                                    val resting = 0f
                                    offsetPx = sheetEntranceOffsetPx(h, resting, entranceTravelPx)
                                    animateOffsetTo(resting, waitForFirstDraw = entranceTravelPx == null, shortEntry = entranceTravelPx != null)
                                } else {
                                    offsetPx = 0f
                                }
                            } else if (!closing) {
                                offsetPx = when {
                                    awaitingFirstDraw || (oldHeight > 1f && offsetPx >= oldHeight - 1f) -> h
                                    offsetPx <= 0.5f -> 0f
                                    else -> offsetPx.coerceIn(0f, h)
                                }
                            }
                        }
                        .graphicsLayer {
                            if (offsetPx.isNaN()) {
                                alpha = 0f
                                translationY = 4000f
                            } else {
                                alpha = entryAlpha
                                translationY = offsetPx
                            }
                        }
                        .nestedScroll(sheetNestedScroll)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(sheetShape)
                            .then(material?.modifier ?: Modifier.drawBehind {
                                PaperTextureCache.baseBrush(night)?.let { drawRect(brush = it) }
                            })
                            .border(1.dp, ruleCol, sheetShape)
                            .navigationBarsPadding()
                    ) {
                        // Top notebook binding stripe + tactile kraft handle
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .background(stampAccent.copy(alpha = if (night) 0.72f else 0.85f))
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(24.dp)
                                .draggable(
                                    state = handleDragState,
                                    orientation = Orientation.Vertical,
                                    onDragStopped = { velocity -> settleSheet(velocity) }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(40.dp)
                                    .height(3.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(JournalPaper.ruleStrong(night))
                            )
                        }
                        ProvidePocketMaterialColors(material) { content() }
                    }
                }
            }
        }
        }
    }
}

@Composable
internal fun JournalCloseButton(
    night: Boolean,
    onClick: () -> Unit
) {
    val closeDesc = stringResource(R.string.common_close_panel)
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(RoundedCornerShape(6.dp))
            .journalIconButton(night, cornerRadius = 6.dp)
            .semantics { contentDescription = closeDesc }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            Icons.Rounded.Close,
            contentDescription = null,
            tint = JournalPaper.ink(night),
            modifier = Modifier.size(15.dp)
        )
    }
}
