package com.lumi.agentpocket

import android.content.Context
import com.lumi.agentpocket.core.theme.AppLanguageStore
import org.json.JSONObject

internal enum class ToolActivityChildKind { Command, File }

internal enum class ToolActivityChildFileOp { Add, Update, Delete, Move, Unknown }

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
    ToolActivityChildFileOp.Update -> "update"
    ToolActivityChildFileOp.Delete -> "delete"
    ToolActivityChildFileOp.Move -> "move"
    ToolActivityChildFileOp.Unknown -> ""
}

internal data class ToolActivityDetail(
    val text: String,
    val images: List<PocketModels.RichMediaRef>,
    val children: List<ToolActivityChild>,
    val childrenTruncated: Boolean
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
                "update" -> ToolActivityChildFileOp.Update
                "delete" -> ToolActivityChildFileOp.Delete
                "move" -> ToolActivityChildFileOp.Move
                else -> ToolActivityChildFileOp.Unknown
            }
            val added = opt("added") as? Int
            val removed = opt("removed") as? Int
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
    val children = (0 until minOf(nativeChildren?.length() ?: 0, 32))
        .mapNotNull { nativeChildren?.optJSONObject(it)?.childRow() }.distinctBy { it.id }
    return ToolActivityDetail(text, images, children, activity.optBoolean("childrenTruncated"))
}

private val imageFileInToolLabel = Regex("""\.(?:png|jpe?g|webp)(?![\p{L}\p{N}_.])""", RegexOption.IGNORE_CASE)

internal fun LiveToolActivity.hasImagePreviewHint(): Boolean =
    listOf(name, detailSummary, target).any {
        it.contains("查看图片") || it.contains("view_image", ignoreCase = true) || imageFileInToolLabel.containsMatchIn(it)
    }
