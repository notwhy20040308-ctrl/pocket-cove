package com.lumi.agentpocket

import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit & contract tests for ISS-214:
 * Dual-skin scoped diagnostic log export & share UI state, validation, SAF pending-scope lock,
 * filename formatting, and strict Paper Journal 0 GlassProbe isolation.
 */
class DiagnosticExportUiStateTest {

    @Test
    fun defaultsToRecentSingleIncidentAndSupportsQuickPresets() {
        val initial = DiagnosticExportUiState()
        assertEquals(DiagnosticExportMode.RECENT, initial.mode)
        assertEquals(1, initial.recentCount)
        assertEquals("1", initial.recentCountInput)
        assertEquals(DiagnosticExportScope.Recent(1), initial.activeScope)
        assertNull(initial.pendingSaveScope)
        assertFalse(initial.canDecrementRecent)
        assertTrue(initial.canIncrementRecent)

        assertEquals(listOf(1, 3, 5), DiagnosticExportDefaults.QUICK_PRESETS)

        val p3 = initial.selectRecentPreset(3)
        assertEquals(DiagnosticExportScope.Recent(3), p3.activeScope)
        assertEquals("3", p3.recentCountInput)

        val p5 = p3.selectMode(DiagnosticExportMode.ALL).selectRecentPreset(5)
        assertEquals(DiagnosticExportMode.RECENT, p5.mode)
        assertEquals(DiagnosticExportScope.Recent(5), p5.activeScope)
        assertEquals("5", p5.recentCountInput)

        val p1 = p5.selectRecentPreset(1)
        assertEquals(DiagnosticExportScope.Recent(1), p1.activeScope)
    }

    @Test
    fun parsesAndValidatesCustomIncidentCountsSafely() {
        // Invalid inputs -> null
        listOf("", "   ", "0", "000", "-1", "-42", "abc", "1a", "2.5", "+3").forEach { invalid ->
            assertNull("Expected null for invalid input '$invalid'", parseRecentIncidentCount(invalid))
        }

        // Valid inputs -> positive integer clamped to 1..99
        assertEquals(1, parseRecentIncidentCount("1"))
        assertEquals(3, parseRecentIncidentCount("03"))
        assertEquals(12, parseRecentIncidentCount(" 12 "))
        assertEquals(99, parseRecentIncidentCount("99"))
        assertEquals(99, parseRecentIncidentCount("100"))
        assertEquals(99, parseRecentIncidentCount("999999999999999999"))

        // Interactive text-field filtering & commit recovery
        val s0 = DiagnosticExportUiState(recentCount = 4, recentCountInput = "4")

        val cleared = s0.updateRecentCountInput("")
        assertEquals("", cleared.recentCountInput)
        // Even while cleared, activeScope safely falls back to last valid recentCount (never Recent(0))
        assertEquals(DiagnosticExportScope.Recent(4), cleared.activeScope)
        assertEquals("4", cleared.commitRecentCountInput().recentCountInput)

        val nonDigits = s0.updateRecentCountInput("abc-!")
        assertEquals("", nonDigits.recentCountInput)
        assertEquals(DiagnosticExportScope.Recent(4), nonDigits.activeScope)

        val zeroInput = s0.updateRecentCountInput("0")
        assertEquals("", zeroInput.recentCountInput)
        assertEquals(DiagnosticExportScope.Recent(4), zeroInput.activeScope)

        val mixedDigits = s0.updateRecentCountInput("1a2")
        assertEquals(12, mixedDigits.recentCount)
        assertEquals("12", mixedDigits.recentCountInput)
        assertEquals(DiagnosticExportScope.Recent(12), mixedDigits.activeScope)

        val huge = s0.updateRecentCountInput("500")
        assertEquals(99, huge.recentCount)
        assertEquals("99", huge.recentCountInput)
        assertEquals(DiagnosticExportScope.Recent(99), huge.activeScope)

        // Stepper clamping within 1..99
        val atMin = DiagnosticExportUiState().stepRecentCount(-1)
        assertEquals(1, atMin.recentCount)
        assertFalse(atMin.canDecrementRecent)

        val atMax = DiagnosticExportUiState().selectRecentPreset(99).stepRecentCount(1)
        assertEquals(99, atMax.recentCount)
        assertFalse(atMax.canIncrementRecent)
    }

    @Test
    fun switchingBetweenAllAndRecentPreservesLastRecentCount() {
        val recent7 = DiagnosticExportUiState().updateRecentCountInput("7")
        assertEquals(DiagnosticExportScope.Recent(7), recent7.activeScope)

        val all = recent7.selectMode(DiagnosticExportMode.ALL)
        assertEquals(DiagnosticExportMode.ALL, all.mode)
        assertEquals(DiagnosticExportScope.All, all.activeScope)
        assertEquals(7, all.recentCount)

        val backToRecent = all.selectMode(DiagnosticExportMode.RECENT)
        assertEquals(DiagnosticExportMode.RECENT, backToRecent.mode)
        assertEquals(DiagnosticExportScope.Recent(7), backToRecent.activeScope)
        assertEquals("7", backToRecent.recentCountInput)
    }

    @Test
    fun safPendingSaveScopeLocksInitiatedScopeAcrossMidFlightUiMutationsAndClearsOnFinishOrCancel() {
        // 1. User selects Recent(3) and clicks "保存到文件"
        val start = DiagnosticExportUiState().selectRecentPreset(3)
        val (savingState, initiatedScope) = start.beginSave()
        assertEquals(DiagnosticExportScope.Recent(3), initiatedScope)
        assertEquals(DiagnosticExportScope.Recent(3), savingState.pendingSaveScope)

        // 2. While SAF CreateDocument is open, UI state is mutated to All and then Recent(9)
        val mutatedMidFlight = savingState
            .selectMode(DiagnosticExportMode.ALL)
            .selectRecentPreset(9)
        assertEquals(DiagnosticExportScope.Recent(9), mutatedMidFlight.activeScope)
        assertEquals(
            "pendingSaveScope must stay locked to the scope captured when save began",
            DiagnosticExportScope.Recent(3),
            mutatedMidFlight.pendingSaveScope
        )

        // 3. SAF callback fires -> strictly consumes the locked Recent(3) and clears pendingSaveScope
        val (afterCallback, consumedScope) = mutatedMidFlight.consumePendingSaveScope()
        assertEquals(DiagnosticExportScope.Recent(3), consumedScope)
        assertNull(afterCallback.pendingSaveScope)

        // 4. Subsequent consume (e.g. duplicate or cancelled) returns null
        assertNull(afterCallback.consumePendingSaveScope().second)

        // 5. Same guarantee when initiated on All and mutated to Recent(1) before callback
        val (savingAll, allInitiated) = DiagnosticExportUiState()
            .selectMode(DiagnosticExportMode.ALL)
            .beginSave()
        assertEquals(DiagnosticExportScope.All, allInitiated)
        val mutatedToRecent = savingAll.selectRecentPreset(1)
        val (clearedAll, consumedAll) = mutatedToRecent.consumePendingSaveScope()
        assertEquals(DiagnosticExportScope.All, consumedAll)
        assertNull(clearedAll.pendingSaveScope)

        // 6. Saveable encode/decode round-trip preserves pendingSaveScope across SAF activity recreation
        listOf(
            DiagnosticExportUiState(),
            savingState,
            savingAll,
            mutatedMidFlight
        ).forEach { state ->
            val restored = decodeDiagnosticExportUiState(encodeDiagnosticExportUiState(state))
            assertEquals("Saveable round-trip must preserve $state", state, restored)
        }
    }

    @Test
    fun exportFileNamesAndCopyReflectScopeAccurately() {
        val fixedNow = Instant.parse("2026-11-30T08:14:41Z")
        val utc8 = ZoneOffset.ofHours(8)

        assertEquals(
            "agentpocket-recent-1-20261130-161441.txt",
            buildExportFileName(DiagnosticExportScope.Recent(1), fixedNow, utc8)
        )
        assertEquals(
            "agentpocket-recent-5-20261130-161441.txt",
            buildExportFileName(DiagnosticExportScope.Recent(5), fixedNow, utc8)
        )
        assertEquals(
            "agentpocket-all-20261130-161441.txt",
            buildExportFileName(DiagnosticExportScope.All, fixedNow, utc8)
        )

        val recentHint = formatExportScopeHint(DiagnosticExportScope.Recent(3))
        assertTrue(recentHint.contains("最近 3 次"))
        assertTrue(recentHint.contains("前 60 秒 / 后 15 秒"))

        val allHint = formatExportScopeHint(DiagnosticExportScope.All)
        assertTrue(allHint.contains("logcat"))

        assertEquals("保存到文件 · 最近 1 次", formatExportPrimaryActionLabel(DiagnosticExportScope.Recent(1), busy = false))
        assertEquals("保存到文件 · 全部日志", formatExportPrimaryActionLabel(DiagnosticExportScope.All, busy = false))
        assertEquals("正在生成日志…", formatExportPrimaryActionLabel(DiagnosticExportScope.Recent(1), busy = true))
        assertEquals("已保存最近 2 次故障日志", formatExportSavedNotice(DiagnosticExportScope.Recent(2)))
        assertEquals("已保存全部诊断日志", formatExportSavedNotice(DiagnosticExportScope.All))
        assertEquals("已打开最近 2 次故障日志分享", formatExportSharedNotice(DiagnosticExportScope.Recent(2)))
        assertEquals("已打开全部日志文件分享", formatExportSharedNotice(DiagnosticExportScope.All))
    }

    @Test
    fun paperDiagnosticsPathKeepsStrictlyZeroGlassProbeHitsAndSourceContractsHold() {
        // 1. Runtime GlassProbe trace check for Paper tokens & export model helpers
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                JournalPaper.page(night)
                JournalPaper.card(night)
                JournalPaper.inset(night)
                JournalPaper.ink(night)
                JournalPaper.inkMuted(night)
                JournalPaper.rule(night)
                for (palette in listOf("mint", "sky", "cream")) {
                    JournalPaper.stamp(palette, night)
                }
            }
            val s = DiagnosticExportUiState().selectRecentPreset(3).beginSave().first
            buildExportFileName(s.activeScope)
            formatExportScopeHint(s.activeScope)
            assertEquals("Paper diagnostic tokens & helpers must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }

        // 2. Static source audit of PocketDiagnosticsSheet.kt
        val base = File("src/main/kotlin/com/lumi/agentpocket").let {
            if (it.isDirectory) it else File("app/src/main/kotlin/com/lumi/agentpocket")
        }
        val diagnosticsSrc = File(base, "feature/workbench/PocketDiagnosticsSheet.kt").readText()
        val comments = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
        val cleanSrc = diagnosticsSrc.replace(comments, "")

        // Paper scope panel must stay strictly free of any LiquidGlass / glassInlay / GlassProbe calls
        val paperPanelStart = cleanSrc.indexOf("private fun PaperDiagnosticExportScopePanel(")
        assertTrue("Expected PaperDiagnosticExportScopePanel in PocketDiagnosticsSheet.kt", paperPanelStart >= 0)
        val paperPanelBody = extractFunctionBody(cleanSrc, paperPanelStart)
        val glassCall = Regex("""\b(liquidGlass\w*|glassInlay|drawBackdrop|GlassProbe\.hit)\s*\(""")
        assertFalse(
            "PaperDiagnosticExportScopePanel must have 0 LiquidGlass / glassInlay / GlassProbe calls",
            glassCall.containsMatchIn(paperPanelBody)
        )
        assertTrue(
            "PaperDiagnosticExportScopePanel must use journalStamp / journalInset",
            paperPanelBody.contains("journalStamp(") && paperPanelBody.contains("journalInset(")
        )

        // Liquid Glass panel uses neutral INLAY_CONTROL (never surfaceVariant)
        val glassPanelStart = cleanSrc.indexOf("private fun GlassDiagnosticExportScopePanel(")
        assertTrue("Expected GlassDiagnosticExportScopePanel in PocketDiagnosticsSheet.kt", glassPanelStart >= 0)
        val glassPanelBody = extractFunctionBody(cleanSrc, glassPanelStart)
        assertTrue(
            "GlassDiagnosticExportScopePanel must use GlassMaterialTier.INLAY_CONTROL",
            glassPanelBody.contains("GlassMaterialTier.INLAY_CONTROL")
        )
        assertFalse(
            "PocketDiagnosticsSheet must never use surfaceVariant gray cards",
            cleanSrc.contains("surfaceVariant")
        )

        // SAF pendingSaveScope lock & scoped share wiring present
        assertTrue(cleanSrc.contains("exportState.beginSave()"))
        assertTrue(cleanSrc.contains("exportState.consumePendingSaveScope()"))
        assertTrue(cleanSrc.contains("scope = scopeToWrite"))
        assertTrue(cleanSrc.contains("scope = shareScope"))
        assertTrue(cleanSrc.contains("buildExportFileName(lockedScope)"))
    }

    private fun extractFunctionBody(source: String, fnStartIndex: Int): String {
        val openParen = source.indexOf('(', fnStartIndex)
        require(openParen >= 0) { "Missing '(' in function at $fnStartIndex" }
        var pDepth = 0
        var i = openParen
        while (i < source.length) {
            when (source[i]) {
                '(' -> pDepth++
                ')' -> {
                    pDepth--
                    if (pDepth == 0) break
                }
            }
            i++
        }
        val openBrace = source.indexOf('{', i + 1)
        require(openBrace >= 0) { "Missing '{' for function body at $fnStartIndex" }
        var bDepth = 0
        var j = openBrace
        while (j < source.length) {
            when (source[j]) {
                '{' -> bDepth++
                '}' -> {
                    bDepth--
                    if (bDepth == 0) return source.substring(openBrace, j + 1)
                }
            }
            j++
        }
        error("Unbalanced braces in function at $fnStartIndex")
    }
}
