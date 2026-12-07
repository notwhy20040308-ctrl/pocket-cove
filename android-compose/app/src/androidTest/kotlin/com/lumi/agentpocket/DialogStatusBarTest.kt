package com.lumi.agentpocket

import android.view.View
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.lumi.agentpocket.core.theme.FullscreenModeController
import com.lumi.agentpocket.core.theme.LocalFullscreenModeController
import com.lumi.agentpocket.core.theme.LocalizedAlertDialog
import com.lumi.agentpocket.core.theme.PocketDialog
import com.lumi.agentpocket.core.theme.keepSheetOnStatusBarSwipe
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class DialogStatusBarTest {
    @get:Rule val compose = createComposeRule()

    @Test fun alertFollowsPreferenceThroughKeyboardAndFocusChanges() = checkWindow(alert = true)

    @Test fun sheetFollowsPreferenceThroughKeyboardAndFocusChanges() = checkWindow(alert = false)

    @Test fun topEdgeSwipeKeepsSheetOpenAndScrimTapStillDismisses() {
        var dismissals = 0
        compose.setContent {
            CompositionLocalProvider(LocalFullscreenModeController provides FullscreenModeController(true)) {
                Box(Modifier.fillMaxSize().testTag("scrim").keepSheetOnStatusBarSwipe().clickable { dismissals++ })
            }
        }
        val scrim = compose.onNodeWithTag("scrim")
        scrim.performTouchInput { swipe(Offset(center.x, 0f), center) }
        compose.runOnIdle { assertEquals(0, dismissals) }
        scrim.performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(1, dismissals) }
    }

    private fun checkWindow(alert: Boolean) {
        val enabled = mutableStateOf(false)
        val childOpen = mutableStateOf(false)
        lateinit var dialogView: View
        compose.setContent {
            CompositionLocalProvider(LocalFullscreenModeController provides FullscreenModeController(enabled.value)) {
                val field: @Composable () -> Unit = {
                    val view = LocalView.current
                    SideEffect { dialogView = view }
                    BasicTextField("", {}, Modifier.testTag("editor"))
                    if (childOpen.value) PocketDialog(onDismissRequest = { childOpen.value = false }) {
                        BasicTextField("", {})
                    }
                }
                if (alert) {
                    LocalizedAlertDialog(onDismissRequest = {}, confirmButton = {}, text = field)
                } else {
                    PocketDialog(onDismissRequest = {}, content = field)
                }
            }
        }

        fun awaitInsets(status: Boolean, ime: Boolean) = compose.waitUntil(8_000) {
            compose.runOnIdle {
                val insets = ViewCompat.getRootWindowInsets(dialogView)
                dialogView.hasWindowFocus() &&
                    insets?.isVisible(WindowInsetsCompat.Type.statusBars()) == status &&
                    insets.isVisible(WindowInsetsCompat.Type.ime()) == ime
            }
        }

        awaitInsets(status = true, ime = false)
        compose.runOnIdle { enabled.value = true }
        awaitInsets(status = false, ime = false)
        compose.onNodeWithTag("editor").performClick()
        awaitInsets(status = false, ime = true)
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        awaitInsets(status = false, ime = false)
        compose.runOnIdle { childOpen.value = true }
        compose.waitUntil(8_000) { compose.runOnIdle { !dialogView.hasWindowFocus() } }
        compose.runOnIdle { childOpen.value = false }
        awaitInsets(status = false, ime = false)
        compose.runOnIdle { enabled.value = false }
        awaitInsets(status = true, ime = false)
    }
}
