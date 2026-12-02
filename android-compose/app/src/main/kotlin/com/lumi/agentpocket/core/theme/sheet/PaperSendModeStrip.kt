@file:JvmName("PaperStationerySheetKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.R

/**
 * Elongated pure-icon stationery Send Mode strip ([⏳ ━━━ ⚡]) for Paper Journal (ISS-165 / P-UK).
 * Reuses the exact pure [resolveSendModeThumbMorph] bidirectional trajectory with warm cotton-paper
 * stamp fill + crisp ink hairline rendering, strictly zero GlassProbe hits, zero Android Toasts,
 * 0ms instant tap, and long-press cotton-paper micro-tooltips.
 */
@Composable
internal fun PaperSendModeStrip(
    controls: WorkbenchModels.SendControlMatrix,
    selected: WorkbenchModels.SendActionKind,
    hasAttachments: Boolean,
    night: Boolean,
    palette: String,
    onSelect: (WorkbenchModels.SendActionKind) -> Unit
) {
    if (!SendModeMotionSpec.shouldShowModeToggle(controls)) return
    val haptic = LocalHapticFeedback.current
    val paperColors = SendModeMotionSpec.resolvePaperColors(night = night, palette = palette)
    val inkMuted = paperColors.inactiveIcon
    val cardBg = JournalPaper.card(night)
    val rule = JournalPaper.rule(night)

    val morphState = rememberSendModeThumbMorphState(selected)

    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = Modifier
            .height(ComposerToolbarMetrics.MODE_TOGGLE_HEIGHT_DP.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(JournalPaper.inset(night))
            .border(0.75.dp, rule, RoundedCornerShape(7.dp))
            .padding(ComposerToolbarMetrics.MODE_TOGGLE_PAPER_PADDING_DP.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .drawBehind {
                    val morph = morphState.sampleMorph()
                    val leftPx = morph.leftFraction * size.width
                    val rightPx = morph.rightFraction * size.width
                    val thumbW = (rightPx - leftPx).coerceAtLeast(1f)
                    val thumbH = (size.height * morph.heightScale).coerceAtLeast(1f)
                    val topPx = (size.height - thumbH) * 0.5f

                    // Crisp 5dp stationery corner at rest; gently softens while liquid stamp glides across the runway
                    val restCornerPx = 5.dp.toPx()
                    val morphFlex = (morph.glowBoost.coerceIn(0f, 1f) * 0.65f).coerceIn(0f, 0.65f)
                    val dynamicCornerPx = restCornerPx + ((minOf(thumbW, thumbH) * 0.42f) - restCornerPx).coerceAtLeast(0f) * morphFlex
                    val corner = CornerRadius(dynamicCornerPx, dynamicCornerPx)

                    val mix = morph.colorMix.coerceIn(0f, 1f)
                    val baseFill = lerp(paperColors.queueActiveFill, paperColors.steerActiveFill, mix)
                    val fill = if (morph.glowBoost > 0.005f) {
                        val warmth = (morph.glowBoost * 0.07f).coerceIn(0f, 0.09f)
                        lerp(baseFill, cardBg, warmth)
                    } else {
                        baseFill
                    }
                    val borderColor = lerp(paperColors.queueActiveBorder, paperColors.steerActiveBorder, mix)

                    drawRoundRect(
                        color = fill,
                        topLeft = Offset(leftPx, topPx),
                        size = Size(thumbW, thumbH),
                        cornerRadius = corner,
                    )
                    drawRoundRect(
                        color = borderColor,
                        topLeft = Offset(leftPx, topPx),
                        size = Size(thumbW, thumbH),
                        cornerRadius = corner,
                        style = Stroke(width = 0.75.dp.toPx()),
                    )
                },
            horizontalArrangement = Arrangement.spacedBy(ComposerToolbarMetrics.MODE_TOGGLE_RUNWAY_GAP_DP.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val selectedStateDesc = stringResource(R.string.chat_state_selected)
            val unselectedStateDesc = stringResource(R.string.chat_state_unselected)
            WorkbenchModels.SendActionKind.entries.forEach { kind ->
                val enabled = controls.canSelect(kind, hasAttachments)
                val active = selected == kind
                val desc = stringResource(SendModeMotionSpec.contentDescriptionResFor(kind))
                val inactiveTint = if (enabled) inkMuted else inkMuted.copy(alpha = 0.42f)
                ComposerMicroTooltipAnchor(
                    tooltipText = stringResource(ComposerMicroTooltipSpec.labelResForSendMode(kind)),
                    paper = true,
                    night = night,
                    palette = palette,
                    clickEnabled = enabled,
                    onClick = {
                        if (!active) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelect(kind)
                        }
                    },
                    modifier = Modifier
                        .fillMaxHeight()
                        .width(ComposerToolbarMetrics.MODE_TOGGLE_ITEM_WIDTH_DP.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .semantics {
                            contentDescription = desc
                            stateDescription = if (active) selectedStateDesc else unselectedStateDesc
                        }
                ) { pressed ->
                    val pressScale = if (pressed && enabled) 0.94f else 1f
                    when (kind) {
                        WorkbenchModels.SendActionKind.QUEUE -> SendModeHourglassIcon(
                            tint = if (active) paperColors.queueActiveIcon else inactiveTint,
                            filled = active,
                            tintProvider = {
                                if (!enabled && !active) {
                                    inactiveTint
                                } else {
                                    val queueMix = (1f - morphState.sampleMorph().colorMix).coerceIn(0f, 1f)
                                    lerp(inactiveTint, paperColors.queueActiveIcon, queueMix)
                                }
                            },
                            modifier = Modifier
                                .size(ComposerToolbarMetrics.MODE_ICON_SIZE_DP.dp)
                                .graphicsLayer {
                                    val morph = morphState.sampleMorph()
                                    rotationZ = morphState.settledHourglassDeg + morph.hourglassRotationDeg
                                    translationY = morph.hourglassSinkDp * density
                                    scaleX = pressScale
                                    scaleY = pressScale
                                }
                        )
                        WorkbenchModels.SendActionKind.STEER -> SendModeLightningIcon(
                            tint = if (active) paperColors.steerActiveIcon else inactiveTint,
                            filled = active,
                            tintProvider = {
                                if (!enabled && !active) {
                                    inactiveTint
                                } else {
                                    val steerMix = morphState.sampleMorph().colorMix.coerceIn(0f, 1f)
                                    lerp(inactiveTint, paperColors.steerActiveIcon, steerMix)
                                }
                            },
                            modifier = Modifier
                                .size(ComposerToolbarMetrics.MODE_ICON_SIZE_DP.dp)
                                .graphicsLayer {
                                    val scale = morphState.sampleMorph().lightningScale * pressScale
                                    scaleX = scale
                                    scaleY = scale
                                }
                        )
                    }
                }
            }
        }
    }
}
