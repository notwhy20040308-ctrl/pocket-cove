package com.lumi.agentpocket

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TurnToolTraceTest {
    @Test fun wireCompletenessAndAvailabilityAreIndependent() {
        val pending = parse("""{"availability":"recorded","complete":false,"tools":[]}""")
        assertEquals(TurnToolAvailability.Recorded, pending.availability)
        assertFalse(pending.complete)
        assertFalse(pending.confirmedEmpty)
        assertFalse(pending.cacheable)
        assertTrue(pending.retryable)
        assertEquals("The tool records are incomplete", pending.text)

        val snapshot = parse("""{"availability":"partial","complete":true,"tools":[{"id":"step","title":"Read map"}]}""")
        assertEquals(TurnToolAvailability.Partial, snapshot.availability)
        assertTrue(snapshot.complete)
        assertFalse(snapshot.confirmedEmpty)
        assertFalse(snapshot.cacheable)
        assertTrue(snapshot.retryable)
        assertEquals("Read map", snapshot.tools.single().name)

        val complete = parse("""{"availability":"recorded","complete":true,"tools":[]}""")
        assertTrue(complete.confirmedEmpty)
        assertTrue(complete.cacheable)
        assertFalse(complete.retryable)
        assertEquals("No tool calls recorded in this turn", complete.text)
    }

    @Test fun allToolAvailabilityAndCompletenessCombinationsUseTheSharedRetryRule() {
        data class Expected(
            val wire: String?,
            val availability: TurnToolAvailability,
            val legacyComplete: Boolean,
            val retriesOnOmittedFalseTrue: List<Boolean>,
            val cachesOnOmittedFalseTrue: List<Boolean>,
        )
        val retryIncomplete = listOf(true, true, false)
        val cacheRecorded = listOf(true, false, true)
        val never = listOf(false, false, false)
        val cases = listOf(
            Expected("recorded", TurnToolAvailability.Recorded, true, listOf(false, true, false), cacheRecorded),
            Expected("available", TurnToolAvailability.Recorded, true, listOf(false, true, false), cacheRecorded),
            Expected("partial", TurnToolAvailability.Partial, false, listOf(true, true, true), never),
            Expected("unavailable", TurnToolAvailability.Unavailable, false, retryIncomplete, never),
            Expected("unlinked", TurnToolAvailability.Unlinked, false, never, never),
            Expected(null, TurnToolAvailability.NoRecord, false, never, never),
            Expected("unknown", TurnToolAvailability.NoRecord, false, never, never),
        )
        for (case in cases) {
            for ((index, complete) in listOf(null, false, true).withIndex()) {
                val json = JSONObject("""{"tools":[]}""")
                case.wire?.let { json.put("availability", it) }
                complete?.let { json.put("complete", it) }
                val result = parse(json.toString())
                val description = "${case.wire} / complete=$complete"
                assertEquals(description, case.availability, result.availability)
                assertEquals(description, complete ?: case.legacyComplete, result.complete)
                assertEquals(description, case.retriesOnOmittedFalseTrue[index], result.retryable)
                assertEquals(description, case.retriesOnOmittedFalseTrue[index], TurnToolQuery(result).retryable)
                assertEquals(description, case.cachesOnOmittedFalseTrue[index], result.cacheable)
                assertEquals(description, case.cachesOnOmittedFalseTrue[index], result.confirmedEmpty)
            }
        }
    }

    @Test fun unavailableUnlinkedAndAbsentRecordsAreNeverConfirmedEmpty() {
        val cases = listOf(
            Triple("""{"availability":"unlinked","tools":[]}""", TurnToolAvailability.Unlinked, "Platform logs cannot be linked to this message"),
            Triple("""{"availability":"unavailable","complete":true,"tools":[]}""", TurnToolAvailability.Unavailable, "Tool records are unavailable"),
            Triple("""{"availability":"recorded","complete":true}""", TurnToolAvailability.NoRecord, "No tool records for this turn yet"),
            Triple("{}", TurnToolAvailability.NoRecord, "No tool records for this turn yet"),
        )
        for ((json, availability, text) in cases) {
            val result = parse(json)
            assertEquals(availability, result.availability)
            assertEquals(text, result.text)
            assertFalse(result.confirmedEmpty)
            assertFalse(result.cacheable)
            assertFalse(result.retryable)
        }
        val older = parse("""{"tools":[{"id":"step","title":"Read map"}]}""")
        assertEquals(TurnToolAvailability.Partial, older.availability)
        assertEquals("Read map", older.tools.single().name)
        assertTrue(older.retryable)
        assertFalse(older.cacheable)
    }

    @Test fun temporaryUnavailableRetriesKeepPartialToolsUntilACompleteResponse() = runBlocking {
        val unavailable = parse("""{"availability":"unavailable","complete":false,"tools":[]}""")
        val query = TurnToolQuery(unavailable)
        assertTrue(query.retryable)
        assertEquals("Tool records are unavailable", query.detail?.text)
        val partial = parse("""{"availability":"partial","complete":true,"tools":[{"id":"survey"}]}""")
        query.read { partial }
        assertEquals("Tool", query.detail?.tools?.single()?.name)

        query.read { unavailable }
        assertEquals(TurnToolAvailability.Unavailable, query.detail?.availability)
        assertEquals("Tool records are unavailable", query.detail?.text)
        assertEquals(partial.tools, query.detail?.tools)
        assertFalse(query.failed)
        assertTrue(query.retryable)

        val confirmedEmpty = parse("""{"availability":"recorded","complete":true,"tools":[]}""")
        query.read { confirmedEmpty }
        assertSame(confirmedEmpty, query.detail)
        assertFalse(query.retryable)
    }

    @Test fun retriesKeepPartialToolsOnNetworkFailureAndMismatchedResponse() = runBlocking {
        val query = TurnToolQuery(parse("""{"availability":"recorded","complete":false,"tools":[]}"""))
        assertTrue(query.retryable)
        query.read { parse("""{"availability":"partial","complete":false,"tools":[{"id":"part","title":"Survey"}]}""") }
        val partial = query.detail
        assertEquals("part", partial?.tools?.single()?.id)
        query.read { throw IOException("Test request interrupted") }
        assertSame(partial, query.detail)
        assertTrue(query.failed)
        assertTrue(query.retryable)
        for ((sid, id) in listOf("other:session" to "survey", "codex:fixture" to "other-message")) {
            query.read { parse("""{"availability":"recorded","complete":true,"tools":[]}""", sid, id) }
            assertSame(partial, query.detail)
            assertTrue(query.failed)
        }
        query.read { parse("""{"availability":"recorded","complete":true,"tools":[{"id":"full","title":"Full survey"}]}""") }
        assertEquals("full", query.detail?.tools?.single()?.id)
        assertFalse(query.failed)
        assertFalse(query.retryable)
    }

    @Test fun aLateResultCannotReplaceANewerReadAfterReentry() = runBlocking {
        val oldResult = CompletableDeferred<TurnProcessDetail>()
        val query = TurnToolQuery()
        val oldRead = launch(start = CoroutineStart.UNDISPATCHED) { query.read { oldResult.await() } }
        assertTrue(query.reading)
        val newest = parse("""{"availability":"recorded","complete":true,"tools":[]}""")
        query.read { newest }
        oldResult.complete(parse("""{"availability":"recorded","complete":false,"tools":[]}"""))
        oldRead.join()
        assertSame(newest, query.detail)
        assertFalse(query.retryable)
        assertFalse(query.reading)
    }

    private fun parse(json: String, sessionId: String = "codex:fixture", messageId: String = "survey"): TurnProcessDetail =
        turnProcessDetail("codex:fixture", "survey", JSONObject(json).put("sessionId", sessionId).put("messageId", messageId))
}
