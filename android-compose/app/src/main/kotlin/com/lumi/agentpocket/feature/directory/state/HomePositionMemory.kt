package com.lumi.agentpocket

import android.content.Context
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.max

@Serializable
internal data class HomeScrollAnchor(val keys: List<String>, val index: Int, val offset: Int) {
    fun resolve(next: List<String>): Int {
        if (index !in keys.indices || next.isEmpty()) return 0
        val positions = next.withIndex().associate { it.value to it.index }
        for (distance in 0..max(index, keys.lastIndex - index)) {
            positions[keys.getOrNull(index + distance)]?.let { return it }
            positions[keys.getOrNull(index - distance)]?.let { return it }
        }
        return index.coerceIn(next.indices)
    }
}

internal class HomePositionMemory(
    gatewayScope: String,
    private val read: (String) -> String?,
    private val write: (String, String) -> Unit
) {
    private val prefix = "${gatewayScope.length}:$gatewayScope/"
    internal val scopeKey: String = prefix

    var tab: HomeSessionsTab
        get() {
            val name = read(prefix + "tab")
            return HomeSessionsTab.entries.find { it.name == name } ?: HomeSessionsTab.RECENT
        }
        set(value) {
            if (value != tab) write(prefix + "tab", value.name)
        }

    fun anchor(slot: String): HomeScrollAnchor? = read(prefix + slot)?.let {
        runCatching { Json.decodeFromString<HomeScrollAnchor>(it) }.getOrNull()
    }

    fun save(slot: String, anchor: HomeScrollAnchor) {
        val encoded = Json.encodeToString(anchor)
        if (read(prefix + slot) != encoded) write(prefix + slot, encoded)
    }
}

internal val LocalHomePositionMemory = staticCompositionLocalOf<HomePositionMemory?> { null }

@Composable
internal fun rememberHomePositionMemory(gatewayScope: String?): HomePositionMemory? {
    if (gatewayScope.isNullOrBlank()) return null
    val context = LocalContext.current.applicationContext
    return remember(context, gatewayScope) {
        val prefs = context.getSharedPreferences("home_position", Context.MODE_PRIVATE)
        HomePositionMemory(
            gatewayScope,
            read = { prefs.getString(it, null) },
            write = { key, value -> prefs.edit().putString(key, value).apply() }
        )
    }
}

@Composable
internal fun rememberHomeSessionsPager(selectedTabIndex: Int, onSelectTab: (Int) -> Unit): PagerState {
    val memory = LocalHomePositionMemory.current
    val pager = if (memory == null) {
        rememberPagerState(initialPage = HomeSessionsTab.fromIndex(selectedTabIndex).pageIndex) { HomeSessionsTab.entries.size }
    } else {
        remember(memory) { PagerState(currentPage = memory.tab.pageIndex) { HomeSessionsTab.entries.size } }
    }
    LaunchedEffect(pager, pager.settledPage) {
        memory?.tab = HomeSessionsTab.fromIndex(pager.settledPage)
        if (selectedTabIndex != pager.settledPage) onSelectTab(pager.settledPage)
    }
    return pager
}

private class LiveHomeAnchor(var value: HomeScrollAnchor?)

/** Section callers supply the same logical keys in the actual display order for either skin. */
@Composable
internal fun rememberHomeListState(slot: String, keys: List<String>, dataReady: Boolean = true): LazyListState {
    val memory = LocalHomePositionMemory.current ?: return rememberLazyListState()
    val live = remember(memory, slot) { LiveHomeAnchor(memory.anchor(slot)) }
    val state = remember(live, keys, dataReady) {
        val anchor = live.value
        LazyListState(anchor?.resolve(keys) ?: 0, anchor?.offset?.coerceAtLeast(0) ?: 0)
    }
    fun capture(): HomeScrollAnchor? {
        val index = state.firstVisibleItemIndex
        if (!dataReady || index !in keys.indices || state.layoutInfo.totalItemsCount != keys.size) return null
        return HomeScrollAnchor(keys, index, state.firstVisibleItemScrollOffset)
    }
    LaunchedEffect(state) {
        snapshotFlow { capture() to state.isScrollInProgress }.collect { (anchor, scrolling) ->
            if (anchor != null) {
                live.value = anchor
                if (!scrolling) memory.save(slot, anchor)
            }
        }
    }
    DisposableEffect(state) {
        onDispose { capture()?.let { memory.save(slot, it) } }
    }
    return state
}
