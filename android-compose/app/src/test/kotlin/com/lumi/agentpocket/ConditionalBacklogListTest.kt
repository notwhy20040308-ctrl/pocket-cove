package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ConditionalBacklogListTest {
    @Test fun onlySuccessfullyParsedResponsesReplaceTheValidatedList() {
        val list = ConditionalBacklogList { body -> listOf(body.getString("item")) }
        val first = list.read { tag ->
            assertNull(tag)
            PocketHttp.ConditionalResult(false, "one", JSONObject().put("item", "old"))
        }
        assertTrue(runCatching {
            list.read { PocketHttp.ConditionalResult(false, "two", JSONObject()) }
        }.isFailure)
        assertSame(first, list.read { tag ->
            assertEquals("one", tag)
            PocketHttp.ConditionalResult(true, "one", null)
        })
        assertEquals(listOf("new"), list.read {
            PocketHttp.ConditionalResult(false, "", JSONObject().put("item", "new"))
        })
        list.read { tag ->
            assertNull(tag)
            PocketHttp.ConditionalResult(false, "three", JSONObject().put("item", "latest"))
        }
    }
}
