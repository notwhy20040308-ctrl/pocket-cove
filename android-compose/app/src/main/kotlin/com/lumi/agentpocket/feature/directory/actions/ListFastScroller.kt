package com.lumi.agentpocket

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import com.lumi.agentpocket.ui.components.scroll.PocketFastScrollHitWidth
import com.lumi.agentpocket.ui.components.scroll.PocketFastScrollMath
import com.lumi.agentpocket.ui.components.scroll.PocketLazyListFastScroller
import com.lumi.agentpocket.ui.components.scroll.PocketPixelFastScroller
import com.lumi.agentpocket.ui.components.scroll.PocketScrollStateFastScrollMath
import com.lumi.agentpocket.ui.components.scroll.PocketScrollStateFastScroller
import com.lumi.agentpocket.ui.components.scroll.shouldShowPocketFastScroller
import com.lumi.agentpocket.ui.components.scroll.shouldShowPocketOverflowFastScroller
import com.lumi.agentpocket.ui.contract.scroll.UiFastScrollPreview
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

internal val FastScrollHitWidth: Dp = PocketFastScrollHitWidth

internal fun LazyListState.showFastScroller(rowCount: Int): Boolean =
    shouldShowPocketFastScroller(rowCount)

internal fun LazyListState.showOverflowFastScroller(
    rowCount: Int = layoutInfo.totalItemsCount,
    minItems: Int = FastScrollMath.MIN_OVERFLOW_ITEMS_FOR_SCROLLER,
): Boolean = shouldShowPocketOverflowFastScroller(
    rowCount = rowCount,
    minItems = minItems,
)

internal object FastScrollMath {
    const val MIN_ITEMS_FOR_SCROLLER = PocketFastScrollMath.MIN_ITEMS_FOR_SCROLLER
    const val MIN_OVERFLOW_ITEMS_FOR_SCROLLER = PocketFastScrollMath.MIN_OVERFLOW_ITEMS_FOR_SCROLLER

    fun shouldShow(totalItems: Int, overflows: Boolean): Boolean =
        PocketFastScrollMath.shouldShow(totalItems = totalItems, overflows = overflows)

    fun shouldShowOverflow(
        totalItems: Int,
        overflows: Boolean,
        minItems: Int = MIN_OVERFLOW_ITEMS_FOR_SCROLLER,
    ): Boolean = PocketFastScrollMath.shouldShowOverflow(
        totalItems = totalItems,
        overflows = overflows,
        minItems = minItems,
    )

    fun fractionForScroll(firstVisibleIndex: Int, visibleCount: Int, totalItems: Int): Float =
        PocketFastScrollMath.fractionForScroll(
            firstVisibleIndex = firstVisibleIndex,
            visibleCount = visibleCount,
            totalItems = totalItems,
        )

    fun targetRowIndexForFraction(fraction: Float, totalItems: Int): Int =
        PocketFastScrollMath.targetRowIndexForFraction(fraction = fraction, totalItems = totalItems)

    fun lazyListIndexForRow(rowIndex: Int, hasHeaderRow: Boolean): Int =
        PocketFastScrollMath.lazyListIndexForRow(rowIndex = rowIndex, hasHeaderRow = hasHeaderRow)

    fun thumbOffsetPx(fraction: Float, trackHeightPx: Float, thumbHeightPx: Float): Float =
        PocketFastScrollMath.thumbOffsetPx(
            fraction = fraction,
            trackHeightPx = trackHeightPx,
            thumbHeightPx = thumbHeightPx,
        )
}

internal object ScrollStateFastScrollMath {
    fun shouldShow(maxValuePx: Int, minOverflowPx: Int = 1): Boolean =
        PocketScrollStateFastScrollMath.shouldShow(maxValuePx = maxValuePx, minOverflowPx = minOverflowPx)

    fun fractionForScroll(valuePx: Int, maxValuePx: Int): Float =
        PocketScrollStateFastScrollMath.fractionForScroll(valuePx = valuePx, maxValuePx = maxValuePx)

    fun targetScrollPxForFraction(fraction: Float, maxValuePx: Int): Int =
        PocketScrollStateFastScrollMath.targetScrollPxForFraction(fraction = fraction, maxValuePx = maxValuePx)

    fun thumbOffsetPx(fraction: Float, trackHeightPx: Float, thumbHeightPx: Float): Float =
        PocketScrollStateFastScrollMath.thumbOffsetPx(
            fraction = fraction,
            trackHeightPx = trackHeightPx,
            thumbHeightPx = thumbHeightPx,
        )

    fun fractionFromPointerY(yPx: Float, trackHeightPx: Float, thumbHeightPx: Float): Float =
        PocketScrollStateFastScrollMath.fractionFromPointerY(
            yPx = yPx,
            trackHeightPx = trackHeightPx,
            thumbHeightPx = thumbHeightPx,
        )
}

internal data class FastScrollPreview(val position: String, val title: String, val detail: String = "")

internal fun FastScrollPreview.toUiFastScrollPreview(): UiFastScrollPreview = UiFastScrollPreview(
    position = position,
    title = title,
    detail = detail,
)

@Composable
private fun ProvideAdaptedFastScrollSkin(
    night: Boolean,
    palette: String?,
    ink: Color?,
    secondary: Color,
    accent: Color,
    content: @Composable () -> Unit,
) {
    val activeUiTokens = LocalUiSkinTokens.current
    val activeUiProvider = LocalUiSurfaceProvider.current
    val activePocketTokens = LocalPocketSkinTokens.current
    val activePocketProvider = LocalPocketSurfaceProvider.current
    val effectivePalette = palette ?: activeUiTokens.palette

    val matchesActiveSkin = activeUiTokens.skinId == activePocketProvider.skinId &&
        activeUiProvider.skinId == activePocketProvider.skinId &&
        activeUiTokens.night == night &&
        activeUiTokens.palette == effectivePalette &&
        (ink == null || activeUiTokens.colors.inkPrimary == ink) &&
        activeUiTokens.colors.inkSecondary == secondary &&
        activeUiTokens.colors.accent == accent
    if (matchesActiveSkin) {
        content()
        return
    }

    val needsTokenResolve = activePocketTokens.skinId != activePocketProvider.skinId ||
        activePocketTokens.night != night ||
        activePocketTokens.palette != effectivePalette
    val basePocketTokens = if (needsTokenResolve) {
        remember(activePocketProvider, night, effectivePalette) {
            activePocketProvider.resolveTokens(night = night, palette = effectivePalette)
        }
    } else {
        activePocketTokens
    }
    val baseUiTokens = if (needsTokenResolve || activeUiTokens.skinId != basePocketTokens.skinId) {
        remember(basePocketTokens) { basePocketTokens.toUiSkinTokens() }
    } else {
        activeUiTokens
    }
    val uiProvider = if (activeUiProvider.skinId != activePocketProvider.skinId) {
        rememberUiSurfaceProviderAdapter(activePocketProvider)
    } else {
        activeUiProvider
    }

    val adaptedUiTokens = remember(baseUiTokens, ink, secondary, accent) {
        baseUiTokens.copy(
            colors = baseUiTokens.colors.copy(
                inkPrimary = ink ?: baseUiTokens.colors.inkPrimary,
                inkSecondary = secondary,
                accent = accent,
            ),
        )
    }

    CompositionLocalProvider(
        LocalPocketSkinTokens provides basePocketTokens,
        LocalUiSkinTokens provides adaptedUiTokens,
        LocalUiSurfaceProvider provides uiProvider,
        content = content,
    )
}

/**
 * Thin `:app` compatibility adapter delegating to `:core:ui-components` [PocketLazyListFastScroller].
 * Strictly zero `GlassProbe` hits on non-backdrop skins.
 */
@Composable
internal fun ListFastScroller(
    rowCount: Int,
    description: String,
    previewAt: (Int) -> FastScrollPreview?,
    listState: LazyListState,
    hasHeaderRow: Boolean,
    @Suppress("UNUSED_PARAMETER") paper: Boolean = false,
    night: Boolean,
    palette: String,
    ink: Color,
    secondary: Color,
    accent: Color,
    onScrubbingChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    ProvideAdaptedFastScrollSkin(
        night = night,
        palette = palette,
        ink = ink,
        secondary = secondary,
        accent = accent,
    ) {
        PocketLazyListFastScroller(
            rowCount = rowCount,
            description = description,
            previewAt = { index -> previewAt(index)?.toUiFastScrollPreview() },
            listState = listState,
            hasHeaderRow = hasHeaderRow,
            onScrubbingChange = onScrubbingChange,
            modifier = modifier,
            hitWidth = FastScrollHitWidth,
        )
    }
}

/**
 * Thin `:app` compatibility adapter delegating to `:core:ui-components` [PocketScrollStateFastScroller].
 */
@Composable
internal fun ScrollStateFastScroller(
    scrollState: ScrollState,
    description: String,
    @Suppress("UNUSED_PARAMETER") paper: Boolean = false,
    night: Boolean,
    secondary: Color,
    accent: Color,
    minOverflowPx: Int = 1,
    onScrubbingChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
    hitWidth: Dp = FastScrollHitWidth,
) {
    ProvideAdaptedFastScrollSkin(
        night = night,
        palette = null,
        ink = null,
        secondary = secondary,
        accent = accent,
    ) {
        PocketScrollStateFastScroller(
            scrollState = scrollState,
            description = description,
            minOverflowPx = minOverflowPx,
            onScrubbingChange = onScrubbingChange,
            modifier = modifier,
            hitWidth = hitWidth,
        )
    }
}

/**
 * Thin `:app` compatibility adapter delegating to `:core:ui-components` [PocketPixelFastScroller].
 */
@Composable
internal fun PixelFastScroller(
    scrollKey: Any,
    description: String,
    @Suppress("UNUSED_PARAMETER") paper: Boolean = false,
    night: Boolean,
    secondary: Color,
    accent: Color,
    position: () -> Float,
    openScrub: () -> suspend (Float) -> Unit,
    modifier: Modifier = Modifier,
    onScrubbingChange: (Boolean) -> Unit = {},
    hitWidth: Dp = FastScrollHitWidth,
    requireThumbHit: Boolean = false,
) {
    ProvideAdaptedFastScrollSkin(
        night = night,
        palette = null,
        ink = null,
        secondary = secondary,
        accent = accent,
    ) {
        PocketPixelFastScroller(
            scrollKey = scrollKey,
            description = description,
            position = position,
            openScrub = openScrub,
            modifier = modifier,
            onScrubbingChange = onScrubbingChange,
            hitWidth = hitWidth,
            requireThumbHit = requireThumbHit,
        )
    }
}
