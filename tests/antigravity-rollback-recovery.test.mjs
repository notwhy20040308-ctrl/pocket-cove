import { strict as assert } from "node:assert";
import { mkdtempSync, rmSync } from "node:fs";
import { join } from "node:path";
import { tmpdir } from "node:os";
import { DatabaseSync } from "node:sqlite";
import { test } from "node:test";
import { collapseRolledBackMessages } from "../gateway/adapters/antigravity/adapter.mjs";
import { nativeHistory } from "../gateway/adapters/antigravity/native-history.mjs";

function encodeVarint(n) {
  const bytes = [];
  let v = BigInt(n);
  do {
    let b = Number(v & 0x7fn);
    v >>= 7n;
    if (v > 0n) b |= 0x80;
    bytes.push(b);
  } while (v > 0n);
  return Buffer.from(bytes);
}

function encodeFieldBytes(fieldNo, payload) {
  const buf = Buffer.isBuffer(payload) ? payload : Buffer.from(payload, "utf8");
  return Buffer.concat([encodeVarint((fieldNo << 3) | 2), encodeVarint(buf.length), buf]);
}

test("nativeHistory treats CLEARED (status=5) compacted steps as terminal instead of returning empty", () => {
  const dir = mkdtempSync(join(tmpdir(), "ag-native-cleared-"));
  const dbPath = join(dir, "cascade.db");
  const cascadeId = "11111111-2222-4333-8444-555555555555";
  try {
    const db = new DatabaseSync(dbPath);
    db.exec(`
      CREATE TABLE trajectory_meta (cascade_id TEXT);
      CREATE TABLE steps (idx INTEGER PRIMARY KEY, step_type INTEGER, status INTEGER, metadata BLOB, step_payload BLOB);
    `);
    db.prepare("INSERT INTO trajectory_meta VALUES (?)").run(cascadeId);
    const userPayload = (text) => encodeFieldBytes(19, encodeFieldBytes(2, text));
    const replyPayload = (text) => encodeFieldBytes(20, encodeFieldBytes(8, text));
    const emptyMeta = Buffer.alloc(0);
    // Compacted historical step at idx=0 has status=5 (CORTEX_STEP_STATUS_CLEARED)
    db.prepare("INSERT INTO steps VALUES (?,?,?,?,?)").run(0, 14, 5, emptyMeta, userPayload("older prompt"));
    db.prepare("INSERT INTO steps VALUES (?,?,?,?,?)").run(1, 15, 5, emptyMeta, replyPayload("older reply"));
    db.prepare("INSERT INTO steps VALUES (?,?,?,?,?)").run(2, 14, 3, emptyMeta, userPayload("latest prompt"));
    db.prepare("INSERT INTO steps VALUES (?,?,?,?,?)").run(3, 15, 3, emptyMeta, replyPayload("latest reply"));
    db.close();

    const res = nativeHistory(dbPath, cascadeId, { limit: 10, userBody: x => x.content || "" });
    assert.equal(res.messages.length, 4);
    assert.equal(res.messages[0].id, "ag-0");
    assert.equal(res.messages[3].id, "ag-3");
    assert.equal(res.messages[3].text, "latest reply");
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test("collapseRolledBackMessages prunes superseded dead-branch turns after append-only rollback", () => {
  const raw = [
    { id: "ag-26394", role: "assistant", text: "kept reply" },
    { id: "ag-26395", role: "user", text: "rolled back prompt" },
    { id: "ag-26396", role: "assistant", text: "rolled back reply" },
    { id: "ag-26395", role: "user", text: "new prompt after rollback" },
    { id: "ag-26412", role: "user", text: "follow up" },
  ];
  const offsets = [100, 200, 300, 400, 500];
  const { messages, offsets: nextOffsets } = collapseRolledBackMessages(raw, offsets);
  assert.deepEqual(messages.map(m => [m.id, m.text]), [
    ["ag-26394", "kept reply"],
    ["ag-26395", "new prompt after rollback"],
    ["ag-26412", "follow up"],
  ]);
  assert.deepEqual(nextOffsets, [100, 400, 500]);
});
