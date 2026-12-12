import assert from "node:assert/strict";
import { once } from "node:events";
import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { test } from "node:test";
import { createGateway } from "../../gateway/create-gateway.mjs";
import { createHttpGateway } from "../../gateway/http/server.mjs";
import { mobileRoutes } from "../../gateway/bff/routes.mjs";
import {
  gatewayPermitted,
  isWorkbenchPath,
  matchSessionPath,
  permitted,
} from "../../gateway/contracts/mobile-routes.mjs";
import { permitted as relayPermitted } from "../../gateway/contracts/mobile-routes.mjs";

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
      workspace: `D:/workspace/repo-alpha-${padded}`,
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

function makePaginatedAdapter({ id, sessions, messagesByNativeId, onWrite, onPage }) {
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
        onPage?.(nativeId, before, limit);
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
  let pageCalls = 0;
  const onWrite = () => { writeCalls += 1; };
  const onPage = () => { pageCalls += 1; };
  const platforms = new Map([
    ["codex", makePaginatedAdapter({ id: "codex", sessions: codexSessions, messagesByNativeId, onWrite, onPage })],
    ["antigravity", makePaginatedAdapter({ id: "antigravity", sessions: agySessions, messagesByNativeId, onWrite, onPage })],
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

  return { base, getJson, getWriteCalls: () => writeCalls, getPageCalls: () => pageCalls };
}

test("multi-PC directory pages reach older titles without opening message bodies", async t=>{
  const codexSessions=buildSyntheticSessions(625);
  const {getJson,getPageCalls}=await startSyntheticGateway(t,{codexSessions,hiddenIds:["codex:sess-001"]});
  const page=async tail=>{
    const {status,json}=await getJson("/api/agents/sessions?agent=codex&limit=40&"+tail);
    assert.equal(status,200);
    return json;
  };
  const deep=await page("offset=280");
  assert.equal(deep.sessions.length,40);
  assert.equal(deep.hasMore,true);
  const search=await page("scope=directory&q=sess-334");
  assert.deepEqual(search.sessions.map(s=>s.id),["codex:sess-334"]);
  const empty=await page("scope=directory&q=sess-625");
  assert.equal(empty.sessions.length,0);
  assert.ok(empty.hasMore && empty.nextOffset>0);
  const late=await page("scope=directory&q=sess-625&offset="+empty.nextOffset);
  assert.deepEqual(late.sessions.map(s=>s.id),["codex:sess-625"]);
  assert.equal(late.hasMore,false);
  const first=await page("scope=directory&q=sess");
  assert.equal(first.sessions.some(s=>s.id==="codex:sess-001"),false);
  const next=await page("scope=directory&q=sess&offset="+first.nextOffset);
  assert.equal(new Set([...first.sessions,...next.sessions].map(s=>s.id)).size,80);
  assert.equal(getPageCalls(),0);
});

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
    workspace: "D:/workspace/hidden-78",
    status: "idle",
    writable: true,
    updatedAt: "2026-12-01T13:00:00.000Z",
    unreadHint: false,
  };
  // Customize session #78 (index 7 in agySessions -> 78th overall, beyond first 60!)
  agySessions[7].title = "Deep Archive Needle78 Refactor";
  agySessions[7].platformTitle = "Deep Archive Needle78 Refactor";
  agySessions[7].workspace = "D:/workspace/quantum-orbit-78";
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
  codexSessions[130].workspace = "D:/workspace/timeline-target-131";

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
          text: "Do not leak C:\\Users\\Admin\\secrets\\QuasarSecretDir\\report.txt here.",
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

  // Long session with 1,200 messages (must NOT truncate prematurely!) + ultra-long 5,200-message session to verify safe pagination cap.
  const history1200 = buildSyntheticMessages(1200, {
    customize(msg, num) {
      if (num === 1190) return { ...msg, text: "Recent HyperCapMatch on page 1" };
      if (num === 50) return { ...msg, text: "Earlier HyperCapMatch buried 1,150 messages deep" };
      return msg;
    },
  });
  const history5200 = buildSyntheticMessages(5200, {
    customize(msg, num) {
      if (num === 5190) return { ...msg, text: "Recent UltraCapMatch near head" };
      if (num === 25) return { ...msg, text: "Ancient UltraCapMatch past 5,000-message fallback cap" };
      return msg;
    },
  });

  const messagesByNativeId = new Map([
    ["sess-001", history120],
    ["sess-002", history1200],
    ["sess-003", history5200],
  ]);
  const extraSessions = buildSyntheticSessions(3, { platform: "codex", startIndex: 1 });

  const { getJson, getWriteCalls } = await startSyntheticGateway(t, { codexSessions: extraSessions, messagesByNativeId });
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

  // 6. Long 1,200-message session finds BOTH recent and deep matches without premature truncation;
  //    ultra-long 5,200-message fallback session (> 50 pages x 100) still caps cleanly with truncated: true.
  const longId = encodeURIComponent("codex:sess-002");
  const deep = await getJson(`/api/agents/sessions/${longId}/messages/search?q=HyperCapMatch`);
  assert.equal(deep.status, 200);
  assert.equal(deep.json.truncated, false);
  assert.equal(deep.json.totalMatched, 2);
  assert.deepEqual(deep.json.matches.map((m) => m.messageId), ["msg-1190", "msg-0050"]);

  const massiveId = encodeURIComponent("codex:sess-003");
  const capped = await getJson(`/api/agents/sessions/${massiveId}/messages/search?q=UltraCapMatch`);
  assert.equal(capped.status, 200);
  assert.equal(capped.json.truncated, true);
  assert.deepEqual(capped.json.matches.map((m) => m.messageId), ["msg-5190"]);

  // 7. Works through edge/relay header gate (`x-pocket-edge`)
  const viaEdge = await getJson(`/api/agents/sessions/${encodedId}/messages/search?q=${q}`, {
    headers: { "x-pocket-edge": "relay" },
  });
  assert.equal(viaEdge.status, 200);
  assert.equal(viaEdge.json.totalMatched, 4);

  // 8. Strictly read-only: zero write calls
  assert.equal(getWriteCalls(), 0);
});

test("mobile-routes.mjs and relay/protocol.mjs accept GET /api/agents/sessions/:id/messages/search and reject mutations", () => {
  const targets = [
    "/api/agents/sessions/codex%3Asess-001/messages/search?q=hello&limit=20",
    "/api/agents/sessions/antigravity%3Asess-001/messages/search?q=%E4%B8%AD%E6%96%87",
  ];
  for (const target of targets) {
    const path = target.split("?", 1)[0];
    const parsed = matchSessionPath(path);
    assert.equal(parsed?.action, "messages/search", target);
    assert.equal(permitted("GET", target), true, `permitted GET ${target}`);
    assert.equal(gatewayPermitted("GET", target), true, `gatewayPermitted GET ${target}`);
    assert.equal(relayPermitted("GET", target), true, `relayPermitted GET ${target}`);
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

test("P-3BG: GET /api/agents/sessions?q= searches older message bodies with searchMatchedIn/searchSnippet while keeping empty-q zero-I/O", async (t) => {
  const codexSessions = buildSyntheticSessions(4, { platform: "codex", startIndex: 1 });
  // Session 1: title match
  codexSessions[0].title = "关于土豆种植计划";
  codexSessions[0].platformTitle = "关于土豆种植计划";
  codexSessions[0].preview = "最新一条普通回复";
  // Session 2: preview / runHeadline match (not in title)
  codexSessions[1].title = "常规巡检会话";
  codexSessions[1].platformTitle = "常规巡检会话";
  codexSessions[1].preview = "刚才提到了土豆泥的做法";
  // Session 3: ONLY matches inside an older message body (NEITHER title NOR latest preview contains "土豆"!)
  codexSessions[2].title = "日常开发会话";
  codexSessions[2].platformTitle = "日常开发会话";
  codexSessions[2].preview = "好的，今天的工作全部结束了。";
  // Session 4: unrelated
  codexSessions[3].title = "无关会话";
  codexSessions[3].platformTitle = "无关会话";
  codexSessions[3].preview = "天气不错";

  const bodyOnlyHistory = buildSyntheticMessages(60, {
    customize(msg, num) {
      if (num === 8) {
        return {
          ...msg,
          role: "user",
          text: "上午开会时顺便讨论了午餐菜单，大家一致决定中午去吃红烧土豆炖牛腩配米饭。",
        };
      }
      if (num === 60) {
        return {
          ...msg,
          role: "assistant",
          text: "好的，今天的工作全部结束了。",
        };
      }
      return msg;
    },
  });

  const messagesByNativeId = new Map([
    ["sess-003", bodyOnlyHistory],
    ["sess-004", buildSyntheticMessages(10)],
  ]);

  const { getJson, getPageCalls } = await startSyntheticGateway(t, { codexSessions, messagesByNativeId });

  // 1. Empty-q GET /api/agents/sessions MUST do zero body reads and omit search fields.
  const normal = await getJson("/api/agents/sessions");
  assert.equal(normal.status, 200);
  assert.equal(normal.json.sessions.length, 4);
  assert.equal(getPageCalls(), 0, "empty-q session list must perform ZERO body scans");
  for (const s of normal.json.sessions) {
    assert.equal(s.searchMatchedIn, undefined);
    assert.equal(s.searchSnippet, undefined);
  }

  // 2. Non-empty q="土豆" matches title, preview, AND body-only session #3!
  const searched = await getJson(`/api/agents/sessions?q=${encodeURIComponent("土豆")}`);
  assert.equal(searched.status, 200);
  assert.equal(searched.json.total, 3);
  assert.deepEqual(
    searched.json.sessions.map((s) => [s.id, s.searchMatchedIn]),
    [
      ["codex:sess-001", "title"],
      ["codex:sess-002", "preview"],
      ["codex:sess-003", "body"],
    ],
  );
  const bodyHit = searched.json.sessions.find((s) => s.id === "codex:sess-003");
  assert.ok(typeof bodyHit.searchSnippet === "string" && bodyHit.searchSnippet.length > 0);
  assert.ok(bodyHit.searchSnippet.length <= 100, `searchSnippet should be compact <= 100 chars, got ${bodyHit.searchSnippet.length}`);
  assert.ok(bodyHit.searchSnippet.includes("土豆"), `searchSnippet must contain keyword: ${bodyHit.searchSnippet}`);
  assert.equal(/\r|\n/.test(bodyHit.searchSnippet), false, "searchSnippet must be single-line");
});

test("P-3BG real JSONL adapters: full-text home search & deep in-chat search scan full Codex rollouts and Antigravity transcripts (+ transcript_full.jsonl) without premature truncation", async (t) => {
  const root = await mkdtemp(join(tmpdir(), "pocket-p3bg-real-"));
  let gateway;
  t.after(async () => {
    try {
      gateway?.server?.closeAllConnections?.();
      gateway?.runtimeServer?.closeAllConnections?.();
      await gateway?.close();
    } finally {
      await rm(root, { recursive: true, force: true }).catch(() => {});
    }
  });

  const workspace = join(root, "repo");
  const codexHome = join(root, "codex-home");
  const agBrain = join(root, "ag-brain");
  const agLogs = join(agBrain, "ag-deep", ".system_generated", "logs");
  const stateDir = join(root, "state");
  await Promise.all([
    mkdir(workspace, { recursive: true }),
    mkdir(join(codexHome, "sessions"), { recursive: true }),
    mkdir(agLogs, { recursive: true }),
    mkdir(stateDir, { recursive: true }),
  ]);

  const when = (sec) => new Date(Date.UTC(2026, 11, 10, 1, 0, sec)).toISOString();

  // 1. Real Codex rollout with 1,400 messages; "土豆" is buried at message #12 (1,388 messages deep!) while title & latest preview are unrelated.
  const rolloutPath = join(codexHome, "sessions", "codex-deep.jsonl");
  const codexDb = new DatabaseSync(join(codexHome, "state_5.sqlite"));
  codexDb.exec(`
    CREATE TABLE threads (
      id TEXT PRIMARY KEY, title TEXT, updated_at INTEGER, updated_at_ms INTEGER,
      created_at INTEGER, created_at_ms INTEGER, preview TEXT, rollout_path TEXT,
      archived INTEGER DEFAULT 0, cwd TEXT, source TEXT DEFAULT 'cli'
    );
  `);
  const nowSec = Math.floor(Date.now() / 1000);
  codexDb
    .prepare("INSERT INTO threads (id, title, updated_at, updated_at_ms, created_at, created_at_ms, preview, rollout_path, archived, cwd) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, ?)")
    .run("codex-deep", "常规后台巡检", nowSec, nowSec * 1000, nowSec - 3600, (nowSec - 3600) * 1000, "最新一条无关回复", rolloutPath, workspace);
  codexDb.close();

  const codexLines = [];
  for (let i = 1; i <= 1400; i += 1) {
    const isUser = i % 2 === 1;
    let text = `Codex routine turn message #${i} without target keyword.`;
    if (i === 12) text = "今天早上我们讨论了如何烤土豆和做土豆沙拉的详细步骤。";
    if (i === 700) text = "下午顺手补充了另一条关于土豆丝的菜谱记录。";
    if (i === 1400) text = "最新一条无关回复";
    codexLines.push(JSON.stringify({
      type: "response_item",
      timestamp: when(i),
      payload: {
        type: "message",
        id: `cx-${String(i).padStart(4, "0")}`,
        role: isUser ? "user" : "assistant",
        status: "completed",
        content: [{ type: isUser ? "input_text" : "output_text", text }],
      },
    }));
  }
  await writeFile(rolloutPath, codexLines.join("\n") + "\n", "utf8");

  // 2. Real Antigravity transcript with 1,300 steps + a rolled-back dead branch + a truncated message restored from transcript_full.jsonl.
  const agDb = new DatabaseSync(join(root, "conversation_summaries.db"));
  agDb.exec("CREATE TABLE conversation_summaries (conversation_id TEXT PRIMARY KEY, title TEXT, workspace_uris TEXT);");
  agDb
    .prepare("INSERT INTO conversation_summaries (conversation_id, title, workspace_uris) VALUES (?, ?, ?)")
    .run("ag-deep", "长对话性能排查", JSON.stringify(["file:///" + workspace.replaceAll("\\", "/")]));
  agDb.close();

  const agLines = [];
  const agFullLines = [];
  // Early live message at step 5 with "土豆"
  agLines.push(JSON.stringify({
    step_index: 5,
    type: "USER_INPUT",
    source: "USER_EXPLICIT",
    status: "DONE",
    created_at: when(5),
    content: "早期对话里提到的土豆架构设计备忘录。",
  }));
  // Rolled-back dead branch at step 10 (will be superseded by later step 10!)
  agLines.push(JSON.stringify({
    step_index: 10,
    type: "PLANNER_RESPONSE",
    source: "MODEL",
    status: "DONE",
    created_at: when(10),
    content: "这条包含土豆的死分支回复已被回滚，不应出现在搜索结果中。",
  }));
  // Live branch resumes at step 10 (supersedes dead branch step 10!)
  agLines.push(JSON.stringify({
    step_index: 10,
    type: "PLANNER_RESPONSE",
    source: "MODEL",
    status: "DONE",
    created_at: when(11),
    content: "回滚后的正式回复，无敏感词。",
  }));
  // Truncated step 25 whose full text in transcript_full.jsonl contains "mattpocock"
  agLines.push(JSON.stringify({
    step_index: 25,
    type: "PLANNER_RESPONSE",
    source: "MODEL",
    status: "DONE",
    created_at: when(25),
    content: "开头的普通摘要... <truncated 500 bytes>",
    truncated_fields: ["content"],
  }));
  agFullLines.push(JSON.stringify({
    step_index: 25,
    type: "PLANNER_RESPONSE",
    source: "MODEL",
    status: "DONE",
    created_at: when(25),
    content: "开头的普通摘要，后续完整正文中提到了 mattpocock skills audit checklist 与方案评审。",
  }));
  // Pad 1,300 more steps so step 5 and step 25 are buried > 1,200 messages deep!
  for (let s = 30; s <= 1330; s += 1) {
    const isUser = s % 2 === 0;
    agLines.push(JSON.stringify({
      step_index: s,
      type: isUser ? "USER_INPUT" : "PLANNER_RESPONSE",
      source: isUser ? "USER_EXPLICIT" : "MODEL",
      status: "DONE",
      created_at: when(s),
      content: s === 1330 ? "最后一条无关收尾消息" : `Routine AG step #${s}`,
    }));
  }
  await writeFile(join(agLogs, "transcript.jsonl"), agLines.join("\n") + "\n", "utf8");
  await writeFile(join(agLogs, "transcript_full.jsonl"), agFullLines.join("\n") + "\n", "utf8");

  gateway = await createGateway({
    stateDir,
    appKey: APP_KEY,
    defaultWorkspaces: [workspace],
    codexHome,
    antigravityBrain: agBrain,
    antigravitySummaries: join(root, "conversation_summaries.db"),
    antigravityUsageSnapshot: null,
    lumiDatabase: join(root, "unused.sqlite"),
    lumiBaseUrl: "http://127.0.0.1:1",
    fridgeBaseUrl: "http://127.0.0.1:1",
  });
  gateway.server.listen(0, "127.0.0.1");
  await once(gateway.server, "listening");
  const origin = `http://127.0.0.1:${gateway.server.address().port}`;
  const getJson = async (path) => {
    const res = await fetch(origin + path, { headers: { "x-pocket-app-key": APP_KEY } });
    return { status: res.status, json: await res.json() };
  };

  // A. Home search for "土豆" finds BOTH Codex and Antigravity sessions via older message bodies!
  const homePotato = await getJson(`/api/agents/sessions?q=${encodeURIComponent("土豆")}`);
  assert.equal(homePotato.status, 200);
  const hitIds = new Set(homePotato.json.sessions.map((s) => s.id));
  assert.equal(hitIds.has("codex:codex-deep"), true, "must match Codex session via deep body");
  assert.equal(hitIds.has("antigravity:ag-deep"), true, "must match Antigravity session via deep body");
  for (const s of homePotato.json.sessions) {
    assert.equal(s.searchMatchedIn, "body");
    assert.ok(typeof s.searchSnippet === "string" && s.searchSnippet.includes("土豆"), s.searchSnippet);
    assert.ok(s.searchSnippet.length <= 100);
  }

  // B. Home search for "mattpocock" finds Antigravity session inside truncated companion transcript_full.jsonl!
  const homeMatt = await getJson("/api/agents/sessions?q=mattpocock");
  assert.equal(homeMatt.status, 200);
  assert.deepEqual(homeMatt.json.sessions.map((s) => s.id), ["antigravity:ag-deep"]);
  assert.equal(homeMatt.json.sessions[0].searchMatchedIn, "body");
  assert.match(homeMatt.json.sessions[0].searchSnippet, /mattpocock/i);

  // C. Deep In-Chat search on 1,400-message Codex session finds BOTH msg #700 and msg #12 with truncated: false!
  const cxDeep = await getJson(`/api/agents/sessions/${encodeURIComponent("codex:codex-deep")}/messages/search?q=${encodeURIComponent("土豆")}`);
  assert.equal(cxDeep.status, 200);
  assert.equal(cxDeep.json.truncated, false);
  assert.equal(cxDeep.json.totalMatched, 2);
  assert.deepEqual(cxDeep.json.matches.map((m) => m.messageId), ["cx-0700", "cx-0012"]);

  // D. Deep In-Chat search on 1,300-step Antigravity session finds step 5 with truncated: false and IGNORES rolled-back step 10!
  const agDeep = await getJson(`/api/agents/sessions/${encodeURIComponent("antigravity:ag-deep")}/messages/search?q=${encodeURIComponent("土豆")}`);
  assert.equal(agDeep.status, 200);
  assert.equal(agDeep.json.truncated, false);
  assert.equal(agDeep.json.totalMatched, 1);
  assert.deepEqual(agDeep.json.matches.map((m) => m.messageId), ["ag-5"]);

  // E. Deep In-Chat search on Antigravity restores full content from transcript_full.jsonl!
  const agMatt = await getJson(`/api/agents/sessions/${encodeURIComponent("antigravity:ag-deep")}/messages/search?q=mattpocock`);
  assert.equal(agMatt.status, 200);
  assert.equal(agMatt.json.truncated, false);
  assert.equal(agMatt.json.totalMatched, 1);
  assert.deepEqual(agMatt.json.matches.map((m) => m.messageId), ["ag-25"]);
});
