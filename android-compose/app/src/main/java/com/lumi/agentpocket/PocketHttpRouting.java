package com.lumi.agentpocket;

import android.content.Context;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.*;
import java.util.regex.Pattern;
import org.json.JSONObject;

/**
 * Package-private route selection, cooldown tracking, LAN/Tailscale background promotion,
 * RTT observation, health probing, and gateway identity persistence for {@link PocketHttp}.
 */
final class PocketHttpRouting {
    private static final long ROUTE_COOLDOWN_MS = 60_000L;
    private static final long LAN_ROUTE_COOLDOWN_MS = 15_000L;
    private static final long LAN_AUTO_PROBE_MIN_INTERVAL_MS = 20_000L;
    private static final long LAN_AUTO_PROBE_MAX_INTERVAL_MS = 90_000L;

    private static final ConcurrentHashMap<String, Long> ROUTE_COOLDOWN_UNTIL_MS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Long> LAN_AUTO_PROBE_NEXT_MS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Integer> LAN_AUTO_PROBE_FAILS = new ConcurrentHashMap<>();
    private static final AtomicBoolean LAN_AUTO_PROBE_RUNNING = new AtomicBoolean(false);
    private static final ExecutorService LAN_PROBE_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "PocketLanProbe");
        t.setDaemon(true);
        return t;
    });
    private static final Map<PocketStore, String> PREFERRED_LAN = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Pattern GATEWAY_UUID = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}",
            Pattern.CASE_INSENSITIVE);

    private PocketHttpRouting() {}

    static long effectiveNetworkRttMs() {
        long net = PocketHttp.lastNetworkRttMs;
        return net > 0 ? net : PocketHttp.lastRttMs;
    }

    private static boolean isLightweightRttPath(String path) {
        if (path == null) return false;
        return path.equals(MobileWireRoutes.HEALTH)
                || path.startsWith(MobileWireRoutes.HEALTH + "?")
                || path.startsWith(MobileWireRoutes.CURRENT_UPDATE);
    }

    static void recordObservedRtt(String path, long rttMs, boolean notModified) {
        long clamped = Math.max(1L, rttMs);
        PocketHttp.lastRttMs = clamped;
        boolean lightweight = isLightweightRttPath(path);
        if (lightweight || notModified) {
            PocketHttp.lastNetworkRttMs = clamped;
            PocketHttp.lastNetworkRttAtMs = System.currentTimeMillis();
        } else if (clamped < 1500L) {
            // Any fast 200 OK proves the active link is healthy and clears a stale >=1500ms wake/switch spike.
            PocketHttp.lastNetworkRttMs = clamped;
            PocketHttp.lastNetworkRttAtMs = System.currentTimeMillis();
        }
    }

    static boolean isPrivateLanUrl(String rawUrl) {
        String base = cleanUrl(rawUrl);
        if (base.isEmpty() || isTailscaleUrl(base)) return false;
        try {
            String host = URI.create(base).getHost();
            if (host == null) return false;
            String lower = host.trim().toLowerCase(Locale.ROOT);
            if (lower.startsWith("[") && lower.endsWith("]") && lower.length() > 2) {
                lower = lower.substring(1, lower.length() - 1);
            }
            if (lower.endsWith(".local")) return true;
            int[] octets = PocketHttpTls.parseStrictIpv4Octets(lower);
            if (octets == null) return false;
            return octets[0] == 10
                    || (octets[0] == 192 && octets[1] == 168)
                    || (octets[0] == 172 && octets[1] >= 16 && octets[1] <= 31)
                    || (octets[0] == 169 && octets[1] == 254);
        } catch (Exception ignored) {
            return false;
        }
    }

    static boolean isLocalLanTransportAvailable(Context context) {
        if (context == null) return true;
        try {
            android.net.ConnectivityManager cm = context.getSystemService(android.net.ConnectivityManager.class);
            if (cm == null) return true;
            android.net.Network active = cm.getActiveNetwork();
            if (active == null) return true;
            android.net.NetworkCapabilities caps = cm.getNetworkCapabilities(active);
            if (caps == null) return true;
            boolean hasWifiOrEth = caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET);
            boolean hasCellular = caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR);
            return hasWifiOrEth || !hasCellular;
        } catch (Throwable ignored) {
            return true;
        }
    }

    static ArrayList<PocketHttp.Endpoint> demoteUnreachablePrivateLan(
            ArrayList<PocketHttp.Endpoint> candidates, PocketStore store, boolean localLanAvailable) {
        if (localLanAvailable || candidates == null || candidates.size() <= 1) return candidates;
        String tailBase = store != null ? store.get("tailscale_base", "") : "";
        ArrayList<PocketHttp.Endpoint> reachable = new ArrayList<>(candidates.size());
        ArrayList<PocketHttp.Endpoint> privateLan = new ArrayList<>();
        for (PocketHttp.Endpoint ep : candidates) {
            if ("lan".equals(displayRouteKind(ep, tailBase)) && isPrivateLanUrl(ep.baseUrl)) {
                privateLan.add(ep);
            } else {
                reachable.add(ep);
            }
        }
        if (reachable.isEmpty() || privateLan.isEmpty()) return candidates;
        reachable.addAll(privateLan);
        return reachable;
    }

    static ArrayList<PocketHttp.Endpoint> orderedCandidates(Context context, PocketStore store) {
        return demoteUnreachablePrivateLan(candidateEndpoints(store), store, isLocalLanTransportAvailable(context));
    }

    static boolean isTailscaleUrl(String rawUrl) {
        String base = cleanUrl(rawUrl);
        if (base.isEmpty()) return false;
        try {
            String host = URI.create(base).getHost();
            if (host == null) return false;
            String lower = host.trim().toLowerCase(Locale.ROOT);
            if (lower.startsWith("[") && lower.endsWith("]") && lower.length() > 2) {
                lower = lower.substring(1, lower.length() - 1);
            }
            if (lower.endsWith(".ts.net") || lower.startsWith("fd7a:115c:a1e0:")) return true;
            int[] octets = PocketHttpTls.parseStrictIpv4Octets(lower);
            return octets != null && octets[0] == 100 && octets[1] >= 64 && octets[1] <= 127;
        } catch (Exception ignored) {
            return false;
        }
    }

    static String displayRouteKind(PocketHttp.Endpoint ep, String tailscaleBase) {
        if (ep == null || ep.channel == null) return "none";
        if ("relay".equals(ep.channel)) return "relay";
        if ("direct_mtls".equals(ep.channel)) return "direct_mtls";
        if ("lan".equals(ep.channel)) {
            String base = cleanUrl(ep.baseUrl);
            String tail = cleanUrl(tailscaleBase);
            if (!tail.isEmpty() && base.equals(tail)) return "tailscale";
            if (isTailscaleUrl(base)) return "tailscale";
            return "lan";
        }
        return ep.channel;
    }

    static String displayRouteKind(PocketHttp.Endpoint ep, PocketStore store) {
        return displayRouteKind(ep, store != null ? store.get("tailscale_base", "") : "");
    }

    static boolean isDirectLan(PocketHttp.Endpoint ep, PocketStore store) {
        return "lan".equals(displayRouteKind(ep, store));
    }

    private static String routeKindFromReader(BiFunction<String, String, String> read, PocketHttp.Endpoint ep) {
        if (ep == null) return "none";
        return displayRouteKind(ep, read != null ? read.apply("tailscale_base", "") : "");
    }

    private static String lastGoodRouteKind(BiFunction<String, String, String> read) {
        if (read == null) return "none";
        String lastBase = cleanUrl(read.apply("last_good_base", ""));
        String lastCh = read.apply("last_good_channel", "");
        if (lastBase.isEmpty() || lastCh == null || lastCh.isEmpty()) return "none";
        return routeKindFromReader(read, new PocketHttp.Endpoint(lastBase, lastCh));
    }

    static int pingConnectTimeoutFor(PocketHttp.Endpoint ep, PocketStore store) {
        String kind = displayRouteKind(ep, store);
        if ("lan".equals(kind)) {
            return Math.min(connectTimeoutFor(ep, store), PocketHttp.LAN_CONNECT_TIMEOUT_MS);
        }
        if ("tailscale".equals(kind)) {
            return Math.min(connectTimeoutFor(ep, store), PocketHttp.TAILSCALE_PING_CONNECT_TIMEOUT_MS);
        }
        return Math.min(connectTimeoutFor(ep, store), 5000);
    }

    static int pingReadTimeoutFor(PocketHttp.Endpoint ep, PocketStore store) {
        String kind = displayRouteKind(ep, store);
        if ("lan".equals(kind)) return 2600;
        if ("tailscale".equals(kind)) return PocketHttp.TAILSCALE_PING_READ_TIMEOUT_MS;
        return 6000;
    }

    static int activePingReadTimeoutFor(PocketHttp.Endpoint ep, PocketStore store) {
        String kind = displayRouteKind(ep, store);
        if ("lan".equals(kind)) return 3500;
        if ("tailscale".equals(kind)) return PocketHttp.TAILSCALE_PING_READ_TIMEOUT_MS;
        return 6000;
    }

    static int pingAttemptsFor(PocketHttp.Endpoint ep, PocketStore store) {
        return "lan".equals(displayRouteKind(ep, store)) ? 1 : 2;
    }

    static int fasterProbeTimeoutFor(PocketHttp.Endpoint ep, PocketStore store) {
        String kind = displayRouteKind(ep, store);
        if ("lan".equals(kind)) return 1400;
        if ("tailscale".equals(kind)) return PocketHttp.TAILSCALE_FASTER_PROBE_TIMEOUT_MS;
        return 4000;
    }

    static int fastIdConnectTimeoutFor(PocketHttp.Endpoint ep, PocketStore store) {
        String kind = displayRouteKind(ep, store);
        if ("lan".equals(kind)) return Math.min(connectTimeoutFor(ep, store), 2000);
        if ("tailscale".equals(kind)) return Math.min(connectTimeoutFor(ep, store), PocketHttp.TAILSCALE_FAST_ID_CONNECT_MS);
        return Math.min(connectTimeoutFor(ep, store), 4500);
    }

    static int fastIdReadTimeoutFor(PocketHttp.Endpoint ep, PocketStore store) {
        String kind = displayRouteKind(ep, store);
        if ("lan".equals(kind)) return 2500;
        if ("tailscale".equals(kind)) return PocketHttp.TAILSCALE_FAST_ID_READ_MS;
        return 4500;
    }

    static int probeReadTimeoutFor(PocketHttp.Endpoint ep, PocketStore store, int readMs) {
        int cap = "tailscale".equals(displayRouteKind(ep, store))
                ? PocketHttp.TAILSCALE_PROBE_READ_TIMEOUT_MS
                : PocketHttp.CONNECT_TIMEOUT_MS;
        return Math.min(readMs, cap);
    }

    static int readTimeoutFor(PocketHttp.Endpoint ep, PocketStore store, String method, String path) {
        if ("POST".equals(method) && "/api/agents/sessions".equals(path)) {
            return PocketHttp.CREATE_SESSION_READ_TIMEOUT_MS;
        }
        if ("tailscale".equals(displayRouteKind(ep, store))) {
            return PocketHttp.TAILSCALE_READ_TIMEOUT_MS;
        }
        return PocketHttp.DEFAULT_READ_TIMEOUT_MS;
    }

    static String probeGatewayIdFast(Context context, PocketStore store) {
        PocketHttp.Endpoint ep = activeEndpoint(store);
        if (ep == null) return null;
        HttpURLConnection conn = null;
        try {
            int connectMs = fastIdConnectTimeoutFor(ep, store);
            int readMs = fastIdReadTimeoutFor(ep, store);
            conn = PocketHttpExchange.open(context, store, ep, MobileWireRoutes.HEALTH, "GET", connectMs, readMs);
            conn.setUseCaches(false);
            if (conn.getResponseCode() == 200) {
                JSONObject health = PocketHttpJsonAndCrypto.readJsonResponse(conn, ep.channel);
                observeGateway(store, ep, MobileWireRoutes.HEALTH, conn, health);
                markRouteHealthy(ep);
                return health.optString("gatewayId", "");
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return null;
    }

    static String probeGatewayIdForPairing(Context context, String appKey, List<String> candidateUrls) {
        if (candidateUrls == null || candidateUrls.isEmpty()) return "";
        String cleanKey = appKey == null ? "" : appKey.trim();
        long deadlineMs = System.currentTimeMillis() + 4_500L;
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String raw : candidateUrls) {
            String cleaned = cleanUrl(raw);
            if (!cleaned.isEmpty()) unique.add(cleaned);
        }
        for (String baseUrl : unique) {
            long remainingMs = deadlineMs - System.currentTimeMillis();
            if (remainingMs < 400L) break;
            String channel = baseUrl.startsWith("https://") && !isTailscaleUrl(baseUrl) ? "direct_mtls" : "lan";
            if (!PocketHttpTls.isEndpointTransportPermitted(channel, baseUrl)) continue;
            HttpURLConnection conn = null;
            try {
                int connectMs = (int) Math.min(remainingMs, isPrivateLanUrl(baseUrl) ? 1400 : 2500);
                int readMs = (int) Math.min(Math.max(500L, remainingMs), 2500);
                conn = (HttpURLConnection) URI.create(baseUrl + MobileWireRoutes.HEALTH).toURL().openConnection();
                conn.setConnectTimeout(connectMs);
                conn.setReadTimeout(readMs);
                conn.setRequestMethod("GET");
                conn.setUseCaches(false);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("Accept", "application/json");
                conn.setRequestProperty("Connection", "close");
                if (!cleanKey.isEmpty()) {
                    conn.setRequestProperty("X-Pocket-App-Key", cleanKey);
                }
                if (conn instanceof javax.net.ssl.HttpsURLConnection && "direct_mtls".equals(channel) && context != null) {
                    try {
                        ((javax.net.ssl.HttpsURLConnection) conn).setSSLSocketFactory(PocketHttp.mtlsSocketFactory(context));
                    } catch (Exception ignored) {
                        // Public HTTPS without custom mTLS cert falls back to platform trust store.
                    }
                }
                int code = conn.getResponseCode();
                if (code == 200) {
                    JSONObject health = PocketHttpJsonAndCrypto.readJsonResponse(conn, channel);
                    if (health.optBoolean("ok", false) && "agent-pocket-gateway".equals(health.optString("app"))) {
                        String id = stampGateway(MobileWireRoutes.HEALTH, conn, health);
                        if (!id.isEmpty()) return id;
                    }
                }
            } catch (Exception ignored) {
                // Best-effort probe; caller falls back to appKey/endpoint matching.
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        return "";
    }

    static PocketHttp.PingResult pingActiveEndpoint(Context context, PocketStore store) {
        PocketHttp.Endpoint ep = activeEndpoint(store);
        if (ep == null) {
            return new PocketHttp.PingResult(false, "none", "", "", -1, "", "未配置网关地址");
        }
        int readMs = activePingReadTimeoutFor(ep, store);
        return pingSingleEndpoint(context, store, ep, connectTimeoutFor(ep, store), readMs);
    }

    static PocketHttp.PingResult pingAnyHealthyEndpoint(Context context, PocketStore store) {
        ArrayList<PocketHttp.Endpoint> candidates = orderedCandidates(context, store);
        if (candidates.isEmpty()) {
            return new PocketHttp.PingResult(false, "none", "", "", -1, "", "未配置网关地址");
        }
        PocketHttp.Endpoint first = candidates.get(0);
        PocketHttp.PingResult lastFailure = null;
        for (PocketHttp.Endpoint ep : candidates) {
            boolean isLan = isDirectLan(ep, store);
            int connectTimeoutMs = pingConnectTimeoutFor(ep, store);
            int readTimeoutMs = pingReadTimeoutFor(ep, store);
            int maxAttempts = pingAttemptsFor(ep, store);
            PocketHttp.PingResult res = null;
            for (int attempt = 0; attempt < maxAttempts; attempt++) {
                res = pingSingleEndpoint(context, store, ep, connectTimeoutMs, readTimeoutMs);
                if (res.ok) {
                    rememberSuccessfulRoute(store, first, ep);
                    if (isLan && ep.baseUrl.equals(cleanUrl(store.get("lan_base", BuildConfigLocal.LAN_BASE_URL)))) {
                        PREFERRED_LAN.put(store, ep.baseUrl);
                    }
                    return res;
                }
                if (attempt + 1 < maxAttempts && res.rttMs < connectTimeoutMs && candidates.size() == 1) {
                    // Absorb first-packet wake/VPN half-open socket blips before marking remote route failed.
                    try {
                        Thread.sleep(160L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return res;
                    }
                } else break;
            }
            markRouteFailedIfAlternatesExist(ep, candidates.size());
            lastFailure = res;
        }
        return lastFailure != null ? lastFailure : new PocketHttp.PingResult(false, "none", "", "", -1, "", "所有通道均不可达");
    }

    private static PocketHttp.PingResult pingSingleEndpoint(
            Context context, PocketStore store, PocketHttp.Endpoint ep, int connectMs, int readMs) {
        String kind = displayRouteKind(ep, store);
        long started = android.os.SystemClock.elapsedRealtime();
        HttpURLConnection conn = null;
        try {
            conn = PocketHttpExchange.open(context, store, ep, MobileWireRoutes.HEALTH, "GET", connectMs, readMs);
            conn.setUseCaches(false);
            int code = conn.getResponseCode();
            long elapsed = Math.max(1L, android.os.SystemClock.elapsedRealtime() - started);
            if (code == 200) {
                JSONObject health = PocketHttpJsonAndCrypto.readJsonResponse(conn, ep.channel);
                if (!health.optBoolean("ok", false) || !"agent-pocket-gateway".equals(health.optString("app"))) {
                    return new PocketHttp.PingResult(false, kind, ep.channel, ep.baseUrl, elapsed, "", "网关健康响应无效");
                }
                observeGateway(store, ep, MobileWireRoutes.HEALTH, conn, health);
                markRouteHealthy(ep);
                PocketHttp.lastNetworkRttMs = elapsed;
                PocketHttp.lastNetworkRttAtMs = System.currentTimeMillis();
                PocketHttp.lastRttMs = elapsed;
                return new PocketHttp.PingResult(true, kind, ep.channel, ep.baseUrl, elapsed, health.optString("version", ""), "");
            }
            return new PocketHttp.PingResult(false, kind, ep.channel, ep.baseUrl, elapsed, "", "HTTP " + code);
        } catch (Exception err) {
            long elapsed = Math.max(1L, android.os.SystemClock.elapsedRealtime() - started);
            return new PocketHttp.PingResult(false, kind, ep.channel, ep.baseUrl, elapsed, "", PocketHttpJsonAndCrypto.diagnosticFailure(err));
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    static int connectTimeoutFor(PocketHttp.Endpoint ep) {
        return connectTimeoutFor(ep, null);
    }

    static int connectTimeoutFor(PocketHttp.Endpoint ep, PocketStore store) {
        if (ep == null || !"lan".equals(ep.channel)) return PocketHttp.CONNECT_TIMEOUT_MS;
        if ("tailscale".equals(displayRouteKind(ep, store))) return PocketHttp.TAILSCALE_CONNECT_TIMEOUT_MS;
        String url = ep.baseUrl == null ? "" : ep.baseUrl.toLowerCase(Locale.ROOT);
        return url.startsWith("http://") ? PocketHttp.LAN_CONNECT_TIMEOUT_MS : PocketHttp.CONNECT_TIMEOUT_MS;
    }

    static String cleanGatewayId(String value) {
        String id = value == null ? "" : value.trim();
        return GATEWAY_UUID.matcher(id).matches() ? id.toLowerCase(Locale.ROOT) : "";
    }

    static String responseGatewayId(String header, JSONObject body) {
        String id = cleanGatewayId(header);
        if (!id.isEmpty() || body == null) return id;
        id = cleanGatewayId(body.optString("gatewayId"));
        JSONObject connection = body.optJSONObject("connection");
        return !id.isEmpty() || connection == null ? id : cleanGatewayId(connection.optString("gatewayId"));
    }

    static String knownGatewayId(PocketStore store, PocketHttp.Endpoint ep) {
        return ep == null ? "" : store.get("gateway_id|" + routeKey(ep), "");
    }

    static void rememberGatewayId(PocketStore store, PocketHttp.Endpoint ep, String id) {
        String previous = knownGatewayId(store, ep);
        if (!id.equals(previous)) {
            store.put("gateway_id|" + routeKey(ep), id);
            if (!previous.isEmpty() && ep != null) {
                PocketHttpExchange.MOBILE.invalidate(MobileTransport.origin(ep.baseUrl));
            }
        }
    }

    static String stampGateway(String path, HttpURLConnection conn, JSONObject body) throws Exception {
        int query = path.indexOf('?');
        String resource = query < 0 ? path : path.substring(0, query);
        boolean identifiesGateway = resource.equals(MobileWireRoutes.HEALTH) || resource.equals("/api/agents/sessions")
                || resource.startsWith("/api/operations/") || resource.equals("/api/attachments/relay")
                || (resource.startsWith("/api/agents/sessions/") && resource.endsWith("/messages"));
        String header = cleanGatewayId(conn.getHeaderField("X-Pocket-Gateway-Id"));
        String embedded = identifiesGateway ? responseGatewayId(null, body) : "";
        if (!header.isEmpty() && !embedded.isEmpty() && !header.equals(embedded)) {
            throw new IllegalStateException("响应中的电脑编号不一致");
        }
        String id = header.isEmpty() ? embedded : header;
        if (identifiesGateway && body != null && !id.isEmpty()) body.put("gatewayId", id);
        return id;
    }

    static void observeGateway(PocketStore store, PocketHttp.Endpoint ep, String path,
                               HttpURLConnection conn, JSONObject body) throws Exception {
        int query = path.indexOf('?');
        String resource = query < 0 ? path : path.substring(0, query);
        String id = stampGateway(path, conn, body);
        if (resource.equals(MobileWireRoutes.HEALTH) && body != null) {
            String versionKey = "mobile_gateway_version|" + routeKey(ep);
            String version = body.optString("version");
            if (!version.isEmpty() && !version.equals(store.get(versionKey, ""))) {
                PocketHttpExchange.MOBILE.invalidate(MobileTransport.origin(ep.baseUrl));
                store.put(versionKey, version);
            }
        }
        if (!id.isEmpty() || (resource.equals(MobileWireRoutes.HEALTH) && body != null)) {
            rememberGatewayId(store, ep, id);
        }
    }

    static String routeKey(PocketHttp.Endpoint ep) {
        return ep.channel + "|" + ep.baseUrl;
    }

    static void markRouteFailed(PocketHttp.Endpoint ep) {
        if (ep != null) {
            long cooldown = "lan".equals(ep.channel) ? LAN_ROUTE_COOLDOWN_MS : ROUTE_COOLDOWN_MS;
            ROUTE_COOLDOWN_UNTIL_MS.put(routeKey(ep), System.currentTimeMillis() + cooldown);
        }
    }

    static void markRouteFailedIfAlternatesExist(PocketHttp.Endpoint ep, int candidateCount) {
        if (candidateCount > 1) markRouteFailed(ep);
    }

    static void markRouteHealthy(PocketHttp.Endpoint ep) {
        if (ep != null) ROUTE_COOLDOWN_UNTIL_MS.remove(routeKey(ep));
    }

    static void clearRouteCooldowns() {
        ROUTE_COOLDOWN_UNTIL_MS.clear();
    }

    static boolean isRouteCoolingDown(PocketHttp.Endpoint ep) {
        Long until = ROUTE_COOLDOWN_UNTIL_MS.get(routeKey(ep));
        return until != null && until > System.currentTimeMillis();
    }

    static String activeBase(PocketStore store) {
        PocketHttp.Endpoint ep = activeEndpoint(store);
        return ep != null ? ep.baseUrl : "";
    }

    static PocketHttp.Endpoint activeEndpoint(PocketStore store) {
        ArrayList<PocketHttp.Endpoint> list = candidateEndpoints(store);
        return list.isEmpty() ? null : list.get(0);
    }

    static ArrayList<PocketHttp.Endpoint> candidateEndpoints(PocketStore store) {
        String mode = store.get("net_mode", "auto");
        String pub = cleanUrl(store.get("public_base", BuildConfigLocal.PUBLIC_BASE_URL));
        String lan = cleanUrl(store.get("lan_base", BuildConfigLocal.LAN_BASE_URL));
        String tail = cleanUrl(store.get("tailscale_base", ""));
        String relay = cleanUrl(store.get("relay_base", ""));
        ArrayList<PocketHttp.Endpoint> out = new ArrayList<>();

        if ("lan".equals(mode)) {
            if (!lan.isEmpty()) out.add(new PocketHttp.Endpoint(lan, "lan"));
            if (!tail.isEmpty() && !tail.equals(lan)) out.add(new PocketHttp.Endpoint(tail, "lan"));
            return out;
        }
        if ("public".equals(mode)) {
            if (!pub.isEmpty()) out.add(new PocketHttp.Endpoint(pub, "direct_mtls"));
            return out;
        }
        if ("relay".equals(mode)) {
            if (!relay.isEmpty()) out.add(new PocketHttp.Endpoint(relay, "relay"));
            return out;
        }

        String lastGood;
        String lastCh;
        synchronized (store) {
            lastGood = cleanUrl(store.get("last_good_base", ""));
            lastCh = store.get("last_good_channel", "");
        }
        String preferredLan = PREFERRED_LAN.get(store);
        if (!lan.isEmpty() && lan.equals(preferredLan) && !lan.equals(lastGood)) {
            out.add(new PocketHttp.Endpoint(lan, "lan"));
        }
        if (!lastGood.isEmpty() && !lastCh.isEmpty()) {
            out.add(new PocketHttp.Endpoint(lastGood, lastCh));
        }
        if (!lan.isEmpty() && !lan.equals(lastGood) && !lan.equals(preferredLan)) out.add(new PocketHttp.Endpoint(lan, "lan"));
        if (!tail.isEmpty() && !tail.equals(lastGood) && !tail.equals(lan)) out.add(new PocketHttp.Endpoint(tail, "lan"));
        if (!pub.isEmpty() && !pub.equals(lastGood)) out.add(new PocketHttp.Endpoint(pub, "direct_mtls"));
        if (isEmulator() && "default".equals(store.hostId)) {
            String emuHost = "http://10.0.2.2:8899";
            if (!emuHost.equals(lastGood) && !emuHost.equals(lan)) out.add(new PocketHttp.Endpoint(emuHost, "lan"));
        }
        if (!relay.isEmpty() && !relay.equals(lastGood)) out.add(new PocketHttp.Endpoint(relay, "relay"));
        if (out.size() > 1) {
            ArrayList<PocketHttp.Endpoint> healthy = new ArrayList<>(out.size());
            ArrayList<PocketHttp.Endpoint> cooled = new ArrayList<>();
            for (PocketHttp.Endpoint ep : out) {
                if (isRouteCoolingDown(ep)) cooled.add(ep); else healthy.add(ep);
            }
            healthy.addAll(cooled);
            return healthy;
        }
        return out;
    }

    private static boolean isEmulator() {
        String fp = android.os.Build.FINGERPRINT;
        String model = android.os.Build.MODEL;
        return (fp != null && (fp.contains("generic") || fp.contains("emulator")))
                || (model != null && (model.contains("Emulator") || model.contains("Android SDK") || model.contains("sdk_gphone")));
    }

    static String cleanUrl(String raw) {
        if (raw == null) return "";
        String t = raw.trim().replaceAll("/+$", "");
        return t.contains("YOUR_SUBDOMAIN") ? "" : t;
    }

    static boolean probeAndPreferFasterEndpoint(Context context, PocketStore store) {
        PocketHttp.LanHealthProbe probe = ep -> {
            long started = android.os.SystemClock.elapsedRealtime();
            int probeMs = fasterProbeTimeoutFor(ep, store);
            HttpURLConnection conn = PocketHttpExchange.open(context, store, ep, MobileWireRoutes.HEALTH, "GET", probeMs, probeMs);
            try {
                if (conn.getResponseCode() != 200) return false;
                JSONObject health;
                try (InputStream in = conn.getInputStream()) {
                    health = new JSONObject(new String(PocketHttpJsonAndCrypto.readBoundedBytes(in, 16 * 1024),
                            StandardCharsets.UTF_8));
                }
                if (!health.optBoolean("ok", false) || !"agent-pocket-gateway".equals(health.optString("app"))) return false;
                observeGateway(store, ep, MobileWireRoutes.HEALTH, conn, health);
                markRouteHealthy(ep);
                long probeRtt = Math.max(1, android.os.SystemClock.elapsedRealtime() - started);
                PocketHttp.lastRttMs = probeRtt;
                PocketHttp.lastNetworkRttMs = probeRtt;
                PocketHttp.lastNetworkRttAtMs = System.currentTimeMillis();
                return true;
            } finally {
                conn.disconnect();
            }
        };
        boolean localLanAvailable = isLocalLanTransportAvailable(context);
        String lanBase = cleanUrl(store.get("lan_base", BuildConfigLocal.LAN_BASE_URL));
        boolean skipUnreachablePrivateLan = !localLanAvailable && isPrivateLanUrl(lanBase);
        if (!skipUnreachablePrivateLan && probeAndPreferFasterEndpoint(store, store::get, (key, value) -> {
            store.put(key, value);
            if ("last_good_channel".equals(key)) {
                String promotedBase = cleanUrl(store.get("last_good_base", ""));
                if (!promotedBase.isEmpty()
                        && "lan".equals(displayRouteKind(new PocketHttp.Endpoint(promotedBase, value), store))) {
                    PREFERRED_LAN.put(store, promotedBase);
                }
            }
        }, probe)) {
            return true;
        }
        // Fallback: if home LAN is unreachable (or phone is on cellular-only 5G), try Tailscale private direct address before staying on Relay.
        return probeTailscaleFallback(store, store::get, store::put, probe);
    }

    static boolean probeTailscaleFallback(Object lock, BiFunction<String, String, String> read,
                                          BiConsumer<String, String> write, PocketHttp.LanHealthProbe probe) {
        final String tail;
        synchronized (lock) {
            tail = cleanUrl(read.apply("tailscale_base", ""));
            String lastGood = cleanUrl(read.apply("last_good_base", ""));
            String lastKind = lastGoodRouteKind(read);
            if (!"auto".equals(read.apply("net_mode", "auto")) || tail.isEmpty()
                    || "lan".equals(lastKind)
                    || ("tailscale".equals(lastKind) && tail.equals(lastGood))) return false;
        }
        try {
            if (!probe.isHealthy(new PocketHttp.Endpoint(tail, "lan"))) return false;
        } catch (Exception unreachable) {
            return false;
        }
        synchronized (lock) {
            String lastGood = cleanUrl(read.apply("last_good_base", ""));
            String lastKind = lastGoodRouteKind(read);
            if (!"auto".equals(read.apply("net_mode", "auto"))
                    || !tail.equals(cleanUrl(read.apply("tailscale_base", "")))
                    || "lan".equals(lastKind)
                    || ("tailscale".equals(lastKind) && tail.equals(lastGood))) return false;
            write.accept("last_good_base", tail);
            write.accept("last_good_channel", "lan");
        }
        return true;
    }

    static boolean shouldScheduleLanPromotion(BiFunction<String, String, String> read) {
        if (read == null || !"auto".equals(read.apply("net_mode", "auto"))) return false;
        String lan = cleanUrl(read.apply("lan_base", BuildConfigLocal.LAN_BASE_URL));
        String tail = cleanUrl(read.apply("tailscale_base", ""));
        if (lan.isEmpty() && tail.isEmpty()) return false;
        String lastGood = cleanUrl(read.apply("last_good_base", ""));
        String lastKind = lastGoodRouteKind(read);
        if ("lan".equals(lastKind) && !lan.isEmpty() && lan.equals(lastGood)) return false;
        if ("tailscale".equals(lastKind)) {
            return !lan.isEmpty() && !lan.equals(lastGood)
                    && "lan".equals(routeKindFromReader(read, new PocketHttp.Endpoint(lan, "lan")));
        }
        return true;
    }

    /**
     * Non-blocking, rate-limited background probe that automatically promotes the connection back
     * to LAN / Tailscale when currently serving traffic over Tailscale, Relay, or direct_mtls in auto mode.
     */
    static void maybeScheduleLanPromotion(Context context, PocketStore store) {
        if (context == null || store == null) return;
        synchronized (store) {
            if (!shouldScheduleLanPromotion(store::get)) return;
            if ("tailscale".equals(lastGoodRouteKind(store::get))
                    && !isLocalLanTransportAvailable(context)
                    && isPrivateLanUrl(store.get("lan_base", BuildConfigLocal.LAN_BASE_URL))) {
                return;
            }
        }
        String hostKey = store.hostId == null ? "default" : store.hostId;
        long now = System.currentTimeMillis();
        Long nextAt = LAN_AUTO_PROBE_NEXT_MS.get(hostKey);
        if (nextAt != null && now < nextAt) return;
        if (!LAN_AUTO_PROBE_RUNNING.compareAndSet(false, true)) return;
        Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        try {
            LAN_PROBE_EXECUTOR.execute(() -> {
                try {
                    boolean promoted = probeAndPreferFasterEndpoint(appCtx, store);
                    if (promoted) {
                        LAN_AUTO_PROBE_FAILS.remove(hostKey);
                        LAN_AUTO_PROBE_NEXT_MS.remove(hostKey);
                    } else {
                        int fails = LAN_AUTO_PROBE_FAILS.merge(hostKey, 1, Integer::sum);
                        long backoff = Math.min(LAN_AUTO_PROBE_MIN_INTERVAL_MS * Math.min(fails, 4), LAN_AUTO_PROBE_MAX_INTERVAL_MS);
                        LAN_AUTO_PROBE_NEXT_MS.put(hostKey, System.currentTimeMillis() + backoff);
                    }
                } catch (Throwable ignored) {
                    LAN_AUTO_PROBE_NEXT_MS.put(hostKey, System.currentTimeMillis() + LAN_AUTO_PROBE_MIN_INTERVAL_MS);
                } finally {
                    LAN_AUTO_PROBE_RUNNING.set(false);
                }
            });
        } catch (Throwable rejected) {
            LAN_AUTO_PROBE_RUNNING.set(false);
        }
    }

    static boolean shouldSwitchStreamToFasterRoute(PocketStore store, PocketHttp.Endpoint current) {
        if (store == null || current == null) return false;
        synchronized (store) {
            return shouldSwitchStreamToFasterRoute(store::get, current);
        }
    }

    static boolean shouldSwitchStreamToFasterRoute(BiFunction<String, String, String> read, PocketHttp.Endpoint current) {
        if (read == null || current == null) return false;
        if (!"auto".equals(read.apply("net_mode", "auto"))) return false;
        String currentKind = routeKindFromReader(read, current);
        if ("lan".equals(currentKind)) return false;
        String targetKind = lastGoodRouteKind(read);
        if ("lan".equals(targetKind)) return true;
        return "tailscale".equals(targetKind) && !"tailscale".equals(currentKind);
    }

    static boolean probeAndPreferFasterEndpoint(Object lock, BiFunction<String, String, String> read,
                                                BiConsumer<String, String> write, PocketHttp.LanHealthProbe probe) {
        final String lan;
        synchronized (lock) {
            lan = cleanUrl(read.apply("lan_base", BuildConfigLocal.LAN_BASE_URL));
            String lastGood = cleanUrl(read.apply("last_good_base", ""));
            String lastKind = lastGoodRouteKind(read);
            String lanKind = lan.isEmpty() ? "none" : routeKindFromReader(read, new PocketHttp.Endpoint(lan, "lan"));
            if (!"auto".equals(read.apply("net_mode", "auto")) || lan.isEmpty()
                    || (lan.equals(lastGood) && lanKind.equals(lastKind))) return false;
        }
        try {
            if (!probe.isHealthy(new PocketHttp.Endpoint(lan, "lan"))) return false;
        } catch (Exception unreachable) {
            return false;
        }
        synchronized (lock) {
            String lastGood = cleanUrl(read.apply("last_good_base", ""));
            String lastKind = lastGoodRouteKind(read);
            String lanKind = routeKindFromReader(read, new PocketHttp.Endpoint(lan, "lan"));
            if (!"auto".equals(read.apply("net_mode", "auto"))
                    || !lan.equals(cleanUrl(read.apply("lan_base", BuildConfigLocal.LAN_BASE_URL)))
                    || (lan.equals(lastGood) && lanKind.equals(lastKind))) return false;
            write.accept("last_good_base", lan);
            write.accept("last_good_channel", "lan");
        }
        return true;
    }

    static void rememberSuccessfulRoute(PocketStore store, PocketHttp.Endpoint first, PocketHttp.Endpoint used) {
        rememberSuccessfulRoute(store, store::get, store::put, () -> clearPreferredLan(store), first, used);
    }

    static void rememberSuccessfulRoute(Object lock, BiFunction<String, String, String> read,
                                        BiConsumer<String, String> write, Runnable clearPreferredLan,
                                        PocketHttp.Endpoint first, PocketHttp.Endpoint used) {
        synchronized (lock) {
            String firstKind = routeKindFromReader(read, first);
            String usedKind = routeKindFromReader(read, used);
            String lastKind = lastGoodRouteKind(read);
            // A request already in flight on a slower route (Tailscale or Relay) must not undo a more recent promotion.
            if ("auto".equals(read.apply("net_mode", "auto"))) {
                if ("lan".equals(lastKind) && !"lan".equals(firstKind) && !"lan".equals(usedKind)) return;
                if ("tailscale".equals(lastKind)
                        && !"lan".equals(firstKind) && !"tailscale".equals(firstKind)
                        && !"lan".equals(usedKind) && !"tailscale".equals(usedKind)) return;
            }
            if ("lan".equals(firstKind) && !"lan".equals(usedKind)) clearPreferredLan.run();
            write.accept("last_good_base", used.baseUrl);
            write.accept("last_good_channel", used.channel);
        }
    }

    static void clearPreferredLan(PocketStore store) {
        PREFERRED_LAN.remove(store);
    }

    static ConnectionProbe probeHealth(Context context, PocketStore store) {
        long started = android.os.SystemClock.elapsedRealtime();
        String mode = store.get("net_mode", "auto");
        ArrayList<ConnectionProbe.Attempt> attempts = new ArrayList<>();
        JSONObject health = null;
        try {
            health = PocketHttpExchange.requestInternal(context, store, "GET", MobileWireRoutes.HEALTH, null, null, attempts);
        } catch (Exception ignored) {
            // The safe per-route details are recorded where connect and read occur.
        }
        return new ConnectionProbe(context, health != null, mode, attempts,
                android.os.SystemClock.elapsedRealtime() - started, health == null ? null : health.optString("version"));
    }
}
