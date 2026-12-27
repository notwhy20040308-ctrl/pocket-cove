package com.lumi.agentpocket

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.widget.Toast
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lumi.agentpocket.R
import com.lumi.agentpocket.ui.contract.plugin.UiPanelHostContext
import com.lumi.agentpocket.ui.contract.plugin.UiPluginPlacement
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Composable
internal fun ObserveActivityWindowEffects(
    activity: Activity,
    ctx: Context,
    vm: AgentPocketViewModel,
    nightMode: Boolean,
    landscapeMap: Boolean,
    hasActiveSession: Boolean,
    toastMessage: String?,
    showSettings: Boolean,
    onResetSettingsDestination: () -> Unit,
) {
    LaunchedEffect(showSettings) {
        if (showSettings) vm.refreshRichMediaCacheUsage()
        else onResetSettingsDestination()
    }
    LaunchedEffect(nightMode) {
        WindowCompat.getInsetsController(activity.window, activity.window.decorView).apply {
            isAppearanceLightStatusBars = !nightMode
            isAppearanceLightNavigationBars = !nightMode
        }
    }
    LaunchedEffect(landscapeMap, hasActiveSession) {
        if (!LightboxOrientationRegistry.isLandscapeLocked) {
            activity.requestedOrientation = if (hasActiveSession && landscapeMap) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }
    LaunchedEffect(toastMessage) {
        toastMessage?.let {
            Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show()
            vm.consumeToast()
        }
    }
}

internal fun handleHubDiscussIssue(
    vm: AgentPocketViewModel,
    hubNav: PocketHubNavigationState,
    overlays: PocketHostOverlaysState,
    issue: BacklogModels.IssueItem,
) {
    val origin = HandoffOrigin(hubNav.hubKey, hubNav.lastHubTab, vm.state.value.activeSession?.id)
    overlays.handoffError = vm.discussIssue(issue, origin)
    if (overlays.handoffError == null) hubNav.projectHubTab = null
}

internal fun handleHubDiscussIdea(
    vm: AgentPocketViewModel,
    hubNav: PocketHubNavigationState,
    overlays: PocketHostOverlaysState,
    idea: BacklogModels.IdeaItem,
) {
    val origin = HandoffOrigin(hubNav.hubKey, hubNav.lastHubTab, vm.state.value.activeSession?.id)
    overlays.handoffError = vm.discussIdea(idea, origin)
    if (overlays.handoffError == null) hubNav.projectHubTab = null
}

internal fun handleAntigravityPermissionsUpdated(vm: AgentPocketViewModel, state: AgentPocketUiState) {
    val active = state.activeSession
    if (active != null && isAntigravitySession(active.agent, active.id)) {
        vm.fetchCandidateStatusIfCapable()
        vm.fetchSessionTelemetry(state.sessionTelemetryAgentScope, true)
    }
}

@Composable
internal fun rememberPocketHostHub(
    hostPool: HostSessionPoolViewModel,
    activeHostId: String,
    sessions: List<SessionProjection>,
    activeSessionStatus: String?,
    online: Boolean,
    rttMs: Long,
    offlineDemoMode: Boolean,
    hostIndex: HostIndex,
    pendingCardsCount: Int,
    latestLocalizedContext: () -> Context,
    overlays: PocketHostOverlaysState,
): Pair<HostHubController, Int> {
    val activeRunningCount = remember(sessions, activeSessionStatus) {
        val fromList = sessions.count { it.status.lowercase() in TaskNotificationTracker.ACTIVE_STATES }
        if (fromList == 0 && activeSessionStatus?.lowercase() in TaskNotificationTracker.ACTIVE_STATES) 1 else fromList
    }
    LaunchedEffect(activeHostId, online, rttMs, activeRunningCount, pendingCardsCount, offlineDemoMode) {
        if (!offlineDemoMode) {
            hostPool.syncActiveHostSummary(
                hostId = activeHostId,
                online = online,
                rttMs = rttMs,
                runningCount = activeRunningCount,
                pendingCount = pendingCardsCount
            )
        }
    }
    val switchToHost: (String) -> Unit = { targetId ->
        if (targetId != activeHostId) {
            val target = hostIndex.hosts.firstOrNull { it.hostId == targetId }
            val toastMsg = target?.let {
                latestLocalizedContext().getString(R.string.device_hub_switching, it.displayShortBadge(), it.displayTitle())
            }
            hostPool.switchHost(targetId, toastMessage = toastMsg)
        }
    }
    val controller = remember(hostIndex, hostPool, activeHostId) {
        HostHubController(
            wired = true,
            index = hostIndex,
            onOpenDeviceHub = { overlays.showDeviceHub = true },
            onQuickSwitchHost = {
                hostIndex.nextHostAfterActive()?.let { next -> switchToHost(next.hostId) }
            },
            onSelectHost = switchToHost,
            onUpdateIdentity = hostPool::updateHostIdentity,
            onToggleLiveWatch = hostPool::setHostLiveWatch,
            onUpdateSyncWindows = hostPool::updateHostSyncWindows,
            onRemoveHost = { removeId -> hostPool.removeHost(removeId) },
            onOpenScanPair = { overlays.showQrScanner = true },
            onOpenDiagnostics = { overlays.showTelemetry = true },
            onOpenConnectionSettings = { overlays.showConnection = true }
        )
    }
    return controller to activeRunningCount
}

@Composable
internal fun PocketAppDialogsHost(
    vm: AgentPocketViewModel,
    extensionOverlayOpen: Boolean,
    @Suppress("UNUSED_PARAMETER") skin: NativeSkin,
    continuity: ChatContinuity,
    overlays: PocketHostOverlaysState,
    hostHubController: HostHubController,
    activeRunningCount: Int,
    pendingCardsCount: Int,
    pendingPairingUri: String?,
    onSetPendingPairingUri: (String?) -> Unit,
    onCloseSettings: () -> Unit,
    onRestartForHost: () -> Unit,
    latestLocalizedContext: () -> Context,
    onOpenHeatmapSession: (PocketModels.SessionItem, ReadingAnchor?) -> Unit,
) {
    val anyDialogOpen = extensionOverlayOpen ||
        overlays.createSessionPlatform != null ||
        overlays.archiveTarget != null ||
        overlays.showArchitecture ||
        overlays.showDeviceHub ||
        overlays.showTelemetry ||
        overlays.showConnection ||
        pendingPairingUri != null ||
        overlays.showAppUpdate ||
        overlays.showFixtures ||
        overlays.heatmapSheet.first ||
        overlays.handoffError != null
    if (!anyDialogOpen) return
    val state = vm.dialogsSlice.collectAsStateWithLifecycle().value
    val night = state.nightMode
    val palette = state.themePalette

    if (extensionOverlayOpen) {
        val gatewayId = vm.store.hostId.ifBlank { "default" }
        val activeSessionKey = state.activeSession?.id
        val panelContext = remember(gatewayId, activeSessionKey, vm.extensionHost) {
            UiPanelHostContext(
                gatewayId = gatewayId,
                activeSessionKey = activeSessionKey,
                activePlacement = UiPluginPlacement.MODAL_SHEET,
                onClose = { vm.extensionHost.closeAllOverlays() },
            )
        }
        vm.extensionHost.featurePanels.forEach { panel ->
            if (panel.isAvailable(panelContext)) {
                panel.Content(panelContext)
            }
        }
    }

    overlays.createSessionPlatform?.let { initialAgent ->
        CreateSessionDialog(
            initialAgent = initialAgent,
            platforms = if (state.offlineDemoMode) WorkbenchFixtures.offlineCreatePlatforms else LocalPlatformDescriptors.current.values.toList(),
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
                    onSuccess = { overlays.createSessionPlatform = null },
                    onError = onError
                )
            },
            onDismiss = { overlays.createSessionPlatform = null }
        )
    }

    overlays.archiveTarget?.let { target ->
        ArchiveSessionConfirmDialog(
            session = target,
            onConfirm = {
                overlays.archiveTarget = null
                vm.archiveSession(target)
            },
            onDismiss = { overlays.archiveTarget = null }
        )
    }

    if (overlays.showArchitecture && state.architecture.developerEnabled) {
        ArchitectureViewerSheet(
            arch = state.architecture,
            night = night,
            palette = palette,
            onRefresh = { vm.refreshArchitecture(forceRefresh = true) },
            onSelectAudience = vm::setArchitectureAudience,
            onSelectSection = vm::selectArchitectureSection,
            onDismiss = { overlays.showArchitecture = false }
        )
    }
    if (overlays.showDeviceHub) {
        DeviceHubSheet(
            night = night,
            palette = palette,
            activeOnline = state.connMeta.online,
            activeRttMs = state.rttMs,
            activeRunningCount = activeRunningCount,
            activePendingCount = pendingCardsCount,
            hostHub = hostHubController,
            onDismiss = { overlays.showDeviceHub = false }
        )
    }
    if (overlays.showTelemetry) {
        val telemetryState = vm.telemetryDialogSlice.collectAsStateWithLifecycle().value
        TelemetryDialog(
            state = telemetryState,
            store = vm.store,
            onFetchMetrics = vm::fetchMetrics,
            onDismiss = { overlays.showTelemetry = false },
            dockInChat = telemetryState.activeSession != null && !overlays.showDeviceHub,
        )
    }
    if (overlays.showConnection) {
        HostConnectionDialog(
            onPair = { raw ->
                overlays.showConnection = false
                onCloseSettings()
                onSetPendingPairingUri(raw)
            },
            store = vm.store,
            appUpdate = state.appUpdate,
            connection = state.connMeta.forTheme(),
            onSave = { mode, pub, lan, tailscale, relay, invite, appKey ->
                vm.saveConnection(mode, pub, lan, relay, invite, appKey, tailscale)
            },
            onProbe = vm::probeHealth,
            onDismiss = { overlays.showConnection = false }
        )
    }
    pendingPairingUri?.let { rawUri ->
        PairHostSheet(
            rawUri,
            vm,
            state,
            onDismiss = { onSetPendingPairingUri(null) },
            onPaired = onRestartForHost
        )
    }
    if (overlays.showAppUpdate) {
        AppUpdateSheet(
            update = state.appUpdate,
            night = night,
            palette = palette,
            onCheckNow = { vm.checkAppUpdate(manual = true) },
            onDownloadOrInstall = vm::downloadAndInstallUpdate,
            onOpenPermissionSettings = vm::openInstallPermissionSettings,
            onDismiss = { overlays.showAppUpdate = false }
        )
    }
    if (overlays.showFixtures && state.demoTools) {
        FixtureScenarioSheet(
            current = state.fixtureScenario,
            night = night,
            palette = palette,
            onSelect = vm::setFixtureScenario,
            onDismiss = { overlays.showFixtures = false }
        )
    }
    if (overlays.heatmapSheet.first) {
        RenderRecapPanelPlugin(
            binding = RecapPanelBinding(
                snapshot = state.usageHeatmap,
                loading = state.usageHeatmapLoading,
                error = state.usageHeatmapError,
                recap = state.usageRecap,
                recapPeriod = state.usageRecapPeriod,
                recapLoading = state.usageRecapLoading,
                recapError = state.usageRecapError,
                recapUnsupported = state.usageRecapUnsupported,
                initialAgent = overlays.heatmapSheet.second,
                night = night,
                palette = palette,
                onRefresh = { vm.fetchUsageHeatmap(28) },
                onFetchRecap = { period, key, refresh -> vm.fetchUsageRecap(period, key, refresh) },
                onOpenSession = { sid ->
                    overlays.heatmapSheet = false to null
                    vm.findSessionItem(sid)?.let { target ->
                        val reading = if (vm.state.value.activeSession != null) {
                            continuity.capture()
                            continuity.reading
                        } else null
                        onOpenHeatmapSession(target, reading)
                    } ?: vm.showToast(latestLocalizedContext().getString(R.string.settings_toast_session_not_found))
                },
                onDismiss = { overlays.heatmapSheet = false to null },
            ),
            gatewayId = vm.store.hostId.ifBlank { "default" },
        )
    }
    overlays.handoffError?.let { message ->
        AdaptiveThemeBottomSheet(
            onDismissRequest = { overlays.handoffError = null },
            night = night,
            palette = palette
        ) {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                val ink = LocalUiSkinTokens.current.colors.inkPrimary
                Text(message, Modifier.weight(1f), color = ink)
                AdaptiveSheetCloseButton(night = night, inkMain = ink, onClick = { overlays.handoffError = null })
            }
        }
    }
}
