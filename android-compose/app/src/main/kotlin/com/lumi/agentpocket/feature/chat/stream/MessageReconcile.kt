package com.lumi.agentpocket

/**
 * Pure optimistic-to-formal message reconciliation logic.
 *
 * Rules:
 * 1. Exact non-empty `id` always updates in place.
 * 2. Formal incoming message with non-empty `operationId` replaces a unique matching entry with that `operationId`.
 * 2b. A receipt reference identifies one optimistic user send independently of its timestamp or text.
 * 3. Formal incoming `user` message replaces a UNIQUE local optimistic `user` entry whose
 *    server attachment ID set (and compatible text) matches identically.
 * 4. Text-only matches require a unique recent user turn at the tail of the conversation.
 * 5. If 0 or >1 local candidates match (ambiguous), return -1 so independent sends are never collapsed.
 */
object MessageReconcile {
    private val LOCAL_OPTIMISTIC_STATES = setOf("sending", "accepted", "queued", "applied")
    private val PURE_ATTACHMENT_PLACEHOLDERS = setOf("", "请看这份附件。")

    data class MessageSig(
        val id: String,
        val operationId: String,
        val role: String,
        val text: String,
        val attachmentIds: List<String>,
        val isLocalOptimistic: Boolean,
        val timestampMs: Long = 0L,
        val precedingMessageId: String = "",
        val reference: String = receiptReference("", text),
        val textTruncated: Boolean = false
    )

    fun isLocalOptimistic(id: String, operationId: String, status: String, receiptState: String): Boolean {
        if (id.startsWith("local-")) return true
        val st = receiptState.ifBlank { status }.trim().lowercase()
        return operationId.isNotBlank() && st in LOCAL_OPTIMISTIC_STATES
    }

    private fun normalizedAttachmentKey(ids: List<String>): List<String> =
        ids.map { it.trim() }.filter { it.isNotEmpty() }.sorted()

    private val receiptPrefix = Regex("""^(?:\[来自手机 AgentPocket · (P-[0-9A-Z]+)]|【AgentPocket (P-[0-9A-Z]+)】)(?=\s|$)""")

    internal fun receiptReference(field: String, text: String): String = field.trim().ifEmpty {
        val prefix = receiptPrefix.find(text.trimStart())
        prefix?.groups?.get(1)?.value ?: prefix?.groups?.get(2)?.value.orEmpty()
    }

    private fun echoBody(text: String): String = text.trim().replaceFirst(receiptPrefix, "").trimStart()

    internal fun normalizedEchoBody(text: String): String = echoBody(text).replace("\r\n", "\n")

    internal const val TRUNCATED_PREFIX_MIN_LENGTH = 200

    internal fun referencesCompatible(a: MessageSig, b: MessageSig): Boolean =
        a.reference.isEmpty() || b.reference.isEmpty() || a.reference == b.reference

    internal fun pendingTextMatchesFormal(pending: MessageSig, formal: MessageSig): Boolean {
        val pendingNorm = normalizedEchoBody(pending.text)
        val formalNorm = normalizedEchoBody(formal.text)
        if (pendingNorm.isEmpty() || formalNorm.isEmpty()) return false
        if (pendingNorm == formalNorm) return true
        val allowTruncatedPrefix = pending.textTruncated ||
            (pendingNorm.length >= TRUNCATED_PREFIX_MIN_LENGTH && formalNorm.length > pendingNorm.length)
        return allowTruncatedPrefix && formalNorm.startsWith(pendingNorm)
    }

    private fun textsCompatible(local: MessageSig, formal: MessageSig, hasAttachments: Boolean): Boolean {
        val localTrim = normalizedEchoBody(local.text)
        val formalTrim = normalizedEchoBody(formal.text)
        if (localTrim == formalTrim) return true
        if (pendingTextMatchesFormal(local, formal)) return true
        if (hasAttachments && localTrim.isEmpty() && formalTrim in PURE_ATTACHMENT_PLACEHOLDERS) return true
        return false
    }

    // A text echo can arrive without IDs. Only the newest user turn is a positional match.
    private const val TEXT_ECHO_WINDOW_MS = 30_000L

    private fun isTextEcho(local: MessageSig, formal: MessageSig): Boolean =
        local.timestampMs > 0 && formal.timestampMs > 0 &&
            formal.timestampMs - local.timestampMs in -5_000L..TEXT_ECHO_WINDOW_MS &&
            referencesCompatible(local, formal) &&
            formal.operationId.isBlank() && formal.attachmentIds.isEmpty() && local.attachmentIds.isEmpty() &&
            pendingTextMatchesFormal(local, formal)

    private fun isTruncatedOrLongMatchEligible(pending: MessageSig): Boolean =
        pending.textTruncated || normalizedEchoBody(pending.text).length >= TRUNCATED_PREFIX_MIN_LENGTH

    private fun isTruncatedOrLongFormalCandidate(pending: MessageSig, formal: MessageSig): Boolean {
        if (formal.isLocalOptimistic || formal.role != "user") return false
        if (!referencesCompatible(pending, formal)) return false
        if (formal.operationId.isNotBlank() || formal.attachmentIds.isNotEmpty() || pending.attachmentIds.isNotEmpty()) {
            return false
        }
        if (pending.timestampMs > 0L && formal.timestampMs > 0L && formal.timestampMs < pending.timestampMs - 5_000L) {
            return false
        }
        return pendingTextMatchesFormal(pending, formal)
    }

    private fun samePendingIdentity(a: MessageSig, b: MessageSig): Boolean =
        if (a.operationId.isNotEmpty() && b.operationId.isNotEmpty()) {
            a.operationId == b.operationId
        } else {
            a === b || (a.id.isNotEmpty() && a.id == b.id)
        }

    /**
     * Returns index in `existing` to replace with `incoming`, or -1 to append `incoming` independently.
     */
    fun findReplacementIndex(existing: List<MessageSig>, incoming: MessageSig): Int {
        if (incoming.id.isNotEmpty()) {
            for (i in existing.indices.reversed()) {
                if (existing[i].id == incoming.id) return i
            }
        }

        if (incoming.isLocalOptimistic) return -1

        if (incoming.operationId.isNotEmpty()) {
            val opMatches = existing.indices.filter { existing[it].operationId == incoming.operationId }
            if (opMatches.size == 1) return opMatches[0]
        }

        if (incoming.role != "user") return -1

        if (incoming.reference.isNotEmpty()) {
            val matches = existing.indices.filter {
                val local = existing[it]
                local.role == "user" && local.isLocalOptimistic && local.reference == incoming.reference
            }
            if (matches.isNotEmpty()) return matches.singleOrNull() ?: -1
        }

        val incomingAtts = normalizedAttachmentKey(incoming.attachmentIds)
        val candidates = existing.indices.filter { i ->
            val cur = existing[i]
            if (!cur.isLocalOptimistic || cur.role != "user" || !referencesCompatible(cur, incoming)) return@filter false
            val curAtts = normalizedAttachmentKey(cur.attachmentIds)
            if (incomingAtts.isNotEmpty()) {
                curAtts == incomingAtts && textsCompatible(cur, incoming, hasAttachments = true)
            } else {
                isTextEcho(cur, incoming)
            }
        }
        val match = candidates.singleOrNull() ?: return -1
        if (incomingAtts.isEmpty()) {
            if (match != existing.indexOfLast { it.role == "user" }) return -1
            val anchor = existing[match].precedingMessageId
            if (anchor.isNotEmpty() && existing.indexOfLast { it.id == anchor } !in 0 until match) return -1
        }
        return match
    }

    /**
     * Returns true when a persisted pending local operation is already represented in `formalMessages`
     * loaded from server history, preventing duplicate resurrection on session reload.
     */
    fun isPendingAlreadyCommitted(
        formalMessages: List<MessageSig>,
        pendingOp: MessageSig,
        pendingOperations: List<MessageSig> = emptyList()
    ): Boolean {
        if (pendingOp.id.isNotEmpty() && !pendingOp.id.startsWith("local-") && !pendingOp.id.startsWith("pending-")) {
            if (formalMessages.any { it.id == pendingOp.id }) return true
        }
        if (pendingOp.operationId.isNotEmpty()) {
            if (formalMessages.any { it.operationId == pendingOp.operationId }) return true
        }
        if (pendingOp.reference.isNotEmpty()) {
            val matches = formalMessages.count {
                !it.isLocalOptimistic && it.role == "user" && it.reference == pendingOp.reference
            }
            if (matches > 0) return matches == 1 && pendingOperations.none {
                it.operationId != pendingOp.operationId && it.reference == pendingOp.reference
            }
        }
        val opAtts = normalizedAttachmentKey(pendingOp.attachmentIds)
        if (opAtts.isNotEmpty()) {
            val matches = formalMessages.count { f ->
                !f.isLocalOptimistic &&
                    f.role == "user" &&
                    referencesCompatible(pendingOp, f) &&
                    normalizedAttachmentKey(f.attachmentIds) == opAtts &&
                    textsCompatible(pendingOp, f, hasAttachments = true)
            }
            if (matches == 1) return true
        } else {
            val anchor = pendingOp.precedingMessageId
            val start = if (anchor.isEmpty()) 0 else {
                val index = formalMessages.indexOfLast { it.id == anchor }
                if (index < 0) return false
                index + 1
            }
            if (isTruncatedOrLongMatchEligible(pendingOp)) {
                val matchingFormals = (start until formalMessages.size)
                    .map { formalMessages[it] }
                    .filter { isTruncatedOrLongFormalCandidate(pendingOp, it) }
                if (matchingFormals.isNotEmpty()) {
                    val effectivePending = ArrayList<MessageSig>()
                    val seenOpIds = HashSet<String>()
                    fun addPending(sig: MessageSig) {
                        if (sig.operationId.isNotEmpty()) {
                            if (seenOpIds.add(sig.operationId)) effectivePending.add(sig)
                        } else if (effectivePending.none { samePendingIdentity(it, sig) }) {
                            effectivePending.add(sig)
                        }
                    }
                    pendingOperations.forEach(::addPending)
                    addPending(pendingOp)
                    val matchingPendings = effectivePending.filter { cand ->
                        matchingFormals.any { formal -> isTruncatedOrLongFormalCandidate(cand, formal) }
                    }
                    val myIdx = matchingPendings.indexOfFirst { samePendingIdentity(it, pendingOp) }
                    return myIdx >= 0 && myIdx < matchingFormals.size
                }
            }
            val lastUser = formalMessages.indexOfLast { it.role == "user" }
            if (lastUser < 0) return false
            if (lastUser < start || formalMessages[lastUser].isLocalOptimistic) return false
            val echo = formalMessages[lastUser]
            return isTextEcho(pendingOp, echo) &&
                pendingOperations.none { it.operationId != pendingOp.operationId && isTextEcho(it, echo) } &&
                (start until lastUser).none { i ->
                    val earlier = formalMessages[i]
                    earlier.role == "user" && !earlier.isLocalOptimistic && isTextEcho(pendingOp, earlier)
                }
        }
        return false
    }

    /**
     * Decides whether a locally cached session body snapshot is fresh enough to display on Frame 1
     * when opening a session, avoiding flashing outdated history when newer server activity exists.
     */
    fun isCacheFreshForOpen(
        cachedCount: Int,
        cachedSavedAtMs: Long,
        cachedLatestMsgMs: Long,
        sessionUpdatedMs: Long,
        isOnline: Boolean
    ): Boolean {
        if (cachedCount <= 0) return false
        if (!isOnline) return true
        if (sessionUpdatedMs <= 0L) return true
        val anchorMs = maxOf(cachedSavedAtMs, cachedLatestMsgMs)
        if (anchorMs <= 0L) return false
        return anchorMs + 3_000L >= sessionUpdatedMs
    }

    /**
     * Returns true only when a persisted pending operation should be overlaid onto the initial
     * openChat view before server reconciliation completes.
     *
     * Prevents flashing "user-only" pending stubs on an empty/stale screen while online, and
     * prevents resurrecting historical queued/accepted/applied rows that already landed on desktop.
     */
    fun shouldOverlayPendingOnOpen(
        opStatus: String,
        opReceiptState: String,
        hasDisplayedCache: Boolean,
        alreadyInCache: Boolean,
        isOnline: Boolean
    ): Boolean {
        if (alreadyInCache) return false
        val st = opReceiptState.ifBlank { opStatus }.trim().lowercase()
        val isUnconfirmed = st == "sending" || st == "uncertain" || st == "failed"
        if (!isUnconfirmed) return false
        return hasDisplayedCache || !isOnline
    }

    const val RECENT_QUEUED_RETENTION_MS = 30L * 60L * 1000L
    const val UNCERTAIN_SUPERSEDED_GRACE_MS = 15_000L
    const val ORPHAN_LOCAL_UNCERTAIN_GRACE_MS = 15_000L
    const val ACCEPTED_ECHO_GRACE_MS = 20_000L

    /**
     * ISS-319: Keeps a just-accepted inline user message visible on Frame 0 when re-entering
     * a session before the upstream native transcript finishes flushing (typically 3-6 seconds),
     * without resurrecting old completed rows from earlier turns.
     */
    fun shouldOverlayRecentAcceptedInlineOnOpen(
        opStatus: String,
        opReceiptState: String,
        keepInStream: Boolean,
        opCreatedAtMs: Long,
        hasDisplayedCache: Boolean,
        alreadyInCache: Boolean,
        isOnline: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (alreadyInCache) return false
        if (!hasDisplayedCache && isOnline) return false
        val st = opReceiptState.ifBlank { opStatus }.trim().lowercase()
        val eligibleState = st == "accepted" || st == "applied" || (st == "queued" && keepInStream)
        if (!eligibleState || opCreatedAtMs <= 0L) return false
        val ageMs = nowMs - opCreatedAtMs
        return ageMs in 0L until ACCEPTED_ECHO_GRACE_MS
    }

    enum class PendingSyncDecision {
        MARK_COMPLETED,
        MARK_FAILED,
        RETAIN
    }

    enum class StaleUncertainReceiptAction {
        NONE,
        WAIT_GRACE,
        PROBE_RECEIPT
    }

    /**
     * P-3A6: Decides whether a server-receipted `uncertain`/`sending` operation absent from an
     * authoritative non-truncated `pendingOperations` list should wait out its grace window or
     * trigger a silent `GET /api/agents/operations/:id` reconciliation lookup.
     */
    fun classifyMissingUncertainReceipt(
        opId: String,
        opStatus: String,
        opReceiptState: String,
        opReference: String,
        opCreatedAtMs: Long,
        hasAuthoritativePendingList: Boolean,
        pendingListTruncated: Boolean,
        serverPendingOpIds: Set<String>,
        isActivelySending: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): StaleUncertainReceiptAction {
        if (!hasAuthoritativePendingList || pendingListTruncated) return StaleUncertainReceiptAction.NONE
        val cleanOpId = opId.trim()
        if (cleanOpId.isEmpty() || cleanOpId in serverPendingOpIds || isActivelySending) {
            return StaleUncertainReceiptAction.NONE
        }
        val st = opReceiptState.ifBlank { opStatus }.trim().lowercase()
        if (st != "uncertain" && st != "sending") return StaleUncertainReceiptAction.NONE
        if (opReference.trim().isEmpty()) return StaleUncertainReceiptAction.NONE
        if (opCreatedAtMs > 0L && nowMs - opCreatedAtMs < UNCERTAIN_SUPERSEDED_GRACE_MS) {
            return StaleUncertainReceiptAction.WAIT_GRACE
        }
        return StaleUncertainReceiptAction.PROBE_RECEIPT
    }

    /**
     * P-3A6: Decides whether a locked `SessionDraft.pendingOperationId` absent from an authoritative
     * non-truncated `pendingOperations` list should wait out its grace window or trigger a silent
     * receipt lookup so a stale lock never deadlocks the composer.
     */
    fun classifyLockedDraftMissingPending(
        pendingOperationId: String?,
        draftUpdatedAtMs: Long,
        hasAuthoritativePendingList: Boolean,
        pendingListTruncated: Boolean,
        serverPendingOpIds: Set<String>,
        activeSendingOpId: String?,
        nowMs: Long = System.currentTimeMillis()
    ): StaleUncertainReceiptAction {
        if (!hasAuthoritativePendingList || pendingListTruncated) return StaleUncertainReceiptAction.NONE
        val cleanOpId = pendingOperationId?.trim().orEmpty()
        if (cleanOpId.isEmpty() || cleanOpId in serverPendingOpIds || cleanOpId == activeSendingOpId) {
            return StaleUncertainReceiptAction.NONE
        }
        if (draftUpdatedAtMs > 0L && nowMs - draftUpdatedAtMs < UNCERTAIN_SUPERSEDED_GRACE_MS) {
            return StaleUncertainReceiptAction.WAIT_GRACE
        }
        return StaleUncertainReceiptAction.PROBE_RECEIPT
    }

    /**
     * Establishes server history + authoritative `pendingOperations` as the single source of truth
     * during session sync. Prevents locally persisted `queued`/`accepted`/`uncertain` rows from
     * sticking as zombie bubbles when the user edited the message on desktop or later turns landed,
     * converges un-receipted orphan local sends (no server `P-xxx` reference, absent from both
     * authoritative `pendingOperations` and formal history past grace) to `MARK_FAILED` so the user
     * gets explicit Retry/Clear actions instead of hanging forever on "结果待核对" (P-374),
     * while preserving a short echo grace window (ISS-319) and honoring truncated pending lists.
     */
    fun reconcileLocalPendingWithServerTruth(
        opId: String,
        opStatus: String,
        opReceiptState: String,
        opCreatedAtMs: Long,
        hasAuthoritativePendingList: Boolean,
        serverPendingOpIds: Set<String>,
        latestFormalMessageMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        keepInStream: Boolean = false,
        pendingListTruncated: Boolean = false,
        opReference: String = "",
        isActivelySending: Boolean = false
    ): PendingSyncDecision {
        val cleanOpId = opId.trim()
        if (cleanOpId.isNotEmpty() && cleanOpId in serverPendingOpIds) {
            return PendingSyncDecision.RETAIN
        }
        val st = opReceiptState.ifBlank { opStatus }.trim().lowercase()
        if (st == "failed") {
            return PendingSyncDecision.RETAIN
        }
        if (st == "rejected" || st == "cancelled" || st == "canceled" || st == "skipped" || st == "expired" || st == "withdrawn" || st == "completed") {
            return PendingSyncDecision.MARK_COMPLETED
        }
        val effectiveAuthoritative = hasAuthoritativePendingList && !pendingListTruncated
        if (effectiveAuthoritative) {
            // ISS-319: When gateway already accepted/dispatched an inline send and removed it from
            // pendingOperations, upstream native history can lag by 3-6s before echoing the user turn.
            // Retain briefly until either the formal echo lands or a newer formal message supersedes it.
            val isInlineAcceptedEcho = st == "accepted" || st == "applied" || (st == "queued" && keepInStream)
            if (isInlineAcceptedEcho) {
                val ageMs = if (opCreatedAtMs > 0L) nowMs - opCreatedAtMs else Long.MAX_VALUE
                val withinEchoGrace = ageMs in 0L until ACCEPTED_ECHO_GRACE_MS
                val newerFormalLanded = opCreatedAtMs > 0L && latestFormalMessageMs > opCreatedAtMs + 2_000L
                if (withinEchoGrace && !newerFormalLanded) {
                    return PendingSyncDecision.RETAIN
                }
                return PendingSyncDecision.MARK_COMPLETED
            }
            // True queued-tray op no longer in authoritative pendingOperations -> consumed/edited on PC.
            if (st == "queued") {
                return PendingSyncDecision.MARK_COMPLETED
            }
            if (st == "uncertain" || st == "sending") {
                if (isActivelySending) {
                    return PendingSyncDecision.RETAIN
                }
                val ageMs = if (opCreatedAtMs > 0L) nowMs - opCreatedAtMs else Long.MAX_VALUE
                val pastGrace = ageMs >= UNCERTAIN_SUPERSEDED_GRACE_MS
                val newerFormalLanded = opCreatedAtMs > 0L && latestFormalMessageMs > opCreatedAtMs + 2_000L
                if (pastGrace && newerFormalLanded) {
                    return PendingSyncDecision.MARK_COMPLETED
                }
                // P-374: An un-receipted local send (no server P-xxx reference, only local #shortHash)
                // absent from both authoritative pendingOperations and formal history past grace never
                // reached the gateway — converge it to actionable failed state instead of hanging forever.
                if (opReference.trim().isEmpty() && ageMs >= ORPHAN_LOCAL_UNCERTAIN_GRACE_MS) {
                    return PendingSyncDecision.MARK_FAILED
                }
                return PendingSyncDecision.RETAIN
            }
            return PendingSyncDecision.MARK_COMPLETED
        }
        return if (shouldRetainPendingAfterServerSync(opStatus, opReceiptState, opCreatedAtMs, nowMs)) {
            PendingSyncDecision.RETAIN
        } else {
            PendingSyncDecision.MARK_COMPLETED
        }
    }

    /**
     * After server history sync completes, decides whether an uncommitted local pending operation
     * should remain overlaid in the chat stream (e.g. a queued/accepted message still sitting in
     * the desktop IDE queue waiting for a background task or turn to finish).
     */
    fun shouldRetainPendingAfterServerSync(
        opStatus: String,
        opReceiptState: String,
        createdAtMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val st = opReceiptState.ifBlank { opStatus }.trim().lowercase()
        if (st == "sending" || st == "uncertain" || st == "failed") return true
        if (st == "queued" || st == "accepted") {
            if (createdAtMs <= 0L) return false
            val ageMs = nowMs - createdAtMs
            return ageMs in 0L..RECENT_QUEUED_RETENTION_MS
        }
        return false
    }
}
