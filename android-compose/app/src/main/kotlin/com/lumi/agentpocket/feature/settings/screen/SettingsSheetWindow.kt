@file:JvmName("PocketSettingsSheetKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.core.theme.keepSheetOnStatusBarSwipe
import com.lumi.agentpocket.core.theme.PocketDialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.theme.ProvideAppLanguageLocals
import com.lumi.agentpocket.skin.glass.surface.AppliedGlassWindowBlur
import com.lumi.agentpocket.skin.glass.surface.GlassSheetPreset
import com.lumi.agentpocket.skin.glass.surface.resolveGlassSheetOpticalSpec
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

internal enum class SettingsDestination(@StringRes val titleRes: Int) {
    Overview(R.string.common_settings),
    Connection(R.string.settings_dest_connection),
    Update(R.string.settings_dest_update),
    Telemetry(R.string.settings_dest_telemetry),
    Diagnostics(R.string.settings_dest_diagnostics),
    About(R.string.settings_dest_about)
}

// The settings window lives above the keyed skin mount as a single persistent bottom sheet
// (ISS-189 zero-flash theme crossfade + ISS-200 unified bottom drawer with X/Y axis separation).
@Composable
internal fun AdaptiveThemeBottomSheet(
    settingsDestination: SettingsDestination,
    @Suppress("UNUSED_PARAMETER") paper: Boolean,
    night: Boolean,
    palette: String,
    onDismiss: () -> Unit,
    onBack: () -> Unit,
    settingsProbe: PerformanceScreenProbe,
    onDismissStarted: () -> Unit,
    content: @Composable (SettingsDestination) -> Unit
) {
    val scope = rememberCoroutineScope()
    val latestDestination by rememberUpdatedState(settingsDestination)
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val latestOnBack by rememberUpdatedState(onBack)

    var sheetHeightPx by remember { mutableFloatStateOf(0f) }
    var offsetPx by remember { mutableFloatStateOf(Float.NaN) }
    var closing by remember { mutableStateOf(false) }
    var settleJob by remember { mutableStateOf<Job?>(null) }

    fun animateOffsetTo(target: Float, initialVelocity: Float = 0f, onFinished: (() -> Unit)? = null) {
        settleJob?.cancel()
        val maxH = if (sheetHeightPx > 1f) sheetHeightPx else 1200f
        val start = if (offsetPx.isNaN()) maxH else offsetPx.coerceIn(0f, maxH)
        val clampedTarget = target.coerceIn(0f, maxH)
        settleJob = scope.launch {
            try {
                animate(
                    initialValue = start,
                    targetValue = clampedTarget,
                    initialVelocity = initialVelocity,
                    animationSpec = if (onFinished != null) {
                        tween(durationMillis = 205, easing = FastOutSlowInEasing)
                    } else {
                        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
                    }
                ) { value, _ ->
                    offsetPx = value.coerceIn(0f, maxH)
                }
            } finally {
                onFinished?.invoke()
            }
        }
    }

    fun dismissWithAnimation(initialVelocity: Float = 0f) {
        if (closing) return
        closing = true
        onDismissStarted()
        val target = if (sheetHeightPx > 1f) sheetHeightPx else 1200f
        animateOffsetTo(target, initialVelocity.coerceAtLeast(0f)) {
            latestOnDismiss()
        }
    }

    fun handleNavEvent(event: SettingsSheetNavEvent) {
        if (closing) return
        when (val outcome = reduceSettingsSheetNavigation(latestDestination, event)) {
            is SettingsSheetNavOutcome.DismissAll -> dismissWithAnimation(outcome.initialVelocityPxPerSec)
            is SettingsSheetNavOutcome.Stay -> {
                if (event is SettingsSheetNavEvent.DragReleased) {
                    animateOffsetTo(0f, event.velocityYPxPerSec)
                } else if (outcome.nextDestination == SettingsDestination.Overview && latestDestination != SettingsDestination.Overview) {
                    latestOnBack()
                }
            }
        }
    }

    val latestHandleNavEvent by rememberUpdatedState(::handleNavEvent)

    val handleDragState = rememberDraggableState { delta ->
        if (closing || sheetHeightPx <= 1f || offsetPx.isNaN()) return@rememberDraggableState
        settleJob?.cancel()
        offsetPx = (offsetPx + delta).coerceIn(0f, sheetHeightPx)
    }

    val sheetNestedScroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (closing || sheetHeightPx <= 1f || offsetPx.isNaN()) return Offset.Zero
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                if (offsetPx > 0.5f) {
                    settleJob?.cancel()
                    val next = (offsetPx + available.y).coerceIn(0f, sheetHeightPx)
                    val consumed = next - offsetPx
                    offsetPx = next
                    return Offset(0f, consumed)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (closing || sheetHeightPx <= 1f || offsetPx.isNaN()) return Offset.Zero
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                if (available.y > 0f) {
                    settleJob?.cancel()
                    val next = (offsetPx + available.y).coerceAtMost(sheetHeightPx)
                    val consumedY = next - offsetPx
                    offsetPx = next
                    return Offset(0f, consumedY)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (closing || sheetHeightPx <= 1f || offsetPx.isNaN()) return Velocity.Zero
                if (offsetPx > 0.5f) {
                    latestHandleNavEvent(
                        SettingsSheetNavEvent.DragReleased(
                            offsetPx = offsetPx,
                            sheetHeightPx = sheetHeightPx,
                            velocityYPxPerSec = available.y
                        )
                    )
                    return Velocity(0f, available.y)
                }
                return Velocity.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (closing || sheetHeightPx <= 1f || offsetPx.isNaN()) return Velocity.Zero
                if (offsetPx > 0.5f) {
                    latestHandleNavEvent(
                        SettingsSheetNavEvent.DragReleased(
                            offsetPx = offsetPx,
                            sheetHeightPx = sheetHeightPx,
                            velocityYPxPerSec = available.y
                        )
                    )
                    return Velocity(0f, available.y)
                }
                return Velocity.Zero
            }
        }
    }

    PocketDialog(
        onDismissRequest = { handleNavEvent(SettingsSheetNavEvent.SystemBack) },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false
        )
    ) {
        val provider = LocalUiSurfaceProvider.current
        val activeTokens = LocalUiSkinTokens.current
        val resolvedTokens = remember(activeTokens, provider, night, palette) {
            if (
                activeTokens.skinId == provider.skinId &&
                activeTokens.night == night &&
                activeTokens.palette == palette
            ) {
                activeTokens
            } else {
                provider.resolveTokens(night = night, palette = palette)
            }
        }
        val dialogView = LocalView.current
        val window = (dialogView.parent as? DialogWindowProvider)?.window
        SideEffect { settingsProbe.applied(true, "settings_opened") }
        val settingsBlurPx = with(LocalDensity.current) {
            resolveGlassSheetOpticalSpec(GlassSheetPreset.DENSE_READER, night, palette).dialogBlurBehindDp.dp.roundToPx()
        }
        val renderPolicy = LocalRenderPolicy.current
        val appliedBlur = AppliedGlassWindowBlur.rememberApplied(
            enabled = resolvedTokens.capabilities.supportsLiveBackdrop &&
                (renderPolicy.allowWindowBlur || renderPolicy.allowDownsampledOpticalBackdrop),
            radiusPx = settingsBlurPx,
            dialog = window,
        )
        LaunchedEffect(window) {
            window?.setDimAmount(0f)
            window?.setWindowAnimations(0)
        }
        DialogBackPressInterceptor(
            enabled = true,
            onBack = { handleNavEvent(SettingsSheetNavEvent.SystemBack) }
        )

        ProvideAppLanguageLocals {
        val scrimBase by animateColorAsState(
            targetValue = resolvedTokens.colors.scrimColor,
            animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
            label = "settingsScrimColor"
        )
        val scrimMaxAlpha by animateFloatAsState(
            targetValue = SettingsSheetSpec.maxScrimAlpha(resolvedTokens),
            animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
            label = "settingsScrimAlpha"
        )

        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val desiredSheetHeight = maxHeight * SettingsSheetSpec.SHEET_HEIGHT_FRACTION
            val closeSettingsDesc = stringResource(R.string.settings_close_and_return_desc)

            // Full-screen soft translucent scrim (no mid-screen cut line); tapping top ~13% exposed area closes all in 1 step
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val fraction = when {
                            sheetHeightPx > 1f && !offsetPx.isNaN() -> (1f - offsetPx / sheetHeightPx).coerceIn(0f, 1f)
                            else -> 0f
                        }
                        alpha = scrimMaxAlpha * fraction
                    }
                    .background(scrimBase)
                    .semantics { contentDescription = closeSettingsDesc }
                    .keepSheetOnStatusBarSwipe()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { handleNavEvent(SettingsSheetNavEvent.TopScrimTap) }
                    )
            )

            // Bottom-aligned sheet container kept outside Crossfade so skin/theme switches never jump or re-slide
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(top = 12.dp)
                    .imePadding()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = desiredSheetHeight)
                        .fillMaxHeight()
                        .onSizeChanged { sz ->
                            val h = sz.height.toFloat()
                            if (h <= 1f) return@onSizeChanged
                            val firstMeasure = sheetHeightPx <= 1f || offsetPx.isNaN()
                            sheetHeightPx = h
                            if (firstMeasure) {
                                offsetPx = h
                                animateOffsetTo(0f, 0f)
                            } else if (!closing) {
                                offsetPx = if (offsetPx <= 0.5f) 0f else offsetPx.coerceIn(0f, h)
                            }
                        }
                        .drawWithContent {
                            drawContent()
                            // The first measured frame starts with the sheet entirely offscreen.
                            if (settingsProbe.hasPending && !closing && offsetPx < sheetHeightPx) {
                                settingsProbe.drawn(dialogView)
                            }
                        }
                        .graphicsLayer {
                            if (offsetPx.isNaN()) {
                                alpha = 0f
                                translationY = 4000f
                            } else {
                                alpha = 1f
                                translationY = offsetPx
                            }
                        }
                        .nestedScroll(sheetNestedScroll)
                ) {
                    // Layer 1: Theme-crossfaded stateless backdrop shell (ISS-189 zero-flash Glass <-> Paper / Day <-> Night / Palette).
                    // Strictly decoupled from SaveableStateHolder & AnimatedContent so concurrent transition frames
                    // can never mount duplicate page keys (ISS-207).
                    val editorialSurface = !resolvedTokens.capabilities.floatingChrome
                    Crossfade(
                        targetState = SettingsChromeKey(
                            paper = editorialSurface,
                            night = night,
                            palette = palette,
                            skinId = provider.skinId,
                        ),
                        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                        modifier = Modifier.matchParentSize(),
                        label = "settingsThemeCrossfade"
                    ) { chrome ->
                        // Crossfade can retain an outgoing live-backdrop frame after an editorial window takes ownership.
                        CompositionLocalProvider(LocalAppliedGlassWindowBlur provides appliedBlur) {
                            SettingsSheetBackdropShell(
                                skinId = chrome.skinId,
                                paper = editorialSurface || chrome.paper,
                                night = chrome.night,
                                palette = chrome.palette,
                            )
                        }
                    }

                    // Layer 2: Single persistent settings host outside theme Crossfade (ISS-207).
                    val radius = SettingsSheetSpec.topCornerDp(resolvedTokens).dp
                    val bottomRadius = SettingsSheetSpec.BOTTOM_CORNER_DP.dp
                    val contentClipShape = RoundedCornerShape(
                        topStart = radius,
                        topEnd = radius,
                        bottomStart = bottomRadius,
                        bottomEnd = bottomRadius
                    )
                    val chromeColorSpec = tween<Color>(durationMillis = 220, easing = FastOutSlowInEasing)
                    val accent by animateColorAsState(
                        targetValue = resolvedTokens.colors.accent,
                        animationSpec = chromeColorSpec,
                        label = "settingsAccent"
                    )
                    val ink by animateColorAsState(
                        targetValue = resolvedTokens.colors.inkPrimary,
                        animationSpec = chromeColorSpec,
                        label = "settingsInk"
                    )
                    val edge by animateColorAsState(
                        targetValue = resolvedTokens.colors.divider,
                        animationSpec = chromeColorSpec,
                        label = "settingsEdge"
                    )
                    val pillIdleBg by animateColorAsState(
                        targetValue = resolvedTokens.colors.pillIdleBg,
                        animationSpec = chromeColorSpec,
                        label = "settingsPillIdleBg"
                    )
                    val handleColor by animateColorAsState(
                        targetValue = if (resolvedTokens.capabilities.showEditorialDoubleRules) {
                            resolvedTokens.colors.divider.copy(alpha = 0.92f)
                        } else {
                            ink.copy(alpha = if (night) 0.30f else 0.22f)
                        },
                        animationSpec = chromeColorSpec,
                        label = "settingsHandle"
                    )
                    val pageStateHolder = rememberSaveableStateHolder()

                    CompositionLocalProvider(
                        LocalUiSurfaceProvider provides provider,
                        LocalUiSkinTokens provides resolvedTokens,
                        LocalContentColor provides ink
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(contentClipShape)
                                .navigationBarsPadding(),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            // Tactile Drag Handle + Unified Persistent Top Bar (pulling down closes entire sheet)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .draggable(
                                        state = handleDragState,
                                        orientation = Orientation.Vertical,
                                        onDragStopped = { velocity ->
                                            handleNavEvent(
                                                SettingsSheetNavEvent.DragReleased(
                                                    offsetPx = offsetPx,
                                                    sheetHeightPx = sheetHeightPx,
                                                    velocityYPxPerSec = velocity
                                                )
                                            )
                                        }
                                    ),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                if (resolvedTokens.capabilities.showEditorialDoubleRules) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(3.dp)
                                            .background(accent.copy(alpha = if (night) 0.72f else 0.85f))
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(if (resolvedTokens.capabilities.floatingChrome) 24.dp else 22.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(
                                                width = if (resolvedTokens.capabilities.floatingChrome) 38.dp else 40.dp,
                                                height = if (resolvedTokens.capabilities.floatingChrome) 4.dp else 3.dp
                                            )
                                            .clip(if (resolvedTokens.capabilities.floatingChrome) CircleShape else RoundedCornerShape(2.dp))
                                            .background(handleColor)
                                    )
                                }
                                SettingsSheetTopBar(
                                    destination = settingsDestination,
                                    paper = editorialSurface,
                                    night = night,
                                    accent = accent,
                                    ink = ink,
                                    edge = edge,
                                    pillIdleBg = pillIdleBg,
                                    onBackPill = { handleNavEvent(SettingsSheetNavEvent.BackPillTap) },
                                    onCloseAll = { handleNavEvent(SettingsSheetNavEvent.CloseButtonTap) }
                                )
                                if (resolvedTokens.capabilities.showEditorialDoubleRules) {
                                    Box(modifier = Modifier.padding(horizontal = 18.dp, vertical = 2.dp)) {
                                        provider.ChromeDivider(resolvedTokens)
                                    }
                                }
                            }

                            val navEasing = FastOutSlowInEasing
                            val pageDurationMs = 220
                            AnimatedContent(
                                targetState = settingsDestination,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                                transitionSpec = {
                                    val isForward = targetState != SettingsDestination.Overview
                                    val isBackward = targetState == SettingsDestination.Overview &&
                                        initialState != SettingsDestination.Overview
                                    when {
                                        isForward -> (
                                            slideInHorizontally(tween(pageDurationMs, easing = navEasing)) { width -> (width * 0.24f).toInt() } +
                                                fadeIn(tween(pageDurationMs, easing = navEasing))
                                            ).togetherWith(
                                            slideOutHorizontally(tween(pageDurationMs, easing = navEasing)) { width -> -(width * 0.14f).toInt() } +
                                                fadeOut(tween(160, easing = navEasing))
                                        )
                                        isBackward -> (
                                            slideInHorizontally(tween(pageDurationMs, easing = navEasing)) { width -> -(width * 0.14f).toInt() } +
                                                fadeIn(tween(pageDurationMs, easing = navEasing))
                                            ).togetherWith(
                                            slideOutHorizontally(tween(pageDurationMs, easing = navEasing)) { width -> (width * 0.24f).toInt() } +
                                                fadeOut(tween(160, easing = navEasing))
                                        )
                                        else -> fadeIn(tween(170, easing = navEasing))
                                            .togetherWith(fadeOut(tween(140, easing = navEasing)))
                                    }.using(SizeTransform(clip = true))
                                },
                                label = "settingsDestination"
                            ) { page ->
                                pageStateHolder.SaveableStateProvider(SettingsSheetStateOwnership.pageStateKey(page)) {
                                    Box(Modifier.fillMaxSize()) {
                                        content(page)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        }
    }
}
