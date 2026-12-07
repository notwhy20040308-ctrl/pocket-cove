package com.lumi.agentpocket

import android.util.Log

/** Opt-in candidate trace. Sample the laid-out list without logging message text or draft content. */
internal fun tracePackContinuity(stage: String, continuity: ChatContinuity, state: AgentPocketUiState) {
    if (!Log.isLoggable("PocketThemeQA", Log.DEBUG)) return
    val anchor = continuity.captureReading?.invoke()
    val editor = continuity.editorValue(state.activeDraft)
    Log.d("PocketThemeQA", "stage=$stage session=${state.activeSession?.id?.hashCode()} " +
        "message=${anchor?.messageId?.hashCode()} paragraph=${anchor?.paragraph?.hashCode()} " +
        "paragraphStart=${anchor?.paragraph?.sourceOffset} paragraphHead=${anchor?.paragraph?.text?.take(32)?.hashCode()} " +
        "paragraphLength=${anchor?.paragraph?.text?.length} " +
        "offset=${anchor?.paragraphOffset} listOffset=${anchor?.messageOffset} follow=${anchor?.following} " +
        "length=${editor.text.length} selection=${editor.selection.start},${editor.selection.end} " +
        "operationCount=${state.sendingOperations.size}")
}
