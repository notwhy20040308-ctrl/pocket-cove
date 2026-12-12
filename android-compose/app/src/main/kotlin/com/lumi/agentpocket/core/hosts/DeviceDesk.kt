package com.lumi.agentpocket

import android.content.Context
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal fun HostEntry.deskHeading(): String {
    val title = displayTitle()
    val badge = displayShortBadge()
    return if (title == badge || title == "PC $badge") title else "$badge  $title"
}

internal val HostEntry.deskKey get() = hostId to gatewayId

internal fun HostIndex.resolveDeskHost(target: DeviceSessionTarget): HostEntry? {
    val hostId = target.resolveHost(hosts.associate { it.hostId to it.gatewayId.trim() })
    return hosts.singleOrNull { it.hostId == hostId }
}

internal data class DeskSession(
    val target: DeviceSessionTarget,
    val item: PocketModels.SessionItem,
) {
    val projection = item.forTheme()
}

internal fun HostIndex.secondaryDeskRow(selected: DeskSession?, secondaryId: String?): DeskSession? {
    selected ?: return null
    val owner = resolveDeskHost(selected.target) ?: return null
    // Local picks use the split pane's session ID; cross-PC picks have no local session ID.
    return selected.takeIf {
        if (owner.hostId == active) secondaryId == it.target.sessionId else secondaryId == null
    }
}

internal data class DeviceDirectoryQuery(val text: String, val offset: Int, val limit: Int) {
    val path: String
        get() {
            val query = text.trim().take(200).takeIf(String::isNotEmpty)
                ?.let { "&q=" + URLEncoder.encode(it, "UTF-8") + "&scope=directory" }.orEmpty()
            return "/api/agents/sessions?agent=all&limit=$limit&offset=$offset$query"
        }

    fun nextOffset(response: JSONObject, rawCount: Int): Int? {
        if (response.optString("scope") == "directory") {
            return response.optInt("nextOffset", -1).takeIf { response.optBoolean("hasMore") && it in (offset + 1)..10_000 }
        }
        val next = offset + rawCount
        val fallback = if (response.has("total")) next < response.optInt("total") else rawCount >= limit
        val fullWindow = text.isBlank() && rawCount == limit && response.optBoolean("partial")
        return next.takeIf { rawCount > 0 && next <= 10_000 && (response.optBoolean("hasMore", fallback) || fullWindow) }
    }
}

internal data class DeskPage(val rows: List<DeskSession>, val partial: Boolean, val nextOffset: Int? = null) {
    fun appendPage(host: HostEntry, more: DeskPage): DeskPage {
        require((rows.asSequence() + more.rows.asSequence()).all { it.target.gatewayId.equals(host.gatewayId, true) })
        return more.copy(rows = (rows + more.rows).distinctBy { it.target })
    }
}

internal data class DeskSnapshot(
    val page: DeskPage? = null,
    val groups: GroupDirectory? = null,
    val pending: PendingPage? = null,
    val reviews: DeskReviews = DeskReviews(),
    val cached: Boolean = true,
    val partial: Boolean = true,
) {
    fun refresh(sessions: DeskPage?, directory: GroupDirectory?, cards: PendingPage?): DeskSnapshot {
        val previous = page?.rows.orEmpty().associateBy { it.target }
        var stale = false
        val latest = sessions?.rows?.map { row ->
            val old = previous[row.target]
            if (old != null && old.projection.timestampMs > row.projection.timestampMs) {
                stale = true
                old
            } else {
                row
            }
        }
        val acceptedGroups = directory?.takeIf { it.revision >= (groups?.revision ?: -1) }
        val acceptedCards = cards?.takeIf { it.feed != pending?.feed || it.seq >= pending.seq }
        return DeskSnapshot(
            page = if (latest == null) page else sessions.copy(rows = latest),
            groups = acceptedGroups ?: groups,
            pending = acceptedCards ?: pending,
            reviews = reviews,
            cached = sessions == null,
            partial = stale || sessions?.partial != false || acceptedGroups?.partial != false ||
                acceptedCards == null || acceptedCards.next != null,
        )
    }

    val runningCount = page?.rows?.count { it.projection.status.lowercase() in TaskNotificationTracker.ACTIVE_STATES }

    fun sessionsFor(host: HostEntry): List<DeskSession> {
        val known = page?.rows.orEmpty().mapTo(hashSetOf()) { it.target.sessionId }
        val missing = pending?.rows.orEmpty().mapNotNull { card ->
            if (!known.add(card.sessionId)) return@mapNotNull null
            val target = runCatching { DeviceSessionTarget(host.gatewayId, card.sessionId) }.getOrNull()
                ?: return@mapNotNull null
            val item = PocketModels.SessionItem().apply {
                id = target.sessionId
                agent = id.substringBefore(':')
                displayTitle = id
                writable = false
                status = "waiting"
                raw = JSONObject().put("id", id).put("agent", agent).put("title", id)
                    .put("writable", false).put("status", status)
            }
            DeskSession(target, item)
        }
        return missing + rows
    }

    val rows: List<DeskSession> by lazy {
        val pendingIds = pending?.rows?.mapTo(hashSetOf()) { it.sessionId }.orEmpty()
        val groupOrder = groups?.groups.orEmpty().mapIndexed { i, group -> group.id to i }.toMap()
        page?.rows.orEmpty().sortedWith(
            compareByDescending<DeskSession> { it.target.sessionId in pendingIds }
                .thenByDescending { it.projection.pinned }
                .thenBy { groupOrder[groups?.assignments?.get(it.target.sessionId)] ?: Int.MAX_VALUE }
                .thenByDescending { it.projection.timestampMs }
        )
    }
}

private fun JSONArray.deskPage(store: PocketStore, host: HostEntry, partial: Boolean): DeskPage {
    val sessions = (0 until length()).mapNotNull { i ->
        val raw = optJSONObject(i) ?: return@mapNotNull null
        runCatching {
            val target = DeviceSessionTarget(host.gatewayId, raw.getString("id"))
            val item = PocketModels.parseSession(raw, store)
            require(item.id == target.sessionId)
            DeskSession(target, item)
        }.getOrNull()
    }.distinctBy { it.target }
    return DeskPage(sessions, partial || sessions.size < length())
}

private fun DeviceDirectoryQuery.parseDesk(body: JSONObject, store: PocketStore, host: HostEntry): DeskPage {
    require(host.gatewayId.isNotBlank() && host.gatewayId.equals(body.optString("gatewayId"), true))
    val raw = body.getJSONArray("sessions")
    val next = nextOffset(body, raw.length())
    return raw.deskPage(store, host, next != null || body.optBoolean("partial")).copy(nextOffset = next)
}

internal suspend fun loadDeskPage(context: Context, host: HostEntry, request: DeviceDirectoryQuery): DeskPage =
    withContext(Dispatchers.IO) {
        PocketStore(context, host.hostId).use { store ->
            val body = PocketHttp.request(context, store, "GET", request.path, null)
            request.parseDesk(body, store, host)
        }
    }

internal suspend fun readDeskCache(context: Context, host: HostEntry): DeskSnapshot = withContext(Dispatchers.IO) {
    PocketStore(context, host.hostId).use { store ->
        DeskSnapshot(
            page = store.cachedSessions()?.deskPage(store, host, true),
            groups = SessionGroups(context, store).cached(),
            reviews = DeskReviews.fromHub(store),
        )
    }
}

internal suspend fun refreshDesk(
    context: Context,
    host: HostEntry,
    previous: DeskSnapshot,
): DeskSnapshot = coroutineScope {
    suspend fun <T> read(path: String, parse: (JSONObject, PocketStore) -> T): T? = withContext(Dispatchers.IO) {
        runCatching {
            PocketStore(context, host.hostId).use { store ->
                val body = PocketHttp.request(context, store, "GET", path, null)
                val gateway = PocketHttp.knownGatewayId(store, PocketHttp.activeEndpoint(store))
                require(gateway.isBlank() || gateway.equals(host.gatewayId, ignoreCase = true))
                parse(body, store)
            }
        }.getOrNull()
    }
    val sessions = async {
        val first = DeviceDirectoryQuery("", 0, 40)
        read(first.path) { body, store -> first.parseDesk(body, store, host) }
    }
    val groups = async { read(GROUPS_PATH) { body, _ -> GroupDirectory.parse(body) } }
    val pending = async { read(pendingPath) { body, _ -> PendingPage.parse(body) } }
    val page = sessions.await()
    val directory = groups.await()
    val cards = pending.await()
    val pinned = directory?.takeIf { it.revision >= (previous.groups?.revision ?: -1) }
        ?.members?.values.orEmpty().filter { it.pinned || it.pending || it.active }
    val extended = if (page != null && pinned.isNotEmpty()) withContext(Dispatchers.IO) {
        PocketStore(context, host.hostId).use { store ->
            val members = JSONArray().apply { pinned.forEach { put(it.raw) } }.deskPage(store, host, false)
            page.copy(rows = (page.rows + members.rows).distinctBy { it.target }, partial = page.partial || members.partial)
        }
    } else page
    previous.refresh(extended, directory, cards)
}
