package com.lumi.agentpocket

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.distinctUntilChanged

internal data class HomeUiMountObserver(
    val onBeginMount: (UiRemoteConfig, String) -> Unit = { _, _ -> },
    val onCancelMount: (UiRemoteConfig) -> Unit = {},
    val onFirstFrameCommitted: (UiRemoteConfig, String) -> Unit = { _, _ -> }
)

internal val LocalHomeUiMountObserver = compositionLocalOf { HomeUiMountObserver() }

/**
 * Snapshot of the outer Platform Home LazyColumn viewport before a hot-pushed layout reorder.
 */
internal data class HomeViewportAnchor(
    val firstVisibleItemIndex: Int = 0,
    val firstVisibleItemScrollOffset: Int = 0,
    val firstVisibleItemKey: String? = null
) {
    companion object {
        val TOP = HomeViewportAnchor(0, 0, null)
        const val TOP_SNAP_SLOP_PX = 24
    }
}

internal data class HomeViewportTarget(
    val index: Int,
    val scrollOffset: Int
)

/**
 * Resolves the outer Platform Home LazyColumn scroll target when [newOrder] replaces [oldOrder]:
 * - If the user was at/near the top of Home (`index == 0 && offset <= TOP_SNAP_SLOP_PX`, or before
 *   the first reorderable section), always re-anchor cleanly at `(0, 0)` so Compose's built-in
 *   first-item key tracking (`updateScrollPositionIfTheFirstItemWasMoved`) does NOT drag the
 *   viewport down and push the newly-promoted top section (e.g. Sessions card header & pinned rows
 *   on `A -> B -> A`) above the top of the screen.
 * - If the user had explicitly scrolled down into a specific section, keep that section visible
 *   at its new index in [newOrder] with a non-negative offset.
 */
internal fun resolveHomeViewportAnchorAfterReorder(
    preReorderAnchor: HomeViewportAnchor,
    oldOrder: List<HomeLayoutSection>,
    newOrder: List<HomeLayoutSection>,
    hasUpdateBanner: Boolean,
    sectionKeyOf: (HomeLayoutSection) -> String,
    hasPendingBanner: Boolean = false,
    hasOfflineDemoPill: Boolean = false
): HomeViewportTarget {
    if (oldOrder == newOrder) {
        return HomeViewportTarget(
            index = preReorderAnchor.firstVisibleItemIndex.coerceAtLeast(0),
            scrollOffset = preReorderAnchor.firstVisibleItemScrollOffset.coerceAtLeast(0)
        )
    }
    val sectionStartIndex = (if (hasOfflineDemoPill) 1 else 0) +
        (if (hasUpdateBanner) 1 else 0) +
        (if (hasPendingBanner) 1 else 0)
    val wasAtTop = preReorderAnchor.firstVisibleItemIndex == 0 &&
        preReorderAnchor.firstVisibleItemScrollOffset <= HomeViewportAnchor.TOP_SNAP_SLOP_PX
    if (wasAtTop) {
        return HomeViewportTarget(index = 0, scrollOffset = 0)
    }

    val anchorKey = preReorderAnchor.firstVisibleItemKey
    if (!anchorKey.isNullOrBlank()) {
        val newPosInOrder = newOrder.indexOfFirst { sectionKeyOf(it) == anchorKey }
        if (newPosInOrder >= 0) {
            return HomeViewportTarget(
                index = sectionStartIndex + newPosInOrder,
                scrollOffset = preReorderAnchor.firstVisibleItemScrollOffset.coerceAtLeast(0)
            )
        }
    }
    return HomeViewportTarget(index = 0, scrollOffset = 0)
}

internal const val HOME_SECTIONS_MEMORY_SLOT = "sections_v2"

internal fun normalizeHomePositionGatewayScope(rawGatewayId: String?): String? =
    rawGatewayId?.trim()?.ifBlank { null }

internal fun buildHomeLogicalSectionKeys(
    homeSectionOrder: List<HomeLayoutSection>,
    hasUpdateBanner: Boolean,
    globalChanges: List<WorkbenchModels.SharedChangeItem> = emptyList(),
    hasPendingBanner: Boolean = false,
    hasOfflineDemoPill: Boolean = false,
    hasMoreSessions: Boolean = false,
    isSearching: Boolean = false
): List<String> = buildList(
    (if (hasOfflineDemoPill) 1 else 0) +
        (if (hasPendingBanner) 1 else 0) +
        (if (hasUpdateBanner) 1 else 0) +
        if (isSearching) 1 else (
            homeSectionOrder.size +
                (if (hasMoreSessions) 1 else 0) +
                (if (globalChanges.isEmpty()) 0 else 1 + globalChanges.size)
            )
) {
    if (hasOfflineDemoPill) add("offline_demo")
    if (hasPendingBanner) add("pending")
    if (hasUpdateBanner) add("update")
    if (isSearching) {
        add("search_results")
    } else {
        homeSectionOrder.forEach { add(it.wireId) }
        if (hasMoreSessions) add("load_more_sessions")
        if (globalChanges.isNotEmpty()) {
            add("global-change-heading")
            globalChanges.forEachIndexed { idx, change ->
                add("global-change:${change.resourceKey}:${change.revision}:$idx")
            }
        }
    }
}

internal fun resolveHomeAnchorBetweenKeys(
    previousKeys: List<String>,
    previousIndex: Int,
    previousOffset: Int,
    nextKeys: List<String>
): HomeViewportTarget {
    if (nextKeys.isEmpty()) return HomeViewportTarget(0, 0)
    if (previousKeys.isEmpty() || previousIndex !in previousKeys.indices) {
        return HomeViewportTarget(
            index = previousIndex.coerceIn(nextKeys.indices),
            scrollOffset = previousOffset.coerceAtLeast(0)
        )
    }
    val anchor = HomeScrollAnchor(
        keys = previousKeys,
        index = previousIndex,
        offset = previousOffset.coerceAtLeast(0)
    )
    val resolvedIndex = anchor.resolve(nextKeys).coerceIn(nextKeys.indices)
    val savedKey = previousKeys.getOrNull(previousIndex)
    val resolvedKey = nextKeys.getOrNull(resolvedIndex)
    val exactKeyMatch = savedKey != null && savedKey == resolvedKey
    return HomeViewportTarget(
        index = resolvedIndex,
        scrollOffset = if (exactKeyMatch) anchor.offset else 0
    )
}

internal fun resolveHomeInitialSectionRestore(
    memory: HomePositionMemory?,
    logicalSectionKeys: List<String>
): HomeViewportTarget? {
    if (memory == null || logicalSectionKeys.isEmpty()) return null
    val saved = memory.anchor(HOME_SECTIONS_MEMORY_SLOT) ?: return null
    return resolveHomeAnchorBetweenKeys(
        previousKeys = saved.keys,
        previousIndex = saved.index,
        previousOffset = saved.offset,
        nextKeys = logicalSectionKeys
    )
}

internal fun saveHomeSectionAnchorIfValid(
    memory: HomePositionMemory?,
    logicalSectionKeys: List<String>,
    index: Int,
    offset: Int
): HomeScrollAnchor? {
    if (memory == null || index !in logicalSectionKeys.indices) return null
    val anchor = HomeScrollAnchor(
        keys = logicalSectionKeys,
        index = index,
        offset = offset.coerceAtLeast(0)
    )
    memory.save(HOME_SECTIONS_MEMORY_SLOT, anchor)
    return anchor
}

internal fun isHomeInitialRestoreSatisfied(
    currentIndex: Int,
    currentOffset: Int,
    target: HomeViewportTarget
): Boolean = currentIndex == target.index && currentOffset == target.scrollOffset

/**
 * Only persist the outer `"sections"` anchor after initial restore is no longer clamped and
 * no live `homeSectionOrder` transition is pending. Prevents a Frame-0 clamped restore
 * (e.g. `headerHeightPx == 0` fallback shorter by 44px on Paper Journal cold start, clamping
 * `473 -> 429`) from overwriting the genuine persisted offset before layout finishes measuring.
 */
internal fun shouldPersistHomeSectionAnchor(
    restoredForMemory: Boolean,
    pendingInitialTarget: HomeViewportTarget?,
    orderSettled: Boolean
): Boolean = restoredForMemory && pendingInitialTarget == null && orderSettled

private data class HomeLayoutRangeSignature(
    val totalItemsCount: Int = 0,
    val beforeContentPadding: Int = 0,
    val afterContentPadding: Int = 0,
    val viewportHeightPx: Int = 0,
    val visibleItemsHeightSum: Int = 0
)

private data class HomeViewportSnapshot(
    val ready: Boolean,
    val anchor: HomeViewportAnchor,
    val totalItemsCount: Int,
    val isScrollInProgress: Boolean,
    val layoutSignature: HomeLayoutRangeSignature
)

/**
 * Coordinates the outer Platform Home `LazyColumn` viewport across:
 * 1. Initial mount restore ONCE from [LocalHomePositionMemory] `"sections"` slot (skin- & layout-version-agnostic),
 *    preserving the target across early layout growth (e.g. top masthead `headerHeightPx` measurement or async
 *    card sizing on cold start) without overwriting persisted memory with a Frame-0 clamped offset.
 * 2. Live `homeSectionOrder` hot-pushes (`A -> B -> A` and offline rollbacks), saving the settled anchor
 *    to [LocalHomePositionMemory] only after reorder finishes so there is never a competing `scrollToItem`.
 * 3. Settled user scrolling & dispose persistence to `"sections"`, strictly gated on no active reorder or clamped restore.
 */
@Composable
internal fun HomeUiLayoutViewportAnchor(
    listState: LazyListState,
    homeSectionOrder: List<HomeLayoutSection>,
    hasUpdateBanner: Boolean,
    hasPendingBanner: Boolean = false,
    hasOfflineDemoPill: Boolean = false,
    isSearching: Boolean = false,
    logicalSectionKeys: List<String> = buildHomeLogicalSectionKeys(
        homeSectionOrder = homeSectionOrder,
        hasUpdateBanner = hasUpdateBanner,
        hasPendingBanner = hasPendingBanner,
        hasOfflineDemoPill = hasOfflineDemoPill,
        isSearching = isSearching
    ),
    sectionKeyOf: (HomeLayoutSection) -> String
) {
    val memory = LocalHomePositionMemory.current
    val memoryScopeKey = memory?.scopeKey
    val latestOrder by rememberUpdatedState(homeSectionOrder)
    val latestHasUpdateBanner by rememberUpdatedState(hasUpdateBanner)
    val latestHasPendingBanner by rememberUpdatedState(hasPendingBanner)
    val latestHasOfflineDemoPill by rememberUpdatedState(hasOfflineDemoPill)
    val latestIsSearching by rememberUpdatedState(isSearching)
    val latestLogicalKeys by rememberUpdatedState(logicalSectionKeys)
    val latestMemory by rememberUpdatedState(memory)

    // Survives Home -> Chat -> Home inside MainActivity's SaveableStateProvider so returning from
    // Chat keeps the exact live LazyListState position instead of overwriting it from disk.
    var restoredGatewayScope by rememberSaveable { mutableStateOf<String?>(null) }
    var savedKeysJoined by rememberSaveable { mutableStateOf("") }
    var savedOrderWireJoined by rememberSaveable {
        mutableStateOf(homeSectionOrder.joinToString(",") { it.wireId })
    }

    val initialCommittedOrder = remember(savedOrderWireJoined) {
        val parsed = savedOrderWireJoined.split(",")
            .mapNotNull { id -> HomeLayoutSection.entries.firstOrNull { it.wireId == id } }
        if (parsed.size == homeSectionOrder.size && parsed.toSet() == homeSectionOrder.toSet()) parsed else homeSectionOrder
    }
    var lastCommittedOrder by remember { mutableStateOf(initialCommittedOrder) }
    var lastStableAnchor by remember {
        mutableStateOf(
            HomeViewportAnchor(
                firstVisibleItemIndex = listState.firstVisibleItemIndex,
                firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
                firstVisibleItemKey = null
            )
        )
    }
    val alreadyRestoredForScope = memoryScopeKey != null && restoredGatewayScope == memoryScopeKey
    var restoredForMemory by remember(memory) { mutableStateOf(alreadyRestoredForScope) }
    var needsRemountKeyCheck by remember(memory) { mutableStateOf(alreadyRestoredForScope) }
    var pendingInitialTarget by remember(memory) { mutableStateOf<HomeViewportTarget?>(null) }
    var lastTriedLayoutSignature by remember(memory) { mutableStateOf<HomeLayoutRangeSignature?>(null) }
    var layoutGrowthToken by remember(memory) { mutableStateOf(0) }

    fun currentLayoutSignature(): HomeLayoutRangeSignature {
        val info = listState.layoutInfo
        return HomeLayoutRangeSignature(
            totalItemsCount = info.totalItemsCount,
            beforeContentPadding = info.beforeContentPadding,
            afterContentPadding = info.afterContentPadding,
            viewportHeightPx = info.viewportSize.height,
            visibleItemsHeightSum = info.visibleItemsInfo.sumOf { it.size }
        )
    }

    fun sectionItemKeyAt(
        index: Int,
        order: List<HomeLayoutSection>,
        banner: Boolean,
        pendingBanner: Boolean,
        offlineDemo: Boolean
    ): String? {
        val start = (if (offlineDemo) 1 else 0) + (if (banner) 1 else 0) + (if (pendingBanner) 1 else 0)
        val secIdx = index - start
        return order.getOrNull(secIdx)?.let(sectionKeyOf)
    }

    // Continuously record user scroll position ONLY after initial restore and while no order
    // transition is pending, so neither Frame-0 clamped offsets nor Compose's synchronous
    // `updateScrollPositionIfTheFirstItemWasMoved` during recomposition can overwrite the
    // genuine anchor or pollute persisted memory.
    LaunchedEffect(listState, memory) {
        snapshotFlow {
            val ready = restoredForMemory && lastCommittedOrder == latestOrder
            val info = listState.layoutInfo
            HomeViewportSnapshot(
                ready = ready,
                anchor = HomeViewportAnchor(
                    firstVisibleItemIndex = listState.firstVisibleItemIndex,
                    firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
                    firstVisibleItemKey = info.visibleItemsInfo.firstOrNull()?.key as? String
                ),
                totalItemsCount = info.totalItemsCount,
                isScrollInProgress = listState.isScrollInProgress,
                layoutSignature = HomeLayoutRangeSignature(
                    totalItemsCount = info.totalItemsCount,
                    beforeContentPadding = info.beforeContentPadding,
                    afterContentPadding = info.afterContentPadding,
                    viewportHeightPx = info.viewportSize.height,
                    visibleItemsHeightSum = info.visibleItemsInfo.sumOf { it.size }
                )
            )
        }
            .distinctUntilChanged()
            .collect { snap ->
                val pending = pendingInitialTarget
                if (pending != null) {
                    if (snap.isScrollInProgress ||
                        isHomeInitialRestoreSatisfied(
                            snap.anchor.firstVisibleItemIndex,
                            snap.anchor.firstVisibleItemScrollOffset,
                            pending
                        )
                    ) {
                        pendingInitialTarget = null
                    } else if (snap.ready && snap.totalItemsCount > 0 && snap.layoutSignature != lastTriedLayoutSignature) {
                        layoutGrowthToken += 1
                    }
                }
                if (snap.ready && snap.totalItemsCount > 0) {
                    val resolvedKey = snap.anchor.firstVisibleItemKey
                        ?: sectionItemKeyAt(
                            index = snap.anchor.firstVisibleItemIndex,
                            order = latestOrder,
                            banner = latestHasUpdateBanner,
                            pendingBanner = latestHasPendingBanner,
                            offlineDemo = latestHasOfflineDemoPill
                        )
                    lastStableAnchor = snap.anchor.copy(firstVisibleItemKey = resolvedKey)
                    if (!latestIsSearching &&
                        !snap.isScrollInProgress &&
                        shouldPersistHomeSectionAnchor(
                            restoredForMemory = restoredForMemory,
                            pendingInitialTarget = pendingInitialTarget,
                            orderSettled = lastCommittedOrder == latestOrder
                        )
                    ) {
                        val keys = latestLogicalKeys
                        if (snap.anchor.firstVisibleItemIndex in keys.indices && snap.totalItemsCount == keys.size) {
                            savedKeysJoined = keys.joinToString("\n")
                            savedOrderWireJoined = latestOrder.joinToString(",") { it.wireId }
                            saveHomeSectionAnchorIfValid(
                                memory = memory,
                                logicalSectionKeys = keys,
                                index = snap.anchor.firstVisibleItemIndex,
                                offset = snap.anchor.firstVisibleItemScrollOffset
                            )
                        }
                    }
                }
            }
    }

    // Single scroll coordinator: restores once on Home cold mount / skin switch, preserves live
    // SaveableStateProvider position across Chat -> Home returns (re-anchoring only if banners
    // or section order actually shifted while away), and handles live hot-reorders sequentially.
    LaunchedEffect(
        listState,
        memory,
        homeSectionOrder,
        hasUpdateBanner,
        hasPendingBanner,
        hasOfflineDemoPill,
        isSearching,
        logicalSectionKeys,
        layoutGrowthToken
    ) {
        if (!restoredForMemory) {
            if (!isSearching) {
                val target = resolveHomeInitialSectionRestore(memory, latestLogicalKeys)
                if (target != null) {
                    if (listState.firstVisibleItemIndex != target.index ||
                        listState.firstVisibleItemScrollOffset != target.scrollOffset
                    ) {
                        listState.scrollToItem(target.index, target.scrollOffset)
                    }
                    val satisfied = isHomeInitialRestoreSatisfied(
                        listState.firstVisibleItemIndex,
                        listState.firstVisibleItemScrollOffset,
                        target
                    )
                    pendingInitialTarget = if (satisfied) null else target
                    lastTriedLayoutSignature = currentLayoutSignature()
                    lastStableAnchor = HomeViewportAnchor(
                        firstVisibleItemIndex = listState.firstVisibleItemIndex,
                        firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
                        firstVisibleItemKey = sectionItemKeyAt(
                            index = listState.firstVisibleItemIndex,
                            order = homeSectionOrder,
                            banner = hasUpdateBanner,
                            pendingBanner = hasPendingBanner,
                            offlineDemo = hasOfflineDemoPill
                        )
                    )
                } else {
                    pendingInitialTarget = null
                    val idx = listState.firstVisibleItemIndex
                    val off = listState.firstVisibleItemScrollOffset
                    lastStableAnchor = HomeViewportAnchor(
                        firstVisibleItemIndex = idx,
                        firstVisibleItemScrollOffset = off,
                        firstVisibleItemKey = sectionItemKeyAt(
                            index = idx,
                            order = homeSectionOrder,
                            banner = hasUpdateBanner,
                            pendingBanner = hasPendingBanner,
                            offlineDemo = hasOfflineDemoPill
                        ) ?: (listState.layoutInfo.visibleItemsInfo.firstOrNull()?.key as? String)
                    )
                }
                savedKeysJoined = latestLogicalKeys.joinToString("\n")
            }
            lastCommittedOrder = homeSectionOrder
            savedOrderWireJoined = homeSectionOrder.joinToString(",") { it.wireId }
            restoredGatewayScope = memoryScopeKey
            restoredForMemory = true
        } else if (homeSectionOrder != lastCommittedOrder) {
            pendingInitialTarget = null
            val target = resolveHomeViewportAnchorAfterReorder(
                preReorderAnchor = lastStableAnchor,
                oldOrder = lastCommittedOrder,
                newOrder = homeSectionOrder,
                hasUpdateBanner = hasUpdateBanner,
                sectionKeyOf = sectionKeyOf,
                hasPendingBanner = hasPendingBanner,
                hasOfflineDemoPill = hasOfflineDemoPill
            )
            listState.scrollToItem(target.index, target.scrollOffset)
            lastCommittedOrder = homeSectionOrder
            savedOrderWireJoined = homeSectionOrder.joinToString(",") { it.wireId }
            if (!isSearching) {
                savedKeysJoined = latestLogicalKeys.joinToString("\n")
            }
            lastStableAnchor = HomeViewportAnchor(
                firstVisibleItemIndex = target.index,
                firstVisibleItemScrollOffset = target.scrollOffset,
                firstVisibleItemKey = sectionItemKeyAt(
                    index = target.index,
                    order = homeSectionOrder,
                    banner = hasUpdateBanner,
                    pendingBanner = hasPendingBanner,
                    offlineDemo = hasOfflineDemoPill
                ) ?: (listState.layoutInfo.visibleItemsInfo.firstOrNull()?.key as? String)
            )
            if (!isSearching) {
                saveHomeSectionAnchorIfValid(
                    memory = memory,
                    logicalSectionKeys = latestLogicalKeys,
                    index = target.index,
                    offset = target.scrollOffset
                )
            }
        } else {
            val pending = pendingInitialTarget
            if (pending != null && !listState.isScrollInProgress && !isSearching) {
                listState.scrollToItem(pending.index, pending.scrollOffset)
                lastTriedLayoutSignature = currentLayoutSignature()
                lastStableAnchor = HomeViewportAnchor(
                    firstVisibleItemIndex = listState.firstVisibleItemIndex,
                    firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
                    firstVisibleItemKey = sectionItemKeyAt(
                        index = listState.firstVisibleItemIndex,
                        order = homeSectionOrder,
                        banner = hasUpdateBanner,
                        pendingBanner = hasPendingBanner,
                        offlineDemo = hasOfflineDemoPill
                    ) ?: (listState.layoutInfo.visibleItemsInfo.firstOrNull()?.key as? String)
                )
                if (isHomeInitialRestoreSatisfied(
                        listState.firstVisibleItemIndex,
                        listState.firstVisibleItemScrollOffset,
                        pending
                    )
                ) {
                    pendingInitialTarget = null
                }
            } else if (needsRemountKeyCheck && !isSearching) {
                needsRemountKeyCheck = false
                if (savedKeysJoined.isNotEmpty()) {
                    val previousKeys = savedKeysJoined.split("\n")
                    if (previousKeys != latestLogicalKeys && !listState.isScrollInProgress) {
                        val curIdx = listState.firstVisibleItemIndex
                        val curOff = listState.firstVisibleItemScrollOffset
                        val reanchored = resolveHomeAnchorBetweenKeys(
                            previousKeys = previousKeys,
                            previousIndex = curIdx,
                            previousOffset = curOff,
                            nextKeys = latestLogicalKeys
                        )
                        if (reanchored.index != curIdx || reanchored.scrollOffset != curOff) {
                            listState.scrollToItem(reanchored.index, reanchored.scrollOffset)
                        }
                    }
                }
                savedKeysJoined = latestLogicalKeys.joinToString("\n")
                lastStableAnchor = HomeViewportAnchor(
                    firstVisibleItemIndex = listState.firstVisibleItemIndex,
                    firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
                    firstVisibleItemKey = sectionItemKeyAt(
                        index = listState.firstVisibleItemIndex,
                        order = homeSectionOrder,
                        banner = hasUpdateBanner,
                        pendingBanner = hasPendingBanner,
                        offlineDemo = hasOfflineDemoPill
                    ) ?: (listState.layoutInfo.visibleItemsInfo.firstOrNull()?.key as? String)
                )
            } else if (!isSearching) {
                savedKeysJoined = latestLogicalKeys.joinToString("\n")
            }
        }
    }

    DisposableEffect(listState, memory) {
        onDispose {
            if (!latestIsSearching &&
                shouldPersistHomeSectionAnchor(
                    restoredForMemory = restoredForMemory,
                    pendingInitialTarget = pendingInitialTarget,
                    orderSettled = lastCommittedOrder == latestOrder
                )
            ) {
                val keys = latestLogicalKeys
                val idx = listState.firstVisibleItemIndex
                if (idx in keys.indices && listState.layoutInfo.totalItemsCount == keys.size) {
                    savedKeysJoined = keys.joinToString("\n")
                    savedOrderWireJoined = latestOrder.joinToString(",") { it.wireId }
                    saveHomeSectionAnchorIfValid(
                        memory = latestMemory,
                        logicalSectionKeys = keys,
                        index = idx,
                        offset = listState.firstVisibleItemScrollOffset
                    )
                }
            }
        }
    }
}

/**
 * Target-page first-frame mount proof for hot-pushed Home UI layouts (`ISS-167 / P-WN`):
 * - Must ONLY be mounted inside actual Platform Home routes (`PlatformWorkbenchScreen` /
 *   `JournalDirectoryScreen` when `route == "home"`), NEVER at activity root or Chat screens.
 * - Records an in-flight mount attempt when Home enters composition for an unverified remote
 *   [uiConfig], cancels it on normal unmount (`onDispose`), and marks the version displayed
 *   ONLY after [homeLaidOut] confirms real target-page layout and [withFrameNanos] commits a frame.
 */
@Composable
internal fun HomeUiLayoutMountProof(
    uiConfig: UiRemoteConfig,
    targetPage: String,
    homeLaidOut: Boolean
) {
    val observer = LocalHomeUiMountObserver.current
    DisposableEffect(uiConfig.revision, uiConfig.contentSha256, targetPage, observer) {
        if (!uiConfig.isBuiltin) {
            observer.onBeginMount(uiConfig, targetPage)
        }
        onDispose {
            if (!uiConfig.isBuiltin) {
                observer.onCancelMount(uiConfig)
            }
        }
    }
    LaunchedEffect(uiConfig.revision, uiConfig.contentSha256, targetPage, homeLaidOut, observer) {
        if (!uiConfig.isBuiltin && homeLaidOut) {
            withFrameNanos { }
            observer.onFirstFrameCommitted(uiConfig, targetPage)
        }
    }
}
