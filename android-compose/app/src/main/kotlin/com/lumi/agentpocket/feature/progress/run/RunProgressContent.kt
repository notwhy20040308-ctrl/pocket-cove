package com.lumi.agentpocket

internal fun progressSteps(
    snapshot: RunProgressModels.RunProgressSnapshot?,
    planSteps: List<WorkbenchModels.PlanStepItem>
): List<RunProgressModels.RunStepItem> {
    val rpSteps = snapshot?.steps
    return if (!rpSteps.isNullOrEmpty()) rpSteps
    else planSteps.map { RunProgressModels.RunStepItem(it.id, it.title, it.state) }
}

internal fun progressActivities(
    snapshot: RunProgressModels.RunProgressSnapshot?,
    liveTools: List<LiveToolActivity>
): List<LiveToolActivity> {
    val rpTools = snapshot?.activities
    return if (!rpTools.isNullOrEmpty()) rpTools else liveTools
}

internal val RunProgressModels.RunSubagentItem.isWorking: Boolean
    get() = status.lowercase() in setOf("running", "active", "in_progress", "working")

internal fun List<LiveToolActivity>.runningAction(): String? {
    val tool = lastOrNull { it.state.lowercase() in setOf("running", "active", "in_progress", "pending", "calling") }
        ?: return null
    return tool.summary.trim().ifBlank { tool.name.trim() }.substringBefore('\n').take(12).ifBlank { null }
}
