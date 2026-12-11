package com.lumi.agentpocket

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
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
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Asymmetric semantic motion specification for the pure-icon [⏳ Queue | ⚡ Steer] toggle (ISS-160 / P-TN).
 * - Queue -> Steer: ultra-snappy high-stiffness spring (0.68 / 1150) + crisp 1.18x lightning bolt pulse.
 * - Steer -> Queue: leisurely near-critically-damped glide (0.96 / 135) + graceful 180° hourglass flip.
 * Zero idle animation loops; pure deterministic constants for unit verification and zero GlassProbe hits.
 */
internal data class SendModeSlidePhysics(
    val dampingRatio: Float,
    val stiffness: Float
)

internal data class SendModeGlassColors(
    val trackFill: Color,
    val trackRim: Color,
    val queueActiveFill: Color,
    val queueActiveIcon: Color,
    val queueActiveRim: Color,
    val queueActiveSheen: Color,
    val queueGlowTint: Color,
    val steerActiveFill: Color,
    val steerActiveIcon: Color,
    val inactiveIcon: Color
)

internal data class SendModePaperColors(
    val queueActiveFill: Color,
    val queueActiveBorder: Color,
    val queueActiveIcon: Color,
    val steerActiveFill: Color,
    val steerActiveBorder: Color,
    val steerActiveIcon: Color,
    val inactiveIcon: Color
)

internal object SendModeMotionSpec {
    const val STEER_SLIDE_DAMPING_RATIO = 0.68f
    const val STEER_SLIDE_STIFFNESS = 1150f
    const val STEER_PULSE_PEAK_SCALE = 1.22f
    const val QUEUE_SLIDE_DAMPING_RATIO = 0.96f
    const val QUEUE_SLIDE_STIFFNESS = 135f
    const val QUEUE_FLIP_DEGREES = 180f
    const val STEER_MORPH_DURATION_MS = 260
    const val QUEUE_MORPH_DURATION_MS = 520
    const val QUEUE_HOURGLASS_SINK_DP = 1.2f
    const val QUEUE_CONTENT_DESCRIPTION = "排队等待"
    const val STEER_CONTENT_DESCRIPTION = "即时插入"

    fun morphDurationMs(direction: SendModeMorphDirection): Int =
        when (direction) {
            SendModeMorphDirection.QUEUE_TO_STEER -> STEER_MORPH_DURATION_MS
            SendModeMorphDirection.STEER_TO_QUEUE -> QUEUE_MORPH_DURATION_MS
        }

    fun slidePhysicsFor(target: WorkbenchModels.SendActionKind): SendModeSlidePhysics =
        when (target) {
            WorkbenchModels.SendActionKind.STEER -> SendModeSlidePhysics(
                dampingRatio = STEER_SLIDE_DAMPING_RATIO,
                stiffness = STEER_SLIDE_STIFFNESS
            )
            WorkbenchModels.SendActionKind.QUEUE -> SendModeSlidePhysics(
                dampingRatio = QUEUE_SLIDE_DAMPING_RATIO,
                stiffness = QUEUE_SLIDE_STIFFNESS
            )
        }

    fun contentDescriptionFor(mode: WorkbenchModels.SendActionKind): String =
        when (mode) {
            WorkbenchModels.SendActionKind.QUEUE -> QUEUE_CONTENT_DESCRIPTION
            WorkbenchModels.SendActionKind.STEER -> STEER_CONTENT_DESCRIPTION
        }

    @StringRes
    fun contentDescriptionResFor(mode: WorkbenchModels.SendActionKind): Int =
        when (mode) {
            WorkbenchModels.SendActionKind.QUEUE -> R.string.chat_send_mode_queue
            WorkbenchModels.SendActionKind.STEER -> R.string.chat_send_mode_steer
        }

    fun shouldShowModeToggle(controls: WorkbenchModels.SendControlMatrix): Boolean =
        controls.steerDeclared || controls.canSelectSteer

    /**
     * Unified skin-token send-mode color derivation from [UiSkinTokens].
     * Shifts [UiSkinTokens.warn] toward warm gold so Queue active state maintains
     * high contrast and clean hue separation from Steer [UiSkinTokens.accent] across all themes.
     */
    fun resolveForTokens(tokens: UiSkinTokens): SendModeGlassColors {
        val warmGold = lerp(tokens.colors.warn, Color.Yellow, if (tokens.night) 0.24f else 0.22f)
        val queueFill = if (tokens.night) {
            val darkBase = lerp(tokens.colors.insetBg.copy(alpha = 1f), Color.Black, 0.42f)
            lerp(darkBase, warmGold, 0.28f).copy(alpha = if (tokens.capabilities.floatingChrome) 0.92f else 1f)
        } else {
            val lightBase = tokens.colors.cardBg.copy(alpha = 1f)
            lerp(lightBase, warmGold, 0.32f).copy(alpha = if (tokens.capabilities.floatingChrome) 0.94f else 1f)
        }
        val queueIcon = if (tokens.night) {
            lerp(warmGold, Color.White, 0.08f)
        } else {
            lerp(warmGold, Color.Black, 0.62f)
        }
        val queueRim = warmGold.copy(alpha = if (tokens.night) 0.56f else 0.60f)
        val queueSheen = lerp(warmGold, Color.White, if (tokens.night) 0.65f else 0.80f)
        val steerFill = if (tokens.capabilities.floatingChrome) {
            lerp(tokens.colors.accent, Color.Black, if (tokens.night) 0.34f else 0.36f).copy(alpha = 0.88f)
        } else {
            tokens.colors.accent
        }
        return SendModeGlassColors(
            trackFill = tokens.colors.insetBg,
            trackRim = tokens.colors.divider,
            queueActiveFill = queueFill,
            queueActiveIcon = queueIcon,
            queueActiveRim = queueRim,
            queueActiveSheen = queueSheen,
            queueGlowTint = warmGold,
            steerActiveFill = steerFill,
            steerActiveIcon = tokens.colors.onAccent,
            inactiveIcon = tokens.colors.inkSecondary,
        )
    }

    fun resolveGlassColors(night: Boolean, palette: String): SendModeGlassColors =
        resolveForTokens(BuiltInSkinsBootstrap.resolveTokens(skinId = "liquid_glass", night = night, palette = palette))

    fun resolvePaperColors(night: Boolean, palette: String): SendModePaperColors {
        val unified = resolveForTokens(BuiltInSkinsBootstrap.resolveTokens(skinId = "paper_journal", night = night, palette = palette))
        return SendModePaperColors(
            queueActiveFill = unified.queueActiveFill,
            queueActiveBorder = unified.queueActiveRim,
            queueActiveIcon = unified.queueActiveIcon,
            steerActiveFill = unified.steerActiveFill,
            steerActiveBorder = unified.steerActiveFill,
            steerActiveIcon = unified.steerActiveIcon,
            inactiveIcon = unified.inactiveIcon,
        )
    }
}

/**
 * Clean custom vector hourglass icon representing orderly queued waiting (zero GlassProbe hits).
 * Accepts draw-phase [tintProvider] so 120Hz morph tinting never triggers recomposition.
 */
@Composable
internal fun SendModeHourglassIcon(
    tint: Color,
    filled: Boolean,
    modifier: Modifier = Modifier.size(ComposerToolbarMetrics.MODE_ICON_SIZE_DP.dp),
    tintProvider: (() -> Color)? = null,
) {
    Canvas(modifier) {
        val drawTint = tintProvider?.invoke() ?: tint
        val w = size.width
        val h = size.height
        val sw = 1.55.dp.toPx()
        // Top and bottom flat bars
        drawLine(drawTint, Offset(w * 0.22f, h * 0.14f), Offset(w * 0.78f, h * 0.14f), sw, cap = StrokeCap.Round)
        drawLine(drawTint, Offset(w * 0.22f, h * 0.86f), Offset(w * 0.78f, h * 0.86f), sw, cap = StrokeCap.Round)
        // Pinched hourglass glass frame
        val frame = Path().apply {
            moveTo(w * 0.27f, h * 0.16f)
            lineTo(w * 0.27f, h * 0.27f)
            cubicTo(w * 0.27f, h * 0.42f, w * 0.44f, h * 0.47f, w * 0.46f, h * 0.50f)
            cubicTo(w * 0.44f, h * 0.53f, w * 0.27f, h * 0.58f, w * 0.27f, h * 0.73f)
            lineTo(w * 0.27f, h * 0.84f)
            moveTo(w * 0.73f, h * 0.16f)
            lineTo(w * 0.73f, h * 0.27f)
            cubicTo(w * 0.73f, h * 0.42f, w * 0.56f, h * 0.47f, w * 0.54f, h * 0.50f)
            cubicTo(w * 0.56f, h * 0.53f, w * 0.73f, h * 0.58f, w * 0.73f, h * 0.73f)
            lineTo(w * 0.73f, h * 0.84f)
        }
        drawPath(frame, drawTint, style = Stroke(width = sw * 0.92f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        if (filled) {
            // Subtle sand cone in lower bulb + tiny upper meniscus so active state feels tactile
            val sand = Path().apply {
                moveTo(w * 0.34f, h * 0.80f)
                lineTo(w * 0.50f, h * 0.61f)
                lineTo(w * 0.66f, h * 0.80f)
                close()
            }
            drawPath(sand, drawTint.copy(alpha = 0.85f))
            drawLine(drawTint.copy(alpha = 0.75f), Offset(w * 0.39f, h * 0.32f), Offset(w * 0.61f, h * 0.32f), sw * 0.85f, cap = StrokeCap.Round)
        }
    }
}

/**
 * Clean custom vector lightning bolt icon representing immediate steer insertion (zero GlassProbe hits).
 * Accepts draw-phase [tintProvider] so 120Hz morph tinting never triggers recomposition.
 */
@Composable
internal fun SendModeLightningIcon(
    tint: Color,
    filled: Boolean,
    modifier: Modifier = Modifier.size(ComposerToolbarMetrics.MODE_ICON_SIZE_DP.dp),
    tintProvider: (() -> Color)? = null,
) {
    Canvas(modifier) {
        val drawTint = tintProvider?.invoke() ?: tint
        val w = size.width
        val h = size.height
        val bolt = Path().apply {
            moveTo(w * 0.57f, h * 0.10f)
            lineTo(w * 0.21f, h * 0.54f)
            lineTo(w * 0.49f, h * 0.54f)
            lineTo(w * 0.43f, h * 0.90f)
            lineTo(w * 0.79f, h * 0.44f)
            lineTo(w * 0.51f, h * 0.44f)
            close()
        }
        if (filled) {
            drawPath(bolt, drawTint)
        } else {
            drawPath(
                bolt,
                drawTint,
                style = Stroke(width = 1.50.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        }
    }
}

/**
 * Unified skin-driven send mode segmented strip ([⏳ ━━━ ⚡]) with bidirectional liquid morph physics (ISS-165 / P-UK).
 * Single Animatable(0f) drives 120Hz zero-recomposition `drawBehind` thumb morph + `graphicsLayer` icon kinetics;
 * routes container chrome & semantic colors 100% through [LocalUiSurfaceProvider] and [LocalUiSkinTokens].
 */
@Composable
internal fun SendModeChoices(
    controls: WorkbenchModels.SendControlMatrix,
    selected: WorkbenchModels.SendActionKind,
    hasAttachments: Boolean,
    night: Boolean = false,
    accent: Color = MaterialTheme.colorScheme.primary,
    palette: String = "mint",
    floating: Boolean = false,
    onSelect: (WorkbenchModels.SendActionKind) -> Unit
) {
    if (!SendModeMotionSpec.shouldShowModeToggle(controls)) return
    val haptics = LocalHapticFeedback.current
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val colors = remember(skinTokens) { SendModeMotionSpec.resolveForTokens(skinTokens) }
    val morphState = rememberSendModeThumbMorphState(selected)
    val glowTint = remember(skinTokens.colors.accent, skinTokens.colors.onAccent) {
        lerp(skinTokens.colors.accent, skinTokens.colors.onAccent, 0.28f)
    }

    val modePillShape = skinTokens.shapes.chip
    val containerPadding = if (skinTokens.capabilities.floatingChrome) {
        ComposerToolbarMetrics.MODE_TOGGLE_GLASS_PADDING_DP.dp
    } else {
        ComposerToolbarMetrics.MODE_TOGGLE_PAPER_PADDING_DP.dp
    }
    val containerMod = with(surfaceProvider) {
        val base = Modifier.height(ComposerToolbarMetrics.MODE_TOGGLE_HEIGHT_DP.dp)
        if (floating) {
            base
                .floatingOverlaySurface(
                    tokens = skinTokens,
                    tint = skinTokens.colors.accent,
                    shape = modePillShape,
                )
                .padding(containerPadding)
        } else {
            base
                .controlPillSurface(
                    tokens = skinTokens,
                    shape = modePillShape,
                    active = false,
                    tint = skinTokens.colors.accent,
                )
                .padding(containerPadding)
        }
    }

    Box(modifier = containerMod, contentAlignment = Alignment.CenterStart) {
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
                    val pillRadius = minOf(thumbW, thumbH) * 0.5f
                    val radius = if (skinTokens.capabilities.floatingChrome) {
                        pillRadius
                    } else {
                        val restPx = 5.dp.toPx()
                        val morphFlex = (morph.glowBoost.coerceIn(0f, 1f) * 0.65f).coerceIn(0f, 0.65f)
                        restPx + ((minOf(thumbW, thumbH) * 0.42f) - restPx).coerceAtLeast(0f) * morphFlex
                    }
                    val corner = CornerRadius(radius, radius)

                    val mix = morph.colorMix.coerceIn(0f, 1f)
                    val boost = morph.glowBoost.coerceAtLeast(0f)
                    if (skinTokens.capabilities.floatingChrome) {
                        val activeGlowTint = lerp(colors.queueGlowTint, glowTint, mix)
                        val restingWarmHalo = if (skinTokens.night) (1f - mix) * 0.15f else (1f - mix) * 0.10f
                        if (boost > 0.005f || restingWarmHalo > 0.005f) {
                            val haloExpand = if (boost > 0.005f) {
                                2.4.dp.toPx() * boost.coerceAtMost(1.25f)
                            } else {
                                1.25.dp.toPx()
                            }
                            val haloAlpha = maxOf(
                                restingWarmHalo,
                                (boost * if (skinTokens.night) 0.34f else 0.24f).coerceIn(0f, 0.44f)
                            )
                            val haloW = thumbW + haloExpand * 2f
                            val haloH = thumbH + haloExpand * 2f
                            val haloRadius = minOf(haloW, haloH) * 0.5f
                            drawRoundRect(
                                color = activeGlowTint.copy(alpha = haloAlpha),
                                topLeft = Offset(leftPx - haloExpand, topPx - haloExpand),
                                size = Size(haloW, haloH),
                                cornerRadius = CornerRadius(haloRadius, haloRadius),
                            )
                        }
                    }

                    val baseFill = lerp(colors.queueActiveFill, colors.steerActiveFill, mix)
                    val energizedFill = if (boost > 0.005f) {
                        val lift = (boost * if (skinTokens.night) 0.22f else 0.14f).coerceIn(0f, 0.30f)
                        val highlightTarget = if (skinTokens.capabilities.floatingChrome) {
                            skinTokens.colors.onAccent.copy(alpha = (baseFill.alpha + 0.08f).coerceAtMost(0.98f))
                        } else {
                            skinTokens.colors.cardBg
                        }
                        lerp(baseFill, highlightTarget, lift)
                    } else {
                        baseFill
                    }
                    drawRoundRect(
                        color = energizedFill,
                        topLeft = Offset(leftPx, topPx),
                        size = Size(thumbW, thumbH),
                        cornerRadius = corner,
                    )

                    if (skinTokens.capabilities.floatingChrome) {
                        val sheenColor = lerp(colors.queueActiveSheen, skinTokens.colors.onAccent, mix)
                        val topSheenAlpha = ((if (skinTokens.night) 0.26f else 0.52f) + boost * 0.18f).coerceIn(0f, 0.74f)
                        drawRoundRect(
                            brush = Brush.verticalGradient(
                                0.0f to sheenColor.copy(alpha = topSheenAlpha),
                                0.55f to Color.Transparent,
                                startY = topPx,
                                endY = topPx + thumbH,
                            ),
                            topLeft = Offset(leftPx, topPx),
                            size = Size(thumbW, thumbH),
                            cornerRadius = corner,
                        )
                    }

                    val steerRim = if (skinTokens.capabilities.floatingChrome) skinTokens.colors.divider else colors.steerActiveFill
                    val baseRim = lerp(colors.queueActiveRim, steerRim, mix)
                    val rimColor = baseRim.copy(alpha = (baseRim.alpha + boost * 0.18f).coerceIn(0f, 0.85f))
                    drawRoundRect(
                        color = rimColor,
                        topLeft = Offset(leftPx, topPx),
                        size = Size(thumbW, thumbH),
                        cornerRadius = corner,
                        style = Stroke(width = 0.65.dp.toPx()),
                    )
                },
            horizontalArrangement = Arrangement.spacedBy(ComposerToolbarMetrics.MODE_TOGGLE_RUNWAY_GAP_DP.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            WorkbenchModels.SendActionKind.entries.forEach { mode ->
                val available = controls.canSelect(mode, hasAttachments)
                val isSelected = selected == mode
                val inactiveTint = if (available) colors.inactiveIcon else colors.inactiveIcon.copy(alpha = 0.42f)
                val desc = stringResource(SendModeMotionSpec.contentDescriptionResFor(mode))
                ComposerMicroTooltipAnchor(
                    tooltipText = stringResource(ComposerMicroTooltipSpec.labelResForSendMode(mode)),
                    paper = !skinTokens.capabilities.floatingChrome,
                    night = skinTokens.night,
                    palette = skinTokens.palette,
                    clickEnabled = available,
                    onClick = {
                        if (!isSelected) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelect(mode)
                        }
                    },
                    modifier = Modifier
                        .fillMaxHeight()
                        .width(ComposerToolbarMetrics.MODE_TOGGLE_ITEM_WIDTH_DP.dp)
                        .clip(modePillShape)
                        .semantics {
                            contentDescription = desc
                            stateDescription = controls.reason(mode, hasAttachments)
                        }
                ) { _ ->
                    when (mode) {
                        WorkbenchModels.SendActionKind.QUEUE -> SendModeHourglassIcon(
                            tint = if (isSelected) colors.queueActiveIcon else inactiveTint,
                            filled = isSelected,
                            tintProvider = {
                                if (!available && !isSelected) {
                                    inactiveTint
                                } else {
                                    val queueMix = (1f - morphState.sampleMorph().colorMix).coerceIn(0f, 1f)
                                    lerp(inactiveTint, colors.queueActiveIcon, queueMix)
                                }
                            },
                            modifier = Modifier
                                .size(ComposerToolbarMetrics.MODE_ICON_SIZE_DP.dp)
                                .graphicsLayer {
                                    val morph = morphState.sampleMorph()
                                    rotationZ = morphState.settledHourglassDeg + morph.hourglassRotationDeg
                                    translationY = morph.hourglassSinkDp * density
                                }
                        )
                        WorkbenchModels.SendActionKind.STEER -> SendModeLightningIcon(
                            tint = if (isSelected) colors.steerActiveIcon else inactiveTint,
                            filled = isSelected,
                            tintProvider = {
                                if (!available && !isSelected) {
                                    inactiveTint
                                } else {
                                    val steerMix = morphState.sampleMorph().colorMix.coerceIn(0f, 1f)
                                    lerp(inactiveTint, colors.steerActiveIcon, steerMix)
                                }
                            },
                            modifier = Modifier
                                .size(ComposerToolbarMetrics.MODE_ICON_SIZE_DP.dp)
                                .graphicsLayer {
                                    val scale = morphState.sampleMorph().lightningScale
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
