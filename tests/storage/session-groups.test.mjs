import assert from "node:assert/strict";
import test from "node:test";
import { execFile } from "node:child_process";
import { promisify } from "node:util";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { createServer } from "node:http";
import { createGateway } from "../../gateway/create-gateway.mjs";
import { sessionGroupsRoutes } from "../../gateway/bff/session-groups-routes.mjs";
import { classifySessionOperator, cleanPreviewText, sessionGroups } from "../../gateway/storage/session-groups.mjs";
import { SESSION_GROUPS_PROMPT_VERSION } from "../../gateway/contracts/session-groups-prompt.mjs";
import { groupsPath, permitted, streamPath } from "../../gateway/contracts/mobile-routes.mjs";

test("SQLite 两个连接共享版本，人工编辑使之前的撤销失效", async t => {
  const dir = await mkdtemp(join(tmpdir(), "pocket-groups-storage-"));
  const file = join(dir, "groups.sqlite");
  const a = sessionGroups(file), b = sessionGroups(file);
  t.after(async () => { a.close(); b.close(); await rm(dir, { recursive: true, force: true }); });
  const plan = a.preview([{ id: "local:one", title: "【发版】验证", agent: "local" }]);
  assert.equal(plan.additions[0].name, "发版");
  b.mutate("ai-apply", { planId: plan.planId, operationId: "test-apply" });
  a.mutate("edit", { groupId: plan.additions[0].groupId, name: "验收", sortOrder: 5, colorToken: "mint", icon: "book",
    pinned: true, expectedRevision: 1 });
  const [group] = b.snapshot().groups;
  assert.deepEqual([group.sortOrder, group.colorToken, group.icon, group.pinned, group.revision], [5, "mint", "book", true, 2]);
  assert.throws(() => b.mutate("undo", { operationId: "test-undo", expectedRevision: 2 }), { status: 409 });
  assert.throws(() => a.mutate("batch-assign", { expectedRevision: 2, groupId: null, sessionIds: [null] }), { status: 400 });
  assert.equal(b.snapshot().revision, 2);
});

test("可选语义规划向所选电脑代理派发预览任务", async t => {
  const dir = await mkdtemp(join(tmpdir(), "pocket-groups-planner-"));
  const requests = [];
  const peer = { attachmentMode: "local_path", describe: async () => ({ writable: true }),
    enqueue: async input => { requests.push(input); return { state: "queued" }; } };
  const routes = sessionGroupsRoutes({ stateDir: dir }, { coordination: {
    peer(id) { assert.equal(id, "local:planner"); return peer; },
  } });
  const server = createServer((req, res) => routes.handle(req, res));
  await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
  t.after(async () => {
    await new Promise(resolve => server.close(resolve)); routes.close(); await rm(dir, { recursive: true, force: true });
  });
  const response = await fetch("http://127.0.0.1:" + server.address().port + groupsPath + "/ai-plan", {
    method: "POST", body: JSON.stringify({ agentSessionId: "local:planner", operationId: "fixture-plan" }),
  });
  assert.equal(response.status, 202);
  assert.equal((await response.json()).state, "queued");
  assert.equal(requests[0].clientOpId, "fixture-plan");
  assert.match(requests[0].text, /ai-plan/);
  assert.match(requests[0].text, new RegExp(SESSION_GROUPS_PROMPT_VERSION));
  assert.match(requests[0].text, /operatorKind/);
});

test("智能分组按人机分层聚类、识别个人主题覆盖、清洗预览噪声并附带受众标记", () => {
  const store = sessionGroups(":memory:");
  try {
    const rows = [
      // Human-facing coordinator & project sessions
      { id: "codex:coord", agent: "codex", title: "GPT 副统筹 · AgentPocket 执行总管", pinned: true, status: "running", updatedAt: "2026-12-03T10:00:00Z", project: { id: "agent-pocket", name: "agent-pocket" } },
      { id: "antigravity:p1", agent: "antigravity", title: "服务监控重构", status: "idle", project: { id: "ops", name: "OpsConsole" } },
      { id: "antigravity:p2", agent: "antigravity", title: "告警规则整理", status: "idle", project: { id: "ops", name: "OpsConsole" } },
      { id: "antigravity:art", agent: "antigravity", title: "Antigravity 美术审阅窗复刻", status: "idle", project: { id: "agent-pocket", name: "agent-pocket" } },
      // Personal chat inside a project workspace must route to human daily chores
      { id: "codex:personal", agent: "codex", title: "查找大肥鱼的AI流窜", preview: "B站 大肥鱼 ai 流窜，你知道吗？", status: "idle", project: { id: "agent-pocket", name: "agent-pocket" } },
      // AI-operated worker sessions
      ...Array.from({ length: 4 }, (_, i) => ({
        id: `codex:ui-${i}`, agent: "codex", title: `ISS-${200 + i} android-ui-polish 双皮肤界面`, preview: "【AgentPocket P-1TP】 修复样式", status: "idle", updatedAt: "2026-12-02T10:00:00Z", project: { id: "agent-pocket", name: "agent-pocket" },
      })),
      ...Array.from({ length: 4 }, (_, i) => ({
        id: `codex:gw-${i}`, agent: "codex", title: `ISS-${300 + i} codex-backend-gateway 网关路由`, preview: "【AgentPocket P-1TO】 网关切流", status: "idle", updatedAt: "2026-12-02T09:00:00Z", project: { id: "agent-pocket", name: "agent-pocket" },
      })),
      // QA / probes isolated & ordered last
      { id: "antigravity:qa1", agent: "antigravity", title: "ISS-218 Isolated QA Test", status: "idle" },
      { id: "antigravity:qa2", agent: "antigravity", title: "Elementary Number Theory Study Guide", status: "idle" },
      // Colon-heavy daily chores must NOT shatter into 1-session junk groups
      { id: "codex:c1", agent: "codex", title: "排查：电脑卡顿且不中断任务", status: "idle" },
      { id: "codex:c2", agent: "codex", title: "记录：分析 C、D 盘空间占用", status: "idle" },
      { id: "aistudio:c3", agent: "aistudio", title: "煙雨古城：雨夜の邂逅", status: "idle" },
    ];
    assert.equal(classifySessionOperator(rows[0]).operatorKind, "human");
    assert.equal(classifySessionOperator(rows[4]).operatorKind, "human");
    assert.equal(classifySessionOperator(rows[5]).operatorKind, "ai_worker");
    assert.equal(classifySessionOperator(rows[13]).operatorKind, "ai_probe");
    assert.equal(cleanPreviewText("【AgentPocket P-1TP】 修复 **双皮肤** ### `Glass` 样式 `unclosed"), "修复 双皮肤 Glass 样式 unclosed");

    const plan = store.preview(rows);
    assert.equal(plan.source, "heuristic");
    assert.equal(plan.algorithmVersion, 3);
    const names = plan.additions.map(g => g.name);
    assert.ok(!names.some(n => /codex\s*·\s*会话/.test(n)), `must not emit generic codex bucket: ${names}`);
    assert.ok(!names.some(n => n === "排查" || n === "记录" || n === "煙雨古城"), `must not shatter on colons: ${names}`);
    assert.ok(names.includes("核心统筹与研发"));
    assert.ok(names.includes("OpsConsole"));
    assert.ok(names.includes("视觉与宣传"));
    assert.ok(names.includes("日常与本机事务"));
    assert.ok(names.includes("AI 后台 · 网关与后端"));
    assert.ok(names.includes("AI 后台 · 客户端与界面"));
    assert.equal(names.at(-1), "AI 后台 · 测试与探针");
    // Human groups strictly precede AI background groups
    const firstAiIdx = plan.additions.findIndex(g => g.audience === "ai");
    const lastHumanIdx = plan.additions.map(g => g.audience).lastIndexOf("human");
    assert.ok(firstAiIdx > lastHumanIdx, "all human groups must precede AI background groups");
    assert.ok(plan.additions.every(g => ["mint", "sky", "cream"].includes(g.colorToken)), "must assign distinct palette colorTokens");
    const byId = new Map(plan.diff.map(d => [d.sessionId, d.groupName]));
    assert.equal(byId.get("codex:coord"), "核心统筹与研发");
    assert.equal(byId.get("codex:personal"), "日常与本机事务");
    assert.equal(byId.get("codex:ui-0"), "AI 后台 · 客户端与界面");
    assert.equal(byId.get("codex:gw-0"), "AI 后台 · 网关与后端");
    assert.equal(byId.get("antigravity:art"), "视觉与宣传");
    assert.equal(byId.get("antigravity:qa1"), "AI 后台 · 测试与探针");
    assert.equal(byId.get("codex:c1"), "日常与本机事务");
    // Explicit AI-submitted suggestions are tagged source="ai" with audience & automatic distinct colors
    const aiPlan = store.preview(rows.slice(0, 2), [
      { sessionId: "codex:coord", name: "总控台", audience: "human" },
      { sessionId: "antigravity:p1", name: "AI 后台 · 运维工蜂", audience: "ai" },
    ]);
    assert.equal(aiPlan.source, "ai");
    assert.deepEqual(aiPlan.additions.map(g => g.audience), ["human", "ai"]);
    assert.ok(aiPlan.additions.every(g => ["mint", "sky", "cream"].includes(g.colorToken)));
  } finally {
    store.close();
  }
});

test("独立无痕 AI 分组模式不占用任何现有会话并回写预览方案", async t => {
  const dir = await mkdtemp(join(tmpdir(), "pocket-groups-ephemeral-"));
  const sessions = [
    { id: "codex:human-1", agent: "codex", title: "产品讨论", pinned: true, status: "idle" },
    { id: "codex:worker-1", agent: "codex", title: "ISS-307 codex-backend-gateway", status: "idle" },
  ];
  const routes = sessionGroupsRoutes({ stateDir: dir }, {
    coordination: { projectDirectory: async () => ({ sessions }) },
    ephemeralPlanner: async payload => {
      assert.equal(payload.sessions.length, 2);
      assert.equal(payload.sessions[0].operatorKind, "human");
      assert.equal(payload.sessions[1].operatorKind, "ai_worker");
      return [
        { sessionId: "codex:human-1", name: "核心讨论", colorToken: "mint", audience: "human" },
        { sessionId: "codex:worker-1", name: "AI 后台 · 后端工蜂", colorToken: "sky", audience: "ai" },
      ];
    },
  });
  const server = createServer((req, res) => routes.handle(req, res));
  await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
  const base = "http://127.0.0.1:" + server.address().port + groupsPath;
  t.after(async () => {
    await new Promise(resolve => server.close(resolve)); routes.close(); await rm(dir, { recursive: true, force: true });
  });
  const start = await fetch(base + "/ai-plan", {
    method: "POST", body: JSON.stringify({ mode: "ephemeral", operationId: "ephemeral-test-1" }),
  });
  assert.equal(start.status, 202);
  assert.equal((await start.json()).mode, "ephemeral");
  let latest;
  for (let i = 0; i < 20; i++) {
    latest = await (await fetch(base + "/ai-plan")).json();
    if (latest.job?.state === "done") break;
    await new Promise(r => setTimeout(r, 25));
  }
  assert.equal(latest.job.state, "done");
  assert.equal(latest.plan.source, "ai");
  assert.deepEqual(latest.plan.additions.map(g => [g.name, g.audience]), [["核心讨论", "human"], ["AI 后台 · 后端工蜂", "ai"]]);
});
