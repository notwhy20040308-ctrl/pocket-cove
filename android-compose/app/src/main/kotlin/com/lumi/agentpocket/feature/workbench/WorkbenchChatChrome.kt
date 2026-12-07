package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import kotlin.math.roundToInt

@Composable
internal fun ChatTopSummaryStrip(
    state: ChatProjection,
    hasModelSettings: Boolean,
    night: Boolean,
    palette: String,
    subagents: SubagentCounts,
    pillHeight: Dp = ChatTopBarMetrics.secondRowPillHeight,
    onOpenSubagents: () -> Unit = {},
    onOpenModelPanel: () -> Unit,
    onOpenContextPanel: () -> Unit,
    onOpenPermissions: (() -> Unit)? = null,
    onOpenGoalStatus: (() -> Unit)? = null
) {
    val ms = state.modelSettings
    val ctx = state.sessionContext
    val telemetry = state.sessionTelemetry
    val activeCtx = selectFreshestSessionContext(telemetry?.overview, ctx)
    val alerts = selectFreshestSessionAlerts(telemetry, ctx)
    val renderer = remember(state.activeSession?.agent) { PlatformRendererRegistry.resolve(state.activeSession?.agent) }
    val isSecondary = state.activeSession?.isSecondarySession() == true
    val secondarySessionRunning = isSecondary && isChatSessionRunning(
        chatStatus = state.chatStatus,
        sessionStatus = state.activeSession?.status,
        runProgress = state.runProgress
    )
    val slashReceipts = LocalSlashController.current?.receipts?.values.orEmpty()
    val goalModeActive = resolveGoalModeActiveForSession(
        sessionId = state.activeSession?.id.orEmpty(),
        chatStatus = state.chatStatus,
        sessionStatus = state.activeSession?.status,
        runProgress = state.runProgress,
        receiptGroups = slashReceipts,
        sessionGoal = state.sessionGoal
    )
    val showSubagentBadge = shouldShowSubagentTopBadge(subagents, isSecondary)
    val permissionSession = state.activeSession
    val showPermissionShield = onOpenPermissions != null &&
        permissionSession != null &&
        resolveComposerPermissionPlatform(permissionSession.agent, permissionSession.id) != null
    val showStrip = goalModeActive || showPermissionShield || showSubagentBadge || renderer.shouldShowTelemetryStrip(
        capabilities = state.activeSession?.capabilities,
        hasModelSettings = hasModelSettings,
        hasContextData = activeCtx != null,
        hasModelId = !state.activeSession?.modelId.isNullOrBlank(),
        isFixture = state.fixtureScenario != WorkbenchModels.FixtureScenario.LIVE
    )
    if (!showStrip) return

    val paper = LocalChatSurfaces.current.isPaperSurface
    val inkMain = if (paper) JournalPaper.ink(night) else DreamColors.inkPrimary(night, palette)
    val inkSub = if (paper) JournalPaper.inkMuted(night) else DreamColors.chatSecondary(night, palette)
    val accent = if (paper) JournalPaper.stamp(palette, night) else DreamColors.themeAccent(palette, night)

    val activeEffortLabel = localizedThinkingEffortLabel(activeCtx?.thinkingEffort)
    val ctxModelBadge = remember(activeCtx?.modelLabel, activeCtx?.actualModelId, activeCtx?.requestedModelId, activeEffortLabel) {
        val base = activeCtx?.modelLabel?.takeIf { it.isNotBlank() }
            ?: activeCtx?.actualModelId?.takeIf { it.isNotBlank() }
            ?: activeCtx?.requestedModelId?.takeIf { it.isNotBlank() }
            ?: ""
        if (base.isEmpty()) "" else {
            if (activeEffortLabel.isNotBlank()) "$base · $activeEffortLabel" else base
        }
    }
    val rawMsBadge = remember(ms) { ms?.let { SessionCapabilities.formatModelSettingsBadge(it) }.orEmpty() }
    val msBadge = if (rawMsBadge.isNotEmpty()) localizedModelBadgeText(rawMsBadge) else ""
    val studioThinkLabel = localizedThinkingEffortLabel(state.aiStudioConfig?.thinkingLevel)
    val studioBadge = remember(state.aiStudioConfig, studioThinkLabel) {
        val cfg = state.aiStudioConfig ?: return@remember ""
        val base = cfg.modelId.trim()
        when {
            base.isNotEmpty() && studioThinkLabel.isNotEmpty() -> "$base · $studioThinkLabel"
            base.isNotEmpty() -> base
            else -> ""
        }
    }
    val rawModelBadge = when {
        studioBadge.isNotEmpty() -> studioBadge
        msBadge.isNotEmpty() -> msBadge
        ctxModelBadge.isNotEmpty() -> ctxModelBadge
        state.modelSettingsLoading || state.aiStudioConfigLoading -> stringResource(R.string.chat_topbar_loading_model)
        !state.activeSession?.modelId.isNullOrBlank() -> state.activeSession.modelId.orEmpty()
        state.activeSession?.agent == "aistudio" -> stringResource(R.string.chat_topbar_aistudio_settings)
        else -> stringResource(R.string.chat_topbar_session_status)
    }
    val modelBadge = remember(rawModelBadge) { SessionCapabilities.formatCompactModelBadge(rawModelBadge) }

    // Compact session context ring (small fixed footprint so the full model name never gets squeezed)
    val ctxPct = activeCtx?.occupancyPercent()
    val ctxStale = activeCtx?.status == WorkbenchModels.ObservationStatus.STALE
    val ctxHasData = activeCtx != null &&
        activeCtx.status != WorkbenchModels.ObservationStatus.UNSUPPORTED &&
        activeCtx.status != WorkbenchModels.ObservationStatus.UNAVAILABLE &&
        ctxPct != null
    val ctxLabel = when {
        ctxHasData && ctxStale -> stringResource(R.string.chat_topbar_ctx_stale_pct, ctxPct!!.roundToInt())
        ctxHasData -> "${ctxPct!!.roundToInt()}%"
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
        paper = paper
    )
    val ctxColor = ctxBudget.textColor
    val ctxRingColor = ctxBudget.ringColor
    val ctxElevated = ctxBudget.elevatedFill
    val stripSurface = resolveChatTopSummaryStripSurfaceSpec(
        night = night,
        palette = palette,
        paper = paper,
        ctxElevated = ctxElevated,
        ctxColor = ctxColor
    )
    val modelFontSize = ChatTopBarMetrics.resolveSecondRowModelFontSizeSp(
        modelBadge = modelBadge,
        showPermissionShield = showPermissionShield,
        showSubagentBadge = showSubagentBadge,
        ctxElevated = ctxElevated,
        ctxLabelLength = ctxLabel.length,
        activeSubagents = subagents.active,
        goalModeActive = goalModeActive
    ).sp
    val compactGoalBadge = ChatTopBarMetrics.shouldUseCompactGoalTopBadge(
        showPermissionShield = showPermissionShield,
        showSubagentBadge = showSubagentBadge,
        ctxHasData = ctxHasData,
        modelBadgeLength = modelBadge.length
    )
    val chipShape = if (paper) RoundedCornerShape(4.dp) else ContinuousCapsule
    val canSwitchModel = SessionCapabilities.canSwitchModelSelector(ms, state.activeSession?.agent)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = pillHeight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ChatTopBarMetrics.SECOND_ROW_GLASS_SPACING_DP.dp)
    ) {
        val modelThinkingDesc = stringResource(R.string.chat_topbar_model_thinking_desc)
        // Left Zone: Frameless Model + Thinking Selector (maximizes horizontal space, zero nested box)
        Box(
            modifier = Modifier
                .weight(1f),
            contentAlignment = Alignment.CenterStart
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .heightIn(min = pillHeight)
                    .clip(chipShape)
                    .then(
                        if (stripSurface.modelContainerFill.alpha > 0f) {
                            Modifier.chatChromeInlay(paper, stripSurface.modelContainerFill)
                        } else {
                            Modifier
                        }
                    )
                    .semantics { contentDescription = modelThinkingDesc }
                    .clickable(onClick = onOpenModelPanel)
                    .padding(start = 3.dp, end = 3.dp)
            ) {
                SculptedStarburstIcon(
                    tint = inkSub,
                    modifier = Modifier.size(10.dp)
                )
                Spacer(Modifier.width(3.dp))
                Text(
                    text = modelBadge,
                    fontSize = modelFontSize,
                    lineHeight = 14.sp,
                    letterSpacing = (-0.15).sp,
                    fontWeight = FontWeight.SemiBold,
                    color = inkMain,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (canSwitchModel) {
                    Spacer(Modifier.width(2.dp))
                    Text(
                        text = "▾",
                        fontSize = 9.5.sp,
                        lineHeight = 14.sp,
                        color = inkSub.copy(alpha = 0.72f)
                    )
                }
            }
        }

        // Permission Shield (pure icon, zero text, Codex & Antigravity only; P-1MS)
        if (showPermissionShield) {
            Box(
                modifier = Modifier
                    .width(0.75.dp)
                    .height(11.dp)
                    .background(stripSurface.dividerColor)
            )
            ChatHeaderPermissionShieldButton(
                session = permissionSession,
                environment = telemetry?.environment ?: ctx?.environment,
                online = state.connMeta.online,
                paper = paper,
                night = night,
                palette = palette,
                pillHeight = pillHeight,
                onClick = onOpenPermissions
            )
        }

        // Middle Zone: Iconified Dual-State Subagent Indicator (including F2 SECONDARY badge on leaf subagents)
        if (showSubagentBadge) {
            val subagentHierarchy = resolveSubagentIconHierarchy(state.activeSession)
            val subagentSurface = SubagentRatioDisplay.resolveSurfaceSpec(
                counts = subagents,
                night = night,
                paper = paper,
                ink = inkMain,
                secondarySessionRunning = secondarySessionRunning
            )
            val isLeafSubagentIconOnly = subagentHierarchy == SubagentIconHierarchy.SECONDARY && subagents.total == 0
            val badgeHorizontalPadding = SubagentRatioDisplay.resolveHeaderHorizontalPaddingDp(
                hasActiveEmphasis = subagentSurface.hasActiveEmphasis,
                isIconOnly = isLeafSubagentIconOnly,
                paper = paper
            ).dp
            Box(
                modifier = Modifier
                    .width(0.75.dp)
                    .height(11.dp)
                    .background(stripSurface.dividerColor)
            )
            SubagentRatioText(
                counts = subagents,
                night = night,
                ink = inkMain,
                paper = paper,
                hierarchy = subagentHierarchy,
                secondarySessionRunning = secondarySessionRunning,
                modifier = Modifier
                    .heightIn(min = pillHeight)
                    .clip(chipShape)
                    .then(
                        if (subagentSurface.containerFill.alpha > 0f) {
                            Modifier.chatChromeInlay(paper, subagentSurface.containerFill)
                        } else {
                            Modifier
                        }
                    )
                    .then(
                        if (paper && subagentSurface.borderWidthDp > 0f) {
                            Modifier.border(
                                subagentSurface.borderWidthDp.dp,
                                subagentSurface.borderColor,
                                chipShape
                            )
                        } else {
                            Modifier
                        }
                    )
                    .clickable(onClick = onOpenSubagents)
                    .padding(horizontal = badgeHorizontalPadding)
            )
        }

        if (goalModeActive) {
            Box(
                modifier = Modifier
                    .width(0.75.dp)
                    .height(11.dp)
                    .background(stripSurface.dividerColor)
            )
            GoalTopStatusBadge(
                paper = paper,
                night = night,
                pillHeight = pillHeight,
                compactIconOnly = compactGoalBadge,
                onClick = onOpenGoalStatus ?: onOpenContextPanel
            )
        }

        Box(
            modifier = Modifier
                .width(0.75.dp)
                .height(11.dp)
                .background(stripSurface.dividerColor)
        )

        // Right Zone: Lightweight Context Ring / Telemetry Pulse Trigger (independent tap -> Session Telemetry Sheet)
        val statusIconTint = ctxBudget.textColor
        val ctxStatusDesc = stringResource(if (ctxHasData) R.string.chat_topbar_ctx_and_status_desc else R.string.chat_topbar_session_status)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            modifier = Modifier
                .heightIn(min = pillHeight)
                .widthIn(min = if (ctxHasData) 0.dp else 32.dp)
                .clip(chipShape)
                .then(
                    if (stripSurface.contextContainerFill.alpha > 0f) {
                        Modifier.chatChromeInlay(paper, stripSurface.contextContainerFill)
                    } else {
                        Modifier
                    }
                )
                .then(
                    if (paper && stripSurface.contextBorderWidthDp > 0f) {
                        Modifier.border(
                            stripSurface.contextBorderWidthDp.dp,
                            stripSurface.contextBorderColor,
                            chipShape
                        )
                    } else {
                        Modifier
                    }
                )
                .semantics { contentDescription = ctxStatusDesc }
                .clickable(onClick = onOpenContextPanel)
                .padding(
                    horizontal = ChatTopBarMetrics.resolveGlassContextPillHorizontalPaddingDp(
                        ctxElevated = ctxElevated,
                        ctxHasData = ctxHasData
                    ).dp
                )
        ) {
            if (ctxHasData && ctxPct != null) {
                val sweep = ((ctxPct / 100.0).toFloat().coerceIn(0f, 1f)) * 360f
                val trackColor = ctxRingColor.copy(alpha = 0.22f)
                Canvas(modifier = Modifier.size(11.5.dp)) {
                    val strokeW = 1.9.dp.toPx()
                    val inset = strokeW / 2f
                    val arcSize = Size(size.width - strokeW, size.height - strokeW)
                    val topLeft = Offset(inset, inset)
                    drawArc(
                        color = trackColor,
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = strokeW, cap = StrokeCap.Round)
                    )
                    if (sweep > 0f) {
                        drawArc(
                            color = ctxRingColor,
                            startAngle = -90f,
                            sweepAngle = sweep.coerceAtLeast(10f),
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(width = strokeW, cap = StrokeCap.Round)
                        )
                    }
                }
                Text(
                    text = ctxLabel,
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = statusIconTint,
                    maxLines = 1,
                    softWrap = false,
                    style = TextStyle(fontFeatureSettings = "tnum")
                )
            } else {
                // Pure vector telemetry pulse glyph replaces Chinese `[状态]` text pill (IDEA-022)
                Canvas(modifier = Modifier.size(14.dp)) {
                    val sw = 1.55.dp.toPx()
                    val pulse = Path().apply {
                        moveTo(size.width * 0.08f, size.height * 0.54f)
                        lineTo(size.width * 0.28f, size.height * 0.54f)
                        lineTo(size.width * 0.42f, size.height * 0.20f)
                        lineTo(size.width * 0.58f, size.height * 0.80f)
                        lineTo(size.width * 0.72f, size.height * 0.44f)
                        lineTo(size.width * 0.92f, size.height * 0.44f)
                    }
                    drawPath(
                        path = pulse,
                        color = statusIconTint,
                        style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                }
            }
            if (hasAnyAlert) {
                val alertColor = when {
                    hasDangerAlert && paper -> JournalPaper.margin(night)
                    hasDangerAlert -> DreamColors.Danger
                    paper -> JournalPaper.warn(night)
                    else -> DreamColors.Warn
                }
                Box(
                    modifier = Modifier
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(alertColor)
                )
            }
        }
    }
}
