package com.lumi.agentpocket

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class TurnToolQuery(initial: TurnProcessDetail? = null) {
    private var request = 0
    var detail by mutableStateOf(initial)
        private set
    var reading by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    val retryable: Boolean get() = failed || detail?.retryable == true

    suspend fun read(fetch: suspend () -> TurnProcessDetail?) {
        val current = ++request
        reading = true
        try {
            val result = fetch()
            currentCoroutineContext().ensureActive()
            if (current == request) {
                failed = result == null || result.readFailed
                val previous = detail
                if (result != null && !result.readFailed) {
                    detail = if (result.retryable && result.tools.isEmpty() && previous != null) {
                        result.copy(tools = previous.tools)
                    } else result
                } else if (previous == null) {
                    detail = result
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (current == request) failed = true
        } finally {
            if (current == request) reading = false
        }
    }
}

@Composable
internal fun TurnToolRetry(query: TurnToolQuery, onClick: () -> Unit) {
    TextButton(enabled = !query.reading, onClick = onClick) {
        Text(stringResource(R.string.turn_actions_retry_load))
    }
}

@Composable
internal fun turnToolReadError(query: TurnToolQuery): String =
    if (query.failed && !query.reading && query.detail?.readFailed != true) {
        stringResource(R.string.aux_tools_unreadable)
    } else ""

/** Renders the host-provided part of a turn, keeping file access and tool execution in the host. */
@Composable
internal fun StreamProcessContent(
    node: PocketModels.TurnNode, presentation: MessagePlatformPresentation, policy: StreamPolicy,
    sessionId: String, resources: ChatResources, night: Boolean, palette: String,
    detailReachable: Boolean, onDetail: () -> Unit,
    toolCapsuleInMetadata: Boolean = false,
) {
    if (node.role == "user") return
    if (policy.process == StreamPolicy.Process.DETAIL && detailReachable) return
    if (presentation.thoughts.isNotBlank()) {
        key(policy.process) {
            ModelThoughtsCard(
                thoughts = presentation.thoughts,
                streaming = presentation.thoughtsStreaming || (node.status == "streaming" && node.fullText.isBlank()),
                night = night, palette = palette, defaultExpanded = policy.process == StreamPolicy.Process.INLINE,
                messageKey = "$sessionId:${node.id}"
            )
        }
    }
    if (policy.process != StreamPolicy.Process.CAPSULE && policy.process != StreamPolicy.Process.INLINE) return
    if (toolCapsuleInMetadata && policy.process == StreamPolicy.Process.CAPSULE) return
    if (!node.canViewProcess()) return
    var open by rememberSaveable(sessionId, node.id, policy.process) { mutableStateOf(policy.process == StreamPolicy.Process.INLINE) }
    val query = remember(sessionId, node.id, resources) { TurnToolQuery() }
    var attempt by remember(query) { mutableIntStateOf(0) }
    LaunchedEffect(query, open, attempt) {
        if (open && (query.detail == null || query.retryable)) {
            query.read { resources.visibleTurnTools(node.id) }
        }
    }
    val detail = query.detail
    if (policy.process == StreamPolicy.Process.INLINE && detail?.confirmedEmpty == true) return
    val ink = rememberUiSkinTokens(night = night, palette = palette).colors.inkPrimary
    Column(verticalArrangement = Arrangement.spacedBy(if (policy.grouping == StreamPolicy.Grouping.SEPARATE) 8.dp else 2.dp)) {
        TextButton(onClick = { open = !open }) { Text(stringResource(R.string.stream_tool_activity)) }
        if (open) {
            val error = turnToolReadError(query)
            if (error.isNotBlank()) Text(error, color = ink, style = MaterialTheme.typography.bodySmall)
            if (detail == null && !query.failed) Text(stringResource(R.string.chat_paper_turn_process_loading))
            detail?.text?.takeIf { it.isNotBlank() }?.let {
                Text(it, color = ink, style = MaterialTheme.typography.bodySmall)
            }
            if (query.retryable) TurnToolRetry(query) { attempt++ }
            val tools = detail?.tools.orEmpty()
            for (step in if (detailReachable) tools.take(6) else tools) {
                Text(step.detailSummary.ifBlank { step.name }, color = ink, style = MaterialTheme.typography.bodyMedium)
                if (step.summary.isNotBlank() && step.summary != step.detailSummary) {
                    Text(step.summary, color = ink, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (tools.size > 6 && detailReachable) {
                TextButton(onClick = onDetail) { Text(stringResource(R.string.chat_paper_turn_process_title)) }
            }
        }
    }
}
