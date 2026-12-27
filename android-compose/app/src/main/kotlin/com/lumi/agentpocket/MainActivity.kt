package com.lumi.agentpocket

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.theme.AppDisplayPrefsStore
import com.lumi.agentpocket.core.theme.AppLanguage
import com.lumi.agentpocket.core.theme.AppLanguageStore
import com.lumi.agentpocket.core.theme.EngineeringHubController
import com.lumi.agentpocket.core.theme.EngineeringHubStore
import com.lumi.agentpocket.core.theme.FullscreenModeController
import com.lumi.agentpocket.core.theme.FullscreenModeStore
import com.lumi.agentpocket.core.theme.LocalFullscreenModeController
import com.lumi.agentpocket.core.theme.LocalSessionNavigationController
import com.lumi.agentpocket.core.theme.LocalAppScaledDensity
import com.lumi.agentpocket.core.theme.ProvideAppLanguageLocals
import com.lumi.agentpocket.core.theme.SessionNavigationController
import com.lumi.agentpocket.core.theme.SyncWindowStatusBar
import com.lumi.agentpocket.core.theme.applyFullscreenStatusBar
import com.lumi.agentpocket.material.engine.LocalMaterialThemeV3
import com.lumi.agentpocket.ui.contract.host.LocalUiDialogHost
import com.lumi.agentpocket.ui.contract.host.LocalUiSkinDiagnosticHook
import com.lumi.agentpocket.ui.contract.host.UiSkinDiagnosticHook
import com.lumi.agentpocket.ui.contract.plugin.LocalUiWidgetSlots
import com.lumi.agentpocket.ui.contract.plugin.UiWidgetSlotOverrides
import com.lumi.agentpocket.ui.contract.render.LocalUiRenderPolicy
import com.lumi.agentpocket.ui.contract.render.LocalReadingSurface
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

@Immutable
private data class MainActiveSessionMeta(
    val activeSession: SessionProjection? = null,
    val chatOpenNonce: Long = 0L,
    val landscapeMap: Boolean = false,
    val sessionBackStackDepth: Int = 0,
)

internal data class AppLanguageController(
    val current: AppLanguage = AppLanguage.SYSTEM,
    val onSelect: (AppLanguage) -> Unit = {}
)

internal val LocalAppLanguageController = compositionLocalOf { AppLanguageController() }
internal val LocalForceReconnect = staticCompositionLocalOf<(() -> Unit)?> { null }
internal val LocalReconnectInProgress = staticCompositionLocalOf { false }

@Composable
private fun WorkspacePollingEffects(
    vm: AgentPocketViewModel,
    state: ChromeSettingsSlice,
    activeSessionId: String?,
    lifecycle: Lifecycle,
    hubVisible: () -> Boolean,
    currentOpenNonce: () -> Int,
) {
    val workbenchVisible = activeSessionId == null
    val showProjectHub = hubVisible()
    val hubOpenNonce = currentOpenNonce()
    val homeDirectoryPollActive = AdaptivePollingPolicy.shouldPollHomeDirectory(workbenchVisible, showProjectHub)
    LaunchedEffect(lifecycle, homeDirectoryPollActive) {
        if (homeDirectoryPollActive) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            runHomeDirectoryPolling(vm) { activeNow, streak ->
                AdaptivePollingPolicy.nextHomeDirectoryDelayMs(true, false, activeNow, streak)
            }
        }
    }
    LaunchedEffect(lifecycle, showProjectHub, hubOpenNonce) {
        if (showProjectHub) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            runProjectHubPolling(vm) { AdaptivePollingPolicy.nextEngineeringHubDelayMs() }
        }
    }
    LaunchedEffect(lifecycle, homeDirectoryPollActive) {
        if (homeDirectoryPollActive) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { runHomeBacklogPolling(vm) }
    }
    val needsOfflineRecovery by remember(vm) {
        vm.chromeSettingsSlice.map { st ->
            !st.offlineDemoMode &&
                st.fixtureScenario != WorkbenchModels.FixtureScenario.OFFLINE_STALE &&
                (!st.connMeta.online || st.connMeta.stale)
        }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = false)
    LaunchedEffect(lifecycle, needsOfflineRecovery) {
        if (needsOfflineRecovery) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val delaysMs = longArrayOf(1_500L, 2_500L, 4_000L, 6_000L)
            var attempt = 0
            while (true) {
                if (vm.tryImmediateOfflineRecovery()) break
                delay(delaysMs[attempt.coerceAtMost(delaysMs.lastIndex)])
                attempt++
            }
        }
    }
}

@Composable
private fun ProjectHubKeepAliveLeaf(
    vm: AgentPocketViewModel,
    hubNav: PocketHubNavigationState,
    retainedVisits: State<Set<String>>,
    hubOverviewCache: HubOverviewCache,
    overlays: PocketHostOverlaysState,
    continuity: ChatContinuity,
    latestLocalizedContext: () -> Context,
) {
    val projectHub by remember(vm) {
        vm.modalsHubSlice.map { it.projectHub }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(vm.modalsHubSlice.value.projectHub)
    val hubTheme by remember(vm) {
        vm.chromeSettingsSlice.map { it.nightMode to it.themePalette }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(vm.chromeSettingsSlice.value.let { it.nightMode to it.themePalette })
    val hubDirectoryKey by remember(vm) {
        vm.directorySlice.map { it.projects to it.sessions }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(vm.directorySlice.value.let { it.projects to it.sessions })
    val activeSessionKey by remember(vm) {
        vm.chatStreamSlice.map { it.activeSession?.id to it.activeSession?.projectId }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(vm.chatStreamSlice.value.activeSession?.let { it.id to it.projectId } ?: (null to null))
    val rawState = remember(projectHub, hubTheme, hubDirectoryKey, activeSessionKey) {
        val snapshot = vm.state.value
        AgentPocketUiState(
            projectHub = projectHub,
            projects = hubDirectoryKey.first,
            sessions = snapshot.sessions,
            activeSession = snapshot.activeSession,
            nightMode = hubTheme.first,
            themePalette = hubTheme.second,
        )
    }
    ProjectHubKeepAliveOverlay(
        currentVisit = { hubNav.currentVisit(retainedVisits.value) },
        rawState = rawState, overviewCache = hubOverviewCache, store = vm.store,
        onRefresh = { vm.refreshProjectHub(silent = false) },
        onUploadIssueAttachment = vm::uploadIssueAttachment,
        onUpdateIssueDraft = vm::updateIssueDraft, onClearIssueDraft = vm::clearIssueDraft,
        onAppendIssueDraftAttachment = vm::appendIssueDraftAttachment,
        onCreateIssue = vm::createIssue, onUpdateIssueStatus = vm::updateIssueStatus,
        onUpdateIssue = vm::updateIssue,
        onDiscussIssue = { handleHubDiscussIssue(vm, hubNav, overlays, it) },
        onUpdateIdeaDraft = vm::updateIdeaDraft, onClearIdeaDraft = vm::clearIdeaDraft,
        onAppendIdeaDraftAttachment = vm::appendIdeaDraftAttachment,
        onCreateIdea = vm::createIdea, onUpdateIdeaStatus = vm::updateIdeaStatus,
        onUpdateIdea = vm::updateIdea,
        onDiscussIdea = { handleHubDiscussIdea(vm, hubNav, overlays, it) },
        onPromoteIdeaToIssue = vm::promoteIdeaToIssue, onSettleMission = vm::settleMission,
        onHaltMission = { missionId, memberIds -> vm.haltMission(missionId, memberIds) },
        onJumpToSession = { sid ->
            vm.findOrBuildSessionItem(sid)?.let { target ->
                val reading = if (vm.state.value.activeSession != null) {
                    continuity.capture(); continuity.reading
                } else null
                vm.openNestedChat(target, reading)
            } ?: vm.showToast(latestLocalizedContext().getString(R.string.settings_toast_invalid_session_id, sid))
        },
        onJumpToAnchor = { anchor ->
            val sid = anchor.sessionId
            vm.findOrBuildSessionItem(sid)?.let { target ->
                val reading = if (vm.state.value.activeSession != null) {
                    continuity.capture(); continuity.reading
                } else null
                vm.openNestedChat(target, reading)
                anchor.messageRef?.takeIf { it.isNotBlank() }?.let { ref ->
                    vm.showToast(latestLocalizedContext().getString(R.string.hub_collab_toast_anchor_hint, ref))
                }
            } ?: vm.showToast(latestLocalizedContext().getString(R.string.settings_toast_invalid_session_id, sid))
        },
        onLoadCollabDetail = vm::loadCollabTopicDetail,
        onResolveCollabConflict = vm::resolveCollabConflict,
        onAcceptCollabHandoff = vm::acceptCollabHandoff,
        onRejectCollabHandoff = vm::rejectCollabHandoff,
        onSetCollabDecision = vm::setCollabDecision,
        onWithdrawCollabDecision = vm::withdrawCollabDecision,
        onPostCollabNote = vm::postCollabNote,
        onDismiss = { hubNav.projectHubTab = null }
    )
}

class MainActivity : ComponentActivity() {
    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        if (!PerformanceDiagnosticsRecorder.isCaptureEnabled()) return super.dispatchTouchEvent(event)
        return PerformanceInputDispatch.dispatch(event) { super.dispatchTouchEvent(event) }
    }

    private val hostPool: HostSessionPoolViewModel by viewModels()
    private val vm: AgentPocketViewModel get() = hostPool.activeRuntime()
    private var sessionFromNotification by mutableStateOf<String?>(null)
    private var pendingPairingUri by mutableStateOf<String?>(null)
    private var incomingTheme by mutableStateOf<android.net.Uri?>(null)
    private var fullscreenImmersiveEnabled by mutableStateOf(FullscreenModeStore.DEFAULT_ENABLED)

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguageStore.wrapAttachBaseContext(newBase))
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        AppLanguageStore.refreshFromPlatform(this)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLogManager.install(applicationContext)
        val pkgInfo = runCatching { packageManager.getPackageInfo(packageName, 0) }.getOrNull()
        val appVerName = pkgInfo?.versionName.orEmpty().ifBlank { "unknown" }
        val appVerCode = if (pkgInfo == null) 0L else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pkgInfo.longVersionCode else @Suppress("DEPRECATION") pkgInfo.versionCode.toLong()
        PerformanceDiagnosticsRecorder.initialize(
            context = applicationContext,
            versionName = appVerName,
            versionCode = appVerCode,
        )
        receiveNotification(intent)
        receivePairingIntent(intent)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        fullscreenImmersiveEnabled = FullscreenModeStore.load(this)
        window.applyFullscreenStatusBar(fullscreenImmersiveEnabled)
        setContent {
            val activeHostId by hostPool.activeHostId.collectAsStateWithLifecycle()
            val hostIndex by hostPool.hostIndex.collectAsStateWithLifecycle()
            key(activeHostId) {
            val vm = remember(activeHostId) { hostPool.runtimeFor(activeHostId) }
            val chrome = vm.chromeSettingsSlice.collectAsStateWithLifecycle().value
            val modals = vm.modalsHubSlice.collectAsStateWithLifecycle().value
            val dir = vm.directorySlice.collectAsStateWithLifecycle().value
            val handoffDrafts = remember(vm) {
                vm.composerSlice.map { it.handoffDrafts }.distinctUntilChanged()
            }.collectAsStateWithLifecycle(vm.composerSlice.value.handoffDrafts).value
            val activeMeta = remember(vm) {
                vm.chatStreamSlice.map {
                    MainActiveSessionMeta(
                        activeSession = it.activeSession,
                        chatOpenNonce = it.chatOpenNonce,
                        landscapeMap = it.landscapeMap,
                        sessionBackStackDepth = it.sessionBackStackDepth,
                    )
                }.distinctUntilChanged()
            }.collectAsStateWithLifecycle(
                vm.chatStreamSlice.value.let {
                    MainActiveSessionMeta(it.activeSession, it.chatOpenNonce, it.landscapeMap, it.sessionBackStackDepth)
                }
            ).value
            val activeSession = activeMeta.activeSession
            val activeSessionId = activeSession?.id
            val ctx = LocalContext.current
            val baseConfiguration = LocalConfiguration.current
            remember { AppLanguageStore.initialize(this@MainActivity) }
            val currentAppLanguage by AppLanguageStore.languageFlow.collectAsStateWithLifecycle()
            remember { AppDisplayPrefsStore.initialize(this@MainActivity) }
            val displayPrefs by AppDisplayPrefsStore.stateFlow.collectAsStateWithLifecycle()
            remember { V3CatalogRuntime.initialize(applicationContext) }
            val v3Catalog by V3CatalogRuntime.catalogFlow.collectAsStateWithLifecycle()
            val glassLiveRevision by V3CatalogRuntime.glassLiveRevisionFlow.collectAsStateWithLifecycle()
            LaunchedEffect(dir.connMeta.online) {
                if (dir.connMeta.online) {
                    V3CatalogRuntime.refreshFromGateway(applicationContext, vm.store)
                }
            }
            val localizedContext = remember(currentAppLanguage, baseConfiguration) {
                AppLanguageStore.createLocalizedContext(this@MainActivity, currentAppLanguage)
            }
            val latestLocalizedContext by rememberUpdatedState(localizedContext)
            val appLanguageController = remember(currentAppLanguage) {
                AppLanguageController(currentAppLanguage) { lang ->
                    if (lang != currentAppLanguage) AppLanguageStore.selectLanguage(this@MainActivity, lang)
                }
            }
            val lifecycleOwner = LocalLifecycleOwner.current
            val lifecycle = lifecycleOwner.lifecycle
            fun readReduceMotion() = isSystemReduceMotionEnabled(
                runCatching { Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(1f)
            )
            var reduceMotion by remember { mutableStateOf(readReduceMotion()) }
            ObserveMotionAndResumeHooks(
                contentResolver = contentResolver,
                lifecycleOwner = lifecycleOwner,
                onMotionChanged = { reduceMotion = readReduceMotion() },
                onResume = {
                    AppLanguageStore.refreshFromPlatform(this@MainActivity)
                    window.applyFullscreenStatusBar(fullscreenImmersiveEnabled)
                    reduceMotion = readReduceMotion()
                    lifecycleScope.launch {
                        V3CatalogRuntime.refreshFromGateway(applicationContext, vm.store)
                    }
                }
            )
            SyncWindowStatusBar(window, fullscreenImmersiveEnabled)
            val fullscreenModeController = remember(fullscreenImmersiveEnabled) {
                FullscreenModeController(fullscreenImmersiveEnabled) { enabled ->
                    if (enabled != fullscreenImmersiveEnabled) {
                        FullscreenModeStore.save(this@MainActivity, enabled)
                        fullscreenImmersiveEnabled = enabled
                        window.applyFullscreenStatusBar(enabled)
                    }
                }
            }
            val overlays = remember { PocketHostOverlaysState() }
            var showSettings by remember { mutableStateOf(false) }
            val settingsProbe = rememberPerformanceScreenProbe("settings")
            val chatRouteProbe = rememberPerformanceScreenProbe("primary")
            fun changeSettings(visible: Boolean, source: String = "user") {
                if (showSettings == visible) return
                settingsProbe.begin(if (visible) "settings_open" else "settings_close", visible, source)
                showSettings = visible
                if (visible) {
                    lifecycleScope.launch {
                        V3CatalogRuntime.refreshFromGateway(applicationContext, vm.store)
                    }
                }
            }
            fun openChatFromUi(target: PocketModels.SessionItem) {
                if (vm.state.value.activeSession?.id != target.id) chatRouteProbe.begin("chat_select", target.id)
                vm.openChat(target)
                if (vm.state.value.activeSession?.id != target.id) chatRouteProbe.cancel("rejected")
            }
            fun backFromChatFromUi() {
                val state = vm.state.value
                if (state.activeSession != null && state.sessionBackStackDepth == 0) {
                    chatRouteProbe.begin("chat_home", null)
                }
                vm.closeChat()
            }
            fun leaveChatFromUi() {
                if (vm.state.value.activeSession != null) chatRouteProbe.begin("chat_home", null)
                vm.closeChatToHome()
            }
            var settingsDestination by rememberSaveable { mutableStateOf(SettingsDestination.Overview) }
            val pendingCardsCount = vm.pendingInteractions.state.collectAsState().value.data.cards.size
            val (hostHubController, activeRunningCount) = rememberPocketHostHub(
                hostPool = hostPool,
                activeHostId = activeHostId,
                sessions = dir.sessions,
                activeSessionStatus = activeSession?.status,
                online = dir.connMeta.online,
                rttMs = dir.rttMs,
                offlineDemoMode = chrome.offlineDemoMode,
                hostIndex = hostIndex,
                pendingCardsCount = pendingCardsCount,
                latestLocalizedContext = { latestLocalizedContext },
                overlays = overlays,
            )
            ObserveActivityWindowEffects(
                activity = this@MainActivity,
                ctx = ctx,
                vm = vm,
                nightMode = chrome.nightMode,
                landscapeMap = activeMeta.landscapeMap,
                hasActiveSession = activeSession != null,
                toastMessage = chrome.toastMessage,
                showSettings = showSettings,
                onResetSettingsDestination = { settingsDestination = SettingsDestination.Overview },
            )
            val (hubNav, retainedVisits) = rememberPocketHubNavigation(handoffDrafts)
            var engineeringHubEnabled by remember { mutableStateOf(EngineeringHubStore.load(this@MainActivity)) }
            val effectiveHubEnabled = engineeringHubEnabled || chrome.offlineDemoMode
            val engineeringHubController = remember(effectiveHubEnabled) {
                EngineeringHubController(effectiveHubEnabled) { enabled ->
                    if (enabled != engineeringHubEnabled) {
                        EngineeringHubStore.save(this@MainActivity, enabled)
                        engineeringHubEnabled = enabled
                        if (!enabled && !chrome.offlineDemoMode) hubNav.projectHubTab = null
                    }
                }
            }
            val hubOverviewCache = remember { HubOverviewCache() }
            val backlog = modals.projectHub
            LaunchedEffect(effectiveHubEnabled, backlog.issues, backlog.ideas, backlog.batches, activeSessionId, dir.projects) {
                if (!effectiveHubEnabled) return@LaunchedEffect
                delay(650L)
                withContext(Dispatchers.Default) {
                    ProjectCoordinatorStore.readAll(vm.store)
                    prewarmHubOverview(vm, hubOverviewCache)
                }
            }
            val homeState = rememberSaveableStateHolder()
            val liveSyncHost = rememberPocketLiveSyncHost(ctx, vm) {
                startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
            }
            ObserveForegroundAndNetwork(
                ctx, vm, lifecycle,
                isResumed = { lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) },
                onRefreshPermissionStates = liveSyncHost::refreshOnResume,
            )
            val rawSessionsForNotify = remember(dir.sessions) { vm.state.value.sessions }
            ObserveTaskNotificationsAndIntent(
                ctx, vm, lifecycle, liveSyncHost.reminders, liveSyncHost.canNotify,
                sessionFromNotification, rawSessionsForNotify, activeSessionId,
                onConsumeSessionFromNotification = { sessionFromNotification = null },
            )
            WorkspacePollingEffects(vm, chrome, activeSessionId, lifecycle, { hubNav.projectHubTab != null }, { hubNav.hubOpenNonce })
            val extensionOverlayOpen by vm.extensionHost.anyOverlayOpen.collectAsStateWithLifecycle()
            BackHandler(enabled = extensionOverlayOpen || activeSession != null) {
                when {
                    extensionOverlayOpen -> vm.extensionHost.closeAllOverlays()
                    activeSession != null -> backFromChatFromUi()
                }
            }
            val themeHost = rememberPocketThemeHost(
                ctx, packageName, vm, activeSession, activeMeta.chatOpenNonce, chrome.activeSkinId, liveSyncHost, overlays, effectiveHubEnabled,
                openProjectHub = { tab -> hubNav.openProjectHub(tab, effectiveHubEnabled) },
                showSettings = { showSettings }, setShowSettings = { showSettings = it },
                onChangeSettings = { changeSettings(it) }, onSelectChat = ::openChatFromUi,
                onBackFromChat = ::backFromChatFromUi,
                setSettingsDestination = { settingsDestination = it }, latestLocalizedContext = { latestLocalizedContext },
                onOpenSubagent = { target, reading -> vm.openNestedChat(target, reading) },
            )
            val skin = themeHost.engine.active
            val homeGatewayScope = normalizeHomePositionGatewayScope(
                runCatching { PocketHttp.knownGatewayId(vm.store, PocketHttp.activeEndpoint(vm.store)) }.getOrNull()
            )
            val homePositionMemory = rememberHomePositionMemory(homeGatewayScope)
            val starredDocStore = remember(activeHostId) { StarredDocumentStore(applicationContext) }
            val projectBoardController = remember(activeHostId, vm) {
                ProjectBoardController(
                    appContext = applicationContext,
                    store = vm.store,
                    scope = lifecycleScope,
                    fallbackGatewayIdProvider = {
                        runCatching { PocketHttp.knownGatewayId(vm.store, PocketHttp.activeEndpoint(vm.store)) }.getOrDefault("")
                    },
                    offlineDemoProvider = { vm.state.value.offlineDemoMode },
                )
            }
            LaunchedEffect(activeHostId, dir.connMeta.online, chrome.offlineDemoMode) {
                val scope = withContext(Dispatchers.IO) { resolveReaderGatewayScope(vm.store) }
                starredDocStore.bindScope(scope)
                projectBoardController.bindCurrentScopeFromCache()
                if (!chrome.offlineDemoMode && dir.connMeta.online) {
                    projectBoardController.refreshBoards(force = false)
                }
            }
            LaunchedEffect(projectBoardController, lifecycle) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    if (!vm.state.value.offlineDemoMode && vm.state.value.connMeta.online) {
                        projectBoardController.refreshBoards(force = false, minIntervalMs = 15_000L)
                    }
                    projectBoardController.uiState.collect { boardState ->
                        val stateNow = vm.state.value
                        if (stateNow.activeSession == null &&
                            !stateNow.offlineDemoMode &&
                            stateNow.connMeta.online &&
                            boardState.boards.isNotEmpty()
                        ) {
                            projectBoardController.prefetchPrimaryBoardIfEligible(
                                isUnmetered = isUnmeteredNetwork(applicationContext),
                            )
                        }
                    }
                }
            }
            var showHomeStarredDocsSheet by remember(activeHostId) { mutableStateOf(false) }
            var homeOpenedReaderRequest by remember(activeHostId) { mutableStateOf<ReaderSheetRequest?>(null) }
            fun openSessionByIdFromUi(targetSessionId: String): Boolean {
                val sid = targetSessionId.trim()
                if (sid.isEmpty()) return false
                val target = vm.findOrBuildSessionItem(sid)
                if (target == null) {
                    vm.showToast(latestLocalizedContext.getString(R.string.settings_toast_invalid_session_id, sid))
                    return false
                }
                showHomeStarredDocsSheet = false
                homeOpenedReaderRequest = null
                if (vm.state.value.activeSession?.id == target.id) {
                    return true
                }
                if (vm.state.value.activeSession != null) {
                    val reading = themeHost.continuity.let { c -> c.capture(); c.reading }
                    themeHost.continuity.openedReaderRequest.value = null
                    vm.openNestedChat(target, reading)
                } else {
                    openChatFromUi(target)
                }
                return true
            }
            ProvideAppLanguageLocals(localizedContext = localizedContext) {
            val baseDensity = LocalDensity.current
            val scaledDensity = remember(baseDensity.density, baseDensity.fontScale, displayPrefs.fontScale) {
                Density(
                    density = baseDensity.density,
                    fontScale = baseDensity.fontScale * displayPrefs.fontScale
                )
            }
            val uiSurfaceProvider = remember(skin.id, v3Catalog.revision) {
                BuiltInSkinsBootstrap.resolveProvider(skin.id)
            }
            val displayMetrics = resources.displayMetrics
            val performanceProfile = remember(
                displayPrefs.renderTier,
                displayPrefs.prewarmEnabled,
                displayPrefs.downsampledBackdropEnabled,
                uiSurfaceProvider.supportsLiveBackdrop,
                displayMetrics.widthPixels,
                displayMetrics.heightPixels,
                baseConfiguration.smallestScreenWidthDp,
                reduceMotion
            ) {
                PocketPerformanceHost.resolveProfile(
                    tier = displayPrefs.renderTier,
                    supportsLiveBackdrop = uiSurfaceProvider.supportsLiveBackdrop,
                    prewarmEnabled = displayPrefs.prewarmEnabled,
                    downsampledBackdropEnabled = displayPrefs.downsampledBackdropEnabled,
                    screenWidthPx = displayMetrics.widthPixels,
                    screenHeightPx = displayMetrics.heightPixels,
                    smallestScreenWidthDp = baseConfiguration.smallestScreenWidthDp,
                    reduceMotion = reduceMotion
                )
            }
            SideEffect { PocketPerformanceHost.publishProfile(performanceProfile) }
            val renderPolicy = performanceProfile.renderPolicy
            LaunchedEffect(renderPolicy.prefer60Hz) {
                runCatching {
                    val targetHz = if (renderPolicy.prefer60Hz) 60f else 0f
                    val attrs = window.attributes
                    @Suppress("DEPRECATION")
                    if (attrs.preferredRefreshRate != targetHz) {
                        attrs.preferredRefreshRate = targetHz
                        window.attributes = attrs
                    }
                }
            }
            val activeV3Theme = remember(v3Catalog, skin.id) {
                v3Catalog.themeCatalog.resolveActive(V3CatalogRuntime.rawThemeId(skin.id))
            }
            val uiSkinTokens = remember(
                uiSurfaceProvider,
                chrome.nightMode,
                chrome.themePalette,
                v3Catalog.revision,
                glassLiveRevision,
            ) {
                uiSurfaceProvider.resolveTokens(chrome.nightMode, chrome.themePalette)
            }
            val perfCaptureEnabled by PerformanceDiagnosticsRecorder.captureEnabledFlow.collectAsStateWithLifecycle()
            val frameMonitor = remember(displayPrefs.showFpsOverlay || perfCaptureEnabled) {
                if (displayPrefs.showFpsOverlay || perfCaptureEnabled) PocketFrameMonitor() else null
            }
            frameMonitor?.overlayVisible = displayPrefs.showFpsOverlay
            LaunchedEffect(perfCaptureEnabled, skin.id, renderPolicy.tier, baseConfiguration, showSettings) {
                if (!perfCaptureEnabled) return@LaunchedEffect
                val form = when {
                    baseConfiguration.smallestScreenWidthDp >= 600 -> "tablet"
                    baseConfiguration.screenWidthDp >= 600 -> "foldable"
                    else -> "phone"
                }
                val chatScene = vm.chatStreamSlice.map { stream ->
                    performanceContentBucket(stream.mapData.turns) to if (stream.activeSession != null) "chat" else "home"
                }.distinctUntilChanged()
                combine(PerformancePaneObservation.owner, chatScene) { owner, (size, route) ->
                    val hz = runCatching {
                        @Suppress("DEPRECATION")
                        windowManager.defaultDisplay.refreshRate.toInt().coerceIn(30, 240)
                    }.getOrDefault(60)
                    PerformanceSceneSpec(
                        form = form,
                        skin = skin.id,
                        renderTier = renderPolicy.tier.wireValue,
                        refreshRateHz = hz,
                        contentSizeBucket = size,
                        paneCount = if (owner == null) 1 else 2,
                        route = route,
                        windowWidthDp = baseConfiguration.screenWidthDp,
                        windowHeightDp = baseConfiguration.screenHeightDp,
                        overlay = if (showSettings) "settings" else null,
                    )
                }.distinctUntilChanged().collect { scene -> PerformanceDiagnosticsRecorder.updateScene(scene) }
            }
            val uiRenderPolicy = remember(performanceProfile, reduceMotion) {
                performanceProfile.toUiRenderPolicy(reduceMotion = reduceMotion)
            }
            val skinDiagnosticHook = remember {
                UiSkinDiagnosticHook { component -> if (TRACE_GLASS) GlassProbe.hit(component) }
            }
            val forceReconnect = remember(vm) {
                {
                    vm.forceReconnectAndRefresh()
                    lifecycleScope.launch {
                        V3CatalogRuntime.refreshFromGateway(applicationContext, vm.store)
                    }
                    Unit
                }
            }
            val reconnecting by vm.reconnecting.collectAsState()
            CompositionLocalProvider(
                LocalV3DynamicCatalog provides v3Catalog,
                LocalGlassLiveRevision provides glassLiveRevision,
                LocalMaterialThemeV3 provides activeV3Theme,
                LocalPerformanceCaptureEnabled provides perfCaptureEnabled,
                LocalPocketFrameMonitor provides frameMonitor,
                LocalDecorativeClock provides rememberPocketDecorativeClock(),
                LocalDensity provides scaledDensity,
                LocalAppScaledDensity provides scaledDensity,
                LocalPocketPerformanceProfile provides performanceProfile,
                LocalRenderPolicy provides renderPolicy,
                LocalGlassRenderMode provides renderPolicy.glassRenderMode,
                LocalUiRenderPolicy provides uiRenderPolicy,
                LocalUiSurfaceProvider provides uiSurfaceProvider,
                LocalUiSkinTokens provides uiSkinTokens,
                LocalUiDialogHost provides AppUiDialogHost,
                LocalUiSkinDiagnosticHook provides skinDiagnosticHook,
                LocalUiWidgetSlots provides UiWidgetSlotOverrides.Empty,
                LocalFastScrollerSide provides resolveFastScrollerSide(chrome.edgeHandleLeft),
                LocalForceReconnect provides forceReconnect,
                LocalReconnectInProgress provides reconnecting,
                LocalPocketExtensionHost provides vm.extensionHost,
            ) {
            ObservePocketFrameMetrics(window)
            Box(modifier = Modifier.fillMaxSize()) {
            ThemeMount(
                skin = skin,
                recoveryGeneration = themeHost.recoveryGeneration,
                onMounted = { themeHost.engine.mounted(skin) },
                onFailure = { error ->
                    themeHost.handleMountFailure(error)
                }
            ) {
                val workbenchPolicy = remember(renderPolicy, showSettings) {
                    if (showSettings) renderPolicy.copy(allowDecorativeAnimations = false) else renderPolicy
                }
                val workbenchProfile = remember(performanceProfile, workbenchPolicy) {
                    if (workbenchPolicy == performanceProfile.renderPolicy) performanceProfile
                    else performanceProfile.copy(renderPolicy = workbenchPolicy)
                }
                val uiWorkbenchPolicy = remember(workbenchProfile, reduceMotion) {
                    workbenchProfile.toUiRenderPolicy(reduceMotion = reduceMotion)
                }
                CompositionLocalProvider(
                    LocalPocketPerformanceProfile provides workbenchProfile,
                    LocalRenderPolicy provides workbenchPolicy,
                    LocalUiRenderPolicy provides uiWorkbenchPolicy,
                    LocalReadingSurface provides (activeSessionId != null),
                    LocalPlatformDescriptors provides dir.platformDescriptors,
                ) {
                    AgentPocketTheme(nightMode = chrome.nightMode, palette = chrome.themePalette) {
                        CompositionLocalProvider(
                            LocalParentSubagentSignal provides (activeSession?.let { active ->
                                ParentSubagentSignal(active.id, active.activeSubagentCount, active.subagentCount)
                            } ?: ParentSubagentSignal()),
                            LocalHomePositionMemory provides homePositionMemory,
                            LocalFullscreenModeController provides fullscreenModeController,
                            LocalSessionNavigationController provides remember(
                                activeMeta.sessionBackStackDepth,
                                activeSession?.id,
                                activeSession?.displayTitle,
                                activeSession?.projectId,
                            ) {
                                SessionNavigationController(
                                    backStackDepth = activeMeta.sessionBackStackDepth,
                                    onBackToHome = ::leaveChatFromUi,
                                    onOpenSessionById = ::openSessionByIdFromUi,
                                    activeSessionId = activeSession?.id,
                                    activeSessionTitle = activeSession?.displayTitle?.takeIf { it.isNotBlank() }
                                        ?: activeSession?.id.orEmpty(),
                                    activeProjectKey = activeSession?.projectId.orEmpty(),
                                )
                            },
                            LocalStarredDocumentHost provides remember(starredDocStore, activeSessionId, dir.sessions) {
                                StarredDocumentHost(
                                    store = starredDocStore,
                                    onOpenDocument = { req ->
                                        showHomeStarredDocsSheet = false
                                        if (vm.state.value.activeSession != null) {
                                            themeHost.continuity.openedReaderRequest.value = req
                                        } else {
                                            homeOpenedReaderRequest = req
                                        }
                                    },
                                    onJumpToSession = ::openSessionByIdFromUi,
                                    onOpenStarredSheet = { showHomeStarredDocsSheet = true },
                                    sessionTitleResolver = { sid ->
                                        dir.sessions.firstOrNull { it.id == sid }?.displayTitle?.takeIf { it.isNotBlank() }
                                            ?: vm.state.value.platformSessionsByAgent.values.asSequence().flatten()
                                                .firstOrNull { it.id == sid }?.displayTitle?.takeIf { it.isNotBlank() }
                                            ?: ""
                                    },
                                )
                            },
                            LocalProjectBoardHost provides remember(projectBoardController, vm, activeHostId) {
                                ProjectBoardHost(
                                    controller = projectBoardController,
                                    richMediaClient = vm.richMediaClient,
                                    onOpenBoard = { board ->
                                        val req = board.toReaderRequest()
                                        if (vm.state.value.activeSession != null) {
                                            themeHost.continuity.openedReaderRequest.value = req
                                        } else {
                                            homeOpenedReaderRequest = req
                                        }
                                    },
                                    resolveFeedbackTarget = { board ->
                                        val st = vm.state.value
                                        val localBindings = ProjectCoordinatorStore.readAll(vm.store)
                                        resolveProjectBoardFeedbackTarget(
                                            projectId = board.projectId,
                                            feedbackSessionId = board.feedbackSessionId,
                                            sourceSessionId = board.sourceSessionId,
                                            coordinators = st.projectHub.coordinators,
                                            sessions = st.sessions,
                                            localBindings = localBindings,
                                        )
                                    },
                                    onOpenFeedbackDraft = { board, target, fbCtx ->
                                        val snippet = formatBoardFeedbackDraft(fbCtx)
                                        val origin = HandoffOrigin(
                                            hubKey = "board:${board.boardId}",
                                            initialTab = HubPage.Overview.tabIndex,
                                            previousSessionId = vm.state.value.activeSession?.id,
                                        )
                                        val err = vm.prefillBoardFeedback(
                                            boardId = board.boardId,
                                            projectId = board.projectId,
                                            targetSessionId = target.sessionId,
                                            snippet = snippet,
                                            origin = origin,
                                        )
                                        if (err != null) {
                                            vm.showToast(err)
                                            false
                                        } else {
                                            homeOpenedReaderRequest = null
                                            themeHost.continuity.openedReaderRequest.value = null
                                            true
                                        }
                                    },
                                )
                            },
                            LocalReduceMotion provides reduceMotion,
                            LocalDeskPool provides hostPool.takeUnless { chrome.offlineDemoMode },
                        ) {
                            PocketAppRootCompositionLocals(
                                vm, chrome, dir, modals, activeSession, skin, hostHubController, themeHost.continuity, themeHost.resources,
                                appLanguageController, engineeringHubController,
                                openProjectHub = { tab, project -> hubNav.openProjectHub(tab, effectiveHubEnabled, project) },
                                onHandoffError = { overlays.handoffError = it }, onReopenHubOrigin = hubNav::reopenOrigin,
                            ) {
                                PocketAppMainStage(
                                    ctx, vm, extensionOverlayOpen, activeSessionId, skin, themeHost, overlays, homeState,
                                    notificationsReady = liveSyncHost.reminders && liveSyncHost.canNotify,
                                    showSettings = { showSettings }, onWindowBgChanged = window.decorView::setBackgroundColor,
                                    onRestartForHost = ::restartForHost, onOpenSession = ::openChatFromUi,
                                    onLeaveChat = ::leaveChatFromUi, chatRouteProbe = chatRouteProbe, settingsProbe = settingsProbe,
                                ) {
                                    PocketAppDialogsHost(
                                        vm, extensionOverlayOpen, skin, themeHost.continuity, overlays, hostHubController,
                                        activeRunningCount, pendingCardsCount, pendingPairingUri,
                                        onSetPendingPairingUri = { pendingPairingUri = it }, onCloseSettings = { changeSettings(false) },
                                        onRestartForHost = ::restartForHost, latestLocalizedContext = { latestLocalizedContext },
                                        onOpenHeatmapSession = { target, reading -> vm.openNestedChat(target, reading) },
                                    )
                                    if (effectiveHubEnabled && (hubNav.projectHubTab != null || retainedVisits.value.isNotEmpty())) {
                                        ProjectHubKeepAliveLeaf(
                                            vm = vm,
                                            hubNav = hubNav,
                                            retainedVisits = retainedVisits,
                                            hubOverviewCache = hubOverviewCache,
                                            overlays = overlays,
                                            continuity = themeHost.continuity,
                                            latestLocalizedContext = { latestLocalizedContext },
                                        )
                                    }
                                    if (showHomeStarredDocsSheet) {
                                        StarredDocumentsModalSheet(
                                            activeSessionId = activeSessionId,
                                            onOpenDoc = { req ->
                                                showHomeStarredDocsSheet = false
                                                if (vm.state.value.activeSession != null) {
                                                    themeHost.continuity.openedReaderRequest.value = req
                                                } else {
                                                    homeOpenedReaderRequest = req
                                                }
                                            },
                                            onJumpToSession = { sid ->
                                                showHomeStarredDocsSheet = false
                                                openSessionByIdFromUi(sid)
                                            },
                                            onDismiss = { showHomeStarredDocsSheet = false },
                                            onToast = vm::showToast,
                                        )
                                    }
                                    homeOpenedReaderRequest?.let { req ->
                                        FileAndDiffReaderSheet(
                                            request = req,
                                            paper = !uiSkinTokens.capabilities.floatingChrome,
                                            night = chrome.nightMode,
                                            palette = chrome.themePalette,
                                            onToast = vm::showToast,
                                            onDismiss = { homeOpenedReaderRequest = null },
                                            dockInChat = false,
                                            onSwitchRequest = { next -> homeOpenedReaderRequest = next },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (showSettings) {
                val settingsScroll = rememberScrollState()
                val liveSyncController = remember(
                    liveSyncHost.backgroundLiveSync, liveSyncHost.liveSyncPrimarySec,
                    liveSyncHost.liveSyncSecondarySec, liveSyncHost.batteryUnrestricted, liveSyncHost.canNotify
                ) { liveSyncHost.buildController() }
                CompositionLocalProvider(LocalFullscreenModeController provides fullscreenModeController) {
                    PocketSettingsOverlayHost(
                        vm, skin, themeHost.engine, reduceMotion,
                        appLanguageController, engineeringHubController, liveSyncController,
                        liveSyncHost.reminders, liveSyncHost.canNotify,
                        settingsDestination = settingsDestination, scrollState = settingsScroll, embedded = true,
                        onNavigate = { settingsDestination = it },
                        onPair = { raw -> overlays.showConnection = false; changeSettings(false); pendingPairingUri = raw },
                        onDismiss = { showSettings = false },
                        settingsProbe = settingsProbe,
                        onDismissStarted = { settingsProbe.begin("settings_close", false) },
                        dispatch = themeHost.dispatch,
                    )
                }
            }
            PocketQrScannerOverlayHost(
                visible = overlays.showQrScanner,
                onScannedPairingUri = { rawUri -> overlays.showQrScanner = false; changeSettings(false); pendingPairingUri = rawUri },
                onFallbackPaste = { overlays.showQrScanner = false; pendingPairingUri = "" },
                onDismiss = { overlays.showQrScanner = false }
            )
            if (overlays.showAntigravityPermissionsSheet) {
                PocketAntigravityPermissionsHost(
                    chrome.nightMode, chrome.themePalette, appLanguageController, engineeringHubController, fullscreenModeController
                ) {
                    RenderPermissionsPanelPlugin(
                        binding = PermissionsPanelBinding(
                            night = chrome.nightMode,
                            palette = chrome.themePalette,
                            onPermissionsUpdated = { handleAntigravityPermissionsUpdated(vm, vm.state.value) },
                            onToast = vm::showToast,
                            onDismiss = { overlays.showAntigravityPermissionsSheet = false },
                        ),
                        gatewayId = vm.store.hostId.ifBlank { "default" },
                    )
                }
            }
            FpsMonitorOverlay(
                visible = displayPrefs.showFpsOverlay,
                night = chrome.nightMode,
                paper = skin.paper,
                modifier = Modifier.align(Alignment.TopCenter)
            )
            }
            }
            }
            }
        }
    }

    private fun restartForHost() {
        hostPool.syncAfterExternalHostChange()
    }

    override fun onResume() {
        PocketLiveSync.stop(applicationContext)
        PocketHttp.markForegroundResumed()
        hostPool.setAppForeground(true)
        super.onResume()
        window.applyFullscreenStatusBar(fullscreenImmersiveEnabled)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && fullscreenImmersiveEnabled) window.applyFullscreenStatusBar(true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receiveNotification(intent)
        receivePairingIntent(intent)
    }

    private fun receiveNotification(intent: Intent?) {
        if (intent?.action == "com.lumi.agentpocket.TASK_COMPLETED") {
            val hostId = intent.getStringExtra("pairedHostId") ?: HostIndex.DEFAULT
            if (hostId != hostPool.activeHostId.value) {
                if (!hostPool.switchHost(hostId)) return
            }
            sessionFromNotification = intent.getStringExtra(TaskNotifications.SESSION_EXTRA)?.takeIf { it.isNotBlank() }
        }
    }

    private fun receivePairingIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val raw = intent.dataString?.trim().orEmpty()
        if (isAgentPocketPairingUri(raw)) pendingPairingUri = raw
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when (resolveMemoryTrimAction(level)) {
            MemoryTrimAction.TRIM_HALF -> {
                PocketPerformanceHost.trimMarkdownCachesToHalf()
                runCatching { PocketAttachmentClient.trimBitmapCache(false) }
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.CREATED)) {
                    runCatching { hostPool.trimMemory(evictAll = false) }
                }
            }
            MemoryTrimAction.EVICT_ALL -> {
                PocketPerformanceHost.clearMarkdownCaches()
                runCatching { PocketAttachmentClient.trimBitmapCache(true) }
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.CREATED)) {
                    runCatching { hostPool.trimMemory(evictAll = true) }
                }
            }
            MemoryTrimAction.NONE -> Unit
        }
    }

    override fun onStop() {
        if (!isChangingConfigurations) maybeStartBackgroundLiveSync(this, vm)
        hostPool.setAppForeground(false)
        super.onStop()
    }
}

private fun isUnmeteredNetwork(context: Context): Boolean = runCatching {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
    val active = cm.activeNetwork ?: return false
    val caps = cm.getNetworkCapabilities(active) ?: return false
    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
}.getOrDefault(false)
