const DEFAULT_WINDOW_MS = 5 * 60_000;
const DEFAULT_MAX_CLIENTS = 64;

const trackersByConfig = new WeakMap();

export function isTrackedMobilePath(pathname) {
  if (typeof pathname !== "string" || !pathname) return false;
  if (pathname.startsWith("/__agent_pocket/") || pathname === "/setup" || pathname.startsWith("/setup/")) {
    return false;
  }
  return (
    pathname === "/api/health" ||
    pathname === "/api/directory" ||
    pathname === "/api/workbench/directory" ||
    pathname.startsWith("/api/v3/") ||
    pathname.startsWith("/api/app/v3/") ||
    pathname === "/api/agents/platforms" ||
    pathname === "/api/agents/sessions" ||
    pathname === "/api/agents/topology"
  );
}

function normalizeClientKey(raw) {
  const cleaned = String(raw ?? "").trim().replace(/^::ffff:/, "");
  return cleaned || "unknown";
}

export function createMobileActivityTracker({
  windowMs = DEFAULT_WINDOW_MS,
  maxClients = DEFAULT_MAX_CLIENTS,
  nowMs = () => Date.now(),
} = {}) {
  let lastSeenAt = null;
  let totalAuthenticatedRequests = 0;
  const recentClients = new Map();

  function prune(currentMs) {
    const cutoff = currentMs - windowMs;
    for (const [key, seenMs] of recentClients) {
      if (seenMs < cutoff) recentClients.delete(key);
      else break;
    }
  }

  return {
    record({ clientId = "", remoteAddress = "" } = {}) {
      const ts = nowMs();
      totalAuthenticatedRequests += 1;
      lastSeenAt = new Date(ts).toISOString();
      const key = normalizeClientKey(clientId || remoteAddress);
      prune(ts);
      recentClients.delete(key);
      recentClients.set(key, ts);
      while (recentClients.size > maxClients) {
        const oldestKey = recentClients.keys().next().value;
        recentClients.delete(oldestKey);
      }
    },
    snapshot() {
      prune(nowMs());
      return {
        lastSeenAt,
        totalAuthenticatedRequests,
        recentClientCount: recentClients.size,
      };
    },
  };
}

export function attachMobileActivity(config, tracker) {
  if (config && typeof config === "object" && tracker) {
    trackersByConfig.set(config, tracker);
  }
}

export function readMobileActivity(config) {
  const tracker = config && typeof config === "object" ? trackersByConfig.get(config) : null;
  if (tracker) return tracker.snapshot();
  return {
    lastSeenAt: null,
    totalAuthenticatedRequests: 0,
    recentClientCount: 0,
  };
}
