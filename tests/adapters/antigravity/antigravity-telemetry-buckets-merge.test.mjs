import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { DatabaseSync } from "node:sqlite";
import { antigravityTelemetry } from "../../../gateway/adapters/antigravity/telemetry.mjs";

function encodeVarint(value) {
  let n = BigInt(value);
  const bytes = [];
  do {
    let byte = Number(n & 0x7fn);
    n >>= 7n;
    if (n > 0n) byte |= 0x80;
    bytes.push(byte);
  } while (n > 0n);
  return Buffer.from(bytes);
}

function fieldVarint(id, value) {
  return Buffer.concat([encodeVarint((id << 3) | 0), encodeVarint(value)]);
}

function fieldBytes(id, payload) {
  const buf = Buffer.isBuffer(payload) ? payload : Buffer.from(payload, "utf8");
  return Buffer.concat([encodeVarint((id << 3) | 2), encodeVarint(buf.length), buf]);
}

function writeMinimalSqlite(dbPath, cascadeId, steps) {
  const db = new DatabaseSync(dbPath);
  db.exec(`
    CREATE TABLE trajectory_meta (cascade_id TEXT);
    CREATE TABLE steps (idx INTEGER PRIMARY KEY, step_type INTEGER, status INTEGER, metadata BLOB);
    CREATE TABLE gen_metadata (idx INTEGER PRIMARY KEY, data BLOB);
  `);
  db.prepare("INSERT INTO trajectory_meta (cascade_id) VALUES (?)").run(cascadeId);
  const insertStep = db.prepare("INSERT INTO steps (idx, step_type, status, metadata) VALUES (?, ?, ?, ?)");
  const insertGen = db.prepare("INSERT INTO gen_metadata (idx, data) VALUES (?, ?)");
  steps.forEach((step, genIdx) => {
    const meta = Buffer.concat([
      fieldBytes(1, Buffer.concat([fieldVarint(1, Math.floor(step.createdAtMs / 1000))])),
      fieldBytes(7, Buffer.concat([fieldVarint(1, Math.floor(step.createdAtMs / 1000) + 1)])),
      fieldBytes(20, Buffer.concat([fieldVarint(2, step.stepIndex), fieldVarint(3, genIdx)])),
    ]);
    insertStep.run(step.stepIndex, 15, 3, meta);
    const usage = Buffer.concat([
      fieldVarint(2, step.inputTokens),
      fieldVarint(3, step.outputTokens),
      fieldVarint(5, step.cacheReadTokens ?? 0),
    ]);
    const chat = Buffer.concat([
      fieldBytes(3, "gemini-4-neon"),
      fieldBytes(4, usage),
    ]);
    const gen = Buffer.concat([
      fieldBytes(1, chat),
      fieldVarint(2, step.stepIndex),
    ]);
    insertGen.run(genIdx, gen);
  });
  db.close();
}

test("antigravity telemetry preserves usage_monitor contextBreakdown when SQLite lags behind or lacks breakdown", async (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "agy-buckets-merge-"));
  t.after(() => {
    try { fs.rmSync(dir, { recursive: true, force: true, maxRetries: 5, retryDelay: 50 }); } catch {}
  });
  const brainDir = path.join(dir, "brain");
  const convDir = path.join(dir, "conversations");
  fs.mkdirSync(brainDir, { recursive: true });
  fs.mkdirSync(convDir, { recursive: true });

  const id = "5396149b-f90e-415a-b8ca-2fdf6c0ec87b";
  const dbPath = path.join(convDir, `${id}.db`);
  const t1 = 1_796_702_143_000;
  const t2 = 1_796_702_157_000;
  writeMinimalSqlite(dbPath, id, [
    { stepIndex: 403, createdAtMs: t1, inputTokens: 2100, cacheReadTokens: 380000, outputTokens: 500 },
  ]);
  const dbStat = fs.statSync(dbPath);

  const monitorEntry = {
    diskMtimeMs: dbStat.mtimeMs, // fresh (!useNative)
    lastModifiedMs: t2,
    wasRunning: false,
    steps: [
      {
        stepIndex: 403,
        createdAtMs: t1,
        modelKey: "gemini-4-neon",
        inputTokens: 2100,
        cacheReadTokens: 380000,
        outputTokens: 500,
        status: "done",
      },
      {
        stepIndex: 405,
        createdAtMs: t2,
        modelKey: "gemini-4-neon",
        inputTokens: 2800,
        cacheReadTokens: 386000,
        outputTokens: 220,
        reportedContextLimitTokens: 512000,
        status: "done",
        contextBreakdown: {
          systemPromptTokens: 6200,
          userRulesTokens: 4300,
          skillsTokens: 2700,
          systemToolsTokens: 9800,
          mcpToolsTokens: 700,
          assistantTokens: 235000,
          toolResultsTokens: 115000,
          userInputTokens: 3200,
          subagentTokens: 16000,
        },
      },
    ],
  };

  let diskMtimeOffset = 0;
  const fakeTrajectories = {
    telemetryFile: "fake",
    read: async () => ({
      info: { mtimeMs: dbStat.mtimeMs },
      entries: {
        [id]: { ...monitorEntry, diskMtimeMs: dbStat.mtimeMs + diskMtimeOffset },
      },
    }),
    nativeStats: async () => [fs.statSync(dbPath), null],
    resolveNative: async () => dbPath,
  };

  // Case 1: usage_monitor is fresh (!useNative) and ahead of SQLite (step 405 > 403)
  const readFresh = antigravityTelemetry({ stateDir: dir }, fakeTrajectories);
  const viewFresh = await readFresh(id);
  assert.equal(viewFresh.bucketStatus, "available");
  assert.ok(Array.isArray(viewFresh.groups) && viewFresh.groups.length >= 6);
  assert.ok(viewFresh.groups.some(g => g.key === "tool_results" && g.tokens > 0));

  // Case 2: SQLite mtime is >5s newer than usage_monitor (useNative = true), SQLite still lacks breakdown
  diskMtimeOffset = -60_000;
  const readNative = antigravityTelemetry({ stateDir: dir }, fakeTrajectories);
  const viewNative = await readNative(id);
  assert.equal(viewNative.source, "antigravity.sqlite");
  assert.equal(viewNative.bucketStatus, "available");
  assert.ok(Array.isArray(viewNative.groups) && viewNative.groups.length >= 6);
});
