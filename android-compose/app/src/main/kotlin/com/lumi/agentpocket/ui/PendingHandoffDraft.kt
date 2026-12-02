package com.lumi.agentpocket

data class HandoffOrigin(val hubKey: String, val initialTab: Int, val previousSessionId: String?)

@ConsistentCopyVisibility
data class PendingHandoffDraft private constructor(
    val entryId: String,
    val projectId: String,
    val sessionId: String,
    val origin: HandoffOrigin,
    val text: String,
    private val start: Int,
    private val contentStart: Int,
    private val end: Int,
    private val alreadyInDraft: Boolean = false
) {
    fun returningTo(origin: HandoffOrigin) = copy(origin = origin)

    val restoredText get() = if (alreadyInDraft) text else text.removeRange(start, end)

    val sourceAfterMove get() = if (alreadyInDraft) text else text.take(start)

    fun moveTo(targetId: String, targetDraft: String): PendingHandoffDraft =
        insert(entryId, projectId, targetId, origin, targetDraft, text.substring(contentStart, end)).let { moved ->
            if (alreadyInDraft) moved else moved.copy(text = moved.text + text.substring(end))
        }

    // Track the actual splice, including IME replacements. Text typed outside the
    // inserted range survives undo. A trailing note travels with the snippet on migration.
    fun afterEdit(next: String): PendingHandoffDraft? {
        if (next == text) return this
        if (next.isEmpty()) return null
        val left = text.commonPrefixWith(next).length
        val suffix = text.commonSuffixWith(next).length.coerceAtMost(minOf(text.length, next.length) - left)
        val oldRight = text.length - suffix
        val newRight = next.length - suffix
        val delta = newRight - oldRight
        if (oldRight <= start && left < end) {
            return copy(text = next, start = start + delta, contentStart = contentStart + delta, end = end + delta)
        }
        if (left >= end) return copy(text = next)
        // A replacement spanning both human text and the handoff belongs to the user.
        if (left <= start && oldRight >= end) return null
        val newStart = if (left < start) newRight else start
        val newEnd = if (oldRight > end) left else end + delta
        fun mapContentStart() = when {
            contentStart <= left -> contentStart
            contentStart >= oldRight -> contentStart + delta
            else -> newRight
        }
        if (newEnd <= newStart) return null
        val newContentStart = mapContentStart().coerceIn(newStart, newEnd)
        if (newContentStart == newEnd) return null
        return copy(text = next, start = newStart, contentStart = newContentStart, end = newEnd)
    }

    companion object {
        fun insert(entryId: String, projectId: String, sessionId: String, origin: HandoffOrigin,
                   previousDraft: String, snippet: String): PendingHandoffDraft {
            val existing = previousDraft.indexOf(snippet)
            if (existing >= 0) {
                return PendingHandoffDraft(entryId, projectId, sessionId, origin, previousDraft,
                    existing, existing, existing + snippet.length, alreadyInDraft = true)
            }
            val prefix = if (previousDraft.isEmpty()) "" else previousDraft + "\n\n"
            val text = prefix + snippet
            return PendingHandoffDraft(entryId, projectId, sessionId, origin, text,
                previousDraft.length, prefix.length, text.length)
        }
    }
}

internal fun Map<String, PendingHandoffDraft>.reconcileHandoff(
    sessionId: String, text: String, acceptedSubmission: Boolean
): Map<String, PendingHandoffDraft> {
    val pending = get(sessionId) ?: return this
    val edited = if (acceptedSubmission) null else pending.afterEdit(text)
    return when (edited) {
        null -> this - sessionId
        pending -> this
        else -> this + (sessionId to edited)
    }
}
