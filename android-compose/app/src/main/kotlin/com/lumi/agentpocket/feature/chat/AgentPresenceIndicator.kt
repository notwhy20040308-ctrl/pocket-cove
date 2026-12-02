package com.lumi.agentpocket

import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.R
import kotlinx.coroutines.delay

internal const val AGENT_PRESENCE_RUNNING_ALPHA_MIN = 0.52f
internal const val AGENT_PRESENCE_RUNNING_ALPHA_MAX = 1.0f
internal const val AGENT_PRESENCE_SETTLED_PEAK_SCALE = 1.18f
internal const val AGENT_PRESENCE_RUNNING_BREATHE_MS = 1250
internal const val AGENT_PRESENCE_WAITING_PULSE_MS = 1450

internal data class AgentPresenceVisualSpec(
    val state: AgentPresenceVisualState,
    val primaryColor: Color,
    val haloColor: Color,
    val usesStarburstGlyph: Boolean,
    val animatesContinuously: Boolean,
    val minAlpha: Float,
    val maxAlpha: Float,
    val peakScale: Float,
    val canvasSizeDp: Float,
    @StringRes val contentDescriptionRes: Int
)

/**
 * Pure visual token resolver for the chat top bar 3-state brand presence indicator (ISS-224).
 * Pure Compose geometry tokens with strictly zero glass backdrop sampling or skin-boolean locals.
 */
internal fun resolveAgentPresenceVisualSpec(
    state: AgentPresenceVisualState,
    night: Boolean,
    paper: Boolean,
    idleColor: Color,
    reduceMotion: Boolean = false
): AgentPresenceVisualSpec {
    val liveEmerald = if (paper) JournalPaper.pine(night) else DreamColors.presenceMint(night)
    val waitAmber = if (paper) JournalPaper.warn(night) else DreamColors.presenceAmber(night)
    return when (state) {
        AgentPresenceVisualState.RUNNING -> AgentPresenceVisualSpec(
            state = state,
            primaryColor = liveEmerald,
            haloColor = liveEmerald.copy(alpha = if (paper) 0.18f else 0.24f),
            usesStarburstGlyph = true,
            animatesContinuously = !reduceMotion,
            minAlpha = if (reduceMotion) 0.92f else AGENT_PRESENCE_RUNNING_ALPHA_MIN,
            maxAlpha = AGENT_PRESENCE_RUNNING_ALPHA_MAX,
            peakScale = 1.0f,
            canvasSizeDp = 11f,
            contentDescriptionRes = R.string.chat_presence_running
        )
        AgentPresenceVisualState.WAITING -> AgentPresenceVisualSpec(
            state = state,
            primaryColor = waitAmber,
            haloColor = waitAmber.copy(alpha = if (paper) 0.24f else 0.30f),
            usesStarburstGlyph = false,
            animatesContinuously = !reduceMotion,
            minAlpha = if (reduceMotion) 0.92f else 0.56f,
            maxAlpha = 1.0f,
            peakScale = 1.0f,
            canvasSizeDp = 11f,
            contentDescriptionRes = R.string.chat_presence_waiting
        )
        AgentPresenceVisualState.SETTLED_JUST_NOW -> AgentPresenceVisualSpec(
            state = state,
            primaryColor = liveEmerald,
            haloColor = liveEmerald.copy(alpha = if (paper) 0.34f else 0.42f),
            usesStarburstGlyph = true,
            animatesContinuously = false,
            minAlpha = 0f,
            maxAlpha = 1f,
            peakScale = if (reduceMotion) 1.0f else AGENT_PRESENCE_SETTLED_PEAK_SCALE,
            canvasSizeDp = 11f,
            contentDescriptionRes = R.string.chat_presence_settled
        )
        AgentPresenceVisualState.IDLE -> AgentPresenceVisualSpec(
            state = state,
            primaryColor = idleColor,
            haloColor = Color.Transparent,
            usesStarburstGlyph = false,
            animatesContinuously = false,
            minAlpha = 1f,
            maxAlpha = 1f,
            peakScale = 1f,
            canvasSizeDp = 11f,
            contentDescriptionRes = R.string.chat_presence_idle
        )
    }
}

/**
 * Tracks [AgentPresenceVisualState] inside a chat session, firing a one-shot ~800ms
 * [AgentPresenceVisualState.SETTLED_JUST_NOW] transition when the same session completes a run
 * (`RUNNING -> IDLE`), while never misfiring when switching to another `sessionId`.
 */
@Composable
internal fun rememberAgentPresenceState(
    sessionId: String,
    displayStatus: SessionDisplayStatus,
    hasPendingInteraction: Boolean = false
): AgentPresenceVisualState {
    var tracker by remember { mutableStateOf(AgentPresenceTrackerState()) }
    var visualState by remember {
        mutableStateOf(resolveBaseAgentPresenceState(displayStatus, hasPendingInteraction))
    }
    var settleGeneration by remember { mutableLongStateOf(0L) }

    LaunchedEffect(sessionId, displayStatus.kind, hasPendingInteraction) {
        val now = SystemClock.elapsedRealtime()
        val result = stepAgentPresenceState(
            previous = tracker,
            sessionId = sessionId,
            displayStatus = displayStatus,
            hasPendingInteraction = hasPendingInteraction,
            nowMs = now
        )
        tracker = result.tracker
        visualState = result.visualState
        if (result.justSettled) {
            settleGeneration++
        }
    }

    LaunchedEffect(sessionId, settleGeneration) {
        if (settleGeneration <= 0L) return@LaunchedEffect
        val remaining = (tracker.settledUntilMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        if (remaining > 0L) delay(remaining)
        val after = stepAgentPresenceState(
            previous = tracker,
            sessionId = sessionId,
            displayStatus = displayStatus,
            hasPendingInteraction = hasPendingInteraction,
            nowMs = SystemClock.elapsedRealtime()
        )
        tracker = after.tracker
        visualState = after.visualState
    }

    return visualState
}

/**
 * Brand presence indicator for the chat top bar subtitle row (ISS-224):
 * - [AgentPresenceVisualState.RUNNING]: 42% golden starburst with soft zero-scale luminance breath (`0.52f <-> 1.0f`).
 * - [AgentPresenceVisualState.WAITING]: warm amber / gold-seal slow pulse calling back to bottom pending cards.
 * - [AgentPresenceVisualState.SETTLED_JUST_NOW]: ~800ms emerald / pine starburst gently settling (`1.18f -> 1.0f`)
 *   with a soft converging halo before fading cleanly back into the calm idle dot.
 * - [AgentPresenceVisualState.IDLE]: understated static dot.
 *
 * Strictly zero backdrop sampling, zero direct skin-boolean reads, and 100% Reduce-Motion aware.
 */
@Composable
internal fun AgentPresenceIndicator(
    state: AgentPresenceVisualState,
    night: Boolean,
    paper: Boolean,
    idleColor: Color,
    modifier: Modifier = Modifier
) {
    val reduceMotion = LocalReduceMotion.current
    val spec = resolveAgentPresenceVisualSpec(
        state = state,
        night = night,
        paper = paper,
        idleColor = idleColor,
        reduceMotion = reduceMotion
    )

    val runningAlpha = if (state == AgentPresenceVisualState.RUNNING && spec.animatesContinuously) {
        val transition = rememberInfiniteTransition(label = "agentPresenceRunning")
        val alpha by transition.animateFloat(
            initialValue = spec.minAlpha,
            targetValue = spec.maxAlpha,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = AGENT_PRESENCE_RUNNING_BREATHE_MS, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "agentPresenceRunningAlpha"
        )
        alpha
    } else {
        spec.minAlpha
    }

    val waitingPhase = if (state == AgentPresenceVisualState.WAITING && spec.animatesContinuously) {
        val transition = rememberInfiniteTransition(label = "agentPresenceWaiting")
        val phase by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = AGENT_PRESENCE_WAITING_PULSE_MS, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "agentPresenceWaitingPhase"
        )
        phase
    } else {
        0.5f
    }

    val settleProgress = remember { Animatable(0f) }
    LaunchedEffect(state, reduceMotion) {
        if (state == AgentPresenceVisualState.SETTLED_JUST_NOW) {
            settleProgress.snapTo(0f)
            settleProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = AGENT_PRESENCE_SETTLED_DURATION_MS.toInt(),
                    easing = FastOutSlowInEasing
                )
            )
        } else {
            settleProgress.snapTo(0f)
        }
    }

    val presenceDesc = stringResource(spec.contentDescriptionRes)
    Canvas(
        modifier = modifier
            .size(spec.canvasSizeDp.dp)
            .semantics { contentDescription = presenceDesc }
    ) {
        val cx = size.width * 0.5f
        val cy = size.height * 0.5f
        val center = Offset(cx, cy)

        when (state) {
            AgentPresenceVisualState.IDLE -> {
                val dotR = (if (paper) 2.5f else 2.75f).dp.toPx()
                drawCircle(color = spec.primaryColor, radius = dotR, center = center)
            }

            AgentPresenceVisualState.RUNNING -> {
                val starR = (if (paper) 4.4f else 4.6f).dp.toPx()
                if (!paper) {
                    drawCircle(
                        color = spec.haloColor.copy(alpha = spec.haloColor.alpha * runningAlpha),
                        radius = starR * 1.12f,
                        center = center
                    )
                }
                val star = Path().apply {
                    addSculptedStarburst(cx = cx, cy = cy, rx = starR, ry = starR)
                }
                drawPath(path = star, color = spec.primaryColor.copy(alpha = runningAlpha))
            }

            AgentPresenceVisualState.WAITING -> {
                val coreR = (if (paper) 2.75f else 2.95f).dp.toPx()
                val ringAlpha = if (reduceMotion) 0.42f else (0.24f + 0.34f * waitingPhase)
                val coreAlpha = if (reduceMotion) 0.94f else (spec.minAlpha + (spec.maxAlpha - spec.minAlpha) * waitingPhase)
                val ringR = coreR * (if (reduceMotion) 1.55f else (1.42f + 0.28f * waitingPhase))
                drawCircle(
                    color = spec.haloColor.copy(alpha = ringAlpha),
                    radius = ringR,
                    center = center
                )
                drawCircle(
                    color = spec.primaryColor.copy(alpha = coreAlpha),
                    radius = coreR,
                    center = center
                )
            }

            AgentPresenceVisualState.SETTLED_JUST_NOW -> {
                val t = settleProgress.value.coerceIn(0f, 1f)
                // Phase 1 (0..0.38): star lands cleanly from 1.18f -> 1.0f with soft converging ring
                // Phase 2 (0.38..1.0): star gracefully dissolves back into the calm idle dot
                val landProgress = (t / 0.38f).coerceIn(0f, 1f)
                val dissolveProgress = ((t - 0.38f) / 0.62f).coerceIn(0f, 1f)
                val starScale = if (reduceMotion) {
                    1.0f
                } else {
                    spec.peakScale + (1.0f - spec.peakScale) * landProgress
                }
                val starAlpha = (1f - dissolveProgress).coerceIn(0f, 1f)
                val idleAlpha = dissolveProgress.coerceIn(0f, 1f)

                if (idleAlpha > 0.02f) {
                    val dotR = (if (paper) 2.5f else 2.75f).dp.toPx()
                    drawCircle(color = idleColor.copy(alpha = idleAlpha), radius = dotR, center = center)
                }

                if (!reduceMotion && landProgress < 0.98f) {
                    val ringRadius = (4.8f * (1.42f - 0.42f * landProgress)).dp.toPx()
                    val ringAlpha = (1f - landProgress) * spec.haloColor.alpha
                    drawCircle(
                        color = spec.primaryColor.copy(alpha = ringAlpha),
                        radius = ringRadius,
                        center = center,
                        style = Stroke(width = 1.05.dp.toPx())
                    )
                }

                if (starAlpha > 0.02f) {
                    val starR = 4.4.dp.toPx() * starScale
                    val star = Path().apply {
                        addSculptedStarburst(cx = cx, cy = cy, rx = starR, ry = starR)
                    }
                    drawPath(path = star, color = spec.primaryColor.copy(alpha = starAlpha))
                }
            }
        }
    }
}

/**
 * Slim, lightweight frameless back chevron for the chat top bar (ISS-261).
 * Pure Canvas geometry with zero backdrop or skin-boolean dependencies.
 */
@Composable
internal fun ChatTopBarBackChevronIcon(
    tint: Color,
    size: Dp = 16.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val sw = 1.8.dp.toPx()
        val path = Path().apply {
            moveTo(this@Canvas.size.width * 0.66f, this@Canvas.size.height * 0.16f)
            lineTo(this@Canvas.size.width * 0.30f, this@Canvas.size.height * 0.50f)
            lineTo(this@Canvas.size.width * 0.66f, this@Canvas.size.height * 0.84f)
        }
        drawPath(
            path = path,
            color = tint,
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}
