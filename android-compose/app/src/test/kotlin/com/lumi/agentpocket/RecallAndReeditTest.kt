package com.lumi.agentpocket

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests & static invariants for ISS-271 (A1: Recall & Re-edit Last Input).
 */
class RecallAndReeditTest {

    @Test
    fun interruptForReedit_alwaysPassesClearQueueFalseAndExpectedTurnId() {
        val body = SessionPauseActions.buildInterruptForReeditRequestBody(
            operationId = "op-int-1",
            capabilities = listOf("read", "observe", "send", "interruptTurn"),
            currentTurnId = "turn-active-99"
        )
        assertEquals("op-int-1", body.getString("operationId"))
        assertEquals("interrupt_turn", body.getString("mode"))
        assertEquals("turn-active-99", body.getString("expectedTurnId"))
        assertTrue("clearQueue must be explicitly serialized on interrupt_turn", body.has("clearQueue"))
        assertFalse("Interrupt & Re-edit MUST pass clearQueue = false to preserve sibling queued items", body.getBoolean("clearQueue"))
    }

    @Test
    fun interruptConfirmation_rejectsQueueOnlyAndUnconfirmedOutcomes() {
        val queueOnlyOutcome = SessionSendController.parseStopResponse(
            JSONObject()
                .put("stopped", false)
                .put("effective", "queue_only")
                .put("clearedQueueCount", 2),
            isInterrupt = true
        )
        assertTrue(SessionPauseActions.isQueueOnlyInterruptOutcome(queueOnlyOutcome))
        assertFalse(
            "queue_only response must NOT be treated as confirmed interrupt",
            SessionPauseActions.isInterruptConfirmedForReedit(queueOnlyOutcome)
        )

        val unconfirmedOutcome = SessionSendController.parseStopResponse(
            JSONObject()
                .put("stopped", false)
                .put("effective", "none"),
            isInterrupt = true
        )
        assertFalse(SessionPauseActions.isQueueOnlyInterruptOutcome(unconfirmedOutcome))
        assertFalse(
            "Unconfirmed stop must preserve draft & queue untouched",
            SessionPauseActions.isInterruptConfirmedForReedit(unconfirmedOutcome)
        )

        val confirmedOutcome = SessionSendController.parseStopResponse(
            JSONObject()
                .put("stopped", true)
                .put("effective", "native_interrupt"),
            isInterrupt = true
        )
        assertFalse(SessionPauseActions.isQueueOnlyInterruptOutcome(confirmedOutcome))
        assertTrue(
            "Native interrupt must confirm re-edit restoration",
            SessionPauseActions.isInterruptConfirmedForReedit(confirmedOutcome)
        )
    }

    @Test
    fun queuedRecall_cancelsOnlyTargetedOperationIdAndPreservesAttachmentsOrder() {
        val reqBody = SessionSendController.buildQueueActionRequestBody(
            actionOperationId = "op-action-1",
            targetOperationId = "op-q-2",
            action = "cancel"
        )
        assertEquals("op-action-1", reqBody.getString("operationId"))
        val qa = reqBody.getJSONObject("queueAction")
        assertEquals("cancel", qa.getString("action"))
        assertEquals("op-q-2", qa.getString("operationId"))

        val initialQueue = listOf(
            QueuedOperationItem(operationId = "op-q-1", text = "First queued"),
            QueuedOperationItem(operationId = "op-q-2", text = "Second queued (target)"),
            QueuedOperationItem(operationId = "op-q-3", text = "Third queued")
        )
        val afterRemove = QueuedOperationsLogic.removeQueuedItem(initialQueue, "op-q-2")
        assertEquals(listOf("op-q-1", "op-q-3"), afterRemove.map { it.operationId })

        val response = JSONObject()
            .put("status", "cancelled")
            .put(
                "recalledInput",
                JSONObject()
                    .put("source", "queued_operation")
                    .put("operationId", "op-q-2")
                    .put("reference", "#Q2")
                    .put("text", "Second queued (target)")
                    .put(
                        "attachments",
                        JSONArray()
                            .put(JSONObject().put("id", "att-a").put("name", "first.png").put("mimeType", "image/png"))
                            .put(JSONObject().put("id", "att-b").put("name", "second.log").put("mimeType", "text/plain"))
                    )
            )
        val recalled = SessionSendController.parseRecalledInput(response)
        assertNotNull(recalled)
        assertEquals("Second queued (target)", recalled!!.text)
        val attArr = recalled.rawPayload.getJSONArray("attachments")
        assertEquals(2, attArr.length())
        assertEquals("att-a", attArr.getJSONObject(0).getString("id"))
        assertEquals("att-b", attArr.getJSONObject(1).getString("id"))
    }

    @Test
    fun completedUserMessageEditAndResend_mergesDraftAndMovesCursorToEnd() {
        val node = PocketModels.TurnNode().apply {
            id = "turn-hist-1"
            role = "user"
            fullText = "Please fix the typo in auth refresh"
            status = "final"
        }

        // Empty composer draft -> populates exact original text as non-in-place re-edit
        val fresh = ChatEditBannerCoordinator.startReEdit(
            sessionId = "codex:demo",
            node = node,
            canInPlaceEdit = false,
            existingDraft = ""
        )
        assertTrue(fresh is ChatReEditTransition.EnterBanner)
        val freshBanner = fresh as ChatReEditTransition.EnterBanner
        assertFalse(freshBanner.banner.inPlace)
        assertEquals("Please fix the typo in auth refresh", freshBanner.draftText)

        // Existing unsent composer draft -> preserved cleanly via mergeRecalledText
        val merged = ChatEditBannerCoordinator.startReEdit(
            sessionId = "codex:demo",
            node = node,
            canInPlaceEdit = false,
            existingDraft = "Also add regression tests"
        )
        assertTrue(merged is ChatReEditTransition.EnterBanner)
        val mergedBanner = merged as ChatReEditTransition.EnterBanner
        assertFalse(mergedBanner.banner.inPlace)
        assertEquals("Please fix the typo in auth refresh\nAlso add regression tests", mergedBanner.draftText)

        // Cursor moves to end of restored draft via ChatContinuity.editorValue
        val continuity = ChatContinuity()
        val editorValue = continuity.editorValue(
            WorkbenchModels.SessionDraft(
                sessionId = "codex:demo",
                text = mergedBanner.draftText,
                revision = 2L
            )
        )
        assertEquals(mergedBanner.draftText, editorValue.text)
        assertEquals(mergedBanner.draftText.length, editorValue.selection.start)
        assertEquals(mergedBanner.draftText.length, editorValue.selection.end)
    }

    @Test
    fun sourceInvariants_clearQueueFalseAndDualSkinWiringWithPaperRedlines() {
        val pauseSrc = File("src/main/kotlin/com/lumi/agentpocket/feature/workbench/send/SessionPauseActions.kt").readText()
        assertFalse(
            "SessionPauseActions must NEVER pass clearQueue = true",
            pauseSrc.contains("clearQueue = true")
        )
        assertFalse(
            "SessionPauseActions must NEVER wipe queuedOperations = emptyList()",
            pauseSrc.contains("queuedOperations = emptyList()")
        )
        assertTrue(pauseSrc.contains("buildInterruptForReeditRequestBody("))
        assertTrue(pauseSrc.contains("isInterruptConfirmedForReedit("))

        val queueTraySrc = File("src/main/kotlin/com/lumi/agentpocket/feature/chat/QueuedOperationsTray.kt").readText()
        assertTrue(queueTraySrc.contains("R.string.chat_queue_action_recall_edit"))

        val progressSrc = File("src/main/kotlin/com/lumi/agentpocket/feature/workbench/progress/WorkbenchRunProgress.kt").readText()
        assertTrue(progressSrc.contains("R.string.chat_recall_interrupt_reedit_desc"))

        val glassSheetSrc = File("src/main/kotlin/com/lumi/agentpocket/feature/map/chat/ArchipelagoTurnSheet.kt").readText()
        assertTrue(glassSheetSrc.contains("R.string.chat_turn_action_edit_resend"))
        val glassScreenSrc = File("src/main/kotlin/com/lumi/agentpocket/feature/map/ArchipelagoChatScreen.kt").readText()
        assertTrue(glassScreenSrc.contains("R.string.chat_turn_edit_resend_append_only_toast"))

        val paperSheetSrc = File("src/main/kotlin/com/lumi/agentpocket/feature/journal/chat/JournalTurnInspectSheet.kt").readText()
        assertTrue(paperSheetSrc.contains("R.string.chat_turn_action_edit_resend"))
        val paperScreenSrc = File("src/main/kotlin/com/lumi/agentpocket/feature/journal/JournalChatScreen.kt").readText()
        assertTrue(paperScreenSrc.contains("R.string.chat_turn_edit_resend_append_only_toast"))

        val commentRegex = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
        for ((name, src) in listOf(
            "JournalTurnInspectSheet.kt" to paperSheetSrc,
            "JournalChatScreen.kt" to paperScreenSrc
        )) {
            val codeOnly = src.replace(commentRegex, "")
            assertFalse("$name must not call GlassProbe", codeOnly.contains("GlassProbe"))
            assertFalse("$name must not use surfaceVariant", codeOnly.contains("surfaceVariant"))
            assertFalse("$name must not read LocalPaperJournal.current", codeOnly.contains("LocalPaperJournal.current"))
            val hasEmoji = codeOnly.codePoints().anyMatch { cp -> cp in 0x1F300..0x1FAFF || cp in 0x2600..0x27BF }
            assertFalse("$name must not contain emoji characters", hasEmoji)
        }
    }
}
