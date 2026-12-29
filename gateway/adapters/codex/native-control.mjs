import { randomUUID } from "node:crypto";
import { readdir, readFile, rename, stat, unlink, writeFile } from "node:fs/promises";
import { dirname, isAbsolute, join } from "node:path";
import { HttpError } from "../../shared/common.mjs";

const supportedVersion = (v) => Number.isInteger(v) && v >= 1;

export function desktopControl({ controlFile, tokenFile }) {
  if (!isAbsolute(controlFile) || typeof tokenFile !== "string" || !isAbsolute(tokenFile)) {
    throw new Error("Codex desktop control requires absolute registration and token paths");
  }

  const verifiedFile = controlFile + ".verified";
  let verified;

  async function readBinding(file) {
    const [raw, info] = await Promise.all([readFile(file, "utf8"), stat(file).catch(() => undefined)]);
    const value = JSON.parse(raw);
    if (!Number.isInteger(value?.port) || value.port < 1 || value.port > 65535) {
      throw new Error("Invalid native desktop port");
    }
    if (Number.isFinite(info?.mtimeMs)) {
      Object.defineProperty(value, "readyAtMs", { value: info.mtimeMs, enumerable: false });
    }
    return value;
  }

  const sameOwner = (a, b) => ["port", "pid", "nativePid"].every(key => a?.[key] === b?.[key]);
  function running(pid) {
    if (!Number.isInteger(pid) || pid <= 0) return false;
    try { process.kill(pid, 0); return true; }
    catch (error) { return error.code === "EPERM"; }
  }
  async function binding() {
    try {
      const current = await readBinding(controlFile);
      const dead = (Number.isInteger(current.pid) && !running(current.pid)) ||
        (Number.isInteger(current.nativePid) && !running(current.nativePid));
      if (dead) {
        const former = verified ?? await readBinding(verifiedFile).catch(() => undefined);
        if (running(former?.pid) && running(former?.nativePid)) return former;
        throw new Error("Native desktop registration points to an exited process");
      }
      return current;
    } catch (error) {
      if (error.code !== "ENOENT") throw error;
      const former = verified ?? await readBinding(verifiedFile).catch(() => undefined);
      if (!running(former?.pid) || !running(former?.nativePid)) throw error;
      return former;
    }
  }
  async function remember(value) {
    if (sameOwner(verified, value) || !running(value?.pid) || !running(value?.nativePid)) return;
    verified = value;
    const draft = verifiedFile + "." + randomUUID();
    try {
      await writeFile(draft, JSON.stringify(value), { flag: "wx" });
      if (verified === value) await rename(draft, verifiedFile);
    } catch { /* An authenticated binding remains valid in memory. */ }
    finally { await unlink(draft).catch(() => undefined); }
  }

  async function peerBindings(primary) {
    const dir = dirname(controlFile);
    let names;
    try { names = await readdir(dir); }
    catch { return []; }
    const files = names.filter(name => /^bridge-peer-\d+\.json$/.test(name));
    if (!files.length) return [];
    const peers = [];
    for (const name of files) {
      const value = await readBinding(join(dir, name)).catch(() => undefined);
      if (!value || !Number.isInteger(value.pid) || !running(value.pid)) continue;
      if (value.nativePid !== undefined && (!Number.isInteger(value.nativePid) || !running(value.nativePid))) continue;
      if (primary && sameOwner(value, primary)) continue;
      if (peers.some(existing => sameOwner(existing, value))) continue;
      peers.push(value);
    }
    return peers;
  }

  async function request(path, body, timeout = 5500, expected, { readOnly = false } = {}) {
    const [registered, token] = await Promise.all([
      binding(),
      readFile(tokenFile, "utf8").then(value => value.trim())
    ]).catch(error => {
      if (!expected) throw error;
      throw Object.assign(new HttpError(409, "CODEX_OWNER_CHANGED", "原 Codex 桌面已断开，请保留并核对原操作"), { deliveryRejected: true });
    });
    let target = registered;
    let isPrimary = true;
    if (expected && !sameOwner(registered, expected)) {
      const peers = await peerBindings(registered);
      const matched = peers.find(peer => sameOwner(peer, expected));
      if (!matched) {
        throw Object.assign(new HttpError(409, "CODEX_OWNER_CHANGED", "原 Codex 桌面连接已切换，请核对后重试"), { deliveryRejected: true });
      }
      target = matched;
      isPrimary = false;
    }
    if (!/^[a-f0-9]{64}$/.test(token)) throw new Error("Invalid native desktop registration");
    const response = await fetch("http://127.0.0.1:" + target.port + path, {
      method: body ? "POST" : "GET",
      headers: { "Content-Type": "application/json", "X-Pocket-Probe": token },
      redirect: "error", signal: AbortSignal.timeout(timeout),
      ...(body ? { body: JSON.stringify(body) } : {})
    });
    if (!response.ok) throw Object.assign(new Error("Native desktop control returned HTTP " + response.status),
      { upstreamStatus: response.status });
    const reply = await response.json();
    if (isPrimary && !readOnly && (path === "/status" ? reply?.initialized === true : Object.hasOwn(reply ?? {}, "result"))) {
      await remember(target);
    }
    return reply;
  }

  async function liveTurnState(threadId, turnId, preferredOwner) {
    const owner = preferredOwner ?? await binding();
    if (!supportedVersion(owner.liveReplyVersion)) return;
    const query = new URLSearchParams({ threadId, turnId });
    if (turnId === threadId) query.set("latestCompaction", "1");
    const snapshot = await request("/live-reply?" + query, undefined, 700, owner);
    if (snapshot?.threadId !== threadId || snapshot.turnId !== turnId || !Array.isArray(snapshot.items)) return;
    return { items: snapshot.items, ...(snapshot.compaction && { compaction: snapshot.compaction }) };
  }

  return {
    binding,
    peerBindings,
    pending: {
      observePending: known => request("/pending/list", { known }, 1200),
      readPending: binding => request("/pending/read", { binding }, 1200),
      answer: (binding, revision, answer, operationId) => request("/pending/answer", { binding, revision, answer, operationId }, 1800),
    },
    status: (expected, options) => request("/status", undefined, 750, expected, options),
    async call(method, params, expected, expectedCommandPack) {
      const reply = await request("/control", { method, params, ...(expectedCommandPack !== undefined && { expectedCommandPack }) }, 5500, expected);
      if (reply?.error) {
        const error = new Error("Codex rejected " + method);
        error.code = reply.error.code;
        if (typeof reply.error.message === "string") error.nativeMessage = reply.error.message;
        throw error;
      }
      if (!reply || !Object.hasOwn(reply, "result")) throw new Error("Invalid native desktop response");
      return reply.result;
    },
    liveTurnState,
    async liveReply(threadId, turnId, preferredOwner) {
      return (await liveTurnState(threadId, turnId, preferredOwner))?.items;
    },
    async previousReply(id) {
      if (!/^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(id)) return;
      const path = join(dirname(controlFile), "previous-reply-" + id + ".json");
      return readFile(path, "utf8").then(JSON.parse);
    },
  };
}
