package com.lumi.agentpocket

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class AuthorizedReviewLoaderTest {
    private val gateway = "8366302a-0c55-417b-9d22-ad63266f98c1"
    private val a = "8366302a-0c55-417b-9d22-ad63266f98c2"
    private val b = "8366302a-0c55-417b-9d22-ad63266f98c3"
    private val grantCount = AtomicInteger()
    private val bodyCount = AtomicInteger()
    private val shared = AuthorizedReviewLoader()
    private val entries = ConcurrentHashMap<String,String>()
    private val cache = object : ReviewBodyCache {
        override fun read(key: String) = entries[key]
        override fun write(key: String, text: String) { entries[key] = text }
    }

    private fun response(route: String, denied: Boolean, gatewayId: String): PocketHttp.ConditionalResult {
        if (route.contains("review=meta")) grantCount.incrementAndGet()
        if (denied) throw IOException("denied")
        val version = JSONObject().put("eventId",if(route.startsWith("/a")) a else b).put("contentId","a".repeat(64))
            .put("fileId","b".repeat(64)).put("gatewayId",gatewayId)
        val reply = JSONObject().put("contentSha256",RichMediaCacheKey.sha256Hex("shared text".encodeToByteArray())).put("review",version).put("sessionId",route.take(2))
        if (route.contains("review=body")) {
            bodyCount.incrementAndGet()
            assertTrue(route.contains("contentId="+"a".repeat(64)))
            reply.put("content","shared text")
        }
        return PocketHttp.ConditionalResult(false,"",reply)
    }

    private suspend fun load(path: String, auth: String="paired", deny: Boolean=false, id: String=gateway): JSONObject =
        shared.load(path,"content",null,auth,null,{cache}) { route,_ -> response(route,deny,id) }.body!!

    @Test fun independentlyAuthorizedConcurrentSessionsTransferOneBody() = runBlocking {
        val replies = listOf("/a?", "/b?").map { part -> async(Dispatchers.IO) { load(part) } }.awaitAll()
        assertEquals(2,grantCount.get())
        assertEquals(1,bodyCount.get())
        assertEquals(listOf("/a","/b"),replies.map { it.getString("sessionId") })
        assertTrue(replies.all { it.getString("content") == "shared text" })
        assertTrue(runCatching { load("/a?",deny=true) }.isFailure)
        assertEquals(1,bodyCount.get())
        load("/a?",auth="different-token")
        load("/a?",id="8366302a-0c55-417b-9d22-ad63266f98c4")
        assertEquals(3,bodyCount.get())
    }

    @Test fun legacyGatewayReturnsItsOriginalPayloadInOneRequest() = runBlocking {
        val original = JSONObject().put("content","legacy")
        var count = 0
        val reply = shared.load("/a?","content",null,"auth",null,{cache}) { _,_ ->
            count++
            PocketHttp.ConditionalResult(false,"",original)
        }
        assertSame(original,reply.body)
        assertEquals(1,count)
    }
}
