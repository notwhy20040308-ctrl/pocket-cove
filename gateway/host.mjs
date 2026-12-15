import { randomBytes } from "node:crypto";
import { createServer } from "node:http";
import { readFile, rename, unlink, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { readConfig } from "./config.mjs";
import { claimStateDirectory } from "./storage/host-ownership.mjs";

function listen(server, port, host) {
  return new Promise((resolve, reject) => {
    server.once("error", reject);
    server.listen(port, host, () => {
      server.removeListener("error", reject);
      resolve();
    });
  });
}

async function requireFormerOwnerExited(root) {
  // Releases predating the SQLite lock already published a process control marker.
  for (const name of ["control.json", "agentbus-control.json"]) {
    const former = await readFile(join(root, name), "utf8").then(JSON.parse).catch(() => undefined);
    if (!Number.isInteger(former?.pid) || former.pid <= 0 || former.pid === process.pid) continue;
    try {
      process.kill(former.pid, 0);
    } catch (error) {
      if (error.code === "ESRCH") continue;
      if (error.code !== "EPERM") throw error;
    }
    throw new Error("Gateway state directory is still owned by host process " + former.pid);
  }
}

export function createLanListener(handle) {
  return createServer({ headersTimeout: 5000, requestTimeout: 12000 }, (req, res) => {
    if (req.url?.startsWith("/api/") || req.url?.startsWith("/m/v1/")) return handle(req, res);
    res.writeHead(404).end();
  });
}

export async function attachLanListener(server, {
  lanHost,
  port,
  retryMs = 10_000,
  createListener = createLanListener,
  log = console.warn,
} = {}) {
  const [handle] = server.listeners("request");
  let closed = false;
  let activeLan = null;
  let retryTimer = null;

  const stop = () => {
    closed = true;
    if (retryTimer) {
      clearTimeout(retryTimer);
      retryTimer = null;
    }
    if (activeLan) {
      activeLan.close();
      activeLan.closeAllConnections?.();
      activeLan = null;
    }
  };
  server.once("close", stop);

  const attempt = async (initial) => {
    if (closed) return false;
    const lan = createListener(handle);
    try {
      await listen(lan, port, lanHost);
      if (closed) {
        lan.close();
        lan.closeAllConnections?.();
        return false;
      }
      activeLan = lan;
      if (!initial) {
        log(`AgentPocket gateway LAN listener attached on ${lanHost}:${port}`);
      }
      return true;
    } catch (error) {
      lan.close?.();
      if (error?.code === "EADDRNOTAVAIL") {
        if (initial) {
          log(`AgentPocket gateway LAN address ${lanHost}:${port} is not available yet (EADDRNOTAVAIL); keeping primary host online and retrying in background.`);
        }
        if (!closed) {
          retryTimer = setTimeout(() => {
            retryTimer = null;
            void attempt(false);
          }, retryMs);
          retryTimer.unref?.();
        }
        return false;
      }
      if (initial) {
        stop();
        throw error;
      }
      if (!closed) {
        retryTimer = setTimeout(() => {
          retryTimer = null;
          void attempt(false);
        }, retryMs);
        retryTimer.unref?.();
      }
      return false;
    }
  };

  const bound = await attempt(true);
  return { bound, stop };
}

export async function startGatewayHost(factory, entry, mode) {
  const config = await readConfig();
  const busOnly = mode === "agentbus";
  if (busOnly && !config.agentBusUrl) throw new Error("AgentBus requires a loopback address and runtime token");
  config.hostMode = mode;
  config.controlToken = randomBytes(32).toString("hex");
  const envSetupToken = process.env.AGENT_POCKET_SETUP_TOKEN?.trim();
  config.setupToken = envSetupToken && /^[A-Za-z0-9_-]{32,128}$/.test(envSetupToken)
    ? envSetupToken
    : randomBytes(32).toString("hex");

  const root = await claimStateDirectory(config.stateDir);
  await requireFormerOwnerExited(root);
  const control = join(root, busOnly ? "agentbus-control.json" : "control.json");
  const pending = join(root, "control-" + process.pid + ".tmp");
  // Keep the SQLite ownership handle alive until the host process exits.
  const marker = { pid: process.pid, token: config.controlToken, setupToken: config.setupToken, mode, entry: fileURLToPath(entry) };
  config.onHostClosed = async () => {
    const value = await readFile(control, "utf8").then(JSON.parse).catch(() => undefined);
    if (value?.token === marker.token) await unlink(control).catch(() => {});
  };
  let gateway;
  try {
    gateway = await factory(config);
    const { server, runtimeServer, close } = gateway;
    if (config.agentBusUrl) await listen(runtimeServer, Number(config.agentBusUrl.port), "127.0.0.1");
    if (!busOnly) {
      await listen(server, config.port, config.host);
      const address = server.address();
      if (config.lanHost && config.lanHost !== config.host) {
        await attachLanListener(server, { lanHost: config.lanHost, port: address.port });
      }
    }
    const address = (busOnly ? runtimeServer : server).address();
    await writeFile(pending, JSON.stringify({ ...marker, port: address.port, agentBusPort: runtimeServer.address()?.port }),
      { mode: 0o600 });
    await rename(pending, control);
    process.once("SIGINT", close);
    process.once("SIGTERM", close);
    console.log((busOnly ? "AgentBus" : "AgentPocket gateway") + " listening on " + address.address + ":" + address.port);
    if (!busOnly) {
      console.log("Local Config UI: http://127.0.0.1:" + address.port + "/setup#token=" + config.setupToken);
    }
    return { stateDir: config.stateDir, configFile: config.configFile, port: address.port };
  } catch (error) {
    await unlink(pending).catch(() => {});
    await gateway?.close();
    throw error;
  }
}
