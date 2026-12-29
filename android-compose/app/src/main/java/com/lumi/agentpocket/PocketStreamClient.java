package com.lumi.agentpocket;

import android.content.Context;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Blocking SSE client with Last-Event-ID resume, route failover, active socket cancellation,
 * event-source reporting, and HTTP 410 / cursorExpired recovery.
 */
public final class PocketStreamClient {
    public static final int READ_TIMEOUT_MS = 35_000;
    public static final AtomicInteger sseReconnects = new AtomicInteger(0);

    public interface SseListener {
        void onEvent(String eventType, String id, JSONObject payload);
        void onCursorExpired(String latestEventId);
        void onStatus(String statusText);
        void onError(String message);

        default void onGatewayObserved(String gatewayId, PocketHttp.Endpoint endpoint) {}
        default void onActivity(long elapsedRealtimeMs, String channel) {}

        /**
         * Called whenever an SSE stream establishes an HTTP 200 connection.
         *
         * @param isReconnect true when this connection follows an earlier successful connection in the same stream loop.
         * @param eventSourceId server-declared event source id (e.g. X-Pocket-Event-Source), or empty string.
         * @param channel active transport channel ("lan", "direct_mtls", "relay").
         */
        default void onConnected(boolean isReconnect, String eventSourceId, String channel) {}

        /**
         * Called on HTTP 410 Gone or explicit SSE cursor reset.
         * Return true if the caller takes ownership of refreshing snapshot and re-subscribing
         * (terminating the current stream loop cleanly instead of immediately looping).
         */
        default boolean onHttpStatusReset(int httpStatus, String latestEventId, String eventSourceId) {
            onCursorExpired(latestEventId);
            return false;
        }
    }

    /**
     * Thread-safe, idempotent cancellation handle that interrupts the SSE thread immediately
     * and tears down the {@link HttpURLConnection} socket (first) and {@link BufferedReader}
     * (second) asynchronously on a daemon executor so {@link #close()}/{@link #cancel()} never
     * block the caller thread (e.g. Android Main Thread).
     */
    public static final class StreamHandle implements Closeable {
        private static final AtomicInteger CLOSE_THREAD_SEQ = new AtomicInteger(1);
        private static final ExecutorService CLOSE_EXECUTOR = Executors.newCachedThreadPool(runnable -> {
            Thread t = new Thread(runnable, "PocketStreamClose-" + CLOSE_THREAD_SEQ.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
        private static final Object PENDING_CLEANUP_LOCK = new Object();
        private static int pendingCleanups = 0;

        private final AtomicBoolean stopFlag;
        private final Object lock = new Object();
        private HttpURLConnection activeConn;
        private BufferedReader activeReader;
        private Thread activeThread;
        private volatile boolean closed;
        private volatile long lastActivityElapsedMs;

        public StreamHandle() {
            this(new AtomicBoolean(false));
        }

        public StreamHandle(AtomicBoolean stopFlag) {
            this.stopFlag = stopFlag != null ? stopFlag : new AtomicBoolean(false);
        }

        public AtomicBoolean stopFlag() {
            return stopFlag;
        }

        public boolean isClosed() {
            return closed || stopFlag.get();
        }

        public void markActivity(long elapsedRealtimeMs) {
            lastActivityElapsedMs = elapsedRealtimeMs;
        }

        public long lastActivityAgeMs(long nowElapsedRealtimeMs) {
            long last = lastActivityElapsedMs;
            if (last <= 0L) return Long.MAX_VALUE;
            return Math.max(0L, nowElapsedRealtimeMs - last);
        }

        void bindThread(Thread thread) {
            boolean interruptNow = false;
            synchronized (lock) {
                if (isClosed()) {
                    interruptNow = true;
                } else {
                    activeThread = thread;
                }
            }
            if (interruptNow && thread != null && thread != Thread.currentThread()) {
                thread.interrupt();
            }
        }

        void clearThread(Thread thread) {
            synchronized (lock) {
                if (activeThread == thread) {
                    activeThread = null;
                }
            }
        }

        void attachConnection(HttpURLConnection conn) {
            boolean disconnectImmediately = false;
            synchronized (lock) {
                if (isClosed()) {
                    disconnectImmediately = true;
                } else {
                    activeConn = conn;
                }
            }
            if (disconnectImmediately && conn != null) {
                submitAsyncCleanup(conn, null);
            }
        }

        void attachReader(BufferedReader reader) {
            boolean closeImmediately = false;
            synchronized (lock) {
                if (isClosed()) {
                    closeImmediately = true;
                } else {
                    activeReader = reader;
                }
            }
            if (closeImmediately && reader != null) {
                submitAsyncCleanup(null, reader);
            }
        }

        void detachConnection(HttpURLConnection conn, BufferedReader reader) {
            synchronized (lock) {
                if (activeReader == reader) {
                    activeReader = null;
                }
                if (activeConn == conn) {
                    activeConn = null;
                }
            }
        }

        public void cancel() {
            close();
        }

        @Override
        public void close() {
            HttpURLConnection connToClose;
            BufferedReader readerToClose;
            Thread threadToInterrupt;
            synchronized (lock) {
                if (closed && stopFlag.get() && activeConn == null && activeReader == null) {
                    return;
                }
                closed = true;
                stopFlag.set(true);
                connToClose = activeConn;
                readerToClose = activeReader;
                threadToInterrupt = activeThread;
                activeConn = null;
                activeReader = null;
                activeThread = null;
            }
            if (threadToInterrupt != null && threadToInterrupt != Thread.currentThread()) {
                threadToInterrupt.interrupt();
            }
            submitAsyncCleanup(connToClose, readerToClose);
        }

        static boolean awaitPendingCleanupsForTest(long timeoutMs) throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, timeoutMs));
            synchronized (PENDING_CLEANUP_LOCK) {
                while (pendingCleanups > 0) {
                    long remainingNanos = deadline - System.nanoTime();
                    if (remainingNanos <= 0L) {
                        return false;
                    }
                    long waitMs = remainingNanos / 1_000_000L;
                    int waitNanos = (int) (remainingNanos % 1_000_000L);
                    PENDING_CLEANUP_LOCK.wait(waitMs, waitNanos);
                }
                return true;
            }
        }

        private static void submitAsyncCleanup(HttpURLConnection connToClose, BufferedReader readerToClose) {
            if (connToClose == null && readerToClose == null) return;
            synchronized (PENDING_CLEANUP_LOCK) {
                pendingCleanups++;
            }
            try {
                CLOSE_EXECUTOR.execute(() -> {
                    try {
                        // Disconnect socket FIRST to tear down IO and unblock BufferedReader.readLine()
                        // before reader.close() acquires BufferedReader's internal lock.
                        safeDisconnect(connToClose);
                        safeClose(readerToClose);
                    } finally {
                        finishPendingCleanup();
                    }
                });
            } catch (Throwable rejected) {
                finishPendingCleanup();
            }
        }

        private static void finishPendingCleanup() {
            synchronized (PENDING_CLEANUP_LOCK) {
                pendingCleanups = Math.max(0, pendingCleanups - 1);
                if (pendingCleanups == 0) {
                    PENDING_CLEANUP_LOCK.notifyAll();
                }
            }
        }

        private static void safeClose(BufferedReader reader) {
            if (reader == null) return;
            try {
                reader.close();
            } catch (Throwable ignored) {
            }
        }

        private static void safeDisconnect(HttpURLConnection conn) {
            if (conn == null) return;
            try {
                conn.disconnect();
            } catch (Throwable ignored) {
            }
        }
    }

    static final int MAX_REPAIR_FROM_TOKENS = 8;

    static String extractEventSourceId(HttpURLConnection conn) {
        if (conn == null) return "";
        String[] headers = new String[] {
            "X-Pocket-Event-Source",
            "X-Event-Source-Id"
        };
        for (String h : headers) {
            String value = conn.getHeaderField(h);
            if (value != null && !value.trim().isEmpty()) {
                return value.trim();
            }
        }
        return PocketHttp.cleanGatewayId(conn.getHeaderField("X-Pocket-Gateway-Id"));
    }

    private static JSONObject tryReadErrorJson(HttpURLConnection conn) {
        if (conn == null) return null;
        try {
            InputStream err = conn.getErrorStream();
            if (err == null) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = err) {
                byte[] buf = new byte[2048];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                    if (out.size() >= 16 * 1024) break;
                }
            }
            String text = out.toString(StandardCharsets.UTF_8.name()).trim();
            return text.isEmpty() ? null : new JSONObject(text);
        } catch (Exception ignored) {
            return null;
        }
    }

    static String buildStreamPath(String encodedSessionId, String lastEventId, java.util.List<String> repairFromTokens) {
        StringBuilder path = new StringBuilder("/api/agents/sessions/")
                .append(encodedSessionId)
                .append("/stream");
        ArrayList<String> validRepair = new ArrayList<>();
        if (repairFromTokens != null && !repairFromTokens.isEmpty()) {
            for (String token : repairFromTokens) {
                if (validRepair.size() >= MAX_REPAIR_FROM_TOKENS) break;
                if (token == null) continue;
                String trimmed = token.trim();
                if (!trimmed.isEmpty() && trimmed.contains("~")) {
                    validRepair.add(trimmed);
                }
            }
        }
        boolean hasQuery = false;
        try {
            // When valid repairFrom tokens are attached, rely solely on Last-Event-ID header for the live cursor
            // so 8 sparse history tokens never duplicate after= and exceed the 3000-char relay target limit.
            if (validRepair.isEmpty() && lastEventId != null && !lastEventId.isEmpty()) {
                path.append("?after=").append(URLEncoder.encode(lastEventId, "UTF-8"));
                hasQuery = true;
            }
            for (String token : validRepair) {
                path.append(hasQuery ? '&' : '?')
                        .append("repairFrom=")
                        .append(URLEncoder.encode(token, "UTF-8"));
                hasQuery = true;
            }
        } catch (java.io.UnsupportedEncodingException ignored) {
        }
        return path.toString();
    }

    public static void streamSession(
            Context context,
            PocketStore store,
            String encodedSessionId,
            String initialEventId,
            AtomicBoolean stopFlag,
            SseListener listener
    ) {
        streamSession(context, store, encodedSessionId, initialEventId, java.util.Collections.emptyList(), new StreamHandle(stopFlag), listener);
    }

    public static void streamSession(
            Context context,
            PocketStore store,
            String encodedSessionId,
            String initialEventId,
            java.util.List<String> repairFromTokens,
            AtomicBoolean stopFlag,
            SseListener listener
    ) {
        streamSession(context, store, encodedSessionId, initialEventId, repairFromTokens, new StreamHandle(stopFlag), listener);
    }

    public static void streamSession(
            Context context,
            PocketStore store,
            String encodedSessionId,
            String initialEventId,
            java.util.List<String> repairFromTokens,
            StreamHandle handle,
            SseListener listener
    ) {
        stream(context, store, encodedSessionId, initialEventId, repairFromTokens, handle, listener, null, null);
    }

    public static void streamPending(Context context, PocketStore store, PocketHttp.Endpoint endpoint,
                                     String cursor, StreamHandle handle, SseListener listener) {
        stream(context, store, null, cursor, java.util.Collections.emptyList(), handle, listener,
                java.util.Objects.requireNonNull(endpoint), "/api/pending-interactions/stream");
    }

    public static void streamGroups(Context context, PocketStore store, StreamHandle handle, SseListener listener) {
        stream(context, store, null, "", java.util.Collections.emptyList(), handle, listener, null,
                "/api/agents/session-groups/stream");
    }

    private static String routeKey(PocketHttp.Endpoint endpoint) {
        return endpoint.channel + "|" + endpoint.baseUrl;
    }

    private static JSONObject tryParseFrame(String body) {
        try { return new JSONObject(body); }
        catch (org.json.JSONException invalidFrame) { return null; }
    }

    static boolean shouldPreemptTailscaleStreamOnVpnDrop(
            RouteKvStore store,
            PocketHttp.Endpoint pendingEndpoint,
            PocketHttp.Endpoint activeEp,
            LocalTopologyEvent event,
            LocalNetworkSnapshot snap
    ) {
        return pendingEndpoint == null
                && activeEp != null
                && activeEp.lanBinding == null
                && store != null
                && "auto".equals(store.get("net_mode", "auto"))
                && PocketHttpRouting.isTailscaleUrl(activeEp.baseUrl)
                && event == LocalTopologyEvent.DEFAULT_OR_VPN_CHANGED
                && snap != null
                && snap.getDefaultNetworkHandle() != 0L
                && !snap.getVpnActive();
    }

    private static void stream(Context context, PocketStore store, String encodedSessionId, String initialEventId,
                               java.util.List<String> repairFromTokens, StreamHandle handle, SseListener listener,
                               PocketHttp.Endpoint pendingEndpoint, String feedPath) {
        StreamHandle activeHandle = handle != null ? handle : new StreamHandle();
        Thread currentThread = Thread.currentThread();
        activeHandle.bindThread(currentThread);
        String lastEventId = initialEventId == null ? "" : initialEventId;
        java.util.List<String> activeRepairTokens = repairFromTokens == null
                ? java.util.Collections.emptyList()
                : new ArrayList<>(repairFromTokens);
        StreamRouteRecovery recovery = new StreamRouteRecovery();
        String routeError = "";
        boolean connectedOnce = false;
        String cursorGateway = "";
        PocketHttp.Endpoint cursorEndpoint = null;
        try {
            while (!activeHandle.isClosed()) {
                java.util.List<PocketHttp.Endpoint> routes;
                if (pendingEndpoint == null) {
                    try {
                        routes = PocketHttpRouting.orderedCandidatesForRequest(context, store);
                    } catch (Exception admissionErr) {
                        listener.onError(admissionErr.getMessage() != null ? admissionErr.getMessage() : "局域网校验失败");
                        return;
                    }
                } else {
                    if (pendingEndpoint.lanBinding != null && !pendingEndpoint.lanBinding.isStillValid(
                            LocalWifiTracker.snapshot(),
                            PocketHttpRouting.expectedGatewayId(store),
                            PocketHttpRouting.pairingVersion(store))) {
                        listener.onError("局域网连接绑定已变更，正在重新建立待办通道");
                        return;
                    }
                    routes = java.util.Collections.singletonList(pendingEndpoint);
                }
                if (routes.isEmpty()) {
                    listener.onError("尚未配置服务地址");
                    return;
                }
                PocketHttp.Endpoint ep = routes.stream().filter(e -> recovery.eligible(routeKey(e))).findFirst().orElse(null);
                if (ep == null) {
                    recovery.nextRound();
                    ep = routes.stream().filter(e -> !recovery.rejected(routeKey(e))).findFirst().orElse(null);
                    if (ep == null) {
                        listener.onError(routeError);
                        return;
                    }
                }
                String route = routeKey(ep);
                HttpURLConnection conn = null;
                BufferedReader reader = null;
                long started = android.os.SystemClock.elapsedRealtime();
                int httpStatus = 0;
                boolean promotedToFasterRoute = false;
                boolean sustained = false;
                long firstActivityMs = -1;
                final PocketHttp.Endpoint activeEp = ep;
                final java.util.concurrent.atomic.AtomicReference<HttpURLConnection> connRef =
                        new java.util.concurrent.atomic.AtomicReference<>(null);
                final java.util.concurrent.atomic.AtomicBoolean preemptedForFasterRoute =
                        new java.util.concurrent.atomic.AtomicBoolean(false);
                final LocalWifiTracker.TopologyListener topoWatcher = (event, snap) -> {
                    boolean lanBindingDrifted = activeEp.lanBinding != null && !activeEp.lanBinding.isStillValid(
                            snap,
                            PocketHttpRouting.expectedGatewayId(store),
                            PocketHttpRouting.pairingVersion(store));
                    boolean tailscaleVpnDropped = shouldPreemptTailscaleStreamOnVpnDrop(
                            store, pendingEndpoint, activeEp, event, snap);
                    if (lanBindingDrifted || tailscaleVpnDropped) {
                        if (tailscaleVpnDropped) preemptedForFasterRoute.set(true);
                        HttpURLConnection liveConn = connRef.get();
                        if (liveConn != null) {
                            try { liveConn.disconnect(); } catch (Throwable ignored) {}
                        }
                    }
                };
                final LanAdmissionController.PromotionListener promotionWatcher =
                        (pendingEndpoint == null && activeEp.lanBinding == null)
                                ? (hostId, binding, rttMs) -> {
                                    if (store != null
                                            && hostId.equals(store.hostId())
                                            && "auto".equals(store.get("net_mode", "auto"))) {
                                        preemptedForFasterRoute.set(true);
                                        HttpURLConnection liveConn = connRef.get();
                                        if (liveConn != null) {
                                            try { liveConn.disconnect(); } catch (Throwable ignored) {}
                                        }
                                    }
                                }
                                : null;
                LocalWifiTracker.addListener(topoWatcher);
                if (promotionWatcher != null) LanAdmissionController.addPromotionListener(promotionWatcher);
                try {
                    boolean changedOrigin = cursorEndpoint != null && !cursorEndpoint.baseUrl.equals(ep.baseUrl);
                    String targetVerifiedGw = ep.lanBinding != null
                            ? ep.lanBinding.expectedGatewayId
                            : PocketHttp.knownGatewayId(store, ep);
                    // Decide whether to attach Last-Event-ID BEFORE sending GET based on verified gateway identity.
                    boolean sameGateway = !cursorGateway.isEmpty() && cursorGateway.equals(targetVerifiedGw);
                    String requestCursor = changedOrigin && !sameGateway ? "" : lastEventId;
                    java.util.List<String> repairs = changedOrigin && !sameGateway
                            ? java.util.Collections.emptyList() : activeRepairTokens;
                    String path = feedPath != null ? feedPath : buildStreamPath(encodedSessionId, requestCursor, repairs);
                    java.util.Map<String,String> headers = requestCursor.isEmpty() ? java.util.Collections.emptyMap()
                            : java.util.Collections.singletonMap("Last-Event-ID", requestCursor);
                    conn = PocketHttp.open(context, store, ep, path, "GET", PocketHttp.connectTimeoutFor(ep, store), READ_TIMEOUT_MS, headers);
                    connRef.set(conn);
                    activeHandle.attachConnection(conn);
                    if (activeHandle.isClosed()) {
                        break;
                    }
                    conn.setRequestProperty("Accept", "text/event-stream");
                    conn.setRequestProperty("Cache-Control", "no-cache");
                    int code = MobileTransport.responseCode(conn);
                    httpStatus = code;
                    String eventSourceId = extractEventSourceId(conn);
                    String headerGatewayId = PocketHttp.cleanGatewayId(conn.getHeaderField("X-Pocket-Gateway-Id"));
                    String gatewayId = headerGatewayId;
                    if (code == 200 || code == 410) {
                        if (code == 410) PocketHttp.rememberSuccessfulRoute(store, routes.get(0), ep);
                        if (gatewayId.isEmpty()) gatewayId = PocketHttp.knownGatewayId(store, ep);
                        else PocketHttp.rememberGatewayId(store, ep, gatewayId);
                        cursorEndpoint = ep;
                        if (!lastEventId.isEmpty() && ((changedOrigin && requestCursor.isEmpty()) ||
                                (!cursorGateway.isEmpty() && !gatewayId.isEmpty() && !cursorGateway.equals(gatewayId)))) {
                            lastEventId = "";
                            activeRepairTokens.clear();
                            cursorGateway = gatewayId;
                            listener.onCursorExpired("");
                            continue;
                        }
                        cursorGateway = gatewayId;
                        listener.onGatewayObserved(gatewayId, ep);
                        if (activeHandle.isClosed()) break;
                    }
                    if (code == 410) {
                        PocketDiagnostics.record(context, "sse", "stream", ep.channel, "reset", -1, code, "CURSOR_EXPIRED");
                        JSONObject errBody = tryReadErrorJson(conn);
                        String resetLatestId = errBody != null ? errBody.optString("latestEventId", "").trim() : "";
                        String bodySource = errBody != null ? errBody.optString("eventSourceId", "").trim() : "";
                        String resolvedSource = !bodySource.isEmpty() ? bodySource : eventSourceId;
                        recovery.nextRound();
                        lastEventId = resetLatestId;
                        boolean handled = listener.onHttpStatusReset(410, resetLatestId, resolvedSource);
                        if (handled || activeHandle.isClosed()) {
                            return;
                        }
                        continue;
                    }
                    if (code != 200) {
                        if (code == 401 || code == 403 || code == 404) {
                            routeError = "流连接被拒绝 (HTTP " + code + ")";
                            if (pendingEndpoint != null) {
                                listener.onError(routeError);
                                return;
                            }
                            recovery.reject(route);
                            continue;
                        }
                        throw new IOException("流连接状态 " + code);
                    }
                    reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
                    activeHandle.attachReader(reader);
                    String line;
                    String evType = "message";
                    String evId = "";
                    StringBuilder dataBuf = new StringBuilder();
                    while (!activeHandle.isClosed() && (line = reader.readLine()) != null) {
                        JSONObject payload = line.isEmpty() && dataBuf.length() > 0 ? tryParseFrame(dataBuf.toString()) : null;
                        if (line.isEmpty() && dataBuf.length() > 0 && payload == null && pendingEndpoint != null) {
                            throw new IOException("Invalid event stream frame");
                        }
                        if (payload != null || line.startsWith(":")) {
                            long now = android.os.SystemClock.elapsedRealtime();
                            activeHandle.markActivity(now);
                            if (firstActivityMs < 0) {
                                firstActivityMs = now;
                                PocketHttp.rememberSuccessfulRoute(store, routes.get(0), ep);
                                if (!"lan".equals(PocketHttp.displayRouteKind(ep, store)) && pendingEndpoint == null) {
                                    PocketHttp.maybeScheduleLanPromotion(context, store);
                                }
                                if (connectedOnce) sseReconnects.incrementAndGet();
                                PocketDiagnostics.record(context, "sse", "stream", ep.channel, connectedOnce ? "resume" : "connected",
                                        now - started, code, "");
                                listener.onConnected(connectedOnce, eventSourceId, ep.channel);
                                if (activeHandle.isClosed()) break;
                                connectedOnce = true;
                                listener.onStatus("已实时连接");
                            } else if (now - firstActivityMs >= 15_000L) {
                                sustained = true;
                            }
                            listener.onActivity(now, ep.channel);
                        }
                        if (line.isEmpty()) {
                            if (payload != null) {
                                try {
                                    if (headerGatewayId.isEmpty() && "status".equals(evType)) {
                                        String statusId = PocketHttp.responseGatewayId(null, payload);
                                        if (!statusId.isEmpty() && !statusId.equals(gatewayId)) {
                                            gatewayId = statusId;
                                            PocketHttp.rememberGatewayId(store, ep, gatewayId);
                                            listener.onGatewayObserved(gatewayId, ep);
                                            if (activeHandle.isClosed()) break;
                                        }
                                    }
                                    if ("reset".equals(evType) || payload.optBoolean("cursorExpired", false)) {
                                        String latest = payload.optString("latestEventId", "");
                                        String payloadSource = payload.optString("eventSourceId", "").trim();
                                        String resolvedSource = !payloadSource.isEmpty() ? payloadSource : eventSourceId;
                                        lastEventId = latest;
                                        if (listener.onHttpStatusReset(200, latest, resolvedSource) || activeHandle.isClosed()) {
                                            return;
                                        }
                                    } else {
                                        listener.onEvent(evType, evId, payload);
                                        if (!evId.isEmpty()) lastEventId = evId;
                                        if (activeHandle.isClosed()) {
                                            break;
                                        }
                                    }
                                } catch (Exception invalidEvent) {
                                    if (pendingEndpoint != null) throw invalidEvent;
                                }
                            }
                            evType = "message";
                            evId = "";
                            dataBuf.setLength(0);
                            if (pendingEndpoint == null && PocketHttp.shouldSwitchStreamToFasterRoute(store, ep)) {
                                promotedToFasterRoute = true;
                                break;
                            }
                            if (pendingEndpoint != null && ep.lanBinding != null && !ep.lanBinding.isStillValid(
                                    LocalWifiTracker.snapshot(),
                                    PocketHttpRouting.expectedGatewayId(store),
                                    PocketHttpRouting.pairingVersion(store))) {
                                break;
                            }
                            continue;
                        }
                        if (line.startsWith(":")) {
                            if (pendingEndpoint == null) {
                                if (PocketHttp.shouldSwitchStreamToFasterRoute(store, ep)) {
                                    promotedToFasterRoute = true;
                                    break;
                                }
                                if (!"lan".equals(PocketHttp.displayRouteKind(ep, store))) {
                                    PocketHttp.maybeScheduleLanPromotion(context, store);
                                }
                            } else if (ep.lanBinding != null && !ep.lanBinding.isStillValid(
                                    LocalWifiTracker.snapshot(),
                                    PocketHttpRouting.expectedGatewayId(store),
                                    PocketHttpRouting.pairingVersion(store))) {
                                break;
                            }
                            continue;
                        }
                        if (line.startsWith("event:")) {
                            evType = line.substring(6).trim();
                        } else if (line.startsWith("id:")) {
                            evId = line.substring(3).trim();
                        } else if (line.startsWith("data:")) {
                            if (dataBuf.length() > 0) dataBuf.append('\n');
                            dataBuf.append(line.substring(5).trim());
                        }
                    }
                    if (!activeHandle.isClosed() && !preemptedForFasterRoute.get()) {
                        PocketDiagnostics.record(context, "sse", "stream", ep.channel, "disconnected",
                                android.os.SystemClock.elapsedRealtime() - started, httpStatus, "EOF");
                    }
                } catch (Exception e) {
                    boolean hardStreamReject = e instanceof java.net.ProtocolException
                            || (e instanceof PocketHttp.ApiError &&
                            java.util.Arrays.asList(400, 401, 403, 404).contains(((PocketHttp.ApiError) e).status));
                    if (!activeHandle.isClosed() && (hardStreamReject || !preemptedForFasterRoute.get())) {
                        PocketDiagnostics.record(context, "sse", "stream", ep.channel, "failure",
                                android.os.SystemClock.elapsedRealtime() - started, httpStatus, PocketHttp.diagnosticFailure(e));
                        if (hardStreamReject) {
                            preemptedForFasterRoute.set(false);
                            if (pendingEndpoint != null) {
                                listener.onError(e.getMessage());
                                return;
                            }
                            routeError = e.getMessage();
                            recovery.reject(route);
                            continue;
                        }
                    }
                } finally {
                    LocalWifiTracker.removeListener(topoWatcher);
                    if (promotionWatcher != null) LanAdmissionController.removePromotionListener(promotionWatcher);
                    connRef.set(null);
                    activeHandle.detachConnection(conn, reader);
                    if (conn != null) conn.disconnect();
                    if (reader != null) {
                        try {
                            reader.close();
                        } catch (Exception ignored) {
                        }
                    }
                }
                if (preemptedForFasterRoute.get()) {
                    promotedToFasterRoute = true;
                }
                // A global feed must re-verify its scoped snapshot before changing routes.
                if (activeHandle.isClosed() || pendingEndpoint != null) break;
                if (promotedToFasterRoute) {
                    recovery.healthy();
                    continue;
                }
                int sleepMs = recovery.retryDelay(route, sustained);
                if (!recovery.eligible(route)) listener.onStatus("实时更新重连中…");
                try {
                    Thread.sleep(sleepMs);
                } catch (InterruptedException ie) {
                    break;
                }
            }
        } finally {
            activeHandle.clearThread(currentThread);
            activeHandle.close();
        }
    }
}
