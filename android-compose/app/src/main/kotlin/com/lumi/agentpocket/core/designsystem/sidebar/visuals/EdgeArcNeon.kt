@file:JvmName("EdgeArcDockKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.lumi.agentpocket.skin.glass.GlassMaterialSource

// Calm 6.8s Liquid Glass aurora drift (Paper stays strictly 0 neon & 0 GlassProbe)
internal const val EDGE_NEON_FLOW_DURATION_MS = 6800
internal const val EDGE_NEON_STATIC_PHASE = 0.18f

internal data class EdgeNeonSpectrumSpec(
    val enabled: Boolean,
    val stops: List<Color>,
    val primaryColor: Color,
    val secondaryColor: Color,
    val tertiaryColor: Color,
    val glowAlpha: Float,
    val ringStrokeWidthDp: Float,
    val cycleDurationMs: Int = EDGE_NEON_FLOW_DURATION_MS,
)

/**
 * Pure cyclic phase helper in `[0f, 1f)` for the Liquid Glass flowing neon iridescence.
 * Freezes cleanly at [EDGE_NEON_STATIC_PHASE] when [reduceMotion] is enabled.
 */
internal fun resolveEdgeNeonFlowPhase(
    rawPhase: Float,
    reduceMotion: Boolean,
): Float {
    if (reduceMotion) return EDGE_NEON_STATIC_PHASE
    val wrapped = rawPhase % 1f
    return if (wrapped < 0f) wrapped + 1f else wrapped
}

/**
 * Pure cyclic spectrum sampler along the 4-stop neon aurora loop (`[0f, 1f)` seamless wrap).
 */
internal fun sampleEdgeNeonSpectrumColor(
    stops: List<Color>,
    phase: Float,
): Color {
    if (stops.isEmpty()) return Color.Transparent
    if (stops.size == 1) return stops[0]
    val p = resolveEdgeNeonFlowPhase(phase, reduceMotion = false)
    val scaled = p * stops.size
    val idx = scaled.toInt() % stops.size
    val nextIdx = (idx + 1) % stops.size
    val frac = scaled - scaled.toInt()
    return lerp(stops[idx], stops[nextIdx], frac)
}

/**
 * Pure Palette-Harmonized Flowing Glow resolver for P14 Liquid Glass surfaces (P-1JM):
 * Harmonizes directly with the active theme background palette (zero harsh purple/magenta):
 * - `mint`: Day `[#34D399, #2DD4BF, #38BDF8, #6EE7B7]` / Night `[#34D399, #2DD4BF, #22D3EE, #A7F3D0]`.
 * - `cream` / `warm`: Day `[#F59E0B, #FB923C, #FBBF24, #FDE68A]` / Night `[#FBBF24, #FB923C, #FCD34D, #FEF08A]`.
 * - `sky` / default: Day `[#38BDF8, #0EA5E9, #22D3EE, #7DD3FC]` / Night `[#38BDF8, #60A5FA, #2DD4BF, #93C5FD]`.
 * - Custom palettes: derived smoothly from `GlassMaterialSource.resolve(night, palette).accent` blended with
 *   luminous pearl/sky highlights.
 * - Paper Journal (`paper = true`): strictly disabled (`enabled = false`, zero neon glow, zero [GlassProbe] hits).
 */
internal fun resolveEdgeNeonSpectrumSpec(
    night: Boolean,
    paper: Boolean,
    palette: String = "sky",
    phase: Float = EDGE_NEON_STATIC_PHASE,
    reduceMotion: Boolean = false,
): EdgeNeonSpectrumSpec {
    if (paper) {
        return EdgeNeonSpectrumSpec(
            enabled = false,
            stops = emptyList(),
            primaryColor = Color.Transparent,
            secondaryColor = Color.Transparent,
            tertiaryColor = Color.Transparent,
            glowAlpha = 0f,
            ringStrokeWidthDp = 0f,
        )
    }
    val normalized = palette.trim().lowercase()
    val baseStops = when (normalized) {
        "mint" -> if (night) {
            listOf(
                Color(0xFF34D399),
                Color(0xFF2DD4BF),
                Color(0xFF22D3EE),
                Color(0xFFA7F3D0),
            )
        } else {
            listOf(
                Color(0xFF34D399),
                Color(0xFF2DD4BF),
                Color(0xFF38BDF8),
                Color(0xFF6EE7B7),
            )
        }
        "cream", "warm" -> if (night) {
            listOf(
                Color(0xFFFBBF24),
                Color(0xFFFB923C),
                Color(0xFFFCD34D),
                Color(0xFFFEF08A),
            )
        } else {
            listOf(
                Color(0xFFF59E0B),
                Color(0xFFFB923C),
                Color(0xFFFBBF24),
                Color(0xFFFDE68A),
            )
        }
        "", "sky", "frost" -> if (night) {
            listOf(
                Color(0xFF38BDF8),
                Color(0xFF60A5FA),
                Color(0xFF2DD4BF),
                Color(0xFF93C5FD),
            )
        } else {
            listOf(
                Color(0xFF38BDF8),
                Color(0xFF0EA5E9),
                Color(0xFF22D3EE),
                Color(0xFF7DD3FC),
            )
        }
        else -> {
            val accent = GlassMaterialSource.resolve(night = night, palette = palette).accent
            val aqua = if (night) Color(0xFF38BDF8) else Color(0xFF22D3EE)
            val pearl = if (night) Color(0xFFE0F2FE) else Color(0xFFF0F9FF)
            listOf(
                accent,
                lerp(accent, aqua, 0.34f),
                lerp(accent, Color.White, if (night) 0.32f else 0.24f),
                lerp(accent, pearl, 0.48f),
            )
        }
    }
    val effectivePhase = resolveEdgeNeonFlowPhase(phase, reduceMotion)
    val seamlessStops = List(9) { step ->
        sampleEdgeNeonSpectrumColor(baseStops, effectivePhase + step * 0.125f)
    }
    return EdgeNeonSpectrumSpec(
        enabled = true,
        stops = seamlessStops,
        primaryColor = seamlessStops[0],
        secondaryColor = seamlessStops[2],
        tertiaryColor = seamlessStops[4],
        glowAlpha = if (night) 0.54f else 0.38f,
        ringStrokeWidthDp = if (night) 1.35f else 1.25f,
    )
}

/**
 * Pure gating predicate for the edge-arc neon flow infinite animation:
 * ticks ONLY when the edge arc glow is actively engaged, visible, on Liquid Glass (`glassEnabled`),
 * motion is not reduced, and foreground decorative motion is permitted — NEVER while idle in chat.
 */
internal fun shouldRunEdgeNeonFlow(
    active: Boolean,
    visible: Boolean = true,
    glassEnabled: Boolean = true,
    reduceMotion: Boolean = false,
    foregroundDecorativeMotionAllowed: Boolean = true,
): Boolean = active && visible && glassEnabled && !reduceMotion && foregroundDecorativeMotionAllowed

@Composable
internal fun rememberEdgeNeonFlowPhase(
    enabled: Boolean,
    visible: Boolean = true,
    glassEnabled: Boolean = true,
): Float {
    val reduceMotion = LocalReduceMotion.current
    if (
        !shouldRunEdgeNeonFlow(
            active = enabled,
            visible = visible,
            glassEnabled = glassEnabled,
            reduceMotion = reduceMotion,
            foregroundDecorativeMotionAllowed = true,
        )
    ) {
        return EDGE_NEON_STATIC_PHASE
    }
    if (
        !shouldRunEdgeNeonFlow(
            active = enabled,
            visible = visible,
            glassEnabled = glassEnabled,
            reduceMotion = reduceMotion,
            foregroundDecorativeMotionAllowed = canRunDecorativeMotionInForeground(),
        )
    ) {
        return EDGE_NEON_STATIC_PHASE
    }
    val transition = rememberInfiniteTransition(label = "edgeNeonIridescence")
    val raw by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = EDGE_NEON_FLOW_DURATION_MS, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "edgeNeonFlowPhase",
    )
    return resolveEdgeNeonFlowPhase(raw, reduceMotion = false)
}
