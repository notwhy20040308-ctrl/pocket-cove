package com.lumi.agentpocket

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID

internal fun WorkbenchDirectoryController.performRefreshWorkspaces() {
    val connGen = currentConnectionGeneration()
    scope.launch(Dispatchers.IO) {
        try {
            val res = PocketHttp.request(appContext, store, "GET", "/api/agents/workspaces", null)
            if (connGen != currentConnectionGeneration()) return@launch
            val arr = res.optJSONArray("workspaces") ?: return@launch
            val remote = buildList {
                for (i in 0 until arr.length()) {
                    val value = arr.optString(i).trim()
                    if (value.isNotEmpty()) add(value)
                }
            }
            if (remote.isNotEmpty()) {
                state.update { st ->
                    if (connGen != currentConnectionGeneration()) return@update st
                    val merged = (remote + st.availableWorkspaces).distinctBy { it.lowercase(Locale.ROOT) }
                    st.copy(availableWorkspaces = merged)
                }
            }
        } catch (_: Exception) {
        }
    }
}

internal fun WorkbenchDirectoryController.performChangeSessionProject(
    session: PocketModels.SessionItem,
    action: String,
    target: String?
) {
    val sid = session.id
    if (!state.value.projectEditingSupported || !writingProjects.add(sid)) return
    val generation = currentConnectionGeneration()
    val pendingKey = "project_choice:" + connectionScopeId() + ":" + sid
    val body = projectOperation(action, target, store.get(pendingKey, ""))
    store.put(pendingKey, body.toString())
    scope.launch {
        try {
            val receipt = withContext(Dispatchers.IO) {
                val key = URLEncoder.encode(sid, "UTF-8")
                PocketHttp.request(appContext, store, "PATCH", "/api/agents/sessions/$key/project", body)
            }
            if (generation != currentConnectionGeneration()) return@launch
            withContext(projectUpdates) {
                if (generation != currentConnectionGeneration()) return@withContext
                directoryEpoch.tryCommit(directoryEpoch.captureToken())
                if (!receipt.optBoolean("replayed")) applyProjectReceipt(session, receipt)
            }
            if (generation != currentConnectionGeneration()) return@launch
            store.put(pendingKey, "")
            refreshDirectory(includeTimeline = true)
            showToast(appContext.localizedString(R.string.dir_toast_project_updated))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (generation != currentConnectionGeneration()) return@launch
            handleProjectError(e)
        } finally {
            if (generation == currentConnectionGeneration()) writingProjects.remove(sid)
        }
    }
}

private fun WorkbenchDirectoryController.applyProjectReceipt(
    session: PocketModels.SessionItem,
    receipt: JSONObject
) {
    val sid = session.id
    val current = findSessionItem(sid) ?: session
    val updated = classificationReceipt(current.raw, receipt)
    val next = PocketModels.parseSession(updated, store)
    val rows = JSONArray()
    for (i in 0 until rawSessions.length()) {
        rawSessions.optJSONObject(i)?.takeUnless { it.optString("id") == sid }?.let(rows::put)
    }
    rows.put(updated)
    serverTimeline = moveProjectCounts(serverTimeline, current, next, receipt)
    scopedTimeline = moveProjectCounts(scopedTimeline, current, next, receipt)
    catalogue = moveProjectCounts(catalogue, current, next, receipt)
    serverTimeline?.let(store::saveTimeline)
    catalogue?.let { store.put("project_catalogue:" + connectionScopeId(), it.toString()) }
    store.put("etag_sessions", "")
    store.put("etag_timeline_v2", "")
    syncSessionsArray(rows)
    state.update { if (it.activeSession?.id == sid) it.copy(activeSession = next) else it }
}

private fun WorkbenchDirectoryController.handleProjectError(e: Exception) {
    if (e is PocketHttp.ApiError && e.status == 404) {
        if (e.code == "PROJECT_NOT_FOUND") refreshDirectory(includeTimeline = true)
        else if (e.code !in setOf("SESSION_NOT_FOUND", "UNKNOWN_SESSION")) {
            projectWritesUnavailable = true
            state.update { it.copy(projectEditingSupported = false) }
        }
    }
    showToast(e.message ?: appContext.localizedString(R.string.dir_err_project_update_failed))
}

// Pin choices remain available when the project catalogue is stale.
private fun WorkbenchDirectoryController.refreshPinsFromDirectory(remote: JSONArray) {
    val rows = mergeDirectoryPins(rawSessions, remote) ?: return
    store.put("etag_sessions", "")
    syncSessionsArray(rows)
}

internal fun WorkbenchDirectoryController.performRefreshChatPin() {
    val sid = state.value.activeSession?.id ?: return
    if (sid.startsWith("fixture:") || sid in state.value.pendingPins) return
    val sequence = pinReadSequence.incrementAndGet()
    val directoryRead = directoryEpoch.captureToken()
    val generation = currentConnectionGeneration()
    scope.launch {
        try {
            val facts = withContext(Dispatchers.IO) {
                val key = URLEncoder.encode(sid, "UTF-8")
                PocketHttp.request(appContext, store, "GET", "/api/agents/sessions/$key/pin", null)
            }
            if (facts.getString("sessionId") != sid) return@launch
            withContext(projectUpdates) {
                val active = state.value.activeSession?.takeIf { it.id == sid } ?: return@withContext
                if (sequence != pinReadSequence.get() || generation != currentConnectionGeneration()) return@withContext
                val patch = JSONObject().put("id", sid).put("pinned", facts.getBoolean("pinned"))
                    .put("pinnedAt", facts.get("pinnedAt")).put("pinSource", facts.getString("pinSource"))
                    .put("capabilities", JSONArray().apply { if (facts.getBoolean("canPin")) put("pin") })
                val merged = mergeDirectoryPins(JSONArray().put(active.raw), JSONArray().put(patch))
                    ?.getJSONObject(0) ?: active.raw
                if (directoryEpoch.tryCommit(directoryRead)) refreshPinsFromDirectory(JSONArray().put(merged))
                val observed = PocketModels.parseSession(merged, store)
                state.update {
                    if (it.activeSession?.id == sid && generation == currentConnectionGeneration()) {
                        it.copy(activePinRow = observed)
                    } else it
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Offline and older gateways keep the last confirmed directory projection.
        }
    }
}

internal fun WorkbenchDirectoryController.performSetSessionPin(sid: String, pinned: Boolean) {
    val session = state.value.pinRow(sid) ?: findSessionItem(sid) ?: return
    if (!session.canSetPin || sid in state.value.pendingPins || session.raw.optBoolean("pinned") == pinned) return
    val generation = currentConnectionGeneration()
    pinReadSequence.incrementAndGet()
    val pendingKey = "pin_operation:" + connectionScopeId() + ":" + sid
    val prior = runCatching { JSONObject(store.get(pendingKey, "")) }.getOrNull()
    val body = prior?.takeIf { it.optBoolean("pinned") == pinned } ?: JSONObject()
        .put("pinned", pinned).put("operationId", UUID.randomUUID().toString())
    store.put(pendingKey, body.toString())
    val optimistic = withPin(session, pinned, if (pinned) PocketModels.nowIsoUtc() else null)
    state.update { it.copy(pendingPins = it.pendingPins + (sid to optimistic)) }
    scope.launch {
        var replayed = false
        try {
            val receipt = withContext(Dispatchers.IO) {
                val key = URLEncoder.encode(sid, "UTF-8")
                PocketHttp.request(appContext, store, "PATCH", "/api/agents/sessions/$key/pin", body)
            }
            withContext(projectUpdates) {
                if (generation != currentConnectionGeneration() || sid !in state.value.pendingPins) return@withContext
                replayed = receipt.optBoolean("replayed")
                if (replayed) {
                    store.put(pendingKey, "")
                    return@withContext
                }
                val base = state.value.pinRow(sid) ?: session
                val updated = PocketModels.parseSession(confirmedSessionPin(base.raw, receipt), store)
                directoryEpoch.tryCommit(directoryEpoch.captureToken())
                val rows = JSONArray()
                for (i in 0 until rawSessions.length()) {
                    rawSessions.optJSONObject(i)?.takeUnless { it.optString("id") == sid }?.let(rows::put)
                }
                rows.put(updated.raw)
                store.put("etag_sessions", "")
                syncSessionsArray(rows)
                state.update { if (it.activeSession?.id == sid) it.copy(activePinRow = updated) else it }
                store.put(pendingKey, "")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (generation == currentConnectionGeneration()) {
                showToast(e.message ?: appContext.localizedString(R.string.dir_err_pin_update_failed))
            }
        } finally {
            if (generation == currentConnectionGeneration()) {
                state.update { it.copy(pendingPins = it.pendingPins - sid) }
                if (replayed && state.value.activeSession?.id == sid) performRefreshChatPin()
                refreshDirectory(includeTimeline = true)
            }
        }
    }
}

private fun WorkbenchDirectoryController.withPin(
    session: PocketModels.SessionItem,
    pinned: Boolean,
    at: String?
): PocketModels.SessionItem = PocketModels.parseSession(
    JSONObject(session.raw.toString())
        .put("pinned", pinned)
        .put("pinnedAt", at ?: JSONObject.NULL)
        .put("pinSource", "mobile"),
    store
)

internal fun WorkbenchDirectoryController.performArchiveSession(session: PocketModels.SessionItem) {
    val sid = session.id
    if (sid in state.value.archivingSessionIds) return
    val generation = currentConnectionGeneration()
    state.update { it.copy(archivingSessionIds = it.archivingSessionIds + sid) }
    scope.launch(Dispatchers.IO) {
        try {
            val encoded = URLEncoder.encode(sid, "UTF-8")
            val payload = JSONObject().put("operationId", UUID.randomUUID().toString())
            val receipt = PocketHttp.request(appContext, store, "POST", "/api/agents/sessions/$encoded/archive", payload)
            check(receipt.optBoolean("archived")) { appContext.localizedString(R.string.dir_err_archive_unconfirmed) }
            onArchivedSessionsMutated()
            if (generation != currentConnectionGeneration()) return@launch
            withContext(projectUpdates) {
                if (generation != currentConnectionGeneration()) return@withContext
                directoryEpoch.tryCommit(directoryEpoch.captureToken())
                pinReadSequence.incrementAndGet()
                val rows = JSONArray()
                for (i in 0 until rawSessions.length()) {
                    rawSessions.optJSONObject(i)?.takeUnless { it.optString("id") == sid }?.let(rows::put)
                }
                store.put("etag_sessions", "")
                syncSessionsArray(rows)
                state.update {
                    val nextPlatformMap = it.platformSessionsByAgent.mapValues { (_, list) ->
                        list.filterNot { row -> row.id == sid }
                    }
                    it.copy(
                        platformSessionsByAgent = nextPlatformMap,
                        pendingPins = it.pendingPins - sid,
                        activePinRow = it.activePinRow?.takeUnless { row -> row.id == sid }
                    )
                }
            }
            if (generation != currentConnectionGeneration()) return@launch
            val closingActive = state.value.activeSession?.id == sid
            state.update { st ->
                st.copy(archivingSessionIds = st.archivingSessionIds - sid)
            }
            if (closingActive) {
                withContext(Dispatchers.Main) { onCloseChat() }
            }
            refreshDirectory(includeTimeline = true)
            showToast(appContext.localizedString(R.string.dir_toast_archived, session.displayTitle))
        } catch (e: Exception) {
            if (generation != currentConnectionGeneration()) return@launch
            state.update { it.copy(archivingSessionIds = it.archivingSessionIds - sid) }
            showToast(
                appContext.localizedString(
                    R.string.dir_toast_archive_failed,
                    e.message ?: appContext.localizedString(R.string.dir_err_check_gateway)
                )
            )
        }
    }
}

internal fun shouldExpandColdHistoryAfterRestore(
    restoredTimestampMs: Long,
    warmWindowDays: Int,
    nowMs: Long = System.currentTimeMillis(),
): Boolean {
    if (restoredTimestampMs <= 0L) return true
    val warmDays = warmWindowDays.coerceIn(1, 365)
    val hourBucketMs = (nowMs / 3_600_000L) * 3_600_000L
    val warmAfterMs = (hourBucketMs - warmDays * 86_400_000L).coerceAtLeast(1L)
    return restoredTimestampMs < warmAfterMs
}

internal fun WorkbenchDirectoryController.performRefreshDirectoryAfterRestore(
    restoredTimestampMs: Long = 0L,
) {
    val warmDays = PairedHostRegistry(appContext).index().hosts
        .firstOrNull { it.hostId == store.hostId }?.warmWindowDays
        ?: HostEntry.DEFAULT_WARM_WINDOW_DAYS
    if (shouldExpandColdHistoryAfterRestore(restoredTimestampMs, warmDays)) {
        coldHistoryExpanded = true
    }
    store.put("etag_sessions", "")
    store.put("etag_timeline_v2", "")
    refreshDirectory(includeTimeline = true)
}

internal fun WorkbenchDirectoryController.performUnarchiveSession(
    sessionId: String,
    displayTitle: String = "",
    timestampMs: Long = 0L,
    onResult: (Result<Unit>) -> Unit = {},
) {
    val generation = currentConnectionGeneration()
    scope.launch(Dispatchers.IO) {
        try {
            val path = MobileWireRoutes.sessionUnarchivePath(sessionId)
            val payload = JSONObject().put("operationId", UUID.randomUUID().toString())
            val receipt = PocketHttp.request(appContext, store, "POST", path, payload)
            check(receipt.optBoolean("ok", true) && !receipt.optBoolean("archived", true)) {
                appContext.localizedString(R.string.dir_err_unarchive_unconfirmed)
            }
            onArchivedSessionsMutated()
            if (generation != currentConnectionGeneration()) return@launch
            performRefreshDirectoryAfterRestore(timestampMs)
            withContext(Dispatchers.Main) {
                if (displayTitle.isNotBlank()) {
                    showToast(appContext.localizedString(R.string.dir_toast_unarchived, displayTitle))
                }
                onResult(Result.success(Unit))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (generation != currentConnectionGeneration()) return@launch
            withContext(Dispatchers.Main) {
                showToast(
                    appContext.localizedString(
                        R.string.dir_toast_unarchive_failed,
                        e.message ?: appContext.localizedString(R.string.dir_err_check_gateway),
                    ),
                )
                onResult(Result.failure(e))
            }
        }
    }
}

internal fun WorkbenchDirectoryController.performRenameActiveSession(alias: String) {
    val cur = state.value.activeSession ?: return
    if (WorkbenchFixtures.isOfflineDemoSessionId(cur.id)) {
        val clean = alias.trim()
        val updatedRaw = JSONObject(cur.raw?.toString() ?: "{}").apply {
            put("id", cur.id)
            if (clean.isNotEmpty()) put("displayTitle", clean)
        }
        val updatedActive = PocketModels.parseSession(updatedRaw, null)
        state.update { st ->
            st.copy(
                activeSession = updatedActive,
                sessions = st.sessions.map { if (it.id == cur.id) updatedActive else it }
            )
        }
        return
    }
    store.put("alias:${cur.id}", alias.trim())
    val updatedList = parseSessions(rawSessions)
    val updatedActive = updatedList.firstOrNull { it.id == cur.id } ?: cur
    state.update { it.copy(sessions = updatedList, activeSession = updatedActive) }
    showToast(appContext.localizedString(if (alias.isBlank()) R.string.dir_toast_name_restored else R.string.dir_toast_nickname_saved))
}

internal fun AgentPocketUiState.pinRow(id: String) =
    sessions.firstOrNull { it.id == id && it.raw?.has("pinned") == true }
        ?: activePinRow?.takeIf { it.id == id }
        ?: activeSession?.takeIf { it.id == id }
        ?: sessions.firstOrNull { it.id == id }

internal fun confirmedSessionPin(cached: JSONObject?, receipt: JSONObject): JSONObject =
    JSONObject(cached?.toString() ?: "{}")
        .put("id", receipt.getString("sessionId"))
        .put("pinned", receipt.getBoolean("pinned"))
        .put("pinnedAt", receipt.get("pinnedAt"))
        .put("pinSource", receipt.getString("pinSource"))

internal fun mergeDirectoryPins(cached: JSONArray, remote: JSONArray): JSONArray? {
    val current = (0 until cached.length()).mapNotNull(cached::optJSONObject)
        .associateBy { it.optString("id") }.toMutableMap()
    val pinFields = listOf("pinned", "pinnedAt", "pinSource")
    var changed = false

    // The session response is a limited page. Only rows returned by the server carry new pin facts.
    for (i in 0 until remote.length()) {
        val row = remote.optJSONObject(i) ?: continue
        val id = row.optString("id")
        if (id.isBlank()) continue
        val old = current[id]
        if (old == null) {
            if (row.optBoolean("pinned")) {
                current[id] = row
                changed = true
            }
            continue
        }

        val cachedCaps = PocketModels.sessionCapabilities(old)
        val canPin = row.optJSONArray("capabilities")?.let { caps ->
            (0 until caps.length()).any { caps.optString(it) == "pin" }
        }
        val capabilityChanged = canPin != null && canPin != ("pin" in cachedCaps)
        val fieldsChanged = pinFields.any { row.has(it) && old.opt(it) != row.opt(it) }
        if (capabilityChanged || fieldsChanged) {
            current[id] = JSONObject(old.toString()).apply {
                for (key in pinFields) if (row.has(key)) put(key, row.get(key))
                if (capabilityChanged) {
                    if (canPin == true) cachedCaps.add("pin") else cachedCaps.remove("pin")
                    put("capabilities", JSONArray(cachedCaps))
                }
            }
            changed = true
        }
    }
    return if (changed) JSONArray(current.values.toList()) else null
}
