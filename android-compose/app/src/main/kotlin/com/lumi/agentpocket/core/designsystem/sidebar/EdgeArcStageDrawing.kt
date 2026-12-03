package com.lumi.agentpocket

import androidx.compose.foundation.layout.*
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot

internal fun DrawScope.drawStageScrim(
    stageVisual: EdgeArcStageVisualSpec,
    renderState: EdgeArcOverlayState,
) {
    val farColor = stageVisual.scrimBaseColor.copy(alpha = stageVisual.farScrimAlpha)
    val midColor = stageVisual.scrimBaseColor.copy(
        alpha = stageVisual.nearScrimAlpha + (stageVisual.farScrimAlpha - stageVisual.nearScrimAlpha) * 0.48f,
    )
    val nearColor = stageVisual.scrimBaseColor.copy(alpha = stageVisual.nearScrimAlpha)
    val scrimBrush = if (renderState.leftSide) {
        Brush.horizontalGradient(
            0.00f to nearColor,
            0.34f to midColor,
            0.76f to farColor,
            1.00f to farColor,
            startX = 0f,
            endX = size.width,
        )
    } else {
        Brush.horizontalGradient(
            0.00f to farColor,
            0.24f to farColor,
            0.66f to midColor,
            1.00f to nearColor,
            startX = 0f,
            endX = size.width,
        )
    }
    drawRect(brush = scrimBrush, size = size)
}

internal fun DrawScope.drawEdgeCaustic(
    renderState: EdgeArcOverlayState,
    pCharge: Float,
    currentExit: Float,
    safeTopPx: Float,
    safeBottomPx: Float,
    viewportWidthPx: Float,
    neonSpec: EdgeNeonSpectrumSpec,
    night: Boolean,
    causticSpec: EdgeCausticStageVisualSpec,
) {
    val opticsAlpha = (if (renderState.active) 1f else (0.50f + 0.45f * pCharge)) * currentExit
    val clampedAnchorY = renderState.anchorY.coerceIn(safeTopPx, safeBottomPx.coerceAtLeast(safeTopPx))
    val edgeX = if (renderState.leftSide) 0f else viewportWidthPx

    val topEdgeColor = if (neonSpec.enabled) {
        neonSpec.primaryColor.copy(alpha = if (night) 0.96f else 0.92f)
    } else {
        causticSpec.causticTopColor
    }
    val midEdgeColor = if (neonSpec.enabled) {
        lerp(Color.White, neonSpec.secondaryColor, if (night) 0.36f else 0.24f).copy(alpha = 0.98f)
    } else {
        causticSpec.causticMidColor
    }
    val botEdgeColor = if (neonSpec.enabled) {
        neonSpec.tertiaryColor.copy(alpha = if (night) 0.94f else 0.88f)
    } else {
        causticSpec.causticBottomColor
    }
    val washInner = if (neonSpec.enabled) {
        lerp(Color.White, neonSpec.primaryColor, if (night) 0.45f else 0.34f).copy(alpha = if (night) 0.40f else 0.46f)
    } else {
        causticSpec.washInnerColor
    }
    val washMid = if (neonSpec.enabled) {
        neonSpec.secondaryColor.copy(alpha = if (night) 0.26f else 0.20f)
    } else {
        causticSpec.washMidColor
    }
    val washOuter = if (neonSpec.enabled) {
        neonSpec.tertiaryColor.copy(alpha = if (night) 0.10f else 0.07f)
    } else {
        causticSpec.washOuterColor
    }

    // 2a. Vertically elongated Elliptical Soft Wash
    val washVertPx = (causticSpec.washVerticalRadiusDp * (0.68f + 0.32f * pCharge)).dp.toPx()
    val washHorizPx = (causticSpec.washHorizontalRadiusDp * (0.62f + 0.38f * pCharge)).dp.toPx()
    val washCenter = Offset(edgeX, clampedAnchorY)
    if (washVertPx > 1f && washHorizPx > 1f) {
        val scaleXRatio = (washHorizPx / washVertPx).coerceIn(0.35f, 1.2f)
        withTransform({
            scale(scaleX = scaleXRatio, scaleY = 1f, pivot = washCenter)
        }) {
            drawCircle(
                brush = Brush.radialGradient(
                    0.00f to washInner.copy(alpha = washInner.alpha * opticsAlpha),
                    0.32f to washMid.copy(alpha = washMid.alpha * opticsAlpha),
                    0.68f to washOuter.copy(alpha = washOuter.alpha * opticsAlpha),
                    1.00f to Color.Transparent,
                    center = washCenter,
                    radius = washVertPx,
                ),
                radius = washVertPx,
                center = washCenter,
            )
        }
    }

    // 2b. Prismatic / Flowing Neon Edge Caustic Bar flush to touched edge
    val barHeightPx = (
        causticSpec.causticMinHeightDp +
            (causticSpec.causticMaxHeightDp - causticSpec.causticMinHeightDp) * pCharge
        ).dp.toPx()
    val barWidthPx = (
        causticSpec.causticMinWidthDp +
            (causticSpec.causticMaxWidthDp - causticSpec.causticMinWidthDp) * pCharge
        ).dp.toPx()
    val barLeft = if (renderState.leftSide) 0.5.dp.toPx() else (viewportWidthPx - barWidthPx - 0.5.dp.toPx()).coerceAtLeast(0f)
    val barTop = clampedAnchorY - barHeightPx / 2f
    val bloomWidthPx = barWidthPx * 2.8f
    val bloomLeft = if (renderState.leftSide) 0f else (viewportWidthPx - bloomWidthPx).coerceAtLeast(0f)

    drawRoundRect(
        brush = Brush.verticalGradient(
            0.00f to Color.Transparent,
            0.18f to topEdgeColor.copy(alpha = topEdgeColor.alpha * 0.36f * opticsAlpha),
            0.50f to midEdgeColor.copy(alpha = midEdgeColor.alpha * 0.46f * opticsAlpha),
            0.82f to botEdgeColor.copy(alpha = botEdgeColor.alpha * 0.34f * opticsAlpha),
            1.00f to Color.Transparent,
            startY = barTop - 8.dp.toPx(),
            endY = barTop + barHeightPx + 8.dp.toPx(),
        ),
        topLeft = Offset(bloomLeft, barTop - 8.dp.toPx()),
        size = Size(bloomWidthPx, barHeightPx + 16.dp.toPx()),
        cornerRadius = CornerRadius(bloomWidthPx * 0.5f),
    )
    drawRoundRect(
        brush = Brush.verticalGradient(
            0.00f to Color.Transparent,
            0.16f to topEdgeColor.copy(alpha = topEdgeColor.alpha * opticsAlpha),
            0.50f to midEdgeColor.copy(alpha = midEdgeColor.alpha * opticsAlpha),
            0.84f to botEdgeColor.copy(alpha = botEdgeColor.alpha * opticsAlpha),
            1.00f to Color.Transparent,
            startY = barTop,
            endY = barTop + barHeightPx,
        ),
        topLeft = Offset(barLeft, barTop),
        size = Size(barWidthPx, barHeightPx),
        cornerRadius = CornerRadius(barWidthPx * 0.5f),
    )
    val coreWidthPx = (barWidthPx * 0.42f).coerceAtLeast(1.2.dp.toPx())
    val coreLeft = barLeft + (barWidthPx - coreWidthPx) * 0.5f
    val coreHeightPx = barHeightPx * 0.66f
    val coreTop = clampedAnchorY - coreHeightPx / 2f
    drawRoundRect(
        brush = Brush.verticalGradient(
            0.00f to Color.Transparent,
            0.25f to causticSpec.causticCoreColor.copy(alpha = causticSpec.causticCoreColor.alpha * opticsAlpha),
            0.75f to causticSpec.causticCoreColor.copy(alpha = causticSpec.causticCoreColor.alpha * opticsAlpha),
            1.00f to Color.Transparent,
            startY = coreTop,
            endY = coreTop + coreHeightPx,
        ),
        topLeft = Offset(coreLeft, coreTop),
        size = Size(coreWidthPx, coreHeightPx),
        cornerRadius = CornerRadius(coreWidthPx * 0.5f),
    )
}

internal fun DrawScope.drawArmedGlow(
    renderState: EdgeArcOverlayState,
    target: Offset,
    effectivePillAlpha: Float,
    pillLayout: EdgeHubPullPillLayout,
    neonSpec: EdgeNeonSpectrumSpec,
    causticSpec: EdgeCausticStageVisualSpec,
    viewportWidthPx: Float,
    safeTopPx: Float,
    safeBottomPx: Float,
) {
    val glowAlpha = effectivePillAlpha
    val baseRadiusPx = pillLayout.width * 0.78f
    val bounceInner = if (neonSpec.enabled) {
        neonSpec.primaryColor.copy(alpha = neonSpec.glowAlpha * 0.82f)
    } else {
        causticSpec.bounceGlowInnerColor
    }
    val bounceOuter = if (neonSpec.enabled) {
        neonSpec.secondaryColor.copy(alpha = neonSpec.glowAlpha * 0.34f)
    } else {
        causticSpec.bounceGlowOuterColor
    }

    if (neonSpec.enabled) {
        val edgeX = if (renderState.leftSide) 0f else viewportWidthPx
        val handleOrigin = Offset(edgeX, renderState.anchorY.coerceIn(safeTopPx, safeBottomPx.coerceAtLeast(safeTopPx)))
        val beamDx = target.x - handleOrigin.x
        val beamDy = target.y - handleOrigin.y
        val beamLen = hypot(beamDx.toDouble(), beamDy.toDouble()).toFloat()
        if (beamLen > 8f) {
            val beamMid = Offset(
                handleOrigin.x + beamDx * 0.52f,
                handleOrigin.y + beamDy * 0.52f,
            )
            val beamAngleDeg = (atan2(beamDy.toDouble(), beamDx.toDouble()) * 180.0 / PI).toFloat()
            val beamRadius = (beamLen * 0.62f).coerceAtLeast(48.dp.toPx())
            withTransform({
                rotate(degrees = beamAngleDeg, pivot = beamMid)
                scale(scaleX = 1.25f, scaleY = 0.42f, pivot = beamMid)
            }) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0.00f to neonSpec.primaryColor.copy(alpha = neonSpec.glowAlpha * 0.44f * glowAlpha),
                        0.45f to neonSpec.secondaryColor.copy(alpha = neonSpec.glowAlpha * 0.22f * glowAlpha),
                        0.78f to neonSpec.tertiaryColor.copy(alpha = neonSpec.glowAlpha * 0.08f * glowAlpha),
                        1.00f to Color.Transparent,
                        center = beamMid,
                        radius = beamRadius,
                    ),
                    radius = beamRadius,
                    center = beamMid,
                )
            }
        }
    }

    withTransform({
        scale(scaleX = 1.26f, scaleY = 0.76f, pivot = target)
    }) {
        drawCircle(
            brush = Brush.radialGradient(
                0.00f to bounceInner.copy(alpha = bounceInner.alpha * glowAlpha),
                0.46f to bounceOuter.copy(alpha = bounceOuter.alpha * glowAlpha),
                1.00f to Color.Transparent,
                center = target,
                radius = baseRadiusPx,
            ),
            radius = baseRadiusPx,
            center = target,
        )
    }
}

internal fun DrawScope.drawRepositionTrack(
    safeTopPx: Float,
    safeBottomPx: Float,
    renderState: EdgeArcOverlayState,
    trackSpec: EdgeRepositionTrackVisualSpec,
    viewportWidthPx: Float,
    neonSpec: EdgeNeonSpectrumSpec,
    night: Boolean,
    verticalTrackAlpha: Float,
) {
    val trackTop = safeTopPx
    val trackBottom = safeBottomPx.coerceAtLeast(safeTopPx + 1f)
    val dropY = renderState.anchorY.coerceIn(trackTop, trackBottom)
    val trackWidthPx = trackSpec.trackWidthDp.dp.toPx()
    val insetPx = 1.5.dp.toPx()
    val railLeft = if (renderState.leftSide) {
        insetPx
    } else {
        (viewportWidthPx - insetPx - trackWidthPx).coerceAtLeast(0f)
    }
    val trackCenterX = railLeft + trackWidthPx * 0.5f

    val activeRailPrimary = if (neonSpec.enabled) {
        neonSpec.primaryColor.copy(alpha = if (night) 0.90f else 0.82f)
    } else {
        trackSpec.activeSegmentColor
    }
    val activeRailSecondary = if (neonSpec.enabled) {
        neonSpec.secondaryColor.copy(alpha = if (night) 0.84f else 0.76f)
    } else {
        trackSpec.activeSegmentColor
    }
    val dropGlowBase = if (neonSpec.enabled) {
        neonSpec.primaryColor.copy(alpha = if (night) 0.44f else 0.34f)
    } else {
        trackSpec.dropGlowColor
    }

    drawRoundRect(
        brush = Brush.verticalGradient(
            0.00f to Color.Transparent,
            0.05f to trackSpec.trackColor.copy(alpha = trackSpec.trackColor.alpha * verticalTrackAlpha),
            0.95f to trackSpec.trackColor.copy(alpha = trackSpec.trackColor.alpha * verticalTrackAlpha),
            1.00f to Color.Transparent,
            startY = trackTop,
            endY = trackBottom,
        ),
        topLeft = Offset(railLeft, trackTop),
        size = Size(trackWidthPx, (trackBottom - trackTop).coerceAtLeast(1f)),
        cornerRadius = CornerRadius(trackWidthPx * 0.5f),
    )
    val dotRadiusPx = 2.dp.toPx()
    drawCircle(
        color = trackSpec.endpointDotColor.copy(alpha = trackSpec.endpointDotColor.alpha * verticalTrackAlpha),
        radius = dotRadiusPx,
        center = Offset(trackCenterX, trackTop),
    )
    drawCircle(
        color = trackSpec.endpointDotColor.copy(alpha = trackSpec.endpointDotColor.alpha * verticalTrackAlpha),
        radius = dotRadiusPx,
        center = Offset(trackCenterX, trackBottom),
    )

    val glowRadiusPx = 36.dp.toPx()
    val dropCenter = Offset(trackCenterX, dropY)
    val glowAlpha = dropGlowBase.alpha.coerceAtMost(0.52f) * verticalTrackAlpha
    drawCircle(
        brush = Brush.radialGradient(
            0.00f to dropGlowBase.copy(alpha = glowAlpha),
            0.45f to activeRailSecondary.copy(alpha = glowAlpha * 0.46f),
            0.78f to dropGlowBase.copy(alpha = glowAlpha * 0.14f),
            1.00f to Color.Transparent,
            center = dropCenter,
            radius = glowRadiusPx,
        ),
        radius = glowRadiusPx,
        center = dropCenter,
    )

    val segHalfPx = 34.dp.toPx()
    val segTop = (dropY - segHalfPx).coerceAtLeast(trackTop)
    val segBot = (dropY + segHalfPx).coerceAtMost(trackBottom)
    if (segBot > segTop + 1f) {
        val segWidthPx = (trackSpec.trackWidthDp + 0.9f).dp.toPx()
        val segLeft = (trackCenterX - segWidthPx * 0.5f).coerceAtLeast(0f)
        drawRoundRect(
            brush = Brush.verticalGradient(
                0.00f to Color.Transparent,
                0.32f to activeRailPrimary.copy(alpha = activeRailPrimary.alpha * verticalTrackAlpha),
                0.68f to activeRailSecondary.copy(alpha = activeRailSecondary.alpha * verticalTrackAlpha),
                1.00f to Color.Transparent,
                startY = segTop,
                endY = segBot,
            ),
            topLeft = Offset(segLeft, segTop),
            size = Size(segWidthPx, segBot - segTop),
            cornerRadius = CornerRadius(segWidthPx * 0.5f),
        )
    }
}
