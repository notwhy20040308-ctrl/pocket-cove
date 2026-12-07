package com.lumi.agentpocket

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.theme.EngineeringHubController
import com.lumi.agentpocket.core.theme.LocalEngineeringHubController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal data class PocketThemeHostState(
    val engine: NativeThemeEngine,
    val continuity: ChatContinuity,
    val resources: SessionChatResources?,
    val surfacePack: PocketPack?,
    val processId: String?,
    val processDetail: TurnProcessDetail?,
    val recoveryGeneration: Int,
    val refocusSession: String?,
    val clearRefocus: () -> Unit,
    val selectSkin: (String) -> Unit,
    val handleMountFailure: (Throwable, (UiRemoteConfig, String) -> Unit) -> Unit,
    val dispatch: (PocketIntent) -> Boolean,
)

@Composable
internal fun rememberPocketThemeHost(
    ctx: Context,
    packageName: String,
    vm: AgentPocketViewModel,
    activeSession: SessionProjection?,
    chatOpenNonce: Long,
    activeSkinId: String,
    packController: PocketPackController,
    packScope: CoroutineScope,
    liveSyncHost: PocketLiveSyncHostState,
    overlays: PocketHostOverlaysState,
    effectiveHubEnabled: Boolean,
    openProjectHub: (Int) -> Unit,
    showSettings: () -> Boolean,
    setShowSettings: (Boolean) -> Unit,
    onChangeSettings: (Boolean) -> Unit,
    onSelectChat: (PocketModels.SessionItem) -> Unit,
    onBackFromChat: () -> Unit,
    setSettingsDestination: (SettingsDestination) -> Unit,
    latestLocalizedContext: () -> Context,
    onOpenSubagent: (PocketModels.SessionItem, ReadingAnchor?) -> Unit,
): PocketThemeHostState {
    val engine = remember { NativeThemeEngine() }
    val skin = engine.active
    var recoveryGeneration by remember { mutableIntStateOf(0) }
    val rejectedPacks = remember { mutableStateListOf<String>() }
    val activeNonBuiltinPack = packController.active?.takeIf { it.origin != PackOrigin.Builtin }
    val surfacePack = activeNonBuiltinPack
        ?.takeIf { it.identity.baseSkin == skin.id }
        ?.takeUnless { it.digest in rejectedPacks }
    val session = activeSession
    val operationKey = remember(vm, session?.id, session?.accountRef, chatOpenNonce) {
        if (session == null) null else vm.state.value.activeSession?.let(vm::turnOperationKey)
    }
    val operations = remember(vm, operationKey) {
        operationKey?.let(vm.turnOperations::open) ?: SessionTurnOperations()
    }
    DisposableEffect(vm, operationKey) {
        onDispose { if (operationKey != null) vm.turnOperations.leave(operationKey, operations) }
    }
    val continuity = remember(operations, chatOpenNonce) {
        ChatContinuity(operations).apply { reading = vm.takeReferenceReading(session?.id) }
    }
    var refocusSession by remember { mutableStateOf<String?>(null) }
    val processId = continuity.processTurn.value
    var processDetail by remember(continuity, processId) { mutableStateOf<TurnProcessDetail?>(null) }
    LaunchedEffect(continuity, processId) {
        if (processId != null) vm.fetchToolTrace(processId) { processDetail = it }
    }
    fun restoreHandoff() {
        val snapshot = engine.handoff ?: return
        val live = vm.state.value
        if (snapshot.route.sessionId == live.activeSession?.id) {
            continuity.restore(snapshot, live.activeSession?.id, live.activeDraft)
            setShowSettings(snapshot.route.settingsOpen)
        }
    }
    fun mountNativeSkin(skinId: String) {
        val targetId = normalizeSkinPreference(skinId, null)
        if (engine.active.id == targetId) return
        val missing = engine.select(targetId) {
            continuity.handoff(vm.state.value, showSettings())
        }
        if (missing.isEmpty()) {
            restoreHandoff()
        } else {
            vm.showToast(latestLocalizedContext().getString(R.string.settings_toast_theme_missing, missing.joinToString()))
        }
    }
    SideEffect {
        packController.beforeReplacement = { next ->
            continuity.capture()
            val live = vm.state.value
            if (showSettings()) continuity.restoreMenuSelection(live.activeDraft)
            if (TRACE_GLASS && packageName.endsWith(".themeqa")) {
                tracePackContinuity("capture", continuity, live)
            }
            refocusSession = live.activeSession?.id?.takeIf { !showSettings() && continuity.composerFocused.value }
            mountNativeSkin(next?.takeIf { it.origin != PackOrigin.Builtin }?.identity?.baseSkin ?: live.activeSkinId)
        }
    }
    fun selectSkin(skinId: String) {
        val target = normalizeSkinPreference(skinId, null)
        if (!engine.hasSkin(target)) return
        val activePack = packController.active
        if (activePack != null && activePack.origin != PackOrigin.Builtin) {
            packScope.launch {
                packController.builtin()
                vm.setActiveSkin(target)
            }
        } else {
            vm.setActiveSkin(target)
        }
    }
    LaunchedEffect(activeSkinId, activeNonBuiltinPack?.digest) {
        val family = activeNonBuiltinPack?.identity?.baseSkin ?: activeSkinId
        mountNativeSkin(family)
    }
    val resources = remember(session?.id) {
        session?.let { SessionChatResources(ctx, vm.store, it.id, it.agent, vm.richMediaClient) }
    }
    var pickerSession by rememberSaveable { mutableStateOf<String?>(null) }
    var pickingImage by rememberSaveable { mutableStateOf(false) }
    val attachmentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val live = vm.state.value.activeSession
        if (live != null && live.id == pickerSession && live.writable && uri != null) {
            vm.pickAttachment(uri, pickingImage)
        }
        pickerSession = null
    }
    val commands = remember(vm) { ThemeControllerDispatch(vm) }
    fun dispatch(intent: PocketIntent): Boolean {
        when (intent) {
            is PocketIntent.SessionMenu -> {
                continuity.showHeaderMenu.value = intent.open
                if (intent.open) {
                    continuity.captureMenuSelection(vm.state.value.activeDraft)
                    if (TRACE_GLASS && packageName.endsWith(".themeqa")) {
                        tracePackContinuity("menu", continuity, vm.state.value)
                    }
                    vm.refreshChatPin()
                }
            }
            is PocketIntent.DraftEditor -> continuity.showLongEditor.value = intent.open
            is PocketIntent.SelectSendMode -> {
                val live = vm.state.value
                if (!live.currentSendControls().canSelect(intent.mode, live.pendingAttachments.isNotEmpty())) return false
                resources?.saveMode(intent.mode) ?: return false
            }
            is PocketIntent.PickAttachment -> {
                val live = vm.state.value.activeSession ?: return false
                if (!live.writable || !PlatformRendererRegistry.resolve(live.agent).allowsAttachments) return false
                pickerSession = live.id
                pickingImage = intent.image
                attachmentPicker.launch(arrayOf(if (intent.image) "image/*" else "*/*"))
            }
            is PocketIntent.OpenSession -> vm.findSessionItem(intent.id)?.let(onSelectChat)
            PocketIntent.Back -> onBackFromChat()
            is ControllerIntent -> return commands.dispatch(intent)
            PocketIntent.OpenTelemetry -> overlays.showTelemetry = true
            PocketIntent.OpenSettings -> onChangeSettings(true)
            PocketIntent.OpenAppUpdate, PocketIntent.OpenUpdate -> overlays.showAppUpdate = true
            is PocketIntent.OpenProcess -> {
                val live = vm.state.value
                if (!canOpenChatProcess(live.activeSession?.id, live.mapData, intent.id)) return false
                continuity.processTurn.value = intent.id
            }
            PocketIntent.CloseProcess -> continuity.processTurn.value = null
            is PocketIntent.OpenSubagentSession -> resources?.child(intent.id)?.let { target ->
                continuity.capture()
                onOpenSubagent(target, continuity.reading)
            }
            is PocketIntent.OpenCreateSession -> {
                vm.refreshWorkspaces()
                overlays.createSessionPlatform = intent.platform
            }
            is PocketIntent.RequestArchiveSession -> overlays.archiveTarget = vm.findSessionItem(intent.id)
            is PocketIntent.OpenUsageHeatmap -> overlays.heatmapSheet = true to intent.agent
            is PocketIntent.OpenProjectHub -> if (effectiveHubEnabled) openProjectHub(intent.tab)
            PocketIntent.OpenArchitecture -> {
                overlays.showArchitecture = true
                vm.refreshArchitecture(forceRefresh = false)
            }
            PocketIntent.OpenAntigravityPermissions -> overlays.showAntigravityPermissionsSheet = true
            PocketIntent.ToggleNotifications -> {
                if (liveSyncHost.reminders && liveSyncHost.canNotify) {
                    onChangeSettings(true)
                } else if (!liveSyncHost.canNotify) {
                    liveSyncHost.requestNotificationPermissionOrSettings()
                } else {
                    liveSyncHost.changeReminders(true)
                    vm.showToast(latestLocalizedContext().getString(R.string.settings_toast_reminders_enabled))
                }
            }
            is PocketIntent.TaskNotifications -> liveSyncHost.toggleTaskNotifications(intent.enabled)
            PocketIntent.SystemNotifications -> liveSyncHost.openSystemSettings()
            PocketIntent.TestNotification -> liveSyncHost.sendTestNotification(latestLocalizedContext())
            PocketIntent.Connection -> {
                if (showSettings()) setSettingsDestination(SettingsDestination.Connection)
                else overlays.showConnection = true
            }
            PocketIntent.OpenConnectionSettings -> {
                setSettingsDestination(SettingsDestination.Connection)
                onChangeSettings(true)
            }
            PocketIntent.OpenQrScanner -> overlays.showQrScanner = true
            PocketIntent.Updates -> {
                if (showSettings()) setSettingsDestination(SettingsDestination.Update)
                else overlays.showAppUpdate = true
                vm.checkAppUpdate(manual = true)
            }
            is PocketIntent.SelectSkin -> selectSkin(intent.skinId)
            is PocketIntent.PaperJournal -> selectSkin(if (intent.enabled) "paper_journal" else "liquid_glass")
            PocketIntent.Telemetry -> {
                if (showSettings()) setSettingsDestination(SettingsDestination.Telemetry)
                else overlays.showTelemetry = true
            }
            PocketIntent.Fixtures -> overlays.showFixtures = true
            is PocketIntent.ToggleDeveloperArchitecture -> {
                vm.setDeveloperArchitectureEnabled(intent.enabled)
                if (!intent.enabled) overlays.showArchitecture = false
            }
            PocketIntent.Dismiss -> onChangeSettings(false)
        }
        return true
    }

    if (TRACE_GLASS) GlassProbe.route(
        skin.id,
        when {
            showSettings() -> "Settings"
            continuity.processTurn.value != null -> "Process"
            continuity.showHeaderMenu.value -> "SessionMenu"
            continuity.showLongEditor.value -> "DraftEditor"
            continuity.turnInspectorSelection.value != null -> "MessageDetail"
            session != null -> "Chat"
            else -> "Recent"
        }
    )

    val handleFailure: (Throwable, (UiRemoteConfig, String) -> Unit) -> Unit = { error, onUiConfigMountFailed ->
        if (engine.active == skin) {
            val live = vm.state.value
            when {
                surfacePack != null && surfacePack.digest !in rejectedPacks -> {
                    continuity.capture()
                    rejectedPacks.add(surfacePack.digest)
                    if (surfacePack.digest == packController.active?.digest) {
                        packScope.launch { packController.recover(surfacePack.digest) }
                    }
                    recoveryGeneration++
                    vm.showToast(latestLocalizedContext().getString(R.string.settings_toast_theme_fallback))
                    android.util.Log.e("PocketTheme", surfacePack.digest, error)
                }
                !live.uiConfig.isBuiltin && !live.uiRelease.activeDisplayed -> {
                    onUiConfigMountFailed(live.uiConfig, error.message ?: error.javaClass.simpleName)
                    vm.showToast(latestLocalizedContext().getString(R.string.settings_toast_ui_mount_failed))
                    android.util.Log.e("PocketUiRelease", live.uiConfig.uiVersion, error)
                }
                else -> {
                    if (!engine.failed(skin) { continuity.handoff(vm.state.value, showSettings()) }) throw error
                    restoreHandoff()
                    vm.setActiveSkin(engine.active.id)
                    vm.showToast(latestLocalizedContext().getString(R.string.settings_toast_theme_fallback))
                    android.util.Log.e("PocketTheme", skin.id, error)
                }
            }
        }
    }

    return PocketThemeHostState(
        engine = engine,
        continuity = continuity,
        resources = resources,
        surfacePack = surfacePack,
        processId = processId,
        processDetail = processDetail,
        recoveryGeneration = recoveryGeneration,
        refocusSession = refocusSession,
        clearRefocus = { refocusSession = null },
        selectSkin = ::selectSkin,
        handleMountFailure = handleFailure,
        dispatch = ::dispatch,
    )
}

@Composable
internal fun ConfirmSurfacePackEffect(
    surfacePack: PocketPack?,
    packController: PocketPackController,
    packageName: String,
    continuity: ChatContinuity,
    vm: AgentPocketViewModel,
) {
    LaunchedEffect(surfacePack?.digest) {
        val digest = surfacePack?.digest ?: return@LaunchedEffect
        withFrameNanos { }
        withFrameNanos { }
        packController.confirm(digest)
        if (TRACE_GLASS && packageName.endsWith(".themeqa") && android.util.Log.isLoggable("PocketThemeQA", android.util.Log.DEBUG)) {
            delay(600)
            tracePackContinuity("visible", continuity, vm.state.value)
        }
    }
}

@Composable
internal fun PocketAppRootCompositionLocals(
    vm: AgentPocketViewModel,
    chrome: ChromeSettingsSlice,
    dir: DirectorySlice,
    modals: ModalsHubSlice,
    activeSession: SessionProjection?,
    themeDocument: ThemeDocument?,
    skin: NativeSkin,
    hostHubController: HostHubController,
    continuity: ChatContinuity,
    resources: SessionChatResources?,
    appLanguageController: AppLanguageController,
    engineeringHubController: EngineeringHubController,
    openProjectHub: (Int, String?) -> Unit,
    onHandoffError: (String?) -> Unit,
    onReopenHubOrigin: (HandoffOrigin) -> Unit,
    content: @Composable () -> Unit,
) {
    val hasActiveSession = activeSession != null
    val openSessionReference: ((String) -> Unit)? = remember(vm, continuity, hasActiveSession) {
        if (!hasActiveSession) {
            null
        } else {
            { targetId: String ->
                val sourceId = vm.state.value.activeSession?.id
                if (sourceId != null) {
                    continuity.capture()
                    vm.openSessionReference(sourceId, targetId, continuity.reading)
                }
            }
        }
    }
    CompositionLocalProvider(
        LocalHostHubController provides hostHubController,
        LocalSessionPin provides vm::setSessionPin,
        LocalProjectActions provides ProjectActions(
            available = dir.projectEditingSupported,
            choices = dir.projects.filter { it.id in dir.selectableProjects },
            select = vm::selectProject,
            change = vm::changeSessionProject,
            unassigned = {
                dir.projects.firstOrNull { it.id.isEmpty() }?.let { vm.sessionsForProject(it) }.orEmpty()
            }
        ),
        LocalUiConfig provides chrome.uiConfig,
        LocalThemeDocument provides themeDocument,
        LocalThemeDisplayed provides vm::markThemeDisplayed,
        LocalProjectIdeas provides rememberProjectIdeasHost(
            store = vm.store,
            releaseChannel = chrome.releaseChannel,
            currentVersionCode = chrome.appUpdate.currentVersionCode,
            projects = dir.projects,
            projectHub = modals.projectHub,
            continuity = continuity,
            refresh = { vm.refreshProjectHubIfStale(minIntervalMs = 3_000L, silent = true) },
            createIdea = vm::createIdea,
            openFullHub = { project, tab -> openProjectHub(tab, project) },
            onOpenHub = { projectKey -> openProjectHub(HubPage.Overview.tabIndex, projectKey) },
            onSelectEdgeHandleSide = vm::setEdgeHandleLeft,
        ),
        LocalToolChatResources provides resources,
        LocalSessionRoundUsage provides vm.sessionRoundUsage,
        LocalOpenSessionReference provides openSessionReference,
        LocalActiveSessionPrefix provides resolveSessionPlatformPrefix(
            sessionId = activeSession?.id,
            agent = activeSession?.agent
        ),
        LocalActiveSkinId provides skin.id,
        LocalAppLanguageController provides appLanguageController,
        LocalEngineeringHubController provides engineeringHubController,
        LocalChatSurfaces provides skin.controls,
        LocalSlashController provides vm.slashCommands,
        LocalPendingInteractionsController provides vm.pendingInteractions,
        LocalHandoffDraftSlot provides { sid ->
            val liveState = vm.handoffDraftSlice.collectAsStateWithLifecycle().value
            HandoffDraftAccessory(liveState, sid, onMove = { draft, target ->
                onHandoffError(vm.moveHandoff(draft, target))
            }) { pending ->
                vm.undoHandoff(pending)?.let(onReopenHubOrigin)
            }
        },
        content = content
    )
}
