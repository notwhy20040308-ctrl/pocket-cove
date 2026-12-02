import { execFile } from "node:child_process";
import { existsSync } from "node:fs";
import http from "node:http";
import { promisify } from "node:util";
import { aggregateStatus, sanitizeVersion } from "./report.mjs";

const execFileAsync = promisify(execFile);

export const DEFAULT_MAX_BODY_BYTES = 2 * 1024 * 1024;

export function remainingTimeoutMs(timeoutMs, deadlineAt) {
  if (!Number.isFinite(deadlineAt)) return Math.max(1, timeoutMs);
  const left = Math.floor(deadlineAt - Date.now());
  if (left <= 0) return 0;
  return Math.min(timeoutMs, left);
}

export function checkSqliteWalReadOnlySafe(dbPath) {
  const walExists = existsSync(`${dbPath}-wal`);
  const shmExists = existsSync(`${dbPath}-shm`);
  if (walExists && !shmExists) {
    return {
      safe: false,
      walExists: true,
      shmExists: false,
      reason: "sqlite.wal_without_shm_readonly_guard",
    };
  }
  return { safe: true, walExists, shmExists, reason: null };
}

function makeTimeoutError(message = "loopback probe timed out") {
  const err = new Error(message);
  err.name = "TimeoutError";
  err.code = "ETIMEDOUT";
  return err;
}

function makeBoundedError(code, message) {
  const err = new Error(message);
  err.name = code;
  err.code = code;
  return err;
}

async function requestWithDirectHttp(parsedUrl, { method, headers, body, timeoutMs, maxBytes }) {
  return await new Promise((resolvePromise, rejectPromise) => {
    let settled = false;
    let activeRes = null;
    const done = (fn, value) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      fn(value);
    };

    const bodyBuffer = body !== undefined ? Buffer.from(String(body), "utf8") : null;
    const reqHeaders = { ...headers };
    if (bodyBuffer !== null && !Object.keys(reqHeaders).some((k) => k.toLowerCase() === "content-length")) {
      reqHeaders["Content-Length"] = String(bodyBuffer.length);
    }

    const req = http.request({
      protocol: "http:",
      hostname: "127.0.0.1",
      port: Number(parsedUrl.port || 80),
      path: `${parsedUrl.pathname}${parsedUrl.search}`,
      method,
      headers: reqHeaders,
      agent: false,
    });

    const timer = setTimeout(() => {
      const err = makeTimeoutError();
      done(rejectPromise, err);
      req.destroy(err);
      if (activeRes) activeRes.destroy(err);
    }, timeoutMs);
    if (typeof timer.unref === "function") timer.unref();

    req.on("error", (err) => {
      done(rejectPromise, err);
    });

    req.on("response", (res) => {
      activeRes = res;
      const status = res.statusCode ?? 0;
      if (status >= 300 && status < 400) {
        const err = makeBoundedError("REDIRECT_REJECTED", `Unexpected HTTP redirect (${status})`);
        res.destroy(err);
        done(rejectPromise, err);
        return;
      }

      const chunks = [];
      let totalBytes = 0;

      res.on("data", (chunk) => {
        totalBytes += chunk.length;
        if (totalBytes > maxBytes) {
          const err = makeBoundedError("MAX_BYTES_EXCEEDED", `Response exceeded ${maxBytes} bytes`);
          res.destroy(err);
          req.destroy(err);
          done(rejectPromise, err);
          return;
        }
        chunks.push(chunk);
      });

      res.on("error", (err) => {
        done(rejectPromise, err);
      });

      res.on("aborted", () => {
        done(rejectPromise, makeBoundedError("RESPONSE_ABORTED", "Loopback response aborted before end"));
      });

      res.on("end", () => {
        const rawText = Buffer.concat(chunks, totalBytes).toString("utf8");
        let parsed = null;
        let jsonError = null;
        try {
          parsed = JSON.parse(rawText);
        } catch (err) {
          jsonError = err;
        }
        done(resolvePromise, {
          ok: status >= 200 && status < 300,
          status,
          json: parsed,
          jsonError,
          rawBytes: totalBytes,
        });
      });
    });

    if (bodyBuffer !== null) {
      req.write(bodyBuffer);
    }
    req.end();
  });
}

async function requestWithCustomFetch(url, { method, headers, body, timeoutMs, maxBytes, fetchImpl }) {
  const controller = new AbortController();
  let timedOut = false;
  let onAbortReject = null;
  const abortPromise = new Promise((_, reject) => {
    onAbortReject = () => reject(makeTimeoutError());
  });
  // Prevent unhandled rejection if request completes before abort.
  abortPromise.catch(() => {});

  const timer = setTimeout(() => {
    timedOut = true;
    controller.abort();
    onAbortReject?.();
  }, timeoutMs);
  if (typeof timer.unref === "function") timer.unref();

  try {
    const response = await Promise.race([
      fetchImpl(url, {
        method,
        headers,
        redirect: "error",
        signal: controller.signal,
        ...(body !== undefined ? { body } : {}),
      }),
      abortPromise,
    ]);

    const status = Number(response?.status ?? 0);
    if (status >= 300 && status < 400) {
      throw makeBoundedError("REDIRECT_REJECTED", `Unexpected HTTP redirect (${status})`);
    }

    let rawText = "";
    let totalBytes = 0;

    if (response?.body && typeof response.body.getReader === "function") {
      const reader = response.body.getReader();
      const chunks = [];
      try {
        while (true) {
          if (timedOut || controller.signal.aborted) {
            await reader.cancel().catch(() => {});
            throw makeTimeoutError();
          }
          const { done, value } = await Promise.race([reader.read(), abortPromise]);
          if (done) break;
          if (value) {
            const buf = Buffer.from(value);
            totalBytes += buf.length;
            if (totalBytes > maxBytes) {
              await reader.cancel().catch(() => {});
              throw makeBoundedError("MAX_BYTES_EXCEEDED", `Response exceeded ${maxBytes} bytes`);
            }
            chunks.push(buf);
          }
        }
      } finally {
        try {
          reader.releaseLock();
        } catch {
          // Ignore already-released reader lock.
        }
      }
      rawText = Buffer.concat(chunks, totalBytes).toString("utf8");
    } else if (typeof response?.text === "function") {
      rawText = await Promise.race([response.text(), abortPromise]);
      totalBytes = Buffer.byteLength(rawText, "utf8");
      if (totalBytes > maxBytes) {
        throw makeBoundedError("MAX_BYTES_EXCEEDED", `Response exceeded ${maxBytes} bytes`);
      }
    } else if (typeof response?.json === "function") {
      const data = await Promise.race([response.json(), abortPromise]);
      const serialized = JSON.stringify(data);
      totalBytes = Buffer.byteLength(serialized ?? "", "utf8");
      if (totalBytes > maxBytes) {
        throw makeBoundedError("MAX_BYTES_EXCEEDED", `Response exceeded ${maxBytes} bytes`);
      }
      return {
        ok: status >= 200 && status < 300,
        status,
        json: data,
        jsonError: null,
        rawBytes: totalBytes,
      };
    }

    let parsed = null;
    let jsonError = null;
    try {
      parsed = JSON.parse(rawText);
    } catch (err) {
      jsonError = err;
    }
    return {
      ok: status >= 200 && status < 300,
      status,
      json: parsed,
      jsonError,
      rawBytes: totalBytes,
    };
  } catch (error) {
    if (timedOut || error?.name === "AbortError" || error?.name === "TimeoutError") {
      throw makeTimeoutError();
    }
    throw error;
  } finally {
    clearTimeout(timer);
  }
}

export async function requestLoopbackJson(
  url,
  {
    method = "GET",
    headers = {},
    body,
    timeoutMs = 3000,
    maxBytes = DEFAULT_MAX_BODY_BYTES,
    deadlineAt,
    fetchImpl,
  } = {}
) {
  const parsedUrl = new URL(url);
  if (parsedUrl.protocol !== "http:" || parsedUrl.hostname !== "127.0.0.1") {
    throw makeBoundedError("NON_LOOPBACK_REJECTED", "Sentinel only probes http://127.0.0.1 loopback endpoints");
  }
  const effectiveTimeout = remainingTimeoutMs(timeoutMs, deadlineAt);
  if (effectiveTimeout <= 0) {
    throw makeTimeoutError("sentinel total deadline exceeded");
  }

  // Use direct node:http by default (immune to HTTP_PROXY / NODE_USE_ENV_PROXY).
  // Use fetchImpl only when explicitly injected by a caller/test.
  if (typeof fetchImpl === "function" && fetchImpl !== fetch) {
    return await requestWithCustomFetch(url, {
      method,
      headers,
      body,
      timeoutMs: effectiveTimeout,
      maxBytes,
      fetchImpl,
    });
  }
  return await requestWithDirectHttp(parsedUrl, {
    method,
    headers,
    body,
    timeoutMs: effectiveTimeout,
    maxBytes,
  });
}

export async function fetchWithTimeout(url, options = {}) {
  const result = await requestLoopbackJson(url, options);
  return {
    ok: result.ok,
    status: result.status,
    rawBytes: result.rawBytes,
    async json() {
      if (result.jsonError) throw result.jsonError;
      return result.json;
    },
  };
}

function parseNetstatListeners(stdout) {
  const portToPids = new Map();
  const lines = stdout.split(/\r?\n/);
  for (const line of lines) {
    if (!/\bTCP\b/i.test(line)) continue;
    if (!/(?:LISTENING|LISTEN|侦听)/i.test(line)) continue;
    const parts = line.trim().split(/\s+/);
    if (parts.length < 5) continue;
    const localAddr = parts[1];
    const pid = Number(parts[parts.length - 1]);
    if (!Number.isSafeInteger(pid) || pid <= 0) continue;

    let host = "";
    let portStr = "";
    if (localAddr.startsWith("[")) {
      const idx = localAddr.lastIndexOf("]:");
      if (idx < 0) continue;
      host = localAddr.slice(1, idx);
      portStr = localAddr.slice(idx + 2);
    } else {
      const idx = localAddr.lastIndexOf(":");
      if (idx < 0) continue;
      host = localAddr.slice(0, idx);
      portStr = localAddr.slice(idx + 1);
    }
    if (host !== "127.0.0.1" && host !== "0.0.0.0" && host !== "::1" && host !== "::") continue;
    const port = Number(portStr);
    if (!Number.isInteger(port) || port < 1 || port > 65535) continue;
    let set = portToPids.get(port);
    if (!set) {
      set = new Set();
      portToPids.set(port, set);
    }
    set.add(pid);
  }
  return portToPids;
}

export function createListenerVerifier({ deadlineAt } = {}) {
  let tablePromise = null;

  async function loadTable() {
    if (tablePromise) return await tablePromise;
    tablePromise = (async () => {
      const timeout = remainingTimeoutMs(2500, deadlineAt);
      if (timeout <= 0) return null;
      if (process.platform === "win32") {
        try {
          const { stdout } = await execFileAsync("netstat", ["-ano"], {
            encoding: "utf8",
            timeout,
            windowsHide: true,
            maxBuffer: 4 * 1024 * 1024,
          });
          return parseNetstatListeners(stdout);
        } catch {
          return null;
        }
      }
      try {
        const { stdout } = await execFileAsync("ss", ["-H", "-ltnp"], {
          encoding: "utf8",
          timeout,
          maxBuffer: 4 * 1024 * 1024,
        });
        const portToPids = new Map();
        for (const line of stdout.split(/\r?\n/)) {
          const match = /(?:127\.0\.0\.1|0\.0\.0\.0|\[::1\]|\[::\]|\*):(\d+)\b.*pid=(\d+)/.exec(line);
          if (!match) continue;
          const port = Number(match[1]);
          const pid = Number(match[2]);
          if (!Number.isInteger(port) || !Number.isSafeInteger(pid) || pid <= 0) continue;
          if (!portToPids.has(port)) portToPids.set(port, new Set());
          portToPids.get(port).add(pid);
        }
        return portToPids;
      } catch {
        return null;
      }
    })();
    return await tablePromise;
  }

  return async function verifyListener(port, expectedPids) {
    const validPids = (Array.isArray(expectedPids) ? expectedPids : [expectedPids])
      .filter((pid) => Number.isSafeInteger(pid) && pid > 0);
    if (!validPids.length) {
      return { verified: false, reason: "missing_listener_pid" };
    }
    const table = await loadTable();
    if (!table) {
      return { verified: false, reason: "listener_table_unavailable" };
    }
    const owners = table.get(port);
    if (!owners || owners.size === 0) {
      return { verified: false, reason: "listener_port_not_found" };
    }
    for (const pid of validPids) {
      if (owners.has(pid)) {
        return { verified: true, reason: null };
      }
    }
    return { verified: false, reason: "listener_pid_mismatch" };
  };
}

export async function probeGateway({
  rawConfig,
  timeoutMs = 3000,
  maxBytes = DEFAULT_MAX_BODY_BYTES,
  deadlineAt,
  fetchImpl,
} = {}) {
  if (!rawConfig) {
    return {
      status: "SKIPPED",
      reason: "gateway_config_not_found",
      sessionWritesHeld: null,
      checks: {},
    };
  }

  const port = Number(process.env.AGENT_POCKET_PORT ?? rawConfig.port ?? 8899);
  if (!Number.isInteger(port) || port < 1 || port > 65535) {
    return {
      status: "BROKEN",
      brokenLayer: "gateway.config_port",
      action: "Configure a valid loopback port (1-65535) in gateway.json",
      sessionWritesHeld: null,
      checks: { configPort: "BROKEN" },
    };
  }

  const appKey = typeof rawConfig.appKey === "string" ? rawConfig.appKey : "";
  if (!appKey) {
    return {
      status: "BROKEN",
      brokenLayer: "gateway.config_auth",
      action: "Ensure appKey is present in gateway.json before probing /api/health",
      port,
      sessionWritesHeld: null,
      checks: { configAuth: "BROKEN" },
    };
  }

  let healthRes;
  try {
    healthRes = await requestLoopbackJson(`http://127.0.0.1:${port}/api/health?readonly=1`, {
      method: "GET",
      headers: { "X-Pocket-App-Key": appKey },
      timeoutMs,
      maxBytes,
      deadlineAt,
      fetchImpl,
    });
  } catch (error) {
    const timedOut = error?.name === "AbortError" || error?.name === "TimeoutError" || error?.code === "ETIMEDOUT";
    const tooLarge = error?.code === "MAX_BYTES_EXCEEDED";
    return {
      status: tooLarge ? "BROKEN" : "DEGRADED",
      port,
      sessionWritesHeld: null,
      ...(tooLarge
        ? {
            brokenLayer: "gateway.health_oversize",
            action: "Inspect /api/health payload size",
          }
        : {
            degradedTo: "gateway.loopback_offline",
            missingEvidence: [timedOut ? "loopback /api/health timed out" : "loopback /api/health unreachable"],
          }),
      errorKind: timedOut ? "timeout" : (error?.code ?? error?.name ?? "network_error"),
      checks: { reachability: tooLarge ? "BROKEN" : "DEGRADED" },
    };
  }

  if (healthRes.status !== 200) {
    return {
      status: "BROKEN",
      port,
      httpStatus: healthRes.status,
      sessionWritesHeld: null,
      brokenLayer: "gateway.health_http",
      action: `Verify loopback /api/health returned HTTP ${healthRes.status} (check appKey and gateway health route)`,
      checks: { reachability: "PASS", healthHttp: "BROKEN" },
    };
  }

  if (healthRes.jsonError) {
    return {
      status: "BROKEN",
      port,
      httpStatus: healthRes.status,
      sessionWritesHeld: null,
      brokenLayer: "gateway.health_json",
      action: "Inspect /api/health response serialization in gateway/http/server.mjs",
      checks: { reachability: "PASS", healthJson: "BROKEN" },
    };
  }

  const payload = healthRes.json;
  const missingFields = [];
  const safeVersion = sanitizeVersion(payload?.version);
  if (!payload || typeof payload !== "object" || Array.isArray(payload)) {
    missingFields.push("root_object");
  } else {
    if (payload.ok !== true) missingFields.push("ok");
    if (payload.app !== "agent-pocket-gateway") missingFields.push("app");
    if (!safeVersion) missingFields.push("version");
    if (typeof payload.gatewayId !== "string" || !payload.gatewayId.trim()) missingFields.push("gatewayId");
    if (typeof payload.sessionWritesHeld !== "boolean") missingFields.push("sessionWritesHeld");
    if (!payload.adapters || typeof payload.adapters !== "object" || Array.isArray(payload.adapters)) {
      missingFields.push("adapters");
    }
  }

  if (missingFields.length) {
    return {
      status: "BROKEN",
      port,
      httpStatus: healthRes.status,
      sessionWritesHeld: typeof payload?.sessionWritesHeld === "boolean" ? payload.sessionWritesHeld : null,
      brokenLayer: "gateway.health_contract",
      missingFields,
      action: "Restore required /api/health fields (ok, app, version, gatewayId, sessionWritesHeld, adapters)",
      checks: { reachability: "PASS", healthContract: "BROKEN" },
    };
  }

  const missingEvidence = [];
  const degradedLayers = [];
  let brokenLayer = null;
  let action = null;
  const recordBroken = (layer, act) => {
    if (!brokenLayer) {
      brokenLayer = layer;
      action = act;
    }
  };

  const adapterReadiness = {};
  let readyAdapterCount = 0;
  for (const [id, info] of Object.entries(payload.adapters)) {
    const ready = Boolean(info?.ready);
    if (ready) readyAdapterCount += 1;
    adapterReadiness[id] = { ready };
  }
  const adapterCount = Object.keys(adapterReadiness).length;

  const checks = {
    reachability: "PASS",
    healthContract: "PASS",
  };

  if (adapterCount === 0) {
    checks.adapterReadiness = "SKIPPED";
  } else if (readyAdapterCount === 0) {
    checks.adapterReadiness = "DEGRADED";
    missingEvidence.push("all configured adapters reported ready=false");
    degradedLayers.push("gateway.no_ready_adapters");
  } else {
    checks.adapterReadiness = "PASS";
  }

  // Read-only probe of /api/app/updates/current
  const otaConfigured = typeof rawConfig.appReleaseDirectory === "string" && rawConfig.appReleaseDirectory.trim().length > 0;
  try {
    const otaRes = await requestLoopbackJson(`http://127.0.0.1:${port}/api/app/updates/current`, {
      method: "GET",
      headers: { "X-Pocket-App-Key": appKey },
      timeoutMs,
      maxBytes,
      deadlineAt,
      fetchImpl,
    });
    if (otaRes.status === 200) {
      const ota = otaRes.json;
      if (
        !otaRes.jsonError &&
        ota &&
        typeof ota === "object" &&
        !Array.isArray(ota) &&
        ota.ok === true &&
        Number.isInteger(ota.versionCode) &&
        ota.versionCode > 0
      ) {
        checks.otaCurrent = { status: "PASS", versionCode: ota.versionCode };
      } else {
        checks.otaCurrent = { status: "BROKEN", httpStatus: 200 };
        recordBroken("gateway.ota_current_contract", "Inspect /api/app/updates/current response contract");
      }
    } else if (otaRes.status === 404) {
      if (otaConfigured) {
        checks.otaCurrent = { status: "DEGRADED", httpStatus: 404, coverage: "ota_current_missing" };
        missingEvidence.push("/api/app/updates/current returned 404 despite appReleaseDirectory configured");
        degradedLayers.push("gateway.ota_unavailable");
      } else {
        checks.otaCurrent = { status: "SKIPPED", configured: false, coverage: "ota_not_configured" };
      }
    } else {
      checks.otaCurrent = { status: "BROKEN", httpStatus: otaRes.status };
      recordBroken("gateway.ota_current_http", `Verify /api/app/updates/current returned HTTP ${otaRes.status}`);
    }
  } catch (error) {
    const timedOut = error?.name === "AbortError" || error?.name === "TimeoutError" || error?.code === "ETIMEDOUT";
    checks.otaCurrent = {
      status: "DEGRADED",
      errorKind: timedOut ? "timeout" : (error?.code ?? error?.name ?? "network_error"),
    };
    missingEvidence.push(timedOut ? "/api/app/updates/current timed out" : "/api/app/updates/current unreachable");
    degradedLayers.push("gateway.ota_unavailable");
  }

  // Honest documentRoots & handleReader coverage reporting
  if (Array.isArray(rawConfig.documentRoots) && rawConfig.documentRoots.length > 0) {
    const validStrings = rawConfig.documentRoots.filter((r) => typeof r === "string" && r.trim().length > 0);
    const existingRoots = validStrings.filter((r) => existsSync(r));
    if (existingRoots.length === validStrings.length && validStrings.length > 0) {
      checks.documentRoots = { status: "PASS", configuredCount: validStrings.length, existingCount: existingRoots.length };
    } else {
      checks.documentRoots = { status: "DEGRADED", configuredCount: validStrings.length, existingCount: existingRoots.length };
      missingEvidence.push("one or more configured documentRoots do not exist on disk");
      degradedLayers.push("gateway.document_roots_missing");
    }
  } else {
    checks.documentRoots = { status: "SKIPPED", coverage: "unverified_not_configured" };
  }

  checks.handleReader = { status: "SKIPPED", coverage: "unverified_readonly_probe" };

  const statusValues = [
    checks.reachability,
    checks.healthContract,
    checks.adapterReadiness,
    checks.otaCurrent.status,
    checks.documentRoots.status,
    checks.handleReader.status,
  ];
  const overallStatus = aggregateStatus(statusValues);

  return {
    status: overallStatus,
    port,
    httpStatus: 200,
    version: safeVersion,
    hostMode: typeof payload.hostMode === "string" ? sanitizeVersion(payload.hostMode) : null,
    sessionWritesHeld: payload.sessionWritesHeld,
    codexNativeControl: typeof payload.codexNativeControl === "boolean" ? payload.codexNativeControl : null,
    adapterCount,
    readyAdapterCount,
    adapters: adapterReadiness,
    ...(overallStatus === "DEGRADED" ? { degradedTo: degradedLayers[0] ?? "gateway.partial_degraded", missingEvidence } : {}),
    ...(overallStatus === "BROKEN" ? { brokenLayer, action, ...(missingEvidence.length ? { missingEvidence } : {}) } : {}),
    checks,
  };
}
