package com.lumi.agentpocket

import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.BiConsumer
import java.util.function.BooleanSupplier
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PocketHttpWriteRoutingTest {
    @Test fun malformedPairedProbeFallsThroughAndOnlySecondRouteReceivesTheBody() {
        Wire().use { malformed ->
            Wire().use { healthy ->
                malformed.probeBody = "{bad JSON"
                val receipt = route(listOf(malformed.endpoint, healthy.endpoint)) { ep ->
                    pairedPost(ep, request)
                }
                assertEquals("queued", receipt.getString("state"))
                assertEquals(listOf("GET ${MobileWireRoutes.TRANSPORT_CAPABILITIES}"), malformed.events.toList())
                assertEquals(listOf("GET ${MobileWireRoutes.TRANSPORT_CAPABILITIES}", "POST $target"), healthy.events.toList())
                assertEquals(listOf(request.toString()), healthy.bodies.toList())
            }
        }
    }

    @Test fun allPrewriteFailuresRetainStagesOriginalErrorsAndRouteHistory() {
        val routes = listOf(endpoint("one"), endpoint("two"), endpoint("three"))
        val probeTimeout = SocketTimeoutException("Read timed out")
        val badPreparation = IOException("Could not prepare the request")
        val dns = UnknownHostException("third.test")
        val visited = mutableListOf<String>()
        val failure = assertThrows(PocketHttp.RequestNotForwarded::class.java) {
            route(routes) { ep ->
                visited.add(ep.baseUrl)
                when (ep) {
                    routes[0] -> staged(PocketHttp.RequestStage.PROBE) {
                        PocketHttp.probeMobile(ep, "lan", gatewayId, { path ->
                            assertEquals(MobileWireRoutes.TRANSPORT_CAPABILITIES, path)
                            object : LocalConnection() {
                                override fun getResponseCode(): Int = throw probeTimeout
                            }
                        }, { fail("The probe never finished") })
                        JSONObject()
                    }
                    routes[1] -> staged(PocketHttp.RequestStage.PREPARE) { throw badPreparation }
                    else -> {
                        val connection = object : LocalConnection() {
                            override fun connect() = throw dns
                            override fun getOutputStream(): ByteArrayOutputStream = error("The body must not start")
                        }
                        PocketHttpExchange.writeRequestBody("POST", connection, requestBytes, { true })
                        error("The connection never opened")
                    }
                }
            }
        }
        assertEquals(routes.map { it.baseUrl }, visited)
        assertTrue(PocketHttp.wasNotForwarded(failure))
        assertEquals(PocketHttp.RequestStage.CONNECT, failure.stage)
        assertSame(dns, failure.cause)
        assertEquals("lan:TIMEOUT -> lan:IO -> lan:DNS", failure.routeSummary)
        val earlier = failure.suppressed.map { it as PocketHttp.RequestNotForwarded }
        assertEquals(listOf(PocketHttp.RequestStage.PROBE, PocketHttp.RequestStage.PREPARE), earlier.map { it.stage })
        assertEquals(listOf(probeTimeout, badPreparation), earlier.map { it.cause })

        val noEndpoint = assertThrows(PocketHttp.RequestNotForwarded::class.java) {
            route(emptyList()) { error("There is no route") }
        }
        assertEquals(PocketHttp.RequestStage.NO_ENDPOINT, noEndpoint.stage)
        assertTrue(PocketHttp.wasNotForwarded(noEndpoint))
    }

    @Test fun afterTheBodyStartsResponseLossNeverSendsTheOperationToAnotherRoute() {
        Wire().use { broken ->
            Wire().use { unused ->
                broken.actionBody = "{lost response"
                val first = endpoint("dead")
                val probes = mutableListOf<String>()
                val receiptReads = mutableListOf<String>()
                val failure = assertThrows(PocketHttp.ApiError::class.java) {
                    route(listOf(first, broken.endpoint, unused.endpoint), receipt = { ep, error ->
                        assertSame(broken.endpoint, ep)
                        PocketHttpExchange.attachReceipt(request, error) { path ->
                            receiptReads.add(path)
                            JSONObject().put("operationId", operationId).put("receiptState", "accepted")
                        }
                    }) { ep ->
                        probes.add(ep.baseUrl)
                        if (ep === first) staged(PocketHttp.RequestStage.PROBE) { throw UnknownHostException("dead.test") }
                        else pairedPost(ep, request)
                    }
                }
                assertEquals("DELIVERY_UNCERTAIN", failure.code)
                assertFalse(PocketHttp.wasNotForwarded(failure))
                assertNull(PocketHttp.beforeRequestStage(failure))
                assertEquals(listOf(first.baseUrl, broken.endpoint.baseUrl), probes)
                assertEquals(listOf(request.toString()), broken.bodies.toList())
                assertTrue(unused.events.isEmpty())
                assertEquals(listOf("/api/operations/$operationId"), receiptReads)
                assertEquals(operationId, failure.detail.getJSONObject("operationReceipt").getString("operationId"))
                assertEquals(PocketHttp.RequestStage.PROBE, (failure.suppressed.single() as PocketHttp.RequestNotForwarded).stage)
            }
        }
    }

    @Test fun probeAuthenticationAndIdentityRejectionStopWithoutTryingASecondRoute() {
        for ((status, code) in listOf(401 to "PAIR_REQUIRED", 403 to "FORBIDDEN", 200 to "TRANSPORT_IDENTITY_MISMATCH")) {
            Wire().use { denied ->
                Wire().use { unused ->
                    if (status == 200) denied.probeId = "another-gateway"
                    else {
                        denied.probeStatus = status
                        denied.probeBody = JSONObject().put("code", code).put("message", "Denied here").toString()
                    }
                    val error = assertThrows(PocketHttp.ApiError::class.java) {
                        route(listOf(denied.endpoint, unused.endpoint)) { pairedPost(it, request) }
                    }
                    assertEquals(if (status == 200) 403 else status, error.status)
                    assertEquals(code, error.code)
                    assertEquals(PocketHttp.RequestStage.PROBE, PocketHttp.beforeRequestStage(error))
                    assertTrue(PocketHttp.wasPreRequestRejected(error))
                    if (status != 200) assertEquals("Denied here", error.detail.getString("message"))
                    assertEquals(listOf("GET ${MobileWireRoutes.TRANSPORT_CAPABILITIES}"), denied.events.toList())
                    assertTrue(unused.events.isEmpty())
                }
            }
        }
    }

    @Test fun actualTargetForbiddenRemainsABusinessResponseAfterAKnownSafeFailure() {
        Wire().use { forbidden ->
            Wire().use { unused ->
                forbidden.actionStatus = 403
                forbidden.actionBody = """{"code":"FORBIDDEN","message":"Write permission denied"}"""
                val first = endpoint("preparation")
                val error = assertThrows(PocketHttp.ApiError::class.java) {
                    route(listOf(first, forbidden.endpoint, unused.endpoint)) { ep ->
                        if (ep === first) staged(PocketHttp.RequestStage.PREPARE) { throw IOException("No write") }
                        else pairedPost(ep, request)
                    }
                }
                assertEquals("FORBIDDEN", error.code)
                assertEquals("Write permission denied", error.detail.getString("message"))
                assertNull(PocketHttp.beforeRequestStage(error))
                assertFalse(PocketHttp.wasPreRequestRejected(error))
                assertFalse(PocketHttp.wasNotForwarded(error))
                assertTrue(PocketHttp.wasDefinitelyRejected(error))
                assertEquals(1, error.suppressed.size)
                assertEquals(listOf(request.toString()), forbidden.bodies.toList())
                assertTrue(unused.events.isEmpty())
            }
        }
    }

    @Test fun verifiedIngressNonForwardingCanFallThroughButAnUnverifiedClaimCannot() {
        for (verified in listOf(true, false)) {
            Wire().use { primary ->
                Wire().use { secondary ->
                    primary.actionStatus = 503
                    primary.actionBody = """{"code":"RELAY_BUSY","hop":"relay_connector","delivery":"not_forwarded"}"""
                    if (verified) primary.actionHeaders = mapOf("X-Pocket-Hop" to "relay_connector", "X-Pocket-Error-Code" to "RELAY_BUSY")
                    val attempts = listOf(primary.endpoint, secondary.endpoint)
                    if (verified) assertEquals("queued", route(attempts) { pairedPost(it, request) }.getString("state"))
                    else assertThrows(PocketHttp.ApiError::class.java) { route(attempts, receipt = { _, _ -> }) { pairedPost(it, request) } }
                    assertEquals(listOf(request.toString()), primary.bodies.toList())
                    assertEquals(if (verified) listOf(request.toString()) else emptyList(), secondary.bodies.toList())
                }
            }
        }
    }

    @Test fun authorizationCanWithdrawBeforeFallbackOrBeforeTheConnectedBody() {
        val first = endpoint("one")
        val second = endpoint("two")
        var writable = true
        val error = assertThrows(PocketHttp.WriteNotAuthorized::class.java) {
            route(listOf(first, second), canWrite = { writable }) { ep ->
                assertSame(first, ep)
                writable = false
                staged(PocketHttp.RequestStage.PROBE) { throw SocketTimeoutException("Probe timed out") }
            }
        }
        assertEquals(1, error.suppressed.size)

        writable = true
        val conn = object : LocalConnection() {
            override fun connect() { writable = false }
            override fun getOutputStream(): ByteArrayOutputStream = error("Authorization was revoked")
        }
        assertThrows(PocketHttp.WriteNotAuthorized::class.java) {
            PocketHttpExchange.writeRequestBody("POST", conn, requestBytes, { writable })
        }
    }

    @Test fun revocationWhileOpeningOutputStreamLeavesTheBodyEmpty() {
        var writable = true
        val body = ByteArrayOutputStream()
        val connection = object : LocalConnection() {
            override fun getOutputStream(): ByteArrayOutputStream {
                writable = false
                return body
            }
        }
        val blocked = assertThrows(PocketHttp.WriteNotAuthorized::class.java) {
            PocketHttpExchange.writeRequestBody("POST", connection, requestBytes, { writable })
        }
        assertTrue(PocketHttp.wasNotForwarded(blocked))
        assertEquals(0, body.size())
    }

    @Test fun getFallbackPreservesEarlierRouteEvidenceAnAuthoritativeLookupHasNone() {
        val first = endpoint("one")
        val second = endpoint("two")
        val missing = PocketHttp.ApiError(404, JSONObject().put("code", "OPERATION_NOT_FOUND"))
        val result = assertThrows(PocketHttp.ApiError::class.java) {
            route(listOf(first, second), method = "GET", canWrite = { error("GET uses no write permission") }) { ep ->
                if (ep === first) throw UnknownHostException("one.test")
                throw missing
            }
        }
        assertSame(missing, result)
        assertTrue(result.earlierRouteFailed)
        assertEquals(1, result.suppressed.size)
        assertNull(PocketHttp.beforeRequestStage(result))
        val direct = assertThrows(PocketHttp.ApiError::class.java) {
            route(listOf(second), method = "GET") { throw PocketHttp.ApiError(404, JSONObject().put("code", "OPERATION_NOT_FOUND")) }
        }
        assertFalse(direct.earlierRouteFailed)
        assertFalse(PocketHttp.wasNotForwarded(direct))
    }

    @Test fun aSharedProbeFailureDoesNotLeakRouteEvidenceFromReadToWrite() {
        val shared = PocketHttp.ApiError(503, JSONObject().put("code", "RELAY_BUSY").put("message", "Probe failed"))
        val first = endpoint("one")
        val second = endpoint("two")
        val readFailure = assertThrows(PocketHttp.ApiError::class.java) {
            route(listOf(first, second), method = "GET") { ep ->
                if (ep === first) throw UnknownHostException("one.test")
                PocketHttpExchange.beforeRequest("GET", PocketHttp.RequestStage.PROBE, Callable<JSONObject> { throw shared })
            }
        }
        assertTrue(readFailure.earlierRouteFailed)
        assertNull(PocketHttp.beforeRequestStage(shared))
        assertFalse(shared.earlierRouteFailed)
        val writeFailure = assertThrows(PocketHttp.ApiError::class.java) {
            route(listOf(first)) { staged(PocketHttp.RequestStage.PROBE) { throw shared } }
        }
        assertTrue(PocketHttp.wasNotForwarded(writeFailure))
        assertEquals("Probe failed", writeFailure.message)
        assertSame(shared, writeFailure.cause)
    }

    @Test fun localPairingAndTlsRejectionsKeepTheOriginalCauseAndStop() {
        val primary = endpoint("one")
        val unused = endpoint("two")
        for ((stage, cause) in listOf(
            PocketHttp.RequestStage.AUTHENTICATE to IOException("Relay pairing identity changed"),
            PocketHttp.RequestStage.CONNECT to javax.net.ssl.SSLHandshakeException("Certificate rejected")
        )) {
            val rejection = assertThrows(PocketHttp.RequestNotForwarded::class.java) {
                route(listOf(primary, unused)) { ep ->
                    assertSame(primary, ep)
                    staged(stage) { throw cause }
                }
            }
            assertSame(cause, rejection.cause)
            assertTrue(PocketHttp.wasPreRequestRejected(rejection))
            assertTrue(PocketHttp.wasNotForwarded(rejection))
        }
    }

    private fun route(
        endpoints: List<PocketHttp.Endpoint>,
        method: String = "POST",
        canWrite: () -> Boolean = { true },
        receipt: (PocketHttp.Endpoint, PocketHttp.ApiError) -> Unit = { _, _ -> fail("Unexpected receipt lookup") },
        attempt: (PocketHttp.Endpoint) -> JSONObject
    ): JSONObject = PocketHttpExchange.requestRoutes(endpoints, method, BooleanSupplier(canWrite),
        PocketHttpExchange.EndpointCall(attempt), BiConsumer(receipt))

    private fun <T> staged(stage: PocketHttp.RequestStage, action: () -> T): T =
        PocketHttpExchange.beforeRequest("POST", stage, Callable(action))

    private fun pairedPost(ep: PocketHttp.Endpoint, body: JSONObject): JSONObject {
        fun connect(path: String, method: String) = (URL(ep.baseUrl + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            instanceFollowRedirects = false
            connectTimeout = 2000
            readTimeout = 2000
        }
        val mobile = staged(PocketHttp.RequestStage.PROBE) {
            PocketHttp.probeMobile(ep, "lan", gatewayId, { path -> connect(path, "GET") }, {})
        }
        assertTrue(mobile)
        val connection = staged(PocketHttp.RequestStage.PREPARE) { connect(target, "POST") }
        try {
            PocketHttpExchange.writeRequestBody("POST", connection, body.toString().encodeToByteArray(), { true })
            return PocketHttp.readJsonResponse(connection)
        } finally { connection.disconnect() }
    }

    private open class LocalConnection : HttpURLConnection(URL("http://localhost")) {
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
    }

    private class Wire : AutoCloseable {
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val endpoint = PocketHttp.Endpoint("http://127.0.0.1:${server.address.port}", "lan")
        val events = CopyOnWriteArrayList<String>()
        val bodies = CopyOnWriteArrayList<String>()
        @Volatile var probeStatus = 200
        @Volatile var probeBody: String? = null
        @Volatile var probeId = gatewayId
        @Volatile var actionStatus = 202
        @Volatile var actionBody = """{"operationId":"op-route-proof","state":"queued"}"""
        @Volatile var actionHeaders = emptyMap<String, String>()
        init {
            server.createContext("/") { exchange ->
                val path = exchange.requestURI.rawPath
                events.add("${exchange.requestMethod} $path")
                val probe = path == MobileWireRoutes.TRANSPORT_CAPABILITIES
                val text = if (probe) {
                    exchange.responseHeaders.add("X-Pocket-Gateway-Id", probeId)
                    exchange.responseHeaders.add("X-Pocket-Transport-Version", "m-v1")
                    probeBody ?: JSONObject().put("entry", "lan").put("version", "m-v1").put("gatewayId", probeId)
                        .put("hops", JSONArray(listOf("gateway"))).toString()
                } else {
                    bodies.add(exchange.requestBody.bufferedReader().use { it.readText() })
                    actionHeaders.forEach { (key, value) -> exchange.responseHeaders.add(key, value) }
                    actionBody
                }
                val bytes = text.encodeToByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(if (probe) probeStatus else actionStatus, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
            server.start()
        }
        override fun close() = server.stop(0)
    }

    private companion object {
        const val gatewayId = "13ce7e57-76a1-41e1-96ae-56029b9c697d"
        const val operationId = "op-route-proof"
        const val target = "/m/v1/json/agents/sessions/aistudio%3Aguard/turn-action"
        val request = JSONObject().put("operationId", operationId).put("action", "delete").put("turnIndex", 7)
        val requestBytes = request.toString().encodeToByteArray()
        fun endpoint(host: String) = PocketHttp.Endpoint("http://$host.test", "lan")
    }
}
