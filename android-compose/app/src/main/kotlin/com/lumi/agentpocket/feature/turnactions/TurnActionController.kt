package com.lumi.agentpocket

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal enum class TurnActionAccessBlock(val reasonRes: Int) {
    OFFLINE(R.string.turn_actions_offline),
    READ_ONLY(R.string.turn_actions_read_only)
}

internal val TurnActionRefreshSignal.accessBlock: TurnActionAccessBlock?
    get() = when {
        !online -> TurnActionAccessBlock.OFFLINE
        !writable -> TurnActionAccessBlock.READ_ONLY
        else -> null
    }

internal fun TurnActionRefreshSignal.sessionMenuSupport(registry: ChatPlatformRegistry): GatewayTurnActionMenuSupport =
    registry.resolve(platformAgent).gatewayTurnActionMenuSupport(capabilities)

internal class TurnActionRowsState(
    val waiting: Boolean,
    val loadError: String?,
    val capabilities: List<TurnActionCapability>,
    val accessBlock: TurnActionAccessBlock?,
    val selectionEnabled: Boolean,
    val coversEditResend: Boolean,
    val freshSnapshot: TurnActionSnapshot?,
    val targetUnconfirmed: Boolean,
    val retry: () -> Unit,
    val select: (TurnAction) -> Unit
)

/** Cached capabilities keep the row visible while this open menu or sheet verifies them. */
internal class TurnActionRead(private val cached: TurnActionSnapshot?) {
    private var active = true
    private var fresh by mutableStateOf<TurnActionSnapshot?>(null)
    var token: Long = 0
    var error by mutableStateOf<String?>(null)
        private set

    val display: TurnActionSnapshot? get() = fresh ?: cached
    val snapshot: TurnActionSnapshot? get() = fresh
    val verified: Boolean get() = fresh != null
    val waiting: Boolean get() = !verified && error == null

    fun complete(snapshot: TurnActionSnapshot) {
        if (active) {
            fresh = snapshot
            error = null
        }
    }

    fun fail(reason: String) {
        if (active) {
            fresh = null
            error = reason
        }
    }

    fun invalidate() {
        active = false
        fresh = null
    }

    fun selectable(action: TurnAction): TurnActionSnapshot? =
        fresh?.takeIf { active && action in it.available }
}

@Composable
internal fun rememberTurnActionRows(
    sessionId: String,
    anchor: TurnActionAnchor,
    refreshKey: TurnActionRefreshSignal,
    dismiss: () -> Unit,
    source: TurnActionSource? = null
): TurnActionRowsState? {
    val host = LocalTurnActions.current ?: return null
    val sessionMenuSupport = if (anchor.isLatest) refreshKey.sessionMenuSupport(LocalChatPlatformRegistry.current) else null
    if (sessionMenuSupport == GatewayTurnActionMenuSupport.SPECIALIZED) return null
    val ctx = LocalContext.current
    var reloadNonce by remember(host, sessionId, anchor, refreshKey) { mutableIntStateOf(0) }
    val read = remember(host, sessionId, anchor, refreshKey, reloadNonce) {
        TurnActionRead(host.cache.peek(sessionId, anchor, null, refreshKey.platformAgent))
    }
    DisposableEffect(read) {
        onDispose { read.invalidate() }
    }
    LaunchedEffect(read) {
        if (!refreshKey.online) return@LaunchedEffect
        val token = host.cache.begin(sessionId, anchor)
        read.token = token
        try {
            val loaded = withContext(Dispatchers.IO) { host.client.read(sessionId, anchor) }
            if (host.cache.finish(sessionId, anchor, token, loaded, refreshKey)) read.complete(loaded)
        } catch (e: TurnActionContractUnavailable) {
            read.fail(ctx.getString(R.string.turn_actions_native_gateway_required))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            read.fail(PocketErrorHumanizer.format(e, context = ctx))
        }
    }
    val accessBlock = refreshKey.accessBlock
    val waiting = refreshKey.online && read.waiting
    val snapshot = read.display
    val fresh = read.snapshot
    val targetConfirmed = fresh?.bindsSource(anchor, source, sessionId, refreshKey.history) == true
    val bubbleCapabilities = snapshot?.bubbleCapabilities.orEmpty()
    val hasSupportedEditAndResend = bubbleCapabilities.any { it.action == TurnAction.editAndResend }
    val capabilities = if (anchor.isLatest) snapshot?.supported.orEmpty() else bubbleCapabilities
    val hasActionContext = sessionMenuSupport?.hasActionContext(capabilities.isNotEmpty()) ?: true
    return TurnActionRowsState(
        waiting = waiting,
        loadError = read.error.takeIf { !anchor.isLatest || hasActionContext },
        capabilities = capabilities,
        accessBlock = accessBlock.takeIf { hasActionContext },
        selectionEnabled = targetConfirmed && accessBlock == null,
        coversEditResend = !anchor.isLatest && (waiting || hasSupportedEditAndResend ||
            anchor.turnId != null && !targetConfirmed),
        freshSnapshot = fresh,
        targetUnconfirmed = !anchor.isLatest && read.verified && !targetConfirmed,
        retry = {
            read.invalidate()
            reloadNonce += 1
        },
        select = select@{ action ->
            if (accessBlock != null || !host.cache.isCurrent(sessionId, anchor, read.token)) return@select
            val current = read.selectable(action)?.takeIf { it.bindsSource(anchor, source, sessionId, refreshKey.history) }
                ?: return@select
            host.pendingReceipt(forSelection = true)?.let { open ->
                open()
                dismiss()
                return@select
            }
            val selection = buildTurnActionSelection(sessionId, anchor, source, current, action, UUID.randomUUID().toString())
            if (host.select(selection, refreshKey)) dismiss()
        }
    )
}

internal fun buildTurnActionSelection(
    sessionId: String, anchor: TurnActionAnchor, source: TurnActionSource?,
    snapshot: TurnActionSnapshot, action: TurnAction, operationId: String
): String {
    val selection = anchor.putInto(JSONObject().put("session", sessionId).put("action", action.name)
        .put("snapshot", snapshot.data).put("op", operationId))
    if (source != null) selection.put("source", JSONObject().put("messageId", source.messageId).put("role", source.role))
    return selection.toString()
}

internal enum class TurnActionWorkKind { SUBMIT, CHECK_RECEIPT }

internal class TurnActionWork(val kind: TurnActionWorkKind) {
    private val claimed = AtomicBoolean()
    fun claim(): Boolean = claimed.compareAndSet(false, true)
}

internal enum class TurnActionReceiptState(val progress: Int) {
    UNKNOWN(0), MISSING(0), ACCEPTED(1), EXECUTING(2), REJECTED(3), COMPLETED(3);

    val terminal: Boolean get() = this == REJECTED || this == COMPLETED

    companion object {
        fun fromWire(state: String): TurnActionReceiptState = when (state) {
            "applied", "running" -> EXECUTING
            "completed" -> COMPLETED
            "rejected", "cancelled", "skipped", "failed", "error" -> REJECTED
            "accepted", "queued", "sending" -> ACCEPTED
            else -> UNKNOWN
        }
    }
}

internal data class TurnActionReceipt(
    val state: TurnActionReceiptState,
    val result: JSONObject? = null,
    val reason: String? = null,
    val deliveryOperationId: String? = null,
    val settledPayload: JSONObject? = result
)

internal class TurnActionSubmission(val body: JSONObject)

internal class TurnActionConfirmationState {
    val snapshotCache = TurnActionSnapshotCache()
    var current by mutableStateOf<TurnActionConfirmation?>(null)
    var hidden by mutableStateOf(false)
        private set

    private var failureReviewed by mutableStateOf(false)

    val blocksSelection: Boolean
        get() = current?.let {
            it.busy || it.hasAttempt && !it.isSettledReceipt && !(hidden && failureReviewed)
        } == true

    fun select(confirmation: TurnActionConfirmation) {
        if (!blocksSelection) {
            current = confirmation
            failureReviewed = false
        }
        hidden = false
    }

    fun dismiss(confirmation: TurnActionConfirmation) {
        if (current !== confirmation || confirmation.busy) return
        if (confirmation.receipt?.state == TurnActionReceiptState.REJECTED) {
            failureReviewed = true
            hidden = true
        } else if (confirmation.isSettledReceipt) {
            current = null
            hidden = false
        } else if (confirmation.needsReceipt) hidden = true
        else current = null
    }

    fun discard(confirmation: TurnActionConfirmation) {
        if (current !== confirmation || confirmation.busy) return
        current = null
        hidden = false
        failureReviewed = false
    }

    fun reopen() { hidden = false }

    /** Call on navigation away, before replacing the chat view. Reuse this state for the same connection and session. */
    fun onLeaveSession() {
        hidden = true
        if (current?.retainReceiptOnLeave() != true) current = null
    }
}

internal class TurnActionConfirmation(
    selection: String,
    private val selectedUnder: TurnActionRefreshSignal? = null
) {
    private val choice = JSONObject(selection)
    val sessionId: String = choice.getString("session")
    val anchor = TurnActionAnchor.fromConfirmation(choice)
    private val source = choice.optJSONObject("source")?.let {
        TurnActionSource(it.getString("messageId"), it.getString("role"))
    }
    val operationId: String = choice.getString("op")
    val action: TurnAction = TurnAction.valueOf(choice.getString("action"))
    val snapshot = TurnActionSnapshot(choice.getJSONObject("snapshot"))
    val canRevertResend = snapshot.isRevertAndResend(action)
    val hasFileReverts = snapshot.fileChanges.isNotEmpty()
    val isMultiInput: Boolean get() = snapshot.userInputCount > 1
    var selectedDraftIndex by mutableIntStateOf(0)
    var edited by mutableStateOf(snapshot.text.ifBlank { snapshot.turnInputs.firstOrNull()?.text.orEmpty() })
    var revertOriginal by mutableStateOf(canRevertResend)
    val hasMultiInputLossWarning: Boolean
        get() = snapshot.requiresMultiInputLossWarning(action, revertOriginal)
    var body by mutableStateOf<String?>(null)
        private set
    var work by mutableStateOf(
        if (action == TurnAction.retryTurn && !canRevertResend) TurnActionWork(TurnActionWorkKind.SUBMIT) else null
    )
        private set
    var receipt by mutableStateOf<TurnActionReceipt?>(null)
        private set
    var deliveryOperationId by mutableStateOf<String?>(null)
        private set
    val result: JSONObject? get() = receipt?.result
    val isResendAction: Boolean
        get() = action == TurnAction.editAndResend || action == TurnAction.retryTurn
    val isSettledReceipt: Boolean
        get() = when (receipt?.state) {
            TurnActionReceiptState.COMPLETED -> true
            TurnActionReceiptState.ACCEPTED, TurnActionReceiptState.EXECUTING -> isResendAction
            else -> false
        }
    val settledResult: JSONObject?
        get() {
            val currentReceipt = receipt ?: return null
            if (currentReceipt.state == TurnActionReceiptState.COMPLETED) {
                return currentReceipt.result ?: currentReceipt.settledPayload
            }
            if (isResendAction && (currentReceipt.state == TurnActionReceiptState.ACCEPTED ||
                currentReceipt.state == TurnActionReceiptState.EXECUTING)
            ) {
                return currentReceipt.settledPayload ?: JSONObject()
            }
            return null
        }
    var error by mutableStateOf("")
        private set
    var expired by mutableStateOf(false)
        private set
    var rollbackPlanChanged by mutableStateOf(false)
        private set
    var receiptOnly by mutableStateOf(false)
        private set
    private var attemptedAt by mutableStateOf<Long?>(null)
    private var receiptSeen by mutableStateOf(false)
    private var activeSubmission by mutableStateOf<TurnActionSubmission?>(null)
    private var mayHaveBeenAdmitted by mutableStateOf(false)

    val sending: Boolean get() = work?.kind == TurnActionWorkKind.SUBMIT
    val busy: Boolean get() = work != null
    val hasAttempt: Boolean get() = attemptedAt != null
    val canReselectAfterMissing: Boolean
        get() = hasAttempt && receipt?.state == TurnActionReceiptState.MISSING && (expired || retryWindowClosed) &&
            activeSubmission == null && !mayHaveBeenAdmitted
    val needsReceipt: Boolean
        get() = when (receipt?.state) {
            TurnActionReceiptState.UNKNOWN, TurnActionReceiptState.ACCEPTED, TurnActionReceiptState.EXECUTING -> true
            TurnActionReceiptState.MISSING -> !canReselectAfterMissing
            else -> false
        }
    val willRevertNow: Boolean
        get() = action == TurnAction.rollbackTurn || (canRevertResend && revertOriginal)
    private val isAppendEdit: Boolean
        get() = action == TurnAction.editAndResend && !willRevertNow

    // The gateway can expire finished lifecycle receipts after 24 hours.
    val retryWindowClosed: Boolean
        get() = attemptedAt?.let { System.nanoTime() - it >= TimeUnit.HOURS.toNanos(24) } == true

    private fun sameAuthority(current: TurnActionRefreshSignal?): Boolean {
        val origin = selectedUnder ?: return false
        if (current == null || !current.writable) return false
        val sessionMatches = if (isAppendEdit) {
            current.platformAgent == origin.platformAgent &&
                current.chatOpenNonce == origin.chatOpenNonce &&
                current.turnWriteRevision == origin.turnWriteRevision &&
                current.capabilities == origin.capabilities
        } else {
            current.copy(online = true) == origin.copy(online = true)
        }
        return sessionMatches && (source == null || snapshot.bindsSource(anchor, source, sessionId, current.history))
    }

    fun allowsSubmission(current: TurnActionRefreshSignal?): Boolean =
        activeSubmission == null && !expired && current?.online == true && sameAuthority(current) &&
            (!hasAttempt || !receiptSeen && !retryWindowClosed && receipt?.state == TurnActionReceiptState.MISSING)

    @Synchronized
    fun expireIfOutdated(current: TurnActionRefreshSignal?) {
        if (!sameAuthority(current)) expired = true
    }

    @Synchronized
    fun expireForChangedSource() {
        expired = true
    }

    @Synchronized
    fun expireOnGatewayRejection(error: PocketHttp.ApiError): Boolean {
        val revoked = error.status == 401 || error.status == 403 || error.code in setOf(
            "SESSION_READ_ONLY", "READ_ONLY", "TURN_ACTION_UNAVAILABLE", "TURN_ACTION_UNSUPPORTED",
            "TURN_CHANGED", "TURN_SELECTION_AMBIGUOUS", "FILE_REVERT_CONFIRM_REQUIRED"
        )
        if (revoked) expired = true
        return revoked
    }

    val validText: Boolean
        get() = action != TurnAction.editAndResend || edited.isNotBlank() && edited.length <= 12000

    @Synchronized
    fun schedule(kind: TurnActionWorkKind, current: TurnActionRefreshSignal?) {
        expireIfOutdated(current)
        if (busy || result != null) return
        val allowed = when (kind) {
            TurnActionWorkKind.SUBMIT -> validText && allowsSubmission(current)
            TurnActionWorkKind.CHECK_RECEIPT -> hasAttempt && current?.online == true
        }
        if (allowed) {
            error = ""
            work = TurnActionWork(kind)
        }
    }

    @Synchronized
    fun finishWork(completed: TurnActionWork) {
        if (work === completed) work = null
    }

    fun discardUnclaimedWork() {
        work?.let { if (it.claim()) finishWork(it) }
    }

    @Synchronized
    fun retainReceiptOnLeave(): Boolean {
        // Share the lock with requestForSubmission so leaving and starting a POST have a definite order.
        expired = true
        discardUnclaimedWork()
        receiptOnly = hasAttempt
        return hasAttempt
    }

    @Synchronized
    fun recordReceipt(checked: TurnActionReceipt) {
        if (checked.state == TurnActionReceiptState.MISSING && receiptSeen) return
        val deliveryId = checked.deliveryOperationId
        if (deliveryId != null) {
            if (deliveryOperationId != null && deliveryOperationId != deliveryId) return
            deliveryOperationId = deliveryId
        }
        if (checked.state != TurnActionReceiptState.MISSING) receiptSeen = true
        val previous = receipt
        if (previous == null || !previous.state.terminal && checked.state.progress >= previous.state.progress) {
            receipt = checked
        } else if (previous.state == checked.state && previous.reason.isNullOrBlank() && !checked.reason.isNullOrBlank()) {
            receipt = previous.copy(reason = checked.reason)
        }
        error = ""
    }

    @Synchronized
    fun recordError(message: String) { error = message }

    /** Register one attempt after checking the latest receipt and preview. Its write permission stays live. */
    @Synchronized
    fun requestForSubmission(
        current: TurnActionRefreshSignal?,
        latestPlan: TurnActionSnapshot
    ): TurnActionSubmission? {
        expireIfOutdated(current)
        if (!allowsSubmission(current)) return null
        val existingBody = body
        val confirmed = when {
            willRevertNow -> snapshot.matchesRollbackPlan(latestPlan, action, anchor)
            isAppendEdit -> snapshot.matchesAppendEditTarget(latestPlan, anchor) &&
                (existingBody == null || JSONObject(existingBody).opt("expectedTurnId") == latestPlan.data.opt("expectedTurnId"))
            else -> snapshot.matchesConfirmedTarget(latestPlan, action, anchor)
        }
        if (!confirmed) {
            rollbackPlanChanged = willRevertNow
            expired = true
            return null
        }

        val expectedTurnIdOverride = if (isAppendEdit) latestPlan.data.opt("expectedTurnId") else null
        val attempt = TurnActionSubmission(request(expectedTurnIdOverride = expectedTurnIdOverride))
        activeSubmission = attempt
        if (!hasAttempt) attemptedAt = System.nanoTime()
        receipt = TurnActionReceipt(TurnActionReceiptState.UNKNOWN)
        return attempt
    }

    @Synchronized
    fun authorizeWrite(attempt: TurnActionSubmission, current: TurnActionRefreshSignal?, stillCurrent: Boolean): Boolean {
        if (activeSubmission !== attempt) return false
        if (!stillCurrent || current?.online != true || !sameAuthority(current)) expired = true
        return !expired
    }

    @Synchronized
    fun finishSubmission(attempt: TurnActionSubmission, notAdmitted: Boolean) {
        if (activeSubmission !== attempt) return
        if (!notAdmitted) mayHaveBeenAdmitted = true
        activeSubmission = null
    }

    /** Keep the exact effect and operation ID for receipt lookup and an explicitly authorized retry. */
    fun request(expectedTurnIdOverride: Any? = null): JSONObject {
        body?.let { return JSONObject(it) }
        return snapshot.request(
            action = action,
            operationId = operationId,
            anchor = anchor,
            edited = edited,
            revert = canRevertResend && revertOriginal,
            confirmFileRevert = willRevertNow && hasFileReverts,
            expectedTurnIdOverride = expectedTurnIdOverride
        ).also { body = it.toString() }
    }
}
