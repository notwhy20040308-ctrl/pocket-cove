package com.lumi.agentpocket

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import kotlinx.serialization.Serializable

import com.lumi.agentpocket.R
import com.lumi.agentpocket.WorkbenchModelParsers.jsonObjectToMap
import com.lumi.agentpocket.WorkbenchModelParsers.optMap
import com.lumi.agentpocket.WorkbenchModelParsers.optStringNullable
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

/**
 * Contract domain models, local-timezone formatters, capability-driven action resolvers,
 * revision-safe draft reconciliation, and fixed P-14/P-15 verification fixtures
 * aligned with gateway/WORKBENCH-CONTRACT.md.
 */
object WorkbenchModels {

    @Serializable
    enum class ObservationStatus(val wire: String, val label: String) {
        AVAILABLE("available", "实时"),
        STALE("stale", "过期快照"),
        UNAVAILABLE("unavailable", "暂不可读"),
        UNSUPPORTED("unsupported", "平台不支持");

        @get:StringRes
        val labelRes: Int
            get() = when (this) {
                AVAILABLE -> R.string.home_card_obs_available
                STALE -> R.string.home_card_obs_stale
                UNAVAILABLE -> R.string.home_card_obs_unavailable
                UNSUPPORTED -> R.string.home_card_obs_unsupported
            }

        @Composable
        fun localizedLabel(): String = stringResource(labelRes)

        fun localizedLabel(context: Context): String = context.getString(labelRes)

        companion object {
            fun parse(raw: String?): ObservationStatus = when (raw?.trim()?.lowercase(Locale.ROOT)) {
                "available" -> AVAILABLE
                "stale" -> STALE
                "unsupported" -> UNSUPPORTED
                else -> UNAVAILABLE
            }
        }
    }

    data class PlanInfo(
        val type: String,
        val expiresAtSec: Long? = null,
        val billingCycle: String? = null
    )

    data class QuotaWindow(
        val durationSeconds: Long,
        val usedPercent: Double? = null,
        val resetsAtSec: Long? = null,
        val limit: Double? = null,
        val remaining: Double? = null,
        val unit: String? = null
    ) {
        /**
         * Preserves numeric 0 literally; returns null only when neither usedPercent nor limit/remaining is known.
         */
        fun remainingPercent(): Double? {
            if (usedPercent != null && !usedPercent.isNaN()) {
                return (100.0 - usedPercent).coerceIn(0.0, 100.0)
            }
            if (limit != null && limit > 0.0 && remaining != null && !remaining.isNaN()) {
                return ((remaining / limit) * 100.0).coerceIn(0.0, 100.0)
            }
            return null
        }

        fun usedRatio(): Float? {
            val rem = remainingPercent() ?: return null
            return ((100.0 - rem) / 100.0).toFloat().coerceIn(0f, 1f)
        }
    }

    data class QuotaPool(
        val id: String,
        val name: String,
        val modelIds: List<String> = emptyList(),
        val windows: List<QuotaWindow> = emptyList(),
        val status: ObservationStatus? = null,
        val source: String? = null,
        val observedAt: String? = null
    )

    data class CreditsInfo(
        val available: Double? = null,
        val resetAmount: Double? = null,
        val expiresAtSec: Long? = null,
        val unit: String? = null,
        val source: String? = null
    )

    data class BillingInfo(
        val amount: Double? = null,
        val currency: String? = null,
        val period: String? = null,
        val source: String? = null
    )

    data class AccountQuotaOverview(
        val accountRef: String,
        val platform: String,
        val accountAlias: String? = null,
        val loginState: String? = null,
        val status: ObservationStatus,
        val source: String,
        val observedAt: String,
        val plan: PlanInfo? = null,
        val quotaPools: List<QuotaPool> = emptyList(),
        val credits: CreditsInfo? = null,
        val billing: BillingInfo? = null,
        val limitReason: String? = null,
        val isFixture: Boolean = false,
        val accountEpoch: String? = null
    ) {
        val isSignedOut: Boolean
            get() = loginState?.trim().equals("signed_out", ignoreCase = true)
    }

    data class ApplicableQuotaSummary(
        val poolName: String,
        val window: QuotaWindow,
        val remainingPercent: Double
    )

    @Serializable
    data class SessionContextSnapshot(
        val status: ObservationStatus,
        val source: String,
        val observedAt: String,
        val inputTokens: Long? = null,
        val cachedInputTokens: Long? = null,
        val outputTokens: Long? = null,
        val contextWindowTokens: Long? = null,
        val reportedUsedPercent: Double? = null,
        val compactionCount: Int? = null,
        val lastCompactedAt: String? = null,
        val scope: String = "latest_request", // latest_request | turn_total | session_total
        val ttfbMs: Long? = null,
        val charsPerSec: Double? = null,
        val requestedModelId: String? = null,
        val actualModelId: String? = null,
        val rerouteReason: String? = null,
        val isFixture: Boolean = false,
        // v2 L1 telemetry extensions (all optional for full backward compatibility)
        val schemaVersion: Int = 1,
        val telemetryRevision: String? = null,
        val inputBasis: String? = null,
        val indexing: Boolean = false,
        val freshInputTokens: Long? = null,
        val occupiedTokens: Long? = null,
        val compactionLimitTokens: Long? = null,
        val modelLabel: String? = null,
        val thinkingEffort: String? = null,
        val calls: SessionTelemetryModels.TelemetryCalls? = null,
        val performance: SessionTelemetryModels.TelemetryPerformance? = null,
        val cache: SessionTelemetryModels.TelemetryCache? = null,
        val totals: SessionTelemetryModels.TelemetryTotals? = null,
        val cost: SessionTelemetryModels.TelemetryCost? = null,
        val availability: SessionTelemetryModels.TelemetryAvailability? = null,
        val environment: SessionTelemetryModels.TelemetryEnvironment? = null,
        val alerts: List<SessionTelemetryModels.TelemetryAlert> = emptyList()
    ) {
        fun occupancyPercent(): Double? {
            if (reportedUsedPercent != null && !reportedUsedPercent.isNaN()) {
                return reportedUsedPercent.coerceIn(0.0, 100.0)
            }
            val numerator = occupiedTokens ?: inputTokens
            if (numerator != null && contextWindowTokens != null && contextWindowTokens > 0L) {
                return ((numerator.toDouble() / contextWindowTokens.toDouble()) * 100.0).coerceIn(0.0, 100.0)
            }
            return null
        }

        fun effectiveCacheHitPct(): Double? {
            cache?.latestPct?.let { if (!it.isNaN()) return it.coerceIn(0.0, 100.0) }
            val prompt = inputTokens
            val cached = cachedInputTokens
            if (prompt != null && prompt > 0L && cached != null && cached >= 0L) {
                return ((cached.toDouble() / prompt.toDouble()) * 100.0).coerceIn(0.0, 100.0)
            }
            return null
        }

        fun isModelRerouted(): Boolean =
            !requestedModelId.isNullOrBlank() &&
                !actualModelId.isNullOrBlank() &&
                !requestedModelId.equals(actualModelId, ignoreCase = true)
    }

    data class SessionDraft(
        val sessionId: String,
        val text: String = "",
        val revision: Long = 0L,
        val updatedAtMs: Long = 0L,
        val pendingSubmitRevision: Long? = null,
        val pendingOperationId: String? = null
    )

    data class PlanStepItem(
        val id: String,
        val title: String,
        val state: String // pending | in_progress | completed | failed
    )

    data class PlatformScheduleItem(
        val id: String,
        val platform: String,
        val kind: String, // schedule | approval | wakeup
        val title: String,
        val scheduleExpr: String,
        val nextRunAtSec: Long? = null,
        val status: String,
        val editable: Boolean = false
    )

    data class SharedChangeItem(
        val id: String,
        val projectId: String,
        val resourceKey: String,
        val revision: Int,
        val state: String, // planned | effective | withdrawn
        val facts: String,
        val createdAt: String
    )

    enum class SendActionKind(val wireMode: String, val label: String) {
        QUEUE("queue", "等待"),
        STEER("steer", "即时");

        @get:StringRes
        val labelRes: Int
            get() = when (this) {
                QUEUE -> R.string.home_card_send_mode_queue
                STEER -> R.string.home_card_send_mode_steer
            }

        @Composable
        fun localizedLabel(): String = stringResource(labelRes)

        fun localizedLabel(context: Context): String = context.getString(labelRes)
    }

    fun parseSendActionKind(raw: String?): SendActionKind? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
        "steer" -> SendActionKind.STEER
        "queue" -> SendActionKind.QUEUE
        else -> null
    }

    fun resolveInitialSendMode(
        sessionSaved: String?,
        agentSaved: String?,
        globalSaved: String?,
        canSelectSteer: Boolean
    ): SendActionKind {
        val preferred = parseSendActionKind(sessionSaved)
            ?: parseSendActionKind(agentSaved)
            ?: parseSendActionKind(globalSaved)
            ?: SendActionKind.QUEUE
        return if (preferred == SendActionKind.STEER && !canSelectSteer) SendActionKind.QUEUE else preferred
    }

    data class SendModeState(
        val wireMode: String,
        val supported: Boolean,
        val available: Boolean,
        val expectedTurnId: String? = null,
        val reasonCode: String? = null,
        val target: String? = null,
        val queueBehavior: String = ""
    )

    data class SendModesSnapshot(
        val wait: SendModeState,
        val immediate: SendModeState
    )

    fun parseSendModes(json: JSONObject?): SendModesSnapshot? {
        if (json == null) return null
        return parseSendModesMap(jsonObjectToMap(json))
    }

    fun parseSendModeState(map: Map<String, Any?>?, defaultWire: String): SendModeState {
        val supported = (map?.get("supported") as? Boolean) ?: false
        val available = (map?.get("available") as? Boolean) ?: false
        return SendModeState(
            wireMode = map?.optStringNullable("wireMode") ?: defaultWire,
            supported = supported,
            available = available,
            expectedTurnId = map?.optStringNullable("expectedTurnId"),
            reasonCode = map?.optStringNullable("reasonCode"),
            target = map?.optStringNullable("target"),
            queueBehavior = map?.optStringNullable("queueBehavior").orEmpty()
        )
    }

    fun parseSendModeState(json: JSONObject?, defaultWire: String): SendModeState {
        if (json == null) {
            return SendModeState(wireMode = defaultWire, supported = false, available = false)
        }
        return parseSendModeState(jsonObjectToMap(json), defaultWire)
    }

    fun parseSendModesMap(map: Map<String, Any?>?): SendModesSnapshot? {
        if (map == null) return null
        val waitMap = map.optMap("wait")
        val immMap = map.optMap("immediate")
        if (waitMap == null && immMap == null) return null
        return SendModesSnapshot(
            wait = parseSendModeState(waitMap, "queue"),
            immediate = parseSendModeState(immMap, "steer")
        )
    }

    data class SendControlMatrix(
        val canQueue: Boolean,
        val queueReason: String,
        val canSteer: Boolean,
        val canSelectSteer: Boolean,
        val steerDeclared: Boolean,
        val steerReason: String,
        val canInterruptTurn: Boolean,
        val canEmergencyStop: Boolean,
        val canCancelQueued: Boolean,
        val expectedTurnId: String,
        val immediateStartsNewTurn: Boolean = false,
        val suppressComposerSteerHint: Boolean = false,
        @StringRes val queueReasonRes: Int = R.string.home_card_send_reason_queue_after_turn,
        @StringRes val steerReasonRes: Int = R.string.home_card_send_reason_steer_when_replying
    ) {
        fun canSelect(action: SendActionKind, hasAttachments: Boolean): Boolean = when (action) {
            SendActionKind.QUEUE -> canQueue
            SendActionKind.STEER -> canSelectSteer
        }

        fun canSend(action: SendActionKind, hasAttachments: Boolean): Boolean = when (action) {
            SendActionKind.QUEUE -> canQueue
            SendActionKind.STEER -> canSteer
        }

        fun reason(action: SendActionKind, hasAttachments: Boolean): String = when (action) {
            SendActionKind.QUEUE -> queueReason
            SendActionKind.STEER -> steerReason
        }

        @StringRes
        fun reasonRes(action: SendActionKind, hasAttachments: Boolean): Int = when (action) {
            SendActionKind.QUEUE -> queueReasonRes
            SendActionKind.STEER -> steerReasonRes
        }

        @Composable
        fun localizedReason(action: SendActionKind, hasAttachments: Boolean): String =
            stringResource(reasonRes(action, hasAttachments))

        fun localizedReason(context: Context, action: SendActionKind, hasAttachments: Boolean): String =
            context.getString(reasonRes(action, hasAttachments))

        @Composable
        fun localizedQueueReason(): String = stringResource(queueReasonRes)

        @Composable
        fun localizedSteerReason(): String = stringResource(steerReasonRes)
    }

    enum class FixtureScenario(val key: String, val label: String, val description: String) {
        LIVE("live", "实时网关", "连接本机/中继真实数据，候选接口等待能力开放"),
        DUAL_WINDOW("dual_window", "双额度窗", "5 小时窗 + 周额度 + 共享池去重 + 完整能力"),
        UNKNOWN_EXPIRY_ZERO("unknown_expiry_zero", "未知到期与零值", "省略未知到期时间，保留数值 0 余额与剩余额度"),
        OFFLINE_STALE("offline_stale", "离线过期快照", "保留 stale 状态、观测时间与不可用额度池"),
        PARTIAL_CAPABILITIES("partial_caps", "部分平台能力", "区分可即时（插队）/等待/急停/只读四类会话");

        @get:StringRes
        val labelRes: Int
            get() = when (this) {
                LIVE -> R.string.home_card_fixture_live_label
                DUAL_WINDOW -> R.string.home_card_fixture_dual_window_label
                UNKNOWN_EXPIRY_ZERO -> R.string.home_card_fixture_unknown_expiry_label
                OFFLINE_STALE -> R.string.home_card_fixture_offline_stale_label
                PARTIAL_CAPABILITIES -> R.string.home_card_fixture_partial_caps_label
            }

        @get:StringRes
        val descriptionRes: Int
            get() = when (this) {
                LIVE -> R.string.home_card_fixture_live_desc
                DUAL_WINDOW -> R.string.home_card_fixture_dual_window_desc
                UNKNOWN_EXPIRY_ZERO -> R.string.home_card_fixture_unknown_expiry_desc
                OFFLINE_STALE -> R.string.home_card_fixture_offline_stale_desc
                PARTIAL_CAPABILITIES -> R.string.home_card_fixture_partial_caps_desc
            }

        @Composable
        fun localizedLabel(): String = stringResource(labelRes)

        @Composable
        fun localizedDescription(): String = stringResource(descriptionRes)

        fun localizedLabel(context: Context): String = context.getString(labelRes)

        fun localizedDescription(context: Context): String = context.getString(descriptionRes)
    }

    // ---- Capability & Action Matrix (Never silently switches Queue <-> Steer) ----

    internal fun isSilentControlSlashCommand(text: String?): Boolean {
        val trimmed = text?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.startsWith("/") } ?: return false
        return trimmed == "/compact" || trimmed.startsWith("/compact ") || trimmed == "/clear"
    }

    fun resolveSendControls(
        capabilities: Collection<String>?,
        writable: Boolean,
        online: Boolean,
        chatStatus: String?,
        currentTurnId: String?,
        liveSteerAvailable: Boolean = false,
        sendModes: SendModesSnapshot? = null,
        isSecondarySession: Boolean = false,
        hasLiveRunProgress: Boolean = false,
        lastMessageIsSilentControl: Boolean = false
    ): SendControlMatrix {
        val caps = capabilities ?: emptySet()
        val st = chatStatus?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val running = st in setOf("running", "streaming", "in_progress")

        val canQueue: Boolean
        val queueReason: String
        @StringRes val queueReasonRes: Int
        val steerDeclared: Boolean
        val canSelectSteer: Boolean
        val canSteer: Boolean
        val steerReason: String
        @StringRes val steerReasonRes: Int
        val turnId: String
        var startsTurn = false
        val suppressSteerHint: Boolean

        if (sendModes != null) {
            val waitMode = sendModes.wait
            val immMode = sendModes.immediate
            canQueue = online && waitMode.available
            val (qReason, qRes) = when {
                !online -> "离线，保留草稿" to R.string.home_card_send_reason_offline
                !waitMode.available && waitMode.reasonCode == "READ_ONLY" -> "当前会话为只读" to R.string.home_card_send_reason_readonly
                !waitMode.available && waitMode.reasonCode == "UNSUPPORTED" -> "此会话暂不支持等待发送" to R.string.home_card_send_reason_queue_unsupported
                !waitMode.available -> "当前暂不可发送" to R.string.home_card_send_reason_unavailable
                waitMode.queueBehavior == "direct_native" || st == "waiting" -> "后台任务待唤醒，发送后立即排入处理" to R.string.home_card_send_reason_waiting_wakeup
                else -> "等当前回复完成后发送" to R.string.home_card_send_reason_queue_after_turn
            }
            queueReason = qReason
            queueReasonRes = qRes
            steerDeclared = immMode.supported
            val immReadOnly = immMode.reasonCode == "READ_ONLY" || !writable
            // Supported immediate mode is always pre-selectable unless read-only or offline
            canSelectSteer = online && immMode.supported && !immReadOnly
            val confirmedIdleState = !running && !hasLiveRunProgress && st in setOf("idle", "completed", "done")
            val waitingWakeupState = !running && !hasLiveRunProgress && st == "waiting"
            val terminalStoppedState = !running && !hasLiveRunProgress && st in setOf("error", "failed", "stopped", "cancelled")
            val authoritativeNewTurn = immMode.available && immMode.target == "new_turn"
            startsTurn = authoritativeNewTurn
            turnId = if (startsTurn || confirmedIdleState || waitingWakeupState || terminalStoppedState) {
                ""
            } else {
                immMode.expectedTurnId?.trim().orEmpty().ifBlank { currentTurnId?.trim().orEmpty() }
            }
            // After silent control commands like `/compact`, never trap Instant mode on a stale
            // TURN_SYNCING lock when no live turn is actually running (ISS-357); submission routes via queue.
            val postSilentCommandReady = lastMessageIsSilentControl && !hasLiveRunProgress && turnId.isEmpty() &&
                canQueue && (immMode.reasonCode == "TURN_SYNCING" || st == "unknown" || (running && turnId.isEmpty()))
            // Whenever no reply is running (idle / waiting / completed / stopped) and normal queue send
            // is available, Instant (⚡) starts a new turn / wakes the session immediately via queue
            // instead of greying out the Send button with "有回复时可即时发送" (P-2UH/P-2UJ).
            val nonRunningQueueStart = online && !immReadOnly && immMode.supported && canQueue &&
                !running && !hasLiveRunProgress && turnId.isEmpty() &&
                immMode.reasonCode != "OWNER_OFFLINE" &&
                (confirmedIdleState || waitingWakeupState || terminalStoppedState || immMode.reasonCode == "TURN_IDLE")
            if (postSilentCommandReady || nonRunningQueueStart) {
                startsTurn = true
            }
            val turnSyncedViaProgress = immMode.supported && !startsTurn && running && turnId.isNotEmpty() &&
                (immMode.reasonCode == "TURN_SYNCING" || immMode.reasonCode == "TURN_IDLE")
            canSteer = online && !immReadOnly && (
                (immMode.available && (if (startsTurn) !running else running && turnId.isNotEmpty())) ||
                    turnSyncedViaProgress ||
                    postSilentCommandReady ||
                    nonRunningQueueStart
                )
            // Running subagents or sessions already pushing live progress without an independent steerable turnId
            // are NOT "syncing current turn" — avoid false orange TURN_SYNCING alarm (ISS-213).
            val activeWithoutSteerTurn = !startsTurn && turnId.isEmpty() && (hasLiveRunProgress || (isSecondarySession && running))
            suppressSteerHint = online && !immReadOnly && immMode.supported && !canSteer &&
                immMode.reasonCode != "OWNER_OFFLINE" && activeWithoutSteerTurn
            val (sReason, sRes) = when {
                !online -> "离线，保留草稿" to R.string.home_card_send_reason_offline
                immReadOnly -> "当前会话为只读" to R.string.home_card_send_reason_readonly
                !immMode.supported -> "此会话暂不支持即时（插队）" to R.string.home_card_send_reason_steer_unsupported
                canSteer && startsTurn && st == "waiting" -> "后台任务待唤醒，发送后立即排入处理" to R.string.home_card_send_reason_waiting_wakeup
                canSteer && startsTurn -> "立即开始回复" to R.string.home_card_send_reason_steer_new_turn
                canSteer -> "让接下来的回复即时接住新输入" to R.string.home_card_send_reason_steer_active
                immMode.reasonCode == "OWNER_OFFLINE" -> "桌面即时连接暂不可用，可用「等待」发送" to R.string.home_card_send_reason_owner_offline
                activeWithoutSteerTurn && (immMode.reasonCode == "TURN_SYNCING" || (immMode.available && turnId.isEmpty()) || running || hasLiveRunProgress) ->
                    "当前回复完成后发送" to R.string.home_card_send_reason_after_current_reply
                immMode.reasonCode == "TURN_SYNCING" && (running || st == "unknown" || st == "queued") ->
                    "正在同步当前轮" to R.string.home_card_send_reason_turn_syncing
                immMode.reasonCode == "TURN_IDLE" || confirmedIdleState || terminalStoppedState ->
                    "有回复时可即时发送" to R.string.home_card_send_reason_steer_when_replying
                immMode.available && turnId.isEmpty() && (running || st == "unknown" || st == "queued") ->
                    "正在同步当前轮" to R.string.home_card_send_reason_turn_syncing
                else -> "有回复时可即时发送" to R.string.home_card_send_reason_steer_when_replying
            }
            steerReason = sReason
            steerReasonRes = sRes
        } else {
            val queueDeclared = "send" in caps || caps.isEmpty()
            canQueue = writable && online && queueDeclared
            val (qReason, qRes) = when {
                !online -> "离线，保留草稿" to R.string.home_card_send_reason_offline
                !writable -> "当前会话为只读" to R.string.home_card_send_reason_readonly
                !queueDeclared -> "此会话暂不支持等待发送" to R.string.home_card_send_reason_queue_unsupported
                st == "waiting" -> "后台任务待唤醒，发送后立即排入处理" to R.string.home_card_send_reason_waiting_wakeup
                else -> "等当前回复完成后发送" to R.string.home_card_send_reason_queue_after_turn
            }
            queueReason = qReason
            queueReasonRes = qRes
            steerDeclared = liveSteerAvailable || "steer" in caps
            val legacyInactiveOrStopped = !running && !hasLiveRunProgress &&
                st in setOf("idle", "waiting", "completed", "done", "error", "failed", "stopped", "cancelled")
            turnId = if (legacyInactiveOrStopped) "" else currentTurnId?.trim().orEmpty()
            canSelectSteer = writable && online && steerDeclared
            val postSilentCommandReady = lastMessageIsSilentControl && !hasLiveRunProgress && turnId.isEmpty() &&
                canQueue && (st == "unknown" || running)
            val nonRunningQueueStart = canSelectSteer && canQueue && legacyInactiveOrStopped && turnId.isEmpty()
            if (postSilentCommandReady || nonRunningQueueStart) {
                startsTurn = true
            }
            canSteer = canSelectSteer && ((running && turnId.isNotEmpty()) || postSilentCommandReady || nonRunningQueueStart)
            val activeWithoutSteerTurn = !startsTurn && turnId.isEmpty() && (hasLiveRunProgress || (isSecondarySession && running))
            suppressSteerHint = online && writable && steerDeclared && !canSteer && activeWithoutSteerTurn
            val (sReason, sRes) = when {
                !online -> "离线，保留草稿" to R.string.home_card_send_reason_offline
                !writable -> "当前会话为只读" to R.string.home_card_send_reason_readonly
                !steerDeclared -> "此会话暂不支持即时（插队）" to R.string.home_card_send_reason_steer_unsupported
                canSteer && startsTurn && st == "waiting" -> "后台任务待唤醒，发送后立即排入处理" to R.string.home_card_send_reason_waiting_wakeup
                canSteer && startsTurn -> "立即开始回复" to R.string.home_card_send_reason_steer_new_turn
                activeWithoutSteerTurn -> "当前回复完成后发送" to R.string.home_card_send_reason_after_current_reply
                st == "unknown" -> "正在同步当前轮" to R.string.home_card_send_reason_turn_syncing
                !running -> "有回复时可即时发送" to R.string.home_card_send_reason_steer_when_replying
                turnId.isEmpty() -> "正在同步当前轮" to R.string.home_card_send_reason_turn_syncing
                else -> "让接下来的回复即时接住新输入" to R.string.home_card_send_reason_steer_active
            }
            steerReason = sReason
            steerReasonRes = sRes
        }

        val canInterrupt = online && running && "interruptTurn" in caps && turnId.isNotEmpty()
        val canEmergency = online && (running || st == "waiting") && "emergencyStop" in caps
        val canCancelQueued = online && "cancelQueued" in caps
        return SendControlMatrix(
            canQueue = canQueue,
            queueReason = queueReason,
            canSteer = canSteer,
            canSelectSteer = canSelectSteer,
            steerDeclared = steerDeclared,
            steerReason = steerReason,
            canInterruptTurn = canInterrupt,
            canEmergencyStop = canEmergency,
            canCancelQueued = canCancelQueued,
            expectedTurnId = turnId,
            immediateStartsNewTurn = startsTurn,
            suppressComposerSteerHint = suppressSteerHint,
            queueReasonRes = queueReasonRes,
            steerReasonRes = steerReasonRes
        )
    }

    fun shouldShowComposerSteerHint(
        sendMode: SendActionKind,
        controls: SendControlMatrix,
        online: Boolean
    ): Boolean = sendMode == SendActionKind.STEER &&
        !controls.canSteer &&
        !controls.suppressComposerSteerHint &&
        (controls.canSelectSteer || !online)

    /**
     * Clears the local draft ONLY when an explicit acceptance receipt arrives for the exact
     * submitted revision. Any edits typed while waiting (revision > acceptedRevision) are preserved.
     */
    fun reconcileDraftOnReceipt(
        current: SessionDraft,
        acceptedRevision: Long,
        explicitlyAccepted: Boolean
    ): SessionDraft {
        if (!explicitlyAccepted) {
            return current.copy(pendingSubmitRevision = null, pendingOperationId = null)
        }
        return if (current.revision == acceptedRevision) {
            current.copy(
                text = "",
                updatedAtMs = System.currentTimeMillis(),
                pendingSubmitRevision = null,
                pendingOperationId = null
            )
        } else {
            // User continued editing while waiting for receipt — preserve newer edits!
            current.copy(pendingSubmitRevision = null, pendingOperationId = null)
        }
    }

    private val acceptedSubmissionStates = setOf("accepted", "queued", "applied", "completed")
    private val rejectedSubmissionStates = setOf("rejected", "cancelled", "canceled", "skipped", "failed", "expired", "withdrawn")

    fun reconcileSubmittedDraft(current: SessionDraft, operationId: String, receiptState: String): SessionDraft {
        if (current.pendingOperationId != operationId) return current
        val normalized = receiptState.trim().lowercase(Locale.ROOT)
        val submitted = current.pendingSubmitRevision
        return when (normalized) {
            in acceptedSubmissionStates -> if (submitted != null) {
                reconcileDraftOnReceipt(current, submitted, explicitlyAccepted = true)
            } else {
                current.copy(pendingSubmitRevision = null, pendingOperationId = null)
            }
            in rejectedSubmissionStates -> current.copy(pendingSubmitRevision = null, pendingOperationId = null)
            else -> current
        }
    }

    fun isPendingSend(state: String): Boolean =
        state == "sending" || state == "uncertain" || state == "accepted" || state == "queued"

    fun canSubmitEditedTurn(original: String, edited: String, alreadySent: Boolean): Boolean =
        !alreadySent || original.trim() != edited.trim()

    /**
     * Prefers the globally unique gateway receipt `reference` (e.g. "P-17") once returned;
     * falls back to truncated `#operationId` ONLY as a pre-receipt placeholder while submitting.
     */
    fun formatDisplayRef(reference: String?, operationId: String?): String {
        val srvRef = reference?.trim().orEmpty()
        if (srvRef.isNotEmpty()) return srvRef
        return formatShortRef(operationId)
    }

    fun formatShortRef(operationId: String?): String {
        val clean = operationId?.trim()?.replace("-", "").orEmpty()
        if (clean.isEmpty()) return ""
        return "#" + clean.take(6).uppercase(Locale.ROOT)
    }

    // ---- Quota Pool Deduplication & Top-Bar Lowest-Remaining Selection ----

    fun deduplicatePools(pools: List<QuotaPool>): List<QuotaPool> {
        val seen = LinkedHashMap<String, QuotaPool>()
        for (pool in pools) {
            val key = pool.id.ifBlank { pool.name }
            if (key !in seen) {
                seen[key] = pool
            } else {
                val prev = seen[key]!!
                val mergedModels = (prev.modelIds + pool.modelIds).distinct()
                seen[key] = prev.copy(modelIds = mergedModels)
            }
        }
        return seen.values.toList()
    }

    fun selectLowestApplicableWindow(
        overview: AccountQuotaOverview?,
        currentModelId: String?
    ): ApplicableQuotaSummary? {
        if (overview == null) return null
        val uniquePools = deduplicatePools(overview.quotaPools)
        if (uniquePools.isEmpty()) return null

        val targetModel = currentModelId?.trim().orEmpty()
        val matchedPools = if (targetModel.isNotEmpty()) {
            val exact = uniquePools.filter { pool ->
                pool.modelIds.isEmpty() || pool.modelIds.any { it.equals(targetModel, ignoreCase = true) }
            }
            exact.ifEmpty { uniquePools }
        } else {
            uniquePools
        }

        val candidates = matchedPools.flatMap { pool ->
            if (pool.status == ObservationStatus.UNAVAILABLE || pool.status == ObservationStatus.UNSUPPORTED) {
                emptyList()
            } else {
                pool.windows.mapNotNull { w ->
                    val rem = w.remainingPercent() ?: return@mapNotNull null
                    ApplicableQuotaSummary(pool.name, w, rem)
                }
            }
        }
        return candidates.minWithOrNull(
            compareBy<ApplicableQuotaSummary> { it.remainingPercent }
                .thenBy { it.window.durationSeconds }
        )
    }

    // ---- Formatting Helpers (Local Timezone, Unix Seconds, Preserving 0) ----

    fun formatWindowDuration(durationSeconds: Long): String {
        if (durationSeconds <= 0L) return "当前周期"
        val hours = durationSeconds / 3600L
        return when {
            durationSeconds == 18000L -> "5 小时窗"
            durationSeconds == 604800L -> "周额度"
            durationSeconds == 86400L -> "24 小时窗"
            durationSeconds % 86400L == 0L -> "${durationSeconds / 86400L} 天窗"
            durationSeconds % 3600L == 0L -> "${hours} 小时窗"
            else -> "${(durationSeconds / 60L).coerceAtLeast(1L)} 分钟窗"
        }
    }

    fun formatWindowDuration(context: Context, durationSeconds: Long): String {
        if (durationSeconds <= 0L) return context.getString(R.string.home_card_window_current)
        val hours = durationSeconds / 3600L
        return when {
            durationSeconds == 18000L -> context.getString(R.string.home_card_window_5h)
            durationSeconds == 604800L -> context.getString(R.string.home_card_window_weekly)
            durationSeconds == 86400L -> context.getString(R.string.home_card_window_24h)
            durationSeconds % 86400L == 0L -> context.getString(R.string.home_card_window_days, durationSeconds / 86400L)
            durationSeconds % 3600L == 0L -> context.getString(R.string.home_card_window_hours, hours)
            else -> context.getString(R.string.home_card_window_minutes, (durationSeconds / 60L).coerceAtLeast(1L))
        }
    }

    @Composable
    fun localizedWindowDuration(durationSeconds: Long): String {
        if (durationSeconds <= 0L) return stringResource(R.string.home_card_window_current)
        val hours = durationSeconds / 3600L
        return when {
            durationSeconds == 18000L -> stringResource(R.string.home_card_window_5h)
            durationSeconds == 604800L -> stringResource(R.string.home_card_window_weekly)
            durationSeconds == 86400L -> stringResource(R.string.home_card_window_24h)
            durationSeconds % 86400L == 0L -> stringResource(R.string.home_card_window_days, durationSeconds / 86400L)
            durationSeconds % 3600L == 0L -> stringResource(R.string.home_card_window_hours, hours)
            else -> stringResource(R.string.home_card_window_minutes, (durationSeconds / 60L).coerceAtLeast(1L))
        }
    }

    fun formatCompactWindowDuration(durationSeconds: Long, fallbackLabel: String = "额度"): String = when {
        durationSeconds == 18000L -> "5h"
        durationSeconds == 604800L -> "7d"
        durationSeconds == 86400L -> "24h"
        durationSeconds > 0 && durationSeconds % 86400L == 0L -> "${durationSeconds / 86400L}d"
        durationSeconds > 0 && durationSeconds % 3600L == 0L -> "${durationSeconds / 3600L}h"
        else -> fallbackLabel
    }

    fun formatCompactWindowDuration(context: Context, durationSeconds: Long): String =
        formatCompactWindowDuration(durationSeconds, context.getString(R.string.home_card_quota_label))

    @Composable
    fun localizedCompactWindowDuration(durationSeconds: Long): String =
        formatCompactWindowDuration(durationSeconds, stringResource(R.string.home_card_quota_label))

    fun formatUnixSecondsLocal(unixSec: Long?, targetZone: TimeZone = TimeZone.getDefault()): String {
        if (unixSec == null || unixSec <= 0L) return ""
        val sdf = SimpleDateFormat("MM-dd HH:mm", Locale.US)
        sdf.timeZone = targetZone
        return sdf.format(Date(unixSec * 1000L))
    }

    /**
     * Compact relative countdown for quota window resets (e.g. `38m`, `2h15m`, `4天5h`, `即将重置`).
     * Keeps both 5h and 7d reset times glanceable and truncation-free inside Bento cards.
     */
    fun formatResetCountdown(unixSec: Long?, nowMs: Long = System.currentTimeMillis()): String {
        if (unixSec == null || unixSec <= 0L) return ""
        val diffSec = unixSec - (nowMs / 1000L)
        if (diffSec <= 0L) return "即将重置"
        if (diffSec < 3600L) {
            val mins = (diffSec / 60L).coerceAtLeast(1L)
            return "${mins}m"
        }
        if (diffSec < 86_400L) {
            val hours = diffSec / 3600L
            val mins = (diffSec % 3600L) / 60L
            return if (mins >= 5L) "${hours}h${mins}m" else "${hours}h"
        }
        val days = diffSec / 86_400L
        val hours = (diffSec % 86_400L) / 3600L
        return if (hours > 0L) "${days}天${hours}h" else "${days}天"
    }

    fun formatResetCountdown(context: Context, unixSec: Long?, nowMs: Long = System.currentTimeMillis()): String {
        if (unixSec == null || unixSec <= 0L) return ""
        val diffSec = unixSec - (nowMs / 1000L)
        if (diffSec <= 0L) return context.getString(R.string.home_card_reset_soon)
        if (diffSec < 3600L) {
            val mins = (diffSec / 60L).coerceAtLeast(1L)
            return "${mins}m"
        }
        if (diffSec < 86_400L) {
            val hours = diffSec / 3600L
            val mins = (diffSec % 3600L) / 60L
            return if (mins >= 5L) "${hours}h${mins}m" else "${hours}h"
        }
        val days = diffSec / 86_400L
        val hours = (diffSec % 86_400L) / 3600L
        return if (hours > 0L) {
            context.getString(R.string.home_card_countdown_days_hours, days, hours)
        } else {
            context.getString(R.string.home_card_countdown_days, days)
        }
    }

    @Composable
    fun localizedResetCountdown(unixSec: Long?, nowMs: Long = System.currentTimeMillis()): String {
        if (unixSec == null || unixSec <= 0L) return ""
        val diffSec = unixSec - (nowMs / 1000L)
        if (diffSec <= 0L) return stringResource(R.string.home_card_reset_soon)
        if (diffSec < 3600L) {
            val mins = (diffSec / 60L).coerceAtLeast(1L)
            return "${mins}m"
        }
        if (diffSec < 86_400L) {
            val hours = diffSec / 3600L
            val mins = (diffSec % 3600L) / 60L
            return if (mins >= 5L) "${hours}h${mins}m" else "${hours}h"
        }
        val days = diffSec / 86_400L
        val hours = (diffSec % 86_400L) / 3600L
        return if (hours > 0L) {
            stringResource(R.string.home_card_countdown_days_hours, days, hours)
        } else {
            stringResource(R.string.home_card_countdown_days, days)
        }
    }

    fun formatNumberClean(value: Double): String {
        val asLong = value.toLong()
        return if (value == asLong.toDouble()) asLong.toString()
        else String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')
    }

    fun formatTokensCompact(tokens: Long?): String {
        if (tokens == null) return ""
        return when {
            tokens >= 1_000_000_000L -> String.format(Locale.US, "%.2fB", tokens / 1_000_000_000.0)
            tokens >= 1_000_000L -> String.format(Locale.US, "%.1fM", tokens / 1_000_000.0)
            tokens >= 1_000L -> String.format(Locale.US, "%.1fK", tokens / 1_000.0)
            else -> tokens.toString()
        }
    }

    fun formatTopBarQuota(overview: AccountQuotaOverview?, currentModelId: String?): String {
        if (overview == null) return ""
        if (overview.status == ObservationStatus.UNAVAILABLE) return "额度不可读"
        if (overview.status == ObservationStatus.UNSUPPORTED) return "额度不支持"
        val lowest = selectLowestApplicableWindow(overview, currentModelId)
            ?: return if (overview.status == ObservationStatus.STALE) "额度快照过期" else ""
        val pct = lowest.remainingPercent.roundToInt()
        val prefix = formatCompactWindowDuration(lowest.window.durationSeconds)
        return if (overview.status == ObservationStatus.STALE) "$prefix 剩 $pct%(旧)" else "$prefix 剩 $pct%"
    }

    fun formatTopBarQuota(context: Context, overview: AccountQuotaOverview?, currentModelId: String?): String {
        if (overview == null) return ""
        if (overview.status == ObservationStatus.UNAVAILABLE) return context.getString(R.string.home_card_topbar_quota_unavailable)
        if (overview.status == ObservationStatus.UNSUPPORTED) return context.getString(R.string.home_card_topbar_quota_unsupported)
        val lowest = selectLowestApplicableWindow(overview, currentModelId)
            ?: return if (overview.status == ObservationStatus.STALE) context.getString(R.string.home_card_topbar_quota_stale) else ""
        val pct = lowest.remainingPercent.roundToInt()
        val prefix = formatCompactWindowDuration(context, lowest.window.durationSeconds)
        return if (overview.status == ObservationStatus.STALE) {
            context.getString(R.string.home_card_topbar_quota_remaining_stale, prefix, pct)
        } else {
            context.getString(R.string.home_card_topbar_quota_remaining, prefix, pct)
        }
    }

    @Composable
    fun localizedTopBarQuota(overview: AccountQuotaOverview?, currentModelId: String?): String {
        if (overview == null) return ""
        if (overview.status == ObservationStatus.UNAVAILABLE) return stringResource(R.string.home_card_topbar_quota_unavailable)
        if (overview.status == ObservationStatus.UNSUPPORTED) return stringResource(R.string.home_card_topbar_quota_unsupported)
        val lowest = selectLowestApplicableWindow(overview, currentModelId)
            ?: return if (overview.status == ObservationStatus.STALE) stringResource(R.string.home_card_topbar_quota_stale) else ""
        val pct = lowest.remainingPercent.roundToInt()
        val prefix = localizedCompactWindowDuration(lowest.window.durationSeconds)
        return if (overview.status == ObservationStatus.STALE) {
            stringResource(R.string.home_card_topbar_quota_remaining_stale, prefix, pct)
        } else {
            stringResource(R.string.home_card_topbar_quota_remaining, prefix, pct)
        }
    }

    fun mergeCodexQuota(
        previous: AccountQuotaOverview?, incoming: AccountQuotaOverview?, nowMs: Long = System.currentTimeMillis()
    ): AccountQuotaOverview? {
        if (incoming != null && incoming.accountRef != "codex:local") return previous
        if (incoming?.isSignedOut == true || incoming?.status == ObservationStatus.UNSUPPORTED) return incoming
        val prior = previous?.takeIf {
            it.accountRef == "codex:local" && !it.isFixture &&
                !it.isSignedOut && it.status != ObservationStatus.UNSUPPORTED &&
                (incoming?.accountEpoch == null || incoming.accountEpoch == it.accountEpoch)
        }
        fun measuredAt(value: AccountQuotaOverview) = AccountQuotaCache.parseObservedAtMs(value.observedAt) ?: 0L
        if (incoming != null && selectLowestApplicableWindow(incoming, null) != null) {
            if (incoming.status == ObservationStatus.STALE && !AccountQuotaCache.isWithinQuotaTtl(incoming.observedAt, nowMs)) {
                return incoming.copy(status = ObservationStatus.UNAVAILABLE, quotaPools = emptyList())
            }
            if (prior != null && selectLowestApplicableWindow(prior, null) != null &&
                measuredAt(prior) > measuredAt(incoming) &&
                AccountQuotaCache.isWithinQuotaTtl(prior.observedAt, nowMs)
            ) return prior
            return incoming
        }
        if (prior != null && AccountQuotaCache.isWithinQuotaTtl(prior.observedAt, nowMs) &&
            selectLowestApplicableWindow(prior, null) != null
        ) {
            return prior.copy(status = ObservationStatus.STALE)
        }
        return incoming?.copy(status = ObservationStatus.UNAVAILABLE)
    }

    fun formatTopBarContext(ctx: SessionContextSnapshot?): String {
        if (ctx == null) return ""
        if (ctx.status == ObservationStatus.UNAVAILABLE || ctx.status == ObservationStatus.UNSUPPORTED) return ""
        val staleSuffix = if (ctx.status == ObservationStatus.STALE) "(旧)" else ""
        val pct = ctx.occupancyPercent()
        if (pct != null) {
            return "上下文 ${pct.roundToInt()}%$staleSuffix"
        }
        val inp = ctx.occupiedTokens ?: ctx.inputTokens
        if (inp != null) {
            return "上下文 ${formatTokensCompact(inp)}$staleSuffix"
        }
        return ""
    }

    fun formatTopBarContext(context: Context, ctx: SessionContextSnapshot?): String {
        if (ctx == null) return ""
        if (ctx.status == ObservationStatus.UNAVAILABLE || ctx.status == ObservationStatus.UNSUPPORTED) return ""
        val stale = ctx.status == ObservationStatus.STALE
        val pct = ctx.occupancyPercent()
        if (pct != null) {
            val rounded = pct.roundToInt()
            return if (stale) {
                context.getString(R.string.home_card_topbar_ctx_pct_stale, rounded)
            } else {
                context.getString(R.string.home_card_topbar_ctx_pct, rounded)
            }
        }
        val inp = ctx.occupiedTokens ?: ctx.inputTokens
        if (inp != null) {
            val formatted = formatTokensCompact(inp)
            return if (stale) {
                context.getString(R.string.home_card_topbar_ctx_tokens_stale, formatted)
            } else {
                context.getString(R.string.home_card_topbar_ctx_tokens, formatted)
            }
        }
        return ""
    }

    @Composable
    fun localizedTopBarContext(ctx: SessionContextSnapshot?): String {
        if (ctx == null) return ""
        if (ctx.status == ObservationStatus.UNAVAILABLE || ctx.status == ObservationStatus.UNSUPPORTED) return ""
        val stale = ctx.status == ObservationStatus.STALE
        val pct = ctx.occupancyPercent()
        if (pct != null) {
            val rounded = pct.roundToInt()
            return if (stale) {
                stringResource(R.string.home_card_topbar_ctx_pct_stale, rounded)
            } else {
                stringResource(R.string.home_card_topbar_ctx_pct, rounded)
            }
        }
        val inp = ctx.occupiedTokens ?: ctx.inputTokens
        if (inp != null) {
            val formatted = formatTokensCompact(inp)
            return if (stale) {
                stringResource(R.string.home_card_topbar_ctx_tokens_stale, formatted)
            } else {
                stringResource(R.string.home_card_topbar_ctx_tokens, formatted)
            }
        }
        return ""
    }

    // ---- JSON / Map Parsers (Preserving 0, Omitting Null/Missing Fields; JVM unit-testable) ----


    fun parseAccountQuota(json: JSONObject): AccountQuotaOverview = WorkbenchModelParsers.parseAccountQuota(json)
    fun parseAccountQuotaMap(json: Map<String, Any?>): AccountQuotaOverview = WorkbenchModelParsers.parseAccountQuotaMap(json)
    fun parseSessionContext(json: JSONObject): SessionContextSnapshot = WorkbenchModelParsers.parseSessionContext(json)
    fun parseSessionContextMap(json: Map<String, Any?>): SessionContextSnapshot = WorkbenchModelParsers.parseSessionContextMap(json)
    fun serializeDraft(draft: SessionDraft): String = WorkbenchModelParsers.serializeDraft(draft)
    fun parseDraft(sessionId: String, raw: String): SessionDraft = WorkbenchModelParsers.parseDraft(sessionId, raw)

    fun fixtureAccountOverview(scenario: FixtureScenario, platform: String = "codex"): AccountQuotaOverview =
        WorkbenchFixtures.fixtureAccountOverview(scenario, platform)
    fun fixtureContextSnapshot(scenario: FixtureScenario, currentModelId: String? = null): SessionContextSnapshot =
        WorkbenchFixtures.fixtureContextSnapshot(scenario, currentModelId)
    fun fixtureModelSettings(scenario: FixtureScenario, sessionId: String): SessionCapabilities.ModelSettingsState =
        WorkbenchFixtures.fixtureModelSettings(scenario, sessionId)
    fun fixturePlanSteps(): List<PlanStepItem> = WorkbenchFixtures.fixturePlanSteps()
    fun fixturePlatformSchedules(): List<PlatformScheduleItem> = WorkbenchFixtures.fixturePlatformSchedules()
    fun fixtureSharedChanges(): List<SharedChangeItem> = WorkbenchFixtures.fixtureSharedChanges()
    fun fixturePartialCapabilitySessions(): List<PocketModels.SessionItem> = WorkbenchFixtures.fixturePartialCapabilitySessions()
}
