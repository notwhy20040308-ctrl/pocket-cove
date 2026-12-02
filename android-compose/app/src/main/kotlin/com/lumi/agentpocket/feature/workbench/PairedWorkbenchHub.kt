package com.lumi.agentpocket

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject

internal enum class HubPhase { Checking, Disabled, Enabling, Ready, Unavailable, Upgrade }

internal data class HubAvailability(
    val gatewayId: String = "",
    val mode: String = "",
    val phase: HubPhase = HubPhase.Checking,
    val hidden: Boolean = false,
    val cached: Boolean = false
) {
    val description get() = when (phase) {
        HubPhase.Checking -> R.string.hub_check_status
        HubPhase.Disabled -> R.string.hub_enable_status
        HubPhase.Enabling -> R.string.hub_enabling_status
        HubPhase.Ready -> if (hidden) R.string.hub_hidden_status else R.string.hub_ready_status
        HubPhase.Unavailable -> if (cached) R.string.hub_cached_status else R.string.hub_retry_status
        HubPhase.Upgrade -> R.string.hub_upgrade_status
    }
    val checked get() = phase == HubPhase.Ready && !hidden
    val visible get() = checked || (phase == HubPhase.Unavailable && cached && !hidden)
    val busy get() = phase == HubPhase.Checking || phase == HubPhase.Enabling
}

internal class WorkbenchTarget(val gatewayId: String, val mode: String, @Volatile var endpoint: PocketHttp.Endpoint) {
    val cacheOwner = "$gatewayId:$mode"
    val defaultProject = if (mode == "local") "local" else "agent-pocket"
}

internal fun parseHubStatus(body: JSONObject): HubAvailability {
    val id = PocketHttp.cleanGatewayId(body.optString("gatewayId"))
    val mode = body.optString("mode")
    require(body.optBoolean("ok") && id.isNotEmpty() && mode in setOf("local", "external"))
    val phase = when (body.getString("status")) {
        "ready" -> HubPhase.Ready
        "disabled" -> HubPhase.Disabled
        "unavailable" -> HubPhase.Unavailable
        else -> error("Unknown workbench status")
    }
    require(body.get("enabled") == (phase == HubPhase.Ready))
    return HubAvailability(id, mode, phase)
}

internal fun confirmHubOnEndpoint(
    expectedId: String,
    enable: Boolean,
    inspect: () -> HubAvailability,
    activate: (HubAvailability) -> HubAvailability
): HubAvailability? {
    val first = inspect()
    if (expectedId.isNotEmpty() && first.gatewayId != expectedId) return null
    if (!enable || first.phase != HubPhase.Disabled) return first
    fun HubAvailability.sameLedger() = gatewayId == first.gatewayId && mode == first.mode
    val receipt = activate(first)
    if (!receipt.sameLedger()) return null
    if (receipt.phase != HubPhase.Ready) return receipt.copy(phase = HubPhase.Unavailable)
    val confirmed = inspect().takeIf { it.sameLedger() } ?: return null
    return if (confirmed.phase == HubPhase.Ready) confirmed else confirmed.copy(phase = HubPhase.Unavailable)
}

/** Owns one ledger, its network route and its queued work for the lifetime of a verified pairing. */
internal class PairedWorkbenchHub(
    private val context: Context,
    private val store: PocketStore,
    private val scope: CoroutineScope,
    private val appState: MutableStateFlow<AgentPocketUiState>,
    private val toast: (String) -> Unit
) {
    private val statusState = MutableStateFlow(HubAvailability())
    val status = statusState.asStateFlow()
    private var epoch = 0L
    private var probe: Job? = null
    private var sessionScope: CoroutineScope? = null
    private var target: WorkbenchTarget? = null
    private var controller: BacklogController? = null
    val activeBacklog: BacklogController? get() = synchronized(this) {
        controller.takeIf { statusState.value.checked && !appState.value.offlineDemoMode }
    }

    @Synchronized fun reset() {
        epoch++
        probe?.cancel()
        probe = null
        detachLedger()
        statusState.value = HubAvailability()
    }

    private fun detachLedger() {
        target = null
        sessionScope?.cancel()
        sessionScope = null
        controller = null
        if (!appState.value.offlineDemoMode) appState.update { it.copy(projectHub = BacklogModels.ProjectHubState()) }
    }

    @Synchronized fun refresh() {
        if (appState.value.offlineDemoMode || probe?.isActive == true) return
        launchProbe(false)
    }

    @Synchronized fun toggle(show: Boolean) {
        if (appState.value.offlineDemoMode) return
        val now = statusState.value
        if (!show && now.checked) {
            store.put("hub_hidden:${now.gatewayId}", "1")
            detachLedger()
            statusState.value = now.copy(hidden = true)
        } else if (show && !now.busy) {
            probe?.cancel()
            launchProbe(true)
        }
    }

    private data class Observation(val endpoint: PocketHttp.Endpoint, val status: HubAvailability)

    private fun inspect(ep: PocketHttp.Endpoint): HubAvailability {
        try {
            return parseHubStatus(PocketHttp.requestOnce(context, store, ep, "/api/workbench/hub", "GET", null))
        } catch (e: PocketHttp.ApiError) {
            if (e.status != 404) throw e
        }
        val health = PocketHttp.requestOnce(context, store, ep, "/api/health?readonly=1", "GET", null)
        val id = PocketHttp.cleanGatewayId(health.optString("gatewayId"))
        require(id.isNotEmpty() && health.optString("app") == "agent-pocket-gateway")
        if (health.optJSONObject("capabilities")?.optBoolean("apm") != true) return HubAvailability(id, phase = HubPhase.Upgrade)
        // Existing external APM gateways can still be used with their original authenticated routes.
        val listed = PocketHttp.workbenchRequest(context, store, ep, "/api/workbench/issues?limit=1", "GET", null, id, "external")
        require(listed.optJSONArray("items") != null || listed.optJSONArray("issues") != null)
        return HubAvailability(id, "external", HubPhase.Ready)
    }

    private fun observe(enable: Boolean, expected: String, generation: Long): Observation {
        var failure: Exception? = null
        for (candidate in PocketHttp.candidateEndpoints(store)) {
            val ep = if (candidate.channel == "relay") PocketHttp.Endpoint(candidate.baseUrl, candidate.channel, store.get("relay_invite", "")) else candidate
            val verified = try {
                confirmHubOnEndpoint(expected, enable, { inspect(ep) }) { reply ->
                    synchronized(this) { check(epoch == generation && !appState.value.offlineDemoMode) }
                    parseHubStatus(PocketHttp.workbenchRequest(context, store, ep, "/api/workbench/hub/enable", "POST",
                        JSONObject(), reply.gatewayId, reply.mode))
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                failure = error
                continue
            }
            if (verified != null) return Observation(ep, verified)
        }
        throw failure ?: IllegalStateException("Paired gateway unavailable")
    }

    private fun pairingKey(): String {
        val fields = listOf("public_base", "lan_base", "relay_base", "relay_invite", "app_key")
        val encoded = fields.joinToString("") { name -> store.get(name, "").let { "${it.length}:$it" } }
        return "workbench_pairing:" + AttachmentDedupCache.sha256Hex(encoded.toByteArray(Charsets.UTF_8))
    }

    private fun launchProbe(enable: Boolean) {
        val generation = ++epoch
        val previous = statusState.value
        if (enable) statusState.value = previous.copy(phase = HubPhase.Enabling)
        probe = scope.launch(Dispatchers.IO) {
            val pairing = pairingKey()
            val expected = previous.gatewayId.ifBlank { store.get(pairing, "") }
            val observation = try { observe(enable, expected, generation) }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { null }
            synchronized(this@PairedWorkbenchHub) {
                if (epoch != generation || appState.value.offlineDemoMode || pairing != pairingKey()) return@launch
                if (observation == null) {
                    val ep = target?.endpoint ?: PocketHttp.activeEndpoint(store)
                    val routeOwner = PocketHttp.knownGatewayId(store, ep)
                    val id = expected
                    val mode = if (id.isNotEmpty()) store.get("hub_ready_mode:$id", "") else ""
                    if (ep != null && id.isNotEmpty() && (target?.gatewayId == id || routeOwner == id) && mode in setOf("local", "external")) {
                        accept(Observation(ep, HubAvailability(id, mode, HubPhase.Unavailable)), false)
                    } else {
                        detachLedger()
                        statusState.value = HubAvailability(gatewayId = expected, phase = HubPhase.Unavailable)
                    }
                } else {
                    if (expected.isEmpty()) store.put(pairing, observation.status.gatewayId)
                    PocketHttp.rememberGatewayId(store, observation.endpoint, observation.status.gatewayId)
                    accept(observation, enable)
                }
            }
        }
    }

    private fun accept(observation: Observation, show: Boolean) {
        val reply = observation.status
        val id = reply.gatewayId
        if (reply.phase == HubPhase.Ready) {
            if (store.get("hub_ready_mode:$id", "") != reply.mode) store.put("hub_ready_mode:$id", reply.mode)
            if (show) store.put("hub_hidden:$id", "")
        }
        if ((reply.phase == HubPhase.Disabled || reply.phase == HubPhase.Upgrade) && store.get("hub_ready_mode:$id", "").isNotEmpty()) store.put("hub_ready_mode:$id", "")
        val next = reply.copy(hidden = store.get("hub_hidden:$id", "") == "1",
            cached = reply.mode.isNotEmpty() && store.get("hub_ready_mode:$id", "") == reply.mode)
        val old = statusState.value
        if (next.visible && (target?.gatewayId != id || target?.mode != reply.mode || old.phase != next.phase)) {
            detachLedger()
            val binding = WorkbenchTarget(id, reply.mode, observation.endpoint)
            val lifetime = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
            val isolated = MutableStateFlow(BacklogModels.ProjectHubState())
            val backlog = BacklogController(context, store, lifetime, isolated, binding, appState) { message ->
                synchronized(this) { if (target === binding) toast(message) }
            }
            isolated.value = backlog.loadInitialCache().copy(remoteAvailable = next.checked)
            sessionScope = lifetime
            target = binding
            controller = backlog
            appState.update { it.copy(projectHub = isolated.value) }
            lifetime.launch {
                isolated.collect { hub -> synchronized(this@PairedWorkbenchHub) {
                    if (target === binding && !appState.value.offlineDemoMode) appState.update { it.copy(projectHub = hub) }
                } }
            }
            if (next.checked) backlog.refreshAll()
        } else if (next.visible) target?.endpoint = observation.endpoint
        else if (target != null) detachLedger()
        statusState.value = next
    }
}
