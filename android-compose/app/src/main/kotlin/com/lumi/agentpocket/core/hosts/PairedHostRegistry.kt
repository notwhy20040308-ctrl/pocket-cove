package com.lumi.agentpocket

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.util.Locale
import java.util.UUID

/**
 * Three-layer device identity model for Mobile-as-Hub multi-PC orchestration:
 * 1. [shortCode] is a normalized device code. [shortLabel] remains compatible with old display-only badges.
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
    val shortCode: String = "",
) {
    fun displayShortBadge(): String = shortCode.ifEmpty { fallbackBadge() }

    fun fallbackBadge(): String = legacyBadge().ifEmpty { "#$slotNumber" }

    private fun legacyBadge(): String = shortLabel.trim().takeUnless { it.equals(shortCode, ignoreCase = true) }.orEmpty()

    fun withIdentity(code: String, name: String): HostEntry {
        val normalized = if (code.isBlank()) "" else requireNotNull(DeviceReference.shortCode(code))
        return copy(
            shortCode = normalized,
            // Older home headers use a non-empty label to show the badge even for one device.
            shortLabel = legacyBadge().ifEmpty { normalized },
            alias = sanitizeAlias(name),
        )
    }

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

internal data class HostConnectionSnapshot(
    val appKey: String = "",
    val lanBase: String = "",
    val publicBase: String = "",
    val tailscaleBase: String = "",
    val relayBase: String = "",
) {
    fun normalizedUrls(): Set<String> = buildSet {
        listOf(lanBase, publicBase, tailscaleBase, relayBase).forEach { raw ->
            val cleaned = PocketHttp.cleanUrl(raw)
            if (cleaned.isNotEmpty() && !isLoopbackEndpoint(cleaned)) add(cleaned)
        }
    }

    companion object {
        internal fun isLoopbackEndpoint(url: String): Boolean {
            val host = runCatching { URI(url).host?.lowercase(Locale.ROOT).orEmpty() }.getOrDefault("")
            return host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "[::1]"
        }
    }
}

/**
 * Pure JVM-testable resolver distinguishing "never paired / default loopback with empty key"
 * (`false`) from "a real PC host has been paired or explicitly configured" (`true`).
 */
internal fun resolveHasPairedHost(
    hostIndex: HostIndex,
    connectionSnapshot: HostConnectionSnapshot? = null,
    relayInvite: String = "",
    hasExplicitSavedEndpoint: Boolean = false,
): Boolean {
    if (hostIndex.hosts.size > 1) return true
    val active = hostIndex.activeEntry()
    if (active.gatewayId.isNotBlank() || active.lastConnectedAt > 0L || active.alias.isNotBlank()) {
        return true
    }
    val snap = connectionSnapshot ?: return false
    if (snap.normalizedUrls().isEmpty()) return false
    val hasAuth = snap.appKey.trim().isNotEmpty() || relayInvite.trim().isNotEmpty()
    return hasAuth || hasExplicitSavedEndpoint
}

internal data class HostIndex(val active: String, val hosts: List<HostEntry>) {
    fun pairingMatch(gatewayId: String, sameConnection: (HostEntry) -> Boolean): HostEntry? {
        val incoming = gatewayId.trim()
        if (incoming.isNotEmpty()) {
            val identified = hosts.filter { it.gatewayId.equals(incoming, ignoreCase = true) }
            if (identified.size == 1) return identified.first()
            if (identified.size > 1) {
                return identified.firstOrNull { it.hostId == active }
                    ?: identified.minWithOrNull(
                        compareByDescending<HostEntry> { it.shortCode.isNotBlank() || it.alias.isNotBlank() }
                            .thenBy { it.slotNumber }
                    )
            }
            return hosts.singleOrNull { it.gatewayId.isBlank() && sameConnection(it) }
        }
        return hosts.singleOrNull { sameConnection(it) }
    }

    fun resolvePairingTarget(
        payload: AgentPocketPairingPayload,
        snapshotOf: (HostEntry) -> HostConnectionSnapshot,
    ): HostEntry? {
        val incomingUrls = HostConnectionSnapshot(
            lanBase = payload.lanBase,
            publicBase = payload.publicBase,
            tailscaleBase = payload.tailscaleUrl,
            relayBase = payload.relayBase,
        ).normalizedUrls()
        val cache = HashMap<String, HostConnectionSnapshot>(hosts.size)
        fun snap(entry: HostEntry): HostConnectionSnapshot = cache.getOrPut(entry.hostId) { snapshotOf(entry) }

        val byIdentityOrKey = pairingMatch(payload.gatewayId) { host ->
            val savedKey = snap(host).appKey
            payload.appKey.isNotEmpty() && savedKey.isNotEmpty() && savedKey == payload.appKey
        }
        if (byIdentityOrKey != null) return byIdentityOrKey

        if (incomingUrls.isEmpty()) return null
        return pairingMatch(payload.gatewayId) { host ->
            snap(host).normalizedUrls().any { it in incomingUrls }
        }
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
                    .put("shortCode", entry.shortCode)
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
                val label = (row.opt("shortLabel") as? String).orEmpty()
                val code = if (row.has("shortCode")) row.opt("shortCode") as? String else label
                val normalized = DeviceReference.shortCode(code.orEmpty()).orEmpty()
                val hotDays = row.optInt("hotDays", HostEntry.DEFAULT_HOT_WINDOW_DAYS).coerceIn(1, 90)
                val warmDays = row.optInt("warmDays", HostEntry.DEFAULT_WARM_WINDOW_DAYS).coerceIn(hotDays, 365)
                HostEntry(
                    hostId = row.getString("id"),
                    alias = row.optString("alias", ""),
                    lastConnectedAt = row.optLong("last", 0L),
                    online = row.optBoolean("online", false),
                    slotNumber = parsedSlot,
                    shortLabel = HostEntry.sanitizeShortLabel(label).ifEmpty { normalized },
                    shortCode = normalized,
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

    fun updateIdentity(id: String, shortCode: String, alias: String) = update { index ->
        index.copy(hosts = index.hosts.map {
            if (it.hostId == id) it.withIdentity(shortCode, alias) else it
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
    ): HostIndex {
        val cleanGw = PocketHttp.cleanGatewayId(gatewayId)
        var newlyAnchoredGw = ""
        val updated = update { index ->
            index.copy(hosts = index.hosts.map { entry ->
                if (entry.hostId != id) entry
                else {
                    if (entry.gatewayId.isEmpty() && cleanGw.isNotEmpty()) {
                        newlyAnchoredGw = cleanGw
                    }
                    entry.copy(
                        online = online,
                        lastConnectedAt = if (online) System.currentTimeMillis() else entry.lastConnectedAt,
                        lastRttMs = if (rttMs >= 0L) rttMs else entry.lastRttMs,
                        runningCount = runningCount?.coerceAtLeast(0) ?: entry.runningCount,
                        pendingCount = pendingCount?.coerceAtLeast(0) ?: entry.pendingCount,
                        gatewayId = entry.gatewayId.ifEmpty { cleanGw }
                    )
                }
            })
        }
        // Only migrate and bump pairingVersion when canonical gatewayId actually transitions (repeated observeSummary is a no-op).
        if (newlyAnchoredGw.isNotEmpty()) {
            PocketStore(context, id).use { hostStore ->
                PocketHttp.syncCanonicalGatewayId(hostStore, newlyAnchoredGw, true)
            }
        }
        return updated
    }

    private fun connectionSnapshot(host: HostEntry): HostConnectionSnapshot =
        PocketStore(context, host.hostId).use { store ->
            val defaultLan = if (host.hostId == HostIndex.DEFAULT) BuildConfigLocal.LAN_BASE_URL else ""
            val defaultPublic = if (host.hostId == HostIndex.DEFAULT) BuildConfigLocal.PUBLIC_BASE_URL else ""
            HostConnectionSnapshot(
                appKey = PocketHttp.activeAppKey(store),
                lanBase = store.get("lan_base", defaultLan),
                publicBase = store.get("public_base", defaultPublic),
                tailscaleBase = store.get("tailscale_base", ""),
                relayBase = store.get("relay_base", ""),
            )
        }

    fun findMatchingHost(payload: AgentPocketPairingPayload, hostIndex: HostIndex = index()): HostEntry? =
        hostIndex.resolvePairingTarget(payload, ::connectionSnapshot)

    fun computeHasPairedHost(store: PocketStore, hostIndex: HostIndex = index()): Boolean {
        val active = hostIndex.activeEntry()
        val defaultLan = if (active.hostId == HostIndex.DEFAULT) BuildConfigLocal.LAN_BASE_URL else ""
        val defaultPublic = if (active.hostId == HostIndex.DEFAULT) BuildConfigLocal.PUBLIC_BASE_URL else ""
        val savedLan = store.get("lan_base", "")
        val savedPublic = store.get("public_base", "")
        val savedTailscale = store.get("tailscale_base", "")
        val savedRelay = store.get("relay_base", "")
        val explicitSnap = HostConnectionSnapshot(
            lanBase = savedLan,
            publicBase = savedPublic,
            tailscaleBase = savedTailscale,
            relayBase = savedRelay,
        )
        val effectiveSnap = HostConnectionSnapshot(
            appKey = PocketHttp.activeAppKey(store),
            lanBase = store.get("lan_base", defaultLan),
            publicBase = store.get("public_base", defaultPublic),
            tailscaleBase = savedTailscale,
            relayBase = savedRelay,
        )
        return resolveHasPairedHost(
            hostIndex = hostIndex,
            connectionSnapshot = effectiveSnap,
            relayInvite = store.get("relay_invite", ""),
            hasExplicitSavedEndpoint = explicitSnap.normalizedUrls().isNotEmpty(),
        )
    }

    fun pair(payload: AgentPocketPairingPayload): String = synchronized(lock) {
        require(
            payload.lanBase.isNotBlank() ||
                payload.publicBase.isNotBlank() ||
                payload.tailscaleUrl.isNotBlank() ||
                payload.relayBase.isNotBlank()
        ) { context.getString(R.string.groups_need_url) }
        val index = index()
        val known = findMatchingHost(payload, index)
        require(payload.appKey.isNotEmpty()) { context.getString(R.string.groups_need_key) }
        val blank = index.hosts.singleOrNull()?.takeIf { entry ->
            entry.gatewayId.isBlank() && entry.hostId != HostIndex.DEFAULT && PocketStore(context, entry.hostId).use {
                it.get("lan_base", "").isEmpty() && it.get("public_base", "").isEmpty() &&
                    it.get("relay_base", "").isEmpty() && it.get("tailscale_base", "").isEmpty() && PocketHttp.activeAppKey(it).isEmpty()
            }
        }
        val id = known?.hostId ?: blank?.hostId ?: UUID.randomUUID().toString()
        PocketStore(context, id).use { store ->
            val defaultLan = if (id == HostIndex.DEFAULT) BuildConfigLocal.LAN_BASE_URL else ""
            val defaultPublic = if (id == HostIndex.DEFAULT) BuildConfigLocal.PUBLIC_BASE_URL else ""
            val mergedLan = payload.lanBase.ifEmpty { if (known == null) "" else store.get("lan_base", defaultLan) }
            val mergedPublic = payload.publicBase.ifEmpty { if (known == null) "" else store.get("public_base", defaultPublic) }
            val mergedTailscale = payload.tailscaleUrl.ifEmpty { if (known == null) "" else store.get("tailscale_base", "") }
            val mergedRelay = payload.relayBase.ifEmpty { if (known == null) "" else store.get("relay_base", "") }
            val mergedInvite = payload.relayInvite.ifEmpty { if (known == null) "" else store.get("relay_invite", "") }
            val mergedHasPrivateLan = mergedLan.isNotBlank() && PocketHttp.isPrivateLanUrl(mergedLan)
            val mergedHasRealRemote = (
                mergedTailscale.isNotBlank() &&
                    mergedTailscale != mergedLan &&
                    !PocketHttp.isPrivateLanUrl(mergedTailscale)
                ) ||
                (mergedPublic.isNotBlank() && !PocketHttp.isPrivateLanUrl(mergedPublic)) ||
                mergedRelay.isNotBlank()
            // Legacy gateway QR compat: pre-1.0.455 setup emitted mode=lan for lan+ts when no pub/relay was present.
            val legacyDualLanAndTsQr = payload.lanBase.isNotBlank() &&
                PocketHttp.isPrivateLanUrl(payload.lanBase) &&
                payload.tailscaleUrl.isNotBlank() &&
                payload.tailscaleUrl != payload.lanBase &&
                !PocketHttp.isPrivateLanUrl(payload.tailscaleUrl) &&
                payload.publicBase.isBlank() &&
                payload.relayBase.isBlank()
            val mergedMode = if (
                payload.mode == "lan" &&
                mergedHasPrivateLan &&
                mergedHasRealRemote &&
                (known != null || legacyDualLanAndTsQr)
            ) {
                "auto"
            } else {
                payload.mode
            }
            val canonicalGw = PocketHttp.cleanGatewayId(payload.gatewayId.ifEmpty { known?.gatewayId.orEmpty() })
            val updates = linkedMapOf(
                "lan_base" to mergedLan,
                "public_base" to mergedPublic,
                "tailscale_base" to mergedTailscale,
                "relay_base" to mergedRelay,
                "relay_invite" to mergedInvite,
                "app_key" to payload.appKey,
                "net_mode" to mergedMode,
                "last_good_base" to "",
                "last_good_channel" to ""
            )
            if (canonicalGw.isNotEmpty()) {
                updates["host_gateway_id"] = canonicalGw
            }
            store.putAll(updates)
            PocketHttp.bumpPairingVersion(store)
            PocketHttp.invalidateLanAdmissionForManualRetry(store)
        }
        if (known != null) PocketHttp.clearRouteCooldowns()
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
                    shortCode = blank?.shortCode.orEmpty(),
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
