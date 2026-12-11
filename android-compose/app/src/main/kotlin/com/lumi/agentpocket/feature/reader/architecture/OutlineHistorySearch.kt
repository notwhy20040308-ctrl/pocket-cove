package com.lumi.agentpocket

import kotlinx.coroutines.CancellationException

internal sealed interface OutlineHistoryResult {
    data class Loaded(val page: ChatRemoteSearchState) : OutlineHistoryResult {
        fun additionalMatches(directoryIds: Set<String>): List<ChatRemoteSearchMatch> =
            page.matches.filter { it.messageId.isNotBlank() && it.messageId !in directoryIds }
                .distinctBy { it.messageId }
    }

    data object Unavailable : OutlineHistoryResult
    data object Failed : OutlineHistoryResult
}

internal suspend fun searchOutlineHistory(
    sessionId: String,
    query: String,
    searchHistory: suspend (String) -> ChatRemoteSearchState?,
): OutlineHistoryResult = try {
    val page = searchHistory(query)
    when {
        page == null || page.unsupported -> OutlineHistoryResult.Unavailable
        page.sessionId != sessionId || !page.query.equals(query, ignoreCase = true) -> OutlineHistoryResult.Failed
        else -> OutlineHistoryResult.Loaded(page)
    }
} catch (e: CancellationException) {
    throw e
} catch (e: PocketHttp.ApiError) {
    if (e.status == 404) OutlineHistoryResult.Unavailable else OutlineHistoryResult.Failed
} catch (_: Exception) {
    OutlineHistoryResult.Failed
}
