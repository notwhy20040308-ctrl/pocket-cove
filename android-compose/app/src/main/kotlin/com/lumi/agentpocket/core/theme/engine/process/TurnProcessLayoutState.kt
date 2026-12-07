package com.lumi.agentpocket

import com.lumi.agentpocket.ui.components.layout.PocketMasterDetailLayoutMode
import com.lumi.agentpocket.ui.components.layout.resolvePocketMasterDetailMode
import com.lumi.agentpocket.ui.contract.scroll.UiFastScrollPreview

internal const val TURN_PROCESS_TWO_PANE_MIN_WIDTH_DP = 660f
internal const val TURN_PROCESS_MASTER_WEIGHT = 0.43f
internal const val TURN_PROCESS_PANE_SPACING_DP = 14f

internal fun resolveTurnProcessLayoutMode(
    availableWidthDp: Float,
    hasSteps: Boolean = true,
    minTwoPaneWidthDp: Float = TURN_PROCESS_TWO_PANE_MIN_WIDTH_DP,
): PocketMasterDetailLayoutMode {
    if (!hasSteps) return PocketMasterDetailLayoutMode.SINGLE_PANE
    return resolvePocketMasterDetailMode(
        availableWidthDp = availableWidthDp,
        minTwoPaneWidthDp = minTwoPaneWidthDp,
    )
}

internal fun resolveTurnProcessSelectedStepId(
    steps: List<IndexedActivityStep>,
    persistedStepId: String?,
): String? {
    if (steps.isEmpty()) return null
    if (!persistedStepId.isNullOrBlank() && steps.any { it.activity.id == persistedStepId }) {
        return persistedStepId
    }
    return steps.first().activity.id
}

internal fun resolveTurnProcessSelectedStep(
    steps: List<IndexedActivityStep>,
    persistedStepId: String?,
): IndexedActivityStep? {
    val targetId = resolveTurnProcessSelectedStepId(steps, persistedStepId) ?: return null
    return steps.firstOrNull { it.activity.id == targetId } ?: steps.firstOrNull()
}

internal fun buildTurnProcessFastScrollPreview(
    index: Int,
    totalRows: Int,
    entries: List<PocketModels.TurnNode>,
    indexedSteps: List<IndexedActivityStep>,
    stepOffset: Int,
    processTitle: String,
    preferDetailSummary: Boolean,
): UiFastScrollPreview {
    val entry = entries.getOrNull(index)
    val step = indexedSteps.getOrNull(index - stepOffset)
    return when {
        entry != null -> UiFastScrollPreview(
            position = "${index + 1} / $totalRows",
            title = outlinePreview(entry.fullText.orEmpty()).ifBlank { processTitle },
        )
        step != null -> UiFastScrollPreview(
            position = step.absoluteOrdinal?.let { "#$it" } ?: "\u2022",
            title = if (preferDetailSummary) {
                step.activity.detailSummary.ifBlank {
                    step.activity.summary.ifBlank { step.activity.name.ifBlank { processTitle } }
                }
            } else {
                step.activity.summary.ifBlank { step.activity.name.ifBlank { processTitle } }
            },
        )
        else -> UiFastScrollPreview(
            position = "${index + 1} / $totalRows",
            title = processTitle,
        )
    }
}
