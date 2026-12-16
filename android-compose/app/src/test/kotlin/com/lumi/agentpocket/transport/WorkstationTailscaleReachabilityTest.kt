package com.lumi.agentpocket

import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.function.BiConsumer
import java.util.function.BooleanSupplier
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Behavioral regression proofs for ISS-415 / ISS-416 Phase 2:
 * high-RTT Tailscale/DERP reachability hardening without slowing down private LAN failover
 * or weakening gateway identity checks.
 */
class WorkstationTailscaleReachabilityTest {

    @Test
    fun networkHandleChurnReusesVerifiedRoutingWithZeroExtraProbesAndReprobesOnIdentityChange() {
        val gatewayId = "13ce7e57-76a1-41e1-96ae-56029b9c697d"
        val altGatewayId = "287c5664-d52b-4e6d-abd3-7380a2cc9d35"
        val currentGatewayId = AtomicReference(gatewayId)
        val probeHits = AtomicInteger(0)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            if (ex.requestURI.rawPath == MobileWireRoutes.TRANSPORT_CAPABILITIES) {
                probeHits.incrementAndGet()
            }
            val activeId = currentGatewayId.get()
            ex.responseHeaders.add("X-Pocket-Gateway-Id", activeId)
            ex.responseHeaders.add("X-Pocket-Transport-Version", "m-v1")
            ex.responseHeaders.add("Content-Type", "application/json")
            val payload = JSONObject()
                .put("version", "m-v1")
                .put("gatewayId", activeId)
                .put("entry", "lan")
                .put("hops", JSONArray(listOf("gateway")))
                .put(
                    "routes",
                    JSONArray(
                        listOf(
                            JSONObject().put("pattern", "^/api/events").put("method", "GET").put("kind", "stream")
                        )
                    )
                )
                .toString()
                .toByteArray()
            ex.sendResponseHeaders(200, payload.size.toLong())
            ex.responseBody.use { it.write(payload) }
        }
        server.start()
        try {
            val origin = "http://127.0.0.1:${server.address.port}"
            val ep = PocketHttp.Endpoint(origin, "lan")
            val transport = MobileTransport<MobileTransport.Routing>()

            fun probeFromServer(expectedId: String): MobileTransport.Routing {
                var routing: MobileTransport.Routing? = null
                val ok = PocketHttp.probeMobile(ep, "lan", expectedId, { path ->
                    (URL(ep.baseUrl + path).openConnection() as HttpURLConnection).apply {
                        instanceFollowRedirects = false
                        connectTimeout = 2000
                        readTimeout = 2000
                    }
                }, { verified ->
                    assertEquals(expectedId, verified)
                })
                assertTrue(ok)
                routing = MobileTransport.Routing(
                    JSONArray(listOf(JSONObject().put("pattern", "^/api/events").put("method", "GET").put("kind", "stream")))
                )
                return routing
            }

            // 1. Cold probe on networkHandle "1001"
            val scopeNet1 = PocketHttpExchange.mobileTransportScope("work-host", "lan", origin, gatewayId, "key-hash-a", "1001")
            val first = transport.available(scopeNet1) { probeFromServer(gatewayId) }
            assertNotNull(first)
            assertEquals(1, probeHits.get())
            assertEquals("/m/v1/json/agents/sessions", first.target("GET", "/api/agents/sessions"))

            // 2. Network-handle churn ("2002", "3003") on identical verified identity -> 0 extra probes!
            val scopeNet2 = PocketHttpExchange.mobileTransportScope("work-host", "lan", origin, gatewayId, "key-hash-a", "2002")
            val scopeNet3 = PocketHttpExchange.mobileTransportScope("work-host", "lan", origin, gatewayId, "key-hash-a", "3003")
            val second = transport.available(scopeNet2) {
                throw AssertionError("Network-handle change must reuse verified routing without re-probing")
            }
            val third = transport.available(scopeNet3) {
                throw AssertionError("Repeated network-handle churn must reuse verified routing without re-probing")
            }
            assertSame(first, second)
            assertSame(first, third)
            assertEquals(1, probeHits.get())

            // 3. Changing gatewayId MUST re-probe
            currentGatewayId.set(altGatewayId)
            val diffGateway = PocketHttpExchange.mobileTransportScope("work-host", "lan", origin, altGatewayId, "key-hash-a", "3003")
            assertNotNull(transport.available(diffGateway) { probeFromServer(altGatewayId) })
            assertEquals(2, probeHits.get())

            // 4. Changing origin MUST re-probe
            currentGatewayId.set(gatewayId)
            val diffOrigin = PocketHttpExchange.mobileTransportScope("work-host", "lan", "http://100.88.12.34:8899", gatewayId, "key-hash-a", "3003")
            assertNotNull(transport.available(diffOrigin) { probeFromServer(gatewayId) })
            assertEquals(3, probeHits.get())

            // 5. Changing keyHash MUST re-probe
            val diffKey = PocketHttpExchange.mobileTransportScope("work-host", "lan", origin, gatewayId, "key-hash-b", "3003")
            assertNotNull(transport.available(diffKey) { probeFromServer(gatewayId) })
            assertEquals(4, probeHits.get())

            // 6. Changing hostId or entry MUST re-probe
            val diffHost = PocketHttpExchange.mobileTransportScope("other-host", "lan", origin, gatewayId, "key-hash-a", "3003")
            assertNotNull(transport.available(diffHost) { probeFromServer(gatewayId) })
            assertEquals(5, probeHits.get())

            val diffEntry = PocketHttpExchange.mobileTransportScope("work-host", "tailscale", origin, gatewayId, "key-hash-a", "3003")
            assertNotNull(transport.available(diffEntry) { probeFromServer(gatewayId) })
            assertEquals(6, probeHits.get())

            // 7. Explicit invalidation (e.g. 404/403/TRANSPORT_IDENTITY_MISMATCH) MUST force re-probe
            transport.invalidate(origin)
            assertNotNull(transport.available(scopeNet3) { probeFromServer(gatewayId) })
            assertEquals(7, probeHits.get())

            // 8. Empty expectedId (unverified host) MUST NOT reuse across networkHandle changes
            val unverified1 = PocketHttpExchange.mobileTransportScope("new-host", "lan", origin, "", "key-hash-a", "4001")
            val unverified2 = PocketHttpExchange.mobileTransportScope("new-host", "lan", origin, "", "key-hash-a", "4002")
            assertNotNull(transport.available(unverified1) { probeFromServer(gatewayId) })
            assertEquals(8, probeHits.get())
            assertNotNull(transport.available(unverified2) { probeFromServer(gatewayId) })
            assertEquals(9, probeHits.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun stalledInFlightProbeOnOldNetworkDoesNotBlockNewNetworkHandleAndTtlExpiryReprobes() {
        val gatewayId = "13ce7e57-76a1-41e1-96ae-56029b9c697d"
        val origin = "http://100.88.12.34:8899"
        val stalledEntered = CountDownLatch(1)
        val releaseStalled = CountDownLatch(1)
        val pool = Executors.newSingleThreadExecutor()
        val transport = MobileTransport<String>()

        try {
            val oldNet = PocketHttpExchange.mobileTransportScope("work", "lan", origin, gatewayId, "key-hash", "old-wifi")
            val newNet = PocketHttpExchange.mobileTransportScope("work", "lan", origin, gatewayId, "key-hash", "new-5g")
            val newerNet = PocketHttpExchange.mobileTransportScope("work", "lan", origin, gatewayId, "key-hash", "new-wifi")

            val stalledFuture = pool.submit<String> {
                transport.available(oldNet) {
                    stalledEntered.countDown()
                    releaseStalled.await(5, TimeUnit.SECONDS)
                    throw IOException("Old Wi-Fi stalled")
                }
            }
            assertTrue(stalledEntered.await(5, TimeUnit.SECONDS))

            // New networkHandle must not attach to old network's hung in-flight probe.
            assertEquals("verified-routing", transport.available(newNet) { "verified-routing" })

            // Subsequent churn reuses the completed verified lease with 0 extra probes.
            assertEquals("verified-routing", transport.available(newerNet) {
                throw AssertionError("Should reuse completed verified lease")
            })

            releaseStalled.countDown()
            assertThrows(java.util.concurrent.ExecutionException::class.java) {
                stalledFuture.get(5, TimeUnit.SECONDS)
            }
            // Failing old-network probe cleanup must not wipe the newer verified lease.
            assertEquals("verified-routing", transport.available(oldNet) {
                throw AssertionError("Failed old probe must not evict newer verified lease")
            })
        } finally {
            releaseStalled.countDown()
            pool.shutdownNow()
        }

        // Expired lease must re-probe even with same identity
        val shortLived = MobileTransport<String>(TimeUnit.MILLISECONDS.toNanos(60))
        val probes = AtomicInteger(0)
        val s1 = PocketHttpExchange.mobileTransportScope("work", "lan", origin, gatewayId, "key-hash", "net-1")
        val s2 = PocketHttpExchange.mobileTransportScope("work", "lan", origin, gatewayId, "key-hash", "net-2")
        assertEquals("v1", shortLived.available(s1) { "v${probes.incrementAndGet()}" })
        Thread.sleep(90L)
        assertEquals("v2", shortLived.available(s2) { "v${probes.incrementAndGet()}" })
        assertEquals(2, probes.get())
    }

    @Test
    fun foregroundResumeKeepsWarmTailscaleKeepAliveWhileClosingNonTailscaleWrites() {
        PocketHttp.markForegroundResumed()
        val now = System.currentTimeMillis()
        val tsIp = PocketHttp.Endpoint("http://100.88.12.34:8899", "lan")
        val tsServe = PocketHttp.Endpoint("https://work-pc.tail1234.ts.net", "lan")
        val tsIpv6 = PocketHttp.Endpoint("http://[fd7a:115c:a1e0::1234]:8899", "lan")
        val directLan = PocketHttp.Endpoint("http://10.0.0.6:8899", "lan")
        val relay = PocketHttp.Endpoint("https://relay.example.test", "relay")
        val directMtls = PocketHttp.Endpoint("https://direct.example.test:18899", "direct_mtls")

        // Tailscale writes MUST NOT force Connection: close during foreground resume window
        for (ts in listOf(tsIp, tsServe, tsIpv6)) {
            assertFalse("Tailscale POST should keep warm socket", PocketHttpExchange.shouldCloseAfterForegroundResume(ts, null, "POST", now))
            assertFalse("Tailscale GET should keep warm socket", PocketHttpExchange.shouldCloseAfterForegroundResume(ts, null, "GET", now))
        }

        // Non-Tailscale writes keep existing Connection: close behavior inside the 3.5s resume window
        for (other in listOf(directLan, relay, directMtls)) {
            assertTrue("Non-Tailscale POST within resume window should close", PocketHttpExchange.shouldCloseAfterForegroundResume(other, null, "POST", now))
            assertFalse("Non-Tailscale GET should keep warm socket", PocketHttpExchange.shouldCloseAfterForegroundResume(other, null, "GET", now))
            assertFalse("After 3.5s window writes keep normal pooling", PocketHttpExchange.shouldCloseAfterForegroundResume(other, null, "POST", now + 4000L))
        }
    }

    @Test
    fun singleRouteTailscaleNeverEntersCooldownWhileMultiRouteFailoverCoolsDeadPrimary() {
        val lanEp = PocketHttp.Endpoint("http://10.0.0.6:8899", "lan")
        val tsEp = PocketHttp.Endpoint("http://100.88.12.34:8899", "lan")
        try {
            PocketHttpRouting.clearRouteCooldowns()

            // Single-route GET failure on Tailscale -> MUST NOT enter cooldown
            assertThrows(SocketTimeoutException::class.java) {
                PocketHttpExchange.getAcrossRoutes(
                    listOf(tsEp), "/api/agents/sessions", false,
                    { throw SocketTimeoutException("connect timed out") },
                    { false }, {}
                )
            }
            assertFalse("Single-route Tailscale must not be placed in cooldown", PocketHttpRouting.isRouteCoolingDown(tsEp))

            // Single-route POST pre-write failure on Tailscale -> MUST NOT enter cooldown
            assertThrows(PocketHttp.RequestNotForwarded::class.java) {
                PocketHttpExchange.requestRoutes(
                    listOf(tsEp), "POST", BooleanSupplier { true },
                    PocketHttpExchange.EndpointCall {
                        PocketHttpExchange.beforeRequest("POST", PocketHttp.RequestStage.CONNECT) {
                            throw SocketTimeoutException("connect timed out")
                        }
                    },
                    BiConsumer { _, _ -> }
                )
            }
            assertFalse("Single-route Tailscale must remain ready after POST connect failure", PocketHttpRouting.isRouteCoolingDown(tsEp))

            // Multi-route [LAN, Tailscale]: unreachable LAN fails over and enters cooldown, Tailscale stays healthy
            val visited = mutableListOf<String>()
            val result = PocketHttpExchange.getAcrossRoutes(
                listOf(lanEp, tsEp), "/api/agents/sessions", false,
                { ep ->
                    visited.add(ep.baseUrl)
                    if (ep == lanEp) throw SocketTimeoutException("connect timed out")
                    "ok-tailscale"
                },
                { false }, {}
            )
            assertEquals("ok-tailscale", result)
            assertEquals(listOf(lanEp.baseUrl, tsEp.baseUrl), visited)
            assertTrue("Dead primary LAN in multi-route should enter cooldown", PocketHttpRouting.isRouteCoolingDown(lanEp))
            assertFalse("Healthy Tailscale fallback must not be cooling down", PocketHttpRouting.isRouteCoolingDown(tsEp))
        } finally {
            PocketHttpRouting.clearRouteCooldowns()
        }
    }

    @Test
    fun highRttTailscaleServerSucceedsCleanlyAndLanToTailscaleFailoverStaysFast() {
        val gatewayId = "13ce7e57-76a1-41e1-96ae-56029b9c697d"
        val stalledLanServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val highRttTailscaleServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val serverPool = Executors.newCachedThreadPool()
        stalledLanServer.executor = serverPool
        highRttTailscaleServer.executor = serverPool

        // Simulate blackholed/unreachable private LAN stalling well past 1600ms LAN budget
        stalledLanServer.createContext("/") { ex ->
            try {
                Thread.sleep(4500L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            val bytes = """{"ok":true}""".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            try {
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            } catch (_: IOException) {
            }
        }

        // Simulate high-RTT overseas DERP Tailscale link (1800ms per response — exceeds 1600ms LAN budget)
        highRttTailscaleServer.createContext("/") { ex ->
            try {
                Thread.sleep(1800L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            val path = ex.requestURI.rawPath
            ex.responseHeaders.add("X-Pocket-Gateway-Id", gatewayId)
            ex.responseHeaders.add("X-Pocket-Transport-Version", "m-v1")
            ex.responseHeaders.add("Content-Type", "application/json")
            val body = if (path == MobileWireRoutes.TRANSPORT_CAPABILITIES) {
                JSONObject()
                    .put("version", "m-v1")
                    .put("gatewayId", gatewayId)
                    .put("entry", "lan")
                    .put("hops", JSONArray(listOf("gateway")))
                    .put("routes", JSONArray())
            } else {
                JSONObject().put("ok", true).put("app", "agent-pocket-gateway").put("via", "tailscale-derp")
            }
            val bytes = body.toString().toByteArray()
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }

        stalledLanServer.start()
        highRttTailscaleServer.start()
        try {
            PocketHttpRouting.clearRouteCooldowns()

            val lanBudgetEp = PocketHttp.Endpoint("http://10.0.0.6:8899", "lan")
            val tsBudgetEp = PocketHttp.Endpoint("http://100.88.12.34:8899", "lan")
            val lanConnectMs = PocketHttp.connectTimeoutFor(lanBudgetEp)
            val tsConnectMs = PocketHttp.connectTimeoutFor(tsBudgetEp)
            val tsReadMs = PocketHttpRouting.readTimeoutFor(tsBudgetEp, null, "GET", "/api/agents/sessions")
            val tsProbeReadMs = PocketHttpRouting.probeReadTimeoutFor(tsBudgetEp, null, tsReadMs)

            assertEquals(1600, lanConnectMs)
            assertEquals(12_000, tsConnectMs)
            assertEquals(12_000, tsProbeReadMs)
            assertEquals(20_000, tsReadMs)

            val lanWireEp = PocketHttp.Endpoint("http://127.0.0.1:${stalledLanServer.address.port}", "lan")
            val tsWireEp = PocketHttp.Endpoint("http://127.0.0.1:${highRttTailscaleServer.address.port}", "lan")

            // 1. High-RTT Tailscale capability probe succeeds under Tailscale probeReadTimeoutFor budget
            val probeStartMs = System.nanoTime()
            val probeAccepted = PocketHttp.probeMobile(tsWireEp, "lan", gatewayId, { path ->
                (URL(tsWireEp.baseUrl + path).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = false
                    connectTimeout = tsConnectMs
                    readTimeout = tsProbeReadMs
                }
            }, { verified -> assertEquals(gatewayId, verified) })
            val probeElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - probeStartMs)
            assertTrue("High-RTT Tailscale capability probe must succeed", probeAccepted)
            assertTrue("Expected simulated DERP latency >= 1500ms, got ${probeElapsedMs}ms", probeElapsedMs >= 1500L)

            // 2. Multi-route LAN -> Tailscale failover: LAN times out fast at 1600ms, Tailscale succeeds at 1800ms
            val visited = mutableListOf<String>()
            val winner = AtomicReference<PocketHttp.Endpoint>()
            val failoverStartMs = System.nanoTime()
            val response = PocketHttpExchange.getAcrossRoutes(
                listOf(lanWireEp, tsWireEp),
                "/api/agents/sessions",
                false,
                { candidate ->
                    visited.add(candidate.baseUrl)
                    val isLan = candidate === lanWireEp
                    val conn = (URL(candidate.baseUrl + "/api/agents/sessions").openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        instanceFollowRedirects = false
                        connectTimeout = if (isLan) lanConnectMs else tsConnectMs
                        readTimeout = if (isLan) lanConnectMs else tsReadMs
                    }
                    try {
                        PocketHttp.readJsonResponse(conn, candidate.channel)
                    } finally {
                        conn.disconnect()
                    }
                },
                { false },
                { winner.set(it) }
            )
            val failoverElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - failoverStartMs)

            assertEquals("tailscale-derp", response.getString("via"))
            assertEquals(listOf(lanWireEp.baseUrl, tsWireEp.baseUrl), visited)
            assertSame(tsWireEp, winner.get())
            assertTrue("Expected fast LAN failover + 1.8s Tailscale response (< 6500ms), got ${failoverElapsedMs}ms", failoverElapsedMs < 6500L)
            assertFalse("Healthy Tailscale route must not be cooling down", PocketHttpRouting.isRouteCoolingDown(tsWireEp))
        } finally {
            PocketHttpRouting.clearRouteCooldowns()
            stalledLanServer.stop(0)
            highRttTailscaleServer.stop(0)
            serverPool.shutdownNow()
        }
    }
}
