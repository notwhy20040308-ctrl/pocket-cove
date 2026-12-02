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

    @Test fun lanTimeoutUsesFastWindowForPlainHttpAndFullWindowForHttpsTailscale() {
        val localLan = PocketHttp.Endpoint("http://192.0.2.10:8899", "lan")
        val tailscaleHttps = PocketHttp.Endpoint("https://demo-host.tailnet.example.ts.net", "lan")
        assertEquals(PocketHttp.LAN_CONNECT_TIMEOUT_MS, PocketHttp.connectTimeoutFor(localLan))
        assertEquals(PocketHttp.CONNECT_TIMEOUT_MS, PocketHttp.connectTimeoutFor(tailscaleHttps))

        val localAttempt = ConnectionProbe.failed(localLan, "TCP 建连", SocketTimeoutException("timeout"), 0, 1605)
        assertTrue(localAttempt.detail.contains("1600 ms"))
        val tsAttempt = ConnectionProbe.failed(tailscaleHttps, "TCP 建连", SocketTimeoutException("timeout"), 0, 5505)
        assertTrue(tsAttempt.detail.contains("5500 ms"))
    }
}
