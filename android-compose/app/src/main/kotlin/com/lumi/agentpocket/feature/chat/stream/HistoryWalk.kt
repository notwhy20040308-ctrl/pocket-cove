package com.lumi.agentpocket

/**
 * Pure cursor-walking helper for sparse tool-heavy message pages.
 * - Walks backward along `nextBefore` when a page contains no visible text messages.
 * - Preserves the newest `latestEventId` anchor from page 1 (never downgrades to an older page's id).
 * - Protects against repeated cursors and bounds consecutive empty-page fetches.
 */
object HistoryWalk {
    const val MAX_SPARSE_PAGES = 12
    const val MAX_REPAIR_FROM_TOKENS = 8

    data class PageData<T>(
        val messages: List<T>,
        val nextBefore: String?,
        val latestEventId: String,
        val status: String? = null
    )

    data class WalkResult<T>(
        val messages: List<T>,
        val nextBefore: String?,
        val anchorLatestEventId: String,
        val pagesFetched: Int,
        val status: String? = null,
        val olderPageEventIds: List<String> = emptyList()
    )

    fun normalizeCursor(raw: String?): String? {
        val t = raw?.trim().orEmpty()
        return if (t.isEmpty() || t.equals("null", ignoreCase = true)) null else t
    }

    /**
     * Treats `latestEventId` as an opaque token: presence of `~` indicates this older page
     * still has pending full-transcript repairs tracked by the gateway.
     */
    fun needsHistoryRepair(latestEventId: String?): Boolean {
        val t = latestEventId?.trim().orEmpty()
        return t.isNotEmpty() && t.contains('~')
    }

    /**
     * Merges opaque `repairFrom` tokens (only keeping tokens containing `~`), deduplicating
     * in insertion order and retaining at most `limit` (8) most recent tokens.
     */
    fun mergeRepairFromTokens(
        existing: List<String>,
        candidates: Collection<String>,
        limit: Int = MAX_REPAIR_FROM_TOKENS
    ): List<String> {
        val maxKeep = limit.coerceAtLeast(1)
        val merged = LinkedHashSet<String>()
        for (tok in existing) {
            val clean = tok.trim()
            if (needsHistoryRepair(clean)) merged.add(clean)
        }
        for (tok in candidates) {
            val clean = tok.trim()
            if (needsHistoryRepair(clean)) {
                merged.remove(clean)
                merged.add(clean)
            }
        }
        val list = merged.toList()
        return if (list.size <= maxKeep) list else list.takeLast(maxKeep)
    }

    /**
     * Applies a `messageCorrection` payload strictly in-place when `id` already exists in `messages`.
     * Unknown IDs are ignored and never appended.
     */
    fun <T> applyMessageCorrectionInPlace(
        messages: MutableList<T>,
        incoming: T,
        idOf: (T) -> String
    ): Boolean {
        val targetId = idOf(incoming).trim()
        if (targetId.isEmpty()) return false
        val idx = messages.indexOfFirst { idOf(it).trim() == targetId }
        if (idx < 0) return false
        messages[idx] = incoming
        return true
    }

    /**
     * Walks backward from `startCursor` (null = newest page) until [stopWhen] is satisfied,
     * `nextBefore` becomes null, a cursor repeats, or `maxPages` is reached.
     */
    fun <T> walkUntilVisible(
        startCursor: String?,
        preserveAnchor: String? = null,
        maxPages: Int = MAX_SPARSE_PAGES,
        stopWhen: (List<T>) -> Boolean = { it.isNotEmpty() },
        onStep: (pageNumber: Int) -> Unit = {},
        isCancelled: () -> Boolean = { false },
        fetchPage: (cursor: String?) -> PageData<T>
    ): WalkResult<T> {
        val seenCursors = HashSet<String>()
        var cursor = normalizeCursor(startCursor)
        cursor?.let { seenCursors.add(it) }

        var anchor = preserveAnchor?.trim().orEmpty()
        var status: String? = null
        val collected = mutableListOf<T>()
        val olderPageEventIds = mutableListOf<String>()
        var pages = 0

        while (pages < maxPages && !isCancelled()) {
            pages++
            onStep(pages)
            val pageCursor = cursor
            val page = fetchPage(pageCursor)
            if (pages == 1) {
                if (anchor.isEmpty() && page.latestEventId.isNotBlank()) {
                    anchor = page.latestEventId.trim()
                }
                status = page.status
            }
            if (pageCursor != null && page.latestEventId.isNotBlank()) {
                olderPageEventIds.add(page.latestEventId.trim())
            }
            if (page.messages.isNotEmpty()) {
                if (pageCursor == null) {
                    collected.addAll(page.messages)
                } else {
                    // Older pages precede previously collected newer pages chronologically.
                    collected.addAll(0, page.messages)
                }
            }
            val next = normalizeCursor(page.nextBefore)
            cursor = next
            if (stopWhen(collected) || next == null) {
                break
            }
            if (!seenCursors.add(next)) {
                cursor = null
                break
            }
        }

        return WalkResult(
            messages = collected,
            nextBefore = cursor,
            anchorLatestEventId = anchor,
            pagesFetched = pages,
            status = status,
            olderPageEventIds = olderPageEventIds
        )
    }

    /**
     * Counts substantive conversation turns (user messages + non-commentary concluding replies)
     * so commentary-heavy turns do not cause a single 50-row page to collapse into 1 visible bubble.
     */
    fun countSubstantiveTurns(messages: List<org.json.JSONObject>): Int {
        var count = 0
        for (m in messages) {
            val role = m.optString("role", "")
            val phase = m.optJSONObject("meta")?.optString("phase", "").orEmpty()
            if (role == "user" || (role == "assistant" && phase != "commentary")) {
                count++
            }
        }
        return count
    }

    /**
     * Prepends `older` ahead of `existing`, removing duplicate non-empty IDs while preserving order.
     */
    fun <T> mergeOlder(older: List<T>, existing: List<T>, idOf: (T) -> String): List<T> {
        val existingIds = HashSet<String>()
        for (item in existing) {
            val id = idOf(item)
            if (id.isNotEmpty()) existingIds.add(id)
        }
        val out = ArrayList<T>(older.size + existing.size)
        val addedOlder = HashSet<String>()
        for (item in older) {
            val id = idOf(item)
            if (id.isNotEmpty()) {
                if (id in existingIds || !addedOlder.add(id)) continue
            }
            out.add(item)
        }
        out.addAll(existing)
        return out
    }
}
