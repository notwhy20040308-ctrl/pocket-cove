package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class AiStudioTurnConfirmationTest {
    @Test fun editPostsOnceWithTheNativeIndexAfterLocalHistoryMoves() {
        val fixture = Fixture()
        val confirmation = fixture.select(RemoteTurnAction.EDIT)
        fixture.update(fixture.state.copy(mapData = history(record("older", 3), record())))
        assertEquals(1, fixture.state.mapData.turns.last().turnIndex)
        assertTrue(fixture.controller.canConfirm(confirmation))
        fixture.confirm(confirmation)
        fixture.confirm(confirmation)
        val request = fixture.onlyPost("edit")
        assertEquals("Updated message", request.getString("text"))
    }

    @Test fun deletePostsOnceWithNoEditText() {
        val fixture = Fixture()
        val confirmation = fixture.select(RemoteTurnAction.DELETE)
        fixture.confirm(confirmation)
        fixture.confirm(confirmation)
        assertFalse(fixture.onlyPost("delete").has("text"))
    }

    @Test fun reuseOfAnIndexOrGeneratedIdCannotAuthorizeEditingOrDeletingTheNewMessage() {
        for (action in MUTATIONS) {
            val fixture = Fixture()
            val old = fixture.select(action)
            // The adapter derives its ID from the index. Replacement text can arrive with the same ID.
            fixture.update(fixture.state.copy(mapData = history(record(text = "Different message"))))
            fixture.confirm(old)
            assertFalse(fixture.controller.canConfirm(old))
            assertTrue(fixture.posts.isEmpty())

            assertEquals(RemoteTurnBlock.SOURCE_MISSING, fixture.controller.remoteTurnReselectionBlock(old))
            fixture.controller.reselectRemoteTurn(old)
            assertSame(old, fixture.controller.panels.remoteTurnConfirmation)
            fixture.controller.dismissRemoteTurn(old)
            fixture.controller.inspectTurn(fixture.state.mapData.turns.single())
            val new = fixture.select(action)
            assertEquals("Different message", new.originalText)
            fixture.confirm(new)
            fixture.onlyPost(action.name.lowercase())
        }
    }

    @Test fun observingRevocationPermanentlyInvalidatesBothActionsEvenWhenOriginalStateReturns() {
        val changes: List<(AgentPocketUiState) -> AgentPocketUiState> = listOf(
            { it.copy(connMeta = PocketModels.ConnectionMeta().apply { online = false }) },
            { it.copy(activeSession = session(writable = false)) },
            { it.copy(activeSession = session(id = "aistudio:another")) },
            { it.copy(mapData = history(record(), sessionId = "aistudio:another")) },
            { it.copy(mapData = history()) },
            { it.copy(mapData = history(record("different-id"))) },
            { it.copy(mapData = history(record(index = NATIVE_INDEX + 1))) },
            { it.copy(mapData = history(record(), record("duplicate-index"))) },
            { it.copy(mapData = history(record(actions = emptyArray()))) },
            { it.copy(mapData = history(record(approval = "pending"))) }
        )
        for (action in MUTATIONS) for ((index, change) in changes.withIndex()) {
            val fixture = Fixture()
            val original = fixture.state
            val confirmation = fixture.select(action)
            fixture.update(change(original))
            assertFalse("$action change #$index", fixture.controller.canConfirm(confirmation))
            fixture.update(original)
            assertFalse("$action restored #$index", fixture.controller.canConfirm(confirmation))
            fixture.confirm(confirmation)
            assertTrue("$action unexpectedly submitted #$index", fixture.posts.isEmpty())
        }
    }

    @Test fun confirmationResolvesLatestStateEvenBeforeAnObservationRefresh() {
        for (action in MUTATIONS) {
            val fixture = Fixture()
            val original = fixture.state
            val confirmation = fixture.select(action)
            val updated = history(record()).apply {
                val node = turns.single()
                node.raw = JSONObject(node.raw.toString()).put("text", "Different raw body")
            }
            fixture.update(original.copy(mapData = updated), observe = false)
            fixture.confirm(confirmation)
            fixture.update(original)
            assertFalse(fixture.controller.canConfirm(confirmation))
            assertTrue(fixture.posts.isEmpty())
        }
    }

    @Test fun unknownIndexAndExplicitlyEmptyActionsNeverOpenAConfirmation() {
        val fixture = Fixture()
        for (row in listOf(record(index = null), record(actions = emptyArray()))) {
            fixture.update(fixture.state.copy(mapData = history(row)))
            for (action in MUTATIONS) {
                fixture.controller.selectRemoteTurnAction(fixture.state.mapData.turns.single(), action)
                assertNull(fixture.controller.panels.remoteTurnConfirmation)
            }
        }
        assertTrue(fixture.posts.isEmpty())
    }

    @Test fun queuedReceiptReadUsesTheSameIdAndNeverConfusesTheOuterCompletedWithExecution() {
        val fixture = Fixture()
        val opened = fixture.select(RemoteTurnAction.DELETE)
        fixture.confirm(opened)
        val post = fixture.onlyPost("delete")
        assertEquals(RemoteTurnStatus.QUEUED, opened.receipt?.status)
        fixture.controller.dismissRemoteTurn(opened)
        fixture.controller.selectRemoteTurnAction(fixture.state.mapData.turns.single(), RemoteTurnAction.DELETE)
        assertSame(opened, fixture.controller.panels.remoteTurnConfirmation)
        fixture.controller.readRemoteTurnReceipt(opened)
        assertEquals("/api/operations/${post.getString("operationId")}", fixture.gets.single())
        assertEquals(RemoteTurnStatus.QUEUED, opened.receipt?.status)
        fixture.confirm(opened)
        fixture.onlyPost("delete")
    }

    @Test fun provedUnsentRetryReusesTheFrozenBodyAndNewActionAfterFailureGetsNewId() {
        val fixture = Fixture().apply { nextPostError = apiError(503, "SESSION_WRITES_HELD") }
        val opened = fixture.select(RemoteTurnAction.EDIT)
        fixture.confirm(opened)
        assertEquals(RemoteTurnStatus.UNKNOWN, opened.receipt?.status)
        assertTrue(fixture.controller.canConfirm(opened))
        fixture.nextPostError = null
        fixture.controller.confirmRemoteTurn(opened, "Changed after the first POST")
        assertEquals(2, fixture.posts.size)
        assertEquals(fixture.posts[0].second.toString(), fixture.posts[1].second.toString())
        fixture.replyState = "failed"
        fixture.controller.readRemoteTurnReceipt(opened)
        assertEquals(RemoteTurnStatus.FAILED, opened.receipt?.status)
        fixture.confirm(opened)
        assertEquals(2, fixture.posts.size)
        fixture.controller.reselectRemoteTurn(opened)
        val replacement = fixture.select(RemoteTurnAction.EDIT)
        assertEquals("Updated message", replacement.draft.value)
        fixture.confirm(replacement)
        assertEquals(3, fixture.posts.size)
        assertNotEquals(fixture.posts[0].second.getString("operationId"), fixture.posts[2].second.getString("operationId"))
    }

    @Test fun permissionWithdrawalDisablesAnAmbiguousPostRetryAndStillAllowsReadOnlyRecheck() {
        val fixture = Fixture().apply { failNextPost = true }
        val opened = fixture.select(RemoteTurnAction.DELETE)
        fixture.confirm(opened)
        val original = fixture.state
        fixture.update(original.copy(activeSession = session(writable = false)))
        assertEquals(RemoteTurnBlock.READ_ONLY, fixture.controller.remoteTurnBlock(opened))
        fixture.confirm(opened)
        fixture.controller.readRemoteTurnReceipt(opened)
        assertEquals(1, fixture.gets.size)
        fixture.update(original)
        fixture.confirm(opened)
        fixture.onlyPost("delete")
    }

    @Test fun operationReadDistinguishesUnknownAppliedAndCompleted() {
        val fixture = Fixture()
        val opened = fixture.select(RemoteTurnAction.EDIT)
        fixture.confirm(opened)
        for ((wire, status) in listOf("unknown" to RemoteTurnStatus.QUEUED, "applied" to RemoteTurnStatus.APPLIED,
            "queued" to RemoteTurnStatus.APPLIED, "completed" to RemoteTurnStatus.COMPLETED)) {
            fixture.replyState = wire
            fixture.controller.readRemoteTurnReceipt(opened)
            assertEquals(status, opened.receipt?.status)
        }
        fixture.onlyPost("edit")
    }

    @Test fun transportChecksRawHostStateBeforePosting() {
        val fixture = Fixture()
        val opened = fixture.select(RemoteTurnAction.DELETE)
        fixture.beforeTransport = { fixture.update(fixture.state.copy(activeSession = session(writable = false)), observe = false) }
        fixture.confirm(opened)
        assertTrue(fixture.posts.isEmpty())
        assertEquals(RemoteTurnStatus.BLOCKED, opened.receipt?.status)
    }

    @Test fun pendingSubmissionSurvivesAHostRemountWithoutAnotherPostOrRead() {
        val fixture = Fixture().apply { holdPostReply = true }
        val opened = fixture.select(RemoteTurnAction.EDIT)
        val remounted = fixture.remount()
        val staleDraft = fixture.select(RemoteTurnAction.EDIT, remounted)
        fixture.confirm(opened)
        assertTrue(opened.busy)
        assertNotSame(fixture.controller.panels, remounted.panels)
        assertSame(fixture.controller.panels.remoteTurnOperations, remounted.panels.remoteTurnOperations)
        assertFalse(remounted.canConfirm(staleDraft))
        remounted.confirmRemoteTurn(staleDraft, "Competing first submission")
        assertSame(opened, remounted.panels.remoteTurnConfirmation)
        assertNull(staleDraft.request)
        val id = opened.request?.operationId
        remounted.reselectRemoteTurn(opened)
        assertSame(opened, remounted.panels.remoteTurnConfirmation)
        remounted.dismissRemoteTurn(opened)
        val anotherMount = fixture.remount()
        anotherMount.selectRemoteTurnAction(fixture.state.mapData.turns.single(), RemoteTurnAction.EDIT)
        assertSame(opened, anotherMount.panels.remoteTurnConfirmation)
        assertEquals(id, opened.request?.operationId)
        assertEquals("Updated message", opened.draft.value)
        remounted.observeRemoteTurnConfirmation()
        anotherMount.confirmRemoteTurn(opened, "Do not submit twice")
        anotherMount.readRemoteTurnReceipt(opened)
        fixture.onlyPost("edit")
        assertTrue(fixture.gets.isEmpty())
        requireNotNull(fixture.deliverPostReply).invoke()
        assertFalse(opened.busy)
        assertEquals(RemoteTurnStatus.QUEUED, opened.receipt?.status)
        assertFalse(anotherMount.canConfirm(opened))
    }

    @Test fun aRejectionAfterAnEarlierRouteFailedRemainsUnconfirmed() {
        val fixture = Fixture().apply {
            nextPostError = PocketHttp.ApiError(403, JSONObject().put("code", "READ_ONLY"), true, "fixture")
        }
        val opened = fixture.select(RemoteTurnAction.DELETE)
        fixture.confirm(opened)
        assertEquals(RemoteTurnReceipt(RemoteTurnStatus.UNKNOWN), opened.receipt)
        fixture.onlyPost("delete")
    }

    @Test fun rerunReselectionAndMessageIdRemappingNeverCreateASecondUnsettledWrite() {
        for (status in listOf("queued", "applied", "unknown")) {
            val fixture = Fixture().apply { postState = status }
            fun model(id: String) = record(id, role = "assistant", actions = arrayOf("edit", "delete", "rerun"))
            fixture.update(fixture.state.copy(mapData = history(model("before-remap"))))
            fixture.controller.selectRemoteTurnAction(fixture.state.mapData.turns.single(), RemoteTurnAction.RERUN)
            val original = requireNotNull(fixture.controller.panels.remoteTurnConfirmation)
            val id = fixture.onlyPost("rerun").getString("operationId")
            fixture.controller.reselectRemoteTurn(original)
            assertSame(original, fixture.controller.panels.remoteTurnConfirmation)
            fixture.controller.dismissRemoteTurn(original)

            fixture.update(fixture.state.copy(mapData = history(model("after-remap"))))
            val remounted = fixture.remount()
            val remapped = fixture.state.mapData.turns.single()
            val other = fixture.select(RemoteTurnAction.EDIT, remounted)
            remounted.confirmRemoteTurn(other, "Different action")
            remounted.dismissRemoteTurn(other)
            remounted.selectRemoteTurnAction(remapped, RemoteTurnAction.RERUN)
            assertSame(original, remounted.panels.remoteTurnConfirmation)
            assertEquals(id, original.request?.operationId)
            assertFalse(remounted.canConfirm(original))
            assertEquals(listOf("rerun", "edit"), fixture.posts.map { it.second.getString("action") })
        }
    }

    @Test fun missingReadOnlyMessageStillExposesTheOriginalReceiptAndRecoversFromReadFailure() {
        val fixture = Fixture()
        val opened = fixture.select(RemoteTurnAction.EDIT)
        fixture.confirm(opened)
        fixture.controller.dismissRemoteTurn(opened)
        val operationId = fixture.onlyPost("edit").getString("operationId")
        fixture.update(fixture.state.copy(activeSession = session(writable = false), mapData = history()))
        val reopened = fixture.remount()
        assertEquals(listOf(opened), reopened.pendingRemoteTurns())
        reopened.openRemoteTurnReceipt(opened)
        assertSame(opened, reopened.panels.remoteTurnConfirmation)
        assertTrue(reopened.canReadRemoteTurn(opened))
        assertFalse(reopened.canConfirm(opened))
        fixture.failNextRead = true
        reopened.readRemoteTurnReceipt(opened)
        assertTrue(opened.receiptReadUnconfirmed)
        assertEquals(RemoteTurnStatus.QUEUED, opened.receipt?.status)
        assertTrue(reopened.canReadRemoteTurn(opened))
        reopened.readRemoteTurnReceipt(opened)
        assertFalse(opened.receiptReadUnconfirmed)
        assertEquals(List(2) { "/api/operations/$operationId" }, fixture.gets)
        assertEquals("Updated message", opened.draft.value)
        fixture.onlyPost("edit")
    }

    @Test fun remappingBothIdsStillUsesTheOriginalUserDelivery() {
        val fixture = Fixture()
        val original = record(id = "old-message").put("operationId", "message-delivery-7")
        fixture.update(fixture.state.copy(mapData = history(original)))
        val pending = fixture.select(RemoteTurnAction.DELETE)
        fixture.confirm(pending)
        fixture.controller.dismissRemoteTurn(pending)

        val remapped = record(id = "new-message", index = NATIVE_INDEX + 1).put("operationId", "message-delivery-7")
        fixture.update(fixture.state.copy(mapData = history(remapped)))
        val reopened = fixture.remount()
        reopened.selectRemoteTurnAction(fixture.state.mapData.turns.single(), RemoteTurnAction.DELETE)
        assertSame(pending, reopened.panels.remoteTurnConfirmation)
        reopened.confirmRemoteTurn(pending, null)
        fixture.onlyPost("delete")
    }

    @Test fun hiddenSubmissionLatchesRevocationBeforeItsFirstNetworkCallback() {
        val fixture = Fixture().apply {
            holdPostReply = true
            failNextPost = true
        }
        val pending = fixture.select(RemoteTurnAction.EDIT)
        fixture.confirm(pending)
        fixture.controller.dismissRemoteTurn(pending)
        val original = fixture.state
        fixture.update(original.copy(activeSession = session(writable = false)))
        fixture.update(original)
        requireNotNull(fixture.deliverPostReply).invoke()
        assertEquals(RemoteTurnReceipt(RemoteTurnStatus.UNKNOWN), pending.receipt)
        val reopened = fixture.remount()
        reopened.openRemoteTurnReceipt(pending)
        assertEquals(RemoteTurnBlock.EXPIRED, reopened.remoteTurnBlock(pending))
        reopened.confirmRemoteTurn(pending, "Stale retry")
        fixture.onlyPost("edit")
    }

    @Test fun aCompletedWriteRequiresAnExplicitChoiceBeforeAnotherWrite() {
        val fixture = Fixture().apply { postState = "completed" }
        val original = fixture.select(RemoteTurnAction.DELETE)
        fixture.confirm(original)
        val id = fixture.onlyPost("delete").getString("operationId")
        fixture.controller.dismissRemoteTurn(original)
        fixture.controller.selectRemoteTurnAction(fixture.state.mapData.turns.single(), RemoteTurnAction.DELETE)
        assertSame(original, fixture.controller.panels.remoteTurnConfirmation)
        fixture.confirm(original)
        fixture.onlyPost("delete")
        fixture.controller.reselectRemoteTurn(original)
        fixture.confirm(fixture.select(RemoteTurnAction.DELETE))
        assertEquals(2, fixture.posts.size)
        assertNotEquals(id, fixture.posts.last().second.getString("operationId"))
    }

    @Test fun aLatePostFailureSurvivesLeavingTheChatWithNoSourceAndClosingItsReceipt() {
        val fixture = Fixture().apply {
            holdPostReply = true
            nextPostError = PocketHttp.ApiError(409, JSONObject().put("error", "STUDIO_TURN_CHANGED"))
        }
        val original = fixture.select(RemoteTurnAction.EDIT)
        fixture.confirm(original)
        val id = fixture.onlyPost("edit").getString("operationId")
        val initial = fixture.state
        fixture.update(initial.copy(mapData = history()))
        val reopened = fixture.remountAfterLeave()
        val callback = requireNotNull(fixture.deliverPostReply)
        assertEquals(listOf(original), reopened.pendingRemoteTurns())
        callback()
        assertTrue(reopened.pendingRemoteTurns().isEmpty())
        assertEquals(listOf(original), reopened.sessionRemoteTurnReceipts())
        reopened.openRemoteTurnReceipt(original)
        assertEquals(id, reopened.panels.remoteTurnConfirmation?.request?.operationId)
        assertEquals("Updated message", original.draft.value)
        assertEquals(RemoteTurnStatus.FAILED, original.receipt?.status)
        assertEquals(R.string.remote_turn_changed, original.receipt?.failureLabel)
        assertEquals(RemoteTurnBlock.SOURCE_MISSING, reopened.remoteTurnReselectionBlock(original))
        reopened.reselectRemoteTurn(original)
        reopened.confirmRemoteTurn(original, "Still missing")
        reopened.dismissRemoteTurn(original)
        val secondVisit = fixture.remountAfterLeave()
        assertEquals(listOf(original), secondVisit.sessionRemoteTurnReceipts())
        assertNull(secondVisit.panels.remoteTurnConfirmation)
        secondVisit.openRemoteTurnReceipt(original)
        secondVisit.acknowledgeRemoteTurn(original)
        assertTrue(fixture.remountAfterLeave().sessionRemoteTurnReceipts().isEmpty())
        fixture.onlyPost("edit")
    }

    @Test fun gatewayRejectionDuringReadSurvivesFailuresAndAuthorizationRefreshAndCanRetryFromAnAlias() {
        val fixture = Fixture()
        val pending = fixture.select(RemoteTurnAction.EDIT)
        fixture.confirm(pending)
        val id = fixture.onlyPost("edit").getString("operationId")
        val initial = fixture.state
        fixture.update(initial.copy(activeSession = session(writable = false), mapData = history()))
        val reader = fixture.remountAfterLeave()
        reader.openRemoteTurnReceipt(pending)
        reader.acknowledgeRemoteTurn(pending)
        assertEquals(listOf(pending), reader.pendingRemoteTurns())
        fixture.failNextRead = true
        reader.readRemoteTurnReceipt(pending)
        assertTrue(pending.receiptReadUnconfirmed)
        assertEquals(RemoteTurnStatus.QUEUED, pending.receipt?.status)
        fixture.holdReadReply = true
        fixture.readRejectionCode = "STUDIO_TURN_CHANGED"
        reader.readRemoteTurnReceipt(pending)
        reader.dismissRemoteTurn(pending)
        requireNotNull(fixture.deliverReadReply).invoke()
        assertEquals(RemoteTurnStatus.FAILED, pending.receipt?.status)
        assertEquals(R.string.remote_turn_changed, pending.receipt?.failureLabel)
        assertFalse(pending.receiptReadUnconfirmed)

        fixture.update(initial.copy(mapData = history(record(index = NATIVE_INDEX + 1))))
        reader.openRemoteTurnReceipt(pending)
        assertEquals(RemoteTurnBlock.SOURCE_MISSING, reader.remoteTurnReselectionBlock(pending))
        reader.reselectRemoteTurn(pending)
        assertSame(pending, reader.panels.remoteTurnConfirmation)

        val aliased = initial.copy(mapData = history(record(id = "remapped-row")))
        fixture.update(aliased.copy(activeSession = session(writable = false)))
        reader.openRemoteTurnReceipt(pending)
        assertEquals(RemoteTurnBlock.READ_ONLY, reader.remoteTurnReselectionBlock(pending))
        reader.reselectRemoteTurn(pending)
        assertSame(pending, reader.panels.remoteTurnConfirmation)
        fixture.update(aliased.copy(mapData = history(record(id = "remapped-row", actions = arrayOf("delete")))))
        assertEquals(RemoteTurnBlock.WITHDRAWN, reader.remoteTurnReselectionBlock(pending))
        reader.reselectRemoteTurn(pending)
        assertSame(pending, reader.panels.remoteTurnConfirmation)
        assertEquals(RemoteTurnStatus.FAILED, pending.receipt?.status)
        fixture.onlyPost("edit")
        assertEquals(List(2) { "/api/operations/$id" }, fixture.gets)

        fixture.update(aliased)
        reader.reselectRemoteTurn(pending)
        val fresh = fixture.select(RemoteTurnAction.EDIT, reader)
        assertNotSame(pending, fresh)
        assertEquals("Updated message", fresh.draft.value)
        assertEquals(listOf(pending), reader.sessionRemoteTurnReceipts())
        reader.confirmRemoteTurn(fresh, fresh.draft.value)
        assertEquals(2, fixture.posts.size)
        assertNotEquals(id, fixture.posts.last().second.getString("operationId"))
        assertEquals("Updated message", fixture.posts.last().second.getString("text"))
        assertEquals(NATIVE_INDEX, fixture.posts.last().second.getInt("turnIndex"))
        assertEquals(listOf(fresh), reader.sessionRemoteTurnReceipts())
    }

    @Test fun anUnseenCompletionSurvivesLeavingAfterTheCallbackAndCanBeAcknowledgedWithoutItsSource() {
        val fixture = Fixture().apply { holdPostReply = true; postState = "completed" }
        val original = fixture.select(RemoteTurnAction.DELETE)
        fixture.confirm(original)
        fixture.controller.dismissRemoteTurn(original)
        fixture.update(fixture.state.copy(mapData = history()))
        requireNotNull(fixture.deliverPostReply).invoke()
        val reopened = fixture.remountAfterLeave()
        assertEquals(listOf(original), reopened.sessionRemoteTurnReceipts())
        assertEquals(RemoteTurnStatus.COMPLETED, original.receipt?.status)
        reopened.openRemoteTurnReceipt(original)
        assertEquals(fixture.onlyPost("delete").getString("operationId"), original.request?.operationId)
        reopened.acknowledgeRemoteTurn(original)
        assertTrue(fixture.remountAfterLeave().sessionRemoteTurnReceipts().isEmpty())
    }

    @Test fun onlyAnAuthoritativeAbsenceAfterNonForwardingReleasesARevokedWrite() {
        val fixture = Fixture().apply { nextPostError = apiError(503, "SESSION_WRITES_HELD") }
        val pending = fixture.select(RemoteTurnAction.EDIT)
        fixture.confirm(pending)
        val id = fixture.onlyPost("edit").getString("operationId")
        val writable = fixture.state
        fixture.update(writable.copy(activeSession = session(writable = false)))
        val reader = fixture.remountAfterLeave()
        reader.openRemoteTurnReceipt(pending)

        for (error in listOf(
            apiError(404, "NOT_FOUND"),
            apiError(404, "OPERATION_NOT_FOUND", hop = "relay_edge"),
            apiError(404, "OPERATION_NOT_FOUND").also { it.detail.put("operationId", "other-id") },
            apiError(503, "OPERATION_NOT_FOUND")
        )) {
            fixture.nextReadError = error
            reader.readRemoteTurnReceipt(pending)
            assertTrue(pending.receiptReadUnconfirmed)
            assertTrue(pending.isUnsettled)
            assertFalse(pending.canReselectMissing)
        }
        fixture.nextReadError = apiError(404, "OPERATION_NOT_FOUND")
        reader.readRemoteTurnReceipt(pending)
        assertEquals(RemoteTurnReceiptCheck.NOT_FOUND, pending.receiptCheck)
        assertTrue(pending.canReselectMissing)
        assertEquals(RemoteTurnBlock.READ_ONLY, reader.remoteTurnReselectionBlock(pending))
        reader.reselectRemoteTurn(pending)
        assertSame(pending, reader.panels.remoteTurnConfirmation)
        fixture.onlyPost("edit")

        fixture.update(writable)
        reader.reselectRemoteTurn(pending)
        val fresh = fixture.select(RemoteTurnAction.EDIT, reader)
        assertNotSame(pending, fresh)
        assertEquals("Updated message", fresh.draft.value)
        assertNull(fresh.request)
        fixture.onlyPost("edit")
        fixture.nextPostError = null
        reader.confirmRemoteTurn(fresh, fresh.draft.value)
        assertEquals(2, fixture.posts.size)
        assertNotEquals(id, fresh.request?.operationId)
        assertEquals(List(5) { "/api/operations/$id" }, fixture.gets)
    }

    @Test fun whilePostIsOutstandingTheReopenedReceiptCannotQueryOrReleaseIt() {
        val fixture = Fixture().apply { holdPostReply = true; failNextPost = true }
        val pending = fixture.select(RemoteTurnAction.DELETE)
        fixture.confirm(pending)
        val id = fixture.onlyPost("delete").getString("operationId")
        val reader = fixture.remountAfterLeave()
        fixture.nextReadError = apiError(404, "OPERATION_NOT_FOUND")
        reader.openRemoteTurnReceipt(pending)
        assertFalse(reader.canReadRemoteTurn(pending))
        reader.readRemoteTurnReceipt(pending)
        reader.reselectRemoteTurn(pending)
        assertTrue(fixture.gets.isEmpty())

        requireNotNull(fixture.deliverPostReply).invoke()
        reader.readRemoteTurnReceipt(pending)
        assertEquals(RemoteTurnReceiptCheck.MAY_STILL_ARRIVE, pending.receiptCheck)
        assertTrue(pending.isUnsettled)
        assertFalse(reader.canConfirm(pending))
        reader.reselectRemoteTurn(pending)
        assertSame(pending, reader.panels.remoteTurnConfirmation)
        fixture.onlyPost("delete")
        assertEquals(listOf("/api/operations/$id"), fixture.gets)
    }

    @Test fun postTimeoutAcceptedEnvelopesAndExpiredAbsenceKeepTheOriginalScope() {
        for ((beforeAdmission, acceptedWire, advance, check) in listOf(
            MissingCase(true, null, 86_400_000L, RemoteTurnReceiptCheck.RETENTION_EXPIRED),
            MissingCase(true, "accepted", 0L, RemoteTurnReceiptCheck.EARLIER_ADMISSION),
            MissingCase(true, "uncertain", 0L, RemoteTurnReceiptCheck.EARLIER_ADMISSION),
            MissingCase(false, "completed", 0L, RemoteTurnReceiptCheck.EARLIER_ADMISSION)
        )) {
            val fixture = Fixture().apply {
                if (beforeAdmission) nextPostError = apiError(503, "SESSION_WRITES_HELD")
            }
            val pending = fixture.select(RemoteTurnAction.DELETE)
            fixture.confirm(pending)
            val id = fixture.onlyPost("delete").getString("operationId")
            val reader = fixture.remountAfterLeave()
            reader.openRemoteTurnReceipt(pending)
            if (acceptedWire != null) {
                if (acceptedWire != "completed") fixture.readOuterState = acceptedWire
                reader.readRemoteTurnReceipt(pending)
            }
            fixture.now += advance
            fixture.nextReadError = apiError(404, "OPERATION_NOT_FOUND")
            reader.readRemoteTurnReceipt(pending)
            assertEquals(check, pending.receiptCheck)
            if (acceptedWire == "completed") assertEquals(RemoteTurnStatus.QUEUED, pending.receipt?.status)
            assertTrue(pending.isUnsettled)
            assertFalse(reader.canConfirm(pending))
            reader.reselectRemoteTurn(pending)
            assertSame(pending, reader.panels.remoteTurnConfirmation)
            assertEquals(listOf(pending), reader.pendingRemoteTurns())
            fixture.onlyPost("delete")
            assertTrue(fixture.gets.all { it == "/api/operations/$id" })
        }
    }

    @Test fun anAmbiguousPostOnlyAllowsChecksAndNeverMakesASecondRequest() {
        val fixture = Fixture().apply { failNextPost = true }
        val pending = fixture.select(RemoteTurnAction.DELETE)
        fixture.confirm(pending)
        val id = fixture.onlyPost("delete").getString("operationId")
        fixture.nextPostError = apiError(403, "FORBIDDEN")
        fixture.confirm(pending)
        assertEquals(RemoteTurnStatus.UNKNOWN, pending.receipt?.status)
        assertEquals(listOf(id), fixture.posts.map { it.second.getString("operationId") })
        val reader = fixture.remountAfterLeave()
        reader.openRemoteTurnReceipt(pending)
        fixture.nextReadError = apiError(404, "OPERATION_NOT_FOUND")
        reader.readRemoteTurnReceipt(pending)
        assertEquals(RemoteTurnReceiptCheck.MAY_STILL_ARRIVE, pending.receiptCheck)
        assertTrue(pending.isUnsettled)
        assertEquals(listOf("/api/operations/$id"), fixture.gets)
    }

    @Test fun releasedRerunOnlyPostsAfterANewExplicitConfirmation() {
        val fixture = Fixture().apply { nextPostError = apiError(503, "SESSION_WRITES_HELD") }
        fixture.update(fixture.state.copy(mapData = history(record(role = "assistant", actions = arrayOf("rerun")))))
        fixture.controller.selectRemoteTurnAction(fixture.state.mapData.turns.single(), RemoteTurnAction.RERUN)
        val pending = requireNotNull(fixture.controller.panels.remoteTurnConfirmation)
        val past = fixture.onlyPost("rerun").getString("operationId")
        val reader = fixture.remountAfterLeave()
        reader.openRemoteTurnReceipt(pending)
        fixture.nextReadError = apiError(404, "OPERATION_NOT_FOUND")
        reader.readRemoteTurnReceipt(pending)
        reader.reselectRemoteTurn(pending)
        val fresh = fixture.select(RemoteTurnAction.RERUN, reader)
        assertTrue(fresh.requiresRerunConfirmation)
        assertNull(fresh.request)
        fixture.onlyPost("rerun")
        fixture.nextPostError = null
        reader.confirmRemoteTurn(fresh, null)
        assertEquals(2, fixture.posts.size)
        assertNotEquals(past, fresh.request?.operationId)
    }

    @Test fun aFailedPreflightDoesNotSpendThePostAndOnlyAFreshAuthoritativeLookupReleasesIt() {
        val fixture = Fixture().apply {
            beforePostError = assertThrows(PocketHttp.RequestNotForwarded::class.java) {
                PocketHttpExchange.beforeRequest("POST", PocketHttp.RequestStage.PROBE, java.util.concurrent.Callable<JSONObject> {
                    throw java.net.SocketTimeoutException("Read timed out")
                })
            }
        }
        val old = fixture.select(RemoteTurnAction.DELETE)
        fixture.confirm(old)
        val operationId = requireNotNull(old.request).operationId
        assertTrue(fixture.posts.isEmpty())
        assertEquals(RemoteTurnAdmission.NOT_FORWARDED, old.receipt?.admission)
        assertTrue(fixture.controller.canConfirm(old))
        val writable = fixture.state
        fixture.update(writable.copy(activeSession = session(writable = false)))
        val reader = fixture.remountAfterLeave()
        reader.openRemoteTurnReceipt(old)
        assertFalse(reader.canConfirm(old))
        val probeMissing = assertThrows(PocketHttp.ApiError::class.java) {
            PocketHttpExchange.beforeRequest("GET", PocketHttp.RequestStage.PROBE, java.util.concurrent.Callable<JSONObject> {
                throw apiError(404, "OPERATION_NOT_FOUND")
            })
        }
        for (readFailure in listOf(probeMissing, apiError(503, "OPERATION_NOT_FOUND"),
            PocketHttp.ApiError(404, JSONObject().put("code", "OPERATION_NOT_FOUND"), true, "lan"))) {
            fixture.nextReadError = readFailure
            reader.readRemoteTurnReceipt(old)
            assertTrue(old.receiptReadUnconfirmed)
            assertFalse(old.canReselectMissing)
        }
        fixture.nextReadError = apiError(404, "OPERATION_NOT_FOUND")
        reader.readRemoteTurnReceipt(old)
        assertTrue(old.canReselectMissing)
        assertEquals(RemoteTurnBlock.READ_ONLY, reader.remoteTurnReselectionBlock(old))
        assertEquals(List(4) { "/api/operations/$operationId" }, fixture.gets)
        assertTrue(fixture.posts.isEmpty())

        fixture.update(writable)
        reader.reselectRemoteTurn(old)
        val fresh = fixture.select(RemoteTurnAction.DELETE, reader)
        assertNull(fresh.request)
        assertTrue(fixture.posts.isEmpty())
        fixture.beforePostError = null
        reader.confirmRemoteTurn(fresh, null)
        assertNotEquals(operationId, fixture.onlyPost("delete").getString("operationId"))
    }

    @Test fun revokedConfirmationStaysInvalidInTheTransportAfterItsHostFactsRecover() {
        val revocations: List<Pair<RemoteTurnBlock, (AgentPocketUiState) -> AgentPocketUiState>> = listOf(
            RemoteTurnBlock.READ_ONLY to { it.copy(activeSession = session(writable = false)) },
            RemoteTurnBlock.OFFLINE to { it.copy(connMeta = PocketModels.ConnectionMeta().apply { online = false }) },
            RemoteTurnBlock.WITHDRAWN to { it.copy(mapData = history(record(actions = arrayOf("edit")))) }
        )
        for ((reason, change) in revocations) {
            val fixture = Fixture()
            val initial = fixture.state.copy(chatOpenNonce = 5L)
            fixture.update(initial)
            val original = fixture.select(RemoteTurnAction.DELETE)
            fixture.beforeTransport = {
                fixture.update(change(initial))
                fixture.update(initial)
            }
            fixture.confirm(original)
            val command = requireNotNull(fixture.submittedCommand)
            assertSame(original.authorization, command.authorization)
            assertEquals(5L, command.authorization?.chatOpenNonce)
            assertEquals(reason, original.revoked)
            assertEquals(RemoteTurnReceipt.notSent, original.receipt)
            assertFalse(java.util.concurrent.CompletableFuture.supplyAsync {
                canSubmitRemoteTurn(initial, fixture.remotePolicy, command, fixture.registry)
            }.get(3, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(fixture.posts.isEmpty())
        }
    }

    @Test fun reenteringTheSameThreadInvalidatesACommandFromThePreviousVisitWithoutAComposeUpdate() {
        val fixture = Fixture()
        val initial = fixture.state.copy(chatOpenNonce = 14L)
        fixture.update(initial)
        val old = fixture.select(RemoteTurnAction.DELETE)
        fixture.beforeTransport = {
            fixture.update(initial.copy(chatOpenNonce = 15L), observe = false)
        }
        fixture.confirm(old)
        assertEquals(RemoteTurnReceipt.notSent, old.receipt)
        assertEquals(RemoteTurnBlock.EXPIRED, old.authorization.revokedReason)
        assertTrue(fixture.posts.isEmpty())

        val request = requireNotNull(old.request)
        // A local guard denial can still be checked, even after the previous visit ended.
        val reopened = fixture.remountAfterLeave()
        reopened.openRemoteTurnReceipt(old)
        fixture.nextReadError = apiError(404, "OPERATION_NOT_FOUND")
        assertTrue(reopened.canReadRemoteTurn(old))
        reopened.readRemoteTurnReceipt(old)
        assertEquals(RemoteTurnReceiptCheck.NOT_FOUND, old.receiptCheck)
        assertEquals(listOf("/api/operations/${request.operationId}"), fixture.gets)
        assertTrue(fixture.posts.isEmpty())

        reopened.reselectRemoteTurn(old)
        val new = fixture.select(RemoteTurnAction.DELETE, reopened)
        assertNull(new.request)
        reopened.confirmRemoteTurn(new, null)
        assertEquals(15L, fixture.submittedCommand?.authorization?.chatOpenNonce)
        assertNotEquals(request.operationId, fixture.onlyPost("delete").getString("operationId"))
    }

    @Test fun selectionExpiresBeforeEitherDialogCanDispatchAfterAnUnobservedPublicationPulse() {
        for (action in MUTATIONS) {
            val fixture = Fixture()
            val original = fixture.select(action)
            fixture.pulse { state ->
                if (action == RemoteTurnAction.DELETE) state.copy(activeSession = session(writable = false))
                else state.copy(mapData = history(record(actions = arrayOf("delete"))))
            }
            fixture.confirm(original)
            assertNull(original.request)
            assertNull(fixture.submittedCommand)
            assertTrue(fixture.posts.isEmpty())

            fixture.controller.reselectRemoteTurn(original)
            val fresh = fixture.select(action)
            assertNotSame(original, fresh)
            fixture.confirm(fresh)
            fixture.onlyPost(action.testWireName())
        }
    }

    @Test fun originalNumberRetryCannotRestoreTheProofCapturedByTheFirstDialog() {
        val fixture = Fixture().apply { nextPostError = apiError(503, "SESSION_WRITES_HELD") }
        val original = fixture.select(RemoteTurnAction.EDIT)
        fixture.confirm(original)
        val id = fixture.onlyPost("edit").getString("operationId")
        assertTrue(fixture.controller.canConfirm(original))
        fixture.pulse { it.copy(activeSession = session().apply { capabilities.remove("send") }) }

        fixture.nextPostError = null
        fixture.confirm(original)
        fixture.onlyPost("edit")
        assertEquals(RemoteTurnBlock.WITHDRAWN, original.authorization.revokedReason)
        fixture.nextReadError = apiError(404, "OPERATION_NOT_FOUND")
        fixture.controller.readRemoteTurnReceipt(original)
        assertEquals(listOf("/api/operations/$id"), fixture.gets)
        assertTrue(original.canReselectMissing)
        fixture.controller.reselectRemoteTurn(original)
        val next = fixture.select(RemoteTurnAction.EDIT)
        assertNull(next.request)
        fixture.confirm(next)
        assertEquals(2, fixture.posts.size)
        assertNotEquals(id, fixture.posts.last().second.getString("operationId"))
    }

    @Test fun immediateRerunAlsoCarriesThePublishedSourceProofAcrossDispatch() {
        val fixture = Fixture()
        fixture.update(fixture.state.copy(mapData = history(record(role = "assistant", actions = arrayOf("rerun")))))
        fixture.beforeTransport = {
            fixture.pulse { it.copy(mapData = history(record(role = "assistant", text = "Replacement", actions = arrayOf("rerun")))) }
        }
        fixture.controller.selectRemoteTurnAction(fixture.state.mapData.turns.single(), RemoteTurnAction.RERUN)
        val pending = requireNotNull(fixture.controller.panels.remoteTurnConfirmation)
        assertSame(pending.authorization, fixture.submittedCommand?.authorization)
        assertEquals(RemoteTurnBlock.CHANGED, pending.authorization.revokedReason)
        assertEquals(RemoteTurnReceipt.notSent, pending.receipt)
        assertTrue(fixture.posts.isEmpty())
    }

    private data class MissingCase(
        val beforeAdmission: Boolean,
        val acceptedWire: String?,
        val advance: Long,
        val expected: RemoteTurnReceiptCheck
    )

    private class Fixture {
        private val published = PocketUiStatePublisher(AgentPocketUiState(activeSession = session(), mapData = history(record())))
        val state get() = published.value
        private var projection = state.chatProjection()
        private val store = SessionTurnOperationStore()
        private val storeKey = SessionTurnOperationStore.Key("host", "token", SESSION_ID, "account")
        private var operations = store.open(storeKey)
        val posts = mutableListOf<Pair<String, JSONObject>>()
        val gets = mutableListOf<String>()
        var beforePostError: Exception? = null
        var failNextPost = false
        var failNextRead = false
        var nextReadError: PocketHttp.ApiError? = null
        var readOuterState: String? = null
        var now = 200L
        var postState = "queued"
        var nextPostError: PocketHttp.ApiError? = null
        var beforeTransport: () -> Unit = {}
        var submittedCommand: RemoteTurnRequest? = null
        var holdPostReply = false
        var deliverPostReply: (() -> Unit)? = null
        var holdReadReply = false
        var deliverReadReply: (() -> Unit)? = null
        var readRejectionCode: String? = null
        var replyState = "queued"
        private val client = FakeRemoteTurnHttpClient { method, path, body ->
            if (method == "POST") {
                beforePostError?.let { throw it }
                val submitted = requireNotNull(body)
                posts.add(path to submitted)
                if (failNextPost) {
                    failNextPost = false
                    throw IOException("Fixture connection reset")
                }
                nextPostError?.let { throw it }
                JSONObject(submitted.toString()).put("state", postState)
            } else {
                assertEquals("GET", method)
                assertNull(body)
                gets.add(path)
                if (failNextRead) {
                    failNextRead = false
                    throw IOException("Fixture read interrupted")
                }
                nextReadError?.let { throw it }
                val id = path.substringAfterLast('/')
                readOuterState?.let { return@FakeRemoteTurnHttpClient JSONObject().put("operationId", id).put("receiptState", it) }
                readRejectionCode?.let {
                    return@FakeRemoteTurnHttpClient JSONObject().put("operationId", id)
                        .put("receiptState", "rejected").put("error", it).put("httpStatus", 409)
                }
                val submitted = posts.last { it.second.getString("operationId") == id }.second
                JSONObject().put("operationId", submitted.getString("operationId")).put("receiptState", "completed")
                    .put("result", JSONObject(submitted.toString()).put("state", replyState))
            }
        }
        private val extPolicy = FakeRemoteTurnPolicy(
            onSubmit = { req, done ->
                beforeTransport()
                val receipt = client.submit(req)
                if (holdPostReply) deliverPostReply = { done(receipt) } else done(receipt)
            },
            onReadReceipt = { req, done ->
                val receipt = client.readReceipt(req)
                if (holdReadReply) deliverReadReply = { done(receipt) } else done(receipt)
            },
        )
        lateinit var registry: ChatPlatformRegistry
        val remotePolicy: RemoteTurnPolicy = object : RemoteTurnPolicy {
            private val adapter by lazy { ExtensionRemoteTurnPolicyAdapter(extPolicy, registry) }
            override val requiresLiveWriteTracking: Boolean get() = adapter.requiresLiveWriteTracking
            override val requiresSendCapability: Boolean get() = adapter.requiresSendCapability
            override val canReadReceipt: Boolean get() = adapter.canReadReceipt
            override fun target(node: PocketModels.TurnNode): RemoteTurnTarget? = adapter.target(node)
            override fun matches(target: RemoteTurnTarget, history: PocketModels.ConversationMapData): Boolean =
                adapter.matches(target, history)
            override fun matches(
                target: RemoteTurnTarget,
                history: PocketModels.ConversationMapData,
                action: RemoteTurnAction,
            ): Boolean = adapter.matches(target, history, action)
            override fun sameWriteIdentity(previous: RemoteTurnTarget, current: RemoteTurnTarget): Boolean =
                adapter.sameWriteIdentity(previous, current)
            override fun findUniqueRowIndex(target: RemoteTurnTarget, history: PocketModels.ConversationMapData): Int =
                adapter.findUniqueRowIndex(target, history)
            override fun sameOperationTarget(previous: RemoteTurnTarget, current: RemoteTurnTarget): Boolean =
                adapter.sameOperationTarget(previous, current)
            override fun sameReceiptSource(
                previous: RemoteTurnTarget,
                current: RemoteTurnTarget,
                sameMessageId: Boolean,
            ): Boolean = adapter.sameReceiptSource(previous, current, sameMessageId)
            override fun submit(
                inspect: ChatInspectActions,
                request: RemoteTurnRequest,
                finished: (RemoteTurnReceipt) -> Unit,
            ) {
                submittedCommand = request
                val allowed = { canSubmitRemoteTurn(request.authorization?.publisher?.value, this, request, registry) }
                if (!allowed()) {
                    finished(RemoteTurnReceipt.notSent)
                    return
                }
                val wrapped = request.target as ExtensionRemoteTurnTargetWrapper
                val extReq = com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnRequest(
                    sessionId = request.sessionId,
                    operationId = request.operationId,
                    action = when (request.action) {
                        RemoteTurnAction.RERUN -> com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnAction.RERUN
                        RemoteTurnAction.EDIT -> com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnAction.EDIT
                        RemoteTurnAction.DELETE -> com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnAction.DELETE
                    },
                    target = wrapped.delegate,
                    text = request.text,
                    canWrite = allowed,
                )
                extPolicy.submit(extReq) { extReceipt ->
                    finished(
                        RemoteTurnReceipt(
                            status = when (extReceipt.status) {
                                com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnStatus.ACCEPTED -> RemoteTurnStatus.ACCEPTED
                                com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnStatus.QUEUED -> RemoteTurnStatus.QUEUED
                                com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnStatus.APPLIED -> RemoteTurnStatus.APPLIED
                                com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnStatus.COMPLETED -> RemoteTurnStatus.COMPLETED
                                com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnStatus.FAILED -> RemoteTurnStatus.FAILED
                                com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnStatus.UNKNOWN -> RemoteTurnStatus.UNKNOWN
                                com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnStatus.BLOCKED -> RemoteTurnStatus.BLOCKED
                                com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnStatus.MISSING -> RemoteTurnStatus.MISSING
                            },
                            retrySameRequest = extReceipt.retrySameRequest,
                            failureLabel = extReceipt.failureLabelRes,
                            admission = when (extReceipt.admission) {
                                com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnAdmission.UNCONFIRMED -> RemoteTurnAdmission.UNCONFIRMED
                                com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnAdmission.NOT_FORWARDED -> RemoteTurnAdmission.NOT_FORWARDED
                                com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnAdmission.REGISTERED -> RemoteTurnAdmission.REGISTERED
                            },
                        )
                    )
                }
            }
            override fun readReceipt(
                inspect: ChatInspectActions,
                request: RemoteTurnRequest,
                finished: (RemoteTurnReceipt) -> Unit,
            ) = adapter.readReceipt(inspect, request, finished)
        }
        init {
            registry = ChatPlatformRegistry(
                mapOf("aistudio" to ChatPlatformPolicy(opensRemoteModelControls = true, remoteTurns = remotePolicy))
            )
        }
        private val actions = ChatPortActions.fromDispatch { true }
        val controller = remount()

        fun remount(): ChatScreenController {
            val orchestrator = ChatPortOrchestrator(SESSION_ID, resources, ChatContinuity(), projection, actions)
            return ChatScreenController(projection, orchestrator, "", {}, search(), registry = registry,
                readCurrentState = { projection }, panels = ChatPanelState(operations.native), receiptClock = { now })
        }

        fun remountAfterLeave(): ChatScreenController {
            store.leave(storeKey, operations)
            operations = store.open(storeKey)
            return remount()
        }

        fun update(next: AgentPocketUiState, observe: Boolean = true) {
            published.value = next
            projection = state.chatProjection()
            if (observe) controller.observeRemoteTurnConfirmation()
        }

        fun pulse(change: (AgentPocketUiState) -> AgentPocketUiState) {
            val before = state
            published.value = change(before)
            published.value = before
        }

        fun select(action: RemoteTurnAction, owner: ChatScreenController = controller): RemoteTurnConfirmation {
            owner.selectRemoteTurnAction(state.mapData.turns.last(), action)
            return requireNotNull(owner.panels.remoteTurnConfirmation).also {
                assertTrue(owner.canConfirm(it))
            }
        }

        fun confirm(confirmation: RemoteTurnConfirmation) {
            controller.confirmRemoteTurn(confirmation, "Updated message")
        }

        fun onlyPost(action: String): JSONObject {
            val (path, body) = posts.single()
            assertEquals("/api/agents/sessions/aistudio%3Aguard/turn-action", path)
            assertEquals(action, body.getString("action"))
            assertEquals(NATIVE_INDEX, body.getInt("turnIndex"))
            assertTrue(body.getString("operationId").startsWith("op-"))
            return body
        }
    }

    private companion object {
        const val SESSION_ID = "aistudio:guard"
        const val NATIVE_INDEX = 7
        val MUTATIONS = listOf(RemoteTurnAction.EDIT, RemoteTurnAction.DELETE)

        fun apiError(status: Int, code: String, hop: String = "") = PocketHttp.ApiError(status,
            JSONObject().put("ok", false).put("error", code).put("hop", hop))

        fun session(writable: Boolean = true, id: String = SESSION_ID) = PocketModels.SessionItem().apply {
            this.id = id
            agent = "aistudio"
            status = "idle"
            this.writable = writable
            capabilities.addAll(listOf("read", "observe"))
            if (writable) capabilities.add("send")
        }

        fun record(
            id: String = "studio-same-index-id",
            index: Int? = NATIVE_INDEX,
            text: String = "Original message",
            actions: Array<String> = arrayOf("edit", "delete"),
            approval: String? = null,
            role: String = "user"
        ): JSONObject = JSONObject().put("id", id).put("role", role).put("text", text)
            .put("status", "final").put("meta", JSONObject().put("turnIndex", index)
                .put("actions", org.json.JSONArray(actions.toList())).put("approval", approval))

        fun history(vararg rows: JSONObject, sessionId: String = SESSION_ID) =
            PocketModels.buildMapFromMessages(sessionId, rows.toList())

        fun search() = InChatSearchController(
            open = false, query = "", localMatches = emptyList(), activeMatchIndex = -1,
            loadedMessageIds = emptySet(), locatingMessageId = null,
            onOpen = {}, onQueryChange = {}, onPrev = {}, onNext = {}, onSearchOlderNow = {},
            onSelectRemoteMatch = {}, onClose = {}
        )

        val resources = object : ChatResources {
            override fun initialMode(canSteer: Boolean) = WorkbenchModels.SendActionKind.QUEUE
            override fun camera() = ""
            override fun saveCamera(value: String) = Unit
            override fun thumbnail(url: String) = null
            override fun attachment(url: String): java.io.File = error("No attachment in fixture")
            override fun children() = emptyList<PocketModels.SessionItem>()
            override fun childDetail(id: String): SubagentInspectorModels.SubagentDetailView = error("No child in fixture")
        }
    }
}
