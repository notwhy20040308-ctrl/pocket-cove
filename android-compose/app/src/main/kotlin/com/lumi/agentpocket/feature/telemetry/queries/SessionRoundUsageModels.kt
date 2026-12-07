package com.lumi.agentpocket

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.longOrNull
import org.json.JSONObject
import java.net.URLEncoder
import java.time.Instant
import java.util.Locale

internal const val MAIN_ROUND_AGENT = "main"

internal enum class RoundUsagePart(val query: String, val field: String, val before: String) {
    Rounds("rounds", "roundsPage", "beforeRound"),
    Agents("roundAgents", "roundAgentsPage", "beforeAgent")
}

internal enum class RoundPageStatus { Ready, Building, Partial, Unsupported, Unavailable }

@Serializable
internal data class RoundMetric(val value: Long?, val basis: String) {
    fun display(partial: (String) -> String): String {
        val number = value?.takeIf { it >= 0 }?.let { String.format(Locale.getDefault(), "%,d", it) } ?: return "—"
        return when (basis) {
            "measured" -> number
            "estimated" -> "≈$number"
            "partial" -> partial(number)
            else -> "—"
        }
    }
}

@Serializable
internal data class UsageRound(
    val epochId: String,
    val turnId: String,
    val ordinal: Int,
    val continuation: Boolean = false,
    val title: String = "",
    val lastActiveAt: String? = null,
    val status: String = "unknown",
    val metrics: Map<String, RoundMetric> = emptyMap()
) {
    val key: String get() = "round:${epochId.length}:$epochId$turnId"
}

@Serializable
internal data class RoundAgent(val agentId: String, val kind: String, val label: String, val lastActiveAt: String? = null) {
    val activity: Instant? get() = lastActiveAt?.let { runCatching { Instant.parse(it) }.getOrNull() }
}

@Serializable
internal data class RoundEpoch(val epochId: String, val startedAt: String? = null, val inheritedTokens: RoundMetric? = null)

@Serializable
private data class RoundWirePage<T>(
    val schemaVersion: Int,
    val status: String,
    val revision: String? = null,
    val next: String? = null,
    val currentEpochId: String? = null,
    val items: List<T>,
    val epochs: List<JsonObject> = emptyList()
)

@Serializable
internal data class RoundUsagePage(
    val revision: String?,
    val next: String?,
    val rounds: List<UsageRound> = emptyList(),
    val agents: List<RoundAgent> = emptyList(),
    val epochs: List<RoundEpoch> = emptyList(),
    val currentEpochId: String? = null
)

@Serializable
internal data class RoundCachedPage(val before: String?, val etag: String, val page: RoundUsagePage)

@Serializable
internal data class RoundUsageSnapshot(val pages: List<RoundCachedPage>, val updatedAt: Long) {
    val revision get() = pages.first().page.revision
    val next get() = pages.last().page.next
    fun content(): RoundUsagePage = RoundUsagePage(
        revision = revision,
        next = next,
        rounds = pages.flatMap { it.page.rounds }.distinctBy { it.key },
        agents = pages.flatMap { it.page.agents }.distinctBy { it.agentId },
        epochs = pages.flatMap { it.page.epochs }.distinctBy { it.epochId },
        // Preserve head-page currentEpochId so loading older history pages never overwrites current epoch
        currentEpochId = pages.firstOrNull()?.page?.currentEpochId?.takeIf { it.isNotBlank() }
    )
}

internal data class RoundUsageResponse(
    val status: RoundPageStatus,
    val page: RoundUsagePage? = null,
    val etag: String = ""
)

internal val roundUsageJson = Json { ignoreUnknownKeys = true }

internal fun parseRoundUsageResponse(
    body: JSONObject,
    sessionId: String,
    agentScope: String,
    part: RoundUsagePart,
    etag: String
): RoundUsageResponse {
    val raw = body.optJSONObject(part.field) ?: return RoundUsageResponse(RoundPageStatus.Unsupported)
    if (raw.optInt("schemaVersion") != 1) return RoundUsageResponse(RoundPageStatus.Unsupported)
    require(body.optString("sessionId") == sessionId)
    if (part == RoundUsagePart.Rounds) require(body.optString("agentScope") == agentScope)
    val status = when (raw.optString("status")) {
        "ready" -> RoundPageStatus.Ready
        "building" -> RoundPageStatus.Building
        "partial" -> RoundPageStatus.Partial
        "unsupported" -> RoundPageStatus.Unsupported
        else -> RoundPageStatus.Unavailable
    }
    if (status == RoundPageStatus.Unsupported || status == RoundPageStatus.Unavailable) return RoundUsageResponse(status)
    val page = when (part) {
        RoundUsagePart.Rounds -> roundUsageJson.decodeFromString<RoundWirePage<UsageRound>>(raw.toString()).let {
            require(it.items.all { row -> row.epochId.isNotBlank() && row.turnId.isNotBlank() && row.ordinal > 0 })
            RoundUsagePage(
                revision = it.revision,
                next = it.next,
                rounds = it.items,
                epochs = it.epochs.map(::readRoundEpoch),
                currentEpochId = it.currentEpochId?.takeIf { id -> id.isNotBlank() }
            )
        }
        RoundUsagePart.Agents -> roundUsageJson.decodeFromString<RoundWirePage<RoundAgent>>(raw.toString()).let {
            require(it.items.all { agent ->
                agent.agentId.isNotBlank() && (agent.kind == "main" && agent.agentId == MAIN_ROUND_AGENT ||
                    agent.kind == "subagent" && agent.agentId != MAIN_ROUND_AGENT)
            })
            RoundUsagePage(it.revision, it.next, agents = it.items)
        }
    }
    require(status != RoundPageStatus.Ready || !page.revision.isNullOrBlank())
    require(page.next == null || page.next.isNotBlank())
    return RoundUsageResponse(status, page, etag)
}

private fun readRoundEpoch(raw: JsonObject): RoundEpoch {
    val id = (raw["epochId"] as? JsonPrimitive)?.content.orEmpty()
    require(id.isNotBlank())
    val startedAt = (raw["startedAt"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    val inherited = when (val value = raw["inheritedTokens"]) {
        is JsonObject -> roundUsageJson.decodeFromJsonElement<RoundMetric>(value)
        is JsonPrimitive -> value.longOrNull?.takeIf { it >= 0 }?.let { RoundMetric(it, "measured") }
        else -> null
    }
    return RoundEpoch(id, startedAt, inherited)
}

internal fun roundUsagePath(sessionId: String, part: RoundUsagePart, agentScope: String, before: String?): String {
    fun encode(value: String) = URLEncoder.encode(value, "UTF-8")
    return buildString {
        append("/api/agents/sessions/${encode(sessionId)}/telemetry?include=${part.query}")
        if (part == RoundUsagePart.Rounds) append("&agentScope=${encode(agentScope)}")
        if (before != null) append("&${part.before}=${encode(before)}")
    }
}

internal fun recentRoundAgents(agents: List<RoundAgent>): List<RoundAgent> = agents
    .filter { it.kind == "subagent" && it.activity != null }
    .sortedWith(compareByDescending<RoundAgent> { it.activity }.thenBy { it.agentId })
    .take(3)
