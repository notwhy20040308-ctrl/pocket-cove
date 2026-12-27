package com.lumi.agentpocket

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * Domain controller for pending composer attachment selection, chunked upload, and retry.
 */
internal class AttachmentController(
    private val appContext: Context,
    private val store: PocketStore,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<AgentPocketUiState>,
    private val showToast: (String) -> Unit
) {
    fun pickAttachment(uri: Uri, preferImage: Boolean) {
        val sid = state.value.activeSession?.id ?: return
        if (!canAcceptMoreAttachments(state.value.pendingAttachmentsFor(sid).size)) {
            showToast(MAX_ATTACHMENTS_PICK_TOAST)
            return
        }
        val rawMime = appContext.contentResolver.getType(uri) ?: if (preferImage) "image/jpeg" else "application/octet-stream"
        var name = if (preferImage) "image.jpg" else "file.bin"
        try {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0) ?: name
            }
        } catch (_: Exception) {
        }
        val mime = normalizeUploadedAttachmentMime(rawMime, name)
        val item = PendingAttachmentItem(
            name = name,
            mimeType = mime,
            isImage = mime.startsWith("image/") || preferImage,
            sourceUri = uri
        )
        var added = false
        mutateSessionAttachments(sid) { list ->
            if (!canAcceptMoreAttachments(list.size)) {
                added = false
                list
            } else {
                added = true
                list + item
            }
        }
        if (!added) {
            showToast(MAX_ATTACHMENTS_PICK_TOAST)
            return
        }
        uploadPendingItem(sid, item)
    }

    fun retryAttachment(localId: String) {
        val sid = state.value.activeSession?.id ?: return
        val item = state.value.pendingAttachmentsFor(sid).firstOrNull { it.localId == localId } ?: return
        if (item.state == "uploading") return
        val reset = item.copy(state = "uploading", error = "")
        updateAttachment(sid, localId) { reset }
        uploadPendingItem(sid, reset, forceFresh = true)
    }

    fun removeAttachment(localId: String) {
        val sid = state.value.activeSession?.id ?: return
        mutateSessionAttachments(sid) { list -> list.filterNot { a -> a.localId == localId } }
    }

    private fun uploadPendingItem(sid: String, item: PendingAttachmentItem, forceFresh: Boolean = false) {
        scope.launch(Dispatchers.IO) {
            try {
                val rawBytes = item.cachedBytes ?: run {
                    val uri = item.sourceUri ?: throw Exception("无法重新读取原文件，请重新选择")
                    appContext.contentResolver.openInputStream(uri)?.use { input ->
                        val buf = ByteArrayOutputStream()
                        val chunk = ByteArray(16384)
                        var n: Int
                        while (input.read(chunk).also { n = it } != -1) {
                            buf.write(chunk, 0, n)
                            if (buf.size() > 20 * 1024 * 1024) throw Exception("单文件上限 20MB")
                        }
                        buf.toByteArray()
                    } ?: throw Exception("无法读取所选文件")
                }

                val prepared = if (item.isImage) {
                    PocketAttachmentClient.optimizeImageForUpload(rawBytes, item.mimeType, item.name)
                } else null
                val bytes = prepared?.bytes ?: rawBytes
                val effectiveMime = prepared?.mimeType ?: item.mimeType
                val effectiveName = prepared?.fileName ?: item.name

                val thumb = item.previewThumb ?: if (item.isImage) PocketAttachmentClient.decodeSampledBitmap(bytes, 180) else null
                updateAttachment(sid, item.localId) {
                    it.copy(
                        name = effectiveName,
                        mimeType = effectiveMime,
                        size = bytes.size.toLong(),
                        cachedBytes = bytes,
                        previewThumb = thumb,
                        uploadProgress = 0
                    )
                }

                val digest = AttachmentDedupCache.sha256Hex(bytes)
                val dedupKey = AttachmentDedupCache.storeKey(sid, digest)
                if (!forceFresh) {
                    val cached = AttachmentDedupCache.parseValid(
                        raw = store.get(dedupKey, ""),
                        expectedBytes = bytes.size.toLong(),
                        expectedMime = effectiveMime,
                        nowMs = System.currentTimeMillis()
                    )
                    if (cached != null) {
                        PocketAttachmentClient.cacheAttachmentBytes(appContext.cacheDir, store.hostId, cached.serverId, bytes)
                        val isDup = commitReadyOrDropDuplicate(sid, item.localId, cached.serverId, cached.serverObj)
                        showToast(if (isDup) DUPLICATE_ATTACHMENT_TOAST else "已复用相同文件缓存（免重复上传）")
                        return@launch
                    }
                }

                val res = PocketAttachmentClient.uploadAttachment(
                    appContext, store, item.localId, effectiveName, effectiveMime, sid, bytes
                ) { received, total ->
                    val pct = if (total > 0) (received * 100 / total).coerceIn(0, 100) else 0
                    updateAttachment(sid, item.localId) { it.copy(uploadProgress = pct) }
                }
                val att = res.optJSONObject("attachment") ?: res
                val srvId = att.optString("id", "")
                if (srvId.isEmpty()) throw Exception("网关未返回附件编号")
                PocketAttachmentClient.cacheAttachmentBytes(appContext.cacheDir, store.hostId, srvId, bytes)
                val normalizedAtt = JSONObject(att.toString()).apply {
                    if (optString("id").isEmpty()) put("id", srvId)
                    if (optString("name").isEmpty()) put("name", item.name)
                    if (optString("mediaType").isEmpty()) put("mediaType", item.mimeType)
                    if (optString("kind").isEmpty()) put("kind", if (item.isImage) "image" else "file")
                    val attUrl = optString("url").ifBlank { "/api/attachments/$srvId" }
                    put("url", attUrl)
                    if (item.isImage && optString("thumbUrl").isEmpty()) put("thumbUrl", "$attUrl?thumb=1")
                }
                store.put(
                    dedupKey,
                    AttachmentDedupCache.encode(srvId, normalizedAtt, bytes.size.toLong(), effectiveMime, System.currentTimeMillis())
                )
                val isDup = commitReadyOrDropDuplicate(sid, item.localId, srvId, normalizedAtt)
                if (isDup) {
                    showToast(DUPLICATE_ATTACHMENT_TOAST)
                }
            } catch (e: Exception) {
                val err = e.message ?: "上传失败"
                updateAttachment(sid, item.localId) { it.copy(state = "error", error = err) }
                showToast("附件上传失败：$err")
            }
        }
    }

    private fun commitReadyOrDropDuplicate(
        sid: String,
        localId: String,
        serverId: String,
        serverObj: JSONObject?
    ): Boolean {
        var wasDuplicate = false
        mutateSessionAttachments(sid) { list ->
            if (list.none { it.localId == localId }) {
                wasDuplicate = false
                list
            } else if (hasDuplicateServerId(list, serverId, excludingLocalId = localId)) {
                wasDuplicate = true
                list.filterNot { it.localId == localId }
            } else {
                wasDuplicate = false
                list.map {
                    if (it.localId == localId) {
                        it.copy(
                            serverId = serverId,
                            serverObj = serverObj,
                            state = "ready",
                            uploadProgress = 100,
                            error = ""
                        )
                    } else it
                }
            }
        }
        return wasDuplicate
    }

    private fun updateAttachment(
        sid: String,
        localId: String,
        transform: (PendingAttachmentItem) -> PendingAttachmentItem
    ) {
        mutateSessionAttachments(sid) { list ->
            if (list.none { it.localId == localId }) list
            else list.map { if (it.localId == localId) transform(it) else it }
        }
    }

    private fun mutateSessionAttachments(
        sid: String,
        transform: (List<PendingAttachmentItem>) -> List<PendingAttachmentItem>
    ) {
        state.update { st ->
            val current = if (st.activeSession?.id == sid) {
                st.pendingAttachments
            } else {
                st.pendingAttachmentsBySession[sid].orEmpty()
            }
            val updated = transform(current)
            val nextMap = if (updated.isEmpty()) {
                st.pendingAttachmentsBySession - sid
            } else {
                st.pendingAttachmentsBySession + (sid to updated)
            }
            st.copy(
                pendingAttachmentsBySession = nextMap,
                pendingAttachments = if (st.activeSession?.id == sid) updated else st.pendingAttachments
            )
        }
    }

    companion object {
        const val MAX_ATTACHMENTS_PER_MESSAGE = 8
        internal const val MAX_ATTACHMENTS_PICK_TOAST = "单条消息最多支持 8 个附件"
        internal const val DUPLICATE_ATTACHMENT_TOAST = "该附件已在待发列表中"
        internal const val FAILED_ATTACHMENT_BLOCK_TOAST = "存在上传失败的附件，请先重试或移除"
        internal const val MAX_ATTACHMENTS_SUBMIT_TOAST = "单条消息最多附带 8 个附件"

        internal data class SubmitAttachmentValidation(
            val readyAttachments: List<PendingAttachmentItem>,
            val blockingError: String? = null
        )

        internal fun canAcceptMoreAttachments(currentCount: Int): Boolean =
            currentCount < MAX_ATTACHMENTS_PER_MESSAGE

        internal fun hasDuplicateServerId(
            existing: List<PendingAttachmentItem>,
            candidateServerId: String,
            excludingLocalId: String
        ): Boolean {
            val normalized = candidateServerId.trim()
            if (normalized.isEmpty()) return false
            return existing.any {
                it.localId != excludingLocalId &&
                    it.serverId.trim() == normalized
            }
        }

        internal fun validateForSubmit(
            attachments: List<PendingAttachmentItem>
        ): SubmitAttachmentValidation {
            if (attachments.any { it.state == "uploading" }) {
                return SubmitAttachmentValidation(
                    readyAttachments = emptyList(),
                    blockingError = "附件正在上传，请稍候…"
                )
            }
            if (attachments.any { it.state == "error" }) {
                return SubmitAttachmentValidation(
                    readyAttachments = emptyList(),
                    blockingError = FAILED_ATTACHMENT_BLOCK_TOAST
                )
            }
            val dedupedReady = LinkedHashMap<String, PendingAttachmentItem>()
            for (att in attachments) {
                val attServerId = att.serverId.trim()
                if (att.state == "ready" && attServerId.isNotEmpty() && !dedupedReady.containsKey(attServerId)) {
                    dedupedReady[attServerId] = att
                }
            }
            val readyList = dedupedReady.values.toList()
            if (readyList.size > MAX_ATTACHMENTS_PER_MESSAGE) {
                return SubmitAttachmentValidation(
                    readyAttachments = emptyList(),
                    blockingError = MAX_ATTACHMENTS_SUBMIT_TOAST
                )
            }
            return SubmitAttachmentValidation(readyAttachments = readyList, blockingError = null)
        }
    }
}
