package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject

enum class UiSelectionMode(val wireValue: String, val label: String) {
    FOLLOW_STABLE("follow_stable", "跟随稳定版"),
    PINNED_SNAPSHOT("pinned_snapshot", "已固定旧版"),
    BUILTIN_DEFAULT("builtin_default", "APK 内置界面");

    companion object {
        fun fromWire(raw: String?): UiSelectionMode =
            entries.firstOrNull { it.wireValue == raw } ?: FOLLOW_STABLE
    }
}

data class UiReleaseSnapshot(
    val revision: Long,
    val uiVersion: String,
    val label: String,
    val summary: String,
    val publishedAt: String,
    val contentSha256: String,
    val envelopeJson: String,
    val verifiedAtMs: Long,
    val displayedAtMs: Long = 0L
) {
    val hasDisplayed: Boolean get() = displayedAtMs > 0L

    fun toJson(): JSONObject = JSONObject()
        .put("revision", revision)
        .put("uiVersion", uiVersion)
        .put("label", label)
        .put("summary", summary)
        .put("publishedAt", publishedAt)
        .put("contentSha256", contentSha256)
        .put("envelopeJson", envelopeJson)
        .put("verifiedAtMs", verifiedAtMs)
        .put("displayedAtMs", displayedAtMs)

    companion object {
        fun fromJson(obj: JSONObject?): UiReleaseSnapshot? {
            if (obj == null) return null
            val rev = obj.optLong("revision", 0L)
            val env = obj.optString("envelopeJson", "")
            val sha = obj.optString("contentSha256", "")
            if (rev <= 0L || env.isBlank() || sha.isBlank()) return null
            return UiReleaseSnapshot(
                revision = rev,
                uiVersion = obj.optString("uiVersion", "r$rev"),
                label = obj.optString("label", "界面 r$rev"),
                summary = obj.optString("summary", ""),
                publishedAt = obj.optString("publishedAt", ""),
                contentSha256 = sha,
                envelopeJson = env,
                verifiedAtMs = obj.optLong("verifiedAtMs", 0L),
                displayedAtMs = obj.optLong("displayedAtMs", 0L)
            )
        }
    }
}

data class UiChannelTarget(
    val revision: Long,
    val uiVersion: String,
    val label: String,
    val summary: String,
    val publishedAt: String,
    val contentSha256: String,
    val compatible: Boolean,
    val rejectionCode: String = "",
    val rejectionReason: String = "",
    val envelopeJson: String = ""
) {
    fun toJson(): JSONObject = JSONObject()
        .put("revision", revision)
        .put("uiVersion", uiVersion)
        .put("label", label)
        .put("summary", summary)
        .put("publishedAt", publishedAt)
        .put("contentSha256", contentSha256)
        .put("compatible", compatible)
        .put("rejectionCode", rejectionCode)
        .put("rejectionReason", rejectionReason)
        .put("envelopeJson", envelopeJson)

    companion object {
        fun fromJson(obj: JSONObject?): UiChannelTarget? {
            if (obj == null) return null
            val rev = obj.optLong("revision", 0L)
            if (rev <= 0L) return null
            return UiChannelTarget(
                revision = rev,
                uiVersion = obj.optString("uiVersion", "r$rev"),
                label = obj.optString("label", "界面 r$rev"),
                summary = obj.optString("summary", ""),
                publishedAt = obj.optString("publishedAt", ""),
                contentSha256 = obj.optString("contentSha256", ""),
                compatible = obj.optBoolean("compatible", true),
                rejectionCode = obj.optString("rejectionCode", ""),
                rejectionReason = obj.optString("rejectionReason", ""),
                envelopeJson = obj.optString("envelopeJson", "")
            )
        }
    }
}

data class UiMountAttempt(
    val revision: Long,
    val uiVersion: String,
    val contentSha256: String,
    val targetPage: String,
    val startedAtMs: Long
) {
    fun toJson(): JSONObject = JSONObject()
        .put("revision", revision)
        .put("uiVersion", uiVersion)
        .put("contentSha256", contentSha256)
        .put("targetPage", targetPage)
        .put("startedAtMs", startedAtMs)

    companion object {
        fun fromJson(obj: JSONObject?): UiMountAttempt? {
            if (obj == null) return null
            val rev = obj.optLong("revision", 0L)
            val sha = obj.optString("contentSha256", "")
            if (rev <= 0L || sha.isBlank()) return null
            return UiMountAttempt(
                revision = rev,
                uiVersion = obj.optString("uiVersion", "r$rev"),
                contentSha256 = sha,
                targetPage = obj.optString("targetPage", ""),
                startedAtMs = obj.optLong("startedAtMs", 0L)
            )
        }
    }
}

data class UiFailedSnapshot(
    val contentSha256: String,
    val uiVersion: String,
    val revision: Long,
    val reason: String,
    val failedAtMs: Long
) {
    fun toJson(): JSONObject = JSONObject()
        .put("contentSha256", contentSha256)
        .put("uiVersion", uiVersion)
        .put("revision", revision)
        .put("reason", reason)
        .put("failedAtMs", failedAtMs)

    companion object {
        fun fromJson(obj: JSONObject?): UiFailedSnapshot? {
            if (obj == null) return null
            val sha = obj.optString("contentSha256", "")
            if (sha.isBlank()) return null
            return UiFailedSnapshot(
                contentSha256 = sha,
                uiVersion = obj.optString("uiVersion", ""),
                revision = obj.optLong("revision", 0L),
                reason = obj.optString("reason", ""),
                failedAtMs = obj.optLong("failedAtMs", 0L)
            )
        }
    }
}

data class UiConfigSyncMetrics(
    val homeCheckRequests: Int = 0,
    val homeCheck200Count: Int = 0,
    val homeCheck304Count: Int = 0,
    val homeCheckBytes: Long = 0L,
    val homeCheckLastLatencyMs: Long = 0L,
    val chatSseEvents: Int = 0,
    val chatSseBytes: Long = 0L,
    val chatSseLastLatencyMs: Long = 0L
)

data class UiReleaseUiState(
    val selectionMode: UiSelectionMode = UiSelectionMode.FOLLOW_STABLE,
    val activeConfig: UiRemoteConfig = UiRemoteConfig(),
    val activeDisplayed: Boolean = true,
    val previousGood: UiReleaseSnapshot? = null,
    val pinnedSnapshot: UiReleaseSnapshot? = null,
    val recentHistory: List<UiReleaseSnapshot> = emptyList(),
    val channelTarget: UiChannelTarget? = null,
    val highestReceivedRevision: Long = 0L,
    val lastConflictMessage: String = "",
    val lastFailureMessage: String = "",
    val lastSource: String = "builtin",
    val lastUpdatedAtMs: Long = 0L,
    val syncMetrics: UiConfigSyncMetrics = UiConfigSyncMetrics()
) {
    val canRestorePrevious: Boolean
        get() = previousGood != null && previousGood.contentSha256 != activeConfig.contentSha256

    val canRestoreBuiltin: Boolean
        get() = !activeConfig.isBuiltin || selectionMode != UiSelectionMode.BUILTIN_DEFAULT

    val canFollowStable: Boolean
        get() = selectionMode != UiSelectionMode.FOLLOW_STABLE

    val activeTitle: String
        get() = if (activeConfig.isBuiltin) {
            "APK 内置界面"
        } else {
            val base = activeConfig.label.ifBlank { "界面 ${activeConfig.uiVersion}" }
            if (base.contains(activeConfig.uiVersion)) base else "${activeConfig.uiVersion} · $base"
        }

    val activeShortCode: String
        get() = if (activeConfig.isBuiltin) "内置" else "r${activeConfig.revision} · ${activeConfig.uiVersion}"

    val hasDifferentStableTarget: Boolean
        get() {
            val target = channelTarget ?: return false
            return target.contentSha256 != activeConfig.contentSha256 || target.revision != activeConfig.revision
        }
}

sealed class UiReleaseDecision {
    data class Applied(val state: UiReleaseUiState, val changed: Boolean) : UiReleaseDecision()
    data class Ignored(val state: UiReleaseUiState, val code: String, val reason: String) : UiReleaseDecision()
    data class Conflict(val state: UiReleaseUiState, val reason: String) : UiReleaseDecision()
}

interface UiReleaseKeyValueStore {
    fun getString(key: String, default: String = ""): String
    fun putString(key: String, value: String)
}

/**
 * Pure-Kotlin versioned UI release state machine & offline rollback store.
 *
 * Enforces `docs/ui-release-management.md`:
 * - Separates content identity (`uiVersion` + `contentSha256`) from monotonic publish sequence (`revision`).
 * - Isolates persistence per trusted publisher root + channel (shared across LAN and Relay for the same gateway).
 * - Rejects same-revision different-content conflicts (`REVISION_CONFLICT`) and ignores stale/late revisions.
 * - Tracks download/verify vs displayed (`displayedAtMs > 0`) so only compatible, successfully-displayed
 *   snapshots become rollback candidates (`previousGood`).
 * - Preserves `highestReceivedRevision` and user pin/builtin selection across offline restarts and reconnects.
 */
class UiReleaseManager(
    private val store: UiReleaseKeyValueStore,
    private val rootPublicKey: String,
    private val gatewayIdentity: String = "default",
    private val channel: String = "stable",
    private val historyCapacity: Int = DEFAULT_HISTORY_CAPACITY,
    private val hostCapabilities: Set<String> = UiConfigStore.HOST_CAPABILITIES,
    private val registeredComponents: Set<String> = UiConfigStore.REGISTERED_HOME_COMPONENTS
) {
    companion object {
        const val DEFAULT_HISTORY_CAPACITY: Int = 5
        private val HOME_BACKOFF_SCHEDULE_MS = longArrayOf(4_000L, 8_000L, 15_000L, 30_000L, 60_000L)

        fun nextHomeCheckBackoffMs(unchangedStreak: Int): Long {
            val idx = unchangedStreak.coerceAtLeast(0).coerceAtMost(HOME_BACKOFF_SCHEDULE_MS.lastIndex)
            return HOME_BACKOFF_SCHEDULE_MS[idx]
        }

        fun normalizeGatewayIdentity(raw: String?): String =
            raw?.trim()?.lowercase(java.util.Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: "default"
    }

    private val normalizedGateway: String = normalizeGatewayIdentity(gatewayIdentity)
    private val scopeSuffix: String = "${normalizedGateway}:${UiConfigStore.rootKeyFingerprint(rootPublicKey)}:$channel"
    private val scopeKey: String = "ui_release_state_v1:$scopeSuffix"
    private val etagKey: String = "ui_config_etag_v1:$scopeSuffix"

    private var selectionMode: UiSelectionMode = UiSelectionMode.FOLLOW_STABLE
    private var highestReceivedRevision: Long = 0L
    private var highestReceivedContentSha256: String = ""
    private var channelTarget: UiChannelTarget? = null
    private var activeSnapshot: UiReleaseSnapshot? = null
    private var previousGoodSnapshot: UiReleaseSnapshot? = null
    private var pinnedSnapshot: UiReleaseSnapshot? = null
    private var inFlightMountAttempt: UiMountAttempt? = null
    private var recentHistory: MutableList<UiReleaseSnapshot> = mutableListOf()
    private var failedSnapshots: MutableMap<String, UiFailedSnapshot> = LinkedHashMap()
    private var lastConflictMessage: String = ""
    private var lastFailureMessage: String = ""
    private var lastSource: String = "builtin"
    private var lastUpdatedAtMs: Long = 0L
    private var syncMetrics: UiConfigSyncMetrics = UiConfigSyncMetrics()

    private var activeConfig: UiRemoteConfig = UiRemoteConfig()

    fun scopeId(): String = scopeSuffix

    fun recordHomeCheckMetric(notModified: Boolean, bodyBytes: Long, latencyMs: Long) {
        syncMetrics = syncMetrics.copy(
            homeCheckRequests = syncMetrics.homeCheckRequests + 1,
            homeCheck200Count = syncMetrics.homeCheck200Count + if (notModified) 0 else 1,
            homeCheck304Count = syncMetrics.homeCheck304Count + if (notModified) 1 else 0,
            homeCheckBytes = syncMetrics.homeCheckBytes + bodyBytes.coerceAtLeast(0L),
            homeCheckLastLatencyMs = latencyMs.coerceAtLeast(0L)
        )
    }

    fun recordChatSseMetric(bodyBytes: Long, latencyMs: Long = 0L) {
        syncMetrics = syncMetrics.copy(
            chatSseEvents = syncMetrics.chatSseEvents + 1,
            chatSseBytes = syncMetrics.chatSseBytes + bodyBytes.coerceAtLeast(0L),
            chatSseLastLatencyMs = latencyMs.coerceAtLeast(0L)
        )
    }

    fun currentEtag(): String = store.getString(etagKey, "")

    fun saveEtag(etag: String) {
        if (etag.isNotBlank()) store.putString(etagKey, etag)
    }

    fun clearEtag() {
        store.putString(etagKey, "")
    }

    fun snapshotState(): UiReleaseUiState = UiReleaseUiState(
        selectionMode = selectionMode,
        activeConfig = activeConfig,
        activeDisplayed = activeSnapshot?.hasDisplayed ?: true,
        previousGood = previousGoodSnapshot,
        pinnedSnapshot = pinnedSnapshot,
        recentHistory = recentHistory.toList(),
        channelTarget = channelTarget,
        highestReceivedRevision = highestReceivedRevision,
        lastConflictMessage = lastConflictMessage,
        lastFailureMessage = lastFailureMessage,
        lastSource = lastSource,
        lastUpdatedAtMs = lastUpdatedAtMs,
        syncMetrics = syncMetrics
    )

    fun load(
        hostAppVersionCode: Long,
        nowMs: Long = System.currentTimeMillis(),
        legacyEnvelopeRaw: String = "",
        legacyHighestRev: Long = 0L
    ): UiReleaseUiState {
        val raw = store.getString(scopeKey, "")
        if (raw.isNotBlank()) {
            val loaded = runCatching { JSONObject(raw) }.getOrNull()
            if (loaded != null && loaded.optInt("schema", 0) == 1) {
                selectionMode = UiSelectionMode.fromWire(loaded.optString("selectionMode", ""))
                highestReceivedRevision = loaded.optLong("highestReceivedRevision", 0L).coerceAtLeast(0L)
                highestReceivedContentSha256 = loaded.optString("highestReceivedContentSha256", "")
                channelTarget = UiChannelTarget.fromJson(loaded.optJSONObject("channelTarget"))
                activeSnapshot = UiReleaseSnapshot.fromJson(loaded.optJSONObject("activeSnapshot"))
                previousGoodSnapshot = UiReleaseSnapshot.fromJson(loaded.optJSONObject("previousGoodSnapshot"))
                pinnedSnapshot = UiReleaseSnapshot.fromJson(loaded.optJSONObject("pinnedSnapshot"))
                inFlightMountAttempt = UiMountAttempt.fromJson(loaded.optJSONObject("inFlightMountAttempt"))
                recentHistory.clear()
                val historyArr = loaded.optJSONArray("recentHistory")
                if (historyArr != null) {
                    for (i in 0 until historyArr.length()) {
                        UiReleaseSnapshot.fromJson(historyArr.optJSONObject(i))?.let { recentHistory.add(it) }
                    }
                }
                lastConflictMessage = loaded.optString("lastConflictMessage", "")
                lastFailureMessage = loaded.optString("lastFailureMessage", "")
                lastSource = loaded.optString("lastSource", "cache")
                lastUpdatedAtMs = loaded.optLong("lastUpdatedAtMs", 0L)
                failedSnapshots.clear()
                val failedArr = loaded.optJSONArray("failedSnapshots")
                if (failedArr != null) {
                    for (i in 0 until failedArr.length()) {
                        UiFailedSnapshot.fromJson(failedArr.optJSONObject(i))?.let {
                            failedSnapshots[it.contentSha256] = it
                        }
                    }
                }
            }
        } else if (legacyEnvelopeRaw.isNotBlank()) {
            // One-time migration from pre-ISS-167 single-slot cache
            highestReceivedRevision = legacyHighestRev.coerceAtLeast(0L)
            val env = runCatching { JSONObject(legacyEnvelopeRaw) }.getOrNull()
            if (env != null) {
                val res = verifySnapshotEnvelope(env, hostAppVersionCode, nowMs, minRevision = 0L)
                if (res is UiConfigVerificationResult.Verified) {
                    val snap = UiReleaseSnapshot(
                        revision = res.config.revision,
                        uiVersion = res.config.uiVersion,
                        label = res.config.label,
                        summary = res.config.summary,
                        publishedAt = res.config.publishedAt,
                        contentSha256 = res.config.contentSha256,
                        envelopeJson = res.rawEnvelopeJson,
                        verifiedAtMs = nowMs,
                        displayedAtMs = nowMs
                    )
                    highestReceivedRevision = maxOf(highestReceivedRevision, res.config.revision)
                    highestReceivedContentSha256 = res.config.contentSha256
                    activeSnapshot = snap
                    channelTarget = UiChannelTarget(
                        revision = res.config.revision,
                        uiVersion = res.config.uiVersion,
                        label = res.config.label,
                        summary = res.config.summary,
                        publishedAt = res.config.publishedAt,
                        contentSha256 = res.config.contentSha256,
                        compatible = true,
                        envelopeJson = res.rawEnvelopeJson
                    )
                    lastSource = "migrated_cache"
                    lastUpdatedAtMs = nowMs
                }
            }
        }

        // Re-verify persisted snapshots offline against current host APK capabilities & trust root
        reconcileActiveOnBoot(hostAppVersionCode, nowMs)
        persist()
        return snapshotState()
    }

    private fun reconcileActiveOnBoot(hostAppVersionCode: Long, nowMs: Long) {
        // Validate previousGoodSnapshot offline; drop if corrupted or incompatible with current APK
        previousGoodSnapshot = previousGoodSnapshot?.takeIf { snap ->
            snap.hasDisplayed &&
                snap.contentSha256 !in failedSnapshots &&
                reverifyOffline(snap, hostAppVersionCode, nowMs) != null
        }

        // If the previous process died mid-mount on the target Home page (after beginMountAttempt
        // and BEFORE first-frame commit or normal onDispose/ON_STOP cancellation), treat that
        // unverified snapshot as failed and recover immediately to the last truly-displayed good version.
        val interrupted = inFlightMountAttempt
        inFlightMountAttempt = null
        if (interrupted != null) {
            val activeSnap = activeSnapshot
            if (activeSnap != null &&
                !activeSnap.hasDisplayed &&
                activeSnap.contentSha256 == interrupted.contentSha256 &&
                activeSnap.revision == interrupted.revision
            ) {
                failedSnapshots[activeSnap.contentSha256] = UiFailedSnapshot(
                    contentSha256 = activeSnap.contentSha256,
                    uiVersion = activeSnap.uiVersion,
                    revision = activeSnap.revision,
                    reason = "目标页（${interrupted.targetPage.ifBlank { "home" }}）首帧挂载中断",
                    failedAtMs = nowMs
                )
                lastFailureMessage = "界面 ${activeSnap.uiVersion} 在目标首页首帧挂载中断，已自动恢复可用界面"
                lastSource = "boot_mount_recovery"
                lastUpdatedAtMs = nowMs
            }
        }

        when (selectionMode) {
            UiSelectionMode.BUILTIN_DEFAULT -> {
                activeSnapshot = null
                activeConfig = UiRemoteConfig()
            }
            UiSelectionMode.PINNED_SNAPSHOT -> {
                val pinned = pinnedSnapshot ?: activeSnapshot
                val verifiedPinned = pinned?.takeIf { it.contentSha256 !in failedSnapshots }
                    ?.let { reverifyOffline(it, hostAppVersionCode, nowMs) }
                if (verifiedPinned != null) {
                    pinnedSnapshot = pinned
                    activeSnapshot = pinned
                    activeConfig = verifiedPinned
                } else {
                    // Pinned snapshot is no longer valid/compatible (e.g. after APK upgrade or expired grant)
                    lastFailureMessage = "已固定的界面版本不再兼容当前宿主，已自动恢复可用界面"
                    fallbackToPreviousOrBuiltin(hostAppVersionCode, nowMs)
                }
            }
            UiSelectionMode.FOLLOW_STABLE -> {
                val cur = activeSnapshot
                val verifiedCur = cur?.takeIf { it.contentSha256 !in failedSnapshots }
                    ?.let { reverifyOffline(it, hostAppVersionCode, nowMs) }
                if (verifiedCur != null) {
                    activeConfig = verifiedCur
                } else if (cur != null) {
                    if (interrupted == null || interrupted.contentSha256 != cur.contentSha256) {
                        lastFailureMessage = "上次保存的界面版本校验未通过或与当前宿主不兼容，已回退"
                    }
                    fallbackToPreviousOrBuiltin(hostAppVersionCode, nowMs)
                } else {
                    activeConfig = UiRemoteConfig()
                }
            }
        }
    }

    private fun fallbackToPreviousOrBuiltin(hostAppVersionCode: Long, nowMs: Long) {
        val prev = previousGoodSnapshot
        val verifiedPrev = prev?.takeIf { it.contentSha256 !in failedSnapshots }
            ?.let { reverifyOffline(it, hostAppVersionCode, nowMs) }
        if (verifiedPrev != null) {
            activeSnapshot = prev
            activeConfig = verifiedPrev
        } else {
            activeSnapshot = null
            activeConfig = UiRemoteConfig()
        }
    }

    private fun reverifyOffline(
        snapshot: UiReleaseSnapshot,
        hostAppVersionCode: Long,
        nowMs: Long
    ): UiRemoteConfig? {
        val env = runCatching { JSONObject(snapshot.envelopeJson) }.getOrNull() ?: return null
        val res = verifySnapshotEnvelope(env, hostAppVersionCode, nowMs, minRevision = 0L)
        val verified = (res as? UiConfigVerificationResult.Verified)?.config ?: return null
        if (verified.contentSha256 != snapshot.contentSha256) return null
        return verified
    }

    private fun verifySnapshotEnvelope(
        envelope: JSONObject,
        hostAppVersionCode: Long,
        nowMs: Long,
        minRevision: Long
    ): UiConfigVerificationResult = UiConfigStore.verifyEnvelope(
        rootPublicKey = rootPublicKey,
        envelope = envelope,
        minRevision = minRevision,
        expectedChannel = channel,
        hostAppVersionCode = hostAppVersionCode,
        hostCapabilities = hostCapabilities,
        registeredComponents = registeredComponents,
        nowMs = nowMs
    )

    fun onIncomingEnvelope(
        envelope: JSONObject,
        source: String,
        hostAppVersionCode: Long,
        nowMs: Long = System.currentTimeMillis()
    ): UiReleaseDecision {
        // Verify signature & content fingerprint first with minRevision=0 so we can distinguish
        // stale vs conflict vs incompatibility cleanly.
        val result = verifySnapshotEnvelope(envelope, hostAppVersionCode, nowMs, minRevision = 0L)

        when (result) {
            is UiConfigVerificationResult.Rejected -> {
                val rev = result.revision
                val sha = result.contentSha256.orEmpty()
                // If it's cryptographically valid but incompatible with this host APK, record channelTarget
                // and watermark (if newer) without disturbing active UI.
                val isCompatibilityRejection = result.code in setOf(
                    "INCOMPATIBLE_APP_VERSION",
                    "UNSUPPORTED_LAYOUT_SCHEMA",
                    "MISSING_HOST_CAPABILITY",
                    "MISSING_COMPONENT"
                )
                if (isCompatibilityRejection && rev != null && rev > 0L) {
                    if (rev < highestReceivedRevision) {
                        return UiReleaseDecision.Ignored(snapshotState(), "STALE_REVISION", "忽略迟到的旧发布序号 r$rev")
                    }
                    if (rev == highestReceivedRevision && highestReceivedContentSha256.isNotBlank() && sha.isNotBlank() && sha != highestReceivedContentSha256) {
                        lastConflictMessage = "检测到同序号 r$rev 异内容冲突，已保留原记录"
                        persist()
                        return UiReleaseDecision.Conflict(snapshotState(), lastConflictMessage)
                    }
                    if (rev > highestReceivedRevision) {
                        highestReceivedRevision = rev
                        highestReceivedContentSha256 = sha
                    }
                    channelTarget = UiChannelTarget(
                        revision = rev,
                        uiVersion = result.uiVersion ?: "r$rev",
                        label = result.label ?: "界面 r$rev",
                        summary = result.summary.orEmpty(),
                        publishedAt = result.publishedAt.orEmpty(),
                        contentSha256 = sha,
                        compatible = false,
                        rejectionCode = result.code,
                        rejectionReason = result.reason
                    )
                    lastFailureMessage = "远端 r$rev 不兼容：${result.reason}"
                    persist()
                }
                return UiReleaseDecision.Ignored(snapshotState(), result.code, result.reason)
            }
            is UiConfigVerificationResult.Verified -> {
                val incoming = result.config
                // 1. Stale / late revision guard
                if (incoming.revision < highestReceivedRevision) {
                    return UiReleaseDecision.Ignored(
                        snapshotState(),
                        "STALE_REVISION",
                        "忽略迟到发布 r${incoming.revision}（当前水位 r$highestReceivedRevision）"
                    )
                }
                // 2. Same-revision different-content conflict guard (ISS-167 / P-VC invariant)
                if (incoming.revision == highestReceivedRevision &&
                    highestReceivedContentSha256.isNotBlank() &&
                    incoming.contentSha256 != highestReceivedContentSha256
                ) {
                    lastConflictMessage = "拒绝同序号 r${incoming.revision} 异内容冲突，已保留已认可记录"
                    persist()
                    return UiReleaseDecision.Conflict(snapshotState(), lastConflictMessage)
                }

                val isDuplicateSameRevision = incoming.revision == highestReceivedRevision &&
                    incoming.contentSha256 == highestReceivedContentSha256

                // Advance network watermark
                highestReceivedRevision = incoming.revision
                highestReceivedContentSha256 = incoming.contentSha256
                lastConflictMessage = ""

                channelTarget = UiChannelTarget(
                    revision = incoming.revision,
                    uiVersion = incoming.uiVersion,
                    label = incoming.label,
                    summary = incoming.summary,
                    publishedAt = incoming.publishedAt,
                    contentSha256 = incoming.contentSha256,
                    compatible = true,
                    envelopeJson = result.rawEnvelopeJson
                )

                // 3. Respect local user selection (PINNED_SNAPSHOT / BUILTIN_DEFAULT):
                // Reconnect or late/new remote pushes NEVER overwrite user's local rollback choice!
                if (selectionMode != UiSelectionMode.FOLLOW_STABLE) {
                    persist()
                    return UiReleaseDecision.Ignored(
                        snapshotState(),
                        "LOCAL_SELECTION_PRESERVED",
                        "已保留本机选择（${selectionMode.label}），远端 r${incoming.revision} 待手动跟随"
                    )
                }

                // 4. Never auto-remount a snapshot previously recorded as mount/first-frame failed
                val priorFailure = failedSnapshots[incoming.contentSha256]
                if (priorFailure != null) {
                    lastFailureMessage = "已跳过曾渲染失败的版本 ${incoming.uiVersion}（${priorFailure.reason}）"
                    persist()
                    return UiReleaseDecision.Ignored(snapshotState(), "KNOWN_FAILED_SNAPSHOT", lastFailureMessage)
                }

                if (isDuplicateSameRevision &&
                    activeSnapshot?.revision == incoming.revision &&
                    activeSnapshot?.contentSha256 == incoming.contentSha256
                ) {
                    persist()
                    return UiReleaseDecision.Applied(snapshotState(), changed = false)
                }

                val prevActive = activeSnapshot
                if (prevActive != null &&
                    prevActive.hasDisplayed &&
                    prevActive.contentSha256 != incoming.contentSha256 &&
                    prevActive.contentSha256 !in failedSnapshots
                ) {
                    previousGoodSnapshot = prevActive
                }

                val nextSnap = UiReleaseSnapshot(
                    revision = incoming.revision,
                    uiVersion = incoming.uiVersion,
                    label = incoming.label,
                    summary = incoming.summary,
                    publishedAt = incoming.publishedAt,
                    contentSha256 = incoming.contentSha256,
                    envelopeJson = result.rawEnvelopeJson,
                    verifiedAtMs = nowMs,
                    displayedAtMs = if (prevActive?.contentSha256 == incoming.contentSha256 && prevActive.hasDisplayed) {
                        prevActive.displayedAtMs
                    } else 0L
                )
                recordIntoHistory(nextSnap)
                val changed = incoming != activeConfig
                activeSnapshot = nextSnap
                activeConfig = incoming
                lastFailureMessage = ""
                lastSource = source
                lastUpdatedAtMs = nowMs
                persist()
                return UiReleaseDecision.Applied(snapshotState(), changed = changed)
            }
        }
    }

    /**
     * Records that an actual target page (e.g. Platform Home Glass/Paper) has entered composition
     * to mount an unverified remote [config]. Cleared immediately by [markDisplayed] after first-frame
     * layout proof, or by [cancelMountAttempt] on normal navigation (`onDispose`) / backgrounding (`ON_STOP`).
     */
    fun beginMountAttempt(
        config: UiRemoteConfig,
        targetPage: String,
        nowMs: Long = System.currentTimeMillis()
    ): UiReleaseUiState {
        val snap = activeSnapshot ?: return snapshotState()
        if (config.isBuiltin || snap.hasDisplayed || snap.revision != config.revision || snap.contentSha256 != config.contentSha256) {
            return snapshotState()
        }
        val attempt = UiMountAttempt(
            revision = config.revision,
            uiVersion = config.uiVersion,
            contentSha256 = config.contentSha256,
            targetPage = targetPage,
            startedAtMs = nowMs
        )
        if (inFlightMountAttempt != attempt) {
            inFlightMountAttempt = attempt
            persist()
        }
        return snapshotState()
    }

    /**
     * Clears an in-flight mount attempt on normal unmount (`onDispose`) or app backgrounding (`ON_STOP`)
     * so normal page switches and OS background kills are NEVER misclassified as render failures.
     */
    fun cancelMountAttempt(config: UiRemoteConfig? = null): UiReleaseUiState {
        val current = inFlightMountAttempt ?: return snapshotState()
        if (config == null || (current.revision == config.revision && current.contentSha256 == config.contentSha256)) {
            inFlightMountAttempt = null
            persist()
        }
        return snapshotState()
    }

    /**
     * Called ONLY after the target Home page completes real layout (`onGloballyPositioned`) and commits
     * a real Compose frame (`withFrameNanos`), graduating [config] into `displayedAtMs > 0` rollback eligibility.
     */
    fun markDisplayed(
        config: UiRemoteConfig,
        targetPage: String = "home",
        nowMs: Long = System.currentTimeMillis()
    ): UiReleaseUiState {
        val snap = activeSnapshot ?: return snapshotState()
        if (config.isBuiltin || snap.revision != config.revision || snap.contentSha256 != config.contentSha256) {
            return snapshotState()
        }
        var dirty = false
        if (inFlightMountAttempt?.contentSha256 == snap.contentSha256) {
            inFlightMountAttempt = null
            dirty = true
        }
        if (!snap.hasDisplayed) {
            val updated = snap.copy(displayedAtMs = nowMs)
            activeSnapshot = updated
            if (pinnedSnapshot?.contentSha256 == snap.contentSha256 && pinnedSnapshot?.revision == snap.revision) {
                pinnedSnapshot = updated
            }
            val idx = recentHistory.indexOfFirst { it.contentSha256 == snap.contentSha256 }
            if (idx >= 0) recentHistory[idx] = updated
            lastSource = "displayed:$targetPage"
            dirty = true
        }
        if (dirty) persist()
        return snapshotState()
    }

    /**
     * Records a mount/first-frame failure for [config] and immediately falls back to the last
     * verified displayed compatible snapshot, or APK built-in default if none exists.
     */
    fun markMountFailed(
        config: UiRemoteConfig,
        reason: String,
        hostAppVersionCode: Long,
        nowMs: Long = System.currentTimeMillis()
    ): UiReleaseUiState {
        inFlightMountAttempt = null
        if (!config.isBuiltin && config.contentSha256.isNotBlank()) {
            failedSnapshots[config.contentSha256] = UiFailedSnapshot(
                contentSha256 = config.contentSha256,
                uiVersion = config.uiVersion,
                revision = config.revision,
                reason = reason.ifBlank { "界面首帧装配失败" },
                failedAtMs = nowMs
            )
            // Keep bounded failure history
            while (failedSnapshots.size > 12) {
                val oldest = failedSnapshots.keys.first()
                failedSnapshots.remove(oldest)
            }
        }
        lastFailureMessage = "界面 ${config.uiVersion} 装配失败（$reason），已回退可用界面"
        fallbackToPreviousOrBuiltin(hostAppVersionCode, nowMs)
        lastSource = "mount_fallback"
        lastUpdatedAtMs = nowMs
        persist()
        return snapshotState()
    }

    /**
     * Offline-capable user action: restores the device's last verified, compatible, successfully-displayed
     * snapshot and pins it locally so offline restarts & reconnects will NOT push the bad version back.
     * Falls back to APK built-in default when no previous compatible snapshot exists.
     */
    fun restorePreviousGood(
        hostAppVersionCode: Long,
        nowMs: Long = System.currentTimeMillis()
    ): UiReleaseUiState {
        inFlightMountAttempt = null
        val prev = previousGoodSnapshot
        val verifiedPrev = prev?.takeIf { it.hasDisplayed && it.contentSha256 !in failedSnapshots }
            ?.let { reverifyOffline(it, hostAppVersionCode, nowMs) }
        if (verifiedPrev != null) {
            val outgoing = activeSnapshot
            selectionMode = UiSelectionMode.PINNED_SNAPSHOT
            pinnedSnapshot = prev
            activeSnapshot = prev
            activeConfig = verifiedPrev
            // Keep outgoing displayed snapshot available as previousGood if user ever wants to flip back
            if (outgoing != null && outgoing.hasDisplayed && outgoing.contentSha256 != prev.contentSha256 && outgoing.contentSha256 !in failedSnapshots) {
                previousGoodSnapshot = outgoing
            } else {
                previousGoodSnapshot = null
            }
            lastSource = "local_restore_previous"
            lastUpdatedAtMs = nowMs
            persist()
            return snapshotState()
        }
        return restoreBuiltin(nowMs)
    }

    /**
     * Offline-capable user action: restores the APK built-in default UI and remembers this local choice.
     */
    fun restoreBuiltin(nowMs: Long = System.currentTimeMillis()): UiReleaseUiState {
        inFlightMountAttempt = null
        val outgoing = activeSnapshot
        if (outgoing != null && outgoing.hasDisplayed && outgoing.contentSha256 !in failedSnapshots) {
            previousGoodSnapshot = outgoing
        }
        selectionMode = UiSelectionMode.BUILTIN_DEFAULT
        pinnedSnapshot = null
        activeSnapshot = null
        activeConfig = UiRemoteConfig()
        lastSource = "local_restore_builtin"
        lastUpdatedAtMs = nowMs
        persist()
        return snapshotState()
    }

    /**
     * User action: returns to following the stable channel. Immediately applies the cached compatible
     * channel target if available, and returns `true` to indicate the caller should also refresh from network.
     */
    fun followStable(
        hostAppVersionCode: Long,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<UiReleaseUiState, Boolean> {
        inFlightMountAttempt = null
        val outgoing = activeSnapshot
        selectionMode = UiSelectionMode.FOLLOW_STABLE
        pinnedSnapshot = null
        val target = channelTarget
        if (target != null && target.compatible && target.envelopeJson.isNotBlank() && target.contentSha256 !in failedSnapshots) {
            val env = runCatching { JSONObject(target.envelopeJson) }.getOrNull()
            val res = env?.let { verifySnapshotEnvelope(it, hostAppVersionCode, nowMs, minRevision = 0L) }
            if (res is UiConfigVerificationResult.Verified && res.config.contentSha256 == target.contentSha256) {
                if (outgoing != null && outgoing.hasDisplayed && outgoing.contentSha256 != res.config.contentSha256) {
                    previousGoodSnapshot = outgoing
                }
                activeSnapshot = UiReleaseSnapshot(
                    revision = res.config.revision,
                    uiVersion = res.config.uiVersion,
                    label = res.config.label,
                    summary = res.config.summary,
                    publishedAt = res.config.publishedAt,
                    contentSha256 = res.config.contentSha256,
                    envelopeJson = res.rawEnvelopeJson,
                    verifiedAtMs = nowMs,
                    displayedAtMs = 0L
                )
                activeConfig = res.config
                lastSource = "follow_stable_cached"
                lastUpdatedAtMs = nowMs
                persist()
                return snapshotState() to true
            }
        }
        lastSource = "follow_stable"
        lastUpdatedAtMs = nowMs
        persist()
        return snapshotState() to true
    }

    private fun recordIntoHistory(snapshot: UiReleaseSnapshot) {
        recentHistory.removeAll { it.contentSha256 == snapshot.contentSha256 }
        recentHistory.add(0, snapshot)
        if (recentHistory.size > historyCapacity) {
            recentHistory = recentHistory.take(historyCapacity).toMutableList()
        }
        // Protected slots (`activeSnapshot`, `previousGoodSnapshot`, `pinnedSnapshot`) are stored
        // independently and are NEVER evicted when `recentHistory` rolls over `historyCapacity`.
    }

    private fun persist() {
        val failedArr = JSONArray()
        failedSnapshots.values.forEach { failedArr.put(it.toJson()) }
        val historyArr = JSONArray()
        recentHistory.forEach { historyArr.put(it.toJson()) }
        val root = JSONObject()
            .put("schema", 1)
            .put("gatewayIdentity", normalizedGateway)
            .put("selectionMode", selectionMode.wireValue)
            .put("highestReceivedRevision", highestReceivedRevision)
            .put("highestReceivedContentSha256", highestReceivedContentSha256)
            .put("lastConflictMessage", lastConflictMessage)
            .put("lastFailureMessage", lastFailureMessage)
            .put("lastSource", lastSource)
            .put("lastUpdatedAtMs", lastUpdatedAtMs)
            .put("recentHistory", historyArr)
            .put("failedSnapshots", failedArr)
        channelTarget?.let { root.put("channelTarget", it.toJson()) }
        activeSnapshot?.let { root.put("activeSnapshot", it.toJson()) }
        previousGoodSnapshot?.let { root.put("previousGoodSnapshot", it.toJson()) }
        pinnedSnapshot?.let { root.put("pinnedSnapshot", it.toJson()) }
        inFlightMountAttempt?.let { root.put("inFlightMountAttempt", it.toJson()) }
        store.putString(scopeKey, root.toString())
    }
}
