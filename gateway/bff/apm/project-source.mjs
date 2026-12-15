import { readFile } from "node:fs/promises";
import { HttpError, iso, jsonUpstream, localBase } from "../../shared/common.mjs";

const unavailable = { available: false, projects: [], tasks: [], bindings: [] };

export function hasApmConnection(config) {
  return Boolean(typeof config?.apmConnectionFile === "string" && config.apmConnectionFile.trim());
}

export async function readApmConnection(file) {
  const config = JSON.parse((await readFile(file, "utf8")).replace(/^\uFEFF/, ""));
  if (typeof config.token !== "string" || !config.token || /[\r\n]/.test(config.token)) throw new Error("Invalid APM token");
  return { origin: localBase(config.url), headers: { authorization: "Bearer " + config.token } };
}

export function apmServiceProjectSource(connectionFile, {
  ttlMs = 2000, timeoutMs = 2500, staleGraceMs = 15000, clock = Date.now,
} = {}) {
  let cached;
  let lastGood;
  let activeRead;
  const lifecycle = new AbortController();

  async function get(path) {
    const { origin, headers } = await readApmConnection(connectionFile);
    return jsonUpstream(origin, path, { headers, timeout: timeoutMs, signal: lifecycle.signal });
  }

  async function read() {
    try {
      const state = await get("/api/integration/project-state");
      if (!Number.isSafeInteger(state?.schemaVersion) || state.schemaVersion < 1) return undefined;
      if (state.available === true &&
          (state.sessionProjectBindings === undefined || Array.isArray(state.sessionProjectBindings)) &&
          ["projects", "tasks", "bindings"].every((key) => Array.isArray(state[key]))) {
        const objects = (rows) => rows.filter((row) => row && typeof row === "object" && !Array.isArray(row));
        return { ...state, projects: objects(state.projects).filter(row => typeof row.id === "string" && row.id),
          ...(Array.isArray(state.sessionProjectBindings) && { sessionProjectBindings: objects(state.sessionProjectBindings) }),
          bindings: objects(state.bindings),
          tasks: objects(state.tasks).map((task) => ({ ...task, updatedAt: iso(task.updatedAt) })) };
      }
    } catch (error) {
      if (error instanceof HttpError && error.status >= 400 && error.status < 500 &&
          ![408, 429].includes(error.status)) return unavailable;
    }
    return undefined;
  }

  function stale() {
    return lastGood ? { ...lastGood.value, stale: true, available: clock() < lastGood.until } : unavailable;
  }

  function snapshot({ fresh = false, refresh = false } = {}) {
    if (!connectionFile || lifecycle.signal.aborted) return unavailable;
    if (!activeRead) {
      if (!fresh && !refresh && cached && clock() < cached.until) return cached.value ?? stale();
      const flight = read().then((value) => {
        if (lifecycle.signal.aborted) return unavailable;
        if (activeRead !== flight) return value;
        const now = clock();
        cached = { until: now + ttlMs, value };
        if (value !== undefined) lastGood = value.available ? { until: now + staleGraceMs, value } : undefined;
        return value;
      }).finally(() => { if (activeRead === flight) activeRead = undefined; });
      activeRead = flight;
    }
    // Write validation requires a live result even when it shares a read with browsing.
    return activeRead.then(value => value ?? (fresh ? unavailable : stale()));
  }

  return {
    snapshot,
    invalidate() {
      cached = activeRead = undefined;
    },
    cached() {
      snapshot();
      return cached?.value && clock() < cached.until ? cached.value : stale();
    },
    close() {
      lifecycle.abort();
      cached = undefined;
      lastGood = undefined;
    },
  };
}
