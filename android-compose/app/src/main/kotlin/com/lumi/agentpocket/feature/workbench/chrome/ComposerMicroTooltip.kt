package com.lumi.agentpocket

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import com.lumi.agentpocket.core.theme.ProvideAppLanguageLocals
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.kyant.capsule.ContinuousCapsule
import kotlinx.coroutines.delay

/**
 * Unified spacious bottom-toolbar sizing spec shared by Liquid Glass and Paper Journal composers (ISS-164 + ISS-165).
 * Elongated `[⏳ ━━━ ⚡]` mode capsule: 40dp slots + 16dp clear runway = 96dp inner (102dp glass / 101dp paper) × 38dp.
 */
internal object ComposerToolbarMetrics {
    const val ICON_BUTTON_SIZE_DP = 38
    const val LEFT_GROUP_SPACING_DP = 8
    const val RIGHT_GROUP_SPACING_DP = 8
    const val MODE_TOGGLE_HEIGHT_DP = 38
    const val MODE_TOGGLE_ITEM_WIDTH_DP = 40
    const val MODE_TOGGLE_RUNWAY_GAP_DP = 16
    const val MODE_TOGGLE_GLASS_PADDING_DP = 3
    const val MODE_TOGGLE_PAPER_PADDING_DP = 2.5f
    const val MODE_TOGGLE_INNER_WIDTH_DP = MODE_TOGGLE_ITEM_WIDTH_DP * 2 + MODE_TOGGLE_RUNWAY_GAP_DP
    const val MODE_TOGGLE_TOTAL_WIDTH_DP = MODE_TOGGLE_INNER_WIDTH_DP + MODE_TOGGLE_GLASS_PADDING_DP * 2
    val MODE_TOGGLE_SLOT_FRACTION: Float = MODE_TOGGLE_ITEM_WIDTH_DP.toFloat() / MODE_TOGGLE_INNER_WIDTH_DP.toFloat()
    const val MODE_ICON_SIZE_DP = 17.5f
    const val ADD_ICON_SIZE_DP = 19f
    const val EXPAND_ICON_SIZE_DP = 18f
    const val SEND_ICON_SIZE_DP = 18.5f
    const val STOP_GLYPH_SIZE_DP = 12f
    const val TOOLBAR_HORIZONTAL_PADDING_DP = 12
    const val TOOLBAR_VERTICAL_PADDING_DP = 8
}

internal enum class ComposerActionHint {
    ATTACH,
    SLASH,
    EXPAND_EDITOR,
    SEND_MODE_QUEUE,
    SEND_MODE_STEER,
    SEND_MESSAGE,
    STOP_TURN,
}

internal data class ComposerMicroTooltipColors(
    val container: Color,
    val border: Color,
    val text: Color,
)

/**
 * Pure deterministic specification for long-press in-place micro-tooltips on composer icons (ISS-164 / P-U7).
 * Replaces jarring Android system Toasts with crisp, non-focus-stealing contextual bubbles (0 GlassProbe hits).
 */
internal object ComposerMicroTooltipSpec {
    const val AUTO_DISMISS_MS = 1800L
    const val RELEASE_DISMISS_GRACE_MS = 260L

    fun labelFor(hint: ComposerActionHint): String = when (hint) {
        ComposerActionHint.ATTACH -> "添加附件"
        ComposerActionHint.SLASH -> "斜杠命令"
        ComposerActionHint.EXPAND_EDITOR -> "长文编辑"
        ComposerActionHint.SEND_MODE_QUEUE -> "排队等待 · 本轮结束后自动发送"
        ComposerActionHint.SEND_MODE_STEER -> "即时插入 · 立刻引导当前思考"
        ComposerActionHint.SEND_MESSAGE -> "发送消息"
        ComposerActionHint.STOP_TURN -> "停止生成"
    }

    fun labelForSendMode(mode: WorkbenchModels.SendActionKind): String = when (mode) {
        WorkbenchModels.SendActionKind.QUEUE -> labelFor(ComposerActionHint.SEND_MODE_QUEUE)
        WorkbenchModels.SendActionKind.STEER -> labelFor(ComposerActionHint.SEND_MODE_STEER)
    }

    @StringRes
    fun labelResFor(hint: ComposerActionHint): Int = when (hint) {
        ComposerActionHint.ATTACH -> R.string.chat_composer_attach
        ComposerActionHint.SLASH -> R.string.chat_composer_slash
        ComposerActionHint.EXPAND_EDITOR -> R.string.chat_composer_expand_editor
        ComposerActionHint.SEND_MODE_QUEUE -> R.string.chat_send_mode_queue_tooltip
        ComposerActionHint.SEND_MODE_STEER -> R.string.chat_send_mode_steer_tooltip
        ComposerActionHint.SEND_MESSAGE -> R.string.chat_composer_send_message
        ComposerActionHint.STOP_TURN -> R.string.chat_composer_stop_turn
    }

    @StringRes
    fun labelResForSendMode(mode: WorkbenchModels.SendActionKind): Int = when (mode) {
        WorkbenchModels.SendActionKind.QUEUE -> labelResFor(ComposerActionHint.SEND_MODE_QUEUE)
        WorkbenchModels.SendActionKind.STEER -> labelResFor(ComposerActionHint.SEND_MODE_STEER)
    }

    fun resolveColors(paper: Boolean, night: Boolean, palette: String): ComposerMicroTooltipColors {
        if (paper) {
            return ComposerMicroTooltipColors(
                container = JournalPaper.note(night),
                border = JournalPaper.noteEdge(night),
                text = JournalPaper.ink(night),
            )
        }
        val accent = DreamColors.themeAccent(palette, night)
        return if (night) {
            ComposerMicroTooltipColors(
                container = lerp(Color(0xFF0A1222), accent, 0.12f).copy(alpha = 0.94f),
                border = Color.White.copy(alpha = 0.24f),
                text = DreamColors.inkPrimary(nightMode = true, palette = palette),
            )
        } else {
            ComposerMicroTooltipColors(
                container = lerp(Color.White, accent, 0.045f).copy(alpha = 0.95f),
                border = lerp(Color.White, accent, 0.22f).copy(alpha = 0.82f),
                text = DreamColors.inkPrimary(nightMode = false, palette = palette),
            )
        }
    }
}

private class AboveAnchorTooltipPositionProvider(
    private val verticalGapPx: Int,
    private val horizontalMarginPx: Int,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val desiredX = anchorBounds.left + (anchorBounds.width - popupContentSize.width) / 2
        val maxX = (windowSize.width - popupContentSize.width - horizontalMarginPx).coerceAtLeast(horizontalMarginPx)
        val x = desiredX.coerceIn(horizontalMarginPx, maxX)
        val aboveY = anchorBounds.top - popupContentSize.height - verticalGapPx
        val y = if (aboveY >= horizontalMarginPx) aboveY else (anchorBounds.bottom + verticalGapPx)
        return IntOffset(x, y)
    }
}

/**
 * Wraps a composer icon control with 0ms instant single-tap (strictly zero `onDoubleClick`)
 * plus long-press in-place micro-tooltip directly above the button (non-focusable Popup; 0 GlassProbe in Paper).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ComposerMicroTooltipAnchor(
    tooltipText: String,
    paper: Boolean,
    night: Boolean,
    palette: String,
    clickEnabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentAlignment: Alignment = Alignment.Center,
    content: @Composable BoxScope.(pressed: Boolean) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    var tooltipVisible by remember { mutableStateOf(false) }
    var tooltipNonce by remember { mutableIntStateOf(0) }

    LaunchedEffect(tooltipVisible, tooltipNonce) {
        if (!tooltipVisible) return@LaunchedEffect
        delay(ComposerMicroTooltipSpec.AUTO_DISMISS_MS)
        tooltipVisible = false
    }
    LaunchedEffect(tooltipVisible, pressed) {
        if (tooltipVisible && !pressed) {
            delay(ComposerMicroTooltipSpec.RELEASE_DISMISS_GRACE_MS)
            tooltipVisible = false
        }
    }

    val colors = remember(paper, night, palette) {
        ComposerMicroTooltipSpec.resolveColors(paper = paper, night = night, palette = palette)
    }
    val positionProvider = remember(density) {
        AboveAnchorTooltipPositionProvider(
            verticalGapPx = with(density) { 10.dp.roundToPx() },
            horizontalMarginPx = with(density) { 12.dp.roundToPx() },
        )
    }
    val tapIndication = if (!paper && clickEnabled) LocalIndication.current else null

    Box(
        contentAlignment = contentAlignment,
        modifier = modifier.combinedClickable(
            interactionSource = interactionSource,
            indication = tapIndication,
            enabled = true,
            onClick = {
                if (clickEnabled) {
                    tooltipVisible = false
                    onClick()
                }
            },
            onLongClick = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                tooltipVisible = true
                tooltipNonce++
            },
        ),
    ) {
        content(pressed)
        if (tooltipVisible) {
            Popup(
                popupPositionProvider = positionProvider,
                properties = PopupProperties(
                    focusable = false,
                    dismissOnBackPress = false,
                    dismissOnClickOutside = false,
                ),
            ) {
                ProvideAppLanguageLocals {
                var appear by remember(tooltipNonce) { mutableStateOf(false) }
                LaunchedEffect(tooltipNonce) { appear = true }
                AnimatedVisibility(
                    visible = appear,
                    enter = fadeIn(tween(130)) + scaleIn(
                        initialScale = 0.92f,
                        transformOrigin = TransformOrigin(0.5f, 1f),
                        animationSpec = tween(140, easing = FastOutSlowInEasing),
                    ),
                    exit = fadeOut(tween(170)) + scaleOut(
                        targetScale = 0.94f,
                        transformOrigin = TransformOrigin(0.5f, 1f),
                        animationSpec = tween(170),
                    ),
                ) {
                    val bubbleShape = if (paper) RoundedCornerShape(6.dp) else ContinuousCapsule
                    val bubbleMod = if (paper) {
                        Modifier
                            .clip(bubbleShape)
                            .background(colors.container)
                            .border(0.9.dp, colors.border, bubbleShape)
                            .padding(horizontal = 10.dp, vertical = 5.5.dp)
                    } else {
                        Modifier
                            .shadow(
                                elevation = if (night) 8.dp else 6.dp,
                                shape = bubbleShape,
                                ambientColor = Color.Black.copy(alpha = if (night) 0.55f else 0.14f),
                                spotColor = Color.Black.copy(alpha = if (night) 0.65f else 0.18f),
                                clip = false,
                            )
                            .clip(bubbleShape)
                            .background(colors.container)
                            .border(0.75.dp, colors.border, bubbleShape)
                            .padding(horizontal = 11.dp, vertical = 6.dp)
                    }
                    Box(modifier = bubbleMod) {
                        Text(
                            text = tooltipText,
                            fontSize = 11.5.sp,
                            lineHeight = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.text,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                }
            }
        }
    }
}
