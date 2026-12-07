package com.lumi.agentpocket

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val LocalSessionRoundUsage = staticCompositionLocalOf<SessionRoundUsageQueries?> { null }

internal val mainRoundAgent = RoundAgent(MAIN_ROUND_AGENT, "main", "")

internal data class RoundUsageFeed(
    val content: RoundUsagePage? = null,
    val updatedAt: Long? = null,
    val status: RoundPageStatus? = null,
    val loading: Boolean = false
)

internal data class RoundUsageReading(
    val session: RoundSessionKey,
    val inRounds: Boolean,
    val agent: RoundAgent,
    val agents: RoundUsageFeed = RoundUsageFeed(),
    val rounds: RoundUsageFeed = RoundUsageFeed()
)

internal class SessionRoundUsageQueries(
    private val disk: SessionRoundUsageStore,
    private val scope: CoroutineScope,
    private val gatewayScope: () -> String,
    readRemote: (RoundPageKey, String?, String?) -> RoundUsageResponse?
) {
    constructor(
        context: Context,
        store: PocketStore,
        scope: CoroutineScope,
        gatewayScope: () -> String
    ) : this(SessionRoundUsageStore(context), scope, gatewayScope, { key, before, etag ->
        val sid = key.session.sessionId
        if (WorkbenchFixtures.isOfflineDemoSessionId(sid)) {
            WorkbenchFixtures.offlineDemoRoundUsage(sid, key.part, key.agent, context)
        } else {
            val path = roundUsagePath(sid, key.part, key.agent, before)
            val response = PocketHttp.requestWithEtag(context, store, path, etag)
            if (response.notModified || response.body?.optBoolean("notModified") == true) null
            else parseRoundUsageResponse(response.body, sid, key.agent, key.part, response.etag)
        }
    })

    private val paging = RoundUsagePaging(readRemote)
    private val mutableReading = MutableStateFlow<RoundUsageReading?>(null)
    val reading = mutableReading.asStateFlow()
    private val entries = mutableMapOf<RoundPageKey, Entry>()
    private var openSessionId: String? = null

    private class Entry {
        var job: Job? = null
        var snapshot: RoundUsageSnapshot? = null
        var feed = RoundUsageFeed()
    }

    fun open(sessionId: String) {
        openSessionId = sessionId
        val key = RoundSessionKey(gatewayScope(), sessionId)
        if (reading.value?.session != key) {
            reset()
            mutableReading.value = RoundUsageReading(key, disk.roundsSelected(key), disk.selectedAgent(key) ?: mainRoundAgent)
        }
        refresh()
    }

    fun close(sessionId: String) {
        if (openSessionId == sessionId) openSessionId = null
    }

    fun connectionChanged() {
        reset()
        openSessionId?.let(::open)
    }

    private fun reset() {
        entries.values.forEach { it.job?.cancel() }
        entries.clear()
        mutableReading.value = null
    }

    fun selectView(rounds: Boolean) {
        val state = reading.value ?: return
        if (!current(state.session) || state.inRounds == rounds) return
        if (!WorkbenchFixtures.isOfflineDemoSessionId(state.session.sessionId)) {
            disk.selectView(state.session, rounds)
        }
        mutableReading.value = state.copy(inRounds = rounds)
        refresh()
    }

    fun selectAgent(agent: RoundAgent) {
        val state = reading.value ?: return
        if (!current(state.session) || state.agent.agentId == agent.agentId) return
        if (!WorkbenchFixtures.isOfflineDemoSessionId(state.session.sessionId)) {
            disk.selectAgent(state.session, agent)
        }
        val key = RoundPageKey(state.session, RoundUsagePart.Rounds, agent.agentId)
        mutableReading.value = state.copy(agent = agent, rounds = entries[key]?.feed ?: RoundUsageFeed(loading = true))
        load(key)
    }

    fun refresh() {
        val state = reading.value?.takeIf { it.inRounds } ?: return
        if (openSessionId != state.session.sessionId) return
        if (!current(state.session)) {
            open(state.session.sessionId)
            return
        }
        load(pageKey(state, RoundUsagePart.Rounds))
        load(pageKey(state, RoundUsagePart.Agents))
    }

    fun loadMore(part: RoundUsagePart) {
        val state = reading.value ?: return
        if (current(state.session)) load(pageKey(state, part), more = true)
    }

    fun position(key: RoundPageKey) = disk.position(key)

    fun savePosition(key: RoundPageKey, position: RoundReadingPosition) {
        if (reading.value?.session == key.session && entries.containsKey(key)) disk.writePosition(key, position)
    }

    private fun pageKey(state: RoundUsageReading, part: RoundUsagePart) =
        RoundPageKey(state.session, part, if (part == RoundUsagePart.Rounds) state.agent.agentId else MAIN_ROUND_AGENT)

    private fun current(session: RoundSessionKey) = reading.value?.session == session && session.gateway == gatewayScope()

    private fun load(key: RoundPageKey, more: Boolean = false) {
        val entry = entries.getOrPut(key) { Entry() }
        if (entry.job?.isActive == true) return
        entry.feed = entry.feed.copy(loading = true)
        publish(key, entry)
        entry.job = scope.launch {
            try {
                val isOfflineDemo = WorkbenchFixtures.isOfflineDemoSessionId(key.session.sessionId)
                if (entry.snapshot == null && !isOfflineDemo) {
                    withContext(Dispatchers.IO) { disk.read(key) }?.let {
                        if (!current(key.session)) return@launch
                        entry.snapshot = it
                        entry.feed = it.feed(loading = true)
                        publish(key, entry)
                    }
                }
                val saved = entry.snapshot
                val anchor = if (isOfflineDemo) null else disk.position(key).rowKey
                withContext(Dispatchers.IO) {
                    val result = if (more && saved != null && saved.next != null) paging.append(key, saved, anchor)
                    else paging.reload(key, saved, anchor)
                    // A response from a newly discovered gateway must never be written under the old identity.
                    if (key.session.gateway == gatewayScope()) result else null
                }?.let { outcome ->
                    if (!current(key.session)) return@launch
                    if (outcome.snapshot != null) {
                        entry.snapshot = outcome.snapshot
                        entry.feed = outcome.snapshot.feed()
                        if (!isOfflineDemo && outcome.snapshot != saved) {
                            withContext(Dispatchers.IO) { disk.write(key, outcome.snapshot) }
                        }
                    } else {
                        val transient = outcome.transient
                        entry.feed = if (saved != null) saved.feed().copy(status = outcome.status)
                        else RoundUsageFeed(content = transient?.copy(next = null), status = outcome.status)
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: PocketHttp.ApiError) {
                if (!current(key.session)) return@launch
                if (error.status == 401 || error.code == "SESSION_NOT_FOUND") {
                    revokeSession(key, entry)
                } else if (error.status == 403) {
                    withContext(Dispatchers.IO) { disk.remove(key) }
                    entry.snapshot = null
                    entry.feed = RoundUsageFeed(status = RoundPageStatus.Unavailable)
                    if (key.part == RoundUsagePart.Rounds && key.agent != MAIN_ROUND_AGENT &&
                        reading.value?.agent?.agentId == key.agent) selectAgent(mainRoundAgent)
                } else {
                    entry.feed = entry.feed.copy(status = if (error.status in setOf(400, 404))
                        RoundPageStatus.Unsupported else RoundPageStatus.Unavailable)
                }
            } catch (_: Exception) {
                entry.feed = entry.feed.copy(status = RoundPageStatus.Unavailable)
            } finally {
                entry.feed = entry.feed.copy(loading = false)
                publish(key, entry)
            }
            if (openSessionId == key.session.sessionId && reading.value?.session == key.session && !current(key.session)) {
                open(key.session.sessionId)
            }
        }
    }

    private suspend fun revokeSession(key: RoundPageKey, currentEntry: Entry) {
        entries.filterKeys { it.session == key.session }.forEach { (page, entry) ->
            if (entry !== currentEntry) entry.job?.cancel()
            entry.snapshot = null
            entry.feed = RoundUsageFeed(status = RoundPageStatus.Unavailable)
            publish(page, entry)
        }
        val state = reading.value?.takeIf { it.session == key.session }
        if (state != null) mutableReading.value = state.copy(
            agent = mainRoundAgent, rounds = RoundUsageFeed(status = RoundPageStatus.Unavailable)
        )
        withContext(Dispatchers.IO) { disk.removeSession(key.session) }
    }

    private fun publish(key: RoundPageKey, entry: Entry) {
        val state = reading.value ?: return
        if (!current(key.session) || entries[key] !== entry) return
        mutableReading.value = when (key.part) {
            RoundUsagePart.Agents -> state.copy(agents = entry.feed)
            RoundUsagePart.Rounds -> if (state.agent.agentId == key.agent) state.copy(rounds = entry.feed) else state
        }
    }

    private fun RoundUsageSnapshot.feed(loading: Boolean = false) =
        RoundUsageFeed(content(), updatedAt, RoundPageStatus.Ready, loading)
}
