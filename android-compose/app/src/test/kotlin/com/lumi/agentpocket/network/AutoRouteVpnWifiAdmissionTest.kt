package com.lumi.agentpocket

import android.net.Network
import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.function.BiConsumer
import java.util.function.BooleanSupplier

class AutoRouteVpnWifiAdmissionTest {

    private class InMemoryRouteStore(
        private val id: String,
        initial: Map<String, String> = emptyMap(),
    ) : RouteKvStore {
        private val map = ConcurrentHashMap<String, String>().apply { putAll(initial) }
        override fun hostId(): String = id
        override fun get(key: String, fallback: String): String = map[key] ?: fallback
        override fun put(key: String, value: String) { map[key] = value }
        override fun lock(): Any = this
        fun snapshot(): Map<String, String> = HashMap(map)
    }

    private class LocalGatewayFixture(
        val gatewayId: String,
        val expectedAppKey: String = "secret-home-key-12345",
        val bodyGatewayIdOverride: String? = null,
        val omitBodyGatewayId: Boolean = false,
        val authStatusOverride: Int? = null,
    ) : AutoCloseable {
        val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port: Int get() = server.address.port
        val totalHits = AtomicInteger(0)
        val authHits = AtomicInteger(0)
        val anonymousHits = AtomicInteger(0)
        val seenKeys = mutableListOf<String>()
        @Volatile var step2EnterLatch: CountDownLatch? = null
        @Volatile var step2ReleaseLatch: CountDownLatch? = null

        init {
            server.createContext("/api/health") { ex ->
                totalHits.incrementAndGet()
                val key = ex.requestHeaders.getFirst("X-Pocket-App-Key").orEmpty()
                if (key.isNotEmpty()) {
                    authHits.incrementAndGet()
                    synchronized(seenKeys) { seenKeys.add(key) }
                    step2EnterLatch?.countDown()
                    step2ReleaseLatch?.await(5, TimeUnit.SECONDS)
                } else {
                    anonymousHits.incrementAndGet()
                }
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.responseHeaders.add("X-Pocket-Gateway-Id", gatewayId)
                if (key.isEmpty()) {
                    val body = """{"ok":false,"error":"AUTH_REQUIRED","code":"AUTH_REQUIRED","hop":"gateway"}"""
                    val bytes = body.toByteArray()
                    ex.sendResponseHeaders(401, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                } else if (authStatusOverride != null) {
                    val body = """{"ok":false,"code":"AUTH_REQUIRED","message":"Denied"}"""
                    val bytes = body.toByteArray()
                    ex.sendResponseHeaders(authStatusOverride, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                } else if (key != expectedAppKey) {
                    val body = """{"ok":false,"code":"FORBIDDEN","message":"Wrong key"}"""
                    val bytes = body.toByteArray()
                    ex.sendResponseHeaders(401, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                } else {
                    val json = JSONObject()
                        .put("ok", true)
                        .put("app", "agent-pocket-gateway")
                        .put("version", "0.1.0-coordination.297")
                    if (!omitBodyGatewayId) {
                        json.put("gatewayId", bodyGatewayIdOverride ?: gatewayId)
                    }
                    val bytes = json.toString().toByteArray()
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
            }
            server.start()
        }

        override fun close() {
            server.stop(0)
        }
    }

    private fun wifiSnapshot(
        gen: Long = 1L,
        wifiHandle: Long = 1001L,
        defaultHandle: Long = 2001L,
        vpnActive: Boolean = true,
        defaultProxyGen: Long = 1L,
        subnetOctets: ByteArray = byteArrayOf(192.toByte(), 168.toByte(), 1, 0),
        blocked: Boolean = false,
        includeWifi: Boolean = true,
    ): LocalNetworkSnapshot {
        val localList = if (includeWifi) {
            listOf(
                LocalNetworkRecord(
                    networkHandle = wifiHandle,
                    isWifi = true,
                    isEthernet = false,
                    ipv4Prefixes = listOf(CidrPrefix(subnetOctets, 24)),
                    ipv6Prefixes = emptyList(),
                    hasDefaultRoute = true,
                    routeTopologyDigest = "subnet-gen-$gen",
                    blocked = blocked,
                    observedAtMs = 100L,
                    network = null,
                )
            )
        } else {
            emptyList()
        }
        return LocalNetworkSnapshot(
            physicalNetGeneration = gen,
            localNetworks = localList,
            defaultNetworkHandle = defaultHandle,
            defaultNetwork = null,
            vpnActive = vpnActive,
            defaultProxyGeneration = defaultProxyGen,
            defaultProxyDigest = "proxy-$defaultProxyGen",
        )
    }

    private fun redirectingOpener(
        portForUrl: (url: String, mode: LanBindingMode, handle: Long) -> Int,
        beforeOpen: ((url: String, mode: LanBindingMode, handle: Long) -> Unit)? = null,
    ): BoundConnectionOpener = object : BoundConnectionOpener {
        override fun open(
            url: String,
            mode: LanBindingMode,
            network: Network?,
            networkHandle: Long,
            connectTimeoutMs: Int,
            readTimeoutMs: Int,
        ): HttpURLConnection {
            beforeOpen?.invoke(url, mode, networkHandle)
            val targetPort = portForUrl(url, mode, networkHandle)
            val path = URL(url).file
            val conn = URL("http://127.0.0.1:$targetPort$path").openConnection() as HttpURLConnection
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.useCaches = false
            conn.instanceFollowRedirects = false
            return conn
        }
    }

    @Before
    fun setUp() {
        LanAdmissionController.resetAllForTests()
        LocalWifiTracker.setTestSnapshotForTests(null)
        PocketHttpRouting.clearRouteCooldowns()
    }

    @After
    fun tearDown() {
        LanAdmissionController.resetAllForTests()
        LocalWifiTracker.setTestSnapshotForTests(null)
        PocketHttpRouting.clearRouteCooldowns()
    }

    @Test
    fun b0_1_legacyQrWithoutGidAndTsDisguisedPrivateIpSendZeroAuthRequestsAndWriteZeroIdentity() {
        val wrongGwId = "11111111-1111-4111-8111-111111111111"
        val privateLan = "http://192." + "168.1.6:8899"
        LocalGatewayFixture(wrongGwId).use { wrongGw ->
            LocalWifiTracker.setTestSnapshotForTests(wifiSnapshot(gen = 10L))
            LanAdmissionController.configureForTests(
                testOpener = redirectingOpener({ _, _, _ -> wrongGw.port }),
                requireRealNetwork = false,
            )

            // 1. Pairing probe with legacy QR (no gid) containing private LAN in both lan and ts fields -> 0 hits!
            val probed = PocketHttpRouting.probeGatewayIdForPairing(
                null,
                "secret-home-key-12345",
                listOf(privateLan, "http://10.0.0.8:8899", "http://[fd12:3456::6]:8899"),
            )
            assertEquals("", probed)
            assertEquals(0, wrongGw.totalHits.get())
            assertEquals(0, wrongGw.authHits.get())

            // 2. Runtime admission with NO host_gateway_id anchor on private LAN or ts=privateLan -> 0 auth hits, 0 identity written!
            val storeWithTsPrivate = InMemoryRouteStore(
                "legacy-host",
                mapOf(
                    "net_mode" to "lan",
                    "lan_base" to "",
                    "tailscale_base" to privateLan,
                    "app_key" to "secret-home-key-12345",
                ),
            )
            val outcome = LanAdmissionController.awaitAdmission(null, storeWithTsPrivate, privateLan)
            assertEquals(LanAdmissionState.NO_TRUSTED_ANCHOR, outcome.state)
            assertEquals(0, wrongGw.totalHits.get())
            assertEquals(0, wrongGw.authHits.get())
            assertEquals("", PocketHttpRouting.expectedGatewayId(storeWithTsPrivate))
            assertTrue(PocketHttpRouting.orderedCandidatesForRequest(null, storeWithTsPrivate).isEmpty())

            // 3. displayRouteKind MUST classify ts=privateLan as "lan", while keeping real Tailscale as "tailscale".
            assertEquals("lan", PocketHttpRouting.displayRouteKind(PocketHttp.Endpoint(privateLan, "lan"), privateLan))
            assertEquals(
                "tailscale",
                PocketHttpRouting.displayRouteKind(PocketHttp.Endpoint("http://100.88.12.34:8899", "lan"), "http://100.88.12.34:8899"),
            )
            assertEquals(
                "tailscale",
                PocketHttpRouting.displayRouteKind(PocketHttp.Endpoint("https://work.tail1234.ts.net", "lan"), "https://work.tail1234.ts.net"),
            )
            assertEquals(
                "tailscale",
                PocketHttpRouting.displayRouteKind(PocketHttp.Endpoint("http://[fd7a:115c:a1e0::1]:8899", "lan"), ""),
            )
        }
    }

    @Test
    fun b0_2_sameIpDualHostIsolation_cooldownsAndAdmissionNeverBleedAcrossHosts() {
        val homeGwId = "22222222-2222-4222-8222-222222222222"
        val corpGwId = "33333333-3333-4333-8333-333333333333"
        val sharedPrivateIp = "http://192." + "168.1.6:8899"

        LocalGatewayFixture(corpGwId, expectedAppKey = "corp-key-abcde").use { corpGw ->
            LocalWifiTracker.setTestSnapshotForTests(wifiSnapshot(gen = 20L, wifiHandle = 5001L, vpnActive = true))
            LanAdmissionController.configureForTests(
                testOpener = redirectingOpener({ _, _, _ -> corpGw.port }),
                requireRealNetwork = false,
            )

            val homeStore = InMemoryRouteStore(
                "home-host",
                mapOf(
                    "net_mode" to "auto",
                    "host_gateway_id" to homeGwId,
                    "lan_base" to sharedPrivateIp,
                    "public_base" to "https://home.example.test",
                    "app_key" to "home-key-secret",
                ),
            )
            val corpStore = InMemoryRouteStore(
                "corp-host",
                mapOf(
                    "net_mode" to "auto",
                    "host_gateway_id" to corpGwId,
                    "lan_base" to sharedPrivateIp,
                    "public_base" to "https://corp.example.test",
                    "app_key" to "corp-key-abcde",
                ),
            )

            // Home PC probes same IP on company Wi-Fi -> Step 1 sees corpGwId != homeGwId -> 0 appKey sent!
            val homeOutcome = LanAdmissionController.awaitAdmission(null, homeStore, sharedPrivateIp)
            assertEquals(LanAdmissionState.NEGATIVE_WRONG_GATEWAY, homeOutcome.state)
            assertEquals(0, corpGw.authHits.get())
            assertFalse(corpGw.seenKeys.contains("home-key-secret"))

            // Home PC routes exclusively to remote public_base (private LAN excluded).
            val homeRoutes = PocketHttpRouting.orderedCandidatesForRequest(null, homeStore)
            assertEquals(listOf("https://home.example.test"), homeRoutes.map { it.baseUrl })

            // Corp PC on the EXACT SAME company Wi-Fi & SAME IP succeeds -> POSITIVE_BYPASS!
            val corpOutcome = LanAdmissionController.awaitAdmission(null, corpStore, sharedPrivateIp)
            assertEquals(LanAdmissionState.POSITIVE_BYPASS, corpOutcome.state)
            assertNotNull(corpOutcome.binding)
            assertTrue(corpOutcome.binding!!.isBypassedOverVpn())
            val corpRoutes = PocketHttpRouting.orderedCandidatesForRequest(null, corpStore)
            assertEquals(sharedPrivateIp, corpRoutes.first().baseUrl)
            assertNotNull(corpRoutes.first().lanBinding)

            // Route cooldowns are strictly host-scoped: failing sharedPrivateIp on homeStore does NOT cool corpStore.
            val ep = PocketHttp.Endpoint(sharedPrivateIp, "lan")
            PocketHttpRouting.markRouteFailed(homeStore, ep)
            assertTrue(PocketHttpRouting.isRouteCoolingDown(homeStore, ep))
            assertFalse(PocketHttpRouting.isRouteCoolingDown(corpStore, ep))
        }
    }

    @Test
    fun b0_3_defaultNetPinnedFenceAndStaleGenerationAndSingleWaiterCancel() {
        val homeGwId = "44444444-4444-4444-8444-444444444444"
        val privateLan = "http://192." + "168.1.6:8899"

        // Subtest A: WIFI_BYPASS bind-refused -> DEFAULT_NET Step 1 matches -> default network drifts BEFORE Step 2 -> 0 appKey sent!
        LocalGatewayFixture(homeGwId).use { gw ->
            val snap1 = wifiSnapshot(gen = 30L, wifiHandle = 6001L, defaultHandle = 7001L, vpnActive = true, defaultProxyGen = 1L)
            LocalWifiTracker.setTestSnapshotForTests(snap1)
            val defaultStep1Calls = AtomicInteger(0)
            LanAdmissionController.configureForTests(
                testOpener = redirectingOpener(
                    portForUrl = { _, _, _ -> gw.port },
                    beforeOpen = { _, mode, handle ->
                        if (mode == LanBindingMode.WIFI_BYPASS) {
                            throw ExplicitBindRefusedException("VPN allowBypass=false")
                        }
                        assertEquals(7001L, handle)
                        if (defaultStep1Calls.incrementAndGet() == 1) {
                            // Mutate default network handle right as Step 1 completes (before Step 2 sends X-Pocket-App-Key!)
                            LocalWifiTracker.setTestSnapshotForTests(
                                snap1.copy(defaultNetworkHandle = 7002L, defaultProxyGeneration = 2L),
                                LocalTopologyEvent.DEFAULT_OR_VPN_CHANGED,
                            )
                        }
                    },
                ),
                requireRealNetwork = false,
            )
            val store = InMemoryRouteStore(
                "drift-host",
                mapOf(
                    "net_mode" to "auto",
                    "host_gateway_id" to homeGwId,
                    "lan_base" to privateLan,
                    "app_key" to "secret-home-key-12345",
                ),
            )
            val outcome = LanAdmissionController.awaitAdmission(null, store, privateLan)
            assertEquals(LanAdmissionState.UNKNOWN, outcome.state)
            assertEquals("DRIFT_BEFORE_STEP2", outcome.detailCode)
            assertEquals(0, gw.authHits.get())
        }

        // Subtest B: DEFAULT_NET cannot pin (defaultNetworkHandle == 0L) -> NEGATIVE_VPN_BLOCKED without floating openConnection.
        LanAdmissionController.resetAllForTests()
        LocalWifiTracker.setTestSnapshotForTests(wifiSnapshot(gen = 31L, wifiHandle = 6002L, defaultHandle = 0L, vpnActive = true))
        val defaultOpened = AtomicInteger(0)
        LanAdmissionController.configureForTests(
            testOpener = object : BoundConnectionOpener {
                override fun open(
                    url: String, mode: LanBindingMode, network: Network?, networkHandle: Long, connectTimeoutMs: Int, readTimeoutMs: Int
                ): HttpURLConnection {
                    if (mode == LanBindingMode.WIFI_BYPASS) throw ExplicitBindRefusedException("VPN blocked")
                    defaultOpened.incrementAndGet()
                    error("Must not open floating DEFAULT_NET when handle cannot be pinned")
                }
            },
            requireRealNetwork = false,
        )
        val unpinnableStore = InMemoryRouteStore(
            "unpin-host",
            mapOf("net_mode" to "auto", "host_gateway_id" to homeGwId, "lan_base" to privateLan, "app_key" to "secret-home-key-12345"),
        )
        val unpinOutcome = LanAdmissionController.awaitAdmission(null, unpinnableStore, privateLan)
        assertEquals(LanAdmissionState.NEGATIVE_VPN_BLOCKED, unpinOutcome.state)
        assertEquals(0, defaultOpened.get())

        // Subtest C: Stale-generation late Step 2 response MUST be discarded without writing last_good or positive state.
        LanAdmissionController.resetAllForTests()
        LocalGatewayFixture(homeGwId).use { gw ->
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            gw.step2EnterLatch = entered
            gw.step2ReleaseLatch = release
            LocalWifiTracker.setTestSnapshotForTests(wifiSnapshot(gen = 40L, wifiHandle = 8001L, vpnActive = true))
            LanAdmissionController.configureForTests(
                testOpener = redirectingOpener({ _, _, _ -> gw.port }),
                requireRealNetwork = false,
            )
            val store = InMemoryRouteStore(
                "stale-gen-host",
                mapOf(
                    "net_mode" to "auto",
                    "host_gateway_id" to homeGwId,
                    "lan_base" to privateLan,
                    "public_base" to "https://home.example.test",
                    "app_key" to "secret-home-key-12345",
                ),
            )
            val pool = Executors.newSingleThreadExecutor()
            try {
                val future = pool.submit<LanAdmissionOutcome> {
                    LanAdmissionController.awaitAdmission(null, store, privateLan)
                }
                assertTrue(entered.await(3, TimeUnit.SECONDS))
                // Advance to gen=41 while gen=40 Step 2 is still in flight!
                LocalWifiTracker.setTestSnapshotForTests(
                    wifiSnapshot(gen = 41L, wifiHandle = 8002L, vpnActive = true),
                    LocalTopologyEvent.LOCAL_CHANGED,
                )
                release.countDown()
                future.get(3, TimeUnit.SECONDS)
                assertNull(LanAdmissionController.peekAdmittedBinding(null, store, privateLan))
                assertEquals("", store.get("last_good_base", ""))
            } finally {
                pool.shutdownNow()
            }
        }

        // Subtest D: Single waiter cancellation detaches ONLY itself; second waiter still receives POSITIVE_BYPASS.
        LanAdmissionController.resetAllForTests()
        LocalGatewayFixture(homeGwId).use { gw ->
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            gw.step2EnterLatch = entered
            gw.step2ReleaseLatch = release
            LocalWifiTracker.setTestSnapshotForTests(wifiSnapshot(gen = 50L, wifiHandle = 9001L, vpnActive = true))
            LanAdmissionController.configureForTests(
                testOpener = redirectingOpener({ _, _, _ -> gw.port }),
                requireRealNetwork = false,
            )
            val store = InMemoryRouteStore(
                "shared-wait-host",
                mapOf("net_mode" to "lan", "host_gateway_id" to homeGwId, "lan_base" to privateLan, "app_key" to "secret-home-key-12345"),
            )
            val w1Interrupted = AtomicReference<Throwable?>(null)
            val w2Outcome = AtomicReference<LanAdmissionOutcome?>(null)
            val w2Started = CountDownLatch(1)
            val t1 = Thread {
                try {
                    LanAdmissionController.awaitAdmission(null, store, privateLan)
                } catch (ie: InterruptedException) {
                    w1Interrupted.set(ie)
                }
            }
            val t2 = Thread {
                w2Started.countDown()
                w2Outcome.set(LanAdmissionController.awaitAdmission(null, store, privateLan))
            }
            t1.start()
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            t2.start()
            assertTrue(w2Started.await(2, TimeUnit.SECONDS))
            Thread.sleep(60L)
            t1.interrupt()
            t1.join(2000L)
            assertTrue(w1Interrupted.get() is InterruptedException)
            release.countDown()
            t2.join(3000L)
            assertEquals(LanAdmissionState.POSITIVE_BYPASS, w2Outcome.get()?.state)
            assertEquals(1, gw.authHits.get())
        }
    }

    @Test
    fun b0_4_writeSafetySeparationAndAttachmentDirectUploadNoRetransmit() {
        val homeGwId = "55555555-5555-4555-8555-555555555555"
        val privateLan = "http://192." + "168.1.6:8899"
        val tsFallback = "http://100.88.12.34:8899"

        // Subtest A: Manual lan + Step 2 HTTP 401 -> throws hard-stop ApiError(401), NEVER falls through to tailscale_base!
        LocalGatewayFixture(homeGwId, authStatusOverride = 401).use { gw ->
            LocalWifiTracker.setTestSnapshotForTests(wifiSnapshot(gen = 60L, vpnActive = true))
            LanAdmissionController.configureForTests(
                testOpener = redirectingOpener({ _, _, _ -> gw.port }),
                requireRealNetwork = false,
            )
            val store = InMemoryRouteStore(
                "auth-fail-host",
                mapOf(
                    "net_mode" to "lan",
                    "host_gateway_id" to homeGwId,
                    "lan_base" to privateLan,
                    "tailscale_base" to tsFallback,
                    "app_key" to "wrong-key-99999",
                ),
            )
            val err = assertThrows(PocketHttp.ApiError::class.java) {
                PocketHttpRouting.orderedCandidatesForRequest(null, store)
            }
            assertEquals(401, err.status)
            assertTrue(PocketHttp.wasPreRequestRejected(err))
        }

        // Subtest B: Step 2 HTTP 200 where raw body omits gatewayId (stampGateway would backfill!) -> hard-stop TRANSPORT_IDENTITY_MISMATCH!
        LanAdmissionController.resetAllForTests()
        LocalGatewayFixture(homeGwId, omitBodyGatewayId = true).use { gw ->
            LocalWifiTracker.setTestSnapshotForTests(wifiSnapshot(gen = 61L, vpnActive = true))
            LanAdmissionController.configureForTests(
                testOpener = redirectingOpener({ _, _, _ -> gw.port }),
                requireRealNetwork = false,
            )
            val store = InMemoryRouteStore(
                "body-missing-id-host",
                mapOf(
                    "net_mode" to "lan",
                    "host_gateway_id" to homeGwId,
                    "lan_base" to privateLan,
                    "tailscale_base" to tsFallback,
                    "app_key" to "secret-home-key-12345",
                ),
            )
            val err = assertThrows(PocketHttp.ApiError::class.java) {
                PocketHttpRouting.orderedCandidatesForRequest(null, store)
            }
            assertEquals(403, err.status)
            assertEquals("TRANSPORT_IDENTITY_MISMATCH", err.code)
            assertTrue(PocketHttp.wasPreRequestRejected(err))
        }

        // Subtest C: Generic SecurityException (NOT ExplicitBindRefusedException) hard-stops without DEFAULT_NET fallback!
        LanAdmissionController.resetAllForTests()
        LocalWifiTracker.setTestSnapshotForTests(wifiSnapshot(gen = 62L, vpnActive = true))
        val defaultTried = AtomicInteger(0)
        LanAdmissionController.configureForTests(
            testOpener = object : BoundConnectionOpener {
                override fun open(
                    url: String, mode: LanBindingMode, network: Network?, networkHandle: Long, connectTimeoutMs: Int, readTimeoutMs: Int
                ): HttpURLConnection {
                    if (mode == LanBindingMode.DEFAULT_NET) defaultTried.incrementAndGet()
                    throw SecurityException("Generic non-bind security violation")
                }
            },
            requireRealNetwork = false,
        )
        val secStore = InMemoryRouteStore(
            "generic-sec-host",
            mapOf("net_mode" to "lan", "host_gateway_id" to homeGwId, "lan_base" to privateLan, "tailscale_base" to tsFallback, "app_key" to "secret-home-key-12345"),
        )
        val secErr = assertThrows(PocketHttp.RequestNotForwarded::class.java) {
            PocketHttpRouting.orderedCandidatesForRequest(null, secStore)
        }
        assertEquals(0, defaultTried.get())
        assertTrue(PocketHttp.wasPreRequestRejected(secErr))

        // Subtest D: Attributable ExplicitBindRefusedException in PREPARE allows fallback, while generic SecurityException hard-stops!
        val route1 = PocketHttp.Endpoint(privateLan, "lan")
        val route2 = PocketHttp.Endpoint("https://home.example.test", "direct_mtls")
        val visited = mutableListOf<String>()
        val ok = PocketHttpExchange.requestRoutes(
            listOf(route1, route2),
            "POST",
            BooleanSupplier { true },
            PocketHttpExchange.EndpointCall { ep ->
                visited.add(ep.baseUrl)
                if (ep === route1) {
                    PocketHttpExchange.beforeRequest("POST", PocketHttp.RequestStage.PREPARE) {
                        throw ExplicitBindRefusedException("VPN revoked bypass mid-session")
                    }
                }
                JSONObject().put("ok", true)
            },
            BiConsumer { _, _ -> fail("No receipt lookup expected") },
        )
        assertTrue(ok.getBoolean("ok"))
        assertEquals(listOf(route1.baseUrl, route2.baseUrl), visited)

        // Subtest E: PocketAttachmentClient.uploadDirectAcrossRoutes MUST NOT retransmit after getOutputStream() starts!
        val direct1 = PocketHttp.Endpoint(privateLan, "lan")
        val direct2 = PocketHttp.Endpoint("https://home.example.test", "direct_mtls")
        val uploadAttempts = mutableListOf<String>()
        assertThrows(IOException::class.java) {
            PocketAttachmentClient.uploadDirectAcrossRoutes(
                listOf(direct1, direct2),
                "image/png",
                "shot.png",
                "codex:1",
                byteArrayOf(1, 2, 3, 4),
                { ep ->
                    uploadAttempts.add(ep.baseUrl)
                    object : HttpURLConnection(URL(ep.baseUrl + "/api/attachments")) {
                        override fun connect() {}
                        override fun disconnect() {}
                        override fun usingProxy(): Boolean = false
                        override fun getOutputStream(): ByteArrayOutputStream = object : ByteArrayOutputStream() {
                            override fun write(b: ByteArray) {
                                throw IOException("Reset mid-body")
                            }
                        }
                    }
                },
                { fail("Must not succeed") },
            )
        }
        assertEquals("Post-write failure must never retransmit binary POST to second route", listOf(direct1.baseUrl), uploadAttempts)
    }

    @Test
    fun b0_5_vpnAlwaysOnTransitionsStickyNegativeCacheSelectiveInvalidationAndAddressFamilies() {
        val homeGwId = "66666666-6666-4666-8666-666666666666"
        val privateLan = "http://192." + "168.1.6:8899"

        // 1. Company Wi-Fi + VPN ON: auto returns remote at 0ms; sticky NEGATIVE_UNREACHABLE survives clearRouteCooldowns & DEFAULT_OR_VPN_CHANGED!
        val corpSnap = wifiSnapshot(
            gen = 70L,
            wifiHandle = 3001L,
            defaultHandle = 4001L,
            vpnActive = true,
            subnetOctets = byteArrayOf(10, 20, 0, 0),
        )
        LocalWifiTracker.setTestSnapshotForTests(corpSnap)
        val probeAttempts = AtomicInteger(0)
        LanAdmissionController.configureForTests(
            testOpener = object : BoundConnectionOpener {
                override fun open(
                    url: String, mode: LanBindingMode, network: Network?, networkHandle: Long, connectTimeoutMs: Int, readTimeoutMs: Int
                ): HttpURLConnection {
                    probeAttempts.incrementAndGet()
                    throw IOException("Company Wi-Fi cannot reach home subnet")
                }
            },
            requireRealNetwork = false,
        )
        val store = InMemoryRouteStore(
            "travel-host",
            mapOf(
                "net_mode" to "auto",
                "host_gateway_id" to homeGwId,
                "lan_base" to privateLan,
                "public_base" to "https://home.example.test",
                "app_key" to "secret-home-key-12345",
                // Also verify stale removed last_good_base is NOT resurrected.
                "last_good_base" to "http://192.168.99.99:8899",
                "last_good_channel" to "lan",
            ),
        )
        assertFalse(PocketHttpRouting.candidateEndpoints(store).any { it.baseUrl == "http://192.168.99.99:8899" })

        val immediateRoutes = PocketHttpRouting.orderedCandidatesForRequest(null, store)
        assertEquals(listOf("https://home.example.test"), immediateRoutes.map { it.baseUrl })

        // Wait for single coalesced probe to finish and become sticky NEGATIVE_UNREACHABLE.
        val corpOutcome = LanAdmissionController.awaitAdmission(null, store, privateLan)
        assertEquals(LanAdmissionState.NEGATIVE_UNREACHABLE, corpOutcome.state)
        assertEquals(1, probeAttempts.get())

        // clearRouteCooldowns() and DEFAULT_OR_VPN_CHANGED MUST NOT reset sticky NEGATIVE_UNREACHABLE!
        PocketHttpRouting.clearRouteCooldowns()
        LocalWifiTracker.setTestSnapshotForTests(
            corpSnap.copy(defaultNetworkHandle = 4002L, vpnActive = false, defaultProxyGeneration = 2L),
            LocalTopologyEvent.DEFAULT_OR_VPN_CHANGED,
        )
        val again = LanAdmissionController.awaitAdmission(null, store, privateLan)
        assertEquals(LanAdmissionState.NEGATIVE_UNREACHABLE, again.state)
        assertEquals("Sticky negative cache must make 0 repeat probes on same Wi-Fi generation", 1, probeAttempts.get())

        // 2. Arriving home (gen 70 -> gen 71) while VPN stays ON -> admits POSITIVE_BYPASS & triggers SSE switch!
        LocalGatewayFixture(homeGwId).use { homeGw ->
            LanAdmissionController.configureForTests(
                testOpener = redirectingOpener({ _, _, _ -> homeGw.port }),
                requireRealNetwork = false,
            )
            LocalWifiTracker.setTestSnapshotForTests(
                wifiSnapshot(gen = 71L, wifiHandle = 3002L, defaultHandle = 4002L, vpnActive = true),
                LocalTopologyEvent.LOCAL_CHANGED,
            )
            val homeOutcome = LanAdmissionController.awaitAdmission(null, store, privateLan)
            assertEquals(LanAdmissionState.POSITIVE_BYPASS, homeOutcome.state)
            assertTrue(homeOutcome.binding!!.isBypassedOverVpn())
            assertTrue(
                PocketHttpRouting.shouldSwitchStreamToFasterRoute(
                    store,
                    PocketHttp.Endpoint("https://home.example.test", "direct_mtls"),
                ),
            )
            // Blocked network must be excluded from selection.
            val blockedSnap = wifiSnapshot(gen = 72L, wifiHandle = 3003L, blocked = true)
            assertFalse(blockedSnap.hasUsableLocalNetwork())
            assertNull(blockedSnap.selectLocalNetworkFor(privateLan))
        }

        // 3. DEFAULT_NET success NEVER reports isBypassedOverVpn == true and invalidates on default handle/proxy change.
        LanAdmissionController.resetAllForTests()
        LocalGatewayFixture(homeGwId).use { homeGw ->
            val snapDef = wifiSnapshot(gen = 80L, wifiHandle = 3010L, defaultHandle = 4010L, vpnActive = true, defaultProxyGen = 1L)
            LocalWifiTracker.setTestSnapshotForTests(snapDef)
            LanAdmissionController.configureForTests(
                testOpener = redirectingOpener(
                    portForUrl = { _, _, _ -> homeGw.port },
                    beforeOpen = { _, mode, _ ->
                        if (mode == LanBindingMode.WIFI_BYPASS) throw ExplicitBindRefusedException("VPN strict")
                    },
                ),
                requireRealNetwork = false,
            )
            val defOutcome = LanAdmissionController.awaitAdmission(null, store, privateLan)
            assertEquals(LanAdmissionState.POSITIVE_DEFAULT, defOutcome.state)
            assertFalse("DEFAULT_NET must NEVER be labeled VPN-bypassed", defOutcome.binding!!.isBypassedOverVpn())
            // Proxy/default change invalidates POSITIVE_DEFAULT!
            LocalWifiTracker.setTestSnapshotForTests(
                snapDef.copy(defaultProxyGeneration = 2L),
                LocalTopologyEvent.DEFAULT_OR_VPN_CHANGED,
            )
            assertNull(LanAdmissionController.peekAdmittedBinding(null, store, privateLan))
        }

        // 4. Repeated syncCanonicalGatewayId with identical ID MUST NOT bump pairingVersion.
        val vBefore = PocketHttpRouting.pairingVersion(store)
        PocketHttpRouting.syncCanonicalGatewayId(store, homeGwId, true)
        assertEquals(vBefore, PocketHttpRouting.pairingVersion(store))

        // 5. Full address family classification aligned with PocketHttpTls.
        for (priv in listOf(
            "http://10.0.0.6:8899",
            "http://172.16.4.2:8899",
            "http://192.168.50.6:8899",
            "http://169.254.1.5:8899",
            "http://[fc00::1]:8899",
            "http://[fd12:3456:789a::1]:8899",
            "http://[fe80::1%25wlan0]:8899",
            "http://my-desktop.local:8899",
        )) {
            assertTrue("Expected private LAN: $priv", PocketHttpRouting.isPrivateLanUrl(priv))
        }
        for (nonPriv in listOf(
            "http://127.0.0.1:8899",
            "http://localhost:8899",
            "http://[::1]:8899",
            "http://100.91.206.59:8899",
            "https://pc.tail1234.ts.net",
            "http://[fd7a:115c:a1e0::1234]:8899",
            "https://gateway.example.com",
        )) {
            assertFalse("Expected non-private URL: $nonPriv", PocketHttpRouting.isPrivateLanUrl(nonPriv))
        }
    }
}
