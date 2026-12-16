import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { randomBytes, randomUUID } from "node:crypto";
import { once } from "node:events";
import { mkdir, mkdtemp, readFile, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { setTimeout as delay } from "node:timers/promises";
import test from "node:test";
import { createCodexPlatform } from "../../../gateway/adapters/codex/index.mjs";
import { desktopControl } from "../../../gateway/adapters/codex/native-control.mjs";
import { sha } from "../../../gateway/shared/common.mjs";

async function until(read, accepts) {
  const deadline = Date.now() + 5000;
  while (Date.now() < deadline) {
    const value = await read().catch(() => undefined);
    if (accepts(value)) return value;
    await delay(50);
  }
  assert.fail("Timed out waiting for fixture");
}
async function fixture(t, startingMode = "active") {
  const evidence = resolve(process.env.AGENT_POCKET_EVIDENCE ?? join(tmpdir(), "agent-pocket-test"));
  await mkdir(evidence, { recursive: true });
  const root = await mkdtemp(join(evidence, "iss333-clear-")), home = join(root, "home"), managed = join(root, "managed");
  const mode = value => writeFile(join(root, "mode"), value);
  await mode(startingMode);
  await mkdir(home);
  await mkdir(managed);
  const target = randomUUID(), archived = randomUUID(), foreign = randomUUID();
  const db = new DatabaseSync(join(home, "state_5.sqlite"));
  db.exec("CREATE TABLE threads(id TEXT,title TEXT,updated_at INTEGER,preview TEXT,rollout_path TEXT,archived INTEGER)");
  for (const id of [target, archived, foreign]) {
    db.prepare("INSERT INTO threads VALUES(?, 'fixture', 0, '', NULL, ?)").run(id, Number(id === archived));
  }
  db.close();
  const token = randomBytes(32).toString("hex");
  const registration = { controlFile: join(root, "bridge-ready.json"), tokenFile: join(root, "bridge.auth"), sessions: [target] };
  await writeFile(registration.tokenFile, token);
  const bridgeFile = join(import.meta.dirname, "../../../gateway/tools/codex-desktop-control/stdio-bridge.mjs");
  const bridge = spawn(process.execPath, [bridgeFile, join(import.meta.dirname, "goal-clear-child.cjs")], {
    windowsHide: true, stdio: ["pipe", "ignore", "inherit"], env: { ...process.env, CODEX_HOME: home,
      POCKET_PROBE_ROOT: root, POCKET_PROBE_MODE: "isolated", POCKET_PROBE_TOKEN: token, POCKET_PROBE_CODEX: process.execPath, QA_THREAD: target },
  });
  const exit = once(bridge, "exit");
  t.after(async () => { bridge.stdin.end(); await exit; });
  bridge.stdin.write(JSON.stringify({ id: 1, method: "initialize" }) + "\n");
  const native = desktopControl(registration);
  await until(() => readFile(join(root, "probed")), Boolean);
  await until(() => native.status(), s => s?.initialized && (startingMode === "old" || s.goalClearVersion === 1));
  const platform = createCodexPlatform({ codexHome: home, codexManagedHome: managed,
    codexNativeDesktop: registration, stateDir: join(root, "gateway") }, {});
  t.after(() => platform.close());
  const workerId = "managed-" + sha(process.platform === "win32" ? managed.toLowerCase() : managed).slice(0, 12) + "-" + target;
  const calls = async () => (await readFile(join(root, "clear-calls"), "utf8").catch(() => "")).split("\n").filter(Boolean).length;
  const resumeCalls = async () => (await readFile(join(root, "resume-calls"), "utf8").catch(() => "")).split("\n").filter(Boolean).length;
  return { api: platform.session, target, foreign, archived, workerId, native, calls, resumeCalls, mode };
}

test("old native server offers goal creation but cannot advertise or enter the protected clear route", async t => {
  const { api, target, native, calls } = await fixture(t, "old");
  assert.equal((await native.status()).goalCommandVersion, 1);
  assert.equal((await native.status()).goalClearVersion, undefined);
  assert.equal(await api.canClearGoal(target), false);
  await assert.rejects(api.clearGoal(target), { code: "CODEX_GOAL_UNAVAILABLE" });
  await assert.rejects(native.call("thread/goal/clear-checked", { threadId: target }), { upstreamStatus: 422 });
  assert.equal(await calls(), 0);
});

test("clearing verifies owner and readback, serializes native mutations, keeps read-only probes unloaded, and resumes on demand when clearing", async t => {
  const { api, target, foreign, archived, workerId, native, calls, resumeCalls, mode } = await fixture(t);
  const clear = () => api.clearGoal(target);
  assert.equal(await api.canClearGoal(target), true);
  for (const [id, code] of [[foreign, "CODEX_GOAL_UNAVAILABLE"], [archived, "SESSION_READ_ONLY"], [workerId, "CODEX_GOAL_UNAVAILABLE"]]) {
    assert.equal(await api.canClearGoal(id), false);
    await assert.rejects(api.clearGoal(id), { code });
  }
  for (const state of ["other-goal","empty"]) {
    await mode(state);
    assert.equal(await api.canClearGoal(target), false);
    await assert.rejects(clear(), { status: 409 });
  }
  await mode("unloaded-resume-fail");
  assert.equal(await api.canClearGoal(target), true);
  assert.equal(await resumeCalls(), 0);
  await assert.rejects(clear(), { status: 409, code: "CODEX_GOAL_UNAVAILABLE" });
  assert.ok((await resumeCalls()) >= 1);
  assert.equal(await calls(), 0);
  await assert.rejects(native.call("thread/goal/clear", { threadId: target }), { upstreamStatus: 422 });
  await assert.rejects(native.call("thread/goal/clear-checked", { threadId: target, origin: "automatic" }), { upstreamStatus: 422 });
  assert.equal(await calls(), 0);

  for (const [state, code] of [["rejected","CODEX_GOAL_CONFLICT"],["unchanged","CODEX_GOAL_CHANGED"],["stale","CODEX_GOAL_UNCONFIRMED"]]) {
    await mode(state);
    await assert.rejects(clear(), { code });
  }
  await mode("hold");
  const previous = await calls();
  const held = clear();
  await until(calls, count => count > previous);
  await assert.rejects(clear(), { code: "CODEX_GOAL_BUSY" });
  assert.deepEqual(await held, { cleared: true, goal: null });
  assert.equal(await api.canClearGoal(target), false);
  await assert.rejects(clear(), { code: "CODEX_GOAL_CHANGED" });
});

test("clearing a notLoaded thread with a goal resumes on demand without waking during canClearGoal", async t => {
  const { api, target, calls, resumeCalls } = await fixture(t, "unloaded");
  assert.equal(await api.canClearGoal(target), true);
  assert.equal(await resumeCalls(), 0);
  assert.equal(await calls(), 0);
  assert.deepEqual(await api.clearGoal(target), { cleared: true, goal: null });
  assert.equal(await resumeCalls(), 1);
  assert.equal(await calls(), 1);
  assert.equal(await api.canClearGoal(target), false);
});
