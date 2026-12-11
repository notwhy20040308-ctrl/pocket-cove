package com.lumi.agentpocket

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.lumi.agentpocket.R
import java.util.Locale

/**
 * Derived UI presentation status for a session (ISS-076).
 *
 * Strictly a view-layer projection: the wire/protocol status (`idle` / `running` / `streaming` / `waiting`)
 * is never mutated, so send controls (`queue` / `steer`) and stop-button capability gating stay intact.
 */
enum class SessionDisplayKind {
    RUNNING,
    WAITING,
    SUBAGENT_ACTIVE,
    BACKGROUND_ACTIVE,
    IDLE
}

data class SessionDisplayStatus(
    val kind: SessionDisplayKind,
    val directoryLabel: String,
    val topBarLabel: String,
    val activeSubagentCount: Int = 0,
    @StringRes val directoryLabelRes: Int = R.string.status_idle,
    @StringRes val topBarLabelRes: Int = R.string.status_idle,
    val hasCustomTopBarLabel: Boolean = false,
    val backgroundTaskCount: Int = 0
) {
    val isPrimaryActive: Boolean
        get() = kind == SessionDisplayKind.RUNNING || kind == SessionDisplayKind.WAITING

    val isBackgroundDerived: Boolean
        get() = kind == SessionDisplayKind.SUBAGENT_ACTIVE || kind == SessionDisplayKind.BACKGROUND_ACTIVE

    val hasActiveIndicator: Boolean
        get() = kind != SessionDisplayKind.IDLE

    @Composable
    fun localizedDirectoryLabel(): String = when {
        kind == SessionDisplayKind.BACKGROUND_ACTIVE && backgroundTaskCount > 0 ->
            if (shouldUseEnglishModelLabels()) "$backgroundTaskCount bg tasks" else "后台 $backgroundTaskCount 个任务"
        else -> stringResource(directoryLabelRes)
    }

    @Composable
    fun localizedTopBarLabel(): String = when {
        kind == SessionDisplayKind.SUBAGENT_ACTIVE -> stringResource(topBarLabelRes, activeSubagentCount)
        kind == SessionDisplayKind.BACKGROUND_ACTIVE && backgroundTaskCount > 0 ->
            if (shouldUseEnglishModelLabels()) "Idle · $backgroundTaskCount bg" else "空闲 · $backgroundTaskCount 后台任务"
        hasCustomTopBarLabel -> topBarLabel
        else -> stringResource(topBarLabelRes)
    }
}

object SessionDisplayStatusResolver {
    val BackgroundActiveLight = Color(0xFF2684F0)
    val BackgroundActiveDark = Color(0xFF3294FF)
    internal val RunningLight = Color(0xFF14B88A)
    internal val RunningDark = Color(0xFF4EF6B8)
    internal val WaitingLight = Color(0xFFE58D2E)
    internal val WaitingDark = Color(0xFFF2A650)

    internal fun statusLabel(status: String): String = when (status) {
        "running" -> "运行中"
        "unknown" -> "状态待同步"
        "waiting" -> "等待中"
        "accepted" -> "已到 PC"
        "queued" -> "等待发送"
        "applied" -> "窗口接手"
        "uncertain" -> "结果待核对"
        "cancelled" -> "已撤回"
        "rejected", "error" -> "异常"
        "done", "verified", "completed" -> "已完成"
        else -> "空闲"
    }

    fun resolve(
        status: String?,
        activeSubagentCount: Int = 0,
        backgroundActive: Boolean = false,
        backgroundTaskCount: Int = 0
    ): SessionDisplayStatus {
        val normalized = status?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val safeSubagents = activeSubagentCount.coerceAtLeast(0)
        val safeBgTasks = backgroundTaskCount.coerceAtLeast(0)
        val hasBg = backgroundActive || safeBgTasks > 0
        return when {
            normalized == "running" || normalized == "streaming" -> SessionDisplayStatus(
                kind = SessionDisplayKind.RUNNING,
                directoryLabel = "运行中",
                topBarLabel = "运行中",
                activeSubagentCount = safeSubagents,
                directoryLabelRes = R.string.status_running,
                topBarLabelRes = R.string.status_running
            )
            normalized == "waiting" -> SessionDisplayStatus(
                kind = SessionDisplayKind.WAITING,
                directoryLabel = "等待中",
                topBarLabel = "等待中",
                activeSubagentCount = safeSubagents,
                directoryLabelRes = R.string.status_waiting,
                topBarLabelRes = R.string.status_waiting
            )
            (normalized.isEmpty() || normalized == "idle") && safeSubagents > 0 -> SessionDisplayStatus(
                kind = SessionDisplayKind.SUBAGENT_ACTIVE,
                directoryLabel = "子代理运行中",
                topBarLabel = "空闲 · $safeSubagents 子代理",
                activeSubagentCount = safeSubagents,
                directoryLabelRes = R.string.home_status_subagent_dir,
                topBarLabelRes = R.string.home_status_subagent_topbar
            )
            (normalized.isEmpty() || normalized == "idle") && hasBg -> SessionDisplayStatus(
                kind = SessionDisplayKind.BACKGROUND_ACTIVE,
                directoryLabel = if (safeBgTasks > 0) "后台 $safeBgTasks 个任务" else "后台任务中",
                topBarLabel = if (safeBgTasks > 0) "空闲 · $safeBgTasks 后台任务" else "空闲 · 后台任务",
                activeSubagentCount = 0,
                directoryLabelRes = R.string.home_status_background_dir,
                topBarLabelRes = R.string.home_status_background_topbar,
                backgroundTaskCount = safeBgTasks
            )
            else -> {
                val isIdle = normalized.isEmpty() || normalized == "idle"
                SessionDisplayStatus(
                    kind = SessionDisplayKind.IDLE,
                    directoryLabel = "空闲",
                    topBarLabel = if (isIdle) "空闲" else statusLabel(normalized),
                    activeSubagentCount = safeSubagents,
                    directoryLabelRes = R.string.status_idle,
                    topBarLabelRes = R.string.status_idle,
                    hasCustomTopBarLabel = !isIdle
                )
            }
        }
    }

    fun accentColor(
        status: SessionDisplayStatus,
        night: Boolean,
        idleColor: Color,
        runningAccent: Color = if (night) RunningDark else RunningLight
    ): Color = when (status.kind) {
        SessionDisplayKind.RUNNING -> runningAccent
        SessionDisplayKind.WAITING -> if (night) WaitingDark else WaitingLight
        SessionDisplayKind.SUBAGENT_ACTIVE,
        SessionDisplayKind.BACKGROUND_ACTIVE -> if (night) BackgroundActiveDark else BackgroundActiveLight
        SessionDisplayKind.IDLE -> idleColor
    }
}

/**
 * Duration of the one-shot "starburst gently settles" confirmation window after an agent run
 * completes (`RUNNING -> IDLE`) inside the same active session (ISS-224).
 */
internal const val AGENT_PRESENCE_SETTLED_DURATION_MS = 800L

/**
 * Visual presence state for the chat top bar brand indicator (ISS-224):
 * - [IDLE]: Calm resting dot (or muted background-active tint when secondary tasks run).
 * - [RUNNING]: Mini 42% golden starburst with soft zero-scale luminance breathing (`0.52f <-> 1.0f`).
 * - [WAITING]: Warm amber / gold-seal slow pulse indicating "your turn" (waiting input or pending card).
 * - [SETTLED_JUST_NOW]: One-shot ~800ms emerald / pine starburst settle cue on same-session `RUNNING -> IDLE`.
 */
internal enum class AgentPresenceVisualState {
    IDLE,
    RUNNING,
    WAITING,
    SETTLED_JUST_NOW
}

internal data class AgentPresenceTrackerState(
    val sessionId: String = "",
    val lastBaseState: AgentPresenceVisualState = AgentPresenceVisualState.IDLE,
    val settledUntilMs: Long = 0L
)

internal data class AgentPresenceStepResult(
    val visualState: AgentPresenceVisualState,
    val tracker: AgentPresenceTrackerState,
    val justSettled: Boolean
)

internal fun resolveBaseAgentPresenceState(
    displayStatus: SessionDisplayStatus,
    hasPendingInteraction: Boolean = false
): AgentPresenceVisualState = when {
    hasPendingInteraction || displayStatus.kind == SessionDisplayKind.WAITING -> AgentPresenceVisualState.WAITING
    displayStatus.kind == SessionDisplayKind.RUNNING -> AgentPresenceVisualState.RUNNING
    else -> AgentPresenceVisualState.IDLE
}

/**
 * Pure deterministic presence state machine (ISS-224):
 * - Switching to a different `sessionId` always resets cleanly and NEVER triggers [AgentPresenceVisualState.SETTLED_JUST_NOW].
 * - Within the same `sessionId`, transitioning from [AgentPresenceVisualState.RUNNING] to [AgentPresenceVisualState.IDLE]
 *   arms a one-shot [settledDurationMs] (~800ms) [AgentPresenceVisualState.SETTLED_JUST_NOW] window.
 */
internal fun stepAgentPresenceState(
    previous: AgentPresenceTrackerState,
    sessionId: String,
    displayStatus: SessionDisplayStatus,
    hasPendingInteraction: Boolean = false,
    nowMs: Long,
    settledDurationMs: Long = AGENT_PRESENCE_SETTLED_DURATION_MS
): AgentPresenceStepResult {
    val base = resolveBaseAgentPresenceState(displayStatus, hasPendingInteraction)
    if (previous.sessionId != sessionId) {
        val next = AgentPresenceTrackerState(
            sessionId = sessionId,
            lastBaseState = base,
            settledUntilMs = 0L
        )
        return AgentPresenceStepResult(visualState = base, tracker = next, justSettled = false)
    }

    if (base == AgentPresenceVisualState.RUNNING || base == AgentPresenceVisualState.WAITING) {
        val next = AgentPresenceTrackerState(
            sessionId = sessionId,
            lastBaseState = base,
            settledUntilMs = 0L
        )
        return AgentPresenceStepResult(visualState = base, tracker = next, justSettled = false)
    }

    // base == IDLE within the same session
    if (previous.lastBaseState == AgentPresenceVisualState.RUNNING && settledDurationMs > 0L) {
        val until = nowMs + settledDurationMs
        val next = AgentPresenceTrackerState(
            sessionId = sessionId,
            lastBaseState = AgentPresenceVisualState.IDLE,
            settledUntilMs = until
        )
        return AgentPresenceStepResult(
            visualState = AgentPresenceVisualState.SETTLED_JUST_NOW,
            tracker = next,
            justSettled = true
        )
    }

    if (previous.settledUntilMs > nowMs) {
        return AgentPresenceStepResult(
            visualState = AgentPresenceVisualState.SETTLED_JUST_NOW,
            tracker = previous.copy(lastBaseState = AgentPresenceVisualState.IDLE),
            justSettled = false
        )
    }

    val next = AgentPresenceTrackerState(
        sessionId = sessionId,
        lastBaseState = AgentPresenceVisualState.IDLE,
        settledUntilMs = 0L
    )
    return AgentPresenceStepResult(
        visualState = AgentPresenceVisualState.IDLE,
        tracker = next,
        justSettled = false
    )
}
