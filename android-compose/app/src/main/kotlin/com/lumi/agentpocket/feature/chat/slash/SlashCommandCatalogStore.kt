package com.lumi.agentpocket

import java.net.URLEncoder

import org.json.JSONObject

internal fun slashPath(sid: String) = "/api/agents/sessions/" + URLEncoder.encode(sid, "UTF-8") + "/slash-commands"

internal data class SlashPage(val body: JSONObject?, val etag: String)

// All disk/HTTP operations run on the IO dispatcher. A cache record always contains a complete scope.
internal class SlashCommandCatalogStore(
    private val read: (String) -> String,
    private val write: (String, String) -> Unit,
    private val get: (String, String) -> SlashPage
) {
    private val memory = mutableMapOf<String, SlashSnapshot>()
    private fun key(namespace: String, scope: String) = "slash.v1|$namespace|$scope"

    private fun loadScope(namespace: String, scope: String): SlashSnapshot? {
        if (scope.isBlank()) return null
        val key = key(namespace, scope)
        return memory[key] ?: runCatching {
            val json = JSONObject(read(key))
            unpack(json, json.getString("etag")).takeIf { it.scope == scope }?.also { memory[key] = it }
        }.getOrNull()
    }

    @Synchronized fun cached(namespace: String, hint: SlashCatalogHint): SlashSnapshot? {
        if (WorkbenchFixtures.isOfflineDemoSessionId(hint.session)) {
            return OfflineDemoPackRepository.slashSnapshot(
                sessionId = hint.session,
                isZh = OfflineDemoPackRepository.resolveLocaleKey(null) == "zh"
            )
        }
        loadScope(namespace, hint.scope)?.let { return it }
        val bound = read("slash.scope|$namespace|${hint.session}")
        if (bound.isBlank() || bound == hint.scope) return null
        return loadScope(namespace, bound)
    }

    @Synchronized fun sync(namespace: String, hint: SlashCatalogHint): SlashSnapshot? =
        syncWithStatus(namespace, hint).snapshot

    @Synchronized fun syncWithStatus(namespace: String, hint: SlashCatalogHint): SlashSyncOutcome {
        if (WorkbenchFixtures.isOfflineDemoSessionId(hint.session)) {
            val demoSnapshot = OfflineDemoPackRepository.slashSnapshot(
                sessionId = hint.session,
                isZh = OfflineDemoPackRepository.resolveLocaleKey(null) == "zh"
            )
            return SlashSyncOutcome(demoSnapshot, SlashSyncStatus(SlashSyncState.READY))
        }
        val previous = cached(namespace, hint)
        val conditional = previous?.takeIf { hint.scope.isBlank() || it.scope == hint.scope }
        val path = slashPath(hint.session)
        val binding = "slash.scope|$namespace|${hint.session}"
        try {
            val result = try {
                pages(path, conditional)
            } catch (error: PocketHttp.ApiError) {
                if (!error.catalogStale()) throw error
                pages(path, null)
            } ?: return SlashSyncOutcome(requireNotNull(conditional), SlashSyncStatus(SlashSyncState.READY))
            val snapshot = unpack(result, result.getString("etag"))
            require(snapshot.scope.isNotBlank())
            val key = key(namespace, snapshot.scope)
            write(key, result.toString())
            write(binding, snapshot.scope)
            memory[key] = snapshot
            return SlashSyncOutcome(snapshot, SlashSyncStatus(SlashSyncState.READY))
        } catch (error: PocketHttp.ApiError) {
            if (error.isSlashRouteUnsupported()) {
                return SlashSyncOutcome(previous, SlashSyncStatus(SlashSyncState.ROUTE_UNSUPPORTED, error.slashRouteLabel()))
            }
            if (error.status !in setOf(401, 403, 404, 410)) throw error
            previous?.let {
                val key = key(namespace, it.scope)
                memory.remove(key)
                write(key, "")
            }
            if (hint.scope.isNotBlank() && hint.scope != previous?.scope) {
                val hintKey = key(namespace, hint.scope)
                memory.remove(hintKey)
                write(hintKey, "")
            }
            write(binding, "")
            return SlashSyncOutcome(null, SlashSyncStatus(SlashSyncState.ERROR,
                "${error.slashRouteLabel()} · HTTP ${error.status}"))
        }
    }

    private fun pages(path: String, previous: SlashSnapshot?): JSONObject? {
        val first = get(path, previous?.etag.orEmpty())
        val body = first.body ?: return null
        require(body.getInt("schemaVersion") == 1)
        val rows = body.getJSONArray("slashCommands")
        val cursors = mutableSetOf<String>()
        var cursor = if (body.isNull("nextCursor")) "" else body.optString("nextCursor")
        while (cursor.isNotEmpty()) {
            require(cursors.add(cursor))
            val page = requireNotNull(get(path + "?cursor=" + URLEncoder.encode(cursor, "UTF-8"), "").body)
            require(page.getInt("schemaVersion") == 1 && page.getString("scopeId") == body.getString("scopeId") &&
                page.getString("catalogRevision") == body.getString("catalogRevision"))
            val next = page.getJSONArray("slashCommands")
            for (i in 0 until next.length()) rows.put(next.getJSONObject(i))
            cursor = if (page.isNull("nextCursor")) "" else page.optString("nextCursor")
        }
        body.remove("nextCursor")
        return body.put("etag", first.etag)
    }

    private fun unpack(body: JSONObject, tag: String): SlashSnapshot {
        val items = body.getJSONArray("slashCommands")
        val rows = (0 until items.length()).mapNotNull { SlashCommand.parse(items.getJSONObject(it)) }
        return SlashSnapshot(body.getString("scopeId"), body.getString("catalogRevision"), tag, rows)
    }
}

internal fun PocketHttp.ApiError.catalogStale() = status == 409 && code == "CATALOG_STALE"

internal fun PocketHttp.ApiError.isSlashRouteUnsupported() =
    code == "PRIVATE_ROUTE" || code == "RELAY_ROUTE"

internal fun PocketHttp.ApiError.slashRouteLabel() = when {
    code == "PRIVATE_ROUTE" || hop == "tailscale_edge" -> "私网入口"
    code == "RELAY_ROUTE" || channel == "relay" -> "云中继"
    channel == "lan" -> "局域网"
    channel == "direct_mtls" -> "直连入口"
    else -> "当前通道"
}
