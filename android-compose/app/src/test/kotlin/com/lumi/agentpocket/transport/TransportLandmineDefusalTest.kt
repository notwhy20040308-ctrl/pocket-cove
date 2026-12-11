package com.lumi.agentpocket

import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.function.BiConsumer
import java.util.function.BiFunction
import java.util.function.BooleanSupplier
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TransportLandmineDefusalTest {

    // -------------------------------------------------------------------------
    // P1-8: Tailscale -> LAN auto-promotion unified via displayRouteKind
    // -------------------------------------------------------------------------

    @Test
    fun p1_8_shouldScheduleLanPromotion_triggersOnTailscaleWithRealLanAndSkipsWhenAlreadyOnRealLan() {
        val lan = "http://10.0.0.6:8899"
        val tsCgnat = "http://100.66.0.2:8899"
        val tsServe = "https://desktop.tail1234.ts.net"
        val tsCustom = "https://vpn.custom.internal"

        // Currently on Tailscale CGNAT (borrows channel="lan") with a distinct home LAN configured -> must schedule
        val onTsCgnat = mutableMapOf(
            "net_mode" to "auto",
            "lan_base" to lan,
            "tailscale_base" to tsCgnat,
            "last_good_base" to tsCgnat,
            "last_good_channel" to "lan"
        )
        assertTrue(PocketHttpRouting.shouldScheduleLanPromotion { k, d -> onTsCgnat[k] ?: d })

        // Currently on Tailscale Serve HTTPS with home LAN configured -> must schedule
        val onTsServe = onTsCgnat.toMutableMap().apply {
            this["tailscale_base"] = tsServe
            this["last_good_base"] = tsServe
        }
        assertTrue(PocketHttpRouting.shouldScheduleLanPromotion { k, d -> onTsServe[k] ?: d })

        // Currently on custom tailscale_base URL with home LAN configured -> must schedule
        val onTsCustom = onTsCgnat.toMutableMap().apply {
            this["tailscale_base"] = tsCustom
            this["last_good_base"] = tsCustom
        }
        assertTrue(PocketHttpRouting.shouldScheduleLanPromotion { k, d -> onTsCustom[k] ?: d })

        // Already on real home LAN -> must NOT schedule redundant promotion
        val onRealLan = onTsCgnat.toMutableMap().apply {
            this["last_good_base"] = lan
            this["last_good_channel"] = "lan"
        }
        assertFalse(PocketHttpRouting.shouldScheduleLanPromotion { k, d -> onRealLan[k] ?: d })

        // On Tailscale with no home LAN configured -> nothing faster to promote to
        val tsOnly = onTsCgnat.toMutableMap().apply {
            this["lan_base"] = ""
        }
        assertFalse(PocketHttpRouting.shouldScheduleLanPromotion { k, d -> tsOnly[k] ?: d })

        // Manual mode never auto-promotes
        val manualMode = onTsCgnat.toMutableMap().apply {
            this["net_mode"] = "lan"
        }
        assertFalse(PocketHttpRouting.shouldScheduleLanPromotion { k, d -> manualMode[k] ?: d })
    }

    @Test
    fun p1_8_shouldSwitchStreamToFasterRoute_promotesTailscaleStreamToRealLanAndPreventsSelfChurn() {
        val lan = "http://10.0.0.6:8899"
        val tsCgnat = "http://100.66.0.2:8899"
        val tsServe = "https://desktop.tail1234.ts.net"
        val relay = "https://relay.example.test"

        val state = mutableMapOf(
            "net_mode" to "auto",
            "lan_base" to lan,
            "tailscale_base" to tsCgnat,
            "last_good_base" to lan,
            "last_good_channel" to "lan"
        )
        val read = BiFunction<String, String, String> { k, d -> state[k] ?: d }

        // Active stream on Tailscale must switch up once last_good promoted to real LAN
        assertTrue(PocketHttpRouting.shouldSwitchStreamToFasterRoute(read, PocketHttp.Endpoint(tsCgnat, "lan")))
        assertTrue(PocketHttpRouting.shouldSwitchStreamToFasterRoute(read, PocketHttp.Endpoint(tsServe, "lan")))

        // Active stream already on real LAN must NOT switch
        assertFalse(PocketHttpRouting.shouldSwitchStreamToFasterRoute(read, PocketHttp.Endpoint(lan, "lan")))

        // When last_good is still Tailscale: Tailscale stream must NOT churn, but Relay stream SHOULD switch up
        state["last_good_base"] = tsCgnat
        state["last_good_channel"] = "lan"
        assertFalse(PocketHttpRouting.shouldSwitchStreamToFasterRoute(read, PocketHttp.Endpoint(tsCgnat, "lan")))
        assertTrue(PocketHttpRouting.shouldSwitchStreamToFasterRoute(read, PocketHttp.Endpoint(relay, "relay")))

        // Manual mode disables stream route promotion
        state["net_mode"] = "relay"
        state["last_good_base"] = lan
        assertFalse(PocketHttpRouting.shouldSwitchStreamToFasterRoute(read, PocketHttp.Endpoint(tsCgnat, "lan")))
    }

    @Test
    fun p1_8_inFlightTailscaleCompletionDoesNotUndoRealLanPromotionAndTailscaleFallbackRespectsRealLan() {
        val lan = "http://10.0.0.6:8899"
        val ts = "http://100.66.0.2:8899"
        val relay = "https://relay.example.test"
        val lanEp = PocketHttp.Endpoint(lan, "lan")
        val tsEp = PocketHttp.Endpoint(ts, "lan")
        val relayEp = PocketHttp.Endpoint(relay, "relay")

        val state = mutableMapOf(
            "net_mode" to "auto",
            "lan_base" to lan,
            "tailscale_base" to ts,
            "last_good_base" to lan,
            "last_good_channel" to "lan"
        )
        val read = BiFunction<String, String, String> { k, d -> state[k] ?: d }
        val write = BiConsumer<String, String> { k, v -> state[k] = v }
        val clearedPreferred = AtomicBoolean(false)

        // In-flight Tailscale request finishing after background LAN promotion must NOT overwrite real LAN
        PocketHttpRouting.rememberSuccessfulRoute(state, read, write, { clearedPreferred.set(true) }, tsEp, tsEp)
        assertEquals(lan, state["last_good_base"])
        assertEquals("lan", state["last_good_channel"])
        assertFalse(clearedPreferred.get())

        // Tailscale fallback probe must NEVER run or downgrade while already on real LAN
        assertFalse(PocketHttpRouting.probeTailscaleFallback(state, read, write) {
            fail("Must not probe Tailscale fallback when already on real LAN")
            true
        })

        // Genuine failover from real LAN to Tailscale clears preferred LAN and records Tailscale
        PocketHttpRouting.rememberSuccessfulRoute(state, read, write, { clearedPreferred.set(true) }, lanEp, tsEp)
        assertTrue(clearedPreferred.get())
        assertEquals(ts, state["last_good_base"])
        assertEquals("lan", state["last_good_channel"])

        // Already on that Tailscale URL -> fallback probe does not re-probe redundantly
        assertFalse(PocketHttpRouting.probeTailscaleFallback(state, read, write) {
            fail("Must not redundantly probe Tailscale when already active on it")
            true
        })

        // On Relay -> Tailscale fallback probe promotes to Tailscale
        state["last_good_base"] = relay
        state["last_good_channel"] = "relay"
        assertTrue(PocketHttpRouting.probeTailscaleFallback(state, read, write) { ep ->
            assertEquals(ts, ep.baseUrl)
            assertEquals("lan", ep.channel)
            true
        })
        assertEquals(ts, state["last_good_base"])
        assertEquals("lan", state["last_good_channel"])
    }

    // -------------------------------------------------------------------------
    // P1-9: MobileTransport graceful /api/ downgrade + HTTP 204 + image/* / video/*
    // -------------------------------------------------------------------------

    @Test
    fun p1_9_directHttpsProxyLackingTailscaleEdgeDowngradesToApiInsteadOfFatal403() {
        val gatewayId = "13ce7e57-76a1-41e1-96ae-56029b9c697d"
        val mode = AtomicReference("missing_tailscale_edge")
        val healthReads = AtomicInteger(0)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val path = ex.requestURI.path
            val body: JSONObject
            if (path == "/api/health") {
                healthReads.incrementAndGet()
                body = JSONObject().put("app", "agent-pocket-gateway").put("gatewayId", gatewayId)
                // Simulate a reverse proxy that strips X-Pocket-Gateway-Id on stripped_all mode
                if (mode.get() != "stripped_all") {
                    ex.responseHeaders.add("X-Pocket-Gateway-Id", gatewayId)
                }
            } else {
                when (mode.get()) {
                    "missing_tailscale_edge" -> {
                        ex.responseHeaders.add("X-Pocket-Gateway-Id", gatewayId)
                        ex.responseHeaders.add("X-Pocket-Transport-Version", "m-v1")
                        body = JSONObject()
                            .put("version", "m-v1")
                            .put("gatewayId", gatewayId)
                            .put("entry", "lan")
                            .put("hops", JSONArray(listOf("gateway")))
                    }
                    "stripped_headers_body_matches" -> {
                        body = JSONObject()
                            .put("version", "m-v1")
                            .put("gatewayId", gatewayId)
                            .put("entry", "lan")
                            .put("hops", JSONArray(listOf("gateway")))
                    }
                    else -> {
                        // stripped_all: neither header nor body carries gatewayId; health confirms identity
                        body = JSONObject().put("ok", true)
                    }
                }
            }
            val bytes = body.toString().toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val ep = PocketHttp.Endpoint("http://127.0.0.1:${server.address.port}", "lan")
            fun runProbe(expectedId: String): Boolean {
                val verified = AtomicReference<String>()
                val res = PocketHttp.probeMobile(ep, "tailscale", expectedId, { p ->
                    (URL(ep.baseUrl + p).openConnection() as HttpURLConnection).apply { instanceFollowRedirects = false }
                }, { verified.set(it) })
                assertEquals(gatewayId, verified.get())
                return res
            }

            // 1. Direct HTTPS proxy lacks tailscale_edge hop, gatewayId matches -> downgrade to /api/ (false), NO 403
            mode.set("missing_tailscale_edge")
            assertFalse(runProbe(gatewayId))
            assertEquals(0, healthReads.get())

            // 2. Direct HTTPS proxy strips transport headers, JSON body gatewayId matches -> downgrade to /api/
            mode.set("stripped_headers_body_matches")
            assertFalse(runProbe(gatewayId))
            assertEquals(0, healthReads.get())

            // 3. Direct HTTPS proxy strips probe headers & body gatewayId, /api/health confirms gatewayId -> downgrade
            mode.set("stripped_all")
            assertFalse(runProbe(gatewayId))
            assertEquals(1, healthReads.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun p1_9_genuineCrossGatewayMismatchStillThrowsFatal403AndCaptivePortalAllowsFallback() {
        val expectedId = "13ce7e57-76a1-41e1-96ae-56029b9c697d"
        val otherGatewayId = "287c5664-d52b-4e6d-abd3-7380a2cc9d35"
        val scenario = AtomicReference("mismatch_header")

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val path = ex.requestURI.path
            val body = when (scenario.get()) {
                "mismatch_header" -> {
                    ex.responseHeaders.add("X-Pocket-Gateway-Id", otherGatewayId)
                    JSONObject().put("version", "m-v1").put("gatewayId", expectedId)
                        .put("entry", "lan").put("hops", JSONArray(listOf("gateway")))
                }
                "mismatch_body" -> {
                    ex.responseHeaders.add("X-Pocket-Gateway-Id", expectedId)
                    JSONObject().put("version", "m-v1").put("gatewayId", otherGatewayId)
                        .put("entry", "lan").put("hops", JSONArray(listOf("gateway")))
                }
                else -> {
                    // Captive portal: unrelated JSON on both probe and /api/health
                    JSONObject().put("portal", if (path == "/api/health") "login" else "welcome")
                }
            }
            val bytes = body.toString().toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val ep = PocketHttp.Endpoint("http://127.0.0.1:${server.address.port}", "lan")
            fun probe(): Boolean = PocketHttp.probeMobile(ep, "tailscale", expectedId, { p ->
                (URL(ep.baseUrl + p).openConnection() as HttpURLConnection).apply { instanceFollowRedirects = false }
            }, {})

            // Header mismatch -> fatal 403 TRANSPORT_IDENTITY_MISMATCH
            scenario.set("mismatch_header")
            val headerErr = assertThrows(PocketHttp.ApiError::class.java) { probe() }
            assertEquals(403, headerErr.status)
            assertEquals("TRANSPORT_IDENTITY_MISMATCH", headerErr.code)
            assertTrue(PocketHttp.wasPreRequestRejected(headerErr.during(PocketHttp.RequestStage.PROBE)))

            // Body mismatch -> fatal 403 TRANSPORT_IDENTITY_MISMATCH
            scenario.set("mismatch_body")
            val bodyErr = assertThrows(PocketHttp.ApiError::class.java) { probe() }
            assertEquals(403, bodyErr.status)
            assertEquals("TRANSPORT_IDENTITY_MISMATCH", bodyErr.code)
            assertTrue(PocketHttp.wasPreRequestRejected(bodyErr.during(PocketHttp.RequestStage.PROBE)))

            // Captive portal -> IOException (NOT fatal 403), allowing route failover to Relay!
            scenario.set("captive_portal")
            val relayFallback = PocketHttp.Endpoint("https://relay.example.test", "relay")
            val visited = mutableListOf<String>()
            val result = PocketHttpExchange.requestRoutes(
                listOf(ep, relayFallback),
                "GET",
                BooleanSupplier { true },
                PocketHttpExchange.EndpointCall { candidate ->
                    visited.add(candidate.channel)
                    if (candidate === ep) {
                        PocketHttpExchange.beforeRequest("GET", PocketHttp.RequestStage.PROBE) {
                            probe()
                            JSONObject()
                        }
                    } else {
                        JSONObject().put("ok", true).put("via", "relay")
                    }
                },
                BiConsumer { _, _ -> }
            )
            assertEquals("relay", result.getString("via"))
            assertEquals(listOf("lan", "relay"), visited)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun p1_9_mobileResponseCodeAllowsHttp204AndGenericImageVideoMimeTypes() {
        val digest = "\"" + "b".repeat(64) + "\""
        val responseStatus = AtomicInteger(204)
        val responseMime = AtomicReference<String?>(null)
        val responseBytes = AtomicReference(ByteArray(0))

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/m/v1/") { ex ->
            val mime = responseMime.get()
            if (mime != null) {
                ex.responseHeaders.add("Content-Type", mime)
            }
            if (ex.requestURI.path.startsWith("/m/v1/download/")) {
                ex.responseHeaders.add("ETag", digest)
            }
            val code = responseStatus.get()
            val body = responseBytes.get()
            if (code == 204) {
                ex.sendResponseHeaders(204, -1)
                ex.responseBody.close()
            } else {
                ex.sendResponseHeaders(code, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
        }
        server.start()
        try {
            fun call(method: String, target: String): HttpURLConnection {
                return (URL("http://127.0.0.1:${server.address.port}$target").openConnection() as HttpURLConnection).apply {
                    requestMethod = method
                    instanceFollowRedirects = false
                }
            }

            // 1. HTTP 204 No Content on /m/v1/json/ with no Content-Type succeeds cleanly
            responseStatus.set(204)
            responseMime.set(null)
            responseBytes.set(ByteArray(0))
            val noContent = call("POST", "/m/v1/json/agents/sessions/codex:s/stop")
            try {
                assertEquals(204, MobileTransport.responseCode(noContent))
                val parsed = PocketHttp.readJsonResponse(noContent)
                assertEquals(0, parsed.length())
            } finally {
                noContent.disconnect()
            }

            // Anti-regression: HTTP 200 with text/html on /m/v1/json/ is still rejected
            responseStatus.set(200)
            responseMime.set("text/html")
            responseBytes.set("<html>nope</html>".toByteArray())
            val badJson = call("GET", "/m/v1/json/agents/sessions")
            try {
                assertThrows(IOException::class.java) { MobileTransport.responseCode(badJson) }
            } finally {
                badJson.disconnect()
            }

            // 2. Generic image/* MIME types on thumb & inline downloads
            responseStatus.set(200)
            responseBytes.set(byteArrayOf(1, 2, 3, 4))
            for (mime in listOf("image/webp", "image/png", "image/jpeg", "image/gif", "image/avif")) {
                responseMime.set(mime)
                val thumb = call("GET", "/m/v1/download/thumb/agents/sessions/codex:s/media/abc/thumb")
                try {
                    assertEquals("thumb should accept $mime", 200, MobileTransport.responseCode(thumb))
                } finally {
                    thumb.disconnect()
                }
                val inline = call("GET", "/m/v1/download/inline/agents/sessions/codex:s/media/abc/full")
                try {
                    assertEquals("inline should accept $mime", 200, MobileTransport.responseCode(inline))
                } finally {
                    inline.disconnect()
                }
            }

            // 3. Generic image/* and video/* MIME types on artifact downloads
            for (mime in listOf("image/webp", "image/png", "image/jpeg", "video/mp4", "video/webm", "video/quicktime")) {
                responseMime.set(mime)
                val artifact = call("GET", "/m/v1/download/artifact/agents/sessions/codex:s/media/abc/clip")
                try {
                    assertEquals("artifact should accept $mime", 200, MobileTransport.responseCode(artifact))
                } finally {
                    artifact.disconnect()
                }
            }

            // Anti-regression: non-image/non-video MIME types still rejected
            for (badMime in listOf("text/html", "application/javascript", "application/json", "image/")) {
                responseMime.set(badMime)
                val thumb = call("GET", "/m/v1/download/thumb/agents/sessions/codex:s/media/abc/thumb")
                try {
                    assertThrows("thumb must reject $badMime", IOException::class.java) { MobileTransport.responseCode(thumb) }
                } finally {
                    thumb.disconnect()
                }
                val artifact = call("GET", "/m/v1/download/artifact/agents/sessions/codex:s/media/abc/clip")
                try {
                    assertThrows("artifact must reject $badMime", IOException::class.java) { MobileTransport.responseCode(artifact) }
                } finally {
                    artifact.disconnect()
                }
            }
            responseMime.set("video/mp4")
            val thumbVideo = call("GET", "/m/v1/download/thumb/agents/sessions/codex:s/media/abc/thumb")
            try {
                assertThrows("thumb must reject video/mp4", IOException::class.java) { MobileTransport.responseCode(thumbVideo) }
            } finally {
                thumbVideo.disconnect()
            }
        } finally {
            server.stop(0)
        }
    }

    // -------------------------------------------------------------------------
    // P1-11: PocketRelay v1 POST removes brittle allowlist while preserving safety
    // -------------------------------------------------------------------------

    @Test
    fun p1_11_relayV1PostAllowsInterruptSteerAndFifthPlatformRoutes() {
        val allowed = listOf(
            "/api/agents/sessions/codex:sess-1/interrupt",
            "/api/agents/sessions/codex%3Asess-1/steer",
            "/api/agents/sessions/antigravity%3Aabcd1234/interrupt",
            "/api/agents/sessions/lumi:main/steer",
            // 5th+ platforms must not be blocked by hardcoded 4-platform regexes
            "/api/agents/sessions/claude:session-42/messages",
            "/api/agents/sessions/claude%3Asession-42/interrupt",
            "/api/agents/sessions/opencode:sess_1.2-3/steer",
            "/api/agents/sessions/opencode%3Asess_1.2-3/slash-commands/execute",
            "/api/agents/sessions/gemini-cli:abc/stop",
            "/api/workbench/future-action"
        )
        for (route in allowed) {
            assertTrue("Expected v1 POST target allowed: $route", PocketRelay.isAllowedPostTarget(route))
        }
    }

    @Test
    fun p1_11_relayV1PostRejectsTraversalNonApiQueryStringsAndMalformedOperationIds() {
        val rejected = listOf(
            null,
            "",
            "/",
            "/api",
            "/api/",
            "/health",
            "/etc/passwd",
            "/m/v1/json/agents/sessions",
            "/api/agents/../relay/pair",
            "/api/agents/./sessions",
            "/api/agents/%2e%2e/relay/pair",
            "/api/agents/%2E%2E/relay/pair",
            "/api/agents/sessions/codex%2f123/steer",
            "/api/agents/sessions/codex%5c123/steer",
            "/api/agents/sessions/codex%252e/steer",
            "/api/agents//sessions",
            "/api/agents/sessions/",
            "/api/agents/sessions/codex:123/steer?extra=1",
            "/api/agents/sessions/codex:123/steer#frag",
            "/api/agents/sessions/codex%0a123/steer",
            "/api/agents/sessions/codex\n123/steer",
            "/api/agents/sessions/codex%ZZ/steer"
        )
        for (route in rejected) {
            assertFalse("Expected v1 POST target rejected: $route", PocketRelay.isAllowedPostTarget(route))
        }

        // Valid operationId formats
        assertTrue(PocketRelay.validOperationId("op-123"))
        assertTrue(PocketRelay.validOperationId("13ce7e57-76a1-41e1-96ae-56029b9c697d"))
        assertTrue(PocketRelay.validOperationId("client:op_1.2-3"))

        // Malformed operationId formats (empty, newline injection, whitespace, traversal, overlong)
        assertFalse(PocketRelay.validOperationId(null))
        assertFalse(PocketRelay.validOperationId(""))
        assertFalse(PocketRelay.validOperationId("op-1\nforged"))
        assertFalse(PocketRelay.validOperationId("op with spaces"))
        assertFalse(PocketRelay.validOperationId("../evil"))
        assertFalse(PocketRelay.validOperationId("a".repeat(129)))

        // End-to-end pre-signing guard in PocketRelay.authorize rejects bad target & bad operationId before KeyStore
        val dummyConn = object : HttpURLConnection(URL("https://relay.example.test")) {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override fun usingProxy() = false
        }
        val validInvite = "A".repeat(43)
        assertThrows(IOException::class.java) {
            PocketRelay.authorize(
                dummyConn,
                validInvite,
                "https://relay.example.test",
                "POST",
                "/api/agents/../evil",
                JSONObject().put("operationId", "op-1"),
                byteArrayOf(),
                emptyMap()
            )
        }
        assertThrows(IOException::class.java) {
            PocketRelay.authorize(
                dummyConn,
                validInvite,
                "https://relay.example.test",
                "POST",
                "/api/agents/sessions/claude:abc/interrupt",
                JSONObject(),
                byteArrayOf(),
                emptyMap()
            )
        }
        assertThrows(IOException::class.java) {
            PocketRelay.authorize(
                dummyConn,
                validInvite,
                "https://relay.example.test",
                "POST",
                "/api/agents/sessions/claude:abc/interrupt",
                JSONObject().put("operationId", "op-1\ninjected-line"),
                byteArrayOf(),
                emptyMap()
            )
        }
    }

    // -------------------------------------------------------------------------
    // P-369: Cellular-only private LAN demotion & SSE 5G jitter headroom
    // -------------------------------------------------------------------------

    @Test
    fun p369_privateLanDetectionAndCellularDemotionPreferTailscaleOverUnreachableRfc1918() {
        assertTrue(PocketHttpRouting.isPrivateLanUrl("http://192." + "168.0.10:8899"))
        assertTrue(PocketHttpRouting.isPrivateLanUrl("http://10.0.0.8:8899"))
        assertTrue(PocketHttpRouting.isPrivateLanUrl("http://172.16.4.2:8899"))
        assertTrue(PocketHttpRouting.isPrivateLanUrl("http://desktop.local:8899"))

        // Tailscale CGNAT / MagicDNS / IPv6 and public hosts must NEVER be classified as private LAN
        assertFalse(PocketHttpRouting.isPrivateLanUrl("http://100.64.0.20:8899"))
        assertFalse(PocketHttpRouting.isPrivateLanUrl("https://dev-host.tail1234.ts.net"))
        assertFalse(PocketHttpRouting.isPrivateLanUrl("http://[fd7a:115c:a1e0::1234]:8899"))
        assertFalse(PocketHttpRouting.isPrivateLanUrl("https://relay.example.test"))

        val lanEp = PocketHttp.Endpoint("http://10.0.0.6:8899", "lan")
        val tsEp = PocketHttp.Endpoint("https://dev-host.tail1234.ts.net", "lan")
        val relayEp = PocketHttp.Endpoint("https://relay.example.test", "relay")
        val initial = arrayListOf(lanEp, tsEp, relayEp)

        // On Wi-Fi (localLanAvailable=true): keep home LAN first
        val wifiOrder = PocketHttpRouting.demoteUnreachablePrivateLan(initial, null, true)
        assertEquals(listOf(lanEp.baseUrl, tsEp.baseUrl, relayEp.baseUrl), wifiOrder.map { it.baseUrl })

        // On 5G cellular (localLanAvailable=false): demote unreachable RFC1918 LAN behind Tailscale & Relay
        val cellularOrder = PocketHttpRouting.demoteUnreachablePrivateLan(initial, null, false)
        assertEquals(listOf(tsEp.baseUrl, relayEp.baseUrl, lanEp.baseUrl), cellularOrder.map { it.baseUrl })

        // SSE read timeout must stay >= 35s to provide wide 5G jitter headroom above gateway's 12s ping
        assertTrue("Expected SSE READ_TIMEOUT_MS >= 35000", PocketStreamClient.READ_TIMEOUT_MS >= 35_000)
    }
}
