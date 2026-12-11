@file:JvmName("EdgeArcDockKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.skin.glass.GlassMaterialSource
import com.lumi.agentpocket.skin.paper.PaperMaterialSource
import com.lumi.agentpocket.skin.glass.resolveGlassUiSkinTokens

internal const val EDGE_ARC_ACTIVE_RIM_WIDTH_DP = 0.85f
internal const val EDGE_ARC_ACTIVE_RIM_DAY_ALPHA = 0.56f
internal const val EDGE_ARC_ACTIVE_RIM_NIGHT_ALPHA = 0.44f

internal data class EdgeArcGlassSpec(
    val tier: GlassMaterialTier,
    val surfaceCore: Color,
    val elevationDp: Float,
    val activeFill: Color,
    val activeInk: Color,
    val activeBorderWidthDp: Float = EDGE_ARC_ACTIVE_RIM_WIDTH_DP,
    val activeBorderColor: Color = Color.White.copy(alpha = EDGE_ARC_ACTIVE_RIM_DAY_ALPHA),
)

/**
 * Authoritative neutral Liquid Glass material binding for the P14 Pull-to-Hub pill and quick capture card.
 * Shares [GlassMaterialTier.FLOATING_GEM] neutral pearlescent day / smoked obsidian night core glaze.
 * Pure function (zero [GlassProbe] hits).
 */
internal fun resolveEdgeArcGlassTier(): GlassMaterialTier = GlassMaterialTier.FLOATING_GEM

internal fun resolveEdgeArcGlassCore(night: Boolean, palette: String): Color =
    if (night) {
        Color(0xFF070C17).copy(alpha = 0.82f)
    } else {
        Color.White.copy(alpha = 0.78f)
    }

internal fun resolveEdgeArcGlassSpec(night: Boolean, palette: String): EdgeArcGlassSpec {
    val accent = GlassMaterialSource.resolve(night = night, palette = palette).accent
    val activeFill = accent.copy(alpha = if (night) 0.90f else 0.92f)
    val activeInk = sidebarReadableColor(Color.White, sidebarContrastSurface(activeFill, night))
    return EdgeArcGlassSpec(
        tier = resolveEdgeArcGlassTier(),
        surfaceCore = resolveEdgeArcGlassCore(night = night, palette = palette),
        elevationDp = if (night) 6f else 5f,
        activeFill = activeFill,
        activeInk = activeInk,
        activeBorderWidthDp = EDGE_ARC_ACTIVE_RIM_WIDTH_DP,
        activeBorderColor = Color.White.copy(
            alpha = if (night) EDGE_ARC_ACTIVE_RIM_NIGHT_ALPHA else EDGE_ARC_ACTIVE_RIM_DAY_ALPHA,
        ),
    )
}

internal const val EDGE_HANDLE_GOAL_BEACON_SIZE_DP = 5.5f
internal const val EDGE_HANDLE_GOAL_BEACON_TOP_OFFSET_DP = 6.5f
internal const val EDGE_HANDLE_DRAFT_BEAD_BOTTOM_OFFSET_DP = 7.0f

internal data class EdgeHandleVisualSpec(
    val glassTier: GlassMaterialTier?,
    val surfaceCore: Color,
    val borderColor: Color,
    val borderHighlightColor: Color,
    val coreBarColor: Color,
    val cornerRadiusDp: Float,
    val elevationDp: Float,
    val goalModeActive: Boolean = false,
    val goalBeaconColor: Color = Color.Transparent,
    val goalBeaconRingColor: Color = Color.Transparent,
    val goalBeaconHaloColor: Color? = null,
)

internal fun edgeHandleEarShape(
    left: Boolean,
    cornerRadius: Dp = EDGE_HANDLE_VISUAL_WIDTH_DP.dp,
): AbsoluteRoundedCornerShape =
    if (left) {
        AbsoluteRoundedCornerShape(topRight = cornerRadius, bottomRight = cornerRadius)
    } else {
        AbsoluteRoundedCornerShape(topLeft = cornerRadius, bottomLeft = cornerRadius)
    }

/**
 * Pure visual token resolver for the `7.5.dp x 54.dp` flush-edge ear handle.
 * - Liquid Glass shares the neutral [GlassMaterialTier.FLOATING_GEM] crystal base; when
 *   [goalModeActive] is true, shifts the core filament toward warm amber-gold with a crisp
 *   upper-crown concentric target beacon.
 * - Paper Journal uses warm kraft bookmark stock with a delicate seal center line and strictly
 *   0 [GlassProbe] hits; when [goalModeActive] is true, shifts to a vermilion seal filament and
 *   crisp seal target mark with zero neon glow.
 */
internal fun resolveEdgeHandleVisualSpec(
    night: Boolean,
    palette: String,
    paper: Boolean,
    active: Boolean = false,
    goalModeActive: Boolean = false,
): EdgeHandleVisualSpec {
    if (paper) {
        val stock = PaperMaterialSource.resolve(night)
        val stamp = stock.stamp(palette)
        val seal = stock.vermilion
        val noteBg = stock.note
        val edge = when {
            goalModeActive -> if (active) seal else seal.copy(alpha = if (night) 0.78f else 0.72f)
            active -> stamp
            else -> stock.noteEdge
        }
        val topBevel = if (night) Color(0xFFFFF6E5).copy(alpha = 0.14f) else Color(0xFFFFFDF8).copy(alpha = 0.78f)
        val centerLine = if (goalModeActive) {
            seal.copy(alpha = if (active) 0.98f else if (night) 0.92f else 0.88f)
        } else {
            stamp.copy(alpha = if (active) 0.96f else if (night) 0.88f else 0.84f)
        }
        return EdgeHandleVisualSpec(
            glassTier = null,
            surfaceCore = noteBg,
            borderColor = edge,
            borderHighlightColor = topBevel,
            coreBarColor = centerLine,
            cornerRadiusDp = 6f,
            elevationDp = 0f,
            goalModeActive = goalModeActive,
            goalBeaconColor = Color.Transparent,
            goalBeaconRingColor = Color.Transparent,
            goalBeaconHaloColor = null,
        )
    }

    val glassTokens = resolveGlassUiSkinTokens(night = night, palette = palette)
    val accent = glassTokens.colors.accent
    val inkMain = glassTokens.colors.inkPrimary
    val goalAmber = if (night) Color(0xFFFFC46B) else Color(0xFFE88B2B)
    val baseGlassCore = resolveEdgeArcGlassCore(night = night, palette = palette)
    val resolvedCore = when {
        active -> lerp(baseGlassCore, if (goalModeActive) goalAmber else accent, if (night) 0.28f else 0.22f)
            .copy(alpha = if (night) 0.88f else 0.86f)
        goalModeActive -> lerp(baseGlassCore, goalAmber, if (night) 0.10f else 0.07f)
            .copy(alpha = baseGlassCore.alpha)
        else -> baseGlassCore
    }
    val pearlescentBorder = if (night) {
        lerp(Color.White, if (goalModeActive) goalAmber else accent, 0.24f).copy(alpha = if (active) 0.78f else 0.58f)
    } else {
        Color.White.copy(alpha = if (active) 0.98f else 0.94f)
    }
    val outerEdgeHint = when {
        goalModeActive -> goalAmber.copy(alpha = if (active) 0.56f else if (night) 0.36f else 0.28f)
        night -> accent.copy(alpha = if (active) 0.46f else 0.28f)
        else -> inkMain.copy(alpha = if (active) 0.24f else 0.16f)
    }
    val coreBar = when {
        goalModeActive -> goalAmber.copy(alpha = if (active) 0.98f else if (night) 0.92f else 0.88f)
        night -> lerp(accent, Color.White, 0.34f).copy(alpha = if (active) 0.96f else 0.84f)
        else -> accent.copy(alpha = if (active) 0.94f else 0.78f)
    }
    return EdgeHandleVisualSpec(
        glassTier = resolveEdgeArcGlassTier(),
        surfaceCore = resolvedCore,
        borderColor = outerEdgeHint,
        borderHighlightColor = pearlescentBorder,
        coreBarColor = coreBar,
        cornerRadiusDp = EDGE_HANDLE_VISUAL_WIDTH_DP,
        elevationDp = if (night) 5f else 4f,
        goalModeActive = goalModeActive,
        goalBeaconColor = Color.Transparent,
        goalBeaconRingColor = Color.Transparent,
        goalBeaconHaloColor = null,
    )
}

internal data class EdgeHandleDraftBeadVisualSpec(
    val beadSizeDp: Float,
    val beadColor: Color,
    val haloColor: Color?,
    val haloRadiusDp: Float,
    val rimColor: Color,
)

/**
 * Pure visual spec for the `4.5.dp` pending-draft bead anchored at the bottom of the P14 edge handle
 * (spatially and chromatically separated from the top amber/vermilion Goal Mode target beacon):
 * - Liquid Glass renders a cool sky-blue bead with a soft radial halo.
 * - Paper Journal renders a botanical pine seal dot with a crisp paper rim and zero glass/halo.
 */
internal fun resolveEdgeHandleDraftBeadVisualSpec(
    night: Boolean,
    palette: String,
    paper: Boolean,
): EdgeHandleDraftBeadVisualSpec {
    if (paper) {
        val stock = PaperMaterialSource.resolve(night)
        return EdgeHandleDraftBeadVisualSpec(
            beadSizeDp = EDGE_HANDLE_DRAFT_BEAD_SIZE_DP,
            beadColor = stock.pine,
            haloColor = null,
            haloRadiusDp = 0f,
            rimColor = stock.note,
        )
    }
    val skyBlue = if (night) Color(0xFF7CC4FA) else Color(0xFF2B8CEE)
    val halo = skyBlue.copy(alpha = if (night) 0.42f else 0.30f)
    val rim = if (night) Color(0xFFE0F2FE).copy(alpha = 0.78f) else Color.White.copy(alpha = 0.92f)
    return EdgeHandleDraftBeadVisualSpec(
        beadSizeDp = EDGE_HANDLE_DRAFT_BEAD_SIZE_DP,
        beadColor = skyBlue,
        haloColor = halo,
        haloRadiusDp = 6.0f,
        rimColor = rim,
    )
}
