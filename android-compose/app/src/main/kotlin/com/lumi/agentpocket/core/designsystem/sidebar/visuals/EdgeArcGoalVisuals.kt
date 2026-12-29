@file:JvmName("EdgeArcDockKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.compose.foundation.border
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.lumi.agentpocket.skin.paper.PaperMaterialSource
import com.lumi.agentpocket.skin.glass.resolveGlassUiSkinTokens

internal data class EdgeArcGoalPillVisualSpec(
    val paper: Boolean,
    val goalModeActive: Boolean,
    val armed: Boolean,
    val useActiveGoalAccent: Boolean,
    val surfaceFill: Color,
    val borderColor: Color,
    val borderWidthDp: Float,
    val iconColor: Color,
    val labelColor: Color,
    val haloPrimaryColor: Color,
    val haloSecondaryColor: Color,
)

/**
 * Pure dual-skin visual token resolver for the peer "View Goal" arc pill (P-1QC):
 * - When [goalModeActive] is true: highlights with warm amber (Archipelago) / vermilion seal (Paper).
 * - When [goalModeActive] is false: restrained neutral glass (Archipelago) / warm ink-on-paper border (Paper),
 *   equal in tier with Hub while clearly distinct from the active Goal treatment.
 * - Strictly 0 [GlassProbe] hits in Paper Journal mode.
 */
internal fun resolveEdgeArcGoalPillVisualSpec(
    paper: Boolean,
    night: Boolean,
    palette: String,
    goalModeActive: Boolean,
    armed: Boolean,
    neonSpec: EdgeNeonSpectrumSpec = resolveEdgeNeonSpectrumSpec(night = night, paper = paper, palette = palette),
): EdgeArcGoalPillVisualSpec {
    if (paper) {
        val stock = PaperMaterialSource.resolve(night)
        val ink = stock.ink
        val inkMuted = stock.inkMuted
        val onSeal = stock.onSeal
        val noteBg = stock.note
        val activeTone = if (goalModeActive) stock.vermilion else stock.stamp(palette)
        return if (armed) {
            EdgeArcGoalPillVisualSpec(
                paper = true,
                goalModeActive = goalModeActive,
                armed = true,
                useActiveGoalAccent = goalModeActive,
                surfaceFill = activeTone,
                borderColor = lerp(activeTone, onSeal, 0.36f).copy(alpha = 0.84f),
                borderWidthDp = 1.1f,
                iconColor = onSeal,
                labelColor = onSeal,
                haloPrimaryColor = Color.Transparent,
                haloSecondaryColor = Color.Transparent,
            )
        } else {
            EdgeArcGoalPillVisualSpec(
                paper = true,
                goalModeActive = goalModeActive,
                armed = false,
                useActiveGoalAccent = goalModeActive,
                surfaceFill = noteBg,
                borderColor = if (goalModeActive) {
                    stock.vermilion.copy(alpha = if (night) 0.66f else 0.58f)
                } else {
                    stock.noteEdge
                },
                borderWidthDp = 1.0f,
                iconColor = if (goalModeActive) stock.vermilion else inkMuted,
                labelColor = ink,
                haloPrimaryColor = Color.Transparent,
                haloSecondaryColor = Color.Transparent,
            )
        }
    }
    val spec = resolveEdgeArcGlassSpec(night = night, palette = palette)
    val inkMain = resolveGlassUiSkinTokens(night = night, palette = palette).colors.inkPrimary
    val goalAmber = if (night) Color(0xFFFFC46B) else Color(0xFFD97B1E)
    val amberInk = if (night) Color(0xFF1A1205) else Color.White
    return if (goalModeActive) {
        if (armed) {
            EdgeArcGoalPillVisualSpec(
                paper = false,
                goalModeActive = true,
                armed = true,
                useActiveGoalAccent = true,
                surfaceFill = goalAmber.copy(alpha = if (night) 0.90f else 0.92f),
                borderColor = spec.activeBorderColor,
                borderWidthDp = spec.activeBorderWidthDp,
                iconColor = amberInk,
                labelColor = amberInk,
                haloPrimaryColor = goalAmber,
                haloSecondaryColor = goalAmber.copy(alpha = 0.7f),
            )
        } else {
            EdgeArcGoalPillVisualSpec(
                paper = false,
                goalModeActive = true,
                armed = false,
                useActiveGoalAccent = true,
                surfaceFill = spec.surfaceCore,
                borderColor = goalAmber.copy(alpha = if (night) 0.50f else 0.42f),
                borderWidthDp = 0.9f,
                iconColor = goalAmber,
                labelColor = inkMain.copy(alpha = 0.94f),
                haloPrimaryColor = Color.Transparent,
                haloSecondaryColor = Color.Transparent,
            )
        }
    } else {
        if (armed) {
            EdgeArcGoalPillVisualSpec(
                paper = false,
                goalModeActive = false,
                armed = true,
                useActiveGoalAccent = false,
                surfaceFill = spec.activeFill,
                borderColor = spec.activeBorderColor,
                borderWidthDp = spec.activeBorderWidthDp,
                iconColor = spec.activeInk,
                labelColor = spec.activeInk,
                haloPrimaryColor = neonSpec.primaryColor,
                haloSecondaryColor = neonSpec.secondaryColor,
            )
        } else {
            EdgeArcGoalPillVisualSpec(
                paper = false,
                goalModeActive = false,
                armed = false,
                useActiveGoalAccent = false,
                surfaceFill = spec.surfaceCore,
                borderColor = if (night) Color.White.copy(alpha = 0.18f) else inkMain.copy(alpha = 0.14f),
                borderWidthDp = 0.75f,
                iconColor = inkMain.copy(alpha = if (night) 0.78f else 0.70f),
                labelColor = inkMain.copy(alpha = 0.88f),
                haloPrimaryColor = Color.Transparent,
                haloSecondaryColor = Color.Transparent,
            )
        }
    }
}

internal data class EdgeHandleGoalPerimeterSpec(
    val paper: Boolean,
    val sweepColors: List<Color>,
    val staticBorderColor: Color,
    val outerAmbientGlowColor: Color,
    val strokeWidthDp: Float,
)

/**
 * Pure dual-skin token resolver for the P-1Q1 flowing peripheral Goal rim on the edge handle:
 * - Liquid Glass: rotating warm amber-gold sweep gradient + subtle peripheral ambient aura (zero center dot).
 * - Paper Journal: flowing vermilion [PaperMaterialSource] ink perimeter stroke, strictly 0 neon halo / 0 GlassProbe.
 */
internal fun resolveEdgeHandleGoalPerimeterSpec(
    paper: Boolean,
    night: Boolean,
): EdgeHandleGoalPerimeterSpec {
    if (paper) {
        val seal = PaperMaterialSource.resolve(night).vermilion
        return EdgeHandleGoalPerimeterSpec(
            paper = true,
            sweepColors = listOf(
                seal.copy(alpha = 0.20f),
                seal.copy(alpha = 0.56f),
                seal.copy(alpha = 0.96f),
                seal.copy(alpha = 0.44f),
                seal.copy(alpha = 0.20f),
            ),
            staticBorderColor = seal.copy(alpha = if (night) 0.74f else 0.68f),
            outerAmbientGlowColor = Color.Transparent,
            strokeWidthDp = 1.2f,
        )
    }
    val amber = if (night) Color(0xFFFFC46B) else Color(0xFFE88B2B)
    val crest = if (night) Color(0xFFFFF4DE) else Color(0xFFFFE5B4)
    return EdgeHandleGoalPerimeterSpec(
        paper = false,
        sweepColors = listOf(
            amber.copy(alpha = 0.18f),
            amber.copy(alpha = 0.52f),
            crest.copy(alpha = 0.94f),
            amber.copy(alpha = 0.72f),
            amber.copy(alpha = 0.24f),
            amber.copy(alpha = 0.18f),
        ),
        staticBorderColor = amber.copy(alpha = if (night) 0.58f else 0.46f),
        outerAmbientGlowColor = amber.copy(alpha = if (night) 0.20f else 0.13f),
        strokeWidthDp = 1.25f,
    )
}

/**
 * Pure dual-skin visual token resolver for the cool-teal "Scheduled Tasks" arc pill,
 * deliberately orthogonal to Goal Mode's warm amber/vermilion accent (0 GlassProbe on Paper).
 */
internal fun resolveEdgeArcScheduledPillVisualSpec(
    paper: Boolean,
    night: Boolean,
    palette: String,
    armed: Boolean,
): EdgeArcGoalPillVisualSpec {
    val visual = resolveScheduledTasksVisualSpec(paper = paper, night = night)
    return resolveEdgeArcTintedPillVisualSpec(
        paper = paper,
        night = night,
        palette = palette,
        armed = armed,
        paperAccent = visual.accent,
        glassAccent = visual.accent,
        paperUnarmedBorder = visual.badgeBorder,
        glassArmedInk = if (night) Color(0xFF041C1A) else Color.White,
    )
}

/**
 * Pure dual-skin visual token resolver for the "Docs" (`看文档`) edge-arc peer pill:
 * calm slate-indigo editorial ink distinct from Goal (warm amber/vermilion), Scheduled Tasks
 * (cool teal), and Hub (primary accent), with strictly 0 GlassProbe hits in Paper Journal mode.
 */
internal fun resolveEdgeArcDocsPillVisualSpec(
    paper: Boolean,
    night: Boolean,
    palette: String,
    armed: Boolean,
): EdgeArcGoalPillVisualSpec {
    val paperAccent = if (night) Color(0xFF93B7E8) else Color(0xFF3A5A8C)
    val glassAccent = if (night) Color(0xFF8AB4FF) else Color(0xFF3B66B8)
    return resolveEdgeArcTintedPillVisualSpec(
        paper = paper,
        night = night,
        palette = palette,
        armed = armed,
        paperAccent = paperAccent,
        glassAccent = glassAccent,
        paperUnarmedBorder = paperAccent.copy(alpha = if (night) 0.56f else 0.44f),
        glassArmedInk = if (night) Color(0xFF07162E) else Color.White,
    )
}

private fun resolveEdgeArcTintedPillVisualSpec(
    paper: Boolean,
    night: Boolean,
    palette: String,
    armed: Boolean,
    paperAccent: Color,
    glassAccent: Color,
    paperUnarmedBorder: Color,
    glassArmedInk: Color,
): EdgeArcGoalPillVisualSpec {
    if (paper) {
        val stock = PaperMaterialSource.resolve(night)
        val ink = stock.ink
        val onSeal = stock.onSeal
        val noteBg = stock.note
        return if (armed) {
            EdgeArcGoalPillVisualSpec(
                paper = true,
                goalModeActive = true,
                armed = true,
                useActiveGoalAccent = true,
                surfaceFill = paperAccent,
                borderColor = lerp(paperAccent, onSeal, 0.32f).copy(alpha = 0.86f),
                borderWidthDp = 1.1f,
                iconColor = onSeal,
                labelColor = onSeal,
                haloPrimaryColor = Color.Transparent,
                haloSecondaryColor = Color.Transparent,
            )
        } else {
            EdgeArcGoalPillVisualSpec(
                paper = true,
                goalModeActive = true,
                armed = false,
                useActiveGoalAccent = true,
                surfaceFill = noteBg,
                borderColor = paperUnarmedBorder,
                borderWidthDp = 1.0f,
                iconColor = paperAccent,
                labelColor = ink,
                haloPrimaryColor = Color.Transparent,
                haloSecondaryColor = Color.Transparent,
            )
        }
    }
    val spec = resolveEdgeArcGlassSpec(night = night, palette = palette)
    val inkMain = resolveGlassUiSkinTokens(night = night, palette = palette).colors.inkPrimary
    return if (armed) {
        EdgeArcGoalPillVisualSpec(
            paper = false,
            goalModeActive = true,
            armed = true,
            useActiveGoalAccent = true,
            surfaceFill = glassAccent.copy(alpha = if (night) 0.90f else 0.92f),
            borderColor = spec.activeBorderColor,
            borderWidthDp = spec.activeBorderWidthDp,
            iconColor = glassArmedInk,
            labelColor = glassArmedInk,
            haloPrimaryColor = glassAccent,
            haloSecondaryColor = glassAccent.copy(alpha = 0.65f),
        )
    } else {
        EdgeArcGoalPillVisualSpec(
            paper = false,
            goalModeActive = true,
            armed = false,
            useActiveGoalAccent = true,
            surfaceFill = spec.surfaceCore,
            borderColor = glassAccent.copy(alpha = if (night) 0.46f else 0.38f),
            borderWidthDp = 0.9f,
            iconColor = glassAccent,
            labelColor = inkMain.copy(alpha = 0.94f),
            haloPrimaryColor = Color.Transparent,
            haloSecondaryColor = Color.Transparent,
        )
    }
}
