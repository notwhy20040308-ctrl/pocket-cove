package com.lumi.agentpocket;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.net.URI;
import java.net.HttpURLConnection;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Mobile wire selection is scoped to the paired host and the actual HTTP origin. */
final class MobileTransport<T> {
    private static final long DEFAULT_TTL_NANOS = TimeUnit.SECONDS.toNanos(600);
    private static final int IDENTITY_SCOPE_LEN = 5; // [hostId, entry, origin, expectedId, keyHash]
    private final long ttlNanos;
    private final Map<List<String>, Lease<T>> leases = new HashMap<>();

    MobileTransport() {
        this(DEFAULT_TTL_NANOS);
    }

    MobileTransport(long ttlNanos) {
        this.ttlNanos = ttlNanos;
    }

    private static final class Lease<T> {
        final FutureTask<T> probe;
        final long started = System.nanoTime();
        volatile boolean verified;

        Lease(Callable<T> action) {
            probe = new FutureTask<>(() -> {
                T result = action.call();
                if (result != null) verified = true;
                return result;
            });
        }
    }

    private static boolean hasVerifiedIdentity(List<String> scope) {
        if (scope == null || scope.size() < IDENTITY_SCOPE_LEN) return false;
        String expectedId = scope.get(3);
        return expectedId != null && !expectedId.isEmpty();
    }

    private static boolean sameVerifiedIdentity(List<String> a, List<String> b) {
        if (!hasVerifiedIdentity(a) || !hasVerifiedIdentity(b)) return false;
        for (int i = 0; i < IDENTITY_SCOPE_LEN; i++) {
            if (!java.util.Objects.equals(a.get(i), b.get(i))) return false;
        }
        return true;
    }

    private Lease<T> findVerifiedReusableLease(List<String> scope, long now) {
        if (!hasVerifiedIdentity(scope)) return null;
        Lease<T> best = null;
        for (Map.Entry<List<String>, Lease<T>> entry : leases.entrySet()) {
            Lease<T> prior = entry.getValue();
            if (!prior.verified || !prior.probe.isDone() || now - prior.started >= ttlNanos) continue;
            if (!sameVerifiedIdentity(entry.getKey(), scope)) continue;
            if (best == null || prior.started > best.started) best = prior;
        }
        return best;
    }

    T available(List<String> scope, Callable<T> probe) throws Exception {
        Lease<T> flight;
        synchronized (leases) {
            long now = System.nanoTime();
            Iterator<Lease<T>> it = leases.values().iterator();
            while (it.hasNext()) {
                Lease<T> prior = it.next();
                if (prior.probe.isDone() && now - prior.started >= ttlNanos) it.remove();
            }
            flight = leases.get(scope);
            if (flight == null) {
                flight = findVerifiedReusableLease(scope, now);
                if (flight != null) {
                    Lease<T> reused = flight;
                    leases.entrySet().removeIf(entry -> entry.getValue() == reused && !scope.equals(entry.getKey()));
                    leases.put(scope, reused);
                }
            }
            if (flight == null) {
                flight = new Lease<>(probe);
                leases.put(scope, flight);
            }
        }
        flight.probe.run();
        try { return flight.probe.get(); }
        catch (ExecutionException error) {
            synchronized (leases) { leases.remove(scope, flight); }
            Throwable cause = error.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw new IOException("Capability probe failed", cause);
        }
    }

    void rememberVerified(List<String> scope, T value) {
        if (value == null || !hasVerifiedIdentity(scope)) return;
        Lease<T> lease = new Lease<>(() -> value);
        lease.probe.run();
        synchronized (leases) {
            long now = System.nanoTime();
            Lease<T> existing = leases.get(scope);
            if (existing == null || (existing.probe.isDone() && now - existing.started >= ttlNanos)) {
                leases.put(scope, lease);
            }
        }
    }

    void invalidate(String origin) {
        if (origin == null || origin.isEmpty()) return;
        synchronized (leases) {
            leases.keySet().removeIf(scope -> scope != null && scope.size() > 2 && origin.equals(scope.get(2)));
        }
    }

    static String origin(String value) {
        try {
            URI uri = URI.create(value);
            String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
            if (!("http".equals(scheme) || "https".equals(scheme)) || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null || uri.getHost() == null
                    || !(uri.getRawPath().isEmpty() || "/".equals(uri.getRawPath()))) return "";
            int port = uri.getPort();
            boolean standard = port == -1 || port == ("http".equals(scheme) ? 80 : 443);
            return scheme + "://" + uri.getHost().toLowerCase(Locale.ROOT) + (standard ? "" : ":" + port);
        } catch (RuntimeException error) { return ""; }
    }

    static boolean hasIdentityMismatch(String expectedId, String gatewayHeader, JSONObject body) {
        if (expectedId == null || expectedId.isEmpty()) return true;
        String headerId = gatewayHeader == null ? "" : gatewayHeader.trim();
        String bodyId = body == null ? "" : body.optString("gatewayId", "").trim();
        if (!headerId.isEmpty() && !expectedId.equals(headerId)) return true;
        if (!bodyId.isEmpty() && !expectedId.equals(bodyId)) return true;
        return false;
    }

    static boolean matchesGatewayIdentity(String expectedId, String gatewayHeader, JSONObject body) {
        if (expectedId == null || expectedId.isEmpty() || hasIdentityMismatch(expectedId, gatewayHeader, body)) {
            return false;
        }
        String headerId = gatewayHeader == null ? "" : gatewayHeader.trim();
        String bodyId = body == null ? "" : body.optString("gatewayId", "").trim();
        return expectedId.equals(headerId) || expectedId.equals(bodyId);
    }

    static boolean accepts(String entry, String expectedId, String versionHeader, String gatewayHeader, JSONObject body) {
        if (expectedId.isEmpty() || !expectedId.equals(gatewayHeader) || !"m-v1".equals(versionHeader)
                || !expectedId.equals(body.optString("gatewayId")) || !entry.equals(body.optString("entry"))
                || !"m-v1".equals(body.optString("version"))) return false;
        List<String> chain;
        switch (entry) {
            case "relay": chain = Arrays.asList("gateway","relay_connector","relay_edge"); break;
            case "tailscale": chain = Arrays.asList("gateway","tailscale_edge"); break;
            case "lan": chain = Collections.singletonList("gateway"); break;
            default: return false;
        }
        JSONArray hops = body.optJSONArray("hops");
        if (hops == null || hops.length() != chain.size()) return false;
        for (int i = 0; i < chain.size(); i++) if (!chain.get(i).equals(hops.opt(i))) return false;
        return true;
    }

    private static final List<String> PROFILES = Arrays.asList("thumb", "inline", "attachment", "artifact", "package");

    static boolean isApiTarget(String method, String path) {
        return path.startsWith("/api/") && Arrays.asList("GET", "POST", "PATCH", "DELETE").contains(method);
    }

    private static final class Route {
        final String method;
        final Pattern pattern;
        final String kind;

        Route(String method, Pattern pattern, String kind) {
            this.method = method;
            this.pattern = pattern;
            this.kind = kind;
        }
    }

    static final class Routing {
        private final List<Route> routes;

        Routing(JSONArray definitions) throws Exception {
            routes = new ArrayList<>(definitions.length());
            for (int i = 0; i < definitions.length(); i++) {
                JSONObject rule = definitions.getJSONObject(i);
                String kind = rule.getString("kind");
                if (!"api".equals(kind) && !"stream".equals(kind) &&
                        !(kind.startsWith("download/") && PROFILES.contains(kind.substring(9)))) {
                    throw new IOException("Invalid mobile transfer class");
                }
                routes.add(new Route(rule.optString("method"), Pattern.compile(rule.getString("pattern")), kind));
            }
        }

        String target(String method, String path) {
            if (!isApiTarget(method, path)) return path;
            for (Route route : routes) {
                if ((route.method.isEmpty() || route.method.equals(method)) && route.pattern.matcher(path).find()) {
                    if ("api".equals(route.kind)) return path;
                    return "/m/v1/" + route.kind + "/" + path.substring(5);
                }
            }
            return "/m/v1/json/" + path.substring(5);
        }
    }

    static boolean validTarget(String method, String target) {
        if (target.length() > 3000 || !target.startsWith("/m/v1/")) return false;
        int q = target.indexOf('?');
        String path = q < 0 ? target : target.substring(0,q);
        String[] parts = path.split("/",-1);
        if (parts.length < 5) return false;
        int start = 4;
        switch (parts[3]) {
            case "json":
                if (!Arrays.asList("GET","POST","PATCH","DELETE").contains(method)) return false;
                if ("_transport".equals(parts[4])) return "GET".equals(method) && MobileWireRoutes.TRANSPORT_CAPABILITIES.equals(target);
                break;
            case "download":
                if (parts.length < 6 || !PROFILES.contains(parts[4])) return false;
                start = 5;
                // fall through
            case "stream":
                if (!"GET".equals(method)) return false;
                break;
            default: return false;
        }
        try {
            if (!validPathSegments(parts, start)) return false;
            if (q >= 0) {
                String query = target.substring(q+1);
                if (!query.matches("[A-Za-z0-9._~!$&'()*+,;=:@%/?\\-]*")) return false;
                decoded(query);
            }
            return true;
        } catch (Exception malformed) { return false; }
    }

    static boolean validPathSegments(String[] parts, int start) {
        try {
            for (int i = start; i < parts.length; i++) {
                String raw = parts[i];
                if (!raw.matches("[A-Za-z0-9._~!$&'()*+,;=:@%\\-]+") || raw.equals(".") || raw.equals("..")
                        || raw.toLowerCase(Locale.ROOT).contains("%2e") || decoded(raw).matches("(?s).*[/%\\\\?#].*")) return false;
            }
            return true;
        } catch (Exception malformed) { return false; }
    }

    static String decoded(String raw) throws Exception {
        ByteBuffer bytes = ByteBuffer.allocate(raw.length());
        for (int i=0; i<raw.length(); i++) {
            char c=raw.charAt(i);
            if (c!='%') bytes.put((byte)c);
            else {
                if (i+2>=raw.length()) throw new IOException("Incomplete URL escape");
                int hi=Character.digit(raw.charAt(++i),16), lo=Character.digit(raw.charAt(++i),16);
                if (hi<0 || lo<0) throw new IOException("Invalid URL escape");
                bytes.put((byte)((hi<<4)|lo));
            }
        }
        bytes.flip();
        String value=StandardCharsets.UTF_8.newDecoder().decode(bytes).toString();
        for (int i=0;i<value.length();i++) if (Character.isISOControl(value.charAt(i))) throw new IOException("Invalid URL control");
        return value;
    }

    static Map<String,String> etag(String tag) {
        if (tag == null || tag.isEmpty()) return Collections.emptyMap();
        String quoted = tag.startsWith("\"") || tag.startsWith("W/\"") ? tag : "\""+tag+"\"";
        return Collections.singletonMap("If-None-Match",quoted);
    }

    static int responseCode(HttpURLConnection conn) throws IOException {
        return responseCode(conn, Collections.emptyMap());
    }

    private static boolean isMimeType(String mime, String prefix) {
        return mime.startsWith(prefix) && mime.matches("[a-z0-9.+-]+/[a-z0-9.+-]+");
    }

    static int responseCode(HttpURLConnection conn, Map<String,String> requestHeaders) throws IOException {
        int status = conn.getResponseCode();
        String path = conn.getURL().getPath();
        if (!path.startsWith("/m/v1/") || status < 200 || status >= 300) return status;
        if (status == 204 && path.startsWith("/m/v1/json/")) return status;
        String mime = String.valueOf(conn.getContentType()).split(";",2)[0].trim().toLowerCase(Locale.ROOT);
        if (path.startsWith("/m/v1/json/")) {
            if (status > 202 || !"application/json".equals(mime)) throw new IOException("Expected mobile JSON");
            return status;
        }
        String coding = conn.getContentEncoding();
        if (coding != null && !coding.equalsIgnoreCase("identity")) throw new IOException("Unexpected mobile encoding");
        if (path.startsWith("/m/v1/stream/")) {
            if (status != 200 || !"text/event-stream".equals(mime)) throw new java.net.ProtocolException("Expected mobile event stream");
            return status;
        }
        String profile=path.split("/",6)[4];
        long size=conn.getContentLengthLong(), max;
        boolean accepted;
        switch (profile) {
            case "thumb": max=65536; accepted=isMimeType(mime, "image/") && status==200; break;
            case "inline": max=4194304; accepted=isMimeType(mime, "image/"); break;
            case "attachment": max=DeviceAttachmentLimits.CHUNKED; accepted=mime.matches("[a-z0-9.+-]+/[a-z0-9.+-]+"); break;
            case "artifact": max=33554432; accepted=isMimeType(mime, "image/") || isMimeType(mime, "video/"); break;
            case "package": max=209715200; accepted=mime.equals(path.endsWith("/apk")?"application/vnd.android.package-archive":"application/octet-stream"); break;
            default: throw new IOException("Unknown mobile download profile");
        }
        if (!accepted || (status!=200 && status!=206) || size<=0 || size>max) throw new IOException("Invalid mobile download metadata");
        if (!profile.equals("attachment") && !String.valueOf(conn.getHeaderField("ETag")).matches("\"[a-f0-9]{64}\""))
            throw new IOException("Missing mobile download digest");
        if (status==206) {
            java.util.regex.Matcher m=java.util.regex.Pattern.compile("bytes ([0-9]{1,10})-([0-9]{1,10})/([0-9]{1,10})")
                    .matcher(String.valueOf(conn.getHeaderField("Content-Range")));
            if (!m.matches()) throw new IOException("Invalid mobile download range");
            long first=Long.parseLong(m.group(1)),last=Long.parseLong(m.group(2)),total=Long.parseLong(m.group(3));
            if (last<first || total<=last || total>max || size!=last-first+1) throw new IOException("Invalid mobile download length");
            java.util.regex.Matcher requested=java.util.regex.Pattern.compile("bytes=([0-9]{0,18})-([0-9]{0,18})")
                    .matcher(requestHeaders.getOrDefault("Range",""));
            if (!requested.matches() || (requested.group(1).isEmpty() && requested.group(2).isEmpty()))
                throw new IOException("Unexpected mobile partial response");
            long start=requested.group(1).isEmpty()?Math.max(0,total-Long.parseLong(requested.group(2))):Long.parseLong(requested.group(1));
            long end=requested.group(1).isEmpty() || requested.group(2).isEmpty()?total-1:Math.min(total-1,Long.parseLong(requested.group(2)));
            String ifRange=requestHeaders.get("If-Range");
            if (start!=first || end!=last || (ifRange!=null && !ifRange.equals(conn.getHeaderField("ETag"))))
                throw new IOException("Mobile range differs from request");
        }
        return status;
    }
}
