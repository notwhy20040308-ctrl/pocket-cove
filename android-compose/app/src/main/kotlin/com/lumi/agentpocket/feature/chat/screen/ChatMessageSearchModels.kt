package com.lumi.agentpocket

import android.content.Context
import java.net.URLEncoder
import java.util.Locale
import org.json.JSONObject

data class ChatLocalSearchMatch(
    val messageId: String,
    val turnIndex: Int,
    val role: String,
    val matchOffset: Int,
    val matchLength: Int
)

data class ChatRemoteSearchMatch(
    val messageId: String,
    val role: String,
    val createdAt: String,
    val snippet: String,
    val matchStart: Int,
    val matchLength: Int
)

data class ChatRemoteSearchState(
    val sessionId: String = "",
    val query: String = "",
    val loading: Boolean = false,
    val unsupported: Boolean = false,
    val totalMatched: Int = 0,
    val truncated: Boolean = false,
    val matches: List<ChatRemoteSearchMatch> = emptyList()
)

internal object ChatMessageSearchEngine {

    /**
     * Finds all loaded turns whose display text matches [rawQuery] (case-insensitive),
     * returning them in chronological order (oldest -> newest).
     */
    fun findLocalMatches(
        turns: List<PocketModels.TurnNode>,
        rawQuery: String
    ): List<ChatLocalSearchMatch> {
        val needle = rawQuery.trim()
        if (needle.isEmpty() || turns.isEmpty()) return emptyList()
        val needleLower = needle.lowercase(Locale.ROOT)
        val out = ArrayList<ChatLocalSearchMatch>()
        for (turn in turns) {
            val id = turn.id.orEmpty()
            if (id.isBlank()) continue
            val body = turn.fullText.orEmpty().ifBlank { turn.shortLabel.orEmpty() }
            if (body.isBlank()) continue
            val idx = body.lowercase(Locale.ROOT).indexOf(needleLower)
            if (idx >= 0) {
                out.add(
                    ChatLocalSearchMatch(
                        messageId = id,
                        turnIndex = turn.turnIndex,
                        role = turn.role.orEmpty(),
                        matchOffset = idx,
                        matchLength = needle.length
                    )
                )
            }
        }
        return out
    }

    /**
     * Wraps match cursor navigation cleanly across [0, totalMatches - 1].
     * - [delta] = -1 moves to previous (older) match.
     * - [delta] = +1 moves to next (newer) match.
     */
    fun stepMatchIndex(currentIndex: Int, totalMatches: Int, delta: Int): Int {
        if (totalMatches <= 0) return -1
        val base = if (currentIndex in 0 until totalMatches) currentIndex else totalMatches - 1
        return ((base + delta) % totalMatches + totalMatches) % totalMatches
    }

    /**
     * Default selection index when a new search query produces matches: start on the newest match
     * (closest to the user's current reading position at the bottom of the chat).
     */
    fun initialMatchIndex(totalMatches: Int): Int =
        if (totalMatches <= 0) -1 else totalMatches - 1

    /**
     * Parses `GET /api/agents/sessions/:id/messages/search?q=...&limit=30` payload.
     */
    fun parseRemoteSearchResponse(
        json: JSONObject,
        fallbackSessionId: String = "",
        fallbackQuery: String = ""
    ): ChatRemoteSearchState {
        val sid = json.optString("sessionId", fallbackSessionId).ifBlank { fallbackSessionId }
        val query = json.optString("query", fallbackQuery).ifBlank { fallbackQuery }
        val arr = json.optJSONArray("matches")
        val items = buildList {
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val mid = obj.optString("messageId", "").trim()
                    if (mid.isEmpty()) continue
                    val snippet = obj.optString("snippet", "")
                    val start = obj.optInt("matchStart", -1)
                    val len = obj.optInt("matchLength", 0).coerceAtLeast(0)
                    add(
                        ChatRemoteSearchMatch(
                            messageId = mid,
                            role = obj.optString("role", "assistant"),
                            createdAt = obj.optString("createdAt", ""),
                            snippet = snippet,
                            matchStart = start,
                            matchLength = len
                        )
                    )
                }
            }
        }
        val total = json.optInt("totalMatched", items.size).coerceAtLeast(items.size)
        val truncated = json.optBoolean("truncated", false)
        return ChatRemoteSearchState(
            sessionId = sid,
            query = query,
            loading = false,
            unsupported = false,
            totalMatched = total,
            truncated = truncated,
            matches = items
        )
    }

    /**
     * Extracts a compact single-line snippet centered around the first match of [rawQuery]
     * along with the exact `(matchStart, matchLength)` within the returned snippet.
     */
    fun buildSnippetWithSpan(
        text: String,
        rawQuery: String,
        maxLength: Int = 120
    ): Triple<String, Int, Int>? {
        val needle = rawQuery.trim()
        if (needle.isEmpty() || text.isBlank()) return null
        val flat = text.replace(Regex("\\s+"), " ").trim()
        val idx = flat.lowercase(Locale.ROOT).indexOf(needle.lowercase(Locale.ROOT))
        if (idx < 0) return null
        val budget = maxLength.coerceAtLeast(needle.length + 16)
        if (flat.length <= budget) {
            return Triple(flat, idx, needle.length)
        }
        val half = ((budget - needle.length) / 2).coerceAtLeast(8)
        var start = (idx - half).coerceAtLeast(0)
        var end = (start + budget).coerceAtMost(flat.length)
        if (end - start < budget) {
            start = (end - budget).coerceAtLeast(0)
        }
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < flat.length) "…" else ""
        val snippet = prefix + flat.substring(start, end) + suffix
        val matchStart = prefix.length + (idx - start)
        return Triple(snippet, matchStart, needle.length)
    }
}

internal fun readSessionMessageSearch(
    context: Context,
    store: PocketStore,
    sessionId: String,
    query: String
): ChatRemoteSearchState {
    val encodedId = URLEncoder.encode(sessionId, "UTF-8")
    val encodedQuery = URLEncoder.encode(query, "UTF-8")
    val response = PocketHttp.request(
        context,
        store,
        "GET",
        "/api/agents/sessions/$encodedId/messages/search?q=$encodedQuery&limit=30",
        null,
    )
    return ChatMessageSearchEngine.parseRemoteSearchResponse(response, sessionId, query)
}
