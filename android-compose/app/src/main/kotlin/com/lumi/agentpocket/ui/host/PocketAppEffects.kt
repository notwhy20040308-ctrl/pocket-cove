package com.lumi.agentpocket

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.lumi.agentpocket.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal suspend fun runHomeUiConfigPolling(
    vm: AgentPocketViewModel,
    hubOpenLatest: () -> Boolean,
) {
    var unchangedStreak = 0
    val initialChanged = vm.checkUiConfigForHome(source = "home_enter")
    unchangedStreak = if (initialChanged) 0 else 1
    while (true) {
        delay(UiReleaseManager.nextHomeCheckBackoffMs(unchangedStreak))
        if (!hubOpenLatest()) {
            val changed = vm.checkUiConfigForHome(source = "home_backoff")
            unchangedStreak = if (changed) 0 else (unchangedStreak + 1)
        }
    }
}

internal suspend fun runHomeDirectoryPolling(
    vm: AgentPocketViewModel,
    nextDelayMs: (hasActiveSession: Boolean, consecutiveUnchangedPolls: Int) -> Long?,
) {
    // Refresh immediately when returning to Home or resuming; pause while Engineering Hub is open.
    vm.refreshSessionsAndTimeline()
    var lastFingerprint = AdaptivePollingPolicy.directoryFingerprint(vm.state.value.sessions)
    var unchangedStreak = 0
    while (true) {
        val liveSessions = vm.state.value.sessions
        val activeNow = AdaptivePollingPolicy.hasActiveSession(liveSessions)
        val pollMs = nextDelayMs(activeNow, unchangedStreak) ?: break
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

internal suspend fun runProjectHubPolling(
    vm: AgentPocketViewModel,
    nextHubDelayMs: () -> Long,
) {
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
        val hubDelayMs = nextHubDelayMs()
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

internal suspend fun runHomeBacklogPolling(vm: AgentPocketViewModel) {
    while (true) {
        delay(18_000L)
        vm.refreshProjectHubIfStale(minIntervalMs = 15_000L, silent = true)
    }
}

internal fun prewarmHubOverview(vm: AgentPocketViewModel, hubOverviewCache: HubOverviewCache) {
    try {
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

internal fun maybeStartBackgroundLiveSync(context: Context, vm: AgentPocketViewModel) {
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
            notificationsAllowed = TaskNotifications.allowed(context),
            hasActiveSession = activeCount > 0 || hasWatchedSecondaryHost,
            hasPendingInteractions = pendingCount > 0,
            hasRecentSubmission = hasRecentSubmission,
            offlineDemo = ui.offlineDemoMode
        )
    ) {
        PocketLiveSync.start(
            context.applicationContext,
            activeCount = activeCount.coerceAtLeast(if (hasRecentSubmission) 1 else 0),
            pendingCount = pendingCount
        )
    }
}

@Composable
internal fun ObserveMotionAndResumeHooks(
    contentResolver: ContentResolver,
    lifecycleOwner: LifecycleOwner,
    onMotionChanged: () -> Unit,
    onResume: () -> Unit,
) {
    val latestMotionChanged by rememberUpdatedState(onMotionChanged)
    val latestOnResume by rememberUpdatedState(onResume)
    DisposableEffect(lifecycleOwner) {
        val motionObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                latestMotionChanged()
            }
        }
        contentResolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
            false,
            motionObserver
        )
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                latestOnResume()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            contentResolver.unregisterContentObserver(motionObserver)
        }
    }
}

@Composable
internal fun ObserveIncomingPocketPack(
    contentResolver: ContentResolver,
    incomingTheme: Uri?,
    packController: PocketPackController,
    vm: AgentPocketViewModel,
    onPreviewReady: () -> Unit,
    onClearIncoming: (Uri) -> Unit,
) {
    LaunchedEffect(incomingTheme) {
        val uri = incomingTheme ?: return@LaunchedEffect
        try {
            val bytes = withContext(Dispatchers.IO) { readIncomingPocketPack(contentResolver, uri) }
            if (packController.preview(bytes)) {
                onPreviewReady()
            } else {
                packController.error?.let(vm::showToast)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            vm.showToast(e.localizedMessage.orEmpty())
        } finally {
            onClearIncoming(uri)
        }
    }
}

@Composable
internal fun ObserveForegroundAndNetwork(
    ctx: Context,
    vm: AgentPocketViewModel,
    lifecycle: Lifecycle,
    isResumed: () -> Boolean,
    onStopAttemptCancel: () -> Unit,
    onRefreshPermissionStates: () -> Unit,
) {
    val latestIsResumed by rememberUpdatedState(isResumed)
    val latestOnStop by rememberUpdatedState(onStopAttemptCancel)
    val latestRefresh by rememberUpdatedState(onRefreshPermissionStates)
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
                    if (PerformanceDiagnosticsRecorder.isCaptureEnabled()) {
                        PerformanceDiagnosticsRecorder.flushSummaryNow()
                    }
                    latestOnStop()
                }
                Lifecycle.Event.ON_RESUME -> {
                    TaskNotifications.appInForeground = true
                    AppLogManager.onForeground()
                    AppLogManager.log("lifecycle", "ON_RESUME")
                    latestRefresh()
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
            private var available: Network? = initialNetwork
            private var transportMask: Int = computeNetworkTransportMask(initialCaps)

            private fun notifyNetworkChanged() {
                if (latestIsResumed()) {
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
}

@Composable
internal fun ObserveTaskNotificationsAndIntent(
    ctx: Context,
    vm: AgentPocketViewModel,
    lifecycle: Lifecycle,
    reminders: Boolean,
    canNotify: Boolean,
    sessionFromNotification: String?,
    sessions: List<PocketModels.SessionItem>,
    activeSessionId: String?,
    onConsumeSessionFromNotification: () -> Unit,
) {
    LaunchedEffect(lifecycle, reminders, canNotify) {
        if (reminders && canNotify) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                withContext(Dispatchers.IO) { TaskNotifications.poll(ctx.applicationContext, vm.store) }
                delay(25_000L)
            }
        }
    }
    LaunchedEffect(lifecycle, ctx) {
        ClientLogUploader.initialize(ctx)
        ClientLogUploader.continuousEnabledFlow.collect { enabled ->
            if (!enabled) return@collect
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    val appUpdate = vm.state.value.appUpdate
                    ClientLogUploader.flushIncrementalIfEnabled(
                        context = ctx,
                        store = vm.store,
                        versionName = appUpdate.currentVersionName,
                        versionCode = appUpdate.currentVersionCode,
                        reason = "auto_periodic",
                    )
                    delay(25_000L)
                }
            }
        }
    }
    LaunchedEffect(lifecycle, ctx) {
        PerformanceDiagnosticsRecorder.autoUploadEnabledFlow.collect { autoUpload ->
            if (!autoUpload) {
                PerformanceDiagnosticsRecorder.setOnReportQueued(null)
                return@collect
            }
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                val activeScope = this
                PerformanceDiagnosticsRecorder.setOnReportQueued {
                    activeScope.launch(Dispatchers.IO) {
                        PerformanceReportQueue.flushPending(ctx, vm.store)
                    }
                }
                try {
                    while (true) {
                        if (vm.state.value.connMeta.online && !vm.state.value.offlineDemoMode) {
                            PerformanceReportQueue.flushPending(ctx, vm.store)
                        }
                        delay(30_000L)
                    }
                } finally {
                    PerformanceDiagnosticsRecorder.setOnReportQueued(null)
                }
            }
        }
    }
    LaunchedEffect(sessionFromNotification, sessions) {
        val target = sessionFromNotification ?: return@LaunchedEffect
        vm.findOrBuildSessionItem(target)?.let {
            onConsumeSessionFromNotification()
            if (activeSessionId != it.id) vm.openChat(it)
        }
    }
}

internal class PocketLiveSyncHostState(
    private val ctx: Context,
    private val vm: AgentPocketViewModel,
    private val openSystemNotifications: () -> Unit,
    private val requestPermission: (String) -> Unit,
) {
    var reminders by mutableStateOf(TaskNotifications.enabled(vm.store))
    var canNotify by mutableStateOf(TaskNotifications.allowed(ctx))
    var backgroundLiveSync by mutableStateOf(PocketLiveSync.enabled(vm.store))
    var liveSyncPrimarySec by mutableIntStateOf(PocketLiveSync.primaryIntervalSec(vm.store))
    var liveSyncSecondarySec by mutableIntStateOf(PocketLiveSync.secondaryIntervalSec(vm.store))
    var batteryUnrestricted by mutableStateOf(PocketLiveSync.isBatteryOptimizationIgnored(ctx))

    fun changeReminders(enabled: Boolean) {
        TaskNotifications.setEnabled(ctx, vm.store, enabled)
        reminders = enabled
        canNotify = TaskNotifications.allowed(ctx)
    }

    fun onPermissionResult(granted: Boolean) {
        canNotify = TaskNotifications.allowed(ctx)
        if (granted && canNotify) changeReminders(true)
    }

    fun refreshOnResume() {
        canNotify = TaskNotifications.allowed(ctx)
        backgroundLiveSync = PocketLiveSync.enabled(vm.store)
        batteryUnrestricted = PocketLiveSync.isBatteryOptimizationIgnored(ctx)
    }

    fun requestNotificationPermissionOrSettings() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermission(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            openSystemNotifications()
        }
    }

    fun toggleTaskNotifications(enabled: Boolean) {
        when {
            !enabled || TaskNotifications.allowed(ctx) -> changeReminders(enabled)
            else -> requestNotificationPermissionOrSettings()
        }
    }

    fun sendTestNotification(localizedContext: Context) {
        if (TaskNotifications.sendTestNotification(ctx)) {
            vm.showToast(localizedContext.getString(R.string.settings_toast_test_notification_sent))
        } else {
            openSystemNotifications()
        }
    }

    fun openSystemSettings() = openSystemNotifications()

    fun buildController(): BackgroundLiveSyncController = BackgroundLiveSyncController(
        enabled = backgroundLiveSync,
        batteryUnrestricted = batteryUnrestricted,
        primaryIntervalSec = liveSyncPrimarySec,
        secondaryIntervalSec = liveSyncSecondarySec,
        onToggle = { enabled ->
            if (enabled && !TaskNotifications.allowed(ctx)) {
                requestNotificationPermissionOrSettings()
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

@Composable
internal fun rememberPocketLiveSyncHost(
    ctx: Context,
    vm: AgentPocketViewModel,
    openSystemNotifications: () -> Unit,
): PocketLiveSyncHostState {
    val latestOpenSystemNotifications by rememberUpdatedState(openSystemNotifications)
    val hostRef = remember { arrayOfNulls<PocketLiveSyncHostState>(1) }
    val requestNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hostRef[0]?.onPermissionResult(granted)
    }
    return remember(ctx, vm) {
        PocketLiveSyncHostState(
            ctx = ctx,
            vm = vm,
            openSystemNotifications = { latestOpenSystemNotifications() },
            requestPermission = { permission -> requestNotifications.launch(permission) }
        ).also { hostRef[0] = it }
    }
}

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
