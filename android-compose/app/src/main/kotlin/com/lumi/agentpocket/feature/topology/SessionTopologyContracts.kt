package com.lumi.agentpocket

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf

@Immutable
internal data class TopologyNode(
    val sessionId: String,
    val agent: String,
    val title: String,
    val roleLabel: String = "",
    val sessionKind: String = "primary",
    val status: String = "idle",
    val projectId: String = "",
    val subagentCount: Int = 0,
    val activeSubagentCount: Int = 0,
    val contextPct: Int? = null,
    val updatedAt: String = "",
)

@Immutable
internal data class SessionRelationEdge(
    val id: String,
    val fromSessionId: String,
    val toSessionId: String,
    val kind: String, // "subagent" | "dispatch" | "receipt" | "handoff" | "reference"
    val source: String = "message_link",
    val taskRef: String = "",
    val messageRef: String = "",
    val label: String = "",
    val status: String = "active",
    val createdAt: String = "",
    val updatedAt: String = "",
)

@Immutable
internal data class SessionTopologyGraph(
    val version: Int = 1,
    val generatedAt: String = "",
    val nodes: List<TopologyNode> = emptyList(),
    val edges: List<SessionRelationEdge> = emptyList(),
    val fromServer: Boolean = false,
)

@Immutable
internal data class PadTopologyActions(
    val openTopology: (focusSessionId: String?) -> Unit,
    val openInPrimary: (sessionId: String) -> Unit,
    val openInSecondarySplit: ((sessionId: String) -> Unit)? = null,
)

internal val LocalPadTopologyActions = staticCompositionLocalOf<PadTopologyActions?> { null }
