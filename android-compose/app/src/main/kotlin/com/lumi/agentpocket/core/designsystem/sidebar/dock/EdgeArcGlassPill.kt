package com.lumi.agentpocket

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousCapsule
import com.lumi.agentpocket.skin.glass.resolveGlassUiSkinTokens

@Composable
internal fun LiquidGlassEdgeArcPill(
    armed: Boolean,
    night: Boolean,
    palette: String,
    neonSpec: EdgeNeonSpectrumSpec = resolveEdgeNeonSpectrumSpec(night = night, paper = false, palette = palette),
    goalVariant: Boolean = false,
    goalActive: Boolean = false,
    scheduledVariant: Boolean = false,
    docsVariant: Boolean = false,
    compactHeight: Boolean = false,
    label: String? = null,
) {
    val spec = remember(night, palette) { resolveEdgeArcGlassSpec(night = night, palette = palette) }
    val goalSpec = remember(night, palette, goalVariant, goalActive, scheduledVariant, docsVariant, armed, neonSpec) {
        when {
            scheduledVariant -> resolveEdgeArcScheduledPillVisualSpec(
                paper = false,
                night = night,
                palette = palette,
                armed = armed,
            )
            docsVariant -> resolveEdgeArcDocsPillVisualSpec(
                paper = false,
                night = night,
                palette = palette,
                armed = armed,
            )
            goalVariant -> resolveEdgeArcGoalPillVisualSpec(
                paper = false,
                night = night,
                palette = palette,
                goalModeActive = goalActive,
                armed = armed,
                neonSpec = neonSpec,
            )
            else -> null
        }
    }
    val glassTokens = remember(night, palette) { resolveGlassUiSkinTokens(night = night, palette = palette) }
    val inkMain = glassTokens.colors.inkPrimary
    val accent = glassTokens.colors.accent
    val surfaceFill = goalSpec?.surfaceFill ?: if (armed) spec.activeFill else spec.surfaceCore
    val labelColor = goalSpec?.labelColor ?: if (armed) spec.activeInk else inkMain.copy(alpha = 0.92f)
    val iconColor = goalSpec?.iconColor ?: if (armed) spec.activeInk else accent
    val haloColor1 = goalSpec?.haloPrimaryColor?.takeIf { it.alpha > 0f } ?: neonSpec.primaryColor
    val haloColor2 = goalSpec?.haloSecondaryColor?.takeIf { it.alpha > 0f } ?: neonSpec.secondaryColor
    val topRimStart = Color.White.copy(alpha = if (night) 0.42f else 0.76f)
    val topRimMid = Color.White.copy(alpha = if (night) 0.12f else 0.24f)
    val shadowColor = Color.Black.copy(alpha = if (night) 0.28f else 0.12f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                val lift = if (armed) 4.dp.toPx() else 2.5.dp.toPx()
                drawRoundRect(
                    color = shadowColor,
                    topLeft = Offset(0f, lift),
                    size = size,
                    cornerRadius = CornerRadius(size.height * 0.5f),
                )
                // Calm 6.8s flowing neon outer halo when armed
                if (armed && neonSpec.enabled) {
                    val haloPad = 5.dp.toPx()
                    val haloCenter = Offset(size.width * 0.5f, size.height * 0.5f)
                    val haloRadius = (size.width * 0.64f).coerceAtLeast(size.height)
                    drawRoundRect(
                        brush = Brush.radialGradient(
                            0.00f to haloColor1.copy(alpha = neonSpec.glowAlpha * 0.56f),
                            0.55f to haloColor2.copy(alpha = neonSpec.glowAlpha * 0.28f),
                            1.00f to Color.Transparent,
                            center = haloCenter,
                            radius = haloRadius,
                        ),
                        topLeft = Offset(-haloPad, -haloPad),
                        size = Size(size.width + haloPad * 2f, size.height + haloPad * 2f),
                        cornerRadius = CornerRadius((size.height + haloPad * 2f) * 0.5f),
                    )
                }
            }
            .liquidGlassTier(
                tier = spec.tier,
                shape = ContinuousCapsule,
                night = night,
                palette = palette,
                active = armed,
                surfaceCore = surfaceFill,
                elevation = (if (armed) spec.elevationDp + 4f else spec.elevationDp).dp,
            )
            .drawWithCache {
                val outline = ContinuousCapsule.createOutline(size, layoutDirection, this)
                val specularBrush = Brush.verticalGradient(
                    0.00f to topRimStart,
                    0.46f to topRimMid,
                    1.00f to Color.Transparent,
                )
                val specularStroke = Stroke(width = 0.75.dp.toPx())
                val center = Offset(size.width * 0.5f, size.height * 0.5f)
                val sweepBrush = if (armed && neonSpec.enabled && neonSpec.stops.size >= 2) {
                    Brush.sweepGradient(colors = neonSpec.stops, center = center)
                } else {
                    null
                }
                val neonHaloStroke = Stroke(width = (neonSpec.ringStrokeWidthDp * 2.4f).dp.toPx())
                val neonCrispStroke = Stroke(width = neonSpec.ringStrokeWidthDp.dp.toPx())
                onDrawWithContent {
                    drawContent()
                    drawOutline(outline = outline, brush = specularBrush, style = specularStroke)
                    if (sweepBrush != null) {
                        drawOutline(outline = outline, brush = sweepBrush, alpha = 0.30f, style = neonHaloStroke)
                        drawOutline(outline = outline, brush = sweepBrush, alpha = 0.94f, style = neonCrispStroke)
                    }
                }
            }
            .then(
                when {
                    armed -> Modifier.border(spec.activeBorderWidthDp.dp, spec.activeBorderColor, ContinuousCapsule)
                    goalSpec != null && goalSpec.borderWidthDp > 0f ->
                        Modifier.border(goalSpec.borderWidthDp.dp, goalSpec.borderColor, ContinuousCapsule)
                    else -> Modifier
                }
            ),
        contentAlignment = Alignment.Center,
    ) {
        EdgeHubPillContent(
            iconColor = iconColor,
            labelColor = labelColor,
            armed = armed,
            goalVariant = goalVariant,
            scheduledVariant = scheduledVariant,
            docsVariant = docsVariant,
            compactHeight = compactHeight,
            label = label,
        )
    }
}
