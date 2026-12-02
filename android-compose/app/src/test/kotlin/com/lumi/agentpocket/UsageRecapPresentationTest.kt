package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageRecapPresentationTest {

    @Test
    fun heatTierForClassifiesZeroThroughPeakMonotonically() {
        assertEquals(RecapHeatTier.ZERO, UsageRecapPresentation.heatTierFor(0L, 100L))
        assertEquals(RecapHeatTier.ZERO, UsageRecapPresentation.heatTierFor(5L, 0L))
        assertEquals(RecapHeatTier.LOW, UsageRecapPresentation.heatTierFor(10L, 100L))
        assertEquals(RecapHeatTier.MEDIUM, UsageRecapPresentation.heatTierFor(35L, 100L))
        assertEquals(RecapHeatTier.HIGH, UsageRecapPresentation.heatTierFor(64L, 100L))
        assertEquals(RecapHeatTier.PEAK, UsageRecapPresentation.heatTierFor(100L, 100L))
    }

    @Test
    fun dailyHeatCellsAndCalendarGridAlignMonToSunAndPickDefaultDate() {
        // 2026-11-25 is Wednesday (DayOfWeek.WEDNESDAY = 3 -> 2 leading nulls for Mon, Tue)
        val series = listOf(
            RecapDailyPoint("2026-11-25", 10L),
            RecapDailyPoint("2026-11-26", 0L),
            RecapDailyPoint("2026-11-27", 90L),
            RecapDailyPoint("2026-11-28", 0L)
        )
        val cells = UsageRecapPresentation.buildDailyHeatCells(series)
        assertEquals(4, cells.size)
        assertEquals("11-25", cells[0].shortDate)
        assertEquals(25, cells[0].dayOfMonth)
        assertEquals("周三", cells[0].weekdayLabel)
        assertEquals("10%", cells[0].sharePct)
        assertEquals(RecapHeatTier.LOW, cells[0].tier)

        assertEquals(RecapHeatTier.ZERO, cells[1].tier)
        assertEquals("0%", cells[1].sharePct)

        assertEquals(RecapHeatTier.PEAK, cells[2].tier)
        assertEquals("90%", cells[2].sharePct)

        val grid = UsageRecapPresentation.buildCalendarAlignedGrid(cells)
        assertEquals(6, grid.size)
        assertNull(grid[0])
        assertNull(grid[1])
        assertEquals("2026-11-25", grid[2]?.date)
        assertEquals("2026-11-28", grid[5]?.date)

        // Default selection prefers the latest active day
        assertEquals("2026-11-27", UsageRecapPresentation.defaultSelectedDate(cells))

        // Falls back to last day when all days are 0
        val allZero = UsageRecapPresentation.buildDailyHeatCells(
            listOf(RecapDailyPoint("2026-11-25", 0L), RecapDailyPoint("2026-11-26", 0L))
        )
        assertEquals("2026-11-26", UsageRecapPresentation.defaultSelectedDate(allZero))
    }

    @Test
    fun hourlyBucketsNormalize24SlotsAndHighlightPeakHour() {
        val sparse = listOf(0L, 2L, 0L, 18L)
        val buckets = UsageRecapPresentation.buildHourlyBuckets(sparse, peakHour = null)
        assertEquals(24, buckets.size)
        assertEquals("00:00", buckets[0].label)
        assertEquals("00:00–01:00", buckets[0].rangeLabel)
        assertEquals("23:00–24:00", buckets[23].rangeLabel)
        assertTrue(buckets[3].isPeak)
        assertEquals(RecapHeatTier.PEAK, buckets[3].tier)
        assertFalse(buckets[1].isPeak)
        assertEquals(RecapHeatTier.LOW, buckets[1].tier)
        assertEquals("高峰 03:00 · 18 次", UsageRecapPresentation.formatPeakHourLabel(3, 18L))
        assertNull(UsageRecapPresentation.formatPeakHourLabel(3, 0L))
    }

    @Test
    fun modelSlugSanitizationCleansRawSlugsInModelsSessionsAndOneLiner() {
        assertEquals("Gemini 4 Neon", UsageRecapPresentation.cleanModelLabel("gemini-4-neon"))
        assertEquals("Gemini 4 Neon", UsageRecapPresentation.cleanModelLabel("", "models/gemini-4-neon"))
        assertEquals("Claude Opus 4.6", UsageRecapPresentation.cleanModelLabel("claude-opus-4-6"))
        assertEquals("GPT 6.2 Sol", UsageRecapPresentation.cleanModelLabel("GPT 6.2 Sol"))

        val models = listOf(
            RecapModelItem("gemini-4-neon", "gemini-4-neon", 50L, 0.5, 12_000L, listOf("antigravity"))
        )
        val cleanedLine = UsageRecapPresentation.cleanOneLiner(
            "今天最常用 gemini-4-neon 和 claude-opus-4-6，缓存命中很高。",
            models
        )
        assertTrue(cleanedLine.contains("Gemini 4 Neon"))
        assertTrue(cleanedLine.contains("Claude Opus 4.6"))
        assertFalse(cleanedLine.contains("gemini-4-neon"))

        val session = RecapSessionItem(
            sessionId = "antigravity:s1",
            agent = "antigravity",
            title = "精修热图与回顾",
            requests = 32L,
            outputTokens = 14_500L,
            lastActiveAt = "2026-11-28T06:00:00Z",
            topModel = "gemini-4-neon",
            topEffort = "high",
            projectHint = "agent-pocket"
        )
        val meta = UsageRecapPresentation.buildSessionMeta(session, agentLabel = "Antigravity")
        assertTrue(meta.contains("Antigravity"))
        assertTrue(meta.contains("32 次"))
        assertTrue(meta.contains("14.5K"))
        assertTrue(meta.contains("Gemini 4 Neon"))
        assertTrue(meta.contains("高"))
        assertFalse(meta.contains("gemini-4-neon"))
    }

    @Test
    fun heroKpisAndTokenCellsMatchReportingSemanticsWithoutDoubleCounting() {
        val summary = RecapSummary(
            title = "火力全开",
            badge = "高效节奏",
            oneLiner = "高命中",
            totalRequests = 200L,
            activeSessions = 5,
            activeDays = 6,
            totalDays = 7,
            peakHour = 9,
            peakHourRequests = 40L,
            cacheHitRate = 0.85,
            deltaRequestsPct = 12.0
        )
        val breakdown = RecapTokenBreakdown(
            freshInputTokens = 100_000L,
            cachedInputTokens = 900_000L,
            outputTokens = 40_000L,
            thinkingTokens = 10_000L,
            totalInputTokens = 1_000_000L,
            totalTokens = 1_040_000L,
            cacheHitRate = 0.90
        )

        val dayKpis = UsageRecapPresentation.buildHeroKpis(summary, breakdown, period = "day")
        assertEquals(3, dayKpis.size)
        assertEquals("总 Token", dayKpis[0].label)
        assertEquals("1.0M", dayKpis[0].value)
        assertEquals("推进会话", dayKpis[1].label)
        assertEquals("5", dayKpis[1].value)
        assertEquals("90%", dayKpis[2].value)

        val weekKpis = UsageRecapPresentation.buildHeroKpis(summary, breakdown, period = "week")
        assertEquals("活跃天数", weekKpis[1].label)
        assertEquals("6/7", weekKpis[1].value)

        val cells = UsageRecapPresentation.buildTokenCells(breakdown)
        assertEquals(4, cells.size)
        // Output bar excludes thinking so stacked bar doesn't double-count, while display keeps total output
        assertEquals(30_000L, cells[2].barTokens)
        assertEquals(40_000L, cells[2].displayTokens)
        assertEquals("占输出 25%", cells[3].shareText)

        assertEquals("<1%", UsageRecapPresentation.formatSharePct(1L, 1_000L))
        assertEquals("0%", UsageRecapPresentation.formatSharePct(0L, 1_000L))
        assertEquals("每日 23:59 归档", UsageRecapPresentation.formatFooterCaption(""))
    }
}
