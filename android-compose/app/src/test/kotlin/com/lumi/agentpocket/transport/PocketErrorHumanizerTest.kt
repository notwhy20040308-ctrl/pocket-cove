package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets

class PocketErrorHumanizerTest {

    private class StubHttpURLConnection(
        private val statusCode: Int,
        private val body: String,
        private val headers: Map<String, String> = emptyMap()
    ) : HttpURLConnection(URL("http://127.0.0.1:8899/api/workbench/swarm")) {
        override fun disconnect() {}
        override fun usingProxy(): Boolean = false
        override fun connect() {}
        override fun getResponseCode(): Int = statusCode
        override fun getHeaderField(name: String?): String? {
            if (name == null) return null
            return headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
        }

        override fun getInputStream(): InputStream =
            ByteArrayInputStream(body.toByteArray(StandardCharsets.UTF_8))

        override fun getErrorStream(): InputStream =
            ByteArrayInputStream(body.toByteArray(StandardCharsets.UTF_8))
    }

    private fun apiError(
        status: Int,
        hop: String = "",
        code: String = "",
        message: String = "",
        phase: String = "",
        upstreamStatus: Int = 0,
        upstreamCode: String = "",
        retryable: Boolean = false,
        channel: String = ""
    ): PocketHttp.ApiError {
        val detail = JSONObject().apply {
            if (hop.isNotEmpty()) put("hop", hop)
            if (code.isNotEmpty()) put("code", code)
            if (message.isNotEmpty()) put("message", message)
            if (phase.isNotEmpty()) put("phase", phase)
            if (upstreamStatus != 0) put("upstreamStatus", upstreamStatus)
            if (upstreamCode.isNotEmpty()) put("upstreamCode", upstreamCode)
            put("retryable", retryable)
        }
        return PocketHttp.ApiError(status, detail, false, channel)
    }

    @Test
    fun apiErrorPreservesLegacyConstructorsAndParsesMultiHopFieldsAndHeaders() {
        // Legacy constructors keep safe defaults
        val legacy = PocketHttp.ApiError(503, JSONObject().put("code", "NODE_OFFLINE"))
        assertEquals(503, legacy.status)
        assertEquals("NODE_OFFLINE", legacy.code)
        assertEquals("", legacy.channel)
        assertEquals("", legacy.hop)
        assertEquals("", legacy.phase)
        assertEquals(0, legacy.upstreamStatus)
        assertEquals("", legacy.upstreamCode)
        assertFalse(legacy.retryable)
        assertEquals("", legacy.routeSummary)
        legacy.routeSummary = "lan:TIMEOUT -> relay:NODE_OFFLINE"
        assertEquals("lan:TIMEOUT -> relay:NODE_OFFLINE", legacy.routeSummary)

        // JSON body multi-hop parsing + channel capture
        val jsonConn = StubHttpURLConnection(
            statusCode = 504,
            body = JSONObject()
                .put("ok", false)
                .put("code", "APM_TIMEOUT")
                .put("hop", "gateway_bff")
                .put("phase", "apm_fetch")
                .put("upstreamStatus", 504)
                .put("upstreamCode", "TimeoutError")
                .put("retryable", true)
                .put("message", "本机 APM 超时")
                .toString()
        )
        try {
            PocketHttp.readJsonResponse(jsonConn, "relay")
            fail("Expected ApiError")
        } catch (ae: PocketHttp.ApiError) {
            assertEquals(504, ae.status)
            assertEquals("relay", ae.channel)
            assertEquals("gateway_bff", ae.hop)
            assertEquals("APM_TIMEOUT", ae.code)
            assertEquals("apm_fetch", ae.phase)
            assertEquals(504, ae.upstreamStatus)
            assertEquals("TimeoutError", ae.upstreamCode)
            assertTrue(ae.retryable)
        }

        // Non-JSON error body falls back to X-Pocket-Hop and X-Pocket-Error-Code headers
        val plainConn = StubHttpURLConnection(
            statusCode = 500,
            body = "Internal Server Error",
            headers = mapOf(
                "X-Pocket-Hop" to "apm",
                "X-Pocket-Error-Code" to "APM_INTERNAL_ERROR"
            )
        )
        try {
            PocketHttp.readJsonResponse(plainConn, "lan")
            fail("Expected ApiError for non-JSON 500")
        } catch (ae: PocketHttp.ApiError) {
            assertEquals(500, ae.status)
            assertEquals("lan", ae.channel)
            assertEquals("apm", ae.hop)
            assertEquals("APM_INTERNAL_ERROR", ae.code)
            assertEquals("APM 服务返回异常，请稍后重试", PocketErrorHumanizer.format(ae))
        }

        // JSON body lacking hop/code also falls back to response headers
        val partialJsonConn = StubHttpURLConnection(
            statusCode = 503,
            body = JSONObject().put("message", "disconnected").toString(),
            headers = mapOf(
                "X-Pocket-Hop" to "relay_edge",
                "X-Pocket-Error-Code" to "RELAY_DISCONNECTED"
            )
        )
        try {
            PocketHttp.readJsonResponse(partialJsonConn, "relay")
            fail("Expected ApiError for partial JSON 503")
        } catch (ae: PocketHttp.ApiError) {
            assertEquals("relay_edge", ae.hop)
            assertEquals("RELAY_DISCONNECTED", ae.code)
            assertEquals("relay", ae.channel)
            assertFalse(PocketErrorHumanizer.isApmUnavailable(ae))
        }
    }

    @Test
    fun humanizerMapsAllRelayConnectorGatewayBffAndApmHopsAccurately() {
        val nodeOffline = apiError(503, hop = "relay_edge", code = "NODE_OFFLINE")
        assertEquals(
            "电脑尚未连上云中继（请核对电脑端连接器或切局域网）",
            PocketErrorHumanizer.format(nodeOffline)
        )
        assertFalse(PocketErrorHumanizer.isApmUnavailable(nodeOffline))

        val tunnelTimeout = apiError(504, hop = "relay_edge", code = "RELAY_TUNNEL_TIMEOUT")
        val relayDisconnected = apiError(503, hop = "relay_edge", code = "RELAY_DISCONNECTED")
        assertEquals(
            "云中继隧道超时或抖动中断（电脑端可能仍在线，可重试或切局域网）",
            PocketErrorHumanizer.format(tunnelTimeout)
        )
        assertEquals(
            "云中继隧道超时或抖动中断（电脑端可能仍在线，可重试或切局域网）",
            PocketErrorHumanizer.format(relayDisconnected)
        )
        assertFalse(PocketErrorHumanizer.isApmUnavailable(relayDisconnected))

        assertEquals(
            "当前中继/私有入口未开放此接口（需同步升级中继）",
            PocketErrorHumanizer.format(apiError(404, hop = "relay_edge", code = "RELAY_ROUTE"))
        )
        assertEquals(
            "当前中继/私有入口未开放此接口（需同步升级中继）",
            PocketErrorHumanizer.format(apiError(404, hop = "tailscale_edge", code = "PRIVATE_ROUTE"))
        )

        assertEquals(
            "中继鉴权或设备签名校验未通过，请核对配对与手机时间",
            PocketErrorHumanizer.format(apiError(401, hop = "relay_edge", code = "RELAY_AUTH"))
        )
        assertEquals(
            "中继鉴权或设备签名校验未通过，请核对配对与手机时间",
            PocketErrorHumanizer.format(apiError(401, hop = "relay_edge", code = "RELAY_SIGNATURE"))
        )

        val localGwOffline = apiError(502, hop = "relay_connector", code = "LOCAL_GATEWAY_OFFLINE")
        val gwUnavailable = apiError(502, hop = "relay_connector", code = "GATEWAY_UNAVAILABLE")
        assertEquals(
            "云中继已连上电脑，但本机网关(:8899)未就绪",
            PocketErrorHumanizer.format(localGwOffline)
        )
        assertEquals(
            "云中继已连上电脑，但本机网关(:8899)未就绪",
            PocketErrorHumanizer.format(gwUnavailable)
        )
        assertFalse(PocketErrorHumanizer.isApmUnavailable(localGwOffline))

        assertEquals(
            "电脑本机网关(:8899)处理超时，请稍后重试",
            PocketErrorHumanizer.format(apiError(504, hop = "relay_connector", code = "LOCAL_GATEWAY_TIMEOUT"))
        )

        val writesHeld = apiError(503, hop = "gateway", code = "SESSION_WRITES_HELD")
        assertEquals(
            "网关正在平滑切换版本，请几秒后重试",
            PocketErrorHumanizer.format(writesHeld)
        )
        assertFalse(PocketErrorHumanizer.isApmUnavailable(writesHeld))

        val apmUnconfigured = apiError(503, hop = "gateway_bff", code = "APM_NOT_CONFIGURED")
        val apmOffline = apiError(503, hop = "gateway_bff", code = "APM_OFFLINE")
        val apmUnavailable = apiError(503, hop = "gateway_bff", code = "APM_UNAVAILABLE")
        val apmTimeout = apiError(504, hop = "gateway_bff", code = "APM_TIMEOUT")
        assertEquals("网关未配置 APM 连接文件", PocketErrorHumanizer.format(apmUnconfigured))
        assertEquals("本机 APM 服务(:8766)暂未在线", PocketErrorHumanizer.format(apmOffline))
        assertEquals("本机 APM 服务(:8766)暂未在线", PocketErrorHumanizer.format(apmUnavailable))
        assertEquals("本机 APM 服务(:8766)响应超时", PocketErrorHumanizer.format(apmTimeout))
        assertTrue(PocketErrorHumanizer.isApmUnavailable(apmUnconfigured))
        assertTrue(PocketErrorHumanizer.isApmUnavailable(apmOffline))
        assertTrue(PocketErrorHumanizer.isApmUnavailable(apmUnavailable))
        assertTrue(PocketErrorHumanizer.isApmUnavailable(apmTimeout))

        assertEquals(
            "APM 服务返回异常，请稍后重试",
            PocketErrorHumanizer.format(apiError(502, hop = "gateway_bff", code = "APM_INVALID_RESPONSE"))
        )
        assertEquals(
            "APM 服务返回异常，请稍后重试",
            PocketErrorHumanizer.format(apiError(500, hop = "apm", code = "APM_INTERNAL_ERROR"))
        )
        assertEquals(
            "APM 服务鉴权未通过",
            PocketErrorHumanizer.format(apiError(401, hop = "apm", code = "session_required"))
        )
    }

    @Test
    fun humanizerHandlesLocalTransportFallbackAndWorkbenchCacheSuffix() {
        val localMsg = "手机无法连上电脑网关（网络超时或不可达，可切自动/中继）"
        assertEquals(localMsg, PocketErrorHumanizer.format(SocketTimeoutException("read timed out")))
        assertEquals(localMsg, PocketErrorHumanizer.format(ConnectException("refused")))
        assertEquals(localMsg, PocketErrorHumanizer.format(UnknownHostException("no dns")))
        assertEquals(localMsg, PocketErrorHumanizer.format(IOException("broken pipe")))
        assertFalse(PocketErrorHumanizer.isApmUnavailable(SocketTimeoutException("timeout")))

        // Workbench scene appends cache suffix for offline / timeout / 5xx errors
        assertEquals(
            "$localMsg · 已显示本机缓存",
            PocketErrorHumanizer.format(SocketTimeoutException("timeout"), scene = "workbench")
        )
        assertEquals(
            "电脑尚未连上云中继（请核对电脑端连接器或切局域网） · 已显示本机缓存",
            PocketErrorHumanizer.format(apiError(503, hop = "relay_edge", code = "NODE_OFFLINE"), scene = "workbench")
        )
        assertEquals(
            "本机 APM 服务(:8766)暂未在线 · 已显示本机缓存",
            PocketErrorHumanizer.format(apiError(503, hop = "gateway_bff", code = "APM_OFFLINE"), scene = "workbench")
        )

        // 4xx auth/route errors in workbench do NOT pretend to be offline/5xx cache fallback
        assertEquals(
            "APM 服务鉴权未通过",
            PocketErrorHumanizer.format(apiError(401, hop = "apm", code = "session_required"), scene = "workbench")
        )

        // Unknown ApiError preserves clean message and appends [hop/code] when hop is known
        val customWithHop = apiError(422, hop = "gateway", code = "INVALID_STEER", message = "当前轮次不支持插队")
        assertEquals(
            "当前轮次不支持插队 [gateway/INVALID_STEER]",
            PocketErrorHumanizer.format(customWithHop)
        )
        val customNoHop = apiError(400, message = "参数缺失")
        assertEquals("参数缺失", PocketErrorHumanizer.format(customNoHop))
    }

    @Test
    fun workbenchModelsParsesQueueBehaviorAndFormatsWaitingModeHints() {
        val sendModesJson = JSONObject()
            .put(
                "wait",
                JSONObject()
                    .put("wireMode", "queue")
                    .put("supported", true)
                    .put("available", true)
                    .put("queueBehavior", "direct_native")
            )
            .put(
                "immediate",
                JSONObject()
                    .put("wireMode", "steer")
                    .put("supported", true)
                    .put("available", false)
                    .put("reasonCode", "TURN_IDLE")
            )

        val parsed = WorkbenchModels.parseSendModes(sendModesJson)
        assertNotNull(parsed)
        assertEquals("direct_native", parsed!!.wait.queueBehavior)
        assertEquals("", parsed.immediate.queueBehavior)

        val waitingControls = WorkbenchModels.resolveSendControls(
            capabilities = listOf("read", "send", "steer", "emergencyStop"),
            writable = true,
            online = true,
            chatStatus = "waiting",
            currentTurnId = "",
            sendModes = parsed
        )
        assertTrue(waitingControls.canQueue)
        assertEquals("后台任务待唤醒，发送后立即排入处理", waitingControls.queueReason)
        assertTrue(waitingControls.canSteer)
        assertTrue(waitingControls.immediateStartsNewTurn)
        assertEquals("", waitingControls.expectedTurnId)
        assertEquals("后台任务待唤醒，发送后立即排入处理", waitingControls.steerReason)
        val wirePayload = resolveEffectiveSendWirePayload(
            requestedMode = "steer",
            controls = waitingControls,
            sendModes = parsed,
        )
        assertEquals("queue", wirePayload.wireMode)
        assertNull(wirePayload.expectedTurnId)

        // Also works when waiting without explicit sendModes snapshot
        val legacyWaiting = WorkbenchModels.resolveSendControls(
            capabilities = listOf("read", "send", "steer"),
            writable = true,
            online = true,
            chatStatus = "waiting",
            currentTurnId = "",
            sendModes = null
        )
        assertTrue(legacyWaiting.canQueue)
        assertEquals("后台任务待唤醒，发送后立即排入处理", legacyWaiting.queueReason)

        // SessionSendController 202 WAITING_FOR_ACTIVE_TURN status hint
        assertEquals(
            "已暂存队列 · 等待当前前台回复结束 · P-42",
            SessionSendController.formatSendReceiptStatusExtra(
                fallbackLabel = "已接收",
                displayRef = "P-42",
                waitReason = "WAITING_FOR_ACTIVE_TURN",
                reasonCode = ""
            )
        )
        assertEquals(
            "已暂存队列 · 等待当前前台回复结束 · P-42",
            SessionSendController.formatSendReceiptStatusExtra(
                fallbackLabel = "已接收",
                displayRef = "P-42",
                waitReason = "",
                reasonCode = "WAITING_FOR_ACTIVE_TURN"
            )
        )
        assertEquals(
            "已排队 · P-42",
            SessionSendController.formatSendReceiptStatusExtra(
                fallbackLabel = "已排队",
                displayRef = "P-42",
                waitReason = "",
                reasonCode = ""
            )
        )
    }
}
