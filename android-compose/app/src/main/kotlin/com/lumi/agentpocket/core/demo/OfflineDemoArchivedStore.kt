package com.lumi.agentpocket

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

/**
 * In-memory runtime state for Offline Demo archived sessions so restoring an archived item:
 * 1. Immediately removes it from the offline archived list across pane re-entries,
 * 2. Promotes a clean unarchived/writable copy into the active demo session directory, and
 * 3. Resets cleanly back to pack defaults on demo enter, reset, or exit.
 */
internal class OfflineDemoArchivedSessionStore {
    private val _restoredIds = MutableStateFlow<Set<String>>(emptySet())
    val restoredIds: StateFlow<Set<String>> = _restoredIds.asStateFlow()

    private val _restoredSessions = MutableStateFlow<List<PocketModels.SessionItem>>(emptyList())
    val restoredSessions: StateFlow<List<PocketModels.SessionItem>> = _restoredSessions.asStateFlow()

    private val _resetNonce = MutableStateFlow(0)
    val resetNonce: StateFlow<Int> = _resetNonce.asStateFlow()

    fun isRestored(sessionId: String): Boolean = sessionId in _restoredIds.value

    fun markRestored(entry: ArchivedSessionEntry): PocketModels.SessionItem {
        val restoredItem = buildRestoredSessionItem(entry.item)
        _restoredIds.update { it + entry.item.id }
        _restoredSessions.update { prev ->
            listOf(restoredItem) + prev.filterNot { it.id == restoredItem.id }
        }
        return restoredItem
    }

    fun reset() {
        _restoredIds.value = emptySet()
        _restoredSessions.value = emptyList()
        _resetNonce.update { it + 1 }
    }

    private fun buildRestoredSessionItem(source: PocketModels.SessionItem): PocketModels.SessionItem {
        val nowMs = System.currentTimeMillis()
        val nowIso = OfflineDemoSessionParser.formatIsoUtc(nowMs)
        val restoredCaps = listOf(
            "read",
            "observe",
            "send",
            "steer",
            "interruptTurn",
            "modelSettings",
            "sessionOutline",
        )
        val updatedRaw = JSONObject(source.raw?.toString() ?: "{}").apply {
            put("id", source.id)
            put("agent", source.agent)
            put("title", source.displayTitle)
            put("displayTitle", source.displayTitle)
            put("preview", source.preview)
            put("status", "idle")
            put("writable", true)
            put("archived", false)
            put("archivedAt", JSONObject.NULL)
            put("updatedAt", nowIso)
            put("timestampMs", nowMs)
            put("capabilities", JSONArray(restoredCaps))
            put(
                "sendModes",
                JSONObject().put(
                    "wait",
                    JSONObject().put("available", true).put("supported", true),
                ),
            )
        }
        return PocketModels.SessionItem().apply {
            id = source.id
            agent = source.agent
            nativeId = source.nativeId
            displayTitle = source.displayTitle
            preview = source.preview
            status = "idle"
            writable = true
            archived = false
            archivedAt = ""
            updatedAt = nowIso
            timestampMs = nowMs
            turnCount = source.turnCount
            projectId = source.projectId
            projectName = source.projectName
            projectSource = source.projectSource
            projectReason = source.projectReason
            projectRevision = source.projectRevision
            projectColor = source.projectColor
            accountRef = source.accountRef
            modelId = source.modelId
            sessionKind = source.sessionKind
            parentSessionId = source.parentSessionId
            subagentRole = source.subagentRole
            subagentNickname = source.subagentNickname
            capabilities.addAll(restoredCaps)
            raw = updatedRaw
        }
    }

    companion object {
        val shared = OfflineDemoArchivedSessionStore()
    }
}
