import { strict as assert } from "node:assert";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { historyFacts } from "../../gateway/storage/history-facts.mjs";
import { operations } from "../../gateway/storage/operations.mjs";
import { topologyPath } from "../../gateway/contracts/mobile-routes.mjs";
import { referenceGateway } from "../helpers/session-reference-gateway.mjs";

const source = "01234567-0123-4567-89ab-0123456789ab";
const target = "01234567-0123-4567-89ab-0123456789ac";
const session = "codex:" + source, peer = "codex:" + target;
const root = async () => {
  const dir = await mkdtemp(join(tmpdir(), "history-relations-"));
  return { dir, clean: () => rm(dir, { recursive:true, force:true, maxRetries:3 }) };
};

test("a busy operation ledger cannot turn a transcript with a ticket into an adapter failure", async t => {
  const {dir,clean} = await root();
  const {host, get, home} = await referenceGateway({root:dir, source, target, text:"ISS-403 session://" + peer});
  const db = new DatabaseSync(join(home, "state", "operations.sqlite"));
  t.after(async () => { db.close(); await host.close(); await clean(); });
  const url = "/api/agents/sessions/" + encodeURIComponent(session) + "/messages";
  const graph = topologyPath + "?focusSessionId=" + encodeURIComponent(session);
  for (const phase of ["first", "replay"]) {
    db.exec("BEGIN IMMEDIATE");
    try {
      const response = await get(url);
      const json = await response.json();
      assert.equal(response.status, 200, phase + ": " + json.error);
      assert(json.messages.some(m => m.text.includes("ISS-403")));
    } finally { db.exec("ROLLBACK"); }
    const response = await get(graph);
    assert.equal(response.status, 200);
    const snapshot = await response.json();
    assert.equal(snapshot.edges.filter(e=>e.toSessionId===peer && e.taskRef==="ISS-403").length, 1);
    assert.equal(db.prepare("SELECT COUNT(*) n FROM session_relation_tasks WHERE taskRef='ISS-403'").get().n, 1);
  }
});

test("SSE and page links merge by identity, survive failed projection and orderly restart", async t => {
  const {dir,clean} = await root();
  const path = join(dir, "operations.sqlite");
  let ledger = operations(path);
  const db = new DatabaseSync(path);
  t.after(async () => { db.close(); await ledger.close(); await clean(); });
  const at = n => "2026-12-12T10:00:0" + n + ".000Z";
  const message = n => ({role:"user", id:"m"+n, createdAt:at(n), text:"ISS-403 session://"+peer});
  const incoming = { id:"tool", at:at(2), subagentLink:{targetSessionId:peer, direction:"inbound"} };
  db.exec("BEGIN IMMEDIATE");
  try {
    for (let i=0;i<10;i++) ledger.topology.indexEvents(session, [{message:message(3)}, {activities:[incoming]}]);
    ledger.topology.indexPage(session, {messages:[message(1), message(2), {...message(4),status:"streaming"}]});
  } finally { db.exec("ROLLBACK"); }
  db.exec(`CREATE TRIGGER fail_relation BEFORE INSERT ON session_relation_edges WHEN NEW.source='family'
    BEGIN SELECT RAISE(ABORT, 'fixture rejection'); END`);
  assert.throws(()=>ledger.topology.recent(at(0)), /fixture rejection/);
  assert.equal(db.prepare("SELECT COUNT(*) n FROM session_relation_tasks").get().n, 0);
  assert.equal(db.prepare("SELECT COUNT(*) n FROM session_relation_edges").get().n, 0);
  db.exec("DROP TRIGGER fail_relation");
  const facts = ledger.topology.recent(at(0));
  assert.equal(facts.edges.length, 2);
  const link = facts.edges.find(e => e.source === "message_link");
  assert.deepEqual([link.createdAt,link.updatedAt,link.messageRef],[at(1),at(3),"m3"]);
  assert.equal(facts.edges.find(e => e.source === "family").fromSessionId,peer);
  assert.equal(facts.tasks.length,1);
  assert.equal(facts.tasks[0].updatedAt,at(3));
  ledger.topology.indexPage(session, {messages:[message(0), { ...message(3), id:"equal-time" }]});
  const merged = ledger.topology.recent(at(0)).edges.find(e => e.source === "message_link");
  assert.deepEqual([merged.createdAt,merged.updatedAt,merged.messageRef], [at(0),at(3),"m3"]);
  ledger.topology.indexPage(session,{messages:[message(5)]});
  await ledger.close();
  ledger = operations(path);
  assert.equal(ledger.topology.recent(at(0)).tasks[0].updatedAt, at(5));
});

test("history associations are persisted without a graph request, including after a busy maintenance pass", async t => {
  const {dir,clean} = await root();
  const path = join(dir, "operations.sqlite");
  const ledger = operations(path);
  const other = new DatabaseSync(path);
  t.after(async () => { other.close(); await ledger.close(); await clean(); });
  const at = "2026-12-12T10:00:00.000Z";
  const query = other.prepare("SELECT taskRef, updatedAt FROM session_relation_tasks WHERE sessionId=?");
  const capture = createdAt => ledger.topology.indexEvents(session, [
    {message: {role:"user", createdAt, text:"ISS-403 session://" + peer}},
  ]);
  other.exec("BEGIN IMMEDIATE");
  try {
    capture(at);
    await new Promise(resolve => setTimeout(resolve, 3500));
    assert.deepEqual(query.all(session), []);
  } finally { other.exec("ROLLBACK"); }

  // The regular maintenance interval is three seconds. No interaction with
  // the ledger or topology is needed after the external writer releases.
  const deadline = Date.now() + 8000;
  while (!query.get(session) && Date.now() < deadline)
    await new Promise(resolve => setTimeout(resolve, 400));
  assert.deepEqual(query.all(session).map(x=>[x.taskRef,x.updatedAt]), [["ISS-403",at]]);
  assert.equal(other.prepare("SELECT count(*) n FROM session_relation_edges").get().n, 1);
});

test("an old maintenance acknowledgement cannot erase newer page or stream facts", () => {
  const facts = historyFacts();
  const add = (at, ref) => {
    facts.task("ISS-403", session, at);
    facts.edge("link", "message_link", session, peer, "reference", "ISS-403", null, ref, at);
  };
  for (let n = 0; n < 1000; n++) add("2026-12-12T10:00:02.000Z", "initial");
  assert.equal(facts.size, 2);
  const old = facts.snapshot();
  add("2026-12-12T10:00:03.000Z", "latest");
  add("2026-12-12T10:00:01.000Z", "earliest");
  facts.ack(old);
  assert.equal(facts.size, 2);
  const next = facts.snapshot();
  const [edge] = next.edges.values();
  assert.equal(edge.first, "2026-12-12T10:00:01.000Z");
  assert.equal(edge.last, "2026-12-12T10:00:03.000Z");
  assert.equal(edge.ref, "latest");
  facts.ack(next);
  assert.equal(facts.snapshot(), undefined);
});
