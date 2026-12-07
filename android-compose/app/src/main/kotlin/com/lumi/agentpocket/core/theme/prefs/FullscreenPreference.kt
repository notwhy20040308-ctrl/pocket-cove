package com.lumi.agentpocket.core.theme

import android.content.Context
import com.lumi.agentpocket.ObservePocketFrameMetrics
import android.view.Window
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Persistent preference for Fullscreen Immersive Mode (hiding the Android system status bar on demand).
 * Defaults to `false` so the transparent status bar remains visible until explicitly toggled.
 */
object FullscreenModeStore {
    internal const val PREFS_NAME = "agent_pocket_prefs"
    internal const val KEY_FULLSCREEN_IMMERSIVE_ENABLED = "fullscreen_immersive_enabled"
    internal const val DEFAULT_ENABLED = false

    fun load(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_FULLSCREEN_IMMERSIVE_ENABLED, DEFAULT_ENABLED)

    fun save(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_FULLSCREEN_IMMERSIVE_ENABLED, enabled)
            .apply()
    }
}

data class FullscreenModeController(
    val enabled: Boolean = FullscreenModeStore.DEFAULT_ENABLED,
    val onToggle: (Boolean) -> Unit = {}
)

val LocalFullscreenModeController = staticCompositionLocalOf { FullscreenModeController() }

internal fun Window.applyFullscreenStatusBar(enabled: Boolean) {
    val controller = WindowCompat.getInsetsController(this, decorView)
    controller.systemBarsBehavior =
        WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    if (enabled) {
        controller.hide(WindowInsetsCompat.Type.statusBars())
    } else {
        controller.show(WindowInsetsCompat.Type.statusBars())
    }
}

// Focus and IME transitions can change which window owns the status bar.
// Observing only these transitions lets the system time out transient swipe reveals.
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SyncWindowStatusBar(window: Window, enabled: Boolean) {
    val focused = LocalWindowInfo.current.isWindowFocused
    val imeVisible = WindowInsets.isImeVisible
    LaunchedEffect(window, enabled, focused, imeVisible) {
        if (focused) window.applyFullscreenStatusBar(enabled)
    }
}

@Composable
internal fun SyncDialogStatusBar() {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window ?: return
    ObservePocketFrameMetrics(window)
    SyncWindowStatusBar(window, LocalFullscreenModeController.current.enabled)
}

@Composable
internal fun PocketDialog(
    onDismissRequest: () -> Unit,
    properties: DialogProperties = DialogProperties(),
    content: @Composable () -> Unit
) {
    Dialog(onDismissRequest, properties) {
        SyncDialogStatusBar()
        content()
    }
}

// A top-edge system swipe may also reach the full-window scrim. Cancel its pending
// click once the finger drags down, while keeping taps and accessibility clicks.
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Modifier.keepSheetOnStatusBarSwipe(): Modifier {
    if (!LocalFullscreenModeController.current.enabled) return this
    val topInset = WindowInsets.statusBarsIgnoringVisibility.getTop(LocalDensity.current)
    return pointerInput(topInset) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (down.position.y > topInset) return@awaitEachGesture
            do {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes
                    .firstOrNull { it.id == down.id } ?: break
                if (change.position.y - down.position.y > viewConfiguration.touchSlop) {
                    change.consume()
                    break
                }
            } while (change.pressed)
        }
    }
}
