import assert from "node:assert/strict";
import { appendFile, mkdir, mkdtemp, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { codexAdapter } from "../gateway/adapters/codex/adapter.mjs";
import { codexProgressMetadata } from "../gateway/adapters/codex/progress.mjs";

const evidence = resolve(process.env.AGENT_POCKET_EVIDENCE ?? join(tmpdir(), "agent-pocket-tests"));

const line = row => JSON.stringify(row) + "\n";

test("ISS-489: forked Codex subagent hides inherited parent context from page, preview, boundary, and search", async t => {
  await mkdir(evidence, { recursive: true });
  const root = await mkdtemp(join(evidence, "codex-fork-subagent-"));
  const sessionsDir = join(root, "sessions", "2026", "12", "23");
  await mkdir(sessionsDir, { recursive: true });

  const parentId = "01a29b4d-5f99-7c50-8ee8-85709c7ff687";
  const childId = "01a2a143-0a58-7722-a287-6539bca56fff";
  const parentTurn = "01a2a137-a4e8-7ef0-9339-fcc3ec126b0b";
  const childTurn = "01a2a143-0d2e-7411-adf1-78e77804874d";

  const parentFile = join(sessionsDir, `rollout-2026-12-23T12-50-00-${parentId}.jsonl`);
  const childFile = join(sessionsDir, `rollout-2026-12-23T12-57-35-${childId}.jsonl`);

  const nowSec = Math.floor(Date.now() / 1000);
  const nowIso = new Date().toISOString();

  await writeFile(parentFile,
    line({ timestamp: nowIso, type: "session_meta", payload: { id: parentId, source: "vscode" } }) +
    line({ timestamp: nowIso, type: "event_msg", payload: { type: "task_started", turn_id: parentTurn } }) +
    line({ timestamp: nowIso, type: "response_item", payload: { type: "message", id: "msg_parent_user", role: "user", content: [{ type: "input_text", text: "parent-secret-prompt 归档旧项目" }] } }) +
    line({ timestamp: nowIso, type: "response_item", payload: { type: "message", id: "msg_parent_reply", role: "assistant", phase: "commentary", content: [{ type: "output_text", text: "我会把旧项目归档，这句属于父会话。" }] } })
  );

  // Forked child rollout: header + inherited parent lines + developer fork marker + child turn start + agent_message
  await writeFile(childFile,
    line({ timestamp: nowIso, type: "session_meta", payload: { id: childId, forked_from_id: parentId, source: { subagent: { thread_spawn: { parent_thread_id: parentId, depth: 1, agent_path: "/root/apm_bindings", agent_nickname: "Locke" } } } } }) +
    line({ timestamp: nowIso, type: "session_meta", payload: { id: parentId, source: "vscode" } }) +
    line({ timestamp: nowIso, type: "response_item", payload: { type: "message", id: "msg_parent_user", role: "user", content: [{ type: "input_text", text: "parent-secret-prompt 归档旧项目" }] } }) +
    line({ timestamp: nowIso, type: "response_item", payload: { type: "message", id: "msg_parent_reply", role: "assistant", phase: "commentary", content: [{ type: "output_text", text: "我会把旧项目归档，这句属于父会话。" }] } }) +
    line({ timestamp: nowIso, type: "event_msg", payload: { type: "turn_aborted", turn_id: parentTurn, reason: "interrupted" } }) +
    line({ timestamp: nowIso, type: "response_item", payload: { type: "message", id: "msg_fork_marker", role: "developer", content: [{ type: "input_text", text: "You are now a newly spawned child agent. The preceding conversation is inherited parent context. Follow your own role, identity, and task below." }] } }) +
    line({ timestamp: nowIso, type: "event_msg", payload: { type: "task_started", turn_id: childTurn, turn_attribution: { turn_id: childTurn, parent_turn_id: parentTurn } } }) +
    line({ timestamp: nowIso, type: "response_item", payload: { type: "agent_message", id: "amsg_1", author: "/root", recipient: "/root/apm_bindings", content: [{ type: "input_text", text: "Message Type: NEW_TASK\nTask name: /root/apm_bindings\nSender: /root\nPayload:\n" }] } })
  );

  const db = new DatabaseSync(join(root, "state_5.sqlite"));
  db.exec(`
    CREATE TABLE threads (
      id TEXT PRIMARY KEY,
      title TEXT,
      updated_at INTEGER,
      updated_at_ms INTEGER,
      created_at INTEGER,
      created_at_ms INTEGER,
      preview TEXT,
      rollout_path TEXT,
      archived INTEGER,
      cwd TEXT,
      source TEXT,
      agent_nickname TEXT,
      agent_role TEXT,
      agent_path TEXT,
      model TEXT
    );
    CREATE TABLE thread_spawn_edges (
      parent_thread_id TEXT,
      child_thread_id TEXT PRIMARY KEY,
      status TEXT
    );
  `);
  const insertThread = db.prepare(`INSERT INTO threads VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, 'gpt-6.3-astra')`);
  insertThread.run(parentId, "Backlund · 主统筹", nowSec, nowSec * 1000, nowSec - 60, (nowSec - 60) * 1000, "", parentFile, "D:\\workspace\\Backlund", "vscode", null, null, null);
  insertThread.run(childId, "", nowSec, nowSec * 1000, nowSec - 10, (nowSec - 10) * 1000, "", childFile, "D:\\workspace\\Backlund",
    JSON.stringify({ subagent: { thread_spawn: { parent_thread_id: parentId, depth: 1, agent_path: "/root/apm_bindings", agent_nickname: "Locke", agent_role: null } } }),
    "Locke", null, "/root/apm_bindings");
  db.prepare(`INSERT INTO thread_spawn_edges VALUES (?, ?, 'open')`).run(parentId, childId);
  db.close();

  const adapter = codexAdapter({ codexHome: root });
  t.after(() => adapter.close());

  // 1. Before child writes its own reply: page & preview must NOT leak inherited parent messages
  const pageBefore = await adapter.page(childId, null, 20);
  assert.deepEqual(pageBefore.messages, []);
  assert.equal(pageBefore.nextBefore, null);
  assert.equal(pageBefore.session.status, "running");
  assert.equal(pageBefore.session.currentTurnId, childTurn);

  const subListBefore = await adapter.listSubagents(10, { includeSubagents: true, parentSessionId: "codex:" + parentId });
  assert.equal(subListBefore.length, 1);
  assert.equal(subListBefore[0].id, "codex:" + childId);
  assert.equal(subListBefore[0].status, "running");
  assert.equal(subListBefore[0].preview, "");

  const searchInherited = await adapter.searchMessages(childId, "parent-secret-prompt");
  assert.equal(searchInherited.totalMatched, 0);

  // 2. Parent progress metadata keeps active child "running" when thread_spawn_edges.status is "open"
  const roDb = new DatabaseSync(join(root, "state_5.sqlite"), { readOnly: true });
  t.after(() => roDb.close());
  const meta = codexProgressMetadata(root, () => roDb);
  t.after(() => meta.close());
  const earlierIso = new Date((nowSec - 5) * 1000).toISOString();
  const subProgress = meta.subagents(parentId, {
    turnStartedAt: new Date((nowSec - 60) * 1000).toISOString(),
    subagents: [{ id: childId, label: "Locke", status: "running", startedAt: earlierIso, updatedAt: earlierIso }],
  });
  assert.equal(subProgress.length, 1);
  assert.equal(subProgress[0].status, "running");

  // 3. After child writes its own reply & completes: only child's own message is returned
  const laterIso = new Date(Date.now() + 1000).toISOString();
  await appendFile(childFile,
    line({ timestamp: laterIso, type: "response_item", payload: { type: "message", id: "msg_child_final", role: "assistant", phase: "final_answer", content: [{ type: "output_text", text: "child-own-conclusion 已完成 APM 项目归档与绑定清理。" }] } }) +
    line({ timestamp: laterIso, type: "event_msg", payload: { type: "task_complete", turn_id: childTurn, last_agent_message: "child-own-conclusion 已完成 APM 项目归档与绑定清理。" } })
  );

  const pageAfter = await adapter.page(childId, null, 20);
  assert.equal(pageAfter.messages.length, 1);
  assert.equal(pageAfter.messages[0].id, "msg_child_final");
  assert.match(pageAfter.messages[0].text, /child-own-conclusion/);
  assert.equal(pageAfter.nextBefore, null);
  assert.equal(pageAfter.session.status, "idle");

  const subListAfter = await adapter.listSubagents(10, { includeSubagents: true, parentSessionId: "codex:" + parentId });
  assert.match(subListAfter[0].preview, /child-own-conclusion/);
  assert.equal(subListAfter[0].status, "idle");

  const searchOwn = await adapter.searchMessages(childId, "child-own-conclusion");
  assert.equal(searchOwn.totalMatched, 1);
});
