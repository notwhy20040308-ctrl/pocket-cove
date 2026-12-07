package com.lumi.agentpocket

import kotlinx.coroutines.flow.MutableStateFlow

/** Ownership follows the mounted split shell, including an empty second pane with its session picker. */
internal object PerformancePaneObservation {
    val owner = MutableStateFlow<Any?>(null)
}

internal fun performanceContentBucket(turns: List<PocketModels.TurnNode>): String {
    if (turns.size >= 32) return "long"
    val chars = turns.sumOf { it.fullText.orEmpty().length.toLong() }
    return when {
        chars >= 8192 -> "long"
        chars >= 1024 || turns.size >= 8 -> "medium"
        else -> "short"
    }
}
