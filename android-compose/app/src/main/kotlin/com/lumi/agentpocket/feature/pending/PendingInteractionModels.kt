package com.lumi.agentpocket

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal val pendingJson = Json { ignoreUnknownKeys = true }
internal val interactionIdPattern = Regex("pi_[A-Za-z0-9_-]{1,128}")

@Serializable
data class PendingDecision(val id: String, val label: String, val scopeLabel: String? = null) {
    val supported get() = label.isNotBlank() && when (id) {
        "allow_once", "allow_session", "deny" -> true
        "allow_always" -> !scopeLabel.isNullOrBlank()
        else -> false
    }
}

@Serializable
data class PendingChangeKind(val type: String = "", @SerialName("move_path") val movePath: String? = null)

@Serializable
data class PendingFileChange(val path: String = "", val kind: PendingChangeKind? = null, val diff: String? = null) {
    val reviewable get() = path.isNotBlank() && diff != null && kind?.type in setOf("add", "update", "delete")
}

@Serializable
data class PendingApproval(
    val subject: String, val reason: String, val decisions: List<PendingDecision>,
    val command: String? = null, val cwd: String? = null, val preview: String? = null,
    val changes: List<PendingFileChange>? = null
) {
    internal val reviewable get() = (preview == null && changes == null) ||
        (preview == "complete" && !changes.isNullOrEmpty() && changes.all { it.reviewable })
}

@Serializable
data class PendingOption(val id: String, val label: String, val recommended: Boolean = false, val description: String? = null)

@Serializable
data class PendingQuestion(
    val id: String, val prompt: String, val mode: String, val textPolicy: String,
    val skippable: Boolean = false, val sensitive: Boolean = true,
    val options: List<PendingOption>, val minSelections: Int = 0, val maxSelections: Int? = null,
    val header: String? = null
) {
    internal val supported get() = id.isNotBlank() && prompt.isNotBlank() && !sensitive &&
        mode in setOf("single", "multi", "text") && textPolicy in setOf("none", "alternative", "supplement", "required") &&
        options.all { it.id.isNotBlank() && it.label.isNotBlank() } && options.distinctBy { it.id }.size == options.size &&
        (mode != "text" || options.isEmpty()) && minSelections >= 0 && (maxSelections == null || maxSelections >= minSelections)

    internal fun accepts(field: PendingField): Boolean {
        val ids = field.optionIds
        val text = field.customText
        if (!supported || text.toByteArray().size > 8192) return false
        if (field.skipped) return skippable && ids.isEmpty() && text.isEmpty()
        return (ids.isNotEmpty() || text.isNotBlank()) && ids.distinct().size == ids.size &&
            ids.all { id -> options.any { it.id == id } } &&
            (mode != "single" || ids.size <= 1) && ids.size in minSelections..(maxSelections ?: Int.MAX_VALUE) &&
            when (textPolicy) {
                "none" -> text.isEmpty()
                "alternative" -> ids.isEmpty() || text.isEmpty()
                "required" -> text.isNotBlank()
                else -> true
            }
    }
}

@Serializable
data class PendingQuestions(val items: List<PendingQuestion>)

@Serializable
data class PendingInteraction(
    val schemaVersion: Int, val interactionId: String, val revision: Long,
    val sessionId: String, val platform: String, val kind: String, val state: String,
    val summary: String = "", val availability: String = "", val canAnswer: Boolean = false,
    val approval: PendingApproval? = null, val question: PendingQuestions? = null,
    val terminalReason: String? = null
) {
    init { require(interactionIdPattern.matches(interactionId) && revision > 0) }
    internal val hasDetail get() = approval != null || question != null
    internal fun summaryOnly() = if (hasDetail) copy(approval = null, question = null) else this
    val decisions get() = approval?.let { a -> a.decisions.filter { it.supported && (a.reviewable || it.id == "deny") } }.orEmpty()
    val detailSupported get() = schemaVersion == 1 && when (kind) {
        "approval" -> approval != null && approval.subject.isNotBlank() && decisions.isNotEmpty() &&
            approval.decisions.distinctBy { it.id }.size == approval.decisions.size
        "question" -> question != null && question.items.isNotEmpty() && question.items.all { it.supported } &&
            question.items.distinctBy { it.id }.size == question.items.size
        else -> false
    }
}

@Serializable
data class PendingField(
    val optionIds: List<String> = emptyList(), val customText: String = "", val skipped: Boolean = false
)

@Serializable
data class PendingDraft(
    val revision: Long, val decision: String? = null, val fields: Map<String, PendingField> = emptyMap()
) {
    internal fun answer(card: PendingInteraction): JsonObject? {
        if (revision != card.revision || !card.detailSupported) return null
        if (card.kind == "approval") {
            if (fields.isNotEmpty() || card.decisions.none { it.id == decision }) return null
            return buildJsonObject { put("kind", "approval"); put("decision", decision) }
        }
        val items = card.question!!.items
        if (decision != null || fields.size != items.size || !items.all { q -> fields[q.id]?.let(q::accepts) == true }) return null
        return buildJsonObject {
            put("kind", "question")
            put("items", buildJsonArray {
                items.forEach { q ->
                    val field = fields.getValue(q.id)
                    add(buildJsonObject {
                        put("id", q.id)
                        if (field.optionIds.isNotEmpty()) put("optionIds", buildJsonArray { field.optionIds.forEach { add(it) } })
                        if (field.customText.isNotEmpty()) put("text", field.customText)
                        if (field.skipped) put("skipped", true)
                    })
                }
            })
        }
    }
}

@Serializable
enum class PendingDismissMode(val wire: String, val terminal: String) {
    SKIP("skip", "skipped"), DELETE("delete", "deleted")
}

@Serializable
data class PendingOperation(val operationId: String, val revision: Long, internal val body: String,
    val conflict: Boolean = false, val dismissMode: PendingDismissMode? = null)

@Serializable
data class PendingProjection(
    val feedId: String = "", val seq: Long = 0,
    val cards: Map<String, PendingInteraction> = emptyMap(),
    val drafts: Map<String, PendingDraft> = emptyMap(),
    val operations: Map<String, PendingOperation> = emptyMap(),
    val recentReceipts: Map<String, PendingOutcome> = emptyMap()
) {
    internal fun summariesOnly() = if (cards.values.none { it.hasDetail }) this
        else copy(cards = cards.mapValues { (_, card) -> card.summaryOnly() })
}

data class PendingAccess(val observe: Boolean, val answer: Boolean)
@Serializable
data class PendingOutcome(val code: String, val operationId: String? = null, val terminalState: String? = null)
data class PendingCardRef(val scopeId: String, val interactionId: String, val revision: Long)

data class PendingInteractionsState(
    val scopeId: String = "", val data: PendingProjection = PendingProjection(),
    val access: Map<Pair<String, String>, PendingAccess> = emptyMap(),
    val ready: Boolean = false, val issue: String? = null,
    val outcomes: Map<String, PendingOutcome> = emptyMap()
) {
    fun items(sessionId: String? = null) = data.cards.values.filter { sessionId == null || it.sessionId == sessionId }
    fun ref(card: PendingInteraction) = PendingCardRef(scopeId, card.interactionId, card.revision)
    fun activeDraft(card: PendingInteraction): PendingDraft? {
        val id = card.interactionId
        val draft = data.drafts[id] ?: return null
        val op = data.operations[id]
        return draft.takeIf { it.revision == card.revision || (op != null && it.revision == op.revision) }
    }
    fun writable(card: PendingInteraction) = ready && data.cards[card.interactionId] == card &&
        access[card.platform to card.kind]?.let { it.observe && it.answer } == true &&
        card.canAnswer && card.state == "pending" && card.availability == "available" && card.detailSupported
    fun canSubmit(card: PendingInteraction) = writable(card) && card.interactionId !in data.operations &&
        outcomes[card.interactionId]?.code !in setOf("INVALID_ANSWER", "NATIVE_REJECTED") &&
        data.drafts[card.interactionId]?.answer(card) != null
}
