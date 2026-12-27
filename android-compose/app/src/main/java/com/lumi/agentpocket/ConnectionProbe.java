package com.lumi.agentpocket;

import android.content.Context;
import android.system.ErrnoException;
import android.system.OsConstants;

import java.net.ConnectException;
import java.net.MalformedURLException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;

import javax.net.ssl.SSLException;

/** Structured health report. Network exception strings and response descriptions stay out of it. */
public final class ConnectionProbe {
    private enum DetailKind {
        RAW,
        DNS,
        TLS,
        MALFORMED,
        CLEARTEXT_BLOCKED,
        API_ERROR,
        TCP_TIMEOUT,
        READ_TIMEOUT,
        TCP_CONNECT,
        INVALID_RESPONSE,
        HTTP_STATUS,
        IO_FAILED,
        VPN_BYPASS_BLOCKED,
        WRONG_GATEWAY,
        AUTH_FAILED,
        MISSING_GATEWAY_ANCHOR,
        LAN_BYPASS_OK
    }

    static final class Attempt {
        final String routeKey;
        final String route;
        final int port;
        final String stage;
        final String detail;
        final DetailKind detailKind;
        final int httpStatus;
        final String relayCode;
        final int timeoutLimitMs;
        final long elapsedMs;

        Attempt(PocketHttp.Endpoint endpoint, String stage, String detail, long elapsedMs) {
            this(endpoint, stage, detail, DetailKind.RAW, 0, "", 0, elapsedMs);
        }

        Attempt(PocketHttp.Endpoint endpoint, String stage, String detail, DetailKind detailKind,
                int httpStatus, String relayCode, int timeoutLimitMs, long elapsedMs) {
            this.routeKey = endpoint != null && endpoint.channel != null ? endpoint.channel : "";
            this.route = routeLabel(this.routeKey);
            this.port = endpoint != null ? portOf(endpoint.baseUrl) : 0;
            this.stage = stage;
            this.detail = detail;
            this.detailKind = detailKind;
            this.httpStatus = httpStatus;
            this.relayCode = relayCode == null ? "" : relayCode;
            this.timeoutLimitMs = timeoutLimitMs;
            this.elapsedMs = elapsedMs;
        }

        String localizedRoute(Context context) {
            return routeLabel(context, routeKey);
        }

        String localizedStage(Context context) {
            return stageLabel(context, stage);
        }

        String localizedDetail(Context context) {
            if (context == null) return detail;
            switch (detailKind) {
                case DNS:
                    return str(context, R.string.probe_err_dns, detail);
                case TLS:
                    return str(context, R.string.probe_err_tls, detail);
                case MALFORMED:
                    return str(context, R.string.probe_err_malformed, detail);
                case CLEARTEXT_BLOCKED:
                    return str(context, R.string.probe_err_cleartext, detail);
                case API_ERROR:
                    return "HTTP " + httpStatus + relayDetail(context, relayCode);
                case TCP_TIMEOUT:
                    return strFmt(context, R.string.probe_err_tcp_timeout, detail, timeoutLimitMs);
                case READ_TIMEOUT:
                    return str(context, R.string.probe_err_read_timeout, detail);
                case TCP_CONNECT:
                    return str(context, R.string.probe_err_tcp_connect, detail);
                case INVALID_RESPONSE:
                    return strFmt(context, R.string.probe_err_invalid_response, detail, httpStatus);
                case HTTP_STATUS:
                    return "HTTP " + httpStatus;
                case IO_FAILED:
                    return str(context, R.string.probe_err_io, detail);
                case VPN_BYPASS_BLOCKED:
                    return str(context, R.string.probe_err_vpn_bypass_blocked, detail);
                case WRONG_GATEWAY:
                    return str(context, R.string.probe_err_wrong_gateway, detail);
                case AUTH_FAILED:
                    return str(context, R.string.probe_err_lan_auth_failed, detail);
                case MISSING_GATEWAY_ANCHOR:
                    return str(context, R.string.probe_err_missing_anchor, detail);
                case LAN_BYPASS_OK:
                    return str(context, R.string.probe_lan_bypass_ok, detail);
                case RAW:
                default:
                    return detail;
            }
        }
    }

    private final Context context;
    private final boolean connected;
    private final String modeKey;
    private final String mode;
    private final List<Attempt> attempts;
    private final long elapsedMs;
    private final String gatewayVersion;

    ConnectionProbe(boolean connected, String mode, List<Attempt> attempts, long elapsedMs, String gatewayVersion) {
        this(null, connected, mode, attempts, elapsedMs, gatewayVersion);
    }

    ConnectionProbe(Context context, boolean connected, String mode, List<Attempt> attempts, long elapsedMs, String gatewayVersion) {
        this.context = context != null ? context.getApplicationContext() : null;
        this.connected = connected;
        this.modeKey = mode == null ? "" : mode;
        this.mode = routeLabel(this.modeKey);
        this.attempts = attempts;
        this.elapsedMs = elapsedMs;
        this.gatewayVersion = gatewayVersion != null && gatewayVersion.matches("[0-9]{1,5}\\.[0-9]{1,5}\\.[0-9]{1,5}(-coordination\\.[0-9]{1,6})?")
                ? gatewayVersion : "";
    }

    private static String str(Context context, int resId, String fallback) {
        if (context == null) return fallback;
        try {
            String value = context.getString(resId);
            return value != null && !value.isEmpty() ? value : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static String strFmt(Context context, int resId, String fallback, Object... args) {
        if (context == null) return fallback;
        try {
            String value = context.getString(resId, args);
            return value != null && !value.isEmpty() ? value : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static String routeLabel(String route) {
        switch (route) {
            case "public":
            case "direct_mtls": return "公网 IPv6 / mTLS";
            case "lan": return "局域网";
            case "relay": return "HTTPS 中继";
            case "auto": return "自动";
            default: return "未知";
        }
    }

    private static String routeLabel(Context context, String route) {
        if (context == null) return routeLabel(route);
        switch (route) {
            case "public":
            case "direct_mtls": return str(context, R.string.probe_route_public, routeLabel(route));
            case "lan": return str(context, R.string.probe_route_lan, routeLabel(route));
            case "relay": return str(context, R.string.probe_route_relay, routeLabel(route));
            case "auto": return str(context, R.string.probe_route_auto, routeLabel(route));
            default: return str(context, R.string.probe_route_unknown, routeLabel(route));
        }
    }

    private static String stageLabel(Context context, String stage) {
        if (context == null || stage == null) return stage == null ? "" : stage;
        switch (stage) {
            case "DNS 解析": return str(context, R.string.probe_stage_dns, stage);
            case "TLS 验证": return str(context, R.string.probe_stage_tls, stage);
            case "连接配置": return str(context, R.string.probe_stage_config, stage);
            case "传输安全": return str(context, R.string.probe_stage_security, stage);
            case "TCP 建连": return str(context, R.string.probe_stage_tcp, stage);
            case "HTTP 读取": return str(context, R.string.probe_stage_http_read, stage);
            case "HTTP 回包": return str(context, R.string.probe_stage_http_resp, stage);
            case "中继鉴权": return str(context, R.string.probe_stage_relay_auth, stage);
            case "连接准备": return str(context, R.string.probe_stage_prepare, stage);
            case "局域网核验": return str(context, R.string.probe_stage_lan_admission, stage);
            default: return stage;
        }
    }

    private static int portOf(String endpoint) {
        try {
            URI uri = URI.create(endpoint);
            int port = uri.getPort();
            return port >= 1 && port <= 65535 ? port : port == -1 ? ("https".equals(uri.getScheme()) ? 443 : 80) : 0;
        } catch (IllegalArgumentException ignored) {
            return 0;
        }
    }

    static Attempt failed(PocketHttp.Endpoint endpoint, String phase, Exception error, int status, long elapsedMs) {
        boolean timedOut = false;
        boolean tcpError = false;
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof PocketHttp.CleartextNotPermittedException) {
                return new Attempt(endpoint, "传输安全", "公网禁止明文 HTTP（请改用 HTTPS 或云中继）",
                        DetailKind.CLEARTEXT_BLOCKED, 0, "", 0, elapsedMs);
            }
            if (cause instanceof UnknownHostException) {
                return new Attempt(endpoint, "DNS 解析", "域名解析失败", DetailKind.DNS, 0, "", 0, elapsedMs);
            }
            if (cause instanceof SSLException) {
                return new Attempt(endpoint, "TLS 验证", "证书校验或 TLS 握手失败", DetailKind.TLS, 0, "", 0, elapsedMs);
            }
            if (cause instanceof MalformedURLException) {
                return new Attempt(endpoint, "连接配置", "地址格式无效", DetailKind.MALFORMED, 0, "", 0, elapsedMs);
            }
            timedOut |= cause instanceof SocketTimeoutException
                    || cause instanceof ErrnoException && ((ErrnoException) cause).errno == OsConstants.ETIMEDOUT;
            tcpError |= cause instanceof ConnectException;
            if (cause.getCause() == cause) break;
        }
        if (error instanceof PocketHttp.ApiError) {
            PocketHttp.ApiError api = (PocketHttp.ApiError) error;
            return new Attempt(endpoint, phase, "HTTP " + api.status + relayDetail(api.code),
                    DetailKind.API_ERROR, api.status, api.code, 0, elapsedMs);
        }
        if (timedOut && "TCP 建连".equals(phase)) {
            int limitMs = PocketHttp.connectTimeoutFor(endpoint);
            return new Attempt(endpoint, phase, "建连超时（上限 " + limitMs + " ms）",
                    DetailKind.TCP_TIMEOUT, 0, "", limitMs, elapsedMs);
        }
        if (timedOut) {
            return new Attempt(endpoint, phase, "等待超时", DetailKind.READ_TIMEOUT, 0, "", 0, elapsedMs);
        }
        if (tcpError) {
            return new Attempt(endpoint, "TCP 建连", "无法建立连接", DetailKind.TCP_CONNECT, 0, "", 0, elapsedMs);
        }
        if (status >= 200 && status < 300) {
            return new Attempt(endpoint, phase, "网关响应无效（HTTP " + status + "）",
                    DetailKind.INVALID_RESPONSE, status, "", 0, elapsedMs);
        }
        if (status >= 300) {
            return new Attempt(endpoint, phase, "HTTP " + status, DetailKind.HTTP_STATUS, status, "", 0, elapsedMs);
        }
        return new Attempt(endpoint, phase, "连接或读取失败", DetailKind.IO_FAILED, 0, "", 0, elapsedMs);
    }

    static Attempt fromAdmissionOutcome(PocketHttp.Endpoint endpoint, LanAdmissionOutcome outcome) {
        long elapsed = outcome != null ? outcome.getElapsedMs() : 0L;
        LanAdmissionState state = outcome != null ? outcome.getState() : LanAdmissionState.NEGATIVE_UNREACHABLE;
        switch (state) {
            case POSITIVE_BYPASS:
                boolean vpnBypass = outcome.getBinding() != null && outcome.getBinding().isBypassedOverVpn();
                return vpnBypass
                        ? new Attempt(endpoint, "HTTP 回包", "HTTP 200（已绕过 VPN）", DetailKind.LAN_BYPASS_OK, 200, "", 0, elapsed)
                        : new Attempt(endpoint, "HTTP 回包", "HTTP 200", DetailKind.HTTP_STATUS, 200, "", 0, elapsed);
            case POSITIVE_DEFAULT:
                return new Attempt(endpoint, "HTTP 回包", "HTTP 200", DetailKind.HTTP_STATUS, 200, "", 0, elapsed);
            case NEGATIVE_VPN_BLOCKED:
                return new Attempt(endpoint, "局域网核验",
                        "物理局域网绑定被系统/VPN 拒绝且默认网不可达，已自动走公网/中继；如需家里直连，请在梯子中放行局域网或本应用",
                        DetailKind.VPN_BYPASS_BLOCKED, 0, "", 0, elapsed);
            case NEGATIVE_WRONG_GATEWAY:
                return new Attempt(endpoint, "局域网核验",
                        "当前 Wi-Fi 该地址不是目标电脑网关，已跳过并走公网/中继",
                        DetailKind.WRONG_GATEWAY, 0, "", 0, elapsed);
            case NEGATIVE_AUTH_FAILED:
                return new Attempt(endpoint, "局域网核验",
                        "局域网已找到目标电脑，但 App Key 校验未通过，请核对配对密钥",
                        DetailKind.AUTH_FAILED, 401, "", 0, elapsed);
            case NO_TRUSTED_ANCHOR:
                return new Attempt(endpoint, "局域网核验",
                        "缺少电脑编号锚点，请重新扫描电脑端最新二维码完成配对",
                        DetailKind.MISSING_GATEWAY_ANCHOR, 0, "", 0, elapsed);
            case NEGATIVE_UNREACHABLE:
            default:
                return new Attempt(endpoint, "TCP 建连", "建连超时（上限 " + (int) LanAdmissionController.STEP1_STAGE_CAP_MS + " ms）",
                        DetailKind.TCP_TIMEOUT, 0, "", (int) LanAdmissionController.STEP1_STAGE_CAP_MS, elapsed);
        }
    }

    private static String relayDetail(String code) {
        switch (code) {
            case "NODE_OFFLINE": return " · 电脑未连接中继";
            case "RELAY_AUTH":
            case "RELAY_SIGNATURE": return " · 中继鉴权失败";
            case "RELAY_ROUTE": return " · 中继未开放此入口";
            default: return "";
        }
    }

    private static String relayDetail(Context context, String code) {
        if (context == null) return relayDetail(code);
        switch (code) {
            case "NODE_OFFLINE": return str(context, R.string.probe_relay_node_offline, relayDetail(code));
            case "RELAY_AUTH":
            case "RELAY_SIGNATURE": return str(context, R.string.probe_relay_auth_failed, relayDetail(code));
            case "RELAY_ROUTE": return str(context, R.string.probe_relay_route_blocked, relayDetail(code));
            default: return "";
        }
    }

    public boolean isConnected() {
        return connected;
    }

    public String summary() {
        return summary(context);
    }

    private Attempt findActionableLanHint() {
        for (int i = 0; i < attempts.size() - 1; i++) {
            Attempt a = attempts.get(i);
            if (a.detailKind == DetailKind.VPN_BYPASS_BLOCKED
                    || a.detailKind == DetailKind.AUTH_FAILED
                    || a.detailKind == DetailKind.MISSING_GATEWAY_ANCHOR) {
                return a;
            }
        }
        return null;
    }

    public String summary(Context overrideContext) {
        Context ctx = overrideContext != null ? overrideContext : context;
        if (ctx == null) {
            if (attempts.isEmpty()) return "连接失败 · 未配置可用线路";
            Attempt last = attempts.get(attempts.size() - 1);
            String base = (connected ? "连通成功" : "连接失败") + " · " + last.route
                    + "\n" + last.stage + " · " + last.detail + " · " + elapsedMs + " ms";
            Attempt hint = connected ? findActionableLanHint() : null;
            return hint != null ? base + "\n" + hint.detail : base;
        }
        if (attempts.isEmpty()) {
            return str(ctx, R.string.probe_summary_no_route, "连接失败 · 未配置可用线路");
        }
        Attempt last = attempts.get(attempts.size() - 1);
        String statusText = connected
                ? str(ctx, R.string.probe_status_connected, "连通成功")
                : str(ctx, R.string.probe_status_failed, "连接失败");
        String base = statusText + " · " + last.localizedRoute(ctx)
                + "\n" + last.localizedStage(ctx) + " · " + last.localizedDetail(ctx) + " · " + elapsedMs + " ms";
        Attempt hint = connected ? findActionableLanHint() : null;
        return hint != null ? base + "\n" + hint.localizedDetail(ctx) : base;
    }

    public String copyText(String versionName, int versionCode) {
        return copyText(context, versionName, versionCode);
    }

    public String copyText(Context overrideContext, String versionName, int versionCode) {
        Context ctx = overrideContext != null ? overrideContext : context;
        if (ctx == null) {
            StringBuilder out = new StringBuilder("Pocket Cove 网关连接测试\n");
            out.append("应用版本：").append(versionName).append(" (").append(versionCode).append(")\n");
            if (!gatewayVersion.isEmpty()) out.append("网关版本：").append(gatewayVersion).append('\n');
            out.append("选路模式：").append(mode).append("\n结果：").append(connected ? "连通成功" : "连接失败");
            out.append("\n总耗时：").append(elapsedMs).append(" ms");
            if (attempts.isEmpty()) return out.append("\n详情：未配置可用线路").toString();
            for (Attempt attempt : attempts) {
                out.append("\n").append(attempt.route);
                if (attempt.port > 0) out.append(" · 端口 ").append(attempt.port);
                out.append(" · ").append(attempt.stage).append(" · ").append(attempt.detail)
                        .append(" · ").append(attempt.elapsedMs).append(" ms");
            }
            return out.toString();
        }
        String appName = str(ctx, R.string.app_name, "Pocket Cove");
        StringBuilder out = new StringBuilder(strFmt(ctx, R.string.probe_copy_title, appName + " 网关连接测试", appName)).append('\n');
        out.append(strFmt(ctx, R.string.probe_copy_app_ver, "应用版本：" + versionName + " (" + versionCode + ")", versionName, versionCode)).append('\n');
        if (!gatewayVersion.isEmpty()) {
            out.append(strFmt(ctx, R.string.probe_copy_gw_ver, "网关版本：" + gatewayVersion, gatewayVersion)).append('\n');
        }
        String localizedMode = routeLabel(ctx, modeKey);
        String resultLabel = connected
                ? str(ctx, R.string.probe_status_connected, "连通成功")
                : str(ctx, R.string.probe_status_failed, "连接失败");
        out.append(strFmt(ctx, R.string.probe_copy_mode, "选路模式：" + localizedMode, localizedMode)).append('\n');
        out.append(strFmt(ctx, R.string.probe_copy_result, "结果：" + resultLabel, resultLabel)).append('\n');
        out.append(strFmt(ctx, R.string.probe_copy_elapsed, "总耗时：" + elapsedMs + " ms", elapsedMs));
        if (attempts.isEmpty()) {
            return out.append('\n').append(str(ctx, R.string.probe_copy_no_route, "详情：未配置可用线路")).toString();
        }
        for (Attempt attempt : attempts) {
            out.append('\n').append(attempt.localizedRoute(ctx));
            if (attempt.port > 0) {
                out.append(strFmt(ctx, R.string.probe_copy_port, " · 端口 " + attempt.port, attempt.port));
            }
            out.append(" · ").append(attempt.localizedStage(ctx))
                    .append(" · ").append(attempt.localizedDetail(ctx))
                    .append(" · ").append(attempt.elapsedMs).append(" ms");
        }
        return out.toString();
    }
}
