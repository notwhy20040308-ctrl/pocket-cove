package com.lumi.agentpocket

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.theme.AppLanguage
import com.lumi.agentpocket.core.theme.AppLanguageStore
import com.lumi.agentpocket.core.theme.EngineeringHubController
import com.lumi.agentpocket.core.theme.FullscreenModeController
import com.lumi.agentpocket.core.theme.FullscreenModeStore
import com.lumi.agentpocket.core.theme.LocalEngineeringHubController
import com.lumi.agentpocket.core.theme.LocalFullscreenModeController
import com.lumi.agentpocket.core.theme.LocalSessionNavigationController
import com.lumi.agentpocket.core.theme.ProvideAppLanguageLocals
import com.lumi.agentpocket.core.theme.SessionNavigationController
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class AppLanguageController(
    val current: AppLanguage = AppLanguage.SYSTEM,
    val onSelect: (AppLanguage) -> Unit = {}
)

internal val LocalAppLanguageController = compositionLocalOf { AppLanguageController() }

@Composable
private fun WorkspacePollingEffects(
    vm: AgentPocketViewModel,
    state: AgentPocketUiState,
    lifecycle: Lifecycle,
    availabilityChecked: Boolean,
    hubVisible: () -> Boolean,
    currentOpenNonce: () -> Int,
) {
    val workbenchVisible = state.activeSession == null
    val showProjectHub = hubVisible()
    val hubOpenNonce = currentOpenNonce()
    val hubOpenLatest by rememberUpdatedState(showProjectHub)
    val homeDirectoryPollActive = AdaptivePollingPolicy.shouldPollHomeDirectory(
        workbenchVisible = workbenchVisible,
        projectHubOpen = showProjectHub
    )
    LaunchedEffect(lifecycle, workbenchVisible, state.releaseChannel) {
        if (workbenchVisible) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var unchangedStreak = 0
            val initialChanged = vm.checkUiConfigForHome(source = "home_enter")
            unchangedStreak = if (initialChanged) 0 else 1
            while (true) {
                delay(UiReleaseManager.nextHomeCheckBackoffMs(unchangedStreak))
                if (!hubOpenLatest) {
                    val changed = vm.checkUiConfigForHome(source = "home_backoff")
                    unchangedStreak = if (changed) 0 else (unchangedStreak + 1)
                }
            }
        }
    }
    LaunchedEffect(lifecycle, homeDirectoryPollActive) {
        if (homeDirectoryPollActive) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // Refresh immediately when returning to Home or resuming; pause while Engineering Hub is open.
            vm.refreshSessionsAndTimeline()
            var lastFingerprint = AdaptivePollingPolicy.directoryFingerprint(vm.state.value.sessions)
            var unchangedStreak = 0
            while (true) {
                val liveSessions = vm.state.value.sessions
                val activeNow = AdaptivePollingPolicy.hasActiveSession(liveSessions)
                val pollMs = AdaptivePollingPolicy.nextHomeDirectoryDelayMs(
                    workbenchVisible = true,
                    projectHubOpen = false,
                    hasActiveSession = activeNow,
                    consecutiveUnchangedPolls = unchangedStreak
                ) ?: break
                val changedDuringWait = withTimeoutOrNull(pollMs) {
                    vm.state.first { nextState ->
                        AdaptivePollingPolicy.directoryFingerprint(nextState.sessions) != lastFingerprint
                    }
                }
                if (changedDuringWait != null) {
                    lastFingerprint = AdaptivePollingPolicy.directoryFingerprint(changedDuringWait.sessions)
                    unchangedStreak = 0
                    continue
                }
                vm.refreshWorkbenchStatus()
                val currentFingerprint = AdaptivePollingPolicy.directoryFingerprint(vm.state.value.sessions)
                unchangedStreak = AdaptivePollingPolicy.nextUnchangedStreak(
                    previousFingerprint = lastFingerprint,
                    currentFingerprint = currentFingerprint,
                    currentStreak = unchangedStreak
                )
                lastFingerprint = currentFingerprint
            }
        }
    }
    LaunchedEffect(lifecycle, showProjectHub, hubOpenNonce, state.releaseChannel) {
        if (showProjectHub) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            delay(320L)
            val hub = vm.state.value.projectHub
            vm.refreshProjectHub(
                silent = hub.issues.isNotEmpty() || hub.ideas.isNotEmpty() ||
                    hub.missions.isNotEmpty() || hub.batches.isNotEmpty()
            )
            var hubUiUnchangedStreak = 0
            val initialChanged = vm.checkUiConfigForHome(source = "hub_enter")
            hubUiUnchangedStreak = if (initialChanged) 0 else 1
            var elapsedSinceUiCheckMs = 0L
            while (true) {
                val hubDelayMs = AdaptivePollingPolicy.nextEngineeringHubDelayMs()
                delay(hubDelayMs)
                vm.refreshProjectHub(silent = true)
                elapsedSinceUiCheckMs += hubDelayMs
                if (elapsedSinceUiCheckMs >= UiReleaseManager.nextHomeCheckBackoffMs(hubUiUnchangedStreak)) {
                    elapsedSinceUiCheckMs = 0L
                    val changed = vm.checkUiConfigForHome(source = "hub_poll")
                    hubUiUnchangedStreak = if (changed) 0 else (hubUiUnchangedStreak + 1)
                }
            }
        }
    }
    val activeSessionId = state.activeSession?.id
    LaunchedEffect(lifecycle, activeSessionId, state.releaseChannel) {
        if (!activeSessionId.isNullOrBlank()) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            vm.checkUiConfigForHome(source = "chat_enter")
        }
    }
    val homeBacklogPollActive = homeDirectoryPollActive && availabilityChecked
    LaunchedEffect(lifecycle, homeBacklogPollActive) {
        if (homeBacklogPollActive) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(18_000L)
                vm.refreshProjectHubIfStale(minIntervalMs = 15_000L, silent = true)
            }
        }
    }
}

class MainActivity : ComponentActivity() {
    private val vm: AgentPocketViewModel by viewModels()
    private var sessionFromNotification by mutableStateOf<String?>(null)
    private var pendingPairingUri by mutableStateOf<String?>(null)
    private var fullscreenImmersiveEnabled by mutableStateOf(FullscreenModeStore.DEFAULT_ENABLED)

    private fun applyFullscreenStatusBar(enabled: Boolean) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (enabled) {
            controller.hide(WindowInsetsCompat.Type.statusBars())
        } else {
            controller.show(WindowInsetsCompat.Type.statusBars())
        }
    }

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
        receiveNotification(intent)
        receivePairingIntent(intent)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        fullscreenImmersiveEnabled = FullscreenModeStore.load(this)
        applyFullscreenStatusBar(fullscreenImmersiveEnabled)
        setContent {
            val state = vm.state.collectAsStateWithLifecycle().value
            val themeDocument = vm.themeDocument.collectAsStateWithLifecycle().value
            val ctx = LocalContext.current
            val baseConfiguration = LocalConfiguration.current
            remember { AppLanguageStore.initialize(this@MainActivity) }
            val currentAppLanguage by AppLanguageStore.languageFlow.collectAsStateWithLifecycle()
            val localizedContext = remember(currentAppLanguage, baseConfiguration) {
                AppLanguageStore.createLocalizedContext(this@MainActivity, currentAppLanguage)
            }
            val latestLocalizedContext by rememberUpdatedState(localizedContext)
            val selectAppLanguage: (AppLanguage) -> Unit = { lang ->
                if (lang != currentAppLanguage) {
                    AppLanguageStore.selectLanguage(this@MainActivity, lang)
                }
            }
            val appLanguageController = remember(currentAppLanguage) {
                AppLanguageController(current = currentAppLanguage, onSelect = selectAppLanguage)
            }
            val lifecycleOwner = LocalLifecycleOwner.current
            var reduceMotion by remember {
                mutableStateOf(
                    isSystemReduceMotionEnabled(
                        runCatching {
                            Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
                        }.getOrDefault(1f)
                    )
                )
            }
            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        AppLanguageStore.refreshFromPlatform(this@MainActivity)
                        applyFullscreenStatusBar(fullscreenImmersiveEnabled)
                        reduceMotion = isSystemReduceMotionEnabled(
                            runCatching {
                                Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
                            }.getOrDefault(1f)
                        )
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }
            LaunchedEffect(fullscreenImmersiveEnabled) {
                applyFullscreenStatusBar(fullscreenImmersiveEnabled)
            }
            val toggleFullscreenMode: (Boolean) -> Unit = { enabled ->
                if (enabled != fullscreenImmersiveEnabled) {
                    FullscreenModeStore.save(this@MainActivity, enabled)
                    fullscreenImmersiveEnabled = enabled
                    applyFullscreenStatusBar(enabled)
                }
            }
            val fullscreenModeController = remember(fullscreenImmersiveEnabled) {
                FullscreenModeController(
                    enabled = fullscreenImmersiveEnabled,
                    onToggle = toggleFullscreenMode
                )
            }
            var showTelemetry by remember { mutableStateOf(false) }
            var showDeviceHub by remember { mutableStateOf(false) }
            var pendingHostPairUri by remember { mutableStateOf<String?>(null) }
            var pairingNewHost by remember { mutableStateOf(false) }
            var showConnection by remember { mutableStateOf(false) }
            var showFixtures by remember { mutableStateOf(false) }
            var showAppUpdate by remember { mutableStateOf(false) }
            var showSettings by remember { mutableStateOf(false) }
            var showQrScanner by remember { mutableStateOf(false) }
            val hostIndex by vm.hostIndex.collectAsState()
            val pendingInteractionsState by vm.pendingInteractions.state.collectAsState()
            val pendingCardsCount = pendingInteractionsState.data.cards.size
            val activeRunningCount = remember(state.sessions, state.activeSession) {
                val fromList = state.sessions.count { it.status.lowercase() in TaskNotificationTracker.ACTIVE_STATES }
                if (fromList == 0 && state.activeSession?.status?.lowercase() in TaskNotificationTracker.ACTIVE_STATES) 1 else fromList
            }
            LaunchedEffect(state.connMeta.online, state.rttMs, activeRunningCount, pendingCardsCount, state.offlineDemoMode) {
                if (!state.offlineDemoMode) {
                    vm.syncActiveHostSummary(
                        online = state.connMeta.online,
                        rttMs = state.rttMs,
                        runningCount = activeRunningCount,
                        pendingCount = pendingCardsCount
                    )
                }
            }
            val switchToHost: (String) -> Unit = { targetId ->
                if (targetId != vm.store.hostId) {
                    val target = hostIndex.hosts.firstOrNull { it.hostId == targetId }
                    vm.leaveHost()
                    vm.hosts.select(targetId)
                    if (target != null) {
                        vm.showToast(latestLocalizedContext.getString(R.string.device_hub_switching, target.displayShortBadge(), target.displayTitle()))
                    }
                    restartForHost()
                }
            }
            val hostHubController = remember(hostIndex, vm) {
                HostHubController(
                    wired = true,
                    index = hostIndex,
                    onOpenDeviceHub = { showDeviceHub = true },
                    onQuickSwitchHost = {
                        hostIndex.nextHostAfterActive()?.let { next -> switchToHost(next.hostId) }
                    },
                    onSelectHost = switchToHost,
                    onUpdateIdentity = vm::updateHostIdentity,
                    onToggleLiveWatch = vm::setHostLiveWatch,
                    onUpdateSyncWindows = vm::updateHostSyncWindows,
                    onRemoveHost = { removeId ->
                        val activeRemoved = vm.removeHost(removeId)
                        if (activeRemoved) restartForHost()
                    },
                    onOpenScanPair = {
                        pairingNewHost = true
                        showQrScanner = true
                    },
                    onOpenDiagnostics = { showTelemetry = true },
                    onOpenConnectionSettings = { showConnection = true }
                )
            }
            var showAntigravityPermissionsSheet by remember { mutableStateOf(false) }
            var settingsDestination by rememberSaveable { mutableStateOf(SettingsDestination.Overview) }
            LaunchedEffect(showSettings) {
                if (showSettings) vm.refreshRichMediaCacheUsage()
                else settingsDestination = SettingsDestination.Overview
            }
            var showArchitecture by remember { mutableStateOf(false) }
            var heatmapSheet by remember { mutableStateOf<Pair<Boolean, String?>>(false to null) }
            var projectHubTab by rememberSaveable { mutableStateOf<Int?>(null) }
            var lastHubTab by rememberSaveable { mutableIntStateOf(0) }
            var hubOpenNonce by remember { mutableIntStateOf(0) }
            val availability by vm.engineeringHub.collectAsStateWithLifecycle()
            val engineeringHubEnabled = availability.visible
            LaunchedEffect(lifecycleOwner, showSettings, state.offlineDemoMode) {
                if (!state.offlineDemoMode) lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    while (true) {
                        vm.checkEngineeringHub()
                        delay(if (showSettings) 12_000L else 45_000L)
                    }
                }
            }
            val effectiveHubEnabled = engineeringHubEnabled || state.offlineDemoMode
            val hubOverviewCache = remember { HubOverviewCache() }
            val backlog = state.projectHub
            LaunchedEffect(effectiveHubEnabled, backlog.issues, backlog.ideas, backlog.batches, state.activeSession?.id, state.projects) {
                if (!effectiveHubEnabled) return@LaunchedEffect
                delay(650L)
                withContext(Dispatchers.Default) {
                    try {
                        ProjectCoordinatorStore.readAll(vm.store)
                        val snapshot = vm.state.value
                        val session = snapshot.activeSession
                        if (session == null) {
                            hubOverviewCache.resolve(null, snapshot.projectHub)
                        } else {
                            val project = IdeaPanelPreferences(vm.store).recentProjects(session.id).firstOrNull()
                                ?: ProjectCoordinatorStore.normalizeProjectKey(session.projectId)
                            hubOverviewCache.resolve(project, snapshot.hubForDrawerProject(project))
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        AppLogManager.log("hub", "Overview prewarm failed: ${failure.javaClass.simpleName}")
                    }
                }
            }
            val engineeringHubController = EngineeringHubController(
                enabled = effectiveHubEnabled,
                checked = state.offlineDemoMode || availability.checked,
                localLedger = !state.offlineDemoMode && availability.mode == "local",
                interactive = !state.offlineDemoMode && !availability.busy,
                subtitle = if (state.offlineDemoMode) R.string.hub_demo_status else availability.description,
                onToggle = vm::toggleEngineeringHub
            )
            LaunchedEffect(effectiveHubEnabled, availability.gatewayId) {
                if (!effectiveHubEnabled) projectHubTab = null
            }
            var hubKey by rememberSaveable { mutableStateOf("") }
            var hubProjects by rememberSaveable { mutableStateOf(hashMapOf<String, String>()) }
            fun openProjectHub(tab: Int, project: String? = null) {
                if (!effectiveHubEnabled) return
                val visit = java.util.UUID.randomUUID().toString()
                if (project != null) hubProjects = HashMap(hubProjects).apply { put(visit, project) }
                hubKey = visit
                lastHubTab = tab
                hubOpenNonce++
                projectHubTab = tab
            }
            var handoffError by remember { mutableStateOf<String?>(null) }
            val handoffVisits = remember(state.handoffDrafts) {
                state.handoffDrafts.values.mapTo(mutableSetOf()) { it.origin.hubKey }
            }
            val retainedVisits = remember(handoffVisits) {
                derivedStateOf { if (projectHubTab == null) handoffVisits else handoffVisits + hubKey }
            }
            LaunchedEffect(retainedVisits) {
                snapshotFlow { retainedVisits.value }.collect { retained ->
                    if (hubProjects.keys.any { it !in retained }) {
                        hubProjects = HashMap(hubProjects.filterKeys { it in retained })
                    }
                }
            }
            var createSessionPlatform by remember { mutableStateOf<String?>(null) }
            var archiveTarget by remember { mutableStateOf<PocketModels.SessionItem?>(null) }
            var reminders by remember { mutableStateOf(TaskNotifications.enabled(vm.store)) }
            var canNotify by remember { mutableStateOf(TaskNotifications.allowed(ctx)) }
            var backgroundLiveSync by remember { mutableStateOf(PocketLiveSync.enabled(vm.store)) }
            var liveSyncPrimarySec by remember { mutableIntStateOf(PocketLiveSync.primaryIntervalSec(vm.store)) }
            var liveSyncSecondarySec by remember { mutableIntStateOf(PocketLiveSync.secondaryIntervalSec(vm.store)) }
            var batteryUnrestricted by remember { mutableStateOf(PocketLiveSync.isBatteryOptimizationIgnored(ctx)) }
            var persistedHomeTab by remember {
                mutableIntStateOf(
                    HomeSessionsTab.fromIndex(
                        vm.store.get("home_session_deck_tab_index", "").trim().toIntOrNull()
                            ?: HomeSessionsTab.DEFAULT_INDEX
                    ).pageIndex
                )
            }
            val homeState = rememberSaveableStateHolder()
            val lifecycle = LocalLifecycleOwner.current.lifecycle
            fun changeReminders(enabled: Boolean) {
                TaskNotifications.setEnabled(ctx, vm.store, enabled)
                reminders = enabled
                canNotify = TaskNotifications.allowed(ctx)
            }
            fun openSystemNotifications() {
                startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
            }
            val requestNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                canNotify = TaskNotifications.allowed(ctx)
                if (granted && canNotify) changeReminders(true)
            }
            val backgroundLiveSyncController = remember(backgroundLiveSync, liveSyncPrimarySec, liveSyncSecondarySec, batteryUnrestricted, canNotify) {
                BackgroundLiveSyncController(
                    enabled = backgroundLiveSync,
                    batteryUnrestricted = batteryUnrestricted,
                    primaryIntervalSec = liveSyncPrimarySec,
                    secondaryIntervalSec = liveSyncSecondarySec,
                    onToggle = { enabled ->
                        if (enabled && !TaskNotifications.allowed(ctx)) {
                            if (Build.VERSION.SDK_INT >= 33 &&
                                ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
                            ) {
                                requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                openSystemNotifications()
                            }
                        }
                        PocketLiveSync.setEnabled(ctx, vm.store, enabled)
                        backgroundLiveSync = enabled
                    },
                    onSelectPrimaryInterval = { sec ->
                        PocketLiveSync.setPrimaryIntervalSec(vm.store, sec)
                        liveSyncPrimarySec = PocketLiveSync.primaryIntervalSec(vm.store)
                    },
                    onSelectSecondaryInterval = { sec ->
                        PocketLiveSync.setSecondaryIntervalSec(vm.store, sec)
                        liveSyncSecondarySec = PocketLiveSync.secondaryIntervalSec(vm.store)
                    },
                    onRequestBatteryUnrestricted = {
                        PocketLiveSync.openBatteryOptimizationSettings(ctx)
                    }
                )
            }
            val homeSessionsTabController = remember(persistedHomeTab) {
                HomeSessionsTabController(
                    selectedTabIndex = persistedHomeTab,
                    onSelectTab = { idx ->
                        val clamped = HomeSessionsTab.fromIndex(idx).pageIndex
                        if (persistedHomeTab != clamped) persistedHomeTab = clamped
                        vm.store.put("home_session_deck_tab_index", clamped.toString())
                    }
                )
            }
            DisposableEffect(lifecycle) {
                var pendingNetworkRecovery = false
                var lastStoppedAtMs = 0L
                val observer = LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_START -> {
                            TaskNotifications.appInForeground = true
                            AppLogManager.onForeground()
                            AppLogManager.log("lifecycle", "ON_START")
                        }
                        Lifecycle.Event.ON_STOP -> {
                            TaskNotifications.appInForeground = false
                            lastStoppedAtMs = SystemClock.elapsedRealtime()
                            AppLogManager.onBackground()
                            AppLogManager.log("lifecycle", "ON_STOP")
                            vm.cancelUiConfigMountAttempt()
                        }
                        Lifecycle.Event.ON_RESUME -> {
                            TaskNotifications.appInForeground = true
                            AppLogManager.onForeground()
                            AppLogManager.log("lifecycle", "ON_RESUME")
                            canNotify = TaskNotifications.allowed(ctx)
                            backgroundLiveSync = PocketLiveSync.enabled(vm.store)
                            batteryUnrestricted = PocketLiveSync.isBatteryOptimizationIgnored(ctx)
                            TaskNotifications.reconcileJob(ctx, vm.store)
                            val recovered = pendingNetworkRecovery
                            pendingNetworkRecovery = false
                            val bgDurationMs = if (lastStoppedAtMs > 0L) {
                                (SystemClock.elapsedRealtime() - lastStoppedAtMs).coerceAtLeast(0L)
                            } else 0L
                            lastStoppedAtMs = 0L
                            val longBackgroundResume = bgDurationMs >= LONG_BACKGROUND_RECOVER_MS
                            vm.preferFasterConnection(
                                networkRecovered = recovered,
                                fromForegroundResume = longBackgroundResume,
                            )
                            vm.fetchUiConfig(source = "resume")
                        }
                        Lifecycle.Event.ON_PAUSE -> {
                            AppLogManager.onBackground()
                            AppLogManager.log("lifecycle", "ON_PAUSE")
                        }
                        else -> Unit
                    }
                }
                val connectivity = ctx.getSystemService(ConnectivityManager::class.java)
                val initialNetwork = connectivity?.activeNetwork
                val initialCaps = initialNetwork?.let { runCatching { connectivity.getNetworkCapabilities(it) }.getOrNull() }
                val networkObserver = object : ConnectivityManager.NetworkCallback() {
                    private var available = initialNetwork
                    private var transportMask: Int = computeNetworkTransportMask(initialCaps)

                    private fun notifyNetworkChanged() {
                        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                            vm.preferFasterConnection(networkRecovered = true)
                        } else {
                            pendingNetworkRecovery = true
                        }
                    }

                    override fun onAvailable(network: Network) {
                        val nextMask = runCatching {
                            computeNetworkTransportMask(connectivity?.getNetworkCapabilities(network))
                        }.getOrDefault(transportMask)
                        if (available != network || (nextMask != 0 && nextMask != transportMask)) {
                            available = network
                            if (nextMask != 0) transportMask = nextMask
                            notifyNetworkChanged()
                        }
                    }

                    override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                        val nextMask = computeNetworkTransportMask(networkCapabilities)
                        if (available != network || nextMask != transportMask) {
                            available = network
                            transportMask = nextMask
                            notifyNetworkChanged()
                        }
                    }

                    override fun onLost(network: Network) {
                        if (available == network) {
                            available = null
                            transportMask = 0
                        }
                        pendingNetworkRecovery = true
                    }
                }
                val observingNetwork = runCatching {
                    connectivity?.registerDefaultNetworkCallback(networkObserver)
                    connectivity != null
                }.getOrDefault(false)
                lifecycle.addObserver(observer)
                onDispose {
                    lifecycle.removeObserver(observer)
                    if (observingNetwork) connectivity?.unregisterNetworkCallback(networkObserver)
                }
            }
            LaunchedEffect(lifecycle, reminders, canNotify) {
                if (reminders && canNotify) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    while (true) {
                        withContext(Dispatchers.IO) { TaskNotifications.poll(ctx.applicationContext, vm.store) }
                        delay(25_000L)
                    }
                }
            }
            LaunchedEffect(sessionFromNotification, state.sessions) {
                val target = sessionFromNotification ?: return@LaunchedEffect
                vm.findOrBuildSessionItem(target)?.let {
                    sessionFromNotification = null
                    if (state.activeSession?.id != it.id) vm.openChat(it)
                }
            }
            WorkspacePollingEffects(
                vm = vm,
                state = state,
                lifecycle = lifecycle,
                availabilityChecked = availability.checked,
                hubVisible = { projectHubTab != null },
                currentOpenNonce = { hubOpenNonce },
            )

            LaunchedEffect(state.nightMode) {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !state.nightMode
                    isAppearanceLightNavigationBars = !state.nightMode
                }
            }

            LaunchedEffect(state.landscapeMap, state.activeSession) {
                requestedOrientation = if (state.activeSession != null && state.landscapeMap) {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
            }

            LaunchedEffect(state.toastMessage) {
                state.toastMessage?.let {
                    Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show()
                    vm.consumeToast()
                }
            }

            BackHandler(enabled = state.activeSession != null) {
                when {
                    state.activeSession != null -> vm.closeChat()
                }
            }

            val engine = remember { NativeThemeEngine() }
            val skin = engine.active
            val continuity = remember(state.activeSession?.id, state.chatOpenNonce) {
                ChatContinuity().apply { reading = vm.takeReferenceReading(state.activeSession?.id) }
            }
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
                    showSettings = snapshot.route.settingsOpen
                }
            }
            fun selectSkin(skinId: String) {
                val targetId = normalizeSkinPreference(skinId, null)
                if (engine.active.id == targetId) return
                val missing = engine.select(targetId) {
                    continuity.handoff(vm.state.value, showSettings)
                }
                if (missing.isEmpty()) {
                    restoreHandoff()
                    vm.setActiveSkin(engine.active.id)
                } else vm.showToast(latestLocalizedContext.getString(R.string.settings_toast_theme_missing, missing.joinToString()))
            }
            LaunchedEffect(state.activeSkinId) {
                if (state.activeSkinId != engine.active.id) selectSkin(state.activeSkinId)
            }
            val resources = remember(state.activeSession?.id) {
                state.activeSession?.let { SessionChatResources(ctx, vm.store, it.id, it.agent, vm.richMediaClient) }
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
                        if (intent.open) vm.refreshChatPin()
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
                    is ControllerIntent -> return commands.dispatch(intent)
                    PocketIntent.OpenTelemetry -> {
                        showTelemetry = true
                    }
                    PocketIntent.OpenSettings -> {
                        showSettings = true
                    }
                    PocketIntent.OpenAppUpdate -> {
                        showAppUpdate = true
                    }
                    is PocketIntent.OpenProcess -> continuity.processTurn.value = intent.id
                    PocketIntent.CloseProcess -> continuity.processTurn.value = null
                    is PocketIntent.OpenSubagentSession -> resources?.child(intent.id)?.let { target ->
                        continuity.capture()
                        vm.openNestedChat(target, continuity.reading)
                    }
                    PocketIntent.OpenUpdate -> {
                        showAppUpdate = true
                    }
                    is PocketIntent.OpenCreateSession -> {
                        vm.refreshWorkspaces()
                        createSessionPlatform = intent.platform
                    }
                    is PocketIntent.RequestArchiveSession -> archiveTarget = vm.findSessionItem(intent.id)
                    is PocketIntent.OpenUsageHeatmap -> heatmapSheet = true to intent.agent
                    is PocketIntent.OpenProjectHub -> openProjectHub(intent.tab)
                    PocketIntent.OpenArchitecture -> {
                        showArchitecture = true
                        vm.refreshArchitecture(forceRefresh = false)
                    }
                    PocketIntent.OpenAntigravityPermissions -> {
                        showAntigravityPermissionsSheet = true
                    }
                    PocketIntent.ToggleNotifications -> {
                        if (reminders && canNotify) {
                            showSettings = true
                        } else if (!canNotify) {
                            if (Build.VERSION.SDK_INT >= 33 &&
                                ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
                            ) {
                                requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                openSystemNotifications()
                            }
                        } else {
                            changeReminders(true)
                            vm.showToast(latestLocalizedContext.getString(R.string.settings_toast_reminders_enabled))
                        }
                    }
                    is PocketIntent.TaskNotifications -> {
                        when {
                            !intent.enabled || TaskNotifications.allowed(ctx) -> changeReminders(intent.enabled)
                            Build.VERSION.SDK_INT >= 33 &&
                                ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED ->
                                requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                            else -> openSystemNotifications()
                        }
                    }
                    PocketIntent.SystemNotifications -> openSystemNotifications()
                    PocketIntent.TestNotification -> {
                        if (TaskNotifications.sendTestNotification(ctx)) {
                            vm.showToast(latestLocalizedContext.getString(R.string.settings_toast_test_notification_sent))
                        } else {
                            openSystemNotifications()
                        }
                    }
                    PocketIntent.Connection -> {
                        if (showSettings) settingsDestination = SettingsDestination.Connection
                        else showConnection = true
                    }
                    PocketIntent.OpenConnectionSettings -> {
                        settingsDestination = SettingsDestination.Connection
                        showSettings = true
                    }
                    PocketIntent.OpenQrScanner -> {
                        showQrScanner = true
                    }
                    PocketIntent.Updates -> {
                        if (showSettings) settingsDestination = SettingsDestination.Update
                        else showAppUpdate = true
                        vm.checkAppUpdate(manual = true)
                    }
                    is PocketIntent.SelectSkin -> selectSkin(intent.skinId)
                    is PocketIntent.PaperJournal -> selectSkin(if (intent.enabled) "paper_journal" else "liquid_glass")
                    PocketIntent.Telemetry -> {
                        if (showSettings) settingsDestination = SettingsDestination.Telemetry
                        else showTelemetry = true
                    }
                    PocketIntent.Fixtures -> {
                        showFixtures = true
                    }
                    is PocketIntent.ToggleDeveloperArchitecture -> {
                        vm.setDeveloperArchitectureEnabled(intent.enabled)
                        if (!intent.enabled) showArchitecture = false
                    }
                    PocketIntent.Dismiss -> {
                        showSettings = false
                    }
                }
                return true
            }

            if (TRACE_GLASS) GlassProbe.route(skin.id, when {
                showSettings -> "Settings"
                continuity.processTurn.value != null -> "Process"
                continuity.showHeaderMenu.value -> "SessionMenu"
                continuity.showLongEditor.value -> "DraftEditor"
                continuity.inspectedTurn.value != null -> "MessageDetail"
                state.activeSession != null -> "Chat"
                else -> "Recent"
            })
            val homeGatewayScope = normalizeHomePositionGatewayScope(
                runCatching { PocketHttp.knownGatewayId(vm.store, PocketHttp.activeEndpoint(vm.store)) }.getOrNull()
            )
            val homePositionMemory = rememberHomePositionMemory(homeGatewayScope)
            ProvideAppLanguageLocals(localizedContext = localizedContext) {
            ThemeMount(
                skin = skin,
                onMounted = { engine.mounted(skin) },
                onFailure = { error ->
                    if (engine.active != skin) return@ThemeMount
                    val live = vm.state.value
                    if (!live.uiConfig.isBuiltin && !live.uiRelease.activeDisplayed) {
                        vm.markUiConfigMountFailed(live.uiConfig, error.message ?: error.javaClass.simpleName)
                        vm.showToast(latestLocalizedContext.getString(R.string.settings_toast_ui_mount_failed))
                        android.util.Log.e("PocketUiRelease", live.uiConfig.uiVersion, error)
                        return@ThemeMount
                    }
                    if (!engine.failed(skin) { continuity.handoff(vm.state.value, showSettings) }) throw error
                    restoreHandoff()
                    vm.setActiveSkin(engine.active.id)
                    vm.showToast(latestLocalizedContext.getString(R.string.settings_toast_theme_fallback))
                    android.util.Log.e("PocketTheme", skin.id, error)
                }
            ) {
                val homeUiMountObserver = remember(vm) {
                    HomeUiMountObserver(
                        onBeginMount = vm::beginUiConfigMountAttempt,
                        onCancelMount = vm::cancelUiConfigMountAttempt,
                        onFirstFrameCommitted = vm::markUiConfigDisplayed
                    )
                }
                AgentPocketTheme(nightMode = state.nightMode, palette = state.themePalette) {
                    CompositionLocalProvider(
                        LocalHostHubController provides hostHubController,
                        LocalSessionPin provides vm::setSessionPin,
                        LocalProjectActions provides ProjectActions(
                            available = state.projectEditingSupported,
                            choices = state.projects.filter { it.id in state.selectableProjects },
                            select = vm::selectProject,
                            change = vm::changeSessionProject,
                            unassigned = {
                                state.projects.firstOrNull { it.id.isEmpty() }?.let { vm.sessionsForProject(it) }.orEmpty()
                            }
                        ),
                        LocalUiConfig provides state.uiConfig,
                        LocalThemeDocument provides themeDocument,
                        LocalThemeDisplayed provides vm::markThemeDisplayed,
                        LocalProjectIdeas provides rememberProjectIdeasHost(
                            store = vm.store,
                            state = state,
                            continuity = continuity,
                            refresh = { vm.refreshProjectHubIfStale(minIntervalMs = 3_000L, silent = true) },
                            createIdea = if (engineeringHubController.checked) vm::createIdea else null,
                            openFullHub = { project, tab -> openProjectHub(tab, project) },
                            onOpenHub = { projectKey -> openProjectHub(HubPage.Overview.tabIndex, projectKey) },
                            onSelectEdgeHandleSide = vm::setEdgeHandleLeft,
                        ),
                        LocalAmbientPulse provides projectAmbientPulse(
                            chatStatus = state.chatStatus,
                            activeToolCount = state.liveTools.count { it.state == "running" },
                            queuedCount = state.queuedOperations.size,
                            charsPerSec = state.lastTelemetry?.optDouble("charsPerSec", 0.0) ?: 0.0
                        ),
                        LocalToolChatResources provides resources,
                        LocalSessionRoundUsage provides vm.sessionRoundUsage,
                        LocalOpenSessionReference provides state.activeSession?.let { source ->
                            { targetId: String ->
                                continuity.capture()
                                vm.openSessionReference(source.id, targetId, continuity.reading)
                            }
                        },
                        LocalActiveSessionPrefix provides resolveSessionPlatformPrefix(
                            sessionId = state.activeSession?.id,
                            agent = state.activeSession?.agent
                        ),
                        LocalParentSubagentSignal provides (state.activeSession?.let { active ->
                            ParentSubagentSignal(
                                sessionId = active.id.orEmpty(),
                                activeSubagentCount = active.activeSubagentCount,
                                subagentCount = active.subagentCount
                            )
                        } ?: ParentSubagentSignal()),
                        LocalHomeUiMountObserver provides homeUiMountObserver,
                        LocalHomePositionMemory provides homePositionMemory,
                        LocalActiveSkinId provides skin.id,
                        LocalPaperJournal provides skin.paper,
                        LocalAppLanguageController provides appLanguageController,
                        LocalEngineeringHubController provides engineeringHubController,
                        LocalFullscreenModeController provides fullscreenModeController,
                        LocalHomeSessionsTabController provides homeSessionsTabController,
                        LocalSessionNavigationController provides remember(state.sessionBackStackDepth) {
                            SessionNavigationController(
                                backStackDepth = state.sessionBackStackDepth,
                                onBackToHome = { vm.closeChatToHome() }
                            )
                        },
                        LocalReduceMotion provides reduceMotion,
                        LocalChatSurfaces provides skin.controls,
                        LocalSlashController provides vm.slashCommands,
                        LocalSlashHint provides state.slashHint,
                        LocalPendingInteractionsController provides vm.pendingInteractions,
                        LocalHandoffDraftSlot provides { sid ->
                            HandoffDraftAccessory(state, sid, onMove = { draft, target ->
                                handoffError = vm.moveHandoff(draft, target)
                            }) { pending ->
                                vm.undoHandoff(pending)?.let { origin ->
                                    hubKey = origin.hubKey
                                    lastHubTab = origin.initialTab
                                    hubOpenNonce++
                                    projectHubTab = origin.initialTab
                                }
                            }
                        }
                    ) {
                        val night = state.nightMode
                        val palette = state.themePalette
                        val targetBg = MaterialTheme.colorScheme.background
                        val animatedBg by animateColorAsState(
                            targetValue = targetBg,
                            animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
                            label = "theme_root_bg"
                        )
                        LaunchedEffect(animatedBg) {
                            window.decorView.setBackgroundColor(animatedBg.toArgb())
                        }

                        Box(modifier = Modifier.fillMaxSize().background(animatedBg)) {
                            if (state.activeSession != null) {
                                val sessionId = state.activeSession!!.id
                                skin.Chat(
                                    state = state.chatProjection(),
                                    resources = requireNotNull(resources),
                                    continuity = continuity,
                                    dispatch = { intent -> vm.state.value.activeSession?.id == sessionId && dispatch(intent) },
                                )
                                if (processId != null) skin.Process(
                                    TurnProcessProjection(sessionId, processDetail, night, palette), ::dispatch
                                )
                            } else {
                                val homeBackdrop = rememberLayerBackdrop()
                                var platformInSubroute by remember { mutableStateOf(false) }
                                val showPersistentDock = state.perspective != "platform" || !platformInSubroute

                                Box(modifier = Modifier.fillMaxSize()) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .then(if (showPersistentDock) Modifier.layerBackdrop(homeBackdrop) else Modifier)
                                    ) {
                                        AnimatedContent(
                                            targetState = state.perspective,
                                            transitionSpec = {
                                                fadeIn(tween(220)) togetherWith fadeOut(tween(160))
                                            },
                                            label = "homePerspectiveSwap"
                                        ) { targetPerspective ->
                                            if (targetPerspective == "platform") {
                                                homeState.SaveableStateProvider("platform-workbench") {
                                                    skin.Directory(
                                                        state = state.directoryProjection(),
                                                        notificationsReady = reminders && canNotify,
                                                        onSubrouteChanged = { inSub -> platformInSubroute = inSub },
                                                        bottomNav = {},
                                                        dispatch = ::dispatch,
                                                    )
                                                }
                                            } else {
                                                skin.ProjectHome(
                                                    state = state,
                                                    onToggleNight = vm::toggleNightMode,
                                                    onCyclePalette = vm::cycleDayPalette,
                                                    onToggleList = vm::toggleBubbleCanvas,
                                                    onPerspectiveChange = vm::setPerspective,
                                                    onPlatformFilterChange = vm::setPlatformFilter,
                                                    onOpenFixtureSheet = { showFixtures = true },
                                                    onOpenUpdateSheet = { showAppUpdate = true },
                                                    onDismissUpdateBanner = vm::dismissUpdateBanner,
                                                    onRefresh = vm::refreshSessionsAndTimeline,
                                                    onOpenTelemetry = { showTelemetry = true },
                                                    onOpenConnection = { showConnection = true },
                                                    onOpenSession = vm::openChat,
                                                    onSaveHeroId = vm::saveHeroId,
                                                    onToast = vm::showToast,
                                                    sessionsForProject = vm::sessionsForProject,
                                                    notificationsReady = reminders && canNotify,
                                                    onOpenCreateSession = { platform -> dispatch(PocketIntent.OpenCreateSession(platform)) },
                                                    onToggleNotifications = { dispatch(PocketIntent.ToggleNotifications) },
                                                    bottomNav = null
                                                )
                                            }
                                        }
                                    }

                                    // Single persistent Liquid Glass Dock refracting live content with fluid spring sliding lens
                                    CompositionLocalProvider(
                                        LocalContentBackdrop provides homeBackdrop,
                                        LocalBgBackdrop provides homeBackdrop
                                    ) {
                                        AnimatedVisibility(
                                            visible = showPersistentDock,
                                            enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { it / 2 },
                                            exit = fadeOut(tween(140)) + slideOutVertically(tween(180)) { it / 2 },
                                            modifier = Modifier.align(Alignment.BottomCenter)
                                        ) {
                                            WorkbenchBottomNav(
                                                perspective = state.perspective,
                                                night = night,
                                                palette = state.themePalette,
                                                onPerspectiveChange = vm::setPerspective
                                            )
                                        }
                                    }
                                }
                            }

                        createSessionPlatform?.let { initialAgent ->
                            CreateSessionDialog(
                                initialAgent = initialAgent,
                                workspaces = state.availableWorkspaces,
                                creating = state.creatingSession,
                                onCreate = { agent, cwd, title, initialMessage, approvalPolicy, sandbox, onError ->
                                    vm.createSession(
                                        agent = agent,
                                        cwd = cwd,
                                        title = title,
                                        initialMessage = initialMessage,
                                        approvalPolicy = approvalPolicy,
                                        sandbox = sandbox,
                                        onSuccess = { createSessionPlatform = null },
                                        onError = onError
                                    )
                                },
                                onDismiss = { createSessionPlatform = null }
                            )
                        }

                        archiveTarget?.let { target ->
                            ArchiveSessionConfirmDialog(
                                session = target,
                                onConfirm = {
                                    archiveTarget = null
                                    vm.archiveSession(target)
                                },
                                onDismiss = { archiveTarget = null }
                            )
                        }

                        if (showArchitecture && state.architecture.developerEnabled) {
                            ArchitectureViewerSheet(
                                arch = state.architecture,
                                night = night,
                                palette = palette,
                                onRefresh = { vm.refreshArchitecture(forceRefresh = true) },
                                onSelectAudience = vm::setArchitectureAudience,
                                onSelectSection = vm::selectArchitectureSection,
                                onDismiss = { showArchitecture = false }
                            )
                        }
                        if (showDeviceHub) {
                            DeviceHubSheet(
                                night = night,
                                palette = palette,
                                activeOnline = state.connMeta.online,
                                activeRttMs = state.rttMs,
                                activeRunningCount = activeRunningCount,
                                activePendingCount = pendingCardsCount,
                                hostHub = hostHubController,
                                onDismiss = { showDeviceHub = false }
                            )
                        }
                        pendingHostPairUri?.let { rawUri ->
                            PairHostSheet(
                                uri = rawUri,
                                vm = vm,
                                state = state,
                                onDismiss = { pendingHostPairUri = null },
                                onPaired = {
                                    pendingHostPairUri = null
                                    restartForHost()
                                }
                            )
                        }
                        if (showTelemetry) {
                            TelemetryDialog(
                                state = state,
                                store = vm.store,
                                onFetchMetrics = vm::fetchMetrics,
                                onDismiss = { showTelemetry = false }
                            )
                        }
                        if (showConnection) {
                            ConnectionDialog(
                                store = vm.store,
                                appUpdate = state.appUpdate,
                                connection = state.connMeta.forTheme(),
                                onSave = { mode, pub, lan, relay, invite, appKey ->
                                    vm.saveConnection(mode, pub, lan, relay, invite, appKey)
                                },
                                onProbe = vm::probeHealth,
                                onDismiss = { showConnection = false }
                            )
                        }
                        pendingPairingUri?.let { rawUri ->
                            PairingConfirmationDialog(
                                rawUri = rawUri,
                                onConfirm = { payload -> vm.applyPairingPayload(payload) },
                                onProbe = vm::probeHealth,
                                onVerifiedToast = vm::showToast,
                                onDismiss = { pendingPairingUri = null }
                            )
                        }
                        if (showAppUpdate) {
                            AppUpdateSheet(
                                update = state.appUpdate,
                                night = night,
                                palette = palette,
                                onCheckNow = { vm.checkAppUpdate(manual = true) },
                                onDownloadOrInstall = vm::downloadAndInstallUpdate,
                                onOpenPermissionSettings = vm::openInstallPermissionSettings,
                                onDismiss = { showAppUpdate = false }
                            )
                        }
                        if (showFixtures && state.demoTools) {
                            FixtureScenarioSheet(
                                current = state.fixtureScenario,
                                night = night,
                                palette = palette,
                                onSelect = vm::setFixtureScenario,
                                onDismiss = { showFixtures = false }
                            )
                        }
                        if (heatmapSheet.first) {
                            UsageHeatmapSheet(
                                snapshot = state.usageHeatmap,
                                loading = state.usageHeatmapLoading,
                                error = state.usageHeatmapError,
                                recap = state.usageRecap,
                                recapPeriod = state.usageRecapPeriod,
                                recapLoading = state.usageRecapLoading,
                                recapError = state.usageRecapError,
                                recapUnsupported = state.usageRecapUnsupported,
                                initialAgent = heatmapSheet.second,
                                night = night,
                                palette = palette,
                                onRefresh = { vm.fetchUsageHeatmap(28) },
                                onFetchRecap = { period, key, refresh -> vm.fetchUsageRecap(period, key, refresh) },
                                onOpenSession = { sid ->
                                    heatmapSheet = false to null
                                    vm.findSessionItem(sid)?.let { target ->
                                        val reading = if (vm.state.value.activeSession != null) {
                                            continuity.capture()
                                            continuity.reading
                                        } else null
                                        vm.openNestedChat(target, reading)
                                    } ?: vm.showToast(latestLocalizedContext.getString(R.string.settings_toast_session_not_found))
                                },
                                onDismiss = { heatmapSheet = false to null }
                            )
                        }
                        handoffError?.let { message ->
                            AdaptiveThemeBottomSheet(onDismissRequest = { handoffError = null }, night = night, palette = palette) {
                                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                    val ink = if (skin.paper) JournalPaper.ink(night) else DreamColors.inkPrimary(night, palette)
                                    Text(message, Modifier.weight(1f), color = ink)
                                    AdaptiveSheetCloseButton(night = night, inkMain = ink, onClick = { handoffError = null })
                                }
                            }
                        }
                        if (effectiveHubEnabled) androidx.compose.runtime.key(availability.gatewayId, availability.mode, state.offlineDemoMode) {
                            ProjectHubKeepAliveOverlay(
                                currentVisit = {
                                    HubOverlayVisit(
                                        visible = projectHubTab != null,
                                        openNonce = hubOpenNonce,
                                        hubKey = hubKey,
                                        retainedVisits = retainedVisits.value,
                                        initialTab = projectHubTab ?: lastHubTab,
                                        initialProject = hubProjects[hubKey],
                                    )
                                },
                                rawState = state,
                                overviewCache = hubOverviewCache,
                                store = vm.store,
                                onRefresh = { vm.refreshProjectHub(silent = false) },
                                onUploadIssueAttachment = vm::uploadIssueAttachment,
                                onUpdateIssueDraft = vm::updateIssueDraft,
                                onClearIssueDraft = vm::clearIssueDraft,
                                onAppendIssueDraftAttachment = vm::appendIssueDraftAttachment,
                                onCreateIssue = vm::createIssue,
                                onUpdateIssueStatus = vm::updateIssueStatus,
                                onUpdateIssue = vm::updateIssue,
                                onDiscussIssue = { issue ->
                                    val origin = HandoffOrigin(hubKey, lastHubTab, vm.state.value.activeSession?.id)
                                    handoffError = vm.discussIssue(issue, origin)
                                    if (handoffError == null) projectHubTab = null
                                },
                                onUpdateIdeaDraft = vm::updateIdeaDraft,
                                onClearIdeaDraft = vm::clearIdeaDraft,
                                onAppendIdeaDraftAttachment = vm::appendIdeaDraftAttachment,
                                onCreateIdea = vm::createIdea,
                                onUpdateIdeaStatus = vm::updateIdeaStatus,
                                onUpdateIdea = vm::updateIdea,
                                onDiscussIdea = { idea ->
                                    val origin = HandoffOrigin(hubKey, lastHubTab, vm.state.value.activeSession?.id)
                                    handoffError = vm.discussIdea(idea, origin)
                                    if (handoffError == null) projectHubTab = null
                                },
                                onPromoteIdeaToIssue = vm::promoteIdeaToIssue,
                                onSettleMission = vm::settleMission,
                                onHaltMission = { missionId, memberIds -> vm.haltMission(missionId, memberIds) },
                                onJumpToSession = { sid ->
                                    vm.findOrBuildSessionItem(sid)?.let { target ->
                                        val reading = if (vm.state.value.activeSession != null) {
                                            continuity.capture()
                                            continuity.reading
                                        } else null
                                        vm.openNestedChat(target, reading)
                                    } ?: vm.showToast(latestLocalizedContext.getString(R.string.settings_toast_invalid_session_id, sid))
                                },
                                onDismiss = { projectHubTab = null }
                            )
                        }
                        }
                    }
                }
            }

            if (showSettings) {
                val settingsScroll = rememberScrollState()
                val goBack = { settingsDestination = SettingsDestination.Overview }
                AgentPocketTheme(nightMode = state.nightMode, palette = state.themePalette) {
                    CompositionLocalProvider(
                        LocalPaperJournal provides skin.paper,
                        LocalChatSurfaces provides skin.controls,
                        LocalAppLanguageController provides appLanguageController,
                        LocalEngineeringHubController provides engineeringHubController,
                        LocalFullscreenModeController provides fullscreenModeController,
                        LocalBackgroundLiveSyncController provides backgroundLiveSyncController,
                        LocalOpenAboutLicenses provides { settingsDestination = SettingsDestination.About }
                    ) {
                        AdaptiveThemeBottomSheet(
                            settingsDestination = settingsDestination,
                            paper = skin.paper,
                            night = state.nightMode,
                            palette = state.themePalette,
                            onDismiss = { showSettings = false },
                            onBack = goBack
                        ) { page ->
                            when (page) {
                                SettingsDestination.Overview -> skin.Settings(
                                    state = state.settingsProjection(engine.availableMetas),
                                    taskNotifications = reminders,
                                    systemAllowsNotifications = canNotify,
                                    scrollState = settingsScroll,
                                    onDiagnostics = { settingsDestination = SettingsDestination.Diagnostics },
                                    dispatch = ::dispatch
                                )
                                SettingsDestination.Connection -> ConnectionDialog(
                                    store = vm.store,
                                    appUpdate = state.appUpdate,
                                    connection = state.connMeta.forTheme(),
                                    onSave = { mode, pub, lan, relay, invite, appKey ->
                                        vm.saveConnection(mode, pub, lan, relay, invite, appKey)
                                    },
                                    onProbe = vm::probeHealth,
                                    onDismiss = goBack,
                                    embedded = true
                                )
                                SettingsDestination.Update -> SettingsAppUpdatePage(
                                    update = state.appUpdate,
                                    night = state.nightMode,
                                    palette = state.themePalette,
                                    onCheck = { vm.checkAppUpdate(manual = true) },
                                    onInstall = vm::downloadAndInstallUpdate,
                                    onOpenPermissionSettings = vm::openInstallPermissionSettings
                                )
                                SettingsDestination.Telemetry -> TelemetryDialog(
                                    state = state,
                                    store = vm.store,
                                    onFetchMetrics = vm::fetchMetrics,
                                    onDismiss = goBack,
                                    embedded = true
                                )
                                SettingsDestination.Diagnostics -> PocketDiagnosticsSheet(
                                    night = state.nightMode,
                                    palette = state.themePalette,
                                    versionName = state.appUpdate.currentVersionName,
                                    versionCode = state.appUpdate.currentVersionCode
                                )
                                SettingsDestination.About -> AboutLicenseSheet(
                                    night = state.nightMode,
                                    palette = state.themePalette,
                                    versionName = state.appUpdate.currentVersionName,
                                    versionCode = state.appUpdate.currentVersionCode
                                )
                            }
                        }
                    }
                }
            }
            if (showQrScanner) {
                PairingQrScannerOverlay(
                    onScannedPairingUri = { rawUri ->
                        val asNewHost = pairingNewHost
                        pairingNewHost = false
                        showQrScanner = false
                        showSettings = false
                        if (asNewHost) {
                            pendingHostPairUri = rawUri
                        } else {
                            pendingPairingUri = rawUri
                        }
                    },
                    onFallbackPaste = {
                        val asNewHost = pairingNewHost
                        pairingNewHost = false
                        showQrScanner = false
                        if (asNewHost) {
                            pendingHostPairUri = ""
                        } else {
                            settingsDestination = SettingsDestination.Connection
                            showSettings = true
                        }
                    },
                    onDismiss = {
                        pairingNewHost = false
                        showQrScanner = false
                    }
                )
            }
            if (showAntigravityPermissionsSheet) {
                AgentPocketTheme(nightMode = state.nightMode, palette = state.themePalette) {
                    CompositionLocalProvider(
                        LocalPaperJournal provides skin.paper,
                        LocalChatSurfaces provides skin.controls,
                        LocalAppLanguageController provides appLanguageController,
                        LocalEngineeringHubController provides engineeringHubController,
                        LocalFullscreenModeController provides fullscreenModeController
                    ) {
                        AntigravityPermissionsSheet(
                            night = state.nightMode,
                            palette = state.themePalette,
                            onPermissionsUpdated = {
                                val active = state.activeSession
                                if (active != null && isAntigravitySession(active.agent, active.id)) {
                                    vm.fetchCandidateStatusIfCapable()
                                    vm.fetchSessionTelemetry(state.sessionTelemetryAgentScope, true)
                                }
                            },
                            onToast = vm::showToast,
                            onDismiss = { showAntigravityPermissionsSheet = false }
                        )
                    }
                }
            }
            }
        }
    }

    private fun restartForHost() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }

    override fun onResume() {
        PocketLiveSync.stop(applicationContext)
        vm.setAppForeground(true)
        super.onResume()
        applyFullscreenStatusBar(fullscreenImmersiveEnabled)
        vm.pendingInteractions.resume()
        vm.resumeStreamIfActive()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && fullscreenImmersiveEnabled) {
            applyFullscreenStatusBar(true)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receiveNotification(intent)
        receivePairingIntent(intent)
    }

    private fun receiveNotification(intent: Intent?) {
        if (intent?.action == "$packageName.TASK_COMPLETED") {
            val hostId = intent.getStringExtra("pairedHostId") ?: HostIndex.DEFAULT
            if (hostId != vm.store.hostId) {
                if (vm.hosts.index().hosts.none { it.hostId == hostId }) return
                vm.leaveHost()
                vm.hosts.select(hostId)
                startActivity(Intent(intent).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                return
            }
            sessionFromNotification = intent.getStringExtra(TaskNotifications.SESSION_EXTRA)?.takeIf { it.isNotBlank() }
        }
    }

    private fun receivePairingIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val raw = intent.dataString?.trim().orEmpty()
        if (isAgentPocketPairingUri(raw)) {
            pendingPairingUri = raw
        }
    }

    override fun onPause() {
        vm.setAppForeground(false)
        vm.pendingInteractions.pause()
        vm.stopStream()
        super.onPause()
    }

    override fun onStop() {
        if (!isChangingConfigurations) {
            val ui = vm.state.value
            val activeFromList = ui.sessions.count { it.status.lowercase() in TaskNotificationTracker.ACTIVE_STATES }
            val activeCount = if (activeFromList == 0 && ui.activeSession?.status?.lowercase() in TaskNotificationTracker.ACTIVE_STATES) {
                1
            } else {
                activeFromList
            }
            val pendingCount = vm.pendingInteractions.state.value.data.cards.size
            val hasRecentSubmission = TaskNotifications.hasTrackedActiveOrRecent(vm.store)
            val hasWatchedSecondaryHost = vm.hosts.index().hosts.any { it.hostId != vm.store.hostId && it.liveWatch }
            if (LiveSyncPolicy.shouldStartOnBackground(
                    enabled = PocketLiveSync.enabled(vm.store),
                    notificationsAllowed = TaskNotifications.allowed(this),
                    hasActiveSession = activeCount > 0 || hasWatchedSecondaryHost,
                    hasPendingInteractions = pendingCount > 0,
                    hasRecentSubmission = hasRecentSubmission,
                    offlineDemo = ui.offlineDemoMode
                )
            ) {
                PocketLiveSync.start(
                    applicationContext,
                    activeCount = activeCount.coerceAtLeast(if (hasRecentSubmission) 1 else 0),
                    pendingCount = pendingCount
                )
            }
        }
        super.onStop()
    }
}

@androidx.compose.runtime.Immutable
internal data class HomeSessionsTabController(
    val selectedTabIndex: Int = HomeSessionsTab.DEFAULT_INDEX,
    val onSelectTab: (Int) -> Unit = {}
)

internal val LocalHomeSessionsTabController =
    androidx.compose.runtime.staticCompositionLocalOf { HomeSessionsTabController() }

private const val LONG_BACKGROUND_RECOVER_MS = 8_000L

internal fun computeNetworkTransportMask(caps: NetworkCapabilities?): Int {
    if (caps == null) return 0
    return computeTransportMaskFromFlags(
        hasWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
        hasCellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
        hasVpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
        hasEthernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
    )
}

internal fun computeTransportMaskFromFlags(
    hasWifi: Boolean,
    hasCellular: Boolean,
    hasVpn: Boolean,
    hasEthernet: Boolean,
): Int {
    var mask = 0
    if (hasWifi) mask = mask or 1
    if (hasCellular) mask = mask or 2
    if (hasVpn) mask = mask or 4
    if (hasEthernet) mask = mask or 8
    return mask
}
