@file:JvmName("WorkbenchRunProgressKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.coroutines.delay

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
    paper: Boolean,
    night: Boolean,
    palette: String,
): RunProgressHeaderColorSpec {
    val warnColor = if (paper) JournalPaper.warn(night) else DreamColors.Warn
    val pauseTint = if (paper) {
        JournalPaper.ink(night)
    } else {
        DreamColors.inkPrimary(night, palette).copy(alpha = if (night) 0.86f else 0.80f)
    }
    val pauseBg = if (paper) {
        JournalPaper.inset(night)
    } else {
        resolveGlassMaterialSpec(GlassMaterialTier.INLAY_CONTROL, night, palette).inlayFill
    }
    val pauseBorder = if (paper) JournalPaper.rule(night) else Color.Transparent
    val pauseBorderWidth = if (paper) 0.75f else 0f
    return RunProgressHeaderColorSpec(
        showStatusDot = needsAttention,
        statusDotColor = if (needsAttention) warnColor else Color.Transparent,
        pauseEditTint = pauseTint,
        pauseEditBackground = pauseBg,
        pauseEditBorderColor = pauseBorder,
        pauseEditBorderWidthDp = pauseBorderWidth,
        stopBackground = if (paper) JournalPaper.margin(night) else DreamColors.Danger,
        stopGlyphColor = if (paper) JournalPaper.onSeal(night) else Color.White,
    )
}

/**
 * 3-State Bottom Live Run Progress Bar (v1.1):
 * 1) Collapsed: 1-line bar with local 1s MM:SS timer, 45s amber wait-pulse detection, pendingApproval highlight, Goal & step ratio badges
 * 2) Inline Expanded: height-capped scrollable preview (natural 2-line wrapping) + Goal / Approval / Focus / Steps / Subagents / Changes / recent 3 tools + Full-Screen trigger
 * 3) Full-Screen Sheet (RunProgressDetailSheet): untruncated complete view + collapsible changes & artifacts
 */
@Composable
fun StreamingProgressBar(
    platform: String,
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
    streamCursorNotice: StreamCursorNoticeKind = StreamCursorNoticeKind.NONE
) {
    val active = chatStatus in setOf("running", "waiting", "streaming", "in_progress")
    val hasCursorNotice = streamCursorNotice.requiresAttention
    if (!active && !hasCursorNotice && onPauseAndEdit == null) return

    var expanded by remember { mutableStateOf(false) }
    val tokens = rememberAdaptiveSheetTokens(night, palette)
    val inkMain = tokens.inkMain
    val inkSub = tokens.inkSub
    val accent = tokens.accent
    val glassEdge = tokens.edge

    // Local lightweight 1s ticker while active (zero network cost)
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(active, runProgress?.turnStartedAt, runProgress?.lastEventAt) {
        if (!active) return@LaunchedEffect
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
    val hasExpandableContent = approval != null || goal != null || focus != null ||
        effectiveSteps.isNotEmpty() || subagents.isNotEmpty() || effectiveTools.isNotEmpty() ||
        changes != null

    val elapsedText = RunProgressModels.formatElapsedMmSs(runProgress?.turnStartedAt, nowMs)
    val staleWait = active && RunProgressModels.isStaleWait(runProgress?.lastEventAt, nowMs)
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
    val reduceMotion = LocalReduceMotion.current
    val staticDotAlphaState = remember { mutableFloatStateOf(1f) }
    val dotAlphaState: State<Float> = if ((staleWait || approval != null) && !reduceMotion) {
        val inf = rememberInfiniteTransition(label = "waitPulse")
        inf.animateFloat(
            initialValue = 0.35f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "waitPulseAlpha"
        )
    } else {
        staticDotAlphaState
    }

    val doneSteps = effectiveSteps.count { it.isDone }
    val fallbackCursorNotice = when (streamCursorNotice) {
        StreamCursorNoticeKind.NONE -> ""
        StreamCursorNoticeKind.RECONNECTING -> stringResource(R.string.chat_stream_reconnecting)
        StreamCursorNoticeKind.CURSOR_RESET -> stringResource(R.string.chat_stream_cursor_reset_syncing)
        StreamCursorNoticeKind.EVENT_SOURCE_CHANGED -> stringResource(R.string.chat_stream_event_source_syncing)
        StreamCursorNoticeKind.MANUAL_REFRESH_REQUIRED -> stringResource(R.string.chat_stream_pull_to_sync)
        StreamCursorNoticeKind.STREAM_ERROR -> stringResource(R.string.chat_stream_reconnecting)
    }
    val headline = when {
        hasCursorNotice -> streamCursorStatus.ifBlank { fallbackCursorNotice }
        approval != null -> stringResource(R.string.chat_progress_pending_approval_headline, approval.title)
        staleWait && waitLabel.isNotBlank() -> waitLabel
        else -> RunProgressModels.resolveCompactHeadline(runProgress, chatStatus, effectiveTools, planSteps)
    }

    val paper = tokens.paper
    val warnColor = if (paper) JournalPaper.warn(night) else DreamColors.Warn
    val platformColor = if (paper) JournalPaper.platformInk(platform, night) else DreamColors.agentColor(platform)
    val headerToggleDesc = stringResource(R.string.chat_progress_toggle_desc)
    val fullscreenDesc = stringResource(R.string.chat_progress_fullscreen_desc)
    val expandChevronDesc = stringResource(
        if (expanded) R.string.chat_progress_collapse_desc else R.string.chat_progress_expand_desc
    )
    val headerColors = resolveRunProgressHeaderColorSpec(
        active = active,
        needsAttention = needsAttention,
        paper = paper,
        night = night,
        palette = palette
    )
    val capsuleTint = if (approval != null) DreamColors.Warn else accent
    val capsuleShape = ContinuousRoundedRectangle(18.dp)
    val barModifier = if (paper) {
        Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .journalCard(
                night = night,
                cornerRadius = 6.dp,
                note = true,
                accentEdge = if (approval != null) JournalPaper.warn(night) else null,
                stackedShadow = false
            )
    } else {
        Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .liquidGlassTier(
                tier = GlassMaterialTier.FLOATING_ISLAND,
                shape = capsuleShape,
                night = night,
                palette = palette,
                tint = capsuleTint,
                surfaceCore = resolveComposerFloatingSurfaceCore(night, palette, capsuleTint),
                elevation = if (night) 7.dp else 6.dp
            )
            .composerTopSpecularRim(capsuleShape, night, capsuleTint, emphasized = approval != null)
    }

    Box(modifier = barModifier) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // State 1 Header Row (always visible)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = headerToggleDesc }
                    .clickable(enabled = hasExpandableContent) { expanded = !expanded }
                    .padding(horizontal = 11.dp, vertical = 7.dp)
            ) {
                if (headerColors.showStatusDot) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .graphicsLayer { alpha = dotAlphaState.value }
                            .clip(CircleShape)
                            .background(headerColors.statusDotColor)
                    )
                    Spacer(Modifier.width(7.dp))
                }
                if (approval != null) {
                    Text("!", fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, color = headerColors.statusDotColor)
                    Spacer(Modifier.width(4.dp))
                } else if (goal != null) {
                    RunProgressGoalIcon(tint = inkSub)
                    Spacer(Modifier.width(5.dp))
                }
                Text(
                    text = headline,
                    fontSize = 11.5.sp,
                    fontWeight = if (approval != null) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (approval != null) headerColors.statusDotColor else inkMain,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (elapsedText.isNotEmpty()) {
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
                if (effectiveSteps.isNotEmpty()) {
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
                if (onPauseAndEdit != null) {
                    Spacer(Modifier.width(6.dp))
                    val pauseShape = if (paper) RoundedCornerShape(5.dp) else CircleShape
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
                if (onStopTurn != null) {
                    Spacer(Modifier.width(5.dp))
                    val stopTurnDesc = stringResource(R.string.chat_recall_stop_turn_desc)
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(28.dp)
                            .clip(if (paper) RoundedCornerShape(5.dp) else CircleShape)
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
                    val headerBtnShape = if (paper) RoundedCornerShape(5.dp) else CircleShape
                    val actionBg = if (paper) {
                        tokens.insetBg
                    } else {
                        resolveGlassMaterialSpec(GlassMaterialTier.INLAY_CONTROL, night, palette).inlayFill
                    }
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
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(28.dp)
                            .clip(headerBtnShape)
                            .background(actionBg)
                            .semantics { contentDescription = expandChevronDesc }
                            .clickable(role = Role.Button) { expanded = !expanded }
                    ) {
                        RunProgressChevronIcon(expanded = expanded, tint = inkSub)
                    }
                }
            }

            // State 2 Inline Expanded Preview (height-capped + scrollable + natural 2-line wrapping)
            AnimatedVisibility(visible = expanded && hasExpandableContent) {
                val inlineCardShape = if (paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(11.dp)
                val inlinePillShape = if (paper) RoundedCornerShape(4.dp) else ContinuousCapsule
                val inlineFooterBg = if (paper) JournalPaper.card(night) else DreamColors.glassCard(night)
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
                        Surface(
                            shape = inlineCardShape,
                            color = if (paper) JournalPaper.note(night) else warnColor.copy(alpha = if (night) 0.20f else 0.12f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(0.8.dp, warnColor.copy(alpha = 0.40f), inlineCardShape)
                                .clickable(onClick = onOpenFullSheet)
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
                        Surface(
                            shape = inlineCardShape,
                            color = if (paper) JournalPaper.card(night) else accent.copy(alpha = if (night) 0.16f else 0.09f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(0.75.dp, if (paper) glassEdge else accent.copy(alpha = 0.26f), inlineCardShape)
                                .clickable(onClick = onOpenFullSheet)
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
                                        .background(platformColor.copy(alpha = if (night) 0.22f else 0.13f))
                                        .padding(horizontal = 6.dp, vertical = 1.5.dp)
                                ) {
                                    Text(
                                        text = phaseLabel,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = platformColor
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
                                    Text(waitLabel, fontSize = 9.5.sp, fontWeight = FontWeight.Bold, color = warnColor)
                                }
                            }
                            if (focus != null) {
                                Text(
                                    text = focus,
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
                        paper = paper,
                        palette = palette,
                        observedActivityCount = runProgress?.observedActivityCount
                    )

                    if (effectiveTools.size > 3 || (activityWindowMeta.knownTotalCount ?: 0) > 3 || goal != null || changes != null) {
                        val footerShape = if (paper) RoundedCornerShape(5.dp) else ContinuousCapsule
                        val knownTotal = activityWindowMeta.knownTotalCount
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(footerShape)
                                .background(inlineFooterBg)
                                .border(0.7.dp, glassEdge, footerShape)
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
