package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

import com.lumi.agentpocket.WorkbenchModels.AccountQuotaOverview
import com.lumi.agentpocket.WorkbenchModels.BillingInfo
import com.lumi.agentpocket.WorkbenchModels.CreditsInfo
import com.lumi.agentpocket.WorkbenchModels.ObservationStatus
import com.lumi.agentpocket.WorkbenchModels.PlanInfo
import com.lumi.agentpocket.WorkbenchModels.QuotaPool
import com.lumi.agentpocket.WorkbenchModels.QuotaWindow
import com.lumi.agentpocket.WorkbenchModels.SessionContextSnapshot
import com.lumi.agentpocket.WorkbenchModels.SessionDraft
import com.lumi.agentpocket.WorkbenchModels.deduplicatePools

internal object WorkbenchModelParsers {
    internal fun jsonObjectToMap(o: JSONObject): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        val it = o.keys()
        while (it.hasNext()) {
            val k = it.next()
            if (o.isNull(k)) {
                out[k] = null
            } else {
                out[k] = unwrapJson(o.opt(k))
            }
        }
        return out
    }

    private fun jsonArrayToList(a: JSONArray): List<Any?> {
        val out = ArrayList<Any?>(a.length())
        for (i in 0 until a.length()) {
            out.add(if (a.isNull(i)) null else unwrapJson(a.opt(i)))
        }
        return out
    }

    private fun unwrapJson(v: Any?): Any? = when (v) {
        null, JSONObject.NULL -> null
        is JSONObject -> jsonObjectToMap(v)
        is JSONArray -> jsonArrayToList(v)
        else -> v
    }

    private fun Map<String, Any?>.optDoubleNullable(key: String): Double? {
        val raw = this[key] ?: return null
        val d = when (raw) {
            is Number -> raw.toDouble()
            is String -> raw.trim().toDoubleOrNull()
            else -> null
        }
        return if (d == null || d.isNaN()) null else d
    }

    private fun Map<String, Any?>.optLongNullable(key: String): Long? {
        val raw = this[key] ?: return null
        return when (raw) {
            is Number -> raw.toLong()
            is String -> raw.trim().toLongOrNull()
            else -> null
        }
    }

    private fun Map<String, Any?>.optIntNullable(key: String): Int? = optLongNullable(key)?.toInt()

    internal fun Map<String, Any?>.optStringNullable(key: String): String? {
        val raw = this[key] ?: return null
        val s = raw.toString().trim()
        return s.ifEmpty { null }
    }

    @Suppress("UNCHECKED_CAST")
    internal fun Map<String, Any?>.optMap(key: String): Map<String, Any?>? = this[key] as? Map<String, Any?>

    private fun Map<String, Any?>.optList(key: String): List<Any?>? = this[key] as? List<Any?>

    fun parseAccountQuota(json: JSONObject): AccountQuotaOverview = parseAccountQuotaMap(jsonObjectToMap(json))

    fun parseAccountQuotaMap(json: Map<String, Any?>): AccountQuotaOverview {
        val planObj = json.optMap("plan")
        val plan = planObj?.optStringNullable("type")?.let { type ->
            PlanInfo(
                type = type,
                expiresAtSec = planObj.optLongNullable("expiresAt"),
                billingCycle = planObj.optStringNullable("billingCycle")
            )
        }
        val poolsArr = json.optList("quotaPools")
        val pools = mutableListOf<QuotaPool>()
        if (poolsArr != null) {
            poolsArr.forEachIndexed { i, entry ->
                @Suppress("UNCHECKED_CAST")
                val po = entry as? Map<String, Any?> ?: return@forEachIndexed
                val modelIds = po.optList("modelIds").orEmpty()
                    .mapNotNull { it?.toString()?.trim()?.ifEmpty { null } }
                val windows = po.optList("windows").orEmpty().mapNotNull { wEntry ->
                    @Suppress("UNCHECKED_CAST")
                    val wo = wEntry as? Map<String, Any?> ?: return@mapNotNull null
                    QuotaWindow(
                        durationSeconds = wo.optLongNullable("durationSeconds") ?: 0L,
                        usedPercent = wo.optDoubleNullable("usedPercent"),
                        resetsAtSec = wo.optLongNullable("resetsAt"),
                        limit = wo.optDoubleNullable("limit"),
                        remaining = wo.optDoubleNullable("remaining"),
                        unit = wo.optStringNullable("unit")
                    )
                }
                val id = po.optStringNullable("id") ?: "pool-$i"
                pools.add(
                    QuotaPool(
                        id = id,
                        name = po.optStringNullable("name") ?: id,
                        modelIds = modelIds,
                        windows = windows,
                        status = po.optStringNullable("status")?.let { ObservationStatus.parse(it) },
                        source = po.optStringNullable("source"),
                        observedAt = po.optStringNullable("observedAt")
                    )
                )
            }
        }
        val creditsObj = json.optMap("credits")
        val credits = creditsObj?.let { co ->
            val avail = co.optDoubleNullable("available")
            val reset = co.optDoubleNullable("resetAmount")
            val exp = co.optLongNullable("expiresAt")
            val unit = co.optStringNullable("unit")
            if (avail != null || reset != null || exp != null) {
                CreditsInfo(avail, reset, exp, unit, co.optStringNullable("source"))
            } else null
        }
        val billObj = json.optMap("billing")
        val billing = billObj?.let { bo ->
            val amt = bo.optDoubleNullable("amount")
            if (amt != null) {
                BillingInfo(
                    amount = amt,
                    currency = bo.optStringNullable("currency"),
                    period = bo.optStringNullable("period"),
                    source = bo.optStringNullable("source")
                )
            } else null
        }
        return AccountQuotaOverview(
            accountRef = json.optStringNullable("accountRef").orEmpty(),
            platform = json.optStringNullable("platform").orEmpty(),
            accountAlias = json.optStringNullable("accountAlias"),
            loginState = json.optStringNullable("loginState"),
            status = ObservationStatus.parse(json.optStringNullable("status") ?: "unavailable"),
            source = json.optStringNullable("source") ?: "gateway",
            observedAt = json.optStringNullable("observedAt").orEmpty(),
            plan = plan,
            quotaPools = deduplicatePools(pools),
            credits = credits,
            billing = billing,
            limitReason = json.optStringNullable("limitReason"),
            isFixture = false,
            accountEpoch = json.optStringNullable("accountEpoch")
        )
    }

    fun parseSessionContext(json: JSONObject): SessionContextSnapshot = parseSessionContextMap(jsonObjectToMap(json))

    fun parseSessionContextMap(json: Map<String, Any?>): SessionContextSnapshot {
        val perfMap = json.optMap("performance")
        val parsedPerf = SessionTelemetryModels.parsePerformanceMap(perfMap)
        val ttfbMs = parsedPerf?.ttfbMs ?: json.optLongNullable("ttfbMs")
        val charsPerSec = parsedPerf?.charsPerSec ?: json.optDoubleNullable("charsPerSec")
        return SessionContextSnapshot(
            status = ObservationStatus.parse(json.optStringNullable("status") ?: "available"),
            source = json.optStringNullable("source") ?: "gateway",
            observedAt = json.optStringNullable("observedAt").orEmpty(),
            inputTokens = json.optLongNullable("inputTokens"),
            cachedInputTokens = json.optLongNullable("cachedInputTokens"),
            outputTokens = json.optLongNullable("outputTokens"),
            contextWindowTokens = json.optLongNullable("contextWindowTokens"),
            reportedUsedPercent = json.optDoubleNullable("usedPercent"),
            compactionCount = json.optIntNullable("compactionCount"),
            lastCompactedAt = json.optStringNullable("lastCompactedAt"),
            scope = json.optStringNullable("scope") ?: "latest_request",
            ttfbMs = ttfbMs,
            charsPerSec = charsPerSec,
            requestedModelId = json.optStringNullable("requestedModelId"),
            actualModelId = json.optStringNullable("actualModelId"),
            rerouteReason = json.optStringNullable("rerouteReason"),
            isFixture = false,
            schemaVersion = json.optIntNullable("schemaVersion") ?: 1,
            telemetryRevision = json.optStringNullable("telemetryRevision"),
            inputBasis = json.optStringNullable("inputBasis"),
            indexing = (json["indexing"] as? Boolean) == true,
            freshInputTokens = json.optLongNullable("freshInputTokens"),
            occupiedTokens = json.optLongNullable("occupiedTokens"),
            compactionLimitTokens = json.optLongNullable("compactionLimitTokens"),
            modelLabel = json.optStringNullable("modelLabel"),
            thinkingEffort = json.optStringNullable("thinkingEffort"),
            calls = SessionTelemetryModels.parseCallsMap(json.optMap("calls")),
            performance = parsedPerf,
            cache = SessionTelemetryModels.parseCacheMap(json.optMap("cache")),
            totals = SessionTelemetryModels.parseTotalsMap(json.optMap("totals")),
            cost = SessionTelemetryModels.parseCostMap(json.optMap("cost")),
            availability = SessionTelemetryModels.parseAvailabilityMap(json.optMap("availability")),
            environment = SessionTelemetryModels.parseEnvironmentMap(json.optMap("environment")),
            alerts = SessionTelemetryModels.parseAlertsList(json.optList("alerts"))
        )
    }

    private fun JSONObject.optStringNullable(key: String): String? {
        if (!has(key) || isNull(key)) return null
        val s = optString(key, "").trim()
        return s.ifEmpty { null }
    }

    fun serializeDraft(draft: SessionDraft): String = JSONObject().apply {
        put("sessionId", draft.sessionId)
        put("text", draft.text)
        put("revision", draft.revision)
        put("updatedAtMs", draft.updatedAtMs)
        if (draft.pendingSubmitRevision != null) put("pendingSubmitRevision", draft.pendingSubmitRevision)
        if (draft.pendingOperationId != null) put("pendingOperationId", draft.pendingOperationId)
    }.toString()

    fun parseDraft(sessionId: String, raw: String): SessionDraft {
        if (raw.isBlank()) return SessionDraft(sessionId = sessionId)
        return try {
            val o = JSONObject(raw)
            SessionDraft(
                sessionId = sessionId,
                text = o.optString("text", ""),
                revision = o.optLong("revision", 0L),
                updatedAtMs = o.optLong("updatedAtMs", 0L),
                pendingSubmitRevision = if (o.has("pendingSubmitRevision") && !o.isNull("pendingSubmitRevision")) o.optLong("pendingSubmitRevision") else null,
                pendingOperationId = o.optStringNullable("pendingOperationId")
            )
        } catch (_: Exception) {
            SessionDraft(sessionId = sessionId)
        }
    }

    // ---- P-14 / P-15 Fixed Verification Fixtures ----

}
