package com.lumi.agentpocket

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import com.lumi.agentpocket.ui.components.sheet.PocketBottomSheetHost
import com.lumi.agentpocket.ui.components.sheet.PocketSheetCloseButton
import com.lumi.agentpocket.ui.contract.sheet.UiBottomSheetSpec
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Composable
internal fun SecondaryChatHost(
    session: SessionProjection,
    ctx: Context,
    workbench: AgentPocketViewModel,
    skin: NativeSkin,
    themeHost: PocketThemeHostState,
    readingBySession: MutableMap<String, ReadingAnchor>,
    hostOverlayOpen: Boolean,
    showSettings: () -> Boolean,
    remote: DeskSession? = null,
    localSelection: PocketModels.SessionItem? = null,
    primary: AgentPocketViewModel = workbench,
) {
    val vm = if (remote == null) remember(workbench) { workbench.secondaryChatRuntime() } else workbench
    val visit = remember(vm, session.id) { Any() }
    var mounted by remember(visit) { mutableStateOf(false) }
    val pool = LocalDeskPool.current
    val picker by rememberUpdatedState(LocalDeskPicker.current)
    DisposableEffect(vm, visit, primary, pool) {
        val navigation = vm.referenceNavigation
        val pane = SecondaryReferencePane(
            hosts = {
                pool?.hostIndex?.value?.takeIf { it.active == primary.store.hostId && picker != null }
            },
            primaryId = { primary.state.value.activeSession?.id },
            runtime = { owner ->
                if (owner.hostId == primary.store.hostId) primary.secondaryChatRuntime().referenceNavigation
                else pool?.runtimeFor(owner.hostId)?.referenceNavigation
            },
            select = { picker?.invoke(it) },
            unavailable = { primary.showToast(ctx.localizedString(R.string.vm_toast_cannot_open_session)) },
        )
        navigation.secondaryPane = pane
        onDispose {
            if (navigation.secondaryPane === pane) {
                navigation.secondaryPane = null
                navigation.clear()
            }
        }
    }
    if (remote != null) {
        androidx.lifecycle.compose.LifecycleStartEffect(vm, visit) {
            vm.setAppForeground(true)
            vm.pendingInteractions.resume()
            if (vm.state.value.activeSession?.id != session.id) vm.openChat(remote.item)
            vm.resumeStreamIfActive()
            mounted = true
            onStopOrDispose {
                if (pool?.activeHostId?.value != vm.store.hostId) vm.suspendForHostSwitch()
            }
        }
    } else {
        DisposableEffect(vm, visit) {
            (localSelection?.takeIf { it.id == session.id } ?: workbench.findOrBuildSessionItem(session.id))?.let {
                vm.mountSecondaryChat(visit, it)
                mounted = true
            }
            onDispose { vm.leaveSecondaryChat(visit) }
        }
        LaunchedEffect(workbench, vm) {
            merge(workbench.chromeSettingsSlice.map { Unit }, workbench.directorySlice.map { Unit }).collect {
                vm.syncWorkbenchChatContext(workbench.state.value)
            }
        }
    }

    val stream = vm.chatStreamSlice.collectAsStateWithLifecycle().value
    val active = stream.activeSession?.takeIf { mounted } ?: return
    val bridge = LocalPadWorkbenchBridge.current
    val focused = LocalChatPaneFocused.current
    val operationKey = remember(vm, active.id, active.accountRef, stream.chatOpenNonce) {
        vm.state.value.activeSession?.let(vm::turnOperationKey)
    }
    val operations = remember(vm, operationKey) {
        operationKey?.let(vm.turnOperations::open) ?: SessionTurnOperations()
    }
    val readingKey = "${remote?.target?.gatewayId ?: vm.store.hostId}/${active.id}"
    val continuity = remember(operations, stream.chatOpenNonce, readingKey) {
        ChatContinuity(operations).apply {
            this.reading = vm.takeReferenceReading(active.id) ?: readingBySession[readingKey]
        }
    }
    DisposableEffect(continuity) {
        onDispose {
            continuity.capture()
            continuity.reading?.let { readingBySession[readingKey] = it }
        }
    }
    DisposableEffect(vm, operationKey) {
        onDispose { if (operationKey != null) vm.turnOperations.leave(operationKey, operations) }
    }

    val resources = remember(ctx, vm, active.id, active.agent) {
        SessionChatResources(ctx, vm.store, active.id, active.agent, vm.richMediaClient)
    }
    val processId = continuity.processTurn.value
    var processDetail by remember(continuity, processId) { mutableStateOf<TurnProcessDetail?>(null) }
    LaunchedEffect(continuity, processId) {
        if (processId != null) vm.fetchToolTrace(processId) { processDetail = it }
    }

    var pickerTarget by remember { mutableStateOf<Triple<String, Long, Boolean>?>(null) }
    val attachmentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = pickerTarget
        pickerTarget = null
        val live = vm.state.value
        if (uri != null && target != null && live.activeSession?.id == target.first &&
            live.chatOpenNonce == target.second && live.activeSession?.writable == true
        ) vm.pickAttachment(uri, target.third)
    }
    val commands = remember(vm) { ThemeControllerDispatch(vm) }
    fun back() {
        if (!vm.backFromSecondaryChat()) bridge?.onCloseSplitPane?.invoke(PadPaneSlot.SECONDARY)
    }

    fun dispatch(intent: PocketIntent): Boolean {
        val live = vm.state.value
        if (live.activeSession?.id != active.id || live.chatOpenNonce != stream.chatOpenNonce) return false
        when (intent) {
            PocketIntent.Back -> back()
            is PocketIntent.SessionMenu -> {
                continuity.showHeaderMenu.value = intent.open
                if (intent.open) {
                    continuity.captureMenuSelection(live.activeDraft)
                    vm.refreshChatPin()
                }
            }
            is PocketIntent.DraftEditor -> continuity.showLongEditor.value = intent.open
            is PocketIntent.SelectSendMode -> {
                if (!live.currentSendControls().canSelect(intent.mode, live.pendingAttachments.isNotEmpty())) return false
                resources.saveMode(intent.mode)
            }
            is PocketIntent.PickAttachment -> {
                if (live.activeSession?.writable != true ||
                    !PlatformRendererRegistry.resolve(active.agent).allowsAttachments
                ) return false
                pickerTarget = Triple(active.id, stream.chatOpenNonce, intent.image)
                attachmentPicker.launch(arrayOf(if (intent.image) "image/*" else "*/*"))
            }
            is PocketIntent.OpenProcess -> {
                if (!canOpenChatProcess(active.id, live.mapData, intent.id)) return false
                continuity.processTurn.value = intent.id
            }
            PocketIntent.CloseProcess -> continuity.processTurn.value = null
            PocketIntent.OpenAntigravityPermissions ->
                continuity.chatPanels.permissions = ChatPlatformRegistry.Native.permissions(active.agent, active.id)
            is PocketIntent.OpenSubagentSession -> resources.child(intent.id)?.let { child ->
                continuity.capture()
                vm.openNestedChat(child, continuity.reading)
            }
            PocketIntent.ToggleNight, PocketIntent.CyclePalette, PocketIntent.CycleStreamPace,
            PocketIntent.Night, PocketIntent.Palette, is PocketIntent.SelectTheme,
            is PocketIntent.SelectStreamPace, is PocketIntent.SelectEdgeHandleSide,
            is PocketIntent.SelectRichMediaCacheQuota, is PocketIntent.SelectRichMediaVideoCacheQuota,
            is PocketIntent.SelectSessionCacheRetention,
            PocketIntent.ClearRichMediaCache, PocketIntent.ClearRichMediaImageCache,
            PocketIntent.ClearRichMediaVideoCache, PocketIntent.RefreshRichMediaCacheUsage,
            is PocketIntent.SelectFixtureScenario, PocketIntent.EnterOfflineDemo,
            PocketIntent.ExitOfflineDemo, PocketIntent.ResetOfflineDemo, PocketIntent.LoadMoreSessions,
            is PocketIntent.LoadPlatformSessions, is PocketIntent.LaunchPlatformBrowserBridge,
            is PocketIntent.SearchSessions, PocketIntent.Refresh, is PocketIntent.DismissUpdate,
            is PocketIntent.SaveXmlTagRules, PocketIntent.ResetXmlTagRules,
            -> return themeHost.dispatch(intent)
            is PocketIntent.RequestArchiveSession -> return remote == null && themeHost.dispatch(intent)
            is ControllerIntent -> return commands.dispatch(intent)
            else -> return themeHost.dispatch(intent)
        }
        return true
    }

    val chatHost = themeHost.copy(
        continuity = continuity,
        resources = resources,
        processId = processId,
        processDetail = processDetail,
        refocusSession = null,
        clearRefocus = {},
        dispatch = ::dispatch,
    )

    var inspector by remember(continuity) { mutableStateOf<PadInspectorTab?>(null) }
    val readerRequest = continuity.openedReaderRequest.value
    val showRunProgress = continuity.showRunProgressSheet.value
    LaunchedEffect(readerRequest, showRunProgress) {
        if (readerRequest != null && !showRunProgress) inspector = PadInspectorTab.READER
    }
    fun dismissInspector() {
        if (inspector == PadInspectorTab.READER) continuity.openedReaderRequest.value = null
        inspector = null
    }
    val openInspector: (PadInspectorTab) -> Unit = { tab ->
        when (tab) {
            PadInspectorTab.PROGRESS -> continuity.showRunProgressSheet.value = true
            PadInspectorTab.SUBAGENTS -> continuity.showSubagentsSheet.value = true
            PadInspectorTab.OUTLINE -> {
                vm.fetchSessionOutline()
                continuity.showOutlineSheet.value = true
            }
            else -> inspector = tab
        }
    }
    val paneBridge = bridge?.copy(onOpenInspectorPopover = openInspector)
    val paneCommands = LocalSecondaryPaneCommands.current
    SideEffect { paneCommands?.displayed = active }
    val latestInspector by rememberUpdatedState(openInspector)
    DisposableEffect(paneCommands, continuity) {
        paneCommands?.openInspector = { tab -> latestInspector(tab) }
        paneCommands?.sendDraft = { continuity.submitComposerDraft?.invoke() }
        paneCommands?.slashMenuOpen = { continuity.isSlashMenuOpen?.invoke() == true }
        onDispose {
            paneCommands?.openInspector = null
            paneCommands?.displayed = null
            paneCommands?.sendDraft = null
            paneCommands?.slashMenuOpen = null
        }
    }
    BackHandler(enabled = focused && !hostOverlayOpen && processId == null) {
        if (inspector != null) dismissInspector() else back()
    }

    CompositionLocalProvider(
        LocalPadTopologyActions provides LocalPadTopologyActions.current.takeIf { remote == null },
        LocalProjectActions provides LocalProjectActions.current.takeIf { remote == null },
        LocalProjectIdeas provides LocalProjectIdeas.current.takeIf { remote == null },
        LocalSessionPin provides vm::setSessionPin,
        LocalPendingInteractionsController provides vm.pendingInteractions,
        LocalHandoffDraftSlot provides if (remote == null) LocalHandoffDraftSlot.current else { _ -> },
        LocalPadWorkbenchBridge provides paneBridge,
        LocalToolChatResources provides resources,
        LocalSessionResourcesFactory provides remember(ctx, vm.store, vm.richMediaClient) {
            { targetSessionId ->
                if (targetSessionId.isBlank()) {
                    null
                } else {
                    val agent = targetSessionId.substringBefore(':', "")
                    SessionChatResources(ctx.applicationContext, vm.store, targetSessionId, agent, vm.richMediaClient)
                }
            }
        },
        LocalSessionRoundUsage provides vm.sessionRoundUsage,
        LocalOpenSessionReference provides { target ->
            continuity.capture()
            vm.openSessionReference(active.id, target, continuity.reading)
        },
        LocalActiveSessionPrefix provides resolveSessionPlatformPrefix(active.id, active.agent),
        LocalSlashController provides vm.slashCommands,
    ) {
        PocketAppChatCenter(ctx, vm, skin, chatHost, showSettings, LocalSecondaryChatRouteProbe.current)
        inspector?.let { tab ->
            PadSecondaryInspector(tab, vm, skin, chatHost, ::dismissInspector)
        }
    }
}

@Composable
private fun PadSecondaryInspector(
    tab: PadInspectorTab,
    vm: AgentPocketViewModel,
    skin: NativeSkin,
    chatHost: PocketThemeHostState,
    onDismiss: () -> Unit,
) {
    val chrome = vm.chromeSettingsSlice.collectAsStateWithLifecycle().value
    val night = chrome.nightMode
    val palette = chrome.themePalette
    val provider = LocalUiSurfaceProvider.current
    val activeTokens = LocalUiSkinTokens.current
    val tokens = if (activeTokens.night == night && activeTokens.palette == palette) {
        activeTokens
    } else {
        remember(provider, night, palette) {
            provider.resolveTokens(night = night, palette = palette)
        }
    }
    val ink = tokens.colors.inkPrimary
    val maxContentHeight = LocalConfiguration.current.screenHeightDp.dp * 0.66f
    PocketBottomSheetHost(
        onDismiss = onDismiss,
        spec = UiBottomSheetSpec(
            cornerRadius = tokens.shapes.sheetTopCorner,
            contentColor = ink,
            animateEntrance = !LocalReduceMotion.current,
            windowBlur = provider.supportsLiveBackdrop,
        ),
        tokens = tokens,
        provider = provider,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(tab.labelRes()),
                color = ink,
                style = MaterialTheme.typography.titleMedium,
                fontFamily = tokens.typography.titleFont,
            )
            PocketSheetCloseButton(
                onClick = onDismiss,
                contentDescription = stringResource(R.string.common_close_panel),
                tokens = tokens,
                provider = provider,
            )
        }
        androidx.compose.foundation.layout.Box(Modifier.heightIn(max = maxContentHeight)) {
            PadDockInspectorTabContent(tab, vm, skin, chatHost)
        }
    }
}
