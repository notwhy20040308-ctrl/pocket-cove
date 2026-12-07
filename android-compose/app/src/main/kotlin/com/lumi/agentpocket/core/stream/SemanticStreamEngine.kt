package com.lumi.agentpocket

internal data class StreamMessageContent(
    val isUser: Boolean,
    val platform: MessagePlatformPresentation,
    val questionAnswer: QuestionAnswerRecord?
)

private fun PocketModels.TurnNode.streamContent(renderer: PlatformRenderer): StreamMessageContent {
    val isUser = role == "user"
    return StreamMessageContent(isUser, renderer.presentStreamMessage(this, isUser), parseQuestionAnswerRecord(this))
}

@androidx.compose.runtime.Composable
internal fun rememberStreamMessage(node: PocketModels.TurnNode, renderer: PlatformRenderer): StreamMessageContent =
    androidx.compose.runtime.remember(node, renderer, node.role, node.status, node.meta, node.raw, node.kind) {
        node.streamContent(renderer)
    }

internal fun List<PocketModels.TurnNode>.withStreamContent(renderer: PlatformRenderer): List<PocketModels.TurnNode> {
    if (none { it.requiresSemanticContent }) return this
    return filter { node ->
        !node.requiresSemanticContent || node.hostNotice() != null ||
            renderer.presentStreamMessage(node, node.role == "user").let {
                it.thoughts.isNotBlank() || it.thoughtsStreaming || it.badges.isNotEmpty() ||
                    it.phase == StreamMessagePhase.Commentary || it.phase == StreamMessagePhase.FinalAnswer
            }
    }
}

internal enum class StreamHostNotice { DELIVERY, APPROVAL, QUESTION_ANSWER }
internal enum class StreamApprovalState { PENDING, APPROVED, DECLINED }

internal fun PocketModels.TurnNode.streamApprovalState(): StreamApprovalState? {
    val approval = meta?.optString("approval").orEmpty()
        .ifBlank { raw?.optJSONObject("meta")?.optString("approval").orEmpty() }
    return when (approval.trim().lowercase()) {
        "pending" -> StreamApprovalState.PENDING
        "approved" -> StreamApprovalState.APPROVED
        "declined", "denied" -> StreamApprovalState.DECLINED
        else -> null
    }
}

/** Facts that remain visible when ordinary process entries are folded. Actions stay in the host. */
internal fun PocketModels.TurnNode.hostNotice(): StreamHostNotice? {
    val rawMeta = raw?.optJSONObject("meta")
    val receiptState = raw?.optString("receiptState")
    return when {
        status in attentionReceiptStates || id.orEmpty().startsWith("delivery-") || receiptState in attentionReceiptStates ||
            (receiptState == "applied" && !operationId.isNullOrBlank()) -> StreamHostNotice.DELIVERY
        streamApprovalState() != null -> StreamHostNotice.APPROVAL
        (meta ?: rawMeta)?.optJSONObject("questionAnswer") != null -> StreamHostNotice.QUESTION_ANSWER
        else -> null
    }
}

private val attentionReceiptStates = setOf("sending", "pending", "queued", "accepted", "failed", "error", "rejected", "uncertain")

internal data class SemanticStreamFrame(
    val live: TurnStreamProjection,
    val displayed: TurnStreamProjection,
    val hiddenUpdates: Boolean
)

/** Session input stays live while the reader's viewport can hold a frozen streaming tail. */
internal object SemanticStreamEngine {
    fun frame(
        liveTurns: List<PocketModels.TurnNode>,
        frozenTurns: List<PocketModels.TurnNode>?,
        away: Boolean,
        active: Boolean,
        renderer: PlatformRenderer = GenericFallbackRenderer,
        frozenActive: Boolean = active,
    ): SemanticStreamFrame {
        val live = TurnStreamProjection(liveTurns, active, renderer = renderer)
        if (!away || frozenTurns.isNullOrEmpty()) {
            return SemanticStreamFrame(live, live, away && liveTurns.lastOrNull()?.status == "streaming")
        }
        val notices = (frozenTurns.asSequence() + liveTurns.asSequence())
            .mapNotNull { node -> node.hostNotice()?.let { node to it } }.toList()
        val receiptOperations = notices.asSequence().filter { it.second == StreamHostNotice.DELIVERY }
            .mapNotNull { (node, _) -> node.receiptOperationKey() }.toSet()
        val hostIds = notices.mapTo(HashSet()) { (node, _) -> node.id }
        if (receiptOperations.isNotEmpty()) {
            liveTurns.filter { it.receiptOperationKey() in receiptOperations }.mapTo(hostIds) { it.id }
        }
        val approvalIds = notices.filter { it.second == StreamHostNotice.APPROVAL }.mapTo(HashSet()) { it.first.id }
        // A held answer keeps its slot even when the live page starts after the preceding question.
        val heldAnswers = if (approvalIds.isEmpty()) emptyMap() else frozenTurns
            .filter { it.id in approvalIds && it.toHierarchyMessage(renderer).isFinalCandidate }
            .associateBy { it.id }
        val currentAnswers = if (heldAnswers.isEmpty()) emptyMap() else liveTurns
            .filter { it.id in heldAnswers && it.toHierarchyMessage(renderer).isFinalCandidate }
            .associateBy { it.id }
        hostIds.removeAll(heldAnswers.keys)
        val frozenContent = if (hostIds.isEmpty()) frozenTurns else frozenTurns.filterNot { it.id in hostIds }
        val liveContent = if (hostIds.isEmpty() && heldAnswers.isEmpty()) liveTurns else liveTurns.mapNotNull { node ->
            if (node.id in hostIds) null else currentAnswers[node.id] ?: heldAnswers[node.id] ?: node
        }
        val window = StreamScrollAnchor.resolveFrozenStream(frozenContent, liveContent, { it.id }) { held, current ->
            sameStreamRow(held, current, renderer)
        }
        val shown = when {
            liveTurns.isEmpty() -> frozenTurns
            hostIds.isEmpty() -> window.displayed
            else -> mergeHostNotices(window.displayed, liveTurns, hostIds)
        }
        val displayed = TurnStreamProjection(shown, if (frozenContent.isEmpty()) active else frozenActive, renderer = renderer)
        return SemanticStreamFrame(live, displayed, window.hasHiddenUpdates || liveContent.lastOrNull()?.status == "streaming")
    }

    fun shouldFollow(detailOpen: Boolean, away: Boolean, scrolling: Boolean) =
        !detailOpen && !away && !scrolling

    private fun PocketModels.TurnNode.receiptOperationKey(): Pair<String, String>? =
        operationId?.takeIf { it.isNotBlank() }?.let { role to it }

    private fun mergeHostNotices(
        displayed: List<PocketModels.TurnNode>,
        live: List<PocketModels.TurnNode>,
        hostIds: Set<String>
    ): List<PocketModels.TurnNode> {
        val displayedIds = displayed.mapTo(HashSet()) { it.id }
        val after = mutableMapOf<String?, MutableList<PocketModels.TurnNode>>()
        var previous: String? = null
        for (node in live) {
            if (node.id in displayedIds) previous = node.id
            else if (node.id in hostIds) after.getOrPut(previous) { mutableListOf() }.add(node)
        }
        return buildList {
            addAll(after[null].orEmpty())
            for (node in displayed) {
                add(node)
                addAll(after[node.id].orEmpty())
            }
        }
    }

    private fun sameStreamRow(
        held: PocketModels.TurnNode,
        current: PocketModels.TurnNode,
        renderer: PlatformRenderer,
    ): Boolean = held === current || (
        held.fullText == current.fullText &&
            held.role == current.role && held.kind == current.kind && held.turnId == current.turnId &&
            held.createdAt == current.createdAt && held.timestampMs == current.timestampMs &&
            held.requiresSemanticContent == current.requiresSemanticContent &&
            held.status == current.status && held.operationId == current.operationId &&
            held.reference == current.reference && held.reasonCode == current.reasonCode &&
            held.raw?.opt("receiptState") == current.raw?.opt("receiptState") &&
            held.hasAttachment == current.hasAttachment &&
            held.hasServerDocumentRefs == current.hasServerDocumentRefs &&
            held.documentRefs == current.documentRefs && held.richRefs == current.richRefs &&
            sameAttachments(held, current) &&
            held.streamContent(renderer) == current.streamContent(renderer)
        )

    private fun sameAttachments(held: PocketModels.TurnNode, current: PocketModels.TurnNode): Boolean =
        held.attachments.size == current.attachments.size && held.attachments.indices.all { index ->
            val before = held.attachments[index]
            val after = current.attachments[index]
            before === after || attachmentFields.all { before.opt(it) == after.opt(it) }
        }

    private val attachmentFields = listOf("id", "name", "mediaType", "kind", "url", "thumbUrl")
}
