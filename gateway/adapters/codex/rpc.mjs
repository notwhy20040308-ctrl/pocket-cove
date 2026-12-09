import { spawn } from "node:child_process";
import { createInterface } from "node:readline";
import { resolveCodexLaunchSpec } from "./config.mjs";
import { pendingOwner } from "./pending-owner.mjs";
import { fingerprint } from "../../contracts/pending-interactions.mjs";

export function codexRpc(config, sessionKey = id => "codex:" + id) {
  if (config.codexManagedInstance !== true) throw new Error("A standalone Codex App Server requires an isolated home");
  let connection;
  let serial = 0;
  let retiring;
  let idleTimer;
  let closed = false;
  let checking = false;
  let writers = 0;
  const owned = new Map();

  function schedule(delay = 30_000) {
    if (closed) return;
    clearTimeout(idleTimer);
    idleTimer = setTimeout(() => { void reclaim(); }, delay);
    idleTimer.unref();
  }

  async function reclaim() {
    const state = connection;
    if (!state || writers || checking) return;
    checking = true;
    try {
      for (const [id, generation] of owned) {
        try {
          const queue = await state.request("thread/queue/list", { threadId: id, limit: 1 }).catch(() => undefined);
          const { thread } = await state.request("thread/read", { threadId: id, includeTurns: false });
          if (writers || owned.get(id) !== generation) continue;
          if (thread?.status?.type === "notLoaded" ||
              (thread?.status?.type === "idle" && Array.isArray(queue?.data) && queue.data.length === 0)) owned.delete(id);
        } catch { /* Keep the ownership until the original server proves it is safe to release. */ }
      }
    } finally {
      checking = false;
    }
    if (connection !== state) return;
    if (writers || owned.size || state.inFlight()) return schedule();
    // This Codex protocol exposes unsubscribe and has no thread/unload request.
    // End this gateway-owned App Server only after every retained native queue is drained.
    retiring = state.drain().finally(() => { retiring = undefined; });
  }
  const listeners = new Set();
  const retired = new Map();

  async function open(state) {
    const background = ["--disable", "hooks", "-c", "notify=[]"];
    const launch = resolveCodexLaunchSpec(config.codexExe);
    const child = spawn(launch.command, [...launch.argsPrefix, ...(config.codexCliArgs ?? []), ...background, "app-server", "--listen", "stdio://"], {
      cwd: config.codexServerCwd, env: { ...process.env, CODEX_HOME: config.codexHome },
      stdio: ["pipe", "pipe", "ignore"], windowsHide: true,
    });
    state.write = (payload) => child.stdin.write(payload + "\n");
    state.dispose = () => child.kill();
    const exited = new Promise(resolve => {
      child.once("exit", resolve);
      child.once("error", resolve);
    });
    state.drain = async () => {
      child.stdin.end();
      const deadline = setTimeout(() => child.kill(), 2000);
      try { await exited; }
      finally { clearTimeout(deadline); }
    };
    child.once("error", state.fail);
    child.once("exit", state.fail);
    child.stdin.on("error", state.fail);
    createInterface({ input: child.stdout }).on("line", state.receive);
    if (state.closed) throw new Error("Codex connection closed");
    await state.request("initialize", { clientInfo: { name: "agent-pocket", version: "0.2.0" },
      capabilities: { experimentalApi: true } });
    state.write(JSON.stringify({ method: "initialized" }));
  }

  function start() {
    const pending = new Map();
    const state = {
      inFlight: () => pending.size > 0 || state.callbacks.hasPending(),
      fail() {
        if (state.closed) return;
        state.closed = true;
        for (const row of state.callbacks.disconnect()) retired.set(row.key, { row, at: Date.now() });
        if (connection === state) {
          connection = undefined;
          owned.clear();
          clearTimeout(idleTimer);
        }
        for (const { reject } of pending.values()) reject(new Error("Codex connection closed"));
        state.dispose?.();
        for (const listener of listeners) listener("disconnect", {});
      },
      receive(line) {
        let packet;
        try { packet = JSON.parse(line); } catch { return; }
        state.callbacks.packet(packet);
        const call = pending.get(packet?.id);
        if (packet?.error) call?.reject(new Error("Codex rejected " + call.method));
        else if (packet && Object.hasOwn(packet, "result")) call?.resolve(packet.result);
        else if (typeof packet?.method === "string") {
          const params = packet.id === undefined ? packet.params ?? {} : { ...packet.params, requestId: packet.id };
          if (owned.has(params.threadId)) {
            if (packet.method === "turn/started" || packet.method === "thread/status/changed" && params.status?.type === "active") {
              owned.set(params.threadId, Symbol());
            }
            if (packet.method === "turn/completed" || packet.method === "thread/status/changed" && params.status?.type === "idle") schedule(25);
          }
          for (const listener of listeners) listener(packet.method, params);
        }
      },
      request(method, params) {
        if (state.closed) return Promise.reject(new Error("Codex connection closed"));
        const id = ++serial;
        let deadline;
        return new Promise((resolve, reject) => {
          deadline = setTimeout(() => reject(new Error("Codex timed out")), 6000);
          pending.set(id, { method, resolve, reject });
          state.write(JSON.stringify({ id, method, params }));
        }).finally(() => { clearTimeout(deadline); pending.delete(id); });
      },
    };
    state.callbacks = pendingOwner({ lane: "managed", sessionKey, write: packet => state.write(JSON.stringify(packet)) });
    state.ready = open(state).catch((error) => {
      state.fail();
      throw error;
    });
    return state;
  }

  const threadWrites = new Map();
  function writeInOrder(id, work) {
    const job = (threadWrites.get(id) ?? Promise.resolve()).then(work, work);
    threadWrites.set(id, job);
    return job.finally(() => {
      if (threadWrites.get(id) === job) threadWrites.delete(id);
    });
  }
  async function call(method, params) {
    if (retiring) await retiring;
    if (closed) throw new Error("Codex connection closed");
    const state = connection ??= start();
    try {
      await state.ready;
      return await state.request(method, params);
    } finally {
      if (!writers && !owned.size) schedule();
    }
  }

  return {
    async exclusiveHistory(id, work) {
      writers++;
      try { return await writeInOrder(id, () => work(call)); }
      finally { writers--; schedule(); }
    },
    pending: {
      observePending(known) {
        const view = connection?.callbacks.observePending(known) ?? { rows: [], availability: "available" };
        for (const [key, value] of retired) if (Date.now() - value.at > 7 * 86400_000) retired.delete(key);
        for (const binding of known) {
          const prior = retired.get(fingerprint(binding));
          if (prior) view.rows.push(prior.row);
        }
        return view;
      },
      readPending: binding => connection?.callbacks.readPending(binding) ?? retired.get(fingerprint(binding))?.row,
      answer: (...args) => connection?.callbacks.answer(...args) ?? { changed: true },
    },
    owns: id => owned.has(id),
    async call(method, params) {
      if (params?.threadId && !method.endsWith("/read") && !method.endsWith("/list"))
        return writeInOrder(params.threadId, () => call(method, params));
      return call(method, params);
    },
    async withWriter(work) {
      if (retiring) await retiring;
      if (closed) throw new Error("Codex connection closed");
      writers++;
      try { return await work(this, id => owned.set(id, Symbol())); }
      finally {
        writers--;
        schedule(25);
      }
    },
    subscribe(listener) {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    close() {
      closed = true;
      clearTimeout(idleTimer);
      connection?.fail();
      listeners.clear();
    },
  };
}
