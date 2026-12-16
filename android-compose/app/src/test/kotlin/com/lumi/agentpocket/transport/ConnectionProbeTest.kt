package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.SocketTimeoutException

class ConnectionProbeTest {
    @Test fun timedOutDirectoryReadUsesTheNextRouteWithoutRepeatingItsTimeout() {
        val work = PocketHttp.Endpoint("http://100.88.12.34:8899", "lan")
        val fallback = PocketHttp.Endpoint("https://work.test", "direct_mtls")
        val attempts = mutableListOf<String>()
        try {
            val response = PocketHttpExchange.getAcrossRoutes(
                listOf(work, fallback), "/api/app/v3/catalog", false, { ep ->
                    attempts.add(ep.baseUrl)
                    if (ep == work) throw SocketTimeoutException("failed to connect after 5500ms")
                    "catalog"
                }, { false }, { assertEquals(fallback, it) }
            )
            assertEquals("catalog", response)
            assertEquals(listOf(work.baseUrl, fallback.baseUrl), attempts)
        } finally {
            PocketHttpRouting.clearRouteCooldowns()
        }
    }

    @Test fun oneRouteStillRecoversAStalePooledSocketButDoesNotDoubleAReadTimeout() {
        val ep = PocketHttp.Endpoint("https://work.test", "direct_mtls")
        for (error in listOf(java.net.SocketException("Connection reset"), SocketTimeoutException("timeout"))) {
            var attempts = 0
            val read = {
                PocketHttpExchange.getAcrossRoutes(
                    listOf(ep), "/api/timeline", false, {
                        if (++attempts == 1) throw error
                        "ok"
                    }, { false }, {}
                )
            }
            try {
                if (error is SocketTimeoutException) {
                    assertSame(error, assertThrows(SocketTimeoutException::class.java) { read() })
                    assertEquals(1, attempts)
                } else {
                    assertEquals("ok", read())
                    assertEquals(2, attempts)
                }
            } finally {
                PocketHttpRouting.clearRouteCooldowns()
            }
        }
    }

    @Test fun tcpTimeoutAndSafeMetadata() {
        val endpoint = PocketHttp.Endpoint("https://secret-endpoint.invalid:18899/?invite=pair-secret", "direct_mtls")
        val attempt = ConnectionProbe.failed(endpoint, "TCP 建连", SocketTimeoutException("key=secret-value"), 0, 5502)
        val copy = ConnectionProbe(false, "public", listOf(attempt), 5510, "").copyText("1.0.51", 70)
        assertTrue(copy.contains("公网 IPv6 / mTLS · 端口 18899 · TCP 建连 · 建连超时（上限 5500 ms）"))
        assertTrue(copy.contains("总耗时：5510 ms"))
        assertTrue(copy.contains("1.0.51 (70)"))
        assertFalse(copy.contains("secret"))
    }

    @Test fun statusAndVersionNeverIncludeArbitraryServerText() {
        val endpoint = PocketHttp.Endpoint("https://[2001:db8::1]/", "relay")
        val api = PocketHttp.ApiError(401, JSONObject().put("code", "opaque-secret").put("message", "private key"))
        val failed = ConnectionProbe.failed(endpoint, "中继鉴权", api, 401, 11)
        val copy = ConnectionProbe(false, "auto", listOf(failed), 12, "opaque-secret").copyText("1.0.51", 70)
        assertTrue(copy.contains("HTTPS 中继 · 端口 443 · 中继鉴权 · HTTP 401"))
        assertFalse(copy.contains("opaque-secret"))
        assertFalse(copy.contains("private key"))
        assertFalse(copy.contains("2001:db8"))
        val recovered = ConnectionProbe.Attempt(PocketHttp.Endpoint("http://localhost:8899", "lan"), "HTTP 回包", "HTTP 200", 4)
        val success = ConnectionProbe(true, "auto", listOf(failed, recovered), 16, "0.1.0-coordination.39").copyText("1.0.51", 70)
        assertTrue(success.contains("网关版本：0.1.0-coordination.39"))
        assertTrue(success.contains("结果：连通成功"))
        assertTrue(success.contains("局域网 · 端口 8899 · HTTP 回包 · HTTP 200"))
        assertFalse(success.contains("localhost"))
    }

    @Test fun lanTimeoutUsesFastWindowForPlainHttpAndHighRttBudgetForTailscale() {
        val localLan = PocketHttp.Endpoint("http://10.0.0.6:8899", "lan")
        val localTen = PocketHttp.Endpoint("http://192." + "168.1.6:8899", "lan")
        val local172 = PocketHttp.Endpoint("http://172.16.4.2:8899", "lan")
        val directMtls = PocketHttp.Endpoint("https://direct.example.test:18899", "direct_mtls")
        val relay = PocketHttp.Endpoint("https://relay.example.test", "relay")
        val tailscaleHttps = PocketHttp.Endpoint("https://dev-host.tail1234.ts.net", "lan")
        val tailscaleHttpIp = PocketHttp.Endpoint("http://100.88.12.34:8899", "lan")
        val tailscaleHttpDomain = PocketHttp.Endpoint("http://work-pc.tail1234.ts.net:8899", "lan")
        val tailscaleHttpIpv6 = PocketHttp.Endpoint("http://[fd7a:115c:a1e0::1234]:8899", "lan")

        // Private LAN failover MUST stay ultra-fast (1600ms)
        for (lan in listOf(localLan, localTen, local172)) {
            assertEquals(PocketHttp.LAN_CONNECT_TIMEOUT_MS, PocketHttp.connectTimeoutFor(lan))
            assertEquals(1600, PocketHttpRouting.pingConnectTimeoutFor(lan, null))
            assertEquals(2600, PocketHttpRouting.pingReadTimeoutFor(lan, null))
            assertEquals(3500, PocketHttpRouting.activePingReadTimeoutFor(lan, null))
            assertEquals(1, PocketHttpRouting.pingAttemptsFor(lan, null))
            assertEquals(1400, PocketHttpRouting.fasterProbeTimeoutFor(lan, null))
            assertEquals(1600, PocketHttpRouting.fastIdConnectTimeoutFor(lan, null))
            assertEquals(2500, PocketHttpRouting.fastIdReadTimeoutFor(lan, null))
            assertEquals(5500, PocketHttpRouting.probeReadTimeoutFor(lan, null, 14_000))
            assertEquals(14_000, PocketHttpRouting.readTimeoutFor(lan, null, "GET", "/api/agents/sessions"))
            assertEquals(25_000, PocketHttpRouting.readTimeoutFor(lan, null, "POST", "/api/agents/sessions"))
        }

        // Non-Tailscale remote routes preserve default 5500ms / 5000ms / 6000ms budgets
        for (remote in listOf(directMtls, relay)) {
            assertEquals(PocketHttp.CONNECT_TIMEOUT_MS, PocketHttp.connectTimeoutFor(remote))
            assertEquals(5000, PocketHttpRouting.pingConnectTimeoutFor(remote, null))
            assertEquals(6000, PocketHttpRouting.pingReadTimeoutFor(remote, null))
            assertEquals(6000, PocketHttpRouting.activePingReadTimeoutFor(remote, null))
            assertEquals(2, PocketHttpRouting.pingAttemptsFor(remote, null))
            assertEquals(4000, PocketHttpRouting.fasterProbeTimeoutFor(remote, null))
            assertEquals(4500, PocketHttpRouting.fastIdConnectTimeoutFor(remote, null))
            assertEquals(4500, PocketHttpRouting.fastIdReadTimeoutFor(remote, null))
            assertEquals(5500, PocketHttpRouting.probeReadTimeoutFor(remote, null, 14_000))
            assertEquals(14_000, PocketHttpRouting.readTimeoutFor(remote, null, "GET", "/api/agents/sessions"))
            assertEquals(25_000, PocketHttpRouting.readTimeoutFor(remote, null, "POST", "/api/agents/sessions"))
        }

        // Tailscale (DERP high-RTT) routes receive dedicated high-RTT connect/ping/probe/read budgets
        for (ts in listOf(tailscaleHttps, tailscaleHttpIp, tailscaleHttpDomain, tailscaleHttpIpv6)) {
            assertEquals(PocketHttp.TAILSCALE_CONNECT_TIMEOUT_MS, PocketHttp.connectTimeoutFor(ts))
            assertEquals(PocketHttp.TAILSCALE_PING_CONNECT_TIMEOUT_MS, PocketHttpRouting.pingConnectTimeoutFor(ts, null))
            assertEquals(PocketHttp.TAILSCALE_PING_READ_TIMEOUT_MS, PocketHttpRouting.pingReadTimeoutFor(ts, null))
            assertEquals(PocketHttp.TAILSCALE_PING_READ_TIMEOUT_MS, PocketHttpRouting.activePingReadTimeoutFor(ts, null))
            assertEquals(2, PocketHttpRouting.pingAttemptsFor(ts, null))
            assertEquals(PocketHttp.TAILSCALE_FASTER_PROBE_TIMEOUT_MS, PocketHttpRouting.fasterProbeTimeoutFor(ts, null))
            assertEquals(PocketHttp.TAILSCALE_FAST_ID_CONNECT_MS, PocketHttpRouting.fastIdConnectTimeoutFor(ts, null))
            assertEquals(PocketHttp.TAILSCALE_FAST_ID_READ_MS, PocketHttpRouting.fastIdReadTimeoutFor(ts, null))
            assertEquals(PocketHttp.TAILSCALE_PROBE_READ_TIMEOUT_MS, PocketHttpRouting.probeReadTimeoutFor(ts, null, 20_000))
            assertEquals(PocketHttp.TAILSCALE_READ_TIMEOUT_MS, PocketHttpRouting.readTimeoutFor(ts, null, "GET", "/api/agents/sessions"))
            assertEquals(PocketHttp.CREATE_SESSION_READ_TIMEOUT_MS, PocketHttpRouting.readTimeoutFor(ts, null, "POST", "/api/agents/sessions"))
        }

        val localAttempt = ConnectionProbe.failed(localLan, "TCP 建连", SocketTimeoutException("timeout"), 0, 1605)
        assertTrue(localAttempt.detail.contains("1600 ms"))
        val tsAttempt = ConnectionProbe.failed(tailscaleHttpIp, "TCP 建连", SocketTimeoutException("timeout"), 0, 12005)
        assertTrue(tsAttempt.detail.contains("12000 ms"))
    }
}
