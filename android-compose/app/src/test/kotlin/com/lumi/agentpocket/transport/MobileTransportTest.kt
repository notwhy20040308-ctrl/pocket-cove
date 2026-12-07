package com.lumi.agentpocket

import java.io.File
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MobileTransportTest {
    @Test fun androidVerifiesEverySharedSignatureIncludingOriginalTargetAndHeaders() {
        val vectors = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .map { File(it, "tests/fixtures/transport-v1-vectors.json") }.first { it.isFile }
        val manifest = JSONObject(vectors.readText())
        val routes = manifest.getJSONArray("routes")
        for (i in 0 until routes.length()) {
            val row = routes.getJSONObject(i)
            assertEquals(row.getString("target"),!row.isNull("expected"),
                MobileTransport.validTarget(row.getString("method"),row.getString("target")))
        }
        val pair = manifest.getJSONObject("pairing")
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getUrlDecoder().decode(pair.getString("publicKeySpki"))))
        val rows = manifest.getJSONArray("signatures")
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val headers = row.getJSONObject("headers")
            val input = PocketRelay.signatureInputV2(pair.getString("device"),pair.getString("node"),row.getString("method"),
                row.getString("target"),row.getString("timestamp"),row.getString("nonce"),
                headers.keys().asSequence().associateWith { headers.getString(it) },Base64.getDecoder().decode(row.getString("bodyBase64")))
            assertEquals(row.getString("preimage"),input)
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(key)
            verifier.update(input.toByteArray())
            assertTrue(verifier.verify(Base64.getUrlDecoder().decode(row.getString("signature"))))
        }
        assertEquals(1000,(1..1000).map { PocketRelay.newNonce().also { n -> assertTrue(n.matches(Regex("[\\w-]{22}"))) } }.toSet().size)
    }

    @Test fun probeRequiresExactGatewayAndCompleteChainOnSelectedEntry() {
        val id = "13ce7e57-76a1-41e1-96ae-56029b9c697d"
        for ((entry,hops) in mapOf("lan" to listOf("gateway"),"tailscale" to listOf("gateway","tailscale_edge"),
                "relay" to listOf("gateway","relay_connector","relay_edge"))) {
            val body = JSONObject().put("entry",entry).put("version","m-v1").put("gatewayId",id).put("hops",org.json.JSONArray(hops))
            assertTrue(MobileTransport.accepts(entry,id,"m-v1",id,body))
            assertFalse(MobileTransport.accepts(entry,id,"m-v1","other",body))
            assertFalse(MobileTransport.accepts(entry,id,"m-v1",id,body.put("hops",org.json.JSONArray(hops.dropLast(1)))))
        }
        assertEquals("https://test.local",MobileTransport.origin("HTTPS://TEST.local:443/"))
        assertEquals("",MobileTransport.origin("https://test.local/path"))
    }

    @Test fun concurrentRequestsShareProbeOnlyForSameOriginPairAndGateway() {
        val count = AtomicInteger()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(3)
        val cache = MobileTransport()
        try {
            val identity = listOf("paired-1","lan","http://localhost","gateway","key-hash")
            val tasks = List(3) { pool.submit<Boolean> { cache.available(identity) {
                count.incrementAndGet(); entered.countDown(); release.await(5,TimeUnit.SECONDS)
            } } }
            assertTrue(entered.await(5,TimeUnit.SECONDS)); release.countDown()
            tasks.forEach { assertTrue(it.get(5,TimeUnit.SECONDS)) }
            assertEquals(1,count.get())
            assertFalse(cache.available(identity.dropLast(1) + "other-pair") { false })
            assertTrue(cache.available(identity) { false })
        } finally { release.countDown(); pool.shutdownNow() }
    }

    @Test fun allPhysicalClassesPreserveTargetAndBinaryUploadStaysDirect() {
        assertEquals("/m/v1/json/demo?q=A%2Fb&x=1&x=2",MobileTransport.target("GET","/api/demo?q=A%2Fb&x=1&x=2"))
        assertEquals("/m/v1/stream/pending-interactions/stream",MobileTransport.target("GET","/api/pending-interactions/stream"))
        assertEquals("/m/v1/download/package/app/updates/10/apk?channel=dev",MobileTransport.target("GET","/api/app/updates/10/apk?channel=dev"))
        assertEquals("/m/v1/download/inline/agents/sessions/codex:s/media/image/full",MobileTransport.target("GET","/api/agents/sessions/codex:s/media/image/full"))
        assertEquals("/api/attachments",MobileTransport.target("POST","/api/attachments"))
        for (resource in listOf("metrics","health?readonly=1","agents/platforms","runtime/v1/capabilities",
                "ext/fridge/v1/capabilities","agents/sessions/codex%3As","agents/sessions/codex%3As/outline?limit=200",
                "agents/sessions/codex%3As/artifacts","attachments/legacy-id")) {
            val original="/api/"+resource
            assertEquals(original,MobileTransport.target("GET",original))
        }
        for (resource in listOf("relay/pair","agents/sessions/codex%3As/turns/id/edit")) {
            val original="/api/"+resource
            assertEquals(original,MobileTransport.target("POST",original))
        }
    }

    @Test fun realHttpProbeSeparatesLegacyFromDeniedAndRejectsMismatchedIdentity() {
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1",0),0)
        val id = "13ce7e57-76a1-41e1-96ae-56029b9c697d"
        val status = AtomicInteger(200)
        val chain = org.json.JSONArray(listOf("gateway","relay_connector","relay_edge"))
        var pairedHealthReads = 0
        server.createContext("/") { exchange ->
            val isHealth = exchange.requestURI.path == "/api/health"
            val response = if (isHealth) {
                pairedHealthReads++
                JSONObject().put("app","agent-pocket-gateway").put("gatewayId",id)
            } else JSONObject().put("version","m-v1").put("gatewayId",id).put("entry","relay").put("hops",chain)
            if (isHealth || status.get() != 404) exchange.responseHeaders.add("X-Pocket-Gateway-Id",id)
            exchange.responseHeaders.add("X-Pocket-Transport-Version","m-v1")
            exchange.responseHeaders.add("Content-Type","application/json")
            val bytes = response.toString().toByteArray()
            exchange.sendResponseHeaders(if (isHealth) 200 else status.get(),bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val ep = PocketHttp.Endpoint("http://127.0.0.1:"+server.address.port,"relay")
            fun probe(expected:String):Boolean = PocketHttp.probeMobile(ep,"relay",expected,{ path ->
                (java.net.URL(ep.baseUrl+path).openConnection() as java.net.HttpURLConnection).apply { instanceFollowRedirects=false }
            },{ assertEquals(id,it) })
            assertTrue(probe(id))
            assertEquals(0,pairedHealthReads)
            status.set(404)
            assertFalse(probe(id))
            assertEquals(1,pairedHealthReads)
            assertEquals("TRANSPORT_IDENTITY_MISMATCH",assertThrows(PocketHttp.ApiError::class.java) { probe("wrong") }.code)
            status.set(403)
            assertEquals(403,assertThrows(PocketHttp.ApiError::class.java) { probe(id) }.status)
        } finally { server.stop(0) }
    }

    @Test fun physicalJsonEventStreamAndRangeUseRealHttpResponseMetadata() {
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1",0),0)
        val digest = "\"" + "a".repeat(64) + "\""
        val broken = java.util.concurrent.atomic.AtomicBoolean(false)
        server.createContext("/m/v1/") { e ->
            val resource = e.requestURI.path
            val (mime,bytes) = when {
                resource.startsWith("/m/v1/stream/") -> "text/event-stream" to "id: 5\ndata: {}\n\n".toByteArray()
                resource.startsWith("/m/v1/download/") -> "image/webp" to byteArrayOf(2,3)
                else -> "application/json" to e.requestBody.readBytes()
            }
            val partial = mime == "image/webp"
            if (partial) {
                e.responseHeaders.add("Content-Range", if (broken.get()) "bytes 2-4/5" else "bytes 2-3/4")
                e.responseHeaders.add("ETag",digest)
            }
            e.responseHeaders.add("Content-Type",mime)
            e.sendResponseHeaders(if (partial) 206 else 200,bytes.size.toLong())
            e.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            fun open(method:String,path:String):java.net.HttpURLConnection =
                (java.net.URL("http://127.0.0.1:"+server.address.port+MobileTransport.target(method,path)).openConnection() as java.net.HttpURLConnection)
                    .apply { requestMethod=method }
            val write=open("POST","/api/agents/sessions/codex:s/messages")
            try {
                write.doOutput=true
                val json="""{"operationId":"same-attempt"}"""
                write.outputStream.use { it.write(json.toByteArray()) }
                assertEquals(200,MobileTransport.responseCode(write))
                assertEquals(json,write.inputStream.bufferedReader().use { it.readText() })
            } finally { write.disconnect() }
            val stream=open("GET","/api/pending-interactions/stream")
            try {
                stream.setRequestProperty("Last-Event-ID","4")
                assertEquals(200,MobileTransport.responseCode(stream))
                assertEquals("id: 5",stream.inputStream.bufferedReader().use { it.readLine() })
            } finally { stream.disconnect() }
            fun chunk():Int {
                val conn=open("GET","/api/agents/sessions/codex:s/media/image/full")
                try {
                    conn.setRequestProperty("Range","bytes=2-")
                    conn.setRequestProperty("If-Range",digest)
                    return MobileTransport.responseCode(conn,mapOf("Range" to "bytes=2-","If-Range" to digest))
                } finally { conn.disconnect() }
            }
            assertEquals(206,chunk())
            broken.set(true)
            assertThrows(java.io.IOException::class.java) { chunk() }
        } finally { server.stop(0) }
    }
}
