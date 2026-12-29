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
    private static final String HOST_GATEWAY_ID_KEY = "host_gateway_id";
    private static final String PAIRING_VERSION_KEY = "pairing_version";
    private static final long ROUTE_COOLDOWN_MS = 60_000L;
    private static final long LAN_ROUTE_COOLDOWN_MS = 15_000L;
    private static final long LAN_AUTO_PROBE_MIN_INTERVAL_MS = 20_000L;
    private static final long LAN_AUTO_PROBE_MAX_INTERVAL_MS = 90_000L;

    private static final ConcurrentHashMap<String, Long> ROUTE_COOLDOWN_UNTIL_MS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Long> LAN_AUTO_PROBE_NEXT_MS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Integer> LAN_AUTO_PROBE_FAILS = new ConcurrentHashMap<>();
    private static final Set<String> TAILSCALE_AUTO_PROBE_RUNNING = ConcurrentHashMap.newKeySet();
    private static final ExecutorService LAN_PROBE_EXECUTOR = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "PocketLanProbe");
        t.setDaemon(true);
        return t;
    });
    private static final Map<PocketStore, String> PREFERRED_LAN = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Pattern GATEWAY_UUID = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}",
            Pattern.CASE_INSENSITIVE);

    private PocketHttpRouting() {}

    static String defaultLanBase(RouteKvStore store) {
        return store != null && "default".equals(store.hostId()) ? BuildConfigLocal.LAN_BASE_URL : "";
    }

    static String defaultPublicBase(RouteKvStore store) {
        return store != null && "default".equals(store.hostId()) ? BuildConfigLocal.PUBLIC_BASE_URL : "";
    }

    static String expectedGatewayId(RouteKvStore store) {
        if (store == null) return "";
        String canonical = cleanGatewayId(store.get(HOST_GATEWAY_ID_KEY, ""));
        if (!canonical.isEmpty()) return canonical;
        // Bootstrap ONLY from verified non-private routes; never treat private LAN observations as authoritative.
        String pub = cleanUrl(store.get("public_base", defaultPublicBase(store)));
        if (!pub.isEmpty() && !isPrivateLanUrl(pub)) {
            String id = cleanGatewayId(knownGatewayId(store, new PocketHttp.Endpoint(pub, "direct_mtls")));
            if (!id.isEmpty()) return id;
        }
        String tail = cleanUrl(store.get("tailscale_base", ""));
        if (!tail.isEmpty() && !isPrivateLanUrl(tail)) {
            String id = cleanGatewayId(knownGatewayId(store, new PocketHttp.Endpoint(tail, "lan")));
            if (!id.isEmpty()) return id;
        }
        String relay = cleanUrl(store.get("relay_base", ""));
        if (!relay.isEmpty() && !isPrivateLanUrl(relay)) {
            String id = cleanGatewayId(knownGatewayId(store, new PocketHttp.Endpoint(relay, "relay")));
            if (!id.isEmpty()) return id;
        }
        return "";
    }

    static long pairingVersion(RouteKvStore store) {
        if (store == null) return 0L;
        String raw = store.get(PAIRING_VERSION_KEY, "0");
        try {
            return Long.parseLong(raw.trim());
        } catch (Exception ignored) {
            return 0L;
        }
    }

    static void syncCanonicalGatewayId(RouteKvStore store, String rawGatewayId, boolean bumpVersionIfChanged) {
        if (store == null) return;
        String clean = cleanGatewayId(rawGatewayId);
        if (clean.isEmpty()) return;
        synchronized (store.lock()) {
            String current = cleanGatewayId(store.get(HOST_GATEWAY_ID_KEY, ""));
            if (clean.equals(current)) {
                // Repeated observeSummary with identical gatewayId MUST NOT bump pairingVersion.
                return;
            }
            store.put(HOST_GATEWAY_ID_KEY, clean);
            if (bumpVersionIfChanged) {
                long next = pairingVersion(store) + 1L;
                store.put(PAIRING_VERSION_KEY, Long.toString(next));
            }
        }
    }

    static void bumpPairingVersion(RouteKvStore store) {
        if (store == null) return;
        synchronized (store.lock()) {
            long next = pairingVersion(store) + 1L;
            store.put(PAIRING_VERSION_KEY, Long.toString(next));
        }
    }

    /**
     * One-time idempotent migration for legacy installations where a Tailscale URL (.ts.net / 100.64/10 / fd7a::)
     * was saved into lan_base because ConnectionDialog previously lacked a dedicated Tailscale slot.
     * Moves the Tailscale URL into tailscale_base, restores the built-in private LAN IP on the default host,
     * preserves the verified gatewayId anchor, and upgrades net_mode from "lan" to "auto" when multiple routes exist.
     */
    static boolean migrateLegacyTailscaleInLanBase(RouteKvStore store) {
        return migrateLegacyTailscaleInLanBase(store, defaultLanBase(store), defaultPublicBase(store));
    }

    static boolean migrateLegacyTailscaleInLanBase(RouteKvStore store, String defaultLanBase, String defaultPublicBase) {
        if (store == null) return false;
        boolean migrated = false;
        synchronized (store.lock()) {
            if ("1".equals(store.get("legacy_ts_lan_migrated_v1", ""))) return false;
            String safeDefaultLan = cleanUrl(defaultLanBase);
            String safeDefaultPub = cleanUrl(defaultPublicBase);
            String lan = cleanUrl(store.get("lan_base", safeDefaultLan));
            if (lan.isEmpty() || !isTailscaleUrl(lan)) return false;

            String existingTail = cleanUrl(store.get("tailscale_base", ""));
            if (!existingTail.isEmpty() && !existingTail.equals(lan)) {
                // Do not silently drop a distinct secondary Tailscale URL.
                return false;
            }
            LinkedHashMap<String, String> batch = new LinkedHashMap<>();
            if (existingTail.isEmpty()) {
                batch.put("tailscale_base", lan);
            }
            // Preserve any verified gatewayId previously observed on the legacy Tailscale endpoint.
            if (cleanGatewayId(store.get(HOST_GATEWAY_ID_KEY, "")).isEmpty()) {
                String knownId = cleanGatewayId(knownGatewayId(store, new PocketHttp.Endpoint(lan, "lan")));
                if (!knownId.isEmpty()) {
                    batch.put(HOST_GATEWAY_ID_KEY, knownId);
                }
            }
            String restoredLan = (!safeDefaultLan.isEmpty() && isPrivateLanUrl(safeDefaultLan)) ? safeDefaultLan : "";
            batch.put("lan_base", restoredLan);

            String mode = store.get("net_mode", "auto");
            String effectivePub = cleanUrl(store.get("public_base", safeDefaultPub));
            String effectiveRelay = cleanUrl(store.get("relay_base", ""));
            if ("lan".equals(mode) && (!restoredLan.isEmpty() || !effectivePub.isEmpty() || !effectiveRelay.isEmpty())) {
                batch.put("net_mode", "auto");
            }
            batch.put("last_good_base", "");
            batch.put("last_good_channel", "");
            batch.put("legacy_ts_lan_migrated_v1", "1");
            long nextVer = pairingVersion(store) + 1L;
            batch.put(PAIRING_VERSION_KEY, Long.toString(nextVer));
            store.putAll(batch);
            migrated = true;
        }
        if (migrated) {
            if (store instanceof PocketStore) {
                clearPreferredLan((PocketStore) store);
            }
            LanAdmissionController.invalidateForManualRetry(store.hostId());
        }
        return migrated;
    }

    /**
     * Auto-mode fallback strictly AFTER an all-remote first round failed:
     * coalesces onto the already-scheduled single-flight private LAN admission (0ms wait if already
     * resolved on Home Wi-Fi, 0ms empty return if sticky-negative on Company Wi-Fi) and aborts if
     * pairingVersion or target expectedGatewayId changed mid-request.
     */
    static ArrayList<PocketHttp.Endpoint> awaitFallbackPrivateLanCandidates(
            Context context, RouteKvStore store, List<PocketHttp.Endpoint> alreadyTried,
            long startPairingVersion, String startExpectedId) throws Exception {
        ArrayList<PocketHttp.Endpoint> out = new ArrayList<>();
        if (store == null || !"auto".equals(store.get("net_mode", "auto"))) return out;
        if (alreadyTried == null || alreadyTried.isEmpty()) return out;
        HashSet<String> tried = new HashSet<>();
        for (PocketHttp.Endpoint ep : alreadyTried) {
            if (ep == null || ep.baseUrl == null) continue;
            String cleanBase = cleanUrl(ep.baseUrl);
            if (isPrivateLanUrl(cleanBase)) {
                // First round already included a private LAN candidate; do not re-enter fallback.
                return out;
            }
            tried.add(cleanBase);
        }
        if (tried.isEmpty()) return out;
        String safeStartId = startExpectedId == null ? "" : startExpectedId;
        if (pairingVersion(store) != startPairingVersion || !safeStartId.equals(expectedGatewayId(store))) {
            return out;
        }
        ArrayList<PocketHttp.Endpoint> raw = candidateEndpoints(store);
        for (PocketHttp.Endpoint ep : raw) {
            String cleanBase = cleanUrl(ep.baseUrl);
            if (!isPrivateLanUrl(cleanBase) || tried.contains(cleanBase)) continue;
            LanAdmissionOutcome outcome = LanAdmissionController.awaitAdmission(context, store, cleanBase);
            if (pairingVersion(store) != startPairingVersion || !safeStartId.equals(expectedGatewayId(store))) {
                return new ArrayList<>();
            }
            if (outcome.isPositive() && outcome.getBinding() != null) {
                promoteAdmittedLanIfAuto(store, cleanBase, outcome.getBinding(), outcome.getRttMs());
                out.add(ep.withLanBinding(outcome.getBinding()));
            } else if (outcome.getHardError() != null) {
                throw outcome.getHardError();
            }
        }
        return out;
    }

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
            int zoneIdx = lower.indexOf('%');
            if (zoneIdx >= 0) lower = lower.substring(0, zoneIdx);
            if (lower.endsWith(".")) lower = lower.substring(0, lower.length() - 1);
            if (lower.isEmpty() || "localhost".equals(lower) || "::1".equals(lower)) return false;
            if (lower.endsWith(".local")) return true;
            int[] octets = PocketHttpTls.parseStrictIpv4Octets(lower);
            if (octets != null) {
                if (octets[0] == 127) return false;
                return octets[0] == 10
                        || (octets[0] == 192 && octets[1] == 168)
                        || (octets[0] == 172 && octets[1] >= 16 && octets[1] <= 31)
                        || (octets[0] == 169 && octets[1] == 254);
            }
            if (lower.contains(":")) {
                byte[] v6 = LocalNetworkSnapshot.parseStrictIpv6Bytes(lower);
                if (v6 == null || v6.length != 16) return false;
                int b0 = v6[0] & 0xFF;
                int b1 = v6[1] & 0xFF;
                // IPv6 ULA fc00::/7 or link-local fe80::/10 (Tailscale fd7a:115c:a1e0:: already excluded above).
                return (b0 & 0xFE) == 0xFC || (b0 == 0xFE && (b1 & 0xC0) == 0x80);
            }
            return false;
        } catch (Exception ignored) {
            return false;
        }
    }

    static boolean isLocalLanTransportAvailable(Context context) {
        LocalWifiTracker.ensureRegistered(context);
        if (LocalWifiTracker.isRegistered()) {
            return LocalWifiTracker.snapshot().hasUsableLocalNetwork();
        }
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
        ArrayList<PocketHttp.Endpoint> reachable = new ArrayList<>(candidates.size());
        ArrayList<PocketHttp.Endpoint> privateLan = new ArrayList<>();
        for (PocketHttp.Endpoint ep : candidates) {
            if (isPrivateLanUrl(ep.baseUrl)) {
                privateLan.add(ep);
            } else {
                reachable.add(ep);
            }
        }
        if (reachable.isEmpty() || privateLan.isEmpty()) return candidates;
        reachable.addAll(privateLan);
        return reachable;
    }

    /**
     * Non-blocking route ordering for UI/status queries: admits private LAN ONLY when already
     * verified for the current physical network generation; never blocks caller threads.
     */
    static ArrayList<PocketHttp.Endpoint> orderedCandidates(Context context, RouteKvStore store) {
        try {
            return orderedCandidatesInternal(context, store, false);
        } catch (Exception ignored) {
            return new ArrayList<>();
        }
    }

    /**
     * Request-path route ordering enforcing the v0.3 admission gate:
     * - auto + admitted private LAN -> private LAN first (with immutable LanPathBinding) + remote fallbacks.
     * - auto + unadmitted private LAN + remote routes -> 0ms remote-first + single-flight background LAN admission.
     * - auto (pure private LAN) or manual "lan" -> awaits shared single-flight admission; propagates Step 2 hard errors.
     */
    static ArrayList<PocketHttp.Endpoint> orderedCandidatesForRequest(Context context, RouteKvStore store) throws Exception {
        return orderedCandidatesInternal(context, store, true);
    }

    private static ArrayList<PocketHttp.Endpoint> orderedCandidatesInternal(
            Context context, RouteKvStore store, boolean allowBlockingPrivateLan) throws Exception {
        LocalWifiTracker.ensureRegistered(context);
        ArrayList<PocketHttp.Endpoint> raw = candidateEndpoints(store);
        if (raw.isEmpty() || store == null) return raw;
        String mode = store.get("net_mode", "auto");
        if ("public".equals(mode) || "relay".equals(mode)) return raw;

        ArrayList<PocketHttp.Endpoint> privateCandidates = new ArrayList<>();
        ArrayList<PocketHttp.Endpoint> nonPrivateCandidates = new ArrayList<>();
        for (PocketHttp.Endpoint ep : raw) {
            // Classify strictly by actual host address, never trusting field name (e.g. ts=http://192.168.50.6:8899).
            if (isPrivateLanUrl(ep.baseUrl)) {
                privateCandidates.add(ep);
            } else {
                nonPrivateCandidates.add(ep);
            }
        }
        if (privateCandidates.isEmpty()) return nonPrivateCandidates;

        ArrayList<PocketHttp.Endpoint> admittedPrivate = new ArrayList<>();
        ArrayList<PocketHttp.Endpoint> unadmittedPrivate = new ArrayList<>();
        for (PocketHttp.Endpoint ep : privateCandidates) {
            LanPathBinding binding = LanAdmissionController.peekAdmittedBinding(context, store, ep.baseUrl);
            if (binding != null) {
                admittedPrivate.add(ep.withLanBinding(binding));
            } else {
                unadmittedPrivate.add(ep);
            }
        }

        if ("lan".equals(mode)) {
            if (admittedPrivate.isEmpty() && allowBlockingPrivateLan) {
                for (PocketHttp.Endpoint ep : unadmittedPrivate) {
                    LanAdmissionOutcome outcome = LanAdmissionController.awaitAdmission(context, store, ep.baseUrl);
                    if (outcome.isPositive() && outcome.getBinding() != null) {
                        admittedPrivate.add(ep.withLanBinding(outcome.getBinding()));
                        break;
                    }
                    if (outcome.getHardError() != null) {
                        throw outcome.getHardError();
                    }
                }
            }
            ArrayList<PocketHttp.Endpoint> out = new ArrayList<>(admittedPrivate.size() + nonPrivateCandidates.size());
            out.addAll(admittedPrivate);
            out.addAll(nonPrivateCandidates);
            return out;
        }

        // Auto mode:
        if (!admittedPrivate.isEmpty()) {
            ArrayList<PocketHttp.Endpoint> healthy = new ArrayList<>(admittedPrivate.size() + nonPrivateCandidates.size());
            ArrayList<PocketHttp.Endpoint> cooled = new ArrayList<>();
            for (PocketHttp.Endpoint ep : admittedPrivate) {
                if (isRouteCoolingDown(store, ep)) cooled.add(ep); else healthy.add(ep);
            }
            for (PocketHttp.Endpoint ep : nonPrivateCandidates) {
                if (isRouteCoolingDown(store, ep)) cooled.add(ep); else healthy.add(ep);
            }
            healthy.addAll(cooled);
            return healthy;
        }

        // Auto mode, private LAN not yet admitted:
        if (!nonPrivateCandidates.isEmpty()) {
            LocalNetworkSnapshot snap = LocalWifiTracker.snapshot();
            boolean localNetKnown = LocalWifiTracker.isRegistered() && snap.hasUsableLocalNetwork();
            boolean noVpnOnDefault = localNetKnown && snap.getDefaultNetworkHandle() != 0L && !snap.getVpnActive();
            boolean firstRemoteIsTailscale = isTailscaleUrl(nonPrivateCandidates.get(0).baseUrl);
            if (allowBlockingPrivateLan && localNetKnown && firstRemoteIsTailscale) {
                if (noVpnOnDefault) {
                    // Android Tailscale requires TRANSPORT_VPN; probe private LAN candidates in parallel before awaiting.
                    ArrayList<PocketHttp.Endpoint> pendingPrivate = new ArrayList<>();
                    for (PocketHttp.Endpoint ep : unadmittedPrivate) {
                        if (LanAdmissionController.peekOutcome(context, store, ep.baseUrl) == null) {
                            pendingPrivate.add(ep);
                            LanAdmissionController.scheduleBackgroundAdmission(context, store, ep.baseUrl);
                        }
                    }
                    for (PocketHttp.Endpoint ep : pendingPrivate) {
                        LanAdmissionOutcome outcome = LanAdmissionController.awaitAdmission(context, store, ep.baseUrl);
                        if (outcome.isPositive() && outcome.getBinding() != null) {
                            promoteAdmittedLanIfAuto(store, ep.baseUrl, outcome.getBinding(), outcome.getRttMs());
                            admittedPrivate.add(ep.withLanBinding(outcome.getBinding()));
                            break;
                        }
                        if (outcome.getHardError() != null) {
                            throw outcome.getHardError();
                        }
                    }
                } else {
                    // Home Wi-Fi with another VPN (e.g. Clash) active: probe matching-subnet LANs concurrently
                    // under a single shared SAME_SUBNET_HEAD_START_MS total wall-clock budget (~25ms at home, <=350ms total).
                    ArrayList<PocketHttp.Endpoint> sameSubnetPending = new ArrayList<>();
                    for (PocketHttp.Endpoint ep : unadmittedPrivate) {
                        if (LanAdmissionController.peekOutcome(context, store, ep.baseUrl) == null
                                && snap.matchesLocalSubnetFor(ep.baseUrl)) {
                            sameSubnetPending.add(ep);
                            LanAdmissionController.scheduleBackgroundAdmission(context, store, ep.baseUrl);
                        }
                    }
                    if (!sameSubnetPending.isEmpty()) {
                        long headStartDeadlineNs = System.nanoTime()
                                + LanAdmissionController.SAME_SUBNET_HEAD_START_MS * 1_000_000L;
                        for (PocketHttp.Endpoint ep : sameSubnetPending) {
                            LanAdmissionOutcome outcome = LanAdmissionController.peekOutcome(context, store, ep.baseUrl);
                            if (outcome == null) {
                                long remainingMs = (headStartDeadlineNs - System.nanoTime()) / 1_000_000L;
                                if (remainingMs > 0L) {
                                    outcome = LanAdmissionController.awaitAdmissionBounded(context, store, ep.baseUrl, remainingMs);
                                }
                            }
                            if (outcome != null) {
                                if (outcome.isPositive() && outcome.getBinding() != null) {
                                    promoteAdmittedLanIfAuto(store, ep.baseUrl, outcome.getBinding(), outcome.getRttMs());
                                    admittedPrivate.add(ep.withLanBinding(outcome.getBinding()));
                                    break;
                                }
                                if (outcome.getHardError() != null) {
                                    throw outcome.getHardError();
                                }
                            }
                        }
                        // Non-blocking sweep in case a parallel probe succeeded while an earlier candidate consumed the budget.
                        if (admittedPrivate.isEmpty()) {
                            for (PocketHttp.Endpoint ep : sameSubnetPending) {
                                LanAdmissionOutcome outcome = LanAdmissionController.peekOutcome(context, store, ep.baseUrl);
                                if (outcome != null) {
                                    if (outcome.isPositive() && outcome.getBinding() != null) {
                                        promoteAdmittedLanIfAuto(store, ep.baseUrl, outcome.getBinding(), outcome.getRttMs());
                                        admittedPrivate.add(ep.withLanBinding(outcome.getBinding()));
                                        break;
                                    }
                                    if (outcome.getHardError() != null) {
                                        throw outcome.getHardError();
                                    }
                                }
                            }
                        }
                    }
                }
                if (!admittedPrivate.isEmpty()) {
                    ArrayList<PocketHttp.Endpoint> healthy = new ArrayList<>(admittedPrivate.size() + nonPrivateCandidates.size());
                    ArrayList<PocketHttp.Endpoint> cooled = new ArrayList<>();
                    for (PocketHttp.Endpoint ep : admittedPrivate) {
                        if (isRouteCoolingDown(store, ep)) cooled.add(ep); else healthy.add(ep);
                    }
                    for (PocketHttp.Endpoint ep : nonPrivateCandidates) {
                        if (isRouteCoolingDown(store, ep)) cooled.add(ep); else healthy.add(ep);
                    }
                    healthy.addAll(cooled);
                    return healthy;
                }
            }
            // Remote-first; fire coalesced background admission without delaying or interfering with remote traffic.
            for (PocketHttp.Endpoint ep : unadmittedPrivate) {
                LanAdmissionController.scheduleBackgroundAdmission(context, store, ep.baseUrl);
            }
            if (noVpnOnDefault && nonPrivateCandidates.size() > 1) {
                // Tailscale cannot route without VPN on Android; prefer non-Tailscale remotes first.
                ArrayList<PocketHttp.Endpoint> nonTs = new ArrayList<>(nonPrivateCandidates.size());
                ArrayList<PocketHttp.Endpoint> ts = new ArrayList<>();
                for (PocketHttp.Endpoint ep : nonPrivateCandidates) {
                    if (isTailscaleUrl(ep.baseUrl)) ts.add(ep); else nonTs.add(ep);
                }
                if (!nonTs.isEmpty() && !ts.isEmpty()) {
                    nonTs.addAll(ts);
                    return nonTs;
                }
            }
            return nonPrivateCandidates;
        }

        // Auto mode, pure private LAN host (no remote routes configured):
        if (allowBlockingPrivateLan) {
            for (PocketHttp.Endpoint ep : unadmittedPrivate) {
                LanAdmissionOutcome outcome = LanAdmissionController.awaitAdmission(context, store, ep.baseUrl);
                if (outcome.isPositive() && outcome.getBinding() != null) {
                    ArrayList<PocketHttp.Endpoint> out = new ArrayList<>(1);
                    out.add(ep.withLanBinding(outcome.getBinding()));
                    return out;
                }
                if (outcome.getHardError() != null) {
                    throw outcome.getHardError();
                }
            }
        }
        return new ArrayList<>();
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
            // Actual private LAN host addresses MUST NEVER be disguised as Tailscale even if placed in tailscale_base.
            if (isPrivateLanUrl(base)) return "lan";
            if (isTailscaleUrl(base)) return "tailscale";
            String tail = cleanUrl(tailscaleBase);
            if (!tail.isEmpty() && base.equals(tail)) return "tailscale";
            return "lan";
        }
        return ep.channel;
    }

    static String displayRouteKind(PocketHttp.Endpoint ep, RouteKvStore store) {
        return displayRouteKind(ep, store != null ? store.get("tailscale_base", "") : "");
    }

    static boolean isDirectLan(PocketHttp.Endpoint ep, RouteKvStore store) {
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

    static int pingConnectTimeoutFor(PocketHttp.Endpoint ep, RouteKvStore store) {
        String kind = displayRouteKind(ep, store);
        if ("lan".equals(kind)) {
            return Math.min(connectTimeoutFor(ep, store), PocketHttp.LAN_CONNECT_TIMEOUT_MS);
        }
        if ("tailscale".equals(kind)) {
            return Math.min(connectTimeoutFor(ep, store), PocketHttp.TAILSCALE_PING_CONNECT_TIMEOUT_MS);
        }
        return Math.min(connectTimeoutFor(ep, store), 5000);
    }

    static int pingReadTimeoutFor(PocketHttp.Endpoint ep, RouteKvStore store) {
        String kind = displayRouteKind(ep, store);
        if ("lan".equals(kind)) return 2600;
        if ("tailscale".equals(kind)) return PocketHttp.TAILSCALE_PING_READ_TIMEOUT_MS;
        return 6000;
    }

    static int activePingReadTimeoutFor(PocketHttp.Endpoint ep, RouteKvStore store) {
        String kind = displayRouteKind(ep, store);
        if ("lan".equals(kind)) return 3500;
        if ("tailscale".equals(kind)) return PocketHttp.TAILSCALE_PING_READ_TIMEOUT_MS;
        return 6000;
    }

    static int pingAttemptsFor(PocketHttp.Endpoint ep, RouteKvStore store) {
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
        ArrayList<PocketHttp.Endpoint> routes;
        try {
            routes = orderedCandidatesForRequest(context, store);
        } catch (Exception ignored) {
            return null;
        }
        if (routes.isEmpty()) return null;
        PocketHttp.Endpoint ep = routes.get(0);
        HttpURLConnection conn = null;
        try {
            int connectMs = fastIdConnectTimeoutFor(ep, store);
            int readMs = fastIdReadTimeoutFor(ep, store);
            conn = PocketHttpExchange.open(context, store, ep, MobileWireRoutes.HEALTH, "GET", connectMs, readMs);
            conn.setUseCaches(false);
            if (conn.getResponseCode() == 200) {
                JSONObject health = PocketHttpJsonAndCrypto.readJsonResponse(conn, ep.channel);
                observeGateway(store, ep, MobileWireRoutes.HEALTH, conn, health);
                markRouteHealthy(store, ep);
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
            // P0 invariant (P-7PJ/P-7PM): NEVER send appKey to an unanchored private LAN URL during pairing,
            // regardless of whether it came from lanBase or tailscale/ts field.
            if (!cleaned.isEmpty() && !isPrivateLanUrl(cleaned)) unique.add(cleaned);
        }
        for (String baseUrl : unique) {
            long remainingMs = deadlineMs - System.currentTimeMillis();
            if (remainingMs < 400L) break;
            String channel = baseUrl.startsWith("https://") && !isTailscaleUrl(baseUrl) ? "direct_mtls" : "lan";
            if (!PocketHttpTls.isEndpointTransportPermitted(channel, baseUrl)) continue;
            HttpURLConnection conn = null;
            try {
                int connectMs = (int) Math.min(remainingMs, 2500);
                int readMs = (int) Math.min(Math.max(500L, remainingMs), 2500);
                conn = (HttpURLConnection) URI.create(baseUrl + MobileWireRoutes.HEALTH + "?readonly=1").toURL().openConnection();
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
                // Best-effort probe on non-private remote URLs only.
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        return "";
    }

    static PocketHttp.PingResult pingActiveEndpoint(Context context, PocketStore store) {
        ArrayList<PocketHttp.Endpoint> candidates;
        try {
            candidates = orderedCandidatesForRequest(context, store);
        } catch (Exception err) {
            return new PocketHttp.PingResult(false, "lan", "lan", "", -1, "",
                    err.getMessage() != null ? err.getMessage() : "局域网认证或身份校验失败");
        }
        if (candidates.isEmpty()) {
            return new PocketHttp.PingResult(false, "none", "", "", -1, "", "未配置网关地址或局域网不可达");
        }
        PocketHttp.Endpoint ep = candidates.get(0);
        int readMs = activePingReadTimeoutFor(ep, store);
        return pingSingleEndpoint(context, store, ep, connectTimeoutFor(ep, store), readMs);
    }

    @FunctionalInterface
    interface PingConnectionOpener {
        HttpURLConnection open(PocketHttp.Endpoint ep, int connectMs, int readMs) throws Exception;
    }

    private static boolean isHardPingStatus(int status) {
        return status == 401 || status == 403 || status == 407 || status == 429;
    }

    static PocketHttp.PingResult pingAnyHealthyEndpoint(Context context, PocketStore store) {
        return pingAnyHealthyEndpointWithOpener(
                context,
                store,
                (ep, cMs, rMs) -> PocketHttpExchange.open(context, store, ep, MobileWireRoutes.HEALTH, "GET", cMs, rMs));
    }

    static PocketHttp.PingResult pingAnyHealthyEndpointWithOpener(
            Context context, RouteKvStore store, PingConnectionOpener opener) {
        long startPairingVer = pairingVersion(store);
        String startExpectedId = expectedGatewayId(store);
        ArrayList<PocketHttp.Endpoint> candidates;
        try {
            candidates = orderedCandidatesForRequest(context, store);
        } catch (Exception err) {
            return new PocketHttp.PingResult(false, "lan", "lan", "", -1, "",
                    err.getMessage() != null ? err.getMessage() : "局域网认证或身份校验失败", true);
        }
        if (candidates.isEmpty()) {
            return new PocketHttp.PingResult(false, "none", "", "", -1, "", "未配置网关地址");
        }
        PocketHttp.Endpoint first = candidates.get(0);
        PocketHttp.PingResult lastFailure = null;
        boolean fallbackTriedEarly = false;
        for (PocketHttp.Endpoint ep : candidates) {
            boolean isLan = isDirectLan(ep, store);
            int connectTimeoutMs = pingConnectTimeoutFor(ep, store);
            int readTimeoutMs = pingReadTimeoutFor(ep, store);
            int maxAttempts = pingAttemptsFor(ep, store);
            PocketHttp.PingResult res = null;
            for (int attempt = 0; attempt < maxAttempts; attempt++) {
                res = pingSingleEndpointWithOpener(store, ep, connectTimeoutMs, readTimeoutMs, opener);
                if (res.ok) {
                    rememberSuccessfulRoute(store, first, ep);
                    if (isLan && store instanceof PocketStore
                            && ep.baseUrl.equals(cleanUrl(store.get("lan_base", defaultLanBase(store))))) {
                        PREFERRED_LAN.put((PocketStore) store, ep.baseUrl);
                    }
                    return res;
                }
                if (res.hardFailure) {
                    return res;
                }
                if ("PREEMPTED_FOR_LAN".equals(res.error)) {
                    break;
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
            if (res != null && "PREEMPTED_FOR_LAN".equals(res.error)) {
                if (!fallbackTriedEarly) {
                    fallbackTriedEarly = true;
                    try {
                        ArrayList<PocketHttp.Endpoint> earlyLan = awaitFallbackPrivateLanCandidates(
                                context, store, candidates, startPairingVer, startExpectedId);
                        for (PocketHttp.Endpoint lanEp : earlyLan) {
                            PocketHttp.PingResult lanRes = pingSingleEndpointWithOpener(
                                    store, lanEp, pingConnectTimeoutFor(lanEp, store), pingReadTimeoutFor(lanEp, store), opener);
                            if (lanRes.ok) {
                                rememberSuccessfulRoute(store, first, lanEp);
                                if (store instanceof PocketStore
                                        && lanEp.baseUrl.equals(cleanUrl(store.get("lan_base", defaultLanBase(store))))) {
                                    PREFERRED_LAN.put((PocketStore) store, lanEp.baseUrl);
                                }
                                return lanRes;
                            }
                            if (lanRes.hardFailure) {
                                return lanRes;
                            }
                            lastFailure = lanRes;
                        }
                    } catch (Exception err) {
                        return new PocketHttp.PingResult(false, "lan", "lan", "", -1, "",
                                err.getMessage() != null ? err.getMessage() : "局域网认证或身份校验失败", true);
                    }
                }
                continue;
            }
            markRouteFailedIfAlternatesExist(store, ep, candidates.size());
            lastFailure = res;
        }
        if (!fallbackTriedEarly) {
            try {
                ArrayList<PocketHttp.Endpoint> fallbackLan = awaitFallbackPrivateLanCandidates(
                        context, store, candidates, startPairingVer, startExpectedId);
                for (PocketHttp.Endpoint ep : fallbackLan) {
                    PocketHttp.PingResult res = pingSingleEndpointWithOpener(
                            store, ep, pingConnectTimeoutFor(ep, store), pingReadTimeoutFor(ep, store), opener);
                    if (res.ok) {
                        rememberSuccessfulRoute(store, first, ep);
                        if (store instanceof PocketStore
                                && ep.baseUrl.equals(cleanUrl(store.get("lan_base", defaultLanBase(store))))) {
                            PREFERRED_LAN.put((PocketStore) store, ep.baseUrl);
                        }
                        return res;
                    }
                    if (res.hardFailure) {
                        return res;
                    }
                    lastFailure = res;
                }
            } catch (Exception err) {
                return new PocketHttp.PingResult(false, "lan", "lan", "", -1, "",
                        err.getMessage() != null ? err.getMessage() : "局域网认证或身份校验失败", true);
            }
        }
        return lastFailure != null ? lastFailure : new PocketHttp.PingResult(false, "none", "", "", -1, "", "所有通道均不可达");
    }

    private static long monotonicMs() {
        try {
            return android.os.SystemClock.elapsedRealtime();
        } catch (Throwable ignored) {
            return System.nanoTime() / 1_000_000L;
        }
    }

    static PocketHttp.PingResult pingSingleEndpoint(
            Context context, PocketStore store, PocketHttp.Endpoint ep, int connectMs, int readMs) {
        return pingSingleEndpointWithOpener(
                store,
                ep,
                connectMs,
                readMs,
                (target, cMs, rMs) -> PocketHttpExchange.open(context, store, target, MobileWireRoutes.HEALTH, "GET", cMs, rMs));
    }

    static PocketHttp.PingResult pingSingleEndpointWithOpener(
            RouteKvStore store, PocketHttp.Endpoint ep, int connectMs, int readMs, PingConnectionOpener opener) {
        String kind = displayRouteKind(ep, store);
        long started = monotonicMs();
        HttpURLConnection conn = null;
        PocketHttpExchange.TailscalePreemptionGuard preemptionGuard = null;
        int observedStatus = 0;
        try {
            conn = opener.open(ep, connectMs, readMs);
            conn.setUseCaches(false);
            preemptionGuard = PocketHttpExchange.TailscalePreemptionGuard.arm(store, ep, conn);
            observedStatus = conn.getResponseCode();
            preemptionGuard.close();
            long elapsed = Math.max(1L, monotonicMs() - started);
            if (observedStatus == 200) {
                JSONObject health = PocketHttpJsonAndCrypto.readJsonResponse(conn, ep.channel);
                if (!health.optBoolean("ok", false) || !"agent-pocket-gateway".equals(health.optString("app"))) {
                    return new PocketHttp.PingResult(false, kind, ep.channel, ep.baseUrl, elapsed, "", "网关健康响应无效");
                }
                observeGateway(store, ep, MobileWireRoutes.HEALTH, conn, health);
                markRouteHealthy(store, ep);
                if (ep.lanBinding != null) LanAdmissionController.recordRuntimeSuccess(ep.lanBinding);
                PocketHttp.lastNetworkRttMs = elapsed;
                PocketHttp.lastNetworkRttAtMs = System.currentTimeMillis();
                PocketHttp.lastRttMs = elapsed;
                return new PocketHttp.PingResult(true, kind, ep.channel, ep.baseUrl, elapsed, health.optString("version", ""), "");
            }
            boolean hardStatus = isHardPingStatus(observedStatus);
            return new PocketHttp.PingResult(false, kind, ep.channel, ep.baseUrl, elapsed, "", "HTTP " + observedStatus, hardStatus);
        } catch (Exception err) {
            long elapsed = Math.max(1L, monotonicMs() - started);
            if (PocketHttpExchange.shouldReportTailscalePreemption(preemptionGuard, observedStatus, err)) {
                return new PocketHttp.PingResult(false, kind, ep.channel, ep.baseUrl, elapsed, "", "PREEMPTED_FOR_LAN", false);
            }
            if (ep.lanBinding != null) {
                if (LanAdmissionController.isAttributableBindRefusal(err)) {
                    LanAdmissionController.recordBindRefusalDuringSend(ep.lanBinding);
                } else if (err instanceof StaleLanBindingException) {
                    LanAdmissionController.invalidateBinding(ep.lanBinding);
                } else {
                    LanAdmissionController.recordRuntimeConnectFailure(ep.lanBinding);
                }
            }
            boolean hard = PocketHttpExchange.isHardSecurityOrAuthError(err)
                    || (err instanceof PocketHttp.ApiError && isHardPingStatus(((PocketHttp.ApiError) err).status))
                    || isHardPingStatus(observedStatus);
            String reason = ((err instanceof PocketHttp.ApiError || err instanceof PocketHttp.GatewayIdentityMismatchException)
                    && err.getMessage() != null && !err.getMessage().isEmpty())
                    ? err.getMessage()
                    : (observedStatus >= 400 && observedStatus < 500
                    ? "HTTP " + observedStatus
                    : PocketHttpJsonAndCrypto.diagnosticFailure(err));
            return new PocketHttp.PingResult(false, kind, ep.channel, ep.baseUrl, elapsed, "", reason, hard);
        } finally {
            if (preemptionGuard != null) preemptionGuard.close();
            if (conn != null) conn.disconnect();
        }
    }

    static int connectTimeoutFor(PocketHttp.Endpoint ep) {
        return connectTimeoutFor(ep, (RouteKvStore) null);
    }

    static int connectTimeoutFor(PocketHttp.Endpoint ep, RouteKvStore store) {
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

    static String knownGatewayId(RouteKvStore store, PocketHttp.Endpoint ep) {
        return store == null || ep == null ? "" : store.get("gateway_id|" + routeKey(ep), "");
    }

    static void rememberGatewayId(RouteKvStore store, PocketHttp.Endpoint ep, String id) {
        if (store == null || ep == null) return;
        String cleanId = cleanGatewayId(id);
        // Never allow an unverified private LAN response to overwrite host-canonical identity.
        if (isPrivateLanUrl(ep.baseUrl)) {
            String expected = expectedGatewayId(store);
            if (!expected.isEmpty() && !cleanId.isEmpty() && !expected.equals(cleanId)) {
                return;
            }
        }
        String previous = knownGatewayId(store, ep);
        if (!cleanId.equals(previous)) {
            store.put("gateway_id|" + routeKey(ep), cleanId);
            if (!previous.isEmpty()) {
                PocketHttpExchange.MOBILE.invalidate(MobileTransport.origin(ep.baseUrl));
            }
        }
        // Only verified non-private routes may bootstrap an empty host_gateway_id anchor.
        if (!cleanId.isEmpty() && !isPrivateLanUrl(ep.baseUrl)
                && cleanGatewayId(store.get(HOST_GATEWAY_ID_KEY, "")).isEmpty()) {
            syncCanonicalGatewayId(store, cleanId, false);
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
            throw new PocketHttp.GatewayIdentityMismatchException("响应中的电脑编号不一致");
        }
        String id = header.isEmpty() ? embedded : header;
        if (identifiesGateway && body != null && !id.isEmpty()) body.put("gatewayId", id);
        return id;
    }

    static void observeGateway(RouteKvStore store, PocketHttp.Endpoint ep, String path,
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

    private static String cooldownKey(RouteKvStore store, PocketHttp.Endpoint ep) {
        String hostId = store != null && store.hostId() != null && !store.hostId().isEmpty() ? store.hostId() : "default";
        return hostId + "|" + routeKey(ep);
    }

    static void markRouteFailed(PocketHttp.Endpoint ep) {
        markRouteFailed((RouteKvStore) null, ep);
    }

    static void markRouteFailed(RouteKvStore store, PocketHttp.Endpoint ep) {
        if (ep != null) {
            long cooldown = "lan".equals(ep.channel) ? LAN_ROUTE_COOLDOWN_MS : ROUTE_COOLDOWN_MS;
            ROUTE_COOLDOWN_UNTIL_MS.put(cooldownKey(store, ep), System.currentTimeMillis() + cooldown);
        }
    }

    static void markRouteFailedIfAlternatesExist(PocketHttp.Endpoint ep, int candidateCount) {
        markRouteFailedIfAlternatesExist((RouteKvStore) null, ep, candidateCount);
    }

    static void markRouteFailedIfAlternatesExist(RouteKvStore store, PocketHttp.Endpoint ep, int candidateCount) {
        if (candidateCount > 1) markRouteFailed(store, ep);
    }

    static void markRouteHealthy(PocketHttp.Endpoint ep) {
        markRouteHealthy((RouteKvStore) null, ep);
    }

    static void markRouteHealthy(RouteKvStore store, PocketHttp.Endpoint ep) {
        if (ep != null) ROUTE_COOLDOWN_UNTIL_MS.remove(cooldownKey(store, ep));
    }

    static void clearRouteCooldowns() {
        // Only clears short-lived route cooldowns; NEVER resets sticky LAN admission negatives.
        ROUTE_COOLDOWN_UNTIL_MS.clear();
    }

    static boolean isRouteCoolingDown(PocketHttp.Endpoint ep) {
        return isRouteCoolingDown((RouteKvStore) null, ep);
    }

    static boolean isRouteCoolingDown(RouteKvStore store, PocketHttp.Endpoint ep) {
        Long until = ROUTE_COOLDOWN_UNTIL_MS.get(cooldownKey(store, ep));
        return until != null && until > System.currentTimeMillis();
    }

    static String activeBase(PocketStore store) {
        PocketHttp.Endpoint ep = activeEndpoint(store);
        return ep != null ? ep.baseUrl : "";
    }

    static PocketHttp.Endpoint activeEndpoint(PocketStore store) {
        return activeEndpoint(null, store);
    }

    static PocketHttp.Endpoint activeEndpoint(Context context, PocketStore store) {
        ArrayList<PocketHttp.Endpoint> list = orderedCandidates(context, store);
        if (!list.isEmpty()) return list.get(0);
        ArrayList<PocketHttp.Endpoint> raw = candidateEndpoints(store);
        return raw.isEmpty() ? null : raw.get(0);
    }

    private static boolean isConfiguredRouteMember(
            String baseUrl, String channel, String lan, String tail, String pub, String relay, String emuHost) {
        if (baseUrl.isEmpty() || channel == null || channel.isEmpty()) return false;
        if ("lan".equals(channel)) {
            return baseUrl.equals(lan) || baseUrl.equals(tail) || (!emuHost.isEmpty() && baseUrl.equals(emuHost));
        }
        if ("direct_mtls".equals(channel)) return baseUrl.equals(pub);
        if ("relay".equals(channel)) return baseUrl.equals(relay);
        return false;
    }

    static ArrayList<PocketHttp.Endpoint> candidateEndpoints(RouteKvStore store) {
        String mode = store.get("net_mode", "auto");
        String pub = cleanUrl(store.get("public_base", defaultPublicBase(store)));
        String lan = cleanUrl(store.get("lan_base", defaultLanBase(store)));
        String tail = cleanUrl(store.get("tailscale_base", ""));
        String relay = cleanUrl(store.get("relay_base", ""));
        String emuHost = (isEmulator() && "default".equals(store.hostId())) ? "http://10.0.2.2:8899" : "";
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
        synchronized (store.lock()) {
            lastGood = cleanUrl(store.get("last_good_base", ""));
            lastCh = store.get("last_good_channel", "");
        }
        if (!isConfiguredRouteMember(lastGood, lastCh, lan, tail, pub, relay, emuHost)) {
            lastGood = "";
            lastCh = "";
        }
        String preferredLan = (store instanceof PocketStore) ? PREFERRED_LAN.get((PocketStore) store) : null;
        if (!lan.isEmpty() && lan.equals(preferredLan) && !lan.equals(lastGood)) {
            out.add(new PocketHttp.Endpoint(lan, "lan"));
        }
        if (!lastGood.isEmpty() && !lastCh.isEmpty()) {
            out.add(new PocketHttp.Endpoint(lastGood, lastCh));
        }
        if (!lan.isEmpty() && !lan.equals(lastGood) && !lan.equals(preferredLan)) out.add(new PocketHttp.Endpoint(lan, "lan"));
        if (!tail.isEmpty() && !tail.equals(lastGood) && !tail.equals(lan)) out.add(new PocketHttp.Endpoint(tail, "lan"));
        if (!pub.isEmpty() && !pub.equals(lastGood)) out.add(new PocketHttp.Endpoint(pub, "direct_mtls"));
        if (!emuHost.isEmpty() && !emuHost.equals(lastGood) && !emuHost.equals(lan)) {
            out.add(new PocketHttp.Endpoint(emuHost, "lan"));
        }
        if (!relay.isEmpty() && !relay.equals(lastGood)) out.add(new PocketHttp.Endpoint(relay, "relay"));
        if (out.size() > 1) {
            ArrayList<PocketHttp.Endpoint> healthy = new ArrayList<>(out.size());
            ArrayList<PocketHttp.Endpoint> cooled = new ArrayList<>();
            for (PocketHttp.Endpoint ep : out) {
                if (isRouteCoolingDown(store, ep)) cooled.add(ep); else healthy.add(ep);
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

    static void promoteAdmittedLanIfAuto(RouteKvStore store, String cleanLanUrl, LanPathBinding binding, long rttMs) {
        if (store == null || cleanLanUrl == null || cleanLanUrl.isEmpty() || binding == null) return;
        synchronized (store.lock()) {
            if (!"auto".equals(store.get("net_mode", "auto"))) return;
            String lan = cleanUrl(store.get("lan_base", defaultLanBase(store)));
            String tail = cleanUrl(store.get("tailscale_base", ""));
            if (!cleanLanUrl.equals(lan) && !cleanLanUrl.equals(tail)) return;
            if (!binding.isStillValid(LocalWifiTracker.snapshot(), expectedGatewayId(store), pairingVersion(store))) {
                return;
            }
            store.put("last_good_base", cleanLanUrl);
            store.put("last_good_channel", "lan");
            if (store instanceof PocketStore) {
                PREFERRED_LAN.put((PocketStore) store, cleanLanUrl);
            }
            markRouteHealthy(store, new PocketHttp.Endpoint(cleanLanUrl, "lan", null, binding));
            if (rttMs > 0L) {
                PocketHttp.lastRttMs = rttMs;
                PocketHttp.lastNetworkRttMs = rttMs;
                PocketHttp.lastNetworkRttAtMs = System.currentTimeMillis();
            }
        }
    }

    static boolean probeAndPreferFasterEndpoint(Context context, PocketStore store) {
        if (store == null) return false;
        LocalWifiTracker.ensureRegistered(context);
        if (!"auto".equals(store.get("net_mode", "auto"))) return false;

        // 1. Private LAN URLs (whether stored in lan_base or tailscale_base) MUST pass the unified two-step admission gate.
        String lanBase = cleanUrl(store.get("lan_base", defaultLanBase(store)));
        String tailBase = cleanUrl(store.get("tailscale_base", ""));
        ArrayList<String> privateUrls = new ArrayList<>(2);
        if (!lanBase.isEmpty() && isPrivateLanUrl(lanBase)) privateUrls.add(lanBase);
        if (!tailBase.isEmpty() && !tailBase.equals(lanBase) && isPrivateLanUrl(tailBase)) privateUrls.add(tailBase);
        for (String privateUrl : privateUrls) {
            try {
                LanAdmissionOutcome outcome = LanAdmissionController.awaitAdmission(context, store, privateUrl);
                if (outcome.isPositive() && outcome.getBinding() != null) {
                    promoteAdmittedLanIfAuto(store, privateUrl, outcome.getBinding(), outcome.getRttMs());
                    return true;
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return false;
            }
        }

        // 2. Non-private LAN / Tailscale direct probe fallback (real Tailscale 100.x / .ts.net / fd7a:: only).
        PocketHttp.LanHealthProbe probe = ep -> {
            if (isPrivateLanUrl(ep.baseUrl)) return false;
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
                markRouteHealthy(store, ep);
                long probeRtt = Math.max(1, android.os.SystemClock.elapsedRealtime() - started);
                PocketHttp.lastRttMs = probeRtt;
                PocketHttp.lastNetworkRttMs = probeRtt;
                PocketHttp.lastNetworkRttAtMs = System.currentTimeMillis();
                return true;
            } finally {
                conn.disconnect();
            }
        };
        if (!lanBase.isEmpty() && !isPrivateLanUrl(lanBase)
                && probeAndPreferFasterEndpoint(store, store::get, store::put, probe)) {
            return true;
        }
        if (!tailBase.isEmpty() && !isPrivateLanUrl(tailBase)) {
            return probeTailscaleFallback(store, store::get, store::put, probe);
        }
        return false;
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
        return shouldScheduleLanPromotion(read, BuildConfigLocal.LAN_BASE_URL);
    }

    static boolean shouldScheduleLanPromotion(BiFunction<String, String, String> read, String defaultLan) {
        if (read == null || !"auto".equals(read.apply("net_mode", "auto"))) return false;
        String lan = cleanUrl(read.apply("lan_base", defaultLan == null ? "" : defaultLan));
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
     * Non-blocking background promotion:
     * - Private LAN URLs delegate to sticky single-flight LanAdmissionController (0 repeat storms on company Wi-Fi).
     * - True Tailscale URLs keep per-host rate-limited background promotion.
     */
    static void maybeScheduleLanPromotion(Context context, PocketStore store) {
        if (context == null || store == null) return;
        LocalWifiTracker.ensureRegistered(context);
        final String lanBase;
        final String tailBase;
        final boolean autoMode;
        final boolean shouldScheduleLegacy;
        synchronized (store) {
            autoMode = "auto".equals(store.get("net_mode", "auto"));
            String fallbackLan = defaultLanBase(store);
            lanBase = cleanUrl(store.get("lan_base", fallbackLan));
            tailBase = cleanUrl(store.get("tailscale_base", ""));
            shouldScheduleLegacy = autoMode && shouldScheduleLanPromotion(store::get, fallbackLan);
        }
        if (!autoMode) return;
        // Always pre-warm unadmitted private LANs when a local Wi-Fi/Ethernet is active (even if last_good_base
        // still equals lan_base from a prior network generation). Sticky outcomes short-circuit in O(1).
        if (!lanBase.isEmpty() && isPrivateLanUrl(lanBase)
                && LanAdmissionController.peekAdmittedBinding(context, store, lanBase) == null) {
            LanAdmissionController.scheduleBackgroundAdmission(context, store, lanBase);
        }
        if (!tailBase.isEmpty() && !tailBase.equals(lanBase) && isPrivateLanUrl(tailBase)
                && LanAdmissionController.peekAdmittedBinding(context, store, tailBase) == null) {
            LanAdmissionController.scheduleBackgroundAdmission(context, store, tailBase);
        }
        if (!shouldScheduleLegacy) return;
        // Only schedule legacy rate-limited probe for non-private Tailscale direct URLs.
        boolean hasTrueTailscale = (!tailBase.isEmpty() && !isPrivateLanUrl(tailBase))
                || (!lanBase.isEmpty() && !isPrivateLanUrl(lanBase));
        if (!hasTrueTailscale) return;
        if ("tailscale".equals(lastGoodRouteKind(store::get))) return;

        String hostKey = store.hostId == null ? "default" : store.hostId;
        long now = System.currentTimeMillis();
        Long nextAt = LAN_AUTO_PROBE_NEXT_MS.get(hostKey);
        if (nextAt != null && now < nextAt) return;
        if (!TAILSCALE_AUTO_PROBE_RUNNING.add(hostKey)) return;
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
                    TAILSCALE_AUTO_PROBE_RUNNING.remove(hostKey);
                }
            });
        } catch (Throwable rejected) {
            TAILSCALE_AUTO_PROBE_RUNNING.remove(hostKey);
        }
    }

    static boolean shouldSwitchStreamToFasterRoute(RouteKvStore store, PocketHttp.Endpoint current) {
        if (store == null || current == null) return false;
        if (current.lanBinding != null) {
            // If current private LAN binding drifted/lost, switch immediately.
            if (!current.lanBinding.isStillValid(
                    LocalWifiTracker.snapshot(),
                    expectedGatewayId(store),
                    pairingVersion(store))) {
                return true;
            }
        }
        synchronized (store.lock()) {
            if (shouldSwitchStreamToFasterRoute(store::get, current)) {
                String targetBase = cleanUrl(store.get("last_good_base", ""));
                if (!targetBase.isEmpty() && isPrivateLanUrl(targetBase)) {
                    // Only switch SSE onto private LAN once admitted and valid for current generation.
                    return LanAdmissionController.peekAdmittedBinding(null, store, targetBase) != null;
                }
                return true;
            }
        }
        return false;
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

    static void rememberSuccessfulRoute(RouteKvStore store, PocketHttp.Endpoint first, PocketHttp.Endpoint used) {
        rememberSuccessfulRoute(
                store.lock(),
                store::get,
                store::put,
                () -> {
                    if (store instanceof PocketStore) clearPreferredLan((PocketStore) store);
                },
                first,
                used);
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
        LocalWifiTracker.ensureRegistered(context);

        // Record structured private LAN admission attempt upfront for honest diagnostics on auto / lan modes.
        if ("auto".equals(mode) || "lan".equals(mode)) {
            String lanBase = cleanUrl(store.get("lan_base", defaultLanBase(store)));
            String tailBase = cleanUrl(store.get("tailscale_base", ""));
            ArrayList<String> privateUrls = new ArrayList<>(2);
            if (!lanBase.isEmpty() && isPrivateLanUrl(lanBase)) privateUrls.add(lanBase);
            if (!tailBase.isEmpty() && !tailBase.equals(lanBase) && isPrivateLanUrl(tailBase)) privateUrls.add(tailBase);
            for (String privateUrl : privateUrls) {
                PocketHttp.Endpoint privateEp = new PocketHttp.Endpoint(privateUrl, "lan");
                try {
                    LanAdmissionOutcome outcome = LanAdmissionController.awaitAdmission(context, store, privateUrl);
                    if (outcome.isPositive() && outcome.getBinding() != null) {
                        promoteAdmittedLanIfAuto(store, privateUrl, outcome.getBinding(), outcome.getRttMs());
                    } else if (!outcome.isPositive()) {
                        attempts.add(ConnectionProbe.fromAdmissionOutcome(privateEp, outcome));
                    }
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }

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
