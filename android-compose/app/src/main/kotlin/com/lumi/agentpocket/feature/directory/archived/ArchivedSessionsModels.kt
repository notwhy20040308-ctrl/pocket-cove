package com.lumi.agentpocket

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

internal data class ArchivedHostDescriptor(
    val hostId: String,
    val gatewayId: String,
    val deviceBadge: String,
    val deviceName: String,
    val isActiveHost: Boolean,
    val slotNumber: Int = 1,
) {
    val normalizedGatewayId: String
        get() = gatewayId.trim().lowercase(Locale.ROOT)

    val shortGatewayId: String
        get() = when {
            gatewayId.isNotBlank() -> gatewayId.trim().take(12)
            hostId == HostIndex.DEFAULT -> "default"
            else -> hostId.take(8)
        }

    val displayLabel: String
        get() = buildString {
            val badge = deviceBadge.trim()
            val name = deviceName.trim()
            if (badge.isNotEmpty() && name != badge && name != "PC $badge") {
                append(badge).append(" ").append(name)
            } else {
                append(name.ifEmpty { badge.ifEmpty { "PC #$slotNumber" } })
            }
        }
}

internal fun HostIndex.toArchivedHostDescriptors(): List<ArchivedHostDescriptor> =
    hosts
        .sortedWith(
            compareByDescending<HostEntry> { it.hostId == active }
                .thenBy { it.slotNumber }
                .thenBy { it.hostId },
        )
        .map { host ->
            ArchivedHostDescriptor(
                hostId = host.hostId,
                gatewayId = host.gatewayId.trim(),
                deviceBadge = host.displayShortBadge(),
                deviceName = host.displayTitle(),
                isActiveHost = host.hostId == active,
                slotNumber = host.slotNumber,
            )
        }

internal fun resolveArchivedSortTimestampMs(archivedAt: String, updatedTimestampMs: Long): Long {
    val parsedArchivedMs = if (archivedAt.isNotBlank()) PocketModels.parseIsoMs(archivedAt) else 0L
    return if (parsedArchivedMs > 0L) parsedArchivedMs else updatedTimestampMs.coerceAtLeast(0L)
}

internal data class ArchivedSessionEntry(
    val target: DeviceSessionTarget,
    val hostId: String,
    val deviceBadge: String,
    val deviceName: String,
    val isActiveHost: Boolean,
    val item: PocketModels.SessionItem,
    val projection: SessionProjection = item.forTheme(),
    val archivedAt: String = projection.archivedAt,
    val archivedTimestampMs: Long = resolveArchivedSortTimestampMs(archivedAt, projection.timestampMs),
) {
    val compositeKey: String
        get() = "${target.gatewayId}::${target.sessionId}"

    val shortGatewayId: String
        get() = target.gatewayId.take(12)

    val displayDeviceIdentity: String
        get() {
            val badge = deviceBadge.trim()
            val name = deviceName.trim()
            val prefix = if (badge.isNotEmpty() && name != badge && name != "PC $badge") {
                "$badge $name"
            } else {
                name.ifEmpty { badge.ifEmpty { hostId.take(8) } }
            }
            return "$prefix · $shortGatewayId"
        }
}

internal fun resolveArchivedSessionOwner(
    index: HostIndex,
    entry: ArchivedSessionEntry,
): HostEntry? {
    val strictOwner = index.resolveDeskHost(entry.target)
    if (strictOwner != null) {
        return strictOwner
    }
    if (index.hosts.size == 1) {
        val single = index.hosts.single()
        val syntheticGateway = "local:${single.hostId.lowercase(Locale.ROOT)}"
        if (single.hostId == entry.hostId &&
            single.gatewayId.isBlank() &&
            entry.target.gatewayId == syntheticGateway
        ) {
            return single
        }
    }
    return null
}

internal data class ArchivedHostFetchResult(
    val host: ArchivedHostDescriptor,
    val entries: List<ArchivedSessionEntry> = emptyList(),
    val hasMore: Boolean = false,
    val errorMessage: String? = null,
    val missingPlatforms: List<String> = emptyList(),
)

internal data class ArchivedHostError(
    val hostId: String,
    val gatewayId: String,
    val deviceLabel: String,
    val message: String,
)

internal enum class ArchivedListPhase {
    LOADING,
    ERROR,
    EMPTY,
    CONTENT,
}

internal data class ArchivedSessionsState(
    val hosts: List<ArchivedHostDescriptor> = emptyList(),
    val selectedHostId: String? = null,
    val query: String = "",
    val loading: Boolean = false,
    val searchingRemote: Boolean = false,
    val entries: List<ArchivedSessionEntry> = emptyList(),
    val remoteSearchEntries: List<ArchivedSessionEntry> = emptyList(),
    val hostHasMore: Map<String, Boolean> = emptyMap(),
    val hostErrors: List<ArchivedHostError> = emptyList(),
    val restoringTargets: Set<DeviceSessionTarget> = emptySet(),
    val restoreErrors: Map<DeviceSessionTarget, String> = emptyMap(),
    val lastRestoredTarget: DeviceSessionTarget? = null,
) {
    val hasDeviceFilter: Boolean
        get() = hosts.size > 1

    val scopedHostErrors: List<ArchivedHostError>
        get() = if (selectedHostId == null) {
            hostErrors
        } else {
            hostErrors.filter { it.hostId == selectedHostId }
        }

    val scopedEntries: List<ArchivedSessionEntry>
        get() = if (selectedHostId == null) {
            entries
        } else {
            entries.filter { it.hostId == selectedHostId }
        }

    val visibleItems: List<ArchivedSessionEntry>
        get() {
            val trimmed = query.trim()
            val merged = LinkedHashMap<DeviceSessionTarget, ArchivedSessionEntry>(
                entries.size + remoteSearchEntries.size,
            )
            entries.forEach { merged[it.target] = it }
            if (trimmed.isNotEmpty()) {
                remoteSearchEntries.forEach { entry ->
                    if (entry.target !in merged) {
                        merged[entry.target] = entry
                    }
                }
            }
            val scoped = merged.values.filter { entry ->
                selectedHostId == null || entry.hostId == selectedHostId
            }
            if (trimmed.isEmpty()) {
                return scoped.sortedWith(archivedEntryComparator)
            }
            val tokens = trimmed.lowercase(Locale.ROOT)
                .split(Regex("\\s+"))
                .filter { it.isNotEmpty() }
            if (tokens.isEmpty()) {
                return scoped.sortedWith(archivedEntryComparator)
            }
            return scoped
                .mapNotNull { entry ->
                    val rank = matchArchivedEntryRank(entry, tokens)
                    if (rank < 0) null else rank to entry
                }
                .sortedWith(
                    compareBy<Pair<Int, ArchivedSessionEntry>> { it.first }
                        .thenComparator { a, b -> archivedEntryComparator.compare(a.second, b.second) },
                )
                .map { it.second }
        }

    val phase: ArchivedListPhase
        get() {
            val hasAnyScopedEntry = scopedEntries.isNotEmpty() ||
                (query.isNotBlank() && visibleItems.isNotEmpty())
            return when {
                loading && !hasAnyScopedEntry && scopedHostErrors.isEmpty() -> ArchivedListPhase.LOADING
                !hasAnyScopedEntry && scopedHostErrors.isNotEmpty() -> ArchivedListPhase.ERROR
                !hasAnyScopedEntry && !loading -> ArchivedListPhase.EMPTY
                else -> ArchivedListPhase.CONTENT
            }
        }

    fun countForHost(hostId: String): Int = entries.count { it.hostId == hostId }
}

private val archivedEntryComparator: Comparator<ArchivedSessionEntry> =
    compareByDescending<ArchivedSessionEntry> { it.archivedTimestampMs }
        .thenByDescending { it.projection.timestampMs }
        .thenBy { it.target.gatewayId }
        .thenBy { it.target.sessionId }

private fun matchArchivedEntryRank(entry: ArchivedSessionEntry, tokens: List<String>): Int {
    val title = entry.projection.displayTitle.lowercase(Locale.ROOT)
    if (tokens.all { it in title }) return 0
    val metadata = buildString {
        append(title).append(' ')
        append(entry.projection.preview.lowercase(Locale.ROOT)).append(' ')
        append(entry.projection.projectName.lowercase(Locale.ROOT)).append(' ')
        append(entry.projection.agent.lowercase(Locale.ROOT)).append(' ')
        append(entry.deviceBadge.lowercase(Locale.ROOT)).append(' ')
        append(entry.deviceName.lowercase(Locale.ROOT)).append(' ')
        append(entry.target.gatewayId).append(' ')
        append(entry.target.sessionId.lowercase(Locale.ROOT))
    }
    return if (tokens.all { it in metadata }) 1 else -1
}

internal data class ArchivedSessionsCacheSnapshot(
    val hosts: List<ArchivedHostDescriptor>,
    val entries: List<ArchivedSessionEntry>,
    val hostHasMore: Map<String, Boolean>,
    val hostErrors: List<ArchivedHostError>,
    val fetchedAtMs: Long,
)

/**
 * Lightweight in-memory cache of archived sessions keyed by host signature.
 * Survives navigation between Home / Recent / Archived / Chat, avoids full-screen reload spinners
 * on revisit, refreshes silently when stale, and invalidates cleanly on archive/unarchive mutations.
 */
internal class ArchivedSessionsCache(
    private val staleAfterMs: Long = DEFAULT_STALE_AFTER_MS,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private val snapshots = LinkedHashMap<String, ArchivedSessionsCacheSnapshot>()

    @Synchronized
    fun get(hostSignature: String): ArchivedSessionsCacheSnapshot? =
        if (hostSignature.isBlank()) null else snapshots[hostSignature]

    @Synchronized
    fun isStale(snapshot: ArchivedSessionsCacheSnapshot): Boolean =
        nowMs() - snapshot.fetchedAtMs >= staleAfterMs

    @Synchronized
    fun put(
        hostSignature: String,
        hosts: List<ArchivedHostDescriptor>,
        entries: List<ArchivedSessionEntry>,
        hostHasMore: Map<String, Boolean>,
        hostErrors: List<ArchivedHostError>,
    ) {
        if (hostSignature.isBlank()) return
        snapshots[hostSignature] = ArchivedSessionsCacheSnapshot(
            hosts = hosts,
            entries = entries,
            hostHasMore = hostHasMore,
            hostErrors = hostErrors,
            fetchedAtMs = nowMs(),
        )
    }

    /** Optimistically removes a restored (unarchived) session from cached snapshots. */
    @Synchronized
    fun removeTarget(target: DeviceSessionTarget) {
        val keys = snapshots.keys.toList()
        for (key in keys) {
            val snap = snapshots[key] ?: continue
            val filtered = snap.entries.filterNot { it.target == target }
            if (filtered.size != snap.entries.size) {
                snapshots[key] = snap.copy(entries = filtered)
            }
        }
    }

    /** Invalidates cached snapshots covering [hostId], or clears all entries when [hostId] is null/blank. */
    @Synchronized
    fun invalidate(hostId: String? = null) {
        if (hostId.isNullOrBlank()) {
            snapshots.clear()
            return
        }
        val iterator = snapshots.entries.iterator()
        while (iterator.hasNext()) {
            val (sig, snap) = iterator.next()
            if (snap.hosts.any { it.hostId == hostId } || sig.contains(hostId)) {
                iterator.remove()
            }
        }
    }

    @Synchronized
    fun clear() {
        snapshots.clear()
    }

    companion object {
        const val DEFAULT_STALE_AFTER_MS = 60_000L

        /** In-memory cache backing Offline Demo mode when LocalDeskPool is null. */
        val offlineDemoShared = ArchivedSessionsCache()
    }
}

internal interface ArchivedSessionsGateway {
    fun listHosts(): List<ArchivedHostDescriptor>
    suspend fun fetchArchived(
        host: ArchivedHostDescriptor,
        query: String,
        limit: Int,
    ): ArchivedHostFetchResult

    suspend fun unarchive(
        entry: ArchivedSessionEntry,
        operationId: String,
    )
}

internal class ArchivedSessionsController(
    private val scope: CoroutineScope,
    private val gateway: ArchivedSessionsGateway,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val remoteSearchDebounceMs: Long = DEFAULT_REMOTE_SEARCH_DEBOUNCE_MS,
    private val pageLimit: Int = DEFAULT_PAGE_LIMIT,
    private val operationIdFactory: () -> String = { UUID.randomUUID().toString() },
    private val onRestored: suspend (ArchivedSessionEntry) -> Unit = {},
    private val cache: ArchivedSessionsCache? = null,
    initialHostSignature: String = "",
) {
    private var activeHostSignature: String = initialHostSignature
    private val _state = MutableStateFlow(
        cache?.get(initialHostSignature)?.let { cached ->
            ArchivedSessionsState(
                hosts = cached.hosts,
                loading = false,
                entries = cached.entries,
                hostHasMore = cached.hostHasMore,
                hostErrors = cached.hostErrors,
            )
        } ?: ArchivedSessionsState(),
    )
    val state: StateFlow<ArchivedSessionsState> = _state.asStateFlow()

    private val loadGeneration = AtomicLong(0L)
    private val searchGeneration = AtomicLong(0L)
    private var loadJob: Job? = null
    private var searchJob: Job? = null
    private val restoredInCurrentLoad = LinkedHashSet<DeviceSessionTarget>()

    fun loadForHost(
        hostSignature: String,
        forceRefresh: Boolean = false,
    ) {
        activeHostSignature = hostSignature
        if (!forceRefresh && hostSignature.isNotBlank()) {
            val cached = cache?.get(hostSignature)
            if (cached != null) {
                applyCachedSnapshot(cached)
                if (!cache.isStale(cached) && cached.hostErrors.isEmpty()) {
                    return
                }
                fetchFromGateway(hostSignature = hostSignature, silent = true)
                return
            }
        }
        fetchFromGateway(hostSignature = hostSignature, silent = false)
    }

    fun refresh() {
        loadForHost(hostSignature = activeHostSignature, forceRefresh = true)
    }

    private fun applyCachedSnapshot(cached: ArchivedSessionsCacheSnapshot) {
        _state.update { prev ->
            val keepHost = prev.selectedHostId?.takeIf { id -> cached.hosts.any { it.hostId == id } }
            prev.copy(
                hosts = cached.hosts,
                selectedHostId = keepHost,
                loading = false,
                entries = cached.entries,
                hostHasMore = cached.hostHasMore,
                hostErrors = cached.hostErrors,
            )
        }
    }

    private fun fetchFromGateway(
        hostSignature: String,
        silent: Boolean,
    ) {
        val gen = loadGeneration.incrementAndGet()
        searchGeneration.incrementAndGet()
        loadJob?.cancel()
        searchJob?.cancel()
        val hosts = gateway.listHosts()
        synchronized(restoredInCurrentLoad) { restoredInCurrentLoad.clear() }
        if (!silent) {
            _state.update { prev ->
                val keepHost = prev.selectedHostId?.takeIf { id -> hosts.any { it.hostId == id } }
                prev.copy(
                    hosts = hosts,
                    selectedHostId = keepHost,
                    loading = true,
                    searchingRemote = false,
                    hostErrors = emptyList(),
                )
            }
        }
        if (hosts.isEmpty()) {
            _state.update {
                it.copy(
                    hosts = emptyList(),
                    selectedHostId = null,
                    loading = false,
                    entries = emptyList(),
                    remoteSearchEntries = emptyList(),
                    hostHasMore = emptyMap(),
                    hostErrors = emptyList(),
                )
            }
            if (hostSignature.isNotBlank()) {
                cache?.put(
                    hostSignature = hostSignature,
                    hosts = emptyList(),
                    entries = emptyList(),
                    hostHasMore = emptyMap(),
                    hostErrors = emptyList(),
                )
            }
            return
        }
        loadJob = scope.launch {
            val results = withContext(ioDispatcher) {
                coroutineScope {
                    hosts.map { host ->
                        async {
                            runCatching { gateway.fetchArchived(host, "", pageLimit) }
                                .getOrElse { err ->
                                    if (err is CancellationException) throw err
                                    ArchivedHostFetchResult(
                                        host = host,
                                        errorMessage = err.message?.takeIf { it.isNotBlank() }
                                            ?: err.javaClass.simpleName,
                                    )
                                }
                        }
                    }.awaitAll()
                }
            }
            if (gen != loadGeneration.get()) return@launch
            val deduped = LinkedHashMap<DeviceSessionTarget, ArchivedSessionEntry>()
            val hasMoreMap = LinkedHashMap<String, Boolean>(results.size)
            val errors = ArrayList<ArchivedHostError>()
            val excluded = synchronized(restoredInCurrentLoad) { restoredInCurrentLoad.toSet() }
            for (res in results) {
                hasMoreMap[res.host.hostId] = res.hasMore
                for (entry in res.entries) {
                    if (entry.target !in excluded) {
                        deduped[entry.target] = entry
                    }
                }
                val errMsg = res.errorMessage?.trim().orEmpty()
                if (errMsg.isNotEmpty()) {
                    errors.add(
                        ArchivedHostError(
                            hostId = res.host.hostId,
                            gatewayId = res.host.gatewayId,
                            deviceLabel = res.host.displayLabel,
                            message = errMsg,
                        ),
                    )
                }
            }
            val nextEntries = deduped.values.sortedWith(archivedEntryComparator)
            val allFailed = nextEntries.isEmpty() && errors.isNotEmpty()
            if (silent && allFailed && _state.value.entries.isNotEmpty()) {
                return@launch
            }
            if (!allFailed && hostSignature.isNotBlank()) {
                cache?.put(
                    hostSignature = hostSignature,
                    hosts = hosts,
                    entries = nextEntries,
                    hostHasMore = hasMoreMap,
                    hostErrors = errors,
                )
            }
            val currentQuery = _state.value.query
            _state.update { prev ->
                val keepHost = prev.selectedHostId?.takeIf { id -> hosts.any { it.hostId == id } }
                prev.copy(
                    hosts = hosts,
                    selectedHostId = keepHost,
                    loading = false,
                    entries = nextEntries,
                    remoteSearchEntries = if (currentQuery.isBlank()) emptyList() else prev.remoteSearchEntries,
                    hostHasMore = hasMoreMap,
                    hostErrors = errors,
                )
            }
            if (currentQuery.trim().isNotEmpty() && hasMoreMap.values.any { it }) {
                scheduleRemoteSearch(currentQuery)
            }
        }
    }

    fun selectHost(hostId: String?) {
        _state.update { prev ->
            val valid = hostId?.takeIf { id -> prev.hosts.any { it.hostId == id } }
            prev.copy(selectedHostId = valid)
        }
    }

    fun updateQuery(rawQuery: String) {
        val prevQuery = _state.value.query
        if (rawQuery == prevQuery) return
        searchGeneration.incrementAndGet()
        searchJob?.cancel()
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) {
            _state.update {
                it.copy(
                    query = rawQuery,
                    searchingRemote = false,
                    remoteSearchEntries = emptyList(),
                )
            }
            return
        }
        _state.update { it.copy(query = rawQuery) }
        val snap = _state.value
        val needsRemote = snap.hosts.any { snap.hostHasMore[it.hostId] == true }
        if (needsRemote) {
            scheduleRemoteSearch(trimmed)
        } else {
            _state.update { it.copy(searchingRemote = false, remoteSearchEntries = emptyList()) }
        }
    }

    private fun scheduleRemoteSearch(trimmedQuery: String) {
        val gen = searchGeneration.incrementAndGet()
        searchJob?.cancel()
        val hostsToSearch = _state.value.hosts.filter { _state.value.hostHasMore[it.hostId] == true }
        if (hostsToSearch.isEmpty()) return
        _state.update { it.copy(searchingRemote = true) }
        searchJob = scope.launch {
            if (remoteSearchDebounceMs > 0L) {
                delay(remoteSearchDebounceMs)
            }
            if (gen != searchGeneration.get()) return@launch
            val results = withContext(ioDispatcher) {
                coroutineScope {
                    hostsToSearch.map { host ->
                        async {
                            runCatching { gateway.fetchArchived(host, trimmedQuery, pageLimit) }
                                .getOrElse { err ->
                                    if (err is CancellationException) throw err
                                    ArchivedHostFetchResult(host = host)
                                }
                        }
                    }.awaitAll()
                }
            }
            if (gen != searchGeneration.get()) return@launch
            val excluded = synchronized(restoredInCurrentLoad) { restoredInCurrentLoad.toSet() }
            val deduped = LinkedHashMap<DeviceSessionTarget, ArchivedSessionEntry>()
            for (res in results) {
                for (entry in res.entries) {
                    if (entry.target !in excluded) {
                        deduped[entry.target] = entry
                    }
                }
            }
            _state.update { prev ->
                prev.copy(
                    searchingRemote = false,
                    remoteSearchEntries = deduped.values.sortedWith(archivedEntryComparator),
                )
            }
        }
    }

    fun restore(entry: ArchivedSessionEntry) {
        val target = entry.target
        if (target in _state.value.restoringTargets) return
        _state.update { prev ->
            prev.copy(
                restoringTargets = prev.restoringTargets + target,
                restoreErrors = prev.restoreErrors - target,
            )
        }
        scope.launch {
            val opId = operationIdFactory()
            try {
                withContext(ioDispatcher) {
                    gateway.unarchive(entry, opId)
                }
                synchronized(restoredInCurrentLoad) { restoredInCurrentLoad.add(target) }
                cache?.removeTarget(target)
                _state.update { prev ->
                    prev.copy(
                        entries = prev.entries.filterNot { it.target == target },
                        remoteSearchEntries = prev.remoteSearchEntries.filterNot { it.target == target },
                        restoringTargets = prev.restoringTargets - target,
                        restoreErrors = prev.restoreErrors - target,
                        lastRestoredTarget = target,
                    )
                }
                onRestored(entry)
            } catch (e: CancellationException) {
                _state.update { prev -> prev.copy(restoringTargets = prev.restoringTargets - target) }
                throw e
            } catch (e: Exception) {
                val message = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                _state.update { prev ->
                    prev.copy(
                        restoringTargets = prev.restoringTargets - target,
                        restoreErrors = prev.restoreErrors + (target to message),
                    )
                }
            }
        }
    }

    fun clearRestoreError(target: DeviceSessionTarget) {
        _state.update { prev -> prev.copy(restoreErrors = prev.restoreErrors - target) }
    }

    companion object {
        const val DEFAULT_PAGE_LIMIT = 100
        const val DEFAULT_REMOTE_SEARCH_DEBOUNCE_MS = 220L
    }
}
