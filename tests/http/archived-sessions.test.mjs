import { strict as assert } from "node:assert";
import { once } from "node:events";
import { mkdir, mkdtemp, rm, stat, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { test } from "node:test";
import { createGateway } from "../../gateway/create-gateway.mjs";
import { createCoordination } from "../../gateway/application/coordination.mjs";
import { hiddenSessions } from "../../gateway/storage/hidden-sessions.mjs";
import { gatewayPermitted } from "../../gateway/contracts/mobile-routes.mjs";

const APP_KEY = "archived-sessions-test-key-1234";

async function setupArchivedFixture(t) {
  const root = await mkdtemp(join(tmpdir(), "pocket-archived-"));
  const workDir = join(root, "workspace");
  const codexHome = join(root, "codex");
  const brain = join(root, "brain");
  const stateDir = join(root, "state");
  await Promise.all([
    mkdir(workDir, { recursive: true }),
    mkdir(join(codexHome, "sessions"), { recursive: true }),
    mkdir(join(codexHome, "archived_sessions"), { recursive: true }),
    mkdir(stateDir, { recursive: true }),
  ]);

  const codexA = "codex-alpha-001";
  const codexB = "codex-beta-002";
  const codexLogA = join(codexHome, "sessions", `${codexA}.jsonl`);
  const codexLogB = join(codexHome, "sessions", `${codexB}.jsonl`);
  const codexRollout = (msgId, text) => [
    JSON.stringify({
      type: "response_item",
      timestamp: "2026-12-01T10:00:00.000Z",
      payload: { type: "message", role: "user", id: `${msgId}-u`, status: "completed", content: [{ type: "input_text", text }] },
    }),
    JSON.stringify({
      type: "response_item",
      timestamp: "2026-12-01T10:00:05.000Z",
      payload: { type: "message", role: "assistant", id: `${msgId}-a`, status: "completed", content: [{ type: "output_text", text: `Reply for ${text}` }] },
    }),
  ].join("\n") + "\n";

  await writeFile(codexLogA, codexRollout("m1", "Alpha release checklist"), "utf8");
  await writeFile(codexLogB, codexRollout("m2", "Beta keep active"), "utf8");

  const db = new DatabaseSync(join(codexHome, "state_5.sqlite"));
  db.exec("CREATE TABLE threads(id TEXT PRIMARY KEY,title TEXT,rollout_path TEXT,updated_at INTEGER,updated_at_ms INTEGER,preview TEXT,archived INTEGER,cwd TEXT)");
  const insertThread = db.prepare("INSERT INTO threads VALUES(?,?,?,?,?,?,?,?)");
  insertThread.run(codexA, "Alpha Release Checklist", codexLogA, 1796120000, 1796120000000, "Alpha preview", 0, workDir);
  insertThread.run(codexB, "Beta Active Thread", codexLogB, 1796120100, 1796120100000, "Beta preview", 0, workDir);
  db.close();

  const agA = "ag-gamma-001";
  const agB = "ag-delta-002";
  async function writeAg(id, content, title) {
    const dir = join(brain, id, ".system_generated", "logs");
    await mkdir(dir, { recursive: true });
    await writeFile(
      join(dir, "transcript.jsonl"),
      [
        JSON.stringify({
          source: "USER_EXPLICIT",
          type: "USER_INPUT",
          status: "DONE",
          step_index: 1,
          created_at: "2026-12-01T11:00:00.000Z",
          content,
        }),
        JSON.stringify({
          source: "MODEL",
          type: "PLANNER_RESPONSE",
          status: "DONE",
          step_index: 2,
          created_at: "2026-12-01T11:00:08.000Z",
          content: `Summary for ${title}`,
        }),
      ].join("\n") + "\n",
      "utf8",
    );
  }
  await writeAg(agA, "Gamma Recovery Task", "Gamma");
  await writeAg(agB, "Delta Still Active", "Delta");

  const codexQueue = join(root, "codex-queue.jsonl");
  const agyLog = join(root, "agy-calls.jsonl");
  const configFile = join(root, "gateway.json");
  await writeFile(
    configFile,
    JSON.stringify({
      appKey: APP_KEY,
      antigravityAgentApi: { executable: process.execPath, sessions: [agA, agB] },
    }),
    "utf8",
  );

  const baseConfig = {
    configFile,
    appKey: APP_KEY,
    runtimeToken: "archived-runtime-token-1234",
    stateDir,
    codexHome,
    codexManagedInstance: true,
    codexExe: process.execPath,
    codexCliArgs: [join(import.meta.dirname, "../fixtures/fake-codex.mjs"), codexQueue],
    antigravityBrain: brain,
    antigravityUsageSnapshot: null,
    antigravityAgentApi: {
      executable: process.execPath,
      cliArgs: [join(import.meta.dirname, "../fixtures/fake-agy.mjs"), brain, agyLog],
      sessions: new Set([agA, agB]),
    },
  };

  let gw;
  async function start() {
    gw = await createGateway(baseConfig);
    gw.server.listen(0, "127.0.0.1");
    await once(gw.server, "listening");
  }
  async function close() {
    if (gw) {
      await gw.close();
      gw = undefined;
    }
  }
  await start();
  t.after(async () => {
    await close();
    await rm(root, { recursive: true, force: true });
  });

  const api = (path, init = {}) =>
    fetch(`http://127.0.0.1:${gw.server.address().port}${path}`, {
      ...init,
      headers: {
        "x-pocket-app-key": APP_KEY,
        ...(init.body ? { "content-type": "application/json" } : {}),
        ...init.headers,
      },
    });

  return { root, codexHome, brain, codexA, codexB, agA, agB, api, start, close };
}

test("Codex & Antigravity archive -> archived list -> inspect -> search -> unarchive -> normal list + history readable", async (t) => {
  const f = await setupArchivedFixture(t);
  const codexKeyA = `codex:${f.codexA}`;
  const codexKeyB = `codex:${f.codexB}`;
  const agKeyA = `antigravity:${f.agA}`;
  const agKeyB = `antigravity:${f.agB}`;

  // 1. Initially archived list is genuinely empty (HTTP 200, empty sessions)
  const initialArchivedRes = await f.api("/api/agents/sessions?agent=all&archived=only");
  assert.equal(initialArchivedRes.status, 200);
  const initialArchived = await initialArchivedRes.json();
  assert.equal(initialArchived.ok, true);
  assert.ok(initialArchived.gatewayId);
  assert.deepEqual(initialArchived.sessions, []);
  assert.equal(initialArchived.total, 0);
  const gatewayId = initialArchived.gatewayId;

  // Prime active directory cache before archiving to verify cache invalidation.
  const initialActive = await (await f.api("/api/agents/sessions?agent=all")).json();
  assert.ok(initialActive.sessions.some((s) => s.id === codexKeyA));
  assert.ok(initialActive.sessions.some((s) => s.id === agKeyA));

  // 2. Archive Codex A and Antigravity A (leaving B sessions untouched)
  const archCodex = await f.api(`/api/agents/sessions/${encodeURIComponent(codexKeyA)}/archive`, {
    method: "POST",
    body: JSON.stringify({ operationId: "op-arch-codex-001" }),
  });
  assert.equal(archCodex.status, 200);
  const archCodexBody = await archCodex.json();
  assert.equal(archCodexBody.ok, true);
  assert.equal(archCodexBody.archived, true);
  assert.equal(archCodexBody.gatewayId, gatewayId);

  const archAg = await f.api(`/api/agents/sessions/${encodeURIComponent(agKeyA)}/archive`, {
    method: "POST",
    body: JSON.stringify({ operationId: "op-arch-ag-001" }),
  });
  assert.equal(archAg.status, 200);
  const archAgBody = await archAg.json();
  assert.equal(archAgBody.ok, true);
  assert.equal(archAgBody.archived, true);
  assert.equal(archAgBody.gatewayId, gatewayId);
  assert.ok(archAgBody.archivedAt);

  // Active list immediately hides both archived sessions while preserving untouched B sessions
  const activeAfterArchive = await (await f.api("/api/agents/sessions?agent=all")).json();
  const activeIds = activeAfterArchive.sessions.map((s) => s.id);
  assert.ok(!activeIds.includes(codexKeyA));
  assert.ok(!activeIds.includes(agKeyA));
  assert.ok(activeIds.includes(codexKeyB));
  assert.ok(activeIds.includes(agKeyB));

  // Archived list surfaces BOTH Codex A and Antigravity A with truthful archived/read-only/unarchive flags
  const archivedListRes = await f.api("/api/agents/sessions?agent=all&archived=only");
  assert.equal(archivedListRes.status, 200);
  const archivedList = await archivedListRes.json();
  assert.equal(archivedList.gatewayId, gatewayId);
  const archivedCodexRow = archivedList.sessions.find((s) => s.id === codexKeyA);
  const archivedAgRow = archivedList.sessions.find((s) => s.id === agKeyA);
  assert.ok(archivedCodexRow, "Archived Codex session must appear in archived=only listing");
  assert.ok(archivedAgRow, "Archived Antigravity session must appear in archived=only listing");
  assert.equal(archivedList.sessions.length, 2);
  assert.equal(archivedCodexRow.archived, true);
  assert.equal(archivedCodexRow.writable, false);
  assert.ok(archivedCodexRow.capabilities.includes("unarchive"));
  assert.ok(!archivedCodexRow.capabilities.includes("archive"));
  assert.equal(archivedAgRow.archived, true);
  assert.ok(archivedAgRow.archivedAt);
  assert.equal(archivedAgRow.writable, false);
  assert.ok(archivedAgRow.capabilities.includes("unarchive"));
  assert.ok(!archivedAgRow.capabilities.includes("archive"));

  // Verify rollout actually moved to archived_sessions for Codex
  assert.ok((await stat(join(f.codexHome, "archived_sessions", `${f.codexA}.jsonl`))).isFile());

  // 3. Archived sessions are inspectable (full history readable while archived)
  const codexArchivedHistory = await (await f.api(`/api/agents/sessions/${encodeURIComponent(codexKeyA)}/messages?limit=20`)).json();
  assert.equal(codexArchivedHistory.ok, true);
  assert.equal(codexArchivedHistory.session.archived, true);
  assert.equal(codexArchivedHistory.session.writable, false);
  assert.ok(codexArchivedHistory.messages.some((m) => m.text.includes("Alpha release checklist")));

  const agArchivedHistory = await (await f.api(`/api/agents/sessions/${encodeURIComponent(agKeyA)}/messages?limit=20`)).json();
  assert.equal(agArchivedHistory.ok, true);
  assert.equal(agArchivedHistory.session.archived, true);
  assert.equal(agArchivedHistory.session.writable, false);
  assert.ok(agArchivedHistory.messages.some((m) => m.text.includes("Gamma Recovery Task")));

  // 4. Title search in archived sessions (scope=directory) filters accurately
  const searchCodex = await (
    await f.api("/api/agents/sessions?agent=all&archived=only&scope=directory&q=" + encodeURIComponent("Alpha"))
  ).json();
  assert.deepEqual(searchCodex.sessions.map((s) => s.id), [codexKeyA]);

  const searchAg = await (
    await f.api("/api/agents/sessions?agent=all&archived=only&scope=directory&q=" + encodeURIComponent("Gamma"))
  ).json();
  assert.deepEqual(searchAg.sessions.map((s) => s.id), [agKeyA]);

  // 5. Persistence across gateway restart
  await f.close();
  await f.start();
  const afterRestartArchived = await (await f.api("/api/agents/sessions?agent=all&archived=only")).json();
  assert.deepEqual(afterRestartArchived.sessions.map((s) => s.id).sort(), [agKeyA, codexKeyA]);

  // 6. Unarchive Codex A ONLY -> immediately invalidates cache, Codex A returns to active list, Antigravity A stays archived
  const unarchCodexRes = await f.api(`/api/agents/sessions/${encodeURIComponent(codexKeyA)}/unarchive`, {
    method: "POST",
    body: JSON.stringify({ operationId: "op-unarch-codex-001" }),
  });
  assert.equal(unarchCodexRes.status, 200);
  const unarchCodexBody = await unarchCodexRes.json();
  assert.equal(unarchCodexBody.ok, true);
  assert.equal(unarchCodexBody.archived, false);
  assert.equal(unarchCodexBody.gatewayId, gatewayId);

  const archivedAfterCodexRestore = await (await f.api("/api/agents/sessions?agent=all&archived=only")).json();
  assert.deepEqual(archivedAfterCodexRestore.sessions.map((s) => s.id), [agKeyA]);

  const activeAfterCodexRestore = await (await f.api("/api/agents/sessions?agent=all")).json();
  const restoredCodex = activeAfterCodexRestore.sessions.find((s) => s.id === codexKeyA);
  assert.ok(restoredCodex, "Unarchived Codex session must immediately reappear in normal directory");
  assert.equal(restoredCodex.archived, false);
  assert.equal(restoredCodex.writable, true);
  assert.ok(restoredCodex.capabilities.includes("archive"));

  const restoredCodexHistory = await (await f.api(`/api/agents/sessions/${encodeURIComponent(codexKeyA)}/messages?limit=20`)).json();
  assert.equal(restoredCodexHistory.session.archived, false);
  assert.equal(restoredCodexHistory.session.writable, true);
  assert.ok(restoredCodexHistory.messages.some((m) => m.text.includes("Reply for Alpha release checklist")));

  // 7. Unarchive Antigravity A -> immediately returns to active list with full history readable, archived list now empty
  const unarchAgRes = await f.api(`/api/agents/sessions/${encodeURIComponent(agKeyA)}/unarchive`, {
    method: "POST",
    body: JSON.stringify({ operationId: "op-unarch-ag-001" }),
  });
  assert.equal(unarchAgRes.status, 200);
  const unarchAgBody = await unarchAgRes.json();
  assert.equal(unarchAgBody.ok, true);
  assert.equal(unarchAgBody.archived, false);
  assert.equal(unarchAgBody.gatewayId, gatewayId);

  const archivedFinal = await (await f.api("/api/agents/sessions?agent=all&archived=only")).json();
  assert.deepEqual(archivedFinal.sessions, []);

  const activeFinal = await (await f.api("/api/agents/sessions?agent=all")).json();
  const restoredAg = activeFinal.sessions.find((s) => s.id === agKeyA);
  assert.ok(restoredAg, "Unarchived Antigravity session must immediately reappear in normal directory");
  assert.equal(restoredAg.archived, false);
  assert.equal(restoredAg.writable, true);

  const restoredAgHistory = await (await f.api(`/api/agents/sessions/${encodeURIComponent(agKeyA)}/messages?limit=20`)).json();
  assert.equal(restoredAgHistory.session.archived, false);
  assert.equal(restoredAgHistory.session.writable, true);
  assert.ok(restoredAgHistory.messages.some((m) => m.text.includes("Summary for Gamma")));
});

test("Honest capability degradation: invalid archived filter returns 400 and gateway route allowlist matches capabilities", async (t) => {
  const f = await setupArchivedFixture(t);

  // Invalid archived query value is rejected cleanly
  const badFilter = await f.api("/api/agents/sessions?archived=bogus");
  assert.equal(badFilter.status, 400);
  assert.equal((await badFilter.json()).error, "INVALID_ARCHIVED_FILTER");

  // Gateway route allowlist matches honest archive/unarchive capabilities
  assert.equal(gatewayPermitted("GET", "/api/agents/sessions?agent=all&archived=only&limit=60&offset=0&scope=directory&q=test"), true);
  assert.equal(gatewayPermitted("POST", "/api/agents/sessions/codex:abc-123/unarchive"), true);
  assert.equal(gatewayPermitted("POST", "/api/agents/sessions/antigravity:abc-123/unarchive"), true);
});

test("Archived listing cleanly distinguishes empty state from total backend failure", async (t) => {
  const root = await mkdtemp(join(tmpdir(), "pocket-archived-fail-"));
  t.after(() => rm(root, { recursive: true, force: true }));
  const hidden = await hiddenSessions(join(root, "hidden.json"));

  let shouldFailCodex = false;
  let shouldFailAg = false;
  const makePort = (id, failRef) => ({
    id,
    label: id,
    capabilities: { canArchive: true, attachmentMode: "local_path", modelSettingsScope: "session", canSteer: false, canInterrupt: false, supportsModelSwitch: false },
    session: {
      async list(_limit, query) {
        if (failRef()) throw new Error(`${id} store unavailable`);
        return query?.archivedOnly ? [] : [];
      },
      async describe() { throw new Error("unused"); },
      async archive() { return { archived: true }; },
      async unarchive() { return { archived: false }; },
    },
  });
  const ports = new Map([
    ["codex", makePort("codex", () => shouldFailCodex)],
    ["antigravity", makePort("antigravity", () => shouldFailAg)],
  ]);
  const registry = {
    get: (id) => ports.get(id),
    values: () => ports.values(),
    parse: (key) => {
      const [platformId, nativeId] = key.split(":");
      const platform = ports.get(platformId);
      return platform ? { platform, id: nativeId } : undefined;
    },
  };
  const coord = createCoordination({ registry, hidden });

  // Healthy empty -> returns 0 items, no error
  const emptyPage = await coord.listPage("all", 60, { archivedOnly: true });
  assert.deepEqual(emptyPage.sessions, []);
  assert.equal(emptyPage.missingPlatforms, undefined);

  // Partial failure (1 platform down, 1 up) -> surfaces missingPlatforms explicitly
  shouldFailCodex = true;
  coord.invalidateDirectory();
  const partialPage = await coord.listPage("all", 60, { archivedOnly: true });
  assert.deepEqual(partialPage.sessions, []);
  assert.deepEqual(partialPage.missingPlatforms, ["codex"]);

  // Total failure (all archive-capable platforms down) -> throws 503 ARCHIVED_SESSIONS_UNAVAILABLE
  shouldFailAg = true;
  coord.invalidateDirectory();
  await assert.rejects(
    () => coord.listPage("all", 60, { archivedOnly: true }),
    (err) => err?.status === 503 && err?.code === "ARCHIVED_SESSIONS_UNAVAILABLE",
  );
});
