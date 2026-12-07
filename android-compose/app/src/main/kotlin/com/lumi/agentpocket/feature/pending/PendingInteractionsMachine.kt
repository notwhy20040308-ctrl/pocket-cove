package com.lumi.agentpocket

import java.io.IOException
import java.util.UUID
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.json.JSONObject

/** Called serially by the controller. Persist the cursor, drafts and outstanding envelopes before publishing. */
internal class PendingInteractionsMachine(
    private val cache: PendingCache,
    private val publish: (PendingInteractionsState) -> Unit,
    private val isCurrent: () -> Boolean = { true }
) {
    var state = PendingInteractionsState()
        private set
    private var endpoint: PendingEndpoint? = null

    private fun update(next: PendingInteractionsState) {
        check(isCurrent())
        val receipts = next.outcomes.filter { (id, result) -> result.operationId != null && id !in next.data.operations }
        val data = next.data.copy(recentReceipts = receipts)
        if (next.scopeId.isNotEmpty() && data != state.data) {
            cache.store(next.scopeId, data.summariesOnly())
        }
        state = next.copy(data = data)
        publish(state)
    }

    fun offline(code: String) {
        endpoint = null
        update(state.copy(ready = false, issue = code))
    }

    fun restore(scopeId: String) {
        endpoint = null
        val saved = cache.restore(scopeId)
        val data = saved.summariesOnly()
        if (data !== saved) cache.store(scopeId, data)
        state = PendingInteractionsState(scopeId = scopeId, data = data, outcomes = data.recentReceipts)
        publish(state)
    }

    fun snapshot(ep: PendingEndpoint, first: PendingPage = ep.first) {
        require(first.feed == ep.first.feed)
        if (state.scopeId != ep.scopeId) restore(ep.scopeId)
        var page = first
        val cursors = mutableSetOf<String>()
        var projection = state.data
        val previousIds = projection.cards.keys
        // A reset may follow a restored database whose head is behind the phone cursor.
        if (page.seq < projection.seq) projection = projection.copy(cards = emptyMap())
        val found = mutableSetOf<String>()
        do {
            check(page.feed == first.feed && page.seq == first.seq)
            for (summary in page.rows) {
                require(summary.state == "pending" && found.add(summary.interactionId))
                val old = projection.cards[summary.interactionId]
                val card = if (old?.revision == summary.revision)
                    summary.copy(approval = old.approval, question = old.question) else summary
                projection = merge(projection, card)
            }
            val cursor = page.next ?: break
            require(cursor.isNotEmpty() && cursors.add(cursor))
            page = ep.page(cursor)
        } while (true)
        // The owner may only observe the active tail. Absence alone cannot settle a saved card.
        for (id in previousIds - found) {
            projection = try {
                val current = fetchDetail(ep, id)
                merge(projection, if (state.data.cards[id]?.hasDetail == true) current else current.summaryOnly())
            } catch (e: Exception) {
                if (isGone(e)) removeCard(projection, id) else {
                    val stale = state.data.cards.getValue(id).copy(canAnswer = false, availability = "stale")
                    projection.copy(cards = projection.cards + (id to stale))
                }
            }
        }
        projection = projection.copy(feedId = page.feed, seq = page.seq)
        update(state.copy(data = projection, access = ep.access, ready = true, issue = null))
        endpoint = ep
    }

    private fun isGone(e: Exception) = e is PocketHttp.ApiError && e.code in setOf("INTERACTION_NOT_FOUND", "INTERACTION_GONE")

    private fun removeCard(data: PendingProjection, id: String) =
        data.copy(cards = data.cards - id, drafts = data.drafts - id)

    private fun merge(data: PendingProjection, card: PendingInteraction): PendingProjection {
        val id = card.interactionId
        if ((data.cards[id]?.revision ?: 0) > card.revision) return data
        if (card.state != "pending") return removeCard(data, id)
        val draft = data.drafts[id]
        val drafts = if (draft?.revision == card.revision && card.question?.items?.none { it.sensitive } != false)
            data.drafts else data.drafts - id
        return data.copy(cards = data.cards + (id to card), drafts = drafts)
    }

    private fun fetchDetail(ep: PendingEndpoint, id: String): PendingInteraction =
        ep.detail(id).also { require(it.interactionId == id) }

    fun detail(id: String) {
        require(interactionIdPattern.matches(id))
        val ep = endpoint ?: return
        try {
            val card = fetchDetail(ep, id)
            update(state.copy(data = merge(state.data, card)))
        } catch (e: PocketHttp.ApiError) {
            if (!isGone(e)) throw e
            update(state.copy(data = removeCard(state.data, id)))
        }
    }

    /** False requests a fresh paged snapshot. The stream never advances past an unapplied event. */
    fun event(name: String, eventId: String, body: JSONObject): Boolean {
        val data = state.data
        val seq = body.getLong("seq")
        if (name == "pending_interaction.reset" || body.optInt("schemaVersion") != 1 ||
            body.optString("feedId") != data.feedId || eventId != "${data.feedId}:$seq") return false
        if (seq <= data.seq) return true
        if (seq != data.seq + 1) return false
        val id = body.getString("interactionId")
        require(interactionIdPattern.matches(id))
        val rev = body.getLong("revision")
        val next = if ((data.cards[id]?.revision ?: 0) > rev) data else when (name) {
            "pending_interaction.upsert" -> {
                val old = data.cards[id]
                if (old?.revision == rev && old.availability != "stale") data
                else if (old?.hasDetail != true) {
                    // A burst of unopened cards needs one fresh list, including summaries, at its own cursor.
                    val ep = endpoint ?: return false
                    val first = ep.page(null)
                    if (first.feed != data.feedId || first.seq < seq) return false
                    snapshot(ep, first)
                    return true
                } else try {
                    val card = fetchDetail(endpoint ?: return false, id)
                    if (card.revision < rev) return false
                    merge(data, card)
                } catch (e: PocketHttp.ApiError) {
                    if (!isGone(e)) throw e
                    removeCard(data, id)
                }
            }
            "pending_interaction.cleared", "pending_interaction.resolved" -> removeCard(data, id)
            else -> return false
        }
        update(state.copy(data = next.copy(seq = seq)))
        return true
    }

    private fun card(ref: PendingCardRef) = state.data.cards[ref.interactionId]?.takeIf {
        state.scopeId == ref.scopeId && it.revision == ref.revision
    }

    fun edit(ref: PendingCardRef, change: (PendingInteraction, PendingDraft) -> PendingDraft?) {
        val card = card(ref) ?: return
        val access = state.access[card.platform to card.kind] ?: return
        if (!access.observe || !access.answer || !card.detailSupported || !card.canAnswer ||
            card.state != "pending" || ref.interactionId in state.data.operations) return
        val id = ref.interactionId
        val draft = change(card, state.data.drafts[id] ?: PendingDraft(ref.revision)) ?: return
        update(state.copy(data = state.data.copy(drafts = state.data.drafts + (id to draft)), outcomes = state.outcomes - id))
    }

    private fun outcome(id: String, code: String, op: String? = null, terminal: String? = null) =
        (state.outcomes - id).entries.toList().takeLast(63).associate { it.key to it.value } +
            (id to PendingOutcome(code, op, terminal))

    fun submit(ref: PendingCardRef, dismissMode: PendingDismissMode? = null) {
        val ep = endpoint ?: return
        val card = card(ref) ?: return
        val id = ref.interactionId
        val answer = if (dismissMode == null) {
            if (!state.canSubmit(card)) return
            state.data.drafts.getValue(id).answer(card) ?: return
        } else {
            if (!state.ready || card.kind != "question" || id in state.data.operations) return
            null
        }
        val opId = UUID.randomUUID().toString()
        val envelope = buildJsonObject {
            put("operationId", opId)
            put("expectedRevision", card.revision)
            if (dismissMode != null) put("mode", dismissMode.wire) else put("answer", requireNotNull(answer))
        }.toString()
        if (envelope.toByteArray().size > 16 * 1024) {
            update(state.copy(outcomes = outcome(id, "BODY_TOO_LARGE")))
            return
        }
        val op = PendingOperation(opId, card.revision, envelope, dismissMode = dismissMode)
        update(state.copy(data = state.data.copy(operations = state.data.operations + (id to op)), outcomes = state.outcomes - id))
        deliver(ep, id, op)
    }

    fun reopenAfterConflict(ref: PendingCardRef, operationId: String) {
        val id = ref.interactionId
        if (ref.scopeId != state.scopeId || endpoint == null) return
        val op = state.data.operations[id] ?: return
        if (!op.conflict || op.operationId != operationId) return
        detail(id)
        update(state.copy(data = state.data.copy(operations = state.data.operations - id, drafts = state.data.drafts - id),
            outcomes = state.outcomes - id))
    }

    private fun deliver(ep: PendingEndpoint, id: String, op: PendingOperation) {
        check(isCurrent())
        process(id, op) { if (op.dismissMode == null) ep.answer(id, op.body) else ep.dismiss(id, op.body) }
    }

    fun readReceipt(id: String, operationId: String) {
        val ep = endpoint ?: return
        val op = state.data.operations[id]?.takeIf { it.operationId == operationId } ?: return
        if (op.conflict) {
            update(state.copy(outcomes = outcome(id, "OPERATION_CONFLICT", op.operationId)))
            return
        }
        process(id, op) { ep.receipt(op.operationId) }
    }

    /** Only the explicit retry action can redeliver, after an authoritative missing receipt and a fresh matching detail. */
    fun retry(id: String, operationId: String) {
        val ep = endpoint ?: return
        readReceipt(id, operationId)
        val op = state.data.operations[id]?.takeIf { it.operationId == operationId } ?: return
        if (state.outcomes[id]?.code != "OPERATION_NOT_FOUND") return
        detail(id)
        val card = state.data.cards[id]
        when {
            card == null || op.revision != card.revision -> update(state.copy(
                data = state.data.copy(operations = state.data.operations - id),
                outcomes = outcome(id, "INTERACTION_CHANGED", operationId)))
            state.writable(card) || (op.dismissMode != null && card.kind == "question" && state.ready) -> deliver(ep, id, op)
            else -> update(state.copy(outcomes = outcome(id, "INTERACTION_UNAVAILABLE", operationId)))
        }
    }

    private fun process(id: String, op: PendingOperation, request: () -> JSONObject) {
        val body = try { request() } catch (e: PocketHttp.ApiError) {
            rejected(id, op, e)
            return
        } catch (e: IOException) {
            update(state.copy(outcomes = outcome(id, "RECEIPT_UNKNOWN", op.operationId)))
            return
        }
        require(body.getString("operationId") == op.operationId)
        if (body.optString("state") == "reconciling") {
            update(state.copy(outcomes = outcome(id, "RECONCILING", op.operationId)))
            return
        }
        val card = decodePendingCard(body.getJSONObject("interaction"))
        require(body.optBoolean("ok") && card.interactionId == id &&
            card.state == (op.dismissMode?.terminal ?: "answered") && card.revision > op.revision)
        update(state.copy(data = removeCard(state.data, id).copy(operations = state.data.operations - id),
            outcomes = if (op.dismissMode != null) state.outcomes - id else outcome(id, "ANSWERED", op.operationId, card.state)))
    }

    private fun rejected(id: String, op: PendingOperation, e: PocketHttp.ApiError) {
        val code = e.code.ifBlank { "HTTP_${e.status}" }
        val receipt = e.detail.optString("operationId") == op.operationId
        var data = state.data
        var terminal: String? = null
        if (code == "OPERATION_CONFLICT") {
            data = data.copy(operations = data.operations + (id to op.copy(conflict = true)))
        } else if (receipt) {
            if (isGone(e)) data = removeCard(data, id)
            val card = e.detail.optJSONObject("interaction")?.let(::decodePendingCard)
            if (card != null) {
                require(card.interactionId == id)
                data = merge(data, card)
                terminal = card.state.takeUnless { it == "pending" }
            }
            data = data.copy(operations = data.operations - id)
            if (code == "INTERACTION_UNAVAILABLE" || code == "INTERACTION_IN_FLIGHT") {
                data.cards[id]?.let { data = data.copy(cards = data.cards + (id to it.copy(canAnswer = false, availability = "stale"))) }
            }
        }
        update(state.copy(data = data, outcomes = outcome(id, code, op.operationId, terminal)))
    }
}
