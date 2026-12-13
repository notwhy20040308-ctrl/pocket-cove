import assert from "node:assert/strict";
import { execFile, execFileSync } from "node:child_process";
import { once } from "node:events";
import { mkdir, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { join } from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";
import { promisify } from "node:util";

const cli = fileURLToPath(new URL("../../../gateway/tools/setup/maintenance.mjs", import.meta.url));
const gatewayId = "1e86a913-807b-40d0-92ed-1093ab49640a";
const other = "af07d0ff-ad05-4a79-b673-42cab2d320e7";
const appKey = "synthetic-maintenance-key-123";
const version = "0.1.0-coordination.123";

async function fixture(t) {
  await mkdir(".tmp", { recursive: true });
  const dir = await mkdtemp(".tmp/maintenance-");
  t.after(() => rm(dir, { recursive: true, force: true }));
  const repo = join(dir, "checkout");
  await mkdir(repo);
  const git = (...args) => execFileSync("git", ["-c", "user.name=Test", "-c", "user.email=test@example.invalid",
    "-c", "commit.gpgsign=false", ...args], { cwd: repo, encoding: "utf8", windowsHide: true }).trim();
  git("init", "-q", "-b", "main");
  const commit = async value => {
    await writeFile(join(repo, "file"), value);
    git("add", "file");
    git("commit", "-qm", value);
    return git("rev-parse", "HEAD");
  };
  const head = await commit("initial");
  const state = { gatewayId, version, businessId: gatewayId, platforms: [], requests: [] };
  const server = createServer((req, res) => {
    const key = req.headers["x-pocket-app-key"];
    state.requests.push([req.method, req.url, key === appKey]);
    const health = req.url === "/api/health?readonly=1";
    res.setHeader("x-pocket-gateway-id", health ? state.gatewayId : state.businessId);
    if (key !== appKey || state.rejected) {
      res.writeHead(401).end(JSON.stringify({ error: "AUTH_REQUIRED", detail: appKey }));
    } else if (health) {
      res.end(JSON.stringify({ ok: true, app: "agent-pocket-gateway", gatewayId: state.gatewayId,
        version: state.version, detail: appKey }));
    } else {
      res.end(JSON.stringify({ ok: true, schemaVersion: 1, platforms: state.platforms, detail: appKey }));
    }
  });
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  t.after(() => { if (server.listening) server.close(); });
  const config = join(dir, "gateway.json");
  await writeFile(config, JSON.stringify({ port: server.address().port, host: "192.0.2.1", appKey }));
  await mkdir(join(dir, "gateway-runtime"));
  await writeFile(join(dir, "gateway-runtime", "gateway-id"), gatewayId + "\n");
  const run = async (phase, target = head) => {
    const env = { ...process.env };
    delete env.AGENT_POCKET_PORT;
    const { stdout, stderr, code = 0 } = await promisify(execFile)(process.execPath, [cli, phase,
      "--repo", repo, "--commit", target, "--version", version, "--config", config, "--gateway-id", gatewayId],
      { env, windowsHide: true }).catch(error => error);
    assert.ok(!(stdout + stderr).includes(appKey));
    assert.ok(stdout, stderr);
    const report = JSON.parse(stdout);
    assert.equal(code, report.ok ? 0 : 1);
    return report;
  };
  return { run, git, commit, repo, server, state, head, identity: join(dir, "gateway-runtime", "gateway-id") };
}

test("preflight and a fresh verify process authenticate and read the same gateway without writing", async t => {
  const { run, state, git } = await fixture(t);
  assert.equal((await run("preflight")).status, "already_current");
  assert.equal((await run("verify")).status, "verified");
  assert.deepEqual(state.requests, Array(2).fill([
    ["GET", "/api/health?readonly=1", false],
    ["GET", "/api/health?readonly=1", true],
    ["GET", "/api/agents/platforms?readonly=1", true],
  ]).flat());
  assert.equal(git("status", "--porcelain"), "");
});

test("missing local identity stays missing and no credentials are sent", async t => {
  const { run, identity, state } = await fixture(t);
  await rm(identity);
  assert.equal((await run("preflight")).status, "identity_unavailable");
  await assert.rejects(readFile(identity), { code: "ENOENT" });
  assert.deepEqual(state.requests, []);
});

test("a stale version, changed identity, rejected key or invalid platform read cannot pass verify", async t => {
  const { run, state } = await fixture(t);
  state.version = "0.1.0";
  assert.equal((await run("verify")).status, "version_mismatch");
  state.version = version;
  state.gatewayId = other;
  assert.equal((await run("verify")).status, "identity_mismatch");
  assert.equal(state.requests.at(-1)[1], "/api/health?readonly=1");
  state.gatewayId = gatewayId;
  state.rejected = true;
  assert.equal((await run("verify")).status, "auth_mismatch");
  state.rejected = false;
  state.businessId = other;
  assert.equal((await run("verify")).status, "identity_mismatch");
  state.businessId = gatewayId;
  state.platforms = {};
  assert.equal((await run("verify")).status, "invalid_business_read");
});

test("offline preflight reports local identity, dirty worktree, divergence and real merge conflicts", async t => {
  const { server, run, git, commit, head, repo } = await fixture(t);
  server.close();
  await once(server, "close");
  const offline = await run("preflight");
  assert.equal(offline.status, "unreachable");
  assert.equal(offline.gateway.localId, gatewayId);
  assert.equal(offline.git.head, head);
  await writeFile(join(repo, appKey), "untracked");
  assert.equal((await run("preflight")).git.worktree, "dirty");
  await rm(join(repo, appKey));
  git("checkout", "-qb", "target");
  const target = await commit("target");
  git("checkout", "-q", "main");
  assert.equal((await run("preflight", target)).git.relation, "fast_forward");
  await commit("local");
  assert.equal((await run("preflight", target)).git.relation, "diverged");
  assert.throws(() => git("merge", "target"));
  const before = git("status", "--porcelain");
  assert.equal((await run("preflight", target)).git.worktree, "conflict");
  assert.equal(git("status", "--porcelain"), before);
});
