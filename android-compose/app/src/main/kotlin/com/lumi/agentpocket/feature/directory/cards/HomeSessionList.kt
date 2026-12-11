package com.lumi.agentpocket

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.R

private fun Float.finiteOrZero(): Float = if (isFinite()) this else 0f

/**
 * Conditionally traps residual vertical scroll and fling inside the Home 3-tab sessions viewport
 * when [shouldTrapVertical] returns `true` (i.e. item count exceeds the visible row limit).
 * When `false`, returns zero so vertical drags and flings pass straight through to the outer Home
 * page & PullToRefresh. Always leaves horizontal pager gestures untouched.
 */
internal class HomeSessionTabsNestedScrollConnection(
    private val shouldTrapVertical: () -> Boolean = { true }
) : NestedScrollConnection {
    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource
    ): Offset = if (shouldTrapVertical()) {
        Offset(x = 0f, y = available.y.finiteOrZero())
    } else {
        Offset.Zero
    }

    override suspend fun onPostFling(
        consumed: Velocity,
        available: Velocity
    ): Velocity = if (shouldTrapVertical()) {
        Velocity(x = 0f, y = available.y.finiteOrZero())
    } else {
        Velocity.Zero
    }
}

@Composable
internal fun rememberHomeSessionTabsNestedScrollConnection(
    enabled: Boolean = true
): NestedScrollConnection {
    val enabledState = rememberUpdatedState(enabled)
    return remember { HomeSessionTabsNestedScrollConnection { enabledState.value } }
}

@Composable
internal fun HomeSessionList(
    sessions: List<SessionProjection>,
    tab: HomeSessionsTab,
    dataReady: Boolean,
    night: Boolean,
    palette: String,
    paper: Boolean,
    ink: Color,
    secondary: Color,
    accent: Color,
    visibleRowLimit: Int = HOME_SESSIONS_PAGE_LIMIT,
    fastScrollerSide: FastScrollerSide = LocalFastScrollerSide.current,
    row: @Composable (Int, SessionProjection) -> Unit
) {
    val ids = remember(sessions) { sessions.map { it.id } }
    val state = rememberHomeListState(tab.name, ids, dataReady)
    val internalScrollEnabled = shouldIsolateHomeSessionsVerticalScroll(
        itemCount = sessions.size,
        visibleRowLimit = visibleRowLimit
    )
    LaunchedEffect(internalScrollEnabled) {
        if (!internalScrollEnabled && (state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > 0)) {
            state.scrollToItem(0)
        }
    }
    val nestedScrollConnection = rememberHomeSessionTabsNestedScrollConnection(enabled = internalScrollEnabled)
    val showRail = internalScrollEnabled && state.showFastScroller(ids.size)
    val placement = resolveFastScrollerPlacement(fastScrollerSide)
    val railGutter = if (showRail) 10.dp else 0.dp
    Box(
        Modifier
            .fillMaxSize()
            .then(if (internalScrollEnabled) Modifier.nestedScroll(nestedScrollConnection) else Modifier)
    ) {
        LazyColumn(
            state = state,
            userScrollEnabled = internalScrollEnabled,
            modifier = Modifier.fillMaxSize().padding(
                start = placement.startEdgePadding(railGutter),
                end = placement.endEdgePadding(railGutter),
            )
        ) {
            itemsIndexed(sessions, key = { _, session -> session.id }) { index, session ->
                Column { row(index, session) }
            }
        }
        if (showRail) {
            val tabLabel = stringResource(
                when (tab) {
                    HomeSessionsTab.PINNED -> R.string.home_tab_pinned
                    HomeSessionsTab.RECENT -> R.string.home_tab_recent
                    HomeSessionsTab.RUNNING -> R.string.status_running
                }
            )
            ListFastScroller(
                rowCount = ids.size,
                description = stringResource(R.string.home_card_cd_fast_scroller, tabLabel),
                previewAt = { index ->
                    sessions.getOrNull(index)?.let { FastScrollPreview("${index + 1} / ${ids.size}", it.displayTitle) }
                },
                listState = state,
                hasHeaderRow = false,
                paper = paper,
                night = night,
                palette = palette,
                ink = ink,
                secondary = secondary,
                accent = accent,
                side = fastScrollerSide,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}
