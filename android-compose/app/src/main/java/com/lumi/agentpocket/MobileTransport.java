package com.lumi.agentpocket;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.net.URI;
import java.net.HttpURLConnection;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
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

/** Mobile wire selection is scoped to the paired host and the actual HTTP origin. */
final class MobileTransport {
    static final String PROBE = "/m/v1/json/_transport/capabilities";
    private static final long TTL = TimeUnit.SECONDS.toNanos(600);
    private final Map<List<String>, Lease> leases = new HashMap<>();

    private static final class Lease {
        final FutureTask<Boolean> probe;
        final long started = System.nanoTime();
        Lease(Callable<Boolean> action) { probe = new FutureTask<>(action); }
    }

    boolean available(List<String> scope, Callable<Boolean> probe) throws Exception {
        Lease flight;
        synchronized (leases) {
            long now = System.nanoTime();
            Iterator<Lease> it = leases.values().iterator();
            while (it.hasNext()) {
                Lease prior = it.next();
                if (prior.probe.isDone() && now - prior.started >= TTL) it.remove();
            }
            flight = leases.get(scope);
            if (flight == null) {
                flight = new Lease(probe);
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

    void invalidate(String origin) {
        synchronized (leases) { leases.keySet().removeIf(scope -> origin.equals(scope.get(2))); }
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

    static String target(String method, String path) {
        if (!path.startsWith("/api/") || !Arrays.asList("GET","POST","PATCH","DELETE").contains(method)) return path;
        String resource = path.substring(5);
        int q = resource.indexOf('?');
        String base = q < 0 ? resource : resource.substring(0,q);
        // These callers use direct gateway extensions, local configuration or the pre-negotiation handshake.
        // Keeping their original target also preserves each ingress's existing admission checks.
        if (base.equals("health") || base.equals("metrics") || base.equals("agents/platforms") ||
                base.equals("diagnostics/client-logs") ||
                base.startsWith("relay/") || base.startsWith("runtime/") || base.equals("ext/fridge/v1/capabilities") ||
                base.equals("attachments") || base.matches("agents/sessions/[^/]+(?:/(?:outline|artifacts|turns/[^/]+/edit))?"))
            return path;
        if (base.startsWith("attachments/") && !base.equals("attachments/relay") &&
                !base.matches("attachments/att-[0-9]{8}-[a-f0-9-]{36}")) return path;
        String kind = "json";
        if ("GET".equals(method)) {
            if (base.endsWith("/stream")) kind = "stream";
            else if (base.startsWith("attachments/att-")) kind = "download/attachment";
            else if (base.startsWith("app/updates/") && (base.endsWith("/apk") || base.contains("/delta/"))) kind = "download/package";
            else if (base.startsWith("agents/sessions/")) {
                if (base.endsWith("/browser/frame")) kind = "download/artifact";
                else if (base.contains("/media/")) {
                    switch (base.substring(base.lastIndexOf('/') + 1)) {
                        case "poster": case "thumb": kind = "download/thumb"; break;
                        case "full": kind = "download/inline"; break;
                        case "clip": case "lossless": kind = "download/artifact"; break;
                    }
                }
            }
        }
        return "/m/v1/"+kind+"/"+resource;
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
                if ("_transport".equals(parts[4])) return "GET".equals(method) && PROBE.equals(target);
                break;
            case "download":
                if (parts.length < 6 || !Arrays.asList("thumb","inline","attachment","artifact","package").contains(parts[4])) return false;
                start = 5;
                // fall through
            case "stream":
                if (!"GET".equals(method)) return false;
                break;
            default: return false;
        }
        try {
            for (int i = start; i < parts.length; i++) {
                String raw = parts[i];
                if (!raw.matches("[A-Za-z0-9._~!$&'()*+,;=:@%\\-]+") || raw.equals(".") || raw.equals("..")
                        || raw.toLowerCase(Locale.ROOT).contains("%2e") || decoded(raw).matches("(?s).*[/%\\\\?#].*")) return false;
            }
            if (q >= 0) {
                String query = target.substring(q+1);
                if (!query.matches("[A-Za-z0-9._~!$&'()*+,;=:@%/?\\-]*")) return false;
                decoded(query);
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
            case "attachment": max=20971520; accepted=mime.matches("[a-z0-9.+-]+/[a-z0-9.+-]+"); break;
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
