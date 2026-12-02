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
