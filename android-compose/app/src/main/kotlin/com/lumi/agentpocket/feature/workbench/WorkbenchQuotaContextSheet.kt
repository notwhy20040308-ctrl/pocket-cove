package com.lumi.agentpocket

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle

/**
 * Pure Session-Level Telemetry & Model Settings Bottom Sheet.
 * Visual-first, low-text design:
 * - Account-level quota pools live on the Home Platform cards & Platform AccountPanel.
 * - Chat sheet focuses strictly on this session's Context, KPIs, Buckets, Calls, and Model settings.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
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
    val session = state.activeSession ?: return
    val androidCtx = LocalContext.current
    val ms = state.modelSettings
    val ctx = state.sessionContext
    val telemetry = state.sessionTelemetry
    val activeCtx = selectFreshestSessionContext(telemetry?.overview, ctx)
    val environment = telemetry?.environment ?: activeCtx?.environment
    val alerts = selectFreshestSessionAlerts(telemetry, ctx)
    val activeChanges = state.runProgress?.changes ?: state.lastCompletedRunProgress?.changes

    val theme = rememberAdaptiveSheetTokens(night, palette)
    val paper = theme.paper
    val inkMain = theme.inkMain
    val inkSub = theme.inkSub
    val accent = theme.accent
    val glassEdge = theme.edge
    val warnInk = if (paper) JournalPaper.warn(night) else DreamColors.Warn
    val dangerInk = if (paper) JournalPaper.margin(night) else DreamColors.Danger
    val onAccentInk = if (paper) JournalPaper.onSeal(night) else Color.White

    var selectedTab by androidx.compose.runtime.saveable.rememberSaveable(session.id) { mutableIntStateOf(0) } // 0=概览, 1=构成, 2=调用
    val roundController = LocalSessionRoundUsage.current?.takeIf {
        !session.id.startsWith("fixture:") &&
            PlatformRendererRegistry.resolve(session.agent).platformId in setOf("codex", "antigravity")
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
    var draftModelId by remember(session.id) { mutableStateOf(ms?.currentModelId.orEmpty()) }
    var draftThinking by remember(session.id) { mutableStateOf(ms?.currentThinking.orEmpty()) }
    var lastSyncedRevision by remember(session.id) { mutableStateOf("") }

    LaunchedEffect(session.id) {
        onFetchSessionTelemetry(state.sessionTelemetryAgentScope, false)
    }

    LaunchedEffect(ms?.revision, ms?.currentModelId, ms?.currentThinking, state.modelSettingsConflict) {
        if (ms != null && state.modelSettingsConflict == null && ms.revision != lastSyncedRevision) {
            draftModelId = ms.currentModelId
            draftThinking = ms.currentThinking
            lastSyncedRevision = ms.revision
        }
    }

    AdaptiveThemeBottomSheet(
        onDismissRequest = onDismiss,
        night = night,
        palette = palette,
        glassPreset = GlassSheetPreset.DENSE_READER
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.86f)
                .padding(top = 8.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Minimal Header: Session Title + Info Toggle + Refresh + Close
            val pillShape = if (paper) RoundedCornerShape(6.dp) else ContinuousCapsule
            val metaInfoDesc = stringResource(R.string.chat_telemetry_meta_info_desc)
            val platformLabel = localizedPlatformName(session.agent)
            val rawModelLabel = activeCtx?.modelLabel?.takeIf { it.isNotBlank() }
                ?: ms?.let { SessionCapabilities.formatModelSettingsBadge(it) }?.takeIf { it.isNotBlank() }
                ?: session.modelId.takeIf { it.isNotBlank() }
            val cleanModelLabel = rawModelLabel?.let { SessionCapabilities.formatCompactModelBadge(it) }
                ?.let { localizedModelBadgeText(it) }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text(stringResource(R.string.chat_topbar_session_status), fontSize = 18.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold, color = inkMain)
                        if (activeCtx != null) {
                            TelemetryObservationBadge(activeCtx.status, activeCtx.observedAt, night)
                        }
                    }
                    val subTitle = if (!cleanModelLabel.isNullOrBlank()) "$platformLabel · $cleanModelLabel" else platformLabel
                    Text(subTitle, fontSize = 11.5.sp, color = inkSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }

                // Subtle Metadata Toggle (exact same size & shape as Refresh and Close buttons)
                val headerBtnSize = if (theme.paper) 30.dp else 32.dp
                val headerBtnShape = if (theme.paper) RoundedCornerShape(6.dp) else CircleShape
                val headerBtnBorder = if (theme.paper) 0.8.dp else 0.85.dp
                if (activeCtx != null) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(headerBtnSize)
                            .clip(headerBtnShape)
                            .background(if (showMetaInfo) accent.copy(alpha = 0.18f) else theme.pillIdleBg)
                            .border(headerBtnBorder, if (showMetaInfo) accent.copy(alpha = 0.42f) else glassEdge, headerBtnShape)
                            .semantics { contentDescription = metaInfoDesc }
                            .clickable(role = Role.Button) { showMetaInfo = !showMetaInfo }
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

                val refreshing = state.modelSettingsLoading || state.sessionTelemetryLoading ||
                    (selectedTab == 1 && reading?.inRounds == true && (reading.rounds.loading || reading.agents.loading))
                AdaptiveSheetRefreshButton(
                    refreshing = refreshing,
                    theme = theme,
                    onClick = {
                        lastSyncedRevision = ""
                        if (hasModelSettings) onFetchModelSettings()
                        onRefreshStatus()
                        onFetchSessionTelemetry(state.sessionTelemetryAgentScope, true)
                        if (selectedTab == 1) roundController?.refresh()
                    }
                )
                Spacer(Modifier.width(6.dp))
                AdaptiveSheetCloseButton(night = night, inkMain = inkMain, onClick = onDismiss)
            }

            // Adaptive-wrap Work Environment Anchor & Alert Micro-Badges (never clips trailing project chips)
            val modeLabel = when (environment?.mode?.lowercase(java.util.Locale.ROOT)) {
                "plan" -> stringResource(R.string.chat_telemetry_mode_plan)
                "default" -> stringResource(R.string.chat_telemetry_mode_default)
                else -> environment?.mode?.takeIf { it.isNotBlank() }
            }
            val personaLabel = environment?.personaRevision?.let {
                stringResource(R.string.chat_telemetry_persona_rev, it)
            }
            val nonPermEnvChips = remember(environment, modeLabel, personaLabel) {
                buildList {
                    environment?.workspace?.takeIf { it.isNotBlank() }?.let { add(it) }
                    val branch = environment?.branch
                    if (!branch.isNullOrBlank()) {
                        add(if (environment.worktree) "worktree · $branch" else branch)
                    } else if (environment?.worktree == true) {
                        add("worktree")
                    }
                    modeLabel?.let { add(it) }
                    personaLabel?.let { add(it) }
                }
            }
            val agyGlobalSnap by AntigravityGlobalPermissionsStore.snapshot.collectAsState()
            val rawPermission = (if (isAntigravity) agyGlobalSnap?.permissionMode else null)
                ?: environment?.permission?.trim().orEmpty()
            val permModeRes = resolveCodexPermissionModeLabelRes(rawPermission)
            val permissionChipLabel = when {
                permModeRes != null -> stringResource(permModeRes)
                rawPermission.isNotEmpty() -> rawPermission
                isCodex -> stringResource(R.string.chat_codex_perm_pill_manage)
                isAntigravity -> stringResource(R.string.chat_composer_perm_agy_default)
                else -> null
            }
            val reroutedBadgeText = if (shouldShowContextRerouteChip(cleanModelLabel, activeCtx)) {
                localizedContextReroutedBadge(activeCtx)
            } else {
                ""
            }
            if (nonPermEnvChips.isNotEmpty() || permissionChipLabel != null || alerts.isNotEmpty() || reroutedBadgeText.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp)
                ) {
                    if (reroutedBadgeText.isNotEmpty()) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .clip(pillShape)
                                .background(
                                    if (paper) JournalPaper.note(night)
                                    else warnInk.copy(alpha = if (night) 0.18f else 0.11f)
                                )
                                .border(0.75.dp, warnInk.copy(alpha = if (night) 0.42f else 0.34f), pillShape)
                                .padding(horizontal = 9.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = reroutedBadgeText,
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = warnInk,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    alerts.forEach { alert ->
                        val col = if (alert.severity == "danger") dangerInk else warnInk
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .clip(pillShape)
                                .background(
                                    if (paper) JournalPaper.note(night)
                                    else col.copy(alpha = if (night) 0.20f else 0.12f)
                                )
                                .border(0.75.dp, col.copy(alpha = 0.36f), pillShape)
                                .padding(horizontal = 9.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = localizedTelemetryAlertLabel(alert),
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = col,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    nonPermEnvChips.forEach { chip ->
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .clip(pillShape)
                                .background(theme.insetBg)
                                .border(0.75.dp, hubContainerBorderColor(night, theme), pillShape)
                                .padding(horizontal = 9.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = chip,
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = inkSub,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (permissionChipLabel != null) {
                        if (isCodex || isAntigravity) {
                            val permDesc = stringResource(
                                if (isAntigravity) R.string.chat_agy_perm_pill_desc else R.string.chat_codex_perm_pill_desc,
                                permissionChipLabel
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier
                                    .clip(pillShape)
                                    .background(accent.copy(alpha = if (night) 0.18f else 0.10f))
                                    .border(0.85.dp, accent.copy(alpha = if (night) 0.44f else 0.32f), pillShape)
                                    .semantics { contentDescription = permDesc }
                                    .clickable(role = Role.Button) {
                                        if (isAntigravity) showAntigravityPermissionsSheet = true
                                        else showCodexPermissionsSheet = true
                                    }
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = permissionChipLabel,
                                    fontSize = 11.sp,
                                    lineHeight = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = accent,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "›",
                                    fontSize = 12.sp,
                                    lineHeight = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = accent.copy(alpha = 0.85f),
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        } else {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .clip(pillShape)
                                    .background(theme.insetBg)
                                    .border(0.75.dp, hubContainerBorderColor(night, theme), pillShape)
                                    .padding(horizontal = 9.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = permissionChipLabel,
                                    fontSize = 11.sp,
                                    lineHeight = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = inkSub,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            // Collapsible Source / Basis Metadata Strip (only shown when user taps "i")
            AnimatedVisibility(
                visible = showMetaInfo && activeCtx != null,
                modifier = Modifier.padding(horizontal = 18.dp)
            ) {
                activeCtx?.let { info ->
                    val obs = PocketModels.shortTime(info.observedAt)
                    val basisText = when (info.inputBasis) {
                        "excludes_cache_read" -> stringResource(R.string.chat_telemetry_basis_excludes_cache)
                        "includes_cache_read" -> stringResource(R.string.chat_telemetry_basis_includes_cache)
                        else -> ""
                    }
                    val sourcePart = stringResource(R.string.chat_telemetry_source, info.source)
                    val updatedPart = if (obs.isNotEmpty()) stringResource(R.string.chat_telemetry_updated_at, obs) else ""
                    val indexingPart = if (info.indexing || telemetry?.indexing == true) stringResource(R.string.chat_telemetry_indexing) else ""
                    val parts = buildList {
                        add(sourcePart)
                        if (basisText.isNotEmpty()) add(basisText)
                        if (updatedPart.isNotEmpty()) add(updatedPart)
                        if (indexingPart.isNotEmpty()) add(indexingPart)
                    }
                    val metaShape = if (theme.paper) RoundedCornerShape(8.dp) else ContinuousRoundedRectangle(12.dp)
                    Surface(
                        shape = metaShape,
                        color = theme.insetBg,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(0.75.dp, hubContainerBorderColor(night, theme), metaShape)
                    ) {
                        Text(
                            text = parts.joinToString(" · "),
                            fontSize = 11.sp,
                            color = inkSub,
                            lineHeight = 16.sp,
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp)
                        )
                    }
                }
            }

            // Clear Segmented Selector: 概览 / (上下文 if supported) / 调用明细 [N] — zero ellipsis on 360dp narrow screens
            val platformRenderer = remember(session.agent) { PlatformRendererRegistry.resolve(session.agent) }
            val showBucketsTab = roundController != null || platformRenderer.shouldShowBucketsTab(telemetry)
            val stepCountBadge = remember(
                telemetry?.rangeSummaries?.all?.callCount,
                telemetry?.stepsPage?.totalCount,
                activeCtx?.calls?.total
            ) {
                SessionTelemetryModels.formatTabCountBadge(
                    telemetry?.rangeSummaries?.all?.callCount
                        ?: telemetry?.stepsPage?.totalCount
                        ?: activeCtx?.calls?.total
                )
            }
            val tabOverviewLabel = stringResource(R.string.chat_telemetry_tab_overview)
            val tabContextLabel = stringResource(R.string.chat_telemetry_tab_context)
            val tabCallsLabel = stringResource(R.string.chat_telemetry_tab_calls)
            val tabs = remember(showBucketsTab, stepCountBadge, tabOverviewLabel, tabContextLabel, tabCallsLabel) {
                buildList {
                    add(TelemetryTabItem(index = 0, label = tabOverviewLabel, badge = "", weight = if (showBucketsTab) 0.85f else 1f))
                    if (showBucketsTab) {
                        add(TelemetryTabItem(index = 1, label = tabContextLabel, badge = "", weight = 0.95f))
                    }
                    add(
                        TelemetryTabItem(
                            index = 2,
                            label = tabCallsLabel,
                            badge = stepCountBadge,
                            weight = if (showBucketsTab) 1.20f else 1f
                        )
                    )
                }
            }
            val segmentOptions = remember(tabs) {
                tabs.map { tab ->
                    TelemetrySegmentOption(
                        key = "tab_${tab.index}",
                        label = tab.label,
                        badge = tab.badge,
                        weight = tab.weight
                    )
                }
            }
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
                            1 -> {
                                Column(
                                    modifier = Modifier.fillMaxSize(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (roundController != null) {
                                        val window = stringResource(R.string.chat_round_window)
                                        val rounds = stringResource(R.string.chat_round_by_round)
                                        val views = remember(window, rounds) {
                                            listOf(TelemetrySegmentOption("window", window), TelemetrySegmentOption("rounds", rounds))
                                        }
                                        TelemetrySlidingSegmentedControl(
                                            options = views,
                                            selectedIndex = if (reading?.inRounds == true) 1 else 0,
                                            onSelect = { roundController.selectView(it == 1) },
                                            night = night,
                                            theme = theme
                                        )
                                    }
                                    if (reading?.inRounds == true) {
                                        key(reading.session) {
                                            SessionRoundUsageTab(
                                                reading = reading,
                                                controller = roundController,
                                                theme = theme,
                                                night = night,
                                                palette = palette,
                                                modifier = Modifier.weight(1f),
                                                telemetry = telemetry
                                            )
                                        }
                                    } else {
                                        val bucketsScroll = rememberScrollState()
                                        val showBucketsRail by remember(bucketsScroll) {
                                            derivedStateOf { ScrollStateFastScrollMath.shouldShow(bucketsScroll.maxValue) }
                                        }
                                        Box(Modifier.weight(1f).fillMaxWidth()) {
                                            Column(
                                                Modifier
                                                    .fillMaxSize()
                                                    .verticalScroll(bucketsScroll)
                                                    .padding(end = if (showBucketsRail) 12.dp else 0.dp)
                                            ) {
                                                ContextBucketsTabContent(
                                                    telemetry = telemetry,
                                                    loading = state.sessionTelemetryLoading,
                                                    error = state.sessionTelemetryError,
                                                    night = night,
                                                    palette = palette
                                                )
                                            }
                                            ScrollStateFastScroller(
                                                scrollState = bucketsScroll,
                                                description = stringResource(
                                                    R.string.common_fast_scroll_named,
                                                    stringResource(R.string.chat_round_window)
                                                ),
                                                paper = paper,
                                                night = night,
                                                secondary = inkSub,
                                                accent = accent,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                        }
                                    }
                                }
                            }
                            2 -> {
                                TelemetryStepsTabContent(
                                    telemetry = telemetry,
                                    selectedAgentScope = state.sessionTelemetryAgentScope,
                                    loading = state.sessionTelemetryLoading,
                                    loadingMore = state.sessionTelemetryLoadingMore,
                                    error = state.sessionTelemetryError,
                                    night = night,
                                    palette = palette,
                                    onLoadMoreSteps = onLoadMoreTelemetrySteps
                                )
                            }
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
                                        // Demo / Fixture Switcher (only shown in explicit dev fixture mode, hidden in A3 Offline Demo)
                                        if (state.demoTools && session.id.startsWith("fixture:") && !WorkbenchFixtures.isOfflineDemoSessionId(session.id)) {
                                            LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                                items(WorkbenchModels.FixtureScenario.entries) { sc ->
                                                    val selected = state.fixtureScenario == sc
                                                    Box(
                                                        modifier = Modifier
                                                            .clip(pillShape)
                                                            .background(if (selected) accent else theme.cardBg)
                                                            .border(0.85.dp, if (selected) Color.Transparent else glassEdge, pillShape)
                                                            .clickable { onSelectFixtureScenario(sc) }
                                                            .padding(horizontal = 10.dp, vertical = 5.dp)
                                                    ) {
                                                        Text(
                                                            text = sc.label,
                                                            fontSize = 11.sp,
                                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                            color = if (selected) onAccentInk else inkMain
                                                        )
                                                    }
                                                }
                                            }
                                        }

                                        // 1. Visual-First Context & 2x2 KPI Hero Card
                                        SessionTelemetryKpiCard(
                                            ctx = ctx,
                                            telemetry = telemetry,
                                            loading = state.sessionTelemetryLoading,
                                            night = night,
                                            palette = palette
                                        )

                                        // 1b. Collapsible Current-Turn Changes & Artifacts Capsule (shown only when non-empty)
                                        RunChangesCapsule(
                                            changes = activeChanges,
                                            night = night,
                                            palette = palette,
                                            defaultExpanded = false,
                                            onCopyPath = { label, text ->
                                                val cm = androidCtx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                                cm.setPrimaryClip(ClipData.newPlainText(label, text))
                                                onToast(androidCtx.getString(R.string.chat_telemetry_copied_label, label))
                                            }
                                        )

                                        // 2. Compact Model & Thinking Selector (only shown for sessions with model settings)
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
                                                        if (ok) onDismiss()
                                                    }
                                                }
                                            )
                                        }
                                    }
                                    ScrollStateFastScroller(
                                        scrollState = overviewScroll,
                                        description = stringResource(
                                            R.string.common_fast_scroll_named,
                                            stringResource(R.string.chat_telemetry_tab_overview)
                                        ),
                                        paper = paper,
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

private val REROUTE_PAREN_SUFFIX_REGEX = Regex("""\s*\([^)]*\)\s*$""")
private val REROUTE_EFFORT_SUFFIX_REGEX = Regex("""(?i)(?:[\s._-]+(?:thinking|xhigh|high|medium|med|low|minimal|max|fast|default))+$""")
private val REROUTE_NON_ALNUM_REGEX = Regex("""[^a-z0-9]+""")

internal fun canonicalRerouteModelKey(raw: String?): String {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return ""
    val compact = SessionCapabilities.formatCompactModelBadge(trimmed).ifBlank { trimmed }
    val beforeDot = compact.substringBefore(" · ").trim()
    val noParens = beforeDot.replace(REROUTE_PAREN_SUFFIX_REGEX, "").trim()
    val noEffort = noParens.replace(REROUTE_EFFORT_SUFFIX_REGEX, "").trim()
    val candidate = noEffort.ifBlank { noParens.ifBlank { beforeDot } }
    return candidate.lowercase(java.util.Locale.ROOT).replace(REROUTE_NON_ALNUM_REGEX, "")
}

/**
 * Returns true only when the actual routed model genuinely differs from BOTH the requested model
 * and the model label already displayed in the sheet header (eliminating duplicate route chips like
 * "Actual Route · Gemini 4 Neon" when header already displays "Gemini 4 Neon").
 */
internal fun shouldShowContextRerouteChip(
    displayedModelLabel: String?,
    ctx: WorkbenchModels.SessionContextSnapshot?
): Boolean {
    if (ctx == null || !ctx.isModelRerouted()) return false
    val actualKey = canonicalRerouteModelKey(ctx.actualModelId)
    if (actualKey.isEmpty()) return false
    val requestedKey = canonicalRerouteModelKey(ctx.requestedModelId)
    if (requestedKey.isNotEmpty() && requestedKey == actualKey) return false
    val ctxLabelKey = canonicalRerouteModelKey(ctx.modelLabel)
    if (ctxLabelKey.isNotEmpty() && ctxLabelKey == actualKey) return false
    val displayedKey = canonicalRerouteModelKey(displayedModelLabel)
    if (displayedKey.isNotEmpty() && displayedKey == actualKey) return false
    return true
}

private data class TelemetryTabItem(
    val index: Int,
    val label: String,
    val badge: String,
    val weight: Float
)

/**
 * Pure icon-only sheet header refresh button matching `[i]` and `[×]` dimensions identically:
 * - Liquid Glass: 32.dp CircleShape, 16.dp Refresh vector icon.
 * - Paper Journal: 30.dp RoundedCornerShape(6.dp), 15.dp Refresh vector icon (0 GlassProbe hits).
 * - Smooth spin animation runs ONLY while `refreshing == true` (zero idle frame loop).
 */
@Composable
private fun AdaptiveSheetRefreshButton(
    refreshing: Boolean,
    theme: AdaptiveSheetTokens,
    onClick: () -> Unit
) {
    val size = if (theme.paper) 30.dp else 32.dp
    val iconSize = if (theme.paper) 15.dp else 16.dp
    val shape = if (theme.paper) RoundedCornerShape(6.dp) else CircleShape
    val borderWidth = if (theme.paper) 0.8.dp else 0.85.dp
    val rotationDeg = if (refreshing) {
        val transition = rememberInfiniteTransition(label = "sheet_refresh_spin")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "sheet_refresh_angle"
        ).value
    } else {
        0f
    }
    val refreshDesc = stringResource(R.string.common_refresh)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size)
            .clip(shape)
            .background(theme.pillIdleBg)
            .border(borderWidth, theme.edge, shape)
            .semantics { contentDescription = refreshDesc }
            .clickable(enabled = !refreshing, role = Role.Button, onClick = onClick)
    ) {
        Icon(
            imageVector = Icons.Rounded.Refresh,
            contentDescription = null,
            tint = if (refreshing) theme.accent else theme.inkMain,
            modifier = Modifier
                .size(iconSize)
                .graphicsLayer { rotationZ = rotationDeg }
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
    val theme = rememberAdaptiveSheetTokens(night, palette)
    val inkMain = theme.inkMain
    val inkSub = theme.inkSub
    val glassEdge = theme.edge

    var draftModelId by remember(session.id) { mutableStateOf(ms?.let { SessionCapabilities.resolveActiveProfileOptionId(it) }.orEmpty()) }
    var draftThinking by remember(session.id) { mutableStateOf(ms?.currentThinking?.ifBlank { ms.lastExecution?.thinking.orEmpty() }.orEmpty()) }
    var lastSyncedKey by remember(session.id) { mutableStateOf("") }

    LaunchedEffect(session.id) {
        onFetchModelSettings()
    }
    LaunchedEffect(ms?.revision, ms?.currentModelId, ms?.currentThinking, ms?.lastExecution, state.modelSettingsConflict) {
        val syncKey = ms?.let { "${it.revision}:${it.currentModelId}:${it.currentThinking}:${it.lastExecution?.modelId}:${it.lastExecution?.thinking}" }.orEmpty()
        if (ms != null && state.modelSettingsConflict == null && syncKey != lastSyncedKey) {
            draftModelId = SessionCapabilities.resolveActiveProfileOptionId(ms)
            draftThinking = ms.currentThinking.ifBlank { ms.lastExecution?.thinking.orEmpty() }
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
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.chat_model_sheet_title),
                        fontSize = 18.sp,
                        fontFamily = if (theme.paper) FontFamily.Serif else FontFamily.Default,
                        fontWeight = FontWeight.Bold,
                        color = inkMain,
                        maxLines = 1
                    )
                    val subtitle = remember(session.agent, ms?.writable) {
                        SessionCapabilities.formatModelSheetSubtitle(session.agent, ms)
                    }
                    Text(
                        text = subtitle,
                        fontSize = 11.5.sp,
                        color = inkSub,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                AdaptiveSheetRefreshButton(
                    refreshing = state.modelSettingsLoading,
                    theme = theme,
                    onClick = {
                        lastSyncedKey = ""
                        onFetchModelSettings()
                    }
                )
                Spacer(Modifier.width(6.dp))
                AdaptiveSheetCloseButton(night = night, inkMain = inkMain, onClick = onDismiss)
            }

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

@OptIn(ExperimentalLayoutApi::class)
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
    val theme = rememberAdaptiveSheetTokens(night, palette)
    val paper = theme.paper
    val inkMain = theme.inkMain
    val inkSub = theme.inkSub
    val accent = theme.accent
    val glassEdge = hubContainerBorderColor(night, theme)
    val chipShape = if (paper) RoundedCornerShape(6.dp) else ContinuousCapsule
    val warnInk = if (paper) JournalPaper.warn(night) else DreamColors.Warn
    val dangerInk = if (paper) JournalPaper.margin(night) else DreamColors.Danger
    val liveInk = if (paper) JournalPaper.pine(night) else DreamColors.Live
    val onAccentInk = if (paper) JournalPaper.onSeal(night) else Color.White
    val agent = state.activeSession?.agent.orEmpty()

    HubGroupCard(night = night, theme = theme) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.chat_model_switch_title), fontSize = 13.5.sp, fontWeight = FontWeight.Bold, color = inkMain, modifier = Modifier.weight(1f))
                if (ms != null) {
                    val statusTag = stringResource(
                        when {
                            ms.writable -> R.string.chat_model_status_writable
                            ms.availability == "read_only" -> R.string.chat_model_status_readonly
                            ms.availability == "unavailable" -> R.string.chat_model_status_unavailable
                            else -> R.string.chat_model_status_unsupported
                        }
                    )
                    val statusCol = if (ms.writable) liveInk else inkSub
                    val statusBadgeShape = if (paper) RoundedCornerShape(4.dp) else ContinuousCapsule
                    Surface(
                        shape = statusBadgeShape,
                        color = statusCol.copy(alpha = if (night) 0.18f else 0.11f)
                    ) {
                        Text(
                            text = statusTag,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = statusCol,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            if (state.modelSettingsConflict != null) {
                Surface(
                    shape = if (paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(11.dp),
                    color = if (paper) JournalPaper.note(night) else warnInk.copy(alpha = 0.14f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = state.modelSettingsConflict,
                        fontSize = 11.sp,
                        color = warnInk,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                }
            }

            if (ms == null) {
                if (SessionCapabilities.isRelayRouteBlocked(state.modelSettingsError)) {
                    Surface(
                        shape = if (paper) RoundedCornerShape(8.dp) else ContinuousRoundedRectangle(14.dp),
                        color = if (paper) JournalPaper.note(night) else warnInk.copy(alpha = if (night) 0.16f else 0.10f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.chat_model_relay_blocked_title),
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = warnInk
                            )
                            Text(
                                text = stringResource(R.string.chat_model_relay_blocked_body),
                                fontSize = 11.5.sp,
                                color = inkSub,
                                lineHeight = 17.sp
                            )
                        }
                    }
                } else {
                    Text(
                        text = state.modelSettingsError ?: stringResource(R.string.common_loading),
                        fontSize = 12.sp,
                        color = if (state.modelSettingsError != null) dangerInk else inkSub
                    )
                }
            } else if (ms.options.isEmpty()) {
                val hint = stringResource(
                    when {
                        ms.availability == "unsupported" && agent == "codex" -> R.string.chat_model_empty_codex_unsupported
                        ms.availability == "read_only" -> R.string.chat_model_empty_readonly
                        else -> R.string.chat_model_empty_default
                    }
                )
                Text(text = hint, fontSize = 12.sp, color = inkSub, lineHeight = 18.sp)
            } else if (ms.controls.thinking == "profile" && ms.options.all { it.thinking.isEmpty() }) {
                // Grouped Profile Selector (e.g. Antigravity: Gemini 4 Neon + High/XHigh/Medium/Low)
                val families = remember(ms.options) { SessionCapabilities.groupProfileOptions(ms.options) }
                val activeFamily = families.firstOrNull { g -> g.variants.any { it.optionId == draftModelId } }
                    ?: families.firstOrNull()

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    families.forEach { family ->
                        val selected = family.familyLabel == activeFamily?.familyLabel
                        val pickVariant = family.variants.firstOrNull { it.effortKey == "high" }
                            ?: family.variants.firstOrNull()
                        Box(
                            modifier = Modifier
                                .clip(chipShape)
                                .background(if (selected) accent else theme.insetBg)
                                .border(0.85.dp, if (selected) Color.Transparent else glassEdge, chipShape)
                                .clickable(enabled = ms.writable && pickVariant != null) {
                                    pickVariant?.let { onSelectModel(it.optionId, "") }
                                }
                                .padding(horizontal = 11.dp, vertical = 5.5.dp)
                        ) {
                            Text(
                                text = family.familyLabel,
                                fontSize = 11.5.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) Color.White else inkMain
                            )
                        }
                    }
                }

                val variants = activeFamily?.variants?.filter { it.effortLabel.isNotBlank() }.orEmpty()
                if (variants.isNotEmpty()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.chat_model_thinking_tier), fontSize = 11.sp, color = inkSub)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(variants, key = { it.optionId }) { v ->
                                val selected = v.optionId == draftModelId
                                Box(
                                    modifier = Modifier
                                        .clip(chipShape)
                                        .background(if (selected) accent else theme.insetBg)
                                        .border(0.85.dp, if (selected) Color.Transparent else glassEdge, chipShape)
                                        .clickable(enabled = ms.writable) { onSelectModel(v.optionId, "") }
                                        .padding(horizontal = 11.dp, vertical = 5.dp)
                                ) {
                                    Text(
                                        text = v.effortLabel,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) Color.White else inkMain
                                    )
                                }
                            }
                        }
                    }
                }

                if (!ms.writable) {
                    Text(
                        text = stringResource(R.string.chat_model_readonly_hint),
                        fontSize = 11.sp,
                        color = inkSub,
                        lineHeight = 16.sp
                    )
                }
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    ms.options.forEach { opt ->
                        val selected = opt.id == draftModelId
                        Box(
                            modifier = Modifier
                                .semantics { contentDescription = "model_opt:${opt.id}" }
                                .clip(chipShape)
                                .background(if (selected) accent else theme.insetBg)
                                .border(0.85.dp, if (selected) Color.Transparent else glassEdge, chipShape)
                                .clickable(enabled = ms.writable) {
                                    onSelectModel(opt.id, SessionCapabilities.resolveThinkingForModel(opt, draftThinking))
                                }
                                .padding(horizontal = 11.dp, vertical = 5.5.dp)
                        ) {
                            Text(
                                text = opt.label,
                                fontSize = 11.5.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) Color.White else inkMain
                            )
                        }
                    }
                }

                val activeOpt = ms.options.firstOrNull { it.id == draftModelId } ?: ms.options.firstOrNull()
                val thinkOptions = activeOpt?.thinking.orEmpty()
                if (thinkOptions.isNotEmpty()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.chat_model_thinking_label), fontSize = 11.sp, color = inkSub)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(thinkOptions, key = { it.value }) { tOpt ->
                                val selected = tOpt.value == draftThinking
                                Box(
                                    modifier = Modifier
                                        .semantics { contentDescription = "thinking_opt:${tOpt.value}" }
                                        .clip(chipShape)
                                        .background(if (selected) accent else theme.insetBg)
                                        .border(0.85.dp, if (selected) Color.Transparent else glassEdge, chipShape)
                                        .clickable(enabled = ms.writable) { onSelectThinking(tOpt.value) }
                                        .padding(horizontal = 11.dp, vertical = 5.dp)
                                ) {
                                    Text(
                                        text = tOpt.label,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) Color.White else inkMain
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (ms != null && ms.writable && ms.options.isNotEmpty()) {
                val changed = draftModelId != ms.currentModelId || draftThinking != ms.currentThinking
                val scopeHint = stringResource(
                    remember(agent, ms.scope) {
                        PlatformRendererRegistry.resolve(agent).modelScopeHintRes(ms.scope)
                    }
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp)
                ) {
                    Text(
                        text = scopeHint,
                        fontSize = 11.5.sp,
                        color = inkSub,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    val saveModelDesc = stringResource(R.string.chat_model_save_desc)
                    Surface(
                        shape = chipShape,
                        color = if (changed || state.modelSettingsConflict != null) accent else accent.copy(alpha = 0.55f),
                        modifier = Modifier
                            .semantics { contentDescription = saveModelDesc }
                            .clip(chipShape)
                            .clickable(enabled = !state.modelSettingsSaving, onClick = onApply)
                    ) {
                        Text(
                            text = stringResource(if (state.modelSettingsSaving) R.string.chat_model_saving else R.string.chat_model_apply),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = onAccentInk,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 7.5.dp)
                        )
                    }
                }
            }
        }
    }
}
