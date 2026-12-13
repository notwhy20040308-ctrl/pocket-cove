import test from "node:test";
import assert from "node:assert/strict";
import { existsSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { createGateway } from "../../gateway/create-gateway.mjs";

function listen(server) {
  return new Promise((resolve, reject) => {
    server.once("error", reject);
    server.listen(0, "127.0.0.1", () => resolve(server.address().port));
  });
}

function makeAntigravityTranscript(brainDir, sessionId) {
  const logsDir = join(brainDir, sessionId, ".system_generated", "logs");
  mkdirSync(logsDir, { recursive: true });
  const lines = [
    JSON.stringify({
      step_index: 1,
      type: "USER_INPUT",
      source: "USER_EXPLICIT",
      status: "DONE",
      created_at: "2026-12-11T10:00:00.000Z",
      content: "排查全量读取瓶颈",
    }),
    JSON.stringify({
      step_index: 2,
      type: "PLANNER_RESPONSE",
      source: "MODEL",
      status: "DONE",
      created_at: "2026-12-11T10:00:05.000Z",
      content: "已接入 read-index.sqlite 的 FTS5 trigram 索引完成全量读取优化。",
      tool_calls: [{ id: "call-1", name: "run_command", args: { CommandLine: "node --test" } }],
    }),
  ];
  writeFileSync(join(logsDir, "transcript.jsonl"), lines.join("\n") + "\n", "utf8");
}

test("createGateway wires read-index.sqlite into HTTP search and turns tools and closes cleanly", async () => {
  const root = mkdtempSync(join(tmpdir(), "read-index-http-"));
  const stateDir = join(root, "state");
  const brainDir = join(root, "brain");
  const sessionId = "11111111-2222-3333-4444-555555555555";
  const appKey = "test-app-key-read-index-http-0123456789";
  makeAntigravityTranscript(brainDir, sessionId);

  const gw = await createGateway({
    host: "127.0.0.1",
    port: 0,
    appKey,
    stateDir,
    readIndexMode: "index",
    codexHome: join(root, "missing-codex"),
    antigravityBrain: brainDir,
    antigravityUsageSnapshot: null,
    capabilities: { apm: false },
  });
  try {
    assert.equal(existsSync(join(stateDir, "read-index.sqlite")), true, "read-index.sqlite should exist in index mode");
    const port = await listen(gw.server);
    const headers = { "X-Pocket-App-Key": appKey };

    const searchRes = await fetch(
      `http://127.0.0.1:${port}/api/agents/sessions/antigravity:${sessionId}/messages/search?q=${encodeURIComponent("全量读")}`,
      { headers },
    );
    assert.equal(searchRes.status, 200);
    const searchBody = await searchRes.json();
    assert.equal(searchBody.ok, true);
    assert.ok(searchBody.matches.length >= 1, "expected indexed CJK trigram hit over HTTP");

    const toolsRes = await fetch(
      `http://127.0.0.1:${port}/api/agents/sessions/antigravity:${sessionId}/turns/ag-2/tools`,
      { headers },
    );
    assert.equal(toolsRes.status, 200);
    const toolsBody = await toolsRes.json();
    assert.equal(toolsBody.ok, true);
    assert.equal(toolsBody.availability, "recorded");
  } finally {
    await gw.close();
    rmSync(root, { recursive: true, force: true });
  }
});

test("createGateway in legacy readIndexMode never creates read-index.sqlite and still serves search", async () => {
  const root = mkdtempSync(join(tmpdir(), "read-index-legacy-"));
  const stateDir = join(root, "state");
  const brainDir = join(root, "brain");
  const sessionId = "66666666-7777-8888-9999-aaaaaaaaaaaa";
  const appKey = "test-app-key-read-index-legacy-0123456789";
  makeAntigravityTranscript(brainDir, sessionId);

  const gw = await createGateway({
    host: "127.0.0.1",
    port: 0,
    appKey,
    stateDir,
    readIndexMode: "legacy",
    codexHome: join(root, "missing-codex"),
    antigravityBrain: brainDir,
    antigravityUsageSnapshot: null,
    capabilities: { apm: false },
  });
  try {
    assert.equal(existsSync(join(stateDir, "read-index.sqlite")), false, "legacy mode must not create read-index.sqlite");
    const port = await listen(gw.server);
    const searchRes = await fetch(
      `http://127.0.0.1:${port}/api/agents/sessions/antigravity:${sessionId}/messages/search?q=${encodeURIComponent("全量读")}`,
      { headers: { "X-Pocket-App-Key": appKey } },
    );
    assert.equal(searchRes.status, 200);
    const searchBody = await searchRes.json();
    assert.equal(searchBody.ok, true);
    assert.ok(searchBody.matches.length >= 1);
  } finally {
    await gw.close();
    rmSync(root, { recursive: true, force: true });
  }
});
