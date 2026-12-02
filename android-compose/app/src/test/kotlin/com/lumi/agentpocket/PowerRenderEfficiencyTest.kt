package com.lumi.agentpocket

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression test suite for ISS-247 Wave 1 P0 Android GPU/Frame & Streaming Power Fixes:
 * 1. `SidebarHandle.kt` `LiquidGlassEdgeHandleEar` gates `rememberEdgeNeonFlowPhase` strictly on
 *    `active` (never hardcoded `enabled = true`), and `EdgeArcDock.kt` `rememberEdgeNeonFlowPhase`
 *    short-circuits to static phase before mounting `rememberInfiniteTransition` when `!enabled`.
 * 2. Both `ArchipelagoStreamWidgets.kt` and `JournalMessageStream.kt` eliminate busy-wait
 *    `delay(24L)` / `delay(60L)` streaming polling loops in favor of event-driven `snapshotFlow`
 *    suspension when caught up or frozen, while preserving `withFrameNanos` + `StreamingRenderPacer`
 *    frame-locked reveal and immediate full-text completion when streaming ends.
 * 3. Architectural invariants remain intact: 0 `LocalPaperJournal.current` outside `core/`,
 *    0 `GlassProbe`/glass calls in `JournalMessageStream.kt`, 0 `surfaceVariant`, and
 *    0 `const val ... = R.*` across the modified render/streaming files.
 */
class PowerRenderEfficiencyTest {

    private fun readSource(relativePath: String): String =
        File("src/main/kotlin/com/lumi/agentpocket/$relativePath").readText(Charsets.UTF_8)

    private fun stripComments(source: String): String =
        source.replace(Regex("""/\*[\s\S]*?\*/|//[^\n]*"""), "")

    @Test
    fun liquidGlassEdgeHandleEarGatesNeonAnimationStrictlyOnActiveAndStaysStaticWhenIdle() {
        val handleSrc = stripComments(readSource("core/designsystem/sidebar/SidebarHandle.kt"))
        val earBody = handleSrc
            .substringAfter("private fun LiquidGlassEdgeHandleEar(")
            .substringBefore("private fun PaperEdgeHandleEar(")

        assertTrue(
            "LiquidGlassEdgeHandleEar must gate rememberEdgeNeonFlowPhase strictly on active",
            earBody.contains("rememberEdgeNeonFlowPhase(enabled = active)"),
        )
        assertFalse(
            "LiquidGlassEdgeHandleEar must NEVER hardcode rememberEdgeNeonFlowPhase(enabled = true)",
            earBody.contains("rememberEdgeNeonFlowPhase(enabled = true)"),
        )
        assertFalse(
            "SidebarHandle.kt must never hardcode rememberEdgeNeonFlowPhase(enabled = true)",
            handleSrc.contains("rememberEdgeNeonFlowPhase(enabled = true)"),
        )

        // Idle Liquid Glass ear must preserve full palette-harmonized static rim & core ribbon
        assertTrue(earBody.contains("resolveEdgeNeonSpectrumSpec("))
        assertTrue(earBody.contains("neonRimBrush"))
        assertTrue(earBody.contains("coreRibbonBrush"))

        val dockSrc = stripComments(readSource("core/designsystem/sidebar/EdgeArcDock.kt"))
        val phaseHelperBody = dockSrc
            .substringAfter("internal fun rememberEdgeNeonFlowPhase(")
            .substringBefore("internal data class EdgeArcStageVisualSpec(")

        val earlyReturnIdx = phaseHelperBody.indexOf("if (!enabled || reduceMotion) return EDGE_NEON_STATIC_PHASE")
        val infiniteTransitionIdx = phaseHelperBody.indexOf("rememberInfiniteTransition(")
        assertTrue(
            "rememberEdgeNeonFlowPhase must short-circuit when !enabled before creating rememberInfiniteTransition",
            earlyReturnIdx >= 0 && infiniteTransitionIdx > earlyReturnIdx,
        )
        assertFalse(
            "EdgeArcDock.kt must never hardcode rememberEdgeNeonFlowPhase(enabled = true)",
            dockSrc.contains("rememberEdgeNeonFlowPhase(enabled = true)"),
        )

        // Verify idle static spectrum resolution produces valid Liquid Glass colors with 0 GlassProbe hits
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                for (palette in listOf("mint", "sky", "cream")) {
                    val idleSpec = resolveEdgeNeonSpectrumSpec(
                        night = night,
                        paper = false,
                        palette = palette,
                        phase = EDGE_NEON_STATIC_PHASE,
                        reduceMotion = false,
                    )
                    assertTrue("Idle Liquid Glass ear must keep enabled static neon rim spec", idleSpec.enabled)
                    assertEquals(9, idleSpec.stops.size)
                    assertEquals(idleSpec.stops.first(), idleSpec.stops.last())
                }
            }
            assertTrue("Idle static spectrum resolution must produce 0 GlassProbe hits, got $hits", hits.isEmpty())
        } finally {
            GlassProbe.testTrace = prev
        }
    }

    @Test
    fun streamingTextWidgetsUseSnapshotFlowSuspensionWithZeroBusyWaitDelayPolling() {
        val streamFiles = listOf(
            "ArchipelagoStreamWidgets.kt" to "feature/map/chat/ArchipelagoStreamWidgets.kt",
            "JournalMessageStream.kt" to "feature/journal/chat/JournalMessageStream.kt",
        )

        for ((name, relPath) in streamFiles) {
            val code = stripComments(readSource(relPath))
            assertFalse(
                "$name must have zero delay(24L) busy-polling while caught up",
                code.contains("delay(24L)"),
            )
            assertFalse(
                "$name must have zero delay(60L) busy-polling while frozen",
                code.contains("delay(60L)"),
            )

            val pacerEffect = code
                .substringAfter("LaunchedEffect(messageId, shouldPace, pacePreset)")
                .substringBefore("val effectiveCount = when")

            assertTrue(
                "$name streaming pacer block must exist and be non-empty",
                pacerEffect.isNotBlank() && pacerEffect.length < code.length,
            )
            assertFalse(
                "$name streaming pacer LaunchedEffect must contain zero delay(...) timer loops",
                pacerEffect.contains("delay("),
            )
            assertTrue(
                "$name streaming pacer must suspend via snapshotFlow when caught up or frozen",
                pacerEffect.contains("snapshotFlow {") && pacerEffect.contains(".first {"),
            )
            assertTrue(
                "$name streaming pacer must wake on completion, unfreeze, or text length change",
                pacerEffect.contains("!isStreaming") && pacerEffect.contains("!isFrozen"),
            )
            assertTrue(
                "$name streaming pacer must preserve frame-locked withFrameNanos reveal",
                pacerEffect.contains("withFrameNanos"),
            )
            assertTrue(
                "$name streaming pacer must preserve StreamingRenderPacer cadence & safe index advancement",
                pacerEffect.contains("StreamingRenderPacer.computeFrameAdvance(") &&
                    pacerEffect.contains("StreamingRenderPacer.advanceSafeIndex("),
            )

            val finalBreakIdx = pacerEffect.indexOf("if (!latestIsStreaming)")
            val snapshotSuspendIdx = pacerEffect.indexOf("snapshotFlow {")
            assertTrue(
                "$name must handle !latestIsStreaming full-text reveal before snapshotFlow suspension",
                finalBreakIdx >= 0 && snapshotSuspendIdx > finalBreakIdx,
            )
            assertTrue(
                "$name must snap revealedCount = targetLen when streaming finishes",
                pacerEffect.contains("revealedCount = targetLen"),
            )
        }
    }

    @Test
    fun powerFixFilesRespectSkinIsolationPaperZeroGlassSurfaceTokensAndConstValRules() {
        val forbiddenSkinToken = "LocalPaperJournal" + ".current"
        val constValResRegex = Regex("""\bconst\s+val\b[^\n=]*=\s*R\.""")
        val glassCallRegex = Regex("""\b(liquidGlass\w*|drawBackdrop|GlassProbe)\b""")

        val ownedFiles = listOf(
            "core/designsystem/sidebar/SidebarHandle.kt",
            "core/designsystem/sidebar/EdgeArcDock.kt",
            "feature/map/chat/ArchipelagoStreamWidgets.kt",
            "feature/journal/chat/JournalMessageStream.kt",
        )

        for (relPath in ownedFiles) {
            val code = stripComments(readSource(relPath))
            assertFalse("$relPath must not reference $forbiddenSkinToken", code.contains(forbiddenSkinToken))
            assertFalse("$relPath must not use surfaceVariant", code.contains("surfaceVariant"))
            assertFalse(
                "$relPath must not assign const val to R.* resource IDs",
                constValResRegex.containsMatchIn(code),
            )
        }

        val journalCode = stripComments(readSource("feature/journal/chat/JournalMessageStream.kt"))
        assertFalse(
            "JournalMessageStream.kt must remain strictly 0 GlassProbe / Liquid Glass references",
            glassCallRegex.containsMatchIn(journalCode),
        )

        // Verify strictly 0 LocalPaperJournal.current anywhere outside core/
        val kotlinRoot = File("src/main/kotlin/com/lumi/agentpocket")
        val skinViolations = kotlinRoot
            .walkTopDown()
            .filter { file ->
                file.isFile &&
                    file.extension == "kt" &&
                    !file.relativeTo(kotlinRoot).invariantSeparatorsPath.startsWith("core/")
            }
            .filter { file -> stripComments(file.readText(Charsets.UTF_8)).contains(forbiddenSkinToken) }
            .map { it.relativeTo(kotlinRoot).invariantSeparatorsPath }
            .toList()

        assertTrue(
            "Found forbidden $forbiddenSkinToken outside core/: $skinViolations",
            skinViolations.isEmpty(),
        )
    }
}
