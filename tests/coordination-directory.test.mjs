import assert from "node:assert/strict";
import { test } from "node:test";
import { createCoordination } from "../gateway/application/coordination.mjs";
import { sessionDelivery } from "../gateway/application/session-delivery.mjs";
import { readProjectTimeline } from "../gateway/bff/project-timeline.mjs";
import { createProjectContext } from "../gateway/bff/apm/project-context.mjs";

function fixture() {
  const scans = [];
  const platforms = new Map();
  const projects = { metadata: () => () => ({}), snapshot: () => ({ tasks: [], projects: [], bindings: [] }) };
  let pause;
  for (const id of ["one", "two", "three", "four"]) {
    let version = 0;
    const summary = () => ({ id: id + ":main", agent: id, writable: true, status: "idle",
      title: String(version), updatedAt: "2026-11-28T12:00:00.000Z" });
    const session = {
      async list() {
        scans.push(id);
        const row = summary();
        await pause;
        return [row];
      },
      create() { version++; return { id: "main", session: summary() }; },
      archive() { version++; }, unarchive() { version++; }, interrupt() { version++; return { stopped: true }; },
      turnAction() { version++; }, patchStudioConfig() { version++; },
    };
    platforms.set(id, { id, session, capabilities: { canCreate: true } });
  }
  const registry = { get: id => platforms.get(id), values: () => platforms.values(), label: id => id,
    parse: key => ({ id: "main", platform: platforms.get(key.split(":")[0]) }) };
  const deliveries = { send: async () => ({ state: "accepted" }) };
  const coordination = createCoordination({ registry, projectContext: projects, deliveries });
  return { scans, registry, coordination, projects, setPause(value) { pause = value; } };
}

test("home directory and project timeline share four scans through completion and for 2500 ms", async t => {
  t.mock.timers.enable({ apis: ["Date"], now: 1000 });
  const f = fixture();
  const scan = Promise.withResolvers();
  f.setPause(scan.promise);
  const list = () => f.coordination.list("all", 60, { includeExec: false, includeSubagents: false });
  const first = list(), second = list();
  const timeline = readProjectTimeline(f, "project", undefined, 60);
  await Promise.resolve();
  assert.equal(f.scans.length, 4);
  t.mock.timers.tick(1200);
  const pending = list();
  scan.resolve();
  const [a, b, groups, c] = await Promise.all([first, second, timeline, pending]);
  assert.deepEqual(a, b);
  assert.deepEqual(a, c);
  assert.equal(groups.projects[0].sessionCount, 4);
  t.mock.timers.tick(2499);
  (await f.coordination.readSessions("all", 100)).pop();
  assert.equal((await list()).length, 4);
  assert.equal(f.scans.length, 4);
  t.mock.timers.tick(1);
  await list();
  assert.equal(f.scans.length, 8);
  await f.coordination.list("all", 60, { includeSubagents: true });
  await f.coordination.list("all", 30);
  assert.equal(f.scans.length, 12);
});

test("filtered directories apply membership before the limit and count the same deduplicated visible window", async () => {
  const f = fixture();
  const rows = Array.from({ length: 110 }, (_, i) => ({
    id: "one:" + i, agent: "one", title: String(i), status: "idle", updatedAt: new Date(200000 - i * 1000).toISOString(),
  }));
  f.registry.get("one").session.list = limit => [...rows.slice(0, limit), rows[98]];
  f.projects.snapshot = () => ({ projects: [{ id: "selected" }], tasks: [], bindings: [], manual: new Map(),
    sessionProjectBindings: [{ sessionId: "one:105" }], projectRevision: "fixture" });
  f.projects.metadata = () => row => ({ fields: row.agent === "one" && Number(row.title) >= 98
    ? { projectId: "selected", project: { id: "selected", name: "Selected" } } : { projectId: null } });
  f.registry.get("one").session.directoryMember = async () => ({ ...rows[105], archived: true });
  const list = await f.coordination.listPage("all", 1, {}, "selected");
  assert.equal(list.partial, true);
  assert.deepEqual(list.sessions.map(row => row.id), ["one:98"]);
  const timeline = await readProjectTimeline(f, "project", "selected", 1);
  assert.equal(timeline.projects[0].sessionCount, 2);
  assert.equal(timeline.projects[0].entries[0].id, list.sessions[0].id);
});

test("project archives hide retired checkouts in mobile lists, timelines and pinned groups only", async () => {
  const { registry } = fixture();
  registry.parse = key => ({ id: key.split(":")[1], platform: registry.get("one") });
  const source = registry.get("one").session;
  const row = (id, workspace) => ({
    id: "one:" + id, agent: "one", title: "Old", workspace, status: "idle", writable: true,
    updatedAt: "2026-11-28T12:00:00.000Z",
  });
  const rows = [
    row("old", "E:/retired"), row("tree", String.raw`\\?\E:\Retired\.worktrees\gone`),
    row("manual", "E:/retired/sub"), row("cleared", "E:/retired/sub"),
    row("mission", "E:/retired/sub"), row("sibling", "E:/retired-live"),
    row("moved", "E:/elsewhere"), row("nested", "E:/retired/live/sub"),
    row("escaped", "E:/retired/../elsewhere"), row("posix", "/retired/.worktrees/gone"),
  ];
  source.list = limit => rows.slice(0, limit);
  source.pinnedSessions = () => ["one:old", "one:manual"];
  source.directoryMember = id => rows.find(r => r.id === "one:" + id);
  const state = {
    projects: [{ id: "live", workspaceRoots: ["E:/retired/live"] }], tasks: [], bindings: [],
    sessionProjectBindings: [{ sessionId: "one:mission", projectId: "live" }],
    archivedProjects: [{ id: "old", workspaceRoots: ["e:/retired/", "/retired"] }],
  };
  const manual = new Map([["one:manual", { id: "live" }], ["one:cleared", { id: null }], ["one:moved", { id: "old" }]]);
  const projectContext = createProjectContext({}, { snapshot: () => ({ manual }) }, { snapshot: () => state });
  const coordination = createCoordination({ registry, projectContext });
  const result = await coordination.listPage("one", 60);
  const visible = ["cleared", "escaped", "manual", "mission", "nested", "sibling"].map(id => "one:" + id);
  assert.deepEqual(result.sessions.map(r => r.id).sort(), visible);
  assert.equal(result.sessions.find(r => r.id === "one:cleared").projectSource, "manual");
  assert.equal(result.platformCounts.one, visible.length);
  const timeline = await readProjectTimeline({ registry, coordination }, "project", undefined, 60);
  assert.deepEqual(timeline.projects.flatMap(g => g.entries).filter(r => r.agent === "one").map(r => r.id).sort(), visible);
  assert.deepEqual((await coordination.groupMembers([], [])).sessions.map(r => r.id), ["one:manual"]);
  assert.equal((await coordination.runtimeListPage("one", 60)).sessions.length, rows.length);
  delete state.archivedProjects;
  const restored = await coordination.listPage("one", 60);
  assert.notEqual(restored.projectRevision, result.projectRevision);
  assert.equal(restored.sessions.length, rows.length);
});

test("mobile pages replenish a source when archived project rows fill its entire first slice", async () => {
  const { registry } = fixture();
  const rows = Array.from({ length: 312 }, (_, i) => ({
    id: "one:" + i, agent: "one", workspace: i < 310 ? "/retired/tree" : "/live", status: "idle",
    title: String(i), updatedAt: new Date(1000000 - i * 1000).toISOString(),
  }));
  registry.get("one").session.list = limit => rows.slice(0, limit);
  const projectContext = createProjectContext({}, null, { snapshot: () => ({
    projects: [], tasks: [], bindings: [], archivedProjects: [{ id: "old", workspaceRoots: ["/retired"] }],
  }) });
  const coordination = createCoordination({ registry, projectContext });
  const first = await coordination.listPage("one", 1);
  assert.deepEqual(first.sessions.map(r => r.id), ["one:310"]);
  assert.equal(first.hasMore, true);
  assert.deepEqual((await coordination.listPage("one", 1, {}, undefined, { offset: 1 })).sessions.map(r => r.id), ["one:311"]);
});

test("session mutations invalidate all cached directories and isolate a superseded scan", async () => {
  const f = fixture();
  const { coordination } = f;
  const peer = coordination.peer("one:main");
  const list = () => coordination.list("all", 60);
  const scan = Promise.withResolvers();
  f.setPause(scan.promise);
  const oldRead = list();
  await Promise.resolve();
  await peer.archive();
  f.setPause();
  assert.equal((await list()).find(x => x.agent === "one").title, "1");
  scan.resolve();
  assert.equal((await oldRead).find(x => x.agent === "one").title, "0");
  assert.equal((await list()).find(x => x.agent === "one").title, "1");
  for (const write of [
    () => coordination.createSession({ agent: "one" }), () => peer.send({ text: "hi" }),
    () => peer.steer({ text: "hi" }), () => peer.stop({}), () => peer.unarchive(),
    () => peer.turnAction({}), () => peer.patchStudioConfig({}),
  ]) {
    const before = f.scans.length;
    await write();
    await list();
    assert.equal(f.scans.length, before + 4);
  }
});


test("a failed platform read retries without rescanning healthy platforms", async () => {
  const { coordination, registry, scans } = fixture();
  const adapter = registry.get("one").session;
  const read = adapter.list;
  adapter.list = () => { throw new Error("temporary"); };
  assert.equal((await coordination.list("all", 60)).length, 3);
  adapter.list = read;
  assert.equal((await coordination.list("all", 60)).length, 4);
  assert.equal(scans.length, 4);
});

test("local queue cancellation invalidates the directory before replying", async t => {
  const { coordination, scans } = fixture();
  const sends = { get: () => ({ sessionId: "one:main", requestedMode: "queue" }), cancelWaiting: () => true };
  const delivery = sessionDelivery({ coordination, sends });
  t.after(delivery.stop);
  await coordination.list("all", 60);
  assert.equal((await delivery.queueAction("one:main", "op", "cancel")).changed, true);
  await coordination.list("all", 60);
  assert.equal(scans.length, 8);
});

test("listPage reports per-platform platformCounts even when limit or updatedAfterMs slices quieter platforms off page 0", async () => {
  const f = fixture();
  f.registry.get("one").session.list = () => [
    { id: "one:new-1", agent: "one", nativeId: "new-1", title: "New 1", status: "idle", updatedAt: "2026-12-17T10:00:00.000Z" },
    { id: "one:new-2", agent: "one", nativeId: "new-2", title: "New 2", status: "idle", updatedAt: "2026-12-17T09:00:00.000Z" },
  ];
  f.registry.get("two").session.list = () => [
    { id: "two:old-1", agent: "two", nativeId: "old-1", title: "Quiet 1", status: "idle", updatedAt: "2026-12-10T01:00:00.000Z" },
    { id: "two:old-2", agent: "two", nativeId: "old-2", title: "Quiet 2", status: "idle", updatedAt: "2026-12-09T01:00:00.000Z" },
  ];
  const page = await f.coordination.listPage("all", 1, {}, undefined, {
    updatedAfterMs: Date.parse("2026-12-16T00:00:00.000Z"),
  });
  assert.equal(page.sessions.length, 1);
  assert.equal(page.sessions[0].agent, "one");
  assert.equal(page.platformCounts?.one, 2);
  assert.equal(page.platformCounts?.two, 2);
});
