package com.lumi.agentpocket.ui.components

import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.ui.components.controls.PocketButtonTone
import com.lumi.agentpocket.ui.components.controls.resolvePocketButtonStyle
import com.lumi.agentpocket.ui.components.controls.resolvePocketSliderPalette
import com.lumi.agentpocket.ui.components.controls.resolvePocketSwitchPalette
import com.lumi.agentpocket.ui.components.layout.PocketMasterDetailLayoutMode
import com.lumi.agentpocket.ui.components.layout.resolvePocketMasterDetailMode
import com.lumi.agentpocket.ui.components.scroll.PocketFastScrollMath
import com.lumi.agentpocket.ui.components.scroll.PocketScrollStateFastScrollMath
import com.lumi.agentpocket.ui.contract.scroll.UiFastScrollSide
import com.lumi.agentpocket.ui.contract.scroll.resolveUiFastScrollPlacement
import com.lumi.agentpocket.ui.contract.scroll.resolveUiFastScrollSide
import com.lumi.agentpocket.ui.contract.tokens.FallbackUiSkinTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketComponentsBehaviorTest {

    @Test
    fun fastScrollMathVisibilityThresholdsAndOverflowRules() {
        assertEquals(6, PocketFastScrollMath.MIN_ITEMS_FOR_SCROLLER)
        assertEquals(2, PocketFastScrollMath.MIN_OVERFLOW_ITEMS_FOR_SCROLLER)

        assertFalse(PocketFastScrollMath.shouldShow(totalItems = 5, overflows = true))
        assertFalse(PocketFastScrollMath.shouldShow(totalItems = 6, overflows = false))
        assertTrue(PocketFastScrollMath.shouldShow(totalItems = 6, overflows = true))

        assertFalse(PocketFastScrollMath.shouldShowOverflow(totalItems = 1, overflows = true))
        assertFalse(PocketFastScrollMath.shouldShowOverflow(totalItems = 2, overflows = false))
        assertTrue(PocketFastScrollMath.shouldShowOverflow(totalItems = 2, overflows = true))
        assertFalse(PocketFastScrollMath.shouldShowOverflow(totalItems = 2, overflows = true, minItems = 3))
        assertTrue(PocketFastScrollMath.shouldShowOverflow(totalItems = 3, overflows = true, minItems = 3))
        assertTrue(PocketFastScrollMath.shouldShowOverflow(totalItems = 1, overflows = true, minItems = 0))
    }

    @Test
    fun fastScrollMathFractionRowMappingAndThumbOffset() {
        assertEquals(0f, PocketFastScrollMath.fractionForScroll(firstVisibleIndex = 0, visibleCount = 4, totalItems = 1), 1e-5f)
        assertEquals(0f, PocketFastScrollMath.fractionForScroll(firstVisibleIndex = 0, visibleCount = 4, totalItems = 10), 1e-5f)
        assertEquals(0.5f, PocketFastScrollMath.fractionForScroll(firstVisibleIndex = 3, visibleCount = 4, totalItems = 10), 1e-5f)
        assertEquals(1f, PocketFastScrollMath.fractionForScroll(firstVisibleIndex = 6, visibleCount = 4, totalItems = 10), 1e-5f)
        assertEquals(1f, PocketFastScrollMath.fractionForScroll(firstVisibleIndex = 12, visibleCount = 4, totalItems = 10), 1e-5f)
        assertEquals(0f, PocketFastScrollMath.fractionForScroll(firstVisibleIndex = -2, visibleCount = 0, totalItems = 10), 1e-5f)

        assertEquals(0, PocketFastScrollMath.targetRowIndexForFraction(0.8f, totalItems = 1))
        assertEquals(0, PocketFastScrollMath.targetRowIndexForFraction(-0.5f, totalItems = 11))
        assertEquals(5, PocketFastScrollMath.targetRowIndexForFraction(0.5f, totalItems = 11))
        assertEquals(10, PocketFastScrollMath.targetRowIndexForFraction(1.4f, totalItems = 11))

        assertEquals(0, PocketFastScrollMath.lazyListIndexForRow(-3, hasHeaderRow = false))
        assertEquals(1, PocketFastScrollMath.lazyListIndexForRow(-3, hasHeaderRow = true))
        assertEquals(4, PocketFastScrollMath.lazyListIndexForRow(4, hasHeaderRow = false))
        assertEquals(5, PocketFastScrollMath.lazyListIndexForRow(4, hasHeaderRow = true))

        assertEquals(0f, PocketFastScrollMath.thumbOffsetPx(0f, trackHeightPx = 300f, thumbHeightPx = 50f), 1e-5f)
        assertEquals(125f, PocketFastScrollMath.thumbOffsetPx(0.5f, trackHeightPx = 300f, thumbHeightPx = 50f), 1e-5f)
        assertEquals(250f, PocketFastScrollMath.thumbOffsetPx(1f, trackHeightPx = 300f, thumbHeightPx = 50f), 1e-5f)
        assertEquals(250f, PocketFastScrollMath.thumbOffsetPx(1.5f, trackHeightPx = 300f, thumbHeightPx = 50f), 1e-5f)
        assertEquals(0f, PocketFastScrollMath.thumbOffsetPx(0.5f, trackHeightPx = 40f, thumbHeightPx = 50f), 1e-5f)
    }

    @Test
    fun scrollStateFastScrollMathHandlesOverflowScrollPxAndPointerMapping() {
        assertFalse(PocketScrollStateFastScrollMath.shouldShow(maxValuePx = 0))
        assertTrue(PocketScrollStateFastScrollMath.shouldShow(maxValuePx = 1))
        assertFalse(PocketScrollStateFastScrollMath.shouldShow(maxValuePx = 39, minOverflowPx = 40))
        assertTrue(PocketScrollStateFastScrollMath.shouldShow(maxValuePx = 40, minOverflowPx = 40))
        assertTrue(PocketScrollStateFastScrollMath.shouldShow(maxValuePx = 1, minOverflowPx = 0))

        assertEquals(0f, PocketScrollStateFastScrollMath.fractionForScroll(valuePx = 50, maxValuePx = 0), 1e-5f)
        assertEquals(0f, PocketScrollStateFastScrollMath.fractionForScroll(valuePx = -10, maxValuePx = 200), 1e-5f)
        assertEquals(0.25f, PocketScrollStateFastScrollMath.fractionForScroll(valuePx = 50, maxValuePx = 200), 1e-5f)
        assertEquals(1f, PocketScrollStateFastScrollMath.fractionForScroll(valuePx = 250, maxValuePx = 200), 1e-5f)

        assertEquals(0, PocketScrollStateFastScrollMath.targetScrollPxForFraction(0.5f, maxValuePx = 0))
        assertEquals(0, PocketScrollStateFastScrollMath.targetScrollPxForFraction(-0.2f, maxValuePx = 200))
        assertEquals(100, PocketScrollStateFastScrollMath.targetScrollPxForFraction(0.5f, maxValuePx = 200))
        assertEquals(200, PocketScrollStateFastScrollMath.targetScrollPxForFraction(1.2f, maxValuePx = 200))

        assertEquals(
            PocketFastScrollMath.thumbOffsetPx(0.4f, trackHeightPx = 400f, thumbHeightPx = 50f),
            PocketScrollStateFastScrollMath.thumbOffsetPx(0.4f, trackHeightPx = 400f, thumbHeightPx = 50f),
            1e-5f,
        )

        assertEquals(0f, PocketScrollStateFastScrollMath.fractionFromPointerY(yPx = 0f, trackHeightPx = 250f, thumbHeightPx = 50f), 1e-5f)
        assertEquals(0f, PocketScrollStateFastScrollMath.fractionFromPointerY(yPx = 25f, trackHeightPx = 250f, thumbHeightPx = 50f), 1e-5f)
        assertEquals(0.5f, PocketScrollStateFastScrollMath.fractionFromPointerY(yPx = 125f, trackHeightPx = 250f, thumbHeightPx = 50f), 1e-5f)
        assertEquals(1f, PocketScrollStateFastScrollMath.fractionFromPointerY(yPx = 225f, trackHeightPx = 250f, thumbHeightPx = 50f), 1e-5f)
        assertEquals(1f, PocketScrollStateFastScrollMath.fractionFromPointerY(yPx = 300f, trackHeightPx = 250f, thumbHeightPx = 50f), 1e-5f)
    }

    @Test
    fun masterDetailModeResolutionRespectsWidthBreakpoints() {
        assertEquals(PocketMasterDetailLayoutMode.SINGLE_PANE, resolvePocketMasterDetailMode(659f))
        assertEquals(PocketMasterDetailLayoutMode.SINGLE_PANE, resolvePocketMasterDetailMode(659.9f))
        assertEquals(PocketMasterDetailLayoutMode.TWO_PANE, resolvePocketMasterDetailMode(660f))
        assertEquals(PocketMasterDetailLayoutMode.TWO_PANE, resolvePocketMasterDetailMode(840f))
        assertEquals(PocketMasterDetailLayoutMode.TWO_PANE, resolvePocketMasterDetailMode(940f))

        assertEquals(PocketMasterDetailLayoutMode.SINGLE_PANE, resolvePocketMasterDetailMode(700f, minTwoPaneWidthDp = 720f))
        assertEquals(PocketMasterDetailLayoutMode.TWO_PANE, resolvePocketMasterDetailMode(720f, minTwoPaneWidthDp = 720f))
        assertEquals(PocketMasterDetailLayoutMode.SINGLE_PANE, resolvePocketMasterDetailMode(Float.NaN))
        assertEquals(PocketMasterDetailLayoutMode.SINGLE_PANE, resolvePocketMasterDetailMode(Float.NEGATIVE_INFINITY))
    }

    @Test
    fun switchAndSliderPalettesBindSkinTokensAndHonorAccentOverride() {
        val tokens = FallbackUiSkinTokens
        val defaultSwitch = resolvePocketSwitchPalette(tokens)
        assertEquals(tokens.colors.accent, defaultSwitch.checkedTrack)
        assertEquals(tokens.colors.onAccent, defaultSwitch.checkedThumb)
        assertEquals(tokens.colors.insetBg, defaultSwitch.uncheckedTrack)
        assertEquals(tokens.colors.divider, defaultSwitch.uncheckedBorder)

        val customAccent = Color(0xFF336699)
        val overriddenSwitch = resolvePocketSwitchPalette(tokens, accentOverride = customAccent)
        assertEquals(customAccent, overriddenSwitch.checkedTrack)
        assertEquals(customAccent, overriddenSwitch.checkedBorder)

        val defaultSlider = resolvePocketSliderPalette(tokens)
        assertEquals(tokens.colors.accent, defaultSlider.thumb)
        assertEquals(tokens.colors.accent, defaultSlider.activeTrack)
        assertEquals(tokens.colors.divider, defaultSlider.inactiveTrack)

        val overriddenSlider = resolvePocketSliderPalette(tokens, accentOverride = customAccent)
        assertEquals(customAccent, overriddenSlider.thumb)
        assertEquals(customAccent, overriddenSlider.activeTrack)
    }

    @Test
    fun buttonStylesReflectAllTonesAndDisabledState() {
        val tokens = FallbackUiSkinTokens
        val primary = resolvePocketButtonStyle(PocketButtonTone.PRIMARY, tokens, enabled = true)
        assertEquals(tokens.colors.accent, primary.primaryFill)
        assertEquals(tokens.colors.onAccent, primary.contentColor)
        assertTrue(primary.surfaceActive)

        val disabledPrimary = resolvePocketButtonStyle(PocketButtonTone.PRIMARY, tokens, enabled = false)
        assertTrue(disabledPrimary.primaryFill.alpha < primary.primaryFill.alpha)

        val secondary = resolvePocketButtonStyle(PocketButtonTone.SECONDARY, tokens, enabled = true)
        assertEquals(tokens.colors.inkPrimary, secondary.contentColor)
        assertFalse(secondary.surfaceActive)

        val tintedSecondary = resolvePocketButtonStyle(
            PocketButtonTone.SECONDARY,
            tokens,
            enabled = true,
            accentOverride = tokens.colors.live,
        )
        assertEquals(tokens.colors.live, tintedSecondary.contentColor)
        assertTrue(tintedSecondary.surfaceActive)

        val ghost = resolvePocketButtonStyle(PocketButtonTone.GHOST, tokens, enabled = true)
        assertEquals(tokens.colors.inkSecondary, ghost.contentColor)
        assertFalse(ghost.surfaceActive)

        val danger = resolvePocketButtonStyle(PocketButtonTone.DANGER, tokens, enabled = true)
        assertEquals(tokens.colors.danger, danger.contentColor)
        assertEquals(tokens.colors.danger, danger.surfaceTint)
        assertTrue(danger.surfaceActive)
    }

    @Test
    fun fastScrollPlacementOpposesEdgeHandleAndFlipsBubbleAndGutter() {
        val leftSide = resolveUiFastScrollSide(edgeHandleLeft = false)
        val rightSide = resolveUiFastScrollSide(edgeHandleLeft = true)
        assertEquals(UiFastScrollSide.LEFT, leftSide)
        assertEquals(UiFastScrollSide.RIGHT, rightSide)

        val leftPlacement = resolveUiFastScrollPlacement(leftSide)
        assertEquals(Alignment.CenterStart, leftPlacement.railBoxAlignment)
        assertEquals(Alignment.TopStart, leftPlacement.bubbleAlignment)
        assertEquals(30f, leftPlacement.bubbleOffsetXPx(hitWidthPx = 26f, gapPx = 4f), 1e-5f)
        assertEquals(12.dp, leftPlacement.startEdgePadding(12.dp))
        assertEquals(0.dp, leftPlacement.endEdgePadding(12.dp))
        val leftGutter = leftPlacement.gutterDragBounds(viewportWidthPx = 400f, hitWidthPx = 26f)
        assertEquals(0f, leftGutter.leftPx, 1e-5f)
        assertEquals(26f, leftGutter.rightPx, 1e-5f)

        val rightPlacement = resolveUiFastScrollPlacement(rightSide)
        assertEquals(Alignment.CenterEnd, rightPlacement.railBoxAlignment)
        assertEquals(Alignment.TopEnd, rightPlacement.bubbleAlignment)
        assertEquals(-30f, rightPlacement.bubbleOffsetXPx(hitWidthPx = 26f, gapPx = 4f), 1e-5f)
        assertEquals(0.dp, rightPlacement.startEdgePadding(12.dp))
        assertEquals(12.dp, rightPlacement.endEdgePadding(12.dp))
        val rightGutter = rightPlacement.gutterDragBounds(viewportWidthPx = 400f, hitWidthPx = 26f)
        assertEquals(374f, rightGutter.leftPx, 1e-5f)
        assertEquals(400f, rightGutter.rightPx, 1e-5f)
        assertFalse(leftGutter.overlaps(rightGutter))
    }
}
