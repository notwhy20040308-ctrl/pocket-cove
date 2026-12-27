package com.lumi.agentpocket

import android.content.Context
import java.io.IOException
import java.net.URLEncoder
import java.util.function.BooleanSupplier
import org.json.JSONArray
import org.json.JSONObject

internal const val TURN_MULTI_INPUT_LOSS_WARNING_THRESHOLD = 2

internal enum class TurnAction(val label: Int) {
    retryTurn(R.string.turn_retry), editAndResend(R.string.turn_edit),
    rollbackTurn(R.string.turn_rollback), resetSession(R.string.turn_reset)
}

internal data class RollbackFileChange(val path: String, val action: String)

internal data class TurnActionDraftInput(
    val index: Int,
    val messageId: String,
    val text: String,
    val plain: Boolean
)

internal data class TurnActionCapability(
    val action: TurnAction,
    val supported: Boolean,
    val available: Boolean,
    val reason: String?,
    val mode: String
)

internal data class TurnActionRefreshSignal(
    val running: Boolean,
    val currentTurnId: String,
    val queuedCount: Int,
    val chatLoadedNonce: Long,
    val hasCancelableQueued: Boolean = false,
    val writable: Boolean = true,
    val capabilities: Set<String> = emptySet(),
    val online: Boolean = true,
    val platformAgent: String = "",
    val chatOpenNonce: Long = 0,
    val turnWriteRevision: Long = 0
) {
    // Source verification uses the latest projection without turning all transcript edits into refresh signals.
    var history: PocketModels.ConversationMapData? = null
}

internal fun ChatProjection.turnActionRefreshSignal(session: SessionProjection): TurnActionRefreshSignal =
    TurnActionRefreshSignal(
        running = isChatSessionRunning(chatStatus, session.status, runProgress),
        currentTurnId = currentTurnId,
        queuedCount = queuedOperations.size,
        chatLoadedNonce = chatLoadedNonce,
        hasCancelableQueued = queuedOperations.any { it.canCancel != false },
        writable = session.writable,
        capabilities = session.capabilities.toSet(),
        online = connMeta.online && !offlineDemoMode,
        platformAgent = session.agent,
        chatOpenNonce = chatOpenNonce,
        turnWriteRevision = turnWriteRevision
    ).also { it.history = mapData }

internal fun formatTurnActionUnavailableSummary(
    capabilities: List<TurnActionCapability>,
    labelOf: (TurnAction) -> String,
    genericReason: String,
    formatAll: (String) -> String,
    formatItem: (String, String) -> String
): String? {
    val disabled = capabilities.filter { it.supported && !it.available }
    if (disabled.isEmpty()) return null
    val grouped = LinkedHashMap<String, MutableList<TurnAction>>()
    for (cap in disabled) {
        val reason = cap.reason?.trim()?.takeIf { it.isNotEmpty() } ?: genericReason
        grouped.getOrPut(reason) { mutableListOf() }.add(cap.action)
    }
    val totalSupported = capabilities.count { it.supported }
    if (disabled.size == totalSupported && grouped.size == 1) {
        return formatAll(grouped.keys.first())
    }
    return grouped.entries.joinToString(" · ") { (reason, actions) ->
        val labels = actions.joinToString(" / ") { labelOf(it) }
        formatItem(labels, reason)
    }
}

internal data class TurnActionUserCandidate(
    val messageId: String,
    val turnId: String,
    val previewText: String = "",
    val reference: String = ""
)

internal sealed class TurnActionTargetResolution {
    data class Resolved(val anchor: TurnActionAnchor, val clickedUserMessageId: String?) : TurnActionTargetResolution()
    data object MissingTurnId : TurnActionTargetResolution()
    data object NotFound : TurnActionTargetResolution()
}

internal data class TurnActionSource(val messageId: String, val role: String) {
    fun matches(sessionId: String, anchor: TurnActionAnchor, history: PocketModels.ConversationMapData?): Boolean {
        if (history?.sessionId != sessionId) return false
        val row = history.turns.singleOrNull { it.id == messageId } ?: return false
        return row.role == role && row.nativeTurnId() == anchor.turnId && !WorkbenchModels.isPendingSend(row.status)
    }
}

internal fun PocketModels.TurnNode.nativeTurnId(): String? {
    val wire = raw ?: return turnId?.takeIf { it.isNotEmpty() }
    if (wire.isNull("turnId")) return null
    return wire.opt("turnId") as? String ?: ""
}

internal fun resolveTurnActionTarget(
    sessionId: String,
    node: PocketModels.TurnNode,
    mapData: PocketModels.ConversationMapData?
): TurnActionTargetResolution {
    if (mapData?.sessionId != sessionId || node.id?.isTurnActionId() != true || WorkbenchModels.isPendingSend(node.status)) {
        return TurnActionTargetResolution.NotFound
    }
    val userId = node.id?.takeIf { node.role == "user" && it.isTurnActionId() }
    val turnId = node.nativeTurnId()
    return when {
        turnId != null && turnId.isTurnActionId() && (node.role == "assistant" || userId != null) ->
            TurnActionTargetResolution.Resolved(TurnActionAnchor(turnId = turnId), userId)
        turnId == null && userId != null ->
            TurnActionTargetResolution.Resolved(TurnActionAnchor(messageId = userId), userId)
        node.role == "assistant" -> TurnActionTargetResolution.MissingTurnId
        else -> TurnActionTargetResolution.NotFound
    }
}

internal fun List<TurnActionUserCandidate>.withLocalLabels(
    sessionId: String,
    history: PocketModels.ConversationMapData?
): List<TurnActionUserCandidate> {
    if (history?.sessionId != sessionId) return this
    val byId = history.turns.groupBy { it.id }
    return map { candidate ->
        val row = byId[candidate.messageId]?.singleOrNull()?.takeIf {
            it.role == "user" && it.nativeTurnId() == candidate.turnId && !WorkbenchModels.isPendingSend(it.status)
        } ?: return@map candidate
        candidate.copy(
            previewText = row.fullText.orEmpty().ifBlank { row.shortLabel.orEmpty() },
            reference = WorkbenchModels.formatDisplayRef(row.reference, row.operationId)
        )
    }
}

internal class TurnActionSnapshot(val data: JSONObject) {
    val capabilities: List<TurnActionCapability> = TurnAction.entries.map { action ->
        val capability = data.optJSONObject("turnActions")?.optJSONObject(action.name)
        val supported = capability?.optBoolean("supported") == true
        val available = supported && capability.optBoolean("available")
        val reason = capability
            ?.takeUnless { it.isNull("reason") }
            ?.optString("reason")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val mode = capability
            ?.takeUnless { it.isNull("mode") }
            ?.optString("mode")
            ?.trim()
            .orEmpty()
        TurnActionCapability(
            action = action,
            supported = supported,
            available = available,
            reason = reason,
            mode = mode
        )
    }
    val supported: List<TurnActionCapability> = capabilities.filter { it.supported }
    val available: List<TurnAction> = capabilities.filter { it.available }.map { it.action }
    val bubbleCapabilities: List<TurnActionCapability> = supported.filter { it.action != TurnAction.resetSession }
    val inputMessageId: String? = (data.optJSONObject("input")?.opt("messageId") as? String)
        ?.takeIf(String::isTurnActionId)
    val text: String = data.optJSONObject("input")?.optString("text").orEmpty()
    val turnInputs: List<TurnActionDraftInput> = run {
        val arr = data.optJSONArray("turnInputs") ?: return@run emptyList()
        buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val msgId = item.optString("messageId").trim()
                val body = item.takeUnless { it.isNull("text") }?.optString("text").orEmpty()
                val idx = item.optInt("index", i + 1).coerceAtLeast(1)
                val plain = item.optBoolean("plain", body.isNotBlank())
                add(TurnActionDraftInput(index = idx, messageId = msgId, text = body, plain = plain))
            }
        }
    }
    val userInputCount: Int = maxOf(
        turnInputs.size,
        data.optJSONObject("rollbackPreview")?.optInt("userInputCount", 0) ?: 0
    )
    val hasUnresolvedSelection: Boolean get() = data.has("selection")
    val removedStepCount: Int = data.optJSONObject("rollbackPreview")?.optInt("removedStepCount", 0) ?: 0
    val fileChanges: List<RollbackFileChange> = run {
        val arr = data.optJSONObject("rollbackPreview")?.optJSONArray("fileChanges") ?: return@run emptyList()
        buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val path = item.optString("path").ifBlank { item.optString("fileUri") }
                if (path.isNotBlank()) add(RollbackFileChange(path, item.optString("action", "modify")))
            }
        }
    }

    fun capabilityOf(action: TurnAction): TurnActionCapability? =
        capabilities.firstOrNull { it.action == action }

    fun reasonOf(action: TurnAction): String? = capabilityOf(action)?.reason

    fun modeOf(action: TurnAction): String = capabilityOf(action)?.mode.orEmpty()

    fun isRevertAndResend(action: TurnAction): Boolean = modeOf(action) == "revertAndResend"

    fun requiresMultiInputLossWarning(action: TurnAction, revertOriginal: Boolean): Boolean {
        if (userInputCount <= TURN_MULTI_INPUT_LOSS_WARNING_THRESHOLD) return false
        return when (action) {
            TurnAction.rollbackTurn -> true
            TurnAction.editAndResend -> isRevertAndResend(action) && revertOriginal
            else -> false
        }
    }

    fun candidatesFor(turnId: String): List<TurnActionUserCandidate> {
        val selection = data.optJSONObject("selection") ?: return emptyList()
        if (selection.optString("status") != "ambiguous" || data.has("input")) return emptyList()
        val candidates = selection.optJSONArray("candidates") ?: return emptyList()
        val seen = linkedSetOf<String>()
        for (i in 0 until candidates.length()) {
            val item = candidates.optJSONObject(i) ?: return emptyList()
            if (item.opt("turnId") != turnId) return emptyList()
            val id = (item.opt("messageId") as? String)?.takeIf(String::isTurnActionId) ?: return emptyList()
            seen += id
        }
        return if (seen.size < 2) emptyList() else seen.map { TurnActionUserCandidate(it, turnId) }
    }

    fun binds(anchor: TurnActionAnchor, clickedUserMessageId: String? = null): Boolean {
        if (!data.has("expectedTurnId")) return false
        val expectedTurn = data.opt("expectedTurnId")
        if (expectedTurn != JSONObject.NULL && (expectedTurn !is String || !expectedTurn.isTurnActionId())) return false
        if (hasUnresolvedSelection) return false
        if (anchor.isLatest) return true
        val id = inputMessageId ?: return false
        if (data.optJSONObject("input")?.opt("text") !is String) return false
        return (anchor.messageId == null || id == anchor.messageId) &&
            (clickedUserMessageId == null || id == clickedUserMessageId)
    }

    fun bindsSource(
        anchor: TurnActionAnchor, source: TurnActionSource?, sessionId: String, history: PocketModels.ConversationMapData?
    ): Boolean {
        if (!binds(anchor)) return false
        if (source == null) return true
        if (!source.matches(sessionId, anchor, history)) return false
        if (source.role != "user" || source.messageId == inputMessageId) return true
        // Multi-input whole-turn snapshots (.178+) bind the entire turnId directly; source.matches
        // already verified that the clicked user bubble belongs to this session and turnId.
        if (anchor.turnId != null && anchor.messageId == null && (turnInputs.size > 1 || userInputCount > 1)) {
            return true
        }
        // Codex rollout IDs can differ from the native ID of a uniquely resolved input.
        if (anchor.turnId == null || anchor.messageId != null || text.isBlank()) return false
        val displayed = history?.turns?.singleOrNull { row ->
            row.role == "user" && row.nativeTurnId() == anchor.turnId && !WorkbenchModels.isPendingSend(row.status)
        }
        return displayed?.id == source.messageId && !displayed.truncated && displayed.fullText == text
    }

    private fun hasResendInput(): Boolean =
        inputMessageId != null && data.optJSONObject("input")?.opt("text") is String && text.isNotBlank()

    fun matchesConfirmedTarget(latest: TurnActionSnapshot, action: TurnAction, anchor: TurnActionAnchor): Boolean =
        binds(anchor) && latest.binds(anchor) &&
            data.opt("expectedTurnId") == latest.data.opt("expectedTurnId") &&
            action in latest.available && inputMessageId == latest.inputMessageId && text == latest.text &&
            (action != TurnAction.editAndResend && action != TurnAction.retryTurn ||
                hasResendInput() && latest.hasResendInput())

    fun matchesAppendEditTarget(latest: TurnActionSnapshot, anchor: TurnActionAnchor): Boolean =
        binds(anchor) && latest.binds(anchor) &&
            TurnAction.editAndResend in latest.available &&
            inputMessageId == latest.inputMessageId && text == latest.text &&
            hasResendInput() && latest.hasResendInput()

    fun matchesRollbackPlan(
        latest: TurnActionSnapshot, action: TurnAction, anchor: TurnActionAnchor = TurnActionAnchor()
    ): Boolean =
        matchesConfirmedTarget(latest, action, anchor) && TurnAction.rollbackTurn in latest.available &&
            modeOf(action) == latest.modeOf(action) &&
            data.optJSONObject("rollbackPreview")?.rollbackPlan() == latest.data.optJSONObject("rollbackPreview")?.rollbackPlan()
    fun request(
        action: TurnAction,
        operationId: String,
        anchor: TurnActionAnchor,
        edited: String,
        revert: Boolean = false,
        confirmFileRevert: Boolean = false,
        expectedTurnIdOverride: Any? = null
    ): JSONObject {
        require(action in available && binds(anchor) && (action != TurnAction.resetSession || anchor.isLatest))
        val expectedTurnId = expectedTurnIdOverride ?: data.get("expectedTurnId")
        return JSONObject().put("action", action.name).put("operationId", operationId)
            .put("expectedTurnId", expectedTurnId).apply {
                if (action != TurnAction.resetSession) anchor.putInto(this)
                if (action == TurnAction.editAndResend) put("text", edited)
                // The executor re-evaluates capabilities. An append request must carry its original intent.
                if (action == TurnAction.editAndResend || action == TurnAction.retryTurn) {
                    put("revert", revert)
                }
                if (confirmFileRevert && action != TurnAction.resetSession) {
                    put("confirmFileRevert", true)
                }
            }
    }

    fun request(
        action: TurnAction, operationId: String, messageId: String?, edited: String,
        revert: Boolean = false, confirmFileRevert: Boolean = false
    ): JSONObject = request(action, operationId, TurnActionAnchor(messageId = messageId), edited, revert, confirmFileRevert)
}

private fun JSONObject.rollbackPlan(): Map<String, Any?> = keys().asSequence().associateWith { key ->
    val value = opt(key)
    if (key == "fileChanges" && value is JSONArray) {
        // Compare the full file identities and effects. The adapter may return them in another order.
        List(value.length()) { value.opt(it).rollbackValue() }.groupingBy { it }.eachCount()
    } else value.rollbackValue()
}

private fun Any?.rollbackValue(): Any? = when (this) {
    null, JSONObject.NULL -> null
    is JSONObject -> keys().asSequence().associateWith { opt(it).rollbackValue() }
    is JSONArray -> List(length()) { opt(it).rollbackValue() }
    else -> this
}

internal class TurnActionContractUnavailable : Exception()
internal class TurnActionEditUnavailable(message: String? = null) : Exception(message)

private typealias TurnActionRequest = (String, String, JSONObject?) -> JSONObject

internal class TurnActionRoute(
    val read: (String) -> JSONObject,
    val post: (String, JSONObject, BooleanSupplier) -> JSONObject
) {
    constructor(request: TurnActionRequest) : this(
        { path -> request("GET", path, null) },
        { path, body, canWrite ->
            if (!canWrite.asBoolean) throw PocketHttp.WriteNotAuthorized()
            request("POST", path, body)
        }
    )
}

internal class TurnActionClient(
    private val request: TurnActionRequest,
    private val routes: () -> List<TurnActionRoute>
) {
    constructor(request: TurnActionRequest) : this(request, { listOf(TurnActionRoute(request)) })

    constructor(context: Context, store: PocketStore) : this(
        { method, target, body -> PocketHttp.request(context, store, method, target, body) },
        { actionRoutes(context, store) }
    )

    private fun path(id: String) = "/api/agents/sessions/" + URLEncoder.encode(id, "UTF-8") + "/turn-actions"

    fun read(id: String, anchor: TurnActionAnchor): TurnActionSnapshot =
        if (anchor.turnId != null) readOnRoute(id, anchor).snapshot
        else read(id, anchor) { target -> request("GET", target, null) }

    fun read(id: String, messageId: String?): TurnActionSnapshot = read(id, TurnActionAnchor(messageId = messageId))

    fun prepareAppendEdit(
        sessionId: String, anchor: TurnActionAnchor, source: TurnActionSource,
        selectedUnder: TurnActionRefreshSignal, operationId: String, text: String, originalText: String,
        currentRefresh: () -> TurnActionRefreshSignal?
    ): TurnActionConfirmation? {
        if (currentRefresh() == null) return null
        val root = read(sessionId, anchor)
        if (currentRefresh() == null) return null
        val turnId = anchor.turnId
        val chosen = if (turnId != null && root.hasUnresolvedSelection) {
            if (root.candidatesFor(turnId).none { it.messageId == source.messageId }) throw TurnActionEditUnavailable()
            TurnActionAnchor(turnId, source.messageId)
        } else anchor
        val snapshot = if (chosen == anchor) root else read(sessionId, chosen)
        val live = currentRefresh() ?: return null
        if (!snapshot.bindsSource(chosen, source, sessionId, live.history) ||
            PocketModels.cleanMessageText(snapshot.text) != originalText
        ) throw TurnActionEditUnavailable()
        val action = TurnAction.editAndResend
        if (action !in snapshot.available) throw TurnActionEditUnavailable(snapshot.reasonOf(action))
        val choice = buildTurnActionSelection(sessionId, chosen, source, snapshot, action, operationId)
        return TurnActionConfirmation(choice, selectedUnder).apply {
            edited = text
            revertOriginal = false
        }
    }

    private data class VerifiedRead(val snapshot: TurnActionSnapshot, val route: TurnActionRoute)

    private fun readOnRoute(id: String, anchor: TurnActionAnchor): VerifiedRead {
        var unreachable: IOException? = null
        for (route in routes()) {
            try {
                return VerifiedRead(read(id, anchor, route.read), route)
            } catch (e: IOException) {
                unreachable = e
            }
        }
        throw unreachable ?: IOException("Gateway is unavailable")
    }

    private fun read(id: String, anchor: TurnActionAnchor, get: (String) -> JSONObject): TurnActionSnapshot {
        val result = get(path(id) + anchor.queryString())
        if (anchor.turnId != null) {
            // A single-input reply does not echo the selector. Verify the same route's
            // contract before enabling writes, including when preflighting a frozen selection.
            val health = get(MobileWireRoutes.HEALTH + "?readonly=1")
            val revision = coordinationRelease.matchEntire(health.optString("version"))
                ?.groupValues?.get(1)?.toIntOrNull()
            if (health.optString("app") != "agent-pocket-gateway" || revision == null || revision < 176) {
                throw TurnActionContractUnavailable()
            }
        }
        return TurnActionSnapshot(result)
    }

    private companion object {
        val coordinationRelease = Regex("""\d+\.\d+\.\d+-coordination\.(\d+)""")

        fun actionRoutes(context: Context, store: PocketStore): List<TurnActionRoute> {
            val routes = PocketHttp.orderedCandidatesForRequest(context, store)
            val provenLan = if (store.get("net_mode", "auto") == "lan" && store.get("last_good_channel", "") == "lan") {
                val lastGood = store.get("last_good_base", "")
                routes.firstOrNull { it.baseUrl == lastGood }
            } else null
            if (routes.isEmpty()) throw IOException("Gateway is unavailable")
            val ordered = if (provenLan == null) routes else listOf(provenLan) + routes.filter { it !== provenLan }
            return ordered.map { endpoint ->
                TurnActionRoute(
                    read = { target -> PocketHttp.requestOnce(context, store, endpoint, target, "GET", null) },
                    post = { target, body, canWrite ->
                        PocketHttp.requestGuardedPostOnce(context, store, endpoint, target, body, canWrite)
                    }
                )
            }
        }
    }

    fun submitConfirmed(
        confirmation: TurnActionConfirmation,
        currentRefresh: () -> TurnActionRefreshSignal?,
        stillCurrent: () -> Boolean
    ): TurnActionReceipt? {
        if (!stillCurrent()) return null
        val initialRefresh = currentRefresh()
        confirmation.expireIfOutdated(initialRefresh)
        if (!confirmation.allowsSubmission(initialRefresh)) return null

        if (confirmation.hasAttempt) {
            val receipt = lookupReceipt(confirmation)
            confirmation.recordReceipt(receipt)
            if (receipt.state != TurnActionReceiptState.MISSING || !stillCurrent()) return null
            val afterLookup = currentRefresh()
            confirmation.expireIfOutdated(afterLookup)
            if (!confirmation.allowsSubmission(afterLookup)) return null
        }

        try {
            val verified = readOnRoute(confirmation.sessionId, confirmation.anchor)
            if (!stillCurrent()) return null
            val attempt = confirmation.requestForSubmission(currentRefresh(), verified.snapshot) ?: return null
            val canWrite = BooleanSupplier { confirmation.authorizeWrite(attempt, currentRefresh(), stillCurrent()) }
            val reply = try {
                verified.route.post(path(confirmation.sessionId), attempt.body, canWrite).also {
                    confirmation.finishSubmission(attempt, notAdmitted = false)
                }
            } catch (error: Exception) {
                val rejected = error is PocketHttp.ApiError && confirmation.expireOnGatewayRejection(error) &&
                    PocketHttp.wasDefinitelyRejected(error)
                confirmation.finishSubmission(attempt, notAdmitted = PocketHttp.wasNotForwarded(error) || rejected)
                throw error
            }
            return decodeReceipt(reply, confirmation, fromLookup = false)
        } catch (error: TurnActionContractUnavailable) {
            confirmation.expireForChangedSource()
            throw error
        } catch (error: PocketHttp.ApiError) {
            confirmation.expireOnGatewayRejection(error)
            throw error
        }
    }

    fun lookupReceipt(confirmation: TurnActionConfirmation): TurnActionReceipt {
        val path = "/api/operations/" + URLEncoder.encode(confirmation.operationId, "UTF-8")
        val reply = try {
            request("GET", path, null)
        } catch (error: PocketHttp.ApiError) {
            if (error.status == 404 && error.code == "OPERATION_NOT_FOUND") {
                return TurnActionReceipt(TurnActionReceiptState.MISSING)
            }
            confirmation.expireOnGatewayRejection(error)
            throw error
        }

        return decodeReceipt(reply, confirmation, fromLookup = true)
    }

    private fun decodeReceipt(
        reply: JSONObject,
        confirmation: TurnActionConfirmation,
        fromLookup: Boolean
    ): TurnActionReceipt {
        val payload = if (fromLookup) reply.optJSONObject("result") else reply
        val reset = confirmation.action == TurnAction.resetSession
        val successor = if (reset) payload?.optJSONObject("session")?.wireString("id") else null
        val parentId = confirmation.operationId
        val sessionId = confirmation.sessionId
        val scopes = listOfNotNull(payload, reply.takeIf { fromLookup })
        val allowedSessions = listOfNotNull(sessionId, successor)
        if (reply.wireString("operationId") != parentId ||
            scopes.any { !it.isNull("sessionId") && it.wireString("sessionId") !in allowedSessions }
        ) {
            throw IOException("The gateway returned a different operation receipt")
        }

        // POST puts the delivery beside the write result. Receipt GET puts it under result.
        val deliveries = scopes.mapNotNull {
            if (it.isNull("operation")) null
            else it.optJSONObject("operation") ?: throw IOException("The gateway returned an invalid delivery receipt")
        }
        val checkpointIds = scopes.mapNotNull { it.wireString("deliveryOperationId") }
        val deliveryIds = (checkpointIds + deliveries.mapNotNull { it.wireString("operationId") }).distinct()
        val deliveryId = deliveryIds.singleOrNull()
        val knownDeliveryId = confirmation.deliveryOperationId
        if (deliveryIds.size > 1 || deliveryId == parentId ||
            (deliveryId != null && knownDeliveryId != null && deliveryId != knownDeliveryId) ||
            deliveries.any { it.wireString("operationId") != deliveryId || it.wireString("sessionId") != sessionId } ||
            (deliveries.isNotEmpty() && deliveryId == null)
        ) {
            throw IOException("The gateway returned a different delivery receipt")
        }

        val delivery = deliveries.firstOrNull()
        val outer = reply.wireReceiptState()
        val state = if (delivery != null) {
            val native = delivery.wireReceiptState()
            val outcome = delivery.wireString("turnOutcome")
            if (native == TurnActionReceiptState.COMPLETED && outcome in setOf("error", "interrupted", "failed", "cancelled")) {
                TurnActionReceiptState.REJECTED
            } else native
        } else {
            val knownDelivery = deliveryId != null || knownDeliveryId != null
            when (confirmation.action) {
                TurnAction.retryTurn, TurnAction.editAndResend -> when (outer) {
                    // The write may be finished while the native send is still pending.
                    TurnActionReceiptState.COMPLETED, TurnActionReceiptState.EXECUTING -> TurnActionReceiptState.ACCEPTED
                    TurnActionReceiptState.REJECTED -> if (knownDelivery) TurnActionReceiptState.UNKNOWN else outer
                    else -> outer
                }
                TurnAction.rollbackTurn, TurnAction.resetSession -> {
                    val hasResult = if (reset) successor != null else payload?.opt("rolledBack") == true
                    val synchronousReply = !fromLookup && reply.wireString("receiptState") == null && reply.wireString("state") == null
                    when {
                        hasResult && (synchronousReply || outer == TurnActionReceiptState.COMPLETED) ->
                            TurnActionReceiptState.COMPLETED
                        outer == TurnActionReceiptState.COMPLETED -> TurnActionReceiptState.UNKNOWN
                        else -> outer
                    }
                }
            }
        }
        val responsePayload = payload ?: reply
        val isResend = confirmation.action == TurnAction.editAndResend || confirmation.action == TurnAction.retryTurn
        val settled = state == TurnActionReceiptState.COMPLETED ||
            (isResend && (state == TurnActionReceiptState.ACCEPTED || state == TurnActionReceiptState.EXECUTING))
        return TurnActionReceipt(
            state = state,
            result = responsePayload.takeIf { state == TurnActionReceiptState.COMPLETED },
            reason = (delivery?.wireString("message") ?: reply.wireString("message")).takeIf {
                state == TurnActionReceiptState.REJECTED
            },
            deliveryOperationId = deliveryId,
            settledPayload = responsePayload.takeIf { settled }
        )
    }

    private fun JSONObject.wireString(key: String): String? = (opt(key) as? String)?.takeIf { it.isNotBlank() }

    private fun JSONObject.wireReceiptState(): TurnActionReceiptState =
        TurnActionReceiptState.fromWire(wireString("receiptState") ?: wireString("state").orEmpty())
}
