@file:JvmName("PaperStationerySheetKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lumi.agentpocket.skin.glass.surface.toUiSheetPreset
import com.lumi.agentpocket.ui.components.sheet.PocketBottomSheetHost
import com.lumi.agentpocket.ui.components.sheet.PocketSheetCloseButton
import com.lumi.agentpocket.ui.components.sheet.SHEET_SHORT_ENTRY_MILLIS
import com.lumi.agentpocket.ui.components.sheet.SheetPhysics
import com.lumi.agentpocket.ui.components.sheet.SheetShortEntryEasing
import com.lumi.agentpocket.ui.contract.sheet.UiBottomSheetSpec
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

internal fun shouldAnimateSheetEntrance(
    animateEntrance: Boolean = true,
    hasEntered: Boolean = false,
    alreadyShown: Boolean = false,
): Boolean = animateEntrance && !hasEntered && !alreadyShown

// A short entrance starts near the resting anchor so the sheet is usable on its first draw.
internal fun sheetEntranceOffsetPx(heightPx: Float, restingPx: Float, travelPx: Float?): Float =
    SheetPhysics.resolveEntranceStartOffsetPx(heightPx, restingPx, travelPx)

internal enum class ChatInspectorEntry(val travel: Dp) { Message(40.dp), Goal(84.dp) }

internal const val PANEL_ENTRY_MILLIS = SHEET_SHORT_ENTRY_MILLIS
internal val panelEntryEasing = SheetShortEntryEasing
internal val panelEntryAnimation = tween<Float>(PANEL_ENTRY_MILLIS, easing = panelEntryEasing)

// Drive tint and movement from the same frame clock. A short entry starts on screen,
// so the backdrop would otherwise appear almost fully dimmed before the panel moves.
internal fun enteringPanelTint(progress: Float): Float =
    SheetPhysics.resolveEnteringPanelTint(progress)

internal fun enteringPanelContentAlpha(progress: Float): Float =
    SheetPhysics.resolveEnteringPanelContentAlpha(progress)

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
        windowBlur = true,
        content = content
    )
}

/**
 * Theme-aware bottom sheet dispatcher routing every skin (Liquid Glass, Paper Journal,
 * Brushed Metal, and dynamic `v3:*` themes) directly through unified [PocketBottomSheetHost].
 */
@Composable
internal fun AdaptiveThemeBottomSheet(
    onDismissRequest: () -> Unit,
    night: Boolean,
    palette: String,
    cornerRadius: Dp = Dp.Unspecified,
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
    content: @Composable ColumnScope.() -> Unit,
) {
    var hasEntered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { hasEntered = true }
    val effectiveAnimateEntrance = shouldAnimateSheetEntrance(
        animateEntrance = animateEntrance,
        hasEntered = hasEntered,
    )
    val provider = LocalUiSurfaceProvider.current
    val resolvedTokens = rememberUiSkinTokens(night = night, palette = palette)
    val effectiveCornerRadius = if (cornerRadius != Dp.Unspecified) cornerRadius else resolvedTokens.shapes.sheetTopCorner
    val effectiveContentColor = if (contentColor != Color.Unspecified) contentColor else resolvedTokens.colors.inkPrimary
    val spec = UiBottomSheetSpec(
        cornerRadius = effectiveCornerRadius,
        contentColor = effectiveContentColor,
        peekFraction = peekFraction,
        fullBleedTop = fullBleedTop,
        interceptBackPress = interceptBackPress,
        onBackPress = onBackPress,
        animateEntrance = effectiveAnimateEntrance && !LocalReduceMotion.current,
        preset = glassPreset.toUiSheetPreset(),
        containerColor = glassContainerColor,
        entranceTravel = entranceTravel,
        windowBlur = windowBlur && provider.supportsLiveBackdrop,
    )
    PocketBottomSheetHost(
        onDismiss = onDismissRequest,
        spec = spec,
        tokens = resolvedTokens,
        provider = provider,
        content = content,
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
    onClick: () -> Unit,
) {
    val provider = LocalUiSurfaceProvider.current
    val activeTokens = LocalUiSkinTokens.current
    val tokens = if (activeTokens.night == night) {
        activeTokens.copy(colors = activeTokens.colors.copy(inkPrimary = inkMain))
    } else {
        remember(provider, night, activeTokens.palette, inkMain) {
            val base = provider.resolveTokens(night = night, palette = activeTokens.palette)
            base.copy(colors = base.colors.copy(inkPrimary = inkMain))
        }
    }
    PocketSheetCloseButton(
        onClick = onClick,
        contentDescription = stringResource(R.string.common_close_panel),
        tokens = tokens,
        provider = provider,
    )
}
