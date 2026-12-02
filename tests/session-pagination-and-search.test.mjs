import assert from "node:assert/strict";
import { once } from "node:events";
import { mkdir, mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { createHttpGateway } from "../gateway/http/server.mjs";
import { mobileRoutes } from "../gateway/bff/routes.mjs";
import {
  gatewayPermitted,
  isWorkbenchPath,
  matchSessionPath,
  permitted,
} from "../gateway/contracts/mobile-routes.mjs";

const APP_KEY = "p1qp-isolated-test-app-key-1234567890";

function buildSyntheticSessions(count, { platform = "codex", startIndex = 1, baseTimeMs = Date.parse("2026-12-01T12:00:00.000Z") } = {}) {
  return Array.from({ length: count }, (_, idx) => {
    const num = startIndex + idx;
    const padded = String(num).padStart(3, "0");
    return {
      id: `${platform}:sess-${padded}`,
      agent: platform,
      nativeId: `sess-${padded}`,
      title: `Session Title #${num}`,
      platformTitle: `Session Title #${num}`,
      preview: `Latest preview text for item-${padded}`,
      workspace: `/workspace/repo-alpha-${padded}`,
      status: "idle",
      writable: true,
      updatedAt: new Date(baseTimeMs - idx * 60_000).toISOString(),
      unreadHint: false,
    };
  });
}

function buildSyntheticMessages(count, { baseTimeMs = Date.parse("2026-12-01T00:00:00.000Z"), customize } = {}) {
  // Ordered oldest -> newest (index 0 is oldest, index count - 1 is newest).
  return Array.from({ length: count }, (_, i) => {
    const num = i + 1;
    const base = {
      id: `msg-${String(num).padStart(4, "0")}`,
      role: num % 2 === 1 ? "user" : "assistant",
      text: `Routine conversation message number ${num}.`,
      createdAt: new Date(baseTimeMs + num * 10_000).toISOString(),
      status: "final",
    };
    return customize ? customize(base, num) : base;
  });
}

function makePaginatedAdapter({ id, sessions, messagesByNativeId, onWrite }) {
  const sessionMap = new Map(sessions.map((row) => [row.nativeId, row]));
  return {
    id,
    label: id,
    capabilities: { canCreate: false, canArchive: false, emergencyStop: false },
    session: {
      async health() {
        return { ready: true, detail: "synthetic ready" };
      },
      async list(limit) {
        return sessions.slice(0, limit);
      },
      async describe(nativeId) {
        const row = sessionMap.get(nativeId);
        if (!row) {
          const err = new Error("missing");
          err.status = 404;
          err.code = "SESSION_NOT_FOUND";
          throw err;
        }
        return row;
      },
      async page(nativeId, before, limit) {
        const row = sessionMap.get(nativeId);
        if (!row) {
          const err = new Error("missing");
          err.status = 404;
          err.code = "SESSION_NOT_FOUND";
          throw err;
        }
        const all = messagesByNativeId.get(nativeId) ?? [];
        const end = before == null ? all.length : Number(String(before).replace(/^cursor:/, ""));
        const safeEnd = Number.isFinite(end) ? Math.max(0, Math.min(all.length, end)) : all.length;
        const start = Math.max(0, safeEnd - limit);
        const slice = all.slice(start, safeEnd);
        return {
          session: row,
          messages: slice,
          nextBefore: start > 0 ? `cursor:${start}` : null,
          latestEventId: `cursor:${all.length}`,
        };
      },
      async send() {
        onWrite?.("send");
        throw new Error("read-only test");
      },
    },
    async close() {},
  };
}

async function startSyntheticGateway(t, { codexSessions = [], agySessions = [], messagesByNativeId = new Map(), hiddenIds = [], projectBindings = new Map() } = {}) {
  const dir = await mkdtemp(join(tmpdir(), "pocket-p1qp-gw-"));
  t.after(() => rm(dir, { recursive: true, force: true }).catch(() => {}));
  const stateDir = join(dir, "state");
  await mkdir(stateDir, { recursive: true });

  let writeCalls = 0;
  const onWrite = () => { writeCalls += 1; };
  const platforms = new Map([
    ["codex", makePaginatedAdapter({ id: "codex", sessions: codexSessions, messagesByNativeId, onWrite })],
    ["antigravity", makePaginatedAdapter({ id: "antigravity", sessions: agySessions, messagesByNativeId, onWrite })],
  ]);

  const assemble = (_config, { hidden }) => {
    for (const key of hiddenIds) hidden.archive(key);
    return {
      get: (id) => platforms.get(id),
      declaration: (id) => platforms.get(id),
      values: () => platforms.values(),
      catalog: () => [...platforms.values()],
      label: (id) => id,
      localRoutes: () => [],
      accounts: () => [],
      parse: (key) => {
        const split = key.indexOf(":");
        if (split < 1) return undefined;
        const platform = platforms.get(key.slice(0, split));
        if (!platform) return undefined;
        return { platform, id: key.slice(split + 1) };
      },
      close: async () => {},
    };
  };

  const projects = [
    { id: "proj-phoenix", name: "Phoenix Rocketry", color: "#31675C" },
    { id: "proj-default", name: "Default Workspace", color: "#58677A" },
  ];
  const createProjectContext = () => ({
    snapshot: async () => ({
      available: true,
      stale: false,
      projectRevision: "rev-p1qp",
      projects,
      tasks: [],
      bindings: [],
      sessionProjectBindings: [],
      manual: new Map(),
    }),
    metadata: () => (session) => {
      const proj = projectBindings.get(session.id);
      if (proj) {
        return { fields: { projectId: proj.id, project: proj, projectName: proj.name } };
      }
      return { fields: { projectId: null } };
    },
    workspaces: async () => [],
    close: () => {},
  });

  const config = {
    host: "127.0.0.1",
    port: 0,
    appKey: APP_KEY,
    stateDir,
    attachmentsDirectory: join(dir, "attachments"),
    defaultWorkspaces: [],
    customAliases: {},
  };

  const gw = await createHttpGateway(config, {
    assemble,
    createProjectContext,
    createExtensions: (context) => [mobileRoutes(config, context)],
  });
  gw.server.listen(0, "127.0.0.1");
  await once(gw.server, "listening");
  t.after(async () => {
    gw.server.closeAllConnections();
    await gw.close();
  });

  const base = `http://127.0.0.1:${gw.server.address().port}`;
  async function getJson(path, { headers = {}, auth = true } = {}) {
    const response = await fetch(base + path, {
      headers: { ...(auth ? { "x-pocket-app-key": APP_KEY } : {}), ...headers },
    });
    const json = await response.json();
    return { status: response.status, json };
  }

  return { base, getJson, getWriteCalls: () => writeCalls };
}

test("GET /api/agents/sessions supports pagination past 60, limit up to 300, server-side q search, hidden/agent filtering, and validation", async (t) => {
  const codexSessions = buildSyntheticSessions(70, { platform: "codex", startIndex: 1 });
  const agySessions = buildSyntheticSessions(15, {
    platform: "antigravity",
    startIndex: 71,
    baseTimeMs: Date.parse("2026-12-01T12:00:00.000Z") - 70 * 60_000,
  });
  // Add a hidden session that would otherwise match q="Needle78"
  const hiddenSession = {
    id: "antigravity:sess-hidden",
    agent: "antigravity",
    nativeId: "sess-hidden",
    title: "Hidden Needle78 Secret",
    platformTitle: "Hidden Needle78 Secret",
    preview: "Should never appear",
    workspace: "/workspace/hidden-78",
    status: "idle",
    writable: true,
    updatedAt: "2026-12-01T13:00:00.000Z",
    unreadHint: false,
  };
  // Customize session #78 (index 7 in agySessions -> 78th overall, beyond first 60!)
  agySessions[7].title = "Deep Archive Needle78 Refactor";
  agySessions[7].platformTitle = "Deep Archive Needle78 Refactor";
  agySessions[7].workspace = "/workspace/quantum-orbit-78";
  agySessions[7].preview = "Summary mentions nebula-beacon-78 payload";

  const projectBindings = new Map([
    ["antigravity:sess-078", { id: "proj-phoenix", name: "Phoenix Rocketry", color: "#31675C" }],
  ]);

  const { getJson } = await startSyntheticGateway(t, {
    codexSessions,
    agySessions: [...agySessions, hiddenSession],
    hiddenIds: ["antigravity:sess-hidden"],
    projectBindings,
  });

  // 1. Default limit=60, offset=0 -> 60 sessions, total=85, hasMore=true
  const page1 = await getJson("/api/agents/sessions");
  assert.equal(page1.status, 200);
  assert.equal(page1.json.ok, true);
  assert.equal(page1.json.sessions.length, 60);
  assert.equal(page1.json.total, 85);
  assert.equal(page1.json.offset, 0);
  assert.equal(page1.json.limit, 60);
  assert.equal(page1.json.hasMore, true);
  assert.equal(page1.json.query, undefined);

  // 2. Page 2 (offset=60, limit=60) -> remaining 25 sessions, total=85, hasMore=false, zero overlap
  const page2 = await getJson("/api/agents/sessions?offset=60&limit=60");
  assert.equal(page2.status, 200);
  assert.equal(page2.json.sessions.length, 25);
  assert.equal(page2.json.total, 85);
  assert.equal(page2.json.offset, 60);
  assert.equal(page2.json.limit, 60);
  assert.equal(page2.json.hasMore, false);
  const ids1 = new Set(page1.json.sessions.map((s) => s.id));
  const ids2 = new Set(page2.json.sessions.map((s) => s.id));
  for (const id of ids2) assert.equal(ids1.has(id), false, `overlap on ${id}`);
  assert.equal(new Set([...ids1, ...ids2]).size, 85);
  assert.equal(ids1.has("antigravity:sess-hidden"), false);
  assert.equal(ids2.has("antigravity:sess-hidden"), false);

  // 3. limit=120 returns all 85 sessions (hasMore=false)
  const allRes = await getJson("/api/agents/sessions?limit=120");
  assert.equal(allRes.status, 200);
  assert.equal(allRes.json.sessions.length, 85);
  assert.equal(allRes.json.total, 85);
  assert.equal(allRes.json.limit, 120);
  assert.equal(allRes.json.hasMore, false);

  // 4. Server-side q matching session #78 (beyond first 60!) by title, cwd, preview, id, and projectName
  for (const [label, q] of [
    ["title", "  needle78 refactor  "],
    ["cwd", "QUANTUM-ORBIT-78"],
    ["preview", "NEBULA-BEACON-78"],
    ["id", "sess-078"],
    ["projectName", "phoenix rocketry"],
  ]) {
    const res = await getJson(`/api/agents/sessions?q=${encodeURIComponent(q)}`);
    assert.equal(res.status, 200, `search by ${label}`);
    assert.equal(res.json.total, 1, `total for ${label}`);
    assert.equal(res.json.hasMore, false, `hasMore for ${label}`);
    assert.equal(res.json.query, q.trim(), `echoed query for ${label}`);
    assert.deepEqual(res.json.sessions.map((s) => s.id), ["antigravity:sess-078"], `match for ${label}`);
  }

  // Respects agent filter alongside q
  const wrongAgent = await getJson("/api/agents/sessions?agent=codex&q=needle78");
  assert.equal(wrongAgent.status, 200);
  assert.equal(wrongAgent.json.total, 0);
  assert.equal(wrongAgent.json.sessions.length, 0);
  assert.equal(wrongAgent.json.hasMore, false);

  // 5. Validation: q > 200 chars -> 400 INVALID_SEARCH_QUERY
  const tooLong = await getJson(`/api/agents/sessions?q=${"a".repeat(201)}`);
  assert.equal(tooLong.status, 400);
  assert.equal(tooLong.json.error, "INVALID_SEARCH_QUERY");

  // Invalid offset -> 400 INVALID_OFFSET
  for (const badOffset of ["-1", "abc", "10001"]) {
    const bad = await getJson(`/api/agents/sessions?offset=${badOffset}`);
    assert.equal(bad.status, 400, `offset=${badOffset}`);
    assert.equal(bad.json.error, "INVALID_OFFSET");
  }
});

test("GET /api/timeline raises max limit to 300 (accepts limit=200) and supports q filtering", async (t) => {
  const codexSessions = buildSyntheticSessions(150, { platform: "codex", startIndex: 1 });
  codexSessions[130].title = "Timeline Deep Marker 131";
  codexSessions[130].platformTitle = "Timeline Deep Marker 131";
  codexSessions[130].workspace = "/workspace/timeline-target-131";

  const { getJson } = await startSyntheticGateway(t, { codexSessions });

  const wide = await getJson("/api/timeline?limit=200");
  assert.equal(wide.status, 200);
  assert.equal(wide.json.ok, true);
  const totalEntries = wide.json.projects.reduce((sum, group) => sum + group.entries.length, 0);
  assert.equal(totalEntries, 150, "GET /api/timeline?limit=200 must return all 150 entries past the old 100 cap");

  const filtered = await getJson("/api/timeline?limit=60&q=timeline-target-131");
  assert.equal(filtered.status, 200);
  const filteredEntries = filtered.json.projects.flatMap((group) => group.entries);
  assert.equal(filteredEntries.length, 1);
  assert.equal(filteredEntries[0].sessionId, "codex:sess-131");

  const tooLong = await getJson(`/api/timeline?q=${"z".repeat(201)}`);
  assert.equal(tooLong.status, 400);
  assert.equal(tooLong.json.error, "INVALID_SEARCH_QUERY");
});

test("GET /api/agents/sessions/:id/messages/search walks multi-page history, sanitizes, builds crisp snippets, and enforces auth & bounds", async (t) => {
  const codexSessions = buildSyntheticSessions(2, { platform: "codex", startIndex: 1 });
  const longPadding = "alpha beta gamma delta ".repeat(16); // > 350 chars
  const history120 = buildSyntheticMessages(120, {
    customize(msg, num) {
      if (num === 12) {
        return {
          ...msg,
          role: "user",
          text: `${longPadding}\n\nFound   the   OLDEST\nQuasarToken   in   page   three!\n\n${longPadding}`,
        };
      }
      if (num === 45) {
        return {
          ...msg,
          role: "user",
          text: "<USER_REQUEST>\nNormal message without secrets\n</USER_REQUEST>\n<ADDITIONAL_METADATA>QuasarToken hidden-meta-secret</ADDITIONAL_METADATA>",
        };
      }
      if (num === 55) {
        return {
          ...msg,
          role: "assistant",
          text: "Do not leak C:\\Users\\Developer\\secrets\\QuasarSecretDir\\report.txt here.",
        };
      }
      if (num === 65) {
        return {
          ...msg,
          role: "assistant",
          text: "Middle page reference to quasartoken with mixed casing.",
        };
      }
      if (num === 100) {
        return {
          ...msg,
          role: "user",
          text: "Uploaded a file for review.",
          attachments: [{ id: "att-1", name: "quasartoken-spec.pdf" }],
        };
      }
      if (num === 118) {
        return {
          ...msg,
          role: "assistant",
          text: "Recent reply confirming QUASARTOKEN works on page one.",
        };
      }
      return msg;
    },
  });

  // Massive session with 1,200 messages (> 20 pages of 50) to verify page-cap truncation.
  const history1200 = buildSyntheticMessages(1200, {
    customize(msg, num) {
      if (num === 1190) return { ...msg, text: "Recent HyperCapMatch on page 1" };
      if (num === 50) return { ...msg, text: "Very old HyperCapMatch beyond 20-page scan cap" };
      return msg;
    },
  });

  const messagesByNativeId = new Map([
    ["sess-001", history120],
    ["sess-002", history1200],
  ]);

  const { getJson, getWriteCalls } = await startSyntheticGateway(t, { codexSessions, messagesByNativeId });
  const encodedId = encodeURIComponent("codex:sess-001");

  // 1. Auth enforcement
  const unauth = await getJson(`/api/agents/sessions/${encodedId}/messages/search?q=quasartoken`, { auth: false });
  assert.equal(unauth.status, 401);
  assert.equal(unauth.json.error, "AUTH_REQUIRED");

  // 2. Empty / missing / too-long q -> 400 INVALID_SEARCH_QUERY
  for (const query of ["", "?q=", "?q=%20%20%20", `?q=${"x".repeat(201)}`]) {
    const res = await getJson(`/api/agents/sessions/${encodedId}/messages/search${query}`);
    assert.equal(res.status, 400, `query=${query}`);
    assert.equal(res.json.error, "INVALID_SEARCH_QUERY");
  }

  // 3. Multi-page search finds recent (#118), attachment (#100), middle (#65), and old (#12) newest-first,
  //    while excluding sanitized <ADDITIONAL_METADATA> (#45)!
  const q = "QuasarToken";
  const found = await getJson(`/api/agents/sessions/${encodedId}/messages/search?q=${encodeURIComponent(q)}`);
  assert.equal(found.status, 200);
  assert.equal(found.json.ok, true);
  assert.equal(found.json.sessionId, "codex:sess-001");
  assert.equal(found.json.query, q);
  assert.equal(found.json.totalMatched, 4);
  assert.equal(found.json.truncated, false);
  assert.deepEqual(
    found.json.matches.map((m) => m.messageId),
    ["msg-0118", "msg-0100", "msg-0065", "msg-0012"],
  );
  assert.deepEqual(
    found.json.matches.map((m) => m.role),
    ["assistant", "user", "assistant", "user"],
  );

  for (const match of found.json.matches) {
    assert.equal(typeof match.createdAt, "string");
    assert.ok(match.snippet.length > 0 && match.snippet.length <= 220, `snippet length <= 220: ${match.snippet.length}`);
    assert.equal(/\r|\n|\s{2,}/.test(match.snippet), false, "snippet must collapse newlines and excess whitespace");
    assert.equal(
      match.snippet.slice(match.matchStart, match.matchStart + match.matchLength).toLowerCase(),
      q.toLowerCase(),
      `exact highlight slice for ${match.messageId}`,
    );
  }
  // Long message #12 must be clipped with ellipsis on both ends.
  const oldestMatch = found.json.matches[3];
  assert.ok(oldestMatch.snippet.startsWith("…") && oldestMatch.snippet.endsWith("…"));

  // 4. Sanitization: neither <ADDITIONAL_METADATA> nor scrubbed local secret dir can be matched or leaked.
  const metaLeak = await getJson(`/api/agents/sessions/${encodedId}/messages/search?q=hidden-meta-secret`);
  assert.equal(metaLeak.status, 200);
  assert.equal(metaLeak.json.totalMatched, 0);
  assert.deepEqual(metaLeak.json.matches, []);

  const pathLeak = await getJson(`/api/agents/sessions/${encodedId}/messages/search?q=QuasarSecretDir`);
  assert.equal(pathLeak.status, 200);
  assert.equal(pathLeak.json.totalMatched, 0);
  assert.deepEqual(pathLeak.json.matches, []);

  // 5. limit cap triggers truncated: true while preserving totalMatched
  const limited = await getJson(`/api/agents/sessions/${encodedId}/messages/search?q=${q}&limit=2`);
  assert.equal(limited.status, 200);
  assert.equal(limited.json.totalMatched, 4);
  assert.equal(limited.json.truncated, true);
  assert.deepEqual(limited.json.matches.map((m) => m.messageId), ["msg-0118", "msg-0100"]);

  // 6. Page cap (20 pages = 1,000 messages) triggers truncated: true without hanging
  const massiveId = encodeURIComponent("codex:sess-002");
  const capped = await getJson(`/api/agents/sessions/${massiveId}/messages/search?q=HyperCapMatch`);
  assert.equal(capped.status, 200);
  assert.equal(capped.json.truncated, true);
  assert.deepEqual(capped.json.matches.map((m) => m.messageId), ["msg-1190"]);

  // 7. Works through edge/relay header gate (`x-pocket-edge`)
  const viaEdge = await getJson(`/api/agents/sessions/${encodedId}/messages/search?q=${q}`, {
    headers: { "x-pocket-edge": "relay" },
  });
  assert.equal(viaEdge.status, 200);
  assert.equal(viaEdge.json.totalMatched, 4);

  // 8. Strictly read-only: zero write calls
  assert.equal(getWriteCalls(), 0);
});

test("mobile-routes.mjs accepts GET /api/agents/sessions/:id/messages/search and rejects mutations", () => {
  const targets = [
    "/api/agents/sessions/codex%3Asess-001/messages/search?q=hello&limit=20",
    "/api/agents/sessions/antigravity%3Asess-001/messages/search?q=%E4%B8%AD%E6%96%87",
    "/api/agents/sessions/codex%3Amain/messages/search?q=test",
    "/api/agents/sessions/aistudio%3Afixture.v1/messages/search?q=test",
  ];
  for (const target of targets) {
    const path = target.split("?", 1)[0];
    const parsed = matchSessionPath(path);
    assert.equal(parsed?.action, "messages/search", target);
    assert.equal(permitted("GET", target), true, `permitted GET ${target}`);
    assert.equal(gatewayPermitted("GET", target), true, `gatewayPermitted GET ${target}`);
    assert.equal(permitted("POST", path), false, `POST must be rejected for ${path}`);
    assert.equal(permitted("PATCH", path), false, `PATCH must be rejected for ${path}`);
  }
  // Session directory pagination/search and timeline limit/search are permitted too.
  assert.equal(permitted("GET", "/api/agents/sessions?offset=60&limit=60&q=needle"), true);
  assert.equal(permitted("GET", "/api/timeline?limit=200&q=needle"), true);
  // Workbench path helper remains strictly scoped to /api/workbench/.
  assert.equal(isWorkbenchPath("/api/workbench/directory"), true);
  assert.equal(isWorkbenchPath("/api/agents/sessions/codex%3Asess-001/messages/search"), false);
});
