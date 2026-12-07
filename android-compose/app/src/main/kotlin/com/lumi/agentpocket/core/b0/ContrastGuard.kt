package com.lumi.agentpocket

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

internal val LocalAmbientPulse = compositionLocalOf {
    AmbientPulseSignal(phase = B0PulsePhase.IDLE)
}

internal fun projectAmbientPulse(
    chatStatus: String,
    activeToolCount: Int,
    queuedCount: Int,
    charsPerSec: Double = 0.0
): AmbientPulseSignal {
    val phase = when (chatStatus.lowercase()) {
        "error", "failed" -> B0PulsePhase.ERROR
        "streaming" -> B0PulsePhase.STREAMING
        "running" -> if (activeToolCount > 0) B0PulsePhase.TOOL_RUNNING else B0PulsePhase.THINKING
        "waiting", "queued" -> B0PulsePhase.WAITING_INPUT
        "completed" -> B0PulsePhase.COMPLETED
        else -> B0PulsePhase.IDLE
    }
    val bucket = when {
        phase != B0PulsePhase.STREAMING -> 0
        charsPerSec >= 120.0 -> 3
        charsPerSec >= 40.0 -> 2
        charsPerSec > 0.5 -> 1
        else -> 1
    }
    return AmbientPulseSignal(
        phase = phase,
        rateBucket = bucket,
        activeTools = activeToolCount.coerceAtLeast(0),
        queuedCount = queuedCount.coerceAtLeast(0)
    )
}

/**
 * WCAG 2.1 contrast guard and B0 surface resolver.
 * Guarantees panel foreground ink stays readable (>= 4.5:1) regardless of theme overrides.
 */
internal object ContrastGuard {
    const val MIN_BODY_RATIO: Double = 4.5

    fun relativeLuminance(argb: Int): Double {
        fun channel(v: Int): Double {
            val s = (v and 0xFF) / 255.0
            return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        val r = channel(argb ushr 16)
        val g = channel(argb ushr 8)
        val b = channel(argb)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    fun contrastRatio(fgArgb: Int, bgArgb: Int): Double {
        val l1 = relativeLuminance(fgArgb)
        val l2 = relativeLuminance(bgArgb)
        val hi = max(l1, l2)
        val lo = min(l1, l2)
        return (hi + 0.05) / (lo + 0.05)
    }

    fun ensureReadableInk(
        preferredArgb: Int,
        backgroundArgb: Int,
        minRatio: Double = MIN_BODY_RATIO,
        fallbackLightArgb: Int = 0xFFF4F7FC.toInt(),
        fallbackDarkArgb: Int = 0xFF141923.toInt()
    ): Int {
        if (contrastRatio(preferredArgb, backgroundArgb) >= minRatio) {
            return preferredArgb
        }
        val lightRatio = contrastRatio(fallbackLightArgb, backgroundArgb)
        val darkRatio = contrastRatio(fallbackDarkArgb, backgroundArgb)
        return if (lightRatio >= darkRatio) fallbackLightArgb else fallbackDarkArgb
    }

    /** A translucent label can sit on a photo, code panel or moving canvas. Check both luminance limits. */
    fun badgeInk(preferred: Color, fill: Color, night: Boolean): Color {
        fun legible(ink: Color): Boolean =
            worstSurfaceContrast(ink, listOf(fill)) >= 5.0

        val solid = preferred.copy(alpha = 1f)
        if (legible(solid)) return solid
        val primary = DreamColors.inkPrimary(night)
        val shaded = lerp(solid, primary, 0.66f)
        return if (legible(shaded)) shaded else primary
    }

    /** Checks the actual ink composite at both backdrop extremes for each fill or gradient stop. */
    fun worstSurfaceContrast(ink: Color, fills: List<Color>): Double = fills.minOf { fill ->
        minOf(
            contrastOnSurface(ink, fill.compositeOver(Color.Black)),
            contrastOnSurface(ink, fill.compositeOver(Color.White)),
        )
    }

    private fun contrastOnSurface(ink: Color, background: Color): Double =
        contrastRatio(ink.compositeOver(background).toArgb(), background.toArgb())

    fun surfaceInk(preferred: Color, primary: Color, fills: List<Color>, minRatio: Double): Color {
        if (worstSurfaceContrast(preferred, fills) >= minRatio) return preferred
        val shaded = lerp(preferred, primary, 0.66f)
        if (worstSurfaceContrast(shaded, fills) >= minRatio) return shaded
        if (worstSurfaceContrast(primary, fills) >= minRatio) return primary
        return listOf(Color.Black, Color.White).maxBy { worstSurfaceContrast(it, fills) }
    }

    fun resolveB0PanelSurface(
        baseSurface: Color,
        baseInk: Color,
        baseMuted: Color,
        baseAccent: Color,
        baseDivider: Color,
        paperMaterial: Boolean,
        night: Boolean,
        tokens: ThemeTokens?
    ): B0Surface {
        val overrides = if (night) tokens?.dark else tokens?.light
        val surfaceArgb = overrides?.surface ?: baseSurface.toArgb()
        val rawInkArgb = overrides?.ink ?: baseInk.toArgb()
        val rawMutedArgb = overrides?.muted ?: baseMuted.toArgb()
        val accentArgb = overrides?.accent ?: baseAccent.toArgb()
        val dividerArgb = overrides?.divider ?: baseDivider.toArgb()

        val safeInk = ensureReadableInk(rawInkArgb, surfaceArgb, MIN_BODY_RATIO)
        val safeMuted = ensureReadableInk(
            preferredArgb = rawMutedArgb,
            backgroundArgb = surfaceArgb,
            minRatio = MIN_BODY_RATIO,
            fallbackLightArgb = 0xFFD2DCEB.toInt(),
            fallbackDarkArgb = 0xFF3E4A5E.toInt()
        )
        val materialId = if (paperMaterial) "paper" else "glass"
        return B0Surface(
            backgroundArgb = surfaceArgb,
            inkArgb = safeInk,
            mutedInkArgb = safeMuted,
            accentArgb = accentArgb,
            borderArgb = dividerArgb,
            materialId = materialId
        )
    }
}
