package com.lumi.agentpocket

/**
 * Canonical key builder for scoped SSE cursors persisted in PocketStore.
 * Format: "sse_cursor|<connectionScopeKey>|<eventSourceId>|<sessionId>"
 */
internal object CursorStoreKey {
    private const val PREFIX = "sse_cursor"
    private const val SOURCE_PREFIX = "sse_source"
    const val DEFAULT_SOURCE_ID = "default"

    fun sanitize(part: String?, fallback: String = DEFAULT_SOURCE_ID): String {
        val cleaned = part.orEmpty().trim()
            .replace('|', '_')
            .replace('\n', '_')
            .replace('\r', '_')
        return cleaned.ifEmpty { fallback }
    }

    fun cursorKey(connectionScopeId: String, eventSourceId: String?, sessionId: String): String {
        val scope = sanitize(connectionScopeId, "default")
        val source = sanitize(eventSourceId, DEFAULT_SOURCE_ID)
        val sid = sanitize(sessionId, "")
        return "$PREFIX|$scope|$source|$sid"
    }

    fun lastSourceKey(connectionScopeId: String, sessionId: String): String {
        val scope = sanitize(connectionScopeId, "default")
        val sid = sanitize(sessionId, "")
        return "$SOURCE_PREFIX|$scope|$sid"
    }
}

/**
 * Manages scoped SSE cursor persistence, event-source mismatch detection, bounded HTTP 410
 * reset recovery, and bounded SSE event-ID deduplication.
 */
internal class ScopedSseCursorManager(
    private val reader: (String) -> String,
    private val writer: (String, String) -> Unit,
    private val maxEventDedupSize: Int = 256,
    private val maxResetsInWindow: Int = 2,
    private val resetWindowMs: Long = 15_000L
) {
    data class SourceCheckResult(
        val mismatched: Boolean,
        val effectiveSourceId: String
    )

    data class ResetDecision(
        val shouldRefreshSnapshot: Boolean,
        val effectiveSourceId: String
    )

    private val seenEventIds = LinkedHashSet<String>()
    private val resetTimestampsMs = ArrayDeque<Long>()

    fun canResumeOnGateway(scopeId: String, gatewayId: String?, cursor: String): Boolean {
        val confirmed = PocketHttp.cleanGatewayId(gatewayId)
        return confirmed.isNotEmpty() && scopeId == "gw:$confirmed" && cursor.isNotBlank()
    }

    fun loadLastSource(scopeId: String, sessionId: String): String {
        if (sessionId.isBlank()) return CursorStoreKey.DEFAULT_SOURCE_ID
        val raw = reader(CursorStoreKey.lastSourceKey(scopeId, sessionId)).trim()
        return raw.ifEmpty { CursorStoreKey.DEFAULT_SOURCE_ID }
    }

    fun saveLastSource(scopeId: String, sessionId: String, eventSourceId: String?) {
        if (sessionId.isBlank()) return
        val normalized = CursorStoreKey.sanitize(eventSourceId, CursorStoreKey.DEFAULT_SOURCE_ID)
        writer(CursorStoreKey.lastSourceKey(scopeId, sessionId), normalized)
    }

    fun loadCursor(scopeId: String, eventSourceId: String?, sessionId: String): String {
        if (sessionId.isBlank()) return ""
        return reader(CursorStoreKey.cursorKey(scopeId, eventSourceId, sessionId)).trim()
    }

    fun saveCursor(scopeId: String, eventSourceId: String?, sessionId: String, cursor: String) {
        if (sessionId.isBlank() || cursor.isBlank()) return
        val normalizedSource = CursorStoreKey.sanitize(eventSourceId, CursorStoreKey.DEFAULT_SOURCE_ID)
        writer(CursorStoreKey.cursorKey(scopeId, normalizedSource, sessionId), cursor.trim())
        if (normalizedSource != CursorStoreKey.DEFAULT_SOURCE_ID) {
            writer(CursorStoreKey.lastSourceKey(scopeId, sessionId), normalizedSource)
        }
    }

    fun clearCursor(scopeId: String, eventSourceId: String?, sessionId: String) {
        if (sessionId.isBlank()) return
        writer(CursorStoreKey.cursorKey(scopeId, eventSourceId, sessionId), "")
    }

    @Synchronized
    fun onSourceObserved(
        scopeId: String,
        sessionId: String,
        sentCursor: String,
        expectedSourceId: String?,
        observedSourceId: String?
    ): SourceCheckResult {
        val expected = CursorStoreKey.sanitize(expectedSourceId, CursorStoreKey.DEFAULT_SOURCE_ID)
        val observedClean = observedSourceId.orEmpty().trim()
        if (observedClean.isEmpty()) {
            return SourceCheckResult(mismatched = false, effectiveSourceId = expected)
        }
        val observed = CursorStoreKey.sanitize(observedClean, CursorStoreKey.DEFAULT_SOURCE_ID)
        val hasRealMismatch = expected != CursorStoreKey.DEFAULT_SOURCE_ID &&
            observed != expected &&
            sentCursor.isNotBlank()
        if (hasRealMismatch) {
            clearCursor(scopeId, expected, sessionId)
            clearCursor(scopeId, observed, sessionId)
            saveLastSource(scopeId, sessionId, observed)
            seenEventIds.clear()
            return SourceCheckResult(mismatched = true, effectiveSourceId = observed)
        }
        saveLastSource(scopeId, sessionId, observed)
        return SourceCheckResult(mismatched = false, effectiveSourceId = observed)
    }

    @Synchronized
    fun onHttp410(
        scopeId: String,
        sessionId: String,
        activeSourceId: String?,
        serverSourceId: String?,
        nowMs: Long
    ): ResetDecision {
        val activeNorm = CursorStoreKey.sanitize(activeSourceId, CursorStoreKey.DEFAULT_SOURCE_ID)
        val serverClean = serverSourceId.orEmpty().trim()
        val effectiveSource = if (serverClean.isNotEmpty()) {
            CursorStoreKey.sanitize(serverClean, CursorStoreKey.DEFAULT_SOURCE_ID)
        } else activeNorm

        clearCursor(scopeId, activeNorm, sessionId)
        if (effectiveSource != activeNorm) {
            clearCursor(scopeId, effectiveSource, sessionId)
            saveLastSource(scopeId, sessionId, effectiveSource)
        }
        seenEventIds.clear()

        while (resetTimestampsMs.isNotEmpty() && nowMs - resetTimestampsMs.first() > resetWindowMs) {
            resetTimestampsMs.removeFirst()
        }
        val allowed = resetTimestampsMs.size < maxResetsInWindow
        if (allowed) {
            resetTimestampsMs.addLast(nowMs)
        }
        return ResetDecision(shouldRefreshSnapshot = allowed, effectiveSourceId = effectiveSource)
    }

    @Synchronized
    fun recordHealthyEvent() {
        resetTimestampsMs.clear()
    }

    @Synchronized
    fun recordEventIdIfNew(eventId: String): Boolean {
        val trimmed = eventId.trim()
        if (trimmed.isEmpty()) return true
        if (!seenEventIds.add(trimmed)) return false
        while (seenEventIds.size > maxEventDedupSize) {
            val eldest = seenEventIds.iterator().next()
            seenEventIds.remove(eldest)
        }
        return true
    }

    @Synchronized
    fun resetTransientState() {
        seenEventIds.clear()
        resetTimestampsMs.clear()
    }

    companion object {
        fun buildEventDedupKey(eventType: String, eventId: String): String =
            "${eventType.trim()}|${eventId.trim()}"
    }
}
