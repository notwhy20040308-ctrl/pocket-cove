@file:JvmName("EdgeArcDockKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.skin.glass.GlassMaterialSource
import com.lumi.agentpocket.skin.paper.PaperMaterialSource

// Spatial Stage Takeover & Continuous Optics constants
internal const val EDGE_ARC_STAGE_SCALE_MIN = 0.972f
internal const val EDGE_ARC_STAGE_BLUR_MAX_DP = 5.5f
internal const val EDGE_ARC_STAGE_BLUR_MIN_PROGRESS = 0.01f
internal const val EDGE_ARC_STAGE_SCRIM_DAY_ALPHA = 0.24f
internal const val EDGE_ARC_STAGE_SCRIM_NIGHT_ALPHA = 0.48f
internal const val EDGE_ARC_STAGE_NEAR_EDGE_DAY_ALPHA = 0.04f
internal const val EDGE_ARC_STAGE_NEAR_EDGE_NIGHT_ALPHA = 0.10f
internal const val EDGE_ARC_EXIT_DURATION_MS = 160
internal const val EDGE_ARC_TRIGGER_FLASH_SCALE = 1.18f
internal const val EDGE_ARC_SAFE_MARGIN_DP = 10f

internal const val EDGE_CAUSTIC_BAR_MIN_HEIGHT_DP = 64f
internal const val EDGE_CAUSTIC_BAR_MAX_HEIGHT_DP = 116f
internal const val EDGE_CAUSTIC_BAR_MIN_WIDTH_DP = 3f
internal const val EDGE_CAUSTIC_BAR_MAX_WIDTH_DP = 5f
internal const val EDGE_CAUSTIC_WASH_VERTICAL_RADIUS_DP = 105f
internal const val EDGE_CAUSTIC_WASH_HORIZONTAL_RADIUS_DP = 72f
internal const val EDGE_REPOSITION_TRACK_WIDTH_DP = 2f
internal const val EDGE_REPOSITION_TRACK_ALPHA = 0.22f

internal data class EdgeArcStageVisualSpec(
    val contentScale: Float,
    val contentBlurDp: Float,
    val shouldMountBlur: Boolean,
    val scrimBaseColor: Color,
    val farScrimAlpha: Float,
    val nearScrimAlpha: Float,
    val exitDurationMs: Int = EDGE_ARC_EXIT_DURATION_MS,
)

/**
 * Pure spatial stage-takeover visual resolver:
 * - Smoothly recedes chat content to `0.972f` depth scale and `0..5.5dp` progressive blur (mounted only
 *   when `progress > 0.01f` on Android 12+ so resting state has zero GPU overhead).
 * - Asymmetric edge spotlight scrim dims far-side bubbles to `0.24f` (day) / `0.48f` (night) while
 *   keeping the touched edge airy and luminous (`0.04f` day / `0.10f` night).
 * - Strictly zero [GlassProbe] hits in both Liquid Glass and Paper Journal paths.
 */
internal fun resolveEdgeArcStageVisualSpec(
    night: Boolean,
    paper: Boolean,
    progress: Float,
    reduceMotion: Boolean = false,
): EdgeArcStageVisualSpec {
    val p = progress.coerceIn(0f, 1f)
    val farMax = if (night) EDGE_ARC_STAGE_SCRIM_NIGHT_ALPHA else EDGE_ARC_STAGE_SCRIM_DAY_ALPHA
    val nearMax = if (night) EDGE_ARC_STAGE_NEAR_EDGE_NIGHT_ALPHA else EDGE_ARC_STAGE_NEAR_EDGE_DAY_ALPHA
    val scrimColor = if (paper) Color(0xFF14110E) else Color(0xFF050812)
    return EdgeArcStageVisualSpec(
        contentScale = if (reduceMotion) 1f else 1f - (1f - EDGE_ARC_STAGE_SCALE_MIN) * p,
        contentBlurDp = if (reduceMotion) 0f else EDGE_ARC_STAGE_BLUR_MAX_DP * p,
        shouldMountBlur = !reduceMotion && p > EDGE_ARC_STAGE_BLUR_MIN_PROGRESS,
        scrimBaseColor = scrimColor,
        farScrimAlpha = farMax * p,
        nearScrimAlpha = nearMax * p,
        exitDurationMs = if (reduceMotion) 80 else EDGE_ARC_EXIT_DURATION_MS,
    )
}

/**
 * Applies smooth depth recession (`1.0f -> 0.972f`) and Android 12+ progressive backdrop defocus (`0 -> 5.5dp`)
 * to the underlying chat content layer during P14 Pull-to-Hub engagement.
 * A single chat layer retains its display list across release. At rest it has an identity
 * transform and no offscreen blur; reduced-motion users need no layer at all.
 */
internal fun Modifier.edgeArcStageBackdrop(
    stage: State<EdgeArcStage>,
    reduceMotion: Boolean = false,
): Modifier {
    if (reduceMotion) return this
    return composed {
        val phase = stage.value
        val progress = animateFloatAsState(
            targetValue = if (phase == EdgeArcStage.ENGAGED) 1f else 0f,
            animationSpec = if (phase == EdgeArcStage.PANEL_HANDOFF) snap() else spring(dampingRatio = 0.82f, stiffness = 420f),
            label = "edgeArcBackdrop",
        )
        val density = LocalDensity.current
        val effects = remember(density) {
            if (Build.VERSION.SDK_INT >= 31) {
                // Half-dp steps reuse each effect as the spring settles.
                Array((EDGE_ARC_STAGE_BLUR_MAX_DP * 2).roundToInt() + 1) { step ->
                    if (step == 0) null else with(density) {
                        val radius = (step / 2f).dp.toPx()
                        BlurEffect(radius, radius, TileMode.Decal)
                    }
                }
            } else null
        }
        graphicsLayer {
            // Read the gesture state in the layer itself: the very first release frame
            // is sharp even if the animation coroutine hasn't consumed its target yet.
            val p = if (stage.value == EdgeArcStage.PANEL_HANDOFF) 0f else progress.value.coerceIn(0f, 1f)
            scaleX = 1f - (1f - EDGE_ARC_STAGE_SCALE_MIN) * p
            scaleY = scaleX
            renderEffect = effects?.let { it[(p * it.lastIndex).roundToInt()] }
        }
    }
}

internal data class EdgeCausticStageVisualSpec(
    val causticTopColor: Color,
    val causticMidColor: Color,
    val causticBottomColor: Color,
    val causticCoreColor: Color,
    val washInnerColor: Color,
    val washMidColor: Color,
    val washOuterColor: Color,
    val bounceGlowInnerColor: Color,
    val bounceGlowOuterColor: Color,
    val causticMinHeightDp: Float = EDGE_CAUSTIC_BAR_MIN_HEIGHT_DP,
    val causticMaxHeightDp: Float = EDGE_CAUSTIC_BAR_MAX_HEIGHT_DP,
    val causticMinWidthDp: Float = EDGE_CAUSTIC_BAR_MIN_WIDTH_DP,
    val causticMaxWidthDp: Float = EDGE_CAUSTIC_BAR_MAX_WIDTH_DP,
    val washVerticalRadiusDp: Float = EDGE_CAUSTIC_WASH_VERTICAL_RADIUS_DP,
    val washHorizontalRadiusDp: Float = EDGE_CAUSTIC_WASH_HORIZONTAL_RADIUS_DP,
)

/**
 * Pure optical token resolver for the continuous Edge Caustic Bar + Elliptical Soft Wash:
 * - Liquid Glass: prismatic dispersion vertical caustic bar casting a `105dp x 72dp` soft diffusion wash.
 * - Paper Journal: warm xuan-paper & seal-pigment vertical ink wash with strictly zero [GlassProbe] hits.
 */
internal fun resolveEdgeCausticStageVisualSpec(
    night: Boolean,
    palette: String,
    paper: Boolean,
): EdgeCausticStageVisualSpec {
    if (paper) {
        val stock = PaperMaterialSource.resolve(night)
        val stamp = stock.stamp(palette)
        val note = stock.note
        val onSeal = stock.onSeal
        val warmInk = lerp(stamp, note, 0.34f)
        return EdgeCausticStageVisualSpec(
            causticTopColor = stamp.copy(alpha = if (night) 0.78f else 0.72f),
            causticMidColor = lerp(stamp, onSeal, 0.28f).copy(alpha = if (night) 0.92f else 0.86f),
            causticBottomColor = warmInk.copy(alpha = if (night) 0.72f else 0.66f),
            causticCoreColor = onSeal.copy(alpha = if (night) 0.56f else 0.48f),
            washInnerColor = lerp(note, stamp, 0.26f).copy(alpha = if (night) 0.34f else 0.36f),
            washMidColor = stamp.copy(alpha = if (night) 0.18f else 0.14f),
            washOuterColor = stamp.copy(alpha = if (night) 0.06f else 0.04f),
            bounceGlowInnerColor = stamp.copy(alpha = if (night) 0.32f else 0.26f),
            bounceGlowOuterColor = stamp.copy(alpha = if (night) 0.08f else 0.06f),
        )
    }
    val accent = GlassMaterialSource.resolve(night = night, palette = palette).accent
    val harmonicShift = when (palette) {
        "mint" -> Color(0xFF6DD5FA)
        "sky" -> Color(0xFF22D3EE)
        "cream" -> Color(0xFFF6C48B)
        else -> lerp(accent, Color(0xFF7DD3FC), 0.45f)
    }
    return EdgeCausticStageVisualSpec(
        causticTopColor = lerp(accent, Color.White, if (night) 0.22f else 0.14f).copy(alpha = if (night) 0.94f else 0.90f),
        causticMidColor = if (night) {
            lerp(Color.White, accent, 0.18f).copy(alpha = 0.96f)
        } else {
            Color.White.copy(alpha = 0.98f)
        },
        causticBottomColor = lerp(harmonicShift, accent, 0.35f).copy(alpha = if (night) 0.88f else 0.84f),
        causticCoreColor = Color.White.copy(alpha = if (night) 0.92f else 0.96f),
        washInnerColor = if (night) {
            lerp(Color.White, accent, 0.28f).copy(alpha = 0.34f)
        } else {
            lerp(Color.White, accent, 0.14f).copy(alpha = 0.46f)
        },
        washMidColor = if (night) {
            lerp(accent, harmonicShift, 0.30f).copy(alpha = 0.22f)
        } else {
            accent.copy(alpha = 0.18f)
        },
        washOuterColor = harmonicShift.copy(alpha = if (night) 0.07f else 0.05f),
        bounceGlowInnerColor = accent.copy(alpha = if (night) 0.42f else 0.34f),
        bounceGlowOuterColor = harmonicShift.copy(alpha = if (night) 0.12f else 0.09f),
    )
}

internal data class EdgeRepositionTrackVisualSpec(
    val trackColor: Color,
    val endpointDotColor: Color,
    val dropGlowColor: Color,
    val activeSegmentColor: Color,
    val trackWidthDp: Float = EDGE_REPOSITION_TRACK_WIDTH_DP,
)

/**
 * Pure visual token resolver for the flush-edge vertical height-slide track filament & drop glow.
 * Strictly zero [GlassProbe] hits in both Liquid Glass and Paper Journal paths.
 */
internal fun resolveEdgeRepositionTrackVisualSpec(
    night: Boolean,
    palette: String,
    paper: Boolean,
): EdgeRepositionTrackVisualSpec {
    if (paper) {
        val stamp = PaperMaterialSource.resolve(night).stamp(palette)
        return EdgeRepositionTrackVisualSpec(
            trackColor = stamp.copy(alpha = EDGE_REPOSITION_TRACK_ALPHA),
            endpointDotColor = stamp.copy(alpha = 0.32f),
            dropGlowColor = stamp.copy(alpha = if (night) 0.28f else 0.22f),
            activeSegmentColor = stamp.copy(alpha = if (night) 0.74f else 0.68f),
        )
    }
    val accent = GlassMaterialSource.resolve(night = night, palette = palette).accent
    val railTint = if (night) lerp(accent, Color.White, 0.24f) else accent
    return EdgeRepositionTrackVisualSpec(
        trackColor = railTint.copy(alpha = EDGE_REPOSITION_TRACK_ALPHA),
        endpointDotColor = railTint.copy(alpha = 0.34f),
        dropGlowColor = accent.copy(alpha = if (night) 0.34f else 0.26f),
        activeSegmentColor = if (night) {
            lerp(accent, Color.White, 0.30f).copy(alpha = 0.80f)
        } else {
            accent.copy(alpha = 0.76f)
        },
    )
}
