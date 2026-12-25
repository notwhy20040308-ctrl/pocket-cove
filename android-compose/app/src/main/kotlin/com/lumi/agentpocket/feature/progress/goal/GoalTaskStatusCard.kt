package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Pure state projection for the unified collapsible `/goal` long-task card (IDEA-030).
 * Ensures ONE single unified element appears whenever Goal Mode is active (via active `/goal`
 * receipt OR running `runProgress.goal`), suppressing duplicate stacked status strips.
 */
internal data class GoalTaskCardState(
    val active: Boolean,
    val submitting: Boolean,
    val isRunning: Boolean,
    val goalTitle: String,
    val goalDetail: String,
    val collapsedHeadline: String,
    val focusText: String?,
    val phaseLabel: String?,
    val doneSteps: Int,
    val totalSteps: Int,
    val stepProgressFraction: Float?,
    val activeSubagentCount: Int,
    val totalSubagentCount: Int,
    val suppressSeparateGoalStrip: Boolean,
    val suppressStreamingProgressBar: Boolean,
    val phaseRaw: String? = null,
    val goalStatusRaw: String? = null,
    val waitingOnSubagents: Boolean = false,
    val liveActivitySummary: String? = null,
    val liveToolCount: Int = 0,
    val queuedCount: Int = 0
) {
    companion object {
        val INACTIVE = GoalTaskCardState(
            active = false,
            submitting = false,
            isRunning = false,
            goalTitle = "",
            goalDetail = "",
            collapsedHeadline = "",
            focusText = null,
            phaseLabel = null,
            doneSteps = 0,
            totalSteps = 0,
            stepProgressFraction = null,
            activeSubagentCount = 0,
            totalSubagentCount = 0,
            suppressSeparateGoalStrip = false,
            suppressStreamingProgressBar = false,
            phaseRaw = null,
            goalStatusRaw = null,
            waitingOnSubagents = false
        )
    }
}

internal fun resolveGoalTaskCardState(
    sessionId: String,
    chatStatus: String?,
    sessionStatus: String?,
    streamCursorNotice: StreamCursorNoticeKind = StreamCursorNoticeKind.NONE,
    runProgress: RunProgressModels.RunProgressSnapshot?,
    planSteps: List<WorkbenchModels.PlanStepItem>,
    receiptGroups: Collection<List<SlashReceipt>>,
    sessionSubagentCounts: SubagentCounts = SubagentCounts(active = 0, total = 0),
    sessionGoal: RunProgressModels.RunGoal? = null,
    liveTools: List<LiveToolActivity> = emptyList(),
    queuedCount: Int = 0
): GoalTaskCardState {
    // Fast short-circuit BEFORE scanning receipts, steps, or subagents when /goal is not active
    val active = resolveGoalModeActiveForSession(
        sessionId = sessionId,
        chatStatus = chatStatus,
        sessionStatus = sessionStatus,
        runProgress = runProgress,
        receiptGroups = receiptGroups,
        sessionGoal = sessionGoal
    )
    if (!active) return GoalTaskCardState.INACTIVE

    val isRunning = isChatSessionRunning(chatStatus, sessionStatus, runProgress)
    val submitting = !isRunning && sessionId.isNotBlank() && receiptGroups.any { list ->
        list.any { it.intent.sid == sessionId && isGoalModeActiveReceipt(it) && it.mode == SlashReceipt.Mode.BUSY }
    }

    val effectiveGoal = sessionGoal ?: runProgress?.goal?.takeIf(::isSessionLongGoal)
    val effectiveSteps = progressSteps(runProgress, planSteps)
    val doneSteps = effectiveSteps.count { it.isDone }
    val totalSteps = effectiveSteps.size
    val progressFrac = if (totalSteps > 0) (doneSteps.toFloat() / totalSteps.toFloat()).coerceIn(0f, 1f) else null

    val goalTitle = effectiveGoal?.title?.trim().orEmpty()
    val goalDetail = effectiveGoal?.detail?.trim().orEmpty()
    val focusText = runProgress?.focus?.trim()?.takeIf { it.isNotEmpty() }
    val phaseLabel = RunProgressModels.phaseLabel(runProgress?.phase).takeIf { it.isNotBlank() }
    val activeStepTitle = effectiveSteps.firstOrNull { it.isInProgress }?.title?.trim()?.takeIf { it.isNotEmpty() }
    val collapsedHeadline = goalTitle.ifBlank { focusText ?: activeStepTitle ?: "" }

    val progressSubagents = runProgress?.subagents.orEmpty()
    val progressActiveSubs = progressSubagents.count {
        it.status.lowercase() in setOf("running", "active", "in_progress", "working")
    }
    val activeSubagentCount = maxOf(progressActiveSubs, sessionSubagentCounts.active)
    val totalSubagentCount = maxOf(progressSubagents.size, sessionSubagentCounts.total)

    val hasCursorNotice = streamCursorNotice.requiresAttention
    val hasPendingApproval = runProgress?.pendingApproval != null
    val hasIdleBackgroundTasks = !isRunning && RunProgressModels.hasActiveBackgroundTasks(runProgress, liveTools)
    val goalStatusRaw = effectiveGoal?.status?.trim()?.lowercase(java.util.Locale.ROOT)?.takeIf { it.isNotEmpty() }
    val waitingOnSubagents = !isRunning && activeSubagentCount > 0

    // ISS-334: Surface current-turn live commands/subagent calls on the unified goal card (even when
    // the goal is blocked/paused while a new turn is running), and clear automatically once idle.
    val turnLiveTools = if (isRunning || submitting || waitingOnSubagents) liveTools else emptyList()
    val activeTool = turnLiveTools.lastOrNull {
        it.state.lowercase(java.util.Locale.ROOT) in setOf("running", "active", "in_progress", "pending", "calling")
    } ?: turnLiveTools.lastOrNull()
    val liveActivitySummary: String? = when {
        activeTool != null -> {
            val rawLabel = activeTool.summary.trim()
                .ifBlank { activeTool.target.trim() }
                .ifBlank { activeTool.name.trim() }
            val rolePrefix = activeTool.subagentRole?.trim()?.takeIf { activeTool.isSubagent && it.isNotEmpty() }
            val base = if (rolePrefix != null && !rawLabel.contains(rolePrefix)) "$rolePrefix · $rawLabel" else rawLabel
            base.takeIf { it.isNotBlank() }?.let { PocketModels.truncate(it.replace('\n', ' '), 56) }
        }
        isRunning -> focusText ?: activeStepTitle ?: phaseLabel
        else -> null
    }

    return GoalTaskCardState(
        active = true,
        submitting = submitting,
        isRunning = isRunning,
        goalTitle = goalTitle,
        goalDetail = goalDetail,
        collapsedHeadline = collapsedHeadline,
        focusText = focusText,
        phaseLabel = phaseLabel,
        doneSteps = doneSteps,
        totalSteps = totalSteps,
        stepProgressFraction = progressFrac,
        activeSubagentCount = activeSubagentCount,
        totalSubagentCount = totalSubagentCount,
        suppressSeparateGoalStrip = true,
        suppressStreamingProgressBar = !hasCursorNotice && !hasPendingApproval && !hasIdleBackgroundTasks,
        phaseRaw = runProgress?.phase,
        goalStatusRaw = goalStatusRaw,
        waitingOnSubagents = waitingOnSubagents,
        liveActivitySummary = liveActivitySummary,
        liveToolCount = turnLiveTools.size,
        queuedCount = queuedCount.coerceAtLeast(0)
    )
}

internal data class GoalTaskCardVisualSpec(
    val paper: Boolean,
    val glassTier: GlassMaterialTier?,
    val containerColor: Color,
    val borderColor: Color,
    val paperLeftRuleColor: Color,
    val beaconColor: Color,
    val beaconHaloColor: Color,
    val titleColor: Color,
    val secondaryColor: Color,
    val badgeBg: Color,
    val badgeInk: Color,
    val progressTrack: Color,
    val progressFill: Color,
    val actionBg: Color,
    val actionInk: Color,
    val stopBg: Color,
    val stopInk: Color,
    val dividerColor: Color
)

/**
 * Skin-driven visual token resolver for [GoalTaskStatusCard] (IDEA-030):
 * - Floating chrome skins: [GlassMaterialTier.FLOATING_GEM] + warm amber hairline rim.
 * - Editorial skins: warm note stock + seal left rule, strictly 0 `GlassProbe` hits,
 *   0 `surfaceVariant`, 0 emoji.
 */
internal fun resolveGoalTaskCardVisualSpec(
    tokens: UiSkinTokens
): GoalTaskCardVisualSpec {
    val night = tokens.night
    if (!tokens.capabilities.floatingChrome) {
        val seal = tokens.colors.sealAccent
        val ink = tokens.colors.inkPrimary
        val inkMuted = tokens.colors.inkSecondary
        val inset = tokens.colors.insetBg
        val noteBg = if (night) Color(0xFF332C24) else Color(0xFFF0E4CD)
        val noteEdge = if (night) Color(0xFF745A3E) else Color(0xFFC5A675)
        return GoalTaskCardVisualSpec(
            paper = true,
            glassTier = null,
            containerColor = noteBg,
            borderColor = noteEdge,
            paperLeftRuleColor = seal,
            beaconColor = seal,
            beaconHaloColor = Color.Transparent,
            titleColor = ink,
            secondaryColor = inkMuted,
            badgeBg = inset,
            badgeInk = ink,
            progressTrack = tokens.colors.divider,
            progressFill = seal,
            actionBg = inset,
            actionInk = ink,
            stopBg = tokens.colors.danger,
            stopInk = tokens.colors.onAccent,
            dividerColor = tokens.colors.divider
        )
    }
    val palette = tokens.palette
    val amber = if (night) Color(0xFFFFC46B) else Color(0xFFE88B2B)
    val inkMain = tokens.colors.inkPrimary
    val inkSub = tokens.colors.inkSecondary
    val glassBase = resolveComposerFloatingSurfaceCore(night = night, palette = palette, tint = amber)
    val inlayFill = resolveGlassMaterialSpec(GlassMaterialTier.INLAY_CONTROL, night, palette).inlayFill
    return GoalTaskCardVisualSpec(
        paper = false,
        glassTier = GlassMaterialTier.FLOATING_GEM,
        containerColor = lerp(glassBase, amber, if (night) 0.08f else 0.06f),
        borderColor = amber.copy(alpha = if (night) 0.42f else 0.34f),
        paperLeftRuleColor = Color.Transparent,
        beaconColor = amber,
        beaconHaloColor = amber.copy(alpha = if (night) 0.30f else 0.22f),
        titleColor = inkMain,
        secondaryColor = inkSub,
        badgeBg = amber.copy(alpha = if (night) 0.16f else 0.12f),
        badgeInk = if (night) amber else Color(0xFF9A540E),
        progressTrack = inkMain.copy(alpha = if (night) 0.12f else 0.08f),
        progressFill = amber,
        actionBg = inlayFill,
        actionInk = inkMain,
        stopBg = tokens.colors.danger,
        stopInk = tokens.colors.onAccent,
        dividerColor = inkMain.copy(alpha = if (night) 0.10f else 0.08f)
    )
}

internal fun resolveGoalTaskCardVisualSpec(
    paper: Boolean,
    night: Boolean,
    palette: String
): GoalTaskCardVisualSpec = resolveGoalTaskCardVisualSpec(
    BuiltInSkinsBootstrap.resolveSkinTokens(editorialSurface = paper, night = night, palette = palette)
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GoalTaskStatusCard(
    sessionId: String,
    cardState: GoalTaskCardState,
    turnStartedAt: String?,
    @Suppress("UNUSED_PARAMETER") paper: Boolean,
    night: Boolean,
    palette: String,
    onOpenFullProgress: () -> Unit,
    onOpenSubagents: (() -> Unit)? = null,
    canStopAndEdit: Boolean = false,
    onStopAndEdit: (() -> Unit)? = null,
    onStopTurn: (() -> Unit)? = null,
    onClearGoal: (() -> Unit)? = null,
    expandRequestNonce: Int = 0,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    showElapsed: Boolean = true,
    externalTier: RunProgressDensityTier? = null,
    onExternalTierChange: ((RunProgressDensityTier) -> Unit)? = null,
    renderMicroPillExternally: Boolean = true,
) {
    if (!cardState.active) return

    val appContext = LocalContext.current.applicationContext
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val dragThresholdPx = with(density) { RunProgressDensityTier.DRAG_STEP_THRESHOLD_DP.dp.toPx() }
    var localPreferredTier by remember(sessionId) {
        mutableStateOf(if (compact) RunProgressDensityTier.SUMMARY_BAR else RunProgressDensityTier.DEFAULT)
    }
    LaunchedEffect(sessionId, compact, externalTier) {
        if (externalTier == null && !compact && sessionId.isNotBlank()) {
            localPreferredTier = withContext(Dispatchers.IO) {
                PocketStore(appContext).use { store ->
                    RunProgressDensityTier.readForSession(store, sessionId)
                }
            }
        }
    }
    val preferredTier = externalTier ?: localPreferredTier
    val latestOnExternalTierChange = rememberUpdatedState(onExternalTierChange)
    val updatePreferredTier: (RunProgressDensityTier) -> Unit = remember(sessionId, appContext, scope, externalTier != null) {
        { next ->
            if (externalTier != null) {
                latestOnExternalTierChange.value?.invoke(next)
            } else if (localPreferredTier != next) {
                localPreferredTier = next
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                if (sessionId.isNotBlank()) {
                    scope.launch(Dispatchers.IO) {
                        PocketStore(appContext).use { store ->
                            RunProgressDensityTier.writeForSession(store, sessionId, next)
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(expandRequestNonce) {
        if (expandRequestNonce > 0) {
            updatePreferredTier(RunProgressDensityTier.INLINE_EXPANDED)
        }
    }
    val goalNeedsAttention = cardState.goalStatusRaw in setOf("blocked", "failed")
    val effectiveTier = RunProgressDensityTier.resolveEffectiveTier(
        preferred = if (compact && preferredTier == RunProgressDensityTier.MICRO_PILL) {
            RunProgressDensityTier.SUMMARY_BAR
        } else {
            preferredTier
        },
        needsAttention = goalNeedsAttention,
        hasExpandableContent = true,
    )
    val expanded = effectiveTier == RunProgressDensityTier.INLINE_EXPANDED
    val latestEffectiveTier = rememberUpdatedState(effectiveTier)
    val swipeResizeModifier = if (compact) {
        Modifier
    } else {
        Modifier.pointerInput(sessionId, dragThresholdPx) {
            var accumulated = 0f
            var triggered = false
            detectVerticalDragGestures(
                onDragStart = {
                    accumulated = 0f
                    triggered = false
                },
                onDragEnd = {
                    accumulated = 0f
                    triggered = false
                },
                onDragCancel = {
                    accumulated = 0f
                    triggered = false
                },
                onVerticalDrag = { _, dragAmount ->
                    if (triggered) return@detectVerticalDragGestures
                    accumulated += dragAmount
                    val current = latestEffectiveTier.value
                    val target = RunProgressDensityTier.resolveVerticalDragTarget(
                        current = current,
                        totalDragDeltaPx = accumulated,
                        thresholdPx = dragThresholdPx,
                    )
                    if (target != current) {
                        triggered = true
                        updatePreferredTier(target)
                    }
                },
            )
        }
    }
    val surfaceProvider = LocalUiSurfaceProvider.current
    val skinTokens = rememberUiSkinTokens(night = night, palette = palette)
    val beaconColor = if (skinTokens.capabilities.floatingChrome) skinTokens.colors.warn else skinTokens.colors.sealAccent
    val beaconHaloColor = if (skinTokens.capabilities.floatingChrome) {
        beaconColor.copy(alpha = if (night) 0.17f else 0.12f)
    } else {
        Color.Transparent
    }
    val titleColor = skinTokens.colors.inkPrimary
    val secondaryColor = skinTokens.colors.inkSecondary
    val badgeInk = if (skinTokens.capabilities.floatingChrome) beaconColor else skinTokens.colors.inkPrimary
    val badgeBg = if (skinTokens.capabilities.floatingChrome) {
        beaconColor.copy(alpha = if (night) 0.16f else 0.12f)
    } else {
        skinTokens.colors.insetBg
    }
    val progressTrack = skinTokens.colors.divider
    val progressFill = beaconColor
    val stopBg = skinTokens.colors.danger
    val stopInk = skinTokens.colors.onAccent
    val dividerColor = skinTokens.colors.divider

    val reduceMotion = LocalReduceMotion.current
    val motion = rememberVisibleDecorativeMotion(
        reduceMotion = reduceMotion,
        active = skinTokens.capabilities.floatingChrome && (cardState.isRunning || cardState.submitting || cardState.waitingOnSubagents),
    )
    val pulse = rememberDecorativePhase(
        enabled = motion.enabled,
        durationMillis = 1900,
        initialValue = 0.52f,
    )
    val staticPulse = remember { mutableFloatStateOf(0.92f) }

    val surfaceShape = if (compact && !expanded) skinTokens.shapes.island else skinTokens.shapes.card
    val surfaceMod = with(surfaceProvider) {
        Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .floatingOverlaySurface(
                tokens = skinTokens,
                tint = beaconColor,
                shape = surfaceShape,
            )
    }

    val baseStatusLine: String? = when {
        cardState.submitting -> null
        cardState.goalStatusRaw == "paused" -> stringResource(R.string.goal_status_paused)
        cardState.goalStatusRaw == "blocked" -> stringResource(R.string.goal_status_blocked)
        cardState.waitingOnSubagents && cardState.activeSubagentCount > 1 ->
            stringResource(R.string.goal_status_waiting_subagents_count, cardState.activeSubagentCount)
        cardState.waitingOnSubagents -> stringResource(R.string.goal_status_waiting_subagents)
        !cardState.isRunning -> stringResource(R.string.goal_status_active)
        else -> null
    }
    val liveSummary = cardState.liveActivitySummary?.takeIf { it.isNotBlank() && it != cardState.collapsedHeadline }
    val statusLine: String? = when {
        baseStatusLine != null && liveSummary != null -> "$baseStatusLine · $liveSummary"
        baseStatusLine != null -> baseStatusLine
        liveSummary != null -> liveSummary
        else -> null
    }
    val fallbackTitle = when {
        cardState.submitting -> stringResource(R.string.chat_goal_mode_submitting_title)
        !statusLine.isNullOrBlank() -> statusLine
        else -> stringResource(R.string.chat_goal_mode_active_title)
    }
    val collapsedTitle = cardState.collapsedHeadline.ifBlank { fallbackTitle }
    val showStatusSubtitle = !statusLine.isNullOrBlank() && cardState.collapsedHeadline.isNotBlank()
    val fullObjective = buildString {
        append(cardState.goalTitle.ifBlank { fallbackTitle })
        if (cardState.goalDetail.isNotBlank() && cardState.goalDetail != cardState.goalTitle) {
            append("\n")
            append(cardState.goalDetail)
        }
    }
    val toggleDesc = stringResource(
        if (expanded) R.string.chat_goal_card_toggle_collapse else R.string.chat_goal_card_toggle_expand
    )
    val pillShape = skinTokens.shapes.chip

    if (effectiveTier == RunProgressDensityTier.MICRO_PILL) {
        if (!renderMicroPillExternally) return
        val microGoalLabel = stringResource(R.string.chat_progress_micro_goal)
        val microExpandDesc = stringResource(R.string.chat_progress_micro_expand_desc)
        val microMetric = when {
            cardState.totalSteps > 0 -> "${cardState.doneSteps}/${cardState.totalSteps}"
            cardState.activeSubagentCount > 0 -> "✦ ${cardState.activeSubagentCount}"
            else -> microGoalLabel
        }
        val microPillMod = with(surfaceProvider) {
            Modifier.floatingOverlaySurface(
                tokens = skinTokens,
                tint = beaconColor,
                shape = CircleShape,
            )
        }
        Box(
            modifier = modifier
                .fillMaxWidth()
                .padding(bottom = 5.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = microPillMod
                    .then(swipeResizeModifier)
                    .semantics { contentDescription = microExpandDesc }
                    .clickable(role = Role.Button) {
                        updatePreferredTier(RunProgressDensityTier.SUMMARY_BAR)
                    }
                    .padding(horizontal = 11.dp, vertical = 4.dp),
            ) {
                Box(
                    modifier = Modifier
                        .padding(bottom = 2.dp)
                        .width(14.dp)
                        .height(2.dp)
                        .clip(CircleShape)
                        .background(secondaryColor.copy(alpha = 0.28f)),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.heightIn(min = 20.dp),
                ) {
                    GoalFlagIcon(
                        tint = beaconColor,
                        fillTint = beaconColor,
                        pulseState = pulse ?: staticPulse,
                        haloColor = beaconHaloColor,
                        sizeDp = 13.dp,
                        strokeWidthDp = 1.25.dp,
                        modifier = Modifier.graphicsLayer {}.then(motion.modifier),
                    )
                    Text(
                        text = microMetric,
                        fontSize = 11.sp,
                        lineHeight = 13.sp,
                        fontFamily = skinTokens.typography.metaFont,
                        fontWeight = FontWeight.SemiBold,
                        color = titleColor,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                        softWrap = false,
                    )
                    if (showElapsed && !turnStartedAt.isNullOrBlank()) {
                        GoalCardElapsedTimeText(
                            turnStartedAt = turnStartedAt,
                            isRunning = cardState.isRunning,
                            color = secondaryColor,
                        )
                    }
                }
            }
        }
        return
    }

    val resizeAnimModifier = if (reduceMotion) {
        Modifier.animateContentSize(animationSpec = tween(durationMillis = 80))
    } else {
        Modifier.animateContentSize(
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
        )
    }

    Box(
        modifier = modifier.then(surfaceMod).then(resizeAnimModifier)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (!skinTokens.capabilities.floatingChrome) Modifier.padding(start = 3.dp) else Modifier)
        ) {
            if (!compact) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(swipeResizeModifier)
                        .padding(top = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .width(18.dp)
                            .height(2.5.dp)
                            .clip(CircleShape)
                            .background(secondaryColor.copy(alpha = 0.26f)),
                    )
                }
            }
            // Collapsed 44dp optical pill header (L2 summary / L3 header)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 42.dp)
                    .then(swipeResizeModifier)
                    .semantics { contentDescription = toggleDesc }
                    .clickable(role = Role.Button) {
                        updatePreferredTier(
                            if (expanded) RunProgressDensityTier.SUMMARY_BAR
                            else RunProgressDensityTier.INLINE_EXPANDED,
                        )
                    }
                    .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 4.dp)
            ) {
                // Unified refined pennant flag emblem (pulse deferred strictly to isolated draw layer)
                GoalFlagIcon(
                    tint = beaconColor,
                    fillTint = beaconColor,
                    pulseState = pulse ?: staticPulse,
                    haloColor = beaconHaloColor,
                    sizeDp = 16.dp,
                    strokeWidthDp = 1.35.dp,
                    modifier = Modifier.graphicsLayer {}.then(motion.modifier),
                )

                Spacer(Modifier.width(9.dp))

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(1.dp)
                ) {
                    Text(
                        text = collapsedTitle,
                        fontSize = 12.5.sp,
                        lineHeight = 16.sp,
                        fontFamily = skinTokens.typography.titleFont,
                        fontWeight = FontWeight.SemiBold,
                        color = titleColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (showStatusSubtitle && statusLine != null && (!compact || expanded)) {
                        Text(
                            text = statusLine,
                            fontSize = 10.5.sp,
                            lineHeight = 13.sp,
                            color = badgeInk,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (cardState.totalSteps > 0) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .clip(pillShape)
                            .background(badgeBg)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "${cardState.doneSteps}/${cardState.totalSteps}",
                            fontSize = 10.5.sp,
                            fontFamily = skinTokens.typography.metaFont,
                            fontWeight = FontWeight.Bold,
                            color = badgeInk,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                // Isolated leaf ticker composable so the parent GoalTaskStatusCard never recomposes every second
                if (showElapsed && !turnStartedAt.isNullOrBlank()) {
                    GoalCardElapsedTimeText(
                        turnStartedAt = turnStartedAt,
                        isRunning = cardState.isRunning,
                        color = secondaryColor
                    )
                }

                if (cardState.activeSubagentCount > 0) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .clip(pillShape)
                            .background(badgeBg)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.chat_goal_card_badge_subagents, cardState.activeSubagentCount),
                            fontSize = 10.sp,
                            fontFamily = skinTokens.typography.metaFont,
                            fontWeight = FontWeight.SemiBold,
                            color = badgeInk,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                // Generous 44dp chevron tap target
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(44.dp)
                ) {
                    GoalCardChevronIcon(expanded = expanded, tint = secondaryColor)
                }
            }

            // Expanded Details Drawer (honors LocalReduceMotion)
            AnimatedVisibility(
                visible = expanded,
                enter = if (reduceMotion) EnterTransition.None else expandVertically(tween(200)) + fadeIn(tween(170)),
                exit = if (reduceMotion) ExitTransition.None else shrinkVertically(tween(180)) + fadeOut(tween(140))
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
                ) {
                    HorizontalDivider(color = dividerColor, thickness = 0.6.dp)

                    // Full goal objective (max 3 lines)
                    Text(
                        text = fullObjective,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = titleColor,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )

                    // Slim progress bar when plan steps exist
                    val fraction = cardState.stepProgressFraction
                    if (fraction != null && cardState.totalSteps > 0) {
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                        ) {
                            val r = CornerRadius(size.height / 2f, size.height / 2f)
                            drawRoundRect(color = progressTrack, cornerRadius = r)
                            if (fraction > 0f) {
                                drawRoundRect(
                                    color = progressFill,
                                    size = Size((size.width * fraction).coerceAtLeast(size.height), size.height),
                                    cornerRadius = r
                                )
                            }
                        }
                    }

                    // Focus & phase chips
                    if (cardState.phaseLabel != null || cardState.focusText != null) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            cardState.phaseLabel?.let { phase ->
                                Box(
                                    modifier = Modifier
                                        .clip(pillShape)
                                        .background(badgeBg)
                                        .padding(horizontal = 7.dp, vertical = 2.5.dp)
                                ) {
                                    Text(
                                        text = localizedRunPhaseLabel(cardState.phaseRaw).ifBlank { phase },
                                        fontSize = 10.5.sp,
                                        fontFamily = skinTokens.typography.metaFont,
                                        fontWeight = FontWeight.SemiBold,
                                        color = badgeInk,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                            cardState.focusText?.let { focus ->
                                Text(
                                    text = stringResource(R.string.chat_goal_card_focus_label, focus),
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                    color = secondaryColor,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    // Tappable current-turn command / activity summary strip (ISS-334)
                    if (!cardState.liveActivitySummary.isNullOrBlank()) {
                        val toolCountSuffix = if (cardState.liveToolCount > 1) " (${cardState.liveToolCount})" else ""
                        val stripMod = with(surfaceProvider) {
                            Modifier
                                .fillMaxWidth()
                                .controlPillSurface(
                                    tokens = skinTokens,
                                    shape = pillShape,
                                    active = false,
                                    tint = beaconColor,
                                )
                        }
                        Box(
                            contentAlignment = Alignment.CenterStart,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 40.dp)
                                .clickable(role = Role.Button, onClick = onOpenFullProgress)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = stripMod.padding(horizontal = 10.dp, vertical = 7.dp)
                            ) {
                                Text(
                                    text = "${cardState.liveActivitySummary}$toolCountSuffix",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = titleColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    // Tappable active subagent summary strip (>= 44dp touch target)
                    if (cardState.activeSubagentCount > 0) {
                        val subagentSummary = stringResource(
                            R.string.chat_goal_card_subagents_active,
                            cardState.activeSubagentCount
                        )
                        val subagentStripMod = with(surfaceProvider) {
                            Modifier
                                .fillMaxWidth()
                                .controlPillSurface(
                                    tokens = skinTokens,
                                    shape = pillShape,
                                    active = false,
                                    tint = beaconColor,
                                )
                        }
                        Box(
                            contentAlignment = Alignment.CenterStart,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 44.dp)
                                .then(
                                    if (onOpenSubagents != null) {
                                        Modifier.clickable(role = Role.Button, onClick = onOpenSubagents)
                                    } else Modifier
                                )
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = subagentStripMod.padding(horizontal = 10.dp, vertical = 7.dp)
                            ) {
                                Text(
                                    text = subagentSummary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = titleColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    // Bottom quick action bar (wrapping FlowRow so 360dp x 1.3x font scale never clips buttons)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        GoalCardActionChip(
                            label = stringResource(R.string.chat_goal_card_action_full_progress),
                            tokens = skinTokens,
                            ink = titleColor,
                            onClick = onOpenFullProgress
                        )
                        if (canStopAndEdit && onStopAndEdit != null) {
                            GoalCardActionChip(
                                label = stringResource(R.string.chat_goal_card_action_stop_and_edit),
                                tokens = skinTokens,
                                ink = titleColor,
                                onClick = onStopAndEdit
                            )
                        }
                        if (cardState.isRunning && onStopTurn != null) {
                            GoalCardActionChip(
                                label = stringResource(R.string.chat_goal_card_action_stop),
                                tokens = skinTokens,
                                ink = stopInk,
                                solidBg = stopBg,
                                onClick = onStopTurn
                            )
                        }
                        if (onClearGoal != null) {
                            GoalCardActionChip(
                                label = stringResource(R.string.goal_inspector_action_clear_goal),
                                tokens = skinTokens,
                                ink = stopBg,
                                active = true,
                                tint = stopBg,
                                onClick = {
                                    updatePreferredTier(
                                        if (compact) RunProgressDensityTier.SUMMARY_BAR
                                        else RunProgressDensityTier.MICRO_PILL,
                                    )
                                    onClearGoal()
                                }
                            )
                        }
                        GoalCardActionChip(
                            label = stringResource(R.string.chat_goal_card_action_collapse),
                            tokens = skinTokens,
                            ink = secondaryColor,
                            onClick = {
                                updatePreferredTier(
                                    if (compact) RunProgressDensityTier.SUMMARY_BAR
                                    else RunProgressDensityTier.MICRO_PILL,
                                )
                            }
                        )
                    }
                }
            }
        }
    }
}

/**
 * Isolated leaf composable owning the 1s elapsed ticker so only this text recomposes while running.
 */
@Composable
private fun GoalCardElapsedTimeText(
    turnStartedAt: String,
    isRunning: Boolean,
    color: Color
) {
    var nowMs by remember(turnStartedAt) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(isRunning, turnStartedAt) {
        if (!isRunning) return@LaunchedEffect
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }
    val elapsedText = remember(turnStartedAt, nowMs) {
        RunProgressModels.formatElapsedMmSs(turnStartedAt, nowMs)
    }
    if (elapsedText.isNotEmpty()) {
        Spacer(Modifier.width(6.dp))
        Text(
            text = elapsedText,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium,
            color = color,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun GoalCardActionChip(
    label: String,
    tokens: UiSkinTokens,
    ink: Color,
    active: Boolean = false,
    tint: Color = tokens.colors.accent,
    solidBg: Color = Color.Unspecified,
    onClick: () -> Unit
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val pillShape = tokens.shapes.chip
    val chipMod = if (solidBg != Color.Unspecified) {
        Modifier
            .heightIn(min = 32.dp)
            .clip(pillShape)
            .background(solidBg, pillShape)
    } else {
        with(surfaceProvider) {
            Modifier
                .heightIn(min = 32.dp)
                .controlPillSurface(
                    tokens = tokens,
                    shape = pillShape,
                    active = active,
                    tint = tint,
                )
        }
    }
    // >= 44dp touch hitbox wrapping a sleek 32dp visual pill
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .heightIn(min = 44.dp)
            .clickable(role = Role.Button, onClick = onClick)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = chipMod.padding(horizontal = 10.dp, vertical = 5.dp)
        ) {
            Text(
                text = label,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = ink,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun GoalCardChevronIcon(expanded: Boolean, tint: Color) {
    val path = remember { Path() }
    Canvas(modifier = Modifier.size(14.dp)) {
        val sw = 1.55.dp.toPx()
        val w = size.width
        val h = size.height
        path.reset()
        if (expanded) {
            path.moveTo(w * 0.22f, h * 0.62f)
            path.lineTo(w * 0.50f, h * 0.34f)
            path.lineTo(w * 0.78f, h * 0.62f)
        } else {
            path.moveTo(w * 0.22f, h * 0.38f)
            path.lineTo(w * 0.50f, h * 0.66f)
            path.lineTo(w * 0.78f, h * 0.38f)
        }
        drawPath(path, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
