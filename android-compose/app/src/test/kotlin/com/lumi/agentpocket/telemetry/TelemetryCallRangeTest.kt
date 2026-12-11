package com.lumi.agentpocket

import com.lumi.agentpocket.SessionTelemetryModels.TelemetryStepItem
import com.lumi.agentpocket.skin.glass.GlassMaterialSource
import java.time.LocalDate
import java.time.ZoneId
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.*
import org.junit.Test
import com.lumi.agentpocket.skin.glass.resolveGlassUiSkinTokens
import com.lumi.agentpocket.skin.paper.resolvePaperUiSkinTokens

class TelemetryCallRangeTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val monday = LocalDate.of(2026, 11, 30)

    private fun step(
        id: String,
        at: String,
        hit: Double? = null,
        duration: Long? = null,
        promptTokens: Long = 0L,
        cachedInputTokens: Long? = null,
        freshInputTokens: Long? = null,
        outputTokens: Long = 0L
    ) = TelemetryStepItem(
        stepId = id, stepIndex = 1, createdAt = at, agentId = "main",
        agentLabel = "主代理", agentKind = "main", purpose = "chat", modelId = "test",
        modelLabel = "test", status = "done", promptTokens = promptTokens,
        freshInputTokens = freshInputTokens, cachedInputTokens = cachedInputTokens,
        outputTokens = outputTokens, cacheHitPct = hit, durationMs = duration
    )

    private val rows = listOf(
        step("y", "2026-11-29T15:59:59Z", 100.0, 9000),
        step("a", "2026-11-29T16:00:00Z", 0.0, 1300),
        step("b", "2026-11-30T02:00:00+08:00", 80.0, 2000),
        step("c", "2026-11-30T01:00:00Z"),
        step("u", "")
    )

    @Test fun localMidnightAndMondayFilterTheSameRowsAsTheSummary() {
        val days = groupCallDays(rows, zone)
        assertEquals(listOf("今日", "昨日", "日期未知"), days.map { it.label(monday) })
        val current = days.inRange(TelemetryCallRange.TODAY, monday)
        assertEquals(current, days.inRange(TelemetryCallRange.WEEK, monday))
        assertEquals(CallSummary(3, 40.0, 3300), summarizeCalls(current))
        assertEquals(5, summarizeCalls(days.inRange(TelemetryCallRange.ALL, monday)).count)
        assertEquals(listOf("a", "b", "c"), current.single().steps.map { it.stepId })
        assertEquals(CallSummary(1, null, null), summarizeCalls(days.takeLast(1)))
    }

    @Test fun defaultsFallBackAcrossWeeksAndKeepTheYearInOldDates() {
        val days = groupCallDays(rows, zone)
        assertEquals(TelemetryCallRange.TODAY, defaultCallRange(days, monday))
        assertEquals(TelemetryCallRange.WEEK, defaultCallRange(days, monday.plusDays(2)))
        assertEquals(TelemetryCallRange.ALL, defaultCallRange(days, monday.plusWeeks(1)))
        assertEquals(TelemetryCallRange.TODAY, defaultCallRange(emptyList(), monday))
        assertEquals("11-30", days.first().label(monday.plusDays(3)))
        assertEquals("2026-11-30", days.first().label(monday.plusYears(1)))
    }

    @Test fun selectedLabelsMetricTiersAndBoundariesMeetContrastAcrossSkins() {
        fun contrast(a: Color, b: Color): Float {
            val x = a.compositeOver(b).luminance()
            val y = b.luminance()
            return (maxOf(x, y) + .05f) / (minOf(x, y) + .05f)
        }
        val previousTrace = GlassProbe.testTrace
        val paperHits = mutableListOf<String>()
        try {
            for (night in listOf(false, true)) {
                for (paper in listOf(false, true)) {
                    for (palette in listOf("mint", "sky", "cream")) {
                        val glassTokens = resolveGlassUiSkinTokens(night = night, palette = palette)
                        val paperTokens = resolvePaperUiSkinTokens(night = night, palette = palette)
                        val glassRecipe = GlassMaterialSource.resolve(night = night, palette = palette)
                        val ink = if (paper) paperTokens.colors.inkPrimary else glassTokens.colors.inkPrimary
                        val sub = if (paper) paperTokens.colors.inkSecondary else glassTokens.colors.inkSecondary
                        val card = if (paper) paperTokens.colors.cardBg else glassRecipe.sheetSolid.copy(alpha = 1f)
                        val bg = if (paper) paperTokens.colors.insetBg else glassRecipe.insetBg.compositeOver(card)
                        val accent = if (paper) paperTokens.colors.accent else glassTokens.colors.accent
                        assertTrue(contrast(ink, bg) >= 7)
                        assertTrue(contrast(sub, bg) >= 4.5)

                        GlassProbe.testTrace = if (paper) GlassTrace { paperHits.add(it) } else null
                        val seg = resolveTelemetrySegmentColors(night, paper, accent, ink, sub)
                        val trackSurface = seg.trackBg.compositeOver(card)
                        val pillSurface = seg.pillBg.compositeOver(trackSurface)
                        assertTrue(
                            "selected contrast $night/$paper/$palette = ${contrast(seg.selectedInk, pillSurface)}",
                            contrast(seg.selectedInk, pillSurface) >= 7f
                        )
                        assertTrue(
                            "unselected contrast $night/$paper/$palette = ${contrast(seg.unselectedInk, trackSurface)}",
                            contrast(seg.unselectedInk, trackSurface) >= 4.5f
                        )
                        if (night) {
                            // Dark mode must NEVER render a blinding solid white active pill
                            assertTrue(
                                "dark pill luminance too bright ($night/$paper/$palette): ${pillSurface.luminance()}",
                                pillSurface.luminance() <= 0.16f
                            )
                            assertTrue(
                                "dark pill should lift cleanly above track ($night/$paper/$palette)",
                                pillSurface.luminance() > trackSurface.luminance()
                            )
                        }

                        for (tone in listOf(accent, glassTokens.colors.live, glassTokens.colors.warn, glassTokens.colors.danger)) {
                            val metric = telemetryMetricInk(tone, card, ink)
                            assertTrue(contrast(metric, card) >= 7)
                            val badge = metric.copy(alpha = .18f).compositeOver(card)
                            assertTrue("badge $night/$paper/$palette", contrast(metric, badge) >= 7)
                        }

                        val border = if (paper) paperTokens.colors.divider else glassTokens.colors.divider
                        val tokenColors = resolveTelemetryTokenColors(night, paper, accent, card, bg, border, ink, sub)
                        val secondarySurface = tokenColors.secondaryBg.compositeOver(card)
                        val primarySurface = tokenColors.primaryBg.compositeOver(card)
                        assertTrue(
                            "cached token ink contrast $night/$paper/$palette = ${contrast(tokenColors.cachedInk, secondarySurface)}",
                            contrast(tokenColors.cachedInk, secondarySurface) >= 7f
                        )
                        assertTrue(
                            "uncached token ink contrast $night/$paper/$palette = ${contrast(tokenColors.uncachedInk, secondarySurface)}",
                            contrast(tokenColors.uncachedInk, secondarySurface) >= 7f
                        )
                        assertTrue(
                            "total input ink contrast $night/$paper/$palette = ${contrast(tokenColors.totalInputInk, primarySurface)}",
                            contrast(tokenColors.totalInputInk, primarySurface) >= 7f
                        )
                        assertTrue(
                            "output ink contrast $night/$paper/$palette = ${contrast(tokenColors.outputInk, primarySurface)}",
                            contrast(tokenColors.outputInk, primarySurface) >= 7f
                        )
                        assertTrue(
                            "token label contrast on secondary $night/$paper/$palette = ${contrast(tokenColors.labelInk, secondarySurface)}",
                            contrast(tokenColors.labelInk, secondarySurface) >= 4.5f
                        )
                        assertTrue(
                            "token label contrast on primary $night/$paper/$palette = ${contrast(tokenColors.labelInk, primarySurface)}",
                            contrast(tokenColors.labelInk, primarySurface) >= 4.5f
                        )
                    }
                }
            }
            assertTrue("Paper journal segment & token colors must record 0 GlassProbe hits: $paperHits", paperHits.isEmpty())
        } finally {
            GlassProbe.testTrace = previousTrace
        }
    }

    @Test fun serverRangeSummariesDecoupleTopSummaryFromPaginatedDetailSlice() {
        val days = groupCallDays(rows.subList(1, 4), zone) // Only 3 loaded rows
        val partialPage = SessionTelemetryModels.TelemetryStepsPage(
            status = WorkbenchModels.ObservationStatus.AVAILABLE,
            totalCount = 1842,
            returnedCount = 3,
            hasMore = true,
            nextBeforeStep = "cursor-older",
            items = rows.subList(1, 4)
        )
        val server = SessionTelemetryModels.TelemetryRangeSummaries(
            today = SessionTelemetryModels.TelemetryRangeSummary(83, 96.4, 3_245_000L, 52_100L),
            week = SessionTelemetryModels.TelemetryRangeSummary(461, 96.1, 13_988_000L, 294_000L),
            all = SessionTelemetryModels.TelemetryRangeSummary(1842, 95.8, 41_040_000L, 1_120_000L)
        )
        assertEquals(TelemetryCallRange.TODAY, defaultCallRange(emptyList(), monday, server))
        assertEquals(
            TelemetryCallRange.WEEK,
            defaultCallRange(emptyList(), monday, server.copy(today = SessionTelemetryModels.TelemetryRangeSummary(0)))
        )

        val allResolved = resolveRangeSummary(
            range = TelemetryCallRange.ALL,
            serverSummaries = server,
            overview = null,
            page = partialPage,
            loadedGroups = days,
            sourceFilterActive = false,
            partialLoaded = true
        )
        assertEquals(SummaryAuthoritativeSource.SERVER_RANGE, allResolved.source)
        assertFalse(allResolved.isPartial)
        assertEquals(1842, allResolved.count)
        assertEquals("共 1,842 次 · 平均缓存命中 96% · 累计 11h24m", formatRangeSummaryLine(allResolved))

        val weekResolved = resolveRangeSummary(
            range = TelemetryCallRange.WEEK,
            serverSummaries = server,
            overview = null,
            page = partialPage,
            loadedGroups = days,
            sourceFilterActive = false,
            partialLoaded = true
        )
        assertEquals("共 461 次 · 平均缓存命中 96% · 累计 3h53m", formatRangeSummaryLine(weekResolved))

        // Source filter active falls back honestly to loaded partial slice
        val filteredResolved = resolveRangeSummary(
            range = TelemetryCallRange.ALL,
            serverSummaries = server,
            overview = null,
            page = partialPage,
            loadedGroups = days,
            sourceFilterActive = true,
            partialLoaded = true
        )
        assertEquals(SummaryAuthoritativeSource.LOADED_FALLBACK, filteredResolved.source)
        assertTrue(filteredResolved.isPartial)
        assertTrue(formatRangeSummaryLine(filteredResolved).startsWith("已加载 3 次"))

        // Legacy snapshot without rangeSummaries falls back on ALL to overview / totalCount
        val legacyOverview = WorkbenchModels.SessionContextSnapshot(
            status = WorkbenchModels.ObservationStatus.AVAILABLE,
            source = "legacy",
            observedAt = "2026-11-30T00:00:00Z",
            calls = SessionTelemetryModels.TelemetryCalls(total = 1842, main = 1842),
            cache = SessionTelemetryModels.TelemetryCache(latestPct = 98.0, sessionPct = 95.2),
            totals = SessionTelemetryModels.TelemetryTotals(prompt = 1_000_000L, output = 80_000L)
        )
        val legacyAll = resolveRangeSummary(
            range = TelemetryCallRange.ALL,
            serverSummaries = null,
            overview = legacyOverview,
            page = partialPage,
            loadedGroups = days,
            sourceFilterActive = false,
            partialLoaded = true
        )
        assertEquals(SummaryAuthoritativeSource.OVERVIEW_FALLBACK, legacyAll.source)
        assertFalse(legacyAll.isPartial)
        assertEquals(1842, legacyAll.count)
        assertNull(legacyAll.durationMs)
        assertEquals("共 1,842 次 · 平均缓存命中 95% · 累计 —", formatRangeSummaryLine(legacyAll))
    }

    @Test fun unifiedFourTokenOrderHierarchyAndFallbackAggregationStayConsistent() {
        // Canonical global 4-token order and visual weight hierarchy
        assertEquals(
            listOf("命中缓存", "未命中缓存", "输入总量", "输出"),
            TelemetryTokenKind.entries.map { it.label }
        )
        assertEquals(
            listOf(false, false, true, true),
            TelemetryTokenKind.entries.map { it.isPrimary }
        )

        val tokenRows = listOf(
            step("s1", "2026-11-30T02:00:00+08:00", hit = 80.0, duration = 1000, promptTokens = 1000, cachedInputTokens = 800, freshInputTokens = 200, outputTokens = 150),
            step("s2", "2026-11-30T03:00:00+08:00", hit = 90.0, duration = 2000, promptTokens = 2000, cachedInputTokens = 1800, freshInputTokens = 200, outputTokens = 250)
        )
        val days = groupCallDays(tokenRows, zone)
        val page = SessionTelemetryModels.TelemetryStepsPage(
            status = WorkbenchModels.ObservationStatus.AVAILABLE,
            totalCount = 2,
            returnedCount = 2,
            hasMore = false,
            items = tokenRows
        )

        // 1. Exact server rangeSummaries with all 4 token kinds
        val server = SessionTelemetryModels.TelemetryRangeSummaries(
            today = SessionTelemetryModels.TelemetryRangeSummary(
                callCount = 2, avgCacheHitPct = 85.0, totalDurationMs = 3000L,
                totalOutputTokens = 400L, totalCachedInputTokens = 2600L,
                totalUncachedInputTokens = 400L, totalInputTokens = 3000L
            ),
            week = SessionTelemetryModels.TelemetryRangeSummary(
                callCount = 10, avgCacheHitPct = 90.0, totalDurationMs = 15_000L,
                totalOutputTokens = 2000L, totalCachedInputTokens = 18_000L,
                totalUncachedInputTokens = 2000L, totalInputTokens = 20_000L
            ),
            all = SessionTelemetryModels.TelemetryRangeSummary(
                callCount = 50, avgCacheHitPct = 92.0, totalDurationMs = 90_000L,
                totalOutputTokens = 9000L, totalCachedInputTokens = 92_000L,
                totalUncachedInputTokens = 8000L, totalInputTokens = 100_000L
            )
        )
        val serverAll = resolveRangeSummary(TelemetryCallRange.ALL, server, null, page, days, false, true)
        assertEquals(
            listOf(
                TelemetryTokenKind.CACHED_INPUT to 92_000L,
                TelemetryTokenKind.UNCACHED_INPUT to 8_000L,
                TelemetryTokenKind.TOTAL_INPUT to 100_000L,
                TelemetryTokenKind.OUTPUT to 9_000L
            ),
            serverAll.tokens.orderedItems()
        )
        assertEquals(serverAll.tokens.totalInputTokens, serverAll.tokens.cachedInputTokens!! + serverAll.tokens.uncachedInputTokens!!)

        // 2. Older server returning rangeSummaries with only totalOutputTokens -> backfills from overview / loaded calls
        val legacyServer = SessionTelemetryModels.TelemetryRangeSummaries(
            today = SessionTelemetryModels.TelemetryRangeSummary(2, 85.0, 3000L, 400L),
            week = SessionTelemetryModels.TelemetryRangeSummary(2, 85.0, 3000L, 400L),
            all = SessionTelemetryModels.TelemetryRangeSummary(50, 92.0, 90_000L, 9000L)
        )
        val overview = WorkbenchModels.SessionContextSnapshot(
            status = WorkbenchModels.ObservationStatus.AVAILABLE,
            source = "legacy",
            observedAt = "2026-11-30T03:00:00Z",
            calls = SessionTelemetryModels.TelemetryCalls(50, 50),
            totals = SessionTelemetryModels.TelemetryTotals(prompt = 100_000L, cached = 92_000L, output = 9000L)
        )
        val backfilledAll = resolveRangeSummary(TelemetryCallRange.ALL, legacyServer, overview, page, days, false, true)
        assertEquals(92_000L, backfilledAll.tokens.cachedInputTokens)
        assertEquals(8_000L, backfilledAll.tokens.uncachedInputTokens)
        assertEquals(100_000L, backfilledAll.tokens.totalInputTokens)
        assertEquals(9_000L, backfilledAll.tokens.outputTokens)

        val backfilledToday = resolveRangeSummary(TelemetryCallRange.TODAY, legacyServer, overview, page, days, false, false)
        assertEquals(2600L, backfilledToday.tokens.cachedInputTokens)
        assertEquals(400L, backfilledToday.tokens.uncachedInputTokens)
        assertEquals(3000L, backfilledToday.tokens.totalInputTokens)
        assertEquals(400L, backfilledToday.tokens.outputTokens)

        // 3. Source-filtered local fallback aggregates all 4 token kinds cleanly
        val filtered = resolveRangeSummary(TelemetryCallRange.TODAY, server, overview, page, days, true, false)
        assertEquals(SummaryAuthoritativeSource.LOADED_FALLBACK, filtered.source)
        assertEquals(2600L, filtered.tokens.cachedInputTokens)
        assertEquals(400L, filtered.tokens.uncachedInputTokens)
        assertEquals(3000L, filtered.tokens.totalInputTokens)
        assertEquals(400L, filtered.tokens.outputTokens)

        // 4. Mixed steps where one lacks cache split omit cached/uncached rather than breaking cached + uncached == totalInput
        val mixedDays = groupCallDays(
            listOf(
                tokenRows[0],
                step("s3", "2026-11-30T04:00:00+08:00", promptTokens = 500, cachedInputTokens = null, freshInputTokens = null, outputTokens = 80)
            ),
            zone
        )
        val mixedTokens = summarizeCallTokens(mixedDays)
        assertNull(mixedTokens.cachedInputTokens)
        assertNull(mixedTokens.uncachedInputTokens)
        assertEquals(1500L, mixedTokens.totalInputTokens)
        assertEquals(230L, mixedTokens.outputTokens)
    }

    @Test fun dateBoundaryControlsVisibilityOfManualPaging() {
        val first = groupCallDays(rows.subList(1, 4), zone)
        assertTrue(needsOlderCalls(first, TelemetryCallRange.TODAY, monday))
        val merged = groupCallDays(rows, zone)
        assertFalse(needsOlderCalls(merged, TelemetryCallRange.WEEK, monday))
        assertTrue(needsOlderCalls(merged, TelemetryCallRange.ALL, monday))
    }

    @Test fun aGapInsideTheWeekAffectsOnlyRangesReachingIt() {
        val tuesday = monday.plusDays(1)
        val recent = step("head", "2026-12-01T08:00:00Z")
        val boundary = step("boundary", "2026-11-30T08:00:00Z")
        val old = step("old", "2026-10-01T08:00:00Z")
        val page = SessionTelemetryModels.TelemetryStepsPage(
            WorkbenchModels.ObservationStatus.AVAILABLE, 100, 3, false,
            items = listOf(recent, boundary, old), gaps = mapOf("boundary" to "cursor"))
        val days = groupCallDays(page.items, zone)
        assertFalse(page.isPartialRange(days, TelemetryCallRange.TODAY, tuesday))
        assertTrue(page.isPartialRange(days, TelemetryCallRange.WEEK, tuesday))
        assertTrue(page.isPartialRange(days, TelemetryCallRange.ALL, tuesday))
    }
}
