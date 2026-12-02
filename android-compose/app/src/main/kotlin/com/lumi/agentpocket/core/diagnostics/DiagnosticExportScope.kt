package com.lumi.agentpocket

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.TreeSet

/** All locally retained diagnostics, or the newest [Recent.count] crash/stall occurrences combined. */
sealed interface DiagnosticExportScope {
    data object All : DiagnosticExportScope
    data class Recent(val count: Int) : DiagnosticExportScope {
        init { require(count > 0) { "故障次数必须为正数" } }
    }
}

internal object IncidentExport {
    private val localFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
    private const val BEFORE_MS = 60_000L
    private const val AFTER_MS = 15_000L

    private data class Incident(val timeMs: Long?, val text: String)

    private fun localMillis(text: String, zone: ZoneId): Long? {
        if (text.length < 23) return null
        return try {
            LocalDateTime.parse(text.substring(0, 23), localFormat).atZone(zone).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) { null }
    }

    private fun incidentTime(block: String, zone: ZoneId): Long? {
        val header = block.lineSequence().drop(1).firstOrNull()?.trim().orEmpty()
        if (header.substringBefore(':').trim() != "Time") return null
        val time = header.substringAfter(':').trim()
        val iso = time.substringAfter('(', "").substringBefore(')')
        return try {
            Instant.parse(iso).toEpochMilli()
        } catch (_: DateTimeParseException) { localMillis(time, zone) }
    }

    private fun blocks(content: String, marker: String, zone: ZoneId): List<Incident> {
        val starts = Regex("(?m)^" + Regex.escape(marker) + "[ \\t]*\\r?$")
            .findAll(content).map { it.range.first }.toList()
        return starts.mapIndexed { index, start ->
            val block = content.substring(start, starts.getOrNull(index + 1) ?: content.length).trimEnd()
            Incident(incidentTime(block, zone), block)
        }
    }

    fun recentReport(scope: DiagnosticExportScope.Recent, stalls: String, crashes: String, runtime: String,
                     network: String, zone: ZoneId = ZoneId.systemDefault()): String {
        val all = blocks(stalls, AppLogManager.ANR_MARKER, zone) + blocks(crashes, AppLogManager.CRASH_MARKER, zone)
        // As a tie-break, prefer later appended blocks. Undated legacy records follow dated ones.
        val selected = all.asReversed().sortedByDescending { it.timeMs }.take(scope.count)
        val times = selected.mapNotNullTo(TreeSet()) { it.timeMs }
        fun inWindow(timeMs: Long?): Boolean {
            if (timeMs == null) return false
            val next = times.ceiling(timeMs - AFTER_MS) ?: return false
            return next <= timeMs + BEFORE_MS
        }
        return buildString {
            appendLine("范围：最近 ${scope.count} 次崩溃或卡顿，本次导出 ${selected.size} 次，本机保留 ${all.size} 次。")
            if (selected.isEmpty()) {
                appendLine("本机暂无崩溃或卡顿记录。")
                return@buildString
            }
            appendLine()
            selected.forEach { appendLine(it.text); appendLine() }
            appendLine("故障前 60 秒至后 15 秒的运行日志")
            val nearby = runtime.lineSequence().filter { inWindow(localMillis(it, zone)) }.joinToString("\n")
            appendLine(nearby.ifEmpty { "（无对应运行日志）" })
            appendLine()
            appendLine("同一时段的网络事件")
            val header = network.lineSequence().firstOrNull().orEmpty()
            if (header.startsWith("timestamp_ms\t")) {
                val rows = network.lineSequence().drop(1)
                    .filter { inWindow(it.substringBefore('\t').toLongOrNull()) }.joinToString("\n")
                if (rows.isNotEmpty()) { appendLine(header); appendLine(rows) }
                else appendLine("（无对应网络事件）")
            } else appendLine("（网络诊断数据不可用）")
        }
    }
}
