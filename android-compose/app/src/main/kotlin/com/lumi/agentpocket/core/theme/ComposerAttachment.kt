package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

internal data class ComposerAttachment(
    val localId: String,
    val name: String,
    val previewThumb: android.graphics.Bitmap?,
    val state: String,
    val uploadProgress: Int,
    val error: String,
    val isImage: Boolean = previewThumb != null,
    val mimeType: String = "",
    val sourceUri: String = "",
    val serverId: String = "",
) {
    val supportsImagePreview: Boolean
        get() = ComposerAttachmentPreviewPolicy.canPreviewImage(
            isImage = isImage,
            mimeType = mimeType,
            name = name,
            hasThumb = previewThumb != null
        )

    val hasHighResSource: Boolean
        get() = sourceUri.isNotBlank() || serverId.isNotBlank()
}

internal object ComposerAttachmentPreviewPolicy {
    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")

    fun canPreviewImage(
        isImage: Boolean,
        mimeType: String,
        name: String,
        hasThumb: Boolean
    ): Boolean {
        if (isImage || hasThumb) return true
        val normalizedMime = mimeType.trim().lowercase()
        if (normalizedMime.startsWith("image/")) return true
        val ext = name.substringAfterLast('.', "").trim().lowercase()
        return ext.isNotEmpty() && ext in IMAGE_EXTENSIONS
    }

    fun statusBadgeText(state: String, uploadProgress: Int, error: String): String = when (state) {
        "uploading" -> if (uploadProgress > 0) "上传中 $uploadProgress%" else "上传中…"
        "ready" -> "✓ 已就绪"
        else -> PocketModels.truncate(error.ifBlank { "上传失败" }, 24)
    }

    @Composable
    fun localizedStatusBadgeText(state: String, uploadProgress: Int, error: String): String = when (state) {
        "uploading" -> if (uploadProgress > 0) {
            stringResource(R.string.attachment_status_uploading_pct, uploadProgress)
        } else {
            stringResource(R.string.attachment_status_uploading)
        }
        "ready" -> stringResource(R.string.attachment_status_ready)
        else -> PocketModels.truncate(error.ifBlank { stringResource(R.string.attachment_status_failed) }, 24)
    }
}
