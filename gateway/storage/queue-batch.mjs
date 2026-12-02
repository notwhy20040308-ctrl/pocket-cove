import { sha } from "../shared/common.mjs";

const maxMessages = 8;
const maxBytes = 16 * 1024;

export function batchText(rows) {
  const refs = rows.map(row => row.reference).join("、");
  const sections = rows.map((row, index) => {
    const time = new Date(row.created).toTimeString().slice(0, 8);
    return `--- [${index + 1}/${rows.length} · ${row.reference} · ${time}] ---\n${row.prepared_text ?? row.input_text}`;
  });
  return [`合并 ${rows.length} 条排队消息：${refs}`, ...sections].join("\n\n");
}

export function queueBatches(db) {
  // Only the first operation has a native send. SQLite mirrors its receipt in
  // the same statement, including when recovery advances it after a restart.
  const shared = ["phase", "receipt", "outcome", "updated", "next_check", "late_check", "checks",
    "next_observation_at", "wait_reason", "waiting_ahead", "admission_id", "input_id", "turn_id", "queue_disposition"];
  db.exec(`CREATE INDEX IF NOT EXISTS operations_batch ON operations(coalesced_batch_id) WHERE coalesced_batch_id IS NOT NULL;
    CREATE TRIGGER IF NOT EXISTS operations_batch_receipt AFTER UPDATE OF ${shared.join(",")} ON operations
    WHEN NEW.coalesced_batch_id=NEW.operation_id AND OLD.phase!='prepared'
    BEGIN
      UPDATE operations SET ${shared.map(column => column + "=NEW." + column).join(",")}
      WHERE coalesced_batch_id=NEW.operation_id AND key!=NEW.key;
    END`);
  const prefix = db.prepare(`SELECT * FROM operations WHERE session_id=? AND phase='prepared'
    AND rowid >= (SELECT rowid FROM operations WHERE key=?) ORDER BY rowid LIMIT ?`);

  return {
    prefix(session, headKey) {
      const rows = prefix.all(session, headKey, maxMessages);
      if (rows[0]?.key !== headKey) return [];
      const head = rows[0], batch = [];
      for (const row of rows) {
        if (row.dispatch_mode !== "queue" || row.isolated || row.attachment_ids && JSON.parse(row.attachment_ids).length ||
            !row.prepared_text?.trim() || row.prepared_text.trimStart().startsWith("/") || !row.reference ||
            row.model_profile !== head.model_profile || row.native_target && row.native_target !== head.native_target ||
            row.expected_text_hash && row.expected_text_hash !== sha(row.prepared_text)) break;
        if (Buffer.byteLength(batchText([...batch, row])) > maxBytes) break;
        batch.push(row);
      }
      return batch;
    },
  };
}
