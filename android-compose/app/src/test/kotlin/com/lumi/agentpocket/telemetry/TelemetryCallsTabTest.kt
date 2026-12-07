package com.lumi.agentpocket

import org.junit.Assert.*
import org.junit.Test

class TelemetryCallsTabTest {
    private val sample = SessionTelemetryModels.fixtureTelemetry(
        WorkbenchModels.FixtureScenario.DUAL_WINDOW, "codex:test", "codex"
    ).stepsPage!!.items.first()
    private val calls = listOf(
        CallDay(null, listOf(
            sample.copy(stepIndex = 15156, modelId = "gpt-6", modelLabel = "Sol", status = "done"),
            sample.copy(stepIndex = 15157, modelId = "claude-sonnet", modelLabel = "Sonnet", status = "error")
        ))
    )

    @Test fun searchesExactCallNumberAndCaseInsensitiveModelOrStatus() {
        fun found(query: String) = calls.filterTelemetryCalls(query).flatMap { it.steps }.map { it.stepIndex }
        assertEquals(listOf(15156), found(" #15156 "))
        assertEquals(listOf(15157), found("15157"))
        assertEquals(listOf(15156), found("GPT-6"))
        assertEquals(listOf(15157), found("sonnet"))
        assertEquals(listOf(15157), found("失败"))
        assertEquals(listOf(15156), found("完成"))
        assertTrue(found("1515").isEmpty())
        assertSame(calls, calls.filterTelemetryCalls(""))
    }

    @Test fun jumpAppearsOnceStatisticsHaveScrolledOut() {
        assertFalse(shouldShowCallStatisticsJump(0))
        assertTrue(shouldShowCallStatisticsJump(1))
    }
}
