package com.lumi.agentpocket

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class JumpOutlineActionTest {
    @Test fun repeatedTapsOpenOnceAndBackAllowsReopeningAtTheSameAnchor() {
        val continuity = ChatContinuity()
        val anchor = ReadingAnchor("a", listOf("b", "a"), null, 0, 24, false)
        continuity.reading = anchor
        var fetches = 0
        val fetch = { fetches++; Unit }
        continuity.openOutline(fetch)
        continuity.openOutline(fetch)
        assertTrue(continuity.showOutlineSheet.value)
        assertEquals(1, fetches)
        continuity.showOutlineSheet.value = false
        continuity.openOutline(fetch)
        assertEquals(2, fetches)
        assertSame(anchor, continuity.reading)
    }

    @Test fun bothPaperBookmarksUseTheMaterialNeutralOutlineAction() {
        val base = File("src/main/kotlin/com/lumi/agentpocket/feature")
        val widgets = base.resolve("map/chat/ArchipelagoStreamWidgets.kt").readText()
        val paper = widgets.substringAfter("fun PaperBookmarkJumpTab(").substringBefore("fun FloatingJumpPill(")
        val journal = base.resolve("journal/chat/JournalMessageStream.kt").readText()
        val action = base.resolve("workbench/JumpOutlineAction.kt").readText()
        assertTrue(paper.contains("JumpOutlineAction(ink, onOpenOutline)"))
        assertTrue(journal.contains("PaperBookmarkJumpTab("))
        assertTrue(action.contains("onClick = onOpenOutline"))
        for (body in listOf(action, paper, journal)) {
            assertFalse(Regex("""\b(GlassProbe\.hit|liquidGlass|FloatingJumpPill)\s*\(""").containsMatchIn(body))
        }
    }
}
