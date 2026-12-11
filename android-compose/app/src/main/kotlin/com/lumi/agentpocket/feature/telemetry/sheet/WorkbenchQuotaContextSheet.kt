package com.lumi.agentpocket

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Pure Session-Level Telemetry & Model Settings Bottom Sheet.
 * Visual-first, low-text design:
 * - Account-level quota pools live on the Home Platform cards & Platform AccountPanel.
 * - Chat sheet focuses strictly on this session's Context, KPIs, Buckets, Calls, and Model settings.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UnifiedModelQuotaContextSheet(
    state: ChatProjection,
    hasModelSettings: Boolean,
    night: Boolean,
    palette: String,
    onFetchModelSettings: () -> Unit,
    onSaveModelSettings: (String, String, (Boolean) -> Unit) -> Unit,
    onRefreshStatus: () -> Unit,
    onFetchSessionTelemetry: (String, Boolean) -> Unit = { _, _ -> },
    onLoadMoreTelemetrySteps: () -> Unit = {},
    onSelectFixtureScenario: (WorkbenchModels.FixtureScenario) -> Unit,
    onToast: (String) -> Unit = {},
    onDismiss: () -> Unit
) {
    if (state.activeSession == null) return
    AdaptiveThemeBottomSheet(
        onDismissRequest = onDismiss,
        night = night,
        palette = palette,
        glassPreset = GlassSheetPreset.DENSE_READER
    ) {
        SessionTelemetryInspectorContent(
            state = state,
            hasModelSettings = hasModelSettings,
            night = night,
            palette = palette,
            onFetchModelSettings = onFetchModelSettings,
            onSaveModelSettings = onSaveModelSettings,
            onRefreshStatus = onRefreshStatus,
            onFetchSessionTelemetry = onFetchSessionTelemetry,
            onLoadMoreTelemetrySteps = onLoadMoreTelemetrySteps,
            onSelectFixtureScenario = onSelectFixtureScenario,
            onToast = onToast,
            onDismiss = onDismiss,
            embeddedInDock = false
        )
    }
}

@Composable
internal fun SessionTelemetryInspectorContent(
    state: ChatProjection,
    hasModelSettings: Boolean,
    night: Boolean,
    palette: String,
    onFetchModelSettings: () -> Unit,
    onSaveModelSettings: (String, String, (Boolean) -> Unit) -> Unit,
    onRefreshStatus: () -> Unit,
    onFetchSessionTelemetry: (String, Boolean) -> Unit = { _, _ -> },
    onLoadMoreTelemetrySteps: () -> Unit = {},
    onSelectFixtureScenario: (WorkbenchModels.FixtureScenario) -> Unit,
    onToast: (String) -> Unit = {},
    onDismiss: () -> Unit = {},
    embeddedInDock: Boolean = false,
    modifier: Modifier = Modifier
) {
    val session = state.activeSession ?: return
    val ms = state.modelSettings
    val ctx = state.sessionContext
    val telemetry = state.sessionTelemetry
    val activeCtx = selectFreshestSessionContext(telemetry?.overview, ctx)
    val environment = telemetry?.environment ?: activeCtx?.environment
    val alerts = selectFreshestSessionAlerts(telemetry, ctx)
    val activeChanges = state.runProgress?.changes ?: state.lastCompletedRunProgress?.changes

    val theme = rememberUiSkinTokens(night, palette)
    val skinTokens = theme
    val inkSub = theme.colors.inkSecondary
    val accent = theme.colors.accent
    val warnInk = theme.colors.warn
    val dangerInk = theme.colors.danger

    var selectedTab by rememberSaveable(session.id) { mutableIntStateOf(0) } // 0=Overview, 1=Buckets, 2=Calls
    val descriptor = LocalPlatformDescriptors.current[session.agent]
    val roundController = LocalSessionRoundUsage.current?.takeIf {
        !session.id.startsWith("fixture:") &&
            descriptor?.capabilities?.contains("supportsTurnUsage") == true
    }
    val reading = roundController?.reading?.collectAsState()?.value?.takeIf { it.session.sessionId == session.id }
    if (selectedTab == 1 && roundController != null) {
        DisposableEffect(roundController, session.id) {
            roundController.open(session.id)
            onDispose { roundController.close(session.id) }
        }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { roundController.refresh() }
    }
    var showMetaInfo by remember(session.id) { mutableStateOf(false) }
    var showCodexPermissionsSheet by remember(session.id) { mutableStateOf(false) }
    var showAntigravityPermissionsSheet by remember(session.id) { mutableStateOf(false) }
    val isCodex = remember(session.agent, session.id) { isCodexSession(session.agent, session.id) }
    val isAntigravity = remember(session.agent, session.id) { isAntigravitySession(session.agent, session.id) }
    val initialDraft = remember(session.id) { ms?.let { SessionCapabilities.resolveDraftModelSelection(it) } }
    var draftModelId by remember(session.id) { mutableStateOf(initialDraft?.first.orEmpty()) }
    var draftThinking by remember(session.id) { mutableStateOf(initialDraft?.second.orEmpty()) }
    var lastSyncedKey by remember(session.id) { mutableStateOf("") }

    LaunchedEffect(session.id) {
        onFetchSessionTelemetry(state.sessionTelemetryAgentScope, false)
    }

    LaunchedEffect(ms?.revision, ms?.currentModelId, ms?.currentThinking, ms?.lastExecution, state.modelSettingsConflict) {
        val syncKey = ms?.let { "${it.revision}:${it.currentModelId}:${it.currentThinking}:${it.lastExecution?.modelId}:${it.lastExecution?.thinking}" }.orEmpty()
        if (ms != null && state.modelSettingsConflict == null && syncKey != lastSyncedKey) {
            val (resolvedModel, resolvedThinking) = SessionCapabilities.resolveDraftModelSelection(ms)
            draftModelId = resolvedModel
            draftThinking = resolvedThinking
            lastSyncedKey = syncKey
        }
    }

    Column(
        modifier = modifier
            .then(
                if (embeddedInDock) Modifier.fillMaxSize()
                else Modifier.fillMaxWidth().fillMaxHeight(0.86f)
            )
            .padding(top = 8.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        val platformLabel = localizedPlatformName(session.agent)
        val rawModelLabel = activeCtx?.modelLabel?.takeIf { it.isNotBlank() }
            ?: ms?.let { SessionCapabilities.formatModelSettingsBadge(it) }?.takeIf { it.isNotBlank() }
            ?: session.modelId.takeIf { it.isNotBlank() }
        val cleanModelLabel = rawModelLabel?.let { SessionCapabilities.formatCompactModelBadge(it) }
            ?.let { localizedModelBadgeText(it) }
        val refreshing = state.modelSettingsLoading || state.sessionTelemetryLoading ||
            (selectedTab == 1 && reading?.inRounds == true && (reading.rounds.loading || reading.agents.loading))
        val onRefreshAll = {
            lastSyncedKey = ""
            if (hasModelSettings) onFetchModelSettings()
            onRefreshStatus()
            onFetchSessionTelemetry(state.sessionTelemetryAgentScope, true)
            if (selectedTab == 1) roundController?.refresh()
        }

        if (embeddedInDock) {
            DockedTelemetryInspectorHeader(
                platformLabel = platformLabel,
                cleanModelLabel = cleanModelLabel,
                activeCtx = activeCtx,
                showMetaInfo = showMetaInfo,
                refreshing = refreshing,
                night = night,
                theme = theme,
                onToggleMetaInfo = { showMetaInfo = !showMetaInfo },
                onRefresh = onRefreshAll
            )
        } else {
            WorkbenchQuotaContextHeader(
                platformLabel = platformLabel,
                cleanModelLabel = cleanModelLabel,
                activeCtx = activeCtx,
                showMetaInfo = showMetaInfo,
                refreshing = refreshing,
                night = night,
                theme = theme,
                onToggleMetaInfo = { showMetaInfo = !showMetaInfo },
                onRefresh = onRefreshAll,
                onDismiss = onDismiss
            )
        }

        val reroutedBadgeText = if (shouldShowContextRerouteChip(cleanModelLabel, activeCtx)) {
            localizedContextReroutedBadge(activeCtx)
        } else {
            ""
        }
        WorkbenchQuotaEnvironmentStrip(
            environment = environment,
            alerts = alerts,
            reroutedBadgeText = reroutedBadgeText,
            isCodex = isCodex,
            isAntigravity = isAntigravity,
            night = night,
            theme = theme,
            warnInk = warnInk,
            dangerInk = dangerInk,
            onOpenCodexPermissions = { showCodexPermissionsSheet = true },
            onOpenAntigravityPermissions = { showAntigravityPermissionsSheet = true }
        )

        WorkbenchQuotaMetaStrip(
            visible = showMetaInfo,
            activeCtx = activeCtx,
            telemetryIndexing = telemetry?.indexing == true,
            night = night,
            theme = theme
        )

        val platformRenderer = remember(session.agent) { PlatformRendererRegistry.resolve(session.agent) }
        val showBucketsTab = roundController != null || platformRenderer.shouldShowBucketsTab(telemetry)
        val (tabs, segmentOptions) = rememberWorkbenchQuotaTabs(
            showBucketsTab = showBucketsTab,
            telemetry = telemetry,
            activeCtx = activeCtx
        )
        key(session.id) {
            CyclicSwipeTabs(
                tabCount = tabs.size,
                initialTabIndex = tabs.indexOfFirst { it.index == selectedTab }.coerceAtLeast(0),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .systemGestureExclusion()
                    .testTag("telemetry-tab-pages"),
                onTabSettled = { position -> selectedTab = tabs[position].index },
                tabBar = { motion, selectTab ->
                    Box(Modifier.padding(horizontal = 18.dp)) {
                        TelemetrySlidingSegmentedControl(
                            options = segmentOptions,
                            selectedIndex = motion.selectedIndex,
                            onSelect = selectTab,
                            cyclicMotion = motion,
                            night = night,
                            theme = theme,
                            fillMaxWidth = true,
                            horizontalPadding = 4.dp,
                            verticalPadding = 7.dp
                        )
                    }
                }
            ) { position ->
                Box(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
                    when (tabs[position].index) {
                        1 -> WorkbenchQuotaContextBucketsPane(
                            roundController = roundController,
                            reading = reading,
                            telemetry = telemetry,
                            loading = state.sessionTelemetryLoading,
                            error = state.sessionTelemetryError,
                            night = night,
                            palette = palette,
                            theme = theme
                        )
                        2 -> TelemetryStepsTabContent(
                            telemetry = telemetry,
                            selectedAgentScope = state.sessionTelemetryAgentScope,
                            loading = state.sessionTelemetryLoading,
                            loadingMore = state.sessionTelemetryLoadingMore,
                            error = state.sessionTelemetryError,
                            night = night,
                            palette = palette,
                            onLoadMoreSteps = onLoadMoreTelemetrySteps
                        )
                        else -> {
                            val overviewScroll = rememberScrollState()
                            val showOverviewRail by remember(overviewScroll) {
                                derivedStateOf { ScrollStateFastScrollMath.shouldShow(overviewScroll.maxValue) }
                            }
                            Box(Modifier.fillMaxSize()) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .verticalScroll(overviewScroll)
                                        .padding(end = if (showOverviewRail) 12.dp else 0.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    WorkbenchQuotaOverviewContent(
                                        state = state,
                                        sessionId = session.id,
                                        ctx = ctx,
                                        telemetry = telemetry,
                                        activeChanges = activeChanges,
                                        night = night,
                                        palette = palette,
                                        theme = theme,
                                        onSelectFixtureScenario = onSelectFixtureScenario,
                                        onToast = onToast
                                    ) {
                                        if (hasModelSettings || ms != null) {
                                            ModelThinkingSelectorCard(
                                                state = state,
                                                ms = ms,
                                                draftModelId = draftModelId,
                                                draftThinking = draftThinking,
                                                night = night,
                                                palette = palette,
                                                onSelectModel = { newModel, newThink ->
                                                    draftModelId = newModel
                                                    draftThinking = newThink
                                                },
                                                onSelectThinking = { draftThinking = it },
                                                onApply = {
                                                    onSaveModelSettings(draftModelId, draftThinking) { ok ->
                                                        if (ok && !embeddedInDock) onDismiss()
                                                    }
                                                }
                                            )
                                        }
                                    }
                                }
                                ScrollStateFastScroller(
                                    scrollState = overviewScroll,
                                    description = stringResource(
                                        R.string.common_fast_scroll_named,
                                        stringResource(R.string.chat_telemetry_tab_overview)
                                    ),
                                    paper = !skinTokens.capabilities.floatingChrome,
                                    night = night,
                                    secondary = inkSub,
                                    accent = accent,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCodexPermissionsSheet && isCodex) {
        CodexSessionPermissionsSheet(
            sessionId = session.id,
            night = night,
            palette = palette,
            onPermissionsUpdated = {
                onRefreshStatus()
                onFetchSessionTelemetry(state.sessionTelemetryAgentScope, true)
            },
            onToast = onToast,
            onDismiss = { showCodexPermissionsSheet = false }
        )
    }

    if (showAntigravityPermissionsSheet && isAntigravity) {
        AntigravityPermissionsSheet(
            night = night,
            palette = palette,
            onPermissionsUpdated = {
                onRefreshStatus()
                onFetchSessionTelemetry(state.sessionTelemetryAgentScope, true)
            },
            onToast = onToast,
            onDismiss = { showAntigravityPermissionsSheet = false }
        )
    }
}

@Composable
private fun DockedTelemetryInspectorHeader(
    platformLabel: String,
    cleanModelLabel: String?,
    activeCtx: WorkbenchModels.SessionContextSnapshot?,
    showMetaInfo: Boolean,
    refreshing: Boolean,
    night: Boolean,
    theme: UiSkinTokens,
    onToggleMetaInfo: () -> Unit,
    onRefresh: () -> Unit
) {
    val provider = LocalUiSurfaceProvider.current
    val skinTokens = LocalUiSkinTokens.current
    val inkMain = theme.colors.inkPrimary
    val inkSub = theme.colors.inkSecondary
    val accent = theme.colors.accent
    val metaInfoDesc = stringResource(R.string.chat_telemetry_meta_info_desc)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(
                    text = stringResource(R.string.chat_topbar_session_status),
                    fontSize = 18.sp,
                    lineHeight = 25.sp,
                    fontFamily = skinTokens.typography.titleFont,
                    fontWeight = FontWeight.Bold,
                    color = inkMain
                )
                if (activeCtx != null) {
                    TelemetryObservationBadge(activeCtx.status, activeCtx.observedAt, night)
                }
            }
            val subTitle = if (!cleanModelLabel.isNullOrBlank()) "$platformLabel · $cleanModelLabel" else platformLabel
            Text(subTitle, fontSize = 11.5.sp, color = inkSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }

        val headerBtnSize = if (skinTokens.capabilities.floatingChrome) 32.dp else 30.dp
        val headerBtnShape = skinTokens.shapes.control
        if (activeCtx != null) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = with(provider) {
                    Modifier
                        .size(headerBtnSize)
                        .controlPillSurface(
                            tokens = skinTokens,
                            shape = headerBtnShape,
                            active = showMetaInfo,
                            tint = accent
                        )
                }
                    .semantics { contentDescription = metaInfoDesc }
                    .clickable(role = Role.Button, onClick = onToggleMetaInfo)
            ) {
                Text(
                    text = "i",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (showMetaInfo) accent else inkSub
                )
            }
            Spacer(Modifier.width(6.dp))
        }

        AdaptiveSheetRefreshButton(
            refreshing = refreshing,
            theme = theme,
            onClick = onRefresh
        )
    }
}

/**
 * Dedicated Quick Model & Thinking Effort Switcher Bottom Sheet (opened by tapping the top-bar Model pill).
 */
@Composable
internal fun QuickModelThinkingSheet(
    state: ChatProjection,
    night: Boolean,
    palette: String,
    onFetchModelSettings: () -> Unit,
    onSaveModelSettings: (String, String, (Boolean) -> Unit) -> Unit,
    onDismiss: () -> Unit
) {
    val session = state.activeSession ?: return
    val ms = state.modelSettings
    val theme = rememberUiSkinTokens(night, palette)

    val initialDraft = remember(session.id) { ms?.let { SessionCapabilities.resolveDraftModelSelection(it) } }
    var draftModelId by remember(session.id) { mutableStateOf(initialDraft?.first.orEmpty()) }
    var draftThinking by remember(session.id) { mutableStateOf(initialDraft?.second.orEmpty()) }
    var lastSyncedKey by remember(session.id) { mutableStateOf("") }

    LaunchedEffect(session.id) {
        onFetchModelSettings()
    }
    LaunchedEffect(ms?.revision, ms?.currentModelId, ms?.currentThinking, ms?.lastExecution, state.modelSettingsConflict) {
        val syncKey = ms?.let { "${it.revision}:${it.currentModelId}:${it.currentThinking}:${it.lastExecution?.modelId}:${it.lastExecution?.thinking}" }.orEmpty()
        if (ms != null && state.modelSettingsConflict == null && syncKey != lastSyncedKey) {
            val (resolvedModel, resolvedThinking) = SessionCapabilities.resolveDraftModelSelection(ms)
            draftModelId = resolvedModel
            draftThinking = resolvedThinking
            lastSyncedKey = syncKey
        }
    }

    AdaptiveThemeBottomSheet(
        onDismissRequest = onDismiss,
        night = night,
        palette = palette,
        glassPreset = GlassSheetPreset.LIGHT_ACTION
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            QuickModelThinkingSheetHeader(
                agent = session.agent,
                ms = ms,
                loading = state.modelSettingsLoading,
                night = night,
                theme = theme,
                onRefresh = {
                    lastSyncedKey = ""
                    onFetchModelSettings()
                },
                onDismiss = onDismiss
            )

            ModelThinkingSelectorCard(
                state = state,
                ms = ms,
                draftModelId = draftModelId,
                draftThinking = draftThinking,
                night = night,
                palette = palette,
                onSelectModel = { newModel, newThink ->
                    draftModelId = newModel
                    draftThinking = newThink
                },
                onSelectThinking = { draftThinking = it },
                onApply = {
                    onSaveModelSettings(draftModelId, draftThinking) { ok ->
                        if (ok) onDismiss()
                    }
                }
            )
        }
    }
}

@Composable
private fun ModelThinkingSelectorCard(
    state: ChatProjection,
    ms: SessionCapabilities.ModelSettingsState?,
    draftModelId: String,
    draftThinking: String,
    night: Boolean,
    palette: String,
    onSelectModel: (String, String) -> Unit,
    onSelectThinking: (String) -> Unit,
    onApply: () -> Unit
) {
    ModelThinkingSelectorCardContent(
        state = state,
        ms = ms,
        draftModelId = draftModelId,
        draftThinking = draftThinking,
        night = night,
        palette = palette,
        onSelectModel = onSelectModel,
        onSelectThinking = onSelectThinking,
        onApply = onApply
    )
}
