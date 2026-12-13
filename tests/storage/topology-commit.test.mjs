import { strict as assert } from "node:assert";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { topologyStore } from "../../gateway/storage/session-topology.mjs";

const session = "codex:fixture";
const at = "2026-12-12T10:00:00Z";
const message = text => ({ role: "user", createdAt: at, text });
const target = "antigravity:01234567-0123-4567-89ab-0123456789ab";

test("a history page publishes all task memberships and links in one commit or none", t => {
  const db = new DatabaseSync(":memory:");
  t.after(() => db.close());
  db.exec("CREATE TABLE operations (reference,session_id,outcome,created,input_text,prepared_text,relation,work)");
  const store = topologyStore(db);
  const page = {
    messages: [message("ISS-10 ISS-11 " + target), message("ISS-12")],
    activities: [{ id: "tool", at, subagentLink: { targetSessionId: target } }],
  };
  db.exec(`CREATE TRIGGER fail_activity BEFORE INSERT ON session_relation_edges WHEN NEW.source='family'
    BEGIN SELECT RAISE(ABORT, 'activity rejected'); END`);
  assert.throws(() => store.indexPage(session, page), /activity rejected/);
  const count = table => db.prepare("SELECT count(*) AS n FROM " + table).get().n;
  assert.equal(count("session_relation_tasks"), 0);
  assert.equal(count("session_relation_edges"), 0);
  const events = page.messages.map(message => ({ message }));
  events.push({ activities: page.activities });
  assert.throws(() => store.indexEvents(session, events), /activity rejected/);
  assert.equal(count("session_relation_tasks"), 0);
  db.exec("DROP TRIGGER fail_activity");
  store.indexEvents(session, events);
  store.indexPage(session, page);
  assert.equal(count("session_relation_tasks"), 3);
  assert.equal(count("session_relation_edges"), 2);
});
