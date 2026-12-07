package com.lumi.agentpocket

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal object PhoneWorkbenchShell : WorkbenchShellPlugin {
    override val id: String = "phone_compact"
    override val priority: Int = 10

    override fun matches(layout: WindowLayoutClass, widthDp: Float, heightDp: Float): Boolean =
        !isLandscapePadWorkbench(widthDp, heightDp)

    @Composable
    override fun Render(content: @Composable () -> Unit) {
        val shellCtx = LocalWorkbenchShellContext.current
        CompositionLocalProvider(
            LocalWindowLayoutClass provides WindowLayoutClass.Compact,
            LocalShellAuxiliaryDock provides null,
            LocalPadChatMaxWidth provides Dp.Unspecified,
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (shellCtx == null) {
                    content()
                } else {
                    val activeSessionIdFlow = remember(shellCtx.slices) {
                        shellCtx.slices.chatStreamSlice
                            .map { it.activeSession?.id }
                            .distinctUntilChanged()
                    }
                    val activeSessionId by activeSessionIdFlow.collectAsStateWithLifecycle(
                        initialValue = shellCtx.slices.chatStreamSlice.value.activeSession?.id
                    )
                    if (activeSessionId == null && shellCtx.phoneHomeContent != null) {
                        shellCtx.phoneHomeContent.invoke()
                    } else {
                        content()
                    }
                    shellCtx.overlayContent.invoke(this)
                }
            }
        }
    }
}
