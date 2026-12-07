package com.lumi.agentpocket

import android.content.Context
import androidx.annotation.StringRes
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale

/**
 * Unified multi-hop error humanizer mapping (hop, code, status) and local transport failures
 * to accurate user-facing messages without conflating relay/connector/gateway issues with APM offline.
 */
object PocketErrorHumanizer {

    private const val WORKBENCH_CACHE_SUFFIX = " · 已显示本机缓存"

    private val APM_UNAVAILABLE_CODES = setOf(
        "APM_NOT_CONFIGURED",
        "APM_OFFLINE",
        "APM_UNAVAILABLE",
        "APM_TIMEOUT"
    )

    private val OFFLINE_OR_TIMEOUT_CODES = setOf(
        "NODE_OFFLINE",
        "RELAY_TUNNEL_TIMEOUT",
        "RELAY_DISCONNECTED",
        "LOCAL_GATEWAY_OFFLINE",
        "LOCAL_GATEWAY_TIMEOUT",
        "GATEWAY_UNAVAILABLE",
        "LOCAL_GATEWAY_UNAVAILABLE",
        "SESSION_WRITES_HELD",
        "APM_NOT_CONFIGURED",
        "APM_OFFLINE",
        "APM_UNAVAILABLE",
        "APM_TIMEOUT",
        "APM_INVALID_RESPONSE",
        "APM_INTERNAL_ERROR"
    )

    fun isApmUnavailable(error: Throwable?): Boolean {
        val ae = unwrapApiError(error) ?: return false
        val hop = ae.hop.trim().lowercase(Locale.ROOT)
        val code = ae.code.trim().uppercase(Locale.ROOT)
        if (hop.isNotEmpty() && hop != "gateway_bff") return false
        return code in APM_UNAVAILABLE_CODES
    }

    fun format(error: Throwable?, context: Context?): String =
        format(error = error, scene = "general", context = context)

    fun format(error: Throwable?, scene: String = "general", context: Context? = null): String {
        if (error == null) {
            return appendWorkbenchCache(
                msg(context, R.string.err_humanizer_request_failed, "请求失败"),
                scene,
                includeCache = true,
                context = context
            )
        }

        val ae = unwrapApiError(error)
        if (ae != null) {
            val base = formatApiError(ae, context)
            val isOfflineTimeoutOr5xx = ae.status >= 500 ||
                ae.status == 0 ||
                ae.retryable ||
                ae.code.trim().uppercase(Locale.ROOT) in OFFLINE_OR_TIMEOUT_CODES
            return appendWorkbenchCache(base, scene, includeCache = isOfflineTimeoutOr5xx, context = context)
        }

        val io = unwrapIoException(error)
        if (io != null) {
            val base = msg(
                context,
                R.string.err_humanizer_local_unreachable,
                "手机无法连上电脑网关（网络超时或不可达，可切自动/中继）"
            )
            return appendWorkbenchCache(base, scene, includeCache = true, context = context)
        }

        val fallback = error.message?.trim().orEmpty().ifBlank {
            msg(context, R.string.err_humanizer_request_failed, "请求失败")
        }
        return appendWorkbenchCache(fallback, scene, includeCache = false, context = context)
    }

    private fun msg(context: Context?, @StringRes resId: Int, fallback: String, vararg args: Any): String =
        if (context != null) context.localizedString(resId, *args) else fallback

    private fun formatApiError(ae: PocketHttp.ApiError, context: Context?): String {
        val rawHop = ae.hop.trim()
        val rawCode = ae.code.trim()
        val hop = rawHop.lowercase(Locale.ROOT)
        val code = rawCode.uppercase(Locale.ROOT)

        val mapped = when {
            hop == "relay_edge" && code == "NODE_OFFLINE" -> mapKnownCode("NODE_OFFLINE", context)
            hop == "relay_edge" && (code == "RELAY_TUNNEL_TIMEOUT" || code == "RELAY_DISCONNECTED") ->
                mapKnownCode("RELAY_TUNNEL_TIMEOUT", context)
            (hop == "relay_edge" && code == "RELAY_ROUTE") ||
                (hop == "tailscale_edge" && code == "PRIVATE_ROUTE") ->
                mapKnownCode("RELAY_ROUTE", context)
            (hop == "relay_edge" && (code == "RELAY_AUTH" || code == "RELAY_SIGNATURE")) ||
                (hop == "relay_connector" && code == "RELAY_SIGNATURE") ->
                mapKnownCode("RELAY_AUTH", context)
            (hop == "relay_connector" && (code == "LOCAL_GATEWAY_OFFLINE" || code == "GATEWAY_UNAVAILABLE")) ||
                (hop == "tailscale_edge" && code == "LOCAL_GATEWAY_UNAVAILABLE") ->
                mapKnownCode("LOCAL_GATEWAY_OFFLINE", context)
            hop == "relay_connector" && code == "LOCAL_GATEWAY_TIMEOUT" ->
                mapKnownCode("LOCAL_GATEWAY_TIMEOUT", context)
            hop == "gateway" && code == "SESSION_WRITES_HELD" ->
                mapKnownCode("SESSION_WRITES_HELD", context)
            hop == "gateway_bff" && code == "APM_NOT_CONFIGURED" ->
                mapKnownCode("APM_NOT_CONFIGURED", context)
            hop == "gateway_bff" && (code == "APM_OFFLINE" || code == "APM_UNAVAILABLE") ->
                mapKnownCode("APM_OFFLINE", context)
            hop == "gateway_bff" && code == "APM_TIMEOUT" ->
                mapKnownCode("APM_TIMEOUT", context)
            (hop == "gateway_bff" && code == "APM_INVALID_RESPONSE") ||
                (hop == "apm" && code == "APM_INTERNAL_ERROR") ->
                mapKnownCode("APM_INVALID_RESPONSE", context)
            hop == "apm" && code == "SESSION_REQUIRED" ->
                mapKnownCode("SESSION_REQUIRED", context)
            // Legacy compatibility when older server omits hop header/field
            hop.isEmpty() -> mapKnownCode(code, context)
            else -> null
        }
        if (mapped != null) return mapped

        val cleanMessage = ae.message?.trim().orEmpty().ifBlank {
            msg(context, R.string.err_humanizer_request_failed_status, "请求失败 (${ae.status})", ae.status)
        }
        if (rawHop.isNotEmpty()) {
            val tag = if (rawCode.isNotEmpty()) "[$rawHop/$rawCode]" else "[$rawHop/${ae.status}]"
            return if (cleanMessage.contains(tag)) cleanMessage else "$cleanMessage $tag"
        }
        return cleanMessage
    }

    private fun mapKnownCode(code: String, context: Context?): String? = when (code) {
        "NODE_OFFLINE" -> msg(
            context,
            R.string.err_humanizer_node_offline,
            "电脑尚未连上云中继（请核对电脑端连接器或切局域网）"
        )
        "RELAY_TUNNEL_TIMEOUT", "RELAY_DISCONNECTED" -> msg(
            context,
            R.string.err_humanizer_relay_timeout,
            "云中继隧道超时或抖动中断（电脑端可能仍在线，可重试或切局域网）"
        )
        "RELAY_ROUTE", "PRIVATE_ROUTE" -> msg(
            context,
            R.string.err_humanizer_relay_route,
            "当前中继/私有入口未开放此接口（需同步升级中继）"
        )
        "RELAY_AUTH", "RELAY_SIGNATURE" -> msg(
            context,
            R.string.err_humanizer_relay_auth,
            "中继鉴权或设备签名校验未通过，请核对配对与手机时间"
        )
        "LOCAL_GATEWAY_OFFLINE", "GATEWAY_UNAVAILABLE", "LOCAL_GATEWAY_UNAVAILABLE" -> msg(
            context,
            R.string.err_humanizer_local_gw_offline,
            "云中继已连上电脑，但本机网关(:8899)未就绪"
        )
        "LOCAL_GATEWAY_TIMEOUT" -> msg(
            context,
            R.string.err_humanizer_local_gw_timeout,
            "电脑本机网关(:8899)处理超时，请稍后重试"
        )
        "SESSION_WRITES_HELD" -> msg(
            context,
            R.string.err_humanizer_writes_held,
            "网关正在平滑切换版本，请几秒后重试"
        )
        "APM_NOT_CONFIGURED" -> msg(
            context,
            R.string.err_humanizer_apm_not_configured,
            "网关未配置 APM 连接文件"
        )
        "APM_OFFLINE", "APM_UNAVAILABLE" -> msg(
            context,
            R.string.err_humanizer_apm_offline,
            "本机 APM 服务(:8766)暂未在线"
        )
        "APM_TIMEOUT" -> msg(
            context,
            R.string.err_humanizer_apm_timeout,
            "本机 APM 服务(:8766)响应超时"
        )
        "APM_INVALID_RESPONSE", "APM_INTERNAL_ERROR" -> msg(
            context,
            R.string.err_humanizer_apm_invalid,
            "APM 服务返回异常，请稍后重试"
        )
        "SESSION_REQUIRED" -> msg(
            context,
            R.string.err_humanizer_apm_auth,
            "APM 服务鉴权未通过"
        )
        else -> null
    }

    private fun appendWorkbenchCache(
        message: String,
        scene: String,
        includeCache: Boolean,
        context: Context?
    ): String {
        if (!includeCache || !scene.equals("workbench", ignoreCase = true)) return message
        val suffix = msg(context, R.string.err_humanizer_workbench_cache_suffix, WORKBENCH_CACHE_SUFFIX)
        return if (message.endsWith(suffix)) message else "$message$suffix"
    }

    private fun unwrapApiError(error: Throwable?): PocketHttp.ApiError? {
        var cur = error
        var depth = 0
        while (cur != null && depth < 5) {
            if (cur is PocketHttp.ApiError) return cur
            cur = cur.cause
            depth++
        }
        return null
    }

    private fun unwrapIoException(error: Throwable?): IOException? {
        var cur = error
        var depth = 0
        while (cur != null && depth < 5) {
            if (cur is SocketTimeoutException ||
                cur is ConnectException ||
                cur is UnknownHostException ||
                cur is IOException
            ) {
                return cur
            }
            cur = cur.cause
            depth++
        }
        return null
    }
}
