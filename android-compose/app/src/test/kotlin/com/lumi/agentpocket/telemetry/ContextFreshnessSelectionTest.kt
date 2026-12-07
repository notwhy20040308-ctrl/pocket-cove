package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextFreshnessSelectionTest {

    private fun ctx(
        observedAt: String,
        usedPercent: Double,
        status: WorkbenchModels.ObservationStatus = WorkbenchModels.ObservationStatus.AVAILABLE,
        alerts: List<SessionTelemetryModels.TelemetryAlert> = emptyList(),
    ) = WorkbenchModels.SessionContextSnapshot(
        status = status,
        source = "test",
        observedAt = observedAt,
        reportedUsedPercent = usedPercent,
        alerts = alerts,
    )

    @Test
    fun selectFreshestSessionContext_prefersNewerLiveContextOverStaleCachedTelemetry() {
        val staleDisk = ctx("2026-12-03T10:00:00.000Z", 31.0)
        val freshLive = ctx("2026-12-03T16:30:00.000Z", 64.0)

        assertEquals(freshLive, selectFreshestSessionContext(staleDisk, freshLive))
        assertEquals(freshLive, selectFreshestSessionContext(freshLive, staleDisk))
    }

    @Test
    fun selectFreshestSessionContext_prefersAvailableOverUnavailableAndHandlesNulls() {
        val unavailable = ctx("2026-12-03T16:40:00.000Z", 0.0, WorkbenchModels.ObservationStatus.UNAVAILABLE)
        val available = ctx("2026-12-03T16:20:00.000Z", 48.0, WorkbenchModels.ObservationStatus.AVAILABLE)

        assertEquals(available, selectFreshestSessionContext(unavailable, available))
        assertEquals(available, selectFreshestSessionContext(available, unavailable))
        assertEquals(available, selectFreshestSessionContext(null, available))
        assertEquals(available, selectFreshestSessionContext(available, null))
        assertNull(selectFreshestSessionContext(null, null))
    }

    @Test
    fun selectFreshestSessionAlerts_clearsStaleCachedAlertsWhenFresherLiveContextArrives() {
        val oldAbort = SessionTelemetryModels.TelemetryAlert("turn_aborted", "轮次中断", "danger")
        val staleTelemetry = SessionTelemetryModels.SessionTelemetrySnapshot(
            sessionId = "s1",
            platform = "codex",
            status = WorkbenchModels.ObservationStatus.AVAILABLE,
            source = "test",
            observedAt = "2026-12-07T09:00:00.000Z",
            telemetryRevision = "rev-old",
            overview = ctx("2026-12-07T09:00:00.000Z", 68.0, alerts = listOf(oldAbort)),
            alerts = listOf(oldAbort),
        )
        val freshLive = ctx("2026-12-07T09:42:00.000Z", 71.0, alerts = emptyList())

        assertEquals(emptyList<SessionTelemetryModels.TelemetryAlert>(), selectFreshestSessionAlerts(staleTelemetry, freshLive))
    }

    @Test
    fun selectFreshestSessionAlerts_suppressesCacheDropEverywhereAndNearCompactionBelow80Percent() {
        val nearCompaction = SessionTelemetryModels.TelemetryAlert("near_compaction", "逼近压缩", "warn")
        val cacheDrop = SessionTelemetryModels.TelemetryAlert("cache_drop", "缓存跌落", "warn")
        val cacheDropUpper = SessionTelemetryModels.TelemetryAlert("CACHE_DROP", "缓存跌落", "warn")
        val at58 = ctx("2026-12-07T09:43:00.000Z", 58.0, alerts = listOf(cacheDrop, cacheDropUpper))
        val under80 = ctx("2026-12-07T09:43:00.000Z", 71.0, alerts = listOf(nearCompaction, cacheDrop))
        val at80 = ctx("2026-12-07T09:43:00.000Z", 80.0, alerts = listOf(nearCompaction, cacheDrop))
        val at92 = ctx("2026-12-07T09:43:00.000Z", 92.0, alerts = listOf(nearCompaction, cacheDropUpper))
        val staleCtx = ctx(
            "2026-12-07T09:43:00.000Z",
            85.0,
            status = WorkbenchModels.ObservationStatus.STALE,
            alerts = listOf(nearCompaction, cacheDrop),
        )

        assertEquals(emptyList<SessionTelemetryModels.TelemetryAlert>(), selectFreshestSessionAlerts(null, at58))
        assertEquals(emptyList<SessionTelemetryModels.TelemetryAlert>(), selectFreshestSessionAlerts(null, under80))
        assertEquals(listOf(nearCompaction), selectFreshestSessionAlerts(null, at80))
        assertEquals(listOf(nearCompaction), selectFreshestSessionAlerts(null, at92))
        assertEquals(emptyList<SessionTelemetryModels.TelemetryAlert>(), selectFreshestSessionAlerts(null, staleCtx))
        assertEquals(listOf(nearCompaction), filterHeaderBannerAlerts(listOf(cacheDrop, nearCompaction, cacheDropUpper)))
    }

    @Test
    fun topBarContextAlertDot_neverShowsForCacheDropOrSub80AndTriggersAt80And90() {
        val cacheDrop = SessionTelemetryModels.TelemetryAlert("cache_drop", "缓存跌落", "warn")
        val rerouted = SessionTelemetryModels.TelemetryAlert("model_rerouted", "模型改路由", "warn")
        val aborted = SessionTelemetryModels.TelemetryAlert("turn_aborted", "轮次中断", "danger")
        val nearCompaction = SessionTelemetryModels.TelemetryAlert("near_compaction", "逼近压缩", "warn")

        val tokens = PocketSkinRegistry.resolveTokens(skinId = "liquid_glass", night = false, palette = "mint")

        // 58% with cache_drop (or any non-context anomaly): strictly NO top-bar alert dot
        val alerts58 = selectFreshestSessionAlerts(
            telemetry = null,
            ctx = ctx("2026-12-07T09:43:00.000Z", 58.0, alerts = listOf(cacheDrop, rerouted, aborted)),
        )
        assertFalse(alerts58.any { it.code.equals("cache_drop", ignoreCase = true) })
        val budget58 = resolveContextBudgetSpec(pct = 58.0, stale = false, hasAnyAlert = alerts58.isNotEmpty(), tokens = tokens)
        val dot58 = resolveTopBarContextAlertDot(
            ctxHasData = true,
            ctxPct = 58.0,
            ctxColor = budget58.textColor,
            ctxElevated = budget58.elevatedFill,
            hasAnyAlert = alerts58.isNotEmpty(),
            hasDangerAlert = alerts58.any { it.severity == "danger" },
            warnColor = tokens.warn,
            dangerColor = tokens.danger,
        )
        assertFalse("58% must never show top-bar alert dot", dot58.showDot)

        // Missing occupancy data: never show a mystery dot on the pulse glyph
        val dotNoData = resolveTopBarContextAlertDot(
            ctxHasData = false,
            ctxPct = null,
            ctxColor = tokens.inkSecondary,
            ctxElevated = false,
            hasAnyAlert = true,
            hasDangerAlert = true,
            warnColor = tokens.warn,
            dangerColor = tokens.danger,
        )
        assertFalse("Missing context data must not show alert dot", dotNoData.showDot)

        // 80% / 85% actionable context pressure (with or without explicit alert): amber warn dot
        for (pct in listOf(80.0, 85.0)) {
            val alertsWarn = selectFreshestSessionAlerts(
                telemetry = null,
                ctx = ctx("2026-12-07T09:43:00.000Z", pct, alerts = listOf(nearCompaction, cacheDrop)),
            )
            assertEquals(listOf(nearCompaction), alertsWarn)
            val budgetWarn = resolveContextBudgetSpec(pct = pct, stale = false, hasAnyAlert = alertsWarn.isNotEmpty(), tokens = tokens)
            val dotWarn = resolveTopBarContextAlertDot(
                ctxHasData = true,
                ctxPct = pct,
                ctxColor = budgetWarn.textColor,
                ctxElevated = budgetWarn.elevatedFill,
                hasAnyAlert = alertsWarn.isNotEmpty(),
                hasDangerAlert = alertsWarn.any { it.severity == "danger" },
                warnColor = tokens.warn,
                dangerColor = tokens.danger,
            )
            assertTrue("$pct% must show actionable context warning dot", dotWarn.showDot)
            assertFalse("$pct% must be warn (amber), not danger (red)", dotWarn.isDanger)
        }

        // 90% / 95% actionable danger context pressure: red danger dot
        for (pct in listOf(90.0, 95.0)) {
            val budgetDanger = resolveContextBudgetSpec(pct = pct, stale = false, hasAnyAlert = false, tokens = tokens)
            val dotDanger = resolveTopBarContextAlertDot(
                ctxHasData = true,
                ctxPct = pct,
                ctxColor = budgetDanger.textColor,
                ctxElevated = budgetDanger.elevatedFill,
                hasAnyAlert = false,
                hasDangerAlert = false,
                warnColor = tokens.warn,
                dangerColor = tokens.danger,
            )
            assertTrue("$pct% must show actionable context danger dot", dotDanger.showDot)
            assertTrue("$pct% must escalate dot to danger tint", dotDanger.isDanger)
        }

        // Stale telemetry at 85% / 92%: never show alarm dot
        for (pct in listOf(85.0, 92.0)) {
            val alertsStale = selectFreshestSessionAlerts(
                telemetry = null,
                ctx = ctx(
                    "2026-12-07T09:43:00.000Z",
                    pct,
                    status = WorkbenchModels.ObservationStatus.STALE,
                    alerts = listOf(nearCompaction, cacheDrop),
                ),
            )
            assertEquals(emptyList<SessionTelemetryModels.TelemetryAlert>(), alertsStale)
            val budgetStale = resolveContextBudgetSpec(pct = pct, stale = true, hasAnyAlert = false, tokens = tokens)
            val dotStale = resolveTopBarContextAlertDot(
                ctxHasData = true,
                ctxPct = pct,
                ctxColor = budgetStale.textColor,
                ctxElevated = budgetStale.elevatedFill,
                hasAnyAlert = false,
                hasDangerAlert = false,
                warnColor = tokens.warn,
                dangerColor = tokens.danger,
            )
            assertFalse("Stale $pct% must not show alert dot", dotStale.showDot)
        }

        // Compact pad island never renders the dot
        val dotPadCompact = resolveTopBarContextAlertDot(
            ctxHasData = true,
            ctxPct = 95.0,
            ctxColor = tokens.danger,
            ctxElevated = true,
            hasAnyAlert = true,
            hasDangerAlert = true,
            warnColor = tokens.warn,
            dangerColor = tokens.danger,
            compactPadIsland = true,
        )
        assertFalse("compactPadIsland suppresses alert dot", dotPadCompact.showDot)
    }
}
