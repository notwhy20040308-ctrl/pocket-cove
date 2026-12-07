package com.lumi.agentpocket

import com.lumi.agentpocket.SessionCapabilities.OutlineAnchor

/** Keeps remote anchors usable while assigning child rows where message phase is available. */
internal class HierarchicalOutline(
    turns: List<PocketModels.TurnNode>,
    remote: List<OutlineAnchor>?,
    private val expandedTurnProcessKeys: Set<String> = emptySet(),
    tailActive: Boolean = false,
    renderer: PlatformRenderer = GenericFallbackRenderer
) {
    private val messages = turns.withStreamContent(renderer)
    private val original = OutlineIndex.build(messages, remote)
    private val hierarchyMessages = messages.map { it.toHierarchyMessage(renderer) }
    private val hierarchy = TurnHierarchy.build(hierarchyMessages, tailActive)
    private val standaloneNoticeIds = hierarchyMessages.filter { it.standaloneNotice }.mapTo(HashSet()) { it.id }
    private val loaded = messages.withIndex().associateBy { it.value.id }
    private val originalById = original.entries.associateBy { it.messageId }
    private val children = hierarchy.nodes.filter { it.childNumber != null }.groupBy { it.mainId }
    private val childIds = children.values.flatten().map { it.id }.toSet()
    private val headings = mutableMapOf<String, TurnHierarchyNode>()
    private val fusedMainIds = hierarchy.fusedProcessEntries.keys.mapNotNull(hierarchy::ownerOf).toSet()
    private val childRows = mutableMapOf<String, OutlineAnchor>()

    private val mainRows: List<OutlineAnchor> = buildList {
        var number = (original.entries.firstOrNull { it.role == "user" }?.userTurnNumber ?: 1)
            .coerceAtLeast(1) - 1
        for (row in original.entries) {
            if (row.messageId in childIds) continue
            if (row.messageId in standaloneNoticeIds) {
                add(row.copy(userTurnNumber = 0))
                continue
            }
            if (row.role != "user") {
                add(row)
                continue
            }

            val id = row.messageId
            number++
            headings[id] = TurnHierarchyNode(id, id, number, null, TurnNodeKind.QUESTION)
            val nodes = children[id].orEmpty()
            for (child in nodes) {
                headings[child.id] = child.copy(mainNumber = number)
            }
            val reply = if (id in loaded) {
                hierarchy.finalReplyOf(id)?.let { loaded[it]?.value?.fullText }
                    ?.let(::outlinePreview).orEmpty()
            } else row.reply
            add(row.copy(
                userTurnNumber = number,
                reply = reply,
                hasAttachment = row.hasAttachment || nodes.any {
                    originalById[it.id]?.hasAttachment == true || loaded[it.id]?.value?.hasAttachment == true
                },
                isError = row.isError || nodes.any {
                    originalById[it.id]?.isError == true || loaded[it.id]?.value?.status in setOf("error", "rejected")
                }
            ))
        }
    }
    val entries: List<OutlineAnchor> get() = visibleEntries(expandedTurnProcessKeys)

    fun headingOf(id: String): TurnHierarchyNode? = headings[id]

    fun currentId(id: String?, expanded: Set<String> = expandedTurnProcessKeys): String? =
        id?.takeIf { messageId ->
            val row = headingOf(messageId)
            if (row?.childNumber != null) childrenVisible(row.mainId, expanded)
            else row != null || messageId in originalById
        }
            ?: hierarchy.ownerOf(id)
            ?: original.currentId(id)

    fun filter(query: String, expanded: Set<String> = expandedTurnProcessKeys): List<OutlineAnchor> {
        val entries = visibleEntries(expanded)
        val needle = query.trim()
        if (needle.isEmpty()) return entries
        val matchingIds = mutableSetOf<String>()
        for (row in entries) {
            val heading = headingOf(row.messageId)
            val title = distillOutlineTitle(row.snippet)
            if (row.snippet.contains(needle, ignoreCase = true) ||
                title.title.contains(needle, ignoreCase = true) ||
                title.badge?.contains(needle, ignoreCase = true) == true ||
                row.reply.contains(needle, ignoreCase = true) ||
                heading?.numberLabel?.contains(needle, ignoreCase = true) == true
            ) {
                matchingIds.add(row.messageId)
                heading?.let { matchingIds.add(it.mainId) }
            }
        }
        return entries.filter { it.messageId in matchingIds }
    }

    private fun childrenVisible(mainId: String, expanded: Set<String>): Boolean =
        mainId !in fusedMainIds || mainId in expanded

    private fun visibleEntries(expanded: Set<String>): List<OutlineAnchor> = buildList {
        for (row in mainRows) {
            add(row)
            if (childrenVisible(row.messageId, expanded)) {
                for (child in children[row.messageId].orEmpty()) {
                    add(childRows.getOrPut(child.id) {
                        originalById[child.id]?.copy(reply = "") ?: childAnchor(loaded.getValue(child.id))
                    })
                }
            }
        }
    }

    private fun childAnchor(item: IndexedValue<PocketModels.TurnNode>): OutlineAnchor {
        val message = item.value
        return OutlineAnchor(
            messageId = message.id,
            turnIndex = message.turnIndex,
            listIndex = item.index,
            userTurnNumber = 0,
            role = message.role,
            snippet = outlinePreview(message.fullText.orEmpty()),
            timeLabel = PocketModels.shortTime(message.createdAt),
            hasAttachment = message.hasAttachment,
            isError = message.status == "error" || message.status == "rejected"
        )
    }
}
