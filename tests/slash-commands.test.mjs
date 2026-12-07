import { tmpdir } from "node:os";
import assert from "node:assert/strict";
import { randomBytes } from "node:crypto";
import { once } from "node:events";
import { createServer } from "node:http";
import { test } from "node:test";
import { slashCatalogs } from "../gateway/application/slash-commands.mjs";
import { sessionMutations } from "../gateway/storage/session-mutations.mjs";
import { mkdir, mkdtemp, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { codexDesktop } from "../gateway/adapters/codex/desktop.mjs";
import { codexFileCommands } from "../gateway/adapters/codex/slash-commands.mjs";

test("Codex merges native and installed skills, honors disabled files and expands prompt arguments", async () => {
  const base = process.env.AGENT_POCKET_EVIDENCE ?? join(tmpdir(), "agent-pocket-evidence");
  await mkdir(base, { recursive: true });
  const home = await mkdtemp(join(base, "slash-files-"));
  const skill = name => join(home, "skills", name, "SKILL.md");
  for (const name of ["enabled", "extra", "disabled"]) {
    await mkdir(join(home, "skills", name), { recursive: true });
    await writeFile(skill(name), "---\nname: " + name + "\ndescription: >\n  Skill description\n---\nprivate");
  }
  await writeFile(join(home, "config.toml"), "[[skills.config]]\npath = " + JSON.stringify(skill("disabled")) + "\nenabled = false\n");
  await mkdir(join(home, "prompts"));
  await writeFile(join(home, "prompts", "notes.md"), "---\ndescription: Notes\n---\n$1 | $TITLE | $ARGUMENTS | $$");
  const send = input => input;
  const fromDisk = await codexFileCommands(home, "old", send);
  assert.deepEqual(fromDisk.map(c => c.name), ["enabled", "extra", "prompts:notes"]);
  assert.equal(fromDisk[0].description, "Skill description");
  const rows = await codexFileCommands(home, "new", send, [{ name: "enabled", path: skill("enabled"), description: "native" }]);
  assert.deepEqual(rows.map(c => c.name), fromDisk.map(c => c.name));
  assert.equal(rows[0].description, "native");
  assert.deepEqual(rows[0].execute("task"), [{ type: "skill", name: "enabled", path: skill("enabled") },
    { type: "text", text: "task", text_elements: [] }]);
  assert.equal(rows[2].execute('one TITLE="two words"')[0].text, 'one | two words | one TITLE="two words" | $');
  assert.throws(() => rows[2].execute("one"), { code: "INVALID_COMMAND_ARGS" });
});

test("catalog paging, stale discovery, and invalidation stay within the original scope", async () => {
  const definitions = Array.from({ length: 160 }, (_, i) => ({
    id: "skill." + i, name: "sample-" + i, description: "说".repeat(420), executionKind: "rpc_action",
    definition: { version: 1 }, execute: async () => ({ receiptState: "accepted" }),
  }));
  let scans = 0, offline = false;
  const platform = { session: { async discoverSlashCommands(id) {
    scans++;
    if (offline) throw new Error("offline");
    return id === "first" ? definitions : [];
  } } };
  const catalogs = slashCatalogs({ parse: key => ({ platform, id: key.split(":")[1] }) });
  const session = { id: "fixture:first", workspace: "project", writable: true, modelSettings: true };
  const other = { ...session, id: "fixture:second" };
  const [first, same] = await Promise.all([catalogs.read(session), catalogs.read(session)]);
  assert.equal(scans, 1);
  assert.deepEqual(first, same);
  assert.ok(first.nextCursor);
  const second = await catalogs.read(session, first.nextCursor);
  assert.equal(second.catalogRevision, first.catalogRevision);
  assert.equal(new Set([...first.slashCommands, ...second.slashCommands].map(c => c.id)).size, 162);
  const independent = await catalogs.read(other);
  assert.notEqual(independent.scopeId, first.scopeId);
  await assert.rejects(catalogs.read(other, first.nextCursor), { code: "CATALOG_STALE" });
  definitions[0].definition = { version: 2 };
  await assert.rejects(catalogs.read(session, first.nextCursor), { code: "CATALOG_STALE" });
  const updated = await catalogs.read(session);
  assert.notEqual(updated.catalogRevision, first.catalogRevision);
  assert.deepEqual(catalogs.hint(other).slashCatalogRevision, independent.catalogRevision);
  const stable = first.slashCommands.find(e => e.id === "skill.1");
  const input = { commandId: stable.id, operationId: "slash-test", expectedCatalogRevision: first.catalogRevision,
    expectedEntryRevision: stable.entryRevision };
  assert.equal((await catalogs.execute(session, input, {})).receiptState, "accepted");
  const old = first.slashCommands.find(e => e.id === "skill.0");
  await assert.rejects(catalogs.execute(session, { ...input, commandId: old.id, expectedEntryRevision: old.entryRevision }, {}),
    { code: "CATALOG_STALE", catalogRevision: updated.catalogRevision });
  offline = true;
  assert.deepEqual(await catalogs.read(session), updated);
  assert.equal(catalogs.hint(session).slashCatalog.availability, "stale");
  await assert.rejects(catalogs.execute(session, input, {}), { code: "CATALOG_UNAVAILABLE" });
});

test("slash receipts retain the original operation across ordinary lifecycle cleanup", async t => {
  const store = sessionMutations(":memory:");
  t.after(store.close);
  const scope = "fixture:first:slash-commands/execute";
  const input = { operationId: "command-retention", commandId: "session.compact" };
  const receipt = { ...input, receiptState: "accepted" };
  await store.run(scope, input, () => receipt);
  const later = Date.now() + 172800000;
  t.mock.method(Date, "now", () => later);
  const again = await store.run(scope, input, () => assert.fail("duplicate dispatch"));
  assert.deepEqual(again, { ...receipt, replayed: true });
  assert.equal(store.receipt(input.operationId).receiptState, "accepted");
});

test("Codex discoverSlashCommands tolerates unowned threads, Windows cwd casing, and partial skills/list errors", async t => {
  const base = process.env.AGENT_POCKET_EVIDENCE ?? join(tmpdir(), "agent-pocket-evidence");
  await mkdir(base, { recursive: true });
  const root = await mkdtemp(join(base, "codex-slash-resilience-"));
  const home = join(root, "home");
  const diskSkill = join(home, "skills", "disk-skill", "SKILL.md");
  await mkdir(join(home, "skills", "disk-skill"), { recursive: true });
  await writeFile(diskSkill, "---\nname: disk-skill\ndescription: Disk fallback skill\n---\nbody");
  const nativeSkill = join(root, "native-skill", "SKILL.md");
  const token = randomBytes(32).toString("hex");
  const tokenFile = join(root, "bridge.auth");
  const controlFile = join(root, "bridge-ready.json");
  await writeFile(tokenFile, token);

  const ownedId = "11111111-1111-4111-8111-111111111111";
  const unownedId = "22222222-2222-4222-8222-222222222222";
  let skillsMode = "partial_error";
  let goalCommandVersion;

  const server = createServer(async (req, res) => {
    if (req.headers["x-pocket-probe"] !== token) return res.writeHead(401).end();
    if (req.url === "/status") {
      return res.end(JSON.stringify({
        initialized: true, canCompact: true, canListSkills: true, canResumeThread: true, goalCommandVersion,
      }));
    }
    const parts = [];
    for await (const chunk of req) parts.push(chunk);
    const { method, params } = JSON.parse(Buffer.concat(parts));
    if (method === "thread/read") {
      if (params.threadId === unownedId) return res.writeHead(403).end();
      return res.end(JSON.stringify({
        result: {
          thread: {
            id: ownedId,
            cwd: "D:/Workspace/Agent-Pocket/",
            status: { type: "idle" },
          },
        },
      }));
    }
    if (method === "skills/list") {
      if (skillsMode === "fail") return res.writeHead(500).end();
      return res.end(JSON.stringify({
        result: {
          data: [{
            cwd: process.platform === "win32" ? "d:\\workspace\\agent-pocket" : "D:/Workspace/Agent-Pocket",
            skills: [{ name: "native-skill", path: nativeSkill, description: "From native list" }],
            errors: [{ path: "broken/SKILL.md", message: "bad frontmatter" }],
          }],
        },
      }));
    }
    res.writeHead(422).end();
  }).listen(0, "127.0.0.1");
  await once(server, "listening");
  t.after(() => { server.closeAllConnections(); server.close(); });
  await writeFile(controlFile, JSON.stringify({ port: server.address().port, pid: process.pid, nativePid: process.pid }));

  const desktop = codexDesktop(
    { codexHome: home, codexNativeDesktop: { controlFile, tokenFile, sessions: [] } },
    async id => ({ id, archived: false })
  );
  t.after(() => desktop.close());

  // 1. Owned thread with differing cwd case/slashes and non-fatal skills/list error keeps compact, desktop menu, native & disk skills.
  const partial = await desktop.discoverSlashCommands(ownedId);
  assert.deepEqual(
    partial.map(c => c.name).sort(),
    ["compact", "disk-skill", "goal", "mcp", "native-skill", "pet", "status"]
  );
  assert.equal(partial.find(c => c.name === "compact")?.executionKind, "rpc_action");

  const oldGoal = partial.find(row => row.id === "session.goal");
  assert.equal(oldGoal.executionKind, "discovery_only");
  assert.equal(oldGoal.execute, undefined);

  // 2. skills/list RPC failure degrades to disk skills while preserving compact & desktop menu commands.
  skillsMode = "fail";
  goalCommandVersion = 1;
  const failedSkills = await desktop.discoverSlashCommands(ownedId);
  assert.deepEqual(
    failedSkills.map(c => c.name).sort(),
    ["compact", "disk-skill", "goal", "mcp", "pet", "status"]
  );

  assert.equal(failedSkills.find(row => row.id === "session.goal").executionKind, "discovery_only");

  // 3. Unowned thread falls back cleanly to disk skills (discovery_only) instead of throwing 422.
  const unowned = await desktop.discoverSlashCommands(unownedId);
  assert.deepEqual(unowned.map(c => c.name), ["compact", "goal", "disk-skill"]);
  assert.ok(unowned.every(row => row.executionKind === "discovery_only"));
});
