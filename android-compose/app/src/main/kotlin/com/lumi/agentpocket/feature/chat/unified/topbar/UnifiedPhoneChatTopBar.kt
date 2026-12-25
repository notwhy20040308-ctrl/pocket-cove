package com.lumi.agentpocket

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.core.theme.LocalSessionNavigationController
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiVisualPolicy
import kotlin.math.roundToInt

/**
 * Phone & Portrait Pad Dynamic-Island 3-tier chat header (P-67A / P-67C / P-67G):
 * - L1 ([ChatTopBarDensityTier.MINIMAL_NUMERIC]): ~42dp single row with pure numeric telemetry pills.
 * - L2 ([ChatTopBarDensityTier.COMPACT_SINGLE]): ~46dp single-line title + compact context badge.
 * - L3 ([ChatTopBarDensityTier.FULL_EXPANDED]): full 2-row header + [UnifiedTelemetryStrip].
 * Vertical swipe down/up steps between tiers with zero extra horizontal buttons.
 */
@Composable
internal fun UnifiedPhoneChatTopBarContent(
    state: ChatProjection,
    session: SessionProjection,
    continuity: ChatContinuity,
    tokens: UiSkinTokens,
    hasModelSettings: Boolean,
    subagents: SubagentCounts,
    openPermissions: (() -> Unit)?,
    densityTier: ChatTopBarDensityTier = ChatTopBarDensityTier.DEFAULT,
    onDensityTierChange: (ChatTopBarDensityTier) -> Unit = {},
    onBack: () -> Unit,
    onOpenSessionInfo: () -> Unit,
    onOpenSubagentDashboard: () -> Unit,
    onOpenModelPanel: () -> Unit,
    onOpenContextPanel: () -> Unit,
    trailingActions: @Composable () -> Unit,
) {
    val backDesc = stringResource(R.string.common_back)
    val backToHomeDesc = stringResource(R.string.chat_menu_back_to_home)
    val sessionInfoDesc = stringResource(R.string.chat_session_info_open_desc)
    val swipeHintDesc = stringResource(R.string.chat_topbar_swipe_hint_desc)
    val sessionNav = LocalSessionNavigationController.current
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val reduceMotion = LocalReduceMotion.current
    val dragThresholdPx = with(density) { ChatTopBarDensityTier.DRAG_STEP_THRESHOLD_DP.dp.toPx() }
    val backClickModifier = if (sessionNav.backStackDepth > 0) {
        Modifier.combinedClickable(
            onClick = onBack,
            onLongClickLabel = backToHomeDesc,
            onLongClick = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                sessionNav.onBackToHome()
            },
        )
    } else {
        Modifier.clickable(onClick = onBack)
    }

    val activeCtx = selectFreshestSessionContext(state.sessionTelemetry?.overview, state.sessionContext)
    val alerts = selectFreshestSessionAlerts(state.sessionTelemetry, state.sessionContext, UiVisualPolicy.DEFAULT)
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
    val ctxBudget = resolveContextBudgetSpec(
        pct = if (ctxHasData) ctxPct else null,
        stale = ctxStale,
        hasAnyAlert = alerts.isNotEmpty(),
        tokens = tokens,
        visualPolicy = UiVisualPolicy.DEFAULT,
    )
    val ctxStatusDesc = stringResource(
        if (ctxHasData) R.string.chat_topbar_ctx_and_status_desc else R.string.chat_topbar_session_status,
    )

    val fullRoleTileSize = if (tokens.capabilities.floatingChrome) {
        ChatTopBarMetrics.GLASS_ROLE_TILE_SIZE_DP.dp
    } else {
        ChatTopBarMetrics.PAPER_ROLE_TILE_SIZE_DP.dp
    }
    val roleTileSize = when (densityTier) {
        ChatTopBarDensityTier.MINIMAL_NUMERIC -> 22.dp
        ChatTopBarDensityTier.COMPACT_SINGLE -> 24.dp
        ChatTopBarDensityTier.FULL_EXPANDED -> fullRoleTileSize
    }
    val backSlotHeightDp = if (densityTier == ChatTopBarDensityTier.MINIMAL_NUMERIC) 32.dp else 36.dp

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(
                animationSpec = if (reduceMotion) {
                    tween(durationMillis = 80)
                } else {
                    spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    )
                },
            )
            .pointerInput(session.id, densityTier) {
                var totalDragPx = 0f
                var stepped = false
                detectVerticalDragGestures(
                    onDragStart = {
                        totalDragPx = 0f
                        stepped = false
                    },
                    onDragEnd = {
                        totalDragPx = 0f
                        stepped = false
                    },
                    onDragCancel = {
                        totalDragPx = 0f
                        stepped = false
                    },
                    onVerticalDrag = { change, dragAmount ->
                        if (!stepped) {
                            totalDragPx += dragAmount
                            val target = ChatTopBarDensityTier.resolveVerticalDragTarget(
                                current = densityTier,
                                totalDragDeltaPx = totalDragPx,
                                thresholdPx = dragThresholdPx,
                            )
                            if (target != densityTier) {
                                change.consume()
                                stepped = true
                                totalDragPx = 0f
                                onDensityTierChange(target)
                            }
                        }
                    },
                )
            },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ChatTopBarMetrics.TOP_BAR_MAIN_ROW_SPACING_DP.dp),
        ) {
            Box(
                contentAlignment = Alignment.CenterStart,
                modifier = Modifier
                    .layout { measurable, _ ->
                        val hitW = maxOf(ChatTopBarMetrics.TOP_BAR_BACK_HIT_TARGET_WIDTH_DP, UNIFIED_TOP_BAR_MIN_HIT_DP).dp.roundToPx()
                        val hitH = maxOf(ChatTopBarMetrics.TOP_BAR_BACK_HIT_TARGET_HEIGHT_DP, UNIFIED_TOP_BAR_MIN_HIT_DP).dp.roundToPx()
                        val slotW = ChatTopBarMetrics.TOP_BAR_BACK_VISUAL_WIDTH_DP.dp.roundToPx()
                        val slotH = backSlotHeightDp.roundToPx()
                        val placeable = measurable.measure(Constraints.fixed(hitW, hitH))
                        layout(slotW, slotH) {
                            placeable.place(0, (slotH - hitH) / 2)
                        }
                    }
                    .semantics { contentDescription = backDesc }
                    .then(backClickModifier)
                    .padding(start = 3.dp),
            ) {
                ChatTopBarBackChevronIcon(tint = tokens.colors.inkPrimary, size = 16.dp)
            }

            Box(modifier = Modifier.padding(start = 2.dp).wrapContentSize()) {
                PocketRoleTile(
                    roleKey = session.streamSource.ifBlank { session.agent },
                    size = roleTileSize,
                    nightMode = tokens.night,
                )
            }

            when (densityTier) {
                ChatTopBarDensityTier.MINIMAL_NUMERIC -> {
                    UnifiedPhoneTopBarL1NumericCenter(
                        state = state,
                        session = session,
                        continuity = continuity,
                        tokens = tokens,
                        subagents = subagents,
                        ctxHasData = ctxHasData,
                        ctxPct = ctxPct,
                        ctxLabel = ctxLabel,
                        ctxBudget = ctxBudget,
                        ctxStatusDesc = ctxStatusDesc,
                        openPermissions = openPermissions,
                        onOpenSubagentDashboard = onOpenSubagentDashboard,
                        onOpenContextPanel = onOpenContextPanel,
                        modifier = Modifier.weight(1f),
                    )
                }

                ChatTopBarDensityTier.COMPACT_SINGLE -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 36.dp),
                    ) {
                        Box(
                            contentAlignment = Alignment.CenterStart,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 36.dp)
                                .semantics { contentDescription = sessionInfoDesc }
                                .clickable(onClick = onOpenSessionInfo)
                                .padding(horizontal = ChatTopBarMetrics.TOP_BAR_TITLE_HORIZONTAL_PADDING_DP.dp),
                        ) {
                            Text(
                                text = localizedChatTopBarTitle(session),
                                fontFamily = tokens.typography.titleFont,
                                fontSize = tokens.typography.topBarTitleSp.sp,
                                lineHeight = (tokens.typography.topBarTitleSp + 3.5f).sp,
                                fontWeight = FontWeight.Bold,
                                color = tokens.colors.inkPrimary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        if (ctxHasData && ctxLabel.isNotEmpty()) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .heightIn(min = 22.dp)
                                    .clip(CircleShape)
                                    .background(tokens.colors.softTint(tokens.colors.accent, strong = false))
                                    .border(0.65.dp, tokens.colors.accent.copy(alpha = 0.28f), CircleShape)
                                    .semantics { contentDescription = ctxStatusDesc }
                                    .clickable(onClick = onOpenContextPanel)
                                    .padding(horizontal = 6.5.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = ctxLabel,
                                    fontSize = 10.5.sp,
                                    lineHeight = 13.sp,
                                    fontFamily = tokens.typography.metaFont,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ctxBudget.textColor,
                                    maxLines = 1,
                                    softWrap = false,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                )
                            }
                        }
                    }
                }

                ChatTopBarDensityTier.FULL_EXPANDED -> {
                    Box(
                        contentAlignment = Alignment.CenterStart,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 36.dp)
                            .semantics { contentDescription = sessionInfoDesc }
                            .clickable(onClick = onOpenSessionInfo)
                            .padding(horizontal = ChatTopBarMetrics.TOP_BAR_TITLE_HORIZONTAL_PADDING_DP.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = localizedChatTopBarTitle(session),
                            fontFamily = tokens.typography.titleFont,
                            fontSize = tokens.typography.topBarTitleSp.sp,
                            lineHeight = (tokens.typography.topBarTitleSp + 4.5f).sp,
                            fontWeight = FontWeight.Bold,
                            color = tokens.colors.inkPrimary,
                            maxLines = ChatTopBarMetrics.TOP_BAR_TITLE_MAX_LINES,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            trailingActions()
        }

        if (densityTier == ChatTopBarDensityTier.FULL_EXPANDED) {
            UnifiedTelemetryStrip(
                state = state,
                session = session,
                hasModelSettings = hasModelSettings,
                subagents = subagents,
                pillHeight = ChatTopBarMetrics.secondRowPillHeight,
                isLandscapePad = false,
                onOpenSubagents = onOpenSubagentDashboard,
                onOpenModelPanel = onOpenModelPanel,
                onOpenContextPanel = onOpenContextPanel,
                onOpenPermissions = openPermissions,
                onOpenGoalStatus = {
                    continuity.showGoalInspectorSheet.value = true
                    continuity.goalCardExpandNonce.intValue += 1
                },
                onOpenScheduledTasks = {
                    continuity.showScheduledTasksSheet.value = true
                },
            )
        }

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp)
                .semantics { contentDescription = swipeHintDesc },
        ) {
            Box(
                modifier = Modifier
                    .width(16.dp)
                    .height(2.5.dp)
                    .clip(CircleShape)
                    .background(tokens.colors.inkSecondary.copy(alpha = 0.28f)),
            )
        }
    }
}

@Composable
private fun UnifiedPhoneTopBarL1NumericCenter(
    state: ChatProjection,
    session: SessionProjection,
    continuity: ChatContinuity,
    tokens: UiSkinTokens,
    subagents: SubagentCounts,
    ctxHasData: Boolean,
    ctxPct: Double?,
    ctxLabel: String,
    ctxBudget: ContextBudgetSpec,
    ctxStatusDesc: String,
    openPermissions: (() -> Unit)?,
    onOpenSubagentDashboard: () -> Unit,
    onOpenContextPanel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val showSubagents = subagents.total > 0 || subagents.active > 0
    val showContext = ctxHasData && ctxPct != null && ctxLabel.isNotEmpty()
    val sessionRunning = isChatSessionRunning(state.chatStatus, session.status, state.runProgress)
    val hasPendingApproval = state.runProgress?.pendingApproval != null
    val slashReceipts = LocalSlashController.current?.receipts?.values.orEmpty()
    val goalModeActive = resolveGoalModeActiveForSession(
        sessionId = session.id,
        chatStatus = state.chatStatus,
        sessionStatus = session.status,
        runProgress = state.runProgress,
        receiptGroups = slashReceipts,
        sessionGoal = state.sessionGoal,
    )

    val permissionPlatform = remember(session.agent, session.id) {
        resolveComposerPermissionPlatform(session.agent, session.id)
    }
    val codexSnapshots by CodexSessionPermissionsCache.snapshots.collectAsState()
    val agySnapshot by AntigravityGlobalPermissionsStore.snapshot.collectAsState()
    val env = state.sessionTelemetry?.environment ?: state.sessionContext?.environment
    val permissionSpec = remember(permissionPlatform, codexSnapshots[session.id.trim()], agySnapshot, env) {
        when (permissionPlatform) {
            ComposerPermissionPlatform.CODEX -> {
                val cached = codexSnapshots[session.id.trim()]
                resolveComposerPermissionPillSpec(
                    platform = permissionPlatform,
                    permissionMode = cached?.permissionMode ?: env?.permission,
                    sandbox = cached?.sandbox,
                    approvalPolicy = cached?.approvalPolicy,
                )
            }
            ComposerPermissionPlatform.ANTIGRAVITY -> resolveComposerPermissionPillSpec(
                platform = permissionPlatform,
                permissionMode = agySnapshot?.permissionMode ?: env?.permission,
                terminalAutoExecution = agySnapshot?.terminalAutoExecution ?: env?.terminalAutoExecution,
                artifactReviewMode = agySnapshot?.artifactReviewMode ?: env?.artifactReviewMode,
            )
            null -> null
        }
    }
    val hasPermissionWarning = permissionSpec?.posture == PermissionPostureTone.FULL_HIGH_RISK ||
        permissionSpec?.posture == PermissionPostureTone.FULL_AUTO

    val pillBorderColor = tokens.colors.divider.copy(alpha = 0.62f)
    val subagentHierarchy = resolveSubagentIconHierarchy(session)
    val subagentDesc = if (subagents.active > 0) {
        stringResource(R.string.chat_subagent_desc_active, subagents.active, subagents.total)
    } else {
        stringResource(R.string.chat_subagent_desc_idle, subagents.total)
    }
    val permissionsDesc = stringResource(R.string.chat_session_info_permissions)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        modifier = modifier.heightIn(min = 32.dp),
    ) {
        if (showSubagents) {
            val active = subagents.active > 0
            val countText = when {
                active && subagents.total > 0 -> "${subagents.active}/${subagents.total}"
                active -> "${subagents.active}"
                else -> "${subagents.total}"
            }
            val bg = if (active) tokens.colors.softTint(tokens.colors.accent, strong = false) else tokens.colors.insetBg
            val border = if (active) tokens.colors.accent.copy(alpha = 0.36f) else pillBorderColor
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .heightIn(min = 24.dp)
                    .clip(CircleShape)
                    .background(bg)
                    .border(0.7.dp, border, CircleShape)
                    .semantics { contentDescription = subagentDesc }
                    .clickable(onClick = onOpenSubagentDashboard)
                    .padding(horizontal = 7.5.dp, vertical = 2.dp),
            ) {
                SubagentClusterIcon(
                    tint = if (active) tokens.colors.accent else tokens.colors.inkSecondary,
                    active = active,
                    hierarchy = subagentHierarchy,
                    night = tokens.night,
                    modifier = Modifier.size(width = 14.dp, height = 11.5.dp),
                )
                Text(
                    text = countText,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    fontFamily = tokens.typography.metaFont,
                    fontWeight = FontWeight.SemiBold,
                    color = if (active) tokens.colors.accent else tokens.colors.inkPrimary,
                    maxLines = 1,
                    softWrap = false,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
            }
        }

        if (showContext && ctxPct != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .heightIn(min = 24.dp)
                    .clip(CircleShape)
                    .background(tokens.colors.insetBg)
                    .border(0.7.dp, pillBorderColor, CircleShape)
                    .semantics { contentDescription = ctxStatusDesc }
                    .clickable(onClick = onOpenContextPanel)
                    .padding(horizontal = 7.5.dp, vertical = 2.dp),
            ) {
                MinimalContextMiniRing(
                    pct = ctxPct,
                    ringColor = ctxBudget.ringColor,
                    trackColor = tokens.colors.divider.copy(alpha = 0.72f),
                    size = 11.dp,
                )
                Text(
                    text = ctxLabel,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    fontFamily = tokens.typography.metaFont,
                    fontWeight = FontWeight.SemiBold,
                    color = ctxBudget.textColor,
                    maxLines = 1,
                    softWrap = false,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
            }
        }

        if (!showSubagents && !showContext) {
            val turnCount = state.mapData.turns.size
            val statusDotColor = when {
                hasPendingApproval -> tokens.colors.warn
                sessionRunning -> tokens.colors.live
                else -> tokens.colors.inkSecondary.copy(alpha = 0.55f)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier
                    .heightIn(min = 24.dp)
                    .clip(CircleShape)
                    .background(tokens.colors.insetBg)
                    .border(0.7.dp, pillBorderColor, CircleShape)
                    .semantics { contentDescription = ctxStatusDesc }
                    .clickable(onClick = onOpenContextPanel)
                    .padding(horizontal = 8.5.dp, vertical = 2.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(statusDotColor),
                )
                if (turnCount > 0) {
                    Text(
                        text = "$turnCount",
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        fontFamily = tokens.typography.metaFont,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.inkSecondary,
                        maxLines = 1,
                        softWrap = false,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                    )
                } else {
                    MinimalStatusPulseIcon(tint = tokens.colors.inkSecondary, size = 12.dp)
                }
            }
        }

        if (goalModeActive) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .clickable {
                        continuity.showGoalInspectorSheet.value = true
                        continuity.goalCardExpandNonce.intValue += 1
                    },
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(tokens.colors.accent),
                )
            }
        }

        if (hasPermissionWarning && openPermissions != null) {
            val dotColor = if (permissionSpec?.posture == PermissionPostureTone.FULL_HIGH_RISK) {
                tokens.colors.danger
            } else {
                tokens.colors.warn
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .semantics { contentDescription = permissionsDesc }
                    .clickable(onClick = openPermissions),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
            }
        } else if (hasPendingApproval && (showSubagents || showContext)) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .semantics { contentDescription = ctxStatusDesc }
                    .clickable(onClick = onOpenContextPanel),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(tokens.colors.warn),
                )
            }
        }
    }
}

@Composable
private fun MinimalContextMiniRing(
    pct: Double,
    ringColor: Color,
    trackColor: Color,
    size: Dp,
) {
    val sweep = ((pct / 100.0).toFloat().coerceIn(0f, 1f)) * 360f
    Canvas(modifier = Modifier.size(size)) {
        val strokeW = 1.8.dp.toPx()
        val inset = strokeW / 2f
        val arcSize = Size(this.size.width - strokeW, this.size.height - strokeW)
        val topLeft = Offset(inset, inset)
        drawArc(
            color = trackColor,
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokeW, cap = StrokeCap.Round),
        )
        if (sweep > 0f) {
            drawArc(
                color = ringColor,
                startAngle = -90f,
                sweepAngle = sweep.coerceAtLeast(10f),
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokeW, cap = StrokeCap.Round),
            )
        }
    }
}

@Composable
private fun MinimalStatusPulseIcon(
    tint: Color,
    size: Dp,
) {
    Canvas(modifier = Modifier.size(size)) {
        val sw = 1.4.dp.toPx()
        val pulse = Path().apply {
            moveTo(this@Canvas.size.width * 0.08f, this@Canvas.size.height * 0.54f)
            lineTo(this@Canvas.size.width * 0.28f, this@Canvas.size.height * 0.54f)
            lineTo(this@Canvas.size.width * 0.42f, this@Canvas.size.height * 0.20f)
            lineTo(this@Canvas.size.width * 0.58f, this@Canvas.size.height * 0.80f)
            lineTo(this@Canvas.size.width * 0.72f, this@Canvas.size.height * 0.44f)
            lineTo(this@Canvas.size.width * 0.92f, this@Canvas.size.height * 0.44f)
        }
        drawPath(
            path = pulse,
            color = tint,
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}
