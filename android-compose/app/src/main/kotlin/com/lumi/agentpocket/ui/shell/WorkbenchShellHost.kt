package com.lumi.agentpocket

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp

internal val LocalPadChatMaxWidth = compositionLocalOf<Dp> { Dp.Unspecified }

@Immutable
internal data class WorkbenchShellCallbacks(
    val onSelectSession: (String) -> Unit = {},
    val onLeaveChat: () -> Unit = {},
    val onOpenSettings: () -> Unit = {},
    val onCreateSession: (String) -> Unit = {},
    val onArchiveSession: (String) -> Unit = {},
    val onLoadMoreSessions: () -> Unit = {},
    val onLoadPlatformSessions: (String, Boolean) -> Unit = { _, _ -> },
    val onLaunchPlatformBrowserBridge: (String) -> Unit = {},
    val onRefreshDirectory: () -> Unit = {},
    val onToggleNightMode: () -> Unit = {},
    val onOpenProjectHub: (Int) -> Unit = {},
    val onOpenArchitecture: () -> Unit = {},
    val onOpenHeatmap: (String?) -> Unit = {},
    val onSendDraft: () -> Unit = {},
    val onSearchQueryChange: (String) -> Unit = {},
    val onSubmitReviewFeedback: ((String) -> Unit)? = null,
)

@Stable
internal class WorkbenchShellContext(
    val slices: PocketUiStateSlices,
    val continuity: ChatContinuity,
    val hostOverlayOpen: Boolean,
    val slashMenuOpen: () -> Boolean,
    val callbacks: WorkbenchShellCallbacks,
    val inspectorTabContent: @Composable (PadInspectorTab) -> Unit,
    val phoneHomeContent: (@Composable () -> Unit)?,
    val overlayContent: @Composable BoxScope.() -> Unit,
)

internal val LocalWorkbenchShellContext = compositionLocalOf<WorkbenchShellContext?> { null }

internal fun ensureDefaultWorkbenchShellsRegistered() {
    val existing = WorkbenchShellRegistry.registeredIds()
    if (PhoneWorkbenchShell.id !in existing) {
        WorkbenchShellRegistry.register(PhoneWorkbenchShell)
    }
    if (PadWorkbenchShell.id !in existing) {
        WorkbenchShellRegistry.register(PadWorkbenchShell)
    }
}

@Composable
internal fun WorkbenchShellHost(
    slices: PocketUiStateSlices,
    continuity: ChatContinuity,
    hostOverlayOpen: Boolean,
    callbacks: WorkbenchShellCallbacks,
    slashMenuOpen: () -> Boolean = { false },
    inspectorTabContent: @Composable (PadInspectorTab) -> Unit = { PadInspectorEmptyPlaceholder() },
    phoneHomeContent: (@Composable () -> Unit)? = null,
    chatContent: @Composable () -> Unit,
    overlayContent: @Composable BoxScope.() -> Unit = {},
    modifier: Modifier = Modifier,
) {
    remember { ensureDefaultWorkbenchShellsRegistered() }

    val latestChatContent = rememberUpdatedState(chatContent)
    val movableChatContent = remember {
        movableContentOf {
            latestChatContent.value()
        }
    }

    val latestSlashMenuOpen = rememberUpdatedState(slashMenuOpen)
    val latestInspectorTabContent = rememberUpdatedState(inspectorTabContent)
    val latestOverlayContent = rememberUpdatedState(overlayContent)
    val latestPhoneHomeContent = rememberUpdatedState(phoneHomeContent)

    val hasPhoneHome = phoneHomeContent != null
    val shellContext = remember(slices, continuity, hostOverlayOpen, callbacks, hasPhoneHome) {
        WorkbenchShellContext(
            slices = slices,
            continuity = continuity,
            hostOverlayOpen = hostOverlayOpen,
            slashMenuOpen = { latestSlashMenuOpen.value() },
            callbacks = callbacks,
            inspectorTabContent = { tab -> latestInspectorTabContent.value(tab) },
            phoneHomeContent = if (hasPhoneHome) {
                { latestPhoneHomeContent.value?.invoke() }
            } else {
                null
            },
            overlayContent = { latestOverlayContent.value(this) },
        )
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val widthDp = maxWidth.value
        val heightDp = maxHeight.value
        val layout = classifyWindowWidth(widthDp)
        val plugin = WorkbenchShellRegistry.resolve(
            layout = layout,
            widthDp = widthDp,
            heightDp = heightDp,
        ) ?: if (layout == WindowLayoutClass.Compact) PhoneWorkbenchShell else PadWorkbenchShell

        CompositionLocalProvider(
            LocalWorkbenchShellContext provides shellContext,
            LocalWindowLayoutClass provides layout,
        ) {
            plugin.Render(content = movableChatContent)
        }
    }
}
