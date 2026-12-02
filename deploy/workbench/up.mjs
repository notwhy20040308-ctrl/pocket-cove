import { execFileSync, spawnSync } from "node:child_process";
import { createHash, randomBytes } from "node:crypto";
import { existsSync, mkdirSync, readFileSync, renameSync, unlinkSync, writeFileSync } from "node:fs";
import { homedir } from "node:os";
import { dirname, join, relative, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { setTimeout as delay } from "node:timers/promises";

const composeFile = fileURLToPath(new URL("./compose.yaml", import.meta.url));

export function profileFor(file) {
  const config = resolve(file);
  const identity = process.platform === "win32" ? config.toLowerCase() : config;
  const project = "pocket-cove-hub-" + createHash("sha256").update(identity).digest("hex").slice(0, 16);
  const dir = join(dirname(config), "local", project);
  return { config, dir, project, secret: join(dir, "token"), connection: join(dir, "connection.json") };
}

function assertProfile(profile, raw) {
  if (typeof raw.appKey !== "string" || !raw.appKey.trim()) throw Error("Run START.cmd to pair this gateway first.");
  if (raw.apmConnectionFile && resolve(dirname(profile.config), raw.apmConnectionFile) !== profile.connection) {
    throw Error("This gateway already uses another APM connection. Choose a separate gateway profile.");
  }
}

function readConfig(path) {
  try { return JSON.parse(readFileSync(path, "utf8").replace(/^\uFEFF/, "")); }
  catch { throw Error("Cannot read the gateway configuration. Run START.cmd first, or pass --config <gateway.json>."); }
}

function readToken(profile, create) {
  if (create) {
    mkdirSync(profile.dir, { recursive: true, mode: 0o700 });
    try { writeFileSync(profile.secret, randomBytes(32).toString("hex"), { flag: "wx", mode: 0o600 }); }
    catch (error) { if (error.code !== "EEXIST") throw error; }
  }
  const token = readFileSync(profile.secret, "utf8");
  if (!/^[0-9a-f]{64}$/.test(token)) throw Error("Invalid workbench credential in this gateway profile.");
  return token;
}

function dockerOutput(args, env = process.env) {
  return execFileSync("docker", args, { env, windowsHide: true, encoding: "utf8", stdio: ["ignore", "pipe", "pipe"] }).trim();
}

function checkEngine() {
  try {
    const endpoint = process.env.DOCKER_HOST && !process.env.DOCKER_CONTEXT ? process.env.DOCKER_HOST
      : JSON.parse(dockerOutput(["context", "inspect"]))[0]?.Endpoints?.docker?.Host;
    if (!endpoint?.startsWith("unix://") && !endpoint?.startsWith("npipe:////./pipe/")) {
      throw Error("Choose a local Docker context before starting the workbench.");
    }
    if (dockerOutput(["info", "--format", "{{.OSType}}"]) !== "linux") {
      throw Error("Select the Linux containers engine in Docker Desktop.");
    }
  } catch (error) {
    if (!error.code && error.status == null) throw error;
    throw Error("Start Docker Desktop with Linux containers, then run this command again.");
  }
}

function compose(profile, token, args, capture = false) {
  const cmd = ["compose", "--project-name", profile.project, "--file", composeFile, ...args];
  const env = { ...process.env, POCKET_COVE_WORKBENCH_TOKEN: token };
  if (capture) return dockerOutput(cmd, env);
  const result = spawnSync("docker", cmd, { env, stdio: "inherit", windowsHide: true });
  if (result.error || result.status !== 0) throw Error("Docker Compose could not complete " + args[0]);
}

async function waitReady(url, token) {
  for (let attempt = 0; attempt < 30; attempt++) {
    try {
      const response = await fetch(url + "/health", {
        headers: { authorization: "Bearer " + token }, redirect: "error", signal: AbortSignal.timeout(1500),
      });
      if (response.ok && (await response.json()).service === "pocket-cove-workbench") return;
    } catch { /* Container may still be starting. */ }
    await delay(350);
  }
  throw Error("The new workbench did not pass its local health check. The gateway configuration was kept.");
}

function atomicJson(path, data) {
  const temporary = path + "." + randomBytes(8).toString("hex") + ".tmp";
  writeFileSync(temporary, JSON.stringify(data, null, 2) + "\n", { mode: 0o600, flag: "wx" });
  try { renameSync(temporary, path); }
  finally { try { unlinkSync(temporary); } catch (error) { if (error.code !== "ENOENT") throw error; } }
}

export async function provision(file, stop, operations = {}) {
  const profile = profileFor(file);
  assertProfile(profile, readConfig(profile.config));
  const engine = operations.engine ?? checkEngine;
  const run = operations.compose ?? compose;
  if (stop) {
    // A user can also return to the embedded ledger after shutting down Docker.
    let running = true;
    try { engine(); } catch { running = false; }
    if (running && existsSync(profile.secret)) run(profile, readToken(profile, false), ["stop", "ledger"]);
  } else {
    engine();
    const token = readToken(profile, true);
    run(profile, token, ["up", "--detach", "--build", "ledger"]);
    const endpoint = run(profile, token, ["port", "ledger", "8766"], true);
    if (!/^127\.0\.0\.1:[1-9]\d{0,4}$/.test(endpoint) || Number(endpoint.split(":")[1]) > 65535) {
      throw Error("The ledger did not publish an IPv4 loopback endpoint. Check the Compose port mapping.");
    }
    const url = "http://" + endpoint;
    await (operations.ready ?? waitReady)(url, token);
    atomicJson(profile.connection, { url, token });
  }
  const current = readConfig(profile.config);
  assertProfile(profile, current);
  const path = stop ? null : relative(dirname(profile.config), profile.connection);
  if ((current.apmConnectionFile ?? null) !== path) {
    current.apmConnectionFile = path;
    atomicJson(profile.config, current);
  }
  return profile;
}

function argumentsFor(argv) {
  let file = process.env.AGENT_POCKET_CONFIG || join(homedir(), ".agent-pocket", "gateway.json");
  let stop = false;
  for (let i = 0; i < argv.length; i++) {
    if (argv[i] === "--local") stop = true;
    else if (argv[i] === "--config" && argv[i + 1]) file = argv[++i];
    else throw Error("Usage: node deploy/workbench/up.mjs [--config <gateway.json>] [--local]");
  }
  return { file, stop };
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try {
    const { file, stop } = argumentsFor(process.argv.slice(2));
    const profile = await provision(file, stop);
    console.log("Workbench profile:", profile.project);
    console.log(stop ? "Switched back to the built-in workbench. Reopen START.cmd."
      : "Docker workbench is ready. Reopen START.cmd to use it.");
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
