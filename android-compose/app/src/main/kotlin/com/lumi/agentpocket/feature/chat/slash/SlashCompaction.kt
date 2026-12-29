package com.lumi.agentpocket

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal const val SLASH_COMPACT_ACCEPTED_TIMEOUT_MS = 120_000L
internal const val SLASH_COMPACT_ACTIVE_MAX_TIMEOUT_MS = 300_000L
internal const val SLASH_COMPACT_COMPLETED_DISMISS_MS = 4_000L

internal val SlashReceipt.isCompact get() = intent.name.equals("compact", true)

internal fun SlashReceipt.compactTimeoutMs() =
    if (observedRunning) SLASH_COMPACT_ACTIVE_MAX_TIMEOUT_MS else SLASH_COMPACT_ACCEPTED_TIMEOUT_MS

internal fun SlashReceipt.hideCompactStrip(active: Boolean, barVisible: Boolean) =
    isCompact && mode == SlashReceipt.Mode.ACCEPTED && active && barVisible

internal fun reconcileCompact(
    receipt: SlashReceipt, signal: SlashSessionSignal, context: Context?
): SlashReceiptReconcile {
    val base = receipt.baseline
    val unchanged = SlashReceiptReconcile.Unchanged
    if (signal.sessionId.isNotBlank() && signal.sessionId != receipt.intent.sid) return unchanged
    if (base != null && signal.justSentNonce > base.justSentNonce && receipt.isDismissible) {
        return SlashReceiptReconcile.Dismiss
    }
    val key = signal.compactionEventKey
    val event = signal.compaction
    val turn = signal.compactionTurnId.ifBlank { signal.currentTurnId }
    val anchor = receipt.serverAcceptedMs ?: receipt.acceptedAtMs
    val start = PocketModels.parseIsoMs(event?.startedAt)
    val end = PocketModels.parseIsoMs(event?.completedAt)
    val newTurn = turn.isNotBlank() && turn != base?.currentTurnId
    val correlated = event != null && key.isNotBlank() && key != base?.compactionEventKey &&
        !event.isAuto &&
        (receipt.compactTurn.isBlank() || turn.isBlank() || turn == receipt.compactTurn) &&
        (receipt.compactKey.isBlank() || key == receipt.compactKey) &&
        (end <= 0 || end >= anchor && end >= start) &&
        (start >= anchor || end >= anchor ||
            event.isActive && start <= 0 && (event.isManual || newTurn || signal.compactionTurnId.isBlank()))
    fun update(next: SlashReceipt) = if (receipt == next) unchanged else SlashReceiptReconcile.Update(next)
    fun completed(): SlashReceiptReconcile {
        val delta = event?.formatReductionDelta().orEmpty()
        val title = context?.localizedString(R.string.compact_done).orEmpty()
        return update(receipt.copy(mode = SlashReceipt.Mode.COMPLETED, compactKey = key,
            message = listOf(title, delta).filter { it.isNotBlank() }.joinToString(" · ")))
    }
    if (receipt.mode == SlashReceipt.Mode.COMPLETED) {
        return if (key.isNotBlank() && key == receipt.compactKey && event?.isCompleted == true &&
            event.formatReductionDelta().isNotBlank()) completed() else unchanged
    }
    if (receipt.mode != SlashReceipt.Mode.ACCEPTED) return unchanged
    if ((correlated && event?.isFailed == true) || (receipt.observedRunning && signal.chatStatus == "error" &&
            (receipt.compactTurn.isBlank() || turn.isBlank() || turn == receipt.compactTurn))) {
        return update(receipt.copy(mode = SlashReceipt.Mode.FINISHED,
            message = context?.localizedString(R.string.compact_failed).orEmpty()))
    }
    val legacyTime = PocketModels.parseIsoMs(signal.lastCompactedAt)
    if (correlated && event?.isCompleted == true || event == null && base != null &&
        !receipt.observedRunning && legacyTime >= anchor &&
        legacyTime > PocketModels.parseIsoMs(base.lastCompactedAt)) return completed()

    val active = correlated && event?.isActive == true
    val elapsed = signal.nowMs - receipt.acceptedAtMs
    if (elapsed >= SLASH_COMPACT_ACTIVE_MAX_TIMEOUT_MS ||
        !active && elapsed >= SLASH_COMPACT_ACCEPTED_TIMEOUT_MS) {
        return update(receipt.copy(mode = SlashReceipt.Mode.CHECK,
            message = context?.localizedString(R.string.compact_check).orEmpty()))
    }
    if (!active) return unchanged
    return update(receipt.copy(observedRunning = true, compactKey = key,
        compactTurn = turn.ifBlank { receipt.compactTurn }, compactStartedAt = event?.startedAt.orEmpty(),
        message = context?.localizedString(R.string.compact_title).orEmpty()))
}

// A callback may install the next deadline for this same receipt while reconciling it.
internal fun MutableMap<String, Job>.scheduleReceiptTimer(
    scope: CoroutineScope, key: String, action: suspend CoroutineScope.() -> Unit
) {
    remove(key)?.cancel()
    val job = scope.launch(start = CoroutineStart.LAZY) {
        try {
            action()
        } finally {
            if (this@scheduleReceiptTimer[key] === coroutineContext[Job]) remove(key)
        }
    }
    this[key] = job
    job.start()
}
