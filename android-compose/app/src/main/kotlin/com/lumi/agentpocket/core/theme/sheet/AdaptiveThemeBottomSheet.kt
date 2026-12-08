@file:JvmName("PaperStationerySheetKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.activity.OnBackPressedCallback
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner

internal fun shouldAnimateSheetEntrance(
    animateEntrance: Boolean = true,
    hasEntered: Boolean = false,
    alreadyShown: Boolean = false
): Boolean = animateEntrance && !hasEntered && !alreadyShown

// A short entrance starts near the resting anchor so the sheet is usable on its first draw.
internal fun sheetEntranceOffsetPx(heightPx: Float, restingPx: Float, travelPx: Float?): Float =
    if (travelPx == null) heightPx else restingPx + travelPx.coerceIn(0f, (heightPx - restingPx) * 0.25f)

internal enum class ChatInspectorEntry(val travel: Dp) { Message(40.dp), Goal(84.dp) }

internal const val PANEL_ENTRY_MILLIS = 390
internal val panelEntryEasing = CubicBezierEasing(0.18f, 0.94f, 0.26f, 1.0f)
internal val panelEntryAnimation = tween<Float>(PANEL_ENTRY_MILLIS, easing = panelEntryEasing)

// Drive tint and movement from the same frame clock. A short entry starts on screen,
// so the backdrop would otherwise appear almost fully dimmed before the panel moves.
internal fun enteringPanelTint(progress: Float): Float = 0.35f + 0.65f * progress.coerceIn(0f, 1f)

internal fun enteringPanelContentAlpha(progress: Float): Float = 0.72f + 0.28f * progress.coerceIn(0f, 1f)

@Composable
internal fun ChatInspectorBottomSheet(
    onDismissRequest: () -> Unit,
    night: Boolean,
    palette: String,
    entry: ChatInspectorEntry = ChatInspectorEntry.Message,
    content: @Composable ColumnScope.() -> Unit
) {
    AdaptiveThemeBottomSheet(
        onDismissRequest = onDismissRequest,
        night = night,
        palette = palette,
        animateEntrance = !LocalReduceMotion.current,
        entranceTravel = entry.travel,
        windowBlur = entry != ChatInspectorEntry.Message,
        content = content
    )
}

/**
 * Theme-aware bottom sheet dispatcher:
 * - Routes Paper Journal directly to JournalBottomSheet (ZERO StableGlassBottomSheet / GlassProbe hits)
 * - Preserves Liquid Glass 100% identically via StableGlassBottomSheet
 */
@Composable
internal fun AdaptiveThemeBottomSheet(
    onDismissRequest: () -> Unit,
    night: Boolean,
    palette: String,
    cornerRadius: Dp = 28.dp,
    contentColor: Color = Color.Unspecified,
    peekFraction: Float? = null,
    fullBleedTop: Boolean = false,
    interceptBackPress: Boolean = false,
    onBackPress: (() -> Unit)? = null,
    animateEntrance: Boolean = true,
    glassPreset: GlassSheetPreset = GlassSheetPreset.DENSE_READER,
    glassContainerColor: Color = Color.Unspecified,
    entranceTravel: Dp? = null,
    windowBlur: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    var hasEntered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { hasEntered = true }
    val effectiveAnimateEntrance = shouldAnimateSheetEntrance(
        animateEntrance = animateEntrance,
        hasEntered = hasEntered
    )
    val wrappedContent: @Composable ColumnScope.() -> Unit = {
        if (onBackPress != null) {
            DialogBackPressInterceptor(
                enabled = interceptBackPress,
                onBack = onBackPress
            )
        }
        content()
    }
    val provider = LocalPocketSurfaceProvider.current
    val activeTokens = LocalPocketSkinTokens.current
    val resolvedTokens = if (activeTokens.night == night && activeTokens.palette == palette) {
        activeTokens
    } else {
        remember(provider, night, palette) {
            provider.resolveTokens(night = night, palette = palette)
        }
    }
    val effectiveContentColor = if (contentColor != Color.Unspecified) contentColor else resolvedTokens.inkPrimary
    provider.AdaptiveBottomSheet(
        onDismiss = onDismissRequest,
        tokens = resolvedTokens,
        cornerRadius = cornerRadius,
        contentColor = effectiveContentColor,
        peekFraction = peekFraction,
        fullBleedTop = fullBleedTop,
        interceptBackPress = interceptBackPress,
        onBackPress = onBackPress,
        animateEntrance = effectiveAnimateEntrance,
        preset = glassPreset,
        containerColor = glassContainerColor,
        entranceTravel = entranceTravel,
        windowBlur = windowBlur,
        content = wrappedContent,
    )
}

/**
 * Attaches an [OnBackPressedCallback] directly to the hosting [androidx.activity.ComponentDialog]
 * window's [androidx.activity.OnBackPressedDispatcher] (resolved via [ViewTreeOnBackPressedDispatcherOwner]
 * on [LocalView] rather than Activity's CompositionLocal), bound to the Dialog's own [LifecycleOwner]
 * so it stays strictly above Compose DialogWrapper's dismiss callback in LIFO order across initial
 * display and background/foreground ON_STOP -> ON_START cycles on Android 14/15.
 */
@Composable
internal fun DialogBackPressInterceptor(
    enabled: Boolean,
    onBack: () -> Unit
) {
    val view = LocalView.current
    val fallbackLifecycleOwner = LocalLifecycleOwner.current
    val fallbackBackOwner = LocalOnBackPressedDispatcherOwner.current
    val currentOnBack by rememberUpdatedState(onBack)
    val backCallback = remember {
        object : OnBackPressedCallback(enabled) {
            override fun handleOnBackPressed() {
                currentOnBack()
            }
        }
    }
    SideEffect {
        backCallback.isEnabled = enabled
    }
    DisposableEffect(view, fallbackLifecycleOwner, fallbackBackOwner) {
        val dialogBackOwner = view.findViewTreeOnBackPressedDispatcherOwner()
        val backOwner = dialogBackOwner ?: fallbackBackOwner
        val lifecycleOwner = (dialogBackOwner as? LifecycleOwner) ?: fallbackLifecycleOwner
        val dispatcher = backOwner?.onBackPressedDispatcher
        dispatcher?.addCallback(lifecycleOwner, backCallback)
        onDispose {
            backCallback.remove()
        }
    }
}

@Composable
internal fun AdaptiveSheetCloseButton(
    night: Boolean,
    inkMain: Color,
    onClick: () -> Unit
) {
    val provider = LocalPocketSurfaceProvider.current
    val activeTokens = LocalPocketSkinTokens.current
    val tokens = if (activeTokens.night == night) {
        activeTokens.copy(inkPrimary = inkMain)
    } else {
        remember(provider, night, activeTokens.palette, inkMain) {
            provider.resolveTokens(night = night, palette = activeTokens.palette).copy(inkPrimary = inkMain)
        }
    }
    provider.SheetCloseButton(tokens = tokens, onClick = onClick)
}
