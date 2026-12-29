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

    @Test
    fun b0_6_legacyTailscaleInLanBaseMigratesCleanlyAndFallbackAdmitsHomeLanAfterRemoteFailure() {
        val homeGwId = "77777777-7777-4777-8777-777777777777"
        val defaultLan = "http://192.168.50.6:8899"
        val defaultPub = "https://home.example.test:18899/p-test"
        val legacyTs = "https://desktop-test.tail1234.ts.net"

        // 1. Default host with legacy Tailscale saved in lan_base + manual "lan" mode migrates seamlessly.
        val legacyHome = InMemoryRouteStore(
            "default",
            mapOf(
                "net_mode" to "lan",
                "lan_base" to legacyTs,
                "tailscale_base" to "",
                "public_base" to defaultPub,
                "app_key" to "secret-home-key-12345",
                "last_good_base" to legacyTs,
                "last_good_channel" to "lan",
                "gateway_id|lan|$legacyTs" to homeGwId,
            ),
        )
        assertTrue(PocketHttpRouting.migrateLegacyTailscaleInLanBase(legacyHome, defaultLan, defaultPub))
        assertEquals(legacyTs, legacyHome.get("tailscale_base", ""))
        assertEquals(defaultLan, legacyHome.get("lan_base", ""))
        assertEquals("auto", legacyHome.get("net_mode", ""))
        assertEquals(homeGwId, legacyHome.get("host_gateway_id", ""))
        assertEquals("", legacyHome.get("last_good_base", ""))
        assertEquals("1", legacyHome.get("legacy_ts_lan_migrated_v1", ""))
        assertEquals(1L, PocketHttpRouting.pairingVersion(legacyHome))
        // Second call MUST be a pure idempotent no-op.
        assertFalse(PocketHttpRouting.migrateLegacyTailscaleInLanBase(legacyHome, defaultLan, defaultPub))
        assertEquals(1L, PocketHttpRouting.pairingVersion(legacyHome))

        // 1b. Distinct existing tailscale_base is NEVER silently clobbered.
        val distinctBoth = InMemoryRouteStore(
            "default",
            mapOf(
                "net_mode" to "auto",
                "lan_base" to "https://a.tail1234.ts.net",
                "tailscale_base" to "https://b.tail1234.ts.net",
            ),
        )
        assertFalse(PocketHttpRouting.migrateLegacyTailscaleInLanBase(distinctBoth, defaultLan, defaultPub))
        assertEquals("https://a.tail1234.ts.net", distinctBoth.get("lan_base", ""))
        assertEquals("https://b.tail1234.ts.net", distinctBoth.get("tailscale_base", ""))

        // 2. Non-default host (e.g. workstation) migrates Tailscale to tailscale_base and NEVER injects home LAN IP.
        val workstation = InMemoryRouteStore(
            "workstation-uuid-1",
            mapOf(
                "net_mode" to "lan",
                "lan_base" to "https://workstation.tail1234.ts.net",
                "tailscale_base" to "",
            ),
        )
        assertTrue(PocketHttpRouting.migrateLegacyTailscaleInLanBase(workstation, "", ""))
        assertEquals("https://workstation.tail1234.ts.net", workstation.get("tailscale_base", ""))
        assertEquals("", workstation.get("lan_base", ""))
        assertEquals("lan", workstation.get("net_mode", ""))

        // 3. ConnectionSettingsDraft preserves, validates, and clears tailscaleBase independently of lanBase.
        val baseDraft = ConnectionSettingsDraft(
            mode = "auto",
            publicBase = defaultPub,
            lanBase = defaultLan,
            relayBase = "",
            invite = "",
            appKey = "secret-home-key-12345",
            tailscaleBase = legacyTs,
        )
        assertEquals("https://pc2.tail1234.ts.net", baseDraft.copy(tailscaleBase = " https://pc2.tail1234.ts.net/ ").accepted(baseDraft).tailscaleBase)
        assertEquals("", baseDraft.copy(tailscaleBase = "   ").accepted(baseDraft).tailscaleBase)
        assertEquals(legacyTs, baseDraft.copy(tailscaleBase = "http://not-private.example.com").accepted(baseDraft).tailscaleBase)
        assertTrue(
            ConnectionSettingsDraft("auto", "", "", "", "", "", legacyTs).hasEndpoint
        )

        // 4. Auto mode fallback: after all non-private remotes fail at home, coalesces onto admitted private LAN.
        LocalGatewayFixture(gatewayId = homeGwId).use { homeGw ->
            LocalWifiTracker.setTestSnapshotForTests(wifiSnapshot(gen = 80L, vpnActive = true))
            LanAdmissionController.configureForTests(
                testOpener = redirectingOpener(portForUrl = { _, _, _ -> homeGw.port }),
                requireRealNetwork = false,
            )
            val startVer = PocketHttpRouting.pairingVersion(legacyHome)
            val startGw = PocketHttpRouting.expectedGatewayId(legacyHome)
            // Initial remote-first list returns [tailscale, public] without waiting for LAN.
            val initial = PocketHttpRouting.orderedCandidatesForRequest(null, legacyHome)
            assertEquals(listOf(legacyTs, defaultPub), initial.map { it.baseUrl })
            // If first round already included a private LAN or was empty, fallback MUST return empty.
            assertTrue(PocketHttpRouting.awaitFallbackPrivateLanCandidates(null, legacyHome, emptyList(), startVer, startGw).isEmpty())
            assertTrue(
                PocketHttpRouting.awaitFallbackPrivateLanCandidates(
                    null,
                    legacyHome,
                    listOf(PocketHttp.Endpoint(defaultLan, "lan")),
                    startVer,
                    startGw,
                ).isEmpty(),
            )
            // If pairingVersion changed mid-request, fallback MUST abandon cleanly.
            assertTrue(
                PocketHttpRouting.awaitFallbackPrivateLanCandidates(null, legacyHome, initial, startVer + 99L, startGw).isEmpty(),
            )
            // After all remote routes fail, fallback awaits/coalesces single-flight LAN admission and returns bound home LAN!
            val fallback = PocketHttpRouting.awaitFallbackPrivateLanCandidates(null, legacyHome, initial, startVer, startGw)
            assertEquals(1, fallback.size)
            assertEquals(defaultLan, fallback[0].baseUrl)
            assertNotNull(fallback[0].lanBinding)
            assertTrue(fallback[0].isLanBypassedOverVpn())
            assertEquals(defaultLan, legacyHome.get("last_good_base", ""))
            assertEquals("lan", legacyHome.get("last_good_channel", ""))
        }

        // 5. Company Wi-Fi sticky negative: fallback returns empty in 0ms without re-probing.
        LanAdmissionController.resetAllForTests()
        LocalWifiTracker.setTestSnapshotForTests(wifiSnapshot(gen = 81L, wifiHandle = 8101L, vpnActive = true))
        val probes = AtomicInteger(0)
        LanAdmissionController.configureForTests(
            testOpener = object : BoundConnectionOpener {
                override fun open(
                    url: String, mode: LanBindingMode, network: Network?, networkHandle: Long, connectTimeoutMs: Int, readTimeoutMs: Int
                ): HttpURLConnection {
                    probes.incrementAndGet()
                    throw java.net.ConnectException("Unreachable on company Wi-Fi")
                }
            },
            requireRealNetwork = false,
        )
        val remoteOnly = listOf(PocketHttp.Endpoint(legacyTs, "lan"), PocketHttp.Endpoint(defaultPub, "direct_mtls"))
        val curVer = PocketHttpRouting.pairingVersion(legacyHome)
        val curGw = PocketHttpRouting.expectedGatewayId(legacyHome)
        val firstFail = PocketHttpRouting.awaitFallbackPrivateLanCandidates(null, legacyHome, remoteOnly, curVer, curGw)
        assertTrue(firstFail.isEmpty())
        val probesAfterFirst = probes.get()
        assertTrue(probesAfterFirst >= 1)
        val secondFail = PocketHttpRouting.awaitFallbackPrivateLanCandidates(null, legacyHome, remoteOnly, curVer, curGw)
        assertTrue(secondFail.isEmpty())
        assertEquals("Sticky negative cache must prevent repeat probes on fallback", probesAfterFirst, probes.get())

        // 6. Non-default host missing lan_base/public_base keys MUST NOT inherit default host's BuildConfigLocal URLs.
        val sparseWorkstation = InMemoryRouteStore("workstation-uuid-sparse", mapOf("net_mode" to "auto"))
        assertTrue(PocketHttpRouting.candidateEndpoints(sparseWorkstation).isEmpty())
    }

    @Test
    fun b0_7_exchangeHardStopsSecurityAnd4xxAndPreservesReadFailureChainAcrossLanFallback() {
        val remote = PocketHttp.Endpoint("https://remote.example.test", "direct_mtls")
        val homeLan = PocketHttp.Endpoint("http://192.168.50.6:8899", "lan")

        // 1. Raw GET SSLException and generic SecurityException hard-stop inside getAcrossRoutes & requestRoutes (NEVER fall back to LAN!).
        for (hardErr in listOf(
            javax.net.ssl.SSLHandshakeException("TLS mismatch"),
            SecurityException("Generic security failure"),
        )) {
            val fallbackCalled = AtomicInteger(0)
            assertThrows(hardErr.javaClass) {
                PocketHttpExchange.getAcrossRoutes(
                    null,
                    listOf(remote),
                    "/api/agents/sessions",
                    false,
                    PocketHttpExchange.EndpointCall { throw hardErr },
                    java.util.function.Predicate { false },
                    java.util.function.Consumer {},
                    PocketHttpExchange.FallbackEndpointsSupplier {
                        fallbackCalled.incrementAndGet()
                        listOf(homeLan)
                    },
                )
            }
            assertEquals("getAcrossRoutes must NOT invoke LAN fallback on ${hardErr.javaClass.simpleName}", 0, fallbackCalled.get())

            assertThrows(hardErr.javaClass) {
                PocketHttpExchange.requestRoutes(
                    null,
                    listOf(remote),
                    "GET",
                    BooleanSupplier { true },
                    PocketHttpExchange.EndpointCall { throw hardErr },
                    BiConsumer { _, _ -> fail("No receipt lookup on GET") },
                    PocketHttpExchange.FallbackEndpointsSupplier {
                        fallbackCalled.incrementAndGet()
                        listOf(homeLan)
                    },
                )
            }
            assertEquals("requestRoutes(GET) must NOT invoke LAN fallback on ${hardErr.javaClass.simpleName}", 0, fallbackCalled.get())
        }

        // 2. Write /m/v1 probe HTTP 429 (with beforeRequest=PROBE) MUST hard-stop and NEVER fail over to second route or LAN fallback!
        val probe429 = PocketHttp.ApiError(
            429,
            JSONObject().put("code", "RATE_LIMITED").put("message", "Too many probes"),
            false,
            "direct_mtls",
        ).during(PocketHttp.RequestStage.PROBE)
        val writeFallbackCalled = AtomicInteger(0)
        val visitedWrite = mutableListOf<String>()
        val err429 = assertThrows(PocketHttp.ApiError::class.java) {
            PocketHttpExchange.requestRoutes(
                null,
                listOf(remote, PocketHttp.Endpoint("https://second.example.test", "lan")),
                "POST",
                BooleanSupplier { true },
                PocketHttpExchange.EndpointCall { ep ->
                    visitedWrite.add(ep.baseUrl)
                    throw probe429
                },
                BiConsumer { _, _ -> fail("No receipt lookup for 429 probe") },
                PocketHttpExchange.FallbackEndpointsSupplier {
                    writeFallbackCalled.incrementAndGet()
                    listOf(homeLan)
                },
            )
        }
        assertEquals(429, err429.status)
        assertEquals(listOf(remote.baseUrl), visitedWrite)
        assertEquals(0, writeFallbackCalled.get())

        // 3. Remote DNS/timeout -> fallback LAN returns HTTP 404 MUST preserve earlierRouteFailed=true and suppressed=[remoteErr]!
        val remoteTimeout = java.net.SocketTimeoutException("Remote timed out")
        val lan404 = PocketHttp.ApiError(404, JSONObject().put("code", "OPERATION_NOT_FOUND"))
        val read404 = assertThrows(PocketHttp.ApiError::class.java) {
            PocketHttpExchange.requestRoutes(
                null,
                listOf(remote),
                "GET",
                BooleanSupplier { true },
                PocketHttpExchange.EndpointCall { ep ->
                    if (ep === remote) throw remoteTimeout else throw lan404
                },
                BiConsumer { _, _ -> fail("No receipt lookup on GET") },
                PocketHttpExchange.FallbackEndpointsSupplier { listOf(homeLan) },
            )
        }
        assertTrue("earlierRouteFailed must remain true across fallback", read404.earlierRouteFailed)
        assertEquals(1, read404.suppressed.size)
        assertEquals(remoteTimeout, read404.suppressed[0])

        val get404 = assertThrows(PocketHttp.ApiError::class.java) {
            PocketHttpExchange.getAcrossRoutes(
                null,
                listOf(remote),
                "/api/agents/sessions",
                false,
                PocketHttpExchange.EndpointCall { ep ->
                    if (ep === remote) throw remoteTimeout else throw PocketHttp.ApiError(404, JSONObject().put("code", "NOT_FOUND"))
                },
                java.util.function.Predicate { false },
                java.util.function.Consumer {},
                PocketHttpExchange.FallbackEndpointsSupplier { listOf(homeLan) },
            )
        }
        assertTrue("getAcrossRoutes earlierRouteFailed must remain true across fallback", get404.earlierRouteFailed)
        assertEquals(1, get404.suppressed.size)
        assertEquals(remoteTimeout, get404.suppressed[0])

        // 4. pingSingleEndpoint marks HTTP 401/403/407 as hardFailure=true so pingAnyHealthyEndpoint stops without masking!
        LocalGatewayFixture(gatewayId = "88888888-8888-4888-8888-888888888888", authStatusOverride = 401).use { deniedGw ->
            val deniedEp = PocketHttp.Endpoint("http://127.0.0.1:${deniedGw.port}", "lan")
            val pingRes = PocketHttpRouting.pingSingleEndpoint(null, null, deniedEp, 1500, 1500)
            assertFalse(pingRes.ok)
            assertTrue("HTTP 401 ping must be marked hardFailure", pingRes.hardFailure)
            assertEquals("HTTP 401", pingRes.error)
        }

        // 5. Tailscale (.ts.net with channel="lan") + "Read timed out" MUST fall back to admitted private LAN,
        // while true private LAN + "Read timed out" still hard-stops!
        val tsRemote = PocketHttp.Endpoint("https://desktop-test.tail1234.ts.net", "lan")
        val readTimedOut = java.net.SocketTimeoutException("Read timed out")
        val tsGetFallbackCalls = AtomicInteger(0)
        val tsGetOk = PocketHttpExchange.getAcrossRoutes(
            null,
            listOf(tsRemote),
            "/api/agents/sessions",
            false,
            PocketHttpExchange.EndpointCall { ep ->
                if (ep === tsRemote) throw readTimedOut else "ok-lan"
            },
            java.util.function.Predicate { false },
            java.util.function.Consumer {},
            PocketHttpExchange.FallbackEndpointsSupplier {
                tsGetFallbackCalls.incrementAndGet()
                listOf(homeLan)
            },
        )
        assertEquals("ok-lan", tsGetOk)
        assertEquals(1, tsGetFallbackCalls.get())

        val tsReqFallbackCalls = AtomicInteger(0)
        val tsReqOk = PocketHttpExchange.requestRoutes(
            null,
            listOf(tsRemote),
            "GET",
            BooleanSupplier { true },
            PocketHttpExchange.EndpointCall { ep ->
                if (ep === tsRemote) throw readTimedOut else JSONObject().put("ok", true)
            },
            BiConsumer { _, _ -> fail("No receipt lookup on GET") },
            PocketHttpExchange.FallbackEndpointsSupplier {
                tsReqFallbackCalls.incrementAndGet()
                listOf(homeLan)
            },
        )
        assertTrue(tsReqOk.getBoolean("ok"))
        assertEquals(1, tsReqFallbackCalls.get())

        val privReadTimeoutFallback = AtomicInteger(0)
        assertThrows(java.net.SocketTimeoutException::class.java) {
            PocketHttpExchange.requestRoutes(
                null,
                listOf(homeLan),
                "GET",
                BooleanSupplier { true },
                PocketHttpExchange.EndpointCall { throw readTimedOut },
                BiConsumer { _, _ -> fail("No receipt lookup on GET") },
                PocketHttpExchange.FallbackEndpointsSupplier {
                    privReadTimeoutFallback.incrementAndGet()
                    listOf(tsRemote)
                },
            )
        }
        assertEquals("True private LAN Read timed out must still stop without fallback", 0, privReadTimeoutFallback.get())

        // 6. stampGateway header/body UUID mismatch (GatewayIdentityMismatchException) hard-stops BOTH GET loops with 0 fallback!
        val mismatchConn = object : HttpURLConnection(URL("https://desktop-test.tail1234.ts.net/api/agents/sessions")) {
            override fun connect() {}
            override fun disconnect() {}
            override fun usingProxy(): Boolean = false
            override fun getHeaderField(name: String?): String? =
                if ("X-Pocket-Gateway-Id".equals(name, ignoreCase = true)) "11111111-1111-4111-8111-111111111111" else null
        }
        val mismatchBody = JSONObject().put("gatewayId", "22222222-2222-4222-8222-222222222222")
        val mismatchFallback = AtomicInteger(0)
        assertThrows(PocketHttp.GatewayIdentityMismatchException::class.java) {
            PocketHttpExchange.getAcrossRoutes(
                null,
                listOf(tsRemote),
                "/api/agents/sessions",
                false,
                PocketHttpExchange.EndpointCall {
                    PocketHttpRouting.stampGateway("/api/agents/sessions", mismatchConn, mismatchBody)
                    "unreachable"
                },
                java.util.function.Predicate { false },
                java.util.function.Consumer {},
                PocketHttpExchange.FallbackEndpointsSupplier {
                    mismatchFallback.incrementAndGet()
                    listOf(homeLan)
                },
            )
        }
        assertThrows(PocketHttp.GatewayIdentityMismatchException::class.java) {
            PocketHttpExchange.requestRoutes(
                null,
                listOf(tsRemote),
                "GET",
                BooleanSupplier { true },
                PocketHttpExchange.EndpointCall {
                    PocketHttpRouting.stampGateway("/api/agents/sessions", mismatchConn, mismatchBody)
                    JSONObject()
                },
                BiConsumer { _, _ -> fail("No receipt lookup on GET") },
                PocketHttpExchange.FallbackEndpointsSupplier {
                    mismatchFallback.incrementAndGet()
                    listOf(homeLan)
                },
            )
        }
        assertEquals("Header/body gatewayId mismatch must hard-stop without fallback", 0, mismatchFallback.get())

        // 7. Post-write SSLException (no pre-request stage) MUST yield DELIVERY_UNCERTAIN + same-route receiptLookup (1x) and 0 fallback!
        val receiptCount = AtomicInteger(0)
        val postSslFallback = AtomicInteger(0)
        val postSslVisited = mutableListOf<String>()
        val uncertainSsl = assertThrows(PocketHttp.ApiError::class.java) {
            PocketHttpExchange.requestRoutes(
                null,
                listOf(remote, tsRemote),
                "POST",
                BooleanSupplier { true },
                PocketHttpExchange.EndpointCall { ep ->
                    postSslVisited.add(ep.baseUrl)
                    throw javax.net.ssl.SSLException("Connection reset during post-write response read")
                },
                BiConsumer { ep, apiErr ->
                    assertEquals(remote.baseUrl, ep.baseUrl)
                    assertEquals("DELIVERY_UNCERTAIN", apiErr.code)
                    receiptCount.incrementAndGet()
                },
                PocketHttpExchange.FallbackEndpointsSupplier {
                    postSslFallback.incrementAndGet()
                    listOf(homeLan)
                },
            )
        }
        assertEquals("DELIVERY_UNCERTAIN", uncertainSsl.code)
        assertEquals(listOf(remote.baseUrl), postSslVisited)
        assertEquals("Post-write SSLException must trigger same-route receiptLookup once", 1, receiptCount.get())
        assertEquals("Post-write SSLException must never fall back to LAN", 0, postSslFallback.get())
    }

    @Test
    fun b0_8_fastTailscaleToHomeLanHandoffAndPreemptionSafety() {
        val homeGwId = "99999999-9999-4999-8999-999999999999"
        val homeLan = "http://192.168.1.6:8899"
        val tsRemote = "https://desktop-home.tail1234.ts.net"
        val pubRemote = "https://home.example.test:18899/p-test"

        // 1. Home Wi-Fi + Tailscale OFF (!vpnActive): immediately admits LAN without dialing dead Tailscale!
        LocalGatewayFixture(homeGwId).use { homeGw ->
            LocalWifiTracker.setTestSnapshotForTests(
                wifiSnapshot(gen = 101L, wifiHandle = 9101L, defaultHandle = 9101L, vpnActive = false)
            )
            LanAdmissionController.configureForTests(
                testOpener = redirectingOpener({ _, _, _ -> homeGw.port }),
                requireRealNetwork = false,
            )
            val store = InMemoryRouteStore(
                "home-handoff-off",
                mapOf(
                    "net_mode" to "auto",
                    "host_gateway_id" to homeGwId,
                    "lan_base" to homeLan,
                    "tailscale_base" to tsRemote,
                    "public_base" to pubRemote,
                    "last_good_base" to tsRemote,
                    "last_good_channel" to "lan",
                    "app_key" to "secret-home-key-12345",
                ),
            )
            val routes = PocketHttpRouting.orderedCandidatesForRequest(null, store)
            assertEquals(homeLan, routes.first().baseUrl)
            assertNotNull(routes.first().lanBinding)
        }

        // 2. Home Wi-Fi + Clash VPN ON (vpnActive=true, matching 192.168.1.0/24 subnet): bounded head-start admits LAN immediately!
        LanAdmissionController.resetAllForTests()
        LocalGatewayFixture(homeGwId).use { homeGw ->
            LocalWifiTracker.setTestSnapshotForTests(
                wifiSnapshot(
                    gen = 102L,
                    wifiHandle = 9102L,
                    defaultHandle = 9202L,
                    vpnActive = true,
                    subnetOctets = byteArrayOf(192.toByte(), 168.toByte(), 1, 0),
                )
            )
            LanAdmissionController.configureForTests(
                testOpener = redirectingOpener({ _, _, _ -> homeGw.port }),
                requireRealNetwork = false,
            )
            val store = InMemoryRouteStore(
                "home-handoff-clash",
                mapOf(
                    "net_mode" to "auto",
                    "host_gateway_id" to homeGwId,
                    "lan_base" to homeLan,
                    "tailscale_base" to tsRemote,
                    "last_good_base" to tsRemote,
                    "last_good_channel" to "lan",
                    "app_key" to "secret-home-key-12345",
                ),
            )
            val routes = PocketHttpRouting.orderedCandidatesForRequest(null, store)
            assertEquals(homeLan, routes.first().baseUrl)
            assertNotNull(routes.first().lanBinding)
            assertTrue(routes.first().isLanBypassedOverVpn())
        }

        // 3. Company Wi-Fi with coincidentally matching 192.168.1.0/24 subnet + slow/unreachable LAN + Tailscale ON:
        //    First call bounds wait at <=350ms, falls through to Tailscale, background finishes sticky NEGATIVE, 2nd call = 0ms & 0 extra probes!
        LanAdmissionController.resetAllForTests()
        val slowEnter = CountDownLatch(1)
        val slowRelease = CountDownLatch(1)
        val slowProbes = AtomicInteger(0)
        LocalWifiTracker.setTestSnapshotForTests(
            wifiSnapshot(
                gen = 103L,
                wifiHandle = 9103L,
                defaultHandle = 9203L,
                vpnActive = true,
                subnetOctets = byteArrayOf(192.toByte(), 168.toByte(), 1, 0),
            )
        )
        LanAdmissionController.configureForTests(
            testOpener = object : BoundConnectionOpener {
                override fun open(
                    url: String, mode: LanBindingMode, network: Network?, networkHandle: Long, connectTimeoutMs: Int, readTimeoutMs: Int
                ): HttpURLConnection {
                    slowProbes.incrementAndGet()
                    slowEnter.countDown()
                    slowRelease.await(3, TimeUnit.SECONDS)
                    throw java.net.ConnectException("Unreachable on matching-subnet office Wi-Fi")
                }
            },
            requireRealNetwork = false,
        )
        val officeMatchingStore = InMemoryRouteStore(
            "office-matching-subnet",
            mapOf(
                "net_mode" to "auto",
                "host_gateway_id" to homeGwId,
                "lan_base" to homeLan,
                "tailscale_base" to tsRemote,
                "last_good_base" to tsRemote,
                "last_good_channel" to "lan",
                "app_key" to "secret-home-key-12345",
            ),
        )
        val t0 = System.nanoTime()
        val firstOfficeRoutes = PocketHttpRouting.orderedCandidatesForRequest(null, officeMatchingStore)
        val firstElapsedMs = (System.nanoTime() - t0) / 1_000_000L
        assertEquals(listOf(tsRemote), firstOfficeRoutes.map { it.baseUrl })
        assertTrue("Bounded head-start must stay well below 1800ms budget (was ${firstElapsedMs}ms)", firstElapsedMs < 1200L)
        assertTrue(slowEnter.await(2, TimeUnit.SECONDS))
        slowRelease.countDown()
        val negOutcome = LanAdmissionController.awaitAdmission(null, officeMatchingStore, homeLan)
        assertEquals(LanAdmissionState.NEGATIVE_UNREACHABLE, negOutcome.state)
        assertEquals(1, slowProbes.get())
        // 2nd call hits sticky negative cache in 0ms with 0 additional probes.
        val t1 = System.nanoTime()
        val secondOfficeRoutes = PocketHttpRouting.orderedCandidatesForRequest(null, officeMatchingStore)
        val secondElapsedMs = (System.nanoTime() - t1) / 1_000_000L
        assertEquals(listOf(tsRemote), secondOfficeRoutes.map { it.baseUrl })
        assertTrue("Cached negative must return immediately (was ${secondElapsedMs}ms)", secondElapsedMs < 100L)
        assertEquals(1, slowProbes.get())

        // 4. Company Wi-Fi with VPN OFF (!vpnActive): unreachable LAN -> dead Tailscale demoted behind public_base!
        LanAdmissionController.resetAllForTests()
        LocalWifiTracker.setTestSnapshotForTests(
            wifiSnapshot(
                gen = 104L,
                wifiHandle = 9104L,
                defaultHandle = 9104L,
                vpnActive = false,
                subnetOctets = byteArrayOf(10, 20, 0, 0),
            )
        )
        LanAdmissionController.configureForTests(
            testOpener = object : BoundConnectionOpener {
                override fun open(
                    url: String, mode: LanBindingMode, network: Network?, networkHandle: Long, connectTimeoutMs: Int, readTimeoutMs: Int
                ): HttpURLConnection {
                    throw java.net.ConnectException("No home gateway on office Wi-Fi")
                }
            },
            requireRealNetwork = false,
        )
        val officeNoVpnStore = InMemoryRouteStore(
            "office-no-vpn",
            mapOf(
                "net_mode" to "auto",
                "host_gateway_id" to homeGwId,
                "lan_base" to homeLan,
                "tailscale_base" to tsRemote,
                "public_base" to pubRemote,
                "last_good_base" to tsRemote,
                "last_good_channel" to "lan",
                "app_key" to "secret-home-key-12345",
            ),
        )
        val demoted = PocketHttpRouting.orderedCandidatesForRequest(null, officeNoVpnStore)
        assertEquals(listOf(pubRemote, tsRemote), demoted.map { it.baseUrl })

        // 5. Mid-dial Tailscale preemption inserts admitted LAN immediately at i+1 (BEFORE public_base) for GET & pre-send POST!
        val tsEp = PocketHttp.Endpoint(tsRemote, "lan")
        val pubEp = PocketHttp.Endpoint(pubRemote, "direct_mtls")
        val lanEp = PocketHttp.Endpoint(homeLan, "lan")
        val getVisited = mutableListOf<String>()
        val getRes = PocketHttpExchange.getAcrossRoutes(
            null,
            listOf(tsEp, pubEp),
            "/api/agents/sessions",
            false,
            PocketHttpExchange.EndpointCall { ep ->
                getVisited.add(ep.baseUrl)
                if (ep === tsEp) throw PocketHttpExchange.TailscalePreemptedForLanException(IOException("disconnect"))
                "lan-fast-ok"
            },
            java.util.function.Predicate { false },
            java.util.function.Consumer {},
            PocketHttpExchange.FallbackEndpointsSupplier { listOf(lanEp) },
        )
        assertEquals("lan-fast-ok", getRes)
        assertEquals("Preempted GET must jump straight to LAN before public_base", listOf(tsRemote, homeLan), getVisited)

        val postVisited = mutableListOf<String>()
        val postRes = PocketHttpExchange.requestRoutes(
            null,
            listOf(tsEp, pubEp),
            "POST",
            BooleanSupplier { true },
            PocketHttpExchange.EndpointCall { ep ->
                postVisited.add(ep.baseUrl)
                if (ep === tsEp) {
                    PocketHttpExchange.beforeRequest("POST", PocketHttp.RequestStage.CONNECT) {
                        throw PocketHttpExchange.TailscalePreemptedForLanException(IOException("disconnect"))
                    }
                }
                JSONObject().put("ok", true)
            },
            BiConsumer { _, _ -> fail("Pre-send CONNECT preemption must never invoke receiptLookup") },
            PocketHttpExchange.FallbackEndpointsSupplier { listOf(lanEp) },
        )
        assertTrue(postRes.getBoolean("ok"))
        assertEquals("Pre-send POST preemption must jump straight to LAN before public_base", listOf(tsRemote, homeLan), postVisited)

        // 6. TailscalePreemptionGuard disconnects on matching host promotion & VPN drop, never after close().
        val disconnected = AtomicInteger(0)
        val fakeConn = object : HttpURLConnection(URL(tsRemote + "/api/health")) {
            override fun connect() {}
            override fun disconnect() { disconnected.incrementAndGet() }
            override fun usingProxy(): Boolean = false
        }
        val guardStore = InMemoryRouteStore("guard-host", mapOf("net_mode" to "auto"))
        val guard = PocketHttpExchange.TailscalePreemptionGuard.arm(guardStore, tsEp, fakeConn)
        LocalWifiTracker.setTestSnapshotForTests(
            wifiSnapshot(gen = 105L, wifiHandle = 9105L, defaultHandle = 9105L, vpnActive = false),
            LocalTopologyEvent.DEFAULT_OR_VPN_CHANGED,
        )
        assertTrue(guard.wasPreempted())
        assertEquals(1, disconnected.get())
        guard.close()
        // After close() (e.g. once POST getOutputStream starts), subsequent topology events NEVER disconnect!
        LocalWifiTracker.setTestSnapshotForTests(
            wifiSnapshot(gen = 106L, wifiHandle = 9106L, defaultHandle = 9106L, vpnActive = false),
            LocalTopologyEvent.DEFAULT_OR_VPN_CHANGED,
        )
        assertEquals(1, disconnected.get())

        // 7. isAlreadyOnSamePrivateLan must NEVER treat Tailscale (channel="lan", routeKind="tailscale") as already private LAN!
        assertFalse(
            isAlreadyOnSamePrivateLan(
                online = true,
                stale = false,
                observedRouteKind = "tailscale",
                observedBaseUrl = tsRemote,
                promotedLanUrl = homeLan,
            )
        )
        assertTrue(
            isAlreadyOnSamePrivateLan(
                online = true,
                stale = false,
                observedRouteKind = "lan",
                observedBaseUrl = "$homeLan/",
                promotedLanUrl = homeLan,
            )
        )
    }

    @Test
    fun b0_9_coldAuditRegressionsHardErrorsGuardRaceManualStreamAndSharedBudget() {
        val homeGwId = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
        val tsRemote = "https://home-pc.tail12345.ts.net"
        val homeLan1 = "http://192.168.1.6:8899"
        val homeLan2 = "https://192.168.1.7:8899"
        val tsEp = PocketHttp.Endpoint(tsRemote, "lan")
        val guardStore = InMemoryRouteStore("audit-guard-host", mapOf("net_mode" to "auto"))

        // 1. P0 regression: Preemption firing concurrently with 401/403/429/TLS/GatewayIdentityMismatch
        //    MUST NEVER mask the hard error as TailscalePreemptedForLanException!
        val fakeDisconnects = AtomicInteger(0)
        val probeConn = object : HttpURLConnection(URL("$tsRemote/api/health")) {
            override fun connect() {}
            override fun disconnect() { fakeDisconnects.incrementAndGet() }
            override fun usingProxy(): Boolean = false
        }
        val armedGuard = PocketHttpExchange.TailscalePreemptionGuard.arm(guardStore, tsEp, probeConn)
        LocalWifiTracker.setTestSnapshotForTests(
            wifiSnapshot(gen = 201L, wifiHandle = 9201L, defaultHandle = 9201L, vpnActive = false),
            LocalTopologyEvent.DEFAULT_OR_VPN_CHANGED,
        )
        assertTrue(armedGuard.wasPreempted())
        assertFalse(
            "HTTP 401 status must never be reported as preemption",
            PocketHttpExchange.shouldReportTailscalePreemption(armedGuard, 401, IOException("stream closed")),
        )
        assertFalse(
            "ApiError(401) must never be reported as preemption",
            PocketHttpExchange.shouldReportTailscalePreemption(
                armedGuard, 0, PocketHttp.ApiError(401, JSONObject().put("message", "unauthorized"), false, "lan"),
            ),
        )
        assertFalse(
            "ApiError(429) must never be reported as preemption",
            PocketHttpExchange.shouldReportTailscalePreemption(
                armedGuard, 429, PocketHttp.ApiError(429, JSONObject().put("message", "rate limited"), false, "lan"),
            ),
        )
        assertFalse(
            "GatewayIdentityMismatchException must never be reported as preemption",
            PocketHttpExchange.shouldReportTailscalePreemption(
                armedGuard, 200, PocketHttp.GatewayIdentityMismatchException("wrong gateway"),
            ),
        )
        assertFalse(
            "SSLHandshakeException must never be reported as preemption",
            PocketHttpExchange.shouldReportTailscalePreemption(
                armedGuard, 0, javax.net.ssl.SSLHandshakeException("cert mismatch"),
            ),
        )
        assertTrue(
            "Plain connect/socket interruption during preemption is still reported as preemption",
            PocketHttpExchange.shouldReportTailscalePreemption(armedGuard, 0, java.net.SocketException("Socket closed")),
        )
        armedGuard.close()

        // Real writeRequestBody behavior: TLS handshake failure during CONNECT concurrent with VPN drop
        // MUST surface SSLHandshakeException (hard stop), NOT TailscalePreemptedForLanException!
        val tlsConn = object : HttpURLConnection(URL("$tsRemote/api/agents/sessions/s1/messages")) {
            override fun connect() {
                LocalWifiTracker.setTestSnapshotForTests(
                    wifiSnapshot(gen = 202L, wifiHandle = 9202L, defaultHandle = 9202L, vpnActive = false),
                    LocalTopologyEvent.DEFAULT_OR_VPN_CHANGED,
                )
                throw javax.net.ssl.SSLHandshakeException("pinned cert mismatch")
            }
            override fun disconnect() {}
            override fun usingProxy(): Boolean = false
        }
        try {
            PocketHttpExchange.writeRequestBody(
                guardStore, tsEp, "POST", tlsConn, "{\"text\":\"hi\"}".toByteArray(), BooleanSupplier { true },
            )
            fail("Expected SSLHandshakeException wrapped in RequestNotForwarded")
        } catch (err: PocketHttp.RequestNotForwarded) {
            assertFalse("TLS failure must not become TailscalePreemptedForLanException", PocketHttpExchange.isTailscalePreempted(err))
            assertTrue("TLS failure must remain hard security error", PocketHttpExchange.isHardSecurityOrAuthError(err))
            assertTrue(err.cause is javax.net.ssl.SSLHandshakeException)
        }

        // 2. P1 #1 regression: Synchronized TailscalePreemptionGuard eliminates the armed-check-then-pause race.
        //    (a) If preemption callback enters disconnect() as connect() finishes, disarmAndCheckPreempted() waits
        //        for disconnect() to finish and aborts BEFORE getOutputStream() writes any bytes!
        val disconnectEntered = CountDownLatch(1)
        val allowDisconnectFinish = CountDownLatch(1)
        val bodyWritten = java.util.concurrent.atomic.AtomicBoolean(false)
        val raceDisconnects = AtomicInteger(0)
        val raceConn = object : HttpURLConnection(URL("$tsRemote/api/agents/sessions/s1/messages")) {
            override fun connect() {
                val t = Thread {
                    LocalWifiTracker.setTestSnapshotForTests(
                        wifiSnapshot(gen = 203L, wifiHandle = 9203L, defaultHandle = 9203L, vpnActive = false),
                        LocalTopologyEvent.DEFAULT_OR_VPN_CHANGED,
                    )
                }
                t.start()
                assertTrue(disconnectEntered.await(2, TimeUnit.SECONDS))
                // Release disconnect slightly later so disarmAndCheckPreempted() must wait on guard lock.
                Thread {
                    Thread.sleep(60L)
                    allowDisconnectFinish.countDown()
                }.start()
            }
            override fun disconnect() {
                raceDisconnects.incrementAndGet()
                disconnectEntered.countDown()
                allowDisconnectFinish.await(2, TimeUnit.SECONDS)
            }
            override fun getOutputStream(): java.io.OutputStream {
                bodyWritten.set(true)
                return java.io.ByteArrayOutputStream()
            }
            override fun usingProxy(): Boolean = false
        }
        try {
            PocketHttpExchange.writeRequestBody(
                guardStore, tsEp, "POST", raceConn, "{\"text\":\"race\"}".toByteArray(), BooleanSupplier { true },
            )
            fail("Expected pre-write TailscalePreemptedForLanException")
        } catch (err: PocketHttp.RequestNotForwarded) {
            assertTrue(PocketHttpExchange.isTailscalePreempted(err))
            assertFalse("getOutputStream must never run after in-flight preemption disconnect", bodyWritten.get())
            assertEquals(1, raceDisconnects.get())
        }

        //    (b) Once disarmAndCheckPreempted() returns false and getOutputStream() runs, no topology event can disconnect!
        val postWriteDisconnects = AtomicInteger(0)
        val outBuf = java.io.ByteArrayOutputStream()
        val safeWriteConn = object : HttpURLConnection(URL("$tsRemote/api/agents/sessions/s1/messages")) {
            override fun connect() {}
            override fun disconnect() { postWriteDisconnects.incrementAndGet() }
            override fun getOutputStream(): java.io.OutputStream {
                // Fire VPN drop while write body is in flight: guard is already atomically disarmed.
                LocalWifiTracker.setTestSnapshotForTests(
                    wifiSnapshot(gen = 204L, wifiHandle = 9204L, defaultHandle = 9204L, vpnActive = false),
                    LocalTopologyEvent.DEFAULT_OR_VPN_CHANGED,
                )
                return outBuf
            }
            override fun usingProxy(): Boolean = false
        }
        PocketHttpExchange.writeRequestBody(
            guardStore, tsEp, "POST", safeWriteConn, "{\"text\":\"safe\"}".toByteArray(), BooleanSupplier { true },
        )
        assertEquals(0, postWriteDisconnects.get())
        assertEquals("{\"text\":\"safe\"}", outBuf.toString("UTF-8"))

        // 3. P1 #2 regression: Manual Tailscale mode MUST NOT preempt SSE stream on VPN drop; auto mode DOES.
        val vpnDropSnap = wifiSnapshot(gen = 205L, wifiHandle = 9205L, defaultHandle = 9205L, vpnActive = false)
        val autoStore = InMemoryRouteStore("stream-auto", mapOf("net_mode" to "auto"))
        val manualLanStore = InMemoryRouteStore("stream-manual-lan", mapOf("net_mode" to "lan"))
        val manualPubStore = InMemoryRouteStore("stream-manual-pub", mapOf("net_mode" to "public"))
        val manualTsStore = InMemoryRouteStore("stream-manual-ts", mapOf("net_mode" to "tailscale"))
        assertTrue(
            PocketStreamClient.shouldPreemptTailscaleStreamOnVpnDrop(
                autoStore, null, tsEp, LocalTopologyEvent.DEFAULT_OR_VPN_CHANGED, vpnDropSnap,
            )
        )
        assertFalse(
            "Manual lan/tailscale mode must not preempt SSE stream",
            PocketStreamClient.shouldPreemptTailscaleStreamOnVpnDrop(
                manualLanStore, null, tsEp, LocalTopologyEvent.DEFAULT_OR_VPN_CHANGED, vpnDropSnap,
            ),
        )
        assertFalse(
            "Manual tailscale mode must not preempt SSE stream",
            PocketStreamClient.shouldPreemptTailscaleStreamOnVpnDrop(
                manualTsStore, null, tsEp, LocalTopologyEvent.DEFAULT_OR_VPN_CHANGED, vpnDropSnap,
            ),
        )
        assertFalse(
            "Manual public mode must not preempt SSE stream",
            PocketStreamClient.shouldPreemptTailscaleStreamOnVpnDrop(
                manualPubStore, null, tsEp, LocalTopologyEvent.DEFAULT_OR_VPN_CHANGED, vpnDropSnap,
            ),
        )
        assertFalse(
            "Pending-endpoint stream must not preempt",
            PocketStreamClient.shouldPreemptTailscaleStreamOnVpnDrop(
                autoStore, tsEp, tsEp, LocalTopologyEvent.DEFAULT_OR_VPN_CHANGED, vpnDropSnap,
            ),
        )

        // 4. P1 #3 regression: Two same-subnet private LAN candidates share ONE 350ms total head-start budget (never 700ms).
        LanAdmissionController.resetAllForTests()
        val bothEntered = CountDownLatch(2)
        val releaseBoth = CountDownLatch(1)
        val dualProbes = AtomicInteger(0)
        LocalWifiTracker.setTestSnapshotForTests(
            wifiSnapshot(
                gen = 206L,
                wifiHandle = 9206L,
                defaultHandle = 9306L,
                vpnActive = true,
                subnetOctets = byteArrayOf(192.toByte(), 168.toByte(), 1, 0),
            )
        )
        LanAdmissionController.configureForTests(
            testOpener = object : BoundConnectionOpener {
                override fun open(
                    url: String, mode: LanBindingMode, network: Network?, networkHandle: Long, connectTimeoutMs: Int, readTimeoutMs: Int
                ): HttpURLConnection {
                    dualProbes.incrementAndGet()
                    bothEntered.countDown()
                    releaseBoth.await(3, TimeUnit.SECONDS)
                    throw java.net.ConnectException("Unreachable same-subnet candidate")
                }
            },
            requireRealNetwork = false,
        )
        val dualLanStore = InMemoryRouteStore(
            "dual-same-subnet",
            mapOf(
                "net_mode" to "auto",
                "host_gateway_id" to homeGwId,
                "lan_base" to homeLan1,
                "public_base" to homeLan2,
                "tailscale_base" to tsRemote,
                "last_good_base" to tsRemote,
                "last_good_channel" to "lan",
                "app_key" to "secret-home-key-12345",
            ),
        )
        val tStart = System.nanoTime()
        val dualRoutes = PocketHttpRouting.orderedCandidatesForRequest(null, dualLanStore)
        val dualElapsedMs = (System.nanoTime() - tStart) / 1_000_000L
        assertEquals(listOf(tsRemote), dualRoutes.map { it.baseUrl })
        assertTrue(
            "Two same-subnet private LANs must share a single 350ms budget, not stack to 700ms (was ${dualElapsedMs}ms)",
            dualElapsedMs < 600L,
        )
        assertTrue("Both same-subnet probes must run in parallel", bothEntered.await(2, TimeUnit.SECONDS))
        releaseBoth.countDown()
        assertEquals(LanAdmissionState.NEGATIVE_UNREACHABLE, LanAdmissionController.awaitAdmission(null, dualLanStore, homeLan1).state)
        assertEquals(LanAdmissionState.NEGATIVE_UNREACHABLE, LanAdmissionController.awaitAdmission(null, dualLanStore, homeLan2).state)
        assertEquals(2, dualProbes.get())

        // 5. Full pingAnyHealthyEndpointWithOpener chain:
        //    HTTP 429, HTTP 401, TLS handshake error, and GatewayIdentityMismatchException MUST ALL hard-stop
        //    (1 attempt, hardFailure=true, zero retry, zero failover) even when preemption fires concurrently;
        //    while a genuine SocketException during preemption immediately jumps to admitted home LAN before public_base!
        val pubRemote = "https://pub.example.com"
        val otherGwId = "11111111-2222-4333-8444-555555555555"

        fun newPingStore(hostId: String): InMemoryRouteStore = InMemoryRouteStore(
            hostId,
            mapOf(
                "net_mode" to "auto",
                "host_gateway_id" to homeGwId,
                "lan_base" to homeLan1,
                "tailscale_base" to tsRemote,
                "public_base" to pubRemote,
                "last_good_base" to tsRemote,
                "last_good_channel" to "lan",
                "app_key" to "secret-home-key-12345",
            ),
        )

        fun setDiffSubnetVpnOn(gen: Long) {
            LocalWifiTracker.setTestSnapshotForTests(
                wifiSnapshot(
                    gen = gen,
                    wifiHandle = 9300L + gen,
                    defaultHandle = 9400L + gen,
                    vpnActive = true,
                    subnetOctets = byteArrayOf(10, 20, 0, 0),
                )
            )
        }

        fun fireVpnDrop(gen: Long) {
            LocalWifiTracker.setTestSnapshotForTests(
                wifiSnapshot(
                    gen = gen,
                    wifiHandle = 9300L + gen,
                    defaultHandle = 9300L + gen,
                    vpnActive = false,
                    subnetOctets = byteArrayOf(192.toByte(), 168.toByte(), 1, 0),
                ),
                LocalTopologyEvent.DEFAULT_OR_VPN_CHANGED,
            )
        }

        fun fakeStatusConn(urlStr: String, status: Int, onBeforeReturn: () -> Unit): HttpURLConnection =
            object : HttpURLConnection(URL("$urlStr/api/health")) {
                override fun connect() {}
                override fun disconnect() {}
                override fun usingProxy(): Boolean = false
                override fun getResponseCode(): Int {
                    onBeforeReturn()
                    return status
                }
            }

        // (a) HTTP 429 on Tailscale + concurrent preemption -> hard-stop, 1 attempt, no failover!
        LanAdmissionController.resetAllForTests()
        LanAdmissionController.configureForTests(
            testOpener = object : BoundConnectionOpener {
                override fun open(
                    url: String, mode: LanBindingMode, network: Network?, networkHandle: Long, connectTimeoutMs: Int, readTimeoutMs: Int
                ): HttpURLConnection {
                    throw java.net.ConnectException("Isolated test LAN unreachable")
                }
            },
            requireRealNetwork = false,
        )
        setDiffSubnetVpnOn(210L)
        val visited429 = mutableListOf<String>()
        val res429 = PocketHttpRouting.pingAnyHealthyEndpointWithOpener(null, newPingStore("ping-429")) { ep, _, _ ->
            visited429.add(ep.baseUrl)
            fakeStatusConn(ep.baseUrl, 429) { fireVpnDrop(211L) }
        }
        assertFalse(res429.ok)
        assertTrue("HTTP 429 ping must hard-stop", res429.hardFailure)
        assertEquals("HTTP 429", res429.error)
        assertEquals("HTTP 429 ping must not retry or fail over", listOf(tsRemote), visited429)

        // (b) HTTP 401 on Tailscale + concurrent preemption -> hard-stop, 1 attempt, no failover!
        LanAdmissionController.resetAllForTests()
        setDiffSubnetVpnOn(212L)
        val visited401 = mutableListOf<String>()
        val res401 = PocketHttpRouting.pingAnyHealthyEndpointWithOpener(null, newPingStore("ping-401")) { ep, _, _ ->
            visited401.add(ep.baseUrl)
            fakeStatusConn(ep.baseUrl, 401) { fireVpnDrop(213L) }
        }
        assertFalse(res401.ok)
        assertTrue("HTTP 401 ping must hard-stop", res401.hardFailure)
        assertEquals("HTTP 401", res401.error)
        assertEquals("HTTP 401 ping must not retry or fail over", listOf(tsRemote), visited401)

        // (c) SSLHandshakeException during Tailscale ping + concurrent preemption -> hard-stop, no failover!
        LanAdmissionController.resetAllForTests()
        setDiffSubnetVpnOn(214L)
        val visitedTls = mutableListOf<String>()
        val resTls = PocketHttpRouting.pingAnyHealthyEndpointWithOpener(null, newPingStore("ping-tls")) { ep, _, _ ->
            visitedTls.add(ep.baseUrl)
            object : HttpURLConnection(URL("${ep.baseUrl}/api/health")) {
                override fun connect() {}
                override fun disconnect() {}
                override fun usingProxy(): Boolean = false
                override fun getResponseCode(): Int {
                    fireVpnDrop(215L)
                    throw javax.net.ssl.SSLHandshakeException("pinned cert mismatch")
                }
            }
        }
        assertFalse(resTls.ok)
        assertTrue("TLS failure ping must hard-stop", resTls.hardFailure)
        assertEquals("TLS failure ping must not fail over", listOf(tsRemote), visitedTls)

        // (d) HTTP 200 with header/body gateway UUID mismatch + concurrent preemption -> hard-stop, no failover!
        LanAdmissionController.resetAllForTests()
        setDiffSubnetVpnOn(216L)
        val visitedMismatch = mutableListOf<String>()
        val resMismatch = PocketHttpRouting.pingAnyHealthyEndpointWithOpener(null, newPingStore("ping-mismatch")) { ep, _, _ ->
            visitedMismatch.add(ep.baseUrl)
            val bodyBytes = """{"ok":true,"app":"agent-pocket-gateway","gatewayId":"$otherGwId","version":"0.1.0"}""".toByteArray()
            object : HttpURLConnection(URL("${ep.baseUrl}/api/health")) {
                override fun connect() {}
                override fun disconnect() {}
                override fun usingProxy(): Boolean = false
                override fun getResponseCode(): Int {
                    fireVpnDrop(217L)
                    return 200
                }
                override fun getHeaderField(name: String?): String? =
                    if ("X-Pocket-Gateway-Id".equals(name, ignoreCase = true)) homeGwId else null
                override fun getInputStream(): java.io.InputStream = java.io.ByteArrayInputStream(bodyBytes)
            }
        }
        assertFalse(resMismatch.ok)
        assertTrue("Gateway identity mismatch ping must hard-stop", resMismatch.hardFailure)
        assertEquals("Gateway identity mismatch ping must not fail over", listOf(tsRemote), visitedMismatch)

        // (e) Genuine socket preemption during Tailscale ping immediately jumps to admitted home LAN BEFORE public_base!
        LanAdmissionController.resetAllForTests()
        LocalGatewayFixture(homeGwId).use { homeGw ->
            LanAdmissionController.configureForTests(
                testOpener = redirectingOpener({ _, _, _ -> homeGw.port }),
                requireRealNetwork = false,
            )
            // Start with negative cache bypassed by blocking background probe until VPN drop promotes home LAN.
            setDiffSubnetVpnOn(218L)
            val visitedPreempt = mutableListOf<String>()
            val okHealthBytes = """{"ok":true,"app":"agent-pocket-gateway","gatewayId":"$homeGwId","version":"0.1.0-test"}""".toByteArray()
            val resPreempt = PocketHttpRouting.pingAnyHealthyEndpointWithOpener(null, newPingStore("ping-preempt")) { ep, _, _ ->
                visitedPreempt.add(ep.baseUrl)
                if (ep.baseUrl == tsRemote) {
                    object : HttpURLConnection(URL("${ep.baseUrl}/api/health")) {
                        override fun connect() {}
                        override fun disconnect() {}
                        override fun usingProxy(): Boolean = false
                        override fun getResponseCode(): Int {
                            fireVpnDrop(219L)
                            throw java.net.SocketException("Socket closed")
                        }
                    }
                } else {
                    object : HttpURLConnection(URL("${ep.baseUrl}/api/health")) {
                        override fun connect() {}
                        override fun disconnect() {}
                        override fun usingProxy(): Boolean = false
                        override fun getResponseCode(): Int = 200
                        override fun getHeaderField(name: String?): String? =
                            if ("X-Pocket-Gateway-Id".equals(name, ignoreCase = true)) homeGwId else null
                        override fun getInputStream(): java.io.InputStream = java.io.ByteArrayInputStream(okHealthBytes)
                    }
                }
            }
            assertTrue("Preempted ping must succeed on admitted home LAN", resPreempt.ok)
            assertEquals("lan", resPreempt.routeKind)
            assertEquals("Preempted ping must jump straight to home LAN before public_base", listOf(tsRemote, homeLan1), visitedPreempt)
        }
    }
}
