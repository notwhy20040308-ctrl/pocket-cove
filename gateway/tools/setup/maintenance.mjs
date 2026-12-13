import { execFileSync } from "node:child_process";
import { readFile } from "node:fs/promises";
import { get } from "node:http";
import { join } from "node:path";
import { parseArgs } from "node:util";
import { readConfig } from "../../config.mjs";
import { gatewayIdHeader, platformsPath } from "../../contracts/mobile-routes.mjs";
import { probeGatewayHealth } from "./up.mjs";

const usage = [
  "node gateway/tools/setup/maintenance.mjs preflight|verify|update|recover --config <gateway.json> --gateway-id <UUID> --version <service-version> --commit <local-commit-SHA> [--repo <checkout>]",
  "preflight and verify are read-only. update uses a local fast-forward commit on a standalone checkout.",
  "recover restarts an offline standalone gateway only at the current local commit.",
  "Run verify from a fresh shell after the updating session has closed.",
  "Exit 0 = checks passed, 1 = blocked or unverified, 2 = usage error.",
  "Preflight does not check active tasks, launch method, rollback availability or phone access.",
].join("\n");
const uuid = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
const serviceVersion = /^\d+\.\d+\.\d+[-+.\w]{0,80}$/;

function inspectCheckout(cwd, commit) {
  const git = (...args) => execFileSync("git", ["--no-optional-locks", ...args], {
    cwd, encoding: "utf8", windowsHide: true, timeout: 10_000, stdio: ["ignore", "pipe", "pipe"],
    env: { ...process.env, GIT_NO_LAZY_FETCH: "1" },
  }).trimEnd();
  const result = { worktree: "unknown", relation: "unknown" };
  try {
    result.head = git("rev-parse", "--verify", "HEAD");
    const entries = git("status", "--porcelain=v2", "-z", "--untracked-files=normal").split("\0");
    let changes = 0;
    let conflicts = 0;
    for (let i = 0; i < entries.length && entries[i]; i++) {
      changes++;
      if (entries[i].startsWith("u ")) conflicts++;
      if (entries[i].startsWith("2 ")) i++; // Renames include the original path as a second record.
    }
    Object.assign(result, { changes, conflicts, worktree: conflicts ? "conflict" : changes ? "dirty" : "clean" });
    result.target = git("rev-parse", "--verify", commit + "^{commit}");
    if (result.head === result.target) result.relation = "current";
    else {
      const base = git("merge-base", result.head, result.target);
      result.relation = base === result.head ? "fast_forward" : base === result.target ? "ahead" : "diverged";
    }
  } catch { /* Keep the observations collected before a missing checkout, object or common ancestor. */ }
  return result;
}

async function readPlatforms({ port, appKey }, gatewayId) {
  const response = await new Promise((resolve, reject) => {
    get({ hostname: "127.0.0.1", port, path: platformsPath + "?readonly=1",
      signal: AbortSignal.timeout(3000), headers: { "X-Pocket-App-Key": appKey, Connection: "close" },
    }, resolve).on("error", reject);
  });
  try {
    if (response.statusCode !== 200) return "business_unavailable";
    if (response.headers[gatewayIdHeader]?.toLowerCase() !== gatewayId) return "identity_mismatch";
    let text = "";
    response.setEncoding("utf8");
    for await (const chunk of response) {
      text += chunk;
      if (text.length > 256 * 1024) return "invalid_business_read";
    }
    const body = JSON.parse(text);
    return body?.ok === true && Array.isArray(body.platforms) ? "ready" : "invalid_business_read";
  } catch (error) {
    return error instanceof SyntaxError ? "invalid_business_read" : "business_unavailable";
  } finally {
    response.destroy();
  }
}

async function inspectGateway(configPath, expectedId) {
  const result = { state: "config_unavailable", business: "not_checked" };
  const config = await readConfig(configPath).catch(() => null);
  if (!config?.port) return result;
  const { port, appKey, stateDir } = config;
  result.port = port;
  // loadGatewayId would create or repair a missing identity during inspection.
  const saved = await readFile(join(stateDir, "gateway-id"), "utf8").catch(() => "");
  result.localId = uuid.test(saved.trim()) ? saved.trim().toLowerCase() : null;
  if (result.localId !== expectedId) {
    return { ...result, state: result.localId ? "identity_mismatch" : "identity_unavailable" };
  }
  const anonymous = await probeGatewayHealth({ port });
  if (anonymous.state !== "auth_required") {
    return { ...result, state: anonymous.state === "ready" ? "unexpected_anonymous_access" : anonymous.state };
  }
  const { state, health } = await probeGatewayHealth({ port, appKey, timeoutMs: 3000 });
  if (state !== "ready") return { ...result, state };
  result.gatewayId = uuid.test(health.gatewayId) ? health.gatewayId.toLowerCase() : null;
  if (result.gatewayId !== expectedId) return { ...result, state: "identity_mismatch" };
  if (typeof health.version !== "string" || !serviceVersion.test(health.version) || health.version.includes(appKey)) {
    return { ...result, state: "version_unavailable" };
  }
  result.version = health.version;
  result.business = await readPlatforms(config, expectedId).catch(() => "business_unavailable");
  return { ...result, state: result.business };
}

function outcome(phase, git, gateway, version) {
  if (git.worktree !== "clean") return "worktree_" + git.worktree;
  if (["unknown", "ahead", "diverged"].includes(git.relation)) return "commit_" + git.relation;
  if (gateway.state !== "ready") return gateway.state;
  if (phase === "verify") {
    if (git.relation !== "current") return "commit_mismatch";
    return gateway.version === version ? "verified" : "version_mismatch";
  }
  if (git.relation === "fast_forward") return "update_pending";
  return gateway.version === version ? "already_current" : "version_mismatch";
}

async function main() {
  const args = parseArgs({ allowPositionals: true, options: {
    config: { type: "string" }, repo: { type: "string", default: process.cwd() },
    "gateway-id": { type: "string" }, version: { type: "string" }, commit: { type: "string" },
    help: { type: "boolean", short: "h" },
  } });
  if (args.values.help) return console.log(usage);
  const [phase] = args.positionals;
  const { config, repo, "gateway-id": id, version, commit } = args.values;
  if (args.positionals.length !== 1 || !["preflight", "verify", "update", "recover"].includes(phase) || !config ||
      !repo || !uuid.test(id) || !serviceVersion.test(version) || !/^[0-9a-f]{7,64}$/i.test(commit)) {
    throw new Error("Invalid arguments");
  }
  const checkout = () => inspectCheckout(repo, commit);
  const git = checkout();
  const gateway = await inspectGateway(config, id.toLowerCase()).catch(() => ({ state: "probe_failed" }));
  let status = outcome(phase, git, gateway, version);
  let update;
  if (phase === "update" && status === "update_pending") {
    const {updateStandalone} = await import("./standalone-update.mjs");
    update = await updateStandalone({repo,config:await readConfig(config),git,gateway,version,checkout,
      inspect:()=>inspectGateway(config,id.toLowerCase())}).catch(()=>({status:"update_unconfirmed"}));
    status = update.status;
  }
  if (phase === "recover") {
    if (git.relation !== "current") status = "commit_mismatch";
    if (status === "unreachable" && gateway.localId === id.toLowerCase()) {
      const {recoverStandalone} = await import("./standalone-update.mjs");
      update = await recoverStandalone({repo,config:await readConfig(config),version,
        inspect:()=>inspectGateway(config,id.toLowerCase())}).catch(()=>({status:"recovery_unconfirmed"}));
      status = update.status;
    }
  }
  const current = update ? await inspectGateway(config, id.toLowerCase()).catch(()=>({state:"probe_failed"})) : gateway;
  const finalCheckout = update ? checkout() : git;
  if (update && ["updated","recovered"].includes(status) && outcome("verify",finalCheckout,current,version)!=="verified") {
    status = "result_unconfirmed";
  }
  const ok = ["verified", "already_current", "update_pending", "updated", "recovered"].includes(status);
  console.log(JSON.stringify({ phase, checkedAt: new Date().toISOString(), ok, status, git:finalCheckout, gateway:current, update,
    expected: { gatewayId: id, version, commit }, unchecked: ["active_tasks", "launch_method", "rollback", "independent_session", "phone"] }));
  process.exitCode = ok ? 0 : 1;
}

main().catch(() => {
  console.error(usage);
  process.exitCode = 2;
});
