package com.lumi.agentpocket;

import android.content.Context;
import java.io.File;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.net.ssl.SSLSocketFactory;
import org.json.JSONObject;

/**
 * Embedded-mTLS + Relay-Isolated core HTTP transport facade for AgentPocket.
 * Enforces strict credential isolation per docs/DATA-SCHEMA.md:
 * - Direct Edge (IPv6 mTLS): client.p12 SSLSocketFactory + X-Pocket-App-Key
 * - Home LAN: X-Pocket-App-Key
 * - Cloud Relay: HTTPS, device pairing and end-to-end request signatures
 *
 * Internal transport subsystems live in package-private helpers:
 * - {@link PocketHttpTls} (mTLS keystore/CA caching, app-key resolution & cleartext transport guard)
 * - {@link PocketHttpRouting} (route selection, cooldowns, LAN/Tailscale promotion & gateway identity)
 * - {@link PocketHttpExchange} (connection open, /m/v1/ probe, failover & conditional ETag requests)
 * - {@link PocketHttpJsonAndCrypto} (JSON/ApiError decoding, bounded reads, diagnostics & SHA-256)
 *
 * Domain-specific clients live in:
 * - {@link PocketAttachmentClient} (attachment chunked upload, disk cache & sampled bitmaps)
 * - {@link PocketUpdateDownloader} (signed APK / delta Range-resume downloader)
 * - {@link PocketStreamClient} (SSE streaming with Last-Event-ID resume & route failover)
 */
public final class PocketHttp {
    static final int CONNECT_TIMEOUT_MS = 5500;
    static final int LAN_CONNECT_TIMEOUT_MS = 1600;
    static final int TAILSCALE_CONNECT_TIMEOUT_MS = 12_000;
    static final int TAILSCALE_PING_CONNECT_TIMEOUT_MS = 10_000;
    static final int TAILSCALE_PING_READ_TIMEOUT_MS = 12_000;
    static final int TAILSCALE_PROBE_READ_TIMEOUT_MS = 12_000;
    static final int TAILSCALE_FAST_ID_CONNECT_MS = 10_000;
    static final int TAILSCALE_FAST_ID_READ_MS = 10_000;
    static final int TAILSCALE_FASTER_PROBE_TIMEOUT_MS = 10_000;
    static final int DEFAULT_READ_TIMEOUT_MS = 14_000;
    static final int TAILSCALE_READ_TIMEOUT_MS = 20_000;
    static final int CREATE_SESSION_READ_TIMEOUT_MS = 25_000;
    public static volatile long lastRttMs = -1;
    public static volatile long lastNetworkRttMs = -1;
    public static volatile long lastNetworkRttAtMs = 0;

    private PocketHttp() {}

    public static final class PingResult {
        public final boolean ok;
        public final String routeKind;
        public final String channel;
        public final String baseUrl;
        public final long rttMs;
        public final String gatewayVersion;
        public final String error;
        public final boolean hardFailure;

        PingResult(boolean ok, String routeKind, String channel, String baseUrl, long rttMs, String gatewayVersion, String error) {
            this(ok, routeKind, channel, baseUrl, rttMs, gatewayVersion, error, false);
        }

        PingResult(boolean ok, String routeKind, String channel, String baseUrl, long rttMs, String gatewayVersion, String error, boolean hardFailure) {
            this.ok = ok;
            this.routeKind = routeKind;
            this.channel = channel;
            this.baseUrl = baseUrl;
            this.rttMs = rttMs;
            this.gatewayVersion = gatewayVersion;
            this.error = error;
            this.hardFailure = hardFailure;
        }
    }

    public static final class Endpoint {
        public final String baseUrl;
        public final String channel; // "direct_mtls" | "lan" | "relay"

        // Pending reads, writes and SSE use the pairing observed with their global feed.
        final String boundRelayInvite;
        // Immutable admitted path binding for private LAN endpoints; null for remote/unadmitted routes.
        final LanPathBinding lanBinding;

        Endpoint(String baseUrl, String channel) {
            this(baseUrl, channel, null, null);
        }

        Endpoint(String baseUrl, String channel, String boundRelayInvite) {
            this(baseUrl, channel, boundRelayInvite, null);
        }

        Endpoint(String baseUrl, String channel, String boundRelayInvite, LanPathBinding lanBinding) {
            this.baseUrl = baseUrl;
            this.channel = channel;
            this.boundRelayInvite = boundRelayInvite;
            this.lanBinding = lanBinding;
        }

        Endpoint withLanBinding(LanPathBinding binding) {
            return new Endpoint(baseUrl, channel, boundRelayInvite, binding);
        }

        public String bindingRouteIdentity() {
            return lanBinding != null ? lanBinding.routeIdentityKey() : "";
        }

        public boolean isLanBypassedOverVpn() {
            return lanBinding != null && lanBinding.isBypassedOverVpn();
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
        boolean earlierRouteFailed;
        boolean confirmedNotForwarded;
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
            String resolvedCode = PocketHttpJsonAndCrypto.optCleanString(this.detail, "code", "");
            if (resolvedCode.isEmpty()) resolvedCode = PocketHttpJsonAndCrypto.optCleanString(this.detail, "error", "");
            this.code = resolvedCode;
            this.earlierRouteFailed = earlierRouteFailed;
            this.channel = (channel != null && !channel.isEmpty())
                    ? channel
                    : PocketHttpJsonAndCrypto.optCleanString(this.detail, "channel", "");
            this.hop = PocketHttpJsonAndCrypto.optCleanString(this.detail, "hop", "");
            this.phase = PocketHttpJsonAndCrypto.optCleanString(this.detail, "phase", "");
            this.upstreamStatus = this.detail.has("upstreamStatus") && !this.detail.isNull("upstreamStatus")
                    ? this.detail.optInt("upstreamStatus", 0)
                    : 0;
            this.upstreamCode = PocketHttpJsonAndCrypto.optCleanString(this.detail, "upstreamCode", "");
            this.retryable = this.detail.has("retryable") && !this.detail.isNull("retryable")
                    && this.detail.optBoolean("retryable", false);
            this.routeSummary = PocketHttpJsonAndCrypto.optCleanString(this.detail, "routeSummary", "");
        }

        ApiError during(RequestStage stage) {
            ApiError failure = new ApiError(status, detail, earlierRouteFailed, channel);
            failure.beforeRequest = beforeRequest == null ? stage : beforeRequest;
            failure.confirmedNotForwarded = confirmedNotForwarded;
            failure.routeSummary = routeSummary;
            failure.initCause(this);
            return failure;
        }

        private static String resolveErrorMessage(int status, JSONObject detail) {
            String msg = PocketHttpJsonAndCrypto.optCleanString(detail, "message", "");
            return msg.isEmpty() ? "请求失败 (" + status + ")" : msg;
        }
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

    /** Live authorization was withdrawn before writing the request. */
    public static final class WriteNotAuthorized extends IOException {
        WriteNotAuthorized() {
            super("Write authorization changed before sending");
        }
    }

    /** Scope of a failure observed before the target request started, if known. */
    public static RequestStage beforeRequestStage(Exception error) {
        if (error instanceof RequestNotForwarded) return ((RequestNotForwarded) error).stage;
        if (error instanceof ApiError) return ((ApiError) error).beforeRequest;
        return null;
    }

    /** Includes validated mobile ingress responses that explicitly report no forwarding. */
    public static boolean wasNotForwarded(Exception error) {
        if (error instanceof RequestNotForwarded || error instanceof WriteNotAuthorized) return true;
        if (!(error instanceof ApiError)) return false;
        ApiError api = (ApiError) error;
        return !api.earlierRouteFailed && (api.beforeRequest != null || api.confirmedNotForwarded);
    }

    public static boolean wasPreRequestRejected(Exception error) {
        return PocketHttpExchange.wasPreRequestRejected(error);
    }

    public static final class CleartextNotPermittedException extends IOException {
        public CleartextNotPermittedException(String message) {
            super(message);
        }
    }

    public static final class GatewayIdentityMismatchException extends IllegalStateException {
        public GatewayIdentityMismatchException(String message) {
            super(message);
        }
    }

    interface ProbeConnection {
        HttpURLConnection open(String path) throws Exception;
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

    @FunctionalInterface
    interface LanHealthProbe {
        boolean isHealthy(Endpoint endpoint) throws Exception;
    }

    // ---- RTT, Foreground & Route Selection ----

    public static long effectiveNetworkRttMs() {
        return PocketHttpRouting.effectiveNetworkRttMs();
    }

    static void recordObservedRtt(String path, long rttMs, boolean notModified) {
        PocketHttpRouting.recordObservedRtt(path, rttMs, notModified);
    }

    public static String displayRouteKind(Endpoint ep, PocketStore store) {
        return PocketHttpRouting.displayRouteKind(ep, store);
    }

    public static void markForegroundResumed() {
        PocketHttpExchange.markForegroundResumed();
        PocketHttpRouting.clearRouteCooldowns();
    }

    public static void clearRouteCooldowns() {
        PocketHttpRouting.clearRouteCooldowns();
    }

    public static void initNetworkTracker(Context context) {
        LocalWifiTracker.ensureRegistered(context);
    }

    public static void invalidateLanAdmissionForManualRetry(PocketStore store) {
        LanAdmissionController.invalidateForManualRetry(store != null ? store.hostId : "default");
    }

    public static boolean isPrivateLanUrl(String rawUrl) {
        return PocketHttpRouting.isPrivateLanUrl(rawUrl);
    }

    public static boolean isTailscaleUrl(String rawUrl) {
        return PocketHttpRouting.isTailscaleUrl(rawUrl);
    }

    public static void syncCanonicalGatewayId(PocketStore store, String gatewayId, boolean bumpVersionIfChanged) {
        PocketHttpRouting.syncCanonicalGatewayId(store, gatewayId, bumpVersionIfChanged);
    }

    public static void bumpPairingVersion(PocketStore store) {
        PocketHttpRouting.bumpPairingVersion(store);
    }

    public static boolean migrateLegacyTailscaleInLanBase(PocketStore store) {
        return PocketHttpRouting.migrateLegacyTailscaleInLanBase(store);
    }

    public static String expectedGatewayId(PocketStore store) {
        return PocketHttpRouting.expectedGatewayId(store);
    }

    public static boolean isActiveLanBypassedOverVpn(Context context, PocketStore store) {
        Endpoint ep = activeEndpoint(context, store);
        return ep != null && ep.isLanBypassedOverVpn();
    }

    public static LanAdmissionState currentLanAdmissionState(Context context, PocketStore store) {
        if (store == null) return LanAdmissionState.UNKNOWN;
        String lan = cleanUrl(store.get("lan_base", PocketHttpRouting.defaultLanBase(store)));
        if (lan.isEmpty() || !isPrivateLanUrl(lan)) return LanAdmissionState.UNKNOWN;
        LanAdmissionOutcome outcome = LanAdmissionController.peekOutcome(context, store, lan);
        return outcome != null ? outcome.getState() : LanAdmissionState.UNKNOWN;
    }

    public static String probeGatewayIdFast(Context context, PocketStore store) {
        return PocketHttpRouting.probeGatewayIdFast(context, store);
    }

    public static String probeGatewayIdForPairing(Context context, String appKey, List<String> candidateUrls) {
        return PocketHttpRouting.probeGatewayIdForPairing(context, appKey, candidateUrls);
    }

    public static PingResult pingActiveEndpoint(Context context, PocketStore store) {
        return PocketHttpRouting.pingActiveEndpoint(context, store);
    }

    public static PingResult pingAnyHealthyEndpoint(Context context, PocketStore store) {
        return PocketHttpRouting.pingAnyHealthyEndpoint(context, store);
    }

    static int connectTimeoutFor(Endpoint ep) {
        return PocketHttpRouting.connectTimeoutFor(ep);
    }

    static int connectTimeoutFor(Endpoint ep, PocketStore store) {
        return PocketHttpRouting.connectTimeoutFor(ep, store);
    }

    static String cleanGatewayId(String value) {
        return PocketHttpRouting.cleanGatewayId(value);
    }

    static String responseGatewayId(String header, JSONObject body) {
        return PocketHttpRouting.responseGatewayId(header, body);
    }

    static String knownGatewayId(PocketStore store, Endpoint ep) {
        return PocketHttpRouting.knownGatewayId(store, ep);
    }

    static void rememberGatewayId(PocketStore store, Endpoint ep, String id) {
        PocketHttpRouting.rememberGatewayId(store, ep, id);
    }

    public static String activeBase(PocketStore store) {
        return PocketHttpRouting.activeBase(store);
    }

    public static Endpoint activeEndpoint(PocketStore store) {
        return PocketHttpRouting.activeEndpoint(store);
    }

    public static Endpoint activeEndpoint(Context context, PocketStore store) {
        return PocketHttpRouting.activeEndpoint(context, store);
    }

    public static ArrayList<Endpoint> candidateEndpoints(PocketStore store) {
        return PocketHttpRouting.candidateEndpoints(store);
    }

    public static ArrayList<Endpoint> orderedCandidates(Context context, PocketStore store) {
        return PocketHttpRouting.orderedCandidates(context, store);
    }

    public static ArrayList<Endpoint> orderedCandidatesForRequest(Context context, PocketStore store) throws Exception {
        return PocketHttpRouting.orderedCandidatesForRequest(context, store);
    }

    public static String cleanUrl(String raw) {
        return PocketHttpRouting.cleanUrl(raw);
    }

    public static boolean probeAndPreferFasterEndpoint(Context context, PocketStore store) {
        return PocketHttpRouting.probeAndPreferFasterEndpoint(context, store);
    }

    static void maybeScheduleLanPromotion(Context context, PocketStore store) {
        PocketHttpRouting.maybeScheduleLanPromotion(context, store);
    }

    static boolean shouldSwitchStreamToFasterRoute(PocketStore store, Endpoint current) {
        return PocketHttpRouting.shouldSwitchStreamToFasterRoute(store, current);
    }

    static boolean probeAndPreferFasterEndpoint(
            Object lock,
            BiFunction<String, String, String> read,
            BiConsumer<String, String> write,
            LanHealthProbe probe
    ) {
        return PocketHttpRouting.probeAndPreferFasterEndpoint(lock, read, write, probe);
    }

    static void rememberSuccessfulRoute(PocketStore store, Endpoint first, Endpoint used) {
        PocketHttpRouting.rememberSuccessfulRoute(store, first, used);
    }

    static void clearPreferredLan(PocketStore store) {
        PocketHttpRouting.clearPreferredLan(store);
    }

    public static ConnectionProbe probeHealth(Context context, PocketStore store) {
        return PocketHttpRouting.probeHealth(context, store);
    }

    // ---- Credentials, mTLS & Transport Security ----

    static String resolveAppKey(String runtimeOverride, String buildDefault) {
        return PocketHttpTls.resolveAppKey(runtimeOverride, buildDefault);
    }

    public static String activeAppKey(PocketStore store) {
        return PocketHttpTls.activeAppKey(store);
    }

    public static synchronized void invalidateMtlsCache() {
        PocketHttpTls.invalidateMtlsCache();
    }

    public static boolean hasImportedMtlsCert(Context context) {
        return PocketHttpTls.hasImportedMtlsCert(context);
    }

    public static boolean hasBuiltInMtlsCert(Context context) {
        return PocketHttpTls.hasBuiltInMtlsCert(context);
    }

    public static void importMtlsCert(Context context, PocketStore store, byte[] p12Bytes, String password) throws Exception {
        PocketHttpTls.importMtlsCert(context, store, p12Bytes, password);
    }

    public static void clearImportedMtlsCert(Context context, PocketStore store) {
        PocketHttpTls.clearImportedMtlsCert(context, store);
    }

    public static synchronized SSLSocketFactory mtlsSocketFactory(Context context) throws Exception {
        try (PocketStore store = new PocketStore(context)) {
            return mtlsSocketFactory(context, store);
        }
    }

    public static synchronized SSLSocketFactory mtlsSocketFactory(Context context, PocketStore store) throws Exception {
        return PocketHttpTls.mtlsSocketFactory(context, store);
    }

    public static boolean isEndpointTransportPermitted(String channel, String url) {
        return PocketHttpTls.isEndpointTransportPermitted(channel, url);
    }

    public static boolean isCleartextEndpointPermitted(String url) {
        return PocketHttpTls.isCleartextEndpointPermitted(url);
    }

    public static void validateEndpointTransportSecurity(String url) throws IOException {
        PocketHttpTls.validateEndpointTransportSecurity(url);
    }

    public static void validateEndpointTransportSecurity(String channel, String url) throws IOException {
        PocketHttpTls.validateEndpointTransportSecurity(channel, url);
    }

    // ---- Connection Open & HTTP Exchange ----

    public static HttpURLConnection open(Context context, PocketStore store, Endpoint ep, String path, String method, int connectMs, int readMs) throws Exception {
        return PocketHttpExchange.open(context, store, ep, path, method, connectMs, readMs);
    }

    public static HttpURLConnection open(Context context, PocketStore store, Endpoint ep, String path, String method,
                                         int connectMs, int readMs, Map<String, String> headers) throws Exception {
        return PocketHttpExchange.open(context, store, ep, path, method, connectMs, readMs, headers);
    }

    static boolean probeMobile(Endpoint ep, String entry, String id, ProbeConnection wire, Consumer<String> verified) throws Exception {
        return PocketHttpExchange.probeMobile(ep, entry, id, wire, verified);
    }

    public static JSONObject request(Context context, PocketStore store, String method, String path, JSONObject body) throws Exception {
        return PocketHttpExchange.request(context, store, method, path, body);
    }

    /** Runs one authorized POST across candidate routes until a route may have sent it. */
    public static JSONObject requestGuardedPost(Context context, PocketStore store, String path, JSONObject body,
                                                BooleanSupplier canWrite) throws Exception {
        return PocketHttpExchange.requestInternal(context, store, "POST", path, body, null, null, canWrite);
    }

    /** Uses the endpoint whose turn snapshot was verified and keeps its live authorization until the body write. */
    static JSONObject requestGuardedPostOnce(Context context, PocketStore store, Endpoint ep, String path, JSONObject body,
                                             BooleanSupplier canWrite) throws Exception {
        return PocketHttpExchange.requestGuardedPostOnce(context, store, ep, path, body, canWrite);
    }

    public static JSONObject requestConditional(Context context, PocketStore store, String path, String ifNoneMatch) throws Exception {
        return PocketHttpExchange.requestConditional(context, store, path, ifNoneMatch);
    }

    public static ConditionalResult requestWithEtag(Context context, PocketStore store, String path, String ifNoneMatch) throws Exception {
        return PocketHttpExchange.requestWithEtag(context, store, path, ifNoneMatch);
    }

    public static ConditionalBytesResult requestBytesWithEtag(
            Context context, PocketStore store, String path, String ifNoneMatch, int maxBytes
    ) throws Exception {
        return PocketHttpExchange.requestBytesWithEtag(context, store, path, ifNoneMatch, maxBytes);
    }

    public static JSONObject requestOnce(Context context, PocketStore store, Endpoint ep, String path, String method, JSONObject body) throws Exception {
        return PocketHttpExchange.requestOnce(context, store, ep, path, method, body);
    }

    static JSONObject postPendingAnswer(Context context, PocketStore store, Endpoint ep, String path, String envelope) throws Exception {
        return PocketHttpExchange.postPendingAnswer(context, store, ep, path, envelope);
    }

    public static JSONObject getOperationReceipt(Context context, PocketStore store, String operationId) throws Exception {
        return PocketHttpExchange.getOperationReceipt(context, store, operationId);
    }

    // ---- JSON Decoding, Error Classification, Diagnostics & Crypto ----

    public static boolean wasDefinitelyRejected(ApiError error) {
        return PocketHttpJsonAndCrypto.wasDefinitelyRejected(error);
    }

    static String diagnosticAction(String path) {
        return PocketHttpJsonAndCrypto.diagnosticAction(path);
    }

    static String diagnosticFailure(Exception error) {
        return PocketHttpJsonAndCrypto.diagnosticFailure(error);
    }

    public static String sha256File(File file) throws Exception {
        return PocketHttpJsonAndCrypto.sha256File(file);
    }

    public static JSONObject readJsonResponse(HttpURLConnection conn) throws Exception {
        return PocketHttpJsonAndCrypto.readJsonResponse(conn);
    }

    static JSONObject readJsonResponse(HttpURLConnection conn, String channel) throws Exception {
        return PocketHttpJsonAndCrypto.readJsonResponse(conn, channel);
    }
}
