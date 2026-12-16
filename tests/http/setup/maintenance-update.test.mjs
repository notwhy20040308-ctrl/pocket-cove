import assert from "node:assert/strict";
import { execFile, execFileSync, fork } from "node:child_process";
import { randomUUID } from "node:crypto";
import { once } from "node:events";
import { mkdir, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { join, resolve } from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";
import { DatabaseSync } from "node:sqlite";
import { promisify } from "node:util";

const cli = fileURLToPath(new URL("../../../gateway/tools/setup/maintenance.mjs", import.meta.url));

// Each commit serves its own version, independent of the CLI's requested target.
const gateway = String.raw`
import { randomBytes } from "node:crypto";
import { appendFileSync, readFileSync, unlinkSync, writeFileSync } from "node:fs";
import { createServer } from "node:http";
import { join } from "node:path";
import { fileURLToPath } from "node:url";

const { port, appKey, runtimeDirectory: state } = JSON.parse(readFileSync(process.env.AGENT_POCKET_CONFIG));
appendFileSync(join(state, "starts"), version + "\n");
if (version === "1.0.2") process.exit(42);
const gatewayId = readFileSync(join(state, "gateway-id"), "utf8").trim();
const control = join(state, "control.json");
const token = randomBytes(32).toString("hex");
const server = createServer((req, res) => {
  res.setHeader("content-type", "application/json");
  res.setHeader("x-pocket-gateway-id", gatewayId);
  if (req.method === "POST" && req.url === "/__agent_pocket/stop" && req.headers["x-pocket-control"] === token) {
    unlinkSync(control);
    res.end(JSON.stringify({ ok: true, stopped: true }));
    server.close();
  } else if (req.headers["x-pocket-app-key"] !== appKey) {
    res.writeHead(401).end(JSON.stringify({ error: "AUTH_REQUIRED" }));
  } else if (req.url === "/api/health?readonly=1") {
    res.end(JSON.stringify({ ok: true, app: "agent-pocket-gateway", version, gatewayId }));
  } else if (req.url === "/api/agents/platforms?readonly=1") {
    res.end(JSON.stringify({ ok: true, schemaVersion: 1, platforms: [] }));
  } else {
    res.writeHead(404).end();
  }
});
server.listen(port, "127.0.0.1", () => {
  const marker = { pid: process.pid, entry: fileURLToPath(import.meta.url), mode: "combined", token, port: server.address().port };
  writeFileSync(control, JSON.stringify(marker));
  process.send?.(marker.port);
});
// Bound the lifetime of detached children even if the test runner itself is interrupted.
setTimeout(() => process.exit(1), 120_000).unref();
`;

test("update survives its CLI, skips a current release and restores the live checkout after startup failure", async t => {
  await mkdir(".tmp", { recursive: true });
  const dir = await mkdtemp(resolve(".tmp/maintenance-update-"));
  const repo = join(dir, "checkout");
  const entry = join(repo, "gateway", "main.mjs");
  const state = join(dir, "runtime");
  const config = join(dir, "gateway.json");
  const gatewayId = randomUUID();
  const appKey = randomUUID();
  const env = { ...process.env };
  delete env.AGENT_POCKET_PORT;
  delete env.AGENT_POCKET_HOST;
  delete env.AGENT_POCKET_CONFIG;
  let initial;
  t.after(async () => {
    try {
      const marker = await readFile(join(state, "control.json"), "utf8").then(JSON.parse).catch(() => null);
      if (marker?.entry === entry || marker?.entry?.startsWith(join(state,"standalone-releases"))) {
        const response = await fetch("http://127.0.0.1:" + marker.port + "/__agent_pocket/stop", {
          method: "POST", headers: { "X-Pocket-Control": marker.token, Connection: "close" },
          signal: AbortSignal.timeout(3000),
        });
        assert.equal(response.status, 200);
        await response.text();
      }
    } finally {
      if (initial?.exitCode === null && initial.signalCode === null) initial.kill();
      await rm(dir, { recursive: true, force: true, maxRetries: 5 });
    }
  });

  await mkdir(join(repo, "gateway"), { recursive: true });
  const git = (...args) => execFileSync("git", ["-c", "user.name=Test", "-c", "user.email=test@example.invalid",
    "-c", "commit.gpgsign=false", ...args], { cwd: repo, encoding: "utf8", windowsHide: true, stdio: "pipe" }).trim();
  git("init", "-q", "-b", "main");
  const release = async version => {
    await writeFile(entry, "const version = " + JSON.stringify(version) + ";\n" + gateway);
    git("add", "gateway/main.mjs");
    git("commit", "-qm", version);
    return { version, commit: git("rev-parse", "HEAD") };
  };
  const a = await release("1.0.0");
  git("checkout", "-qb", "releases");
  const b = await release("1.0.1");
  const c = await release("1.0.2");
  git("checkout", "-q", "main");

  await mkdir(state);
  await writeFile(join(state, "gateway-id"), gatewayId + "\n");
  const settings = { host: "127.0.0.1", port: 0, runtimeDirectory: state, appKey };
  await writeFile(config, JSON.stringify(settings));
  initial = fork(entry, [], { cwd: repo, env: { ...env, AGENT_POCKET_CONFIG: config }, windowsHide: true });
  const [port] = await once(initial, "message", { signal: AbortSignal.timeout(5000) });
  const original = JSON.stringify({ ...settings, port });
  await writeFile(config, original);

  const run = async (phase, { version, commit }, expected, exitCode = 0) => {
    const { stdout, stderr, code = 0 } = await promisify(execFile)(process.execPath, [
      cli, phase, "--repo", repo, "--config", config, "--gateway-id", gatewayId, "--version", version, "--commit", commit,
    ], { env, windowsHide: true, timeout: 45_000 }).catch(error => error);
    assert.ok(!(stdout + stderr).includes(appKey));
    assert.equal(code, exitCode, [stdout, stderr].filter(Boolean).join("\n"));
    const report = JSON.parse(stdout);
    assert.equal(report.status, expected, stdout);
    assert.equal(report.ok, exitCode === 0);
    assert.equal(await readFile(config, "utf8"), original);
  };
  const verify = async target => {
    assert.equal(git("rev-parse", "HEAD"), target.commit);
    await run("verify", target, "verified");
  };
  const starts = async () => (await readFile(join(state, "starts"), "utf8")).trim().split("\n");

  await verify(a);
  const pending = new DatabaseSync(join(state, "operations.sqlite"));
  try {
    pending.exec("CREATE TABLE operations(phase TEXT,outcome TEXT); INSERT INTO operations VALUES('recorded','queued')");
    await run("update", b, "operations_pending", 1);
    assert.deepEqual(await starts(), [a.version]);
    pending.exec("UPDATE operations SET outcome='completed'");
  } finally { pending.close(); }
  await run("update", b, "updated");
  await verify(b);
  await run("update", b, "already_current");
  assert.deepEqual(await starts(), [a.version, b.version]);
  await run("update", c, "rolled_back", 1);
  await verify(b);
  const launches = await starts();
  assert.ok(launches.includes(c.version), "the failing release must actually launch");
  assert.equal(launches.at(-1), b.version);
  const live = JSON.parse(await readFile(join(state,"control.json"),"utf8"));
  const stopped = await fetch("http://127.0.0.1:" + port + "/__agent_pocket/stop", {
    method:"POST", headers:{"X-Pocket-Control":live.token, Connection:"close"},
  });
  assert.equal(stopped.status,200);
  await stopped.text();
  await run("recover", b, "recovered");
  await verify(b);
  await run("recover", b, "already_current");
  assert.equal((await starts()).length, launches.length + 1);
});
