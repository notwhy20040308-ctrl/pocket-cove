package com.lumi.agentpocket

import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class IncidentExportTest {
    private val crash = AppLogManager.CRASH_MARKER
    private val stall = AppLogManager.ANR_MARKER
    private val zone = ZoneOffset.ofHours(8)

    private fun block(marker: String, iso: String, body: String) =
        "$marker\nTime    : 2026-11-30 16:14:41.000 ($iso)\nVersion : v1 (1)\n$body\n"

    private fun render(n: Int, stalls: String, crashes: String, runtime: String = "", tsv: String = "") =
        IncidentExport.recentReport(DiagnosticExportScope.Recent(n), stalls, crashes, runtime, tsv, zone)

    @Test fun newestOccurrencesAcrossBothFilesKeepTheWholeStackAndNearbyContextOnce() {
        val crashes = block(crash, "2026-11-29T23:42:35Z", "same failure · old") +
            block(crash, "2026-11-30T08:14:41Z", "same failure · new\nCaused by: detail\n  at bottom")
        val stalls = block(stall, "2026-11-30T08:14:12Z", "worker stack")
        val time = Instant.parse("2026-11-30T08:13:41Z").toEpochMilli()
        val tsv = "timestamp_ms\tcategory\n${time-30000}\toutside\n$time\ttarget\n"
        val runtime = listOf("16:13:41.000 before", "16:14:30.000 overlap", "16:14:56.000 after",
            "16:14:56.001 late", "12:00:00.000 unrelated").joinToString("\n") { "2026-11-30 $it" }
        val one = render(1, stalls, crashes, runtime, tsv)
        assertTrue(one.contains("本次导出 1 次，本机保留 3 次"))
        assertTrue(one.contains("new\nCaused by: detail\n  at bottom"))
        listOf("before", "after", "$time\ttarget").forEach { assertTrue(one.contains(it)) }
        listOf("old", "worker stack", "outside", "late", "unrelated").forEach { assertFalse(one.contains(it)) }
        val two = render(2, stalls, crashes, runtime, tsv)
        assertTrue(two.indexOf("same failure · new") < two.indexOf("worker stack"))
        assertEquals(1, Regex("overlap").findAll(two).count())
    }

    @Test fun oldFilesAndEmptyOrOversizedRequests() {
        assertThrows(IllegalArgumentException::class.java) { DiagnosticExportScope.Recent(0) }
        assertThrows(IllegalArgumentException::class.java) { DiagnosticExportScope.Recent(-1) }
        assertTrue(render(5, "", "").contains("本机暂无"))
        val legacy = "$stall\r\nTime : 2026-11-30 16:15:00.000\r\nold format"
        val undated = "$crash\nno time\nretained stack\n"
        val other = block(crash, "2026-11-30T08:14:41Z", "earlier")
        val all = render(Int.MAX_VALUE, legacy, undated + other)
        assertTrue(all.contains("本次导出 3 次"))
        assertTrue(all.indexOf("old format") < all.indexOf("earlier"))
        assertTrue(all.indexOf("earlier") < all.indexOf("retained stack"))
    }
}
