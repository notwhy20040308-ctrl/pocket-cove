package com.lumi.agentpocket

import org.json.JSONObject
import java.security.MessageDigest

/**
 * Pure content-addressed SHA-256 attachment dedup cache helper (`ISS-006`).
 * Prevents re-uploading byte-identical images/files within the same session (12h TTL).
 */
object AttachmentDedupCache {
    const val DEFAULT_TTL_MS: Long = 12L * 3600L * 1000L

    data class CachedEntry(
        val serverId: String,
        val serverObj: JSONObject,
        val byteLength: Long,
        val mimeType: String,
        val savedAtMs: Long
    )

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(Character.forDigit((b.toInt() and 0xff) ushr 4, 16))
            sb.append(Character.forDigit(b.toInt() and 0x0f, 16))
        }
        return sb.toString()
    }

    fun storeKey(sessionId: String, sha256Hex: String): String =
        "att_dedup:${sessionId.trim()}:${sha256Hex.take(24)}"

    fun encode(serverId: String, serverObj: JSONObject, byteLength: Long, mimeType: String, savedAtMs: Long): String =
        JSONObject().apply {
            put("serverId", serverId)
            put("serverObj", serverObj)
            put("byteLength", byteLength)
            put("mimeType", mimeType)
            put("savedAtMs", savedAtMs)
        }.toString()

    fun parseValid(
        raw: String?,
        expectedBytes: Long,
        expectedMime: String,
        nowMs: Long,
        ttlMs: Long = DEFAULT_TTL_MS
    ): CachedEntry? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return runCatching {
            val obj = JSONObject(trimmed)
            val savedAt = obj.optLong("savedAtMs", 0L)
            if (savedAt <= 0L || nowMs - savedAt > ttlMs || nowMs < savedAt - 60_000L) return null
            val srvId = obj.optString("serverId", "").trim()
            val srvObj = obj.optJSONObject("serverObj") ?: return null
            val len = obj.optLong("byteLength", -1L)
            val mime = obj.optString("mimeType", "").trim()
            if (srvId.isEmpty() || len != expectedBytes || !mime.equals(expectedMime.trim(), ignoreCase = true)) {
                return null
            }
            CachedEntry(
                serverId = srvId,
                serverObj = srvObj,
                byteLength = len,
                mimeType = mime,
                savedAtMs = savedAt
            )
        }.getOrNull()
    }
}
