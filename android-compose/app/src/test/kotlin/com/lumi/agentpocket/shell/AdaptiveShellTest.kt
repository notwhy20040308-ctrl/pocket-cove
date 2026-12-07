package com.lumi.agentpocket

import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveShellTest {
    @Test
    fun windowClassChangesAtTheExactDpBoundaries() {
        assertEquals(WindowLayoutClass.Compact, classifyWindowWidth(Math.nextDown(600f)))
        assertEquals(WindowLayoutClass.Medium, classifyWindowWidth(600f))
        assertEquals(WindowLayoutClass.Medium, classifyWindowWidth(Math.nextDown(840f)))
        assertEquals(WindowLayoutClass.Expanded, classifyWindowWidth(840f))
    }

    @Test
    fun compactShowsHomeOrChatInTheSingleStack() {
        forEachPaneInput { hasSession, drawerOpen, auxiliaryOpen ->
            val expected = WorkbenchPanePlan(
                directory = ShellDirectory.Hidden,
                center = if (hasSession) ShellCenter.Chat else ShellCenter.Home,
                showAuxiliary = false
            )
            assertPlan(expected, WindowLayoutClass.Compact, hasSession, drawerOpen, auxiliaryOpen)
        }
    }

    @Test
    fun mediumShowsAClosableDirectoryAndKeepsTheCenterForChatOrEmpty() {
        forEachPaneInput { hasSession, drawerOpen, auxiliaryOpen ->
            val expected = WorkbenchPanePlan(
                directory = if (drawerOpen) ShellDirectory.Drawer else ShellDirectory.Hidden,
                center = if (hasSession) ShellCenter.Chat else ShellCenter.Empty,
                showAuxiliary = false
            )
            assertPlan(expected, WindowLayoutClass.Medium, hasSession, drawerOpen, auxiliaryOpen)
        }
    }

    @Test
    fun expandedPinsTheDirectoryAndProjectsTheRequestedAuxiliaryPane() {
        forEachPaneInput { hasSession, drawerOpen, auxiliaryOpen ->
            val expected = WorkbenchPanePlan(
                directory = ShellDirectory.Pinned,
                center = if (hasSession) ShellCenter.Chat else ShellCenter.Empty,
                showAuxiliary = auxiliaryOpen
            )
            assertPlan(expected, WindowLayoutClass.Expanded, hasSession, drawerOpen, auxiliaryOpen)
        }
    }

    @Test
    fun backDismissesAuxiliaryBeforeDirectoryAndDelegatesWhenBothAreClear() {
        val both = WorkbenchPanePlan(ShellDirectory.Drawer, ShellCenter.Chat, showAuxiliary = true)
        assertEquals(ShellBack.DismissAuxiliary, both.back())
        assertEquals(ShellBack.CloseDirectory, both.copy(showAuxiliary = false).back())

        val expanded = workbenchPanes(WindowLayoutClass.Expanded, true, true, true)
        assertEquals(ShellBack.DismissAuxiliary, expanded.back())
        assertEquals(
            ShellBack.Delegate,
            workbenchPanes(WindowLayoutClass.Expanded, true, true, false).back()
        )
        assertEquals(
            ShellBack.CloseDirectory,
            workbenchPanes(WindowLayoutClass.Medium, true, true, true).back()
        )
        assertEquals(
            ShellBack.Delegate,
            workbenchPanes(WindowLayoutClass.Medium, true, false, true).back()
        )
        assertEquals(
            ShellBack.Delegate,
            workbenchPanes(WindowLayoutClass.Compact, true, true, true).back()
        )
    }

    @Test
    fun widthChangesKeepTheProjectedSessionEditedDraftAndReadingAnchorAcrossIncomingHistory() = runBlocking {
        val session = PocketModels.SessionItem().apply {
            id = "codex:adaptive-shell"
            agent = "codex"
            displayTitle = "Adaptive shell fixture"
            status = "running"
        }
        val host = mutableStateOf(
            AgentPocketUiState(
                activeSession = session,
                activeDraft = WorkbenchModels.SessionDraft(session.id, "Draft", revision = 4),
                chatStatus = "streaming",
                mapData = history(session.id, "question", "reply")
            )
        )
        val anchor = ReadingAnchor(
            messageId = "question",
            order = listOf("reply", "question"),
            paragraph = ParagraphKey("Previously read text", occurrence = 0, sourceOffset = 16),
            paragraphOffset = 18,
            messageOffset = 54,
            following = false
        )
        val continuity = ChatContinuity().apply {
            captureReading = { anchor }
            capture()
            captureReading = null
            showOutlineSheet.value = true
        }
        val edited = TextFieldValue("Draft with more context", TextRange(3, 9))
        continuity.edit(edited, host.value.activeDraft) { newText ->
            val live = host.value
            host.value = live.copy(
                activeDraft = live.activeDraft.copy(text = newText, revision = live.activeDraft.revision + 1)
            )
        }

        val width = mutableFloatStateOf(Math.nextDown(600f))
        val frames = Channel<ProjectedFrame>(Channel.UNLIMITED)
        // Observe the production projection and editor through the JVM snapshot runtime.
        // Mounting the shell and observing navigation or SSE belong to host integration.
        val observer = launch(start = CoroutineStart.UNDISPATCHED) {
            snapshotFlow {
                val chat = host.value.chatProjection()
                val reading = continuity.reading
                ProjectedFrame(
                    panes = workbenchPanes(
                        classifyWindowWidth(width.floatValue),
                        hasSession = chat.activeSession != null,
                        drawerOpen = true,
                        auxiliaryOpen = continuity.showOutlineSheet.value
                    ),
                    sessionId = chat.activeSession?.id,
                    editor = continuity.editorValue(chat.activeDraft),
                    draftRevision = chat.activeDraft.revision,
                    reading = reading,
                    readingRow = reading?.resolveMessage(chat.mapData.turns.asReversed().map { it.id })
                )
            }.collect { frames.send(it) }
        }
        val compact = WorkbenchPanePlan(ShellDirectory.Hidden, ShellCenter.Chat, showAuxiliary = false)
        val expanded = WorkbenchPanePlan(ShellDirectory.Pinned, ShellCenter.Chat, showAuxiliary = true)
        val medium = WorkbenchPanePlan(ShellDirectory.Drawer, ShellCenter.Chat, showAuxiliary = false)
        suspend fun expectFrame(plan: WorkbenchPanePlan, readingRow: Int) {
            assertEquals(
                ProjectedFrame(plan, session.id, edited, 5L, anchor, readingRow),
                withTimeout(5_000) { frames.receive() }
            )
        }
        try {
            expectFrame(compact, readingRow = 1)
            Snapshot.withMutableSnapshot { width.floatValue = 840f }
            expectFrame(expanded, readingRow = 1)

            Snapshot.withMutableSnapshot {
                host.value = host.value.copy(mapData = history(session.id, "question", "reply", "new-reply"))
            }
            expectFrame(expanded, readingRow = 2)
            Snapshot.withMutableSnapshot { width.floatValue = 600f }
            expectFrame(medium, readingRow = 2)
            Snapshot.withMutableSnapshot { width.floatValue = Math.nextDown(600f) }
            expectFrame(compact, readingRow = 2)
        } finally {
            observer.cancelAndJoin()
            frames.cancel()
        }
    }

    @Test
    fun resizeTakesOneParagraphFromTheOldLayoutAndRestoresAtTheLatestWidth() {
        val reflow = StreamWidthReflow()
        val paragraph = ParagraphKey("Long reply paragraph", occurrence = 1, sourceOffset = 512)
        val reading = ReadingAnchor(
            "reply", listOf("tail", "reply"), paragraph, paragraphOffset = 45, messageOffset = 130, following = false
        )
        val capturedInsets = mutableListOf<Float>()
        val capture: (Float) -> ReadingAnchor = { inset ->
            capturedInsets.add(inset)
            reading
        }

        reflow.beforeMeasure(520, 68f, capture)
        val initial = requireNotNull(reflow.onPlaced(520))
        assertNull(reflow.anchorFor(initial))
        reflow.beforeMeasure(520, 74f, capture)
        assertNull(reflow.onPlaced(520))
        assertTrue(capturedInsets.isEmpty())

        reflow.beforeMeasure(900, 42f, capture)
        assertNull(reflow.anchorFor(initial))
        val firstResize = requireNotNull(reflow.onPlaced(900))
        assertSame(reading, reflow.anchorFor(firstResize))

        reflow.beforeMeasure(660, 52f, capture)
        assertNull(reflow.anchorFor(firstResize))
        assertNull(reflow.onPlaced(900))
        reflow.beforeMeasure(640, 55f, capture)
        val settled = requireNotNull(reflow.onPlaced(640))
        reflow.finish(firstResize)
        assertEquals(listOf(74f), capturedInsets)
        assertNull(reflow.onPlaced(640))

        val restore = requireNotNull(reflow.anchorFor(settled))
        val newPosition = mapOf(paragraph to 200f)
        assertEquals(2, restore.resolveMessage(listOf("arrived-during-resize", "tail", "reply")))
        assertEquals(55f, restore.paragraphShift("reply", newPosition, edge = 300f))

        reflow.finish(settled)
        assertNull(reflow.anchorFor(settled))
        reflow.beforeMeasure(520, 64f, capture)
        assertEquals(listOf(74f, 55f), capturedInsets)
    }

    @Test
    fun resizeRestoreIsOnlyEligibleForQuietReadingAwayFromTheBottom() {
        assertTrue(canRestoreStreamWidthChange(away = true, atBottom = false, scrolling = false, navigationPending = false))
        assertFalse(canRestoreStreamWidthChange(away = false, atBottom = false, scrolling = false, navigationPending = false))
        assertFalse(canRestoreStreamWidthChange(away = true, atBottom = true, scrolling = false, navigationPending = false))
        assertFalse(canRestoreStreamWidthChange(away = true, atBottom = false, scrolling = true, navigationPending = false))
        assertFalse(canRestoreStreamWidthChange(away = true, atBottom = false, scrolling = false, navigationPending = true))
    }

    @Test
    fun cancelledResizeDropsPendingWorkAndTheNextResizeCapturesTheNewReadingPosition() {
        val reflow = StreamWidthReflow()
        val old = ReadingAnchor("first", listOf("second", "first"), ParagraphKey("Previous", 0), 20, 50, false)
        val current = old.copy(messageId = "second", paragraph = ParagraphKey("Current", 0))
        reflow.beforeMeasure(580, 45f) { old }
        reflow.onPlaced(580)
        reflow.beforeMeasure(880, 45f) { old }
        val interrupted = requireNotNull(reflow.onPlaced(880))

        reflow.clear()
        assertNull(reflow.anchorFor(interrupted))
        reflow.beforeMeasure(660, 45f) { current }
        val latest = requireNotNull(reflow.onPlaced(660))
        reflow.finish(interrupted)
        assertSame(current, reflow.anchorFor(latest))
    }

    @Test
    fun resizeSkipsAnAnchorFromFollowModeOrAnUnmeasuredParagraph() {
        val reflow = StreamWidthReflow()
        val reading = ReadingAnchor("reply", listOf("reply"), ParagraphKey("Reply", 0), 20, 50, false)
        reflow.beforeMeasure(540, 40f) { reading }
        reflow.onPlaced(540)
        reflow.beforeMeasure(620, 40f) { reading.copy(following = true) }
        assertNull(reflow.anchorFor(requireNotNull(reflow.onPlaced(620))))
        reflow.beforeMeasure(860, 40f) { reading.copy(paragraph = null) }
        assertNull(reflow.anchorFor(requireNotNull(reflow.onPlaced(860))))
    }

    private data class ProjectedFrame(
        val panes: WorkbenchPanePlan,
        val sessionId: String?,
        val editor: TextFieldValue,
        val draftRevision: Long,
        val reading: ReadingAnchor?,
        val readingRow: Int?
    )

    private fun history(session: String, vararg ids: String) = PocketModels.ConversationMapData().apply {
        sessionId = session
        turns.addAll(ids.mapIndexed { index, messageId ->
            PocketModels.TurnNode().apply {
                id = messageId
                turnIndex = index
                role = if (index == 0) "user" else "assistant"
                status = "final"
                fullText = messageId
            }
        })
        totalTurns = turns.size
    }

    private fun forEachPaneInput(assertInput: (Boolean, Boolean, Boolean) -> Unit) {
        for (hasSession in listOf(false, true)) {
            for (drawerOpen in listOf(false, true)) {
                for (auxiliaryOpen in listOf(false, true)) {
                    assertInput(hasSession, drawerOpen, auxiliaryOpen)
                }
            }
        }
    }

    private fun assertPlan(
        expected: WorkbenchPanePlan,
        layout: WindowLayoutClass,
        hasSession: Boolean,
        drawerOpen: Boolean,
        auxiliaryOpen: Boolean
    ) {
        assertEquals(
            "$layout with session=$hasSession, drawer=$drawerOpen, auxiliary=$auxiliaryOpen",
            expected,
            workbenchPanes(layout, hasSession, drawerOpen, auxiliaryOpen)
        )
    }
}
