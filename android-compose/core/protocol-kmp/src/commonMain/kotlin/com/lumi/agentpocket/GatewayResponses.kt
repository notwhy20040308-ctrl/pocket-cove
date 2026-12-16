package com.lumi.agentpocket

import kotlinx.serialization.Serializable

@Serializable
data class GatewayHealth(
    val ok: Boolean,
    val app: String,
    val version: String,
    val time: String,
    val gatewayId: String,
    val sessionWritesHeld: Boolean = false,
    val hostMode: String? = null,
    val adapters: Map<String, AdapterHealth> = emptyMap(),
)

@Serializable
data class AdapterHealth(val ready: Boolean = false, val detail: String = "")

@Serializable
data class TransportCapabilities(
    val version: String,
    val gatewayId: String,
    val entry: String,
    val hops: List<String>,
)

@Serializable
data class ReleaseManifest(
    val channel: String = "stable",
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val bytes: Long,
    val sha256: String,
    val signerSha256: String,
    val publishedAt: String,
    val downloadPath: String,
    val notes: String = "",
)

@Serializable
data class SessionProjectRef(
    val id: String = "",
    val name: String = "",
)

@Serializable
data class SessionSummary(
    val id: String,
    val agent: String = "unknown",
    val nativeId: String = "",
    val displayTitle: String? = null,
    val title: String? = null,
    val preview: String = "",
    val status: String = "idle",
    val writable: Boolean = true,
    val archived: Boolean = false,
    val archivedAt: String? = null,
    val updatedAt: String = "",
    val timestampMs: Long = 0L,
    val turnCount: Int = 0,
    val modelId: String? = null,
    val runHeadline: String? = null,
    val projectName: String? = null,
    val project: SessionProjectRef? = null,
    val capabilities: List<String> = emptyList(),
) {
    val resolvedTitle: String
        get() = displayTitle?.trim()?.takeIf { it.isNotEmpty() }
            ?: title?.trim()?.takeIf { it.isNotEmpty() }
            ?: preview.trim().take(48).takeIf { it.isNotEmpty() }
            ?: "$agent 会话"

    val resolvedProjectName: String?
        get() = project?.name?.trim()?.takeIf { it.isNotEmpty() }
            ?: projectName?.trim()?.takeIf { it.isNotEmpty() }
}

@Serializable
data class SessionListResponse(
    val ok: Boolean = true,
    val gatewayId: String = "",
    val updatedAt: String? = null,
    val sessions: List<SessionSummary> = emptyList(),
    val hasMore: Boolean = false,
    val total: Int? = null,
)

@Serializable
data class DocumentRef(
    val refIndex: Int,
    val label: String = "",
    val ext: String = "",
    val rev: String = "",
)

@Serializable
data class GatewayMessage(
    val id: String = "",
    val turnId: String? = null,
    val role: String = "assistant",
    val kind: String = "",
    val text: String = "",
    val createdAt: String = "",
    val timestampMs: Long = 0L,
    val status: String = "final",
    val operationId: String? = null,
    val truncated: Boolean = false,
    val documentRefs: List<DocumentRef> = emptyList(),
)

@Serializable
data class SessionMessagesResponse(
    val ok: Boolean = true,
    val session: SessionSummary? = null,
    val messages: List<GatewayMessage> = emptyList(),
    val nextBefore: String? = null,
    val latestEventId: String? = null,
)

@Serializable
data class SendMessageRequest(
    val text: String,
    val operationId: String,
)

@Serializable
data class SessionArchiveRequest(
    val operationId: String,
)

@Serializable
data class SessionArchiveReceipt(
    val ok: Boolean = true,
    val gatewayId: String = "",
    val sessionId: String = "",
    val archived: Boolean = false,
    val archivedAt: String? = null,
    val restored: Boolean? = null,
    val replayed: Boolean = false,
)

@Serializable
data class SendMessageReceipt(
    val ok: Boolean = true,
    val operationId: String = "",
    val sessionId: String = "",
    val receiptState: String = "",
    val state: String = "",
    val status: String = "",
    val queued: Boolean = false,
    val message: String? = null,
) {
    val resolvedState: String
        get() = receiptState.ifBlank { state.ifBlank { status.ifBlank { "accepted" } } }
}

@Serializable
data class MarkdownDocumentPayload(
    val ok: Boolean = true,
    val sessionId: String = "",
    val messageId: String = "",
    val refIndex: Int = 0,
    val title: String = "",
    val displayPath: String = "",
    val fileName: String = "",
    val sourceKind: String = "current_file",
    val content: String = "",
    val truncated: Boolean = false,
    val byteLength: Int = 0,
    val mtimeMs: Long = 0L,
    val revision: String = "",
) {
    val resolvedTitle: String
        get() = title.trim().ifEmpty {
            fileName.trim().ifEmpty {
                displayPath.trim().substringAfterLast('/').ifEmpty { "document-$refIndex.md" }
            }
        }
}

@Serializable
internal data class NestedMarkdownDocument(
    val title: String = "",
    val displayPath: String = "",
    val path: String = "",
    val file: String = "",
    val fileName: String = "",
    val sourceKind: String = "current_file",
    val content: String = "",
    val truncated: Boolean = false,
    val byteLength: Int = 0,
    val mtimeMs: Long = 0L,
    val revision: String = "",
    val rev: String = "",
)

@Serializable
internal data class MarkdownDocumentWireResponse(
    val ok: Boolean = true,
    val sessionId: String = "",
    val messageId: String = "",
    val refIndex: Int = 0,
    val title: String = "",
    val displayPath: String = "",
    val path: String = "",
    val file: String = "",
    val fileName: String = "",
    val sourceKind: String = "current_file",
    val content: String? = null,
    val truncated: Boolean = false,
    val byteLength: Int = 0,
    val mtimeMs: Long = 0L,
    val revision: String = "",
    val rev: String = "",
    val document: NestedMarkdownDocument? = null,
) {
    fun toPayload(fallbackSessionId: String, fallbackMessageId: String, fallbackRefIndex: Int): MarkdownDocumentPayload {
        val nested = document
        val resolvedDisplayPath = (nested?.displayPath ?: displayPath)
            .ifBlank { nested?.path ?: path }
            .ifBlank { nested?.file ?: file }
            .ifBlank { nested?.fileName ?: fileName }
        val resolvedFileName = (nested?.fileName ?: fileName)
            .ifBlank { nested?.file ?: file }
            .ifBlank { resolvedDisplayPath.substringAfterLast('/') }
        val resolvedTitle = (nested?.title ?: title)
            .ifBlank { resolvedFileName }
        val resolvedRevision = (nested?.revision ?: revision)
            .ifBlank { nested?.rev ?: rev }
        return MarkdownDocumentPayload(
            ok = ok,
            sessionId = sessionId.ifBlank { fallbackSessionId },
            messageId = messageId.ifBlank { fallbackMessageId },
            refIndex = if (nested != null && refIndex == 0) fallbackRefIndex else refIndex,
            title = resolvedTitle,
            displayPath = resolvedDisplayPath,
            fileName = resolvedFileName,
            sourceKind = (nested?.sourceKind ?: sourceKind).ifBlank { "current_file" },
            content = nested?.content ?: content.orEmpty(),
            truncated = nested?.truncated ?: truncated,
            byteLength = nested?.byteLength ?: byteLength,
            mtimeMs = nested?.mtimeMs ?: mtimeMs,
            revision = resolvedRevision,
        )
    }
}
