package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class HandoffDraftTest {
    private val origin = HandoffOrigin("hub-visit", 2, null)
    private val source = "  手写 [IDEA-012]\n\n"
    private val snippet = "讨论 [IDEA-012] 标题"
    private fun pending() = PendingHandoffDraft.insert("IDEA-012", "agent-pocket", "a", origin, source, snippet)

    @Test fun undoRestoresWhitespaceAndKeepsIndependentEdits() {
        val initial = pending()
        assertEquals(source, initial.restoredText)
        val edited = initial.afterEdit("开头" + initial.text)!!
            .let { it.afterEdit(it.text + "附注")!! }
        assertEquals("开头" + source + "附注", edited.restoredText)
        assertNull(edited.afterEdit("全选后重写"))
    }

    @Test fun migratedDraftPreservesEditedSnippetAndBothWindows() {
        val edited = pending().let { it.afterEdit(it.text.replace("标题", "新标题"))!! }
            .let { it.afterEdit(it.text + "\n补充")!! }
        val destination = "目标手写  \n"
        val moved = edited.moveTo("b", destination)
        assertEquals(source, edited.sourceAfterMove)
        assertEquals(destination + "\n\n讨论 [IDEA-012] 新标题\n补充", moved.text)
        assertEquals(destination + "\n补充", moved.restoredText)
        assertEquals(destination, moved.sourceAfterMove)
        assertEquals(origin, moved.origin)
        assertEquals("b", moved.sessionId)
    }

    @Test fun reenteringAPersistedDraftNeverClaimsTheUsersExistingCopy() {
        val original = "原文 " + snippet + " 还有一段"
        val restored = PendingHandoffDraft.insert("IDEA-012", "agent-pocket", "a", origin, original, snippet)
        assertEquals(original, restored.text)
        assertEquals(original, restored.restoredText)
        assertEquals(original, restored.sourceAfterMove)
        assertEquals(snippet, restored.moveTo("b", "").text)
    }

    @Test fun clearAndAcceptedReceiptRetireOnlyTheirSession() {
        val first = pending()
        val second = first.moveTo("b", "")
        val both = mapOf("a" to first, "b" to second)
        assertSame(both, both.reconcileHandoff("a", first.text, acceptedSubmission = false))
        val onlySecond = mapOf("b" to second)
        assertEquals(onlySecond, both.reconcileHandoff("a", "", acceptedSubmission = false))
        assertEquals(onlySecond, both.reconcileHandoff("a", first.text + "改", acceptedSubmission = true))
    }

    @Test fun handoffUsesBothComposerSlotsAndNoSuccessToast() {
        val base = File("src/main/kotlin/com/lumi/agentpocket")
        listOf("feature/map/chat/ArchipelagoChatComposer.kt", "feature/journal/chat/JournalChatComposer.kt").forEach {
            assertTrue(File(base, it).readText().contains("LocalHandoffDraftSlot.current(session.id)"))
        }
        val model = File(base, "ui/AgentPocketViewModel.kt").readText()
        val issueActions = model.substringAfter("fun discussIssue(").substringBefore("fun updateIssueDraft(")
        val ideaActions = model.substringAfter("fun discussIdea(").substringBefore("fun promoteIdeaToIssue(")
        assertFalse((issueActions + ideaActions).contains("showToast("))
        assertFalse(model.contains("已填入"))
        val accessory = File(base, "ui/HandoffDraftAccessory.kt").readText()
        assertFalse(Regex("""Toast|GlassProbe\.hit|liquidGlass\w*\(""").containsMatchIn(accessory))
        assertTrue(accessory.contains("HubCoordinatorPickerSheet("))
    }

    @Test fun textAndActionsMeetContrastAcrossSkinsAndPaletteExtremes() {
        val hits = mutableListOf<String>()
        val previous = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (paper in listOf(true, false)) for (night in listOf(false, true))
                for (palette in listOf("mint", "sky", "cream")) {
                    val colors = handoffColors(paper, night, palette)
                    for (behind in listOf(Color.Black, Color.White)) {
                        val bg = colors.fill.compositeOver(behind)
                        fun contrast(ink: Color): Float {
                            val a = ink.compositeOver(bg).luminance()
                            val b = bg.luminance()
                            return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
                        }
                        assertTrue(contrast(colors.ink) >= 7f)
                        assertTrue(contrast(colors.action) >= 4.5f)
                    }
                    if (paper) assertTrue(hits.isEmpty())
                }
        } finally { GlassProbe.testTrace = previous }
    }
}
