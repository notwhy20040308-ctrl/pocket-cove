package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.lumi.agentpocket.core.theme.PocketDialog
import com.lumi.agentpocket.core.theme.ProvideAppLanguageLocals
import com.lumi.agentpocket.core.theme.keepSheetOnStatusBarSwipe
import com.lumi.agentpocket.ui.contract.host.UiDialogHost

/**
 * `:app`-side implementation of `:core:ui-contract`'s [UiDialogHost], wiring [PocketDialog]
 * (fullscreen status-bar sync + frame metrics), [ProvideAppLanguageLocals], Android 14/15 LIFO
 * [DialogBackPressInterceptor], and [keepSheetOnStatusBarSwipe] scrim guard.
 */
internal object AppUiDialogHost : UiDialogHost {
    @Composable
    override fun SheetDialog(
        onDismissRequest: () -> Unit,
        interceptBackPress: Boolean,
        onBackPress: (() -> Unit)?,
        content: @Composable () -> Unit,
    ) {
        PocketDialog(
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
            ProvideAppLanguageLocals {
                if (onBackPress != null) {
                    DialogBackPressInterceptor(
                        enabled = interceptBackPress,
                        onBack = onBackPress,
                    )
                }
                content()
            }
        }
    }

    @Composable
    override fun Modifier.sheetScrimGuard(): Modifier = this.keepSheetOnStatusBarSwipe()
}
