package com.lumi.agentpocket

import com.lumi.agentpocket.core.port.HomeHeadlessPresenter
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal const val HOME_SESSIONS_INITIAL_LIMIT = 60
internal const val HOME_SESSIONS_PAGE_SIZE = 60
internal const val HOME_SESSIONS_MAX_LOADED = SessionCacheRetention.MAX_SESSION_HEADERS_CACHE

/**
 * Pagination metadata parsed from `GET /api/agents/sessions?agent=all&limit=...&offset=...`.
 * Gracefully degrades for older gateways that omit `total` and `hasMore`.
 */
internal data class SessionsPageMeta(
    val total: Int,
    val offset: Int,
    val limit: Int,
    val hasMore: Boolean,
    val query: String? = null
)

internal object SessionDirectoryPaging {

    fun resolveRefreshLimit(currentLoadedCount: Int): Int =
        maxOf(HOME_SESSIONS_INITIAL_LIMIT, currentLoadedCount)
            .coerceAtMost(HOME_SESSIONS_MAX_LOADED)

    fun resolveNextPageLimit(currentLoadedCount: Int): Int =
        (HOME_SESSIONS_MAX_LOADED - currentLoadedCount.coerceAtLeast(0))
            .coerceIn(0, HOME_SESSIONS_PAGE_SIZE)

    /**
     * Parses pagination fields returned by gateway while remaining backwards-compatible
     * with older gateways that omit `total` / `hasMore`.
     */
    fun parsePageMeta(
        body: JSONObject?,
        loadedCountAfterMerge: Int,
        offset: Int,
        requestedLimit: Int
    ): SessionsPageMeta {
        val safeLoaded = loadedCountAfterMerge.coerceAtLeast(0)
        val safeOffset = body?.optInt("offset", offset)?.coerceAtLeast(0) ?: offset.coerceAtLeast(0)
        val safeLimit = body?.optInt("limit", requestedLimit)?.coerceAtLeast(1) ?: requestedLimit.coerceAtLeast(1)
        val hasTotalField = body != null && body.has("total") && !body.isNull("total")
        val hasMoreField = body != null && body.has("hasMore") && !body.isNull("hasMore")
        val rawTotal = if (hasTotalField) body!!.optInt("total", safeLoaded) else safeLoaded
        val effectiveTotal = maxOf(rawTotal, safeLoaded)
        val rawHasMore = when {
            hasMoreField -> body!!.optBoolean("hasMore", false)
            hasTotalField -> safeLoaded < effectiveTotal
            else -> false
        }
        val cappedHasMore = rawHasMore && safeLoaded < HOME_SESSIONS_MAX_LOADED
        val query = body?.takeIf { it.has("query") && !it.isNull("query") }?.optString("query")?.takeIf { it.isNotBlank() }
        return SessionsPageMeta(
            total = effectiveTotal,
            offset = safeOffset,
            limit = safeLimit,
            hasMore = cappedHasMore,
            query = query
        )
    }

    /**
     * Parses per-platform total non-archived session counts returned by gateway (`platformCounts`),
     * returning `null` when omitted by older gateways so callers preserve existing values.
     */
    fun parsePlatformCounts(body: JSONObject?): Map<String, Int>? {
        val raw = body?.optJSONObject("platformCounts") ?: return null
        val out = LinkedHashMap<String, Int>()
        val keys = raw.keys()
        while (keys.hasNext()) {
            val key = keys.next().trim()
            if (key.isEmpty()) continue
            val count = raw.optInt(key, -1)
            if (count >= 0) out[key] = count
        }
        return out
    }

    /**
     * Merges a newly fetched page of raw session JSON objects onto existing rows,
     * deduplicating by `id` (preserving existing order and updating matched rows in place),
     * capped at [maxCount].
     */
    fun mergeRawSessionPages(
        existing: JSONArray,
        incoming: JSONArray,
        maxCount: Int = HOME_SESSIONS_MAX_LOADED
    ): JSONArray {
        val safeCap = maxCount.coerceAtLeast(1)
        val byId = LinkedHashMap<String, JSONObject>(existing.length() + incoming.length())
        for (i in 0 until existing.length()) {
            val row = existing.optJSONObject(i) ?: continue
            val id = row.optString("id", "").trim()
            if (id.isNotEmpty() && byId.size < safeCap) {
                byId[id] = row
            }
        }
        for (i in 0 until incoming.length()) {
            val row = incoming.optJSONObject(i) ?: continue
            val id = row.optString("id", "").trim()
            if (id.isEmpty()) continue
            if (byId.containsKey(id) || byId.size < safeCap) {
                byId[id] = row
            }
        }
        return JSONArray().apply {
            byId.values.forEach(::put)
        }
    }

    /**
     * Pure JVM helper for merging & deduplicating [SessionProjection] lists across pages.
     */
    fun mergeSessionProjections(
        existing: List<SessionProjection>,
        incoming: List<SessionProjection>,
        maxCount: Int = HOME_SESSIONS_MAX_LOADED
    ): List<SessionProjection> {
        val safeCap = maxCount.coerceAtLeast(1)
        val byId = LinkedHashMap<String, SessionProjection>(existing.size + incoming.size)
        for (s in existing) {
            if (s.id.isNotBlank() && byId.size < safeCap) {
                byId[s.id] = s
            }
        }
        for (s in incoming) {
            if (s.id.isBlank()) continue
            if (byId.containsKey(s.id) || byId.size < safeCap) {
                byId[s.id] = s
            }
        }
        return byId.values.toList()
    }
}

/**
 * Pure case-insensitive matcher & local+remote merger for Home Directory Session Search.
 * Matches across title, session id, workspace/cwd, project name, preview, run headline, and platform.
 */
internal object HomeSessionSearchEngine {

    fun matches(session: SessionProjection, rawQuery: String): Boolean {
        val needle = rawQuery.trim().lowercase(Locale.ROOT)
        if (needle.isEmpty()) return true
        return session.displayTitle.lowercase(Locale.ROOT).contains(needle) ||
            session.id.lowercase(Locale.ROOT).contains(needle) ||
            session.cwd.lowercase(Locale.ROOT).contains(needle) ||
            session.projectName.lowercase(Locale.ROOT).contains(needle) ||
            session.projectId.lowercase(Locale.ROOT).contains(needle) ||
            session.preview.lowercase(Locale.ROOT).contains(needle) ||
            session.searchSnippet.lowercase(Locale.ROOT).contains(needle) ||
            session.runHeadline.lowercase(Locale.ROOT).contains(needle) ||
            session.agent.lowercase(Locale.ROOT).contains(needle)
    }

    // The controller can retain the previous remote page while the next query is running.
    fun currentResults(
        loaded: List<SessionProjection>,
        remote: List<SessionProjection>,
        query: String,
        loading: Boolean,
        platform: String? = null
    ): List<SessionProjection> {
        if (query.isBlank()) return emptyList()
        val matches = filterAndMerge(loaded, if (loading) emptyList() else remote, query)
        return if (platform == null) matches else matches.filter { it.agent.equals(platform, ignoreCase = true) }
    }

    fun matchesRaw(session: PocketModels.SessionItem, rawQuery: String): Boolean =
        matches(session.forTheme(), rawQuery)

    fun filterAndMerge(
        loaded: List<SessionProjection>,
        remote: List<SessionProjection>,
        rawQuery: String
    ): List<SessionProjection> {
        val needle = rawQuery.trim()
        if (needle.isEmpty()) return loaded
        val localHits = loaded.filter { matches(it, needle) }
        val merged = LinkedHashMap<String, SessionProjection>(localHits.size + remote.size)
        for (item in localHits) {
            merged[item.id] = item
        }
        // Always preserve every server-returned remote hit (including full-text earlier-message body
        // matches whose header/latest preview do not contain the keyword) and enrich overlapping local
        // rows with the matched searchSnippet / searchMatchedIn metadata.
        for (item in remote) {
            if (item.id.isBlank()) continue
            val existing = merged[item.id]
            if (existing == null) {
                merged[item.id] = item
            } else if (
                (existing.searchSnippet.isBlank() && item.searchSnippet.isNotBlank()) ||
                (existing.searchMatchedIn.isBlank() && item.searchMatchedIn.isNotBlank())
            ) {
                merged[item.id] = existing.copy(
                    searchSnippet = item.searchSnippet.ifBlank { existing.searchSnippet },
                    searchMatchedIn = item.searchMatchedIn.ifBlank { existing.searchMatchedIn },
                )
            }
        }
        return merged.values
            .map { recenterSessionSearchHit(it, needle) }
            .sortedWith(HomeHeadlessPresenter.DIRECTORY_SESSION_ORDER)
    }

    private fun recenterSessionSearchHit(
        session: SessionProjection,
        query: String
    ): SessionProjection {
        val excerpt = sequenceOf(session.searchSnippet, session.preview, session.runHeadline)
            .firstNotNullOfOrNull { SearchExcerpt.find(it, query) }
        return if (excerpt == null) session else session.copy(searchExcerpt = excerpt)
    }

    /**
     * Resolves the preview subtitle for a Home directory row, preferring the gateway-provided
     * matched [SessionProjection.searchSnippet] when present so full-text search hits surface
     * their exact matched message context immediately.
     */
    fun resolveRowPreview(
        session: SessionProjection,
        isRunning: Boolean,
        runningFallback: String,
        defaultFallback: String = ""
    ): String = when {
        session.searchSnippet.isNotBlank() -> session.searchSnippet.trim()
        isRunning && session.runHeadline.isNotBlank() -> session.runHeadline.trim()
        session.preview.isNotBlank() -> session.preview.trim()
        isRunning -> runningFallback
        else -> defaultFallback
    }
}
