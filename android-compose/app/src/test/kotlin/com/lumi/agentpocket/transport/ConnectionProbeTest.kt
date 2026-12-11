package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.SocketTimeoutException

class ConnectionProbeTest {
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

    @Test fun lanTimeoutUsesFastWindowForPlainHttpAndFullWindowForTailscaleHttpAndHttps() {
        val localLan = PocketHttp.Endpoint("http://10.0.0.6:8899", "lan")
        val localTen = PocketHttp.Endpoint("http://10.0.0.5:8899", "lan")
        val tailscaleHttps = PocketHttp.Endpoint("https://dev-host.tail1234.ts.net", "lan")
        val tailscaleHttpIp = PocketHttp.Endpoint("http://100.88.12.34:8899", "lan")
        val tailscaleHttpDomain = PocketHttp.Endpoint("http://work-pc.tail1234.ts.net:8899", "lan")
        val tailscaleHttpIpv6 = PocketHttp.Endpoint("http://[fd7a:115c:a1e0::1234]:8899", "lan")

        assertEquals(PocketHttp.LAN_CONNECT_TIMEOUT_MS, PocketHttp.connectTimeoutFor(localLan))
        assertEquals(PocketHttp.LAN_CONNECT_TIMEOUT_MS, PocketHttp.connectTimeoutFor(localTen))
        assertEquals(PocketHttp.CONNECT_TIMEOUT_MS, PocketHttp.connectTimeoutFor(tailscaleHttps))
        assertEquals(PocketHttp.CONNECT_TIMEOUT_MS, PocketHttp.connectTimeoutFor(tailscaleHttpIp))
        assertEquals(PocketHttp.CONNECT_TIMEOUT_MS, PocketHttp.connectTimeoutFor(tailscaleHttpDomain))
        assertEquals(PocketHttp.CONNECT_TIMEOUT_MS, PocketHttp.connectTimeoutFor(tailscaleHttpIpv6))

        // Ping / failover & background promotion budgets must also treat HTTP Tailscale as Tailscale, not 1.4s/1.6s LAN
        assertEquals(1600, PocketHttpRouting.pingConnectTimeoutFor(localLan, null))
        assertEquals(2600, PocketHttpRouting.pingReadTimeoutFor(localLan, null))
        assertEquals(1, PocketHttpRouting.pingAttemptsFor(localLan, null))
        assertEquals(1400, PocketHttpRouting.fasterProbeTimeoutFor(localLan, null))

        for (ts in listOf(tailscaleHttps, tailscaleHttpIp, tailscaleHttpDomain, tailscaleHttpIpv6)) {
            assertEquals(5000, PocketHttpRouting.pingConnectTimeoutFor(ts, null))
            assertEquals(6000, PocketHttpRouting.pingReadTimeoutFor(ts, null))
            assertEquals(2, PocketHttpRouting.pingAttemptsFor(ts, null))
            assertEquals(4000, PocketHttpRouting.fasterProbeTimeoutFor(ts, null))
        }

        val localAttempt = ConnectionProbe.failed(localLan, "TCP 建连", SocketTimeoutException("timeout"), 0, 1605)
        assertTrue(localAttempt.detail.contains("1600 ms"))
        val tsAttempt = ConnectionProbe.failed(tailscaleHttpIp, "TCP 建连", SocketTimeoutException("timeout"), 0, 5505)
        assertTrue(tsAttempt.detail.contains("5500 ms"))
    }
}
