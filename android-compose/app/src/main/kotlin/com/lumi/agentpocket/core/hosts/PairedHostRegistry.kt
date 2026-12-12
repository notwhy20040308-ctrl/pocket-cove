package com.lumi.agentpocket

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.util.UUID

/**
 * Three-layer device identity model for Mobile-as-Hub multi-PC orchestration:
 * 1. Short slot badge ([slotNumber] / [shortLabel]): ultra-compact indicator for top-left capsule (e.g. "#1", "家", "司").
 * 2. Custom alias ([alias]): human-friendly display name for Device Hub drawer & notifications (e.g. "家里主力机", "公司开发机").
 * 3. Unique machine IDs ([hostId] + [gatewayId]): deterministic programmatic isolation for per-host SQLite DBs,
 *    mTLS credentials, QR deduplication, and SSE cursor scopes.
 */
internal data class HostEntry(
    val hostId: String,
    val alias: String,
    val lastConnectedAt: Long = 0,
    val online: Boolean = false,
    val slotNumber: Int = 1,
    val shortLabel: String = "",
    val gatewayId: String = "",
    val liveWatch: Boolean = false,
    val hotWindowDays: Int = DEFAULT_HOT_WINDOW_DAYS,
    val warmWindowDays: Int = DEFAULT_WARM_WINDOW_DAYS,
    val lastRttMs: Long = -1L,
    val runningCount: Int = 0,
    val pendingCount: Int = 0,
) {
    /** Compact slot tag for the top-left brand capsule (max 6 chars, defaults to "#N"). */
    fun displayShortBadge(): String = shortLabel.trim().ifEmpty { "#$slotNumber" }

    /** Human-readable title for the Device Hub sheet and multi-host notifications. */
    fun displayTitle(): String = alias.trim().ifEmpty { "PC #$slotNumber" }

    /** Short programmatic fingerprint shown in diagnostic/edit metadata. */
    fun displayUniqueId(): String = when {
        gatewayId.isNotBlank() -> gatewayId.take(12)
        hostId == HostIndex.DEFAULT -> "default"
        else -> hostId.take(8)
    }

    companion object {
        const val DEFAULT_HOT_WINDOW_DAYS = 7
        const val DEFAULT_WARM_WINDOW_DAYS = 21
        const val MAX_SHORT_LABEL_LENGTH = 6
        const val MAX_ALIAS_LENGTH = 80

        fun sanitizeShortLabel(raw: String): String =
            raw.trim().filter { !it.isISOControl() }.take(MAX_SHORT_LABEL_LENGTH)

        fun sanitizeAlias(raw: String): String =
            raw.trim().filter { !it.isISOControl() }.take(MAX_ALIAS_LENGTH)
    }
}

internal data class HostIndex(val active: String, val hosts: List<HostEntry>) {
    fun pairingMatch(gatewayId: String, sameConnection: (HostEntry) -> Boolean): HostEntry? {
        val incoming = gatewayId.trim()
        if (incoming.isNotEmpty()) {
            val identified = hosts.filter { it.gatewayId.equals(incoming, ignoreCase = true) }
            if (identified.isNotEmpty()) return identified.singleOrNull()
        }
        return hosts.singleOrNull { it.gatewayId.isBlank() && sameConnection(it) }
    }

    fun activeEntry(): HostEntry =
        hosts.firstOrNull { it.hostId == active } ?: hosts.firstOrNull() ?: HostEntry(DEFAULT, "", slotNumber = 1)

    fun nextHostAfterActive(): HostEntry? {
        if (hosts.size < 2) return null
        val idx = hosts.indexOfFirst { it.hostId == active }
        return hosts[(if (idx < 0) 0 else idx + 1) % hosts.size]
    }

    fun watchedHosts(primaryId: String = active): List<HostEntry> =
        hosts.filter { it.hostId == primaryId || it.liveWatch }

    /** Same scope as Live Sync. The desk may still show other PCs on explicit refresh. */
    fun otherHostsAttentionCount(): Int = watchedHosts()
        .filter { it.hostId != active }
        .sumOf { (it.pendingCount.coerceAtLeast(0)) + (it.runningCount.coerceAtLeast(0)) }

    fun otherHostsPendingCount(): Int = watchedHosts()
        .filter { it.hostId != active }
        .sumOf { it.pendingCount.coerceAtLeast(0) }

    fun select(id: String): HostIndex {
        require(hosts.any { it.hostId == id })
        return copy(active = id)
    }

    fun encode(): String = JSONObject().put("active", active).put("hosts", JSONArray().apply {
        hosts.forEach { entry ->
            put(
                JSONObject()
                    .put("id", entry.hostId)
                    .put("alias", entry.alias)
                    .put("last", entry.lastConnectedAt)
                    .put("online", entry.online)
                    .put("slot", entry.slotNumber)
                    .put("shortLabel", entry.shortLabel)
                    .put("gatewayId", entry.gatewayId)
                    .put("liveWatch", entry.liveWatch)
                    .put("hotDays", entry.hotWindowDays)
                    .put("warmDays", entry.warmWindowDays)
                    .put("rttMs", entry.lastRttMs)
                    .put("running", entry.runningCount)
                    .put("pending", entry.pendingCount)
            )
        }
    }).toString()

    companion object {
        const val DEFAULT = "default"
        fun database(id: String): String {
            if (id == DEFAULT) return "agent-pocket.sqlite3"
            require(UUID.fromString(id).toString() == id)
            return "agent-pocket-$id.sqlite3"
        }

        fun decode(raw: String?): HostIndex {
            if (raw == null) return HostIndex(DEFAULT, listOf(HostEntry(DEFAULT, "", slotNumber = 1)))
            val json = JSONObject(raw)
            val rows = json.getJSONArray("hosts")
            val hosts = List(rows.length()) { idx ->
                val row = rows.getJSONObject(idx)
                val parsedSlot = row.optInt("slot", 0).takeIf { it > 0 } ?: (idx + 1)
                val hotDays = row.optInt("hotDays", HostEntry.DEFAULT_HOT_WINDOW_DAYS).coerceIn(1, 90)
                val warmDays = row.optInt("warmDays", HostEntry.DEFAULT_WARM_WINDOW_DAYS).coerceIn(hotDays, 365)
                HostEntry(
                    hostId = row.getString("id"),
                    alias = row.optString("alias", ""),
                    lastConnectedAt = row.optLong("last", 0L),
                    online = row.optBoolean("online", false),
                    slotNumber = parsedSlot,
                    shortLabel = HostEntry.sanitizeShortLabel(row.optString("shortLabel", "")),
                    gatewayId = row.optString("gatewayId", "").trim(),
                    liveWatch = row.optBoolean("liveWatch", false),
                    hotWindowDays = hotDays,
                    warmWindowDays = warmDays,
                    lastRttMs = row.optLong("rttMs", -1L),
                    runningCount = row.optInt("running", 0).coerceAtLeast(0),
                    pendingCount = row.optInt("pending", 0).coerceAtLeast(0),
                )
            }
            val safeHosts = hosts.ifEmpty { listOf(HostEntry(DEFAULT, "", slotNumber = 1)) }
            val active = json.optString("active", safeHosts.first().hostId)
                .takeIf { id -> safeHosts.any { it.hostId == id } } ?: safeHosts.first().hostId
            return HostIndex(active, safeHosts)
        }
    }
}

internal class PairedHostRegistry(private val context: Context) {
    private val prefs = context.getSharedPreferences("paired_hosts", Context.MODE_PRIVATE)
    fun index(): HostIndex = HostIndex.decode(prefs.getString("index", null))

    private fun update(fn: (HostIndex) -> HostIndex): HostIndex = synchronized(lock) {
        val value = fn(index())
        check(prefs.edit().putString("index", value.encode()).commit())
        value
    }

    fun select(id: String) = update { it.select(id) }

    fun rename(id: String, alias: String) = update { index ->
        require(alias.isNotBlank())
        index.copy(hosts = index.hosts.map {
            if (it.hostId == id) it.copy(alias = HostEntry.sanitizeAlias(alias)) else it
        })
    }

    /** Updates both the short slot badge (empty resets to "#N") and the human-friendly alias. */
    fun updateIdentity(id: String, shortLabel: String, alias: String) = update { index ->
        val cleanShort = HostEntry.sanitizeShortLabel(shortLabel)
        val cleanAlias = HostEntry.sanitizeAlias(alias)
        index.copy(hosts = index.hosts.map {
            if (it.hostId == id) it.copy(shortLabel = cleanShort, alias = cleanAlias) else it
        })
    }

    fun setLiveWatch(id: String, enabled: Boolean) = update { index ->
        index.copy(hosts = index.hosts.map {
            if (it.hostId == id) it.copy(liveWatch = enabled) else it
        })
    }

    fun updateSyncWindows(id: String, hotDays: Int, warmDays: Int) = update { index ->
        val safeHot = hotDays.coerceIn(1, 90)
        val safeWarm = warmDays.coerceIn(safeHot, 365)
        index.copy(hosts = index.hosts.map {
            if (it.hostId == id) it.copy(hotWindowDays = safeHot, warmWindowDays = safeWarm) else it
        })
    }

    fun remove(id: String): HostIndex {
        val next = update { index ->
            val remaining = index.hosts.filterNot { it.hostId == id }
            if (remaining.isEmpty()) {
                val empty = HostEntry(UUID.randomUUID().toString(), "", slotNumber = 1)
                PocketStore(context, empty.hostId).use {
                    it.putAll(mapOf("lan_base" to "", "public_base" to "", "tailscale_base" to "", "relay_base" to "", "relay_invite" to "", "net_mode" to "lan"))
                }
                HostIndex(empty.hostId, listOf(empty))
            } else {
                index.copy(hosts = remaining).select(if (index.active == id) remaining.first().hostId else index.active)
            }
        }
        purgeHostStorage(id)
        return next
    }

    private fun purgeHostStorage(id: String) {
        if (id == HostIndex.DEFAULT) return
        runCatching {
            val dbName = HostIndex.database(id)
            context.deleteDatabase(dbName)
            val dbPath = context.getDatabasePath(dbName)
            listOf("", "-wal", "-shm", "-journal").forEach { suffix ->
                File(dbPath.path + suffix).takeIf { it.exists() }?.delete()
            }
        }
        runCatching {
            File(File(context.noBackupFilesDir, "hosts"), id).takeIf { it.exists() }?.deleteRecursively()
        }
        runCatching {
            File(File(context.filesDir, "hosts"), id).takeIf { it.exists() }?.deleteRecursively()
        }
    }

    fun observe(id: String, online: Boolean) = update { index ->
        index.copy(hosts = index.hosts.map {
            if (it.hostId == id) it.copy(
                online = online,
                lastConnectedAt = if (online) System.currentTimeMillis() else it.lastConnectedAt
            ) else it
        })
    }

    fun observeSummary(
        id: String,
        online: Boolean,
        rttMs: Long = -1L,
        runningCount: Int? = null,
        pendingCount: Int? = null,
        gatewayId: String = ""
    ) = update { index ->
        val cleanGw = gatewayId.trim()
        index.copy(hosts = index.hosts.map { entry ->
            if (entry.hostId != id) entry
            else entry.copy(
                online = online,
                lastConnectedAt = if (online) System.currentTimeMillis() else entry.lastConnectedAt,
                lastRttMs = if (rttMs >= 0L) rttMs else entry.lastRttMs,
                runningCount = runningCount?.coerceAtLeast(0) ?: entry.runningCount,
                pendingCount = pendingCount?.coerceAtLeast(0) ?: entry.pendingCount,
                gatewayId = entry.gatewayId.ifEmpty { cleanGw }
            )
        })
    }

    fun pair(payload: AgentPocketPairingPayload): String = synchronized(lock) {
        require(
            payload.lanBase.isNotBlank() ||
                payload.publicBase.isNotBlank() ||
                payload.tailscaleUrl.isNotBlank() ||
                payload.relayBase.isNotBlank()
        ) { context.getString(R.string.groups_need_url) }
        val index = index()
        val known = index.pairingMatch(payload.gatewayId) { host ->
            PocketStore(context, host.hostId).use { store ->
                val key = PocketHttp.activeAppKey(store)
                key.isNotEmpty() && key == payload.appKey && (
                    payload.lanBase.isNotEmpty() && store.get("lan_base", BuildConfigLocal.LAN_BASE_URL) == payload.lanBase ||
                        payload.publicBase.isNotEmpty() && store.get("public_base", BuildConfigLocal.PUBLIC_BASE_URL) == payload.publicBase ||
                        payload.tailscaleUrl.isNotEmpty() && store.get("tailscale_base", "") == payload.tailscaleUrl ||
                        payload.relayBase.isNotEmpty() && store.get("relay_base", "") == payload.relayBase
                    )
            }
        }
        require(payload.appKey.isNotEmpty()) { context.getString(R.string.groups_need_key) }
        val blank = index.hosts.singleOrNull()?.takeIf { entry ->
            entry.gatewayId.isBlank() && entry.hostId != HostIndex.DEFAULT && PocketStore(context, entry.hostId).use {
                it.get("lan_base", "").isEmpty() && it.get("public_base", "").isEmpty() &&
                    it.get("relay_base", "").isEmpty() && it.get("tailscale_base", "").isEmpty() && PocketHttp.activeAppKey(it).isEmpty()
            }
        }
        val id = known?.hostId ?: blank?.hostId ?: UUID.randomUUID().toString()
        PocketStore(context, id).use { store ->
            val updates = linkedMapOf(
                "lan_base" to payload.lanBase.ifEmpty { if (known == null) "" else store.get("lan_base", BuildConfigLocal.LAN_BASE_URL) },
                "public_base" to payload.publicBase.ifEmpty { if (known == null) "" else store.get("public_base", BuildConfigLocal.PUBLIC_BASE_URL) },
                "tailscale_base" to payload.tailscaleUrl.ifEmpty { if (known == null) "" else store.get("tailscale_base", "") },
                "relay_base" to payload.relayBase.ifEmpty { if (known == null) "" else store.get("relay_base", "") },
                "relay_invite" to payload.relayInvite.ifEmpty { if (known == null) "" else store.get("relay_invite", "") },
                "app_key" to payload.appKey,
                "net_mode" to payload.mode,
                "last_good_base" to "",
                "last_good_channel" to ""
            )
            store.putAll(updates)
        }
        val fallbackHost = runCatching {
            URI(payload.lanBase.ifEmpty { payload.tailscaleUrl }.ifEmpty { payload.publicBase }.ifEmpty { payload.relayBase }).host.orEmpty()
        }.getOrDefault("")
        val alias = HostEntry.sanitizeAlias(payload.hostLabel.ifBlank { fallbackHost })
        update { old ->
            val nextSlot = (old.hosts.maxOfOrNull { it.slotNumber } ?: 0) + 1
            val rows = if (known == null) {
                val created = HostEntry(
                    hostId = id,
                    alias = alias,
                    slotNumber = blank?.slotNumber ?: nextSlot,
                    shortLabel = blank?.shortLabel.orEmpty(),
                    gatewayId = payload.gatewayId,
                    liveWatch = old.hosts.isNotEmpty(),
                    hotWindowDays = HostEntry.DEFAULT_HOT_WINDOW_DAYS,
                    warmWindowDays = HostEntry.DEFAULT_WARM_WINDOW_DAYS
                )
                old.hosts.filterNot { it.hostId == id } + created
            } else {
                old.hosts.map { existing ->
                    if (existing.hostId != id) existing
                    else existing.copy(
                        gatewayId = payload.gatewayId.ifEmpty { existing.gatewayId },
                        alias = existing.alias.ifBlank { alias }
                    )
                }
            }
            old.copy(hosts = rows).select(id)
        }
        id
    }

    companion object {
        private val lock = Any()
        @JvmStatic fun activeId(context: Context): String = PairedHostRegistry(context).index().active
        @JvmStatic fun database(id: String): String = HostIndex.database(id)
    }
}
