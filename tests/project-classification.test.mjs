import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdir, mkdtemp, rm, symlink, writeFile } from "node:fs/promises";
import { DatabaseSync } from "node:sqlite";
import { pathToFileURL } from "node:url";
import { sessionProjectOverrides } from "../gateway/storage/session-project-overrides.mjs";
import { antigravityAdapter } from "../gateway/adapters/antigravity/adapter.mjs";
import { antigravityTrajectorySource } from "../gateway/adapters/antigravity/trajectory-source.mjs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { createWorktreeIndex } from "../gateway/bff/apm/project-worktrees.mjs";
import { workspaceKey } from "../gateway/shared/workspace-path.mjs";
import { createProjectContext } from "../gateway/bff/apm/project-context.mjs";

test("linked worktrees map subprojects, junction aliases and multiple roots without crossing repositories", async t => {
  const dir = await mkdtemp(join(tmpdir(), "trees-"));
  t.after(() => rm(dir, { recursive: true, force: true }));
  const main = join(dir, "main"), tree = join(dir, "unrelated-name"), alias = join(dir, "alias");
  const second = join(dir, "second");
  const git = (...args) => execFileSync("git", ["-C", main, ...args], { windowsHide: true, stdio: "pipe" });
  await mkdir(join(main, "sub"), { recursive: true });
  await mkdir(second);
  git("init");
  await symlink(main, alias, process.platform === "win32" ? "junction" : "dir");
  const projects = [{ id: "main", workspace: alias }, { id: "sub", workspaceRoots: [join(main, "sub"), second] }];
  const build = createWorktreeIndex();
  const expect = (index, path, id, source, reason) => {
    const fields = index.resolve(path);
    assert.deepEqual([fields.projectId, fields.projectSource, fields.projectReason], [id, source, reason], path);
  };
  const initial = await build(projects);
  expect(initial, join(alias, "sub"), "sub", "cwd_prefix");
  expect(initial, second, "sub", "cwd_prefix");
  expect(initial, main, "main", "cwd_prefix");
  git("-c", "user.name=Fixture", "-c", "user.email=fixture@localhost", "commit", "--allow-empty", "-m", "fixture");
  git("worktree", "add", "--detach", tree);
  await mkdir(join(tree, "sub"));
  await writeFile(join(main, "untracked.txt"), "dirty");
  await writeFile(join(tree, "sub", "untracked.txt"), "dirty");
  const attached = await build(projects);
  expect(attached, tree, "main", "worktree_git_root");
  expect(attached, join(tree, "sub"), "sub", "worktree_git_root");
  expect(await createWorktreeIndex()(projects), join(tree, "sub"), "sub", "worktree_git_root");
  expect(await build([...projects, { id: "physical", workspace: tree }]), tree, "main", "worktree_git_root");
  expect(await build([...projects, { id: "other", workspace: alias }]), tree, null, "unassigned", "root_conflict");
  expect(await build([...projects, { id: "other", workspace: second }]), second, null, "unassigned", "root_conflict");
  const nested = join(tree, "nested");
  await mkdir(nested);
  git("-C", nested, "init");
  expect(attached, nested, null, "unassigned", "unregistered_path");
  const independent = join(main, "independent");
  await mkdir(independent);
  git("-C", independent, "init");
  expect(attached, independent, null, "unassigned", "unregistered_path");
  const sibling = main + "-old";
  await mkdir(sibling);
  expect(attached, sibling, null, "unassigned", "unregistered_path");
  git("worktree", "remove", "--force", tree);
  await mkdir(tree);
  expect(await build(projects), tree, null, "unassigned", "unregistered_path");
  assert.equal(workspaceKey("//?/UNC/Host/Share/"), "//host/share");
  assert.equal(workspaceKey("D:/"), "d:/");
});

test("a separate administrative directory preserves the registered cwd prefix", async t => {
  const dir = await mkdtemp(join(tmpdir(), "separate-gitdir-"));
  t.after(() => rm(dir, { recursive: true, force: true }));
  const main = join(dir, "main"), admin = join(dir, "admin"), linked = join(dir, "linked");
  await mkdir(main);
  const git = (...args) => execFileSync("git", ["-C", main, ...args], { windowsHide: true, stdio: "pipe" });
  git("init", "--separate-git-dir", admin);
  git("-c", "user.name=Fixture", "-c", "user.email=fixture@localhost", "commit", "--allow-empty", "-m", "fixture");
  git("worktree", "add", "--detach", linked);
  const index = await createWorktreeIndex()([{ id: "main", workspace: main }]);
  assert.deepEqual(index.resolve(main), { projectId: "main", projectSource: "cwd_prefix" });
  assert.deepEqual(index.resolve(linked), {
    projectId: null, projectSource: "unassigned", projectReason: "unregistered_path",
  });
});

test("a directory fallback keeps the summary workspace when Antigravity history becomes unavailable", async t => {
  const dir = await mkdtemp(join(tmpdir(), "ag-meta-"));
  const brain = join(dir, "brain");
  const config = { antigravityBrain: brain, stateDir: dir, antigravityUsageSnapshot: null };
  const source = antigravityTrajectorySource(config);
  const logs = join(brain, "test", ".system_generated", "logs");
  await mkdir(logs, { recursive: true });
  await writeFile(source.transcript("test"), "");
  const db = new DatabaseSync(join(dir, "conversation_summaries.db"));
  db.exec("CREATE TABLE conversation_summaries(conversation_id,title,workspace_uris)");
  db.prepare("INSERT INTO conversation_summaries VALUES(?,?,?)").run("test", "Fixture", pathToFileURL(dir).href);
  db.close();
  const adapter = antigravityAdapter(config, null, null, null, { ...source, async resolveTranscript() { throw Error("missing"); } });
  try {
    assert.equal((await adapter.list(5))[0].workspace, dir);
  } finally { await adapter.close(); await rm(dir, { recursive: true, force: true }); }
});

test("concurrent edits of one session commit in submission order and the snapshot stays immutable", async t => {
  const dir = await mkdtemp(join(tmpdir(), "override-"));
  const key = "codex:Case";
  const store = sessionProjectOverrides(join(dir, "fixture.db"), { "CODEX:Case": { id: "seed", name: "Seed" } });
  const context = createProjectContext({}, store);
  t.after(async () => { context.close(); await rm(dir, { recursive: true, force: true }); });
  const previous = await context.snapshot();
  const gate = Promise.withResolvers();
  const clear = context.update(key, { operationId: "first", action: "clear" }, async () => { await gate.promise; return { id: key }; });
  const auto = context.update(key, { operationId: "second", action: "auto" }, async () => ({ id: key }));
  gate.resolve();
  assert.deepEqual((await Promise.all([clear, auto])).map(r => r.projectSource), ["manual", "unassigned"]);
  assert.equal(context.metadata(previous)({ id: key }).fields.projectId, "seed");
  const current = context.metadata(await context.snapshot())({ id: key }).fields;
  assert.equal(current.projectSource, "unassigned");
  assert.notEqual(current.projectRevision, previous.projectRevision);
});

test("v1 project facts choose unique projects independently of task identity and fall back on old APM", async t => {
  const context = createProjectContext({});
  t.after(() => context.close());
  const projects = [{ id: "a" }, { id: "b" }];
  const state = { ...await context.snapshot(), projects, manual: new Map(),
    tasks: [{ id: "one", projectId: "a", generation: 3 }, { id: "two", projectId: "a" }, { id: "three", projectId: "b" }],
    bindings: ["one", "two"].map(taskId => ({ sessionId: "codex:Case", taskId })) };
  const fields = (s, id = "codex:Case") => context.metadata(s)({ id }).fields;
  assert.equal(fields(state).projectSource, "apm_mission");
  assert.equal(fields(state).projectId, "a");
  assert.equal(fields(state).apm, undefined);
  state.bindings.push({ sessionId: "codex:Case", taskId: "three" });
  assert.equal(fields(state).projectReason, "binding_conflict");
  state.sessionProjectBindings = [{ sessionId: "codex:Case", projectId: "b", active: true },
    { sessionId: "codex:Case", projectId: "a", active: false }];
  assert.equal(fields(state).projectId, "b");
  state.sessionProjectBindings[1].active = true;
  assert.equal(fields(state).projectReason, "binding_conflict");
  state.manual.set("codex:Case", { id: "a", name: "A" });
  assert.equal(fields(state).projectSource, "manual");
  state.manual.clear();
  state.sessionProjectBindings = [];
  for (const key of ["codex:Case", "antigravity:meta", "demo-agent:sample"]) {
    assert.equal(fields(state, key).projectId, null);
    assert.equal(fields(state, key).projectSource, "unassigned");
  }
});
