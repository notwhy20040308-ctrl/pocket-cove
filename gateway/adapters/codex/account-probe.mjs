import { spawn } from "node:child_process";
import { mkdtemp, readFile, realpath, rm } from "node:fs/promises";
import { isAbsolute, join, relative, sep } from "node:path";
import { createInterface } from "node:readline";
import { resolveCodexLaunchSpec } from "./config.mjs";

const accountRead = "account/read";
const rateLimitsRead = "account/rateLimits/read";

async function credentials(home, signal) {
  const saved = await readFile(join(home, "auth.json"), { encoding: "utf8", signal })
    .then(JSON.parse)
    .catch(error => { if (error.code === "ENOENT") return null; throw error; });
  if (!saved || Object.keys(saved).length === 0) return { account: null };
  if (saved.auth_mode === "apikey" || (!saved.tokens && saved.OPENAI_API_KEY)) return { account: { type: "apiKey" } };
  const { access_token: accessToken, account_id: chatgptAccountId } = saved.tokens ?? {};
  if (typeof accessToken !== "string" || !accessToken || typeof chatgptAccountId !== "string" || !chatgptAccountId) {
    throw new Error("Codex account credentials unavailable");
  }
  return { accessToken, chatgptAccountId };
}

function terminate(child) {
  if (!child.pid || child.exitCode !== null || child.signalCode !== null) return;
  const killChild = () => { try { child.kill("SIGKILL"); } catch { /* Already gone. */ } };
  if (process.platform !== "win32") {
    try { process.kill(-child.pid, "SIGKILL"); }
    catch { killChild(); }
    return;
  }
  // Keep the owned root alive for taskkill to find its descendants. Never
  // enumerate or kill by image name, or pass a PID after observing its exit.
  return new Promise(resolve => {
    let task;
    try {
      task = spawn(join(process.env.SystemRoot, "System32", "taskkill.exe"),
        ["/PID", String(child.pid), "/T", "/F"], { windowsHide: true, stdio: "ignore" });
    } catch { killChild(); resolve(); return; }
    let timer = setTimeout(() => {
      try { task.kill("SIGKILL"); } catch { /* Already gone. */ }
      finish(false);
    }, 750);
    timer.unref();
    function finish(killed) {
      if (!timer) return;
      clearTimeout(timer);
      timer = undefined;
      if (!killed) killChild();
      resolve();
    }
    task.once("exit", code => finish(code === 0));
    task.once("error", () => finish(false));
    task.unref();
  });
}

async function removeHome(root, home) {
  try {
    const target = await realpath(home);
    const scope = relative(root, target);
    if (target !== home || !/^codex-account-[A-Za-z0-9]+$/.test(scope)) return;
    await rm(target, { recursive: true, force: true, maxRetries: 3, retryDelay: 100 });
  } catch { /* Cleanup must preserve the outcome of the account probe. */ }
}

function open(config, home, { signal, expired, closeMs }) {
  const env = Object.fromEntries(Object.entries(process.env).filter(([key]) =>
    !/^(?:CODEX_|OPENAI_|CHATGPT_|RUST_LOG$)/i.test(key)));
  env.CODEX_HOME = home;
  const launch = resolveCodexLaunchSpec(config.codexExe);
  const args = [...launch.argsPrefix, ...(config.codexCliArgs ?? []), "--disable", "hooks", "-c", "notify=[]", "-c",
    'cli_auth_credentials_store="ephemeral"', "app-server", "--listen", "stdio://"];
  const child = spawn(launch.command, args, { cwd: home, env, windowsHide: true,
    detached: process.platform !== "win32", stdio: ["pipe", "pipe", "ignore"] });
  let closed = false;
  const finished = new Promise(resolve => child.once("close", () => { closed = true; resolve(); }));
  const lines = createInterface({ input: child.stdout });
  const events = lines[Symbol.asyncIterator]();
  let sequence = 0;
  const send = packet => {
    signal.throwIfAborted();
    child.stdin.write(JSON.stringify(packet) + "\n");
  };
  function closeStreams() {
    lines.close();
    child.stdin.destroy();
    child.stdout.destroy();
  }
  child.on("error", closeStreams);
  child.stdin.on("error", closeStreams);
  lines.on("error", closeStreams);
  let stopping;
  function forceClose() {
    if (!stopping) {
      stopping = Promise.resolve(terminate(child));
      closeStreams();
      child.unref();
    }
    return stopping;
  }
  signal.addEventListener("abort", forceClose, { once: true });

  return {
    async request(method, params) {
      const id = ++sequence;
      send({ id, method, params });
      for (;;) {
        signal.throwIfAborted();
        const { value, done } = await events.next();
        signal.throwIfAborted();
        if (done) throw new Error("Codex account probe closed");
        const reply = JSON.parse(value);
        if (reply.id === id && !reply.method) {
          if (reply.error || !Object.hasOwn(reply, "result")) throw new Error("Codex account operation failed");
          return reply.result;
        }
        if (reply.method && reply.id !== undefined) {
          send({ id: reply.id, error: { code: -32601, message: "Account probe does not handle server requests" } });
        }
      }
    },
    initialized() { send({ method: "initialized" }); },
    async close() {
      let grace;
      try {
        if (!closed && !signal.aborted) {
          child.stdin.end();
          const elapsed = new Promise(resolve => { grace = setTimeout(resolve, closeMs); });
          await Promise.race([finished, elapsed, expired]);
        }
        if (!closed) await forceClose();
      } finally {
        clearTimeout(grace);
        signal.removeEventListener("abort", forceClose);
        closeStreams();
      }
    },
  };
}

export function codexAccountProbe(config, { deadlineMs = 7000, closeMs = 1000 } = {}) {
  return async (query, callerSignal) => {
    const controller = new AbortController();
    const signal = callerSignal ? AbortSignal.any([controller.signal, callerSignal]) : controller.signal;
    signal.throwIfAborted();
    const { promise: expired, resolve: expire } = Promise.withResolvers();
    signal.addEventListener("abort", expire, { once: true });
    const deadline = setTimeout(() => controller.abort(Object.assign(new Error("Codex account probe deadline exceeded"),
      { code: "CODEX_ACCOUNT_PROBE_TIMEOUT" })), deadlineMs);

    let child, cleanup;
    const work = async () => {
      const auth = await credentials(config.codexHome, signal);
      if (Object.hasOwn(auth, "account")) return query({ call: async method => {
        if (method !== accountRead) throw new Error("Codex account method unavailable");
        return { account: auth.account };
      } });
      const [root, desktop] = await Promise.all([realpath(config.stateDir), realpath(config.codexHome)]);
      const scope = relative(desktop, root);
      if (!isAbsolute(scope) && scope !== ".." && !scope.startsWith(".." + sep)) {
        throw new Error("Codex account probe needs an isolated state directory");
      }
      signal.throwIfAborted();
      const home = await mkdtemp(join(root, "codex-account-"));
      // mkdtemp can finish just after the caller has reached its deadline.
      if (signal.aborted) {
        void removeHome(root, home);
        signal.throwIfAborted();
      }
      cleanup = () => removeHome(root, home);
      child = open(config, home, { signal, expired, closeMs });
      await child.request("initialize", {
        clientInfo: { name: "agent-pocket-account", version: "1" },
        capabilities: { experimentalApi: true },
      });
      child.initialized();
      await child.request("account/login/start", { type: "chatgptAuthTokens", ...auth });
      return await query({ call(method) {
        if (method === accountRead) return child.request(method, { refreshToken: false });
        if (method === rateLimitsRead) return child.request(method);
        throw new Error("Codex account method unavailable");
      } });
    };
    try {
      return await Promise.race([work(), expired.then(() => { throw signal.reason; })]);
    } catch (error) {
      if (signal.aborted) throw signal.reason;
      throw error;
    } finally {
      try {
        // Shutdown and bounded directory retries can finish in the background
        // after the caller's deadline. Remove the home only after termination.
        const closed = child ? child.close().catch(() => {}) : Promise.resolve();
        await Promise.race([closed.then(() => cleanup?.()), expired]);
      } finally {
        clearTimeout(deadline);
        signal.removeEventListener("abort", expire);
      }
    }
  };
}
