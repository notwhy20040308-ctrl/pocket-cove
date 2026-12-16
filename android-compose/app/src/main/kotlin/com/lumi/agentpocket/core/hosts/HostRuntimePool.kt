package com.lumi.agentpocket

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Pure JVM-testable bounded LRU cache keeping multiple paired PC runtimes hot in RAM
 * so switching devices never triggers Activity recreation or cold SQLite/directory reload.
 */
internal class HostRuntimeCache<T : Any>(
    private val maxWarmHosts: Int = DEFAULT_MAX_WARM_HOSTS,
) {
    init {
        require(maxWarmHosts >= 1) { "maxWarmHosts must be >= 1" }
    }

    private val entries = LinkedHashMap<String, T>(maxWarmHosts + 1, 0.75f, true)

    @Synchronized
    fun peek(hostId: String): T? = entries[hostId]

    @Synchronized
    fun warmHostIds(): List<String> = entries.keys.toList()

    @Synchronized
    fun size(): Int = entries.size

    @Synchronized
    fun getOrCreate(
        hostId: String,
        protectedHostId: String? = hostId,
        factory: (String) -> T,
        onEvict: (String, T) -> Unit = { _, _ -> },
    ): Pair<T, Boolean> {
        val existing = entries[hostId]
        if (existing != null) return existing to false
        val created = factory(hostId)
        entries[hostId] = created
        val evicted = mutableListOf<Pair<String, T>>()
        while (entries.size > maxWarmHosts) {
            val candidate = entries.entries.firstOrNull { it.key != hostId && it.key != protectedHostId }
                ?: break
            entries.remove(candidate.key)
            evicted.add(candidate.key to candidate.value)
        }
        for ((evictedId, evictedRuntime) in evicted) {
            onEvict(evictedId, evictedRuntime)
        }
        return created to true
    }

    @Synchronized
    fun evict(hostId: String, onEvict: (T) -> Unit = {}): Boolean {
        val removed = entries.remove(hostId) ?: return false
        onEvict(removed)
        return true
    }

    @Synchronized
    fun snapshotValues(): List<T> = entries.values.toList()

    @Synchronized
    fun clear(onEvict: (String, T) -> Unit = { _, _ -> }) {
        val copy = entries.entries.map { it.key to it.value }
        entries.clear()
        for ((id, runtime) in copy) {
            onEvict(id, runtime)
        }
    }

    companion object {
        const val DEFAULT_MAX_WARM_HOSTS = 4
    }
}

/**
 * Pure JVM-testable scheduler deciding which secondary hosts are due for foreground liveWatch
 * prewarming without hammering gateways or starving the active host.
 */
internal object ForegroundWatchScheduler {
    const val STARTUP_GRACE_MS = 2_500L
    const val LOOP_TICK_MS = 5_000L

    fun hostsDueForPrewarm(
        index: HostIndex,
        activeHostId: String,
        lastPollMs: Map<String, Long>,
        nowMs: Long,
        intervalMs: Long,
    ): List<HostEntry> {
        val safeInterval = intervalMs.coerceAtLeast(LiveSyncPolicy.MIN_SECONDARY_POLL_SEC * 1_000L)
        return index.hosts.filter { entry ->
            if (entry.hostId == activeHostId || !entry.liveWatch) return@filter false
            val prev = lastPollMs[entry.hostId] ?: 0L
            prev == 0L || nowMs - prev >= safeInterval
        }
    }
}

/**
 * Activity-scoped multi-host ViewModel pool.
 *
 * Replaces `FLAG_ACTIVITY_CLEAR_TASK` restarts with instant in-memory host hot-swapping,
 * keeps up to [HostRuntimeCache.DEFAULT_MAX_WARM_HOSTS] PCs warm in RAM, and runs lightweight
 * foreground ETag-304 `liveWatch` prewarming for secondary hosts so switching PCs renders fresh
 * session lists on Frame 1 with 0ms wait.
 */
internal class HostSessionPoolViewModel(app: Application) : AndroidViewModel(app) {
    private val appContext = app.applicationContext
    internal val hosts = PairedHostRegistry(appContext)
    private val pool = HostRuntimeCache<AgentPocketViewModel>(HostRuntimeCache.DEFAULT_MAX_WARM_HOSTS)

    private val _hostIndex = MutableStateFlow(hosts.index())
    internal val hostIndex: StateFlow<HostIndex> = _hostIndex.asStateFlow()

    private val _activeHostId = MutableStateFlow(_hostIndex.value.active)
    internal val activeHostId: StateFlow<String> = _activeHostId.asStateFlow()

    internal val desk = androidx.compose.runtime.mutableStateMapOf<Pair<String, String>, DeskSnapshot>()
    internal val archivedSessionsCache = ArchivedSessionsCache()
    private var deskGeneration = 0L

    internal suspend fun refreshDeskHosts(entries: List<HostEntry>, includeReviews: Boolean) {
        val generation = ++deskGeneration
        val keys = entries.map { it.deskKey }.toSet()
        desk.keys.retainAll(keys)
        for (host in entries) {
            val key = host.deskKey
            val prior = desk[key]?.copy(cached = true)
                ?: runCatching { readDeskCache(appContext, host) }.getOrNull()
                ?: DeskSnapshot()
            if (generation != deskGeneration) return
            desk[key] = prior
        }
        for (batch in entries.chunked(2)) {
            kotlinx.coroutines.coroutineScope {
                batch.forEach { host ->
                    launch {
                        val key = host.deskKey
                        val prior = desk[key] ?: return@launch
                        val result = refreshDesk(appContext, host, prior)
                        if (generation != deskGeneration || !isActive) return@launch
                        desk[key] = result
                        if (host.hostId != _activeHostId.value && !result.cached) {
                            withContext(Dispatchers.IO) {
                                hosts.observeSummary(
                                    id = host.hostId,
                                    online = true,
                                    runningCount = result.runningCount,
                                    pendingCount = result.pending?.takeUnless { it === prior.pending }?.rows?.size,
                                )
                            }
                            broadcastHostIndex(hosts.index())
                        }
                        if (includeReviews && isActive && generation == deskGeneration) {
                            val reviews = readDeskReviews(appContext, host, prior.reviews)
                            if (generation == deskGeneration && isActive) desk[key] = result.copy(reviews = reviews)
                        }
                    }
                }
            }
        }
    }

    internal fun openDeskSession(row: DeskSession) {
        val index = hosts.index()
        val host = index.resolveDeskHost(row.target) ?: return
        if (host.hostId != _activeHostId.value && !switchHost(host.hostId)) return
        activeRuntime().openChat(row.item)
    }

    internal fun inspectArchivedSession(entry: ArchivedSessionEntry): Boolean {
        val current = activeRuntime()
        if (current.state.value.offlineDemoMode &&
            WorkbenchFixtures.isOfflineDemoSessionId(entry.item.id)
        ) {
            current.openChat(entry.item)
            return true
        }
        val owner = resolveArchivedSessionOwner(hosts.index(), entry) ?: return false
        if (owner.hostId != _activeHostId.value && !switchHost(owner.hostId)) return false
        activeRuntime().openChat(entry.item)
        return true
    }

    internal fun refreshHostDirectoryAfterUnarchive(
        hostId: String,
        restoredTimestampMs: Long = 0L,
    ) {
        desk.keys.filter { it.first == hostId }.forEach { desk.remove(it) }
        val warmVm = pool.peek(hostId)
        if (warmVm != null) {
            warmVm.refreshDirectoryAfterRestore(restoredTimestampMs)
        } else {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    PocketStore(appContext, hostId).use { store ->
                        store.put("etag_sessions", "")
                        store.put("etag_timeline_v2", "")
                    }
                }
            }
        }
    }

    internal fun showActiveToast(message: String) {
        activeRuntime().showToast(message)
    }

    private val appInForeground = AtomicBoolean(false)
    private val lastSecondaryPrewarmMs = LinkedHashMap<String, Long>()
    private var foregroundWatchJob: Job? = null

    init {
        // Ensure the initial active host runtime is hydrated immediately on cold start.
        runtimeFor(_activeHostId.value)
    }

    internal fun activeRuntime(): AgentPocketViewModel = runtimeFor(_activeHostId.value)

    internal fun trimMemory(evictAll: Boolean) {
        pool.snapshotValues().forEach { runtime ->
            runCatching { runtime.richMediaClient.trimMemory(evictAll) }
        }
    }

    private fun createRuntime(id: String): AgentPocketViewModel =
        AgentPocketViewModel.createForHost(getApplication(), id).also { vm ->
            vm.syncHostIndexFromPool(_hostIndex.value)
            vm.onArchivedSessionsMutated = { hostId ->
                archivedSessionsCache.invalidate(hostId)
            }
            vm.activateReferenceHost = activate@{ target, generation ->
                if (id != _activeHostId.value || pool.peek(id) !== vm) return@activate null
                val destination = hosts.index().resolveDeskHost(target) ?: return@activate null
                val next = runtimeFor(destination.hostId).referenceNavigation
                if (!next.matchesAccount(generation) || !switchHost(destination.hostId)) return@activate null
                next
            }
        }

    internal fun runtimeFor(hostId: String): AgentPocketViewModel {
        val (runtime, _) = pool.getOrCreate(
            hostId = hostId,
            protectedHostId = _activeHostId.value,
            factory = ::createRuntime,
            onEvict = { _, evicted -> evicted.releasePooledRuntime() }
        )
        return runtime
    }

    /**
     * Instantly switches the active PC inside the live Activity without recreating Activity/Compose window.
     */
    internal fun switchHost(targetHostId: String, toastMessage: String? = null): Boolean {
        val currentId = _activeHostId.value
        val latestIndex = hosts.index()
        if (latestIndex.hosts.none { it.hostId == targetHostId }) return false
        if (targetHostId == currentId) {
            if (!toastMessage.isNullOrBlank()) activeRuntime().showToast(toastMessage)
            return false
        }

        pool.peek(currentId)?.suspendForHostSwitch()
        val updatedIndex = hosts.select(targetHostId)
        broadcastHostIndex(updatedIndex)

        val (nextVm, created) = pool.getOrCreate(
            hostId = targetHostId,
            protectedHostId = targetHostId,
            factory = ::createRuntime,
            onEvict = { _, evicted -> evicted.releasePooledRuntime() }
        )
        _activeHostId.value = targetHostId
        nextVm.resumeAfterHostSwitch(
            latestIndex = updatedIndex,
            toastMessage = toastMessage,
            triggerRefresh = !created,
        )
        AppLogManager.log("multi_host", "hot_switch from=$currentId to=$targetHostId warmHit=${!created} poolSize=${pool.size()}")
        restartForegroundWatchIfNeeded(immediate = false)
        return true
    }

    /**
     * Called after [PairHostSheet] completes pairing a new or updated host in [PairedHostRegistry].
     * Evicts any stale pooled runtime for the newly paired host and hot-switches into it cleanly.
     */
    internal fun syncAfterExternalHostChange() {
        val latestIndex = hosts.index()
        val targetId = latestIndex.active
        val prevId = _activeHostId.value
        if (prevId != targetId) {
            pool.peek(prevId)?.suspendForHostSwitch()
        }
        pool.evict(targetId) { it.releasePooledRuntime() }
        archivedSessionsCache.invalidate(targetId)
        broadcastHostIndex(latestIndex)
        val nextVm = runtimeFor(targetId)
        _activeHostId.value = targetId
        nextVm.resumeAfterHostSwitch(latestIndex = latestIndex, triggerRefresh = false)
        restartForegroundWatchIfNeeded(immediate = false)
    }

    internal fun updateHostIdentity(hostId: String, shortLabel: String, alias: String) {
        broadcastHostIndex(hosts.updateIdentity(hostId, shortLabel, alias))
    }

    internal fun setHostLiveWatch(hostId: String, enabled: Boolean) {
        val updated = hosts.setLiveWatch(hostId, enabled)
        broadcastHostIndex(updated)
        if (enabled && hostId != _activeHostId.value) {
            synchronized(lastSecondaryPrewarmMs) { lastSecondaryPrewarmMs.remove(hostId) }
            restartForegroundWatchIfNeeded(immediate = true)
        }
    }

    internal fun updateHostSyncWindows(hostId: String, hotDays: Int, warmDays: Int) {
        broadcastHostIndex(hosts.updateSyncWindows(hostId, hotDays, warmDays))
        pool.peek(hostId)?.onHostSyncWindowsUpdated()
    }

    internal fun removeHost(hostId: String): Boolean {
        val wasActive = hostId == _activeHostId.value
        pool.evict(hostId) { it.releasePooledRuntime() }
        archivedSessionsCache.invalidate(hostId)
        synchronized(lastSecondaryPrewarmMs) { lastSecondaryPrewarmMs.remove(hostId) }
        val updated = hosts.remove(hostId)
        broadcastHostIndex(updated)
        if (wasActive) {
            val fallbackId = updated.active
            val nextVm = runtimeFor(fallbackId)
            _activeHostId.value = fallbackId
            nextVm.resumeAfterHostSwitch(latestIndex = updated, triggerRefresh = true)
        }
        restartForegroundWatchIfNeeded(immediate = false)
        return wasActive
    }

    internal fun syncActiveHostSummary(
        hostId: String,
        online: Boolean,
        rttMs: Long,
        runningCount: Int,
        pendingCount: Int,
        gatewayId: String = "",
    ) {
        val current = _hostIndex.value.hosts.firstOrNull { it.hostId == hostId } ?: return
        val vm = pool.peek(hostId)
        val gw = gatewayId.ifBlank {
            vm?.let { PocketHttp.knownGatewayId(it.store, PocketHttp.activeEndpoint(it.store)) }.orEmpty()
        }
        if (current.online == online &&
            (rttMs < 0L || current.lastRttMs == rttMs) &&
            current.runningCount == runningCount &&
            current.pendingCount == pendingCount &&
            (gw.isEmpty() || current.gatewayId == gw)
        ) return
        val updated = hosts.observeSummary(
            id = hostId,
            online = online,
            rttMs = rttMs,
            runningCount = runningCount,
            pendingCount = pendingCount,
            gatewayId = gw,
        )
        broadcastHostIndex(updated)
    }

    internal fun setAppForeground(foreground: Boolean) {
        appInForeground.set(foreground)
        val activeVm = activeRuntime()
        if (foreground) {
            activeVm.setAppForeground(true)
            activeVm.pendingInteractions.resume()
            activeVm.resumeStreamIfActive()
            activeVm.reloadPrewarmedDirectory()
            restartForegroundWatchIfNeeded(immediate = false)
        } else {
            foregroundWatchJob?.cancel()
            foregroundWatchJob = null
            activeVm.setAppForeground(false)
            activeVm.pendingInteractions.pause()
        }
    }

    private fun broadcastHostIndex(updated: HostIndex) {
        _hostIndex.value = updated
        for (vm in pool.snapshotValues()) {
            vm.syncHostIndexFromPool(updated)
        }
    }

    private fun restartForegroundWatchIfNeeded(immediate: Boolean) {
        if (!appInForeground.get()) return
        val hasWatchedSecondary = _hostIndex.value.hosts.any { it.hostId != _activeHostId.value && it.liveWatch }
        if (!hasWatchedSecondary) {
            foregroundWatchJob?.cancel()
            foregroundWatchJob = null
            return
        }
        if (foregroundWatchJob?.isActive == true && !immediate) return
        foregroundWatchJob?.cancel()
        foregroundWatchJob = viewModelScope.launch(Dispatchers.IO) {
            if (!immediate) delay(ForegroundWatchScheduler.STARTUP_GRACE_MS)
            while (isActive && appInForeground.get()) {
                val activeId = _activeHostId.value
                val idx = _hostIndex.value
                val activeVm = pool.peek(activeId)
                val intervalMs = (activeVm?.let { PocketLiveSync.secondaryIntervalSec(it.store) }
                    ?: LiveSyncPolicy.DEFAULT_SECONDARY_POLL_SEC) * 1_000L
                val nowMs = System.currentTimeMillis()
                val dueHosts = synchronized(lastSecondaryPrewarmMs) {
                    ForegroundWatchScheduler.hostsDueForPrewarm(idx, activeId, lastSecondaryPrewarmMs, nowMs, intervalMs)
                }
                for (entry in dueHosts) {
                    if (!isActive || !appInForeground.get() || _activeHostId.value == entry.hostId) break
                    synchronized(lastSecondaryPrewarmMs) { lastSecondaryPrewarmMs[entry.hostId] = System.currentTimeMillis() }
                    prewarmSecondaryHost(entry)
                }
                delay(ForegroundWatchScheduler.LOOP_TICK_MS)
            }
        }
    }

    private suspend fun prewarmSecondaryHost(entry: HostEntry) {
        try {
            val warmVm = pool.peek(entry.hostId)
            val summary = if (warmVm != null) {
                TaskNotifications.pollForLiveSync(
                    context = appContext,
                    store = warmVm.store,
                    lastKnownActiveCount = entry.runningCount,
                    stillActive = { appInForeground.get() && _activeHostId.value != entry.hostId },
                    pollFeed = false,
                )
            } else {
                PocketStore(appContext, entry.hostId).use { secStore ->
                    TaskNotifications.pollForLiveSync(
                        context = appContext,
                        store = secStore,
                        lastKnownActiveCount = entry.runningCount,
                        stillActive = { appInForeground.get() && _activeHostId.value != entry.hostId },
                        pollFeed = false,
                    )
                }
            }
            hosts.observeSummary(
                id = entry.hostId,
                online = !summary.networkError,
                rttMs = summary.rttMs,
                runningCount = summary.activeSessions,
                pendingCount = null,
            )
            withContext(Dispatchers.Main.immediate) {
                broadcastHostIndex(hosts.index())
            }
            if (summary.sessionsUpdated) {
                pool.peek(entry.hostId)?.reloadPrewarmedDirectory()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: Exception) {
            AppLogManager.log("multi_host", "prewarm_failed host=${entry.hostId}: ${err.javaClass.simpleName}")
        }
    }

    override fun onCleared() {
        foregroundWatchJob?.cancel()
        foregroundWatchJob = null
        archivedSessionsCache.clear()
        pool.clear { _, vm -> vm.releasePooledRuntime() }
        super.onCleared()
    }
}
