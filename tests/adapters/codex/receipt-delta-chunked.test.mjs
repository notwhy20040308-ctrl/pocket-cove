import assert from "node:assert/strict";
import { appendFile, mkdtemp, open, rm, stat, truncate, utimes, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { codexWorkFact } from "../../../gateway/adapters/codex/adapter.mjs";
import { createIoMeter } from "../../helpers/io-meter.mjs";

const KiB = 1024;
const MiB = 1024 * KiB;
const windowBytes = 256 * KiB;
const reference = "P-IO396";
const turnId = "turn-396";
const inputId = "input-396";
const bodyPrefix = `【AgentPocket ${reference}】\n`;
const line = (type, payload) => JSON.stringify({ type, timestamp: "2026-12-11T00:00:00Z", payload }) + "\n";
const event = (type, props) => line("event_msg", { type, turn_id: turnId, ...props });
const started = event("task_started");
const input = (text, id = inputId) => line("response_item", {
  type: "message", role: "user", id,
  content: [{ type: "input_text", text: bodyPrefix + text }],
});

function padding(bytes) {
  const toolOutput = output => line("response_item", { type: "function_call_output", call_id: "call-1", output });
  const overhead = Buffer.byteLength(toolOutput(""));
  const rows = Math.floor((bytes - overhead) / (4 * KiB));
  const remaining = bytes - rows * 4 * KiB;
  return toolOutput("x".repeat(4 * KiB - overhead)).repeat(rows) + toolOutput("x".repeat(remaining - overhead));
}

async function fixture(t, tail = started) {
  const directory = await mkdtemp(join(tmpdir(), "codex-receipt-delta-"));
  t.after(() => rm(directory, { recursive: true, force: true }));
  const file = join(directory, "rollout-396.jsonl");
  await writeFile(file, padding(24 * MiB - Buffer.byteLength(tail)) + tail);
  const meter = createIoMeter();
  const reader = meter.wrapReader({ open: () => open(file, "r"), stat: options => stat(file, options) });
  const receipt = () => codexWorkFact(reader, "thread-396", "op-396", reference);
  return { file, meter, receipt };
}

function assertApplied(fact, observedText, id = inputId) {
  assert.deepEqual(fact, {
    state: "applied", operationId: "op-396", sessionId: "codex:thread-396",
    nativeRef: id, inputId: id, nativeTurn: turnId, turnId,
    observedText, mayAppendLineEnding: true,
  });
}

function report(t, meter) {
  const { totalBytesRead, readCalls, maxSingleReadBytes } = meter;
  t.diagnostic(`${totalBytesRead} B read in ${readCalls} calls, largest request ${maxSingleReadBytes} B`);
}

test("an unchanged 24 MiB rollout returns its cached receipt with zero reads", async t => {
  const { meter, receipt } = await fixture(t, started + input("cached"));
  assertApplied(await receipt(), "cached");

  meter.reset();
  assertApplied(await receipt(), "cached");
  report(t, meter);
  assert.equal(meter.totalBytesRead, 0);
  assert.equal(meter.readCalls, 0);
  assert.equal(meter.maxSingleReadBytes, 0);
});

test("a 4 KiB append reads at most 16 KiB and applies the matching input", async t => {
  const { file, meter, receipt } = await fixture(t);
  assert.equal(await receipt(), undefined);
  const body = "a".repeat(4 * KiB - Buffer.byteLength(input("")));
  await appendFile(file, input(body));

  meter.reset();
  assertApplied(await receipt(), body);
  report(t, meter);
  assert.ok(meter.totalBytesRead >= 4 * KiB && meter.totalBytesRead <= 16 * KiB);
});

test("a 16 MiB append streams multi-chunk UTF-8 records and resumes a partial line", async t => {
  const { file, meter, receipt } = await fixture(t);
  assert.equal(await receipt(), undefined);
  const textPrefix = input("~").split("~", 1)[0];
  const prefixBytes = Buffer.byteLength(textPrefix);
  // Place the same multi-byte character across the first two reader boundaries.
  const body = "b".repeat(windowBytes - prefixBytes - 1) + "界" +
    "c".repeat(windowBytes - 3) + "界" + "d".repeat(100);
  const userLine = input(body);
  const committedBytes = 15 * MiB + 8;
  const donePrefix = event("task_complete", { last_agent_message: "已完成", padding: "" });
  const doneLine = event("task_complete", {
    last_agent_message: "已完成",
    padding: "p".repeat(16 * MiB - committedBytes - Buffer.byteLength(donePrefix) + 2),
  });
  await appendFile(file, userLine + padding(committedBytes - Buffer.byteLength(userLine)) + doneLine.slice(0, -2));

  meter.reset();
  assertApplied(await receipt(), body);
  report(t, meter);
  assert.equal(meter.totalBytesRead, 16 * MiB + 64);
  assert.ok(meter.maxSingleReadBytes <= windowBytes, `largest request was ${meter.maxSingleReadBytes} bytes`);

  await appendFile(file, doneLine.slice(-2));
  meter.reset();
  const completed = await receipt();
  assert.equal(completed?.inputId, inputId);
  assert.equal(completed?.turnId, turnId);
  assert.equal(completed?.state, "completed");
  assert.equal(completed?.turnOutcome, "completed");
  assert.equal(completed?.result, "已完成");
  report(t, meter);
  assert.equal(meter.totalBytesRead, Buffer.byteLength(doneLine) + 64);
  assert.ok(meter.maxSingleReadBytes <= windowBytes);
});

test("a complete JSON record without its newline is observed and replayed after append", async t => {
  const { file, meter, receipt } = await fixture(t);
  assert.equal(await receipt(), undefined);
  const userLine = input("provisional");
  await appendFile(file, userLine.slice(0, -1));

  meter.reset();
  assertApplied(await receipt(), "provisional");
  report(t, meter);
  assert.equal(meter.totalBytesRead, Buffer.byteLength(userLine) - 1 + 64);

  const suffix = " \n" + event("task_complete", { last_agent_message: "done" });
  await appendFile(file, suffix);
  meter.reset();
  const completed = await receipt();
  assert.equal(completed?.state, "completed");
  assert.equal(completed?.result, "done");
  assert.equal(meter.totalBytesRead, Buffer.byteLength(userLine) - 1 + Buffer.byteLength(suffix) + 64);
});

test("truncation removes the cached receipt", async t => {
  const { file, meter, receipt } = await fixture(t, started + input("removed"));
  assertApplied(await receipt(), "removed");

  await truncate(file, 4 * KiB);
  meter.reset();
  assert.equal(await receipt(), undefined);
  report(t, meter);
  assert.equal(meter.totalBytesRead, 4 * KiB);
});

test("a same-size in-place rewrite rebuilds the receipt", async t => {
  const originalTail = started + input("old", "input-old");
  const newTail = started + input("new", "input-new");
  const { file, meter, receipt } = await fixture(t, originalTail);
  assertApplied(await receipt(), "old", "input-old");
  assert.equal(Buffer.byteLength(originalTail), Buffer.byteLength(newTail));

  const before = await stat(file);
  const handle = await open(file, "r+");
  try {
    await handle.write(Buffer.from(newTail), 0, Buffer.byteLength(newTail), before.size - Buffer.byteLength(newTail));
  } finally { await handle.close(); }
  const later = new Date(before.mtimeMs + 60_000);
  await utimes(file, later, later);
  const after = await stat(file);
  assert.equal(after.ino, before.ino);
  assert.equal(after.size, before.size);

  meter.reset();
  assertApplied(await receipt(), "new", "input-new");
  report(t, meter);
  assert.equal(meter.totalBytesRead, MiB);
});

test("a growing in-place rewrite fails the tail anchor and rebuilds the receipt", async t => {
  const originalTail = started + input("old receipt", "input-old");
  const { file, meter, receipt } = await fixture(t, originalTail);
  assertApplied(await receipt(), "old receipt", "input-old");
  const replacement = started + input("new receipt after rewrite", "input-new");

  const handle = await open(file, "r+");
  try {
    await handle.write(Buffer.from(replacement), 0, Buffer.byteLength(replacement), 24 * MiB - Buffer.byteLength(originalTail));
  } finally { await handle.close(); }

  meter.reset();
  assertApplied(await receipt(), "new receipt after rewrite", "input-new");
  report(t, meter);
  assert.ok(meter.totalBytesRead >= MiB);
});
