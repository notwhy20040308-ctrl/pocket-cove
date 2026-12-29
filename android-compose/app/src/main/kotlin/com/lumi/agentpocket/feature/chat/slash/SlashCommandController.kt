package com.lumi.agentpocket

import android.content.Context
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal val LocalSlashController = staticCompositionLocalOf<SlashCommandController?> { null }
internal val LocalSlashHint = compositionLocalOf<SlashCatalogHint?> { null }

internal data class SlashSessionSignal(
    val chatStatus: String = "idle",
    val currentTurnId: String = "",
    val justSentNonce: Long = 0L,
    val lastCompletedRunKey: String = "",
    val compactionCount: Int? = null,
    val lastCompactedAt: String? = null,
    val contextOccupancyPercent: Double? = null,
    val sessionUpdatedAt: String = "",
    val sessionTimestampMs: Long = 0L,
    val nowMs: Long = System.currentTimeMillis(),
    val serverGoalStatus: String? = null,
    val serverGoalMode: String? = null,
    val serverGoalUpdatedAtMs: Long? = null,
    val serverGoalId: String? = null,
    val lastCompletedGoalStatus: String? = null,
    val lastCompletedGoalMode: String? = null,
    val lastCompletedGoalUpdatedAtMs: Long? = null,
    val sessionId: String = "",
    val compaction: RunProgressModels.CompactionState? = null,
    val compactionTurnId: String = ""
) {
    val compactionEventKey get() = compaction?.eventKey(sessionId).orEmpty()
    val isActiveRun: Boolean
        get() = chatStatus in setOf("running", "streaming", "waiting")
    val isIdleOrTerminal: Boolean
        get() = !isActiveRun
}

internal data class SlashReceipt(
    val intent: SlashIntent,
    val message: String,
    val mode: Mode,
    val accepted: Boolean = false,
    val baseline: SlashSessionSignal? = null,
    val observedRunning: Boolean = false,
    val acceptedAtMs: Long = 0L,
    val compactKey: String = "",
    val compactTurn: String = "",
    val compactStartedAt: String = "",
    val serverAcceptedMs: Long? = null
) {
    enum class Mode { BUSY, RETRY, CHECK, ACCEPTED, COMPLETED, FINISHED }

    val isDismissible: Boolean
        get() = mode == Mode.ACCEPTED || mode == Mode.COMPLETED || mode == Mode.FINISHED

    // P2-1: Allow submitting a new /goal to supersede an active ACCEPTED /goal receipt;
    // only block resubmission while /goal is actively submitting (BUSY/RETRY/CHECK).
    val blocksResubmit: Boolean
        get() = if (intent.name.equals("goal", ignoreCase = true)) {
            mode == Mode.BUSY || mode == Mode.RETRY || mode == Mode.CHECK
        } else {
            mode == Mode.BUSY || mode == Mode.RETRY || mode == Mode.CHECK || mode == Mode.ACCEPTED
        }
}

internal sealed class SlashReceiptReconcile {
    data object Unchanged : SlashReceiptReconcile()
    data class Update(val receipt: SlashReceipt) : SlashReceiptReconcile()
    data object Dismiss : SlashReceiptReconcile()
}

internal const val SLASH_COMPLETED_AUTO_DISMISS_MS: Long = 2_800L
internal const val SLASH_ACCEPTED_IDLE_TIMEOUT_MS: Long = 12_000L
internal const val SLASH_GOAL_ACCEPTED_GRACE_TIMEOUT_MS: Long = 180_000L
private const val SLASH_SILENT_UPDATE_GRACE_MS: Long = 1_500L

internal val GOAL_RECEIPT_TERMINAL_STATUSES = setOf(
    "complete", "completed", "done", "canceled", "cancelled", "failed"
)
internal val GOAL_RECEIPT_ACTIVE_STATUSES = setOf(
    "active", "running", "in_progress", "paused", "blocked",
    "usagelimited", "budgetlimited", "usage_limited", "budget_limited"
)

internal fun normalizeGoalStatus(status: String?): String =
    status?.trim()?.lowercase(java.util.Locale.ROOT).orEmpty()

internal fun isGoalReceiptTerminalStatus(status: String?): Boolean =
    normalizeGoalStatus(status) in GOAL_RECEIPT_TERMINAL_STATUSES

internal fun isGoalReceiptActiveStatus(status: String?): Boolean =
    normalizeGoalStatus(status) in GOAL_RECEIPT_ACTIVE_STATUSES

internal fun reconcileAcceptedSlashReceipt(
    receipt: SlashReceipt,
    signal: SlashSessionSignal,
    context: Context? = null
): SlashReceiptReconcile {
    fun tr(resId: Int, fallback: String, vararg args: Any): String =
        context?.localizedString(resId, *args) ?: fallback
    if (receipt.isCompact) return reconcileCompact(receipt, signal, context)
    val baseline = receipt.baseline
    val elapsedMs = if (receipt.acceptedAtMs > 0L) (signal.nowMs - receipt.acceptedAtMs).coerceAtLeast(0L) else 0L
    val isGoalCommand = receipt.intent.name.equals("goal", ignoreCase = true)

    val turnChanged = baseline != null && signal.currentTurnId.isNotBlank() && signal.currentTurnId != baseline.currentTurnId
    val runningNow = signal.isActiveRun || (turnChanged && !signal.isIdleOrTerminal)

    // Cross-turn / cross-/compact lifecycle for /goal receipts (P-1PY + P0-1 + GPT P1):
    // Do NOT dismiss on subsequent user messages (/compact, follow-ups) or brief idle waiting on subagents.
    // Guard terminal dismissal by goal mode ("long_goal"), goalId, and updatedAt >= acceptedAtMs so a
    // stale terminal snapshot from a prior goal can never clear a freshly submitted /goal receipt.
    if (isGoalCommand) {
        fun isLongGoalMode(mode: String?): Boolean {
            val m = mode?.trim().orEmpty()
            return m.isEmpty() || m.equals("long_goal", ignoreCase = true)
        }
        val liveGoalStatus = if (isLongGoalMode(signal.serverGoalMode)) {
            normalizeGoalStatus(signal.serverGoalStatus)
        } else ""
        val liveGoalMatchesNewer = when {
            signal.serverGoalId != null && baseline?.serverGoalId != null &&
                signal.serverGoalId == baseline.serverGoalId &&
                isGoalReceiptTerminalStatus(baseline.serverGoalStatus) -> false
            signal.serverGoalUpdatedAtMs != null && receipt.acceptedAtMs > 0L ->
                signal.serverGoalUpdatedAtMs >= receipt.acceptedAtMs
            else -> true
        }
        if (liveGoalStatus in GOAL_RECEIPT_TERMINAL_STATUSES && liveGoalMatchesNewer) {
            return SlashReceiptReconcile.Dismiss
        }

        // Fallback to lastCompletedRunProgress.goal when idle clears transient runProgress (P0-1)
        val completedGoalStatus = if (isLongGoalMode(signal.lastCompletedGoalMode)) {
            normalizeGoalStatus(signal.lastCompletedGoalStatus)
        } else ""
        val completedGoalMatchesCurrent = when {
            completedGoalStatus !in GOAL_RECEIPT_TERMINAL_STATUSES -> false
            signal.lastCompletedGoalUpdatedAtMs != null && receipt.acceptedAtMs > 0L ->
                signal.lastCompletedGoalUpdatedAtMs >= receipt.acceptedAtMs
            baseline != null && signal.lastCompletedRunKey.isNotBlank() &&
                signal.lastCompletedRunKey != baseline.lastCompletedRunKey -> true
            else -> receipt.observedRunning
        }
        if (completedGoalMatchesCurrent && signal.isIdleOrTerminal && liveGoalStatus !in GOAL_RECEIPT_ACTIVE_STATUSES) {
            return SlashReceiptReconcile.Dismiss
        }

        if (runningNow && !receipt.observedRunning) {
            return SlashReceiptReconcile.Update(
                receipt.copy(
                    message = tr(R.string.slash_exec_running, "正在执行 /${receipt.intent.name}…", receipt.intent.name),
                    observedRunning = true
                )
            )
        }
        if (liveGoalStatus in GOAL_RECEIPT_ACTIVE_STATUSES) {
            return SlashReceiptReconcile.Unchanged
        }
        if (signal.isIdleOrTerminal && !receipt.observedRunning && elapsedMs >= SLASH_GOAL_ACCEPTED_GRACE_TIMEOUT_MS) {
            return SlashReceiptReconcile.Dismiss
        }
        return SlashReceiptReconcile.Unchanged
    }

    // 1. User already sent a subsequent message in this session -> immediately clear old command strip.
    if (baseline != null && signal.justSentNonce > baseline.justSentNonce) {
        return SlashReceiptReconcile.Dismiss
    }

    // 2. Active execution observed -> advance stage to running
    if (runningNow) {
        return if (!receipt.observedRunning) {
            SlashReceiptReconcile.Update(
                receipt.copy(
                    message = tr(R.string.slash_exec_running, "正在执行 /${receipt.intent.name}…", receipt.intent.name),
                    observedRunning = true
                )
            )
        } else {
            SlashReceiptReconcile.Unchanged
        }
    }

    // Observed execution returned to idle/error -> transition to COMPLETED end stage.
    if (receipt.observedRunning && signal.isIdleOrTerminal) {
        val doneText = if (signal.chatStatus == "error") {
            tr(R.string.slash_exec_error, "/${receipt.intent.name} 执行异常", receipt.intent.name)
        } else {
            tr(R.string.slash_exec_done, "/${receipt.intent.name} 已完成", receipt.intent.name)
        }
        return SlashReceiptReconcile.Update(
            receipt.copy(
                message = doneText,
                mode = SlashReceipt.Mode.COMPLETED
            )
        )
    }

    // Completed run snapshot advanced between polls (even if brief running frame wasn't sampled).
    if (baseline != null && signal.isIdleOrTerminal &&
        signal.lastCompletedRunKey.isNotBlank() &&
        signal.lastCompletedRunKey != baseline.lastCompletedRunKey
    ) {
        return SlashReceiptReconcile.Update(
            receipt.copy(
                message = tr(R.string.slash_exec_done, "/${receipt.intent.name} 已完成", receipt.intent.name),
                mode = SlashReceipt.Mode.COMPLETED
            )
        )
    }

    // Session timestamp/updatedAt advanced cleanly while idle after brief grace period.
    if (baseline != null && signal.isIdleOrTerminal && elapsedMs >= SLASH_SILENT_UPDATE_GRACE_MS) {
        val updatedAdvanced = (signal.sessionTimestampMs > baseline.sessionTimestampMs) ||
            (signal.sessionUpdatedAt.isNotBlank() && signal.sessionUpdatedAt != baseline.sessionUpdatedAt)
        if (updatedAdvanced) {
            return SlashReceiptReconcile.Update(
                receipt.copy(
                    message = tr(R.string.slash_exec_done, "/${receipt.intent.name} 已完成", receipt.intent.name),
                    mode = SlashReceipt.Mode.COMPLETED
                )
            )
        }
    }

    // Bounded idle safety timeout so an accepted receipt can never stay pinned forever.
    if (signal.isIdleOrTerminal && !receipt.observedRunning && elapsedMs >= SLASH_ACCEPTED_IDLE_TIMEOUT_MS) {
        return SlashReceiptReconcile.Dismiss
    }

    return SlashReceiptReconcile.Unchanged
}

internal fun captureGoalClear(
    sessionId: String,
    receipts: Map<String, List<SlashReceipt>>,
    dismiss: (String, String) -> Unit,
): () -> Unit {
    // Snapshot the already accepted operations at tap time. A later /goal can arrive
    // while the clear is in flight, including when returning from another session.
    val previous = receipts.flatMap { (owner, rows) ->
        rows.filter {
            it.intent.sid == sessionId && it.mode == SlashReceipt.Mode.ACCEPTED && isGoalModeActiveReceipt(it)
        }.map { owner to it.intent.id }
    }
    return { previous.forEach { (owner, id) -> dismiss(owner, id) } }
}

internal class SlashCommandController(
    context: Context, private val store: PocketStore, private val scope: CoroutineScope,
    private val connectionScope: () -> String, val openOutline: () -> Unit,
    private val onOfflineDemoExecute: ((SlashIntent) -> Unit)? = null
) {
    private val catalog = SlashCommandCatalogStore({ store.get(it, "") }, store::put) { path, etag ->
        PocketHttp.requestWithEtag(context, store, path, etag).let { SlashPage(it.body, it.etag) }
    }
    private val app = context
    val receipts = mutableStateMapOf<String, List<SlashReceipt>>()
    val refresh = mutableStateMapOf<String, Int>()
    val syncStates = mutableStateMapOf<String, SlashSyncStatus>()
    val snapshots = mutableStateMapOf<String, SlashSnapshot>()
    var connectionNonce by mutableIntStateOf(0)
        private set
    private val latestSignals = mutableMapOf<String, SlashSessionSignal>()
    private val timers = mutableMapOf<String, Job>()

    val visibleCompactBars = mutableStateMapOf<Any, String>()

    fun onConnectionChanged() {
        connectionNonce++
    }

    fun clearOfflineDemoState() {
        val demoOwners = (receipts.keys + syncStates.keys + snapshots.keys + latestSignals.keys)
            .filter { it.contains("|${WorkbenchFixtures.OFFLINE_DEMO_PREFIX}") }
        demoOwners.forEach { owner ->
            receipts.remove(owner)
            syncStates.remove(owner)
            snapshots.remove(owner)
            latestSignals.remove(owner)
            refresh.remove(owner)
        }
        val demoTimerKeys = timers.keys.filter { it.contains("|${WorkbenchFixtures.OFFLINE_DEMO_PREFIX}") }
        demoTimerKeys.forEach { key -> timers.remove(key)?.cancel() }
    }

    fun retrySync(owner: String) {
        refresh[owner] = (refresh[owner] ?: 0) + 1
    }
    suspend fun namespace() = withContext(Dispatchers.IO) {
        val pairing = store.get("relay_invite", "").toByteArray(Charsets.UTF_8)
        val fingerprint = java.security.MessageDigest.getInstance("SHA-256").digest(pairing)
        connectionScope() + "|" + android.util.Base64.encodeToString(fingerprint, android.util.Base64.NO_WRAP)
    }
    suspend fun load(namespace: String, hint: SlashCatalogHint, publish: (SlashSnapshot?) -> Unit) {
        val owner = namespace + "|" + hint.session
        if (WorkbenchFixtures.isOfflineDemoSessionId(hint.session)) {
            val demoSnap = OfflineDemoPackRepository.slashSnapshot(hint.session, app)
            snapshots[owner] = demoSnap
            syncStates[owner] = SlashSyncStatus(SlashSyncState.READY)
            publish(demoSnap)
            return
        }
        syncStates[owner] = SlashSyncStatus(SlashSyncState.LOADING)
        withContext(Dispatchers.IO) { catalog.cached(namespace, hint) }?.let { cachedSnap ->
            snapshots[owner] = cachedSnap
            publish(cachedSnap)
        }
        var retryDelay = 1_000L
        while (true) {
            try {
                val outcome = withContext(Dispatchers.IO) { catalog.syncWithStatus(namespace, hint) }
                outcome.snapshot?.let { snapshots[owner] = it }
                publish(outcome.snapshot)
                syncStates[owner] = outcome.status
                return
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                val transient = error is java.io.IOException ||
                    error is PocketHttp.ApiError && (error.retryable || error.status >= 500)
                val detail = (error as? PocketHttp.ApiError)?.let { "${it.slashRouteLabel()} · HTTP ${it.status}" }.orEmpty()
                syncStates[owner] = SlashSyncStatus(SlashSyncState.ERROR, detail)
                if (!transient) return
                delay(retryDelay)
                retryDelay = (retryDelay * 2).coerceAtMost(60_000L)
            }
        }
    }

    fun tryRunGoalCommand(sessionId: String, objective: String): Boolean {
        val trimmed = objective.trim()
        if (sessionId.isBlank() || trimmed.isEmpty()) return false
        val entry = snapshots.entries.firstOrNull { (owner, _) -> owner.endsWith("|$sessionId") } ?: return false
        val owner = entry.key
        val snapshot = entry.value
        val status = syncStates[owner]
        if (status != null && status.state != SlashSyncState.READY && status.state != SlashSyncState.IDLE) return false
        val goalCmd = snapshot.rows.firstOrNull {
            it.name.equals("goal", ignoreCase = true) && it.executable && it.args == "text"
        } ?: return false
        val blocked = receipts[owner].orEmpty().any {
            it.intent.body.optString("commandId") == goalCmd.id && it.blocksResubmit
        }
        if (blocked) return false
        run(owner, SlashIntent.create(sessionId, snapshot, goalCmd, trimmed))
        return true
    }

    private fun pendingKey(owner: String) = "slash.pending.v1|$owner"

    private fun savePending(owner: String, intent: SlashIntent, remove: Boolean) = synchronized(store) {
        val key = pendingKey(owner)
        val log = JSONObject(store.get(key, "{}").ifBlank { "{}" })
        if (remove) log.remove(intent.id)
        else log.put(intent.id, JSONObject().put("name", intent.name).put("body", intent.body))
        store.put(key, log.toString())
    }

    suspend fun restore(owner: String, sid: String) {
        if (WorkbenchFixtures.isOfflineDemoSessionId(sid)) return
        val pending = withContext(Dispatchers.IO) {
            val log = runCatching { JSONObject(store.get(pendingKey(owner), "{}")) }.getOrNull()
            log?.keys()?.asSequence()?.mapNotNull { id ->
                val item = log.optJSONObject(id) ?: return@mapNotNull null
                item.optJSONObject("body")?.let { SlashIntent(sid, item.optString("name"), it) }
            }?.toList().orEmpty()
        }
        pending.filter { op -> receipts[owner].orEmpty().none { it.intent.id == op.id } }
            .forEach { run(owner, it, check = true) }
    }

    fun dismiss(owner: String, id: String) {
        timers.remove("$owner|$id")?.cancel()
        receipts[owner] = receipts[owner].orEmpty().filterNot { it.intent.id == id && it.isDismissible }
    }

    private fun publish(owner: String, receipt: SlashReceipt) {
        val supersedingGoal = receipt.intent.name.equals("goal", ignoreCase = true)
        receipts[owner] = receipts[owner].orEmpty().filter {
            it.intent.id != receipt.intent.id &&
                it.mode != SlashReceipt.Mode.FINISHED &&
                it.mode != SlashReceipt.Mode.COMPLETED &&
                !(supersedingGoal && it.intent.name.equals("goal", ignoreCase = true) && it.mode == SlashReceipt.Mode.ACCEPTED)
        } + receipt
    }

    private fun scheduleCompletedAutoDismiss(owner: String, id: String) {
        val key = "$owner|$id"
        timers.scheduleReceiptTimer(scope, key) {
            val compact = receipts[owner].orEmpty().find { it.intent.id == id }?.isCompact == true
            delay(if (compact) SLASH_COMPACT_COMPLETED_DISMISS_MS else SLASH_COMPLETED_AUTO_DISMISS_MS)
            val current = receipts[owner].orEmpty().find { it.intent.id == id }
            if (current?.mode == SlashReceipt.Mode.COMPLETED) {
                receipts[owner] = receipts[owner].orEmpty().filterNot { it.intent.id == id && it.mode == SlashReceipt.Mode.COMPLETED }
            }
        }
    }

    private fun scheduleAcceptedIdleWatchdog(owner: String, id: String, isGoal: Boolean = false) {
        val key = "$owner|$id"
        val receipt = receipts[owner].orEmpty().find { it.intent.id == id }
        val timeoutMs = when {
            receipt?.isCompact == true -> receipt.compactTimeoutMs() - (System.currentTimeMillis() - receipt.acceptedAtMs).coerceAtLeast(0L)
            isGoal -> SLASH_GOAL_ACCEPTED_GRACE_TIMEOUT_MS
            else -> SLASH_ACCEPTED_IDLE_TIMEOUT_MS
        }
        timers.scheduleReceiptTimer(scope, key) {
            delay(timeoutMs.coerceAtLeast(0L) + if (receipt?.isCompact == true) 0L else 100L)
            val sig = latestSignals[owner]?.copy(nowMs = System.currentTimeMillis())
                ?: SlashSessionSignal(nowMs = System.currentTimeMillis())
            observeSession(owner, sig)
            val next = receipts[owner].orEmpty().find { it.intent.id == id }
            if (timers[key] === coroutineContext[Job] && next?.isCompact == true && next.mode == SlashReceipt.Mode.ACCEPTED) {
                scheduleAcceptedIdleWatchdog(owner, id)
            }
        }
    }

    fun observeSession(owner: String, signal: SlashSessionSignal) {
        latestSignals[owner] = signal
        val current = receipts[owner].orEmpty()
        if (current.isEmpty()) return
        var changed = false
        val completedIds = mutableListOf<String>()
        val dismissedIds = mutableListOf<String>()
        val next = buildList {
            for (receipt in current) {
                if (receipt.mode != SlashReceipt.Mode.ACCEPTED && !receipt.isCompact) {
                    add(receipt)
                    continue
                }
                when (val action = reconcileAcceptedSlashReceipt(receipt, signal, app)) {
                    SlashReceiptReconcile.Unchanged -> add(receipt)
                    SlashReceiptReconcile.Dismiss -> {
                        changed = true
                        dismissedIds.add(receipt.intent.id)
                    }
                    is SlashReceiptReconcile.Update -> {
                        changed = true
                        add(action.receipt)
                        if (action.receipt.mode != SlashReceipt.Mode.ACCEPTED && receipt.mode == SlashReceipt.Mode.ACCEPTED) {
                            timers.remove("$owner|${receipt.intent.id}")?.cancel()
                        }
                        if (action.receipt.mode == SlashReceipt.Mode.COMPLETED && receipt.mode != SlashReceipt.Mode.COMPLETED) {
                            completedIds.add(action.receipt.intent.id)
                        }
                    }
                }
            }
        }
        if (changed) {
            receipts[owner] = next
            dismissedIds.forEach { id -> timers.remove("$owner|$id")?.cancel() }
            completedIds.forEach { id -> scheduleCompletedAutoDismiss(owner, id) }
        }
    }

    fun run(owner: String, intent: SlashIntent, check: Boolean = false, baseline: SlashSessionSignal? = null) {
        val prior = receipts[owner].orEmpty().find { it.intent.body.optString("commandId") == intent.body.optString("commandId") }
        if (prior?.mode == SlashReceipt.Mode.BUSY) return
        if (prior != null && prior.blocksResubmit && prior.intent.id != intent.id) return
        val effectiveBaseline = if (check && intent.name == "compact") prior?.baseline ?: baseline else baseline ?: latestSignals[owner]
        val requestedAt = prior?.takeIf { check }?.acceptedAtMs?.takeIf { it > 0L } ?: System.currentTimeMillis()
        if (WorkbenchFixtures.isOfflineDemoSessionId(intent.sid)) {
            val now = System.currentTimeMillis()
            val isGoal = intent.name.equals("goal", ignoreCase = true)
            onOfflineDemoExecute?.invoke(intent)
            if (isGoal || intent.name == "compact") {
                val receipt = SlashReceipt(
                    intent = intent,
                    message = app.localizedString(R.string.slash_notice_accepted, intent.name),
                    mode = SlashReceipt.Mode.ACCEPTED,
                    accepted = true,
                    baseline = effectiveBaseline,
                    observedRunning = isGoal,
                    acceptedAtMs = now
                )
                publish(owner, receipt)
                scheduleAcceptedIdleWatchdog(owner, intent.id, isGoal = isGoal)
            } else {
                val receipt = SlashReceipt(
                    intent = intent,
                    message = app.localizedString(R.string.slash_exec_done, intent.name),
                    mode = SlashReceipt.Mode.COMPLETED,
                    accepted = true,
                    baseline = effectiveBaseline,
                    observedRunning = true,
                    acceptedAtMs = now
                )
                publish(owner, receipt)
                scheduleCompletedAutoDismiss(owner, intent.id)
            }
            return
        }
        fun notice(text: String, mode: SlashReceipt.Mode) = SlashReceipt(
            intent, text, mode, baseline = effectiveBaseline, acceptedAtMs = requestedAt,
            serverAcceptedMs = prior?.takeIf { check }?.serverAcceptedMs
        )
        fun stale(): SlashReceipt {
            refresh[owner] = (refresh[owner] ?: 0) + 1
            return notice(app.localizedString(R.string.slash_notice_updated), SlashReceipt.Mode.FINISHED)
        }
        publish(
            owner,
            notice(
                if (check) app.localizedString(R.string.slash_notice_checking_receipt)
                else app.localizedString(R.string.slash_notice_submitting, intent.name),
                SlashReceipt.Mode.BUSY
            )
        )
        scope.launch {
            val result = try {
                val reply = withContext(Dispatchers.IO) {
                    savePending(owner, intent, remove = false)
                    if (check) PocketHttp.getOperationReceipt(app, store, intent.id)
                    else PocketHttp.request(app, store, "POST", slashPath(intent.sid) + "/execute", intent.body)
                }
                when (reply.optString("receiptState")) {
                    "accepted" -> {
                        if (check && reply.optJSONObject("result") == null) {
                            notice(app.localizedString(R.string.slash_notice_checking_platform, intent.name), SlashReceipt.Mode.CHECK)
                        } else {
                            val now = System.currentTimeMillis()
                            val payloadObj = reply.optJSONObject("result") ?: reply
                            SlashReceipt(
                                intent = intent,
                                message = if (intent.name == "compact") app.localizedString(R.string.compact_sent)
                                    else app.localizedString(R.string.slash_notice_accepted, intent.name),
                                mode = SlashReceipt.Mode.ACCEPTED,
                                accepted = true,
                                baseline = effectiveBaseline,
                                observedRunning = false,
                                acceptedAtMs = if (intent.name == "compact") requestedAt else now,
                                serverAcceptedMs = reply.optLong("acceptedAtMs").takeIf { it > 0 }
                                    ?: payloadObj.optLong("acceptedAtMs").takeIf { it > 0 }
                                    ?: PocketModels.parseIsoMs(reply.optString("acceptedAt")).takeIf { it > 0 }
                                    ?: PocketModels.parseIsoMs(payloadObj.optString("acceptedAt")).takeIf { it > 0 }
                                    ?: prior?.takeIf { check }?.serverAcceptedMs
                            )
                        }
                    }
                    "rejected" -> if (reply.optString("error") == "CATALOG_STALE") stale()
                        else notice(reply.optString("message").ifBlank { app.localizedString(R.string.slash_notice_not_executed, intent.name) }, SlashReceipt.Mode.FINISHED)
                    else -> notice(app.localizedString(R.string.slash_notice_uncertain, intent.name), SlashReceipt.Mode.CHECK)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                when {
                    e is PocketHttp.ApiError && e.catalogStale() -> stale()
                    e is PocketHttp.ApiError && check && e.status == 404 ->
                        notice(app.localizedString(R.string.slash_notice_no_receipt), SlashReceipt.Mode.RETRY)
                    e is PocketHttp.ApiError && e.status in 400..499 && !check ->
                        notice(e.message ?: app.localizedString(R.string.slash_notice_not_run_generic), SlashReceipt.Mode.FINISHED)
                    else -> notice(app.localizedString(R.string.slash_notice_disconnected, intent.name), if (check) SlashReceipt.Mode.CHECK else SlashReceipt.Mode.RETRY)
                }
            }
            if (result.mode == SlashReceipt.Mode.FINISHED || result.mode == SlashReceipt.Mode.ACCEPTED) {
                withContext(Dispatchers.IO) { runCatching { savePending(owner, intent, remove = true) } }
            }
            publish(owner, result)
            if (result.mode == SlashReceipt.Mode.ACCEPTED) {
                scheduleAcceptedIdleWatchdog(owner, result.intent.id, isGoal = result.intent.name.equals("goal", ignoreCase = true))
                latestSignals[owner]?.let { latest ->
                    observeSession(owner, latest.copy(nowMs = System.currentTimeMillis()))
                }
            }
        }
    }
}
