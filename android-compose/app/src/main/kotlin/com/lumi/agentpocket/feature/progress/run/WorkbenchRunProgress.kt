@file:JvmName("WorkbenchRunProgressKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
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
 * Pure semantic-color budget resolver for the live tool progress bar header (ISS-239):
 * - Normal running state displays zero redundant green dot (running status lives under the top-bar title).
 * - Only attention-needed states (pending approval, stale wait, cursor notice) display a pulsing amber dot.
 * - Interrupt & steer/rewrite (`暂停本轮并改写上一条`) uses calm neutral ink/surface — Red is reserved for Stop.
 */
internal data class RunProgressHeaderColorSpec(
    val showStatusDot: Boolean,
    val statusDotColor: Color,
    val pauseEditTint: Color,
    val pauseEditBackground: Color,
    val pauseEditBorderColor: Color,
    val pauseEditBorderWidthDp: Float,
    val stopBackground: Color,
    val stopGlyphColor: Color,
)

internal fun resolveRunProgressHeaderColorSpec(
    active: Boolean,
    needsAttention: Boolean,
    tokens: UiSkinTokens,
): RunProgressHeaderColorSpec {
    val editorial = !tokens.capabilities.floatingChrome
    val night = tokens.night
    val pauseTint = if (editorial) {
        tokens.colors.inkPrimary
    } else {
        tokens.colors.inkPrimary.copy(alpha = if (night) 0.86f else 0.80f)
    }
    val pauseBg = if (editorial) {
        tokens.colors.insetBg
    } else {
        resolveGlassMaterialSpec(GlassMaterialTier.INLAY_CONTROL, night, tokens.palette).inlayFill
    }
    return RunProgressHeaderColorSpec(
        showStatusDot = active || needsAttention,
        statusDotColor = if (needsAttention) tokens.colors.warn else tokens.colors.live,
        pauseEditTint = pauseTint,
        pauseEditBackground = pauseBg,
        pauseEditBorderColor = if (editorial) tokens.colors.divider else Color.Transparent,
        pauseEditBorderWidthDp = if (editorial) 0.75f else 0f,
        stopBackground = tokens.colors.danger,
        stopGlyphColor = tokens.colors.onAccent,
    )
}

internal fun resolveRunProgressHeaderColorSpec(
    active: Boolean,
    needsAttention: Boolean,
    paper: Boolean,
    night: Boolean,
    palette: String,
): RunProgressHeaderColorSpec = resolveRunProgressHeaderColorSpec(
    active = active,
    needsAttention = needsAttention,
    tokens = BuiltInSkinsBootstrap.resolveSkinTokens(
        editorialSurface = paper,
        night = night,
        palette = palette,
    ),
)

/**
 * 3-Tier Dynamic-Island Bottom Live Run Progress Bar (P-67P):
 * 1) L1 Micro-Pill (default): narrow content-wrapping centered pill (~28dp tall) with pulse dot,
 *    step/subagent/status token, and tabular MM:SS timer. Tap or swipe UP expands to L2.
 * 2) L2 Summary Bar: 1-line full-width bar with headline, timer, step ratio, pause/stop, and chevron.
 *    Swipe UP expands to L3; swipe DOWN collapses back to L1.
 * 3) L3 Inline Expanded: height-capped scrollable preview + Full-Screen trigger. Swipe DOWN -> L2.
 */
@Composable
fun StreamingProgressBar(
    @Suppress("UNUSED_PARAMETER") platform: String,
    chatStatus: String,
    streamCursorStatus: String,
    runProgress: RunProgressModels.RunProgressSnapshot?,
    liveTools: List<LiveToolActivity>,
    planSteps: List<WorkbenchModels.PlanStepItem>,
    night: Boolean,
    palette: String,
    onOpenFullSheet: () -> Unit,
    onPauseAndEdit: (() -> Unit)? = null,
    onStopTurn: (() -> Unit)? = null,
    streamCursorNotice: StreamCursorNoticeKind = StreamCursorNoticeKind.NONE,
    compact: Boolean = false,
    showCompactElapsed: Boolean = true,
    sessionId: String = "",
    externalTier: RunProgressDensityTier? = null,
    onExternalTierChange: ((RunProgressDensityTier) -> Unit)? = null,
    renderMicroPillExternally: Boolean = true,
) {
    val compacting = runProgress?.isCompacting == true
    val active = chatStatus in setOf("running", "waiting", "streaming", "in_progress")
    val hasBackgroundTasks = !active && RunProgressModels.hasActiveBackgroundTasks(runProgress, liveTools)
    val hasCursorNotice = streamCursorNotice.requiresAttention
    val showApproval = compact && runProgress?.pendingApproval != null
    val timers = runProgress?.activeWaitTimers.orEmpty()
    if (!active && runProgress?.compaction == null && timers.isEmpty() && !hasBackgroundTasks && !hasCursorNotice && onPauseAndEdit == null && !showApproval) return

    val appContext = LocalContext.current.applicationContext
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val reduceMotion = LocalReduceMotion.current
    val scope = rememberCoroutineScope()
    val dragThresholdPx = with(density) { RunProgressDensityTier.DRAG_STEP_THRESHOLD_DP.dp.toPx() }
    var localPreferredTier by remember(sessionId) { mutableStateOf(RunProgressDensityTier.DEFAULT) }
    LaunchedEffect(sessionId, externalTier) {
        if (externalTier == null && sessionId.isNotBlank()) {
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
    val surfaceProvider = LocalUiSurfaceProvider.current
    val tokens = rememberUiSkinTokens(night, palette)
    val skinTokens = tokens
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val accent = skinTokens.colors.accent
    val glassEdge = skinTokens.colors.divider
    val warnColor = skinTokens.colors.warn

    val extensionBlocks = remember(runProgress?.platform, runProgress?.extensions) {
        PocketExtensionRegistry.matchingRunProgressBlocks(
            platform = runProgress?.platform.orEmpty(),
            extensions = runProgress?.extensions.orEmpty(),
        )
    }
    // Local lightweight 1s ticker while active or background tasks or extension countdowns are running
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val hasExtensionCountdown = extensionBlocks.any { (ext, payload) ->
        ext.needsLiveCountdownTicker(payload, nowMs)
    }
    val tick = compacting || RunProgressModels.hasActiveCountdownTimer(runProgress) ||
        ((active || hasBackgroundTasks) && (!compact || showCompactElapsed)) || hasExtensionCountdown
    LaunchedEffect(tick, runProgress?.turnStartedAt, runProgress?.lastEventAt, hasExtensionCountdown) {
        if (!tick) return@LaunchedEffect
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(1000L)
        }
    }

    val effectiveSteps = remember(runProgress?.steps, planSteps) {
        progressSteps(runProgress, planSteps)
    }
    val effectiveTools = remember(runProgress?.activities, liveTools) {
        progressActivities(runProgress, liveTools)
    }
    val goal = runProgress?.goal
    val focus = runProgress?.focus?.takeIf { it.isNotBlank() }
    val approval = runProgress?.pendingApproval
    val subagents = runProgress?.subagents.orEmpty()
    val changes = runProgress?.changes?.takeIf { !it.isEmpty }
    val phaseLabel = localizedRunPhaseLabel(runProgress?.phase)
    val hasExpandableContent = runProgress?.compaction != null || timers.isNotEmpty() || approval != null || goal != null || focus != null ||
        effectiveSteps.isNotEmpty() || subagents.isNotEmpty() || effectiveTools.isNotEmpty() ||
        changes != null || extensionBlocks.isNotEmpty()

    val elapsedText = RunProgressModels.formatElapsedMmSs(runProgress?.compactionAnchor(), nowMs)
    val timer = runProgress?.primaryWaitTimer?.takeUnless { compacting }
    val countdown = timer.runtimeCountdown(nowMs)
    val staleWait = active && runProgress.staleDuringRun(nowMs)
    val staleWaitSec = if (staleWait) RunProgressModels.staleWaitSeconds(runProgress?.lastEventAt, nowMs) else 0L
    val pendingApprovalShort = stringResource(R.string.chat_progress_pending_approval_short)
    val waitingSecLabel = stringResource(R.string.chat_progress_waiting_response_sec, staleWaitSec)
    val waitLabel = when {
        approval != null -> pendingApprovalShort
        staleWait -> runProgress?.waitDetail?.takeIf { it.isNotBlank() }
            ?: RunProgressModels.waitReasonLabel(runProgress?.waitReason).takeIf { it.isNotBlank() }
            ?: waitingSecLabel
        else -> ""
    }

    val needsAttention = hasCursorNotice || approval != null || staleWait
    val summaryTint = when {
        needsAttention -> warnColor
        countdown != null -> skinTokens.colors.live
        else -> accent
    }

    val doneSteps = effectiveSteps.count { it.isDone }
    val stepFraction = if (effectiveSteps.isEmpty()) null else doneSteps.toFloat() / effectiveSteps.size
    val headerFraction = if (countdown != null) countdown.fraction else stepFraction
    val scanning = (active || hasBackgroundTasks) && !needsAttention && countdown == null
    val fallbackCursorNotice = when (streamCursorNotice) {
        StreamCursorNoticeKind.NONE -> ""
        StreamCursorNoticeKind.RECONNECTING -> stringResource(R.string.chat_stream_reconnecting)
        StreamCursorNoticeKind.CURSOR_RESET -> stringResource(R.string.chat_stream_cursor_reset_syncing)
        StreamCursorNoticeKind.EVENT_SOURCE_CHANGED -> stringResource(R.string.chat_stream_event_source_syncing)
        StreamCursorNoticeKind.MANUAL_REFRESH_REQUIRED -> stringResource(R.string.chat_stream_pull_to_sync)
        StreamCursorNoticeKind.STREAM_ERROR -> stringResource(R.string.chat_stream_reconnecting)
    }
    val headline = when {
        compacting && !needsAttention -> compactTitle(requireNotNull(runProgress?.compaction))
        hasCursorNotice -> streamCursorStatus.ifBlank { fallbackCursorNotice }
        approval != null -> stringResource(R.string.chat_progress_pending_approval_headline, approval.title)
        staleWait && waitLabel.isNotBlank() -> waitLabel
        timer != null -> timer.label.ifBlank { stringResource(R.string.chat_wait_scheduled) }
        else -> RunProgressModels.resolveCompactHeadline(runProgress, chatStatus, effectiveTools, planSteps)
    }

    if (compact) {
        RegisterCompactBar(sessionId, compacting && !needsAttention)
        val compactMod = with(surfaceProvider) {
            Modifier
                .fillMaxWidth()
                .heightIn(min = 34.dp)
                .floatingOverlaySurface(
                    tokens = skinTokens,
                    tint = summaryTint,
                    shape = skinTokens.shapes.card,
                )
        }
        Column(compactMod) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
                    .clickable(role = Role.Button, onClick = onOpenFullSheet)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                RuntimeIndicator(summaryTint, active || hasBackgroundTasks || needsAttention, countdown != null && !needsAttention, compacting = compacting && !needsAttention)
                RuntimeTransition(headline, Modifier.weight(1f), timerId = if (staleWait && waitLabel == waitingSecLabel) "stale" else null) { title ->
                    Text(
                        text = title,
                        color = if (needsAttention) warnColor else inkMain,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (countdown != null) {
                    CountdownBadge(countdown)
                } else if ((showCompactElapsed || compacting) && elapsedText.isNotEmpty()) {
                    Text(
                        text = elapsedText,
                        color = inkSub,
                        fontSize = 10.5.sp,
                        maxLines = 1,
                        softWrap = false,
                        style = TabularNumStyle,
                    )
                }
                RunProgressFullscreenIcon(tint = inkSub)
            }
            RuntimeTrack(summaryTint, headerFraction, scanning, Modifier.fillMaxWidth(), converging = compacting && !needsAttention)
        }
        return
    }

    val editorial = !skinTokens.capabilities.floatingChrome
    val phaseTint = accent
    val headerToggleDesc = stringResource(R.string.chat_progress_toggle_desc)
    val fullscreenDesc = stringResource(R.string.chat_progress_fullscreen_desc)
    val headerColors = resolveRunProgressHeaderColorSpec(
        active = active || hasBackgroundTasks,
        needsAttention = needsAttention,
        tokens = skinTokens
    )
    val elevateToSummary = hasCursorNotice || approval != null || onPauseAndEdit != null ||
        (renderMicroPillExternally && staleWait)
    val effectiveTier = RunProgressDensityTier.resolveEffectiveTier(
        preferred = preferredTier,
        needsAttention = elevateToSummary,
        hasExpandableContent = hasExpandableContent,
    )
    val expanded = effectiveTier == RunProgressDensityTier.INLINE_EXPANDED
    val expandChevronDesc = stringResource(
        if (expanded) R.string.chat_progress_collapse_desc else R.string.chat_progress_expand_desc
    )
    val latestEffectiveTier = rememberUpdatedState(effectiveTier)
    val latestHasExpandable = rememberUpdatedState(hasExpandableContent)
    val swipeResizeModifier = Modifier.pointerInput(sessionId, dragThresholdPx) {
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
                var target = RunProgressDensityTier.resolveVerticalDragTarget(
                    current = current,
                    totalDragDeltaPx = accumulated,
                    thresholdPx = dragThresholdPx,
                )
                if (!latestHasExpandable.value && target == RunProgressDensityTier.INLINE_EXPANDED) {
                    target = RunProgressDensityTier.SUMMARY_BAR
                }
                if (target != current) {
                    triggered = true
                    updatePreferredTier(target)
                }
            },
        )
    }

    RegisterCompactBar(sessionId, compacting && !needsAttention && effectiveTier != RunProgressDensityTier.MICRO_PILL)
    val capsuleTint = if (approval != null) warnColor else accent
    if (effectiveTier == RunProgressDensityTier.MICRO_PILL) {
        if (!renderMicroPillExternally) return
        RegisterCompactBar(sessionId, compacting)
        val compactElapsedText = if (compacting) elapsedText else RunProgressDensityTier.formatCompactRunElapsed(runProgress?.compactionAnchor(), nowMs)
        val microRunningLabel = stringResource(R.string.chat_progress_micro_running)
        val microBackgroundLabel = stringResource(R.string.chat_progress_micro_background)
        val microExpandDesc = stringResource(R.string.chat_progress_micro_expand_desc)
        val activeSubagents = subagents.count { it.isWorking }
        val action = effectiveTools.runningAction()
        val microToken = when {
            compacting -> stringResource(R.string.compact_short)
            countdown != null -> countdown.compact
            timer != null -> timer.label.take(12)
            effectiveSteps.isNotEmpty() -> "$doneSteps/${effectiveSteps.size}"
            activeSubagents > 0 -> "✦ $activeSubagents"
            action != null -> action
            phaseLabel.isNotBlank() -> phaseLabel.take(8)
            hasBackgroundTasks -> microBackgroundLabel
            else -> microRunningLabel
        }
        val microPillMod = with(surfaceProvider) {
            Modifier
                .floatingOverlaySurface(
                    tokens = skinTokens,
                    tint = capsuleTint,
                    shape = CircleShape,
                )
        }
        Box(
            modifier = Modifier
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
                        .background(inkSub.copy(alpha = 0.28f)),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.heightIn(min = 20.dp),
                ) {
                    RuntimeIndicator(summaryTint, active || hasBackgroundTasks, countdown != null, compacting = compacting)
                    RuntimeTransition(microToken, timerId = timer?.id?.takeIf { countdown != null }) { title ->
                        Text(
                            text = title,
                            fontSize = 11.sp,
                            lineHeight = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = inkMain,
                            maxLines = 1,
                            softWrap = false,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                        )
                    }
                    if (countdown == null && compactElapsedText.isNotEmpty()) {
                        Text(
                            text = compactElapsedText,
                            fontSize = 10.5.sp,
                            lineHeight = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = inkSub,
                            maxLines = 1,
                            softWrap = false,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                        )
                    }
                    if (active && onStopTurn != null) {
                        val stopTurnDesc = stringResource(R.string.chat_recall_stop_turn_desc)
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(headerColors.stopBackground)
                                .semantics { contentDescription = stopTurnDesc }
                                .clickable(role = Role.Button, onClick = onStopTurn),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(RoundedCornerShape(1.5.dp))
                                    .background(headerColors.stopGlyphColor),
                            )
                        }
                    }
                }
                if (compacting) RuntimeTrack(summaryTint, null, false, Modifier.width(64.dp), converging = true)
            }
        }
        return
    }

    val barModifier = with(surfaceProvider) {
        Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .floatingOverlaySurface(
                tokens = skinTokens,
                tint = capsuleTint,
                shape = skinTokens.shapes.card,
            )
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

    Box(modifier = barModifier.then(resizeAnimModifier)) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Subtle top micro-handle cueing swipe-down back to L1 micro-pill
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
                        .background(inkSub.copy(alpha = 0.26f)),
                )
            }
            // State 1 Header Row (L2 summary / L3 expanded header)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(swipeResizeModifier)
                    .semantics { contentDescription = headerToggleDesc }
                    .clickable {
                        val next = when {
                            expanded -> RunProgressDensityTier.SUMMARY_BAR
                            hasExpandableContent -> RunProgressDensityTier.INLINE_EXPANDED
                            else -> RunProgressDensityTier.MICRO_PILL
                        }
                        updatePreferredTier(next)
                    }
                    .padding(start = 11.dp, end = 11.dp, top = 4.dp, bottom = 7.dp)
            ) {
                RuntimeIndicator(summaryTint, active || hasBackgroundTasks || needsAttention, countdown != null && !needsAttention, compacting = compacting && !needsAttention)
                Spacer(Modifier.width(6.dp))
                if (approval != null) {
                    Text("!", fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, color = headerColors.statusDotColor)
                    Spacer(Modifier.width(4.dp))
                } else if (goal != null) {
                    RunProgressGoalIcon(tint = inkSub)
                    Spacer(Modifier.width(5.dp))
                }
                val headlineInk = if (approval != null) headerColors.statusDotColor else inkMain
                RuntimeTransition(headline, Modifier.weight(1f), timerId = if (staleWait && waitLabel == waitingSecLabel) "stale" else null) { title ->
                    Text(
                        text = rememberPreviewMarkdown(title, night, headlineInk),
                        fontSize = 11.5.sp,
                        fontWeight = if (approval != null) FontWeight.SemiBold else FontWeight.Medium,
                        color = headlineInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (countdown != null) {
                    CountdownBadge(countdown)
                } else if (elapsedText.isNotEmpty()) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = elapsedText,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (staleWait) headerColors.statusDotColor else inkSub,
                        maxLines = 1,
                        style = TextStyle(fontFeatureSettings = "tnum")
                    )
                }
                if (countdown == null && effectiveSteps.isNotEmpty()) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "$doneSteps/${effectiveSteps.size}",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = inkSub,
                        maxLines = 1,
                        style = TextStyle(fontFeatureSettings = "tnum")
                    )
                }
                if (active && onPauseAndEdit != null) {
                    Spacer(Modifier.width(6.dp))
                    val pauseShape = skinTokens.shapes.control
                    val pauseAndEditDesc = stringResource(R.string.chat_recall_interrupt_reedit_desc)
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(28.dp)
                            .clip(pauseShape)
                            .background(headerColors.pauseEditBackground)
                            .then(
                                if (headerColors.pauseEditBorderWidthDp > 0f) {
                                    Modifier.border(
                                        width = headerColors.pauseEditBorderWidthDp.dp,
                                        color = headerColors.pauseEditBorderColor,
                                        shape = pauseShape
                                    )
                                } else {
                                    Modifier
                                }
                            )
                            .semantics { contentDescription = pauseAndEditDesc }
                            .clickable(role = Role.Button, onClick = onPauseAndEdit)
                    ) {
                        ComposerPauseEditIcon(tint = headerColors.pauseEditTint)
                    }
                }
                if (active && onStopTurn != null) {
                    Spacer(Modifier.width(5.dp))
                    val stopTurnDesc = stringResource(R.string.chat_recall_stop_turn_desc)
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(28.dp)
                            .clip(skinTokens.shapes.control)
                            .background(headerColors.stopBackground)
                            .semantics { contentDescription = stopTurnDesc }
                            .clickable(role = Role.Button, onClick = onStopTurn)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(headerColors.stopGlyphColor)
                        )
                    }
                }
                if (hasExpandableContent) {
                    val headerBtnShape = skinTokens.shapes.control
                    if (expanded) {
                        Spacer(Modifier.width(6.dp))
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(28.dp)
                                .clip(headerBtnShape)
                                .background(accent.copy(alpha = if (night) 0.22f else 0.13f))
                                .semantics { contentDescription = fullscreenDesc }
                                .clickable(role = Role.Button, onClick = onOpenFullSheet)
                        ) {
                            RunProgressFullscreenIcon(tint = accent)
                        }
                    }
                    Spacer(Modifier.width(5.dp))
                    val chevronBtnMod = with(surfaceProvider) {
                        Modifier
                            .size(28.dp)
                            .clip(headerBtnShape)
                            .toolbarButtonSurface(tokens = skinTokens, active = false)
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = chevronBtnMod
                            .semantics { contentDescription = expandChevronDesc }
                            .clickable(role = Role.Button) {
                                updatePreferredTier(
                                    if (expanded) RunProgressDensityTier.SUMMARY_BAR
                                    else RunProgressDensityTier.INLINE_EXPANDED,
                                )
                            }
                    ) {
                        RunProgressChevronIcon(expanded = expanded, tint = inkSub)
                    }
                }
            }
            RuntimeTrack(summaryTint, headerFraction, scanning, Modifier.fillMaxWidth(), converging = compacting && !needsAttention)
            AnimatedVisibility(visible = expanded && hasExpandableContent) {
                val inlinePillShape = skinTokens.shapes.chip
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 204.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(start = 11.dp, end = 11.dp, bottom = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    HorizontalDivider(color = glassEdge.copy(alpha = 0.45f), thickness = 0.7.dp)

                    // 0. Pending Approval / User Input Banner (highest priority)
                    if (approval != null) {
                        val approvalPrefix = stringResource(
                            if (approval.kind == "permission") R.string.chat_progress_need_permission_prefix
                            else R.string.chat_progress_need_confirm_prefix
                        )
                        val approvalBannerMod = with(surfaceProvider) {
                            Modifier
                                .fillMaxWidth()
                                .cardSurfaceWithNote(
                                    tokens = skinTokens,
                                    elevated = false,
                                    accentEdge = warnColor,
                                    shape = skinTokens.shapes.card,
                                    note = true,
                                )
                        }
                        Box(
                            modifier = approvalBannerMod.clickable(onClick = onOpenFullSheet)
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "$approvalPrefix${approval.title}",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = warnColor,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (approval.summary.isNotBlank()) {
                                    Text(
                                        text = approval.summary,
                                        fontSize = 10.5.sp,
                                        color = inkMain,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    // A. Long-Task Goal Banner (Codex /goal or complex task target)
                    if (goal != null) {
                        val goalBannerMod = with(surfaceProvider) {
                            Modifier
                                .fillMaxWidth()
                                .cardSurface(
                                    tokens = skinTokens,
                                    elevated = false,
                                    accentEdge = accent,
                                )
                        }
                        Box(
                            modifier = goalBannerMod.clickable(onClick = onOpenFullSheet)
                        ) {
                            Row(
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
                            ) {
                                RunProgressGoalIcon(tint = inkSub, modifier = Modifier.padding(top = 2.dp))
                                Text(
                                    text = goal.title,
                                    fontSize = 11.5.sp,
                                    fontFamily = skinTokens.typography.titleFont,
                                    fontWeight = FontWeight.SemiBold,
                                    color = inkMain,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    lineHeight = 15.5.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                Text("›", fontSize = 13.sp, color = accent)
                            }
                        }
                    }

                    // B. Current Focus / Phase / Wait status
                    if (focus != null || phaseLabel.isNotEmpty() || staleWait) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = onOpenFullSheet)
                        ) {
                            if (phaseLabel.isNotEmpty()) {
                                Box(
                                    modifier = Modifier
                                        .clip(inlinePillShape)
                                        .background(phaseTint.copy(alpha = if (night) 0.22f else 0.13f))
                                        .padding(horizontal = 6.dp, vertical = 1.5.dp)
                                ) {
                                    Text(
                                        text = phaseLabel,
                                        fontSize = 9.5.sp,
                                        fontFamily = skinTokens.typography.metaFont,
                                        fontWeight = FontWeight.Bold,
                                        color = phaseTint
                                    )
                                }
                            }
                            if (staleWait && waitLabel.isNotBlank()) {
                                Box(
                                    modifier = Modifier
                                        .clip(inlinePillShape)
                                        .background(warnColor.copy(alpha = if (night) 0.22f else 0.13f))
                                        .padding(horizontal = 6.dp, vertical = 1.5.dp)
                                ) {
                                    Text(
                                        text = waitLabel,
                                        fontSize = 9.5.sp,
                                        fontFamily = skinTokens.typography.metaFont,
                                        fontWeight = FontWeight.Bold,
                                        color = warnColor,
                                    )
                                }
                            }
                            if (focus != null) {
                                val formattedFocus = rememberPreviewMarkdown(focus, night, inkMain)
                                Text(
                                    text = formattedFocus,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = inkMain,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    lineHeight = 15.5.sp,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    runProgress?.compaction?.let { RunCompactionCard(it, runProgress.turnStartedAt) }
                    if (timers.isNotEmpty()) RunWaitTimersCard(timers, nowMs)
                    extensionBlocks.forEach { (ext, payload) ->
                        ext.InlineBlock(
                            payload = payload,
                            nowMs = nowMs,
                            onClick = onOpenFullSheet,
                        )
                    }

                    val activityWindowMeta = remember(effectiveTools, runProgress?.observedActivityCount) {
                        resolveActivityWindowMeta(
                            activities = effectiveTools,
                            observedActivityCount = runProgress?.observedActivityCount,
                            hasCompleteTurnSource = false
                        )
                    }
                    RunProgressActivityPreview(
                        effectiveSteps = effectiveSteps,
                        subagents = subagents,
                        changes = changes,
                        effectiveTools = effectiveTools,
                        nowMs = nowMs,
                        night = night,
                        inkMain = inkMain,
                        inkSub = inkSub,
                        accent = accent,
                        glassEdge = glassEdge,
                        onOpenFullSheet = onOpenFullSheet,
                        paper = editorial,
                        palette = palette,
                        observedActivityCount = runProgress?.observedActivityCount
                    )

                    if (effectiveTools.size > 3 || (activityWindowMeta.knownTotalCount ?: 0) > 3 || goal != null || changes != null) {
                        val footerMod = with(surfaceProvider) {
                            Modifier
                                .fillMaxWidth()
                                .controlPillSurface(
                                    tokens = skinTokens,
                                    shape = skinTokens.shapes.chip,
                                    active = false,
                                    tint = accent,
                                )
                        }
                        val knownTotal = activityWindowMeta.knownTotalCount
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = footerMod
                                .clickable(onClick = onOpenFullSheet)
                                .padding(vertical = 5.dp)
                        ) {
                            Text(
                                text = when {
                                    knownTotal != null && knownTotal > 3 ->
                                        stringResource(R.string.chat_progress_view_all_activities, knownTotal)
                                    effectiveTools.size > 3 ->
                                        stringResource(R.string.chat_progress_view_recent_activities, effectiveTools.size)
                                    else ->
                                        stringResource(R.string.chat_progress_view_full_detail)
                                },
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = accent
                            )
                        }
                    }
                }
            }
        }
    }
}

@Immutable
internal data class FusedRuntimeLipSpec(
    val isGoal: Boolean,
    val tokenText: String,
    val turnStartedAt: String?,
    val isRunning: Boolean,
    val progressFraction: Float?,
    val canShowStop: Boolean,
    val timer: RunProgressModels.WaitTimerItem? = null,
    val compacting: Boolean = false,
    val sessionId: String = "",
)

/**
 * Form 1B Fused Top-Lip L1 Runtime Hairline (P-67Q / P-67R / P-67S):
 * Integrates directly inside the top edge of the Composer surface (zero external floating pill
 * competing with chat text or the right-side scroll bar):
 * - Left-aligned micro telemetry (`● ✦ 3 · 2d 10h` / `● 运行中 · 00:33` / goal pennant)
 * - Rightward 1.75dp narrow luminous progress hairline
 * - Compact red stop chip at the far right only when running + user has draft/attachments
 * - Tap or swipe UP expands smoothly into L2 summary bar / L3 inline timeline.
 */
@Composable
internal fun ComposerFusedRuntimeLip(
    spec: FusedRuntimeLipSpec,
    tokens: UiSkinTokens,
    hasDraftTextState: State<Boolean>,
    hasReadyAtt: Boolean,
    onExpandToL2: () -> Unit,
    onStopTurn: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val dragThresholdPx = with(density) { RunProgressDensityTier.DRAG_STEP_THRESHOLD_DP.dp.toPx() }
    val latestOnExpand = rememberUpdatedState(onExpandToL2)
    RegisterCompactBar(spec.sessionId, spec.compacting)
    val countdown = spec.timer.runtimeCountdown(rememberWaitTime(listOfNotNull(spec.timer)))
    val lipTint = if (spec.isGoal && countdown == null) tokens.colors.warn else tokens.colors.accent
    val inkMain = tokens.colors.inkPrimary
    val inkSub = tokens.colors.inkSecondary
    val expandDesc = stringResource(R.string.chat_progress_micro_expand_desc)

    val pulseMotion = rememberVisibleDecorativeMotion(active = spec.isRunning && countdown == null)
    val dotAlpha = rememberDecorativePhase(
        enabled = pulseMotion.enabled,
        durationMillis = 1300,
        initialValue = 0.42f,
    )

    val swipeUpModifier = Modifier.pointerInput(dragThresholdPx) {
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
                if (accumulated <= -dragThresholdPx) {
                    triggered = true
                    latestOnExpand.value()
                }
            },
        )
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        modifier = modifier
            .fillMaxWidth()
            .then(swipeUpModifier)
            .semantics { contentDescription = expandDesc }
            .clickable(role = Role.Button, onClick = onExpandToL2)
            .padding(start = 15.dp, end = 14.dp, top = 7.dp, bottom = 2.dp),
    ) {
        if (spec.compacting) {
            RuntimeIndicator(lipTint, true, compacting = true)
        } else if (countdown != null) {
            RuntimeIndicator(tokens.colors.live, false, clock = true)
        } else if (spec.isGoal) {
            RunProgressGoalIcon(
                tint = lipTint,
                modifier = Modifier
                    .then(pulseMotion.modifier)
                    .graphicsLayer { alpha = dotAlpha?.value ?: 1f },
            )
        } else {
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .then(pulseMotion.modifier)
                    .graphicsLayer { alpha = dotAlpha?.value ?: 1f }
                    .clip(CircleShape)
                    .background(lipTint),
            )
        }

        val token = countdown?.compact ?: spec.timer?.label?.take(12) ?: spec.tokenText
        RuntimeTransition(token, timerId = spec.timer?.id?.takeIf { countdown != null }) { title ->
            Text(
                text = title,
                fontSize = 10.5.sp,
                lineHeight = 13.sp,
                fontFamily = tokens.typography.metaFont,
                fontWeight = FontWeight.SemiBold,
                color = inkMain.copy(alpha = 0.88f),
                maxLines = 1,
                softWrap = false,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
        }

        if (spec.compacting) CompactElapsed(spec.turnStartedAt.orEmpty())
        else if (spec.timer == null && !spec.turnStartedAt.isNullOrBlank()) {
            FusedLipElapsedText(
                turnStartedAt = spec.turnStartedAt,
                isRunning = spec.isRunning,
                color = inkSub.copy(alpha = 0.82f),
            )
        }

        RuntimeTrack(lipTint, if (countdown != null) countdown.fraction else spec.progressFraction,
            spec.isRunning && countdown == null, Modifier.weight(1f).height(2.dp), converging = spec.compacting)

        FusedLipTrailingControl(
            canShowStop = spec.canShowStop,
            hasDraftTextState = hasDraftTextState,
            hasReadyAtt = hasReadyAtt,
            tokens = tokens,
            onStopTurn = onStopTurn,
        )
    }
}

@Composable
private fun FusedLipElapsedText(
    turnStartedAt: String,
    isRunning: Boolean,
    color: Color,
) {
    var nowMs by remember(turnStartedAt) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(turnStartedAt, isRunning) {
        nowMs = System.currentTimeMillis()
        if (!isRunning) return@LaunchedEffect
        while (true) {
            delay(1000L)
            nowMs = System.currentTimeMillis()
        }
    }
    val text = RunProgressDensityTier.formatCompactRunElapsed(turnStartedAt, nowMs)
    if (text.isNotEmpty()) {
        Text(
            text = text,
            fontSize = 10.sp,
            lineHeight = 13.sp,
            fontWeight = FontWeight.Medium,
            color = color,
            maxLines = 1,
            softWrap = false,
            style = TextStyle(fontFeatureSettings = "tnum"),
        )
    }
}

@Composable
private fun FusedLipTrailingControl(
    canShowStop: Boolean,
    hasDraftTextState: State<Boolean>,
    hasReadyAtt: Boolean,
    tokens: UiSkinTokens,
    onStopTurn: () -> Unit,
) {
    val showStop = canShowStop && (hasDraftTextState.value || hasReadyAtt)
    if (showStop) {
        val stopTurnDesc = stringResource(R.string.chat_recall_stop_turn_desc)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(19.dp)
                .clip(CircleShape)
                .background(tokens.colors.danger)
                .semantics { contentDescription = stopTurnDesc }
                .clickable(role = Role.Button, onClick = onStopTurn),
        ) {
            Box(
                modifier = Modifier
                    .size(6.5.dp)
                    .clip(RoundedCornerShape(1.5.dp))
                    .background(tokens.colors.onAccent),
            )
        }
    } else {
        RunProgressChevronIcon(
            expanded = true,
            tint = tokens.colors.inkSecondary.copy(alpha = 0.56f),
        )
    }
}

@Composable
internal fun RunProgressGoalIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(12.dp)) {
        val sw = 1.35.dp.toPx()
        val rOuter = size.minDimension * 0.42f
        val rInner = size.minDimension * 0.16f
        drawCircle(color = tint, radius = rOuter, style = Stroke(width = sw))
        drawCircle(color = tint, radius = rInner)
    }
}

@Composable
private fun RunProgressFullscreenIcon(tint: Color) {
    Canvas(Modifier.size(13.dp)) {
        val sw = 1.55.dp.toPx()
        val w = size.width
        val h = size.height
        val topRight = Path().apply {
            moveTo(w * 0.56f, h * 0.16f)
            lineTo(w * 0.84f, h * 0.16f)
            lineTo(w * 0.84f, h * 0.44f)
        }
        val bottomLeft = Path().apply {
            moveTo(w * 0.44f, h * 0.84f)
            lineTo(w * 0.16f, h * 0.84f)
            lineTo(w * 0.16f, h * 0.56f)
        }
        drawPath(topRight, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPath(bottomLeft, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawLine(tint, Offset(w * 0.82f, h * 0.18f), Offset(w * 0.54f, h * 0.46f), sw, cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.18f, h * 0.82f), Offset(w * 0.46f, h * 0.54f), sw, cap = StrokeCap.Round)
    }
}

@Composable
private fun RunProgressChevronIcon(expanded: Boolean, tint: Color) {
    Canvas(Modifier.size(13.dp)) {
        val sw = 1.65.dp.toPx()
        val path = Path().apply {
            if (expanded) {
                moveTo(size.width * 0.22f, size.height * 0.64f)
                lineTo(size.width * 0.50f, size.height * 0.36f)
                lineTo(size.width * 0.78f, size.height * 0.64f)
            } else {
                moveTo(size.width * 0.22f, size.height * 0.36f)
                lineTo(size.width * 0.50f, size.height * 0.64f)
                lineTo(size.width * 0.78f, size.height * 0.36f)
            }
        }
        drawPath(path, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
