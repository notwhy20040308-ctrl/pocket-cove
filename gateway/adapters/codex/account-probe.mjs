import { spawn } from "node:child_process";
import { mkdtemp, readFile, realpath, rm } from "node:fs/promises";
import { isAbsolute, join, relative, sep } from "node:path";
import { createInterface } from "node:readline";
import { resolveCodexLaunchSpec } from "./config.mjs";

const accountRead = "account/read";
const rateLimitsRead = "account/rateLimits/read";

async function credentials(home) {
  const saved = await readFile(join(home, "auth.json"), "utf8")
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

function open(config, home) {
  const env = Object.fromEntries(Object.entries(process.env).filter(([key]) =>
    !/^(?:CODEX_|OPENAI_|CHATGPT_|RUST_LOG$)/i.test(key)));
  env.CODEX_HOME = home;
  const launch = resolveCodexLaunchSpec(config.codexExe);
  const args = [...launch.argsPrefix, ...(config.codexCliArgs ?? []), "--disable", "hooks", "-c", "notify=[]", "-c",
    'cli_auth_credentials_store="ephemeral"', "app-server", "--listen", "stdio://"];
  const child = spawn(launch.command, args, { cwd: home, env, windowsHide: true, stdio: ["pipe", "pipe", "ignore"] });
  const exited = new Promise(resolve => child.once("close", resolve));
  child.on("error", () => child.stdout.destroy());
  child.stdin.on("error", () => child.stdout.destroy());
  const lines = createInterface({ input: child.stdout });
  const events = lines[Symbol.asyncIterator]();
  let sequence = 0;
  const send = packet => child.stdin.write(JSON.stringify(packet) + "\n");
  const deadline = setTimeout(() => child.kill(), 7000);
  deadline.unref();

  return {
    async request(method, params) {
      const id = ++sequence;
      send({ id, method, params });
      for (;;) {
        const { value, done } = await events.next();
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
      clearTimeout(deadline);
      child.stdin.end();
      const stop = setTimeout(() => child.kill(), 1000);
      try { await exited; } finally { clearTimeout(stop); lines.close(); }
    },
  };
}

export function codexAccountProbe(config) {
  return async query => {
    const auth = await credentials(config.codexHome);
    if (Object.hasOwn(auth, "account")) return query({ call: async method => {
      if (method !== accountRead) throw new Error("Codex account method unavailable");
      return { account: auth.account };
    } });
    const [root, desktop] = await Promise.all([realpath(config.stateDir), realpath(config.codexHome)]);
    const scope = relative(desktop, root);
    if (!isAbsolute(scope) && scope !== ".." && !scope.startsWith(".." + sep)) {
      throw new Error("Codex account probe needs an isolated state directory");
    }
    const home = await mkdtemp(join(root, "codex-account-"));
    let child;
    try {
      child = open(config, home);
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
    } finally {
      await child?.close();
      await rm(home, { recursive: true, force: true });
    }
  };
}
