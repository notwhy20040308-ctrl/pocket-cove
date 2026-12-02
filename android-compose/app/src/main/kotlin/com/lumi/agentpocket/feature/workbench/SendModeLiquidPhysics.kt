package com.lumi.agentpocket

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

/**
 * Direction of a single [⏳ Queue | ⚡ Steer] send-mode morph transition (ISS-165 / P-UK).
 * - [QUEUE_TO_STEER]: 260ms 3-beat kinetic surge (compress bead -> high-speed streak -> mercury burst).
 * - [STEER_TO_QUEUE]: 520ms 3-beat viscous honey reflow (molten bridge -> slow trailing tail -> gentle settle).
 */
internal enum class SendModeMorphDirection {
    QUEUE_TO_STEER,
    STEER_TO_QUEUE,
}

/**
 * Pure per-frame physical state of the send-mode liquid thumb & icons.
 * Evaluated strictly in Draw / RenderNode phase (`drawBehind`, `Canvas`, `graphicsLayer`)
 * for 120Hz zero-recomposition rendering and deterministic unit verification (zero GlassProbe hits).
 */
internal data class SendModeThumbMorph(
    val leftFraction: Float,
    val rightFraction: Float,
    val heightScale: Float,
    val glowBoost: Float,
    val lightningScale: Float,
    val hourglassRotationDeg: Float,
    val hourglassSinkDp: Float,
    val colorMix: Float,
) {
    val widthFraction: Float
        get() = (rightFraction - leftFraction).coerceAtLeast(0f)

    fun widthRatio(slotWidthFraction: Float = ComposerToolbarMetrics.MODE_TOGGLE_SLOT_FRACTION): Float =
        if (slotWidthFraction > 0f) widthFraction / slotWidthFraction else 1f
}

private fun morphLerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

private fun morphNorm(value: Float, start: Float, end: Float): Float =
    if (end <= start) 1f else ((value - start) / (end - start)).coerceIn(0f, 1f)

private fun morphSmoothstep(x: Float): Float {
    val t = x.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private fun morphSmootherstep(x: Float): Float {
    val t = x.coerceIn(0f, 1f)
    return t * t * t * (t * (t * 6f - 15f) + 10f)
}

private fun morphEaseOutQuad(x: Float): Float {
    val t = x.coerceIn(0f, 1f)
    val inv = 1f - t
    return 1f - inv * inv
}

private fun morphEaseInQuad(x: Float): Float {
    val t = x.coerceIn(0f, 1f)
    return t * t
}

private fun morphEaseOutCubic(x: Float): Float {
    val t = x.coerceIn(0f, 1f)
    val inv = 1f - t
    return 1f - inv * inv * inv
}

private fun blendMorph(a: SendModeThumbMorph, b: SendModeThumbMorph, t: Float): SendModeThumbMorph =
    SendModeThumbMorph(
        leftFraction = morphLerp(a.leftFraction, b.leftFraction, t),
        rightFraction = morphLerp(a.rightFraction, b.rightFraction, t),
        heightScale = morphLerp(a.heightScale, b.heightScale, t),
        glowBoost = morphLerp(a.glowBoost, b.glowBoost, t),
        lightningScale = morphLerp(a.lightningScale, b.lightningScale, t),
        hourglassRotationDeg = morphLerp(a.hourglassRotationDeg, b.hourglassRotationDeg, t),
        hourglassSinkDp = morphLerp(a.hourglassSinkDp, b.hourglassSinkDp, t),
        colorMix = morphLerp(a.colorMix, b.colorMix, t),
    )

/**
 * Exact resting geometry when idle (`progress == 0f` — zero animation, zero glow, zero deformation).
 */
internal fun resolveRestingSendModeThumbMorph(
    selected: WorkbenchModels.SendActionKind,
    slotWidthFraction: Float = ComposerToolbarMetrics.MODE_TOGGLE_SLOT_FRACTION,
): SendModeThumbMorph {
    val s = slotWidthFraction.coerceIn(0.10f, 0.50f)
    return when (selected) {
        WorkbenchModels.SendActionKind.QUEUE -> SendModeThumbMorph(
            leftFraction = 0f,
            rightFraction = s,
            heightScale = 1f,
            glowBoost = 0f,
            lightningScale = 1f,
            hourglassRotationDeg = 0f,
            hourglassSinkDp = 0f,
            colorMix = 0f,
        )
        WorkbenchModels.SendActionKind.STEER -> SendModeThumbMorph(
            leftFraction = 1f - s,
            rightFraction = 1f,
            heightScale = 1f,
            glowBoost = 0f,
            lightningScale = 1f,
            hourglassRotationDeg = 0f,
            hourglassSinkDp = 0f,
            colorMix = 1f,
        )
    }
}

/**
 * Pure bidirectional physical morph trajectory engine for the elongated `[⏳ ━━━ ⚡]` send-mode capsule.
 *
 * - Direction A ([SendModeMorphDirection.QUEUE_TO_STEER], 260ms):
 *   - Beat 1 (`0.00..0.26`): tightens into a luminous energy bead (`~0.56x` width, `~1.045x` height, rising `glowBoost`).
 *   - Beat 2 (`0.26..0.58`): streaks across the runway (`~1.38x` width, `~0.78x` height).
 *   - Beat 3 (`0.58..1.00`): splashes into the right slot (`~1.065x` width, `~1.05x` height overshoot -> `1.00x`),
 *     triggering a `1.0f -> 1.22f -> 1.0f` electric lightning bolt pulse and transient flash.
 * - Direction B ([SendModeMorphDirection.STEER_TO_QUEUE], 520ms):
 *   - Beat 1 (`0.00..0.32`): keeps right tail anchored while stretching a viscous liquid bridge (`~1.42x` width, `0.90x` height).
 *   - Beat 2 (`0.32..0.84`): leading edge pours steadily into left slot while trailing right tail slowly follows like warm honey.
 *   - Beat 3 (`0.84..1.00`): gently fills left slot; hourglass rotates `180°` smoothly and dips `1.2.dp` on settle before resting at `0.dp`.
 *
 * When [interruptStart] is non-null (rapid mid-flight tap reversal), smoothly blends from [interruptStart]
 * into the new direction's physical curve over `0.00..0.28` with zero visual snap or jump.
 */
internal fun resolveSendModeThumbMorph(
    direction: SendModeMorphDirection,
    progress: Float,
    slotWidthFraction: Float = ComposerToolbarMetrics.MODE_TOGGLE_SLOT_FRACTION,
    interruptStart: SendModeThumbMorph? = null,
): SendModeThumbMorph {
    val s = slotWidthFraction.coerceIn(0.10f, 0.50f)
    val p = progress.coerceIn(0f, 1f)

    val raw = when (direction) {
        SendModeMorphDirection.QUEUE_TO_STEER -> resolveQueueToSteerMorph(p, s)
        SendModeMorphDirection.STEER_TO_QUEUE -> resolveSteerToQueueMorph(p, s)
    }

    if (interruptStart == null || p >= 0.28f) return raw
    val blend = morphSmoothstep(p / 0.28f)
    return blendMorph(interruptStart, raw, blend)
}

private fun resolveQueueToSteerMorph(p: Float, s: Float): SendModeThumbMorph {
    if (p <= 0f) {
        return resolveRestingSendModeThumbMorph(WorkbenchModels.SendActionKind.QUEUE, s)
    }
    if (p >= 1f) {
        return resolveRestingSendModeThumbMorph(WorkbenchModels.SendActionKind.STEER, s)
    }
    val rightCenter = 1f - 0.50f * s
    return when {
        // Beat 1 (0.00..0.26): coil & compress into a bright high-energy bead
        p <= 0.26f -> {
            val u = p / 0.26f
            val widthRatio = morphLerp(1.00f, 0.56f, morphEaseOutCubic(u))
            val center = morphLerp(0.50f * s, 0.58f * s, morphSmoothstep(u))
            val halfW = 0.5f * widthRatio * s
            SendModeThumbMorph(
                leftFraction = center - halfW,
                rightFraction = center + halfW,
                heightScale = morphLerp(1.00f, 1.045f, morphSmoothstep(u)),
                glowBoost = morphLerp(0.00f, 0.78f, morphEaseOutQuad(u)),
                lightningScale = 1f,
                hourglassRotationDeg = 0f,
                hourglassSinkDp = 0f,
                colorMix = morphLerp(0.00f, 0.32f, morphSmoothstep(u)),
            )
        }
        // Beat 2 (0.26..0.58): high-velocity aerodynamic light streak across the runway
        p <= 0.58f -> {
            val u = (p - 0.26f) / 0.32f
            val sine = sin(PI * u).toFloat().coerceAtLeast(0f)
            val arch = sine.pow(0.85f)
            val widthRatio = morphLerp(0.56f, 0.94f, u) + 0.63f * arch
            val center = morphLerp(0.58f * s, rightCenter, morphSmoothstep(u))
            val halfW = 0.5f * widthRatio * s
            SendModeThumbMorph(
                leftFraction = center - halfW,
                rightFraction = center + halfW,
                heightScale = morphLerp(1.045f, 0.94f, u) - 0.215f * arch,
                glowBoost = morphLerp(0.78f, 0.92f, u) + 0.18f * sine,
                lightningScale = 1f,
                hourglassRotationDeg = 0f,
                hourglassSinkDp = 0f,
                colorMix = morphLerp(0.32f, 0.95f, morphSmoothstep(u)),
            )
        }
        // Beat 3 (0.58..1.00): impact burst expansion + electric bolt 1.22x pulse -> crisp settle
        else -> {
            val u = (p - 0.58f) / 0.42f
            val widthRatio = if (u <= 0.30f) {
                morphLerp(0.94f, 1.065f, morphEaseOutQuad(u / 0.30f))
            } else {
                morphLerp(1.065f, 1.00f, morphSmoothstep((u - 0.30f) / 0.70f))
            }
            val heightScale = if (u <= 0.30f) {
                morphLerp(0.94f, 1.052f, morphEaseOutQuad(u / 0.30f))
            } else {
                morphLerp(1.052f, 1.00f, morphSmoothstep((u - 0.30f) / 0.70f))
            }
            val glowBoost = if (u <= 0.22f) {
                morphLerp(0.92f, 1.20f, morphEaseOutQuad(u / 0.22f))
            } else {
                morphLerp(1.20f, 0.00f, morphEaseOutQuad((u - 0.22f) / 0.78f))
            }
            val lightningScale = if (u <= 0.28f) {
                morphLerp(1.00f, SendModeMotionSpec.STEER_PULSE_PEAK_SCALE, morphEaseOutCubic(u / 0.28f))
            } else {
                morphLerp(SendModeMotionSpec.STEER_PULSE_PEAK_SCALE, 1.00f, morphSmoothstep((u - 0.28f) / 0.72f))
            }
            val halfW = 0.5f * widthRatio * s
            SendModeThumbMorph(
                leftFraction = rightCenter - halfW,
                rightFraction = rightCenter + halfW,
                heightScale = heightScale,
                glowBoost = glowBoost,
                lightningScale = lightningScale,
                hourglassRotationDeg = 0f,
                hourglassSinkDp = 0f,
                colorMix = morphLerp(0.95f, 1.00f, morphSmoothstep(u)),
            )
        }
    }
}

private fun resolveSteerToQueueMorph(p: Float, s: Float): SendModeThumbMorph {
    if (p <= 0f) {
        return resolveRestingSendModeThumbMorph(WorkbenchModels.SendActionKind.STEER, s)
    }
    if (p >= 1f) {
        return SendModeThumbMorph(
            leftFraction = 0f,
            rightFraction = s,
            heightScale = 1f,
            glowBoost = 0f,
            lightningScale = 1f,
            hourglassRotationDeg = SendModeMotionSpec.QUEUE_FLIP_DEGREES,
            hourglassSinkDp = 0f,
            colorMix = 0f,
        )
    }
    val bridgeRightEnd = 0.99f
    val bridgeLeftEnd = (bridgeRightEnd - 1.42f * s).coerceAtLeast(0.06f * s)
    val settleRightStart = s * 1.05f

    val left: Float
    val right: Float
    val heightScale: Float
    val glowBoost: Float

    when {
        // Beat 1 (0.00..0.32): anchor right tail while extending a wide viscous bridge across the runway
        p <= 0.32f -> {
            val u = p / 0.32f
            val e = morphSmoothstep(u)
            left = morphLerp(1f - s, bridgeLeftEnd, e)
            right = morphLerp(1f, bridgeRightEnd, morphEaseInQuad(u))
            heightScale = morphLerp(1.00f, 0.90f, e)
            glowBoost = morphLerp(0.00f, 0.22f, e)
        }
        // Beat 2 (0.32..0.84): leading edge pours smoothly into left slot; trailing honey tail lingers slowly
        p <= 0.84f -> {
            val u = (p - 0.32f) / 0.52f
            val leftEase = 0.55f * morphEaseOutQuad(u) + 0.45f * morphSmoothstep(u)
            val tailEase = u.pow(1.45f)
            left = morphLerp(bridgeLeftEnd, 0f, leftEase)
            right = morphLerp(bridgeRightEnd, settleRightStart, tailEase)
            heightScale = morphLerp(0.90f, 0.97f, morphSmoothstep(u)) - 0.015f * sin(PI * u).toFloat()
            glowBoost = morphLerp(0.22f, 0.06f, morphSmoothstep(u))
        }
        // Beat 3 (0.84..1.00): calm, unhurried settle into left slot
        else -> {
            val u = (p - 0.84f) / 0.16f
            val e = morphSmoothstep(u)
            left = 0f
            right = morphLerp(settleRightStart, s, e)
            heightScale = morphLerp(0.97f, 1.00f, e)
            glowBoost = morphLerp(0.06f, 0.00f, e)
        }
    }

    val hourglassRotationDeg = morphSmootherstep(morphNorm(p, 0.04f, 0.90f)) * SendModeMotionSpec.QUEUE_FLIP_DEGREES
    val hourglassSinkDp = if (p < 0.80f) {
        0f
    } else {
        SendModeMotionSpec.QUEUE_HOURGLASS_SINK_DP * sin(PI * morphNorm(p, 0.80f, 1.00f)).toFloat().coerceAtLeast(0f)
    }
    val colorMix = 1f - morphSmoothstep(morphNorm(p, 0.12f, 0.78f))

    return SendModeThumbMorph(
        leftFraction = left,
        rightFraction = right,
        heightScale = heightScale,
        glowBoost = glowBoost,
        lightningScale = 1f,
        hourglassRotationDeg = hourglassRotationDeg,
        hourglassSinkDp = hourglassSinkDp,
        colorMix = colorMix,
    )
}

/**
 * Single-[Animatable] state driver shared by Liquid Glass ([SendModeChoices]) and Paper Journal ([PaperSendModeStrip]).
 * Strictly zero idle animations (`progress == 0f` when at rest), zero recompositions during 120Hz flight,
 * and seamless mid-flight reversal blending.
 */
@Stable
internal class SendModeThumbMorphState(
    initialMode: WorkbenchModels.SendActionKind,
) {
    internal val progress = Animatable(0f)
    internal var activeDirection by mutableStateOf<SendModeMorphDirection?>(null)
    internal var interruptStart by mutableStateOf<SendModeThumbMorph?>(null)
    internal var settledHourglassDeg by mutableFloatStateOf(0f)
    internal var currentMode by mutableStateOf(initialMode)

    fun sampleMorph(): SendModeThumbMorph {
        val dir = activeDirection
        return if (dir == null) {
            resolveRestingSendModeThumbMorph(currentMode)
        } else {
            resolveSendModeThumbMorph(
                direction = dir,
                progress = progress.value,
                interruptStart = interruptStart,
            )
        }
    }

    fun sampleHourglassRotationDeg(): Float = settledHourglassDeg + sampleMorph().hourglassRotationDeg
}

@Composable
internal fun rememberSendModeThumbMorphState(
    selected: WorkbenchModels.SendActionKind,
): SendModeThumbMorphState {
    val state = remember { SendModeThumbMorphState(selected) }
    LaunchedEffect(selected) {
        if (state.currentMode == selected) return@LaunchedEffect
        val inFlight = state.activeDirection != null && state.progress.value > 0.001f && state.progress.value < 0.999f
        val snapshot = if (inFlight) state.sampleMorph() else null
        state.currentMode = selected
        val nextDirection = if (selected == WorkbenchModels.SendActionKind.STEER) {
            SendModeMorphDirection.QUEUE_TO_STEER
        } else {
            SendModeMorphDirection.STEER_TO_QUEUE
        }
        state.interruptStart = snapshot
        state.activeDirection = nextDirection
        state.progress.snapTo(0f)
        val durationMs = SendModeMotionSpec.morphDurationMs(nextDirection)
        try {
            state.progress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = durationMs, easing = LinearEasing),
            )
            if (nextDirection == SendModeMorphDirection.STEER_TO_QUEUE) {
                state.settledHourglassDeg = (state.settledHourglassDeg + SendModeMotionSpec.QUEUE_FLIP_DEGREES) % 360f
            }
            state.activeDirection = null
            state.interruptStart = null
            state.progress.snapTo(0f)
        } catch (e: CancellationException) {
            throw e
        }
    }
    return state
}
