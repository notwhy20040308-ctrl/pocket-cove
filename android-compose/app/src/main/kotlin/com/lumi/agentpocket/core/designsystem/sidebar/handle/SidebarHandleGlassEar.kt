package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp

internal fun buildLiquidGlassNeonRimBrush(
    goalModeActive: Boolean,
    neonSpec: EdgeNeonSpectrumSpec,
    active: Boolean,
    night: Boolean,
): Brush? {
    if (goalModeActive || !neonSpec.enabled) return null
    val neonRimAlpha = if (active) (if (night) 0.86f else 0.72f) else (if (night) 0.48f else 0.34f)
    return Brush.verticalGradient(
        0.00f to neonSpec.primaryColor.copy(alpha = neonRimAlpha),
        0.50f to neonSpec.secondaryColor.copy(alpha = neonRimAlpha),
        1.00f to neonSpec.tertiaryColor.copy(alpha = neonRimAlpha),
    )
}

internal fun buildLiquidGlassCoreRibbonBrush(
    spec: EdgeHandleVisualSpec,
    neonSpec: EdgeNeonSpectrumSpec,
    goalModeActive: Boolean,
    active: Boolean,
    night: Boolean,
): Brush {
    if (goalModeActive) {
        val amber = spec.coreBarColor.copy(alpha = (spec.coreBarColor.alpha * 0.92f).coerceIn(0.62f, 1f))
        val crest = lerp(spec.coreBarColor, Color.White, if (night) 0.28f else 0.18f)
            .copy(alpha = 0.828f)
        return Brush.verticalGradient(
            0.00f to crest,
            0.40f to amber,
            1.00f to amber,
        )
    }
    return if (neonSpec.enabled) {
        val coreAlpha = if (active) 0.98f else if (night) 0.90f else 0.86f
        Brush.verticalGradient(
            0.00f to neonSpec.primaryColor.copy(alpha = coreAlpha),
            0.50f to neonSpec.secondaryColor.copy(alpha = coreAlpha),
            1.00f to neonSpec.tertiaryColor.copy(alpha = coreAlpha),
        )
    } else {
        Brush.verticalGradient(listOf(spec.coreBarColor, spec.coreBarColor))
    }
}

@Composable
internal fun LiquidGlassEdgeHandleEarBody(
    params: EdgeHandleEarParams,
    spec: EdgeHandleVisualSpec,
    neonSpec: EdgeNeonSpectrumSpec,
    neonRimBrush: Brush?,
    coreRibbonBrush: Brush,
) {
    val left = params.left
    val width = params.width
    val height = params.height
    val coreHeight = params.coreHeight
    val active = params.active
    val hasPendingDraft = params.hasPendingDraft
    val goalModeActive = params.goalModeActive
    val hasActiveScheduledTasks = params.hasActiveScheduledTasks
    val night = params.night
    val palette = params.palette
    val beadSpec = remember(night, palette) {
        resolveEdgeHandleDraftBeadVisualSpec(night = night, palette = palette, paper = false)
    }
    val scheduledVisual = remember(night) {
        resolveScheduledTasksVisualSpec(paper = false, night = night)
    }
    val earShape = remember(left, spec.cornerRadiusDp) {
        edgeHandleEarShape(left = left, cornerRadius = spec.cornerRadiusDp.dp)
    }
    val goalPerimeterSpec = remember(night) {
        resolveEdgeHandleGoalPerimeterSpec(paper = false, night = night)
    }
    val backdrop = LocalContentBackdrop.current ?: LocalBgBackdrop.current
    Box(
        modifier = Modifier
            .size(width, height)
            .drawBehind {
                // P-1YR: Soft contour-hugging warm amber aura around the handle while Goal is active
                if (goalModeActive && !active && goalPerimeterSpec.outerAmbientGlowColor.alpha > 0f) {
                    val glowBreath = 0.92f
                    val glowCenter = Offset(
                        x = if (left) size.width * 0.22f else size.width * 0.78f,
                        y = size.height * 0.5f,
                    )
                    val glowRadius = size.height * 0.52f
                    val baseGlow = goalPerimeterSpec.outerAmbientGlowColor
                    drawCircle(
                        brush = Brush.radialGradient(
                            0.00f to baseGlow.copy(alpha = baseGlow.alpha * glowBreath),
                            0.42f to baseGlow.copy(alpha = baseGlow.alpha * 0.40f * glowBreath),
                            0.75f to baseGlow.copy(alpha = baseGlow.alpha * 0.10f * glowBreath),
                            1.00f to Color.Transparent,
                            center = glowCenter,
                            radius = glowRadius,
                        ),
                        radius = glowRadius,
                        center = glowCenter,
                    )
                }
                // Soft flowing neon scatter aura around the handle ear when pressing / active / repositioning
                if (active && neonSpec.enabled) {
                    val glowCenter = Offset(
                        x = if (left) 0f else size.width,
                        y = size.height * 0.5f,
                    )
                    val glowRadius = size.height * 0.78f
                    drawCircle(
                        brush = Brush.radialGradient(
                            0.00f to neonSpec.primaryColor.copy(alpha = neonSpec.glowAlpha * 0.62f),
                            0.48f to neonSpec.secondaryColor.copy(alpha = neonSpec.glowAlpha * 0.30f),
                            1.00f to Color.Transparent,
                            center = glowCenter,
                            radius = glowRadius,
                        ),
                        radius = glowRadius,
                        center = glowCenter,
                    )
                }
            }
            .drawWithCache {
                val crownX = if (left) size.width - 0.5.dp.toPx() else 0.5.dp.toPx()
                val beadCenter = Offset(
                    x = crownX,
                    y = (size.height - EDGE_HANDLE_DRAFT_BEAD_BOTTOM_OFFSET_DP.dp.toPx())
                        .coerceAtLeast(14.dp.toPx()),
                )
                val beadRadius = (beadSpec.beadSizeDp / 2f).dp.toPx()
                val haloRadius = beadSpec.haloRadiusDp.dp.toPx()
                val haloBrush = beadSpec.haloColor?.let { halo ->
                    Brush.radialGradient(
                        0.0f to halo,
                        0.55f to halo.copy(alpha = halo.alpha * 0.42f),
                        1.0f to Color.Transparent,
                        center = beadCenter,
                        radius = haloRadius.coerceAtLeast(1f),
                    )
                }
                val rimStroke = Stroke(width = 0.85.dp.toPx())
                val schedCenter = Offset(
                    x = crownX,
                    y = 7.dp.toPx().coerceAtMost(size.height * 0.24f),
                )
                val schedRadius = 2.0.dp.toPx()
                val schedHaloRadius = 5.2.dp.toPx()
                val schedHaloBrush = Brush.radialGradient(
                    0.0f to scheduledVisual.accent.copy(alpha = if (night) 0.56f else 0.42f),
                    0.55f to scheduledVisual.accent.copy(alpha = if (night) 0.20f else 0.14f),
                    1.0f to Color.Transparent,
                    center = schedCenter,
                    radius = schedHaloRadius,
                )
                onDrawWithContent {
                    drawContent()
                    if (hasActiveScheduledTasks) {
                        // Cool teal cadence bead anchored at the top crown, visually orthogonal to amber center Goal ribbon
                        drawCircle(brush = schedHaloBrush, radius = schedHaloRadius, center = schedCenter)
                        drawCircle(color = scheduledVisual.accent, radius = schedRadius, center = schedCenter)
                        drawCircle(color = beadSpec.rimColor, radius = schedRadius, center = schedCenter, style = rimStroke)
                    }
                    if (hasPendingDraft) {
                        haloBrush?.let {
                            drawCircle(brush = it, radius = haloRadius, center = beadCenter)
                        }
                        drawCircle(color = beadSpec.beadColor, radius = beadRadius, center = beadCenter)
                        drawCircle(color = beadSpec.rimColor, radius = beadRadius, center = beadCenter, style = rimStroke)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassTier(
                    tier = spec.glassTier ?: resolveEdgeArcGlassTier(),
                    shape = earShape,
                    night = night,
                    palette = palette,
                    backdrop = backdrop,
                    active = active,
                    surfaceCore = spec.surfaceCore,
                    elevation = spec.elevationDp.dp,
                )
                .drawWithCache {
                    val outline = earShape.createOutline(size, layoutDirection, this)
                    val outerStroke = Stroke(width = 1.35.dp.toPx())
                    val pearlBrush = Brush.verticalGradient(
                        0.00f to spec.borderHighlightColor,
                        0.50f to spec.borderHighlightColor.copy(alpha = spec.borderHighlightColor.alpha * 0.80f),
                        1.00f to spec.borderHighlightColor.copy(alpha = spec.borderHighlightColor.alpha * 0.90f),
                    )
                    val pearlStroke = Stroke(width = 0.85.dp.toPx())
                    onDrawWithContent {
                        drawContent()
                        if (goalModeActive) {
                            drawOutline(outline = outline, color = goalPerimeterSpec.staticBorderColor, style = outerStroke)
                        } else if (neonRimBrush != null) {
                            drawOutline(outline = outline, brush = neonRimBrush, style = outerStroke)
                        } else {
                            drawOutline(outline = outline, color = spec.borderColor, style = outerStroke)
                        }
                        drawOutline(outline = outline, brush = pearlBrush, style = pearlStroke)
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(EDGE_HANDLE_CORE_WIDTH_DP.dp, coreHeight)
                    .clip(RoundedCornerShape(1.dp))
                    .background(coreRibbonBrush)
            )
        }
    }
}
