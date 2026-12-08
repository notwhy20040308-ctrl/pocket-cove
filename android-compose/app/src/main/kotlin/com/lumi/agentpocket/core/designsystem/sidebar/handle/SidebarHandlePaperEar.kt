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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.skin.paper.PaperMaterialSource

/**
 * Paper Journal cotton-paper bookmark ear tab.
 * Strictly pure stationery surfaces ([PaperMaterialSource] / [journalPaperGrain]) with zero Liquid Glass.
 */
@Composable
internal fun PaperEdgeHandleEarBody(
    params: EdgeHandleEarParams,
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
    val spec = remember(night, palette, active, goalModeActive) {
        resolveEdgeHandleVisualSpec(
            night = night,
            palette = palette,
            paper = true,
            active = active,
            goalModeActive = goalModeActive,
        )
    }
    val beadSpec = remember(night, palette) {
        resolveEdgeHandleDraftBeadVisualSpec(night = night, palette = palette, paper = true)
    }
    val scheduledVisual = remember(night) {
        resolveScheduledTasksVisualSpec(paper = true, night = night)
    }
    val earShape = remember(left, spec.cornerRadiusDp) {
        edgeHandleEarShape(left = left, cornerRadius = spec.cornerRadiusDp.dp)
    }
    val goalPerimeterSpec = remember(night) {
        resolveEdgeHandleGoalPerimeterSpec(paper = true, night = night)
    }
    val paperStock = PaperMaterialSource.resolve(night)
    val shadowLiftDp = if (active) 2.dp else 1.dp
    val shadowColor = if (active) {
        paperStock.shadowInk.copy(alpha = if (night) 0.72f else 0.24f)
    } else {
        paperStock.shadow
    }
    Box(
        modifier = Modifier
            .size(width, height)
            .drawWithCache {
                val crownX = if (left) size.width - 0.5.dp.toPx() else 0.5.dp.toPx()
                val beadCenter = Offset(
                    x = crownX,
                    y = (size.height - EDGE_HANDLE_DRAFT_BEAD_BOTTOM_OFFSET_DP.dp.toPx())
                        .coerceAtLeast(14.dp.toPx()),
                )
                val beadRadius = (beadSpec.beadSizeDp / 2f).dp.toPx()
                val rimStroke = Stroke(width = 0.85.dp.toPx())
                val schedCenter = Offset(
                    x = crownX,
                    y = 7.dp.toPx().coerceAtMost(size.height * 0.24f),
                )
                val schedRadius = 2.0.dp.toPx()
                onDrawWithContent {
                    drawContent()
                    if (hasActiveScheduledTasks) {
                        // Crisp slate-teal cadence dot anchored at top crown (strictly 0 GlassProbe / 0 neon halo)
                        drawCircle(color = scheduledVisual.accent, radius = schedRadius, center = schedCenter)
                        drawCircle(color = beadSpec.rimColor, radius = schedRadius, center = schedCenter, style = rimStroke)
                    }
                    if (hasPendingDraft) {
                        // Botanical pine pending-draft dot anchored at bottom of tab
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
                .drawBehind {
                    val liftPx = shadowLiftDp.toPx()
                    val shadowOffsetX = if (left) liftPx else -liftPx
                    drawRoundRect(
                        color = shadowColor,
                        topLeft = Offset(shadowOffsetX, liftPx),
                        size = size,
                        cornerRadius = CornerRadius(spec.cornerRadiusDp.dp.toPx()),
                    )
                }
                .clip(earShape)
                .background(spec.surfaceCore)
                .journalPaperGrain(night, stock = 0.55f)
                .drawBehind {
                    drawLine(
                        color = spec.borderHighlightColor,
                        start = Offset(0f, 0.5.dp.toPx()),
                        end = Offset(size.width, 0.5.dp.toPx()),
                        strokeWidth = 0.75.dp.toPx(),
                    )
                }
                .drawWithCache {
                    val outline = earShape.createOutline(size, layoutDirection, this)
                    val borderStroke = Stroke(width = (if (active) 1f else 0.85f).dp.toPx())
                    val goalStroke = Stroke(width = goalPerimeterSpec.strokeWidthDp.dp.toPx())
                    onDrawWithContent {
                        drawContent()
                        if (goalModeActive) {
                            drawOutline(outline = outline, color = goalPerimeterSpec.staticBorderColor, style = goalStroke)
                        } else {
                            drawOutline(outline = outline, color = spec.borderColor, style = borderStroke)
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(EDGE_HANDLE_CORE_WIDTH_DP.dp, coreHeight)
                    .clip(RoundedCornerShape(1.dp))
                    .background(spec.coreBarColor)
            )
        }
    }
}
