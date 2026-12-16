package com.lumi.agentpocket

import android.content.Context
import android.net.Uri
import com.lumi.agentpocket.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class PocketChatNavigation(
    private val appContext: Context,
    private val store: PocketStore,
    private val state: MutableStateFlow<AgentPocketUiState>,
    private val scope: CoroutineScope,
    private val directory: WorkbenchDirectoryController,
    private val history: SessionHistoryController,
    private val backlog: BacklogController,
    private val showToast: (String) -> Unit,
    private val onWorkbenchExit: Boolean = true,
    private val canEnterChat: (PocketModels.SessionItem) -> Boolean = { true },
    private val beforeEnterChat: (PocketModels.SessionItem) -> Unit = {},
    private val hosts: () -> HostIndex,
    private val activateHost: (DeviceSessionTarget, Int?) -> SessionReferenceNavigation?,
) {
    internal val referenceNavigation = SessionReferenceNavigation(
        gateway = {
            hosts().hosts.singleOrNull { it.hostId == store.hostId }?.gatewayId.orEmpty().trim().lowercase()
        },
        resolveQualified = { target ->
            val owner = hosts().resolveDeskHost(target)
            if (owner == null || state.value.offlineDemoMode) null else {
                val item = withContext(Dispatchers.IO) {
                    // /messages carries the gateway identity on direct and relay connections.
                    PocketStore(appContext, owner.hostId).use { destination ->
                        val route = DeviceRoute(appContext, destination, target.gatewayId)
                        val path = "/api/agents/sessions/${Uri.encode(target.sessionId)}/messages?limit=1"
                        PocketModels.parseSession(route.get(path).getJSONObject("session"), destination)
                    }
                }
                item.takeIf {
                    hosts().resolveDeskHost(target)?.hostId == owner.hostId &&
                        (owner.hostId != store.hostId || canEnterChat(it))
                }
            }
        },
        switchTo = activateHost,
        active = { state.value.activeSession },
        account = { directory.accountConnectionGeneration },
        resolve = { id ->
            (directory.findSessionItem(id) ?: withContext(Dispatchers.IO) {
                val encoded = Uri.encode(id)
                val direct = runCatching {
                    PocketHttp.request(appContext, store, "GET", "/api/agents/sessions/$encoded", null)
                }.getOrNull()
                val directObj = direct?.optJSONObject("session") ?: direct
                if (directObj != null && directObj.optString("id") == id) {
                    PocketModels.parseSession(directObj, store)
                } else {
                    // Fallback to relay-whitelisted /messages?limit=1 when relay rejects bare GET /sessions/:id
                    val msgRes = runCatching {
                        PocketHttp.request(appContext, store, "GET", "/api/agents/sessions/$encoded/messages?limit=1", null)
                    }.getOrNull()
                    val sessionObj = msgRes?.optJSONObject("session")
                    if (sessionObj != null && sessionObj.optString("id") == id) {
                        PocketModels.parseSession(sessionObj, store)
                    } else null
                }
            })?.takeIf(canEnterChat)
        },
        open = ::enterChat,
        unavailable = { showToast(appContext.localizedString(R.string.vm_toast_cannot_open_session)) },
        onDepthChanged = { depth ->
            state.update { if (it.sessionBackStackDepth == depth) it else it.copy(sessionBackStackDepth = depth) }
        }
    )

    internal fun openSessionReference(sourceId: String, targetId: String, reading: ReadingAnchor?) {
        scope.launch { referenceNavigation.follow(sourceId, targetId, reading) }
    }

    internal fun takeReferenceReading(id: String?) = referenceNavigation.takeReading(id)

    fun openChat(session: PocketModels.SessionItem) {
        referenceNavigation.clear()
        enterChat(session)
    }

    internal fun openNestedChat(target: PocketModels.SessionItem, reading: ReadingAnchor? = null) {
        referenceNavigation.openNested(target, reading)
    }

    fun enterChat(session: PocketModels.SessionItem) {
        if (!canEnterChat(session)) return
        beforeEnterChat(session)
        state.update { it.copy(activePinRow = null, slashHint = SlashCatalogHint.read(session.id, session.raw)) }
        history.openChat(session)
    }

    fun backToPreviousChat(): Boolean = referenceNavigation.back()

    fun closeChat() {
        if (backToPreviousChat()) return
        exitChatToHome()
    }

    fun closeChatToHome() {
        referenceNavigation.clear()
        exitChatToHome()
    }

    private fun exitChatToHome() {
        state.update {
            it.copy(
                sessionBackStackDepth = 0,
            )
        }
        history.closeChat()
        if (onWorkbenchExit && !state.value.offlineDemoMode) {
            backlog.refreshIfStale(minIntervalMs = 2_000L, silent = true)
        }
    }
}
