import assert from "node:assert/strict";
import { mkdir, mkdtemp, rename, symlink, unlink, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { sha } from "../../../gateway/shared/common.mjs";
import { createCodexPlatform } from "../../../gateway/adapters/codex/index.mjs";
import { codexScheduledTasks } from "../../../gateway/adapters/codex/scheduled-tasks.mjs";

const evidence = resolve(process.env.AGENT_POCKET_EVIDENCE ?? join(tmpdir(), "agent-pocket-test"));
async function home() {
  await mkdir(evidence, { recursive: true });
  return mkdtemp(join(evidence, "codex-schedules-"));
}
async function definition(root, id, owner, { rule = "FREQ=MINUTELY;INTERVAL=20", state = "ACTIVE", name = id } = {}) {
  const folder = join(root, "automations", id);
  await mkdir(folder, { recursive: true });
  const text = [
    "version = 1", "id = " + JSON.stringify(id), 'kind = "heartbeat"', "name = " + JSON.stringify(name),
    'prompt = """secret instruction', 'target_thread_id = "other"', 'status = "PAUSED"', '"""',
    'cwds = ["private workspace"]', "target_thread_id = " + JSON.stringify(owner),
    "status = " + JSON.stringify(state), "rrule = " + JSON.stringify(rule),
  ].join("\n");
  await writeFile(join(folder, "automation.toml"), text);
}

test("native TOML ownership and matching local scheduler clock flow through desktop and managed routing", async t => {
  const root = await home(), desktop = join(root, "desktop"), managed = join(root, "managed");
  await definition(desktop, "automation-2", "shared", { name: '状态 "A"' });
  await definition(desktop, "other-task", "other");
  await definition(managed, "managed-task", "shared", { state: "PAUSED", rule: "FREQ=WEEKLY;BYDAY=MO;BYHOUR=10;BYMINUTE=0" });
  await mkdir(join(desktop, "sqlite"));
  const db = new DatabaseSync(join(desktop, "sqlite", "codex.db"));
  db.exec("CREATE TABLE automations (id TEXT PRIMARY KEY,target_thread_id TEXT,kind TEXT,status TEXT,rrule TEXT,next_run_at INTEGER,remote_host TEXT)");
  const insert = db.prepare("INSERT INTO automations VALUES(?,?,'heartbeat','ACTIVE','FREQ=MINUTELY;INTERVAL=20',?,NULL)");
  insert.run("automation-2", "shared", Date.parse("2040-04-05T06:07:08.009Z"));
  insert.run("other-task", "wrong-owner", Date.now());
  db.close();

  const platform = createCodexPlatform({ stateDir: join(root, "gateway"), codexHome: desktop, codexManagedHome: managed }, {});
  t.after(() => platform.close());
  const worker = "managed-" + sha(process.platform === "win32" ? managed.toLowerCase() : managed).slice(0, 12) + "-";
  assert.deepEqual(await platform.session.scheduledTasks("shared"), { availability: "available", tasks: [
    { id: "automation-2", name: '状态 "A"', state: "active", cadence: { unit: "minute", interval: 20 }, nextRunAt: "2040-04-05T06:07:08.009Z" },
  ] });
  assert.deepEqual(await platform.session.scheduledTasks("other"), { availability: "available", tasks: [
    { id: "other-task", name: "other-task", state: "active", cadence: { unit: "minute", interval: 20 } },
  ] });
  assert.deepEqual(await platform.session.scheduledTasks(worker + "shared"), { availability: "available", tasks: [
    { id: "managed-task", name: "managed-task", state: "paused", cadence: { unit: "week", interval: 1 } },
  ] });
  assert.deepEqual(await platform.session.scheduledTasks("empty"), { availability: "available", tasks: [] });
});

test("latest scheduled result belongs to one owner, exact task and native heartbeat turn",async()=>{
  const root=await home(), file=join(root,"rollout.jsonl");
  await definition(root,"weekly","mine");
  await mkdir(join(root,"sqlite"));
  const db=new DatabaseSync(join(root,"sqlite","codex.db"));
  const time=Date.parse("2026-12-14T02:05:03.397Z");
  db.exec("CREATE TABLE automations(id TEXT,target_thread_id TEXT,kind TEXT,status TEXT,rrule TEXT,next_run_at INTEGER,last_run_at INTEGER)");
  db.prepare("INSERT INTO automations VALUES('weekly','mine','heartbeat','ACTIVE','FREQ=MINUTELY;INTERVAL=20',NULL,?)").run(time);
  const trigger="automation_heartbeat_scheduled";
  const rows=(turn,task,kind=trigger)=>[
    {type:"event_msg",timestamp:new Date(time+1000),payload:{type:"task_started",turn_id:turn,turn_attribution:{turn_trigger:kind}}},
    {type:"event_msg",timestamp:new Date(time+3000),payload:{type:"task_complete",turn_id:turn,
      last_agent_message:"<heartbeat><automation_id>"+task+"</automation_id><decision>DONT_NOTIFY</decision><message>"+turn+"</message></heartbeat>"}},
  ];
  await writeFile(file,[...rows("correct","weekly"),...rows("other","another"),...rows("quoted","weekly","user")]
    .map(r=>JSON.stringify(r)+"\n").join(""));
  const read=()=>codexScheduledTasks(root,{rollout:async()=>file})("mine");
  try {
    assert.deepEqual((await read()).tasks[0].lastRun,{triggeredAt:new Date(time).toISOString(),
      finishedAt:new Date(time+3000).toISOString(),summary:"correct",silent:true});
    db.prepare("UPDATE automations SET last_run_at=?").run(time+1200000);
    assert.deepEqual((await read()).tasks[0].lastRun,{triggeredAt:new Date(time+1200000).toISOString()});
    db.exec("UPDATE automations SET target_thread_id='another'");
    assert.equal((await read()).tasks[0].lastRun,undefined);
  } finally { db.close(); }
});

test("missing optional store, malformed and oversized definitions, and unsupported recurrence", async () => {
  const root = await home();
  const read = () => codexScheduledTasks(root)("thread");
  assert.deepEqual(await read(), { availability: "available", tasks: [] });
  await definition(root, "multi", "thread", { state: "FUTURE", rule: "FREQ=WEEKLY;BYDAY=MO,WE" });
  assert.deepEqual(await read(), { availability: "available", tasks: [{ id: "multi", name: "multi", state: "unknown" }] });
  const file = join(root, "automations", "multi", "automation.toml");
  await writeFile(file, 'prompt = """unclosed\nid="private"');
  assert.deepEqual(await read(), { availability: "unavailable", tasks: [] });
  await writeFile(file, Buffer.alloc(128 * 1024 + 1));
  assert.deepEqual(await read(), { availability: "unavailable", tasks: [] });
});

test("a linked automations directory cannot expose a different home", async () => {
  const root = await home(), outside = join(root, "sibling"), local = join(root, "local");
  await mkdir(local);
  await definition(outside, "hidden", "same-id");
  await symlink(join(outside, "automations"), join(local, "automations"), process.platform === "win32" ? "junction" : "dir");
  assert.deepEqual(await codexScheduledTasks(local)("same-id"), { availability: "unavailable", tasks: [] });
});

test("concurrent session streams share and refresh one bounded home snapshot, including read failures", async () => {
  let calls = 0, clock = 0;
  const read = codexScheduledTasks("home", { now: () => clock, read: async () => {
    if (++calls === 2) throw new Error("permission denied");
    return new Map([["a", [{ id: "a" }]]]);
  } });
  const [a,b] = await Promise.all([read("a"),read("b")]);
  assert.equal(a.tasks.length, 1);
  assert.equal(b.tasks.length, 0);
  clock = 5_000;
  await read("b");
  assert.equal(calls, 1);
  clock = 30_000;
  assert.equal((await read("a")).availability, "unavailable");
  clock = 32_000;
  assert.equal((await read("b")).availability, "unavailable");
  assert.equal(calls, 2);
  clock = 40_000;
  assert.equal((await read("a")).availability, "available");
  assert.equal(calls, 3);
});

test("new directories, delayed TOML writes, pause, atomic replacement and removal take effect within the cache TTL", async () => {
  const root = await home(), read = codexScheduledTasks(root, { now: () => 0 });
  assert.deepEqual((await read("owner")).tasks, []);
  const folder = join(root, "automations", "new"), file = join(folder, "automation.toml");
  await mkdir(folder, { recursive: true });
  assert.deepEqual((await read("owner")).tasks, []);
  await definition(root, "new", "owner");
  assert.equal((await read("owner")).tasks[0].state, "active");
  await definition(root, "new", "owner", { state: "PAUSED" });
  assert.equal((await read("owner")).tasks[0].state, "paused");
  const staging = join(root, "staging");
  await definition(staging, "new", "replacement");
  await rename(join(staging, "automations", "new", "automation.toml"), file);
  const [previous, replacement] = await Promise.all([read("owner"), read("replacement")]);
  assert.deepEqual(previous.tasks, []);
  assert.equal(replacement.tasks[0].state, "active");
  await unlink(file);
  assert.deepEqual(await read("replacement"), { availability: "available", tasks: [] });
});

test("a mutation during the shared native read cannot publish the superseded task", async () => {
  const started = Promise.withResolvers(), release = Promise.withResolvers();
  let generation = 0, calls = 0;
  const read = codexScheduledTasks("home", { now: () => 0, revision: async () => generation, read: async () => {
    const result = new Map([["owner", [{ id: ++calls === 1 ? "previous" : "current" }]]]);
    if (calls === 1) {
      started.resolve();
      await release.promise;
    }
    return result;
  } });
  const first = read("owner");
  await started.promise;
  generation++;
  const second = read("owner");
  release.resolve();
  for (const result of await Promise.all([first, second])) assert.deepEqual(result.tasks, [{ id: "current" }]);
  assert.equal(calls, 2);
});
