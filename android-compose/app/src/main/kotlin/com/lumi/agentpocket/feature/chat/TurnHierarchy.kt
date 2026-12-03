package com.lumi.agentpocket

internal enum class TurnMessageKind { USER, COMMENTARY, FINAL_ANSWER, PENDING_FINAL, LEGACY_FINAL, ASSISTANT, OTHER }

internal data class TurnHierarchyMessage(val id: String, val kind: TurnMessageKind)

internal enum class TurnNodeKind { QUESTION, INTERRUPTION, COMMENTARY }

internal data class TurnHierarchyNode(
    val id: String,
    val mainId: String,
    val mainNumber: Int,
    val childNumber: Int?,
    val kind: TurnNodeKind
) {
    val numberLabel: String get() = childNumber?.let { "$mainNumber.$it" } ?: "#$mainNumber"
}

internal class TurnHierarchy private constructor(
    val nodes: List<TurnHierarchyNode>,
    private val owners: Map<String, String>,
    private val replies: Map<String, String>,
    val fusedProcessEntries: Map<String, List<String>>,
    private val previousMain: IntArray
) {
    fun ownerOf(messageId: String?): String? = owners[messageId]
    fun finalReplyOf(mainId: String): String? = replies[mainId]
    fun isTurnCompleted(messageId: String): Boolean = owners[messageId]?.let(replies::containsKey) == true
    fun previousMainIndex(messageIndex: Int): Int? =
        previousMain.getOrNull(messageIndex)?.takeIf { it >= 0 }

    fun previousMainReverseIndex(reverseIndex: Int): Int? =
        previousMainIndex(previousMain.lastIndex - reverseIndex)?.let { previousMain.lastIndex - it }

    companion object {
        fun build(messages: List<TurnHierarchyMessage>, tailActive: Boolean = false): TurnHierarchy {
            val nodes = mutableListOf<TurnHierarchyNode>()
            val owners = mutableMapOf<String, String>()
            val replies = mutableMapOf<String, String>()
            val fused = mutableMapOf<String, List<String>>()
            val legacyFinals = legacyFinalIndices(messages, tailActive)
            val process = mutableListOf<String>()
            val previous = IntArray(messages.size)
            var main: TurnHierarchyNode? = null
            var mainIndex = -1
            var previousIndex = -1
            var childNumber = 0
            var awaitingFinal = false

            for ((index, message) in messages.withIndex()) {
                if (message.kind == TurnMessageKind.USER && !awaitingFinal) {
                    previousIndex = mainIndex
                    mainIndex = index
                    childNumber = 0
                    process.clear()
                    main = TurnHierarchyNode(message.id, message.id, (main?.mainNumber ?: 0) + 1,
                        null, TurnNodeKind.QUESTION)
                    nodes.add(main)
                    awaitingFinal = true
                } else if (main != null && awaitingFinal) {
                    val kind = if (index in legacyFinals) TurnMessageKind.FINAL_ANSWER else message.kind
                    when (kind) {
                        TurnMessageKind.FINAL_ANSWER -> {
                            replies[main.id] = message.id
                            if (process.isNotEmpty()) fused[message.id] = process.toList()
                            awaitingFinal = false
                        }
                        TurnMessageKind.USER -> {
                            process.add(message.id)
                            nodes.add(TurnHierarchyNode(message.id, main.id, main.mainNumber, ++childNumber,
                                TurnNodeKind.INTERRUPTION))
                        }
                        TurnMessageKind.COMMENTARY, TurnMessageKind.LEGACY_FINAL, TurnMessageKind.ASSISTANT -> {
                            process.add(message.id)
                            nodes.add(TurnHierarchyNode(message.id, main.id, main.mainNumber, ++childNumber,
                                TurnNodeKind.COMMENTARY))
                        }
                        TurnMessageKind.PENDING_FINAL, TurnMessageKind.OTHER -> Unit
                    }
                }
                main?.let { owners[message.id] = it.id }
                previous[index] = previousIndex
            }
            return TurnHierarchy(nodes, owners, replies, fused, previous)
        }

        // Phase-less history supplies a completed reply at the end of a user-to-user interval.
        // The last assistant decides the fallback so a later stream or explicit phase wins.
        private fun legacyFinalIndices(messages: List<TurnHierarchyMessage>, tailActive: Boolean): Set<Int> = buildSet {
            var lastAssistant = -1
            var hasFinal = false
            fun addFallback() {
                if (!hasFinal && messages.getOrNull(lastAssistant)?.kind == TurnMessageKind.LEGACY_FINAL) {
                    add(lastAssistant)
                }
            }
            for ((index, message) in messages.withIndex()) {
                when (message.kind) {
                    TurnMessageKind.USER -> {
                        addFallback()
                        lastAssistant = -1
                        hasFinal = false
                    }
                    TurnMessageKind.FINAL_ANSWER -> hasFinal = true
                    TurnMessageKind.COMMENTARY, TurnMessageKind.PENDING_FINAL,
                    TurnMessageKind.LEGACY_FINAL, TurnMessageKind.ASSISTANT ->
                        lastAssistant = index
                    TurnMessageKind.OTHER -> Unit
                }
            }
            if (!tailActive) addFallback()
        }
    }
}

internal fun PocketModels.TurnNode.toHierarchyMessage(): TurnHierarchyMessage {
    val phase = messagePhase()
    val kind = when {
        role == "user" -> TurnMessageKind.USER
        role == "assistant" && phase == "commentary" -> TurnMessageKind.COMMENTARY
        role == "assistant" && phase == "final_answer" ->
            if (status == "final") TurnMessageKind.FINAL_ANSWER else TurnMessageKind.PENDING_FINAL
        role == "assistant" && status == "final" && phase.isEmpty() -> TurnMessageKind.LEGACY_FINAL
        role == "assistant" -> TurnMessageKind.ASSISTANT
        else -> TurnMessageKind.OTHER
    }
    return TurnHierarchyMessage(id, kind)
}

internal data class ExpandedProcessTopBanner(
    val mainId: String,
    val finalReplyId: String,
    val count: Int
)

internal fun deduplicateTurnNodes(turns: List<PocketModels.TurnNode>): List<PocketModels.TurnNode> {
    if (turns.size <= 1) return turns
    val unique = LinkedHashMap<String, PocketModels.TurnNode>(turns.size)
    var hasDup = false
    for (node in turns) {
        val key = node.id.ifEmpty { "${node.turnIndex}:${node.role}:${node.createdAt}" }
        if (unique.containsKey(key)) {
            hasDup = true
            unique.remove(key)
        }
        unique[key] = node
    }
    return if (hasDup) unique.values.toList() else turns
}

internal class TurnStreamProjection(
    rawTurns: List<PocketModels.TurnNode>,
    tailActive: Boolean,
    expandedMainIds: Set<String> = emptySet()
) {
    private val allTurns: List<PocketModels.TurnNode> = deduplicateTurnNodes(rawTurns)
    val hierarchy = TurnHierarchy.build(allTurns.map { it.toHierarchyMessage() }, tailActive)
    private val byId = allTurns.associateBy { it.id }
    private val hostIds = buildMap {
        for ((finalId, ids) in hierarchy.fusedProcessEntries) {
            ids.forEach { put(it, finalId) }
        }
    }
    private val entryOwnerMainIds = buildMap {
        for ((finalId, ids) in hierarchy.fusedProcessEntries) {
            val mainId = hierarchy.ownerOf(finalId) ?: finalId
            ids.forEach { put(it, mainId) }
        }
    }
    private val firstEntryToBanner = buildMap {
        for ((finalId, ids) in hierarchy.fusedProcessEntries) {
            val firstId = ids.firstOrNull() ?: continue
            val mainId = hierarchy.ownerOf(finalId) ?: finalId
            put(firstId, ExpandedProcessTopBanner(mainId = mainId, finalReplyId = finalId, count = ids.size))
        }
    }
    val visibleTurns: List<PocketModels.TurnNode> = visibleTurns(expandedMainIds)

    fun visibleTurns(expanded: Set<String>): List<PocketModels.TurnNode> {
        if (hostIds.isEmpty()) return allTurns
        return allTurns.filter { node ->
            val ownerMainId = entryOwnerMainIds[node.id] ?: return@filter true
            ownerMainId in expanded
        }
    }

    fun hostId(messageId: String): String = hostIds[messageId] ?: messageId

    fun processOwnerMainId(messageId: String): String? = entryOwnerMainIds[messageId]

    fun visibleAnchorId(messageId: String, expanded: Set<String>): String {
        val ownerMainId = entryOwnerMainIds[messageId] ?: return messageId
        return if (ownerMainId in expanded) messageId else hostId(messageId)
    }

    fun processEntries(finalId: String): List<PocketModels.TurnNode> =
        hierarchy.fusedProcessEntries[finalId].orEmpty().mapNotNull(byId::get)

    fun expandedTopBanner(messageId: String, expanded: Set<String>): ExpandedProcessTopBanner? {
        val banner = firstEntryToBanner[messageId] ?: return null
        return banner.takeIf { it.mainId in expanded }
    }

    fun expandedProcessSpans(
        reversedTurns: List<PocketModels.TurnNode>,
        expanded: Set<String>
    ): List<StickyProcessSpan> {
        if (expanded.isEmpty() || hierarchy.fusedProcessEntries.isEmpty() || reversedTurns.isEmpty()) {
            return emptyList()
        }
        val reverseIndexById = HashMap<String, Int>(reversedTurns.size)
        reversedTurns.forEachIndexed { index, node -> reverseIndexById[node.id] = index }
        val spans = ArrayList<StickyProcessSpan>()
        for ((finalId, processIds) in hierarchy.fusedProcessEntries) {
            if (processIds.isEmpty()) continue
            val mainId = hierarchy.ownerOf(finalId) ?: finalId
            if (mainId !in expanded) continue
            val finalIdx = reverseIndexById[finalId] ?: continue
            var minProcessIdx = Int.MAX_VALUE
            var maxProcessIdx = Int.MIN_VALUE
            for (pid in processIds) {
                val idx = reverseIndexById[pid] ?: continue
                if (idx < minProcessIdx) minProcessIdx = idx
                if (idx > maxProcessIdx) maxProcessIdx = idx
            }
            if (minProcessIdx > maxProcessIdx || minProcessIdx <= finalIdx) continue
            spans.add(
                StickyProcessSpan(
                    banner = ExpandedProcessTopBanner(mainId = mainId, finalReplyId = finalId, count = processIds.size),
                    finalReverseIndex = finalIdx,
                    bottomProcessReverseIndex = minProcessIdx,
                    topProcessReverseIndex = maxProcessIdx
                )
            )
        }
        return spans
    }
}
