package com.lumi.agentpocket

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

internal const val PAD_SPLIT_RATIO_MIN: Float = 0.30f
internal const val PAD_SPLIT_RATIO_MAX: Float = 0.70f
internal const val PAD_SPLIT_RATIO_DEFAULT: Float = 0.50f

internal fun clampPadSplitRatio(ratio: Float): Float {
    if (!ratio.isFinite()) return PAD_SPLIT_RATIO_DEFAULT
    return ratio.coerceIn(PAD_SPLIT_RATIO_MIN, PAD_SPLIT_RATIO_MAX)
}

internal fun applyPadSplitDragDelta(
    currentRatio: Float,
    dragDeltaPx: Float,
    containerWidthPx: Float,
): Float {
    val base = clampPadSplitRatio(currentRatio)
    if (!dragDeltaPx.isFinite() || !containerWidthPx.isFinite() || containerWidthPx <= 0f) {
        return base
    }
    return clampPadSplitRatio(base + dragDeltaPx / containerWidthPx)
}

internal fun formatPadSplitPercent(ratio: Float): String =
    "${(clampPadSplitRatio(ratio) * 100f).roundToInt()}%"

internal enum class PadSecondaryPaneMode {
    CHAT,
    CODE_READER,
}

@Immutable
internal data class PadSplitCodeHost(
    val isSplitActive: Boolean,
    val openInRightSplit: (ReaderSheetRequest) -> Unit,
)

internal val LocalPadSplitCodeHost = compositionLocalOf<PadSplitCodeHost?> { null }

@Immutable
internal data class PadSplitPaneState(
    val isSplitActive: Boolean = false,
    val splitRatio: Float = PAD_SPLIT_RATIO_DEFAULT,
    val secondaryMode: PadSecondaryPaneMode = PadSecondaryPaneMode.CHAT,
    val splitCodeRequest: ReaderSheetRequest? = null,
    val focusedPane: PadPaneSlot = PadPaneSlot.PRIMARY,
) {
    fun withRatio(ratio: Float): PadSplitPaneState =
        copy(splitRatio = clampPadSplitRatio(ratio))

    fun applyDragDelta(dragDeltaPx: Float, containerWidthPx: Float): PadSplitPaneState =
        copy(splitRatio = applyPadSplitDragDelta(splitRatio, dragDeltaPx, containerWidthPx))

    fun resetRatio(): PadSplitPaneState =
        copy(splitRatio = PAD_SPLIT_RATIO_DEFAULT)

    fun openCodeInRightSplit(request: ReaderSheetRequest): PadSplitPaneState = copy(
        isSplitActive = true,
        secondaryMode = PadSecondaryPaneMode.CODE_READER,
        splitCodeRequest = request,
        focusedPane = PadPaneSlot.SECONDARY,
    )

    fun switchSecondaryMode(mode: PadSecondaryPaneMode): PadSplitPaneState = copy(
        secondaryMode = mode,
        focusedPane = if (isSplitActive) PadPaneSlot.SECONDARY else focusedPane,
    )

    fun clearSplitCodeRequest(): PadSplitPaneState = copy(
        splitCodeRequest = null,
    )

    fun handleBack(hasSecondaryChat: Boolean): PadSplitPaneState = when {
        !isSplitActive -> this
        secondaryMode == PadSecondaryPaneMode.CODE_READER -> copy(
            isSplitActive = hasSecondaryChat,
            secondaryMode = PadSecondaryPaneMode.CHAT,
            splitCodeRequest = null,
            focusedPane = if (hasSecondaryChat) PadPaneSlot.SECONDARY else PadPaneSlot.PRIMARY,
        )
        else -> copy(
            isSplitActive = false,
            focusedPane = PadPaneSlot.PRIMARY,
        )
    }
}

internal object PadSplitRatioPrefs {
    private const val PREFS_NAME = "pad_workbench_split_prefs"
    private const val KEY_SPLIT_RATIO = "split_ratio"

    fun load(context: Context?): Float {
        if (context == null) return PAD_SPLIT_RATIO_DEFAULT
        return runCatching {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (!prefs.contains(KEY_SPLIT_RATIO)) {
                PAD_SPLIT_RATIO_DEFAULT
            } else {
                clampPadSplitRatio(prefs.getFloat(KEY_SPLIT_RATIO, PAD_SPLIT_RATIO_DEFAULT))
            }
        }.getOrDefault(PAD_SPLIT_RATIO_DEFAULT)
    }

    fun save(context: Context?, ratio: Float) {
        if (context == null) return
        val clamped = clampPadSplitRatio(ratio)
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putFloat(KEY_SPLIT_RATIO, clamped)
                .apply()
        }
    }
}

/**
 * Draggable vertical split divider between the primary and secondary Pad panes.
 * Supports smooth horizontal drag resizing (30%..70%) and double-tap to snap back to 50%.
 */
@Composable
internal fun PadSplitDragHandle(
    ratio: Float,
    containerWidthPx: () -> Float,
    onRatioChange: (Float) -> Unit,
    onResetRatio: () -> Unit,
    onDragFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalUiSkinTokens.current
    val density = LocalDensity.current
    var isDragging by remember { mutableStateOf(false) }

    val latestRatio by rememberUpdatedState(clampPadSplitRatio(ratio))
    val latestContainerWidthPx by rememberUpdatedState(containerWidthPx)
    val latestOnRatioChange by rememberUpdatedState(onRatioChange)
    val latestOnResetRatio by rememberUpdatedState(onResetRatio)
    val latestOnDragFinished by rememberUpdatedState(onDragFinished)

    val lineColor = if (isDragging) {
        tokens.colors.accent.copy(alpha = if (tokens.night) 0.65f else 0.50f)
    } else {
        tokens.colors.divider
    }
    val gripColor = if (isDragging) tokens.colors.accent else tokens.colors.divider
    val badgeOffsetY = with(density) { (-34).dp.roundToPx() }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .width(14.dp)
            .fillMaxHeight()
            .semantics {
                contentDescription = "拖动调整分屏比例，双击重置为 50%"
            }
            .pointerInput("pad_split_double_tap") {
                detectTapGestures(
                    onDoubleTap = {
                        isDragging = false
                        latestOnResetRatio()
                    },
                )
            }
            .pointerInput("pad_split_horizontal_drag") {
                var dragRatio = PAD_SPLIT_RATIO_DEFAULT
                detectHorizontalDragGestures(
                    onDragStart = {
                        dragRatio = latestRatio
                        isDragging = true
                    },
                    onDragEnd = {
                        isDragging = false
                        latestOnDragFinished()
                    },
                    onDragCancel = {
                        isDragging = false
                        latestOnDragFinished()
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        val next = applyPadSplitDragDelta(
                            currentRatio = dragRatio,
                            dragDeltaPx = dragAmount,
                            containerWidthPx = latestContainerWidthPx(),
                        )
                        dragRatio = next
                        latestOnRatioChange(next)
                    },
                )
            },
    ) {
        Box(
            modifier = Modifier
                .width(0.75.dp)
                .fillMaxHeight()
                .background(lineColor),
        )
        Box(
            modifier = Modifier
                .width(4.dp)
                .height(36.dp)
                .clip(CircleShape)
                .background(gripColor),
        )
        if (isDragging) {
            Popup(
                alignment = Alignment.Center,
                offset = IntOffset(x = 0, y = badgeOffsetY),
                properties = PopupProperties(
                    focusable = false,
                    clippingEnabled = false,
                ),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(tokens.colors.cardBg)
                        .border(0.75.dp, tokens.colors.accent.copy(alpha = 0.55f), CircleShape)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = formatPadSplitPercent(latestRatio),
                        color = tokens.colors.accent,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = tokens.typography.metaFont,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
