package com.lumi.agentpocket

import com.lumi.agentpocket.ui.contract.tokens.UiVisualPolicy
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Single-copy second-row telemetry strip driven by [LocalUiSkinTokens] and [LocalUiSurfaceProvider].
 */
@Composable
internal fun UnifiedTelemetryStrip(
    state: ChatProjection,
    session: SessionProjection = state.activeSession ?: SessionProjection(
        id = "",
        agent = "",
        displayTitle = "",
        preview = "",
        status = "",
        updatedAt = "",
        accountRef = "",
        runHeadline = "",
        turnStartedAt = "",
        sessionKind = "",
        modelId = "",
        timestampMs = 0L,
        writable = false,
        capabilities = emptySet(),
        subagentCount = 0,
        activeSubagentCount = 0,
        projectId = "",
        projectName = "",
    ),
    hasModelSettings: Boolean,
    subagents: SubagentCounts,
    pillHeight: Dp = ChatTopBarMetrics.secondRowPillHeight,
    isLandscapePad: Boolean = false,
    compactPadIsland: Boolean = false,
    onOpenSubagents: () -> Unit = {},
    onOpenModelPanel: () -> Unit,
    onOpenContextPanel: () -> Unit,
    onOpenPermissions: (() -> Unit)? = null,
    onOpenGoalStatus: (() -> Unit)? = null,
    onOpenScheduledTasks: (() -> Unit)? = null,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val night = tokens.night
    val palette = tokens.palette

    val ms = state.modelSettings
    val ctx = state.sessionContext
    val telemetry = state.sessionTelemetry
    val visualPolicy = UiVisualPolicy.DEFAULT
    val activeCtx = selectFreshestSessionContext(telemetry?.overview, ctx)
    val alerts = selectFreshestSessionAlerts(telemetry, ctx, visualPolicy)
    val renderer = remember(session.agent) { PlatformRendererRegistry.resolve(session.agent) }
    val isSecondary = session.isSecondarySession()
    val secondarySessionRunning = isSecondary && isChatSessionRunning(
        chatStatus = state.chatStatus,
        sessionStatus = session.status,
        runProgress = state.runProgress,
    )
    val slashReceipts = LocalSlashController.current?.receipts?.values.orEmpty()
    val goalModeActive = resolveGoalModeActiveForSession(
        sessionId = session.id,
        chatStatus = state.chatStatus,
        sessionStatus = session.status,
        runProgress = state.runProgress,
        receiptGroups = slashReceipts,
        sessionGoal = state.sessionGoal,
    )
    val scheduledTaskSummary = ScheduleCountSummary.fromSnapshot(state.scheduledTasks)
    val showScheduledTasksBadge = scheduledTaskSummary.hasAny && onOpenScheduledTasks != null
    val showSubagentBadge = shouldShowSubagentTopBadge(subagents, isSecondary)
    val showPermissionShield = onOpenPermissions != null && session.permissionEditor != null
    val showStrip = goalModeActive || showScheduledTasksBadge || showPermissionShield || showSubagentBadge ||
        renderer.shouldShowTelemetryStrip(
            capabilities = session.capabilities,
            hasModelSettings = hasModelSettings,
            hasContextData = activeCtx != null,
            hasModelId = session.modelId.isNotBlank(),
            isFixture = state.fixtureScenario != WorkbenchModels.FixtureScenario.LIVE,
        )
    if (!showStrip) return

    val activeEffortLabel = localizedThinkingEffortLabel(activeCtx?.thinkingEffort)
    val ctxModelBadge = remember(
        activeCtx?.modelLabel,
        activeCtx?.actualModelId,
        activeCtx?.requestedModelId,
        activeEffortLabel,
    ) {
        val base = activeCtx?.modelLabel?.takeIf { it.isNotBlank() }
            ?: activeCtx?.actualModelId?.takeIf { it.isNotBlank() }
            ?: activeCtx?.requestedModelId?.takeIf { it.isNotBlank() }
            ?: ""
        if (base.isEmpty()) "" else if (activeEffortLabel.isNotBlank()) "$base · $activeEffortLabel" else base
    }
    val rawMsBadge = remember(ms) { ms?.let { SessionCapabilities.formatModelSettingsBadge(it) }.orEmpty() }
    val msBadge = if (rawMsBadge.isNotEmpty()) localizedModelBadgeText(rawMsBadge) else ""
    val remoteExt = remember(session.agent, session.id) {
        PocketExtensionRegistry.resolveChatPlatform(session.agent, session.id)
    }
    val remoteSummaryFlow = remember(remoteExt, session.id) {
        remoteExt?.remoteModelSummary(session.id)
    }
    val remoteSummary = remoteSummaryFlow?.collectAsStateWithLifecycle()?.value
    val remoteThinkLabel = localizedThinkingEffortLabel(remoteSummary?.thinkingLevel)
    val remoteBadge = remember(remoteSummary, remoteThinkLabel) {
        val base = remoteSummary?.modelId?.trim().orEmpty()
        when {
            base.isNotEmpty() && remoteThinkLabel.isNotEmpty() -> "$base · $remoteThinkLabel"
            base.isNotEmpty() -> base
            else -> ""
        }
    }
    val remoteControlsLabelRes = remoteExt?.remoteModelControlsLabelRes?.takeIf { it != 0 }
        ?: R.string.chat_topbar_remote_model_controls
    val rawModelBadge = when {
        remoteBadge.isNotEmpty() -> remoteBadge
        msBadge.isNotEmpty() -> msBadge
        ctxModelBadge.isNotEmpty() -> ctxModelBadge
        state.modelSettingsLoading || remoteSummary?.loading == true -> stringResource(R.string.chat_topbar_loading_model)
        session.modelId.isNotBlank() -> session.modelId
        session.chatPlatform.opensRemoteModelControls -> stringResource(remoteControlsLabelRes)
        else -> stringResource(R.string.chat_topbar_session_status)
    }
    val modelBadge = remember(rawModelBadge) { SessionCapabilities.formatCompactModelBadge(rawModelBadge) }

    val ctxPct = activeCtx?.occupancyPercent()
    val ctxStale = activeCtx?.status == WorkbenchModels.ObservationStatus.STALE
    val ctxHasData = activeCtx != null &&
        activeCtx.status != WorkbenchModels.ObservationStatus.UNSUPPORTED &&
        activeCtx.status != WorkbenchModels.ObservationStatus.UNAVAILABLE &&
        ctxPct != null
    val ctxLabel = when {
        ctxHasData && ctxPct != null && ctxStale -> stringResource(R.string.chat_topbar_ctx_stale_pct, ctxPct.roundToInt())
        ctxHasData && ctxPct != null -> "${ctxPct.roundToInt()}%"
        else -> ""
    }
    val hasDangerAlert = alerts.any { it.severity == "danger" }
    val hasAnyAlert = alerts.isNotEmpty()
    val ctxBudget = resolveContextBudgetSpec(
        pct = if (ctxHasData) ctxPct else null,
        stale = ctxStale,
        hasAnyAlert = hasAnyAlert,
        night = night,
        palette = palette,
        paper = !tokens.capabilities.floatingChrome,
        visualPolicy = visualPolicy,
    )
    val ctxColor = ctxBudget.textColor
    val ctxRingColor = ctxBudget.ringColor
    val ctxElevated = ctxBudget.elevatedFill
    val stripSurface = resolveChatTopSummaryStripSurfaceSpec(
        night = night,
        palette = palette,
        paper = !tokens.capabilities.floatingChrome,
        ctxElevated = ctxElevated,
        ctxColor = ctxColor,
    )
    val modelFontSize = ChatTopBarMetrics.resolveSecondRowModelFontSizeSp(
        modelBadge = modelBadge,
        showPermissionShield = showPermissionShield,
        showSubagentBadge = showSubagentBadge,
        ctxElevated = ctxElevated,
        ctxLabelLength = ctxLabel.length,
        activeSubagents = subagents.active,
        goalModeActive = goalModeActive,
        hasScheduledTasksBadge = showScheduledTasksBadge,
    ).sp
    val compactGoalBadge = ChatTopBarMetrics.shouldUseCompactGoalTopBadge(
        showPermissionShield = showPermissionShield,
        showSubagentBadge = showSubagentBadge,
        ctxHasData = ctxHasData,
        modelBadgeLength = modelBadge.length,
        hasScheduledTasksBadge = showScheduledTasksBadge,
    )
    val canSwitchModel = SessionCapabilities.canSwitchModelSelector(ms, session.agent)
    val rowSpacing = when {
        isLandscapePad -> 10.dp
        tokens.capabilities.showEditorialDoubleRules -> ChatTopBarMetrics.SECOND_ROW_PAPER_SPACING_DP.dp
        else -> ChatTopBarMetrics.SECOND_ROW_GLASS_SPACING_DP.dp
    }

    if (!isLandscapePad) {
        if (tokens.capabilities.floatingChrome) {
            Box(modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)) {
                provider.ChromeDivider(tokens)
            }
        } else {
            HorizontalDivider(
                thickness = 0.65.dp,
                color = tokens.colors.divider.copy(alpha = 0.90f),
                modifier = Modifier.padding(top = 2.dp, bottom = 3.dp),
            )
        }
    }

    val modelThinkingDesc = stringResource(R.string.chat_topbar_model_thinking_desc)
    val ctxStatusDesc = stringResource(
        if (ctxHasData) R.string.chat_topbar_ctx_and_status_desc else R.string.chat_topbar_session_status,
    )
    val trailingScrollState = rememberScrollState()

    Column(modifier = if (compactPadIsland) Modifier else Modifier.fillMaxWidth()) {
        if (compactPadIsland) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .heightIn(min = pillHeight)
                    .horizontalScroll(trailingScrollState),
            ) {
                TopBarModelSelectorPill(
                    modelBadge = modelBadge,
                    modelFontSize = modelFontSize,
                    canSwitchModel = canSwitchModel,
                    pillHeight = pillHeight,
                    description = modelThinkingDesc,
                    tokens = tokens,
                    horizontalPadding = 4.dp,
                    maxWidth = 216.dp,
                    onClick = onOpenModelPanel,
                )
                TopBarSecondaryStatusBadges(
                    state = state,
                    session = session,
                    tokens = tokens,
                    subagents = subagents,
                    secondarySessionRunning = secondarySessionRunning,
                    showPermissionShield = showPermissionShield,
                    showSubagentBadge = showSubagentBadge,
                    goalModeActive = goalModeActive,
                    compactGoalBadge = compactGoalBadge,
                    showScheduledTasksBadge = showScheduledTasksBadge,
                    scheduledTaskSummary = scheduledTaskSummary,
                    pillHeight = pillHeight,
                    inlineWithDividers = true,
                    onOpenPermissions = onOpenPermissions,
                    onOpenSubagents = onOpenSubagents,
                    onOpenGoalStatus = onOpenGoalStatus,
                    onOpenContextPanel = onOpenContextPanel,
                    onOpenScheduledTasks = onOpenScheduledTasks,
                )
                UnifiedTelemetryVerticalRule(tokens = tokens)
                TopBarContextStatusPill(
                    ctxHasData = ctxHasData,
                    ctxPct = ctxPct,
                    ctxLabel = ctxLabel,
                    ctxColor = ctxColor,
                    ctxRingColor = ctxRingColor,
                    ctxElevated = ctxElevated,
                    hasAnyAlert = hasAnyAlert,
                    hasDangerAlert = hasDangerAlert,
                    stripSurface = stripSurface,
                    compactPadIsland = true,
                    pillHeight = pillHeight,
                    description = ctxStatusDesc,
                    tokens = tokens,
                    onClick = onOpenContextPanel,
                )
            }
        } else {
            UnifiedTelemetrySplitRow(
                gap = rowSpacing,
                minLeadingWidth = 104.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = pillHeight),
                leading = {
                    TopBarModelSelectorPill(
                        modelBadge = modelBadge,
                        modelFontSize = modelFontSize,
                        canSwitchModel = canSwitchModel,
                        pillHeight = pillHeight,
                        description = modelThinkingDesc,
                        tokens = tokens,
                        horizontalPadding = 3.dp,
                        onClick = onOpenModelPanel,
                    )
                },
                trailing = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(rowSpacing),
                        modifier = Modifier
                            .heightIn(min = pillHeight)
                            .horizontalScroll(trailingScrollState),
                    ) {
                        TopBarSecondaryStatusBadges(
                            state = state,
                            session = session,
                            tokens = tokens,
                            subagents = subagents,
                            secondarySessionRunning = secondarySessionRunning,
                            showPermissionShield = showPermissionShield,
                            showSubagentBadge = showSubagentBadge,
                            goalModeActive = goalModeActive,
                            compactGoalBadge = compactGoalBadge,
                            showScheduledTasksBadge = showScheduledTasksBadge,
                            scheduledTaskSummary = scheduledTaskSummary,
                            pillHeight = pillHeight,
                            inlineWithDividers = true,
                            onOpenPermissions = onOpenPermissions,
                            onOpenSubagents = onOpenSubagents,
                            onOpenGoalStatus = onOpenGoalStatus,
                            onOpenContextPanel = onOpenContextPanel,
                            onOpenScheduledTasks = onOpenScheduledTasks,
                        )
                        UnifiedTelemetryVerticalRule(tokens = tokens)
                        TopBarContextStatusPill(
                            ctxHasData = ctxHasData,
                            ctxPct = ctxPct,
                            ctxLabel = ctxLabel,
                            ctxColor = ctxColor,
                            ctxRingColor = ctxRingColor,
                            ctxElevated = ctxElevated,
                            hasAnyAlert = hasAnyAlert,
                            hasDangerAlert = hasDangerAlert,
                            stripSurface = stripSurface,
                            compactPadIsland = false,
                            pillHeight = pillHeight,
                            description = ctxStatusDesc,
                            tokens = tokens,
                            onClick = onOpenContextPanel,
                        )
                    }
                },
            )
        }
    }
}

/**
 * Overflow-proof split layout for Row 2 of the top bar:
 * guarantees the leading model selector retains at least [minLeadingWidth] (or its intrinsic width
 * if shorter) while letting the trailing scrollable badge cluster consume remaining horizontal budget
 * without squishing or overflowing narrow screens.
 */
@Composable
internal fun UnifiedTelemetrySplitRow(
    gap: Dp,
    minLeadingWidth: Dp,
    modifier: Modifier = Modifier,
    leading: @Composable () -> Unit,
    trailing: @Composable () -> Unit,
) {
    Layout(
        content = {
            leading()
            trailing()
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val gapPx = gap.roundToPx()
        val leadingMeasurable = measurables[0]
        val trailingMeasurable = measurables[1]

        if (!constraints.hasBoundedWidth) {
            val unbounded = constraints.copy(minWidth = 0)
            val leadingPlaceable = leadingMeasurable.measure(unbounded)
            val trailingPlaceable = trailingMeasurable.measure(unbounded)
            val width = leadingPlaceable.width + gapPx + trailingPlaceable.width
            val height = maxOf(leadingPlaceable.height, trailingPlaceable.height, constraints.minHeight)
            return@Layout layout(width, height) {
                leadingPlaceable.placeRelative(0, (height - leadingPlaceable.height) / 2)
                trailingPlaceable.placeRelative(
                    leadingPlaceable.width + gapPx,
                    (height - trailingPlaceable.height) / 2,
                )
            }
        }

        val totalW = constraints.maxWidth
        val minLeadingPx = minLeadingWidth.roundToPx()
        val leadingIntrinsicW = leadingMeasurable.maxIntrinsicWidth(constraints.maxHeight).coerceIn(0, totalW)
        val leadingFloorPx = minOf(leadingIntrinsicW, minLeadingPx, (totalW * 0.42f).roundToInt())
        val trailingMaxW = (totalW - leadingFloorPx - gapPx).coerceAtLeast(0)
        val trailingPlaceable = trailingMeasurable.measure(
            constraints.copy(minWidth = 0, maxWidth = trailingMaxW),
        )
        val leadingMaxW = (totalW - trailingPlaceable.width - gapPx).coerceAtLeast(0)
        val leadingPlaceable = leadingMeasurable.measure(
            constraints.copy(minWidth = 0, maxWidth = leadingMaxW),
        )
        val height = maxOf(leadingPlaceable.height, trailingPlaceable.height, constraints.minHeight)
        layout(totalW, height) {
            leadingPlaceable.placeRelative(0, (height - leadingPlaceable.height) / 2)
            trailingPlaceable.placeRelative(
                (totalW - trailingPlaceable.width).coerceAtLeast(0),
                (height - trailingPlaceable.height) / 2,
            )
        }
    }
}

@Composable
internal fun UnifiedTelemetryVerticalRule(tokens: UiSkinTokens) {
    val width = if (tokens.capabilities.showEditorialDoubleRules) 1.dp else 0.75.dp
    val color = if (tokens.capabilities.showEditorialDoubleRules) {
        tokens.colors.divider
    } else {
        tokens.colors.divider.copy(alpha = if (tokens.night) 0.55f else 0.70f)
    }
    Box(
        modifier = Modifier
            .width(width)
            .height(11.dp)
            .background(color),
    )
}
