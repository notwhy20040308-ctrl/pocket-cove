package com.lumi.agentpocket

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.UUID

internal class BacklogAttachmentUploader(
    private val appContext: Context,
    private val store: PocketStore,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<AgentPocketUiState>,
    private val target: WorkbenchTarget,
    private val showToast: (String) -> Unit
) {
    private fun resolveAttachmentHostSessionId(): String? {
        val active = state.value.activeSession?.id?.takeIf { it.isNotBlank() && !it.startsWith("fixture:") }
        if (active != null) return active
        val preferred = state.value.sessions.firstOrNull {
            !it.id.startsWith("fixture:") && it.agent in setOf("codex", "antigravity")
        }?.id
        return preferred ?: state.value.sessions.firstOrNull { !it.id.startsWith("fixture:") }?.id
    }

    fun uploadIssueAttachment(
        uri: Uri,
        preferImage: Boolean,
        onProgress: (Int) -> Unit = {},
        onDone: (PendingAttachmentItem?, String?) -> Unit
    ) {
        val hostSid = resolveAttachmentHostSessionId()
        if (hostSid == null) {
            val msg = appContext.localizedString(R.string.hub_att_no_session)
            showToast(msg)
            onDone(null, msg)
            return
        }
        val mime = appContext.contentResolver.getType(uri) ?: if (preferImage) "image/jpeg" else "application/octet-stream"
        var name = if (preferImage) "issue-screenshot.jpg" else "issue-file.bin"
        try {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0) ?: name
            }
        } catch (_: Exception) {
        }
        val isImage = mime.startsWith("image/") || preferImage
        val localId = UUID.randomUUID().toString()
        scope.launch(Dispatchers.IO) {
            try {
                val rawBytes = appContext.contentResolver.openInputStream(uri)?.use { input ->
                    val buf = ByteArrayOutputStream()
                    val chunk = ByteArray(16384)
                    var n: Int
                    while (input.read(chunk).also { n = it } != -1) {
                        buf.write(chunk, 0, n)
                        if (buf.size() > 20 * 1024 * 1024) throw Exception(appContext.localizedString(R.string.hub_att_too_large))
                    }
                    buf.toByteArray()
                } ?: throw Exception(appContext.localizedString(R.string.hub_att_cannot_read))

                val prepared = if (isImage) PocketAttachmentClient.optimizeImageForUpload(rawBytes, mime, name) else null
                val bytes = prepared?.bytes ?: rawBytes
                val effectiveMime = prepared?.mimeType ?: mime
                val effectiveName = prepared?.fileName ?: name
                val thumb = if (isImage) PocketAttachmentClient.decodeSampledBitmap(bytes, 180) else null

                val digest = AttachmentDedupCache.sha256Hex(bytes)
                val dedupKey = AttachmentDedupCache.storeKey("${target.cacheOwner}:$hostSid", digest)
                val cached = AttachmentDedupCache.parseValid(
                    raw = store.get(dedupKey, ""),
                    expectedBytes = bytes.size.toLong(),
                    expectedMime = effectiveMime,
                    nowMs = System.currentTimeMillis()
                )
                if (cached != null) {
                    PocketAttachmentClient.cacheAttachmentBytes(appContext, cached.serverId, bytes)
                    val readyItem = PendingAttachmentItem(
                        localId = localId,
                        name = effectiveName,
                        mimeType = effectiveMime,
                        size = bytes.size.toLong(),
                        isImage = isImage,
                        sourceUri = uri,
                        cachedBytes = bytes,
                        previewThumb = thumb,
                        serverId = cached.serverId,
                        serverObj = cached.serverObj,
                        state = "ready",
                        uploadProgress = 100
                    )
                    showToast(appContext.localizedString(R.string.hub_att_reused_cache))
                    ensureActive()
                    onDone(readyItem, null)
                    return@launch
                }

                val res = PocketAttachmentClient.uploadAttachment(
                    appContext, store, localId, effectiveName, effectiveMime, hostSid, bytes, target.endpoint, target.gatewayId, target.mode
                ) { received, total ->
                    val pct = if (total > 0) (received * 100 / total).coerceIn(0, 100) else 0
                    ensureActive()
                    onProgress(pct)
                }
                val att = res.optJSONObject("attachment") ?: res
                val srvId = att.optString("id", "")
                if (srvId.isEmpty()) throw Exception(appContext.localizedString(R.string.hub_att_missing_id))
                PocketAttachmentClient.cacheAttachmentBytes(appContext, srvId, bytes)
                val normalizedAtt = JSONObject(att.toString()).apply {
                    if (optString("id").isEmpty()) put("id", srvId)
                    if (optString("name").isEmpty()) put("name", effectiveName)
                    if (optString("mediaType").isEmpty()) put("mediaType", effectiveMime)
                    if (optString("kind").isEmpty()) put("kind", if (isImage) "image" else "file")
                    val attUrl = optString("url").ifBlank { "/api/attachments/$srvId" }
                    put("url", attUrl)
                    if (isImage && optString("thumbUrl").isEmpty()) put("thumbUrl", "$attUrl?thumb=1")
                }
                store.put(
                    dedupKey,
                    AttachmentDedupCache.encode(srvId, normalizedAtt, bytes.size.toLong(), effectiveMime, System.currentTimeMillis())
                )
                val readyItem = PendingAttachmentItem(
                    localId = localId,
                    name = effectiveName,
                    mimeType = effectiveMime,
                    size = bytes.size.toLong(),
                    isImage = isImage,
                    sourceUri = uri,
                    cachedBytes = bytes,
                    previewThumb = thumb,
                    serverId = srvId,
                    serverObj = normalizedAtt,
                    state = "ready",
                    uploadProgress = 100
                )
                ensureActive()
                onDone(readyItem, null)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                val err = e.message ?: appContext.localizedString(R.string.attachment_status_failed)
                showToast(appContext.localizedString(R.string.hub_att_upload_failed, err))
                onDone(null, err)
            }
        }
    }
}
