package com.lumi.agentpocket

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal sealed interface ProjectBoardListFetchResult {
    data class Updated(
        val gatewayId: String,
        val etag: String,
        val boards: List<ProjectBoardSummary>,
    ) : ProjectBoardListFetchResult

    data object NotModified : ProjectBoardListFetchResult
    data object Unavailable : ProjectBoardListFetchResult
}

internal fun buildProjectBoardDocumentPath(boardId: String, subPath: String = ""): String {
    require(isValidProjectBoardId(boardId)) { "boardId 格式无效" }
    val cleanSub = normalizeBoardSubPath(subPath)
    return if (cleanSub.isEmpty()) {
        "/api/workbench/boards/$boardId/document"
    } else {
        "/api/workbench/boards/$boardId/document?subPath=${RichMediaClient.encodeUriComponent(cleanSub)}"
    }
}

internal fun buildProjectBoardMediaResolvePath(
    boardId: String,
    relativeTarget: String,
    subPath: String = "",
): String {
    require(isValidProjectBoardId(boardId)) { "boardId 格式无效" }
    val sb = StringBuilder("/api/workbench/boards/$boardId/media?target=")
    sb.append(RichMediaClient.encodeUriComponent(relativeTarget.trim()))
    val cleanSub = normalizeBoardSubPath(subPath)
    if (cleanSub.isNotEmpty()) {
        sb.append("&subPath=").append(RichMediaClient.encodeUriComponent(cleanSub))
    }
    return sb.toString()
}

internal suspend fun fetchProjectBoards(
    context: Context,
    store: PocketStore,
    ifNoneMatch: String?,
): ProjectBoardListFetchResult = withContext(Dispatchers.IO) {
    try {
        val res = PocketHttp.requestWithEtag(context, store, "/api/workbench/boards", ifNoneMatch)
        if (res.notModified) return@withContext ProjectBoardListFetchResult.NotModified
        val body = res.body ?: return@withContext ProjectBoardListFetchResult.Unavailable
        val arr = body.optJSONArray("boards")
        val list = buildList {
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    ProjectBoardSummary.parse(arr.optJSONObject(i))?.let(::add)
                }
            }
        }
        ProjectBoardListFetchResult.Updated(
            gatewayId = body.optString("gatewayId", "").trim(),
            etag = res.etag.trim(),
            boards = list,
        )
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        ProjectBoardListFetchResult.Unavailable
    }
}

internal suspend fun bindProjectBoard(
    context: Context,
    store: PocketStore,
    request: ReaderSheetRequest.MessageMarkdownDoc,
    expectedGatewayId: String,
    title: String? = null,
    feedbackSessionId: String? = null,
): Result<ProjectBoardSummary> = withContext(Dispatchers.IO) {
    try {
        val payload = JSONObject().apply {
            put("sessionId", request.sessionId)
            put("messageId", request.messageId)
            put("refIndex", request.refIndex)
            if (request.rev.isNotBlank()) put("rev", request.rev.trim())
            if (request.subPath.isNotBlank()) put("subPath", normalizeBoardSubPath(request.subPath))
            if (!title.isNullOrBlank()) put("title", title.trim())
            if (!feedbackSessionId.isNullOrBlank()) put("feedbackSessionId", feedbackSessionId.trim())
            if (expectedGatewayId.isNotBlank()) put("expectedGatewayId", expectedGatewayId.trim())
        }
        val body = PocketHttp.request(context, store, "POST", "/api/workbench/boards", payload)
        val board = ProjectBoardSummary.parse(body.optJSONObject("board"))
            ?: return@withContext Result.failure(IllegalStateException("返回看板数据格式异常"))
        Result.success(board)
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (e: Exception) {
        Result.failure(e)
    }
}

internal suspend fun deleteProjectBoard(
    context: Context,
    store: PocketStore,
    boardId: String,
    expectedGatewayId: String,
): Result<Unit> = withContext(Dispatchers.IO) {
    try {
        require(isValidProjectBoardId(boardId)) { "boardId 格式无效" }
        val suffix = if (expectedGatewayId.isNotBlank()) {
            "?expectedGatewayId=${RichMediaClient.encodeUriComponent(expectedGatewayId.trim())}"
        } else {
            ""
        }
        PocketHttp.request(context, store, "DELETE", "/api/workbench/boards/$boardId$suffix", null)
        Result.success(Unit)
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (e: Exception) {
        Result.failure(e)
    }
}

internal suspend fun fetchProjectBoardDocument(
    context: Context,
    store: PocketStore,
    boardId: String,
    subPath: String = "",
    fallbackFileName: String = "index.html",
    ifNoneMatch: String? = null,
): ProjectBoardDocumentResult = withContext(Dispatchers.IO) {
    try {
        val path = buildProjectBoardDocumentPath(boardId, subPath)
        val res = PocketHttp.requestWithEtag(context, store, path, ifNoneMatch)
        if (res.notModified) return@withContext ProjectBoardDocumentResult.NotModified
        val body = res.body ?: return@withContext ProjectBoardDocumentResult.Unavailable(
            reason = ReaderUnavailableReason.NOT_FOUND_OR_UNSUPPORTED,
            detail = "",
            errorCode = "EMPTY_RESPONSE",
        )
        val payload = parseMarkdownDocResponse(body, fallbackFileName)
            ?: return@withContext ProjectBoardDocumentResult.Unavailable(
                reason = ReaderUnavailableReason.NOT_FOUND_OR_UNSUPPORTED,
                detail = "",
                errorCode = "INVALID_BOARD_DOCUMENT",
            )
        val boardMeta = body.optJSONObject("board")
        val contentRevision = body.optString("contentRevision", "")
            .ifBlank { boardMeta?.optString("contentRevision", "").orEmpty() }
            .ifBlank { payload.revision }
            .trim()
        val mtimeMs = body.optLong("mtimeMs", boardMeta?.optLong("mtimeMs", 0L) ?: 0L).coerceAtLeast(0L)
        val boardTitle = body.optString("title", "").trim()
            .ifBlank { boardMeta?.optString("title", "")?.trim().orEmpty() }
            .ifBlank { payload.title }
        val generation = (
            if (body.has("bindingGeneration")) body.optInt("bindingGeneration", 1)
            else boardMeta?.optInt("bindingGeneration", 1) ?: 1
            ).coerceAtLeast(1)
        val rawMediaJson = (body.optJSONArray("embeddedMedia") ?: body.optJSONObject("document")?.optJSONArray("embeddedMedia"))
            ?.toString().orEmpty()
        val rawAssetsJson = (body.optJSONArray("embeddedAssets") ?: body.optJSONObject("document")?.optJSONArray("embeddedAssets"))
            ?.toString().orEmpty()
        ProjectBoardDocumentResult.Updated(
            etag = res.etag.trim().ifBlank { contentRevision },
            contentRevision = contentRevision,
            mtimeMs = mtimeMs,
            payload = payload,
            rawEmbeddedMediaJson = rawMediaJson,
            rawEmbeddedAssetsJson = rawAssetsJson,
            boardTitle = boardTitle,
            bindingGeneration = generation,
        )
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (error: Exception) {
        if (error is PocketHttp.ApiError && (error.status == 404 || error.status == 403)) {
            val classified = classifyReaderException(error)
            return@withContext ProjectBoardDocumentResult.Revoked(
                status = error.status,
                code = classified.errorCode,
                detail = classified.detail,
            )
        }
        val classified = classifyReaderException(error)
        ProjectBoardDocumentResult.Unavailable(
            reason = classified.reason,
            detail = classified.detail,
            errorCode = classified.errorCode,
        )
    }
}

internal suspend fun fetchProjectBoardMediaRef(
    context: Context,
    store: PocketStore,
    boardId: String,
    relativeTarget: String,
    subPath: String = "",
): PocketModels.RichMediaRef? {
    val trimmed = relativeTarget.trim()
    if (!isValidProjectBoardId(boardId) || trimmed.isEmpty() || trimmed.length > 512) return null
    return withContext(Dispatchers.IO) {
        try {
            val path = buildProjectBoardMediaResolvePath(boardId, trimmed, subPath)
            val body = PocketHttp.request(context, store, "GET", path, null)
            parseSingleEmbeddedMediaRef(body.optJSONObject("media"))
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        }
    }
}
