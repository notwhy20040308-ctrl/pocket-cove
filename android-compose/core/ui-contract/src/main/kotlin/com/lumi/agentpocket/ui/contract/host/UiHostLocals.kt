package com.lumi.agentpocket.ui.contract.host

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider

/**
 * Narrow host-window bridge allowing `:core:ui-components` modal sheets to open full-bleed
 * dialogs, preserve app language & fullscreen status-bar sync, guard status-bar pull swipes,
 * and install Android 14/15 LIFO ComponentDialog back-press interceptors without depending on `:app`.
 */
@Stable
public interface UiDialogHost {
    @Composable
    public fun SheetDialog(
        onDismissRequest: () -> Unit,
        interceptBackPress: Boolean,
        onBackPress: (() -> Unit)?,
        content: @Composable () -> Unit,
    )

    @Composable
    public fun Modifier.sheetScrimGuard(): Modifier = this
}

public object FallbackUiDialogHost : UiDialogHost {
    @Composable
    override fun SheetDialog(
        onDismissRequest: () -> Unit,
        interceptBackPress: Boolean,
        onBackPress: (() -> Unit)?,
        content: @Composable () -> Unit,
    ) {
        Dialog(
            onDismissRequest = {
                if (interceptBackPress && onBackPress != null) {
                    onBackPress()
                } else {
                    onDismissRequest()
                }
            },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
                dismissOnBackPress = true,
                dismissOnClickOutside = false,
            ),
        ) {
            val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
            SideEffect {
                if (dialogWindow != null) {
                    if (dialogWindow.attributes.dimAmount != 0f) dialogWindow.setDimAmount(0f)
                    if (dialogWindow.attributes.windowAnimations != 0) dialogWindow.setWindowAnimations(0)
                }
            }
            BackHandler(enabled = interceptBackPress && onBackPress != null) {
                onBackPress?.invoke()
            }
            content()
        }
    }
}

public val LocalUiDialogHost = staticCompositionLocalOf<UiDialogHost> { FallbackUiDialogHost }

/**
 * Optional diagnostic probe hook invoked by optical skin renderers in debug/QA builds.
 * Release builds leave [UiSkinDiagnostics.hook] null so instrumentation has zero runtime cost.
 */
public fun interface UiSkinDiagnosticHook {
    public fun onSkinRenderHit(component: String)
}

public object UiSkinDiagnostics {
    @Volatile
    public var hook: UiSkinDiagnosticHook? = null

    public fun hit(component: String) {
        hook?.onSkinRenderHit(component)
    }
}

public val LocalUiSkinDiagnosticHook = staticCompositionLocalOf<UiSkinDiagnosticHook> {
    UiSkinDiagnosticHook { component -> UiSkinDiagnostics.hit(component) }
}

/**
 * Set to `true` by multi-pane shells that already mount a full-window screen backdrop,
 * preventing nested screens from painting a redundant second backdrop seam.
 */
public val LocalUiBackdropProvidedByShell = staticCompositionLocalOf { false }

/**
 * Set to `true` when an enclosing shell has already consumed top status-bar inset padding,
 * preventing nested screens from drawing a second status-bar feather or inset.
 */
public val LocalUiTopStatusInsetConsumed = staticCompositionLocalOf { false }
