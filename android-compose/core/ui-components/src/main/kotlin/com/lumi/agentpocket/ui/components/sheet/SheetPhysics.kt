package com.lumi.agentpocket.ui.components.sheet

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

public const val SHEET_PAD_FLOATING_CARD_MIN_WIDTH_DP: Int = 840
public const val SHEET_PAD_FLOATING_CARD_CORNER_DP: Float = 24f
public const val SHEET_PAD_MAX_HEIGHT_FRACTION: Float = 0.84f
public const val SHEET_PAD_MIN_MAX_HEIGHT_DP: Float = 360f
public const val SHEET_SHORT_ENTRY_MILLIS: Int = 390
public const val SHEET_DISMISS_MILLIS: Int = 210

public val SheetShortEntryEasing: CubicBezierEasing = CubicBezierEasing(0.18f, 0.94f, 0.26f, 1.0f)
public val SheetShortEntryAnimationSpec = tween<Float>(SHEET_SHORT_ENTRY_MILLIS, easing = SheetShortEntryEasing)

public sealed interface SheetSettleAction {
    public data object Expand : SheetSettleAction

    public data class Peek(val targetOffsetPx: Float) : SheetSettleAction

    public data object Dismiss : SheetSettleAction
}

/**
 * Pure deterministic physics & layout policy for [PocketBottomSheetHost].
 * Zero Android framework / skin / backdrop dependencies so JVM tests pin every threshold directly.
 */
public object SheetPhysics {
    public fun isPadFloatingCard(
        fullBleedTop: Boolean,
        screenWidthDp: Int,
        supportsPadFloatingCard: Boolean = true,
    ): Boolean = supportsPadFloatingCard &&
        !fullBleedTop &&
        screenWidthDp >= SHEET_PAD_FLOATING_CARD_MIN_WIDTH_DP

    public fun resolveEffectiveCornerRadius(
        specCornerRadius: Dp,
        defaultTopCorner: Dp,
        isPadFloatingCard: Boolean,
    ): Dp = when {
        isPadFloatingCard -> SHEET_PAD_FLOATING_CARD_CORNER_DP.dp
        specCornerRadius != Dp.Unspecified -> specCornerRadius
        else -> defaultTopCorner
    }

    public fun resolvePeekOffsetPx(
        sheetHeightPx: Float,
        peekFraction: Float?,
    ): Float {
        if (peekFraction == null || sheetHeightPx <= 1f) return 0f
        return (sheetHeightPx * (1f - peekFraction.coerceIn(0.35f, 0.92f))).coerceAtLeast(0f)
    }

    public fun resolveEntranceStartOffsetPx(
        sheetHeightPx: Float,
        restingOffsetPx: Float,
        entranceTravelPx: Float?,
    ): Float = if (entranceTravelPx == null) {
        sheetHeightPx
    } else {
        restingOffsetPx + entranceTravelPx.coerceIn(0f, (sheetHeightPx - restingOffsetPx) * 0.25f)
    }

    public fun resolveEnteringPanelTint(progress: Float): Float =
        0.35f + 0.65f * progress.coerceIn(0f, 1f)

    public fun resolveEnteringPanelContentAlpha(progress: Float): Float =
        0.72f + 0.28f * progress.coerceIn(0f, 1f)

    public fun resolveScrimAlpha(
        maxScrimAlpha: Float,
        sheetHeightPx: Float,
        offsetPx: Float,
        animateEntranceOnMount: Boolean,
        entryTint: Float,
    ): Float {
        val fraction = when {
            sheetHeightPx > 1f && !offsetPx.isNaN() -> (1f - offsetPx / sheetHeightPx).coerceIn(0f, 1f)
            animateEntranceOnMount -> 0f
            else -> 1f
        }
        return (maxScrimAlpha * fraction * entryTint).coerceIn(0f, 1f)
    }

    public fun resolveSettleAction(
        currentOffsetPx: Float,
        sheetHeightPx: Float,
        velocityY: Float,
        peekFraction: Float?,
    ): SheetSettleAction {
        if (sheetHeightPx <= 1f || currentOffsetPx.isNaN()) return SheetSettleAction.Expand
        val cur = currentOffsetPx.coerceIn(0f, sheetHeightPx)
        val peekOff = resolvePeekOffsetPx(sheetHeightPx, peekFraction)
        val hasPeek = peekFraction != null && peekOff > 24f

        return when {
            velocityY > 2200f -> SheetSettleAction.Dismiss
            velocityY > 1050f -> {
                if (hasPeek && cur < peekOff - 24f) {
                    SheetSettleAction.Peek(peekOff)
                } else {
                    SheetSettleAction.Dismiss
                }
            }
            velocityY < -900f -> SheetSettleAction.Expand
            !hasPeek -> {
                if (cur > sheetHeightPx * 0.28f) {
                    SheetSettleAction.Dismiss
                } else {
                    SheetSettleAction.Expand
                }
            }
            else -> {
                val dismissThreshold = peekOff + (sheetHeightPx - peekOff) * 0.34f
                val expandThreshold = peekOff * 0.52f
                when {
                    cur > dismissThreshold -> SheetSettleAction.Dismiss
                    cur < expandThreshold -> SheetSettleAction.Expand
                    else -> SheetSettleAction.Peek(peekOff)
                }
            }
        }
    }

    public fun resolvePadMaxHeightDp(screenHeightDp: Int): Dp =
        (screenHeightDp * SHEET_PAD_MAX_HEIGHT_FRACTION).coerceAtLeast(SHEET_PAD_MIN_MAX_HEIGHT_DP).dp
}
