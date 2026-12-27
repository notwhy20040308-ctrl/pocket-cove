package com.lumi.agentpocket;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;
import javax.net.ssl.SSLException;
import org.json.JSONObject;

/**
 * Package-private JSON response decoding, structured {@link PocketHttp.ApiError} mapping,
 * bounded stream reading, diagnostics classification, and SHA-256 digest helpers for {@link PocketHttp}.
 */
final class PocketHttpJsonAndCrypto {
    private PocketHttpJsonAndCrypto() {}

    static String optCleanString(JSONObject obj, String key, String fallback) {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return fallback;
        String value = obj.optString(key, fallback);
        return value == null ? fallback : value.trim();
    }

    static boolean wasDefinitelyRejected(PocketHttp.ApiError error) {
        if (error == null || error.earlierRouteFailed || "OP_CONFLICT".equals(error.code)) return false;
        if ("DELIVERY_UNCERTAIN".equals(error.code)) return false;
        if (error.detail != null) {
            if (error.detail.optBoolean("startUnconfirmed", false)) return false;
            String receiptState = optCleanString(error.detail, "receiptState", "");
            String outcome = optCleanString(error.detail, "outcome", "");
            if ("uncertain".equals(receiptState) || "uncertain".equals(outcome)) return false;
        }
        return (error.status == 400 && "INVALID_MESSAGE".equals(error.code))
                || (error.status == 404 && "RELAY_ROUTE".equals(error.code))
                || error.status == 403
                || error.status == 409
                || error.status == 413
                || error.status == 422
                || "NODE_OFFLINE".equals(error.code);
    }

    static String diagnosticAction(String path) {
        if (path.equals(MobileWireRoutes.HEALTH)) return "health";
        if (path.startsWith("/api/attachments/relay")) return "upload";
        if (path.startsWith("/api/attachments/")) return "download";
        if (path.startsWith("/api/operations/")) return "receipt";
        String extensionAction = PocketExtensionRegistry.diagnosticActionForPath(path);
        if (extensionAction != null) return extensionAction;
        if (path.startsWith("/api/app/themes/")) return "theme";
        if (path.startsWith("/api/app/updates/")) return "update";
        if (path.startsWith("/api/agents/sessions/") && path.contains("/media/")) {
            String base = path.split("\\?", 2)[0];
            if (base.endsWith("/thumb")) return "media_thumb";
            if (base.endsWith("/full")) return "media_full";
            return "media";
        }
        if (path.startsWith("/api/agents/sessions/") && path.split("\\?", 2)[0].endsWith("/messages")) return "messages";
        if (path.startsWith("/api/agents/sessions")) return "sessions";
        return "request";
    }

    static String diagnosticFailure(Exception error) {
        if (error instanceof PocketHttp.CleartextNotPermittedException) return "CLEARTEXT_BLOCKED";
        if (error instanceof UnknownHostException) return "DNS";
        if (error instanceof SSLException) return "TLS";
        if (error instanceof SocketTimeoutException) return "TIMEOUT";
        if (error instanceof ConnectException) return "CONNECT";
        return error instanceof IOException ? "IO" : "OTHER";
    }

    static String routeStepSummary(PocketHttp.Endpoint ep, Exception error) {
        String ch = ep == null || ep.channel == null ? "unknown" : ep.channel;
        if (error instanceof PocketHttp.ApiError) {
            PocketHttp.ApiError ae = (PocketHttp.ApiError) error;
            return ch + ":" + (!ae.code.isEmpty() ? ae.code : ("HTTP_" + ae.status));
        }
        return ch + ":" + diagnosticFailure(error);
    }

    static boolean isLanReadTimeout(PocketHttp.Endpoint ep, Exception err) {
        if (ep == null) return false;
        boolean actualPrivateLan = ep.lanBinding != null || PocketHttpRouting.isPrivateLanUrl(ep.baseUrl);
        return actualPrivateLan && err instanceof SocketTimeoutException
                && err.getMessage() != null && err.getMessage().toLowerCase(Locale.ROOT).contains("read timed out");
    }

    static void applyRouteSummary(Exception err, ArrayList<String> routeTrace) {
        if (err instanceof PocketHttp.ApiError && !routeTrace.isEmpty() && ((PocketHttp.ApiError) err).routeSummary.isEmpty()) {
            ((PocketHttp.ApiError) err).routeSummary = String.join(" -> ", routeTrace);
        }
    }

    static void tagRelayConnectionVia(PocketHttp.Endpoint ep, JSONObject response) throws Exception {
        if (!"relay".equals(ep.channel)) return;
        JSONObject connection = response.optJSONObject("connection");
        if (connection == null) {
            connection = new JSONObject();
            response.put("connection", connection);
        }
        connection.put("via", "relay");
    }

    static void recordFailureDiagnostic(Context context, String action, PocketHttp.Endpoint ep, long started, Exception error) {
        int status = error instanceof PocketHttp.ApiError ? ((PocketHttp.ApiError) error).status : 0;
        String code = error instanceof PocketHttp.ApiError
                ? ((PocketHttp.ApiError) error).code
                : diagnosticFailure(error);
        PocketDiagnostics.record(context, "network", action, ep.channel, "failure",
                android.os.SystemClock.elapsedRealtime() - started, status, code);
    }

    static byte[] readBoundedBytes(InputStream in, int maxBytes) throws IOException {
        if (in == null) return new byte[0];
        ByteArrayOutputStream buf = new ByteArrayOutputStream(Math.min(Math.max(maxBytes, 1024), 16384));
        try (InputStream s = in) {
            byte[] chunk = new byte[4096];
            int total = 0;
            int n;
            while ((n = s.read(chunk)) != -1) {
                total += n;
                if (total > maxBytes) {
                    throw new IOException("主题文件超过最大长度限制 (" + maxBytes + ")");
                }
                buf.write(chunk, 0, n);
            }
        }
        return buf.toByteArray();
    }

    static String sha256File(File file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[32 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                md.update(buf, 0, n);
            }
        }
        byte[] digest = md.digest();
        StringBuilder sb = new StringBuilder(64);
        for (byte b : digest) {
            sb.append(String.format(Locale.US, "%02x", b & 0xff));
        }
        return sb.toString();
    }

    static JSONObject readJsonResponse(HttpURLConnection conn) throws Exception {
        return readJsonResponse(conn, "");
    }

    static JSONObject readJsonResponse(HttpURLConnection conn, String channel) throws Exception {
        int status = MobileTransport.responseCode(conn);
        String headerHop = conn.getHeaderField("X-Pocket-Hop");
        if (status == 404 && conn.getURL().getPath().startsWith("/m/v1/")
                && conn.getHeaderField("X-Pocket-Transport-Version") == null) {
            PocketHttpExchange.MOBILE.invalidate(MobileTransport.origin(
                    conn.getURL().getProtocol() + "://" + conn.getURL().getAuthority()));
        }
        headerHop = headerHop == null ? "" : headerHop.trim();
        String headerCode = conn.getHeaderField("X-Pocket-Error-Code");
        headerCode = headerCode == null ? "" : headerCode.trim();

        InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        if (in != null) {
            try (InputStream s = in) {
                byte[] chunk = new byte[8192];
                int n;
                while ((n = s.read(chunk)) != -1) {
                    buf.write(chunk, 0, n);
                    if (buf.size() > 6 * 1024 * 1024) throw new IOException("响应内容过大");
                }
            }
        }
        String text = buf.toString("UTF-8");
        JSONObject json = null;
        boolean jsonParsed = false;
        try {
            json = text.isEmpty() ? new JSONObject() : new JSONObject(text);
            jsonParsed = true;
        } catch (Exception e) {
            if (status >= 200 && status < 300) {
                throw new IOException("网关返回非 JSON 内容 (HTTP " + status + ")");
            }
        }
        if (status < 200 || status >= 300) {
            if (!jsonParsed || json == null) {
                JSONObject d = new JSONObject();
                d.put("message", "网关返回非 JSON 内容 (HTTP " + status + ")");
                if (!headerHop.isEmpty()) d.put("hop", headerHop);
                if (!headerCode.isEmpty()) d.put("code", headerCode);
                throw new PocketHttp.ApiError(status, d, false, channel);
            }
            Object detail = json.opt("detail");
            JSONObject d;
            if (detail instanceof JSONObject) {
                d = new JSONObject(((JSONObject) detail).toString());
                if (optCleanString(d, "message", "").isEmpty()) {
                    String outerMsg = optCleanString(json, "message", "");
                    if (!outerMsg.isEmpty()) d.put("message", outerMsg);
                }
                if (optCleanString(d, "code", "").isEmpty()) {
                    String outerCode = optCleanString(json, "code", "");
                    if (outerCode.isEmpty()) outerCode = optCleanString(json, "error", "");
                    if (!outerCode.isEmpty()) d.put("code", outerCode);
                }
                String[] extraFields = new String[]{
                        "revision", "currentRevision", "latestRevision", "serverRevision",
                        "current", "modelSettings", "snapshot", "latest", "options", "controls"
                };
                for (String field : extraFields) {
                    if (!d.has(field) && json.has(field) && !json.isNull(field)) {
                        d.put(field, json.opt(field));
                    }
                }
            } else {
                d = new JSONObject(json.toString());
                String fallbackMsg = (detail != null && detail != JSONObject.NULL)
                        ? String.valueOf(detail)
                        : "请求失败 (" + status + ")";
                String msg = optCleanString(json, "message", fallbackMsg);
                d.put("message", msg.isEmpty() ? fallbackMsg : msg);
                String bodyCode = optCleanString(json, "code", "");
                if (bodyCode.isEmpty()) bodyCode = optCleanString(json, "error", "");
                d.put("code", bodyCode);
            }
            if (optCleanString(d, "hop", "").isEmpty()) {
                String hopVal = optCleanString(json, "hop", "");
                if (!hopVal.isEmpty()) d.put("hop", hopVal);
            }
            if (optCleanString(d, "phase", "").isEmpty()) {
                String phaseVal = optCleanString(json, "phase", "");
                if (!phaseVal.isEmpty()) d.put("phase", phaseVal);
            }
            if (!d.has("upstreamStatus") && json.has("upstreamStatus") && !json.isNull("upstreamStatus")) {
                d.put("upstreamStatus", json.optInt("upstreamStatus", 0));
            }
            if (optCleanString(d, "upstreamCode", "").isEmpty()) {
                String upCode = optCleanString(json, "upstreamCode", "");
                if (!upCode.isEmpty()) d.put("upstreamCode", upCode);
            }
            if (!d.has("retryable") && json.has("retryable") && !json.isNull("retryable")) {
                d.put("retryable", json.optBoolean("retryable", false));
            }
            if (optCleanString(d, "hop", "").isEmpty() && !headerHop.isEmpty()) {
                d.put("hop", headerHop);
            }
            if (optCleanString(d, "code", "").isEmpty() && !headerCode.isEmpty()) {
                d.put("code", headerCode);
            }
            PocketHttp.ApiError error = new PocketHttp.ApiError(status, d, false, channel);
            if (conn.getURL().getPath().startsWith("/m/v1/") && "not_forwarded".equals(json.optString("delivery"))
                    && error.code.equals(headerCode) && error.hop.equals(headerHop) && !headerCode.isEmpty()) {
                error.confirmedNotForwarded = Arrays.asList("gateway", "relay_connector", "relay_edge", "tailscale_edge").contains(headerHop);
            }
            throw error;
        }
        return json;
    }
}
