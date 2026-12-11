package com.lumi.agentpocket

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.URLEncoder

internal const val ACCOUNT_REFRESH_INTERVAL_MS = 45_000L

internal suspend fun WorkbenchDirectoryController.fetchDirectoryAccountBatch(): Map<String, WorkbenchModels.AccountQuotaOverview>? {
    return try {
        val response = PocketHttp.request(appContext, store, "GET", "/api/timeline?view=account&accountRef=all", null)
        currentCoroutineContext().ensureActive()
        val accountsObj = response.optJSONObject("accounts")
        if (accountsObj != null) {
            val map = LinkedHashMap<String, WorkbenchModels.AccountQuotaOverview>()
            val keys = accountsObj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val obj = accountsObj.optJSONObject(key) ?: continue
                val parsed = WorkbenchModels.parseAccountQuota(obj)
                if (parsed.accountRef.isNotBlank()) map[parsed.accountRef] = parsed
            }
            map
        } else null
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

internal suspend fun WorkbenchDirectoryController.refreshDirectoryAccounts(
    sessions: List<PocketModels.SessionItem>,
    force: Boolean,
    readBatch: suspend () -> Map<String, WorkbenchModels.AccountQuotaOverview>?
) {
    val defaultRefs = listOf("codex:local", "antigravity:local") +
        PocketExtensionRegistry.defaultExtensionAccountRefs()
    val descriptorRefs = state.value.platformDescriptors.values.mapNotNull { it.accountRef?.takeIf(String::isNotBlank) }
    val refs = (sessions.mapNotNull { session ->
        session.accountRef?.takeIf { it.isNotBlank() && SessionCapabilities.supportsAccountQuota(session.capabilities) }
    } + descriptorRefs + defaultRefs).distinct().take(16)
    val current = state.value.directoryAccounts
    val generation = accountConnectionGeneration
    val connGen = currentConnectionGeneration()
    val now = android.os.SystemClock.elapsedRealtime()
    if (!force && lastDirectoryAccountsMs > 0L && now - lastDirectoryAccountsMs < ACCOUNT_REFRESH_INTERVAL_MS && current.keys.containsAll(refs)) return
    val batchParsed = readBatch()
    currentCoroutineContext().ensureActive()

    var anyLiveSuccess = !batchParsed.isNullOrEmpty()
    val incoming = if (!batchParsed.isNullOrEmpty()) batchParsed else {
        coroutineScope {
            refs.map { ref ->
                async {
                    try {
                        val encoded = URLEncoder.encode(ref, "UTF-8")
                        val response = PocketHttp.request(appContext, store, "GET", "/api/timeline?view=account&accountRef=$encoded", null)
                        ensureActive()
                        WorkbenchModels.parseAccountQuota(response).takeIf { it.accountRef == ref }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
            }.awaitAll().filterNotNull().associateBy { it.accountRef }
        }.also { if (it.isNotEmpty()) anyLiveSuccess = true }
    }
    if (generation != accountConnectionGeneration || connGen != currentConnectionGeneration()) return
    val nowWallMs = System.currentTimeMillis()
    val fullSuccess = !batchParsed.isNullOrEmpty() || (incoming.isNotEmpty() && refs.all { it in incoming })
    if (fullSuccess) {
        lastDirectoryAccountsMs = now
    }
    state.update { st ->
        if (generation != accountConnectionGeneration || connGen != currentConnectionGeneration()) return@update st
        val merged = AccountQuotaCache.mergeDirectoryAccounts(
            current = st.directoryAccounts,
            incoming = incoming,
            nowMs = nowWallMs,
        )
        val activeRef = st.activeSession?.accountRef?.takeIf { it.isNotBlank() }
            ?: if (st.activeSession?.agent == "codex") "codex:local" else null
        val nextActiveQuota = when {
            activeRef != null && activeRef in merged -> merged[activeRef]
            st.activeSession?.agent == "codex" -> merged["codex:local"]
            else -> st.accountQuota
        }
        st.copy(directoryAccounts = merged, accountQuota = nextActiveQuota)
    }
    if (anyLiveSuccess) {
        persistAccountQuotaUpdates(incoming, nowWallMs)
    } else {
        pruneExpiredAccountQuotaCache(nowWallMs)
    }
}

internal fun WorkbenchDirectoryController.performFetchCandidateStatusIfCapable(
    targetSession: PocketModels.SessionItem? = null
) {
    val session = targetSession ?: state.value.activeSession ?: return
    val sid = session.id
    if (sid.startsWith("fixture:")) return
    val connGen = currentConnectionGeneration()
    val descriptor = state.value.platformDescriptors[session.agent]
    val acctRef = session.accountRef?.takeIf(String::isNotBlank) ?: descriptor?.accountRef.orEmpty()
    if (acctRef.isNotEmpty()) {
        val generation = accountConnectionGeneration
        state.value.directoryAccounts[acctRef]?.let { cached ->
            state.update { if (it.activeSession?.id == sid && it.accountQuota == null) it.copy(accountQuota = cached) else it }
        }
        scope.launch(Dispatchers.IO) {
            val encAcct = URLEncoder.encode(acctRef, "UTF-8")
            val codex = acctRef == "codex:local"
            for (attempt in 0 until (if (codex) 2 else 1)) {
                val parsed = try {
                    WorkbenchModels.parseAccountQuota(
                        PocketHttp.request(appContext, store, "GET", "/api/timeline?view=account&accountRef=$encAcct", null)
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    null
                }
                val nowWallMs = System.currentTimeMillis()
                state.update { st ->
                    if (generation != accountConnectionGeneration || connGen != currentConnectionGeneration()) return@update st
                    if (codex) return@update withCodexQuota(st, sid, parsed)
                    if (parsed == null) return@update st
                    applyLiveAccountQuota(st, sid, parsed, nowWallMs)
                }
                if (parsed != null && generation == accountConnectionGeneration && connGen == currentConnectionGeneration()) {
                    val persistRef = parsed.accountRef.ifBlank { acctRef }
                    if (persistRef.isNotBlank()) {
                        persistAccountQuotaUpdates(mapOf(persistRef to parsed.copy(accountRef = persistRef)), nowWallMs)
                    }
                }
                if (!codex || shouldStopCodexQuotaRetry(parsed, attempt)) break
                delay(4500)
                if (generation != accountConnectionGeneration || connGen != currentConnectionGeneration() || state.value.activeSession?.id != sid) break
            }
        }
    }
    val shouldFetchContext = SessionCapabilities.supportsSessionContext(session.capabilities) ||
        descriptor?.capabilities?.contains("supportsTelemetry") == true
    if (shouldFetchContext) {
        scope.launch(Dispatchers.IO) {
            try {
                val encSid = URLEncoder.encode(sid, "UTF-8")
                val prevRev = state.value.sessionContext
                    ?.takeIf { state.value.activeSession?.id == sid }
                    ?.telemetryRevision
                    ?.takeIf { it.isNotBlank() }
                val revParam = prevRev?.let { "&ifNoneMatch=${URLEncoder.encode(it, "UTF-8")}" }.orEmpty()
                val res = try {
                    PocketHttp.requestConditional(appContext, store, "/api/timeline?view=context&sessionId=$encSid$revParam", prevRev)
                } catch (_: Exception) {
                    PocketHttp.requestConditional(appContext, store, "/api/agents/sessions/$encSid/context", prevRev)
                } ?: return@launch
                if (connGen != currentConnectionGeneration()) return@launch
                if (res.optBoolean("notModified", false)) return@launch
                val parsed = WorkbenchModels.parseSessionContext(res)
                val hasRealPayload = parsed.status != WorkbenchModels.ObservationStatus.UNAVAILABLE ||
                    parsed.inputTokens != null ||
                    parsed.reportedUsedPercent != null ||
                    parsed.calls != null ||
                    parsed.modelLabel != null
                if (hasRealPayload) {
                    state.update {
                        if (connGen == currentConnectionGeneration() && it.activeSession?.id == sid) {
                            val nextTelemetry = it.sessionTelemetry
                                ?.takeIf { t -> t.sessionId == sid }
                                ?.let { t ->
                                    val freshest = selectFreshestSessionContext(t.overview, parsed) ?: parsed
                                    if (freshest !== t.overview) t.copy(overview = freshest, alerts = freshest.alerts) else t
                                }
                                ?: it.sessionTelemetry
                            it.copy(
                                sessionContext = selectFreshestSessionContext(it.sessionContext, parsed) ?: parsed,
                                sessionTelemetry = nextTelemetry
                            )
                        } else it
                    }
                }
            } catch (_: Exception) {
            }
        }
    }
}

internal fun WorkbenchDirectoryController.parseSharedChanges(tl: JSONObject?): List<WorkbenchModels.SharedChangeItem> {
    val arr = tl?.optJSONArray("sharedChanges") ?: tl?.optJSONArray("shared_changes") ?: return emptyList()
    val out = mutableListOf<WorkbenchModels.SharedChangeItem>()
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val res = o.optJSONObject("resource")
        val owner = res?.takeIf { it.has("projectId") } ?: o
        val projId = if (owner.isNull("projectId")) "" else owner.optString("projectId")
        val resKey = res?.optString("key", "") ?: o.optString("resourceKey", "")
        out.add(
            WorkbenchModels.SharedChangeItem(
                id = o.optString("id", "chg-$i"),
                projectId = projId,
                resourceKey = resKey,
                revision = o.optInt("resourceRevision", o.optInt("revision", 1)),
                state = o.optString("state", "effective"),
                facts = o.optString("facts", o.optString("summary", "")),
                createdAt = o.optString("createdAt", "")
            )
        )
    }
    return out
}

internal fun WorkbenchDirectoryController.parsePlatformSchedules(tl: JSONObject?): List<WorkbenchModels.PlatformScheduleItem> {
    val arr = tl?.optJSONArray("platformSchedules") ?: tl?.optJSONArray("schedules") ?: return emptyList()
    val out = mutableListOf<WorkbenchModels.PlatformScheduleItem>()
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val nextRun = if (o.has("nextRunAt") && !o.isNull("nextRunAt")) o.optLong("nextRunAt", 0L).takeIf { it > 0L } else null
        out.add(
            WorkbenchModels.PlatformScheduleItem(
                id = o.optString("id", "sched-$i"),
                platform = o.optString("platform", o.optString("agent", "codex")),
                kind = o.optString("kind", "schedule"),
                title = o.optString("title", appContext.localizedString(R.string.dir_default_platform_schedule)),
                scheduleExpr = o.optString("scheduleExpr", o.optString("cron", "")),
                nextRunAtSec = nextRun,
                status = o.optString("status", "active"),
                editable = o.optBoolean("editable", false)
            )
        )
    }
    return out
}
