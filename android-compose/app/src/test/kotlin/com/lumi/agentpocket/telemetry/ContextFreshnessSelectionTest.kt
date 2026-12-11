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
    fun selectFreshestSessionAlerts_suppressesCacheDropAndNearCompactionByDefault() {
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
        assertEquals(emptyList<SessionTelemetryModels.TelemetryAlert>(), selectFreshestSessionAlerts(null, at80))
        assertEquals(emptyList<SessionTelemetryModels.TelemetryAlert>(), selectFreshestSessionAlerts(null, at92))
        assertEquals(emptyList<SessionTelemetryModels.TelemetryAlert>(), selectFreshestSessionAlerts(null, staleCtx))
        assertEquals(emptyList<SessionTelemetryModels.TelemetryAlert>(), filterHeaderBannerAlerts(listOf(cacheDrop, nearCompaction, cacheDropUpper)))
    }

    @Test
    fun topBarContextAlertDot_neverShowsUnderDefaultNeutralVisualPolicy() {
        val cacheDrop = SessionTelemetryModels.TelemetryAlert("cache_drop", "缓存跌落", "warn")
        val rerouted = SessionTelemetryModels.TelemetryAlert("model_rerouted", "模型改路由", "warn")
        val aborted = SessionTelemetryModels.TelemetryAlert("turn_aborted", "轮次中断", "danger")
        val nearCompaction = SessionTelemetryModels.TelemetryAlert("near_compaction", "逼近压缩", "warn")

        val tokens = BuiltInSkinsBootstrap.resolveTokens(skinId = "liquid_glass", night = false, palette = "mint")

        for (pct in listOf(0.0, 58.0, 80.0, 85.0, 90.0, 95.0, 100.0)) {
            val alerts = selectFreshestSessionAlerts(
                telemetry = null,
                ctx = ctx("2026-12-07T09:43:00.000Z", pct, alerts = listOf(nearCompaction, cacheDrop, rerouted, aborted)),
            )
            assertFalse(alerts.any { it.code.equals("cache_drop", ignoreCase = true) })
            assertFalse(alerts.any { it.code.equals("near_compaction", ignoreCase = true) })
            val budget = resolveContextBudgetSpec(pct = pct, stale = false, hasAnyAlert = alerts.isNotEmpty(), tokens = tokens)
            assertFalse(budget.elevatedFill)
            val dot = resolveTopBarContextAlertDot(
                ctxHasData = true,
                ctxPct = pct,
                ctxColor = budget.textColor,
                ctxElevated = budget.elevatedFill,
                hasAnyAlert = alerts.isNotEmpty(),
                hasDangerAlert = alerts.any { it.severity == "danger" },
                warnColor = tokens.colors.warn,
                dangerColor = tokens.colors.danger,
            )
            assertFalse("$pct% must never show top-bar context alert dot under neutral policy", dot.showDot)
        }

        val dotNoData = resolveTopBarContextAlertDot(
            ctxHasData = false,
            ctxPct = null,
            ctxColor = tokens.colors.inkSecondary,
            ctxElevated = false,
            hasAnyAlert = true,
            hasDangerAlert = true,
            warnColor = tokens.colors.warn,
            dangerColor = tokens.colors.danger,
        )
        assertFalse("Missing context data must not show alert dot", dotNoData.showDot)
    }
}
