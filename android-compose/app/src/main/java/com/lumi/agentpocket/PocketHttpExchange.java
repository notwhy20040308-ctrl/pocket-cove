package com.lumi.agentpocket;

import android.content.Context;
import java.io.IOException;
import java.io.OutputStream;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLException;
import org.json.JSONObject;

/**
 * Package-private HTTP connection setup, /m/v1/ capability probing, route failover,
 * ETag conditional requests, and receipt attachment for {@link PocketHttp}.
 */
final class PocketHttpExchange {
    static final MobileTransport<MobileTransport.Routing> MOBILE = new MobileTransport<>();
    private static volatile long lastForegroundResumeAtMs = 0L;

    private static final BooleanSupplier WRITABLE = () -> true;

    @FunctionalInterface
    interface EndpointCall<T> {
        T run(PocketHttp.Endpoint ep) throws Exception;
    }

    @FunctionalInterface
    interface FallbackEndpointsSupplier {
        List<PocketHttp.Endpoint> get(List<PocketHttp.Endpoint> tried) throws Exception;
    }

    /** Signals an intentional pre-send or idempotent-GET disconnect of a slow Tailscale socket after LAN promoted. */
    static final class TailscalePreemptedForLanException extends IOException {
        TailscalePreemptedForLanException(Throwable cause) {
            super("Tailscale route preempted for admitted private LAN", cause);
        }
    }

    static boolean isTailscalePreempted(Throwable err) {
        if (err instanceof TailscalePreemptedForLanException) return true;
        return err instanceof PocketHttp.RequestNotForwarded && err.getCause() instanceof TailscalePreemptedForLanException;
    }

    static boolean shouldReportTailscalePreemption(
            TailscalePreemptionGuard guard, int observedHttpStatus, Throwable error) {
        if (guard == null || !guard.wasPreempted()) return false;
        if (observedHttpStatus >= 400 && observedHttpStatus < 500) return false;
        if (error == null) return true;
        if (error instanceof PocketHttp.WriteNotAuthorized) return false;
        if (error instanceof PocketHttp.ApiError) return false;
        if (isHardSecurityOrAuthError(error)) return false;
        if (error instanceof Exception && (isInterrupted((Exception) error) || wasPreRequestRejected((Exception) error))) {
            return false;
        }
        return true;
    }

    /**
     * Watches for private LAN admission or VPN turn-off while dialing a Tailscale endpoint in auto mode,
     * disconnecting the stalled Tailscale socket immediately. For writes, MUST be armed strictly around
     * pre-send CONNECT and atomically disarmed via {@link #disarmAndCheckPreempted()} BEFORE getOutputStream().
     */
    static final class TailscalePreemptionGuard implements AutoCloseable {
        private static final TailscalePreemptionGuard NOOP = new TailscalePreemptionGuard();
        private final Object lock;
        private final HttpURLConnection conn;
        private boolean armed;
        private boolean preempted;
        private final LanAdmissionController.PromotionListener promoListener;
        private final LocalWifiTracker.TopologyListener topoListener;

        private TailscalePreemptionGuard() {
            this.lock = null;
            this.conn = null;
            this.armed = false;
            this.preempted = false;
            this.promoListener = null;
            this.topoListener = null;
        }

        private TailscalePreemptionGuard(RouteKvStore store, HttpURLConnection conn) {
            final String targetHostId = store.hostId();
            this.lock = new Object();
            this.conn = conn;
            this.armed = true;
            this.preempted = false;
            this.promoListener = (hostId, binding, rttMs) -> {
                if (targetHostId.equals(hostId) && "auto".equals(store.get("net_mode", "auto"))) {
                    preemptIfArmed();
                }
            };
            this.topoListener = (event, snap) -> {
                if (event == LocalTopologyEvent.DEFAULT_OR_VPN_CHANGED
                        && snap.getDefaultNetworkHandle() != 0L
                        && !snap.getVpnActive()
                        && snap.hasUsableLocalNetwork()
                        && "auto".equals(store.get("net_mode", "auto"))) {
                    preemptIfArmed();
                }
            };
            LanAdmissionController.addPromotionListener(promoListener);
            LocalWifiTracker.addListener(topoListener);
        }

        private void preemptIfArmed() {
            if (lock == null) return;
            synchronized (lock) {
                if (!armed) return;
                armed = false;
                preempted = true;
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        }

        static TailscalePreemptionGuard arm(RouteKvStore store, PocketHttp.Endpoint ep, HttpURLConnection conn) {
            if (store == null || ep == null || conn == null || ep.lanBinding != null
                    || !PocketHttpRouting.isTailscaleUrl(ep.baseUrl)
                    || !"auto".equals(store.get("net_mode", "auto"))) {
                return NOOP;
            }
            return new TailscalePreemptionGuard(store, conn);
        }

        boolean wasPreempted() {
            if (lock == null) return false;
            synchronized (lock) {
                return preempted;
            }
        }

        /**
         * Atomically disarms the guard and waits for any in-flight preemption disconnect to finish.
         * Once this returns false, no listener callback can ever call conn.disconnect() on this connection.
         */
        boolean disarmAndCheckPreempted() {
            if (lock == null) return false;
            boolean was;
            synchronized (lock) {
                armed = false;
                was = preempted;
            }
            unregisterListeners();
            return was;
        }

        private void unregisterListeners() {
            if (promoListener != null) LanAdmissionController.removePromotionListener(promoListener);
            if (topoListener != null) LocalWifiTracker.removeListener(topoListener);
        }

        @Override
        public void close() {
            if (lock != null) {
                synchronized (lock) {
                    armed = false;
                }
            }
            unregisterListeners();
        }
    }

    private PocketHttpExchange() {}

    static <T> T beforeRequest(String method, PocketHttp.RequestStage stage, Callable<T> prepare) throws Exception {
        try {
            return prepare.call();
        } catch (Exception error) {
            if (isInterrupted(error) || error instanceof PocketHttp.WriteNotAuthorized) throw error;
            if (error instanceof PocketHttp.ApiError) {
                // A shared mobile probe can report the same error to several callers.
                throw ((PocketHttp.ApiError) error).during(stage);
            }
            if ("GET".equals(method) || error instanceof PocketHttp.RequestNotForwarded) throw error;
            throw new PocketHttp.RequestNotForwarded(stage, error);
        }
    }

    static boolean wasPreRequestRejected(Exception error) {
        PocketHttp.RequestStage stage = PocketHttp.beforeRequestStage(error);
        if (stage == null) return false;
        if (error instanceof PocketHttp.ApiError) {
            PocketHttp.ApiError api = (PocketHttp.ApiError) error;
            return isAuthenticationStatus(api.status) || "TRANSPORT_IDENTITY_MISMATCH".equals(api.code);
        }
        Throwable cause = error.getCause();
        return cause instanceof PocketHttp.CleartextNotPermittedException
                || cause instanceof PocketHttp.GatewayIdentityMismatchException
                || cause instanceof SSLException
                || cause instanceof GeneralSecurityException || cause instanceof SecurityException ||
                (cause instanceof HttpRetryException && isAuthenticationStatus(((HttpRetryException) cause).responseCode())) ||
                (stage == PocketHttp.RequestStage.AUTHENTICATE && !(cause instanceof ConnectException ||
                    cause instanceof SocketTimeoutException || cause instanceof UnknownHostException ||
                    cause instanceof NoRouteToHostException));
    }

    static boolean isHardSecurityOrAuthError(Throwable error) {
        if (error == null) return false;
        if (error instanceof PocketHttp.ApiError) {
            PocketHttp.ApiError api = (PocketHttp.ApiError) error;
            return isAuthenticationStatus(api.status) || "TRANSPORT_IDENTITY_MISMATCH".equals(api.code);
        }
        Throwable cur = error;
        int depth = 0;
        while (cur != null && depth++ < 16) {
            if (cur instanceof ExplicitBindRefusedException) return false;
            if (cur instanceof PocketHttp.CleartextNotPermittedException
                    || cur instanceof PocketHttp.GatewayIdentityMismatchException
                    || cur instanceof SSLException
                    || cur instanceof GeneralSecurityException) {
                return true;
            }
            if (cur instanceof SecurityException) {
                return !LanAdmissionController.isAttributableBindRefusal(cur);
            }
            if (cur instanceof HttpRetryException && isAuthenticationStatus(((HttpRetryException) cur).responseCode())) {
                return true;
            }
            if (cur.getCause() == cur) break;
            cur = cur.getCause();
        }
        return false;
    }

    private static boolean isAuthenticationStatus(int status) {
        return status == 401 || status == 403 || status == 407;
    }

    private static boolean isInterrupted(Exception error) {
        return error instanceof InterruptedException || error instanceof CancellationException ||
                Thread.currentThread().isInterrupted();
    }

    private static void requireWritable(BooleanSupplier canWrite) throws PocketHttp.WriteNotAuthorized {
        if (!canWrite.getAsBoolean()) throw new PocketHttp.WriteNotAuthorized();
    }

    static void markForegroundResumed() {
        lastForegroundResumeAtMs = System.currentTimeMillis();
    }

    static HttpURLConnection open(Context context, PocketStore store, PocketHttp.Endpoint ep, String path,
                                  String method, int connectMs, int readMs) throws Exception {
        return open(context, store, ep, path, method, connectMs, readMs, Collections.emptyMap());
    }

    static HttpURLConnection open(Context context, PocketStore store, PocketHttp.Endpoint ep, String path,
                                  String method, int connectMs, int readMs, Map<String, String> headers) throws Exception {
        return open(context, store, ep, path, method, connectMs, readMs, null, null, headers);
    }

    static String mobileTransportEntry(PocketHttp.Endpoint ep, PocketStore store, String origin) {
        if (ep != null && "relay".equals(ep.channel)) return "relay";
        boolean isTailscale = "tailscale".equals(PocketHttpRouting.displayRouteKind(ep, store))
                || (store != null && !origin.isEmpty() && origin.equals(MobileTransport.origin(store.get("tailscale_base", ""))));
        // Only HTTPS Tailscale Serve endpoints traverse tailscale_edge; direct http://100.x.y.z:8899 connects straight to gateway.
        return isTailscale && origin.startsWith("https://") ? "tailscale" : "lan";
    }

    static List<String> mobileTransportScope(String hostId, String entry, String origin,
                                             String expectedId, String keyHash, String networkHandle) {
        return Arrays.asList(hostId, entry, origin, expectedId, keyHash, networkHandle);
    }

    private static void invalidateTransportOnAuthOrIdentityError(PocketHttp.Endpoint ep, Exception error) {
        if (ep == null || !(error instanceof PocketHttp.ApiError)) return;
        PocketHttp.ApiError api = (PocketHttp.ApiError) error;
        if (api.status == 403 || "TRANSPORT_IDENTITY_MISMATCH".equals(api.code)) {
            MOBILE.invalidate(MobileTransport.origin(ep.baseUrl));
        }
    }

    private static HttpURLConnection open(Context context, PocketStore store, PocketHttp.Endpoint ep, String path,
                                          String method, int connectMs, int readMs, JSONObject json, byte[] body,
                                          Map<String, String> headers) throws Exception {
        String origin = MobileTransport.origin(ep.baseUrl);
        if (MobileTransport.isApiTarget(method, path) && !origin.isEmpty() && !"direct_mtls".equals(ep.channel)) {
            boolean relay = "relay".equals(ep.channel);
            String pair = relay ? (ep.boundRelayInvite != null ? ep.boundRelayInvite : store.get("relay_invite", ""))
                    : PocketHttp.activeAppKey(store);
            String entry = mobileTransportEntry(ep, store, origin);
            String id = PocketHttpRouting.knownGatewayId(store, ep);
            if (!pair.isEmpty()) {
                String networkHandle;
                if (ep.lanBinding != null) {
                    networkHandle = ep.lanBinding.transportScopeToken();
                } else {
                    android.net.ConnectivityManager networks = context == null ? null
                            : context.getSystemService(android.net.ConnectivityManager.class);
                    android.net.Network network = networks == null ? null : networks.getActiveNetwork();
                    networkHandle = network == null ? "" : Long.toString(network.getNetworkHandle());
                }
                String keyHash = PocketRelay.hexSha256(pair.getBytes(StandardCharsets.UTF_8));
                List<String> scope = mobileTransportScope(store.hostId, entry, origin, id, keyHash, networkHandle);
                MobileTransport.Routing routing = beforeRequest(method, PocketHttp.RequestStage.PROBE,
                        () -> MOBILE.available(scope, () -> probeRouting(context, store, ep, entry, id, connectMs, readMs)));
                if (routing != null) {
                    if (id.isEmpty()) {
                        String verifiedId = PocketHttpRouting.knownGatewayId(store, ep);
                        if (!verifiedId.isEmpty()) {
                            MOBILE.rememberVerified(
                                    mobileTransportScope(store.hostId, entry, origin, verifiedId, keyHash, networkHandle),
                                    routing);
                        }
                    }
                    path = routing.target(method, path);
                }
            }
        }
        return openWire(context, store, ep, path, method, connectMs, readMs, json, body, headers);
    }

    private static MobileTransport.Routing probeRouting(Context context, PocketStore store, PocketHttp.Endpoint ep, String entry,
                                       String id, int connectMs, int readMs) throws Exception {
        int probeReadMs = PocketHttpRouting.probeReadTimeoutFor(ep, store, readMs);
        try {
            JSONObject probe = probeMobileResponse(ep, entry, id,
                    target -> openWire(context, store, ep, target, "GET", connectMs, probeReadMs, null, null, Collections.emptyMap()),
                    verifiedId -> PocketHttpRouting.rememberGatewayId(store, ep, verifiedId));
            org.json.JSONArray routes = probe == null ? null : probe.optJSONArray("routes");
            return routes == null ? null : new MobileTransport.Routing(routes);
        } catch (Exception error) {
            invalidateTransportOnAuthOrIdentityError(ep, error);
            throw error;
        }
    }

    static boolean probeMobile(PocketHttp.Endpoint ep, String entry, String id,
                               PocketHttp.ProbeConnection wire, Consumer<String> verified) throws Exception {
        return probeMobileResponse(ep, entry, id, wire, verified) != null;
    }

    private static JSONObject probeMobileResponse(PocketHttp.Endpoint ep, String entry, String id,
                                 PocketHttp.ProbeConnection wire, Consumer<String> verified) throws Exception {
        HttpURLConnection conn = wire.open(MobileWireRoutes.TRANSPORT_CAPABILITIES);
        try {
            int status = conn.getResponseCode();
            if (status != 404 && status != 200) {
                PocketHttpJsonAndCrypto.readJsonResponse(conn, ep.channel);
                throw new IOException("Invalid capability status");
            }
            String version = conn.getHeaderField("X-Pocket-Transport-Version");
            String gateway = conn.getHeaderField("X-Pocket-Gateway-Id");
            if (id.isEmpty() || (status == 404 && gateway == null)) {
                id = verifyGatewayViaHealth(ep, entry, id, wire);
            }
            if (status == 404) {
                if (gateway != null && !id.equals(gateway.trim())) throw invalidProbe(ep);
                verified.accept(id);
                return null;
            }
            JSONObject probe = new JSONObject(new String(
                    PocketHttpJsonAndCrypto.readBoundedBytes(conn.getInputStream(), 8192),
                    StandardCharsets.UTF_8));
            if (MobileTransport.accepts(entry, id, version, gateway, probe)) {
                verified.accept(id);
                return probe;
            }
            if (MobileTransport.hasIdentityMismatch(id, gateway, probe)) {
                throw invalidProbe(ep);
            }
            if (!"relay".equals(entry)) {
                // Direct origin (e.g. self-hosted HTTPS proxy lacking tailscale_edge headers/hops):
                // downgrade this origin cleanly to /api/ once gateway identity is confirmed.
                if (MobileTransport.matchesGatewayIdentity(id, gateway, probe)) {
                    verified.accept(id);
                    return null;
                }
                String verifiedId = verifyGatewayViaHealth(ep, entry, id, wire);
                verified.accept(verifiedId);
                return null;
            }
            throw invalidProbe(ep);
        } finally {
            conn.disconnect();
        }
    }

    private static String verifyGatewayViaHealth(PocketHttp.Endpoint ep, String entry, String id,
                                                 PocketHttp.ProbeConnection wire) throws Exception {
        HttpURLConnection health = wire.open(MobileWireRoutes.HEALTH + "?readonly=1");
        try {
            JSONObject body = PocketHttpJsonAndCrypto.readJsonResponse(health, ep.channel);
            String actual = PocketHttpRouting.cleanGatewayId(body.optString("gatewayId"));
            String header = health.getHeaderField("X-Pocket-Gateway-Id");
            String trimmedHeader = header == null ? "" : header.trim();
            if (!"agent-pocket-gateway".equals(body.optString("app")) || actual.isEmpty()) {
                if ("relay".equals(entry)) throw invalidProbe(ep);
                throw new IOException("Unexpected gateway health response during capability probe");
            }
            if (!trimmedHeader.isEmpty() && !actual.equals(trimmedHeader)) {
                throw invalidProbe(ep);
            }
            if ("relay".equals(entry) && trimmedHeader.isEmpty()) {
                throw invalidProbe(ep);
            }
            if (!id.isEmpty() && !actual.equals(id)) {
                throw invalidProbe(ep);
            }
            return actual;
        } finally {
            health.disconnect();
        }
    }

    private static PocketHttp.ApiError invalidProbe(PocketHttp.Endpoint ep) throws Exception {
        return new PocketHttp.ApiError(403, new JSONObject().put("code", "TRANSPORT_IDENTITY_MISMATCH")
                .put("message", "连接入口与已配对网关身份不匹配"), false, ep.channel);
    }

    static boolean shouldCloseAfterForegroundResume(PocketHttp.Endpoint ep, PocketStore store, String method, long nowMs) {
        if ("GET".equals(method)) return false;
        if ("tailscale".equals(PocketHttpRouting.displayRouteKind(ep, store))) return false;
        long resumedAt = lastForegroundResumeAtMs;
        return resumedAt > 0L && nowMs >= resumedAt && nowMs - resumedAt < 3500L;
    }

    private static HttpURLConnection openWire(Context context, PocketStore store, PocketHttp.Endpoint ep, String path,
                                              String method, int connectMs, int readMs, JSONObject json, byte[] body,
                                              Map<String, String> headers) throws Exception {
        if (path.startsWith("/m/v1/") && (!MobileTransport.validTarget(method, path) || (body != null && body.length > 131072))) {
            throw new IOException("Invalid mobile request");
        }
        String fullUrl = ep.baseUrl + path;
        PocketHttp.validateEndpointTransportSecurity(ep.channel, fullUrl);
        HttpURLConnection conn;
        if (PocketHttpRouting.isPrivateLanUrl(ep.baseUrl)) {
            // Private LAN requests MUST hold a verified 6-dim-valid immutable LanPathBinding.
            // Never silently swap networks or send X-Pocket-App-Key on an unadmitted/stale private LAN.
            LanPathBinding binding = ep.lanBinding != null
                    ? ep.lanBinding
                    : LanAdmissionController.peekAdmittedBinding(context, store, ep.baseUrl);
            LanAdmissionController.verifyBindingForSend(binding, store, context);
            conn = LanAdmissionController.openBoundConnection(binding, fullUrl, connectMs, readMs);
        } else {
            conn = (HttpURLConnection) new URL(fullUrl).openConnection();
            conn.setConnectTimeout(connectMs);
            conn.setReadTimeout(readMs);
        }
        conn.setRequestMethod(method);
        conn.setInstanceFollowRedirects(false);
        conn.setRequestProperty("User-Agent", "AgentPocket/0.3.0 Android");
        // Let the HTTP client reuse successful GET connections across the foreground
        // refresh burst and preserve warm Tailscale keep-alive sockets on high-RTT links.
        if (shouldCloseAfterForegroundResume(ep, store, method, System.currentTimeMillis())) {
            conn.setRequestProperty("Connection", "close");
        }
        for (Map.Entry<String, String> header : headers.entrySet()) {
            conn.setRequestProperty(header.getKey(), header.getValue());
        }
        if (path.startsWith("/m/v1/stream/") || path.startsWith("/m/v1/download/")) {
            conn.setRequestProperty("Accept-Encoding", "identity");
        }

        if ("direct_mtls".equals(ep.channel)) {
            if (!(conn instanceof HttpsURLConnection)) {
                conn.disconnect();
                throw new PocketHttp.CleartextNotPermittedException("direct_mtls channel strictly requires HTTPS");
            }
            ((HttpsURLConnection) conn).setSSLSocketFactory(PocketHttp.mtlsSocketFactory(context, store));
            String appKey = PocketHttp.activeAppKey(store);
            if (!appKey.isEmpty()) conn.setRequestProperty("X-Pocket-App-Key", appKey);
        } else if ("lan".equals(ep.channel)) {
            String appKey = PocketHttp.activeAppKey(store);
            if (!appKey.isEmpty()) conn.setRequestProperty("X-Pocket-App-Key", appKey);
        } else if ("relay".equals(ep.channel)) {
            String invite = ep.boundRelayInvite != null ? ep.boundRelayInvite : store.get("relay_invite", "");
            beforeRequest(method, PocketHttp.RequestStage.AUTHENTICATE, () -> {
                PocketRelay.authorize(conn, invite, ep.baseUrl, method, path, json, body, headers);
                return null;
            });
        }
        return conn;
    }

    static JSONObject request(Context context, PocketStore store, String method, String path, JSONObject body) throws Exception {
        return requestInternal(context, store, method, path, body, null, null);
    }

    static JSONObject requestConditional(Context context, PocketStore store, String path, String ifNoneMatch) throws Exception {
        return requestInternal(context, store, "GET", path, null, ifNoneMatch, null);
    }

    static PocketHttp.ConditionalResult requestWithEtag(
            Context context, PocketStore store, String path, String ifNoneMatch
    ) throws Exception {
        return executeGetWithFailover(context, store, path, true,
                ep -> requestOnceWithEtag(context, store, ep, path, ifNoneMatch),
                res -> res.notModified);
    }

    static PocketHttp.ConditionalBytesResult requestBytesWithEtag(
            Context context, PocketStore store, String path, String ifNoneMatch, int maxBytes
    ) throws Exception {
        return executeGetWithFailover(context, store, path, false,
                ep -> requestOnceBytesWithEtag(context, store, ep, path, ifNoneMatch, maxBytes),
                res -> res.notModified);
    }

    private static <T> T executeGetWithFailover(
            Context context, PocketStore store, String path, boolean observeNetworkRtt,
            EndpointCall<T> call, Predicate<T> isNotModified
    ) throws Exception {
        long startPairingVer = PocketHttpRouting.pairingVersion(store);
        String startExpectedId = PocketHttpRouting.expectedGatewayId(store);
        ArrayList<PocketHttp.Endpoint> eps = PocketHttpRouting.orderedCandidatesForRequest(context, store);
        return getAcrossRoutes(store, eps, path, observeNetworkRtt, call, isNotModified, ep -> {
            PocketHttpRouting.rememberSuccessfulRoute(store, eps.isEmpty() ? ep : eps.get(0), ep);
            if (!PocketHttpRouting.isDirectLan(ep, store)) PocketHttpRouting.maybeScheduleLanPromotion(context, store);
        }, tried -> PocketHttpRouting.awaitFallbackPrivateLanCandidates(
                context, store, tried, startPairingVer, startExpectedId));
    }

    static <T> T getAcrossRoutes(List<PocketHttp.Endpoint> eps, String path, boolean observeNetworkRtt,
                                  EndpointCall<T> call, Predicate<T> isNotModified,
                                  Consumer<PocketHttp.Endpoint> onSuccess) throws Exception {
        return getAcrossRoutes(null, eps, path, observeNetworkRtt, call, isNotModified, onSuccess, null);
    }

    static <T> T getAcrossRoutes(PocketStore store, List<PocketHttp.Endpoint> eps, String path, boolean observeNetworkRtt,
                                  EndpointCall<T> call, Predicate<T> isNotModified,
                                  Consumer<PocketHttp.Endpoint> onSuccess) throws Exception {
        return getAcrossRoutes(store, eps, path, observeNetworkRtt, call, isNotModified, onSuccess, null);
    }

    static <T> T getAcrossRoutes(PocketStore store, List<PocketHttp.Endpoint> eps, String path, boolean observeNetworkRtt,
                                  EndpointCall<T> call, Predicate<T> isNotModified,
                                  Consumer<PocketHttp.Endpoint> onSuccess,
                                  FallbackEndpointsSupplier fallbackProvider) throws Exception {
        if (eps.isEmpty()) throw new Exception("尚未配置电脑网关地址，请点击右上角「连接」填写");
        ArrayList<PocketHttp.Endpoint> queue = new ArrayList<>(eps);
        boolean fallbackEvaluated = false;
        Exception lastErr = null;
        ArrayList<String> routeTrace = new ArrayList<>();
        ArrayList<Exception> routeFailures = new ArrayList<>();
        for (int i = 0; i < queue.size(); i++) {
            PocketHttp.Endpoint ep = queue.get(i);
            boolean preemptedThisStep = false;
            for (int attempt = 0; attempt < 2; attempt++) {
                long t0 = System.currentTimeMillis();
                try {
                    T res = call.run(ep);
                    PocketHttpRouting.markRouteHealthy(store, ep);
                    if (ep.lanBinding != null) LanAdmissionController.recordRuntimeSuccess(ep.lanBinding);
                    long elapsed = System.currentTimeMillis() - t0;
                    if (observeNetworkRtt) PocketHttpRouting.recordObservedRtt(path, elapsed, isNotModified.test(res));
                    else PocketHttp.lastRttMs = Math.max(1, elapsed);
                    onSuccess.accept(ep);
                    return res;
                } catch (PocketHttp.ApiError apiErr) {
                    PocketHttpRouting.markRouteHealthy(store, ep);
                    PocketHttp.lastRttMs = Math.max(1, System.currentTimeMillis() - t0);
                    apiErr.earlierRouteFailed = lastErr != null;
                    if (apiErr.status < 500 && !"RELAY_ROUTE".equals(apiErr.code)) {
                        throw withRouteHistory(apiErr, routeTrace, routeFailures);
                    }
                    routeTrace.add(PocketHttpJsonAndCrypto.routeStepSummary(ep, apiErr));
                    lastErr = apiErr;
                    routeFailures.add(apiErr);
                    break;
                } catch (Exception netErr) {
                    if (isInterrupted(netErr)) throw netErr;
                    if (wasPreRequestRejected(netErr) || isHardSecurityOrAuthError(netErr)) {
                        routeTrace.add(PocketHttpJsonAndCrypto.routeStepSummary(ep, netErr));
                        throw withRouteHistory(netErr, routeTrace, routeFailures);
                    }
                    if (isTailscalePreempted(netErr)) {
                        preemptedThisStep = true;
                        routeTrace.add(PocketHttpJsonAndCrypto.routeStepSummary(ep, netErr));
                        lastErr = netErr;
                        routeFailures.add(netErr);
                        break;
                    }
                    if (ep.lanBinding != null) {
                        if (LanAdmissionController.isAttributableBindRefusal(netErr)) {
                            LanAdmissionController.recordBindRefusalDuringSend(ep.lanBinding);
                        } else if (netErr instanceof StaleLanBindingException) {
                            LanAdmissionController.invalidateBinding(ep.lanBinding);
                        } else if (!PocketHttpJsonAndCrypto.isLanReadTimeout(ep, netErr)) {
                            LanAdmissionController.recordRuntimeConnectFailure(ep.lanBinding);
                        }
                    }
                    boolean lanReadTimeout = PocketHttpJsonAndCrypto.isLanReadTimeout(ep, netErr);
                    // A stale pooled socket can fail immediately. A full timeout has already
                    // consumed the route's budget. Never force all hosts off keep-alive here.
                    if (attempt == 0 && (netErr instanceof SocketException || netErr instanceof java.io.EOFException)
                            && !(netErr instanceof ConnectException || netErr instanceof NoRouteToHostException)
                            && !LanAdmissionController.isAttributableBindRefusal(netErr)
                            && !(netErr instanceof StaleLanBindingException)
                            && System.currentTimeMillis() - t0 < PocketHttp.LAN_CONNECT_TIMEOUT_MS) {
                        AppLogManager.INSTANCE.log(
                                "net_route",
                                "get_retry ep=" + ep.channel + " path=" + path + " err=" + netErr.getClass().getSimpleName() + ": " + netErr.getMessage()
                        );
                        try {
                            Thread.sleep(160L);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            throw netErr;
                        }
                        continue;
                    }
                    if (!lanReadTimeout) PocketHttpRouting.markRouteFailedIfAlternatesExist(store, ep, queue.size());
                    routeTrace.add(PocketHttpJsonAndCrypto.routeStepSummary(ep, netErr));
                    AppLogManager.INSTANCE.log(
                            "net_route",
                            "get_fail ep=" + ep.channel + " path=" + path + " err=" + netErr.getClass().getSimpleName() + ": " + netErr.getMessage()
                    );
                    if (lanReadTimeout) {
                        throw withRouteHistory(netErr, routeTrace, routeFailures);
                    }
                    lastErr = netErr;
                    routeFailures.add(netErr);
                    break;
                }
            }
            if ((preemptedThisStep || i == queue.size() - 1) && !fallbackEvaluated && fallbackProvider != null) {
                fallbackEvaluated = true;
                List<PocketHttp.Endpoint> extra;
                try {
                    extra = fallbackProvider.get(queue);
                } catch (Exception fallbackErr) {
                    if (isInterrupted(fallbackErr)) throw fallbackErr;
                    throw withRouteHistory(fallbackErr, routeTrace, routeFailures);
                }
                if (extra != null && !extra.isEmpty()) {
                    if (preemptedThisStep) queue.addAll(i + 1, extra);
                    else queue.addAll(extra);
                }
            }
        }
        throw lastErr != null ? withRouteHistory(lastErr, routeTrace, routeFailures) : new IOException("无法连接电脑网关");
    }

    private static PocketHttp.ConditionalResult requestOnceWithEtag(
            Context context, PocketStore store, PocketHttp.Endpoint ep, String path, String ifNoneMatch
    ) throws Exception {
        long started = android.os.SystemClock.elapsedRealtime();
        String action = PocketHttpJsonAndCrypto.diagnosticAction(path);
        HttpURLConnection conn = null;
        TailscalePreemptionGuard preemptionGuard = null;
        int observedHttpStatus = 0;
        try {
            conn = open(context, store, ep, path, "GET",
                    PocketHttpRouting.connectTimeoutFor(ep, store),
                    PocketHttpRouting.readTimeoutFor(ep, store, "GET", path),
                    MobileTransport.etag(ifNoneMatch));
            conn.setRequestProperty("Accept", "application/json");
            preemptionGuard = TailscalePreemptionGuard.arm(store, ep, conn);
            observedHttpStatus = conn.getResponseCode();
            preemptionGuard.close();
            int code = MobileTransport.responseCode(conn);
            String respEtag = conn.getHeaderField("ETag");
            if (respEtag == null) respEtag = "";
            if (ifNoneMatch != null && !ifNoneMatch.isEmpty() && code == 304) {
                PocketHttpRouting.observeGateway(store, ep, path, conn, null);
                PocketDiagnostics.record(context, "network", action, ep.channel, "not_modified",
                        android.os.SystemClock.elapsedRealtime() - started, 304, "");
                return new PocketHttp.ConditionalResult(true, respEtag.isEmpty() ? ifNoneMatch : respEtag, null);
            }
            JSONObject response = PocketHttpJsonAndCrypto.readJsonResponse(conn, ep.channel);
            PocketHttpRouting.observeGateway(store, ep, path, conn, response);
            PocketDiagnostics.record(context, "network", action, ep.channel, "success",
                    android.os.SystemClock.elapsedRealtime() - started, code, "");
            PocketHttpJsonAndCrypto.tagRelayConnectionVia(ep, response);
            return new PocketHttp.ConditionalResult(false, respEtag, response);
        } catch (Exception error) {
            if (shouldReportTailscalePreemption(preemptionGuard, observedHttpStatus, error)) {
                throw new TailscalePreemptedForLanException(error);
            }
            if (!(error instanceof PocketHttp.ApiError) && observedHttpStatus >= 400 && observedHttpStatus < 500) {
                PocketHttp.ApiError statusErr = new PocketHttp.ApiError(
                        observedHttpStatus,
                        new JSONObject().put("message", "请求失败 (" + observedHttpStatus + ")"),
                        false,
                        ep.channel);
                statusErr.initCause(error);
                error = statusErr;
            }
            invalidateTransportOnAuthOrIdentityError(ep, error);
            PocketHttpJsonAndCrypto.recordFailureDiagnostic(context, action, ep, started, error);
            throw error;
        } finally {
            if (preemptionGuard != null) preemptionGuard.close();
            if (conn != null) conn.disconnect();
        }
    }

    private static PocketHttp.ConditionalBytesResult requestOnceBytesWithEtag(
            Context context, PocketStore store, PocketHttp.Endpoint ep, String path, String ifNoneMatch, int maxBytes
    ) throws Exception {
        long started = android.os.SystemClock.elapsedRealtime();
        String action = PocketHttpJsonAndCrypto.diagnosticAction(path);
        HttpURLConnection conn = null;
        TailscalePreemptionGuard preemptionGuard = null;
        int observedHttpStatus = 0;
        try {
            conn = open(context, store, ep, path, "GET",
                    PocketHttpRouting.connectTimeoutFor(ep, store),
                    PocketHttpRouting.readTimeoutFor(ep, store, "GET", path),
                    MobileTransport.etag(ifNoneMatch));
            conn.setRequestProperty("Accept", "application/json");
            preemptionGuard = TailscalePreemptionGuard.arm(store, ep, conn);
            observedHttpStatus = conn.getResponseCode();
            preemptionGuard.close();
            int code = MobileTransport.responseCode(conn);
            String respEtag = conn.getHeaderField("ETag");
            if (respEtag == null) respEtag = "";
            if (ifNoneMatch != null && !ifNoneMatch.isEmpty() && code == 304) {
                PocketHttpRouting.observeGateway(store, ep, path, conn, null);
                PocketDiagnostics.record(context, "network", action, ep.channel, "not_modified",
                        android.os.SystemClock.elapsedRealtime() - started, 304, "");
                return new PocketHttp.ConditionalBytesResult(true, respEtag.isEmpty() ? ifNoneMatch : respEtag, null);
            }
            if (code < 200 || code >= 300) {
                PocketHttpJsonAndCrypto.readJsonResponse(conn, ep.channel);
                throw new IOException("主题文件请求失败 (HTTP " + code + ")");
            }
            long declaredLen = conn.getContentLengthLong();
            if (declaredLen > maxBytes) {
                throw new IOException("主题文件超过最大长度限制 (" + declaredLen + " > " + maxBytes + ")");
            }
            byte[] rawBytes = PocketHttpJsonAndCrypto.readBoundedBytes(conn.getInputStream(), maxBytes);
            PocketHttpRouting.observeGateway(store, ep, path, conn, null);
            PocketDiagnostics.record(context, "network", action, ep.channel, "success",
                    android.os.SystemClock.elapsedRealtime() - started, code, "");
            return new PocketHttp.ConditionalBytesResult(false, respEtag, rawBytes);
        } catch (Exception error) {
            if (shouldReportTailscalePreemption(preemptionGuard, observedHttpStatus, error)) {
                throw new TailscalePreemptedForLanException(error);
            }
            if (!(error instanceof PocketHttp.ApiError) && observedHttpStatus >= 400 && observedHttpStatus < 500) {
                PocketHttp.ApiError statusErr = new PocketHttp.ApiError(
                        observedHttpStatus,
                        new JSONObject().put("message", "请求失败 (" + observedHttpStatus + ")"),
                        false,
                        ep.channel);
                statusErr.initCause(error);
                error = statusErr;
            }
            invalidateTransportOnAuthOrIdentityError(ep, error);
            PocketHttpJsonAndCrypto.recordFailureDiagnostic(context, action, ep, started, error);
            throw error;
        } finally {
            if (preemptionGuard != null) preemptionGuard.close();
            if (conn != null) conn.disconnect();
        }
    }

    static JSONObject requestInternal(Context context, PocketStore store, String method, String path, JSONObject body,
                                      String ifNoneMatch, ArrayList<ConnectionProbe.Attempt> attempts) throws Exception {
        return requestInternal(context, store, method, path, body, ifNoneMatch, attempts, WRITABLE);
    }

    static JSONObject requestInternal(Context context, PocketStore store, String method, String path, JSONObject body,
                                      String ifNoneMatch, ArrayList<ConnectionProbe.Attempt> attempts,
                                      BooleanSupplier canWrite) throws Exception {
        long startPairingVer = PocketHttpRouting.pairingVersion(store);
        String startExpectedId = PocketHttpRouting.expectedGatewayId(store);
        ArrayList<PocketHttp.Endpoint> eps = beforeRequest(method, PocketHttp.RequestStage.PROBE,
                () -> PocketHttpRouting.orderedCandidatesForRequest(context, store));
        byte[] bytes = encodeBody(method, body);
        return requestRoutes(store, eps, method, canWrite, ep -> {
            long t0 = System.currentTimeMillis();
            JSONObject res = requestOnce(context, store, ep, path, method, body, ifNoneMatch, attempts, bytes, canWrite);
            PocketHttpRouting.recordObservedRtt(path, System.currentTimeMillis() - t0, res == null);
            PocketHttpRouting.rememberSuccessfulRoute(store, eps.isEmpty() ? ep : eps.get(0), ep);
            if (!PocketHttpRouting.isDirectLan(ep, store)) PocketHttpRouting.maybeScheduleLanPromotion(context, store);
            return res;
        }, (ep, error) -> attachReceipt(body, error, receiptPath ->
                requestOnce(context, store, ep, receiptPath, "GET", null)),
                tried -> PocketHttpRouting.awaitFallbackPrivateLanCandidates(
                        context, store, tried, startPairingVer, startExpectedId));
    }

    static JSONObject requestRoutes(List<PocketHttp.Endpoint> endpoints, String method, BooleanSupplier canWrite,
                                    EndpointCall<JSONObject> exchange, BiConsumer<PocketHttp.Endpoint, PocketHttp.ApiError> receiptLookup)
            throws Exception {
        return requestRoutes(null, endpoints, method, canWrite, exchange, receiptLookup, null);
    }

    static JSONObject requestRoutes(PocketStore store, List<PocketHttp.Endpoint> endpoints, String method, BooleanSupplier canWrite,
                                    EndpointCall<JSONObject> exchange, BiConsumer<PocketHttp.Endpoint, PocketHttp.ApiError> receiptLookup)
            throws Exception {
        return requestRoutes(store, endpoints, method, canWrite, exchange, receiptLookup, null);
    }

    static JSONObject requestRoutes(PocketStore store, List<PocketHttp.Endpoint> endpoints, String method, BooleanSupplier canWrite,
                                    EndpointCall<JSONObject> exchange, BiConsumer<PocketHttp.Endpoint, PocketHttp.ApiError> receiptLookup,
                                    FallbackEndpointsSupplier fallbackProvider)
            throws Exception {
        boolean read = "GET".equals(method);
        if (endpoints.isEmpty()) {
            IOException missing = new IOException("尚未配置电脑网关地址，请点击右上角「连接」填写");
            throw read ? missing : new PocketHttp.RequestNotForwarded(PocketHttp.RequestStage.NO_ENDPOINT, missing);
        }
        ArrayList<PocketHttp.Endpoint> queue = new ArrayList<>(endpoints);
        boolean fallbackEvaluated = false;
        Exception lastErr = null;
        ArrayList<String> routeTrace = new ArrayList<>();
        ArrayList<Exception> routeFailures = new ArrayList<>();
        for (int i = 0; i < queue.size(); i++) {
            PocketHttp.Endpoint ep = queue.get(i);
            long t0 = System.currentTimeMillis();
            boolean preemptedThisStep = false;
            try {
                if (!read) requireWritable(canWrite);
                JSONObject res = exchange.run(ep);
                PocketHttpRouting.markRouteHealthy(store, ep);
                if (ep.lanBinding != null) LanAdmissionController.recordRuntimeSuccess(ep.lanBinding);
                return res;
            } catch (Exception error) {
                if (isInterrupted(error)) throw error;
                Exception detail = error instanceof PocketHttp.RequestNotForwarded ? (Exception) error.getCause() : error;
                if (ep.lanBinding != null) {
                    if (LanAdmissionController.isAttributableBindRefusal(detail)) {
                        LanAdmissionController.recordBindRefusalDuringSend(ep.lanBinding);
                    } else if (detail instanceof StaleLanBindingException) {
                        LanAdmissionController.invalidateBinding(ep.lanBinding);
                    } else if (!(error instanceof PocketHttp.ApiError) && !(read && PocketHttpJsonAndCrypto.isLanReadTimeout(ep, error))) {
                        LanAdmissionController.recordRuntimeConnectFailure(ep.lanBinding);
                    }
                }
                if (!(error instanceof PocketHttp.WriteNotAuthorized)) {
                    routeTrace.add(PocketHttpJsonAndCrypto.routeStepSummary(ep, detail));
                }
                boolean hardStopBeforeUncertainty = error instanceof PocketHttp.WriteNotAuthorized
                        || wasPreRequestRejected(error)
                        || ((read || PocketHttp.wasNotForwarded(error)) && isHardSecurityOrAuthError(error));
                if (hardStopBeforeUncertainty) {
                    throw withRouteHistory(error, routeTrace, routeFailures);
                }
                if (error instanceof PocketHttp.ApiError) {
                    PocketHttp.ApiError api = (PocketHttp.ApiError) error;
                    PocketHttpRouting.markRouteHealthy(store, ep);
                    PocketHttp.lastRttMs = Math.max(1, System.currentTimeMillis() - t0);
                    // Only reads may reach another route without proof about all earlier attempts.
                    if (read && lastErr != null) api.earlierRouteFailed = true;
                    // Strictly exclude all 4xx (including 429 during /m/v1 probe) from failover on both reads and writes.
                    boolean safeFallback = read ? (api.status >= 500 || "RELAY_ROUTE".equals(api.code))
                            : (PocketHttp.wasNotForwarded(api) && (api.status >= 500 || "RELAY_ROUTE".equals(api.code)));
                    if (!safeFallback) {
                        if (!read && api.status >= 500 && !PocketHttp.wasNotForwarded(api)) receiptLookup.accept(ep, api);
                        throw withRouteHistory(api, routeTrace, routeFailures);
                    }
                } else {
                    if (!read && !PocketHttp.wasNotForwarded(error)) {
                        PocketHttp.ApiError uncertain = new PocketHttp.ApiError(503, new JSONObject().put("code", "DELIVERY_UNCERTAIN")
                                .put("message", "发送结果未确认").put("receiptState", "uncertain"), true, ep.channel);
                        uncertain.initCause(error);
                        receiptLookup.accept(ep, uncertain);
                        throw withRouteHistory(uncertain, routeTrace, routeFailures);
                    }
                    if (isTailscalePreempted(error)) {
                        preemptedThisStep = true;
                    } else {
                        boolean lanReadTimeout = read && PocketHttpJsonAndCrypto.isLanReadTimeout(ep, error);
                        if (!lanReadTimeout) PocketHttpRouting.markRouteFailedIfAlternatesExist(store, ep, queue.size());
                        if (lanReadTimeout) throw withRouteHistory(error, routeTrace, routeFailures);
                    }
                }
                lastErr = error;
                routeFailures.add(error);
            }
            if ((preemptedThisStep || i == queue.size() - 1) && !fallbackEvaluated && fallbackProvider != null) {
                fallbackEvaluated = true;
                List<PocketHttp.Endpoint> extra;
                try {
                    extra = beforeRequest(method, PocketHttp.RequestStage.PROBE, () -> fallbackProvider.get(queue));
                } catch (Exception fallbackErr) {
                    if (isInterrupted(fallbackErr)) throw fallbackErr;
                    throw withRouteHistory(fallbackErr, routeTrace, routeFailures);
                }
                if (extra != null && !extra.isEmpty()) {
                    if (preemptedThisStep) queue.addAll(i + 1, extra);
                    else queue.addAll(extra);
                }
            }
        }
        throw withRouteHistory(lastErr, routeTrace, routeFailures);
    }

    private static <T extends Exception> T withRouteHistory(T failure, ArrayList<String> routeTrace,
                                                             ArrayList<Exception> routeFailures) {
        if (failure instanceof PocketHttp.RequestNotForwarded) {
            ((PocketHttp.RequestNotForwarded) failure).routeSummary = String.join(" -> ", routeTrace);
        } else {
            PocketHttpJsonAndCrypto.applyRouteSummary(failure, routeTrace);
        }
        for (Exception previous : routeFailures) {
            if (previous != failure) failure.addSuppressed(previous);
        }
        return failure;
    }

    static JSONObject requestOnce(Context context, PocketStore store, PocketHttp.Endpoint ep, String path, String method, JSONObject body) throws Exception {
        return requestOnce(context, store, ep, path, method, body, null, null);
    }

    private static JSONObject requestOnce(Context context, PocketStore store, PocketHttp.Endpoint ep, String path, String method, JSONObject body,
                                          String ifNoneMatch, ArrayList<ConnectionProbe.Attempt> attempts) throws Exception {
        return requestOnce(context, store, ep, path, method, body, ifNoneMatch, attempts, encodeBody(method, body), WRITABLE);
    }

    static JSONObject requestGuardedPostOnce(Context context, PocketStore store, PocketHttp.Endpoint ep, String path,
                                             JSONObject body, BooleanSupplier canWrite) throws Exception {
        requireWritable(canWrite);
        return requestOnce(context, store, ep, path, "POST", body, null, null, encodeBody("POST", body), canWrite);
    }

    static JSONObject postPendingAnswer(Context context, PocketStore store, PocketHttp.Endpoint ep, String path, String envelope) throws Exception {
        byte[] bytes = envelope.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 16384) throw new IOException("待办应答超出大小限制");
        return requestOnce(context, store, ep, path, "POST", new JSONObject(envelope), null, null, bytes, WRITABLE);
    }

    private static byte[] encodeBody(String method, JSONObject body) throws Exception {
        return beforeRequest(method, PocketHttp.RequestStage.PREPARE,
                () -> body == null ? null : body.toString().getBytes(StandardCharsets.UTF_8));
    }

    static void writeRequestBody(String method, HttpURLConnection conn, byte[] bytes, BooleanSupplier canWrite)
            throws Exception {
        writeRequestBody(null, null, method, conn, bytes, canWrite);
    }

    static void writeRequestBody(RouteKvStore store, PocketHttp.Endpoint ep, String method, HttpURLConnection conn,
                                 byte[] bytes, BooleanSupplier canWrite)
            throws Exception {
        beforeRequest(method, PocketHttp.RequestStage.PREPARE, () -> {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setFixedLengthStreamingMode(bytes.length);
            return null;
        });
        requireWritable(canWrite);
        if (bytes.length != 0 && !"GET".equals(method)) {
            beforeRequest(method, PocketHttp.RequestStage.CONNECT, () -> {
                // Strictly armed ONLY during pre-send CONNECT and atomically disarmed BEFORE getOutputStream().
                try (TailscalePreemptionGuard guard = TailscalePreemptionGuard.arm(store, ep, conn)) {
                    try {
                        conn.connect();
                    } catch (Exception err) {
                        if (shouldReportTailscalePreemption(guard, 0, err)) {
                            throw new TailscalePreemptedForLanException(err);
                        }
                        throw err;
                    }
                    if (guard.disarmAndCheckPreempted()) {
                        throw new TailscalePreemptedForLanException(null);
                    }
                }
                return null;
            });
        }
        requireWritable(canWrite);
        // Once the body can start, a transport exception no longer proves it stayed local.
        try (OutputStream out = conn.getOutputStream()) {
            requireWritable(canWrite);
            out.write(bytes);
        }
    }

    private static JSONObject requestOnce(Context context, PocketStore store, PocketHttp.Endpoint ep, String path, String method,
                                          JSONObject body, String ifNoneMatch, ArrayList<ConnectionProbe.Attempt> attempts,
                                          byte[] bytes, BooleanSupplier canWrite) throws Exception {
        long started = android.os.SystemClock.elapsedRealtime();
        String action = PocketHttpJsonAndCrypto.diagnosticAction(path);
        if ("upload".equals(action) && body != null) {
            switch (body.optString("action")) {
                case "begin": action = "upload_init"; break;
                case "append": action = "upload_chunk"; break;
                case "finish": action = "upload_finish"; break;
            }
        }
        HttpURLConnection conn = null;
        TailscalePreemptionGuard getPreemptionGuard = null;
        int observedHttpStatus = 0;
        String phase = "relay".equals(ep.channel) ? "中继鉴权" : "连接准备";
        int probeStatus = 0;
        try {
            int readTimeoutMs = PocketHttpRouting.readTimeoutFor(ep, store, method, path);
            conn = beforeRequest(method, PocketHttp.RequestStage.PREPARE,
                    () -> open(context, store, ep, path, method, PocketHttpRouting.connectTimeoutFor(ep, store), readTimeoutMs, body, bytes,
                            "GET".equals(method) ? MobileTransport.etag(ifNoneMatch) : Collections.emptyMap()));
            HttpURLConnection prepared = conn;
            beforeRequest(method, PocketHttp.RequestStage.PREPARE, () -> {
                prepared.setRequestProperty("Accept", "application/json");
                return null;
            });
            if (bytes != null) writeRequestBody(store, ep, method, conn, bytes, canWrite);
            else if (!"GET".equals(method)) requireWritable(canWrite);
            if ("GET".equals(method)) {
                if (attempts != null) {
                    conn.setUseCaches(false);
                    phase = "TCP 建连";
                }
                getPreemptionGuard = TailscalePreemptionGuard.arm(store, ep, conn);
                if (attempts != null) {
                    conn.connect();
                    phase = "HTTP 读取";
                }
                observedHttpStatus = conn.getResponseCode();
                if (attempts != null) probeStatus = observedHttpStatus;
                getPreemptionGuard.close();
                if (ifNoneMatch != null && !ifNoneMatch.isEmpty() && observedHttpStatus == 304) {
                    PocketHttpRouting.observeGateway(store, ep, path, conn, null);
                    PocketDiagnostics.record(context, "network", action, ep.channel, "not_modified",
                            android.os.SystemClock.elapsedRealtime() - started, 304, "");
                    return null;
                }
            } else if (attempts != null) {
                conn.setUseCaches(false);
                phase = "TCP 建连";
                conn.connect();
                phase = "HTTP 读取";
                probeStatus = conn.getResponseCode();
                observedHttpStatus = probeStatus;
            }
            JSONObject response = PocketHttpJsonAndCrypto.readJsonResponse(conn, ep.channel);
            if (attempts != null) {
                if (!"agent-pocket-gateway".equals(response.optString("app"))) throw new IOException("Unexpected health response");
                if (ep.lanBinding != null && ep.lanBinding.isBypassedOverVpn()) {
                    attempts.add(ConnectionProbe.fromAdmissionOutcome(ep,
                            new LanAdmissionOutcome(
                                    LanAdmissionController.buildKey(store, ep.baseUrl, LocalWifiTracker.snapshot()),
                                    LanAdmissionState.POSITIVE_BYPASS,
                                    ep.lanBinding,
                                    null,
                                    android.os.SystemClock.elapsedRealtime() - started,
                                    android.os.SystemClock.elapsedRealtime() - started,
                                    "POSITIVE_BYPASS")));
                } else {
                    attempts.add(new ConnectionProbe.Attempt(ep, "HTTP 回包", "HTTP " + probeStatus,
                            android.os.SystemClock.elapsedRealtime() - started));
                }
            }
            PocketHttpRouting.observeGateway(store, ep, path, conn, response);
            PocketDiagnostics.record(context, "network", action, ep.channel, "success",
                    android.os.SystemClock.elapsedRealtime() - started, conn.getResponseCode(), "");
            PocketHttpJsonAndCrypto.tagRelayConnectionVia(ep, response);
            return response;
        } catch (Exception error) {
            if (shouldReportTailscalePreemption(getPreemptionGuard, observedHttpStatus, error)) {
                throw new TailscalePreemptedForLanException(error);
            }
            if (!(error instanceof PocketHttp.ApiError) && observedHttpStatus >= 400 && observedHttpStatus < 500) {
                PocketHttp.ApiError statusErr = new PocketHttp.ApiError(
                        observedHttpStatus,
                        new JSONObject().put("message", "请求失败 (" + observedHttpStatus + ")"),
                        false,
                        ep.channel);
                statusErr.initCause(error);
                error = statusErr;
            }
            if (!isTailscalePreempted(error)) {
                invalidateTransportOnAuthOrIdentityError(ep, error);
                if (attempts != null) attempts.add(ConnectionProbe.failed(ep, phase, error, probeStatus,
                        android.os.SystemClock.elapsedRealtime() - started));
                PocketHttpJsonAndCrypto.recordFailureDiagnostic(context, action, ep, started, error);
            }
            throw error;
        } finally {
            if (getPreemptionGuard != null) getPreemptionGuard.close();
            if (conn != null) conn.disconnect();
        }
    }

    @FunctionalInterface
    interface ReceiptRead {
        JSONObject get(String path) throws Exception;
    }

    static void attachReceipt(JSONObject body, PocketHttp.ApiError failure, ReceiptRead read) {
        String operationId = PocketRelay.extractPostOperationId(body);
        if (operationId.isEmpty()) return;
        try {
            failure.detail.put("operationId", operationId);
            JSONObject reply = read.get("/api/operations/" + URLEncoder.encode(operationId, "UTF-8"));
            failure.detail.put("operationReceipt", reply);
        } catch (Exception lookupFailed) {
            failure.addSuppressed(lookupFailed);
        }
    }

    static JSONObject getOperationReceipt(Context context, PocketStore store, String operationId) throws Exception {
        return request(context, store, "GET", "/api/operations/" + URLEncoder.encode(operationId, "UTF-8"), null);
    }
}
