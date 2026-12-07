package com.lumi.agentpocket

import android.content.Context
import com.lumi.agentpocket.core.theme.AppLanguageStore
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

internal enum class ToolActivityChildKind { Command, File }

internal enum class ToolActivityChildFileOp { Add, Write, Update, Delete, Move, Unknown }

internal enum class ToolActivityChildStatusKind {
    ExitCode,
    FailedUnknownExitCode,
    Running,
    Declined,
    UnknownExitCode,
    FileDiffCounts,
    FileDiffUnknown,
    FileResultUnknown
}

internal data class ToolActivityChild(
    val id: String,
    val kind: ToolActivityChildKind,
    val command: String? = null,
    val target: String? = null,
    val fileOp: ToolActivityChildFileOp = ToolActivityChildFileOp.Unknown,
    val movedTo: String? = null,
    val exitCode: Int? = null,
    val added: Int? = null,
    val removed: Int? = null,
    val statusKind: ToolActivityChildStatusKind,
    val failed: Boolean,
    val hasDiff: Boolean = false
)

internal fun ToolActivityChild.isDiffInspectable(): Boolean =
    kind == ToolActivityChildKind.File && (hasDiff || added != null || removed != null)

internal fun ToolActivityChild.fileOpWireValue(): String = when (fileOp) {
    ToolActivityChildFileOp.Add -> "add"
    ToolActivityChildFileOp.Write -> "write"
    ToolActivityChildFileOp.Update -> "update"
    ToolActivityChildFileOp.Delete -> "delete"
    ToolActivityChildFileOp.Move -> "move"
    ToolActivityChildFileOp.Unknown -> ""
}

internal val ACTIVE_TOOL_EXECUTION_STATES: Set<String> = setOf(
    "running",
    "in_progress",
    "scheduled",
    "queued",
    "pending"
)

internal data class ToolExecutionStream(
    val name: String,
    val format: String,
    val totalBytes: Long,
)

internal data class ToolExecutionPage(
    val stream: String,
    val format: String,
    val text: String,
    val offset: Long,
    val endOffset: Long,
    val totalBytes: Long,
    val previousOffset: Long?,
    val nextOffset: Long?,
    val redacted: Boolean,
    val reset: Boolean,
)

internal data class ToolExecutionDetail(
    val version: Int,
    val state: String,
    val command: String? = null,
    val parameters: String? = null,
    val exitCode: Int? = null,
    val inputTruncated: Boolean = false,
    val inputRedacted: Boolean = false,
    val truncated: Boolean = false,
    val streams: List<ToolExecutionStream> = emptyList(),
    val page: ToolExecutionPage? = null,
) {
    val isActive: Boolean
        get() = state.trim().lowercase(Locale.ROOT) in ACTIVE_TOOL_EXECUTION_STATES
}

internal data class ToolExecutionStreamBuffer(
    val stream: String,
    val format: String,
    val startOffset: Long,
    val endOffset: Long,
    val totalBytes: Long,
    val previousOffset: Long?,
    val nextOffset: Long?,
    val text: String,
    val redacted: Boolean,
) {
    val isComplete: Boolean
        get() = startOffset == 0L && endOffset >= totalBytes && previousOffset == null && nextOffset == null
}

internal fun mergeExecutionPage(
    existing: ToolExecutionStreamBuffer?,
    page: ToolExecutionPage,
): ToolExecutionStreamBuffer {
    val pageStart = page.offset.coerceAtLeast(0L)
    val pageEnd = page.endOffset.coerceAtLeast(pageStart)
    val pageTotal = page.totalBytes.coerceAtLeast(pageEnd)
    val safePreviousOffset = page.previousOffset?.takeIf { it >= 0L }
    val safeNextOffset = page.nextOffset?.takeIf { it >= 0L }
    if (existing == null || existing.stream != page.stream || page.reset) {
        return ToolExecutionStreamBuffer(
            stream = page.stream,
            format = page.format,
            startOffset = pageStart,
            endOffset = pageEnd,
            totalBytes = pageTotal,
            previousOffset = safePreviousOffset,
            nextOffset = safeNextOffset,
            text = page.text,
            redacted = page.redacted,
        )
    }
    val resolvedFormat = page.format.ifBlank { existing.format }
    return when {
        // Idempotent containment: page lies completely inside existing [startOffset, endOffset].
        pageStart >= existing.startOffset && pageEnd <= existing.endOffset -> existing.copy(
            format = resolvedFormat,
            totalBytes = maxOf(existing.totalBytes, pageTotal),
            previousOffset = if (pageStart == existing.startOffset) safePreviousOffset else existing.previousOffset,
            nextOffset = if (pageEnd == existing.endOffset) safeNextOffset else existing.nextOffset,
            text = if (existing.text.isEmpty() && page.text.isNotEmpty()) page.text else existing.text,
            redacted = existing.redacted || page.redacted,
        )
        // Overlap or adjacency union: combine exact UTF-8 byte ranges so overlapping backward/forward pages never drop bytes.
        pageStart <= existing.endOffset && pageEnd >= existing.startOffset -> {
            val existingBytes = existing.text.toByteArray(Charsets.UTF_8)
            val pageBytes = page.text.toByteArray(Charsets.UTF_8)
            val prefixBytes = if (pageStart < existing.startOffset) {
                val prefixEnd = (existing.startOffset - pageStart).coerceIn(0L, pageBytes.size.toLong()).toInt()
                pageBytes.copyOfRange(0, prefixEnd)
            } else {
                ByteArray(0)
            }
            val suffixBytes = if (pageEnd > existing.endOffset) {
                val suffixStart = (existing.endOffset - pageStart).coerceIn(0L, pageBytes.size.toLong()).toInt()
                pageBytes.copyOfRange(suffixStart, pageBytes.size)
            } else {
                ByteArray(0)
            }
            val combined = ByteArray(prefixBytes.size + existingBytes.size + suffixBytes.size)
            System.arraycopy(prefixBytes, 0, combined, 0, prefixBytes.size)
            System.arraycopy(existingBytes, 0, combined, prefixBytes.size, existingBytes.size)
            System.arraycopy(suffixBytes, 0, combined, prefixBytes.size + existingBytes.size, suffixBytes.size)
            val mergedStart = minOf(existing.startOffset, pageStart)
            val mergedEnd = maxOf(existing.endOffset, pageEnd)
            val mergedPrev = if (pageStart < existing.startOffset) safePreviousOffset else existing.previousOffset
            val mergedNext = if (pageEnd > existing.endOffset) safeNextOffset else existing.nextOffset
            val mergedTotal = maxOf(existing.totalBytes, pageTotal, mergedEnd)
            ToolExecutionStreamBuffer(
                stream = page.stream,
                format = resolvedFormat,
                startOffset = mergedStart,
                endOffset = mergedEnd,
                totalBytes = mergedTotal,
                previousOffset = mergedPrev,
                nextOffset = mergedNext,
                text = String(combined, Charsets.UTF_8),
                redacted = existing.redacted || page.redacted,
            )
        }
        // Empty live poll past endOffset: preserve already-read content while updating tail metadata.
        page.text.isEmpty() && pageStart == pageEnd && pageStart > existing.endOffset -> existing.copy(
            format = resolvedFormat,
            totalBytes = maxOf(existing.totalBytes, pageTotal),
            nextOffset = safeNextOffset,
            redacted = existing.redacted || page.redacted,
        )
        // Non-contiguous window jump: replace cleanly with latest authoritative page.
        else -> ToolExecutionStreamBuffer(
            stream = page.stream,
            format = resolvedFormat,
            startOffset = pageStart,
            endOffset = pageEnd,
            totalBytes = pageTotal,
            previousOffset = safePreviousOffset,
            nextOffset = safeNextOffset,
            text = page.text,
            redacted = page.redacted,
        )
    }
}

internal fun formatExecutionOutputText(buffer: ToolExecutionStreamBuffer): String {
    if (buffer.format != "json" || !buffer.isComplete || buffer.redacted) return buffer.text
    val trimmed = buffer.text.trim()
    if (trimmed.isEmpty()) return buffer.text
    return runCatching {
        when {
            trimmed.startsWith("{") -> JSONObject(trimmed).toString(2)
            trimmed.startsWith("[") -> JSONArray(trimmed).toString(2)
            else -> buffer.text
        }
    }.getOrDefault(buffer.text)
}

internal fun formatExecutionByteCount(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe < 1024L -> "${safe} B"
        safe < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
        else -> String.format(Locale.US, "%.2f MB", safe / (1024.0 * 1024.0))
    }
}

private fun JSONObject.optLongOrNull(key: String): Long? {
    val value = opt(key) ?: return null
    if (value == JSONObject.NULL) return null
    return when (value) {
        is Long -> value
        is Int -> value.toLong()
        is Short -> value.toLong()
        is Byte -> value.toLong()
        is Double -> if (value.isFinite()) value.toLong() else null
        is Float -> if (value.isFinite()) value.toLong() else null
        is Number -> value.toLong()
        is String -> value.trim().toLongOrNull()
        else -> null
    }
}

private fun JSONObject.optIntOrNull(key: String): Int? {
    val value = opt(key) ?: return null
    if (value == JSONObject.NULL) return null
    return when (value) {
        is Int -> value
        is Long -> value.toInt()
        is Short -> value.toInt()
        is Byte -> value.toInt()
        is Double -> if (value.isFinite()) value.toInt() else null
        is Float -> if (value.isFinite()) value.toInt() else null
        is Number -> value.toInt()
        is String -> value.trim().toIntOrNull()
        else -> null
    }
}

private fun JSONObject.optStringOrNull(key: String): String? {
    val value = opt(key) ?: return null
    if (value == JSONObject.NULL) return null
    return (value as? String)?.takeIf { it.isNotEmpty() }
}

private fun parseToolExecution(raw: JSONObject?): ToolExecutionDetail? {
    if (raw == null) return null
    val streamsArray = raw.optJSONArray("streams")
    val parsedStreams = buildList {
        for (i in 0 until (streamsArray?.length() ?: 0)) {
            val item = streamsArray?.optJSONObject(i) ?: continue
            val name = item.optStringOrNull("name")?.trim()?.takeIf(String::isNotEmpty) ?: continue
            val format = item.optStringOrNull("format")?.trim()?.lowercase(Locale.ROOT)?.ifBlank { "text" } ?: "text"
            val totalBytes = (item.optLongOrNull("totalBytes") ?: 0L).coerceAtLeast(0L)
            add(ToolExecutionStream(name = name, format = format, totalBytes = totalBytes))
        }
    }.distinctBy { it.name }
    val rawPage = raw.optJSONObject("page")
    val page = rawPage?.let { p ->
        val stream = p.optStringOrNull("stream")?.trim()?.takeIf(String::isNotEmpty) ?: return@let null
        val format = p.optStringOrNull("format")?.trim()?.lowercase(Locale.ROOT)?.ifBlank { "text" } ?: "text"
        val text = (p.opt("text") as? String).orEmpty()
        val offset = (p.optLongOrNull("offset") ?: 0L).coerceAtLeast(0L)
        val endOffset = (p.optLongOrNull("endOffset") ?: offset).coerceAtLeast(offset)
        val totalBytes = (p.optLongOrNull("totalBytes") ?: endOffset).coerceAtLeast(endOffset)
        ToolExecutionPage(
            stream = stream,
            format = format,
            text = text,
            offset = offset,
            endOffset = endOffset,
            totalBytes = totalBytes,
            previousOffset = p.optLongOrNull("previousOffset")?.takeIf { it >= 0L },
            nextOffset = p.optLongOrNull("nextOffset")?.takeIf { it >= 0L },
            redacted = p.optBoolean("redacted", false),
            reset = p.optBoolean("reset", false),
        )
    }
    val streams = if (page != null && parsedStreams.none { it.name == page.stream }) {
        parsedStreams + ToolExecutionStream(
            name = page.stream,
            format = page.format,
            totalBytes = page.totalBytes,
        )
    } else {
        parsedStreams
    }
    val state = raw.optStringOrNull("state")?.trim().orEmpty()
    val version = raw.optIntOrNull("version") ?: 1
    return ToolExecutionDetail(
        version = version,
        state = state,
        command = raw.optStringOrNull("command"),
        parameters = raw.optStringOrNull("parameters"),
        exitCode = raw.optIntOrNull("exitCode"),
        inputTruncated = raw.optBoolean("inputTruncated", false),
        inputRedacted = raw.optBoolean("inputRedacted", false),
        truncated = raw.optBoolean("truncated", false),
        streams = streams,
        page = page,
    )
}

internal data class ToolActivityDetail(
    val text: String,
    val images: List<PocketModels.RichMediaRef>,
    val children: List<ToolActivityChild>,
    val childrenTruncated: Boolean,
    val subagentLink: SubagentLink? = null,
    val execution: ToolExecutionDetail? = null,
)

private fun JSONObject.childRow(): ToolActivityChild? {
    val id = (opt("id") as? String)?.takeIf(String::isNotBlank) ?: return null
    val state = opt("state") as? String
    val target = opt("target") as? String
    return when (opt("kind")) {
        "command" -> {
            val command = opt("command") as? String
            val code = opt("exitCode") as? Int
            val statusKind = when {
                code != null -> ToolActivityChildStatusKind.ExitCode
                state == "failed" -> ToolActivityChildStatusKind.FailedUnknownExitCode
                state == "running" -> ToolActivityChildStatusKind.Running
                state == "declined" -> ToolActivityChildStatusKind.Declined
                else -> ToolActivityChildStatusKind.UnknownExitCode
            }
            ToolActivityChild(
                id = id,
                kind = ToolActivityChildKind.Command,
                command = command,
                target = target,
                exitCode = code,
                statusKind = statusKind,
                failed = code?.let { it != 0 } ?: (state == "failed")
            )
        }
        "file" -> {
            val fileOp = when (opt("op")) {
                "add" -> ToolActivityChildFileOp.Add
                "write" -> ToolActivityChildFileOp.Write
                "update" -> ToolActivityChildFileOp.Update
                "delete" -> ToolActivityChildFileOp.Delete
                "move" -> ToolActivityChildFileOp.Move
                else -> ToolActivityChildFileOp.Unknown
            }
            val added = (opt("added") as? Number)?.toInt()
            val removed = (opt("removed") as? Number)?.toInt()
            val statusKind = when {
                added != null && removed != null -> ToolActivityChildStatusKind.FileDiffCounts
                state == "returned" -> ToolActivityChildStatusKind.FileDiffUnknown
                else -> ToolActivityChildStatusKind.FileResultUnknown
            }
            ToolActivityChild(
                id = id,
                kind = ToolActivityChildKind.File,
                target = target,
                fileOp = fileOp,
                movedTo = (opt("movedTo") as? String)?.takeIf(String::isNotBlank),
                added = added,
                removed = removed,
                statusKind = statusKind,
                failed = false,
                hasDiff = optBoolean("hasDiff", false)
            )
        }
        else -> null
    }
}

internal fun parseToolActivityDetail(
    response: JSONObject,
    sessionId: String,
    activityId: String,
    context: Context? = null
): ToolActivityDetail {
    val localized = context?.let { runCatching { AppLanguageStore.wrapContext(it) }.getOrNull() }
    val activity = response.getJSONObject("activity")
    check(response.getString("sessionId") == sessionId && activity.getString("id") == activityId)
    val text = listOf("input", "output").mapNotNull { (activity.opt(it) as? String)?.takeIf(String::isNotBlank) }
        .joinToString("\n")
    val media = activity.optJSONArray("media")
    val images = (0 until (media?.length() ?: 0)).mapNotNull { index ->
        val item = media?.optJSONObject(index) ?: return@mapNotNull null
        if (item.opt("availability") != "available") return@mapNotNull null
        val id = item.opt("mediaId") as? String ?: return@mapNotNull null
        val revision = item.opt("revision") as? String ?: return@mapNotNull null
        if (!PocketModels.RichMediaRef.isValidMediaId(id) || revision.isBlank()) return@mapNotNull null
        val expiry = (item.opt("expiresAt") as? String).orEmpty()
        val label = (item.opt("label") as? String).orEmpty().ifBlank {
            when (item.opt("role")) {
                "input" -> localized?.getString(R.string.chat_tool_media_input_image) ?: "Input image"
                "output" -> localized?.getString(R.string.chat_tool_media_output_image) ?: "Output image"
                else -> localized?.getString(R.string.chat_tool_media_image_fallback) ?: "Image"
            }
        }
        PocketModels.RichMediaRef(0, 0, "image", label, id, revision, expiry, PocketModels.parseIsoMs(expiry), null, "", true)
    }.distinctBy { it.mediaId to it.revision }
    val nativeChildren = activity.optJSONArray("children")
    val parsedChildren = (0 until minOf(nativeChildren?.length() ?: 0, 32))
        .mapNotNull { nativeChildren?.optJSONObject(it)?.childRow() }.distinctBy { it.id }
    // Antigravity single-file edit/write tools emit top-level `hasDiff: true` with no `children[]`
    // array and accept childId="0" on /diff (gateway/adapters/history/file-diff.mjs:325, ISS-358).
    val children = if (parsedChildren.isEmpty() && activity.optBoolean("hasDiff", false)) {
        val rawTarget = (activity.opt("input") as? String)?.trim()?.takeIf(String::isNotBlank)
            ?: (activity.opt("target") as? String)?.trim()?.takeIf(String::isNotBlank)
            ?: activityId
        val rawOp = activity.optStringOrNull("op")?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val rawName = activity.optStringOrNull("name")?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val rawTool = activity.optStringOrNull("tool")?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val rawTitle = activity.optStringOrNull("title")?.trim().orEmpty()
        val syntheticOp = when {
            rawOp == "add" -> ToolActivityChildFileOp.Add
            rawOp == "write" -> ToolActivityChildFileOp.Write
            rawOp == "delete" -> ToolActivityChildFileOp.Delete
            rawOp == "move" -> ToolActivityChildFileOp.Move
            rawOp.isBlank() && rawTitle.startsWith("新建") -> ToolActivityChildFileOp.Add
            rawOp.isBlank() && (
                rawName.contains("write_file") ||
                    rawName.contains("write_to_file") ||
                    rawTool.contains("write_file") ||
                    rawTool.contains("write_to_file") ||
                    rawTitle.startsWith("写入")
                ) -> ToolActivityChildFileOp.Write
            else -> ToolActivityChildFileOp.Update
        }
        val topAdded = (activity.opt("added") as? Number)?.toInt()
        val topRemoved = (activity.opt("removed") as? Number)?.toInt()
        val parsedCounts = if (topAdded != null && topRemoved != null) {
            topAdded to topRemoved
        } else {
            parseInlineDiffLineCounts(text)
                ?: parseInlineDiffLineCounts(activity.optStringOrNull("output"))
                ?: parseInlineDiffLineCounts(activity.optStringOrNull("summary"))
        }
        listOf(
            ToolActivityChild(
                id = "0",
                kind = ToolActivityChildKind.File,
                target = rawTarget,
                fileOp = syntheticOp,
                added = parsedCounts?.first,
                removed = parsedCounts?.second,
                statusKind = if (parsedCounts != null) {
                    ToolActivityChildStatusKind.FileDiffCounts
                } else {
                    ToolActivityChildStatusKind.FileDiffUnknown
                },
                failed = false,
                hasDiff = true,
            )
        )
    } else {
        parsedChildren
    }
    val execution = parseToolExecution(activity.optJSONObject("execution"))
    return ToolActivityDetail(
        text = text,
        images = images,
        children = children,
        childrenTruncated = activity.optBoolean("childrenTruncated"),
        subagentLink = SubagentLink.fromActivity(activity),
        execution = execution,
    )
}

private val INLINE_DIFF_LINE_COUNTS_RE = Regex("""\(\+(\d+)\s*/\s*[-−](\d+)\s*lines?\)""", RegexOption.IGNORE_CASE)

internal fun parseInlineDiffLineCounts(raw: String?): Pair<Int, Int>? {
    if (raw.isNullOrBlank()) return null
    val match = INLINE_DIFF_LINE_COUNTS_RE.find(raw) ?: return null
    val added = match.groupValues.getOrNull(1)?.toIntOrNull() ?: return null
    val removed = match.groupValues.getOrNull(2)?.toIntOrNull() ?: return null
    return added to removed
}

private val imageFileInToolLabel = Regex("""\.(?:png|jpe?g|webp)(?![\p{L}\p{N}_.])""", RegexOption.IGNORE_CASE)

internal fun LiveToolActivity.hasImagePreviewHint(): Boolean =
    listOf(name, detailSummary, target).any {
        it.contains("查看图片") || it.contains("view_image", ignoreCase = true) || imageFileInToolLabel.containsMatchIn(it)
    }
