import { constants } from "node:fs";
import { access, readFile, readdir, stat } from "node:fs/promises";
import { connect } from "node:net";
import { join, normalize } from "node:path";
import { fileURLToPath } from "node:url";
import { HttpError, jsonUpstream, updateGatewayConfig } from "../../shared/common.mjs";
import { readQueuedInputs } from "./queued-inputs.mjs";

export const pocketInputPrefix = /^\[来自手机 AgentPocket · (P-[0-9A-Z]+)\]\n/;
const nativeService = "/exa.language_server_pb.LanguageServerService/";
export const nextInvocation = "MESSAGE_DELIVERY_STRATEGY_NEXT_INVOCATION";
export const validSessionId = /^[A-Za-z0-9_-]{8,128}$/;

export function workspaceKey(value) {
  if (typeof value !== "string" || !value) return;
  try {
    const path = normalize(value.startsWith("file:") ? fileURLToPath(value) : value).replace(/[\\/]+$/, "");
    return process.platform === "win32" ? path.toLowerCase() : path;
  } catch { return undefined; }
}

export function workspaceKeys(values) {
  return (Array.isArray(values) ? values : [values]).map(value =>
    workspaceKey(value?.workspaceFolderAbsoluteUri ?? value?.workspaceUri ?? value?.uri ?? value)).filter(Boolean);
}

export function windowOrder(a, b) {
  return b.connection.registeredAt - a.connection.registeredAt || a.connection.httpPort - b.connection.httpPort;
}

export function createNativeConnection(config, readWorkspace, clock = Date.now) {
  const sessions = config?.sessions instanceof Set ? config.sessions : new Set(config?.sessions ?? []);
  const hasRegistered = (id) => sessions.has(id);
  const discoverIdeSessions = config?.discoverIdeSessions !== false &&
    Boolean(config?.connectionFile || config?.daemonDirectory);
  const has = (id) => hasRegistered(id) ||
    (discoverIdeSessions && typeof id === "string" && validSessionId.test(id));
  const queueSnapshots = new Map();
  let lastViewCount = 0;

  function queuedInputs(id) {
    const cached = queueSnapshots.get(id);
    if (cached && cached.expires > Date.now()) return cached.value;
    const value = endpoint(id).then(connection => readQueuedInputs("http://127.0.0.1:" + connection.httpPort +
      nativeService + "StreamAgentStateUpdates", connection.csrfToken, id, pocketInputPrefix)).catch(() => []);
    queueSnapshots.delete(id);
    queueSnapshots.set(id, { value, expires: Date.now() + 2000 });
    if (queueSnapshots.size > 32) queueSnapshots.delete(queueSnapshots.keys().next().value);
    return value;
  }

  async function registerSession(id) {
    if (!validSessionId.test(id)) return;
    sessions.add(id);
    const configFile = config?.configFile;
    if (!configFile) return;
    updateGatewayConfig(configFile, (raw) => {
      raw.antigravityAgentApi ??= {};
      const list = raw.antigravityAgentApi.sessions ?? [];
      if (list.includes(id)) return false;
      raw.antigravityAgentApi.sessions = [...list, id];
      return true;
    });
  }

  async function executableReady() {
    if (!config?.executable) return false;
    try {
      await access(config.executable, constants.F_OK);
      return true;
    } catch {
      return false;
    }
  }

  const records = new Map();
  let directoryCache;
  let scan;
  let routing;

  const registrationStamp = info => info && [info.dev, info.ino, info.ctimeNs, info.mtimeNs, info.size].join(":");

  function processAlive(info) {
    if (!Number.isSafeInteger(info.pid)) return true;
    if (info.pid <= 0) return false;
    try { process.kill(info.pid, 0); return true; }
    catch (error) { return error?.code === "EPERM"; }
  }

  async function probe(info, daemon) {
    if (!processAlive(info)) return { ok: false, reason: "dead_pid" };
    const tcp = await new Promise(resolve => {
      const socket = connect({ host: "127.0.0.1", port: info.httpPort });
      const finish = result => { socket.destroy(); resolve(result); };
      socket.once("connect", () => finish("ok"));
      socket.once("error", () => finish("error"));
      socket.setTimeout(250, () => finish("timeout"));
    });
    if (tcp === "error") return { ok: false, reason: "tcp_refused" };
    if (tcp === "timeout") return { ok: false, reason: "tcp_timeout" };
    if (!daemon) return { ok: true };
    // A recycled PID and an open TCP port alone do not identify a Hub.
    let workspaceTimedOut = false;
    const workspace = await request(info, "GetWorkspaceInfos", {}, 1200).catch(error => {
      if (error?.code === "UPSTREAM_TIMEOUT") workspaceTimedOut = true;
      return undefined;
    });
    if (typeof workspace?.homeDirUri === "string" || typeof workspace?.homeDirPath === "string" ||
        Array.isArray(workspace?.workspaceInfos)) return { ok: true };
    if (workspaceTimedOut) return { ok: false, reason: "rpc_timeout" };
    let trajectoriesTimedOut = false;
    const response = await request(info, "GetAllCascadeTrajectories", { excludeSubtrajectories: true }, 1200).catch(error => {
      if (error?.code === "UPSTREAM_TIMEOUT") trajectoriesTimedOut = true;
      return undefined;
    });
    if (response?.trajectorySummaries != null && typeof response.trajectorySummaries === "object" &&
        !Array.isArray(response.trajectorySummaries)) return { ok: true };
    return { ok: false, reason: trajectoriesTimedOut ? "rpc_timeout" : "wrong_service" };
  }

  async function readEndpoint(file) {
    try {
      const metadata = await stat(file, { bigint: true });
      const stamp = registrationStamp(metadata);
      const previous = records.get(file);
      if (previous?.stamp === stamp && previous.expires > clock()) {
        if (previous.connection && !processAlive(previous.connection)) {
          previous.connection = undefined;
          previous.transientFailures = 0;
          previous.expires = clock() + 20000;
        }
        return previous.connection;
      }
      const prevVerified = previous?.stamp === stamp && previous.connection && processAlive(previous.connection)
        ? previous : undefined;
      const contents = await readFile(file, "utf8");
      const info = JSON.parse(contents.replace(/^\uFEFF/, ""));
      if (!Number.isInteger(info.httpPort) || info.httpPort < 1 || info.httpPort > 65535 ||
          typeof info.csrfToken !== "string" || !info.csrfToken || typeof info.lsVersion !== "string") return;
      const result = await probe(info, !config.connectionFile);
      if (prevVerified && records.get(file) !== prevVerified) return undefined;
      if (result.ok) {
        if (!processAlive(info)) {
          records.set(file, { stamp, connection: undefined, transientFailures: 0, expires: clock() + 20000 });
          return undefined;
        }
        const connection = { ...info, registeredAt: Number(metadata.mtimeMs) };
        records.set(file, { stamp, connection, transientFailures: 0, expires: clock() + 2500 });
        return connection;
      }
      const transient = result.reason === "rpc_timeout" || result.reason === "tcp_timeout";
      const aliveNow = transient ? processAlive(info) : false;
      if (transient && aliveNow && prevVerified && (prevVerified.transientFailures ?? 0) < 2) {
        records.set(file, {
          stamp,
          connection: prevVerified.connection,
          transientFailures: (prevVerified.transientFailures ?? 0) + 1,
          expires: clock() + 1500,
        });
        return prevVerified.connection;
      }
      records.set(file, {
        stamp,
        connection: undefined,
        transientFailures: 0,
        expires: clock() + (transient && aliveNow ? 1500 : 20000),
      });
      return undefined;
    } catch { return undefined; }
  }

  async function discover() {
    const location = config?.connectionFile || config?.daemonDirectory;
    if (!location) return [];
    const stamp = registrationStamp(await stat(location, { bigint: true }).catch(() => undefined));
    if (directoryCache?.expires > clock() && directoryCache.stamp === stamp &&
        directoryCache.available.every(processAlive)) return directoryCache.available;
    const files = config.connectionFile ? [location] : (await readdir(location).catch(() => []))
      .filter(name => /^hub_[0-9]+\.json$/.test(name)).map(name => join(location, name));
    const present = new Set(files);
    for (const file of records.keys()) if (!present.has(file)) records.delete(file);
    const pairs = await Promise.all(files.map(async file => [file, await readEndpoint(file)]));
    const ports = new Set();
    const available = [];
    const activeExpiries = [];
    for (const [file, connection] of pairs) {
      if (!connection || ports.has(connection.httpPort)) continue;
      const current = records.get(file);
      if (!current || current.connection !== connection || !processAlive(connection)) continue;
      ports.add(connection.httpPort);
      available.push(connection);
      activeExpiries.push(current.expires);
    }
    const nextExpire = available.length
      ? Math.min(clock() + 2500, ...activeExpiries)
      : clock() + 500;
    directoryCache = { stamp, available, expires: nextExpire };
    return available;
  }

  function endpoints() {
    scan ??= discover().finally(() => { scan = undefined; });
    return scan;
  }

  function owner(views, id) {
    const matching = views.filter(({ summaries }) => summaries && Object.hasOwn(summaries, id));
    if (matching.length < 2) return matching[0];
    const running = matching.filter(({ summaries }) => summaries[id]?.status === "CASCADE_RUN_STATUS_RUNNING");
    if (running.length === 1) return running[0];
    const target = workspaceKey(readWorkspace(id));
    const targets = target ? [target] : matching.flatMap(view => workspaceKeys(view.summaries[id]?.workspaces));
    const matchesWorkspace = view => Number(view.workspaces.some(path => targets.includes(path)));
    return matching.sort((a, b) => matchesWorkspace(b) - matchesWorkspace(a) ||
      (Number(b.summaries[id]?.stepCount) || 0) - (Number(a.summaries[id]?.stepCount) || 0) ||
      (Date.parse(b.summaries[id]?.lastModifiedTime) || 0) - (Date.parse(a.summaries[id]?.lastModifiedTime) || 0) ||
      windowOrder(a, b))[0];
  }

  async function endpoint(id) {
    const available = await endpoints();
    if (available.length === 1) return available[0];
    if (available.length > 1) {
      if (routing?.connections !== available) {
        const next = { connections: available, value: readSummaries(available).finally(() => {
          if (routing === next) routing = undefined;
        }) };
        routing = next;
      }
      const found = owner(await routing.value, id);
      if (found) return found.connection;
      throw new HttpError(503, "ANTIGRAVITY_BRIDGE_AMBIGUOUS", "请在原 Antigravity IDE 打开目标会话");
    }
    throw new HttpError(503, "ANTIGRAVITY_BRIDGE_OFFLINE", "请在 Antigravity IDE 打开目标会话");
  }

  async function validate(id, { requireTrajectory = false } = {}) {
    try {
      const connection = await endpoint(id);
      if (requireTrajectory && !(await trajectories(connection))?.[id]) {
        throw new HttpError(404, "SESSION_NOT_FOUND", "Antigravity IDE 中找不到该会话");
      }
      return connection;
    } catch (error) {
      if (error.code === "ANTIGRAVITY_BRIDGE_OFFLINE" && hasRegistered(id) && !config?.connectionFile && await executableReady()) return { mode: "cli" };
      throw error;
    }
  }

  function request(connection, method, data, timeout) {
    return jsonUpstream("http://127.0.0.1:" + connection.httpPort, nativeService + method, {
      data,
      headers: { "Connect-Protocol-Version": "1", "X-Codeium-Csrf-Token": connection.csrfToken },
      timeout,
    });
  }

  async function nativeRequest(connection, method, data, timeout) {
    try { return await request(connection, method, data, timeout); }
    catch (error) {
      if (error.status >= 500 || error.status === 401 || error.status === 403) {
        for (const [file, record] of records) {
          if (record.connection !== connection) continue;
          records.delete(file);
          directoryCache = undefined;
          invalidateSummary();
        }
      }
      throw error;
    }
  }

  async function trajectories(connection, excludeSubtrajectories = false) {
    const view = await nativeRequest(connection, "GetAllCascadeTrajectories", { excludeSubtrajectories }, 3500);
    return view?.trajectorySummaries;
  }

  async function windowWorkspaces(connection) {
    const paths = workspaceKeys(connection.workspaceUris ?? connection.workspace ?? connection.cwd);
    if (paths.length) return paths;
    const response = await nativeRequest(connection, "GetWorkspaceInfos", {}, 1500).catch(() => undefined);
    return workspaceKeys(response?.workspaceInfos);
  }

  function readSummaries(connections, excludeSubtrajectories = false) {
    return Promise.all(connections.map(async connection => {
      const [summaries, workspaces] = await Promise.all([trajectories(connection, excludeSubtrajectories).catch(() => undefined),
        connections.length > 1 ? windowWorkspaces(connection) : []]);
      return { connection, summaries, workspaces };
    }));
  }

  let snapshot;
  function invalidateSummary() {
    snapshot = undefined;
    routing = undefined;
  }

  function summarySnapshot(maxAge = 800) {
    if (!snapshot || Date.now() - snapshot.checkedAt >= maxAge) {
      const next = { checkedAt: Infinity, value: endpoints().then(readSummaries)
        .catch(() => []).then(views => { lastViewCount = views.length; return views; })
        .finally(() => { next.checkedAt = Date.now(); }) };
      snapshot = next;
    }
    return snapshot.value;
  }

  async function pinnedIds(stored) {
    const views = await summarySnapshot(0);
    const ids = new Set(stored);
    for (const { summaries } of views) for (const [id, summary] of Object.entries(summaries ?? {})) {
      if (summary?.annotations?.pinned === true) ids.add(id);
    }
    for (const id of ids) {
      const live = owner(views, id)?.summaries[id];
      if (live && (live.annotations?.pinned !== true || live.annotations.archived === true)) ids.delete(id);
    }
    return ids;
  }

  async function setPinned(id, pinned) {
    const connection = await endpoint(id);
    const before = (await trajectories(connection, false))?.[id];
    if (!before || before.annotations?.archived === true) {
      throw new HttpError(503, "ANTIGRAVITY_PIN_OWNER_UNAVAILABLE", "请在 Antigravity 桌面打开目标会话");
    }
    if ((before.annotations?.pinned === true) === pinned) return;
    const annotations = { pinned };
    if (pinned && before.annotations?.conversationGroupId) annotations.conversationGroupId = "";
    try {
      await nativeRequest(connection, "UpdateConversationAnnotations", {
        cascadeIds: [id], annotations, mergeAnnotations: true,
      }, 2200);
      const after = (await trajectories(connection, false))?.[id];
      if (after && (after.annotations?.pinned === true) === pinned) return;
      throw new HttpError(502, "ANTIGRAVITY_PIN_UNCONFIRMED", "Antigravity 置顶结果待核对，请刷新后重试");
    } finally {
      invalidateSummary();
    }
  }

  return {
    sessions, has, hasRegistered, registerSession, executableReady, endpoints, owner, endpoint,
    validate, nativeRequest, trajectories, readSummaries, summarySnapshot, pinnedIds, setPinned, queuedInputs,
    invalidateSummary,
    lastViewCount: () => lastViewCount,
    registeredIds: () => [...sessions],
  };
}
