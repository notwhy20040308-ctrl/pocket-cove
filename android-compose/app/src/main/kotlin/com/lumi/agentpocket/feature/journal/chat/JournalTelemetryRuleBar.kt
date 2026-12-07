package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.lumi.agentpocket.R
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

@Composable
internal fun JournalTelemetryRuleBar(
    session: SessionProjection,
    modelSettings: SessionCapabilities.ModelSettingsState?,
    telemetry: SessionTelemetryModels.SessionTelemetrySnapshot?,
    sessionContext: WorkbenchModels.SessionContextSnapshot?,
    aiStudioConfig: AiStudioConfigState?,
    loadingModel: Boolean,
    isFixture: Boolean,
    hasModelSettings: Boolean,
    night: Boolean,
    palette: String,
    subagents: SubagentCounts,
    onOpenSubagents: () -> Unit,
    onOpenModelPanel: () -> Unit,
    onOpenContextPanel: () -> Unit,
    chatStatus: String = session.status,
    runProgress: RunProgressModels.RunProgressSnapshot? = null,
    sessionGoal: RunProgressModels.RunGoal? = null,
    online: Boolean = true,
    onOpenPermissions: (() -> Unit)? = null,
    onOpenGoalStatus: (() -> Unit)? = null
) {
    val activeCtx = selectFreshestSessionContext(telemetry?.overview, sessionContext)
    val alerts = selectFreshestSessionAlerts(telemetry, sessionContext)
    val renderer = remember(session.agent) { PlatformRendererRegistry.resolve(session.agent) }
    val isSecondary = session.isSecondarySession()
    val secondarySessionRunning = isSecondary && isChatSessionRunning(
        chatStatus = chatStatus,
        sessionStatus = session.status,
        runProgress = runProgress
    )
    val slashReceipts = LocalSlashController.current?.receipts?.values.orEmpty()
    val goalModeActive = resolveGoalModeActiveForSession(
        sessionId = session.id,
        chatStatus = chatStatus,
        sessionStatus = session.status,
        runProgress = runProgress,
        receiptGroups = slashReceipts,
        sessionGoal = sessionGoal
    )
    val showSubagentBadge = shouldShowSubagentTopBadge(subagents, isSecondary)
    val showPermissionShield = onOpenPermissions != null &&
        resolveComposerPermissionPlatform(session.agent, session.id) != null
    val showStrip = goalModeActive || showPermissionShield || showSubagentBadge || renderer.shouldShowTelemetryStrip(
        capabilities = session.capabilities,
        hasModelSettings = hasModelSettings,
        hasContextData = activeCtx != null,
        hasModelId = !session.modelId.isNullOrBlank(),
        isFixture = isFixture
    )
    if (!showStrip) return

    val ink = JournalPaper.ink(night)
    val inkMuted = JournalPaper.inkMuted(night)
    val rule = JournalPaper.rule(night)
    val stamp = JournalPaper.stamp(palette, night)
    val seal = JournalPaper.margin(night)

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
    val rawMsBadge = remember(modelSettings) { modelSettings?.let { SessionCapabilities.formatModelSettingsBadge(it) }.orEmpty() }
    val msBadge = if (rawMsBadge.isNotEmpty()) localizedModelBadgeText(rawMsBadge) else ""
    val studioThinkLabel = localizedThinkingEffortLabel(aiStudioConfig?.thinkingLevel)
    val studioBadge = remember(aiStudioConfig, studioThinkLabel) {
        val cfg = aiStudioConfig ?: return@remember ""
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
        loadingModel -> stringResource(R.string.chat_telemetry_loading_model)
        !session.modelId.isNullOrBlank() -> session.modelId.orEmpty()
        session.agent == "aistudio" -> stringResource(R.string.chat_telemetry_aistudio_settings)
        else -> stringResource(R.string.chat_telemetry_session_status)
    }
    val modelBadge = remember(rawModelBadge) { SessionCapabilities.formatCompactModelBadge(rawModelBadge) }
    val ctxPct = activeCtx?.occupancyPercent()
    val ctxStale = activeCtx?.status == WorkbenchModels.ObservationStatus.STALE
    val ctxHasData = activeCtx != null &&
        activeCtx.status != WorkbenchModels.ObservationStatus.UNSUPPORTED &&
        activeCtx.status != WorkbenchModels.ObservationStatus.UNAVAILABLE &&
        ctxPct != null
    val ctxLabel = when {
        ctxHasData && ctxStale -> stringResource(R.string.chat_telemetry_ctx_stale_pct, ctxPct.roundToInt())
        ctxHasData -> "${ctxPct.roundToInt()}%"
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
        paper = true
    )
    val ctxColor = ctxBudget.textColor
    val ctxSurface = resolveChatTopSummaryStripSurfaceSpec(
        night = night,
        palette = palette,
        paper = true,
        ctxElevated = ctxBudget.elevatedFill,
        ctxColor = ctxColor
    )

    val modelFontSize = ChatTopBarMetrics.resolveSecondRowModelFontSizeSp(
        modelBadge = modelBadge,
        showPermissionShield = showPermissionShield,
        showSubagentBadge = showSubagentBadge,
        ctxElevated = ctxBudget.elevatedFill,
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

    HorizontalDivider(
        thickness = 0.65.dp,
        color = rule.copy(alpha = 0.90f),
        modifier = Modifier.padding(
            start = ChatTopBarMetrics.SECOND_ROW_PAPER_HORIZONTAL_PADDING_DP.dp,
            end = ChatTopBarMetrics.SECOND_ROW_PAPER_HORIZONTAL_PADDING_DP.dp,
            top = 1.dp,
            bottom = 1.dp
        )
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = ChatTopBarMetrics.SECOND_ROW_PAPER_HORIZONTAL_PADDING_DP.dp,
                vertical = 4.dp
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ChatTopBarMetrics.SECOND_ROW_PAPER_SPACING_DP.dp)
    ) {
        val slotHeight = ChatTopBarMetrics.secondRowPillHeight
        val modelPanelDesc = stringResource(R.string.chat_telemetry_model_desc)
        val contextPanelDesc = stringResource(if (ctxHasData) R.string.chat_telemetry_context_and_status_desc else R.string.chat_telemetry_session_status)
        // Model & Effort text-only editorial plate
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = slotHeight)
                .semantics { contentDescription = modelPanelDesc }
                .clickable(onClick = onOpenModelPanel)
        ) {
            SculptedStarburstIcon(
                tint = inkMuted,
                modifier = Modifier.size(10.dp)
            )
            Spacer(Modifier.width(3.dp))
            Text(
                text = modelBadge,
                fontSize = modelFontSize,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                color = ink,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (SessionCapabilities.canSwitchModelSelector(modelSettings, session.agent)) {
                Spacer(Modifier.width(2.dp))
                Text("▾", fontSize = 9.5.sp, color = inkMuted)
            }
        }

        if (showPermissionShield) {
            Box(Modifier.width(1.dp).height(11.dp).background(rule))
            ChatHeaderPermissionShieldButton(
                session = session,
                environment = telemetry?.environment ?: sessionContext?.environment,
                online = online,
                paper = true,
                night = night,
                palette = palette,
                pillHeight = slotHeight,
                onClick = onOpenPermissions
            )
        }

        if (showSubagentBadge) {
            val subagentHierarchy = resolveSubagentIconHierarchy(session)
            val subagentSurface = SubagentRatioDisplay.resolveSurfaceSpec(
                counts = subagents,
                night = night,
                paper = true,
                ink = ink,
                secondarySessionRunning = secondarySessionRunning
            )
            val isLeafSubagentIconOnly = subagentHierarchy == SubagentIconHierarchy.SECONDARY && subagents.total == 0
            val badgeHorizontalPadding = SubagentRatioDisplay.resolveHeaderHorizontalPaddingDp(
                hasActiveEmphasis = subagentSurface.hasActiveEmphasis,
                isIconOnly = isLeafSubagentIconOnly,
                paper = true
            ).dp
            val stampShape = RoundedCornerShape(4.dp)
            Box(Modifier.width(1.dp).height(11.dp).background(rule))
            JournalSubagentRatio(
                counts = subagents,
                night = night,
                ink = ink,
                hierarchy = subagentHierarchy,
                secondarySessionRunning = secondarySessionRunning,
                modifier = Modifier
                    .heightIn(min = slotHeight)
                    .paperStampAction(inkMuted, onOpenSubagents)
                    .paperStateInk(session.id, subagentSurface.hasActiveEmphasis, inkMuted)
                    .clip(stampShape)
                    .then(
                        if (subagentSurface.containerFill.alpha > 0f) {
                            Modifier.background(subagentSurface.containerFill)
                        } else {
                            Modifier
                        }
                    )
                    .then(
                        if (subagentSurface.borderWidthDp > 0f) {
                            Modifier.border(subagentSurface.borderWidthDp.dp, subagentSurface.borderColor, stampShape)
                        } else {
                            Modifier
                        }
                    )
                    .padding(horizontal = badgeHorizontalPadding)
            )
        }

        if (goalModeActive) {
            Box(Modifier.width(1.dp).height(11.dp).background(rule))
            GoalTopStatusBadge(
                paper = true,
                night = night,
                pillHeight = slotHeight,
                compactIconOnly = compactGoalBadge,
                onClick = onOpenGoalStatus ?: onOpenContextPanel
            )
        }

        Box(Modifier.width(1.dp).height(11.dp).background(rule))

        val ctxPillShape = RoundedCornerShape(4.dp)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            modifier = Modifier
                .heightIn(min = slotHeight)
                .clip(ctxPillShape)
                .then(
                    if (ctxSurface.contextContainerFill.alpha > 0f) {
                        Modifier.background(ctxSurface.contextContainerFill)
                    } else {
                        Modifier
                    }
                )
                .then(
                    if (ctxSurface.contextBorderWidthDp > 0f) {
                        Modifier.border(ctxSurface.contextBorderWidthDp.dp, ctxSurface.contextBorderColor, ctxPillShape)
                    } else {
                        Modifier
                    }
                )
                .semantics { contentDescription = contextPanelDesc }
                .clickable(onClick = onOpenContextPanel)
                .padding(horizontal = if (ctxBudget.elevatedFill) 4.dp else 3.dp)
        ) {
            if (ctxHasData) {
                val sweep = ((ctxPct / 100.0).toFloat().coerceIn(0f, 1f)) * 360f
                val trackColor = rule
                Canvas(modifier = Modifier.size(11.dp)) {
                    val strokeW = 1.6.dp.toPx()
                    val inset = strokeW / 2f
                    val arcSize = Size(size.width - strokeW, size.height - strokeW)
                    val topLeft = Offset(inset, inset)
                    drawArc(trackColor, 0f, 360f, false, topLeft, arcSize, style = Stroke(strokeW, cap = StrokeCap.Round))
                    if (sweep > 0f) {
                        drawArc(ctxBudget.ringColor, -90f, sweep.coerceAtLeast(10f), false, topLeft, arcSize, style = Stroke(strokeW, cap = StrokeCap.Round))
                    }
                }
                Text(
                    text = ctxLabel,
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = ctxColor
                )
            } else {
                // Ink-line pulse glyph replaces Chinese `[状态]` label in Paper Journal (zero backdrop/probe)
                Canvas(modifier = Modifier.size(14.dp)) {
                    val sw = 1.45.dp.toPx()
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
                        color = ctxColor,
                        style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                }
            }
            if (alerts.isNotEmpty()) {
                Box(Modifier.size(5.dp).clip(CircleShape).background(if (hasDangerAlert) JournalPaper.margin(night) else JournalPaper.warn(night)))
            }
        }
    }
}


@Composable
internal fun JournalSubagentRatio(
    counts: SubagentCounts,
    night: Boolean,
    ink: Color,
    modifier: Modifier = Modifier,
    inMenu: Boolean = false,
    hierarchy: SubagentIconHierarchy = SubagentIconHierarchy.PRIMARY,
    secondarySessionRunning: Boolean = false
) {
    val base = SubagentRatioDisplay.resolveTextSpec(
        counts = counts,
        night = night,
        paper = true,
        ink = ink,
        inMenu = inMenu,
        hierarchy = hierarchy,
        secondarySessionRunning = secondarySessionRunning
    )
    val active = base.tone == SubagentRatioTone.ACTIVE
    val status = if (active) ink.copy(alpha = 1f) else JournalPaper.inkMuted(night)
    val spec = base.copy(
        prefixColor = ink,
        activeColor = status,
        activeSuffixColor = status,
        totalColor = if (active) ink.copy(alpha = 0.50f) else status
    )
    if (inMenu) {
        val menuTitle = SubagentRatioDisplay.resolveMenuTitle(spec)
        val statusLabel = SubagentRatioDisplay.buildMenuStatusLabel(spec)
        Column(
            modifier = modifier.semantics { contentDescription = spec.contentDescription },
            verticalArrangement = Arrangement.spacedBy(1.5.dp)
        ) {
            Text(
                text = menuTitle,
                color = spec.prefixColor,
                fontSize = SubagentRatioDisplay.MENU_TITLE_FONT_SIZE_SP.sp,
                lineHeight = SubagentRatioDisplay.MENU_TITLE_LINE_HEIGHT_SP.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (statusLabel.isNotEmpty()) {
                Text(
                    text = statusLabel,
                    color = ink,
                    style = LocalTextStyle.current.copy(
                        lineHeight = SubagentRatioDisplay.MENU_STATUS_LINE_HEIGHT_SP.sp,
                        fontFeatureSettings = "tnum"
                    ),
                    maxLines = 2,
                    softWrap = true
                )
            }
        }
        return
    }
    Row(
        modifier.semantics { contentDescription = spec.contentDescription },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (active) 3.5.dp else 3.dp)
    ) {
        if (base.showPulseDot && base.dotCoreDp > 0f) {
            Box(Modifier.size(base.dotCoreDp.dp).background(status, CircleShape))
        }
        if (base.showIcon) {
            SubagentClusterIcon(
                tint = status,
                active = base.iconActive,
                hierarchy = hierarchy,
                night = night,
                paper = true,
                modifier = Modifier.size(width = base.iconWidthDp.dp, height = base.iconHeightDp.dp)
            )
        }
        val label = SubagentRatioDisplay.buildLabel(spec)
        if (label.isNotEmpty()) {
            Text(
                text = label,
                color = ink,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}
