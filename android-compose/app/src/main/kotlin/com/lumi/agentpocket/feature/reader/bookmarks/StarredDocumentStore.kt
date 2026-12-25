package com.lumi.agentpocket

import android.content.Context
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Persistent gateway-scoped store for Starred Documents with Planner (1) / Executor (0..N) bindings.
 * All mutations run synchronously in-memory and persist cleanly via SharedPreferences.apply().
 */
@Stable
internal class StarredDocumentStore(
    private val context: Context,
) {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private var activeScope: String = ""
    private val recordsState = mutableStateOf<List<StarredDocumentRecord>>(emptyList())

    val records: State<List<StarredDocumentRecord>> get() = recordsState

    @Synchronized
    fun bindScope(gatewayScope: String) {
        val clean = gatewayScope.trim().ifEmpty { DEFAULT_SCOPE }
        if (clean == activeScope && recordsState.value.isNotEmpty()) return
        if (clean == activeScope && prefs.contains(scopeKey(clean)).not()) return
        activeScope = clean
        val raw = prefs.getString(scopeKey(clean), null)
        recordsState.value = StarredDocumentReducer.deserialize(raw)
    }

    private fun ensureScope(): String {
        if (activeScope.isEmpty()) {
            bindScope(DEFAULT_SCOPE)
        }
        return activeScope
    }

    @Synchronized
    private fun commit(next: List<StarredDocumentRecord>) {
        val scope = ensureScope()
        if (next == recordsState.value) return
        recordsState.value = next
        val serialized = StarredDocumentReducer.serialize(next)
        prefs.edit().putString(scopeKey(scope), serialized).apply()
    }

    fun isStarred(docKey: String, displayPath: String = ""): Boolean =
        StarredDocumentReducer.findByKeyOrPath(recordsState.value, docKey, displayPath) != null

    fun find(docKey: String, displayPath: String = ""): StarredDocumentRecord? =
        StarredDocumentReducer.findByKeyOrPath(recordsState.value, docKey, displayPath)

    fun toggleStar(
        mention: SessionDocumentMention,
        hasMermaid: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val before = isStarred(mention.docKey, mention.displayPath)
        val next = StarredDocumentReducer.toggleStar(
            records = recordsState.value,
            mention = mention,
            hasMermaid = hasMermaid,
            nowMs = nowMs,
        )
        commit(next)
        return !before
    }

    fun observeMention(
        mention: SessionDocumentMention,
        hasMermaid: Boolean = false,
        markOpened: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val next = StarredDocumentReducer.observeMention(
            records = recordsState.value,
            mention = mention,
            hasMermaid = hasMermaid,
            markOpened = markOpened,
            nowMs = nowMs,
        )
        commit(next)
    }

    fun observeMentions(
        mentions: List<SessionDocumentMention>,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (mentions.isEmpty() || recordsState.value.isEmpty()) return
        var acc = recordsState.value
        for (m in mentions) {
            acc = StarredDocumentReducer.observeMention(
                records = acc,
                mention = m,
                hasMermaid = false,
                markOpened = false,
                nowMs = nowMs,
            )
        }
        commit(acc)
    }

    fun promoteExecutor(
        docKey: String,
        executorSessionId: String,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val next = StarredDocumentReducer.promoteExecutorToPlanner(
            records = recordsState.value,
            docKey = docKey,
            executorSessionId = executorSessionId,
            nowMs = nowMs,
        )
        commit(next)
    }

    fun unstar(docKey: String) {
        commit(StarredDocumentReducer.unstar(recordsState.value, docKey))
    }

    companion object {
        private const val PREFS_NAME = "agent_pocket_starred_docs_v1"
        private const val DEFAULT_SCOPE = "default"

        private fun scopeKey(scope: String): String = "records:$scope"
    }
}

@Stable
internal data class StarredDocumentHost(
    val store: StarredDocumentStore,
    val onOpenDocument: (ReaderSheetRequest.MessageMarkdownDoc) -> Unit = {},
    val onJumpToSession: (String) -> Boolean = { false },
    val onOpenStarredSheet: () -> Unit = {},
    val sessionTitleResolver: (String) -> String = { "" },
)

internal val LocalStarredDocumentHost = staticCompositionLocalOf<StarredDocumentHost?> { null }
