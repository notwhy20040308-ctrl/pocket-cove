package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal const val HOME_SESSIONS_PAGE_LIMIT = 5

/**
 * Single-parameter policy deciding whether a Home 3-tab page needs internal vertical scrolling
 * and nested-scroll isolation. Uses the same [visibleRowLimit] (default [HOME_SESSIONS_PAGE_LIMIT])
 * that sizes the fixed viewport:
 * - `itemCount <= visibleRowLimit`: all rows already fit inside the viewport, so vertical drags
 *   and flings pass straight through to the outer Home page & PullToRefresh.
 * - `itemCount > visibleRowLimit`: the inner list scrolls internally and traps residual vertical
 *   scroll/fling so scrolling sessions never drags the outer Home page.
 */
internal fun shouldIsolateHomeSessionsVerticalScroll(
    itemCount: Int,
    visibleRowLimit: Int = HOME_SESSIONS_PAGE_LIMIT
): Boolean = itemCount > visibleRowLimit.coerceAtLeast(1)

internal object HomeSessionsFixedHeightSpec {
    const val MIN_FONT_SCALE = 0.85f
    const val MAX_FONT_SCALE = 2.20f

    // Liquid Glass row: vertical padding (7.5*2) + title (18sp) + gap (1.5dp) + preview (15sp) + font metrics buffer
    const val GLASS_VERTICAL_PADDING_DP = 15f
    const val GLASS_ROW_GAP_DP = 1.5f
    const val GLASS_TITLE_LINE_HEIGHT_SP = 18f
    const val GLASS_PREVIEW_LINE_HEIGHT_SP = 15f
    const val GLASS_ROW_METRICS_BUFFER_DP = 2.5f
    const val GLASS_MIN_ROW_HEIGHT_DP = 48f
    const val GLASS_DIVIDER_THICKNESS_DP = 0.55f

    // Paper Journal row: vertical padding (9.5*2) + title (19sp) + gap (2dp) + preview (16sp) + font metrics buffer
    const val PAPER_VERTICAL_PADDING_DP = 19f
    const val PAPER_ROW_GAP_DP = 2f
    const val PAPER_TITLE_LINE_HEIGHT_SP = 19f
    const val PAPER_PREVIEW_LINE_HEIGHT_SP = 16f
    const val PAPER_ROW_METRICS_BUFFER_DP = 2.5f
    const val PAPER_MIN_ROW_HEIGHT_DP = 52f
    const val PAPER_DIVIDER_THICKNESS_DP = 0.65f
}

/**
 * Pure deterministic fixed body height (in dp) for the Home 3-tab `HorizontalPager` (ISS-166 / P-UO).
 * Always reserves exact vertical room for [rowCount] full session rows + dividers at the active
 * `LocalDensity.current.fontScale` so swiping between `置顶 / 最近 / 运行中` (5 rows <-> 1 row <-> 0 rows)
 * or live running tasks settling to 0 never shifts `平台与额度` or `热图回顾` by even 1 pixel.
 */
internal fun resolveHomeSessionsFixedBodyHeightDp(
    fontScale: Float,
    tokens: UiSkinTokens,
    rowCount: Int = HOME_SESSIONS_PAGE_LIMIT
): Float {
    val safeRows = rowCount.coerceAtLeast(1)
    val safeScale = if (fontScale.isFinite()) {
        fontScale.coerceIn(HomeSessionsFixedHeightSpec.MIN_FONT_SCALE, HomeSessionsFixedHeightSpec.MAX_FONT_SCALE)
    } else {
        1.0f
    }
    val rowHeight = if (!tokens.capabilities.floatingChrome) {
        val raw = HomeSessionsFixedHeightSpec.PAPER_VERTICAL_PADDING_DP +
            HomeSessionsFixedHeightSpec.PAPER_ROW_GAP_DP +
            (HomeSessionsFixedHeightSpec.PAPER_TITLE_LINE_HEIGHT_SP + HomeSessionsFixedHeightSpec.PAPER_PREVIEW_LINE_HEIGHT_SP) * safeScale +
            HomeSessionsFixedHeightSpec.PAPER_ROW_METRICS_BUFFER_DP
        raw.coerceAtLeast(HomeSessionsFixedHeightSpec.PAPER_MIN_ROW_HEIGHT_DP)
    } else {
        val raw = HomeSessionsFixedHeightSpec.GLASS_VERTICAL_PADDING_DP +
            HomeSessionsFixedHeightSpec.GLASS_ROW_GAP_DP +
            (HomeSessionsFixedHeightSpec.GLASS_TITLE_LINE_HEIGHT_SP + HomeSessionsFixedHeightSpec.GLASS_PREVIEW_LINE_HEIGHT_SP) * safeScale +
            HomeSessionsFixedHeightSpec.GLASS_ROW_METRICS_BUFFER_DP
        raw.coerceAtLeast(HomeSessionsFixedHeightSpec.GLASS_MIN_ROW_HEIGHT_DP)
    }
    val dividerThickness = if (!tokens.capabilities.floatingChrome) {
        HomeSessionsFixedHeightSpec.PAPER_DIVIDER_THICKNESS_DP
    } else {
        HomeSessionsFixedHeightSpec.GLASS_DIVIDER_THICKNESS_DP
    }
    val total = rowHeight * safeRows + dividerThickness * (safeRows - 1)
    return ceil(total * 2f) / 2f
}

internal fun resolveHomeSessionsFixedBodyHeightDp(
    fontScale: Float,
    paper: Boolean,
    rowCount: Int = HOME_SESSIONS_PAGE_LIMIT
): Float = resolveHomeSessionsFixedBodyHeightDp(
    fontScale = fontScale,
    tokens = BuiltInSkinsBootstrap.resolveSkinTokens(editorialSurface = paper, night = false),
    rowCount = rowCount,
)

internal enum class HomeSessionsTab(val pageIndex: Int, val label: String) {
    PINNED(0, "置顶"),
    RECENT(1, "最近"),
    RUNNING(2, "运行中");

    companion object {
        const val DEFAULT_INDEX = 1

        fun fromIndex(index: Int): HomeSessionsTab =
            entries.firstOrNull { it.pageIndex == index } ?: RECENT
    }
}

internal object HomeSessionsCopy {
    const val EMPTY_PINNED = "长按任意会话或点聊天右上角 ⋯ 即可置顶"
    const val EMPTY_RECENT = "暂无最近会话"
    const val EMPTY_RUNNING = "当前无运行中任务"
}

internal val homePinnedOrder = compareByDescending<SessionProjection> { it.pinnedAt }
    .thenByDescending { it.timestampMs }
    .thenBy { it.id }

internal val homeRecentOrder = compareByDescending<SessionProjection> { it.timestampMs }
    .thenByDescending { it.updatedAt }
    .thenBy { it.id }

// ISS-193 (P-1F3): Sort running sessions by stable input/turn start time (`turnStartedAt`)
// instead of mutating streaming `timestampMs`, preventing rows from jumping under the user's finger.
internal val homeRunningOrder = compareByDescending<SessionProjection> { it.turnStartedAt.isNotBlank() }
    .thenByDescending { it.turnStartedAt }
    .thenByDescending { if (it.turnStartedAt.isBlank()) it.timestampMs else 0L }
    .thenBy { it.id }

internal fun isHomeRunningSession(session: SessionProjection): Boolean =
    session.status.trim().lowercase(Locale.ROOT) in activeStates

internal data class HomeSessionsTabsProjection(
    val pinnedVisible: List<SessionProjection>,
    val pinnedCount: Int,
    val recentVisible: List<SessionProjection>,
    val recentCount: Int,
    val runningVisible: List<SessionProjection>,
    val runningCount: Int,
    val totalCount: Int
) {
    fun visibleFor(tab: HomeSessionsTab): List<SessionProjection> = when (tab) {
        HomeSessionsTab.PINNED -> pinnedVisible
        HomeSessionsTab.RECENT -> recentVisible
        HomeSessionsTab.RUNNING -> runningVisible
    }

    fun countFor(tab: HomeSessionsTab): Int = when (tab) {
        HomeSessionsTab.PINNED -> pinnedCount
        HomeSessionsTab.RECENT -> recentCount
        HomeSessionsTab.RUNNING -> runningCount
    }

    fun allButtonLabel(): String = if (totalCount > 0) "全部 ($totalCount) ›" else "全部 ›"

    fun compactTabBadge(tab: HomeSessionsTab): String {
        val count = when (tab) {
            HomeSessionsTab.PINNED -> pinnedCount
            HomeSessionsTab.RECENT -> 0
            HomeSessionsTab.RUNNING -> runningCount
        }
        return when {
            count <= 0 -> ""
            count > 99 -> "99+"
            else -> count.toString()
        }
    }
}

internal fun buildHomeSessionsTabsProjection(
    sessions: List<SessionProjection>,
    offline: Boolean = false,
    loading: Boolean = false,
    pageLimit: Int = HOME_SESSIONS_PAGE_LIMIT
): HomeSessionsTabsProjection {
    val deduped = sessions.distinctBy { it.id }
    val pinnedAll = deduped.filter { it.pinned }.sortedWith(homePinnedOrder)
    val recentAll = deduped.sortedWith(homeRecentOrder)
    val runningAll = if (offline || loading) {
        emptyList()
    } else {
        deduped.filter(::isHomeRunningSession).sortedWith(homeRunningOrder)
    }
    // All three tabs share the same scrollable list model inside the fixed-row viewport height.
    return HomeSessionsTabsProjection(
        pinnedVisible = pinnedAll,
        pinnedCount = pinnedAll.size,
        recentVisible = recentAll,
        recentCount = recentAll.size,
        runningVisible = runningAll,
        runningCount = runningAll.size,
        totalCount = deduped.size
    )
}

internal data class HomeTabIndicatorMetrics(
    val left: Float,
    val width: Float
)

/**
 * Pure continuous interpolation for the 3-tab sliding indicator driven directly by
 * `pagerState.currentPage + pagerState.currentPageOffsetFraction` during both finger swipes
 * and programmatic spring animations.
 */
internal fun interpolateHomeTabIndicator(
    bounds: Map<Int, Pair<Float, Float>>,
    currentPage: Int,
    currentPageOffsetFraction: Float,
    pageCount: Int = HomeSessionsTab.entries.size
): HomeTabIndicatorMetrics? {
    if (pageCount <= 0) return null
    val continuous = (currentPage + currentPageOffsetFraction).coerceIn(0f, (pageCount - 1).toFloat())
    val lower = floor(continuous).toInt().coerceIn(0, pageCount - 1)
    val upper = ceil(continuous).toInt().coerceIn(0, pageCount - 1)
    val fraction = (continuous - lower).coerceIn(0f, 1f)
    val a = bounds[lower] ?: return null
    val b = bounds[upper] ?: a
    return HomeTabIndicatorMetrics(
        left = a.first + (b.first - a.first) * fraction,
        width = a.second + (b.second - a.second) * fraction
    )
}

internal data class HomeSessionsTabBarColors(
    val trackBg: Color,
    val trackBorder: Color,
    val pillBg: Color,
    val pillHighlightTop: Color,
    val pillHighlightBottom: Color,
    val underlineColor: Color,
    val selectedInk: Color,
    val unselectedInk: Color,
    val selectedCountBg: Color,
    val selectedCountInk: Color,
    val unselectedCountBg: Color,
    val unselectedCountInk: Color,
    val liveDot: Color,
    val liveCountInk: Color,
    val allButtonBg: Color,
    val allButtonInk: Color
)

/**
 * Unified dual-skin token resolver for the Home 3-tab bar:
 * - Liquid Glass Night: obsidian frosted sliding pill matching `TelemetrySlidingSegmentedControl` with WCAG AAA ink.
 * - Liquid Glass Day: translucent tint-fill track + crisp crystal sliding pill across mint/sky/cream palettes.
 * - Paper Journal: pure cotton-paper stamp wash + crisp ink-underline slider with zero `GlassProbe` hits.
 */
internal fun resolveHomeSessionsTabBarColors(
    tokens: UiSkinTokens
): HomeSessionsTabBarColors {
    val night = tokens.night
    return if (!tokens.capabilities.floatingChrome) {
        val running = tokens.colors.runningAccent
        val stamp = tokens.colors.accent
        val ink = tokens.colors.inkPrimary
        val muted = tokens.colors.inkSecondary
        val rule = tokens.colors.divider
        HomeSessionsTabBarColors(
            trackBg = Color.Transparent,
            trackBorder = rule,
            pillBg = stamp.copy(alpha = if (night) 0.16f else 0.085f),
            pillHighlightTop = stamp.copy(alpha = if (night) 0.42f else 0.30f),
            pillHighlightBottom = stamp.copy(alpha = if (night) 0.22f else 0.16f),
            underlineColor = stamp,
            selectedInk = ink,
            unselectedInk = muted,
            selectedCountBg = stamp.copy(alpha = if (night) 0.22f else 0.12f),
            selectedCountInk = ink,
            unselectedCountBg = rule.copy(alpha = if (night) 0.80f else 0.58f),
            unselectedCountInk = muted,
            liveDot = running,
            liveCountInk = running,
            allButtonBg = tokens.colors.cardBg,
            allButtonInk = stamp
        )
    } else {
        val running = tokens.colors.runningAccent
        val accent = tokens.colors.accent
        val inkMain = tokens.colors.inkPrimary
        val inkSub = tokens.colors.inkSecondary
        val seg = resolveTelemetrySegmentColors(
            tokens = tokens,
            accent = accent,
            inkMain = inkMain,
            inkSub = inkSub
        )
        if (night) {
            HomeSessionsTabBarColors(
                trackBg = seg.trackBg,
                trackBorder = seg.trackBorder,
                pillBg = seg.pillBg,
                pillHighlightTop = seg.pillHighlightTop,
                pillHighlightBottom = seg.pillHighlightBottom,
                underlineColor = accent,
                selectedInk = seg.selectedInk,
                unselectedInk = inkMain.copy(alpha = 0.74f),
                selectedCountBg = seg.selectedBadgeBg,
                selectedCountInk = seg.selectedBadgeInk,
                unselectedCountBg = seg.unselectedBadgeBg,
                unselectedCountInk = inkMain.copy(alpha = 0.78f),
                liveDot = running,
                liveCountInk = running,
                allButtonBg = accent.copy(alpha = 0.20f).compositeOver(Color(0xFF0E1626)),
                allButtonInk = Color(0xFFEAF3FF)
            )
        } else {
            HomeSessionsTabBarColors(
                trackBg = seg.trackBg,
                trackBorder = seg.trackBorder,
                pillBg = seg.pillBg,
                pillHighlightTop = seg.pillHighlightTop,
                pillHighlightBottom = seg.pillHighlightBottom,
                underlineColor = accent,
                selectedInk = seg.selectedInk,
                unselectedInk = seg.unselectedInk,
                selectedCountBg = seg.selectedBadgeBg,
                selectedCountInk = seg.selectedBadgeInk,
                unselectedCountBg = seg.unselectedBadgeBg,
                unselectedCountInk = seg.unselectedBadgeInk,
                liveDot = running,
                liveCountInk = running,
                allButtonBg = accent.copy(alpha = 0.13f),
                allButtonInk = inkMain
            )
        }
    }
}

internal fun resolveHomeSessionsTabBarColors(
    night: Boolean,
    paper: Boolean,
    palette: String
): HomeSessionsTabBarColors = resolveHomeSessionsTabBarColors(
    tokens = BuiltInSkinsBootstrap.resolveSkinTokens(
        editorialSurface = paper,
        night = night,
        palette = palette,
    )
)
