package com.lumi.agentpocket

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectoryAndReceiptSyncTest {
    @Test
    fun directoryReadsOverlapAndAnAccountTimeoutCannotBlockDirectoryPublication() = runBlocking(Dispatchers.IO) {
        val allStarted = CountDownLatch(3)
        val directoryPublished = CompletableDeferred<Unit>()
        fun startRead() {
            allStarted.countDown()
            check(allStarted.await(3, TimeUnit.SECONDS)) { "The other directory reads did not start" }
        }

        withTimeout(5_000L) {
            withDirectoryReads(
                sessions = {
                    startRead()
                    listOf("s1")
                },
                timeline = {
                    startRead()
                    "timeline"
                },
                accounts = {
                    startRead()
                    directoryPublished.await()
                    error("account timeout")
                }
            ) { sessions, timeline, accounts ->
                assertEquals(listOf("s1"), sessions.getOrThrow())
                assertEquals("timeline", timeline)
                directoryPublished.complete(Unit)
                assertTrue(accounts.await().isFailure)
            }
        }
    }

    @Test
    fun directoryRefreshKeepsSuccessfulSourcesWhenSessionsOrTimelineFail() = runBlocking {
        for (failSessions in listOf(true, false)) {
            withDirectoryReads(
                sessions = { if (failSessions) error("sessions offline") else "sessions" },
                timeline = { if (failSessions) "timeline" else error("timeline offline") },
                accounts = { "accounts" }
            ) { sessions, timeline, accounts ->
                assertEquals(if (failSessions) null else "sessions", sessions.getOrNull())
                assertEquals(if (failSessions) "timeline" else null, timeline)
                assertEquals("accounts", accounts.await().getOrThrow())
            }
        }
    }

    @Test
    fun receiptLookupSettlesExplicitMissingImmediatelyAndConfirmsUnspecified404Once() = runBlocking {
        fun missing(code: String) = PocketHttp.ApiError(404, JSONObject().put("code", code))
        val receipt = JSONObject().put("state", "accepted")
        var calls = 0
        val explicit = SessionSendController.readOperationReceipt { calls++; throw missing("OPERATION_NOT_FOUND") }
        assertNull(explicit)
        assertEquals(1, calls)

        calls = 0
        assertNull(SessionSendController.readOperationReceipt { calls++; throw missing("") })
        assertEquals(2, calls)

        calls = 0
        assertSame(receipt, SessionSendController.readOperationReceipt {
            if (++calls == 1) throw missing("")
            receipt
        })
        assertEquals(2, calls)

        for (error in listOf(
            PocketHttp.ApiError(500, JSONObject()),
            PocketHttp.ApiError(404, JSONObject().put("retryable", true))
        )) {
            val failure = runCatching { SessionSendController.readOperationReceipt { throw error } }.exceptionOrNull()
            assertSame(error, failure)
        }
    }

    @Test
    fun aroundMessageLookupPreservesTheLoadedHistoryOnHitAndMiss() {
        val messages = mutableListOf(JSONObject().put("id", "a"), JSONObject().put("id", "b"))
        val before = messages.toList()
        assertTrue(SessionHistoryController.hasLoadedAnchor(messages, "a"))
        assertFalse(SessionHistoryController.hasLoadedAnchor(messages, "older"))
        assertFalse(SessionHistoryController.hasLoadedAnchor(messages, ""))
        assertEquals(before, messages)
    }
}
