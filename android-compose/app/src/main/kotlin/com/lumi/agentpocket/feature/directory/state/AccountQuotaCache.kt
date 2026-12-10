package com.lumi.agentpocket

import com.lumi.agentpocket.WorkbenchModels.AccountQuotaOverview
import com.lumi.agentpocket.WorkbenchModels.BillingInfo
import com.lumi.agentpocket.WorkbenchModels.CreditsInfo
import com.lumi.agentpocket.WorkbenchModels.ObservationStatus
import com.lumi.agentpocket.WorkbenchModels.PlanInfo
import com.lumi.agentpocket.WorkbenchModels.QuotaPool
import com.lumi.agentpocket.WorkbenchModels.QuotaWindow
import java.time.Instant
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

internal enum class HomeQuotaEmptyStatus {
    NONE,
    SIGNED_OUT,
    UNSUPPORTED,
    OFFLINE_NO_CACHE,
    SYNCING,
    NO_READING_YET,
}

/**
 * Pure JVM-testable persistence, gateway/account scoping, TTL expiration, and merge policy
 * for Home and Chat account quota snapshots (`ISS-387`).
 */
internal object AccountQuotaCache {
    const val STORE_KEY: String = "account_quota_cache_v1"
    const val SCHEMA_VERSION: Int = 1
    const val QUOTA_TTL_MS: Long = 86_400_000L
    const val MAX_FUTURE_CLOCK_SKEW_MS: Long = 300_000L

    data class DecodeResult(
        val accounts: Map<String, AccountQuotaOverview>,
        val needsPrune: Boolean,
    )

    fun parseObservedAtMs(observedAt: String): Long? {
        val trimmed = observedAt.trim()
        if (trimmed.isEmpty()) return null
        return runCatching { Instant.parse(trimmed).toEpochMilli() }.getOrNull()
    }

    fun isWithinQuotaTtl(
        observedAt: String,
        nowMs: Long,
        ttlMs: Long = QUOTA_TTL_MS,
    ): Boolean {
        val obsMs = parseObservedAtMs(observedAt) ?: return false
        val ageMs = nowMs - obsMs
        return ageMs in -MAX_FUTURE_CLOCK_SKEW_MS until ttlMs
    }

    fun hasDisplayableReading(account: AccountQuotaOverview): Boolean {
        if (account.isFixture || account.isSignedOut || account.status == ObservationStatus.UNSUPPORTED) {
            return false
        }
        val ref = account.accountRef.trim()
        if (ref.isEmpty() || ref.startsWith("demo:", ignoreCase = true)) return false
        return WorkbenchModels.selectLowestApplicableWindow(account, null) != null ||
            account.billing?.amount != null
    }

    fun isCacheableReading(
        account: AccountQuotaOverview,
        nowMs: Long,
        ttlMs: Long = QUOTA_TTL_MS,
    ): Boolean = hasDisplayableReading(account) && isWithinQuotaTtl(account.observedAt, nowMs, ttlMs)

    fun mergeAccountQuota(
        previous: AccountQuotaOverview?,
        incoming: AccountQuotaOverview?,
        nowMs: Long = System.currentTimeMillis(),
    ): AccountQuotaOverview? {
        val alignedPrevious = previous?.takeIf { prev ->
            incoming == null ||
                prev.accountRef.isBlank() ||
                incoming.accountRef.isBlank() ||
                prev.accountRef == incoming.accountRef
        }
        if (incoming?.isSignedOut == true || incoming?.status == ObservationStatus.UNSUPPORTED) {
            return incoming
        }
        val prior = alignedPrevious?.takeIf { prev ->
            !prev.isFixture &&
                !prev.isSignedOut &&
                prev.status != ObservationStatus.UNSUPPORTED &&
                (incoming?.accountEpoch == null || incoming.accountEpoch == prev.accountEpoch)
        }
        if (incoming != null && hasDisplayableReading(incoming)) {
            if (incoming.status == ObservationStatus.STALE && !isWithinQuotaTtl(incoming.observedAt, nowMs)) {
                return incoming.copy(
                    status = ObservationStatus.UNAVAILABLE,
                    quotaPools = emptyList(),
                    billing = null,
                )
            }
            val priorMs = prior?.let { parseObservedAtMs(it.observedAt) } ?: 0L
            val incomingMs = parseObservedAtMs(incoming.observedAt) ?: 0L
            if (prior != null && hasDisplayableReading(prior) && priorMs > incomingMs && isWithinQuotaTtl(prior.observedAt, nowMs)) {
                return prior
            }
            return incoming
        }
        if (prior != null && hasDisplayableReading(prior) && isWithinQuotaTtl(prior.observedAt, nowMs)) {
            return prior.copy(status = ObservationStatus.STALE)
        }
        if (incoming == null) {
            if (alignedPrevious?.isSignedOut == true || alignedPrevious?.status == ObservationStatus.UNSUPPORTED) {
                return alignedPrevious
            }
            return null
        }
        return incoming.copy(
            status = ObservationStatus.UNAVAILABLE,
            quotaPools = emptyList(),
            billing = null,
        )
    }

    fun mergeDirectoryAccounts(
        current: Map<String, AccountQuotaOverview>,
        incoming: Map<String, AccountQuotaOverview>,
        nowMs: Long = System.currentTimeMillis(),
    ): Map<String, AccountQuotaOverview> {
        val refs = LinkedHashSet<String>(current.size + incoming.size).apply {
            addAll(current.keys)
            addAll(incoming.keys)
        }
        val out = LinkedHashMap<String, AccountQuotaOverview>(refs.size)
        for (ref in refs) {
            val prev = current[ref]
            val next = incoming[ref]
            val merged = if (ref == "codex:local") {
                if (next == null && (prev?.isSignedOut == true || prev?.status == ObservationStatus.UNSUPPORTED)) {
                    prev
                } else {
                    WorkbenchModels.mergeCodexQuota(prev, next, nowMs)
                }
            } else {
                mergeAccountQuota(prev, next, nowMs)
            }
            if (merged != null) {
                out[ref] = merged
            }
        }
        return out
    }

    fun degradeDirectoryAccountsOffline(
        current: Map<String, AccountQuotaOverview>,
        nowMs: Long = System.currentTimeMillis(),
    ): Map<String, AccountQuotaOverview> = mergeDirectoryAccounts(
        current = current,
        incoming = emptyMap(),
        nowMs = nowMs,
    )

    fun matchesScope(
        envelopeGatewayId: String,
        envelopeConnectionScope: String,
        expectedGatewayId: String,
        expectedConnectionScope: String,
    ): Boolean {
        val envGw = envelopeGatewayId.trim().lowercase(Locale.ROOT)
        val expGw = expectedGatewayId.trim().lowercase(Locale.ROOT)
        val envScope = envelopeConnectionScope.trim()
        val expScope = expectedConnectionScope.trim()
        return when {
            envGw.isNotEmpty() && expGw.isNotEmpty() -> envGw == expGw
            envGw.isNotEmpty() && expGw.isEmpty() -> envScope.isNotEmpty() && envScope == expScope
            else -> expGw.isEmpty() && envScope.isNotEmpty() && envScope == expScope
        }
    }

    fun encodeEnvelope(
        gatewayId: String,
        connectionScope: String,
        accounts: Map<String, AccountQuotaOverview>,
        nowMs: Long,
    ): String {
        val valid = linkedMapOf<String, AccountQuotaOverview>()
        for ((ref, account) in accounts) {
            if (ref.isNotBlank() && isCacheableReading(account, nowMs)) {
                valid[ref] = account
            }
        }
        if (valid.isEmpty()) return ""
        val root = buildJsonObject {
            put("schemaVersion", SCHEMA_VERSION)
            put("gatewayId", gatewayId.trim().lowercase(Locale.ROOT))
            put("connectionScope", connectionScope.trim())
            put(
                "accounts",
                buildJsonObject {
                    valid.forEach { (ref, account) ->
                        put(ref, serializeAccount(account))
                    }
                },
            )
        }
        return root.toString()
    }

    fun decodeEnvelopeForScope(
        rawJson: String,
        expectedGatewayId: String,
        expectedConnectionScope: String,
        nowMs: Long,
        markRestoredAsStale: Boolean = true,
    ): DecodeResult {
        if (rawJson.isBlank()) return DecodeResult(emptyMap(), needsPrune = false)
        val root = runCatching { Json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
            ?: return DecodeResult(emptyMap(), needsPrune = true)
        val schemaVersion = (root["schemaVersion"] as? JsonPrimitive)?.intOrNull ?: 0
        if (schemaVersion != SCHEMA_VERSION) return DecodeResult(emptyMap(), needsPrune = true)

        val envGw = (root["gatewayId"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val envScope = (root["connectionScope"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        if (!matchesScope(envGw, envScope, expectedGatewayId, expectedConnectionScope)) {
            return DecodeResult(emptyMap(), needsPrune = false)
        }

        val accountsObj = root["accounts"] as? JsonObject
            ?: return DecodeResult(emptyMap(), needsPrune = true)
        val restored = LinkedHashMap<String, AccountQuotaOverview>()
        var needsPrune = false
        for ((ref, value) in accountsObj) {
            val itemObj = value as? JsonObject
            if (itemObj == null) {
                needsPrune = true
                continue
            }
            val parsed = WorkbenchModels.parseAccountQuotaMap(jsonObjectToMap(itemObj))
            if (parsed.accountRef.isBlank() || parsed.accountRef != ref || !isCacheableReading(parsed, nowMs)) {
                needsPrune = true
                continue
            }
            restored[ref] = if (markRestoredAsStale) {
                parsed.copy(status = ObservationStatus.STALE)
            } else {
                parsed
            }
        }
        return DecodeResult(restored, needsPrune = needsPrune)
    }

    fun applyUpdatesToPersistedEnvelope(
        existingRawJson: String,
        gatewayId: String,
        connectionScope: String,
        updates: Map<String, AccountQuotaOverview>,
        nowMs: Long,
    ): String {
        val current = decodeEnvelopeForScope(
            rawJson = existingRawJson,
            expectedGatewayId = gatewayId,
            expectedConnectionScope = connectionScope,
            nowMs = nowMs,
            markRestoredAsStale = false,
        ).accounts.toMutableMap()

        for ((rawRef, incoming) in updates) {
            val ref = incoming.accountRef.ifBlank { rawRef }.trim()
            if (ref.isEmpty() || incoming.isFixture || ref.startsWith("demo:", ignoreCase = true)) continue
            val existing = current[ref]
            when {
                incoming.isSignedOut || incoming.status == ObservationStatus.UNSUPPORTED -> {
                    current.remove(ref)
                }
                existing != null &&
                    !incoming.accountEpoch.isNullOrBlank() &&
                    !existing.accountEpoch.isNullOrBlank() &&
                    incoming.accountEpoch != existing.accountEpoch -> {
                    if (isCacheableReading(incoming, nowMs)) {
                        current[ref] = incoming
                    } else {
                        current.remove(ref)
                    }
                }
                isCacheableReading(incoming, nowMs) -> {
                    val existingMs = existing?.let { parseObservedAtMs(it.observedAt) } ?: Long.MIN_VALUE
                    val incomingMs = parseObservedAtMs(incoming.observedAt) ?: Long.MIN_VALUE
                    val epochSwitched = existing != null &&
                        !incoming.accountEpoch.isNullOrBlank() &&
                        incoming.accountEpoch != existing.accountEpoch
                    if (existing == null || epochSwitched || !isCacheableReading(existing, nowMs) || incomingMs >= existingMs) {
                        current[ref] = incoming
                    }
                }
                else -> {
                    if (existing == null || !isCacheableReading(existing, nowMs)) {
                        current.remove(ref)
                    }
                }
            }
        }

        val iterator = current.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (!isCacheableReading(entry.value, nowMs)) {
                iterator.remove()
            }
        }
        return encodeEnvelope(gatewayId, connectionScope, current, nowMs)
    }

    fun isQuotaCapablePlatform(
        primary: AccountQuotaOverview?,
        descriptor: PlatformDescriptor?,
        sessions: List<SessionProjection>,
    ): Boolean {
        if (primary != null) return true
        val quotaModel = descriptor?.quotaModel?.trim().orEmpty()
        if (quotaModel.isNotEmpty() && !quotaModel.equals("none", ignoreCase = true)) return true
        if (!descriptor?.accountRef.isNullOrBlank()) return true
        return sessions.any { session ->
            SessionCapabilities.supportsAccountQuota(session.capabilities) ||
                session.accountRef.isNotBlank()
        }
    }

    fun resolveHomeQuotaEmptyStatus(
        primary: AccountQuotaOverview?,
        hasQuotaReading: Boolean,
        descriptor: PlatformDescriptor?,
        sessions: List<SessionProjection>,
        online: Boolean,
        loading: Boolean = false,
    ): HomeQuotaEmptyStatus {
        if (hasQuotaReading) return HomeQuotaEmptyStatus.NONE
        if (primary?.isSignedOut == true) return HomeQuotaEmptyStatus.SIGNED_OUT
        if (primary?.status == ObservationStatus.UNSUPPORTED) return HomeQuotaEmptyStatus.UNSUPPORTED
        if (!isQuotaCapablePlatform(primary, descriptor, sessions)) return HomeQuotaEmptyStatus.NONE
        if (!online) return HomeQuotaEmptyStatus.OFFLINE_NO_CACHE
        if (primary == null && loading) return HomeQuotaEmptyStatus.SYNCING
        return HomeQuotaEmptyStatus.NO_READING_YET
    }

    fun resolveQuotaObservedAt(
        primary: AccountQuotaOverview?,
        hasQuotaReading: Boolean,
    ): String {
        if (!hasQuotaReading || primary == null) return ""
        return primary.observedAt.trim()
    }

    private fun serializeAccount(account: AccountQuotaOverview): JsonObject = buildJsonObject {
        put("accountRef", account.accountRef)
        put("platform", account.platform)
        account.accountAlias?.takeIf { it.isNotBlank() }?.let { put("accountAlias", it) }
        account.loginState?.takeIf { it.isNotBlank() }?.let { put("loginState", it) }
        put("status", account.status.wire)
        put("source", account.source)
        put("observedAt", account.observedAt)
        account.accountEpoch?.takeIf { it.isNotBlank() }?.let { put("accountEpoch", it) }
        account.limitReason?.takeIf { it.isNotBlank() }?.let { put("limitReason", it) }
        account.plan?.let { put("plan", serializePlan(it)) }
        if (account.quotaPools.isNotEmpty()) {
            put(
                "quotaPools",
                buildJsonArray {
                    account.quotaPools.forEach { add(serializePool(it)) }
                },
            )
        }
        account.credits?.let { put("credits", serializeCredits(it)) }
        account.billing?.let { put("billing", serializeBilling(it)) }
    }

    private fun serializePlan(plan: PlanInfo): JsonObject = buildJsonObject {
        put("type", plan.type)
        plan.expiresAtSec?.let { put("expiresAt", it) }
        plan.billingCycle?.takeIf { it.isNotBlank() }?.let { put("billingCycle", it) }
    }

    private fun serializePool(pool: QuotaPool): JsonObject = buildJsonObject {
        put("id", pool.id)
        put("name", pool.name)
        if (pool.modelIds.isNotEmpty()) {
            put(
                "modelIds",
                buildJsonArray {
                    pool.modelIds.forEach { add(JsonPrimitive(it)) }
                },
            )
        }
        put(
            "windows",
            buildJsonArray {
                pool.windows.forEach { add(serializeWindow(it)) }
            },
        )
        pool.status?.let { put("status", it.wire) }
        pool.source?.takeIf { it.isNotBlank() }?.let { put("source", it) }
        pool.observedAt?.takeIf { it.isNotBlank() }?.let { put("observedAt", it) }
    }

    private fun serializeWindow(window: QuotaWindow): JsonObject = buildJsonObject {
        put("durationSeconds", window.durationSeconds)
        window.usedPercent?.let { put("usedPercent", it) }
        window.resetsAtSec?.let { put("resetsAt", it) }
        window.limit?.let { put("limit", it) }
        window.remaining?.let { put("remaining", it) }
        window.unit?.takeIf { it.isNotBlank() }?.let { put("unit", it) }
    }

    private fun serializeCredits(credits: CreditsInfo): JsonObject = buildJsonObject {
        credits.available?.let { put("available", it) }
        credits.resetAmount?.let { put("resetAmount", it) }
        credits.expiresAtSec?.let { put("expiresAt", it) }
        credits.unit?.takeIf { it.isNotBlank() }?.let { put("unit", it) }
        credits.source?.takeIf { it.isNotBlank() }?.let { put("source", it) }
    }

    private fun serializeBilling(billing: BillingInfo): JsonObject = buildJsonObject {
        billing.amount?.let { put("amount", it) }
        billing.currency?.takeIf { it.isNotBlank() }?.let { put("currency", it) }
        billing.period?.takeIf { it.isNotBlank() }?.let { put("period", it) }
        billing.source?.takeIf { it.isNotBlank() }?.let { put("source", it) }
    }

    private fun jsonObjectToMap(obj: JsonObject): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>(obj.size)
        for ((k, v) in obj) {
            out[k] = unwrapJsonElement(v)
        }
        return out
    }

    private fun unwrapJsonElement(element: JsonElement): Any? = when (element) {
        is JsonNull -> null
        is JsonObject -> jsonObjectToMap(element)
        is JsonArray -> element.map { unwrapJsonElement(it) }
        is JsonPrimitive -> when {
            element.isString -> element.content
            element.booleanOrNull != null -> element.booleanOrNull
            element.longOrNull != null -> element.longOrNull
            element.doubleOrNull != null -> element.doubleOrNull
            else -> element.content
        }
    }
}
