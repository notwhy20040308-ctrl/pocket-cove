package com.lumi.agentpocket

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

/**
 * Silent background prewarmer for hot and just-completed directory sessions (IDEA-039).
 *
 * After a directory refresh, selects up to [maxCandidates] eligible sessions (prioritizing
 * sessions that just transitioned from running/streaming -> idle, then freshest activity),
 * and serially warms their latest message page into [PocketStore] on a low-priority background
 * coroutine without touching active chat UI state or surfacing errors.
 *
 * Any foreground chat open or history refresh immediately cancels in-flight prewarm work via
 * [cancelForForeground] so background traffic never competes with user interaction.
 */
internal class SessionPrewarmController(
    private val scope: CoroutineScope,
    private val fetchAndCache: suspend (session: PocketModels.SessionItem, justCompleted: Boolean) -> Boolean,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val maxCandidates: Int = DEFAULT_MAX_CANDIDATES
) {
    private val lock = Any()
    private val observedStatuses = HashMap<String, String>()
    private val lastPrewarmedAt = HashMap<String, Long>()
    private var prewarmJob: Job? = null
    private var activeRunId: Long = 0L

    /**
     * Evaluates newly refreshed directory [sessions] and schedules a single serial background
     * prewarm coroutine on [ioDispatcher]. Any previous prewarm job is cancelled first.
     */
    fun schedulePrewarm(
        sessions: List<PocketModels.SessionItem>,
        activeSessionId: String?,
        online: Boolean,
        offlineDemoMode: Boolean,
        budget: SessionPrewarmBudget? = null,
    ): Job? {
        if (!online || offlineDemoMode || (budget != null && !budget.enabled)) {
            cancelForForeground()
            return null
        }
        val effectiveCooldownMs = budget?.cooldownMs ?: cooldownMs
        val effectiveMaxCandidates = budget?.maxCandidates ?: maxCandidates
        if (effectiveMaxCandidates <= 0) {
            cancelForForeground()
            return null
        }

        val now = nowMs()
        val prevJob: Job?
        val runId: Long
        val planned: List<Pair<PocketModels.SessionItem, Boolean>>
        synchronized(lock) {
            val previousSnapshot = HashMap(observedStatuses)
            for (session in sessions) {
                val sid = session.id.orEmpty().trim()
                if (sid.isNotEmpty() && !sid.startsWith("fixture:")) {
                    observedStatuses[sid] = normalizeStatus(session.status)
                }
            }
            if (observedStatuses.size > MAX_TRACKED_STATUSES) {
                val liveIds = sessions.mapNotNull { s -> s.id.orEmpty().trim().ifEmpty { null } }.toHashSet()
                observedStatuses.keys.retainAll(liveIds)
            }

            val candidateIds = selectCandidates(
                sessions = sessions,
                previousStatuses = previousSnapshot,
                activeSessionId = activeSessionId,
                nowMs = now,
                lastPrewarmedAt = HashMap(lastPrewarmedAt),
                cooldownMs = effectiveCooldownMs,
                maxCandidates = effectiveMaxCandidates
            )
            val byId = LinkedHashMap<String, PocketModels.SessionItem>(sessions.size)
            for (session in sessions) {
                val sid = session.id.orEmpty().trim()
                if (sid.isNotEmpty() && !byId.containsKey(sid)) {
                    byId[sid] = session
                }
            }
            planned = candidateIds.mapNotNull { sid ->
                val item = byId[sid] ?: return@mapNotNull null
                val justCompleted = isRunningOrStreamingStatus(previousSnapshot[sid]) && isIdleStatus(item.status)
                item to justCompleted
            }

            prevJob = prewarmJob
            prewarmJob = null
            runId = ++activeRunId
        }

        prevJob?.cancel()
        if (planned.isEmpty()) return null

        val job = scope.launch(ioDispatcher) {
            try {
                for ((session, justCompleted) in planned) {
                    currentCoroutineContext().ensureActive()
                    val sid = session.id.orEmpty().trim()
                    if (sid.isEmpty()) continue
                    try {
                        val performedFetch = fetchAndCache(session, justCompleted)
                        currentCoroutineContext().ensureActive()
                        if (performedFetch) {
                            recordCooldownLocked(sid, nowMs())
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Silently swallow network/parse errors and back off this session for cooldownMs.
                        recordCooldownLocked(sid, nowMs())
                    }
                    yield()
                }
            } finally {
                synchronized(lock) {
                    if (activeRunId == runId) {
                        prewarmJob = null
                    }
                }
            }
        }

        val cancelImmediately = synchronized(lock) {
            if (activeRunId == runId && job.isActive) {
                prewarmJob = job
                false
            } else {
                activeRunId != runId
            }
        }
        if (cancelImmediately) {
            job.cancel()
        }
        return job
    }

    /** Immediately cancels any active background prewarm job so foreground chat actions take priority. */
    fun cancelForForeground() {
        val jobToCancel = synchronized(lock) {
            activeRunId++
            val current = prewarmJob
            prewarmJob = null
            current
        }
        jobToCancel?.cancel()
    }

    /** Cancels in-flight work and clears observed status/cooldown tracking (e.g. on gateway switch). */
    fun reset() {
        val jobToCancel = synchronized(lock) {
            activeRunId++
            observedStatuses.clear()
            lastPrewarmedAt.clear()
            val current = prewarmJob
            prewarmJob = null
            current
        }
        jobToCancel?.cancel()
    }

    internal fun isPrewarmActive(): Boolean = synchronized(lock) {
        prewarmJob?.isActive == true
    }

    private fun recordCooldownLocked(sid: String, timestampMs: Long) {
        synchronized(lock) {
            lastPrewarmedAt[sid] = timestampMs
            if (lastPrewarmedAt.size > MAX_COOLDOWN_ENTRIES) {
                val expireBefore = timestampMs - maxOf(cooldownMs * 4L, 60_000L)
                lastPrewarmedAt.entries.removeAll { it.value < expireBefore }
            }
        }
    }

    companion object {
        internal const val DEFAULT_COOLDOWN_MS = 15_000L
        internal const val DEFAULT_MAX_CANDIDATES = 4
        internal const val PREWARM_MESSAGE_LIMIT = 35
        internal const val PREWARM_MAX_SPARSE_PAGES = 3
        private const val MAX_TRACKED_STATUSES = 1024
        private const val MAX_COOLDOWN_ENTRIES = 256

        internal fun create(
            appContext: Context,
            store: PocketStore,
            scope: CoroutineScope,
            directory: WorkbenchDirectoryController,
            activeSessionIdProvider: () -> String?
        ): SessionPrewarmController = SessionPrewarmController(
            scope = scope,
            fetchAndCache = { session, justCompleted ->
                fetchAndCacheSessionMessages(
                    appContext = appContext,
                    store = store,
                    directory = directory,
                    session = session,
                    justCompleted = justCompleted,
                    activeSessionIdProvider = activeSessionIdProvider
                )
            }
        )

        private data class ScoredCandidate(
            val sid: String,
            val justCompleted: Boolean,
            val activityMs: Long,
            val index: Int
        )

        /**
         * Pure candidate planner for background session prewarming:
         * - Excludes [activeSessionId], fixture sessions (`fixture:*`), archived sessions,
         *   and sessions prewarmed within [cooldownMs].
         * - Prioritizes sessions that just transitioned from running/streaming -> idle FIRST,
         *   then sorts by freshest activity timestamp (`timestampMs` / `updatedAt` / `lastActivity`) descending.
         * - Returns at most [maxCandidates] distinct session IDs.
         */
        fun selectCandidates(
            sessions: List<PocketModels.SessionItem>,
            previousStatuses: Map<String, String>,
            activeSessionId: String?,
            nowMs: Long,
            lastPrewarmedAt: Map<String, Long>,
            cooldownMs: Long = DEFAULT_COOLDOWN_MS,
            maxCandidates: Int = DEFAULT_MAX_CANDIDATES
        ): List<String> {
            if (maxCandidates <= 0 || sessions.isEmpty()) return emptyList()
            val activeClean = activeSessionId?.trim().orEmpty()
            val seen = HashSet<String>(sessions.size)

            val eligible = ArrayList<ScoredCandidate>(sessions.size)
            for ((idx, session) in sessions.withIndex()) {
                val sid = session.id.orEmpty().trim()
                if (sid.isEmpty()) continue
                if (!seen.add(sid)) continue
                if (sid == activeClean) continue
                if (sid.startsWith("fixture:")) continue
                if (isArchivedSession(session)) continue

                val lastAt = lastPrewarmedAt[sid]
                if (lastAt != null && cooldownMs > 0L && (nowMs - lastAt) in 0L until cooldownMs) {
                    continue
                }

                val justCompleted = isRunningOrStreamingStatus(previousStatuses[sid]) && isIdleStatus(session.status)
                eligible.add(
                    ScoredCandidate(
                        sid = sid,
                        justCompleted = justCompleted,
                        activityMs = sessionActivityTimestampMs(session),
                        index = idx
                    )
                )
            }

            eligible.sortWith(
                compareByDescending<ScoredCandidate> { it.justCompleted }
                    .thenByDescending { it.activityMs }
                    .thenBy { it.index }
            )
            return eligible.take(maxCandidates).map { it.sid }
        }

        internal fun normalizeStatus(status: String?): String =
            status.orEmpty().trim().lowercase(Locale.ROOT)

        internal fun isRunningOrStreamingStatus(status: String?): Boolean {
            val norm = normalizeStatus(status)
            return norm == "running" || norm == "streaming"
        }

        internal fun isIdleStatus(status: String?): Boolean {
            val norm = normalizeStatus(status)
            return norm.isEmpty() || norm == "idle"
        }

        internal fun isArchivedSession(session: PocketModels.SessionItem): Boolean {
            if (normalizeStatus(session.status) == "archived") return true
            val raw = session.raw ?: return false
            if (raw.optBoolean("archived", false)) return true
            if (!raw.isNull("archivedAt") && raw.optString("archivedAt", "").isNotBlank()) return true
            return false
        }

        internal fun sessionActivityTimestampMs(session: PocketModels.SessionItem): Long {
            if (session.timestampMs > 0L) return session.timestampMs
            val updatedIso = session.updatedAt.orEmpty().trim()
            if (updatedIso.isNotEmpty()) {
                val parsed = PocketModels.parseIsoMs(updatedIso)
                if (parsed > 0L) return parsed
            }
            val raw = session.raw ?: return 0L
            val rawTs = raw.optLong("timestampMs", 0L)
            if (rawTs > 0L) return rawTs
            val rawLastActivityMs = raw.optLong("lastActivityMs", 0L)
            if (rawLastActivityMs > 0L) return rawLastActivityMs
            val rawIso = raw.optString("lastActivity", "")
                .ifBlank { raw.optString("lastActivityAt", "") }
                .ifBlank { raw.optString("updatedAt", "") }
            return if (rawIso.isNotBlank()) PocketModels.parseIsoMs(rawIso) else 0L
        }

        internal fun isCacheAlreadyFreshForPrewarm(
            cachedMsgs: JSONObject,
            scopeId: String,
            sessionUpdatedMs: Long,
            justCompleted: Boolean
        ): Boolean {
            if (justCompleted) return false
            if (sessionUpdatedMs <= 0L) return false
            val storedScope = cachedMsgs.optString("gatewayScope", "")
            if (storedScope.isNotEmpty() && storedScope != scopeId) return false
            val arr = cachedMsgs.optJSONArray("messages") ?: return false
            if (arr.length() <= 0) return false
            val savedAtMs = cachedMsgs.optLong("savedAtMs", 0L)
            var latestMsgMs = 0L
            for (i in 0 until arr.length()) {
                val msg = arr.optJSONObject(i) ?: continue
                if (msg.optString("status") == "streaming") return false
                val ts = msg.optLong("timestampMs", PocketModels.parseIsoMs(msg.optString("createdAt", "")))
                if (ts > latestMsgMs) latestMsgMs = ts
            }
            return maxOf(savedAtMs, latestMsgMs) >= sessionUpdatedMs
        }

        private suspend fun fetchAndCacheSessionMessages(
            appContext: Context,
            store: PocketStore,
            directory: WorkbenchDirectoryController,
            session: PocketModels.SessionItem,
            justCompleted: Boolean,
            activeSessionIdProvider: () -> String?
        ): Boolean {
            val sid = session.id.orEmpty().trim()
            if (sid.isEmpty() || sid.startsWith("fixture:")) return false
            val job = currentCoroutineContext()[Job]
            val connGen = directory.currentConnectionGeneration()

            fun isStillValid(): Boolean =
                job?.isActive == true &&
                    connGen == directory.currentConnectionGeneration() &&
                    activeSessionIdProvider() != sid

            if (!isStillValid()) return false

            val initialScope = directory.connectionScopeId()
            val cachedMsgs = runCatching { store.cachedSessionMessages(sid) }.getOrNull()
            if (cachedMsgs != null && isCacheAlreadyFreshForPrewarm(
                    cachedMsgs = cachedMsgs,
                    scopeId = initialScope,
                    sessionUpdatedMs = sessionActivityTimestampMs(session),
                    justCompleted = justCompleted
                )
            ) {
                return false
            }

            if (!isStillValid()) return false
            val encoded = URLEncoder.encode(sid, "UTF-8")
            var snapshotScope = initialScope
            var snapshotEventSourceId = ""
            val walk = HistoryWalk.walkUntilVisible(
                startCursor = null,
                maxPages = PREWARM_MAX_SPARSE_PAGES,
                isCancelled = { !isStillValid() },
                fetchPage = { cursor ->
                    val q = if (cursor == null) {
                        "?limit=$PREWARM_MESSAGE_LIMIT"
                    } else {
                        "?limit=$PREWARM_MESSAGE_LIMIT&before=${URLEncoder.encode(cursor, "UTF-8")}"
                    }
                    val res = PocketHttp.request(appContext, store, "GET", "/api/agents/sessions/$encoded/messages$q", null)
                    val arr = res.optJSONArray("messages")
                    val items = mutableListOf<JSONObject>()
                    if (arr != null) {
                        for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { items.add(it) }
                    }
                    val nextBefore = if (res.isNull("nextBefore")) null else res.optString("nextBefore", "")
                    val evId = res.optString("latestEventId", "")
                    if (cursor == null) {
                        snapshotScope = PocketHttp.cleanGatewayId(res.optString("gatewayId"))
                            .takeIf { it.isNotEmpty() }
                            ?.let { "gw:$it" }
                            ?: initialScope
                        snapshotEventSourceId = res.optString("eventSourceId", "").trim()
                            .ifEmpty { res.optJSONObject("connection")?.optString("eventSourceId", "").orEmpty().trim() }
                    }
                    HistoryWalk.PageData(
                        messages = items,
                        nextBefore = nextBefore,
                        latestEventId = evId
                    )
                }
            )

            if (!isStillValid()) return false
            if (walk.messages.isEmpty()) return true

            val arr = JSONArray()
            walk.messages.forEach { arr.put(it) }
            val payload = JSONObject().apply {
                put("messages", arr)
                put("nextBefore", walk.nextBefore ?: JSONObject.NULL)
                put("savedAtMs", System.currentTimeMillis())
                put("gatewayScope", snapshotScope)
                put("eventSourceId", snapshotEventSourceId.ifBlank { CursorStoreKey.DEFAULT_SOURCE_ID })
            }
            store.saveSessionMessages(sid, payload)
            return true
        }
    }
}
