package com.lumi.agentpocket

internal class StreamViewportNavigation {
    private var generation = 0L

    fun begin(): Long = ++generation
    fun cancel() { generation++ }
    fun isCurrent(request: Long): Boolean = request == generation

    fun <T> resolve(request: Long, rows: List<T>, matches: (T) -> Boolean): Int? =
        if (isCurrent(request)) rows.indexOfFirst(matches).takeIf { it >= 0 } else null
}

internal fun expandedStreamProcesses(
    process: StreamPolicy.Process,
    available: Set<String>,
    overrides: Map<String, Boolean>
): Set<String> = when (process) {
    StreamPolicy.Process.DETAIL -> emptySet()
    StreamPolicy.Process.INLINE -> (available + overrides.filterValues { it }.keys) -
        overrides.filterValues { !it }.keys
    StreamPolicy.Process.NATIVE, StreamPolicy.Process.CAPSULE -> overrides.filterValues { it }.keys
}

internal fun TurnStreamProjection.expandedInStream(
    process: StreamPolicy.Process,
    state: TurnProcessUiState,
    pureReading: Boolean
): Set<String> {
    if (process != StreamPolicy.Process.DETAIL) return state.expandedFor(process, foldableMainIds)
    if (pureReading) return foldableMainIds
    return visibleTurns(emptySet()).asSequence()
        .filter { it.id in hierarchy.fusedProcessEntries && !it.canViewProcess() }
        .mapNotNull { hierarchy.ownerOf(it.id) }
        .toSet()
}

internal fun SemanticStreamFrame.processDetailEntries(replyId: String): List<PocketModels.TurnNode> =
    displayed.processEntries(replyId).ifEmpty { live.processEntries(replyId) }

internal data class StreamViewportSpacing(val itemDp: Int, val turnBoundaryDp: Int) {
    fun gapBefore(owner: String?, olderOwner: String?): Int =
        if (olderOwner != null && owner != olderOwner) turnBoundaryDp else 0
}

internal fun streamViewportSpacing(
    policy: StreamPolicy,
    nativeItemDp: Int,
    pureReading: Boolean
): StreamViewportSpacing {
    val formDp = when (policy.form) {
        StreamPolicy.Form.NATIVE -> nativeItemDp
        StreamPolicy.Form.TERMINAL -> 9
        StreamPolicy.Form.BUBBLES -> 14
        StreamPolicy.Form.JOURNAL -> 18
        StreamPolicy.Form.READER -> 22
    } - if (pureReading && policy.form != StreamPolicy.Form.NATIVE) 4 else 0
    val densityDp = when (policy.density) {
        StreamPolicy.Density.NATIVE -> formDp
        StreamPolicy.Density.COMPACT -> formDp - 4
        StreamPolicy.Density.COMFORTABLE -> formDp + 6
    }.coerceAtLeast(4)
    return when (policy.grouping) {
        StreamPolicy.Grouping.NATIVE -> StreamViewportSpacing(densityDp, 0)
        StreamPolicy.Grouping.COMPACT -> {
            val innerDp = (densityDp - 4).coerceAtLeast(2)
            StreamViewportSpacing(innerDp, densityDp - innerDp)
        }
        StreamPolicy.Grouping.SEPARATE -> StreamViewportSpacing(densityDp, 10)
    }
}

internal fun animateStreamNavigation(reduceMotion: Boolean, requested: Boolean): Boolean =
    requested && !reduceMotion
