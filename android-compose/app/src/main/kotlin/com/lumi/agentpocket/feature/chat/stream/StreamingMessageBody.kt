package com.lumi.agentpocket

import android.os.SystemClock
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

/**
 * Isolated recomposition scope for smooth frame-paced streaming text reveal.
 * Runs a 60Hz `withFrameNanos` pacer ONLY while this single bubble is actively streaming or
 * draining its remaining buffer, so sibling bubbles and the parent LazyColumn never recompose.
 */
@Composable
internal fun PacedStreamingMessageBody(
    sessionId: String,
    messageId: String,
    fullText: String,
    status: String,
    isUser: Boolean,
    onAccentSurface: Boolean,
    canStreamLive: Boolean = true,
    pacePreset: StreamingRenderPacer.PacePreset,
    freezeDisplay: Boolean,
    nightMode: Boolean,
    palette: String = "mint",
    xmlTagRules: List<XmlTagRule> = RichTagParser.DEFAULT_RULES,
    accent: Color,
    inkSub: Color,
    richRefs: List<PocketModels.RichMediaRef> = emptyList(),
    onOpenExternalLink: ((String) -> Unit)? = null,
    isSecondarySession: Boolean = false,
    rhythm: StreamPolicy.Rhythm = StreamPolicy.Rhythm.NATIVE,
    @Suppress("UNUSED_PARAMETER") paper: Boolean = !LocalUiSkinTokens.current.capabilities.floatingChrome,
) {
    val renderPolicy = LocalRenderPolicy.current
    val latestMinIntervalMs by rememberUpdatedState(renderPolicy.markdownMinIntervalMs)
    val key = sessionId to messageId
    val live = !isUser && canStreamLive && status == "streaming"
    var observedStreaming by remember(key) { mutableStateOf(false) }
    val touchExploration = rememberStreamTouchExploration(
        (live && rhythm != StreamPolicy.Rhythm.INSTANT) ||
            (canStreamLive && observedStreaming && status == "final" && rhythm == StreamPolicy.Rhythm.SMOOTH)
    )
    val plan = StreamRevealPlan.resolve(
        rhythm, pacePreset, status, isUser, canStreamLive, observedStreaming,
        reduceMotion = LocalReduceMotion.current || touchExploration,
    )
    var revealedCount by remember(key) { mutableIntStateOf(fullText.length) }
    val lastVisible = remember(key) { StreamVisibleText(fullText) }
    val latestText by rememberUpdatedState(fullText)
    val smooth = plan.mode == StreamRevealMode.Smooth
    val coalesceDirectLive = live && !smooth && !freezeDisplay && renderPolicy.markdownMinIntervalMs > 16L
    var coalescedLiveText by remember(key) { mutableStateOf(fullText) }
    var lastLiveCommitMs by remember(key) { mutableLongStateOf(0L) }
    val activeSourceText = if (coalesceDirectLive && coalescedLiveText.isNotEmpty() && coalescedLiveText.length <= fullText.length) {
        coalescedLiveText
    } else {
        fullText
    }
    val shownText = lastVisible.resolve(
        activeSourceText,
        if (smooth) revealedCount else activeSourceText.length,
        freezeDisplay,
    )
    SideEffect {
        if (live) observedStreaming = true
        if (!freezeDisplay) {
            lastVisible.commit(shownText)
            if (!smooth) revealedCount = fullText.length
            if (!coalesceDirectLive || (coalescedLiveText.isEmpty() && fullText.isNotEmpty())) {
                coalescedLiveText = fullText
                if (fullText.isNotEmpty()) lastLiveCommitMs = SystemClock.uptimeMillis()
            }
        }
    }

    // Decouple direct/raw streaming layout cadence from 16ms delta bursts while flushing first token & final immediately.
    LaunchedEffect(key, coalesceDirectLive) {
        if (!coalesceDirectLive) return@LaunchedEffect
        while (true) {
            val target = latestText
            if (coalescedLiveText != target) {
                val minInterval = latestMinIntervalMs.coerceAtLeast(16L)
                val nowMs = SystemClock.uptimeMillis()
                val elapsed = if (lastLiveCommitMs == 0L) minInterval else (nowMs - lastLiveCommitMs)
                val isFirstNonEmpty = coalescedLiveText.isEmpty() && target.isNotEmpty()
                if (isFirstNonEmpty || minInterval <= 16L || elapsed >= minInterval) {
                    coalescedLiveText = target
                    lastLiveCommitMs = nowMs
                } else {
                    delay((minInterval - elapsed).coerceAtLeast(1L))
                    coalescedLiveText = latestText
                    lastLiveCommitMs = SystemClock.uptimeMillis()
                }
            }
            val committed = coalescedLiveText
            snapshotFlow { latestText }.first { it != committed }
        }
    }

    LaunchedEffect(key, plan, freezeDisplay) {
        if (!smooth || freezeDisplay) return@LaunchedEffect
        var lastFrameNs = 0L
        var lastCommitWallMs = 0L
        var carry = 0.0
        while (true) {
            val target = latestText
            val boundary = streamRevealBoundary(target, revealedCount)
            if (boundary != revealedCount) {
                revealedCount = boundary
                carry = 0.0
            }
            val backlog = target.length - boundary
            if (backlog == 0) {
                if (plan.finishing) break
                lastFrameNs = 0L
                lastCommitWallMs = 0L
                carry = 0.0
                snapshotFlow { latestText.length }.first { it != boundary }
                continue
            }
            val minIntervalMs = latestMinIntervalMs.coerceAtLeast(16L)
            val isFirstToken = boundary == 0 && target.isNotEmpty()
            // Coalesce reveal commits to renderPolicy.markdownMinIntervalMs (e.g. 33ms / 66ms) while
            // feeding the full elapsed dtMs into computeFrameAdvance so visual reveal speed (chars/sec)
            // stays identical to the user's chosen PacePreset with 50%-75% fewer layout/Markdown passes.
            if (!isFirstToken && minIntervalMs > 16L && lastCommitWallMs != 0L && (!plan.finishing || backlog > 24)) {
                val elapsedWallMs = SystemClock.uptimeMillis() - lastCommitWallMs
                val waitMs = minIntervalMs - elapsedWallMs
                if (waitMs > 4L) {
                    delay(waitMs)
                }
            }
            val frameNs = withFrameNanos { it }
            val dtMs = if (lastFrameNs == 0L) {
                if (isFirstToken) maxOf(16L, minIntervalMs) else 16L
            } else {
                ((frameNs - lastFrameNs) / 1_000_000L).coerceAtLeast(1L)
            }
            lastFrameNs = frameNs
            lastCommitWallMs = SystemClock.uptimeMillis()
            val latestTarget = latestText
            val latestBoundary = streamRevealBoundary(latestTarget, revealedCount)
            val latestBacklog = latestTarget.length - latestBoundary
            if (latestBacklog <= 0) continue
            val (rawStep, nextCarry) = StreamingRenderPacer.computeFrameAdvance(
                preset = plan.preset,
                backlogChars = latestBacklog,
                dtMs = dtMs,
                isFinal = plan.finishing,
                fractionalCarry = carry,
            )
            // Guarantee immediate visible progress on the very first non-empty token.
            val step = if (isFirstToken && rawStep <= 0) 1 else rawStep
            carry = if (step == rawStep) nextCarry else 0.0
            if (step > 0) {
                val advanced = StreamingRenderPacer.advanceSafeIndex(
                    latestTarget, maxOf(latestBoundary, revealedCount), step,
                )
                revealedCount = if (minIntervalMs > 16L) {
                    snapRevealToWordOrPunctuationBoundary(latestTarget, advanced)
                } else {
                    advanced
                }
            }
        }
    }

    val fade = plan.mode == StreamRevealMode.Fade && !freezeDisplay
    val opacity = remember(key) { Animatable(if (fade) 0.84f else 1f) }
    var startedFade by remember(key) { mutableStateOf(false) }
    LaunchedEffect(key, fade) {
        if (!fade || startedFade) {
            opacity.snapTo(1f)
        } else {
            startedFade = true
            opacity.snapTo(0.84f)
            opacity.animateTo(1f, tween(180))
        }
    }

    val showPacing = smooth && live && !freezeDisplay
    val parsingLiveText = !freezeDisplay && (
        showPacing || (smooth && shownText.length < fullText.length) ||
            (live && rhythm != StreamPolicy.Rhythm.NATIVE)
        )
    val revealModifier = if (fade) Modifier.graphicsLayer { alpha = opacity.value } else Modifier
    val measuredModifier = if (LocalPerformanceCaptureEnabled.current && !isUser && canStreamLive && (live || observedStreaming)) {
        val probe = rememberPerformanceScreenProbe(chatPerformancePane(LocalPadWorkbenchBridge.current))
        val sample = remember(key, probe) { StreamAppendSample(probe) }
        DisposableEffect(sample) { onDispose { probe.cancel() } }
        SideEffect { sample.observe(fullText, shownText, freezeDisplay) }
        revealModifier.performanceDraw(probe)
    } else {
        revealModifier
    }
    PacedStreamingMessageContent(
        sessionId = sessionId,
        messageId = messageId,
        fullTextLength = fullText.length,
        shownText = shownText,
        isUser = isUser,
        onAccentSurface = onAccentSurface,
        activelyStreaming = parsingLiveText,
        showPacing = showPacing,
        contentIsComplete = shownText == fullText && !parsingLiveText,
        pacePreset = plan.preset,
        nightMode = nightMode,
        palette = palette,
        xmlTagRules = xmlTagRules,
        accent = accent,
        inkSub = inkSub,
        richRefs = richRefs,
        onOpenExternalLink = onOpenExternalLink,
        isSecondarySession = isSecondarySession,
        modifier = measuredModifier,
        onExpandNow = { revealedCount = fullText.length },
    )
}

private class StreamAppendSample(private val probe: PerformanceScreenProbe) {
    private var previousSource: String? = null
    private var pendingSource: String? = null
    private var appendStart = 0
    private var lastSampleAtMs = -250L

    fun observe(source: String, shown: String, frozen: Boolean) {
        val before = previousSource
        previousSource = source
        if (before == null || frozen || !PerformanceDiagnosticsRecorder.isCaptureEnabled()) {
            if (probe.hasPending) probe.cancel(if (frozen) "frozen" else "disabled")
            pendingSource = null
            return
        }
        val now = SystemClock.uptimeMillis()
        if (pendingSource == null && now - lastSampleAtMs >= 250L &&
            source.length > before.length && source.startsWith(before)
        ) {
            lastSampleAtMs = now
            appendStart = before.length
            pendingSource = source
            probe.begin("stream.append", true, source = "system")
        }
        val pending = pendingSource ?: return
        if (source !== pending && !source.startsWith(pending)) {
            pendingSource = null
            probe.cancel("superseded")
        } else if (shown.length > appendStart && (shown === source || source.startsWith(shown))) {
            pendingSource = null
            probe.applied(true, "stream.text")
        }
    }
}

@Composable
private fun rememberStreamTouchExploration(active: Boolean): Boolean {
    if (!active) return false
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
        ?: return false
    var enabled by remember(manager) { mutableStateOf(manager.isTouchExplorationEnabled) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { enabled = it }
        manager.addTouchExplorationStateChangeListener(listener)
        enabled = manager.isTouchExplorationEnabled
        onDispose { manager.removeTouchExplorationStateChangeListener(listener) }
    }
    return enabled
}

/**
 * When coalescing reveal commits across larger intervals (30Hz / 15Hz), snap 1–2 trailing
 * punctuation/closing characters cleanly into the tick so revealed chunks land on natural
 * word/punctuation boundaries without stranding dangling punctuation.
 */
private fun snapRevealToWordOrPunctuationBoundary(fullText: String, index: Int): Int {
    val len = fullText.length
    if (index <= 0 || index >= len) return index.coerceIn(0, len)
    var next = index
    var extra = 0
    while (next < len && extra < 2) {
        val ch = fullText[next]
        if (ch in "，。、；：！？.,;:!?）)」』》”’") {
            next++
            extra++
        } else {
            break
        }
    }
    return streamRevealBoundary(fullText, next)
}

@Composable
private fun PacedStreamingMessageContent(
    sessionId: String,
    messageId: String,
    fullTextLength: Int,
    shownText: String,
    isUser: Boolean,
    onAccentSurface: Boolean,
    activelyStreaming: Boolean,
    showPacing: Boolean,
    contentIsComplete: Boolean,
    pacePreset: StreamingRenderPacer.PacePreset,
    nightMode: Boolean,
    palette: String,
    xmlTagRules: List<XmlTagRule>,
    accent: Color,
    inkSub: Color,
    richRefs: List<PocketModels.RichMediaRef>,
    onOpenExternalLink: ((String) -> Unit)?,
    isSecondarySession: Boolean,
    modifier: Modifier,
    onExpandNow: () -> Unit,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (shownText.isNotEmpty()) {
            if (!isUser) {
                RichParsedMarkdownBody(
                    text = shownText,
                    rules = xmlTagRules,
                    nightMode = nightMode,
                    palette = palette,
                    accent = accent,
                    onAccentSurface = onAccentSurface,
                    stableKey = messageId,
                    isStreaming = activelyStreaming,
                    richRefs = if (contentIsComplete) richRefs else emptyList(),
                    onOpenExternalLink = onOpenExternalLink,
                )
            } else {
                CollapsibleUserMessage(
                    messageKey = "$sessionId:$messageId",
                    text = shownText,
                    isSecondarySession = isSecondarySession,
                ) {
                    RichParsedMarkdownBody(
                        text = shownText,
                        rules = xmlTagRules,
                        nightMode = nightMode,
                        palette = palette,
                        accent = accent,
                        onAccentSurface = onAccentSurface,
                        stableKey = messageId,
                        isStreaming = activelyStreaming,
                        onOpenExternalLink = onOpenExternalLink,
                    )
                }
            }
        }
        if (showPacing) {
            val skinTokens = LocalUiSkinTokens.current
            val floatingChrome = skinTokens.capabilities.floatingChrome
            val remaining = (fullTextLength - shownText.length).coerceAtLeast(0)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = if (floatingChrome) Modifier.padding(top = 2.dp) else Modifier,
            ) {
                Box(
                    modifier = Modifier
                        .size(if (floatingChrome) 5.5.dp else 5.dp)
                        .clip(CircleShape)
                        .background(if (floatingChrome) accent.copy(alpha = 0.82f) else accent),
                )
                Text(
                    text = when {
                        !floatingChrome && remaining > 40 -> stringResource(R.string.chat_paper_streaming_pace, pacePreset.label)
                        !floatingChrome -> stringResource(R.string.chat_paper_streaming_writing)
                        remaining > 40 -> stringResource(R.string.chat_streaming_smooth_pace, pacePreset.label)
                        else -> stringResource(R.string.chat_streaming_outputting)
                    },
                    fontSize = 10.sp,
                    fontFamily = if (floatingChrome) null else skinTokens.typography.metaFont,
                    color = if (floatingChrome) inkSub.copy(alpha = 0.78f) else inkSub,
                )
                if (remaining > 60) {
                    Text(
                        text = stringResource(R.string.chat_streaming_expand_now),
                        fontSize = 10.sp,
                        fontWeight = if (floatingChrome) FontWeight.SemiBold else FontWeight.Bold,
                        color = accent,
                        modifier = Modifier.clickable(role = Role.Button, onClick = onExpandNow),
                    )
                }
            }
        }
    }
}
