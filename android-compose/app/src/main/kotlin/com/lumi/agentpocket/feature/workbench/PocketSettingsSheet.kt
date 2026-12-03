package com.lumi.agentpocket

import android.os.Build
import android.view.WindowManager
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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.theme.AppLanguage
import com.lumi.agentpocket.core.theme.LocalEngineeringHubController
import com.lumi.agentpocket.core.theme.LocalFullscreenModeController
import com.lumi.agentpocket.core.theme.ProvideAppLanguageLocals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    paper: Boolean,
    night: Boolean,
    palette: String,
    onDismiss: () -> Unit,
    onBack: () -> Unit,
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

    Dialog(
        onDismissRequest = { handleNavEvent(SettingsSheetNavEvent.SystemBack) },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false
        )
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        val fullscreenImmersive = LocalFullscreenModeController.current.enabled
        val settingsBlurPx = with(LocalDensity.current) {
            resolveGlassSheetOpticalSpec(GlassSheetPreset.DENSE_READER, night, palette).dialogBlurBehindDp.dp.roundToPx()
        }
        SideEffect {
            window?.setDimAmount(0f)
            window?.setWindowAnimations(0)
            if (window != null) {
                val insetsController = WindowCompat.getInsetsController(window, window.decorView)
                insetsController.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (fullscreenImmersive) {
                    insetsController.hide(WindowInsetsCompat.Type.statusBars())
                } else {
                    insetsController.show(WindowInsetsCompat.Type.statusBars())
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && window != null) {
                runCatching {
                    if (paper) {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                        window.attributes = window.attributes.apply { blurBehindRadius = 0 }
                    } else {
                        window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                        window.attributes = window.attributes.apply { blurBehindRadius = settingsBlurPx }
                    }
                }
            }
        }
        DialogBackPressInterceptor(
            enabled = true,
            onBack = { handleNavEvent(SettingsSheetNavEvent.SystemBack) }
        )

        ProvideAppLanguageLocals {
        val scrimBase by animateColorAsState(
            targetValue = if (paper) Color(0xFF14110E) else Color.Black,
            animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
            label = "settingsScrimColor"
        )
        val scrimMaxAlpha by animateFloatAsState(
            targetValue = SettingsSheetSpec.maxScrimAlpha(night = night, paper = paper),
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
                    Crossfade(
                        targetState = SettingsChromeKey(paper = paper, night = night, palette = palette),
                        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                        modifier = Modifier.matchParentSize(),
                        label = "settingsThemeCrossfade"
                    ) { chrome ->
                        SettingsSheetBackdropShell(
                            paper = chrome.paper,
                            night = chrome.night,
                            palette = chrome.palette
                        )
                    }

                    // Layer 2: Single persistent settings host outside theme Crossfade (ISS-207).
                    val radius = SettingsSheetSpec.topCornerDp(paper).dp
                    val bottomRadius = SettingsSheetSpec.BOTTOM_CORNER_DP.dp
                    val contentClipShape = if (paper) {
                        RoundedCornerShape(
                            topStart = radius,
                            topEnd = radius,
                            bottomStart = bottomRadius,
                            bottomEnd = bottomRadius
                        )
                    } else {
                        ContinuousRoundedRectangle(
                            topStart = radius,
                            topEnd = radius,
                            bottomStart = bottomRadius,
                            bottomEnd = bottomRadius
                        )
                    }
                    val chromeColorSpec = tween<Color>(durationMillis = 220, easing = FastOutSlowInEasing)
                    val accent by animateColorAsState(
                        targetValue = if (paper) JournalPaper.stamp(palette, night) else DreamColors.themeAccent(palette, night),
                        animationSpec = chromeColorSpec,
                        label = "settingsAccent"
                    )
                    val ink by animateColorAsState(
                        targetValue = if (paper) JournalPaper.ink(night) else DreamColors.inkPrimary(night, palette),
                        animationSpec = chromeColorSpec,
                        label = "settingsInk"
                    )
                    val edge by animateColorAsState(
                        targetValue = if (paper) JournalPaper.rule(night) else DreamColors.glassBorder(night),
                        animationSpec = chromeColorSpec,
                        label = "settingsEdge"
                    )
                    val pillIdleBg by animateColorAsState(
                        targetValue = if (paper) JournalPaper.card(night) else DreamColors.glassPillIdle(night),
                        animationSpec = chromeColorSpec,
                        label = "settingsPillIdleBg"
                    )
                    val handleColor by animateColorAsState(
                        targetValue = if (paper) JournalPaper.ruleStrong(night) else ink.copy(alpha = if (night) 0.30f else 0.22f),
                        animationSpec = chromeColorSpec,
                        label = "settingsHandle"
                    )
                    val pageStateHolder = rememberSaveableStateHolder()

                    CompositionLocalProvider(
                        LocalPaperJournal provides paper,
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
                                if (paper) {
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
                                        .height(if (paper) 22.dp else 24.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(
                                                width = if (paper) 40.dp else 38.dp,
                                                height = if (paper) 3.dp else 4.dp
                                            )
                                            .clip(if (paper) RoundedCornerShape(2.dp) else CircleShape)
                                            .background(handleColor)
                                    )
                                }
                                SettingsSheetTopBar(
                                    destination = settingsDestination,
                                    paper = paper,
                                    night = night,
                                    accent = accent,
                                    ink = ink,
                                    edge = edge,
                                    pillIdleBg = pillIdleBg,
                                    onBackPill = { handleNavEvent(SettingsSheetNavEvent.BackPillTap) },
                                    onCloseAll = { handleNavEvent(SettingsSheetNavEvent.CloseButtonTap) }
                                )
                                if (paper) {
                                    JournalEditorialRule(
                                        night = night,
                                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 2.dp)
                                    )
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

@Composable
private fun SettingsSheetBackdropShell(
    paper: Boolean,
    night: Boolean,
    palette: String
) {
    val radius = SettingsSheetSpec.topCornerDp(paper).dp
    val bottomRadius = SettingsSheetSpec.BOTTOM_CORNER_DP.dp
    val shape = if (paper) {
        RoundedCornerShape(
            topStart = radius,
            topEnd = radius,
            bottomStart = bottomRadius,
            bottomEnd = bottomRadius
        )
    } else {
        ContinuousRoundedRectangle(
            topStart = radius,
            topEnd = radius,
            bottomStart = bottomRadius,
            bottomEnd = bottomRadius
        )
    }
    val glassSpec = remember(night, palette) {
        resolveGlassSheetOpticalSpec(GlassSheetPreset.DENSE_READER, night, palette)
    }
    val hasWindowBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val surface = if (paper) {
        JournalPaper.page(night)
    } else {
        Color.Transparent
    }
    val accent = if (paper) {
        JournalPaper.stamp(palette, night)
    } else {
        DreamColors.themeAccent(palette, night)
    }
    val edge = if (paper) {
        JournalPaper.rule(night)
    } else {
        DreamColors.glassBorder(night)
    }
    val material = if (paper) {
        Modifier
            .clip(shape)
            .journalPaperGrain(night)
            .border(1.dp, edge, shape)
    } else {
        val alphaLift = if (hasWindowBlur) 0f else 0.12f
        Modifier
            .clip(shape)
            .drawWithCache {
                val veil = Brush.verticalGradient(
                    0f to glassSpec.veilTop.copy(alpha = (glassSpec.veilTop.alpha + alphaLift).coerceAtMost(0.95f)),
                    0.48f to glassSpec.veilMid.copy(alpha = (glassSpec.veilMid.alpha + alphaLift).coerceAtMost(0.94f)),
                    1f to glassSpec.veilBottom.copy(alpha = (glassSpec.veilBottom.alpha + alphaLift).coerceAtMost(0.96f))
                )
                val glow = Brush.radialGradient(
                    listOf(accent.copy(alpha = if (night) 0.14f else 0.10f), Color.Transparent),
                    center = Offset(size.width * 0.85f, size.height * 0.06f),
                    radius = maxOf(size.width, size.height).coerceAtLeast(1f) * 0.72f
                )
                onDrawBehind {
                    drawRect(veil)
                    drawRect(glow)
                }
            }
            .liquidGlassSheetOverlay(
                cornerRadius = radius,
                night = night,
                accent = accent,
                shape = shape,
                topSheenAlpha = glassSpec.topSheenAlpha,
                rimHighlightAlpha = glassSpec.rimHighlightAlpha
            )
    }
    Surface(
        modifier = Modifier.fillMaxSize(),
        shape = shape,
        color = surface,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Box(modifier = Modifier.fillMaxSize().then(material))
    }
}

@Composable
private fun SettingsSheetTopBar(
    destination: SettingsDestination,
    paper: Boolean,
    night: Boolean,
    accent: Color,
    ink: Color,
    edge: Color,
    pillIdleBg: Color,
    onBackPill: () -> Unit,
    onCloseAll: () -> Unit
) {
    val headerControlHeight = if (paper) 30.dp else 32.dp
    val navEasing = FastOutSlowInEasing
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 18.dp, bottom = if (paper) 8.dp else 10.dp)
    ) {
        AnimatedContent(
            targetState = destination,
            modifier = Modifier.weight(1f),
            transitionSpec = {
                val goingForward = targetState != SettingsDestination.Overview
                val goingBack = targetState == SettingsDestination.Overview &&
                    initialState != SettingsDestination.Overview
                when {
                    goingForward -> (
                        slideInHorizontally(tween(190, easing = navEasing)) { it / 6 } +
                            fadeIn(tween(190, easing = navEasing))
                        ).togetherWith(
                        slideOutHorizontally(tween(150, easing = navEasing)) { -it / 8 } +
                            fadeOut(tween(130, easing = navEasing))
                    )
                    goingBack -> (
                        slideInHorizontally(tween(190, easing = navEasing)) { -it / 6 } +
                            fadeIn(tween(190, easing = navEasing))
                        ).togetherWith(
                        slideOutHorizontally(tween(150, easing = navEasing)) { it / 8 } +
                            fadeOut(tween(130, easing = navEasing))
                    )
                    else -> fadeIn(tween(160)).togetherWith(fadeOut(tween(120)))
                }.using(SizeTransform(clip = false))
            },
            label = "settingsTopBar"
        ) { page ->
            if (page == SettingsDestination.Overview) {
                if (paper) {
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            text = "NOTEBOOK PREFERENCES",
                            fontSize = 9.5.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp,
                            color = accent
                        )
                        Text(
                            text = stringResource(R.string.settings_journal_title),
                            fontSize = 19.sp,
                            lineHeight = 24.sp,
                            letterSpacing = (-0.2).sp,
                            fontFamily = FontFamily.Serif,
                            fontWeight = FontWeight.Bold,
                            color = ink,
                            maxLines = 1
                        )
                    }
                } else {
                    Text(
                        text = stringResource(R.string.common_settings),
                        fontSize = 19.sp,
                        lineHeight = 24.sp,
                        letterSpacing = (-0.2).sp,
                        fontWeight = FontWeight.Bold,
                        color = ink,
                        maxLines = 1
                    )
                }
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                    modifier = Modifier.padding(end = 6.dp)
                ) {
                    SettingsBackPill(
                        height = headerControlHeight,
                        paper = paper,
                        night = night,
                        inkMain = ink,
                        edge = edge,
                        pillIdleBg = pillIdleBg,
                        onClick = onBackPill
                    )
                    Text(
                        text = stringResource(page.titleRes),
                        fontSize = 17.sp,
                        lineHeight = 22.sp,
                        letterSpacing = (-0.2).sp,
                        fontFamily = if (paper) FontFamily.Serif else FontFamily.Default,
                        fontWeight = FontWeight.Bold,
                        color = ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
            }
        }

        if (paper) {
            JournalCloseButton(night = night, onClick = onCloseAll)
        } else {
            SheetCloseButton(night = night, inkMain = ink, onClick = onCloseAll)
        }
    }
}

@Composable
private fun SettingsBackPill(
    height: Dp,
    paper: Boolean,
    night: Boolean,
    inkMain: Color,
    edge: Color,
    pillIdleBg: Color,
    onClick: () -> Unit
) {
    val shape = if (paper) RoundedCornerShape(6.dp) else ContinuousCapsule
    val backSettingsDesc = stringResource(R.string.settings_back_to_settings_desc)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier
            .height(height)
            .clip(shape)
            .then(
                if (paper) {
                    Modifier.journalIconButton(night = night, cornerRadius = 6.dp)
                } else {
                    Modifier
                        .background(pillIdleBg)
                        .border(0.85.dp, edge, shape)
                }
            )
            .semantics { contentDescription = backSettingsDesc }
            .clickable(onClick = onClick)
            .padding(start = 6.dp, end = 10.dp)
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
            contentDescription = null,
            tint = inkMain,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = stringResource(R.string.common_settings),
            fontSize = 12.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = inkMain,
            maxLines = 1
        )
    }
}

@Composable
internal fun SettingsAppearanceQuickSwitch(
    state: SettingsProjection,
    onSelectSkin: (String) -> Unit,
    onNight: () -> Unit,
    onSelectPalette: (String) -> Unit
) {
    val night = state.nightMode
    val tokens = rememberAdaptiveSheetTokens(night, state.themePalette)
    val darkModeLabel = stringResource(R.string.settings_dark_mode)
    val palettes = listOf(
        "mint" to stringResource(R.string.settings_palette_mint),
        "sky" to stringResource(R.string.settings_palette_sky),
        "cream" to stringResource(R.string.settings_palette_cream)
    )
    Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
        ThemeSkinGallery(state.availableSkins, state.activeSkinId, night, state.themePalette, tokens.paper, onSelectSkin)
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(darkModeLabel, color = tokens.inkMain, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
            Switch(checked = night, onCheckedChange = { onNight() },
                modifier = Modifier.padding(start = 8.dp).semantics { contentDescription = darkModeLabel })
            Spacer(Modifier.weight(1f))
            for ((palette, label) in palettes) {
                val selected = !night && state.themePalette == palette
                val swatch = if (tokens.paper) JournalPaper.stamp(palette, false) else DreamColors.themeAccent(palette, false)
                Box(
                    Modifier.size(40.dp).clip(CircleShape)
                        .semantics { contentDescription = label }
                        .selectable(selected, role = Role.RadioButton) { onSelectPalette(palette) },
                    contentAlignment = Alignment.Center
                ) {
                    Box(Modifier.size(24.dp).border(1.5.dp, if (selected) tokens.inkMain else Color.Transparent, CircleShape)
                        .padding(3.dp).fillMaxSize().background(swatch, CircleShape))
                }
            }
        }
    }
}

@Composable
internal fun localizedDiagnosticsBadge(logSummary: AppLogManager.LogSummary?): String = when {
    logSummary == null -> stringResource(R.string.settings_diagnostics_default)
    logSummary.anrCount > 0 && logSummary.crashCount > 0 ->
        stringResource(R.string.settings_diagnostics_anr_and_crash, logSummary.anrCount, logSummary.crashCount)
    logSummary.anrCount > 0 -> stringResource(R.string.settings_diagnostics_anr, logSummary.anrCount)
    logSummary.crashCount > 0 -> stringResource(R.string.settings_diagnostics_crash, logSummary.crashCount)
    else -> stringResource(R.string.settings_diagnostics_default)
}

@Composable
internal fun localizedConnectionStatus(
    state: SettingsProjection,
    @Suppress("UNUSED_PARAMETER") fallback: String
): String {
    val online = state.connMeta.online && !state.connMeta.stale
    val transport = when (state.connMeta.via) {
        "relay" -> stringResource(R.string.settings_conn_transport_relay)
        "direct_mtls" -> stringResource(R.string.settings_conn_transport_direct)
        "lan" -> stringResource(R.string.settings_conn_transport_lan)
        else -> stringResource(R.string.settings_conn_transport_gateway)
    }
    val status = when {
        online -> stringResource(R.string.status_online)
        state.connMeta.stale -> stringResource(R.string.settings_conn_status_offline_cache)
        else -> stringResource(R.string.settings_conn_status_disconnected)
    }
    return stringResource(R.string.settings_conn_status_pair, transport, status)
}

@Composable
internal fun localizedVersionStatus(
    state: SettingsProjection,
    @Suppress("UNUSED_PARAMETER") fallback: String
): String {
    val online = state.connMeta.online && !state.connMeta.stale
    val available = state.appUpdate.availableRelease
    return when {
        state.appUpdate.checking -> stringResource(R.string.settings_ver_checking)
        available != null && !online -> stringResource(R.string.settings_ver_cached_new, available.versionName)
        available != null -> stringResource(R.string.settings_ver_available, available.versionName)
        state.appUpdate.errorMessage.isNotBlank() -> stringResource(R.string.settings_ver_check_failed)
        state.appUpdate.currentVersionName.isBlank() -> stringResource(R.string.settings_ver_reading)
        state.uiConfig.revision > 0L ->
            stringResource(R.string.settings_ver_hot_config, state.appUpdate.currentVersionName, state.uiConfig.revision)
        else -> "v${state.appUpdate.currentVersionName}"
    }
}

@Composable
internal fun localizedStreamPaceLabel(preset: StreamingRenderPacer.PacePreset): String = when (preset) {
    StreamingRenderPacer.PacePreset.GENTLE -> stringResource(R.string.settings_pace_gentle_label)
    StreamingRenderPacer.PacePreset.BALANCED -> stringResource(R.string.settings_pace_balanced_label)
    StreamingRenderPacer.PacePreset.FAST -> stringResource(R.string.settings_pace_fast_label)
    StreamingRenderPacer.PacePreset.RAW -> stringResource(R.string.settings_pace_raw_label)
}

@Composable
internal fun localizedStreamPaceSummary(preset: StreamingRenderPacer.PacePreset): String = when (preset) {
    StreamingRenderPacer.PacePreset.GENTLE -> stringResource(R.string.settings_pace_gentle_summary)
    StreamingRenderPacer.PacePreset.BALANCED -> stringResource(R.string.settings_pace_balanced_summary)
    StreamingRenderPacer.PacePreset.FAST -> stringResource(R.string.settings_pace_fast_summary)
    StreamingRenderPacer.PacePreset.RAW -> stringResource(R.string.settings_pace_raw_summary)
}

@Composable
internal fun localizedMainlineMode(release: UiReleaseUiState): String = when (release.selectionMode) {
    UiSelectionMode.FOLLOW_STABLE -> stringResource(R.string.settings_ui_follow_mainline)
    UiSelectionMode.PINNED_SNAPSHOT -> stringResource(R.string.settings_ui_mode_pinned)
    UiSelectionMode.BUILTIN_DEFAULT -> stringResource(R.string.settings_ui_mode_builtin)
}

@Composable
internal fun localizedMainlineNotice(state: SettingsProjection): String {
    if (state.devChannelNotice.isBlank()) return ""
    val online = state.connMeta.online && !state.connMeta.stale
    return when {
        online -> stringResource(R.string.settings_ui_notice_waiting_sync)
        state.uiConfig.isBuiltin -> stringResource(R.string.settings_ui_notice_sync_online)
        else -> stringResource(R.string.settings_ui_notice_using_cached)
    }
}

@Composable
internal fun localizedAppLanguageLabel(language: AppLanguage): String = when (language) {
    AppLanguage.SYSTEM -> stringResource(R.string.lang_system)
    AppLanguage.ZH -> stringResource(R.string.lang_zh)
    AppLanguage.EN -> stringResource(R.string.lang_en)
}

@Composable
internal fun localizedSessionCacheRetentionLabel(retention: SessionCacheRetention): String = when (retention) {
    SessionCacheRetention.DAYS_7 -> stringResource(R.string.settings_session_cache_retention_7d)
    SessionCacheRetention.DAYS_14 -> stringResource(R.string.settings_session_cache_retention_14d)
    SessionCacheRetention.DAYS_30 -> stringResource(R.string.settings_session_cache_retention_30d)
    SessionCacheRetention.UNLIMITED -> stringResource(R.string.settings_session_cache_retention_unlimited)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PocketSettingsSheet(
    state: SettingsProjection,
    taskNotifications: Boolean,
    systemAllowsNotifications: Boolean,
    onTaskNotifications: (Boolean) -> Unit,
    onSystemNotifications: () -> Unit,
    onTestNotification: () -> Unit = {},
    onConnection: () -> Unit,
    onScanPairingQr: () -> Unit = {},
    onUpdates: () -> Unit,
    onNight: () -> Unit,
    onPalette: () -> Unit,
    onSelectSkin: ((String) -> Unit)? = null,
    onPaperJournal: (Boolean) -> Unit,
    onSelectTheme: ((Boolean, String) -> Unit)? = null,
    onSelectStreamPace: ((StreamingRenderPacer.PacePreset) -> Unit)? = null,
    onSelectEdgeHandleSide: ((Boolean) -> Unit)? = null,
    onSelectRichMediaCacheQuota: ((Int) -> Unit)? = null,
    onSelectSessionCacheRetention: ((Int) -> Unit)? = null,
    onClearRichMediaCache: (() -> Unit)? = null,
    onRestorePreviousUiVersion: (() -> Unit)? = null,
    onRestoreBuiltinUiVersion: (() -> Unit)? = null,
    onFollowStableUiVersion: (() -> Unit)? = null,
    @Suppress("UNUSED_PARAMETER") onSelectReleaseChannel: ((ReleaseChannel) -> Unit)? = null,
    onTelemetry: () -> Unit,
    onFixtures: () -> Unit,
    onToggleDeveloperArchitecture: (Boolean) -> Unit = {},
    onOpenArchitecture: () -> Unit = {},
    onAntigravityPermissions: () -> Unit = {},
    onToggleOfflineDemo: () -> Unit = {},
    onResetOfflineDemo: () -> Unit = {},
    scrollState: ScrollState,
    onDiagnostics: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onDismiss: () -> Unit,
    appLanguage: AppLanguage = LocalAppLanguageController.current.current,
    onSelectAppLanguage: (AppLanguage) -> Unit = LocalAppLanguageController.current.onSelect,
    engineeringHubEnabled: Boolean = LocalEngineeringHubController.current.checked,
    onToggleEngineeringHub: (Boolean) -> Unit = LocalEngineeringHubController.current.onToggle,
    fullscreenModeEnabled: Boolean = LocalFullscreenModeController.current.enabled,
    onToggleFullscreenMode: (Boolean) -> Unit = LocalFullscreenModeController.current.onToggle,
    onAbout: () -> Unit = LocalOpenAboutLicenses.current
) {
    val night = state.nightMode
    val palette = state.themePalette
    val inkMain = DreamColors.inkPrimary(night, palette)
    val inkSub = DreamColors.inkSecondary(night, palette)
    val accent = DreamColors.themeAccent(palette, night)
    val glassEdge = DreamColors.glassBorder(night)
    val context = LocalContext.current
    var logSummary by remember { mutableStateOf<AppLogManager.LogSummary?>(null) }
    LaunchedEffect(context) {
        logSummary = withContext(Dispatchers.IO) {
            runCatching { AppLogManager.readSummary(context) }.getOrNull()
        }
    }
    val hasLogAlerts = (logSummary?.anrCount ?: 0) > 0 || (logSummary?.crashCount ?: 0) > 0
    val diagnosticsBadge = localizedDiagnosticsBadge(logSummary)
    val showRail by remember(scrollState) {
        derivedStateOf { ScrollStateFastScrollMath.shouldShow(scrollState.maxValue) }
    }
    Box(modifier = Modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(start = 18.dp, end = if (showRail) 26.dp else 18.dp)
            .padding(top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {

        SettingsCardGroup(night = night, glassEdge = glassEdge) {
            SettingsActionRow(
                title = stringResource(R.string.settings_connection),
                value = localizedConnectionStatus(state, state.connectionStatus),
                icon = { Icon(Icons.Rounded.Settings, null, tint = accent, modifier = Modifier.size(19.dp)) },
                inkMain = inkMain,
                inkSub = inkSub,
                onClick = onConnection
            )
            SettingsHairline(glassEdge, night)
            SettingsActionRow(
                title = stringResource(R.string.settings_scan_qr_pair),
                value = stringResource(R.string.settings_scan_qr_pair_value),
                valueColor = accent,
                icon = { QrScanIcon(tint = accent, size = 18.dp) },
                inkMain = inkMain,
                inkSub = inkSub,
                onClick = onScanPairingQr
            )
            SettingsHairline(glassEdge, night)
            SettingsActionRow(
                title = stringResource(R.string.settings_updates),
                value = localizedVersionStatus(state, state.versionStatus),
                valueColor = if (state.appUpdate.availableRelease != null) DreamColors.Live else inkSub,
                icon = { Icon(Icons.Rounded.Refresh, null, tint = if (state.appUpdate.availableRelease != null) DreamColors.Live else accent, modifier = Modifier.size(19.dp)) },
                inkMain = inkMain,
                inkSub = inkSub,
                onClick = onUpdates
            )
            SettingsHairline(glassEdge, night)
            SettingsActionRow(
                title = stringResource(R.string.settings_dest_telemetry),
                value = state.linkStatus,
                icon = { Icon(Icons.Rounded.Info, null, tint = inkSub, modifier = Modifier.size(19.dp)) },
                inkMain = inkMain,
                inkSub = inkSub,
                onClick = onTelemetry
            )
            SettingsHairline(glassEdge, night)
            SettingsActionRow(
                title = stringResource(R.string.settings_dest_diagnostics),
                value = diagnosticsBadge,
                valueColor = if (hasLogAlerts) DreamColors.Warn else inkSub,
                icon = {
                    Icon(
                        Icons.Rounded.Build,
                        null,
                        tint = if (hasLogAlerts) DreamColors.Warn else inkSub,
                        modifier = Modifier.size(18.dp)
                    )
                },
                inkMain = inkMain,
                inkSub = inkSub,
                onClick = onDiagnostics
            )
            SettingsHairline(glassEdge, night)
            SettingsActionRow(
                title = stringResource(R.string.settings_agy_global_permissions),
                value = stringResource(R.string.settings_agy_global_permissions_value),
                icon = { ComposerPermissionShieldIcon(locked = false, tint = accent, size = 18.dp) },
                inkMain = inkMain,
                inkSub = inkSub,
                onClick = onAntigravityPermissions
            )
            SettingsHairline(glassEdge, night)
            SettingsActionRow(
                title = stringResource(R.string.settings_offline_demo_title),
                value = stringResource(
                    if (state.offlineDemoMode) R.string.settings_offline_demo_value_active
                    else R.string.settings_offline_demo_value_idle
                ),
                valueColor = if (state.offlineDemoMode) accent else inkSub,
                icon = {
                    Icon(
                        Icons.Rounded.PlayArrow,
                        null,
                        tint = if (state.offlineDemoMode) accent else inkSub,
                        modifier = Modifier.size(19.dp)
                    )
                },
                inkMain = inkMain,
                inkSub = inkSub,
                onClick = onToggleOfflineDemo
            )
            if (state.offlineDemoMode) {
                SettingsHairline(glassEdge, night)
                SettingsActionRow(
                    title = stringResource(R.string.settings_offline_demo_reset_title),
                    value = stringResource(R.string.settings_offline_demo_reset_value),
                    valueColor = accent,
                    icon = {
                        Icon(
                            Icons.Rounded.Refresh,
                            null,
                            tint = accent,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    inkMain = inkMain,
                    inkSub = inkSub,
                    onClick = onResetOfflineDemo
                )
            }
        }

        SettingsCardGroup(night = night, glassEdge = glassEdge) {
            Text(
                text = stringResource(R.string.settings_section_appearance),
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.4.sp,
                color = inkSub,
                modifier = Modifier.padding(start = 14.dp, top = 11.dp, bottom = 2.dp)
            )
            SettingsAppearanceQuickSwitch(
                state = state,
                onSelectSkin = onSelectSkin ?: { onPaperJournal(it == "paper_journal") },
                onNight = onNight,
                onSelectPalette = { selectedPalette ->
                    if (onSelectTheme != null) onSelectTheme(false, selectedPalette) else onPalette()
                }
            )
            SettingsHairline(glassEdge, night)
            GlassLanguageRow(
                selectedLanguage = appLanguage,
                night = night,
                accent = accent,
                inkMain = inkMain,
                onSelectLanguage = onSelectAppLanguage,
            )
            SettingsHairline(glassEdge, night)
            SettingsToggleRow(
                title = stringResource(R.string.fullscreen_settings_toggle_title),
                subtitle = stringResource(R.string.fullscreen_settings_toggle_subtitle),
                checked = fullscreenModeEnabled,
                icon = { FullscreenImmersiveIcon(tint = accent, active = fullscreenModeEnabled, size = 18.dp) },
                inkMain = inkMain,
                inkSub = inkSub,
                onCheckedChange = onToggleFullscreenMode
            )
            SettingsHairline(glassEdge, night)
            SettingsToggleRow(
                title = stringResource(R.string.hub_settings_toggle_title),
                subtitle = stringResource(LocalEngineeringHubController.current.subtitle),
                enabled = LocalEngineeringHubController.current.interactive,
                checked = engineeringHubEnabled,
                icon = { Icon(Icons.Rounded.Build, null, tint = accent, modifier = Modifier.size(18.dp)) },
                inkMain = inkMain,
                inkSub = inkSub,
                onCheckedChange = onToggleEngineeringHub
            )
            if (onSelectEdgeHandleSide != null) {
                SettingsHairline(glassEdge, night)
                GlassEdgeHandleSideRow(
                    left = state.edgeHandleLeft,
                    night = night,
                    accent = accent,
                    inkMain = inkMain,
                    inkSub = inkSub,
                    onSelectSide = onSelectEdgeHandleSide,
                )
            }
        }

        SettingsCardGroup(night = night, glassEdge = glassEdge) {
            if (onSelectStreamPace != null) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.settings_stream_pace_glass),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = inkMain,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = localizedStreamPaceSummary(state.streamPacePreset),
                            fontSize = 11.5.sp,
                            color = inkSub,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        StreamingRenderPacer.PacePreset.entries.forEach { preset ->
                            val selected = state.streamPacePreset == preset
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .liquidGlass(
                                        shape = ContinuousCapsule,
                                        night = night,
                                        tint = if (selected) accent else Color.Unspecified,
                                        style = if (selected) LiquidGlassStyle.ACTIVE_LENS else LiquidGlassStyle.CARD
                                    )
                                    .clickable { onSelectStreamPace(preset) }
                                    .padding(vertical = 7.dp, horizontal = 4.dp)
                            ) {
                                Text(
                                    text = localizedStreamPaceLabel(preset),
                                    fontSize = 11.5.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) (if (night) Color.White else accent) else inkMain,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
                SettingsHairline(glassEdge, night)
            }
            GlassUiVersionSection(
                release = state.uiRelease,
                mainlineMode = localizedMainlineMode(state.uiRelease),
                mainlineNotice = localizedMainlineNotice(state),
                night = night,
                accent = accent,
                inkMain = inkMain,
                inkSub = inkSub,
                onRestorePrevious = onRestorePreviousUiVersion,
                onRestoreBuiltin = onRestoreBuiltinUiVersion,
                onFollowStable = onFollowStableUiVersion
            )
        }

        SettingsCardGroup(night = night, glassEdge = glassEdge) {
            val bgLiveSync = LocalBackgroundLiveSyncController.current
            SettingsToggleRow(
                title = stringResource(R.string.settings_completion_alerts),
                checked = taskNotifications,
                icon = { Icon(Icons.Rounded.Notifications, null, tint = accent, modifier = Modifier.size(18.dp)) },
                inkMain = inkMain,
                onCheckedChange = onTaskNotifications
            )
            SettingsHairline(glassEdge, night)
            SettingsToggleRow(
                title = stringResource(R.string.settings_bg_live_sync),
                subtitle = stringResource(R.string.settings_bg_live_sync_sub),
                checked = bgLiveSync.enabled,
                icon = { Icon(Icons.Rounded.Refresh, null, tint = accent, modifier = Modifier.size(18.dp)) },
                inkMain = inkMain,
                inkSub = inkSub,
                onCheckedChange = bgLiveSync.onToggle
            )
            if (bgLiveSync.enabled) {
                SettingsHairline(glassEdge, night)
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.settings_bg_primary_interval),
                        fontSize = 12.sp,
                        color = inkSub
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        LiveSyncPolicy.PRIMARY_PRESETS_SEC.forEach { sec ->
                            val selected = bgLiveSync.primaryIntervalSec == sec
                            val label = if (sec >= 60 && sec % 60 == 0) {
                                stringResource(R.string.settings_interval_minutes, sec / 60)
                            } else {
                                stringResource(R.string.settings_interval_seconds, sec)
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) accent else inkSub.copy(alpha = if (night) 0.16f else 0.08f))
                                    .clickable { bgLiveSync.onSelectPrimaryInterval(sec) }
                                    .padding(vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = label,
                                    fontSize = 11.5.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) Color.White else inkMain
                                )
                            }
                        }
                    }
                    Text(
                        text = stringResource(R.string.settings_bg_secondary_interval),
                        fontSize = 12.sp,
                        color = inkSub
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        LiveSyncPolicy.SECONDARY_PRESETS_SEC.forEach { sec ->
                            val selected = bgLiveSync.secondaryIntervalSec == sec
                            val label = if (sec >= 60 && sec % 60 == 0) {
                                stringResource(R.string.settings_interval_minutes, sec / 60)
                            } else {
                                stringResource(R.string.settings_interval_seconds, sec)
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) accent else inkSub.copy(alpha = if (night) 0.16f else 0.08f))
                                    .clickable { bgLiveSync.onSelectSecondaryInterval(sec) }
                                    .padding(vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = label,
                                    fontSize = 11.5.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) Color.White else inkMain
                                )
                            }
                        }
                    }
                }
                SettingsHairline(glassEdge, night)
                SettingsActionRow(
                    title = stringResource(R.string.settings_bg_battery_opt),
                    value = stringResource(
                        if (bgLiveSync.batteryUnrestricted) R.string.settings_bg_battery_unrestricted
                        else R.string.settings_bg_battery_recommend
                    ),
                    valueColor = if (bgLiveSync.batteryUnrestricted) DreamColors.Live else DreamColors.Warn,
                    icon = {
                        Icon(
                            Icons.Rounded.Settings,
                            null,
                            tint = if (bgLiveSync.batteryUnrestricted) DreamColors.Live else DreamColors.Warn,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    inkMain = inkMain,
                    inkSub = inkSub,
                    onClick = bgLiveSync.onRequestBatteryUnrestricted
                )
            }
            if (!systemAllowsNotifications) {
                SettingsHairline(glassEdge, night)
                SettingsActionRow(
                    title = stringResource(R.string.settings_system_notif_perm),
                    value = stringResource(R.string.settings_not_enabled),
                    valueColor = DreamColors.Warn,
                    icon = { Icon(Icons.Rounded.Notifications, null, tint = DreamColors.Warn, modifier = Modifier.size(18.dp)) },
                    inkMain = inkMain,
                    inkSub = inkSub,
                    onClick = onSystemNotifications
                )
            }
            if (onSelectRichMediaCacheQuota != null || onClearRichMediaCache != null) {
                SettingsHairline(glassEdge, night)
                var cacheExpanded by rememberSaveable { mutableStateOf(false) }
                SettingsActionRow(
                    title = stringResource(R.string.settings_preview_cache),
                    value = "${RichMediaCache.formatBytes(state.richMediaCacheUsedBytes)} / ${state.richMediaCacheQuotaMb} MB",
                    icon = { Icon(Icons.Rounded.Delete, null, tint = inkSub, modifier = Modifier.size(18.dp)) },
                    inkMain = inkMain,
                    inkSub = inkSub,
                    onClick = { cacheExpanded = !cacheExpanded }
                )
                if (cacheExpanded) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (onSelectRichMediaCacheQuota != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                RichMediaCacheQuota.entries.forEach { tier ->
                                    val selected = state.richMediaCacheQuotaMb == tier.mb
                                    val inlayBg = if (selected) accent.copy(alpha = if (night) 0.22f else 0.14f) else inkMain.copy(alpha = if (night) 0.06f else 0.05f)
                                    val inlayEdge = if (selected) accent.copy(alpha = if (night) 0.50f else 0.40f) else inkMain.copy(alpha = if (night) 0.12f else 0.08f)
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(ContinuousCapsule)
                                            .background(inlayBg)
                                            .border(0.5.dp, inlayEdge, ContinuousCapsule)
                                            .clickable { onSelectRichMediaCacheQuota(tier.mb) }
                                            .padding(vertical = 7.dp, horizontal = 4.dp)
                                    ) {
                                        Text(
                                            text = "${tier.mb} MB",
                                            fontSize = 11.5.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (selected) (if (night) Color.White else accent) else inkMain,
                                            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                        if (onClearRichMediaCache != null) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(ContinuousCapsule)
                                    .background(inkMain.copy(alpha = if (night) 0.07f else 0.05f))
                                    .clickable(onClick = onClearRichMediaCache)
                                    .padding(vertical = 8.dp)
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.settings_clear_cache_fmt,
                                        RichMediaCache.formatBytes(state.richMediaCacheUsedBytes)
                                    ),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = if (state.richMediaCacheUsedBytes > 0L) accent else inkSub
                                )
                            }
                        }
                    }
                }
            }
            if (onSelectSessionCacheRetention != null) {
                val activeRetention = SessionCacheRetention.fromDays(state.sessionCacheRetentionDays)
                SettingsHairline(glassEdge, night)
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(R.string.settings_session_cache_retention),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = inkMain,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = localizedSessionCacheRetentionLabel(activeRetention),
                            fontSize = 11.5.sp,
                            color = inkSub,
                            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        SessionCacheRetention.entries.forEach { tier ->
                            val selected = activeRetention == tier
                            val inlayBg = if (selected) accent.copy(alpha = if (night) 0.22f else 0.14f) else inkMain.copy(alpha = if (night) 0.06f else 0.05f)
                            val inlayEdge = if (selected) accent.copy(alpha = if (night) 0.50f else 0.40f) else inkMain.copy(alpha = if (night) 0.12f else 0.08f)
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(ContinuousCapsule)
                                    .background(inlayBg)
                                    .border(0.5.dp, inlayEdge, ContinuousCapsule)
                                    .clickable { onSelectSessionCacheRetention(tier.days) }
                                    .padding(vertical = 7.dp, horizontal = 4.dp)
                            ) {
                                Text(
                                    text = localizedSessionCacheRetentionLabel(tier),
                                    fontSize = 11.5.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) (if (night) Color.White else accent) else inkMain,
                                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                                    maxLines = 1
                                )
                            }
                        }
                    }
                    Text(
                        text = stringResource(R.string.settings_session_cache_retention_hint),
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                        color = inkSub
                    )
                }
            }
            if (state.demoTools) {
                SettingsHairline(glassEdge, night)
                SettingsActionRow(
                    title = stringResource(R.string.settings_demo_fixtures),
                    value = state.fixtureScenario.label,
                    icon = { Icon(Icons.Rounded.Build, null, tint = inkSub, modifier = Modifier.size(18.dp)) },
                    inkMain = inkMain,
                    inkSub = inkSub,
                    onClick = onFixtures
                )
            }
            SettingsHairline(glassEdge, night)
            SettingsActionRow(
                title = stringResource(R.string.settings_arch_view),
                value = stringResource(
                    if (state.developerArchitecture) R.string.settings_arch_view_sections else R.string.settings_developer
                ),
                valueColor = if (state.developerArchitecture) accent else inkSub,
                icon = { Icon(Icons.Rounded.Info, null, tint = if (state.developerArchitecture) accent else inkSub, modifier = Modifier.size(18.dp)) },
                inkMain = inkMain,
                inkSub = inkSub,
                onClick = {
                    if (!state.developerArchitecture) onToggleDeveloperArchitecture(true)
                    onOpenArchitecture()
                }
            )
            SettingsHairline(glassEdge, night)
            SettingsActionRow(
                title = stringResource(R.string.settings_about_licenses),
                value = state.appUpdate.currentVersionName.takeIf { it.isNotBlank() }?.let { "v$it" }.orEmpty(),
                icon = { Icon(Icons.Rounded.Info, null, tint = inkSub, modifier = Modifier.size(18.dp)) },
                inkMain = inkMain,
                inkSub = inkSub,
                onClick = onAbout
            )
        }
    }
    ScrollStateFastScroller(
        scrollState = scrollState,
        description = stringResource(
            R.string.common_fast_scroll_named,
            stringResource(R.string.common_settings)
        ),
        paper = false,
        night = night,
        secondary = inkSub,
        accent = accent,
        modifier = Modifier.fillMaxSize()
    )
    }
}

@Composable
internal fun SettingsCardGroup(
    night: Boolean,
    @Suppress("UNUSED_PARAMETER") glassEdge: Color,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .adaptiveThemeCard(
                night = night,
                glassShape = ContinuousRoundedRectangle(20.dp),
                paperCorner = 8.dp,
                stackedShadow = true
            ),
        content = content
    )
}

@Composable
private fun GlassLanguageRow(
    selectedLanguage: AppLanguage,
    night: Boolean,
    accent: Color,
    inkMain: Color,
    onSelectLanguage: (AppLanguage) -> Unit,
) {
    val trackBg = inkMain.copy(alpha = if (night) 0.08f else 0.05f)
    val trackBorder = inkMain.copy(alpha = if (night) 0.14f else 0.09f)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Text(
            text = stringResource(R.string.lang_title),
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = inkMain,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(ContinuousCapsule)
                .background(trackBg)
                .border(0.6.dp, trackBorder, ContinuousCapsule)
                .padding(2.5.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppLanguage.entries.forEach { lang ->
                val selected = selectedLanguage == lang
                val label = localizedAppLanguageLabel(lang)
                val optionDesc = stringResource(R.string.settings_lang_option_desc, label)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .clip(ContinuousCapsule)
                        .then(
                            if (selected) {
                                Modifier.liquidGlass(
                                    shape = ContinuousCapsule,
                                    night = night,
                                    tint = accent,
                                    style = LiquidGlassStyle.ACTIVE_LENS,
                                )
                            } else {
                                Modifier
                            }
                        )
                        .semantics { contentDescription = optionDesc }
                        .selectable(selected = selected, role = Role.RadioButton) {
                            onSelectLanguage(lang)
                        }
                        .padding(horizontal = 8.dp, vertical = 5.5.dp),
                ) {
                    Text(
                        text = label,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) (if (night) Color.White else accent) else inkMain.copy(alpha = 0.78f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun GlassEdgeHandleSideRow(
    left: Boolean,
    night: Boolean,
    accent: Color,
    inkMain: Color,
    inkSub: Color,
    onSelectSide: (Boolean) -> Unit,
) {
    val trackBg = inkMain.copy(alpha = if (night) 0.08f else 0.05f)
    val trackBorder = inkMain.copy(alpha = if (night) 0.14f else 0.09f)
    val leftLabel = stringResource(R.string.settings_side_left)
    val rightLabel = stringResource(R.string.settings_side_right)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_edge_handle_title),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = inkMain,
                modifier = Modifier.weight(1f),
            )
            Row(
                modifier = Modifier
                    .clip(ContinuousCapsule)
                    .background(trackBg)
                    .border(0.6.dp, trackBorder, ContinuousCapsule)
                    .padding(2.5.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for ((isLeft, label) in listOf(true to leftLabel, false to rightLabel)) {
                    val selected = left == isLeft
                    val sideDesc = stringResource(R.string.settings_edge_handle_side_desc, label)
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .widthIn(min = 52.dp)
                            .clip(ContinuousCapsule)
                            .then(
                                if (selected) {
                                    Modifier.liquidGlass(
                                        shape = ContinuousCapsule,
                                        night = night,
                                        tint = accent,
                                        style = LiquidGlassStyle.ACTIVE_LENS,
                                    )
                                } else {
                                    Modifier
                                }
                            )
                            .semantics { contentDescription = sideDesc }
                            .selectable(selected = selected, role = Role.RadioButton) {
                                onSelectSide(isLeft)
                            }
                            .padding(horizontal = 12.dp, vertical = 5.5.dp),
                    ) {
                        Text(
                            text = label,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) (if (night) Color.White else accent) else inkMain.copy(alpha = 0.78f),
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        Text(
            text = stringResource(R.string.settings_edge_handle_hint),
            fontSize = 11.5.sp,
            lineHeight = 15.sp,
            color = inkSub,
        )
    }
}

@Composable
private fun SettingsHairline(glassEdge: Color, night: Boolean) {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 14.dp),
        thickness = 0.7.dp,
        color = glassEdge.copy(alpha = if (night) 0.16f else 0.72f)
    )
}

@Composable
private fun SettingsActionRow(
    title: String,
    value: String,
    icon: @Composable () -> Unit,
    inkMain: Color,
    inkSub: Color,
    valueColor: Color = inkSub,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        icon()
        Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, color = inkMain, modifier = Modifier.weight(1f))
        if (value.isNotBlank()) {
            Text(value, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = valueColor)
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = inkSub, modifier = Modifier.size(18.dp))
    }
}

@Composable
internal fun SettingsToggleRow(
    title: String,
    checked: Boolean,
    icon: @Composable () -> Unit,
    inkMain: Color,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    subtitle: String? = null,
    inkSub: Color = inkMain.copy(alpha = 0.65f)
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        icon()
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, color = inkMain)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, fontSize = 11.5.sp, lineHeight = 15.sp, color = inkSub)
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
private fun FullscreenImmersiveIcon(
    tint: Color,
    active: Boolean,
    size: Dp = 18.dp
) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = 1.55.dp.toPx()
        val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val corners = Path().apply {
            if (!active) {
                moveTo(w * 0.16f, h * 0.36f); lineTo(w * 0.16f, h * 0.16f); lineTo(w * 0.36f, h * 0.16f)
                moveTo(w * 0.64f, h * 0.16f); lineTo(w * 0.84f, h * 0.16f); lineTo(w * 0.84f, h * 0.36f)
                moveTo(w * 0.16f, h * 0.64f); lineTo(w * 0.16f, h * 0.84f); lineTo(w * 0.36f, h * 0.84f)
                moveTo(w * 0.64f, h * 0.84f); lineTo(w * 0.84f, h * 0.84f); lineTo(w * 0.84f, h * 0.64f)
            } else {
                moveTo(w * 0.36f, h * 0.16f); lineTo(w * 0.36f, h * 0.36f); lineTo(w * 0.16f, h * 0.36f)
                moveTo(w * 0.64f, h * 0.16f); lineTo(w * 0.64f, h * 0.36f); lineTo(w * 0.84f, h * 0.36f)
                moveTo(w * 0.16f, h * 0.64f); lineTo(w * 0.36f, h * 0.64f); lineTo(w * 0.36f, h * 0.84f)
                moveTo(w * 0.84f, h * 0.64f); lineTo(w * 0.64f, h * 0.64f); lineTo(w * 0.64f, h * 0.84f)
            }
        }
        drawPath(corners, tint, style = st)
    }
}

@Composable
private fun GlassUiVersionSection(
    release: UiReleaseUiState,
    mainlineMode: String,
    mainlineNotice: String,
    night: Boolean,
    accent: Color,
    inkMain: Color,
    inkSub: Color,
    onRestorePrevious: (() -> Unit)?,
    onRestoreBuiltin: (() -> Unit)?,
    onFollowStable: (() -> Unit)?
) {
    val active = release.activeConfig
    val builtinShort = stringResource(R.string.settings_ui_version_builtin_short)
    val shortBadge = buildString {
        append(if (active.isBuiltin) builtinShort else "r${active.revision}")
        if (mainlineMode.isNotBlank()) append(" · $mainlineMode")
    }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val hasWarning = mainlineNotice.isNotBlank() || release.lastConflictMessage.isNotBlank()
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.settings_ui_version),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = inkMain,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = shortBadge,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = if (hasWarning || release.selectionMode != UiSelectionMode.FOLLOW_STABLE) DreamColors.Warn else inkSub
            )
            Icon(
                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = inkSub,
                modifier = Modifier.size(17.dp)
            )
        }
        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                if (mainlineNotice.isNotBlank()) {
                    Text(text = mainlineNotice, fontSize = 11.sp, color = DreamColors.Warn)
                }
                Text(
                    text = if (active.isBuiltin) release.activeTitle else "${release.activeTitle} · r${active.revision}",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = inkSub
                )
                if (release.lastConflictMessage.isNotBlank()) {
                    Text(text = release.lastConflictMessage, fontSize = 11.sp, color = DreamColors.Warn)
                }
                val showRestorePrev = release.canRestorePrevious && onRestorePrevious != null
                val showRestoreBuiltin = release.canRestoreBuiltin && onRestoreBuiltin != null
                val showFollow = release.canFollowStable && onFollowStable != null
                if (showRestorePrev || showRestoreBuiltin || showFollow) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        if (showRestorePrev) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .liquidGlass(shape = ContinuousCapsule, night = night, tint = Color.Unspecified, style = LiquidGlassStyle.CARD)
                                    .clickable { onRestorePrevious() }
                                    .padding(vertical = 7.dp, horizontal = 6.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_ui_restore_previous),
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = inkMain,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (showRestoreBuiltin) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .liquidGlass(shape = ContinuousCapsule, night = night, tint = Color.Unspecified, style = LiquidGlassStyle.CARD)
                                    .clickable { onRestoreBuiltin() }
                                    .padding(vertical = 7.dp, horizontal = 6.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_ui_restore_builtin),
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = inkMain,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (showFollow) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .liquidGlass(shape = ContinuousCapsule, night = night, tint = accent, style = LiquidGlassStyle.ACTIVE_LENS)
                                    .clickable { onFollowStable() }
                                    .padding(vertical = 7.dp, horizontal = 6.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_ui_follow_mainline),
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (night) Color.White else accent,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
