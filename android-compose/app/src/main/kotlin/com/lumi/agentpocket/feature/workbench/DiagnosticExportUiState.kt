package com.lumi.agentpocket

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal enum class DiagnosticExportMode {
    RECENT,
    ALL
}

internal object DiagnosticExportDefaults {
    const val DEFAULT_RECENT_COUNT: Int = 1
    const val MIN_RECENT_COUNT: Int = 1
    const val MAX_RECENT_COUNT: Int = 99
    val QUICK_PRESETS: List<Int> = listOf(1, 3, 5)

    private val FILE_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

    fun formatTimestamp(now: Instant, zone: ZoneId = ZoneId.systemDefault()): String =
        FILE_TIME_FMT.format(now.atZone(zone))
}

internal fun clampRecentIncidentCount(value: Int): Int =
    value.coerceIn(DiagnosticExportDefaults.MIN_RECENT_COUNT, DiagnosticExportDefaults.MAX_RECENT_COUNT)

/**
 * Parses a positive incident count string (`1..99`).
 * Returns `null` for blank, zero, negative, or non-digit strings; positive integers larger than
 * [DiagnosticExportDefaults.MAX_RECENT_COUNT] are safely clamped to `99` without overflow.
 */
internal fun parseRecentIncidentCount(raw: String): Int? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    if (trimmed.any { it !in '0'..'9' }) return null
    val withoutLeadingZeros = trimmed.trimStart('0')
    if (withoutLeadingZeros.isEmpty()) return null
    if (withoutLeadingZeros.length > 9) return DiagnosticExportDefaults.MAX_RECENT_COUNT
    val parsed = withoutLeadingZeros.toLongOrNull() ?: return DiagnosticExportDefaults.MAX_RECENT_COUNT
    if (parsed <= 0L) return null
    return parsed.coerceAtMost(DiagnosticExportDefaults.MAX_RECENT_COUNT.toLong()).toInt()
}

internal fun resolveExportScope(
    mode: DiagnosticExportMode,
    recentCount: Int,
    recentCountInput: String = recentCount.toString()
): DiagnosticExportScope = when (mode) {
    DiagnosticExportMode.ALL -> DiagnosticExportScope.All
    DiagnosticExportMode.RECENT -> {
        val count = parseRecentIncidentCount(recentCountInput) ?: clampRecentIncidentCount(recentCount)
        DiagnosticExportScope.Recent(count)
    }
}

internal fun buildExportFileName(
    scope: DiagnosticExportScope,
    now: Instant = Instant.now(),
    zone: ZoneId = ZoneId.systemDefault()
): String {
    val stamp = DiagnosticExportDefaults.formatTimestamp(now, zone)
    return when (scope) {
        DiagnosticExportScope.All -> "agentpocket-all-$stamp.txt"
        is DiagnosticExportScope.Recent -> "agentpocket-recent-${scope.count}-$stamp.txt"
    }
}

internal fun formatExportScopeHint(scope: DiagnosticExportScope): String = when (scope) {
    is DiagnosticExportScope.Recent ->
        "含崩溃与 ANR 合计最近 ${scope.count} 次完整堆栈，及每次前 60 秒 / 后 15 秒运行与网络上下文"
    DiagnosticExportScope.All ->
        "含全部主线程卡顿堆栈、崩溃记录、运行日志、网络事件及脱敏后的进程 logcat。"
}

internal fun formatExportPrimaryActionLabel(scope: DiagnosticExportScope, busy: Boolean): String = when {
    busy -> "正在生成日志…"
    scope is DiagnosticExportScope.Recent -> "保存到文件 · 最近 ${scope.count} 次"
    else -> "保存到文件 · 全部日志"
}

internal fun formatExportSavedNotice(scope: DiagnosticExportScope): String = when (scope) {
    is DiagnosticExportScope.Recent -> "已保存最近 ${scope.count} 次故障日志"
    DiagnosticExportScope.All -> "已保存全部诊断日志"
}

internal fun formatExportSharedNotice(scope: DiagnosticExportScope): String = when (scope) {
    is DiagnosticExportScope.Recent -> "已打开最近 ${scope.count} 次故障日志分享"
    DiagnosticExportScope.All -> "已打开全部日志文件分享"
}

/**
 * Pure UI state model for scoped diagnostic log export & share (ISS-214).
 *
 * Defaults to [DiagnosticExportMode.RECENT] with `M = 1` ([DiagnosticExportScope.Recent] of 1)
 * for immediate post-crash/ANR reporting. Switching to [DiagnosticExportMode.ALL] and back
 * preserves [recentCount]. Initiating SAF `CreateDocument` locks the chosen scope into
 * [pendingSaveScope] so asynchronous picker callbacks always write the exact initiated scope.
 */
internal data class DiagnosticExportUiState(
    val mode: DiagnosticExportMode = DiagnosticExportMode.RECENT,
    val recentCount: Int = DiagnosticExportDefaults.DEFAULT_RECENT_COUNT,
    val recentCountInput: String = DiagnosticExportDefaults.DEFAULT_RECENT_COUNT.toString(),
    val pendingSaveScope: DiagnosticExportScope? = null
) {
    init {
        require(recentCount in DiagnosticExportDefaults.MIN_RECENT_COUNT..DiagnosticExportDefaults.MAX_RECENT_COUNT) {
            "recentCount must be within ${DiagnosticExportDefaults.MIN_RECENT_COUNT}..${DiagnosticExportDefaults.MAX_RECENT_COUNT}"
        }
    }

    val effectiveRecentCount: Int
        get() = parseRecentIncidentCount(recentCountInput) ?: recentCount

    val activeScope: DiagnosticExportScope
        get() = resolveExportScope(mode = mode, recentCount = recentCount, recentCountInput = recentCountInput)

    val canDecrementRecent: Boolean
        get() = effectiveRecentCount > DiagnosticExportDefaults.MIN_RECENT_COUNT

    val canIncrementRecent: Boolean
        get() = effectiveRecentCount < DiagnosticExportDefaults.MAX_RECENT_COUNT

    fun selectMode(nextMode: DiagnosticExportMode): DiagnosticExportUiState {
        val committedCount = effectiveRecentCount
        return copy(
            mode = nextMode,
            recentCount = committedCount,
            recentCountInput = committedCount.toString()
        )
    }

    fun selectRecentPreset(count: Int): DiagnosticExportUiState {
        val clamped = clampRecentIncidentCount(count)
        return copy(
            mode = DiagnosticExportMode.RECENT,
            recentCount = clamped,
            recentCountInput = clamped.toString()
        )
    }

    fun stepRecentCount(delta: Int): DiagnosticExportUiState {
        val next = clampRecentIncidentCount(effectiveRecentCount + delta)
        return copy(
            mode = DiagnosticExportMode.RECENT,
            recentCount = next,
            recentCountInput = next.toString()
        )
    }

    fun updateRecentCountInput(raw: String): DiagnosticExportUiState {
        val digitsOnly = raw.filter { it in '0'..'9' }
        if (digitsOnly.isEmpty()) {
            return copy(mode = DiagnosticExportMode.RECENT, recentCountInput = "")
        }
        val parsed = parseRecentIncidentCount(digitsOnly)
        return if (parsed != null) {
            copy(
                mode = DiagnosticExportMode.RECENT,
                recentCount = parsed,
                recentCountInput = parsed.toString()
            )
        } else {
            // Only zeros entered (e.g. "0"): keep last valid recentCount and clear invalid zero input.
            copy(
                mode = DiagnosticExportMode.RECENT,
                recentCountInput = ""
            )
        }
    }

    fun commitRecentCountInput(): DiagnosticExportUiState {
        val committed = effectiveRecentCount
        return copy(
            recentCount = committed,
            recentCountInput = committed.toString()
        )
    }

    /**
     * Commits any in-progress count input and locks the exact [DiagnosticExportScope] into
     * [pendingSaveScope] before launching Android's SAF `CreateDocument` picker.
     */
    fun beginSave(): Pair<DiagnosticExportUiState, DiagnosticExportScope> {
        val committed = commitRecentCountInput()
        val lockedScope = committed.activeScope
        return committed.copy(pendingSaveScope = lockedScope) to lockedScope
    }

    /**
     * Consumes and clears [pendingSaveScope] when SAF `CreateDocument` completes or cancels.
     */
    fun consumePendingSaveScope(): Pair<DiagnosticExportUiState, DiagnosticExportScope?> {
        val locked = pendingSaveScope
        return copy(pendingSaveScope = null) to locked
    }
}

internal fun encodeDiagnosticExportUiState(state: DiagnosticExportUiState): List<Any> {
    val pendingKind: String
    val pendingCount: Int
    when (val pending = state.pendingSaveScope) {
        null -> {
            pendingKind = "NONE"
            pendingCount = 0
        }
        DiagnosticExportScope.All -> {
            pendingKind = "ALL"
            pendingCount = 0
        }
        is DiagnosticExportScope.Recent -> {
            pendingKind = "RECENT"
            pendingCount = pending.count
        }
    }
    return listOf(
        state.mode.name,
        state.recentCount,
        state.recentCountInput,
        pendingKind,
        pendingCount
    )
}

internal fun decodeDiagnosticExportUiState(saved: List<Any>): DiagnosticExportUiState {
    val mode = runCatching {
        DiagnosticExportMode.valueOf(saved.getOrNull(0) as? String ?: "")
    }.getOrDefault(DiagnosticExportMode.RECENT)
    val recentCount = clampRecentIncidentCount(
        (saved.getOrNull(1) as? Int) ?: DiagnosticExportDefaults.DEFAULT_RECENT_COUNT
    )
    val recentCountInput = (saved.getOrNull(2) as? String) ?: recentCount.toString()
    val pendingScope = when (saved.getOrNull(3) as? String) {
        "ALL" -> DiagnosticExportScope.All
        "RECENT" -> DiagnosticExportScope.Recent(
            clampRecentIncidentCount((saved.getOrNull(4) as? Int) ?: recentCount)
        )
        else -> null
    }
    return DiagnosticExportUiState(
        mode = mode,
        recentCount = recentCount,
        recentCountInput = recentCountInput,
        pendingSaveScope = pendingScope
    )
}

internal val DiagnosticExportUiStateSaver: Saver<DiagnosticExportUiState, Any> = listSaver(
    save = { encodeDiagnosticExportUiState(it) },
    restore = { decodeDiagnosticExportUiState(it) }
)
