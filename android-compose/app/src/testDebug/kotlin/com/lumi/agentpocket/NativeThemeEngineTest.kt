package com.lumi.agentpocket

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.*
import org.junit.Test

class NativeThemeEngineTest {
    private val paper = "paper_journal"
    private val glass = "liquid_glass"

    @Test fun preflightReportsEveryGapAndLeavesTheMountedThemeAlone() {
        val missing = setOf(ThemeSurface.Process, ThemeSurface.SessionMenu, ThemeSurface.Error)
        val partial = NativeSkin("partial", ThemeSurface.entries.toSet() - missing, object : NativePages {})
        val engine = NativeThemeEngine(listOf(liquidGlassSkin, paperJournalSkin, partial))
        assertTrue(engine.select(paper).isEmpty())
        engine.mounted(engine.active)
        assertEquals(missing.map { it.name }, engine.select("partial") { error("rejected before capture") })
        assertSame(paperJournalSkin, engine.active)
    }

    @Test fun mountFailureRestoresLastCompletePageWithTheSameDraftAndOutstandingDelivery() {
        val engine = NativeThemeEngine()
        engine.select(paper)
        engine.mounted(engine.active)
        val memory = ChatContinuity()
        val draft = WorkbenchModels.SessionDraft("chat", "正在编辑", revision = 8, pendingOperationId = "op-42")
        val state = AgentPocketUiState(
            activeSession = PocketModels.SessionItem().apply { id = "chat" },
            activeDraft = draft,
            sendingOperations = mapOf("chat" to "op-new", "other" to "private"),
            mapData = PocketModels.ConversationMapData().apply {
                turns.add(PocketModels.TurnNode().apply { operationId = "op-42"; status = "queued" })
            }
        )
        val anchor = ReadingAnchor("m", listOf("m"), ParagraphKey("第二段", 0), 9, 38, false)
        memory.captureReading = { anchor }
        memory.processTurn.value = "m"
        memory.edit(TextFieldValue(draft.text, TextRange(3, 1)), draft) { fail("selection edited the draft") }
        engine.select(glass) { memory.handoff(state, true) }
        val failed = engine.active
        assertTrue(engine.failed(failed) { memory.handoff(state, true) })
        assertSame(paperJournalSkin, engine.active)
        val restored = requireNotNull(engine.handoff)
        assertEquals(ThemeRoute("chat", "m", true), restored.route)
        assertEquals(anchor, restored.reading)
        assertSame(draft, restored.draft)
        assertEquals(TextRange(3, 1), restored.selection)
        assertEquals(mapOf("op-42" to "queued", "op-new" to "sending"), restored.operations)
        val freshView = ChatContinuity()
        freshView.restore(restored, "chat", draft)
        assertEquals("m", freshView.processTurn.value)
        assertEquals(anchor, freshView.reading)
        assertEquals(TextRange(3, 1), freshView.editorValue(draft).selection)
        val settled = draft.copy(text = "", revision = 9, pendingOperationId = null)
        freshView.restore(restored, "chat", settled)
        assertEquals(TextFieldValue(""), freshView.editorValue(settled))
        val otherSession = ChatContinuity()
        otherSession.restore(restored, "other", settled)
        assertNull(otherSession.processTurn.value)
        assertFalse(engine.failed(failed))
        assertTrue(engine.failed(engine.active))
        assertSame(liquidGlassSkin, engine.active)
    }

    @Test fun paragraphAndMessageFallbackUseIdentityAcrossDifferentLayouts() {
        val paragraph = ParagraphKey("重点", 1, 4)
        val saved = ReadingAnchor("b", listOf("a", "b", "c", "d"), paragraph, 12, 500, false)
        assertEquals(setOf(ParagraphKey("重点", 0, 0), paragraph), paragraphStarts("重点\n\n重点").keys)
        assertEquals(2, saved.resolveMessage(listOf("new", "a", "b", "c")))
        assertEquals(88f, saved.paragraphShift("b", mapOf(paragraph to 400f), 500f)!!, 0f)
        assertNull(saved.paragraphShift("b", emptyMap(), 500f))
        assertEquals(0, saved.messageScrollOffset("b"))
        assertEquals(500, saved.copy(paragraph = null).messageScrollOffset("b"))
        assertEquals(2, saved.resolveMessage(listOf("new", "a", "c")))
        assertNull(saved.paragraphShift("c", mapOf(paragraph to 400f), 500f))
        assertEquals(0, saved.copy(following = true).resolveMessage(listOf("new", "b")))
    }

    @Test fun liveParagraphCanGrowAtItsOriginalOffsetWhileTheSkinIsReplaced() {
        val original = paragraphStarts("Finished note\n\nTide").keys.last()
        val saved = ReadingAnchor("live", listOf("live"), original, 20, 42, false)
        val extended = paragraphStarts("Finished note\n\nTide is rising").keys.last()
        val other = extended.copy(sourceOffset = 90)
        val replacement = extended.copy(text = "Different paragraph")
        assertEquals(80f, saved.paragraphShift("live", mapOf(other to 80f, extended to 200f), 300f))
        assertNull(saved.paragraphShift("live", mapOf(other to 80f, replacement to 200f), 300f))
        assertEquals(70f, saved.paragraphShift("live", mapOf(original.copy(sourceOffset = 90) to 210f), 300f))
    }

    @Test fun replayedGestureAfterSkinReplacementCannotDeliverTwice() {
        val engine = NativeThemeEngine()
        val deliveries = ThemeDeliveries()
        val send = PocketIntent.Send("hello", "queue")
        val submitted = mutableListOf<String>()
        fun submit() = deliveries.once(send.operationId) { submitted.add(send.operationId) }
        assertTrue(submit())
        engine.select(paper)
        engine.mounted(engine.active)
        assertFalse(submit())
        engine.failed(engine.active)
        assertFalse(submit())
        assertEquals(listOf(send.operationId), submitted)
        assertFalse(deliveries.once("rejected") { false })
        assertTrue(deliveries.once("rejected") { true })
    }

    @Test fun staleCompositionCannotOverwriteNewKeystrokesOrTheImeSelection() {
        val memory = ChatContinuity()
        val old = WorkbenchModels.SessionDraft("chat", "", revision = 4)
        val writes = mutableListOf<String>()
        memory.edit(TextFieldValue("ab", TextRange(2)), old, writes::add)
        memory.edit(TextFieldValue("abc", TextRange(3)), old, writes::add)
        val intermediate = old.copy(text = "ab", revision = 5)
        assertEquals("abc", memory.editorValue(old).text)
        assertEquals("abc", memory.editorValue(intermediate).text)
        memory.edit(TextFieldValue("abc", TextRange(2, 1)), intermediate, writes::add)
        assertEquals(TextRange(2, 1), memory.editorValue(old.copy(text = "abc", revision = 6)).selection)
        assertEquals(listOf("ab", "abc"), writes)
        assertEquals("", memory.editorValue(old.copy(revision = 7)).text)
    }

    @Test fun realGlassMessageModifierTripsProbeAndJournalMessageStaysClean() {
        val hits = mutableListOf<String>()
        GlassProbe.testTrace = GlassTrace(hits::add)
        try {
            for (night in listOf(false, true)) {
                androidx.compose.ui.Modifier.subagentLinkSurface(paper = true, night = night, palette = "mint")
            }
            androidx.compose.ui.Modifier.journalEntry(false, false, false)
            androidx.compose.ui.Modifier.journalCard(false)
            androidx.compose.ui.Modifier.journalCard(true, note = true, accentEdge = Color.Red)
            androidx.compose.ui.Modifier.journalStickyNote(false, Color.Red, highlighted = false)
            androidx.compose.ui.Modifier.journalStickyNote(true, Color.Red, highlighted = true)
            androidx.compose.ui.Modifier.journalPaperGrain(false)
            androidx.compose.ui.Modifier.journalStamp(false, Color.Blue, selected = true)
            androidx.compose.ui.Modifier.journalIconButton(false)
            assertTrue("Paper stationery modifiers must never trip GlassProbe", hits.isEmpty())
            androidx.compose.ui.Modifier.chatBubbleGlass(CircleShape, false, false, Color.Blue, false)
            assertEquals(1, hits.size)
            assertTrue(hits.single().contains("chatBubbleGlass"))
            assertTrue(hits.single().contains("NativeThemeEngineTest.kt:"))
        } finally {
            GlassProbe.testTrace = null
        }
    }

    @Test fun multiThemeRegistryAndLegacyPreferenceMigrationSupportNSkins() {
        assertEquals("liquid_glass", normalizeSkinPreference(null, null))
        assertEquals("liquid_glass", normalizeSkinPreference("", "glass"))
        assertEquals("paper_journal", normalizeSkinPreference("", "paper"))
        assertEquals("paper_journal", normalizeSkinPreference("paper_journal", "glass"))
        assertEquals("midnight_ink", normalizeSkinPreference("midnight_ink", "paper"))

        val thirdSkin = NativeSkin(
            id = "midnight_ink",
            surfaces = ThemeSurface.entries.toSet(),
            pages = object : NativePages {},
            meta = NativeSkinMeta("midnight_ink", "深夜油墨", "测试扩展主题")
        )
        val engine = NativeThemeEngine(builtInSkins + thirdSkin)
        val availableIds = engine.availableMetas.map { it.id }
        assertEquals(listOf("liquid_glass", "paper_journal"), availableIds.take(2))
        assertTrue("midnight_ink" in availableIds)
        assertTrue(engine.select("midnight_ink").isEmpty())
        assertEquals("midnight_ink", engine.active.id)
        engine.mounted(engine.active)
        assertTrue(engine.select("paper_journal").isEmpty())
        assertTrue(engine.active.paper)
        assertEquals(listOf("unknown_skin"), engine.select("unknown_skin"))
        assertEquals("paper_journal", engine.active.id)
    }

    @Test fun sheetEntranceAnimationRunsOnFreshOpenAndSuppressesBounceAcrossThemeSwap() {
        assertTrue(shouldAnimateSheetEntrance(animateEntrance = true, hasEntered = false, alreadyShown = false))
        assertFalse(shouldAnimateSheetEntrance(animateEntrance = true, hasEntered = true, alreadyShown = false))
        assertFalse(shouldAnimateSheetEntrance(animateEntrance = true, hasEntered = false, alreadyShown = true))
        assertFalse(shouldAnimateSheetEntrance(animateEntrance = true, hasEntered = true, alreadyShown = true))
        assertFalse(shouldAnimateSheetEntrance(animateEntrance = false, hasEntered = false, alreadyShown = false))
    }
}
