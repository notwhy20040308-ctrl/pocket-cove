package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    fun selectFreshestSessionAlerts_suppressesNearCompactionBelow80PercentAndWhenStale() {
        val nearCompaction = SessionTelemetryModels.TelemetryAlert("near_compaction", "逼近压缩", "warn")
        val cacheDrop = SessionTelemetryModels.TelemetryAlert("cache_drop", "缓存跌落", "warn")
        val under80 = ctx("2026-12-07T09:43:00.000Z", 71.0, alerts = listOf(nearCompaction, cacheDrop))
        val at80 = ctx("2026-12-07T09:43:00.000Z", 80.0, alerts = listOf(nearCompaction, cacheDrop))
        val staleCtx = ctx(
            "2026-12-07T09:43:00.000Z",
            85.0,
            status = WorkbenchModels.ObservationStatus.STALE,
            alerts = listOf(nearCompaction, cacheDrop),
        )

        assertEquals(listOf(cacheDrop), selectFreshestSessionAlerts(null, under80))
        assertEquals(listOf(nearCompaction, cacheDrop), selectFreshestSessionAlerts(null, at80))
        assertEquals(emptyList<SessionTelemetryModels.TelemetryAlert>(), selectFreshestSessionAlerts(null, staleCtx))
    }
}
