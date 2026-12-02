@file:JvmName("PaperStationerySheetKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.activity.OnBackPressedCallback
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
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
    contentColor: Color = DreamColors.inkPrimary(night, palette),
    peekFraction: Float? = null,
    fullBleedTop: Boolean = false,
    interceptBackPress: Boolean = false,
    onBackPress: (() -> Unit)? = null,
    animateEntrance: Boolean = true,
    glassPreset: GlassSheetPreset = GlassSheetPreset.DENSE_READER,
    glassContainerColor: Color = Color.Unspecified,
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
    if (LocalPaperJournal.current) {
        JournalBottomSheet(
            onDismissRequest = onDismissRequest,
            night = night,
            palette = palette,
            fullBleedTop = fullBleedTop,
            interceptBackPress = interceptBackPress,
            onBackPress = onBackPress,
            animateEntrance = effectiveAnimateEntrance,
            content = wrappedContent
        )
    } else {
        StableGlassBottomSheet(
            onDismissRequest = onDismissRequest,
            night = night,
            palette = palette,
            cornerRadius = cornerRadius,
            contentColor = contentColor,
            peekFraction = peekFraction,
            fullBleedTop = fullBleedTop,
            animateEntrance = effectiveAnimateEntrance,
            preset = glassPreset,
            containerColor = glassContainerColor,
            content = wrappedContent
        )
    }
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
    if (LocalPaperJournal.current) {
        JournalCloseButton(night = night, onClick = onClick)
    } else {
        SheetCloseButton(night = night, inkMain = inkMain, onClick = onClick)
    }
}
