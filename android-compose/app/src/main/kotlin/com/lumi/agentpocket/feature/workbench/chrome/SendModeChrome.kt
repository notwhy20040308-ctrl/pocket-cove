package com.lumi.agentpocket

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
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
import androidx.compose.ui.graphics.compositeOver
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
import com.kyant.capsule.ContinuousCapsule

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

    fun resolveGlassColors(night: Boolean, palette: String): SendModeGlassColors {
        val inkMain = DreamColors.inkPrimary(night, palette)
        val inkSub = DreamColors.chatSecondary(night, palette)
        // Warm sand-gold / amber active indicator for Queue (⏳) mode (ISS-166 / P-US):
        // clearly communicates active queued readiness without disabled-grey ambiguity
        // and keeps crisp hue separation from Steer accent across all 4 themes (including Cream).
        val queueFill = if (night) {
            Color(0xFFE8B05C).copy(alpha = 0.26f)
                .compositeOver(Color(0xFF0D1320))
                .copy(alpha = 0.88f)
        } else {
            Color(0xFFFFF0C8).copy(alpha = 0.92f)
        }
        val queueIcon = if (night) Color(0xFFF6CF86) else Color(0xFF6E3D04)
        val queueRim = if (night) {
            Color(0xFFF3C677).copy(alpha = 0.46f)
        } else {
            Color(0xFFD69428).copy(alpha = 0.52f)
        }
        val queueSheen = if (night) Color(0xFFFFE4AE) else Color(0xFFFFF7E2)
        val queueGlow = if (night) Color(0xFFE8B05C) else Color(0xFFE5A93B)
        return SendModeGlassColors(
            trackFill = if (night) Color.White.copy(alpha = 0.085f) else inkMain.copy(alpha = 0.065f),
            trackRim = if (night) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.72f),
            queueActiveFill = queueFill,
            queueActiveIcon = queueIcon,
            queueActiveRim = queueRim,
            queueActiveSheen = queueSheen,
            queueGlowTint = queueGlow,
            steerActiveFill = resolveComposerOrbCore(night = night, palette = palette, active = true),
            steerActiveIcon = Color.White,
            inactiveIcon = inkSub
        )
    }

    /**
     * Pure Paper Journal send-mode stationery palette (ISS-166 / P-US, strictly 0 GlassProbe hits):
     * Warm ochre-gold ink stamp for Queue (⏳) active state vs theme seal stamp for Steer (⚡).
     */
    fun resolvePaperColors(night: Boolean, palette: String): SendModePaperColors {
        val stamp = JournalPaper.stamp(palette, night)
        return SendModePaperColors(
            queueActiveFill = if (night) Color(0xFF3A2C1A) else Color(0xFFF8E8C2),
            queueActiveBorder = if (night) Color(0xFFD9A452).copy(alpha = 0.65f) else Color(0xFFAD741D).copy(alpha = 0.68f),
            queueActiveIcon = if (night) Color(0xFFF4CA7E) else Color(0xFF6D3C03),
            steerActiveFill = stamp,
            steerActiveBorder = stamp,
            steerActiveIcon = JournalPaper.onSeal(night),
            inactiveIcon = JournalPaper.inkMuted(night),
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
 * Elongated pure-icon send mode segmented capsule ([⏳ ━━━ ⚡]) with bidirectional liquid morph physics (ISS-165 / P-UK).
 * Single Animatable(0f) drives 120Hz zero-recomposition `drawBehind` capsule morph + `graphicsLayer` icon kinetics;
 * single tap switches immediately with crisp haptic (zero Android Toast); long press shows in-place micro-tooltip.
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
    if (LocalChatSurfaces.current.isPaperSurface) {
        PaperSendModeStrip(
            controls = controls,
            selected = selected,
            hasAttachments = hasAttachments,
            night = night,
            palette = palette,
            onSelect = onSelect
        )
        return
    }
    val haptics = LocalHapticFeedback.current
    val colors = remember(night, palette) { SendModeMotionSpec.resolveGlassColors(night, palette) }
    val morphState = rememberSendModeThumbMorphState(selected)
    val glowTint = remember(accent) { lerp(accent, Color.White, 0.28f) }

    val containerMod = if (floating) {
        Modifier
            .height(ComposerToolbarMetrics.MODE_TOGGLE_HEIGHT_DP.dp)
            .liquidGlassTier(
                tier = GlassMaterialTier.FLOATING_GEM,
                shape = ContinuousCapsule,
                night = night,
                palette = palette,
                tint = accent,
                surfaceCore = resolveComposerFloatingSurfaceCore(night, palette),
                elevation = if (night) 5.dp else 4.dp
            )
            .composerTopSpecularRim(ContinuousCapsule, night, accent)
            .padding(ComposerToolbarMetrics.MODE_TOGGLE_GLASS_PADDING_DP.dp)
    } else {
        Modifier
            .height(ComposerToolbarMetrics.MODE_TOGGLE_HEIGHT_DP.dp)
            .clip(ContinuousCapsule)
            .glassInlay(colors.trackFill)
            .border(0.5.dp, colors.trackRim, ContinuousCapsule)
            .padding(ComposerToolbarMetrics.MODE_TOGGLE_GLASS_PADDING_DP.dp)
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
                    val radius = minOf(thumbW, thumbH) * 0.5f
                    val corner = CornerRadius(radius, radius)

                    val mix = morph.colorMix.coerceIn(0f, 1f)
                    val boost = morph.glowBoost.coerceAtLeast(0f)
                    val activeGlowTint = lerp(colors.queueGlowTint, glowTint, mix)
                    val restingWarmHalo = if (night) (1f - mix) * 0.15f else (1f - mix) * 0.10f
                    if (boost > 0.005f || restingWarmHalo > 0.005f) {
                        val haloExpand = if (boost > 0.005f) {
                            2.4.dp.toPx() * boost.coerceAtMost(1.25f)
                        } else {
                            1.25.dp.toPx()
                        }
                        val haloAlpha = maxOf(
                            restingWarmHalo,
                            (boost * if (night) 0.34f else 0.24f).coerceIn(0f, 0.44f)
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

                    val baseFill = lerp(colors.queueActiveFill, colors.steerActiveFill, mix)
                    val energizedFill = if (boost > 0.005f) {
                        val lift = (boost * if (night) 0.22f else 0.14f).coerceIn(0f, 0.30f)
                        lerp(baseFill, Color.White.copy(alpha = (baseFill.alpha + 0.08f).coerceAtMost(0.98f)), lift)
                    } else {
                        baseFill
                    }
                    drawRoundRect(
                        color = energizedFill,
                        topLeft = Offset(leftPx, topPx),
                        size = Size(thumbW, thumbH),
                        cornerRadius = corner,
                    )

                    val sheenColor = lerp(colors.queueActiveSheen, Color.White, mix)
                    val topSheenAlpha = ((if (night) 0.26f else 0.52f) + boost * 0.18f).coerceIn(0f, 0.74f)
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
                    val steerRim = Color.White.copy(alpha = if (night) 0.22f else 0.62f)
                    val baseRim = lerp(colors.queueActiveRim, steerRim, mix)
                    val rimColor = baseRim.copy(alpha = (baseRim.alpha + boost * 0.18f).coerceIn(0f, 0.85f))
                    drawRoundRect(
                        color = rimColor,
                        topLeft = Offset(leftPx, topPx),
                        size = Size(thumbW, thumbH),
                        cornerRadius = corner,
                        style = Stroke(width = 0.6.dp.toPx()),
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
                    paper = false,
                    night = night,
                    palette = palette,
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
                        .clip(ContinuousCapsule)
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
