package com.lumi.agentpocket;

import android.content.Context;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import javax.net.ssl.*;

/**
 * Embedded-mTLS + Relay-Isolated core HTTP transport for AgentPocket.
 * Enforces strict credential isolation per docs/DATA-SCHEMA.md:
 * - Direct Edge (IPv6 mTLS): client.p12 SSLSocketFactory + X-Pocket-App-Key
 * - Home LAN: X-Pocket-App-Key
 * - Cloud Relay: HTTPS, device pairing and end-to-end request signatures
 *
 * Domain-specific clients live in:
 * - {@link PocketAttachmentClient} (attachment chunked upload, disk cache & sampled bitmaps)
 * - {@link PocketUpdateDownloader} (signed APK / delta Range-resume downloader)
 * - {@link PocketStreamClient} (SSE streaming with Last-Event-ID resume & route failover)
 */
public final class PocketHttp {
    static final int CONNECT_TIMEOUT_MS = 5500;
    static final int LAN_CONNECT_TIMEOUT_MS = 1600;
    private static final long ROUTE_COOLDOWN_MS = 60_000L;
    private static final long LAN_ROUTE_COOLDOWN_MS = 15_000L;
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> ROUTE_COOLDOWN_UNTIL_MS =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<String, SSLSocketFactory> mtlsByHost = new java.util.HashMap<>();
    public static volatile long lastRttMs = -1;
    public static volatile long lastNetworkRttMs = -1;
    public static volatile long lastNetworkRttAtMs = 0;
    private static final java.util.Map<PocketStore, String> PREFERRED_LAN =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    public static final class PingResult {
        public final boolean ok;
        public final String routeKind;
        public final String channel;
        public final String baseUrl;
        public final long rttMs;
        public final String gatewayVersion;
        public final String error;

        PingResult(boolean ok, String routeKind, String channel, String baseUrl, long rttMs, String gatewayVersion, String error) {
            this.ok = ok;
            this.routeKind = routeKind;
            this.channel = channel;
            this.baseUrl = baseUrl;
            this.rttMs = rttMs;
            this.gatewayVersion = gatewayVersion;
            this.error = error;
        }
    }

    public static long effectiveNetworkRttMs() {
        long net = lastNetworkRttMs;
        return net > 0 ? net : lastRttMs;
    }

    private static boolean isLightweightRttPath(String path) {
        if (path == null) return false;
        return path.equals("/api/health")
                || path.startsWith("/api/health?")
                || path.startsWith("/api/app/updates/current");
    }

    static void recordObservedRtt(String path, long rttMs, boolean notModified) {
        long clamped = Math.max(1L, rttMs);
        lastRttMs = clamped;
        boolean lightweight = isLightweightRttPath(path);
        if (lightweight || notModified) {
            lastNetworkRttMs = clamped;
            lastNetworkRttAtMs = System.currentTimeMillis();
        } else if (clamped < 1500L) {
            // Any fast 200 OK proves the active link is healthy and clears a stale >=1500ms wake/switch spike.
            lastNetworkRttMs = clamped;
            lastNetworkRttAtMs = System.currentTimeMillis();
        }
    }

    public static String displayRouteKind(Endpoint ep, PocketStore store) {
        if (ep == null || ep.channel == null) return "none";
        if ("relay".equals(ep.channel)) return "relay";
        if ("direct_mtls".equals(ep.channel)) return "direct_mtls";
        if ("lan".equals(ep.channel)) {
            String base = cleanUrl(ep.baseUrl);
            String tail = store != null ? cleanUrl(store.get("tailscale_base", "")) : "";
            if (!tail.isEmpty() && base.equals(tail)) return "tailscale";
            try {
                String host = URI.create(base).getHost();
                if (host != null) {
                    String lower = host.trim().toLowerCase(java.util.Locale.ROOT);
                    if (lower.startsWith("[") && lower.endsWith("]") && lower.length() > 2) {
                        lower = lower.substring(1, lower.length() - 1);
                    }
                    if (lower.endsWith(".ts.net") || lower.startsWith("fd7a:115c:a1e0:")) return "tailscale";
                    int[] octets = parseStrictIpv4Octets(lower);
                    if (octets != null && octets[0] == 100 && octets[1] >= 64 && octets[1] <= 127) {
                        return "tailscale";
                    }
                }
            } catch (Exception ignored) {
            }
            return "lan";
        }
        return ep.channel;
    }

    public static void clearRouteCooldowns() {
        ROUTE_COOLDOWN_UNTIL_MS.clear();
    }

    public static void markForegroundResumed() {
        clearRouteCooldowns();
    }

    static int connectTimeoutFor(Endpoint ep) {
        if (ep == null || !"lan".equals(ep.channel)) return CONNECT_TIMEOUT_MS;
        String url = ep.baseUrl == null ? "" : ep.baseUrl.toLowerCase(java.util.Locale.ROOT);
        return url.startsWith("http://") ? LAN_CONNECT_TIMEOUT_MS : CONNECT_TIMEOUT_MS;
    }

    private static final java.util.regex.Pattern GATEWAY_UUID = java.util.regex.Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}",
            java.util.regex.Pattern.CASE_INSENSITIVE);

    static String cleanGatewayId(String value) {
        String id = value == null ? "" : value.trim();
        return GATEWAY_UUID.matcher(id).matches() ? id.toLowerCase(java.util.Locale.ROOT) : "";
    }

    static String responseGatewayId(String header, JSONObject body) {
        String id = cleanGatewayId(header);
        if (!id.isEmpty() || body == null) return id;
        id = cleanGatewayId(body.optString("gatewayId"));
        JSONObject connection = body.optJSONObject("connection");
        return !id.isEmpty() || connection == null ? id : cleanGatewayId(connection.optString("gatewayId"));
    }

    static String knownGatewayId(PocketStore store, Endpoint ep) {
        return ep == null ? "" : store.get("gateway_id|" + routeKey(ep), "");
    }

    static void rememberGatewayId(PocketStore store, Endpoint ep, String id) {
        if (!id.equals(knownGatewayId(store, ep))) store.put("gateway_id|" + routeKey(ep), id);
    }

    private static void observeGateway(PocketStore store, Endpoint ep, String path,
                                       HttpURLConnection conn, JSONObject body) throws Exception {
        int query = path.indexOf('?');
        String resource = query < 0 ? path : path.substring(0, query);
        boolean identifiesGateway = resource.equals("/api/health") || resource.equals("/api/agents/sessions")
                || (resource.startsWith("/api/agents/sessions/") && resource.endsWith("/messages"));
        String id = responseGatewayId(conn.getHeaderField("X-Pocket-Gateway-Id"), identifiesGateway ? body : null);
        if (!id.isEmpty() || (resource.equals("/api/health") && body != null)) {
            rememberGatewayId(store, ep, id);
        }
        if (identifiesGateway && body != null && !id.isEmpty()) body.put("gatewayId", id);
    }

    private static String routeKey(Endpoint ep) {
        return ep.channel + "|" + ep.baseUrl;
    }

    private static void markRouteFailed(Endpoint ep) {
        if (ep != null) {
            long cooldown = "lan".equals(ep.channel) ? LAN_ROUTE_COOLDOWN_MS : ROUTE_COOLDOWN_MS;
            ROUTE_COOLDOWN_UNTIL_MS.put(routeKey(ep), System.currentTimeMillis() + cooldown);
        }
    }

    private static void markRouteHealthy(Endpoint ep) {
        if (ep != null) {
            ROUTE_COOLDOWN_UNTIL_MS.remove(routeKey(ep));
        }
    }

    private static boolean isRouteCoolingDown(Endpoint ep) {
        Long until = ROUTE_COOLDOWN_UNTIL_MS.get(routeKey(ep));
        return until != null && until > System.currentTimeMillis();
    }

    public static final class Endpoint {
        public final String baseUrl;
        public final String channel; // "direct_mtls" | "lan" | "relay"

        // Pending reads, writes and SSE use the pairing observed with their global feed.
        final String boundRelayInvite;

        Endpoint(String baseUrl, String channel) {
            this(baseUrl, channel, null);
        }

        Endpoint(String baseUrl, String channel, String boundRelayInvite) {
            this.baseUrl = baseUrl;
            this.channel = channel;
            this.boundRelayInvite = boundRelayInvite;
        }
    }

    public static final class ApiError extends Exception {
        public final int status;
        public final String code;
        public final JSONObject detail;
        public final String channel;
        public final String hop;
        public final String phase;
        public final int upstreamStatus;
        public final String upstreamCode;
        public final boolean retryable;
        public String routeSummary = "";
        private boolean earlierRouteFailed;
        RequestStage beforeRequest;

        public ApiError(int status, JSONObject detail) {
            this(status, detail, false, "");
        }

        ApiError(int status, JSONObject detail, boolean earlierRouteFailed) {
            this(status, detail, earlierRouteFailed, "");
        }

        public ApiError(int status, JSONObject detail, boolean earlierRouteFailed, String channel) {
            super(resolveErrorMessage(status, detail));
            this.status = status;
            this.detail = detail == null ? new JSONObject() : detail;
            String resolvedCode = optCleanString(this.detail, "code", "");
            if (resolvedCode.isEmpty()) resolvedCode = optCleanString(this.detail, "error", "");
            this.code = resolvedCode;
            this.earlierRouteFailed = earlierRouteFailed;
            this.channel = (channel != null && !channel.isEmpty())
                    ? channel
                    : optCleanString(this.detail, "channel", "");
            this.hop = optCleanString(this.detail, "hop", "");
            this.phase = optCleanString(this.detail, "phase", "");
            this.upstreamStatus = this.detail.has("upstreamStatus") && !this.detail.isNull("upstreamStatus")
                    ? this.detail.optInt("upstreamStatus", 0)
                    : 0;
            this.upstreamCode = optCleanString(this.detail, "upstreamCode", "");
            this.retryable = this.detail.has("retryable") && !this.detail.isNull("retryable")
                    && this.detail.optBoolean("retryable", false);
            this.routeSummary = optCleanString(this.detail, "routeSummary", "");
        }

        private static String resolveErrorMessage(int status, JSONObject detail) {
            String msg = optCleanString(detail, "message", "");
            return msg.isEmpty() ? "请求失败 (" + status + ")" : msg;
        }
    }

    private static String optCleanString(JSONObject obj, String key, String fallback) {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return fallback;
        String value = obj.optString(key, fallback);
        return value == null ? fallback : value.trim();
    }

    private static String routeStepSummary(Endpoint ep, Exception error) {
        String ch = ep == null || ep.channel == null ? "unknown" : ep.channel;
        if (error instanceof ApiError) {
            ApiError ae = (ApiError) error;
            String label = !ae.code.isEmpty() ? ae.code : ("HTTP_" + ae.status);
            return ch + ":" + label;
        }
        return ch + ":" + diagnosticFailure(error);
    }

    public enum RequestStage { PROBE, PREPARE, AUTHENTICATE, CONNECT, NO_ENDPOINT }

    /** The requested operation never began on any attempted route. */
    public static final class RequestNotForwarded extends IOException {
        public final RequestStage stage;
        public String routeSummary = "";

        RequestNotForwarded(RequestStage stage, Exception cause) {
            super(cause.getMessage(), cause);
            this.stage = stage;
        }
    }

    public static boolean wasNotForwarded(Exception error) {
        if (error instanceof RequestNotForwarded) return true;
        if (!(error instanceof ApiError)) return false;
        ApiError api = (ApiError) error;
        return !api.earlierRouteFailed && api.beforeRequest != null;
    }

    public static boolean wasDefinitelyRejected(ApiError error) {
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

    private static final String IMPORTED_MTLS_CERT_FILE = "mtls_client.p12";
    private static final String IMPORTED_MTLS_CA_FILE = "mtls_ca.pem";
    private static final String STORE_KEY_APP_KEY = "app_key";
    private static final String STORE_KEY_MTLS_P12_PASS = "mtls_p12_pass";

    static String resolveAppKey(String runtimeOverride, String buildDefault) {
        String runtime = runtimeOverride == null ? "" : runtimeOverride.trim();
        if (!runtime.isEmpty()) return runtime;
        return buildDefault == null ? "" : buildDefault.trim();
    }

    public static String activeAppKey(PocketStore store) {
        String runtime = store == null ? "" : store.get(STORE_KEY_APP_KEY, "");
        return resolveAppKey(runtime, store == null || "default".equals(store.hostId) ? BuildConfigLocal.APP_KEY : "");
    }

    public static synchronized void invalidateMtlsCache() {
        mtlsByHost.clear();
    }

    private static File credentialFile(Context context, String hostId, String name) {
        return new File(context.getFilesDir(), "default".equals(hostId) ? name : hostId + "-" + name);
    }

    public static boolean hasImportedMtlsCert(Context context) {
        if (context == null) return false;
        File file = credentialFile(context, PairedHostRegistry.activeId(context), IMPORTED_MTLS_CERT_FILE);
        return file.isFile() && file.length() > 0L;
    }

    public static boolean hasBuiltInMtlsCert(Context context) {
        if (context == null || !"default".equals(PairedHostRegistry.activeId(context))) return false;
        try (InputStream ignored = context.getAssets().open("client.p12")) {
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    public static void importMtlsCert(Context context, PocketStore store, byte[] p12Bytes, String password) throws Exception {
        if (context == null) throw new IllegalArgumentException("Context is required");
        if (p12Bytes == null || p12Bytes.length == 0) {
            throw new IllegalArgumentException("Certificate file is empty");
        }
        String safePass = password == null ? "" : password;
        char[] passChars = safePass.toCharArray();

        // Validate PKCS12 keystore & password BEFORE persisting to filesDir/store.
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = new ByteArrayInputStream(p12Bytes)) {
            ks.load(in, passChars);
        }
        if (ks.size() <= 0) {
            throw new IllegalArgumentException("Certificate keystore contains no entries");
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, passChars);

        File dir = context.getFilesDir();
        if (dir != null && !dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        String targetHostId = store != null ? store.hostId : PairedHostRegistry.activeId(context);
        File target = credentialFile(context, targetHostId, IMPORTED_MTLS_CERT_FILE);
        File tmp = new File(target.getParentFile(), target.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(p12Bytes);
            out.getFD().sync();
        }
        if (!tmp.renameTo(target)) {
            try (FileOutputStream out = new FileOutputStream(target)) {
                out.write(p12Bytes);
                out.getFD().sync();
            } finally {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }
        if (store != null) {
            store.put(STORE_KEY_MTLS_P12_PASS, safePass);
        }
        invalidateMtlsCache();
    }

    public static void clearImportedMtlsCert(Context context, PocketStore store) {
        if (context != null) {
            String targetHostId = store != null ? store.hostId : PairedHostRegistry.activeId(context);
            File target = credentialFile(context, targetHostId, IMPORTED_MTLS_CERT_FILE);
            if (target.exists()) {
                //noinspection ResultOfMethodCallIgnored
                target.delete();
            }
        }
        if (store != null) {
            store.put(STORE_KEY_MTLS_P12_PASS, "");
        }
        invalidateMtlsCache();
    }

    public static synchronized SSLSocketFactory mtlsSocketFactory(Context context) throws Exception {
        return mtlsSocketFactory(context, new PocketStore(context));
    }

    public static synchronized SSLSocketFactory mtlsSocketFactory(Context context, PocketStore store) throws Exception {
        String hostId = store != null ? store.hostId : PairedHostRegistry.activeId(context);
        SSLSocketFactory cached = mtlsByHost.get(hostId);
        if (cached != null) return cached;
        KeyStore ks = KeyStore.getInstance("PKCS12");
        File imported = credentialFile(context, hostId, IMPORTED_MTLS_CERT_FILE);
        char[] pass;
        if (imported.isFile() && imported.length() > 0L) {
            String storedPass = store != null ? store.get(STORE_KEY_MTLS_P12_PASS, "") : "";
            pass = storedPass == null ? new char[0] : storedPass.toCharArray();
            try (InputStream in = new FileInputStream(imported)) {
                ks.load(in, pass);
            }
        } else if ("default".equals(hostId)) {
            String builtInPass = BuildConfigLocal.P12_PASSWORD == null ? "" : BuildConfigLocal.P12_PASSWORD;
            pass = builtInPass.toCharArray();
            try (InputStream in = context.getAssets().open("client.p12")) {
                ks.load(in, pass);
            }
        } else {
            throw new IOException("No mTLS client certificate configured for host " + hostId);
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, pass);

        TrustManager[] trustManagers = buildTrustManagers(context, hostId);

        SSLContext sc = SSLContext.getInstance("TLS");
        sc.init(kmf.getKeyManagers(), trustManagers, new SecureRandom());
        SSLSocketFactory factory = sc.getSocketFactory();
        mtlsByHost.put(hostId, factory);
        return factory;
    }

    private static TrustManager[] buildTrustManagers(Context context, String hostId) throws Exception {
        TrustManagerFactory defaultTmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        defaultTmf.init((KeyStore) null);
        File customCaFile = credentialFile(context, hostId, IMPORTED_MTLS_CA_FILE);
        if (!customCaFile.isFile() || customCaFile.length() <= 0L) {
            return defaultTmf.getTrustManagers();
        }
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        Collection<? extends Certificate> certs;
        try (InputStream caIn = new FileInputStream(customCaFile)) {
            certs = cf.generateCertificates(caIn);
        }
        if (certs == null || certs.isEmpty()) {
            return defaultTmf.getTrustManagers();
        }
        KeyStore customTrustStore = KeyStore.getInstance(KeyStore.getDefaultType());
        customTrustStore.load(null, null);
        int idx = 0;
        for (Certificate cert : certs) {
            customTrustStore.setCertificateEntry("custom_ca_" + (idx++), cert);
        }
        TrustManagerFactory customTmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        customTmf.init(customTrustStore);

        X509TrustManager systemTm = findX509TrustManager(defaultTmf.getTrustManagers());
        X509TrustManager customTm = findX509TrustManager(customTmf.getTrustManagers());
        if (systemTm != null && customTm != null) {
            return new TrustManager[]{new CompositeX509TrustManager(systemTm, customTm)};
        }
        return customTmf.getTrustManagers();
    }

    private static X509TrustManager findX509TrustManager(TrustManager[] managers) {
        if (managers == null) return null;
        for (TrustManager tm : managers) {
            if (tm instanceof X509TrustManager) return (X509TrustManager) tm;
        }
        return null;
    }

    private static final class CompositeX509TrustManager implements X509TrustManager {
        private final X509TrustManager primary;
        private final X509TrustManager secondary;

        CompositeX509TrustManager(X509TrustManager primary, X509TrustManager secondary) {
            this.primary = primary;
            this.secondary = secondary;
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            try {
                primary.checkClientTrusted(chain, authType);
            } catch (CertificateException primaryErr) {
                secondary.checkClientTrusted(chain, authType);
            }
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            try {
                primary.checkServerTrusted(chain, authType);
            } catch (CertificateException primaryErr) {
                secondary.checkServerTrusted(chain, authType);
            }
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            List<X509Certificate> out = new ArrayList<>();
            X509Certificate[] p = primary.getAcceptedIssuers();
            if (p != null) Collections.addAll(out, p);
            X509Certificate[] s = secondary.getAcceptedIssuers();
            if (s != null) Collections.addAll(out, s);
            return out.toArray(new X509Certificate[0]);
        }
    }

    public static String activeBase(PocketStore store) {
        Endpoint ep = activeEndpoint(store);
        return ep != null ? ep.baseUrl : "";
    }

    public static Endpoint activeEndpoint(PocketStore store) {
        ArrayList<Endpoint> list = candidateEndpoints(store);
        return list.isEmpty() ? null : list.get(0);
    }

    public static ArrayList<Endpoint> candidateEndpoints(PocketStore store) {
        String mode = store.get("net_mode", "auto");
        String pub = cleanUrl(store.get("public_base", BuildConfigLocal.PUBLIC_BASE_URL));
        String lan = cleanUrl(store.get("lan_base", BuildConfigLocal.LAN_BASE_URL));
        String tailscale = cleanUrl(store.get("tailscale_base", ""));
        String relay = cleanUrl(store.get("relay_base", ""));
        ArrayList<Endpoint> out = new ArrayList<>();

        if ("lan".equals(mode)) {
            if (!lan.isEmpty()) out.add(new Endpoint(lan, "lan"));
            if (!tailscale.isEmpty() && !tailscale.equals(lan)) out.add(new Endpoint(tailscale, "lan"));
            return out;
        }
        if ("public".equals(mode)) {
            if (!pub.isEmpty()) out.add(new Endpoint(pub, "direct_mtls"));
            return out;
        }
        if ("relay".equals(mode)) {
            if (!relay.isEmpty()) out.add(new Endpoint(relay, "relay"));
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
            out.add(new Endpoint(lan, "lan"));
        }
        if (!lastGood.isEmpty() && !lastCh.isEmpty()) {
            out.add(new Endpoint(lastGood, lastCh));
        }
        if (!pub.isEmpty() && !pub.equals(lastGood)) out.add(new Endpoint(pub, "direct_mtls"));
        if (!lan.isEmpty() && !lan.equals(lastGood) && !lan.equals(preferredLan)) out.add(new Endpoint(lan, "lan"));
        if (!tailscale.isEmpty() && !tailscale.equals(lastGood) && !tailscale.equals(lan)) out.add(new Endpoint(tailscale, "lan"));
        if (isEmulator() && "default".equals(store.hostId)) {
            String emuHost = "http://10.0.2.2:8899";
            if (!emuHost.equals(lastGood) && !emuHost.equals(lan)) out.add(new Endpoint(emuHost, "lan"));
        }
        if (!relay.isEmpty() && !relay.equals(lastGood)) out.add(new Endpoint(relay, "relay"));
        if (out.size() > 1) {
            ArrayList<Endpoint> healthy = new ArrayList<>(out.size());
            ArrayList<Endpoint> cooled = new ArrayList<>();
            for (Endpoint ep : out) {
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

    public static String cleanUrl(String raw) {
        if (raw == null) return "";
        String t = raw.trim().replaceAll("/+$", "");
        if (t.contains("YOUR_SUBDOMAIN")) return "";
        return t;
    }

    public static final class CleartextNotPermittedException extends IOException {
        public CleartextNotPermittedException(String message) {
            super(message);
        }
    }

    /**
     * Channel-aware transport security policy for all outbound HTTP(S) connections:
     * - https:// -> always permitted (with a valid non-empty host).
     * - http:// on "direct_mtls" or "relay" (or any unknown channel) -> HARD-REJECTED!
     *   (`direct_mtls` must NEVER downgrade to cleartext or send X-Pocket-App-Key without TLS;
     *    official Cloud Relay strictly requires HTTPS).
     * - http:// on "lan" -> ONLY permitted for loopback (127.0.0.0/8, localhost, ::1),
     *   RFC1918 private LAN (10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16),
     *   link-local (169.254.0.0/16, fe80::/10), IPv6 ULA (fc00::/7),
     *   Tailscale CGNAT (100.64.0.0/10), or mDNS *.local hosts (LAN direct only).
     * - Leading-zero IPv4 octets (e.g. 010.8.8.8) and any public IP/domain -> HARD-REJECTED.
     */
    public static boolean isEndpointTransportPermitted(String channel, String url) {
        if (url == null) return false;
        String trimmed = url.trim();
        if (trimmed.isEmpty()) return false;
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
        String scheme = uri.getScheme();
        if (scheme == null) return false;
        String rawHost = uri.getHost();
        if (rawHost == null || rawHost.isEmpty()) return false;

        if ("https".equalsIgnoreCase(scheme)) {
            return true;
        }
        if (!"http".equalsIgnoreCase(scheme)) {
            return false;
        }
        if (!"lan".equals(channel)) {
            return false;
        }

        String host = rawHost.trim().toLowerCase(java.util.Locale.ROOT);
        if (host.startsWith("[") && host.endsWith("]") && host.length() > 2) {
            host = host.substring(1, host.length() - 1);
        }
        int zoneIdx = host.indexOf('%');
        if (zoneIdx >= 0) {
            host = host.substring(0, zoneIdx);
        }
        if (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        if (host.isEmpty()) return false;

        if ("localhost".equals(host)) {
            return true;
        }
        if (host.endsWith(".local") && host.length() > ".local".length() && !host.startsWith(".")) {
            return true;
        }
        if (host.indexOf(':') >= 0) {
            return isPrivateOrLoopbackIpv6(host);
        }
        return isPrivateOrLoopbackIpv4(host);
    }

    public static boolean isCleartextEndpointPermitted(String url) {
        return isEndpointTransportPermitted("lan", url);
    }

    private static boolean isPrivateOrLoopbackIpv4(String host) {
        int[] octets = parseStrictIpv4Octets(host);
        if (octets == null) return false;
        int a = octets[0];
        int b = octets[1];
        if (a == 127) return true;                          // Loopback 127.0.0.0/8
        if (a == 10) return true;                           // RFC1918 10.0.0.0/8
        if (a == 172 && b >= 16 && b <= 31) return true;    // RFC1918 172.16.0.0/12
        if (a == 192 && b == 168) return true;              // RFC1918 192.168.0.0/16
        if (a == 169 && b == 254) return true;              // Link-local 169.254.0.0/16
        if (a == 100 && b >= 64 && b <= 127) return true;   // Tailscale CGNAT 100.64.0.0/10
        return false;
    }

    private static int[] parseStrictIpv4Octets(String host) {
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) return null;
        int[] octets = new int[4];
        for (int i = 0; i < 4; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.length() > 3 || (p.length() > 1 && p.charAt(0) == '0')) return null;
            int val = 0;
            for (int j = 0; j < p.length(); j++) {
                char c = p.charAt(j);
                if (c < '0' || c > '9') return null;
                val = val * 10 + (c - '0');
            }
            if (val < 0 || val > 255) return null;
            octets[i] = val;
        }
        return octets;
    }

    private static boolean isPrivateOrLoopbackIpv6(String host) {
        if ("::1".equals(host) || "0:0:0:0:0:0:0:1".equals(host)) {
            return true;
        }
        if (host.startsWith("::ffff:")) {
            return isPrivateOrLoopbackIpv4(host.substring("::ffff:".length()));
        }
        // Parse first 16-bit hextet for ULA (fc00::/7) and link-local (fe80::/10)
        int colon = host.indexOf(':');
        if (colon <= 0 || colon > 4) return false;
        int firstHextet;
        try {
            firstHextet = Integer.parseInt(host.substring(0, colon), 16);
        } catch (NumberFormatException ignored) {
            return false;
        }
        // fc00::/7 => 0xfc00..0xfdff
        if ((firstHextet & 0xfe00) == 0xfc00) return true;
        // fe80::/10 => 0xfe80..0xfebf
        if ((firstHextet & 0xffc0) == 0xfe80) return true;
        return false;
    }

    public static void validateEndpointTransportSecurity(String url) throws IOException {
        validateEndpointTransportSecurity("lan", url);
    }

    public static void validateEndpointTransportSecurity(String channel, String url) throws IOException {
        if (!isEndpointTransportPermitted(channel, url)) {
            if ("direct_mtls".equals(channel) || "relay".equals(channel)) {
                throw new CleartextNotPermittedException(
                        "Channel " + channel + " strictly requires HTTPS; cleartext HTTP is forbidden"
                );
            }
            throw new CleartextNotPermittedException(
                    "Cleartext HTTP is only permitted for local Wi-Fi, loopback, .local, or Tailscale private networks; use HTTPS or Cloud Relay for public endpoints"
            );
        }
    }

    public static HttpURLConnection open(Context context, PocketStore store, Endpoint ep, String path, String method, int connectMs, int readMs) throws Exception {
        return open(context, store, ep, path, method, connectMs, readMs, null, null);
    }

    private static HttpURLConnection open(Context context, PocketStore store, Endpoint ep, String path, String method,
                                          int connectMs, int readMs, JSONObject json, byte[] body) throws Exception {
        String fullUrl = ep.baseUrl + path;
        validateEndpointTransportSecurity(ep.channel, fullUrl);
        HttpURLConnection conn = (HttpURLConnection) new URL(fullUrl).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(connectMs);
        conn.setReadTimeout(readMs);
        conn.setInstanceFollowRedirects(false);
        conn.setRequestProperty("User-Agent", "AgentPocket/0.3.0 Android");

        if ("direct_mtls".equals(ep.channel)) {
            if (!(conn instanceof HttpsURLConnection)) {
                conn.disconnect();
                throw new CleartextNotPermittedException("direct_mtls channel strictly requires HTTPS");
            }
            ((HttpsURLConnection) conn).setSSLSocketFactory(mtlsSocketFactory(context, store));
            String appKey = activeAppKey(store);
            if (!appKey.isEmpty()) {
                conn.setRequestProperty("X-Pocket-App-Key", appKey);
            }
        } else if ("lan".equals(ep.channel)) {
            String appKey = activeAppKey(store);
            if (!appKey.isEmpty()) {
                conn.setRequestProperty("X-Pocket-App-Key", appKey);
            }
        } else if ("relay".equals(ep.channel)) {
            String invite = ep.boundRelayInvite != null ? ep.boundRelayInvite : store.get("relay_invite", "");
            PocketRelay.authorize(conn, invite, ep.baseUrl, method, path, json, body);
        }
        return conn;
    }

    static String diagnosticAction(String path) {
        if (path.equals("/api/health")) return "health";
        if (path.startsWith("/api/attachments/relay")) return "upload";
        if (path.startsWith("/api/attachments/")) return "download";
        if (path.startsWith("/api/operations/")) return "receipt";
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
        if (error instanceof CleartextNotPermittedException) return "CLEARTEXT_BLOCKED";
        if (error instanceof java.net.UnknownHostException) return "DNS";
        if (error instanceof javax.net.ssl.SSLException) return "TLS";
        if (error instanceof java.net.SocketTimeoutException) return "TIMEOUT";
        if (error instanceof java.net.ConnectException) return "CONNECT";
        return error instanceof IOException ? "IO" : "OTHER";
    }

    public static JSONObject request(Context context, PocketStore store, String method, String path, JSONObject body) throws Exception {
        return requestInternal(context, store, method, path, body, null, null);
    }

    public static final class ConditionalResult {
        public final boolean notModified;
        public final String etag;
        public final JSONObject body;

        ConditionalResult(boolean notModified, String etag, JSONObject body) {
            this.notModified = notModified;
            this.etag = etag == null ? "" : etag;
            this.body = body;
        }
    }

    public static final class ConditionalBytesResult {
        public final boolean notModified;
        public final String etag;
        public final byte[] body;

        ConditionalBytesResult(boolean notModified, String etag, byte[] body) {
            this.notModified = notModified;
            this.etag = etag == null ? "" : etag;
            this.body = body;
        }
    }

    /**
     * Conditional GET helper supporting HTTP If-None-Match + 304 Not Modified (returns null on 304).
     */
    public static JSONObject requestConditional(Context context, PocketStore store, String path, String ifNoneMatch) throws Exception {
        return requestInternal(context, store, "GET", path, null, ifNoneMatch, null);
    }

    /**
     * Conditional GET returning response ETag alongside body (or notModified=true on HTTP 304).
     * Enables storage-for-bandwidth caching across Home directory, Timeline, Heatmap, and Recap.
     */
    public static ConditionalResult requestWithEtag(Context context, PocketStore store, String path, String ifNoneMatch) throws Exception {
        ArrayList<Endpoint> eps = candidateEndpoints(store);
        if (eps.isEmpty()) throw new Exception("尚未配置电脑网关地址，请点击右上角「连接」填写");
        Exception lastErr = null;
        ArrayList<String> routeTrace = new ArrayList<>();
        for (Endpoint ep : eps) {
            long t0 = System.currentTimeMillis();
            try {
                ConditionalResult res = requestOnceWithEtag(context, store, ep, path, ifNoneMatch);
                markRouteHealthy(ep);
                recordObservedRtt(path, System.currentTimeMillis() - t0, res.notModified);
                rememberSuccessfulRoute(store, eps.get(0), ep);
                return res;
            } catch (ApiError apiErr) {
                markRouteHealthy(ep);
                lastRttMs = Math.max(1, System.currentTimeMillis() - t0);
                apiErr.earlierRouteFailed = lastErr != null;
                if (!routeTrace.isEmpty() && apiErr.routeSummary.isEmpty()) {
                    apiErr.routeSummary = String.join(" -> ", routeTrace);
                }
                if (apiErr.status < 500 && !"RELAY_ROUTE".equals(apiErr.code)) throw apiErr;
                routeTrace.add(routeStepSummary(ep, apiErr));
                lastErr = apiErr;
            } catch (Exception netErr) {
                markRouteFailed(ep);
                routeTrace.add(routeStepSummary(ep, netErr));
                lastErr = netErr;
            }
        }
        if (lastErr instanceof ApiError && !routeTrace.isEmpty() && ((ApiError) lastErr).routeSummary.isEmpty()) {
            ((ApiError) lastErr).routeSummary = String.join(" -> ", routeTrace);
        }
        throw lastErr != null ? lastErr : new IOException("无法连接电脑网关");
    }

    private static ConditionalResult requestOnceWithEtag(
            Context context, PocketStore store, Endpoint ep, String path, String ifNoneMatch
    ) throws Exception {
        return requestOnceWithEtag(context, store, ep, path, ifNoneMatch, null, null);
    }

    static ConditionalResult requestOnceWithEtag(
            Context context, PocketStore store, Endpoint ep, String path, String ifNoneMatch, String expectedGatewayId, String expectedMode
    ) throws Exception {
        long started = android.os.SystemClock.elapsedRealtime();
        String action = diagnosticAction(path);
        HttpURLConnection conn = null;
        try {
            conn = open(context, store, ep, path, "GET", connectTimeoutFor(ep), 14000, null, null);
            conn.setRequestProperty("Accept", "application/json");
            if (expectedGatewayId != null) conn.setRequestProperty("X-Pocket-Expected-Gateway-Id", expectedGatewayId);
            if (expectedMode != null) conn.setRequestProperty("X-Pocket-Expected-Hub-Mode", expectedMode);
            if (ifNoneMatch != null && !ifNoneMatch.isEmpty()) {
                String tag = (ifNoneMatch.startsWith("\"") || ifNoneMatch.startsWith("W/\""))
                        ? ifNoneMatch : "\"" + ifNoneMatch + "\"";
                conn.setRequestProperty("If-None-Match", tag);
            }
            int code = conn.getResponseCode();
            if (code < 400) verifyExpectedGateway(conn, expectedGatewayId);
            String respEtag = conn.getHeaderField("ETag");
            if (respEtag == null) respEtag = "";
            if (ifNoneMatch != null && !ifNoneMatch.isEmpty() && code == 304) {
                observeGateway(store, ep, path, conn, null);
                PocketDiagnostics.record(context, "network", action, ep.channel, "not_modified",
                        android.os.SystemClock.elapsedRealtime() - started, 304, "");
                return new ConditionalResult(true, respEtag.isEmpty() ? ifNoneMatch : respEtag, null);
            }
            JSONObject response = readJsonResponse(conn, ep.channel);
            observeGateway(store, ep, path, conn, response);
            PocketDiagnostics.record(context, "network", action, ep.channel, "success",
                    android.os.SystemClock.elapsedRealtime() - started, code, "");
            if ("relay".equals(ep.channel)) {
                JSONObject connection = response.optJSONObject("connection");
                if (connection == null) {
                    connection = new JSONObject();
                    response.put("connection", connection);
                }
                connection.put("via", "relay");
            }
            return new ConditionalResult(false, respEtag, response);
        } catch (Exception error) {
            int status = error instanceof ApiError ? ((ApiError) error).status : 0;
            String code = error instanceof ApiError ? ((ApiError) error).code : diagnosticFailure(error);
            PocketDiagnostics.record(context, "network", action, ep.channel, "failure",
                    android.os.SystemClock.elapsedRealtime() - started, status, code);
            throw error;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /**
     * Bounded conditional GET returning exact raw wire bytes alongside ETag (or notModified=true on HTTP 304).
     * Used for immutable content-addressed theme files so SHA-256 and byte length are verified over raw bytes.
     */
    public static ConditionalBytesResult requestBytesWithEtag(
            Context context, PocketStore store, String path, String ifNoneMatch, int maxBytes
    ) throws Exception {
        ArrayList<Endpoint> eps = candidateEndpoints(store);
        if (eps.isEmpty()) throw new Exception("尚未配置电脑网关地址，请点击右上角「连接」填写");
        Exception lastErr = null;
        ArrayList<String> routeTrace = new ArrayList<>();
        for (Endpoint ep : eps) {
            long t0 = System.currentTimeMillis();
            try {
                ConditionalBytesResult res = requestOnceBytesWithEtag(context, store, ep, path, ifNoneMatch, maxBytes);
                markRouteHealthy(ep);
                recordObservedRtt(path, System.currentTimeMillis() - t0, res.notModified);
                rememberSuccessfulRoute(store, eps.get(0), ep);
                return res;
            } catch (ApiError apiErr) {
                markRouteHealthy(ep);
                lastRttMs = Math.max(1, System.currentTimeMillis() - t0);
                apiErr.earlierRouteFailed = lastErr != null;
                if (!routeTrace.isEmpty() && apiErr.routeSummary.isEmpty()) {
                    apiErr.routeSummary = String.join(" -> ", routeTrace);
                }
                if (apiErr.status < 500 && !"RELAY_ROUTE".equals(apiErr.code)) throw apiErr;
                routeTrace.add(routeStepSummary(ep, apiErr));
                lastErr = apiErr;
            } catch (Exception netErr) {
                markRouteFailed(ep);
                routeTrace.add(routeStepSummary(ep, netErr));
                lastErr = netErr;
            }
        }
        if (lastErr instanceof ApiError && !routeTrace.isEmpty() && ((ApiError) lastErr).routeSummary.isEmpty()) {
            ((ApiError) lastErr).routeSummary = String.join(" -> ", routeTrace);
        }
        throw lastErr != null ? lastErr : new IOException("无法连接电脑网关");
    }

    private static ConditionalBytesResult requestOnceBytesWithEtag(
            Context context, PocketStore store, Endpoint ep, String path, String ifNoneMatch, int maxBytes
    ) throws Exception {
        long started = android.os.SystemClock.elapsedRealtime();
        String action = diagnosticAction(path);
        HttpURLConnection conn = null;
        try {
            conn = open(context, store, ep, path, "GET", connectTimeoutFor(ep), 14000, null, null);
            conn.setRequestProperty("Accept", "application/json");
            if (ifNoneMatch != null && !ifNoneMatch.isEmpty()) {
                String tag = (ifNoneMatch.startsWith("\"") || ifNoneMatch.startsWith("W/\""))
                        ? ifNoneMatch : "\"" + ifNoneMatch + "\"";
                conn.setRequestProperty("If-None-Match", tag);
            }
            int code = conn.getResponseCode();
            String respEtag = conn.getHeaderField("ETag");
            if (respEtag == null) respEtag = "";
            if (ifNoneMatch != null && !ifNoneMatch.isEmpty() && code == 304) {
                observeGateway(store, ep, path, conn, null);
                PocketDiagnostics.record(context, "network", action, ep.channel, "not_modified",
                        android.os.SystemClock.elapsedRealtime() - started, 304, "");
                return new ConditionalBytesResult(true, respEtag.isEmpty() ? ifNoneMatch : respEtag, null);
            }
            if (code < 200 || code >= 300) {
                readJsonResponse(conn, ep.channel);
                throw new IOException("主题文件请求失败 (HTTP " + code + ")");
            }
            long declaredLen = conn.getContentLengthLong();
            if (declaredLen > maxBytes) {
                throw new IOException("主题文件超过最大长度限制 (" + declaredLen + " > " + maxBytes + ")");
            }
            byte[] rawBytes = readBoundedBytes(conn.getInputStream(), maxBytes);
            observeGateway(store, ep, path, conn, null);
            PocketDiagnostics.record(context, "network", action, ep.channel, "success",
                    android.os.SystemClock.elapsedRealtime() - started, code, "");
            return new ConditionalBytesResult(false, respEtag, rawBytes);
        } catch (Exception error) {
            int status = error instanceof ApiError ? ((ApiError) error).status : 0;
            String code = error instanceof ApiError ? ((ApiError) error).code : diagnosticFailure(error);
            PocketDiagnostics.record(context, "network", action, ep.channel, "failure",
                    android.os.SystemClock.elapsedRealtime() - started, status, code);
            throw error;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static byte[] readBoundedBytes(InputStream in, int maxBytes) throws IOException {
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

    public static PingResult pingActiveEndpoint(Context context, PocketStore store) {
        Endpoint ep = activeEndpoint(store);
        if (ep == null) {
            return new PingResult(false, "none", "", "", -1, "", "未配置网关地址");
        }
        return pingSingleEndpoint(context, store, ep, connectTimeoutFor(ep), 3500);
    }

    public static PingResult pingAnyHealthyEndpoint(Context context, PocketStore store) {
        ArrayList<Endpoint> candidates = candidateEndpoints(store);
        if (candidates.isEmpty()) {
            return new PingResult(false, "none", "", "", -1, "", "未配置网关地址");
        }
        Endpoint first = candidates.get(0);
        PingResult lastFailure = null;
        for (Endpoint ep : candidates) {
            boolean isLan = "lan".equals(ep.channel);
            int connectTimeoutMs = isLan ? Math.min(connectTimeoutFor(ep), 1600) : Math.min(connectTimeoutFor(ep), 5000);
            int readTimeoutMs = isLan ? 2600 : 6000;
            int maxAttempts = isLan ? 1 : 2;
            PingResult res = null;
            for (int attempt = 0; attempt < maxAttempts; attempt++) {
                res = pingSingleEndpoint(context, store, ep, connectTimeoutMs, readTimeoutMs);
                if (res.ok) {
                    rememberSuccessfulRoute(store, first, ep);
                    if (isLan && ep.baseUrl.equals(cleanUrl(store.get("lan_base", BuildConfigLocal.LAN_BASE_URL)))) {
                        PREFERRED_LAN.put(store, ep.baseUrl);
                    }
                    return res;
                }
                if (attempt + 1 < maxAttempts) {
                    markForegroundResumed();
                    try {
                        Thread.sleep(160L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
            markRouteFailed(ep);
            lastFailure = res;
        }
        return lastFailure != null ? lastFailure : new PingResult(false, "none", "", "", -1, "", "所有通道均不可达");
    }

    private static PingResult pingSingleEndpoint(
            Context context, PocketStore store, Endpoint ep, int connectMs, int readMs) {
        String kind = displayRouteKind(ep, store);
        long started = android.os.SystemClock.elapsedRealtime();
        HttpURLConnection conn = null;
        try {
            conn = open(context, store, ep, "/api/health", "GET", connectMs, readMs);
            conn.setRequestProperty("Connection", "close");
            conn.setUseCaches(false);
            int code = conn.getResponseCode();
            long elapsed = Math.max(1L, android.os.SystemClock.elapsedRealtime() - started);
            if (code == 200) {
                JSONObject health = readJsonResponse(conn, ep.channel);
                if (!health.optBoolean("ok", false) || !"agent-pocket-gateway".equals(health.optString("app"))) {
                    return new PingResult(false, kind, ep.channel, ep.baseUrl, elapsed, "", "网关健康响应无效");
                }
                observeGateway(store, ep, "/api/health", conn, health);
                markRouteHealthy(ep);
                lastNetworkRttMs = elapsed;
                lastNetworkRttAtMs = System.currentTimeMillis();
                lastRttMs = elapsed;
                return new PingResult(true, kind, ep.channel, ep.baseUrl, elapsed, health.optString("version", ""), "");
            }
            return new PingResult(false, kind, ep.channel, ep.baseUrl, elapsed, "", "HTTP " + code);
        } catch (Exception err) {
            long elapsed = Math.max(1L, android.os.SystemClock.elapsedRealtime() - started);
            return new PingResult(false, kind, ep.channel, ep.baseUrl, elapsed, "", diagnosticFailure(err));
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static boolean probeAndPreferFasterEndpoint(Context context, PocketStore store) {
        LanHealthProbe probe = ep -> {
            long started = android.os.SystemClock.elapsedRealtime();
            HttpURLConnection conn = open(context, store, ep, "/api/health", "GET", 1400, 1400);
            try {
                if (conn.getResponseCode() != 200) return false;
                JSONObject health;
                try (InputStream in = conn.getInputStream()) {
                    health = new JSONObject(new String(readBoundedBytes(in, 16 * 1024),
                            java.nio.charset.StandardCharsets.UTF_8));
                }
                if (!health.optBoolean("ok", false) || !"agent-pocket-gateway".equals(health.optString("app"))) return false;
                observeGateway(store, ep, "/api/health", conn, health);
                markRouteHealthy(ep);
                long probeRtt = Math.max(1, android.os.SystemClock.elapsedRealtime() - started);
                lastRttMs = probeRtt;
                lastNetworkRttMs = probeRtt;
                lastNetworkRttAtMs = System.currentTimeMillis();
                return true;
            } finally {
                conn.disconnect();
            }
        };
        if (probeAndPreferFasterEndpoint(store, store::get, (key, value) -> {
            store.put(key, value);
            if ("last_good_channel".equals(key)) PREFERRED_LAN.put(store, store.get("last_good_base", ""));
        }, probe)) {
            return true;
        }
        final String tail;
        synchronized (store) {
            tail = cleanUrl(store.get("tailscale_base", ""));
            if (!"auto".equals(store.get("net_mode", "auto")) || tail.isEmpty()
                    || "lan".equals(store.get("last_good_channel", ""))) return false;
        }
        try {
            if (!probe.isHealthy(new Endpoint(tail, "lan"))) return false;
        } catch (Exception unreachable) {
            return false;
        }
        synchronized (store) {
            if (!"auto".equals(store.get("net_mode", "auto"))
                    || !tail.equals(cleanUrl(store.get("tailscale_base", "")))
                    || "lan".equals(store.get("last_good_channel", ""))) return false;
            store.put("last_good_base", tail);
            store.put("last_good_channel", "lan");
            PREFERRED_LAN.put(store, tail);
        }
        return true;
    }

    @FunctionalInterface
    interface LanHealthProbe {
        boolean isHealthy(Endpoint endpoint) throws Exception;
    }

    static boolean probeAndPreferFasterEndpoint(Object lock,
            java.util.function.BiFunction<String, String, String> read,
            java.util.function.BiConsumer<String, String> write, LanHealthProbe probe) {
        final String lan;
        synchronized (lock) {
            lan = cleanUrl(read.apply("lan_base", BuildConfigLocal.LAN_BASE_URL));
            String lastGood = cleanUrl(read.apply("last_good_base", ""));
            if (!"auto".equals(read.apply("net_mode", "auto")) || lan.isEmpty()
                    || (lan.equals(lastGood) && "lan".equals(read.apply("last_good_channel", "")))) return false;
        }
        try {
            if (!probe.isHealthy(new Endpoint(lan, "lan"))) return false;
        } catch (Exception unreachable) {
            return false;
        }
        synchronized (lock) {
            String lastGood = cleanUrl(read.apply("last_good_base", ""));
            if (!"auto".equals(read.apply("net_mode", "auto"))
                    || !lan.equals(cleanUrl(read.apply("lan_base", BuildConfigLocal.LAN_BASE_URL)))
                    || (lan.equals(lastGood) && "lan".equals(read.apply("last_good_channel", "")))) return false;
            write.accept("last_good_base", lan);
            write.accept("last_good_channel", "lan");
        }
        return true;
    }

    private static void rememberSuccessfulRoute(PocketStore store, Endpoint first, Endpoint used) {
        synchronized (store) {
            // A request already in flight on relay must not undo a more recent LAN promotion.
            if ("auto".equals(store.get("net_mode", "auto"))
                    && "lan".equals(store.get("last_good_channel", ""))
                    && !"lan".equals(first.channel) && !"lan".equals(used.channel)) return;
            if ("lan".equals(first.channel) && !"lan".equals(used.channel)) clearPreferredLan(store);
            store.put("last_good_base", used.baseUrl);
            store.put("last_good_channel", used.channel);
        }
    }

    static void clearPreferredLan(PocketStore store) {
        PREFERRED_LAN.remove(store);
    }

    public static ConnectionProbe probeHealth(Context context, PocketStore store) {
        long started = android.os.SystemClock.elapsedRealtime();
        String mode = store.get("net_mode", "auto");
        ArrayList<ConnectionProbe.Attempt> attempts = new ArrayList<>();
        JSONObject health = null;
        try {
            health = requestInternal(context, store, "GET", "/api/health", null, null, attempts);
        } catch (Exception ignored) {
            // The safe per-route details are recorded where connect and read occur.
        }
        return new ConnectionProbe(context, health != null, mode, attempts,
                android.os.SystemClock.elapsedRealtime() - started, health == null ? null : health.optString("version"));
    }

    private static JSONObject requestInternal(Context context, PocketStore store, String method, String path, JSONObject body,
                                              String ifNoneMatch, ArrayList<ConnectionProbe.Attempt> attempts) throws Exception {
        ArrayList<Endpoint> eps = candidateEndpoints(store);
        boolean read = "GET".equals(method);
        if (eps.isEmpty()) {
            Exception missing = new Exception("尚未配置电脑网关地址，请点击右上角「连接」填写");
            throw read ? missing : new RequestNotForwarded(RequestStage.NO_ENDPOINT, missing);
        }
        Exception lastErr = null;
        ArrayList<String> routeTrace = new ArrayList<>();
        for (Endpoint ep : eps) {
            long t0 = System.currentTimeMillis();
            try {
                JSONObject res = requestOnce(context, store, ep, path, method, body, ifNoneMatch, attempts);
                markRouteHealthy(ep);
                recordObservedRtt(path, System.currentTimeMillis() - t0, res == null);
                rememberSuccessfulRoute(store, eps.get(0), ep);
                return res;
            } catch (ApiError apiErr) {
                markRouteHealthy(ep);
                lastRttMs = Math.max(1, System.currentTimeMillis() - t0);
                if (read && lastErr != null) apiErr.earlierRouteFailed = true;
                if (!routeTrace.isEmpty() && apiErr.routeSummary.isEmpty()) {
                    apiErr.routeSummary = String.join(" -> ", routeTrace);
                }
                if (!read) {
                    if (apiErr.status >= 500 && !wasNotForwarded(apiErr)) attachReceipt(context, store, ep, body, apiErr);
                    throw apiErr;
                }
                if (apiErr.status < 500 && !"RELAY_ROUTE".equals(apiErr.code)) throw apiErr;
                routeTrace.add(routeStepSummary(ep, apiErr));
                lastErr = apiErr;
            } catch (Exception netErr) {
                markRouteFailed(ep);
                routeTrace.add(routeStepSummary(ep, netErr));
                if (!read && !(netErr instanceof RequestNotForwarded)) {
                    ApiError uncertain = new ApiError(503, new JSONObject()
                            .put("code", "DELIVERY_UNCERTAIN")
                            .put("message", "发送结果未确认")
                            .put("receiptState", "uncertain"), true, ep.channel);
                    uncertain.initCause(netErr);
                    if (!routeTrace.isEmpty()) uncertain.routeSummary = String.join(" -> ", routeTrace);
                    attachReceipt(context, store, ep, body, uncertain);
                    throw uncertain;
                }
                lastErr = netErr;
            }
        }
        if (lastErr instanceof ApiError && !routeTrace.isEmpty() && ((ApiError) lastErr).routeSummary.isEmpty()) {
            ((ApiError) lastErr).routeSummary = String.join(" -> ", routeTrace);
        } else if (lastErr instanceof RequestNotForwarded && !routeTrace.isEmpty()) {
            ((RequestNotForwarded) lastErr).routeSummary = String.join(" -> ", routeTrace);
        }
        throw lastErr != null ? lastErr : new IOException("无法连接电脑网关");
    }

    private static void attachReceipt(Context context, PocketStore store, Endpoint ep, JSONObject body, ApiError failure) {
        String operationId = PocketRelay.extractPostOperationId(body);
        if (operationId.isEmpty()) return;
        try {
            failure.detail.put("operationId", operationId);
            JSONObject reply = requestOnce(context, store, ep,
                    "/api/operations/" + URLEncoder.encode(operationId, "UTF-8"), "GET", null);
            failure.detail.put("operationReceipt", reply);
        } catch (Exception lookupFailed) {
            failure.addSuppressed(lookupFailed);
        }
    }

    public static JSONObject requestOnce(Context context, PocketStore store, Endpoint ep, String path, String method, JSONObject body) throws Exception {
        return requestOnce(context, store, ep, path, method, body, null, null);
    }

    private static JSONObject requestOnce(Context context, PocketStore store, Endpoint ep, String path, String method, JSONObject body,
                                          String ifNoneMatch, ArrayList<ConnectionProbe.Attempt> attempts) throws Exception {
        byte[] bytes = body == null ? null : body.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return requestOnce(context, store, ep, path, method, body, ifNoneMatch, attempts, bytes);
    }

    static JSONObject postPendingAnswer(Context context, PocketStore store, Endpoint ep, String path, String envelope) throws Exception {
        byte[] bytes = envelope.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (bytes.length > 16384) throw new IOException("待办应答超出大小限制");
        return requestOnce(context, store, ep, path, "POST", new JSONObject(envelope), null, null, bytes);
    }

    private static JSONObject requestOnce(Context context, PocketStore store, Endpoint ep, String path, String method,
                                          JSONObject body, String ifNoneMatch, ArrayList<ConnectionProbe.Attempt> attempts,
                                          byte[] bytes) throws Exception {
        return requestOnce(context, store, ep, path, method, body, ifNoneMatch, attempts, bytes, null, null);
    }

    static JSONObject workbenchRequest(Context context, PocketStore store, Endpoint ep, String path, String method,
                                       JSONObject body, String gatewayId, String expectedMode) throws Exception {
        if (cleanGatewayId(gatewayId).isEmpty()) throw new IOException("Missing gateway identity");
        byte[] bytes = body == null ? null : body.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return requestOnce(context, store, ep, path, method, body, null, null, bytes, gatewayId, expectedMode);
    }

    static void verifyExpectedGateway(HttpURLConnection conn, String expected) throws IOException {
        if (expected != null && !expected.equals(cleanGatewayId(conn.getHeaderField("X-Pocket-Gateway-Id")))) {
            throw new IOException("Gateway identity changed");
        }
    }

    private static JSONObject requestOnce(Context context, PocketStore store, Endpoint ep, String path, String method,
                                          JSONObject body, String ifNoneMatch, ArrayList<ConnectionProbe.Attempt> attempts,
                                          byte[] bytes, String expectedGatewayId, String expectedMode) throws Exception {
        long started = android.os.SystemClock.elapsedRealtime();
        String action = diagnosticAction(path);
        if ("upload".equals(action) && body != null) {
            switch (body.optString("action")) {
                case "begin": action = "upload_init"; break;
                case "append": action = "upload_chunk"; break;
                case "finish": action = "upload_finish"; break;
            }
        }
        HttpURLConnection conn = null;
        String phase = "relay".equals(ep.channel) ? "中继鉴权" : "连接准备";
        int probeStatus = 0;
        try {
            int readTimeoutMs = ("POST".equals(method) && "/api/agents/sessions".equals(path)) ? 25000 : 14000;
            try {
                conn = open(context, store, ep, path, method, connectTimeoutFor(ep), readTimeoutMs, body, bytes);
            } catch (Exception openErr) {
                if (!"GET".equals(method) && !(openErr instanceof ApiError) && !(openErr instanceof RequestNotForwarded)) {
                    throw new RequestNotForwarded(RequestStage.PREPARE, openErr);
                }
                throw openErr;
            }
            conn.setRequestProperty("Accept", "application/json");
            if (expectedGatewayId != null) conn.setRequestProperty("X-Pocket-Expected-Gateway-Id", expectedGatewayId);
            if (expectedMode != null) conn.setRequestProperty("X-Pocket-Expected-Hub-Mode", expectedMode);
            if (ifNoneMatch != null && !ifNoneMatch.isEmpty() && "GET".equals(method)) {
                String tag = ifNoneMatch.startsWith("\"") ? ifNoneMatch : "\"" + ifNoneMatch + "\"";
                conn.setRequestProperty("If-None-Match", tag);
            }
            if (body != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                conn.setFixedLengthStreamingMode(bytes.length);
                if (!"GET".equals(method)) {
                    try {
                        conn.connect();
                    } catch (Exception connectErr) {
                        throw new RequestNotForwarded(RequestStage.CONNECT, connectErr);
                    }
                }
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(bytes);
                }
            }
            if (ifNoneMatch != null && !ifNoneMatch.isEmpty() && conn.getResponseCode() == 304) {
                observeGateway(store, ep, path, conn, null);
                PocketDiagnostics.record(context, "network", action, ep.channel, "not_modified",
                        android.os.SystemClock.elapsedRealtime() - started, 304, "");
                return null;
            }
            if (attempts != null) {
                conn.setUseCaches(false);
                phase = "TCP 建连";
                conn.connect();
                phase = "HTTP 读取";
                probeStatus = conn.getResponseCode();
            }
            JSONObject response = readJsonResponse(conn, ep.channel);
            verifyExpectedGateway(conn, expectedGatewayId);
            if (attempts != null) {
                if (!"agent-pocket-gateway".equals(response.optString("app"))) throw new IOException("Unexpected health response");
                attempts.add(new ConnectionProbe.Attempt(ep, "HTTP 回包", "HTTP " + probeStatus,
                        android.os.SystemClock.elapsedRealtime() - started));
            }
            observeGateway(store, ep, path, conn, response);
            PocketDiagnostics.record(context, "network", action, ep.channel, "success",
                    android.os.SystemClock.elapsedRealtime() - started, conn.getResponseCode(), "");
            if ("relay".equals(ep.channel)) {
                JSONObject connection = response.optJSONObject("connection");
                if (connection == null) {
                    connection = new JSONObject();
                    response.put("connection", connection);
                }
                connection.put("via", "relay");
            }
            return response;
        } catch (Exception error) {
            if (attempts != null) attempts.add(ConnectionProbe.failed(ep, phase, error, probeStatus,
                    android.os.SystemClock.elapsedRealtime() - started));
            int status = error instanceof ApiError ? ((ApiError) error).status : 0;
            String code = error instanceof ApiError ? ((ApiError) error).code : diagnosticFailure(error);
            PocketDiagnostics.record(context, "network", action, ep.channel, "failure",
                    android.os.SystemClock.elapsedRealtime() - started, status, code);
            throw error;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static JSONObject getOperationReceipt(Context context, PocketStore store, String operationId) throws Exception {
        return request(context, store, "GET", "/api/operations/" + URLEncoder.encode(operationId, "UTF-8"), null);
    }

    public static String sha256File(File file) throws Exception {
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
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
            sb.append(String.format(java.util.Locale.US, "%02x", b & 0xff));
        }
        return sb.toString();
    }

    public static JSONObject readJsonResponse(HttpURLConnection conn) throws Exception {
        return readJsonResponse(conn, "");
    }

    static JSONObject readJsonResponse(HttpURLConnection conn, String channel) throws Exception {
        int status = conn.getResponseCode();
        String headerHop = conn.getHeaderField("X-Pocket-Hop");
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
                throw new ApiError(status, d, false, channel);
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
                String[] extraFields = new String[] {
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
            throw new ApiError(status, d, false, channel);
        }
        return json;
    }
}
