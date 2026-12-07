import assert from "node:assert/strict";
import { appendFile, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { createNativeExecution } from "../../../gateway/adapters/antigravity/native-execution.mjs";
import { agId, fixture, jsonl, subscribe } from "../../e2e/gateway/fixture.mjs";

test("manual checkpoint ends the compact input without requiring an assistant message", async t => {
  const root = await mkdtemp(join(tmpdir(), "ag-control-"));
  const file = join(root, "summaries.db");
  const db = new DatabaseSync(file);
  db.exec("CREATE TABLE conversation_summaries(conversation_id TEXT PRIMARY KEY,title,status,step_count,not_fully_idle)");
  const summary = db.prepare("INSERT OR REPLACE INTO conversation_summaries VALUES(?, 'QA', ?, ?, 0)");
  summary.run(agId, "CASCADE_RUN_STATUS_IDLE", 1);
  const f = await fixture(t, { antigravitySummaries: file, antigravityBridge: { sessions: new Set([agId]) } });
  t.after(async () => { db.close(); await rm(root,{ recursive:true, force:true }); });
  const base = "/api/agents/sessions/" + encodeURIComponent("antigravity:" + agId);
  async function get(suffix) {
    const res = await f.fetcher(base + suffix);
    assert.equal(res.status, 200);
    return res.json();
  }
  const input = (index, text) => ({ step_index:index, source:"USER_EXPLICIT", type:"USER_INPUT", status:"DONE",
    created_at:new Date().toISOString(), content:"<USER_REQUEST>\n" + text + "\n</USER_REQUEST>\n<ADDITIONAL_METADATA>fixture</ADDITIONAL_METADATA>" });
  const checkpoint = index => ({ step_index:index, source:"SYSTEM", type:"CHECKPOINT", status:"DONE",
    created_at:new Date().toISOString(), content:"fixture" });
  await writeFile(f.agLog, jsonl([input(14,"/compact")]));
  const before = await get("/status");
  assert.notEqual(before.status, "idle"); // The older idle revision cannot confirm this input.
  summary.run(agId, "CASCADE_RUN_STATUS_IDLE", 15);
  assert.equal((await get("/status")).sendModes.immediate.target, "new_turn");
  summary.run(agId, "CASCADE_RUN_STATUS_IDLE", 1);
  await appendFile(f.agLog, jsonl([checkpoint(15)]));
  const history = await get("/messages?limit=5");
  assert.equal(history.messages.at(-1).text, "/compact");
  assert.equal(history.session.status, "idle");
  const after = await get("/status");
  assert.equal(after.status, "idle");
  assert.equal(after.sendModes.immediate.target, "new_turn");
  assert.equal(after.sendModes.wait.available, true);
  const stream = await subscribe((path, options) => f.fetcher(path, { ...options,
    signal: AbortSignal.any([options.signal, AbortSignal.timeout(6000)]) }), base + "/stream", history.latestEventId);
  try {
    const { data } = await stream.next("status");
    assert.equal(data.status, "idle");
    assert.equal(data.sendModes.immediate.target, "new_turn");
  } finally { stream.close(); }
  await appendFile(f.agLog, jsonl([input(16,"explain /compact"), checkpoint(17)]));
  assert.notEqual((await get("/status")).status, "idle");
});

test("an owned compact ends on the confirmed checkpoint with no synthetic planner reply", async () => {
  const id = "qa-cascade", turn = "qa-compact-turn";
  const summary = { status:"CASCADE_RUN_STATUS_IDLE", stepCount:2 };
  const exec = createNativeExecution({ trajectories: async () => ({ [id]:summary }) }, () => undefined);
  const input = { type:"USER_INPUT",status:"DONE",metadata:{executionId:turn}, userInput:{items:[
    {slashCommand:{info:{type:"SLASH_COMMAND_TYPE_SYSTEM",name:"compact"}}}
  ]} };
  const checkpoint = {type:"CHECKPOINT",status:"DONE", metadata:{executionId:turn}};
  const confirm = (last, first=input) => exec.confirmTerminal({},id,summary,[first,last],turn,0);
  assert.equal(await confirm({...checkpoint,status:"RUNNING"}), undefined);
  assert.equal(await confirm(checkpoint, {...input,userInput:{userResponse:"Summarize this"}}), undefined);
  const terminal = await confirm(checkpoint);
  assert.equal(terminal.outcome, "completed");
  assert.equal(terminal.turnId, turn);
  assert.equal(terminal.result, undefined);
});
