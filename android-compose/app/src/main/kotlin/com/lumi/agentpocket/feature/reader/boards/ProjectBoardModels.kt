package com.lumi.agentpocket

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal const val BOARD_MEDIA_SCOPE_PREFIX = "board:"

private val BOARD_ID_REGEX = Regex("""^brd_[a-f0-9]{16}$""")

internal fun isValidProjectBoardId(raw: String?): Boolean =
    !raw.isNullOrBlank() && BOARD_ID_REGEX.matches(raw.trim())

internal fun boardMediaScopeId(boardId: String): String {
    val clean = boardId.trim()
    require(isValidProjectBoardId(clean)) { "boardId 格式无效" }
    return "$BOARD_MEDIA_SCOPE_PREFIX$clean"
}

internal fun extractBoardIdFromMediaScope(sessionId: String?): String? {
    val raw = sessionId?.trim().orEmpty()
    if (!raw.startsWith(BOARD_MEDIA_SCOPE_PREFIX)) return null
    val boardId = raw.removePrefix(BOARD_MEDIA_SCOPE_PREFIX).trim()
    return boardId.takeIf { isValidProjectBoardId(it) }
}

internal fun normalizeBoardSubPath(raw: String?): String {
    val cleaned = raw.orEmpty()
        .trim()
        .replace('\\', '/')
        .substringBefore('#')
        .substringBefore('?')
        .trimStart('/')
    if (cleaned.isEmpty()) return ""
    val out = ArrayList<String>()
    for (part in cleaned.split('/')) {
        if (part.isEmpty() || part == ".") continue
        if (part == "..") return ""
        out.add(part)
    }
    return out.joinToString("/")
}

internal data class ProjectBoardScope(
    val hostId: String,
    val trustedGatewayId: String,
    val authScope: String,
) {
    val storageKey: String by lazy {
        val raw = "${hostId.trim()}\u0000${trustedGatewayId.trim()}\u0000${authScope.trim()}"
        sha256Hex(raw)
    }

    companion object {
        internal fun createOrNull(
            hostId: String?,
            trustedGatewayId: String?,
            authScope: String?,
        ): ProjectBoardScope? {
            val h = hostId?.trim().orEmpty()
            val g = trustedGatewayId?.trim().orEmpty()
            val a = authScope?.trim().orEmpty()
            if (h.isEmpty() || g.isEmpty() || a.isEmpty()) return null
            return ProjectBoardScope(hostId = h, trustedGatewayId = g, authScope = a)
        }

        internal fun resolve(store: PocketStore, fallbackGatewayId: String = ""): ProjectBoardScope? {
            val ep = runCatching { PocketHttp.activeEndpoint(store) }.getOrNull()
            val gwId = (if (ep != null) runCatching { PocketHttp.knownGatewayId(store, ep) }.getOrDefault("") else "")
                .trim()
                .ifEmpty { fallbackGatewayId.trim() }
            val appKey = runCatching { PocketHttp.activeAppKey(store) }.getOrDefault("").trim()
            val relayInvite = runCatching { store.get("relay_invite", "") }.getOrDefault("").trim()
            if (appKey.isEmpty() && relayInvite.isEmpty()) return null
            val authHash = sha256Hex("$appKey\u0000$relayInvite")
            return createOrNull(
                hostId = store.hostId,
                trustedGatewayId = gwId,
                authScope = authHash,
            )
        }

        private fun sha256Hex(value: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(value.toByteArray(StandardCharsets.UTF_8))
            return buildString(digest.size * 2) {
                for (b in digest) {
                    append(Character.forDigit((b.toInt() ushr 4) and 0x0f, 16))
                    append(Character.forDigit(b.toInt() and 0x0f, 16))
                }
            }
        }
    }
}

internal data class ProjectBoardCoverMedia(
    val mediaId: String,
    val revision: String,
    val expiresAtMs: Long,
    val variants: List<String> = listOf("thumb", "full"),
    val aspectRatio: Float? = null,
) {
    fun toRichMediaRef(): PocketModels.RichMediaRef = PocketModels.RichMediaRef(
        0,
        0,
        "image",
        "cover",
        mediaId,
        revision,
        "",
        expiresAtMs,
        aspectRatio,
        "",
        false,
    )

    fun toJson(): JSONObject = JSONObject().apply {
        put("mediaId", mediaId)
        put("revision", revision)
        put("expiresAt", expiresAtMs)
        put("variants", JSONArray(variants))
        if (aspectRatio != null && aspectRatio.isFinite() && aspectRatio > 0f) {
            put("aspectRatio", aspectRatio.toDouble())
        }
    }

    companion object {
        fun parse(obj: JSONObject?): ProjectBoardCoverMedia? {
            if (obj == null) return null
            val mediaId = obj.optString("mediaId", "").trim()
            if (!PocketModels.RichMediaRef.isValidMediaId(mediaId)) return null
            val revision = obj.optString("revision", "").trim()
            val expiresAtMs = obj.optLong("expiresAt", obj.optLong("expiresAtMs", 0L))
            val variants = buildList {
                val arr = obj.optJSONArray("variants")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val v = arr.optString(i, "").trim().lowercase(Locale.ROOT)
                        if (v.isNotEmpty()) add(v)
                    }
                }
            }.ifEmpty { listOf("thumb", "full") }
            val ar = if (obj.has("aspectRatio") && !obj.isNull("aspectRatio")) {
                obj.optDouble("aspectRatio", Double.NaN).toFloat().takeIf { it.isFinite() && it > 0f }
            } else {
                null
            }
            return ProjectBoardCoverMedia(
                mediaId = mediaId,
                revision = revision,
                expiresAtMs = expiresAtMs,
                variants = variants,
                aspectRatio = ar,
            )
        }
    }
}

internal data class ProjectBoardSummary(
    val boardId: String,
    val projectId: String,
    val projectName: String = "",
    val title: String,
    val displayPath: String,
    val sourceSessionId: String,
    val feedbackSessionId: String,
    val pinned: Boolean,
    val available: Boolean,
    val reason: String,
    val truncated: Boolean,
    val mtimeMs: Long,
    val byteLength: Long,
    val contentRevision: String,
    val bindingGeneration: Int,
    val coverMedia: ProjectBoardCoverMedia?,
    val updatedAtMs: Long,
) {
    val effectiveUpdatedMs: Long
        get() = if (mtimeMs > 0L) mtimeMs else updatedAtMs

    val projectDisplayName: String
        get() = projectName.trim().ifEmpty { ProjectCoordinatorStore.projectDisplayName(projectId) }

    fun toReaderRequest(subPath: String = ""): ReaderSheetRequest.ProjectBoard {
        val normalizedSub = normalizeBoardSubPath(subPath)
        val effectiveFile = if (normalizedSub.isNotEmpty()) {
            extractFileBasename(normalizedSub).ifBlank { title }
        } else {
            extractFileBasename(displayPath).ifBlank { title }
        }
        return ReaderSheetRequest.ProjectBoard(
            boardId = boardId,
            projectId = projectId,
            boardTitle = title,
            sourceSessionId = sourceSessionId,
            feedbackSessionId = feedbackSessionId,
            fileName = effectiveFile,
            displayPath = displayPath,
            subPath = normalizedSub,
        )
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("boardId", boardId)
        put("projectId", projectId)
        if (projectName.isNotBlank()) put("projectName", projectName)
        put("title", title)
        put("displayPath", displayPath)
        put("sourceSessionId", sourceSessionId)
        put("feedbackSessionId", feedbackSessionId)
        put("pinned", pinned)
        put("available", available)
        put("reason", reason)
        put("truncated", truncated)
        put("mtimeMs", mtimeMs)
        put("byteLength", byteLength)
        put("contentRevision", contentRevision)
        put("bindingGeneration", bindingGeneration)
        put("updatedAt", updatedAtMs)
        if (coverMedia != null) put("coverMedia", coverMedia.toJson())
    }

    companion object {
        fun parse(obj: JSONObject?): ProjectBoardSummary? {
            if (obj == null) return null
            val boardId = obj.optString("boardId", "").trim()
            if (!isValidProjectBoardId(boardId)) return null
            val projectId = obj.optString("projectId", "").trim()
            val projectName = obj.optString("projectName", "").trim()
            val displayPath = obj.optString("displayPath", "").trim()
            val title = obj.optString("title", "").trim()
                .ifEmpty { extractFileBasename(displayPath) }
                .ifEmpty { boardId }
            return ProjectBoardSummary(
                boardId = boardId,
                projectId = projectId,
                projectName = projectName,
                title = title,
                displayPath = displayPath,
                sourceSessionId = obj.optString("sourceSessionId", "").trim(),
                feedbackSessionId = obj.optString("feedbackSessionId", "").trim(),
                pinned = obj.optBoolean("pinned", true),
                available = obj.optBoolean("available", true),
                reason = obj.optString("reason", "").trim(),
                truncated = obj.optBoolean("truncated", false),
                mtimeMs = obj.optLong("mtimeMs", 0L).coerceAtLeast(0L),
                byteLength = obj.optLong("byteLength", 0L).coerceAtLeast(0L),
                contentRevision = obj.optString("contentRevision", "").trim(),
                bindingGeneration = obj.optInt("bindingGeneration", 1).coerceAtLeast(1),
                coverMedia = ProjectBoardCoverMedia.parse(obj.optJSONObject("coverMedia")),
                updatedAtMs = obj.optLong("updatedAt", obj.optLong("updatedAtMs", 0L)).coerceAtLeast(0L),
            )
        }
    }
}

internal data class ProjectBoardCachedSnapshot(
    val scopeKey: String,
    val boardId: String,
    val bindingGeneration: Int = 1,
    val subPath: String,
    val etag: String,
    val contentRevision: String,
    val mtimeMs: Long,
    val cachedAtMs: Long,
    val payload: MarkdownDocPayload,
)

internal sealed interface ProjectBoardDocumentResult {
    data class Updated(
        val etag: String,
        val contentRevision: String,
        val mtimeMs: Long,
        val payload: MarkdownDocPayload,
        val rawEmbeddedMediaJson: String = "",
        val rawEmbeddedAssetsJson: String = "",
        val boardTitle: String,
        val bindingGeneration: Int,
    ) : ProjectBoardDocumentResult

    data object NotModified : ProjectBoardDocumentResult

    data class Revoked(
        val status: Int,
        val code: String,
        val detail: String,
    ) : ProjectBoardDocumentResult

    data class Unavailable(
        val reason: ReaderUnavailableReason,
        val detail: String,
        val errorCode: String,
    ) : ProjectBoardDocumentResult
}

internal data class ProjectBoardFeedbackTarget(
    val sessionId: String,
    val displayTitle: String,
    val isCoordinator: Boolean,
)

internal data class BoardFeedbackContext(
    val boardTitle: String,
    val projectId: String,
    val contentRevision: String = "",
    val anchorTitle: String = "",
    val mediaTitle: String = "",
    val mediaTimeSec: Int? = null,
)

internal fun resolveProjectBoardFeedbackTarget(
    projectId: String,
    feedbackSessionId: String,
    sourceSessionId: String,
    coordinators: ProjectCoordinators,
    sessions: List<PocketModels.SessionItem>,
    localBindings: Map<String, ProjectCoordinatorBinding> = emptyMap(),
): ProjectBoardFeedbackTarget? {
    val sessionsById = sessions.associateBy { it.id }
    val normalizedProject = coordinators.canonicalKey(projectId)

    fun liveTitle(sid: String, fallback: String): String =
        sessionsById[sid]?.displayTitle?.trim()?.takeIf { it.isNotEmpty() }
            ?: fallback.trim().takeIf { it.isNotEmpty() }
            ?: sid

    // 1. Prefer current same-host registered project coordinator (APM)
    val registered = (coordinators as? ProjectCoordinators.Registered)?.contacts?.get(normalizedProject)
    if (registered != null && registered.sessionId.isNotBlank()) {
        val sid = registered.sessionId.trim()
        val sess = sessionsById[sid]
        if (sess == null || (!sess.archived && sess.writable)) {
            return ProjectBoardFeedbackTarget(
                sessionId = sid,
                displayTitle = liveTitle(sid, registered.sessionTitle),
                isCoordinator = true,
            )
        }
    }

    // 2. Local persisted coordinator binding for the project
    val localBound = localBindings[normalizedProject]
    if (localBound != null && localBound.sessionId.isNotBlank()) {
        val sid = localBound.sessionId.trim()
        val sess = sessionsById[sid]
        if (sess == null || (!sess.archived && sess.writable)) {
            return ProjectBoardFeedbackTarget(
                sessionId = sid,
                displayTitle = liveTitle(sid, localBound.sessionTitle),
                isCoordinator = true,
            )
        }
    }

    // 3. Explicit feedbackSessionId on the board (if still non-archived & writable)
    val explicitFeedback = feedbackSessionId.trim()
    if (explicitFeedback.isNotEmpty()) {
        val sess = sessionsById[explicitFeedback]
        if (sess != null && !sess.archived && sess.writable) {
            return ProjectBoardFeedbackTarget(
                sessionId = explicitFeedback,
                displayTitle = liveTitle(explicitFeedback, ""),
                isCoordinator = false,
            )
        }
    }

    // 4. Writable sourceSessionId fallback (must exist, non-archived & writable)
    val sourceSid = sourceSessionId.trim()
    if (sourceSid.isNotEmpty()) {
        val sess = sessionsById[sourceSid]
        if (sess != null && !sess.archived && sess.writable) {
            return ProjectBoardFeedbackTarget(
                sessionId = sourceSid,
                displayTitle = liveTitle(sourceSid, ""),
                isCoordinator = false,
            )
        }
    }

    return null
}

internal fun formatBoardFeedbackDraft(context: BoardFeedbackContext): String {
    val title = context.boardTitle.trim().ifEmpty { "项目看板" }
    val parts = ArrayList<String>()
    val anchor = context.anchorTitle.trim()
    if (anchor.isNotEmpty()) {
        parts.add(anchor)
    }
    val media = context.mediaTitle.trim()
    if (media.isNotEmpty()) {
        val timeText = context.mediaTimeSec?.takeIf { it >= 0 }?.let(::formatBoardPlaybackTime)
        parts.add(if (timeText != null) "$media @ $timeText" else media)
    } else if (context.mediaTimeSec != null && context.mediaTimeSec >= 0) {
        parts.add("播放进度 ${formatBoardPlaybackTime(context.mediaTimeSec)}")
    }
    val rev = context.contentRevision.trim().take(8)
    if (rev.isNotEmpty()) {
        parts.add("版 $rev")
    }
    val detail = if (parts.isNotEmpty()) "（${parts.joinToString(" · ")}）" else ""
    return "【看板反馈】$title$detail："
}

internal fun mergeBoardFeedbackDraft(existingDraft: String, snippet: String): String {
    val cleanSnippet = snippet.trim()
    if (cleanSnippet.isEmpty()) return existingDraft
    val trimmedExisting = existingDraft.trimEnd()
    if (trimmedExisting.isEmpty()) return cleanSnippet
    if (trimmedExisting.contains(cleanSnippet)) return existingDraft
    return "$trimmedExisting\n\n$cleanSnippet"
}

internal fun formatBoardPlaybackTime(totalSec: Int): String {
    val clamped = totalSec.coerceAtLeast(0)
    val mins = clamped / 60
    val secs = clamped % 60
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}
