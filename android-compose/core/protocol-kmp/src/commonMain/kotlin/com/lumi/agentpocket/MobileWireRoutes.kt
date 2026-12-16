package com.lumi.agentpocket

import io.ktor.http.encodeURLParameter

object MobileWireRoutes {
    const val HEALTH = "/api/health"
    const val COLLABORATION = "/api/device/collaboration"
    const val PLATFORMS = "/api/agents/platforms"
    const val SESSIONS = "/api/agents/sessions"
    const val TRANSPORT_CAPABILITIES = "/m/v1/json/_transport/capabilities"
    const val CURRENT_UPDATE = "/api/app/updates/current"

    fun sessions(
        limit: Int = 60,
        agent: String = "all",
        query: String? = null,
        archivedOnly: Boolean = false,
        offset: Int = 0,
        scope: String? = null,
    ): String {
        val params = buildList {
            add("limit=${limit.coerceIn(1, 300)}")
            if (offset > 0) {
                add("offset=${offset.coerceAtMost(10_000)}")
            }
            val cleanAgent = agent.trim()
            if (cleanAgent.isNotEmpty() && cleanAgent != "all") {
                add("agent=${cleanAgent.encodeURLParameter()}")
            }
            if (archivedOnly) {
                add("archived=only")
            }
            val cleanQuery = query?.trim()
            if (!cleanQuery.isNullOrEmpty()) {
                add("q=${cleanQuery.encodeURLParameter()}")
                val cleanScope = scope?.trim()
                if (!cleanScope.isNullOrEmpty()) {
                    add("scope=${cleanScope.encodeURLParameter()}")
                }
            }
        }
        return "$SESSIONS?${params.joinToString("&")}"
    }

    fun sessionArchivePath(sessionId: String): String =
        "$SESSIONS/${sessionId.encodeURLParameter()}/archive"

    fun sessionUnarchivePath(sessionId: String): String =
        "$SESSIONS/${sessionId.encodeURLParameter()}/unarchive"

    fun sessionMessagesPath(sessionId: String): String =
        "$SESSIONS/${sessionId.encodeURLParameter()}/messages"

    fun sessionMessages(
        sessionId: String,
        limit: Int = 50,
        before: String? = null,
    ): String {
        val params = buildList {
            add("limit=${limit.coerceIn(1, 50)}")
            val cleanBefore = before?.trim()
            if (!cleanBefore.isNullOrEmpty()) {
                add("before=${cleanBefore.encodeURLParameter()}")
            }
        }
        return "${sessionMessagesPath(sessionId)}?${params.joinToString("&")}"
    }

    fun markdownDocument(
        sessionId: String,
        messageId: String,
        refIndex: Int,
        rev: String = "",
    ): String {
        val encodedMessageId = messageId.encodeURLParameter()
        val base = "${sessionMessagesPath(sessionId)}?view=document&messageId=$encodedMessageId&refIndex=$refIndex"
        val cleanRev = rev.trim()
        return if (cleanRev.isNotEmpty()) {
            "$base&rev=${cleanRev.encodeURLParameter()}"
        } else {
            base
        }
    }
}
