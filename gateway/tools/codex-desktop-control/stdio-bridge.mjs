import { spawn } from "node:child_process";
import { randomUUID, timingSafeEqual } from "node:crypto";
import { readFile, realpath, rename, stat, unlink, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { relative, isAbsolute, join } from "node:path";
import { createInterface } from "node:readline";
import { DatabaseSync } from "node:sqlite";

const root = process.env.POCKET_PROBE_ROOT;
const threadKey = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
const relativeHome = relative(root, process.env.CODEX_HOME);
const production = process.env.POCKET_PROBE_MODE === "desktop";
if (!production && (!relativeHome || relativeHome.startsWith("..") || isAbsolute(relativeHome))) {
  throw new Error("isolated CODEX_HOME required");
}
const approved = new Set(production ? JSON.parse(await readFile(root + "/sessions.json", "utf8")) : []);
const createdFile = join(root, "created-sessions.json");
const created = new Set(production ? await readFile(createdFile, "utf8").then(JSON.parse).catch(error => {
  if (error.code === "ENOENT") return [];
  throw error;
}) : []);
for (const id of created) if (threadKey.test(id)) approved.add(id);
const verifiedThreads = new Set();
const configPath = process.env.POCKET_PROBE_GATEWAY_CONFIG;
let persistCreated = Promise.resolve();
const token = production ? (await readFile(root + "/bridge.auth", "utf8")).trim() : process.env.POCKET_PROBE_TOKEN;
if (!/^[a-f0-9]{64}$/.test(token ?? "")) throw new Error("missing isolated probe token");
const child = spawn(process.env.POCKET_PROBE_CODEX, process.argv.slice(2), { windowsHide: true, stdio: ["pipe", "pipe", "inherit"] });
const requestPrefix = "pocket-probe-" + randomUUID() + ":";
const pinProtocol = await import("../../adapters/codex/thread-pins.mjs").catch(error => {
  if (error.code !== "ERR_MODULE_NOT_FOUND") throw error;
});
const permitted = new Set(["thread/read", "thread/resume", "thread/turns/list", "thread/settings/update", "thread/settings/compare-update", "model/list", "turn/steer", "thread/start", "turn/start", "thread/queue/add", "thread/queue/start", "thread/queue/delete", "thread/archive", "thread/unarchive",
  "thread/compact/start", "skills/list", "turn/interrupt", "account/read", "account/rateLimits/read"]);
if (production) {
  if (configPath) permitted.add("thread/name/set");
  else permitted.delete("thread/start");
  permitted.delete("turn/start");
}
// Standalone installations predating the pending module keep their original desktop forwarding.
const { pendingOwner } = await import("../../adapters/codex/pending-owner.mjs").catch(error => {
  if (error.code === "ERR_MODULE_NOT_FOUND") return {};
  throw error;
});
// The original server request on this pipe establishes ownership for a newly opened desktop thread.
const callbacks = pendingOwner?.({ lane: "desktop", sessionKey: id => "codex:" + id, write: send,
  permitted: id => threadKey.test(id) });
const { permissionOwner, initialDesktopSettings } = await import("./permission-owner.mjs").catch(error => {
  if (error.code === "ERR_MODULE_NOT_FOUND") return {};
  throw error;
});
const permissionView = permissionOwner?.();
if (permissionView) {
  permitted.add("thread/permissions/read");
  permitted.add("thread/permissions/compare-update");
}
const goalProtocol = await import("../../adapters/codex/goal-command.mjs").catch(error => {
  if (error.code === "ERR_MODULE_NOT_FOUND") return undefined;
  throw error;
});
const turnActions = await import("../../adapters/codex/turn-actions.mjs").catch(error => {
  if (error.code !== "ERR_MODULE_NOT_FOUND") throw error;
});
const commands = await import("./command-packs.mjs").then(({ commandPacks }) => commandPacks(root)).catch(error => {
  if (error.code !== "ERR_MODULE_NOT_FOUND") throw error;
});
const goalConflicts = new Set(["thread/goal/set", "thread/goal/clear", "thread/resume", "thread/revert", "thread/rollback",
  "thread/settings/update", "thread/settings/compare-update", "thread/permissions/compare-update",
  "thread/queue/start", "turn/start", "thread/compact/start", "thread/archive"]);
const noThread = new Set(["model/list", "account/read", "account/rateLimits/read"]);
const pending = new Map();
const historyWrites = new Map();
const desktopThreadWrites = new Map();
const isThreadWrite = method => typeof method === "string" &&
  /^(?:thread|turn)\//.test(method) && !/\/(?:read|list|get)$/.test(method);
let turnQueueAvailable = false;
let historyRevertAvailable = false;
let goalClearAvailable = false;
const gatewaySubmissions = new Map();
const newPermissionThreads = new Set();
const modelWrites = new Map();
const goalWrites = new Set();
const desktopSettingsRequests = new Map();
const partialReplies = new Map();
const activeCompactions = new Map();

function trackCompaction(method, params) {
  const { threadId, turnId, item, turn } = params ?? {};
  if (!threadKey.test(threadId ?? "")) return;
  const previous = activeCompactions.get(threadId);
  const id = turnId ?? turn?.id ?? previous?.turnId;
  if (!threadKey.test(id ?? "")) return;
  const observed = /^contextCompaction$/i.test(item?.type);
  const started = observed && method === "item/started";
  const finished = (observed && method === "item/completed") || method === "thread/compacted";
  const ended = ["turn/completed", "turn/failed", "turn/aborted"].includes(method);
  if (!started && !finished && !ended) return;
  if (previous && previous.turnId !== id && !started && previous.compaction.state === "active") return;
  const now = new Date().toISOString();
  const current = previous?.turnId === id ? previous.compaction : undefined;
  if (current?.state === "active" && observed && item.id && !current.eventId.endsWith("-" + item.id) && finished) return;
  if (ended && current?.state !== "active") return;
  const eventId = "cx-cp-" + id + "-" + (item?.id ?? "thread");
  if (started && current?.eventId === eventId && current.state !== "active") return;
  const failed = (ended && (method !== "turn/completed" || ["failed", "interrupted"].includes(turn?.status))) ||
    (finished && ["failed", "interrupted"].includes(item?.status));
  const compaction = {
    source: "codex.bridge", trigger: "unknown",
    eventId: started ? eventId : current?.eventId ?? eventId,
    startedAt: started ? now : current?.startedAt,
    state: started ? "active" : failed ? "failed" : "completed",
    ...(!started && { completedAt: current?.completedAt ?? now }),
  };
  activeCompactions.delete(threadId);
  activeCompactions.set(threadId, { turnId: id, compaction });
  if (activeCompactions.size > 64) activeCompactions.delete(activeCompactions.keys().next().value);
}
const trace = [];
const nativeNotifications = [];
let initialized = false;
let serial = 0;
const readyFile = root + "/bridge-ready.json";
const peerFile = root + "/bridge-peer-" + process.pid + ".json";
const readyGuardMs = Math.max(50, Number(process.env.POCKET_PROBE_READY_GUARD_MS) || 15000);
let readyMarker;
let publishedReady = false;
let publishedPeer = false;
let readyGuardTimer;
let readyWrite = Promise.resolve();
let peerWrite = Promise.resolve();
let exiting = false;

function pidAlive(pid) {
  if (!Number.isInteger(pid) || pid <= 0) return false;
  try { process.kill(pid, 0); return true; }
  catch (error) { return error.code === "EPERM"; }
}

function writePeerMarker() {
  peerWrite = peerWrite.catch(() => {}).then(async () => {
    if (exiting || !initialized || !server.listening) return;
    const addr = server.address();
    if (!addr || typeof addr !== "object") return;
    const marker = JSON.stringify({ port: addr.port, pid: process.pid, nativePid: child.pid, liveReplyVersion: 1 });
    const draft = peerFile + "." + randomUUID();
    try {
      await writeFile(draft, marker);
      if (exiting) {
        await unlink(draft).catch(() => {});
        return;
      }
      publishedPeer = true;
      await rename(draft, peerFile);
    } catch {
      await unlink(draft).catch(() => {});
    }
  });
  return peerWrite;
}

function writeReadyMarker() {
  readyWrite = readyWrite.catch(() => {}).then(async () => {
    if (exiting || !initialized || !server.listening) return;
    const addr = server.address();
    if (!addr || typeof addr !== "object") return;
    const marker = JSON.stringify({ port: addr.port, pid: process.pid, nativePid: child.pid, liveReplyVersion: 1 });
    const draft = readyFile + "." + process.pid + "." + randomUUID();
    try {
      await writeFile(draft, marker);
      if (exiting) {
        await unlink(draft).catch(() => {});
        return;
      }
      readyMarker = marker;
      publishedReady = true;
      await rename(draft, readyFile);
    } catch {
      await unlink(draft).catch(() => {});
    }
  });
  return readyWrite;
}

async function isHolderHealthy(current) {
  if (!Number.isInteger(current?.port) || current.port < 1 || current.port > 65535) return false;
  if (current?.pid !== undefined && !pidAlive(current.pid)) return false;
  if (current?.nativePid !== undefined && !pidAlive(current.nativePid)) return false;
  try {
    const response = await fetch("http://127.0.0.1:" + current.port + "/status", {
      headers: { "X-Pocket-Probe": token },
      redirect: "error",
      signal: AbortSignal.timeout(400),
    });
    if (!response.ok) return false;
    const status = await response.json();
    return status?.initialized === true;
  } catch {
    return false;
  }
}

async function healReadyMarker() {
  if (exiting || !initialized || !server.listening) return;
  const addr = server.address();
  if (!addr || typeof addr !== "object") return;
  void writePeerMarker();
  let current;
  try {
    current = JSON.parse(await readFile(readyFile, "utf8"));
  } catch {
    return writeReadyMarker();
  }
  if (current?.pid === process.pid && current?.nativePid === child.pid && current?.port === addr.port) return;
  if (!(await isHolderHealthy(current))) return writeReadyMarker();
}

function activateReady() {
  if (exiting || !initialized || !server.listening) return;
  void healReadyMarker().catch(() => {});
  if (!readyGuardTimer) {
    readyGuardTimer = setInterval(() => { void healReadyMarker().catch(() => {}); }, readyGuardMs);
    readyGuardTimer.unref();
  }
}

const writes = new Map();
function retainReply(snapshot) {
  const target = root + "/previous-reply-" + snapshot.threadId + ".json";
  const run = (writes.get(target) ?? Promise.resolve()).catch(() => {}).then(async () => {
    const before = await readFile(target, "utf8").then(JSON.parse).catch(error => {
      if (error.code === "ENOENT") return { items: [] };
      throw error;
    });
    const items = new Map(before.items.map(x => [JSON.stringify([x.turnId, x.itemId]), x]));
    for (const row of snapshot.items) {
      const key = JSON.stringify([row.turnId, row.itemId]);
      const existing = items.get(key);
      if (!existing || existing.text.length < row.text.length) items.set(key, row);
    }
    const pending = target + ".tmp";
    await writeFile(pending, JSON.stringify({ threadId: snapshot.threadId, items: [...items.values()].slice(-64) }));
    await rename(pending, target);
  });
  writes.set(target, run);
  void run.finally(() => { if (writes.get(target) === run) writes.delete(target); }).catch(() => {});
  return run;
}

function desktopOutput(line) { process.stdout.write(line + "\n"); }
function send(packet) { child.stdin.write(JSON.stringify(packet) + "\n"); }

function desktopInput(line) {
  let value;
  try { value = JSON.parse(line); } catch {}
  if (typeof value?.method === "string" && trace.length < 140) trace.push(value.method);
  forwardDesktopInput(line, value);
}

function forwardDesktopInput(line, packet) {
  if (callbacks?.desktopReply(packet)) return;
  const threadId = packet?.params?.threadId;
  if (["string", "number"].includes(typeof packet?.id)) {
    if (threadKey.test(threadId ?? "") && isThreadWrite(packet.method)) {
      const history = historyWrites.get(threadId);
      if (history) { history.push({ line, packet }); return; }
      desktopThreadWrites.set(packet.id, threadId);
    }
    if (goalConflicts.has(packet.method) && threadKey.test(threadId ?? "")) {
      const locked = modelWrites.get(threadId);
      if (locked) { locked.push({ line, packet }); return; }
      desktopSettingsRequests.set(packet.id, { threadId, method: packet.method });
    } else if (packet.method === "thread/start") {
      desktopSettingsRequests.set(packet.id, { method: packet.method });
    }
  }
  child.stdin.write(line + "\n");
}

// Older standalone bridges have no contracts directory. Keep explicit
// workspaces working there, without inventing a second project matcher.
const { workspaceProject } = await import("../../contracts/document-roots.mjs").catch(error => {
  if (error.code === "ERR_MODULE_NOT_FOUND") return {};
  throw error;
});

function validThreadConfig(config) {
  if (config === null || typeof config !== "object" || Object.getPrototypeOf(config) !== Object.prototype) return false;
  const keys = Object.keys(config);
  return keys.length > 0 && keys.every(key => {
    if (key === "model_reasoning_effort") return ["none", "minimal", "low", "medium", "high", "xhigh", "max", "ultra"].includes(config[key]);
    if (key !== "model_context_window" && key !== "model_auto_compact_token_limit") return false;
    const value = config[key];
    return Number.isSafeInteger(value) && value >= (key === "model_context_window" ? 4096 : 1024) && value <= 10_000_000;
  }) && !(config.model_auto_compact_token_limit > config.model_context_window);
}

async function createParams(input) {
  if (!input || Object.keys(input).some(key => !["cwd", "model", "ephemeral", "approvalPolicy", "sandbox", "config", "modelProvider", "historyMode"].includes(key))
      || (input.historyMode !== undefined && !["paginated", "legacy"].includes(input.historyMode))
      || (input.modelProvider !== undefined && (typeof input.modelProvider !== "string" || !/^[\w.-]{1,120}$/.test(input.modelProvider)))
      || input.ephemeral !== false || (input.cwd !== undefined && (typeof input.cwd !== "string" || !isAbsolute(input.cwd)))) return;
  const config = JSON.parse((await readFile(configPath, "utf8")).replace(/^\uFEFF/, ""));
  const roots = (config.defaultWorkspaces ?? []).filter(path => typeof path === "string" && isAbsolute(path));
  const cwd = input.cwd ?? roots[0];
  if (!cwd) return;
  const actual = await realpath(cwd);
  const authorized = await Promise.all(roots.map(path => realpath(path).catch(() => undefined)));
  // Resolve junctions and symlinks before applying the explicitly configured workspace boundary.
  const registered = authorized.some(path => {
    if (!path) return false;
    const child = relative(path, actual);
    return child === "" || (!isAbsolute(child) && child !== ".." && !/^\.\.[/\\]/.test(child));
  });
  if (!registered) {
    const opts = { platform: process.platform };
    // Neither a path outside a project nor a junction out of one can
    // acquire project status by resolving to a different directory.
    if (!workspaceProject?.(config, cwd, opts) || !workspaceProject(config, actual, opts) ||
        relative(cwd, actual) !== "") return;
  }
  if (!(await stat(actual)).isDirectory()) return;
  return { ...input, cwd: actual };
}

async function childOutput(line) {
  let value;
  try { value = JSON.parse(line); } catch { desktopOutput(line); return; }
  callbacks?.packet(value);
  const request = pending.get(value.id) ?? desktopSettingsRequests.get(value.id);
  permissionView?.packet(value, request?.method);
  trackCompaction(value.method, value.params);
  const { threadId, turnId, itemId, delta } = value.params ?? {};
  // Desktop can start an item before the phone verifies ownership of the thread.
  // Keep its prefix in bounded process memory; the reader authorizes at lookup.
  const prunePartialReplies = (targetThread, targetTurn, keepItemId) => {
    for (const [entryKey, entry] of partialReplies) {
      if (entry.threadId === targetThread && entry.turnId === targetTurn && entry.itemId !== keepItemId) {
        partialReplies.delete(entryKey);
      }
    }
  };
  const item = value.params?.item;
  if (value.method === "item/started" && item?.type === "agentMessage" && threadKey.test(threadId ?? "") &&
      threadKey.test(turnId ?? "") && typeof item.id === "string") {
    prunePartialReplies(threadId, turnId, item.id);
    const key = JSON.stringify([threadId, turnId, item.id]);
    partialReplies.set(key, { threadId, turnId, itemId: item.id, text: typeof item.text === "string" ? item.text.slice(0, 32000) : "",
      phase: item.phase, fromStart: true, at: new Date().toISOString() });
    if (partialReplies.size > 64) partialReplies.delete(partialReplies.keys().next().value);
  } else if (value.method === "item/agentMessage/delta" && threadKey.test(threadId ?? "") && threadKey.test(turnId ?? "") && typeof itemId === "string" && typeof delta === "string") {
    const key = JSON.stringify([threadId, turnId, itemId]);
    const previous = partialReplies.get(key);
    partialReplies.set(key, { ...previous, threadId, turnId, itemId, text: ((previous?.text ?? "") + delta).slice(0, 32000), at: previous?.at ?? new Date().toISOString() });
    if (partialReplies.size > 64) partialReplies.delete(partialReplies.keys().next().value);
  } else if (value.method === "item/completed" && value.params?.item?.type === "agentMessage") {
    partialReplies.delete(JSON.stringify([threadId, turnId, value.params.item.id]));
  } else if ((value.method === "item/started" || value.method === "item/completed") && item?.type === "userMessage" &&
      threadKey.test(threadId ?? "") && threadKey.test(turnId ?? "")) {
    prunePartialReplies(threadId, turnId);
  } else if (["turn/completed", "turn/failed", "turn/aborted"].includes(value.method)) {
    const endedTurn = turnId ?? value.params?.turn?.id;
    if (threadKey.test(threadId ?? "") && threadKey.test(endedTurn ?? "")) {
      prunePartialReplies(threadId, endedTurn);
    }
  }
  if (typeof value.id === "string" && value.id.startsWith(requestPrefix)) {
    const reply = pending.get(value.id);
    if (reply) {
      pending.delete(value.id);
      clearTimeout(reply.timer);
      if (reply.resolve) { reply.resolve(value); return; }
      if (reply.queueMethod === "thread/queue/add" && typeof value.result?.queuedSubmission?.id === "string") {
        gatewaySubmissions.set(value.result.queuedSubmission.id, reply.queueThread);
        if (gatewaySubmissions.size > 128) gatewaySubmissions.delete(gatewaySubmissions.keys().next().value);
      } else if ((reply.queueMethod === "thread/queue/start" && value.result?.turn?.id) ||
                 (reply.queueMethod === "thread/queue/delete" && value.result?.deleted === true)) {
        gatewaySubmissions.delete(reply.queueTicket);
      }
      const createdId = reply.create && value.result?.thread?.id;
      if (typeof createdId === "string" && threadKey.test(createdId)) {
        verifiedThreads.add(createdId);
        approved.add(createdId);
        created.add(createdId);
        persistCreated = persistCreated.catch(() => {}).then(async () => {
          await writeFile(createdFile + ".tmp", JSON.stringify([...created]));
          await rename(createdFile + ".tmp", createdFile);
        });
        try { await persistCreated; }
        catch {
          reply.res.writeHead(507).end();
          return;
        }
        if (reply.syncCreatedPermissions && initialDesktopSettings) {
          newPermissionThreads.add(createdId);
          if (newPermissionThreads.size > 128) newPermissionThreads.delete(newPermissionThreads.values().next().value);
        }
      }
      // Naming creates the durable rollout while a just-started thread may still be transient.
      if (reply.method === "thread/name/set" && value.result && newPermissionThreads.delete(reply.queueThread)) {
        const threadId = reply.queueThread;
        const resumed = await childRpc("thread/resume", { threadId, excludeTurns: true }, Date.now() + 800);
        const settings = initialDesktopSettings(resumed?.result, threadId);
        if (settings) desktopOutput(JSON.stringify(settings));
      }
      if (reply.snapshot && value.result?.turnId === reply.snapshot.turnId) {
        try { await retainReply(reply.snapshot); }
        catch {
          reply.res.writeHead(503).end();
          return;
        }
        for (const row of reply.snapshot.items) {
          const key = JSON.stringify([row.threadId, row.turnId, row.itemId]);
          if (partialReplies.get(key)?.text === row.text) partialReplies.delete(key);
        }
      }
      if (reply.checkpoint) await unlink(reply.checkpoint).catch(() => {});
      reply.res.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify(value));
    }
    return;
  }
  if (Object.hasOwn(value, "result") || Object.hasOwn(value, "error")) {
    desktopSettingsRequests.delete(value.id);
    desktopThreadWrites.delete(value.id);
  }
  if (!initialized && (value.result?.userAgent || value.result?.platformFamily) && trace.includes("initialize")) {
    initialized = true;
    activateReady();
    void detectHistoryProtocol();
    if (typeof goalProtocol?.confirmedGoalClear === "function") {
      void recognizesThreadMethod("thread/goal/clear").then(supported => { goalClearAvailable = supported; });
    }
  }
  if (typeof value.method === "string" && value.id === undefined && nativeNotifications.length < 100)
    nativeNotifications.push(value.method);
  desktopOutput(line);
}

function childRpc(method, params, deadline, queueThread) {
  return new Promise(resolve => {
    if (Date.now() >= deadline) { resolve(undefined); return; }
    const id = requestPrefix + ++serial;
    const timer = setTimeout(() => {
      pending.delete(id);
      resolve(undefined);
    }, deadline - Date.now());
    pending.set(id, { timer, resolve, method, queueThread });
    send({ id, method, params });
  });
}

async function recognizesThreadMethod(method) {
  // Required parameters are omitted so these protocol probes cannot select a thread.
  const reply = await childRpc(method, {}, Date.now() + 4800);
  return [-32600, -32602].includes(reply?.error?.code) && /missing field .threadId./i.test(reply.error.message ?? "");
}

async function detectHistoryProtocol() {
  if (!turnActions) return;
  [turnQueueAvailable, historyRevertAvailable] = await Promise.all([
    recognizesThreadMethod("thread/queue/list"), recognizesThreadMethod("thread/revert"),
  ]);
  if (turnQueueAvailable) permitted.add("thread/queue/list");
  if (turnQueueAvailable && historyRevertAvailable) permitted.add("thread/revert");
}

async function checkHistoryRevert(res, { threadId, beforeTurnId, expectedHeadTurnId }) {
  const reply = value => res.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify(value));
  if (historyWrites.has(threadId) || modelWrites.has(threadId) ||
      [...desktopThreadWrites.values()].includes(threadId) ||
      [...pending.values()].some(request => request.queueThread === threadId && isThreadWrite(request.method))) {
    reply({ error: { code: "TURN_CHANGED" } });
    return;
  }
  const waiting = [];
  historyWrites.set(threadId, waiting);
  const deadline = Date.now() + 4800;
  const call = async (method, params) => {
    const packet = await childRpc(method, params, deadline, threadId);
    if (!packet || packet.error) throw new Error("Native history request failed");
    return packet.result;
  };
  try {
    reply({ result: await turnActions.revertCodexHistory(call, threadId, expectedHeadTurnId, beforeTurnId,
      () => waiting.length > 0) });
  } catch (error) {
    reply({ error: { code: error.code === "TURN_CHANGED" ? error.code : "ROLLBACK_UNCONFIRMED" } });
  } finally {
    historyWrites.delete(threadId);
    for (const { line, packet } of waiting) forwardDesktopInput(line, packet);
  }
}

async function checkModelWrite(res, params) {
  const values = params?.expected;
  if (!threadKey.test(params?.threadId ?? "") || !values ||
      Object.keys(params).some(key => !["threadId", "expected", "model", "effort"].includes(key)) ||
      Object.keys(values).some(key => !["model", "effort", "provider"].includes(key)) ||
      ![params.model, values.model].every(value => typeof value === "string" && value.length > 0 && value.length <= 160) ||
      ![params.effort, values.effort, values.provider].every(value => value === null || (typeof value === "string" && value.length <= 160))) {
    res.writeHead(422).end();
    return;
  }
  const { threadId, model, effort } = params;
  const sendResult = value => res.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify(value));
  if (modelWrites.has(threadId) || [...desktopSettingsRequests.values()].some(request => request.threadId === threadId)) {
    sendResult({ error: { code: "MODEL_SETTINGS_CHANGED" } });
    return;
  }
  const waiting = [];
  modelWrites.set(threadId, waiting);
  const deadline = Date.now() + 4800;
  const read = async () => {
    const observed = (await childRpc("thread/read", { threadId, includeTurns: false }, deadline))?.result?.thread;
    return observed?.id === threadId && ["idle", "active"].includes(observed.status?.type) ? observed : undefined;
  };
  try {
    const before = await read();
    if (!before || before.model !== values.model || (before.reasoningEffort ?? null) !== values.effort ||
        (before.modelProvider ?? null) !== values.provider) {
      sendResult({ error: { code: "MODEL_SETTINGS_CHANGED" } });
      return;
    }
    const updated = await childRpc("thread/settings/update", { threadId, model, effort }, deadline);
    const after = updated && !updated.error && Object.hasOwn(updated, "result") ? await read() : undefined;
    if (!after || after.model !== model || (after.reasoningEffort ?? null) !== effort ||
        (after.modelProvider ?? null) !== values.provider) {
      sendResult({ error: { code: "MODEL_SETTINGS_UNCONFIRMED" } });
      return;
    }
    sendResult({ result: { thread: after } });
  } finally {
    modelWrites.delete(threadId);
    for (const { line, packet } of waiting) forwardDesktopInput(line, packet);
  }
}

function hasStoredGoal(threadId) {
  const home = process.env.CODEX_HOME;
  if (!home) return false;
  let db;
  try {
    db = new DatabaseSync(join(home, "goals_1.sqlite"), { readOnly: true });
    db.exec("PRAGMA busy_timeout=20");
    const row = db.prepare("SELECT objective FROM thread_goals WHERE thread_id=?").get(threadId);
    return typeof row?.objective === "string";
  } catch {
    return false;
  } finally {
    try { db?.close(); } catch {}
  }
}

async function resumeGoalThread(threadId, deadline) {
  const ready = thread => thread?.id === threadId && ["idle", "active"].includes(thread.status?.type);
  const resumed = await childRpc("thread/resume", { threadId, excludeTurns: true }, deadline, threadId);
  if (!resumed || resumed.error) return undefined;
  if (ready(resumed.result?.thread)) return resumed.result.thread;
  const reloaded = await childRpc("thread/read", { threadId, includeTurns: false }, deadline);
  return ready(reloaded?.result?.thread) ? reloaded.result.thread : undefined;
}

async function controlGoal(res, method, params, handlers) {
  const create = method === "thread/goal/create";
  const clear = method === "thread/goal/clear-checked";
  const write = create || clear;
  const { threadId, objective } = params ?? {};
  const keys = create ? ["threadId", "objective"] : ["threadId"];
  if (!params || typeof params !== "object" || Array.isArray(params) ||
      typeof threadId !== "string" || !threadKey.test(threadId) ||
      Object.keys(params).some(key => !keys.includes(key)) ||
      (create && !goalProtocol.validGoalObjective(objective))) {
    res.writeHead(422).end();
    return;
  }
  const reply = value => res.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify(value));
  const reject = code => reply({ error: { code } });
  if (write && (historyWrites.has(threadId) || modelWrites.has(threadId) ||
      [...desktopSettingsRequests.values()].some(request => request.threadId === threadId) ||
      [...pending.values()].some(request => request.queueThread === threadId && goalConflicts.has(request.method)))) {
    reject("CODEX_GOAL_BUSY");
    return;
  }
  const waiting = [];
  if (write) {
    modelWrites.set(threadId, waiting);
    goalWrites.add(threadId);
  }
  try {
    const deadline = Date.now() + 4800;
    const nativeRead = await childRpc("thread/read", { threadId, includeTurns: false }, deadline);
    let thread = nativeRead?.result?.thread;
    const isLoaded = value => value?.id === threadId && ["idle", "active"].includes(value.status?.type);
    const notLoaded = thread?.id === threadId && thread.status?.type === "notLoaded";
    if (!isLoaded(thread) && !(notLoaded && permitted.has("thread/resume"))) {
      reject("CODEX_GOAL_UNAVAILABLE");
      return;
    }
    if (write && notLoaded) {
      thread = await resumeGoalThread(threadId, deadline);
      if (!isLoaded(thread)) {
        reject("CODEX_GOAL_UNAVAILABLE");
        return;
      }
    }
    let canSet = false;
    const readGoal = async () => {
      const current = await childRpc("thread/goal/get", { threadId }, deadline);
      canSet = current?.result?.goal === null;
      return current;
    };
    if (method === "thread/goal/clear-status") {
      const packet = await readGoal();
      if (packet?.result !== undefined) {
        reply({ result: { canClear: Boolean(packet.result?.goal && goalProtocol.validGoalSnapshot(packet.result, threadId)) } });
        return;
      }
      reply({ result: { canClear: Boolean(notLoaded && hasStoredGoal(threadId)) } });
      return;
    }
    if (clear) {
      reply(await goalProtocol.confirmedGoalClear(threadId, readGoal, () => childRpc(
        "thread/goal/clear", { threadId, origin: "user" }, deadline)));
      return;
    }
    let submitted = false;
    const setGoal = () => {
      if (!write || submitted || !canSet || thread.status.type !== "idle") throw new Error("Goal write unavailable");
      submitted = true;
      return childRpc("thread/goal/set", { threadId, objective: objective.trim(), status: "active", origin: "user" }, deadline);
    };
    reply(await handlers.goal({ thread, objective, readGoal, setGoal }));
  } catch {
    reject("CODEX_GOAL_UNCONFIRMED");
  } finally {
    if (write) {
      goalWrites.delete(threadId);
      modelWrites.delete(threadId);
      for (const { line, packet } of waiting) forwardDesktopInput(line, packet);
    }
  }
}

const server = createServer(async (req, res) => {
  const key = String(req.headers["x-pocket-probe"] ?? "");
  if (!/^[a-f0-9]{64}$/.test(key) || !timingSafeEqual(Buffer.from(key), Buffer.from(token))) {
    res.writeHead(401).end(); return;
  }
  if (req.method === "GET" && req.url === "/status") {
    const pack = await commands?.snapshot();
    res.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify({
      initialized, ...(pinProtocol && { pinVersion: 1 }), canCreate: production && permitted.has("thread/start"),
      canResetSession: production && permitted.has("thread/start"),
      canCreateConfig: production && permitted.has("thread/start"),
      canResumeConfig: permitted.has("thread/resume"),
      canArchive: production && permitted.has("thread/archive") && permitted.has("thread/unarchive"),
      canInterrupt: production && permitted.has("turn/interrupt"), canCheckModelWrite: true,
      canResumeThread: permitted.has("thread/resume"),
      canReadTurnQueue: permitted.has("thread/queue/list"),
      canRevertHistory: permitted.has("thread/revert"),
      ...(permitted.has("thread/revert") && { turnRevertVersion: 2 }),
      ...(permissionView && { permissionSettingsVersion: 1 }),
      canCompact: permitted.has("thread/compact/start"),
      ...(pack && { commandPackAbi: 2, commandPackRevision: pack.id, commandPackError: pack.error,
        ...(pack.definitions && { commandCatalog: pack.definitions }) }),
      ...(goalProtocol && pack?.module.goalCommandVersion === 1 && { goalCommandVersion: 1 }),
      ...(goalClearAvailable && { goalClearVersion: 1 }),
      canListSkills: permitted.has("skills/list"), canAnswerPending: Boolean(callbacks),
      methods: trace, notifications: nativeNotifications,
    }));
    return;
  }
  const url = new URL(req.url, "http://127.0.0.1");
  if (req.method === "GET" && url.pathname === "/live-reply") {
    const threadId = url.searchParams.get("threadId"), turnId = url.searchParams.get("turnId");
    if (!threadKey.test(threadId ?? "") || !threadKey.test(turnId ?? "")) { res.writeHead(400).end(); return; }
    if (!initialized || production && !approved.has(threadId)) { res.writeHead(403).end(); return; }
    const event = activeCompactions.get(threadId);
    const latest = url.searchParams.get("latestCompaction") === "1";
    const compaction = event && (event.turnId === turnId || latest) ? event.compaction : undefined;
    const items = [...partialReplies.values()].filter(row => row.threadId === threadId && row.turnId === turnId && row.fromStart && row.text)
      .map(({ itemId, text, at, phase }) => ({ itemId, text, at, phase }));
    res.writeHead(200, { "content-type": "application/json", "cache-control": "no-store" })
      .end(JSON.stringify({ threadId, turnId, items, compaction }));
    return;
  }
  if (!production && req.method === "GET" && url.pathname === "/previous-reply") {
    const id = url.searchParams.get("threadId");
    if (!threadKey.test(id ?? "")) { res.writeHead(400).end(); return; }
    const saved = await readFile(root + "/previous-reply-" + id + ".json", "utf8").catch(error => {
      if (error.code === "ENOENT") return undefined;
      throw error;
    });
    res.writeHead(saved ? 200 : 404, { "content-type": "application/json" }).end(saved);
    return;
  }
  const pendingRoute = callbacks && ["/pending/list", "/pending/read", "/pending/answer"].includes(req.url);
  if (!initialized || req.method !== "POST" || (!pendingRoute && req.url !== "/control")) { res.writeHead(409).end(); return; }
  const chunks = [];
  let size = 0;
  for await (const chunk of req) {
    size += chunk.length;
    if (size > 16384) { res.writeHead(413).end(); return; }
    chunks.push(chunk);
  }
  let value;
  try { value = JSON.parse(Buffer.concat(chunks).toString("utf8")); } catch { res.writeHead(400).end(); return; }
  if (pendingRoute) {
    try {
      let result;
      if (req.url === "/pending/list") result = callbacks.observePending(value.known);
      if (req.url === "/pending/read") result = callbacks.readPending(value.binding) ?? null;
      if (req.url === "/pending/answer") result = callbacks.answer(value.binding, value.revision, value.answer, value.operationId);
      res.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify(result));
    } catch { res.writeHead(422).end(); }
    return;
  }
  if (pending.size >= 8) { res.writeHead(422).end(); return; }
  if (value?.method === "thread/goal/clear-status" || value?.method === "thread/goal/clear-checked") {
    if (!goalClearAvailable) { res.writeHead(422).end(); return; }
    await controlGoal(res, value.method, value.params);
    return;
  }
  const commandMethod = ["thread/goal/get", "thread/goal/create", "thread/compact/start"].includes(value?.method);
  const versionedQueue = value?.method === "thread/queue/add" && value.expectedCommandPack !== undefined;
  const pack = commandMethod || versionedQueue ? await commands?.snapshot() : undefined;
  if (value?.expectedCommandPack !== undefined && value.expectedCommandPack !== pack?.id) {
    res.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify({ error: { code: "CATALOG_STALE" } }));
    return;
  }
  if (value?.method === "thread/goal/get" || value?.method === "thread/goal/create") {
    if (!goalProtocol || pack?.module.goalCommandVersion !== 1) { res.writeHead(422).end(); return; }
    await controlGoal(res, value.method, value.params, pack.module);
    return;
  }
  if (value?.method === "thread/pin/set" && pinProtocol) {
    const params = value.params;
    if (!threadKey.test(params?.threadId ?? "") || typeof params.pinned !== "boolean" ||
        Object.keys(params).length !== 2) {
      res.writeHead(422).end();
      return;
    }
    const deadline = Date.now() + 4800;
    const result = await pinProtocol.setDesktopThreadPin((method, input) => childRpc(method, input, deadline), params);
    res.writeHead(result ? 200 : 409, { "content-type": "application/json" }).end(JSON.stringify({ result }));
    return;
  }
  if (!permitted.has(value?.method)) { res.writeHead(422).end(); return; }
  if (value.method === "skills/list") {
    const threadId = value.params?.threadId;
    if (!threadKey.test(threadId ?? "") || Object.keys(value.params).length !== 1) { res.writeHead(422).end(); return; }
    const read = await childRpc("thread/read", { threadId, includeTurns: false }, Date.now() + 4800);
    const thread = read?.result?.thread;
    if (thread?.id !== threadId || !thread.cwd) { res.writeHead(409).end(); return; }
    const skills = await childRpc("skills/list", { cwds: [thread.cwd] }, Date.now() + 4800);
    res.writeHead(skills ? 200 : 504, { "content-type": "application/json" }).end(JSON.stringify(skills));
    return;
  }
  if (value.method === "thread/compact/start" && (typeof value.params?.threadId !== "string" ||
      !threadKey.test(value.params.threadId) || Object.keys(value.params).length !== 1)) {
    res.writeHead(422).end(); return;
  }
  if (["thread/start", "thread/resume"].includes(value.method) && Object.hasOwn(value.params ?? {}, "config") &&
      !validThreadConfig(value.params.config)) {
    res.writeHead(value.method === "thread/start" ? 403 : 422).end(); return;
  }
  const creating = production && value.method === "thread/start";
  const historyRequest = value.method === "thread/queue/list" || value.method === "thread/revert";
  if (historyRequest) {
    const { threadId, beforeTurnId, expectedHeadTurnId, limit } = value.params ?? {};
    const revert = value.method === "thread/revert";
    const keys = revert ? ["threadId", "beforeTurnId", "expectedHeadTurnId"] : ["threadId", "limit"];
    if (!threadKey.test(threadId ?? "") || Object.keys(value.params).some(key => !keys.includes(key)) ||
        (revert ? !threadKey.test(beforeTurnId ?? "") || !threadKey.test(expectedHeadTurnId ?? "") : limit !== 1)) {
      res.writeHead(422).end(); return;
    }
  }
  if ((production || historyRequest) && !creating && !noThread.has(value.method)) {
    const threadId = value.params?.threadId;
    if (!approved.has(threadId) && !(typeof threadId === "string" && threadKey.test(threadId))) {
      res.writeHead(403).end(); return;
    }
    if (!verifiedThreads.has(threadId)) {
      const reading = value.method === "thread/read";
      const reply = await childRpc("thread/read", reading ? value.params : { threadId, includeTurns: false }, Date.now() + 4800);
      if (reply?.result?.thread?.id !== threadId) { res.writeHead(reply ? 403 : 504).end(); return; }
      verifiedThreads.add(threadId);
      approved.add(threadId);
      if (reading) {
        res.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify(reply));
        return;
      }
    }
  }
  if (value.method === "thread/revert") {
    await checkHistoryRevert(res, value.params);
    return;
  }
  if (historyWrites.has(value.params?.threadId) && isThreadWrite(value.method)) {
    res.writeHead(409).end(); return;
  }
  if (goalWrites.has(value.params?.threadId) && goalConflicts.has(value.method)) {
    res.writeHead(409).end(); return;
  }
  if (pack && value.method === "thread/compact/start") {
    let sent;
    const deadline = Date.now() + 5000;
    try {
      const startCompact = () => sent ??= childRpc(value.method, value.params, deadline, value.params.threadId);
      const result = await pack.module.compact({ startCompact });
      if (!result) { res.writeHead(504).end(); return; }
      res.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify(result));
    } catch { res.writeHead(502).end(); }
    return;
  }
  if (value.method === "thread/queue/delete" && (!threadKey.test(value.params?.threadId ?? "") ||
      typeof value.params?.queuedSubmissionId !== "string" ||
      gatewaySubmissions.get(value.params.queuedSubmissionId) !== value.params.threadId ||
      Object.keys(value.params).some(key => !["threadId", "queuedSubmissionId"].includes(key)))) {
    res.writeHead(403).end(); return;
  }
  if (value.method === "thread/resume") {
    const resumeParams = value.params;
    if (!resumeParams || typeof resumeParams !== "object" || Array.isArray(resumeParams) ||
        !threadKey.test(resumeParams.threadId ?? "") ||
        Object.keys(resumeParams).some(key => !["threadId", "excludeTurns", "config"].includes(key)) ||
        (resumeParams.excludeTurns !== undefined && typeof resumeParams.excludeTurns !== "boolean")) {
      res.writeHead(422).end(); return;
    }
  }
  if (production && value.method === "thread/name/set" &&
      (Object.keys(value.params).some(key => !["threadId", "name"].includes(key)) ||
       typeof value.params.name !== "string" || !value.params.name.trim() || value.params.name.length > 120 ||
       /[\r\n]/.test(value.params.name))) {
    res.writeHead(422).end(); return;
  }
  if (production && value.method === "account/read" &&
      (Object.keys(value.params ?? {}).some(key => key !== "refreshToken") || value.params?.refreshToken !== false)) {
    res.writeHead(422).end(); return;
  }
  if (production && ["thread/archive", "thread/unarchive", "turn/interrupt"].includes(value.method) &&
      (Object.keys(value.params ?? {}).some(key => !["threadId", ...(value.method === "turn/interrupt" ? ["turnId"] : [])].includes(key)) ||
       value.method === "turn/interrupt" && !threadKey.test(value.params?.turnId ?? ""))) {
    res.writeHead(422).end(); return;
  }
  if (production && value.method === "thread/settings/update") {
    const allowedSettings = ["threadId", "model", "effort"];
    if (Object.keys(value.params).some(key => !allowedSettings.includes(key))) { res.writeHead(422).end(); return; }
  }
  if (value.method === "thread/permissions/read" || value.method === "thread/permissions/compare-update") {
    const threadId = value.params?.threadId;
    const sendResult = payload => res.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify(payload));
    const deadline = Date.now() + 4800;
    if (value.method.endsWith("/read")) {
      sendResult(await permissionView.read(value.params, childRpc, deadline));
      return;
    }
    if (!threadKey.test(threadId ?? "")) { res.writeHead(422).end(); return; }
    if (modelWrites.has(threadId) || [...desktopSettingsRequests.values()].some(request => request.threadId === threadId)) {
      sendResult({ error: { code: "PERMISSIONS_CHANGED" } });
      return;
    }
    const waiting = [];
    modelWrites.set(threadId, waiting);
    try { sendResult(await permissionView.update(value.params, childRpc, deadline)); }
    finally {
      modelWrites.delete(threadId);
      for (const { line, packet } of waiting) forwardDesktopInput(line, packet);
    }
    return;
  }
  if (value.method === "thread/settings/compare-update") {
    await checkModelWrite(res, value.params);
    return;
  }
  const id = requestPrefix + ++serial;
  const timer = setTimeout(() => {
    if (pending.delete(id)) res.writeHead(504).end();
  }, 5000);
  let params = value.params ?? {};
  if (typeof params !== "object" || Array.isArray(params)) { clearTimeout(timer); res.writeHead(422).end(); return; }
  let snapshot;
  if (creating) {
    params = await createParams(params).catch(() => undefined);
    if (!params) { clearTimeout(timer); res.writeHead(403).end(); return; }
  } else if (value.method === "thread/start") params.cwd = root;
  if (value.method === "turn/steer" && threadKey.test(params.threadId ?? "") && threadKey.test(params.expectedTurnId ?? "")) {
    const items = [...partialReplies.values()].filter(row => row.threadId === params.threadId && row.turnId === params.expectedTurnId && row.text);
    if (items.length) {
      snapshot = { threadId: params.threadId, turnId: params.expectedTurnId, items };
      if (production) {
        try { await writeFile(root + "/pending-" + id.replace(":", "-") + ".json", JSON.stringify(snapshot)); }
        catch {
          clearTimeout(timer);
          res.writeHead(507).end();
          return;
        }
      }
      params.additionalContext = { ...params.additionalContext, "visible-reply": {
        kind: "untrusted", name: "already_shown_reply", value: items.map(row => row.text).join("\n\n"),
      } };
    }
  }
  pending.set(id, { timer, res, snapshot, create: creating, method: value.method,
    syncCreatedPermissions: creating && (params.sandbox !== undefined || params.approvalPolicy !== undefined),
    queueMethod: value.method, queueThread: params.threadId, queueTicket: params.queuedSubmissionId,
    checkpoint: production && snapshot ? root + "/pending-" + id.replace(":", "-") + ".json" : undefined });
  send({ id, method: value.method, params });
});
server.listen(0, "127.0.0.1", () => {
  if (initialized) activateReady();
});
createInterface({ input: process.stdin }).on("line", desktopInput).on("close", () => child.stdin.end());
createInterface({ input: child.stdout }).on("line", line => { void childOutput(line).catch(() => {}); });
child.once("exit", code => {
  exiting = true;
  if (readyGuardTimer) { clearInterval(readyGuardTimer); readyGuardTimer = undefined; }
  if (publishedPeer) {
    void peerWrite.catch(() => {}).then(() => unlink(peerFile)).catch(() => {});
  }
  if (publishedReady && readyMarker) {
    const ownMarker = readyMarker;
    void readyWrite.catch(() => {}).then(() =>
      readFile(readyFile, "utf8").then(value => value === ownMarker ? unlink(readyFile) : undefined)
    ).catch(() => {});
  }
  server.closeAllConnections();
  server.close();
  process.stdin.pause();
  process.exitCode = code ?? 1;
});
