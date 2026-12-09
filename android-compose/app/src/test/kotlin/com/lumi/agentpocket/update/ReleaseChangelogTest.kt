package com.lumi.agentpocket.update

import com.lumi.agentpocket.ReleaseChangelog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseChangelogTest {
    @Test
    fun parseSortsDescendingFiltersInvalidEntriesAndFormatsNotes() {
        val sampleJson = """
            {
              "schemaVersion": 1,
              "releases": [
                {
                  "versionName": "1.0.391",
                  "versionCode": 410,
                  "date": "2026-12-09",
                  "title": "动态平台与移动路由声明升级",
                  "highlights": ["消费网关动态平台声明", "清理写死分支"]
                },
                {
                  "versionName": "1.0.392",
                  "versionCode": 411,
                  "date": "2026-12-09",
                  "title": "版本记录与本地关闭服务页",
                  "highlights": ["内置离线版本记录", "发版日志硬门禁", "支持页面安全关机"]
                },
                {
                  "versionName": "1.0.0",
                  "versionCode": 1,
                  "date": "2026-12-01",
                  "title": "",
                  "highlights": []
                }
              ]
            }
        """.trimIndent()

        val entries = ReleaseChangelog.parse("\uFEFF$sampleJson")
        assertEquals(2, entries.size)
        assertEquals(411L, entries[0].versionCode)
        assertEquals("1.0.392", entries[0].versionName)
        assertEquals(410L, entries[1].versionCode)

        val byCode = ReleaseChangelog.findForVersion(entries, 411L, "ignored")
        assertNotNull(byCode)
        assertEquals("1.0.392", byCode!!.versionName)

        val byName = ReleaseChangelog.findForVersion(entries, 0L, "1.0.391")
        assertNotNull(byName)
        assertEquals(410L, byName!!.versionCode)

        assertNull(ReleaseChangelog.findForVersion(entries, 999L, "9.9.9"))

        val formatted = ReleaseChangelog.formatNotes(byCode)
        assertTrue(formatted.startsWith("版本记录与本地关闭服务页\n"))
        assertTrue(formatted.contains("• 内置离线版本记录"))
        assertTrue(formatted.contains("• 支持页面安全关机"))
    }

    @Test
    fun parseGracefullyHandlesMalformedOrEmptyPayloads() {
        assertEquals(emptyList<Any>(), ReleaseChangelog.parse(""))
        assertEquals(emptyList<Any>(), ReleaseChangelog.parse("{not-json"))
        assertEquals(emptyList<Any>(), ReleaseChangelog.parse("""{"schemaVersion":1,"releases":[{"versionName":"1.0.1"}]}"""))
    }
}
