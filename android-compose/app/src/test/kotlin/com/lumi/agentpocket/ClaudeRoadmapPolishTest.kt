package com.lumi.agentpocket

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import java.io.File
import org.junit.Assert.*
import org.junit.Test

/**
 * Verification suite for ISS-224 (Claude 7.5 -> 8.5 high-ROI commercial polish):
 * 1. Android system Reduce Motion (`isSystemReduceMotionEnabled` + `LocalReduceMotion` + stage/subagent guards)
 * 2. Agent 3-state brand presence motion (`IDLE` / `RUNNING` / `WAITING` / `SETTLED_JUST_NOW`,
 *    same-session `RUNNING -> IDLE` ~800ms settle transition without cross-session misfires)
 * 3. Compact chat top bar first-row layout reclaiming +16..24dp for the session title
 * 4. Strict Paper Journal 0-GlassProbe & 0-new-skin-coupling isolation
 */
class ClaudeRoadmapPolishTest {

    private fun readSource(relativePath: String): String =
        File("src/main/kotlin/com/lumi/agentpocket/$relativePath").readText()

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

        // Static wiring checks across MainActivity, chat screens, EdgeArcDock, and SubagentRatioText
        val mainSrc = readSource("MainActivity.kt")
        assertTrue(mainSrc.contains("ANIMATOR_DURATION_SCALE"))
        assertTrue(mainSrc.contains("isSystemReduceMotionEnabled"))
        assertTrue(mainSrc.contains("LocalReduceMotion provides"))

        assertTrue(readSource("feature/map/ArchipelagoChatScreen.kt").contains("LocalReduceMotion.current"))
        assertTrue(readSource("feature/journal/JournalChatScreen.kt").contains("LocalReduceMotion.current"))
        assertTrue(readSource("core/designsystem/sidebar/EdgeArcDock.kt").contains("LocalReduceMotion.current"))
        assertTrue(readSource("feature/workbench/SubagentRatioText.kt").contains("LocalReduceMotion.current"))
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

    @Test
    fun agentPresenceVisualSpecsRespectSkinsReduceMotionAndPaperZeroGlassProbe() {
        val idleColor = Color(0xFF64748B)
        for (paper in listOf(false, true)) {
            for (night in listOf(false, true)) {
                val running = resolveAgentPresenceVisualSpec(
                    state = AgentPresenceVisualState.RUNNING,
                    night = night,
                    paper = paper,
                    idleColor = idleColor,
                    reduceMotion = false
                )
                assertTrue(running.usesStarburstGlyph)
                assertTrue(running.animatesContinuously)
                assertEquals(0.52f, running.minAlpha, 0.001f)
                assertEquals(1.0f, running.maxAlpha, 0.001f)
                assertEquals(1.0f, running.peakScale, 0.001f)

                val runningReduced = resolveAgentPresenceVisualSpec(
                    state = AgentPresenceVisualState.RUNNING,
                    night = night,
                    paper = paper,
                    idleColor = idleColor,
                    reduceMotion = true
                )
                assertFalse(runningReduced.animatesContinuously)

                val waiting = resolveAgentPresenceVisualSpec(
                    state = AgentPresenceVisualState.WAITING,
                    night = night,
                    paper = paper,
                    idleColor = idleColor,
                    reduceMotion = false
                )
                assertEquals(if (paper) JournalPaper.warn(night) else DreamColors.presenceAmber(night), waiting.primaryColor)
                assertTrue(waiting.animatesContinuously)

                val settled = resolveAgentPresenceVisualSpec(
                    state = AgentPresenceVisualState.SETTLED_JUST_NOW,
                    night = night,
                    paper = paper,
                    idleColor = idleColor,
                    reduceMotion = false
                )
                assertTrue(settled.usesStarburstGlyph)
                assertEquals(1.18f, settled.peakScale, 0.001f)
                assertEquals(if (paper) JournalPaper.pine(night) else DreamColors.presenceMint(night), settled.primaryColor)

                val settledReduced = resolveAgentPresenceVisualSpec(
                    state = AgentPresenceVisualState.SETTLED_JUST_NOW,
                    night = night,
                    paper = paper,
                    idleColor = idleColor,
                    reduceMotion = true
                )
                assertEquals(1.0f, settledReduced.peakScale, 0.001f)
            }
        }

        // Strict Paper 0 GlassProbe & 0 LocalPaperJournal.current isolation in AgentPresenceIndicator & JournalChatTopBar
        val indicatorSrc = readSource("feature/chat/AgentPresenceIndicator.kt")
        assertFalse(indicatorSrc.contains("GlassProbe"))
        assertFalse(indicatorSrc.contains("liquidGlass"))
        assertFalse(indicatorSrc.contains("LocalPaperJournal.current"))
        assertFalse(indicatorSrc.contains("surfaceVariant"))

        val journalTopBarSrc = readSource("feature/journal/chat/JournalChatTopBar.kt")
        assertFalse(journalTopBarSrc.contains("GlassProbe"))
        assertFalse(journalTopBarSrc.contains("liquidGlass"))
        assertFalse(journalTopBarSrc.contains("LocalPaperJournal.current"))
        assertTrue(journalTopBarSrc.contains("AgentPresenceIndicator"))
        assertTrue(readSource("feature/map/chat/ArchipelagoChatTopBar.kt").contains("AgentPresenceIndicator"))
    }

    @Test
    fun chatTopBarCompactMetricsReclaimTargetHorizontalRoomForTitle() {
        assertEquals(30, ChatTopBarMetrics.TOP_BAR_AUX_BUTTON_SIZE_DP)
        assertEquals(24, ChatTopBarMetrics.TOP_BAR_BACK_BUTTON_SIZE_DP)
        assertEquals(24, ChatTopBarMetrics.TOP_BAR_BACK_VISUAL_WIDTH_DP)
        assertEquals(44, ChatTopBarMetrics.TOP_BAR_BACK_HIT_TARGET_WIDTH_DP)
        assertEquals(42, ChatTopBarMetrics.TOP_BAR_BACK_HIT_TARGET_HEIGHT_DP)
        assertEquals(2, ChatTopBarMetrics.TOP_BAR_AUX_BUTTON_COUNT)
        assertEquals(4, ChatTopBarMetrics.TOP_BAR_AUX_BUTTON_SPACING_DP)
        assertEquals(4, ChatTopBarMetrics.TOP_BAR_MAIN_ROW_SPACING_DP)

        val glassReclaimed = ChatTopBarMetrics.glassTitleWidthReclaimedDp()
        val paperReclaimed = ChatTopBarMetrics.paperTitleWidthReclaimedDp()
        assertTrue("Glass top bar should reclaim >= 50dp for title after ISS-261 slimming, actual=$glassReclaimed", glassReclaimed >= 50)
        assertTrue("Paper top bar should reclaim >= 50dp for title after ISS-261 slimming, actual=$paperReclaimed", paperReclaimed >= 50)

        val glassTopBarSrc = readSource("feature/map/chat/ArchipelagoChatTopBar.kt")
        val paperTopBarSrc = readSource("feature/journal/chat/JournalChatTopBar.kt")
        assertTrue(glassTopBarSrc.contains("ChatTopBarMetrics.TOP_BAR_AUX_BUTTON_SIZE_DP"))
        assertTrue(glassTopBarSrc.contains("ChatTopBarMetrics.TOP_BAR_AUX_BUTTON_SPACING_DP"))
        assertTrue(paperTopBarSrc.contains("ChatTopBarMetrics.TOP_BAR_AUX_BUTTON_SIZE_DP"))
        assertTrue(paperTopBarSrc.contains("ChatTopBarMetrics.TOP_BAR_AUX_BUTTON_SPACING_DP"))
    }
}
