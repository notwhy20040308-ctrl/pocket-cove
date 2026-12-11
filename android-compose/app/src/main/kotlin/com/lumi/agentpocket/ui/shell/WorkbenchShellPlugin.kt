package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

internal enum class PadRailMode {
    EXPANDED,
    COMPACT,
    HIDDEN,
}

internal enum class PadInspectorTab(val id: String) {
    GOAL("goal"),
    PROGRESS("progress"),
    SUBAGENTS("subagents"),
    READER("reader"),
    TELEMETRY("telemetry"),
    OUTLINE("outline"),
}

@Immutable
internal data class PadPaneBudget(
    val leftRailWidthDp: Int,
    val leftIsOverlay: Boolean,
    val centerMinWidthDp: Int,
    val rightDockWidthDp: Int,
    val rightIsOverlay: Boolean,
    val allowSideBySideBoth: Boolean,
)

internal const val PAD_CENTER_MIN_WIDTH_DP: Int = 420
internal const val PAD_CENTER_MAX_MEASURE_DP: Int = 820

internal fun resolvePadPaneBudget(
    windowWidthDp: Float,
    leftRequested: PadRailMode,
    rightOpen: Boolean,
): PadPaneBudget {
    val widthDp = windowWidthDp.toInt().coerceAtLeast(0)
    return when {
        windowWidthDp < 600f -> PadPaneBudget(
            leftRailWidthDp = 0,
            leftIsOverlay = false,
            centerMinWidthDp = widthDp,
            rightDockWidthDp = 0,
            rightIsOverlay = false,
            allowSideBySideBoth = false,
        )

        windowWidthDp < 840f -> {
            val leftWidth: Int
            val leftOverlay: Boolean
            when (leftRequested) {
                PadRailMode.HIDDEN -> {
                    leftWidth = 0
                    leftOverlay = false
                }
                PadRailMode.COMPACT -> {
                    leftWidth = 64
                    leftOverlay = false
                }
                PadRailMode.EXPANDED -> {
                    leftWidth = 268
                    leftOverlay = true
                }
            }
            val rightWidth = if (rightOpen) 360 else 0
            val inlineLeft = if (leftOverlay) 0 else leftWidth
            PadPaneBudget(
                leftRailWidthDp = leftWidth,
                leftIsOverlay = leftOverlay,
                centerMinWidthDp = (widthDp - inlineLeft).coerceAtLeast(PAD_CENTER_MIN_WIDTH_DP),
                rightDockWidthDp = rightWidth,
                rightIsOverlay = rightOpen,
                allowSideBySideBoth = false,
            )
        }

        windowWidthDp < 1080f -> {
            if (rightOpen) {
                val leftWidth = if (leftRequested == PadRailMode.HIDDEN) 0 else 64
                val rightWidth = (widthDp - leftWidth - PAD_CENTER_MIN_WIDTH_DP).coerceIn(320, 360)
                PadPaneBudget(
                    leftRailWidthDp = leftWidth,
                    leftIsOverlay = false,
                    centerMinWidthDp = widthDp - leftWidth - rightWidth,
                    rightDockWidthDp = rightWidth,
                    rightIsOverlay = false,
                    allowSideBySideBoth = false,
                )
            } else {
                val leftWidth = when (leftRequested) {
                    PadRailMode.EXPANDED -> 248
                    PadRailMode.COMPACT -> 64
                    PadRailMode.HIDDEN -> 0
                }
                PadPaneBudget(
                    leftRailWidthDp = leftWidth,
                    leftIsOverlay = false,
                    centerMinWidthDp = widthDp - leftWidth,
                    rightDockWidthDp = 0,
                    rightIsOverlay = false,
                    allowSideBySideBoth = false,
                )
            }
        }

        else -> {
            val leftWidth = when (leftRequested) {
                PadRailMode.EXPANDED -> 268
                PadRailMode.COMPACT -> 64
                PadRailMode.HIDDEN -> 0
            }
            val rightWidth = if (rightOpen) 380 else 0
            PadPaneBudget(
                leftRailWidthDp = leftWidth,
                leftIsOverlay = false,
                centerMinWidthDp = widthDp - leftWidth - rightWidth,
                rightDockWidthDp = rightWidth,
                rightIsOverlay = false,
                allowSideBySideBoth = true,
            )
        }
    }
}

internal interface WorkbenchShellPlugin {
    val id: String
    val priority: Int

    fun matches(layout: WindowLayoutClass, widthDp: Float, heightDp: Float): Boolean

    @Composable
    fun Render(content: @Composable () -> Unit)
}

internal object WorkbenchShellRegistry {
    private val plugins = ConcurrentHashMap<String, WorkbenchShellPlugin>()

    fun register(plugin: WorkbenchShellPlugin) {
        plugins[plugin.id] = plugin
    }

    fun unregister(id: String) {
        plugins.remove(id)
    }

    fun resolve(
        layout: WindowLayoutClass,
        widthDp: Float,
        heightDp: Float,
    ): WorkbenchShellPlugin? = plugins.values
        .filter { it.matches(layout = layout, widthDp = widthDp, heightDp = heightDp) }
        .sortedWith(compareByDescending<WorkbenchShellPlugin> { it.priority }.thenBy { it.id })
        .firstOrNull()

    fun registeredIds(): List<String> = plugins.values
        .sortedWith(compareByDescending<WorkbenchShellPlugin> { it.priority }.thenBy { it.id })
        .map { it.id }
}

internal data class PadInspectorTabDescriptor(
    val id: String,
    val order: Int,
    val content: @Composable () -> Unit,
)

internal object PadInspectorRegistry {
    private val tabs = ConcurrentHashMap<String, PadInspectorTabDescriptor>()

    fun register(descriptor: PadInspectorTabDescriptor) {
        tabs[descriptor.id] = descriptor
    }

    fun unregister(id: String) {
        tabs.remove(id)
    }

    fun resolve(id: String): PadInspectorTabDescriptor? = tabs[id]

    fun registeredTabs(): List<PadInspectorTabDescriptor> = tabs.values
        .sortedWith(compareBy<PadInspectorTabDescriptor> { it.order }.thenBy { it.id })
}

internal data class HomeBentoActions(
    val onRefreshDirectory: () -> Unit = {},
    val onSelectPlatform: (String) -> Unit = {},
    val onOpenHeatmap: (String?) -> Unit = {},
    val onOpenProjectHub: (Int) -> Unit = {},
    val onOpenSettings: () -> Unit = {},
    val onDismissModal: (() -> Unit)? = null,
    val onOpenArchitecture: () -> Unit = {},
    val onOpenTopology: (() -> Unit)? = null,
    val onCreateSession: (String) -> Unit = {},
)

internal data class HomeBentoWidgetContext(
    val directorySlice: StateFlow<DirectorySlice>,
    val modalsHubSlice: StateFlow<ModalsHubSlice>,
    val actions: HomeBentoActions,
    val selectedPlatform: String? = null,
    val effectiveHubEnabled: Boolean = true,
)

@Immutable
internal data class HomeBentoLayoutState(
    val orderedIds: List<String> = emptyList(),
    val hiddenIds: Set<String> = emptySet(),
)

internal data class HomeBentoWidgetDescriptor(
    val id: String,
    val title: String = id,
    val columnSpan: Int = 1,
    val order: Int = 0,
    val defaultVisible: Boolean = true,
    val removable: Boolean = true,
    val content: @Composable () -> Unit = {},
    val portContent: (@Composable (HomeBentoWidgetContext) -> Unit)? = null,
)

internal object HomeBentoRegistry {
    private val widgets = ConcurrentHashMap<String, HomeBentoWidgetDescriptor>()
    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision

    fun register(descriptor: HomeBentoWidgetDescriptor) {
        widgets[descriptor.id] = descriptor
        _revision.update { it + 1L }
    }

    fun unregister(id: String) {
        if (widgets.remove(id) != null) {
            _revision.update { it + 1L }
        }
    }

    fun resolve(id: String): HomeBentoWidgetDescriptor? = widgets[id]

    fun registeredWidgets(): List<HomeBentoWidgetDescriptor> = widgets.values
        .sortedWith(compareBy<HomeBentoWidgetDescriptor> { it.order }.thenBy { it.id })
}

internal fun isHomeWidgetHidden(
    descriptor: HomeBentoWidgetDescriptor,
    layout: HomeBentoLayoutState,
): Boolean {
    if (!descriptor.removable) return false
    if (descriptor.id in layout.hiddenIds) return true
    if (!descriptor.defaultVisible && descriptor.id !in layout.orderedIds) return true
    return false
}

internal fun resolveOrderedHomeWidgets(
    widgets: List<HomeBentoWidgetDescriptor>,
    layout: HomeBentoLayoutState,
    includeHidden: Boolean = false,
): List<HomeBentoWidgetDescriptor> {
    if (widgets.isEmpty()) return emptyList()
    val byId = widgets.associateBy { it.id }
    val seen = LinkedHashSet<String>(widgets.size)
    val ordered = ArrayList<HomeBentoWidgetDescriptor>(widgets.size)
    for (id in layout.orderedIds) {
        val descriptor = byId[id] ?: continue
        if (seen.add(id)) {
            ordered.add(descriptor)
        }
    }
    val remaining = widgets
        .filter { it.id !in seen }
        .sortedWith(compareBy<HomeBentoWidgetDescriptor> { it.order }.thenBy { it.id })
    ordered.addAll(remaining)
    return if (includeHidden) {
        ordered
    } else {
        ordered.filterNot { isHomeWidgetHidden(it, layout) }
    }
}

internal fun packHomeBentoRows(
    widgets: List<HomeBentoWidgetDescriptor>,
    maxColumns: Int = 2,
): List<List<HomeBentoWidgetDescriptor>> {
    if (widgets.isEmpty()) return emptyList()
    val maxCols = maxColumns.coerceAtLeast(1)
    val rows = ArrayList<List<HomeBentoWidgetDescriptor>>(widgets.size)
    val currentRow = ArrayList<HomeBentoWidgetDescriptor>(maxCols)
    var currentSpan = 0
    for (widget in widgets) {
        val span = widget.columnSpan.coerceIn(1, maxCols)
        if (span >= maxCols) {
            if (currentRow.isNotEmpty()) {
                rows.add(currentRow.toList())
                currentRow.clear()
                currentSpan = 0
            }
            rows.add(listOf(widget))
        } else {
            if (currentRow.isNotEmpty() && currentSpan + span > maxCols) {
                rows.add(currentRow.toList())
                currentRow.clear()
                currentSpan = 0
            }
            currentRow.add(widget)
            currentSpan += span
            if (currentSpan >= maxCols) {
                rows.add(currentRow.toList())
                currentRow.clear()
                currentSpan = 0
            }
        }
    }
    if (currentRow.isNotEmpty()) {
        rows.add(currentRow.toList())
    }
    return rows
}

internal fun moveHomeWidget(
    orderedIds: List<String>,
    allIds: List<String>,
    widgetId: String,
    delta: Int,
): List<String> {
    if (allIds.isEmpty()) return emptyList()
    val allSet = allIds.toSet()
    val seen = LinkedHashSet<String>(allIds.size)
    val merged = ArrayList<String>(allIds.size)
    for (id in orderedIds) {
        if (id in allSet && seen.add(id)) {
            merged.add(id)
        }
    }
    for (id in allIds) {
        if (seen.add(id)) {
            merged.add(id)
        }
    }
    val index = merged.indexOf(widgetId)
    if (index < 0 || delta == 0) return merged
    val targetIndex = (index + delta).coerceIn(0, merged.lastIndex)
    if (targetIndex == index) return merged
    val moved = merged.removeAt(index)
    merged.add(targetIndex, moved)
    return merged
}

internal fun toggleHomeWidgetVisibility(
    hiddenIds: Set<String>,
    widgetId: String,
    removable: Boolean,
): Set<String> {
    if (!removable) return hiddenIds - widgetId
    return if (widgetId in hiddenIds) {
        hiddenIds - widgetId
    } else {
        hiddenIds + widgetId
    }
}

/**
 * Merges edits performed over [eligibleIds] back into [previous], preserving both saved order
 * and hidden flags for widgets that are temporarily unavailable (e.g. feature-flagged off).
 */
internal fun mergeHomeBentoLayout(
    previous: HomeBentoLayoutState,
    visibleOrderedIds: List<String>,
    visibleHiddenIds: Set<String>,
    eligibleIds: Set<String>,
): HomeBentoLayoutState {
    val mergedOrder = ArrayList<String>(previous.orderedIds.size + visibleOrderedIds.size)
    val seen = LinkedHashSet<String>()
    val visibleQueue = ArrayDeque(visibleOrderedIds.filter { it in eligibleIds })

    for (id in previous.orderedIds) {
        if (id in eligibleIds) {
            while (visibleQueue.isNotEmpty()) {
                val nextVisible = visibleQueue.removeFirst()
                if (seen.add(nextVisible)) {
                    mergedOrder.add(nextVisible)
                    break
                }
            }
        } else if (seen.add(id)) {
            mergedOrder.add(id)
        }
    }
    while (visibleQueue.isNotEmpty()) {
        val nextVisible = visibleQueue.removeFirst()
        if (seen.add(nextVisible)) {
            mergedOrder.add(nextVisible)
        }
    }

    val preservedHidden = previous.hiddenIds.filterTo(LinkedHashSet()) { it !in eligibleIds }
    preservedHidden.addAll(visibleHiddenIds.filter { it in eligibleIds })
    return HomeBentoLayoutState(
        orderedIds = mergedOrder,
        hiddenIds = preservedHidden,
    )
}

internal fun serializeHomeBentoIds(ids: Collection<String>): String =
    ids.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(",")

internal fun deserializeHomeBentoIds(raw: String?): List<String> {
    if (raw.isNullOrBlank()) return emptyList()
    return raw.split(",")
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
}

internal fun serializeHomeBentoLayout(state: HomeBentoLayoutState): Pair<String, String> =
    serializeHomeBentoIds(state.orderedIds) to serializeHomeBentoIds(state.hiddenIds)

internal fun deserializeHomeBentoLayout(
    orderedRaw: String?,
    hiddenRaw: String?,
): HomeBentoLayoutState = HomeBentoLayoutState(
    orderedIds = deserializeHomeBentoIds(orderedRaw),
    hiddenIds = deserializeHomeBentoIds(hiddenRaw).toSet(),
)
