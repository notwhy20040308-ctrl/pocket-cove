package com.lumi.agentpocket

import androidx.compose.ui.Modifier
import org.junit.Assert.*
import org.junit.Test

/**
 * Behavioral contract tests for system Reduce Motion guards and the Agent presence state machine.
 */
class ClaudeRoadmapPolishTest {

    @Test
    fun systemReduceMotionResolverHandlesScaleBoundaries() {
        assertTrue(isSystemReduceMotionEnabled(0f))
        assertTrue(isSystemReduceMotionEnabled(-0.5f))
        assertFalse(isSystemReduceMotionEnabled(0.5f))
        assertFalse(isSystemReduceMotionEnabled(1f))
        assertFalse(isSystemReduceMotionEnabled(1.5f))
        assertFalse(isSystemReduceMotionEnabled(Float.NaN))
    }

    @Test
    fun reduceMotionDisablesStageBlurAndSubagentInfiniteLightFlow() {
        // EdgeArc stage visual spec disables blur & scale recession under reduceMotion
        val reducedStage = resolveEdgeArcStageVisualSpec(
            night = false,
            paper = false,
            progress = 1f,
            reduceMotion = true
        )
        assertEquals(1f, reducedStage.contentScale, 0.0001f)
        assertEquals(0f, reducedStage.contentBlurDp, 0.0001f)
        assertFalse("Reduce motion must never mount stage blur", reducedStage.shouldMountBlur)

        // Modifier.edgeArcStageBackdrop returns unchanged modifier when reduceMotion == true
        val baseMod: Modifier = Modifier
        assertSame(baseMod, baseMod.edgeArcStageBackdrop(androidx.compose.runtime.mutableStateOf(EdgeArcStage.ENGAGED), reduceMotion = true))

        // SubagentClusterIcon light flow stays static and phase-independent under reduceMotion
        val primaryAt0 = resolveSubagentLightFlow(
            hierarchy = SubagentIconHierarchy.PRIMARY,
            active = true,
            phaseRadians = 0f,
            reduceMotion = true
        )
        val primaryAtHalfPi = resolveSubagentLightFlow(
            hierarchy = SubagentIconHierarchy.PRIMARY,
            active = true,
            phaseRadians = (Math.PI / 2.0).toFloat(),
            reduceMotion = true
        )
        assertEquals(primaryAt0, primaryAtHalfPi)
        assertEquals(1f, primaryAt0.center.alpha, 0.0001f)
        assertEquals(1f, primaryAt0.left.scale, 0.0001f)
        assertTrue(primaryAt0.left.alpha in 0.65f..0.85f)

        val secondaryAt0 = resolveSubagentLightFlow(
            hierarchy = SubagentIconHierarchy.SECONDARY,
            active = true,
            phaseRadians = 0f,
            reduceMotion = true
        )
        val secondaryAtPi = resolveSubagentLightFlow(
            hierarchy = SubagentIconHierarchy.SECONDARY,
            active = true,
            phaseRadians = Math.PI.toFloat(),
            reduceMotion = true
        )
        assertEquals(secondaryAt0, secondaryAtPi)
        assertEquals(1f, secondaryAt0.center.alpha, 0.0001f)

    }

    @Test
    fun agentPresenceStateMachineFiresSettledOnlyOnSameSessionRunningToIdle() {
        val idle = SessionDisplayStatusResolver.resolve("idle")
        val running = SessionDisplayStatusResolver.resolve("running")
        val waiting = SessionDisplayStatusResolver.resolve("waiting")

        assertEquals(800L, AGENT_PRESENCE_SETTLED_DURATION_MS)

        // 1. Initial mount as IDLE stays IDLE
        val step0 = stepAgentPresenceState(
            previous = AgentPresenceTrackerState(),
            sessionId = "codex:s1",
            displayStatus = idle,
            nowMs = 1_000L
        )
        assertEquals(AgentPresenceVisualState.IDLE, step0.visualState)
        assertFalse(step0.justSettled)

        // 2. Session enters RUNNING
        val step1 = stepAgentPresenceState(
            previous = step0.tracker,
            sessionId = "codex:s1",
            displayStatus = running,
            nowMs = 2_000L
        )
        assertEquals(AgentPresenceVisualState.RUNNING, step1.visualState)
        assertFalse(step1.justSettled)

        // 3. Same session completes RUNNING -> IDLE: fires SETTLED_JUST_NOW for ~800ms
        val step2 = stepAgentPresenceState(
            previous = step1.tracker,
            sessionId = "codex:s1",
            displayStatus = idle,
            nowMs = 3_000L
        )
        assertEquals(AgentPresenceVisualState.SETTLED_JUST_NOW, step2.visualState)
        assertTrue(step2.justSettled)
        assertEquals(3_800L, step2.tracker.settledUntilMs)

        // 4. Mid-window (3400ms) stays SETTLED_JUST_NOW without re-arming
        val step3 = stepAgentPresenceState(
            previous = step2.tracker,
            sessionId = "codex:s1",
            displayStatus = idle,
            nowMs = 3_400L
        )
        assertEquals(AgentPresenceVisualState.SETTLED_JUST_NOW, step3.visualState)
        assertFalse(step3.justSettled)

        // 5. After window expires (3800ms) settles cleanly back to IDLE
        val step4 = stepAgentPresenceState(
            previous = step3.tracker,
            sessionId = "codex:s1",
            displayStatus = idle,
            nowMs = 3_800L
        )
        assertEquals(AgentPresenceVisualState.IDLE, step4.visualState)
        assertFalse(step4.justSettled)

        // 6. Switching to a DIFFERENT sessionId from a RUNNING session must NEVER misfire SETTLED_JUST_NOW
        val switched = stepAgentPresenceState(
            previous = step1.tracker,
            sessionId = "codex:s2",
            displayStatus = idle,
            nowMs = 4_000L
        )
        assertEquals(AgentPresenceVisualState.IDLE, switched.visualState)
        assertFalse("Switching sessions must never misfire SETTLED_JUST_NOW", switched.justSettled)

        // 7. Pending interaction promotes IDLE/RUNNING to WAITING ("your turn")
        val pendingWait = stepAgentPresenceState(
            previous = switched.tracker,
            sessionId = "codex:s2",
            displayStatus = idle,
            hasPendingInteraction = true,
            nowMs = 4_500L
        )
        assertEquals(AgentPresenceVisualState.WAITING, pendingWait.visualState)

        // 8. Wire status "waiting" also resolves to WAITING
        assertEquals(AgentPresenceVisualState.WAITING, resolveBaseAgentPresenceState(waiting))
    }
}
