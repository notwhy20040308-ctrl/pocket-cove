package com.lumi.agentpocket

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Architectural coupling ratchet (ISS-224):
 * Locks the upper bound of `LocalPaperJournal.current` references across the entire
 * `android-compose/app/src/main/kotlin` source tree so feature code can NEVER introduce
 * new implicit skin-boolean branches. The ceiling may only ratchet downward as legacy
 * call sites migrate into `core/port` / `AdaptiveSheetTokens` / `ChatSurfaces`.
 */
class SkinCouplingRatchetTest {

    companion object {
        const val MAX_LOCAL_PAPER_JOURNAL_REFERENCES = 10
        private const val TARGET_TOKEN = "LocalPaperJournal.current"
    }

    @Test
    fun localPaperJournalReferenceCountNeverExceedsRatchetCeiling() {
        val kotlinRoot = File("src/main/kotlin")
        assertTrue("Expected Kotlin source root at ${kotlinRoot.absolutePath}", kotlinRoot.isDirectory)

        val perFileCounts = linkedMapOf<String, Int>()
        var actualCount = 0
        kotlinRoot
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.invariantSeparatorsPath }
            .forEach { file ->
                val text = file.readText(Charsets.UTF_8)
                val hits = countOccurrences(text, TARGET_TOKEN)
                if (hits > 0) {
                    val rel = file.relativeTo(kotlinRoot).invariantSeparatorsPath
                    perFileCounts[rel] = hits
                    actualCount += hits
                }
            }

        println(
            "SkinCouplingRatchetTest: $TARGET_TOKEN exact count = $actualCount " +
                "(ceiling = $MAX_LOCAL_PAPER_JOURNAL_REFERENCES, files = ${perFileCounts.size})"
        )

        assertTrue(
            buildString {
                appendLine("Skin coupling ratchet breached!")
                appendLine("Actual `$TARGET_TOKEN` references: $actualCount (max allowed: $MAX_LOCAL_PAPER_JOURNAL_REFERENCES).")
                appendLine("禁止在 feature 代码中新增 `LocalPaperJournal.current` 布尔分叉；请改用 `AdaptiveSheetTokens` / `ChatSurfaces` / `core` 皮肤槽位，只允许将上限向下递减！")
            },
            actualCount <= MAX_LOCAL_PAPER_JOURNAL_REFERENCES
        )
    }


    @Test
    fun featureAndUiLayersHaveZeroLocalPaperJournalReferences() {
        val kotlinRoot = File("src/main/kotlin")
        val offenders = mutableListOf<String>()
        kotlinRoot
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.invariantSeparatorsPath }
            .forEach { file ->
                val rel = file.relativeTo(kotlinRoot).invariantSeparatorsPath
                if ("/core/" !in rel) {
                    val hits = countOccurrences(file.readText(Charsets.UTF_8), TARGET_TOKEN)
                    if (hits > 0) offenders += "$rel ($hits)"
                }
            }
        assertTrue(
            "feature/ 和 ui/ 层已实现零 $TARGET_TOKEN 耦合，禁止回流！违规文件: $offenders",
            offenders.isEmpty()
        )
    }

    private fun countOccurrences(haystack: String, needle: String): Int {
        var count = 0
        var index = 0
        while (true) {
            val found = haystack.indexOf(needle, startIndex = index)
            if (found < 0) return count
            count++
            index = found + needle.length
        }
    }
}
