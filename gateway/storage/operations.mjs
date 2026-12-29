import { transaction } from "./transaction.mjs";
import { setTimeout as delay } from "node:timers/promises";
import { historyReceipts } from "./history-receipts.mjs";
import { backgroundCheckpoint } from "./wal-checkpoint.mjs";
import { historyFacts } from "./history-facts.mjs";
import { topologyStore } from "./session-topology.mjs";
import { DatabaseSync } from "node:sqlite";
import { randomUUID } from "node:crypto";
import { HttpError, sha } from "../shared/common.mjs";
import { classifyDeliveryReceipt, legacyDeliveryOwnerUnavailable } from "../contracts/delivery-receipt.mjs";
import { batchText, queueBatches } from "./queue-batch.mjs";

const day = 24 * 60 * 60 * 1000;
const hour = 60 * 60 * 1000;
const queueConfirmationWindowMs = 180_000;
const historyProjectionWindowMs = 120_000;
const lateReceiptIntervalMs = 60_000;
const selfHealIntervalMs = 5 * 60_000;
const preparedWaitReasons = new Set(["PROJECT_STATE_UNAVAILABLE", "WAITING_FOR_ACTIVE_TURN",
  "WAITING_FOR_QUEUE_HEAD", "WAITING_FOR_NATIVE_OWNER"]);
const lateReceiptReason = "NATIVE_INPUT_UNCONFIRMED";
const unconfirmedSteer = `dispatch_mode='steer' AND observes_ticketless_steer(session_id)
  AND (phase='dispatching' OR (phase='recorded' AND
    (outcome IN ('accepted','queued') OR (outcome='uncertain' AND wait_reason IS NULL))))
  AND submitted_at IS NOT NULL
  AND admission_id IS NULL AND input_id IS NULL AND turn_id IS NULL
  AND queue_disposition IS NULL AND json_extract(receipt,'$.ticket') IS NULL`;
const definiteRejectionReceiptSql = `admission_id IS NULL AND input_id IS NULL AND turn_id IS NULL
  AND history_visible_at IS NULL AND receipt IS NOT NULL AND json_valid(receipt)
  AND json_extract(receipt, '$.ticket') IS NULL
  AND ((CAST(json_extract(receipt, '$.status') AS INTEGER) = 422
    AND json_extract(receipt, '$.error') = '${legacyDeliveryOwnerUnavailable}')
    OR json_extract(receipt, '$.error') = 'SESSION_READ_ONLY')`;
const terminal = new Set(["completed", "rejected"]);
const statuses = { accepted: "waiting", queued: "waiting", applied: "running",
  completed: "final", uncertain: "waiting", rejected: "error" };
const failure = "DELIVERY_UNCERTAIN";
const uncertainMessage = "上次提交结果待核对，请查看原会话";

function parseReceiptJson(text) {
  if (!text) return {};
  try {
    const parsed = JSON.parse(text);
    return parsed && typeof parsed === "object" ? parsed : {};
  } catch {
    return {};
  }
}

function provenanceTuple(row, fallbackAt) {
  if (!row?.session_id || !row?.operation_id) return null;
  const saved = parseReceiptJson(row.receipt);
  const outcome = row.outcome ?? (row.phase === "prepared" ? "accepted" : "uncertain");
  const reasonCode = saved.error ?? (row.queue_disposition === "expired" ? failure : null);
  const hasNativeIdentity = Boolean(row.admission_id || row.input_id || row.turn_id || row.history_visible_at != null);
  const nativeAcceptedFlag = Boolean(saved.nativeAccepted || saved.idleAdmissionConfirmed || hasNativeIdentity);
  const preDeliveryRejected = outcome === "rejected" && !nativeAcceptedFlag && reasonCode !== "NATIVE_TURN_FAILED" ? 1 : 0;
  const hasNativeDelivery = nativeAcceptedFlag || reasonCode === "NATIVE_TURN_FAILED" || outcome === "applied" || outcome === "completed" ? 1 : 0;
  const hasNativeExecution = Boolean(
    row.input_id || row.turn_id || row.history_visible_at != null || (outcome === "completed" && !saved.error),
  );
  const nativeConfirmed = outcome !== "rejected" && outcome !== "uncertain" && hasNativeExecution &&
    (outcome === "applied" || outcome === "completed" || Boolean(row.turn_id) || Boolean(row.input_id) || row.history_visible_at != null)
    ? 1 : 0;
  const rawText = row.input_text ?? row.prepared_text;
  const textSha256 = typeof rawText === "string" && rawText.trim() ? sha(rawText.trim()) : null;
  return {
    session_id: row.session_id,
    operation_id: row.operation_id,
    created: row.created ?? fallbackAt,
    updated: row.updated ?? row.created ?? fallbackAt,
    outcome,
    reason_code: reasonCode,
    has_native_delivery: hasNativeDelivery,
    native_confirmed: nativeConfirmed,
    pre_delivery_rejected: preDeliveryRejected,
    admission_id: row.admission_id ?? null,
    input_id: row.input_id ?? null,
    turn_id: row.turn_id ?? null,
    history_visible_at: row.history_visible_at ?? null,
    text_sha256: textSha256,
  };
}

function upsertProvenanceStmt(db) {
  return db.prepare(`INSERT INTO session_operation_provenance (
    session_id, operation_id, created, updated, outcome, reason_code,
    has_native_delivery, native_confirmed, pre_delivery_rejected,
    admission_id, input_id, turn_id, history_visible_at, text_sha256
  ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)
  ON CONFLICT(session_id, operation_id) DO UPDATE SET
    updated=MAX(excluded.updated, session_operation_provenance.updated),
    outcome=excluded.outcome,
    reason_code=excluded.reason_code,
    has_native_delivery=MAX(excluded.has_native_delivery, session_operation_provenance.has_native_delivery),
    native_confirmed=MAX(excluded.native_confirmed, session_operation_provenance.native_confirmed),
    pre_delivery_rejected=CASE
      WHEN MAX(excluded.has_native_delivery, session_operation_provenance.has_native_delivery)=1 THEN 0
      ELSE excluded.pre_delivery_rejected
    END,
    admission_id=coalesce(excluded.admission_id, session_operation_provenance.admission_id),
    input_id=coalesce(excluded.input_id, session_operation_provenance.input_id),
    turn_id=coalesce(excluded.turn_id, session_operation_provenance.turn_id),
    history_visible_at=coalesce(excluded.history_visible_at, session_operation_provenance.history_visible_at),
    text_sha256=coalesce(excluded.text_sha256, session_operation_provenance.text_sha256)`);
}

function writeProvenance(stmt, row, fallbackAt) {
  const item = provenanceTuple(row, fallbackAt);
  if (!item) return;
  stmt.run(
    item.session_id, item.operation_id, item.created, item.updated, item.outcome, item.reason_code,
    item.has_native_delivery, item.native_confirmed, item.pre_delivery_rejected,
    item.admission_id, item.input_id, item.turn_id, item.history_visible_at, item.text_sha256,
  );
}

function isDefiniteRejectionError(error) {
  return error instanceof HttpError && (error.code === "SESSION_READ_ONLY" ||
    error.status === 422 && error.code === legacyDeliveryOwnerUnavailable);
}

function selfHealStatements(db) {
  const historyCompletion = `outcome='completed', phase='recorded', next_check=NULL, late_check=NULL,
    next_observation_at=NULL, wait_reason=NULL, waiting_ahead=NULL,
    queue_disposition=CASE WHEN dispatch_mode='queue' THEN 'consumed' ELSE queue_disposition END,
    receipt=json_remove(coalesce(receipt,'{}'), '$.error', '$.message', '$.status', '$.ok', '$.queued', '$.startUnconfirmed', '$.terminalTracking')`;
  return {
    candidates: db.prepare(`SELECT key, session_id, operation_id, reference, coalesced_batch_id, outcome, dispatch_mode, history_visible_at,
      CASE
        WHEN history_visible_at IS NOT NULL THEN 'history'
        WHEN outcome='uncertain' AND (${definiteRejectionReceiptSql}) THEN 'definite_reject'
        ELSE 'expired'
      END AS heal_kind
      FROM operations
      WHERE phase IS NOT 'prepared' AND outcome IN ('accepted', 'queued', 'uncertain')
        AND (
          (history_visible_at IS NOT NULL AND (
            ((outcome='uncertain' OR (phase='dispatching' AND receipt IS NULL)) AND next_check IS NULL AND late_check IS NULL)
            OR coalesce(updated, created) <= CASE WHEN dispatch_mode='steer' THEN ?2 ELSE ?1 END
          ))
          OR (outcome='uncertain' AND (${definiteRejectionReceiptSql}))
          OR (outcome='uncertain' AND history_visible_at IS NULL AND receipt IS NOT NULL
            AND coalesce(updated, created) <= CASE WHEN dispatch_mode='steer' THEN ?2 ELSE ?1 END)
          OR (outcome IN ('accepted', 'queued') AND history_visible_at IS NULL AND receipt IS NOT NULL
            AND coalesce(updated, created) <= ?1)
        )`),
    completeHistory: db.prepare(`UPDATE operations SET ${historyCompletion}, updated=?2
      WHERE key=?1 AND phase IS NOT 'prepared' AND outcome IN ('accepted','queued','uncertain')`),
    completeBatchFromHistory: db.prepare(`UPDATE operations SET ${historyCompletion}, updated=?4
      WHERE session_id=?1 AND (key=?2 OR coalesced_batch_id=?3)
        AND phase IS NOT 'prepared' AND (outcome='uncertain' OR (phase='dispatching' AND receipt IS NULL))
        AND next_check IS NULL AND late_check IS NULL`),
    rejectDefinite: db.prepare(`UPDATE operations SET outcome='rejected', phase='recorded', updated=?2, next_check=NULL, late_check=NULL,
      next_observation_at=NULL, wait_reason=NULL, waiting_ahead=NULL,
      queue_disposition=coalesce(queue_disposition, 'rejected')
      WHERE key=?1 AND phase IS NOT 'prepared' AND outcome='uncertain'`),
    retireExpired: db.prepare(`UPDATE operations SET outcome='rejected', phase='recorded', updated=?2, next_check=NULL, late_check=NULL,
      next_observation_at=NULL, wait_reason=NULL, waiting_ahead=NULL,
      queue_disposition=CASE WHEN queue_disposition IS NULL OR queue_disposition IN ('awaiting_native', 'native_queued') THEN 'expired' ELSE queue_disposition END
      WHERE key=?1 AND phase IS NOT 'prepared' AND outcome IN ('accepted', 'queued', 'uncertain')`),
  };
}

function applySelfHealRows(stmts, rows, at, onHeal) {
  let healed = 0;
  for (const row of rows) {
    const result = row.heal_kind === "history"
      ? stmts.completeHistory.run(row.key, at)
      : row.heal_kind === "definite_reject"
        ? stmts.rejectDefinite.run(row.key, at)
        : stmts.retireExpired.run(row.key, at);
    if (result.changes) {
      healed++;
      onHeal?.(row, at);
    }
  }
  return healed;
}

export const validOperationId = (value) => typeof value === "string" && /^[A-Za-z0-9_-]{1,128}$/.test(value);

const writeWaitMs = 100;
const busy = error => (error.errcode & 255) === 5;
function nonblocking(db, fn) {
  db.exec("PRAGMA busy_timeout=0");
  try { return fn(); }
  finally { db.exec("PRAGMA busy_timeout=" + writeWaitMs); }
}

// Yield between attempts instead of blocking the HTTP event loop inside SQLite.
// Only the supplied synchronous operation is retried, never its returned promise.
async function withWriteBudget(attempt, canRetry) {
  const until = performance.now() + writeWaitMs;
  for (let pause = 8; ; pause *= 2) {
    try { return attempt(); }
    catch (error) {
      const left = until - performance.now();
      if (!canRetry(error) || left <= 0) throw error;
      await delay(Math.min(left, pause));
    }
  }
}

export function admitSubmission(start) {
  return withWriteBudget(() => ({ submission: start() }), error => error.admissionBusy === true);
}

function open(file, clock, observesTicketlessSteer) {
  const db = new DatabaseSync(file);
  try {
    db.function("observes_ticketless_steer", { deterministic: true }, session => Number(observesTicketlessSteer(session)));
    db.exec("PRAGMA journal_mode=WAL; PRAGMA synchronous=FULL; PRAGMA busy_timeout=" + writeWaitMs);
    transaction(db, () => {
      db.exec("CREATE TABLE IF NOT EXISTS operations (key TEXT PRIMARY KEY, fingerprint TEXT NOT NULL, created INTEGER NOT NULL, receipt TEXT)");
      const columns = new Set(db.prepare("PRAGMA table_info(operations)").all().map(({ name }) => name));
      for (const [name, type] of [["operation_id", "TEXT"], ["session_id", "TEXT"], ["updated", "INTEGER"], ["outcome", "TEXT"], ["reference", "TEXT"], ["work", "TEXT"], ["next_check", "INTEGER"], ["checks", "INTEGER"], ["phase", "TEXT"], ["prepared_text", "TEXT"], ["attachment_ids", "TEXT"], ["expected_text_hash", "TEXT"], ["dispatch_mode", "TEXT"], ["model_profile", "TEXT"], ["input_text", "TEXT"], ["wait_reason", "TEXT"], ["waiting_ahead", "TEXT"], ["submitted_at", "INTEGER"], ["observation_offset", "INTEGER"], ["late_check", "INTEGER"], ["admission_id", "TEXT"], ["input_id", "TEXT"], ["turn_id", "TEXT"], ["queue_disposition", "TEXT"], ["next_observation_at", "INTEGER"], ["native_target", "TEXT"], ["coalesced_batch_id", "TEXT"], ["isolated", "INTEGER"]]) {
        if (!columns.has(name)) db.exec("ALTER TABLE operations ADD COLUMN " + name + " " + type);
      }
      if (!columns.has("relation")) db.exec("ALTER TABLE operations ADD COLUMN relation TEXT");
      if (!columns.has("history_visible_at")) db.exec("ALTER TABLE operations ADD COLUMN history_visible_at INTEGER");
      if (!columns.has("requested_mode")) db.exec("ALTER TABLE operations ADD COLUMN requested_mode TEXT");
      if (!columns.has("fallback_to_queue")) db.exec("ALTER TABLE operations ADD COLUMN fallback_to_queue INTEGER");
      if (!columns.has("fallback_reason")) db.exec("ALTER TABLE operations ADD COLUMN fallback_reason TEXT");
      db.exec("CREATE TABLE IF NOT EXISTS operation_serial (id INTEGER PRIMARY KEY CHECK (id=1), value INTEGER NOT NULL)");
      db.exec("INSERT OR IGNORE INTO operation_serial VALUES(1,0)");
      db.exec("CREATE TABLE IF NOT EXISTS provenance_meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)");
      db.exec(`CREATE TABLE IF NOT EXISTS session_operation_provenance (
        session_id TEXT NOT NULL,
        operation_id TEXT NOT NULL,
        created INTEGER NOT NULL,
        updated INTEGER NOT NULL,
        outcome TEXT,
        reason_code TEXT,
        has_native_delivery INTEGER NOT NULL DEFAULT 0,
        native_confirmed INTEGER NOT NULL DEFAULT 0,
        pre_delivery_rejected INTEGER NOT NULL DEFAULT 0,
        admission_id TEXT,
        input_id TEXT,
        turn_id TEXT,
        history_visible_at INTEGER,
        text_sha256 TEXT,
        PRIMARY KEY (session_id, operation_id)
      )`);
      db.exec("CREATE INDEX IF NOT EXISTS session_op_prov_session ON session_operation_provenance(session_id, created ASC, operation_id ASC)");
      db.exec("CREATE UNIQUE INDEX IF NOT EXISTS operations_reference ON operations(reference)");
      db.exec("CREATE INDEX IF NOT EXISTS operations_prepared ON operations(created) WHERE phase='prepared'");
      db.exec("CREATE INDEX IF NOT EXISTS operations_check ON operations(next_check) WHERE next_check IS NOT NULL");
      db.exec("CREATE INDEX IF NOT EXISTS operations_late_check ON operations(late_check) WHERE late_check IS NOT NULL");
      db.exec("CREATE INDEX IF NOT EXISTS operations_session ON operations(session_id, updated DESC, operation_id DESC)");
      db.exec("CREATE INDEX IF NOT EXISTS operations_terminal ON operations(updated) WHERE outcome IN ('completed','rejected')");
      db.exec("CREATE INDEX IF NOT EXISTS operations_awaiting_native ON operations(submitted_at, updated) WHERE dispatch_mode='queue' AND queue_disposition='awaiting_native' AND next_check IS NULL");
      const at = clock();
      if (!db.prepare("SELECT value FROM provenance_meta WHERE key='tracking_since'").get()) {
        const serialVal = db.prepare("SELECT value FROM operation_serial WHERE id=1").get()?.value ?? 0;
        const opCount = db.prepare("SELECT COUNT(*) AS n FROM operations").get()?.n ?? 0;
        const trackingSince = serialVal === 0 && opCount === 0 ? 0 : at;
        db.prepare("INSERT OR IGNORE INTO provenance_meta VALUES('tracking_since', ?)").run(String(trackingSince));
      }
      const backfillProv = upsertProvenanceStmt(db);
      for (const existingRow of db.prepare("SELECT * FROM operations WHERE session_id IS NOT NULL AND operation_id IS NOT NULL").all()) {
        writeProvenance(backfillProv, existingRow, at);
      }
      db.prepare(`UPDATE operations SET outcome='rejected', phase='recorded', prepared_text=NULL, next_check=NULL, receipt=?
        WHERE dispatch_mode='steer' AND phase='prepared'`)
        .run(JSON.stringify({ status: 409, error: "TURN_CHANGED", message: "网关已重启，请核对原轮后再发送" }));
      const startupHeal = selfHealStatements(db);
      applySelfHealRows(startupHeal, startupHeal.candidates.all(at - day, at - hour), at);
      for (const healedRow of db.prepare("SELECT * FROM operations WHERE session_id IS NOT NULL AND operation_id IS NOT NULL").all()) {
        writeProvenance(backfillProv, healedRow, at);
      }
      // Pause background polling on steer rows between 1h and 24h old while preserving idempotency.
      db.prepare(`UPDATE operations SET next_check=NULL, next_observation_at=NULL,
        receipt=CASE WHEN receipt IS NOT NULL AND json_valid(receipt) THEN json_set(receipt,'$.terminalTracking','paused') ELSE receipt END
        WHERE phase='recorded' AND next_check IS NOT NULL AND NOT (${unconfirmedSteer})
          AND dispatch_mode='steer' AND outcome IN ('accepted','queued') AND coalesce(updated, created) <= ?`)
        .run(at - hour);
      db.prepare(`UPDATE operations SET next_check=?, next_observation_at=?
        WHERE ${unconfirmedSteer} AND next_check IS NULL
          AND json_extract(receipt,'$.terminalTracking')='paused'`).run(at, at);
    });
    return db;
  } catch (error) {
    db.close();
    throw error;
  }
}

function conflict() {
  return new HttpError(409, "OP_CONFLICT", "该操作编号已用于另一条消息");
}

function nativeIdentity(value) {
  const identity = {};
  for (const key of ["admissionId", "inputId", "turnId"]) {
    if (typeof value?.[key] === "string" && value[key]) identity[key] = value[key];
  }
  return identity;
}

function storedIdentity(row) {
  return nativeIdentity({ admissionId: row.admission_id, inputId: row.input_id, turnId: row.turn_id });
}

function unresolvedInlineStart(row, at) {
  if (row.dispatch_mode !== "steer" || row.phase !== "recorded" || row.outcome !== "queued" ||
      !row.admission_id || row.input_id || row.turn_id || row.history_visible_at != null ||
      row.submitted_at == null || at - row.submitted_at < queueConfirmationWindowMs) return false;
  const saved = JSON.parse(row.receipt ?? "{}");
  return saved.startUnconfirmed === true && saved.ticket === row.admission_id;
}

function tracksNativeAdmission(row) {
  return row.next_check != null && row.dispatch_mode !== "steer" && ["accepted", "queued"].includes(row.outcome) &&
    ["accepted", "native_queued"].includes(row.queue_disposition) && row.admission_id && !row.input_id && !row.turn_id;
}

function defaultQueueDisposition(identity, outcome, previous) {
  if (previous && previous !== "native_queued") return previous;
  if (!identity.admissionId?.trim()) return;
  if (outcome === "applied" || outcome === "completed") return previous === "native_queued" ? "consumed" : undefined;
  if ((outcome === "queued" || outcome === "accepted") && !identity.inputId && !identity.turnId) return "native_queued";
}

function recallInput(row) {
  if (!row?.operation_id) return;
  const text = row.input_text ?? row.prepared_text ?? "";
  const attachmentIds = row.attachment_ids ? JSON.parse(row.attachment_ids) : [];
  if (!text.trim() && !attachmentIds.length) return;
  return { operationId: row.operation_id, reference: row.reference ?? undefined, text, attachmentIds };
}

const fallbackEligibleCodes = new Set(["TURN_CHANGED", "TURN_IDLE", "STEER_UNAVAILABLE", "TURN_SYNCING"]);

export function isPreDeliveryFallbackRejection(error, { duringDispatch = false, codes = fallbackEligibleCodes } = {}) {
  if (!(error instanceof HttpError) || error.status !== 409 || !codes.has(error.code) || error.deliveryRejected === false) {
    return false;
  }
  return duringDispatch ? error.deliveryRejected === true : true;
}

function receiptView(row, attempt, id, { includeText = false } = {}) {
  const saved = row.receipt ? JSON.parse(row.receipt) : {};
  const state = row.receipt ? row.outcome ?? (saved.error ? "uncertain" : "queued")
    : row.phase === "prepared" ? "accepted" : attempt;
  const ticket = typeof saved.ticket === "string" ? saved.ticket : undefined;
  const rejected = saved.error === "SESSION_READ_ONLY" ? "READ_ONLY"
    : saved.error ?? (row.queue_disposition === "expired" ? failure : undefined);
  const waitingForProject = state === "accepted" && row.phase === "prepared" && row.checks > 0;
  const reasonCode = state === "uncertain" ? failure : state === "rejected" ? rejected
    : waitingForProject ? row.wait_reason ?? (row.dispatch_mode === "queue" ? "WAITING_FOR_ACTIVE_TURN" : "PROJECT_STATE_UNAVAILABLE") : undefined;
  const requestedMode = row.requested_mode ?? row.dispatch_mode;
  const effectiveMode = row.dispatch_mode;
  const showEffective = Boolean(row.fallback_to_queue || row.fallback_reason || (requestedMode && effectiveMode && requestedMode !== effectiveMode));
  const original = includeText ? (row.input_text ?? row.prepared_text) : undefined;
  const historyVisibleAt = row.history_visible_at != null ? new Date(row.history_visible_at).toISOString() : undefined;
  const nativeAccepted = Boolean(
    saved.nativeAccepted || saved.idleAdmissionConfirmed ||
    row.admission_id || row.input_id || row.turn_id || row.history_visible_at != null
  );
  const lateConfirmed = ["applied", "completed"].includes(state) &&
    (saved.lateObservation === true || row.history_visible_at != null);
  const classified = classifyDeliveryReceipt({
    receiptState: state, reasonCode,
    admissionId: row.admission_id, inputId: row.input_id, turnId: row.turn_id, historyVisibleAt,
  });
  return {
    operationId: row.operation_id ?? id, sessionId: row.session_id,
    ...(row.reference ? { reference: row.reference } : {}),
    ...(requestedMode ? { requestedMode } : {}),
    ...(showEffective && effectiveMode ? { effectiveMode } : {}),
    ...(row.fallback_reason ? { fallbackReason: row.fallback_reason } : {}),
    ...(row.work ? { work: JSON.parse(row.work) } : {}),
    ...(saved.turnOutcome ? { turnOutcome: saved.turnOutcome } : {}),
    ...(saved.startUnconfirmed && ["queued", "uncertain"].includes(state) ? { startup: "unconfirmed" } : {}),
    ...(saved.terminalTracking && state === "applied" ? { terminalTracking: saved.terminalTracking } : {}),
    ...(saved.result ? { result: saved.result } : {}),
    state, receiptState: state, status: statuses[state],
    ...classified,
    ...(nativeAccepted ? { nativeAccepted: true } : {}),
    ...(lateConfirmed ? { lateConfirmed: true } : {}),
    ...(historyVisibleAt ? { historyVisibleAt } : {}),
    createdAt: new Date(row.created).toISOString(),
    updatedAt: new Date(row.updated ?? row.created).toISOString(),
    ...(ticket ? { nativeRef: ticket, ticket } : {}),
    ...(saved.messageId ? { messageId: saved.messageId } : {}),
    ...(reasonCode ? { reasonCode } : {}),
    ...(state === "rejected" && typeof saved.message === "string" && saved.message ? { errorMessage: saved.message } : {}),
    ...(saved.errorDetail ? { errorDetail: saved.errorDetail } : {}),
    ...(row.wait_reason ? { waitReason: row.wait_reason } : {}),
    ...(row.waiting_ahead ? { waitingAhead: row.waiting_ahead } : {}),
    ...storedIdentity(row),
    ...(row.coalesced_batch_id ? { coalescedBatchId: row.coalesced_batch_id } : {}),
    ...(row.queue_disposition || saved.queueDisposition
      ? { queueDisposition: row.queue_disposition ?? saved.queueDisposition } : {}),
    ...(row.next_observation_at != null && (row.next_check != null || row.late_check != null)
      ? { nextObservationAt: new Date(row.next_observation_at).toISOString() } : {}),
    ...(includeText && typeof original === "string" ? { text: original } : {}),
    ...(includeText && row.attachment_ids ? { attachmentIds: JSON.parse(row.attachment_ids) } : {}),
  };
}

export function operations(file, clock = Date.now, { prefixes, observesTicketlessSteer = () => false } = {}) {
  const db = open(file, clock, observesTicketlessSteer);
  const history = historyFacts();
  const checkpoint = backgroundCheckpoint(db, file, "operations", history);
  const topology = topologyStore(db, checkpoint.schedule, history, prefixes);
  const bindRelation = db.prepare("UPDATE operations SET relation=? WHERE key=?");
  const batches = queueBatches(db);
  const nativeOperation = "(coalesced_batch_id IS NULL OR coalesced_batch_id=operation_id)";
  const read = db.prepare(`SELECT *, (${unconfirmedSteer}) AS unconfirmed_steer FROM operations WHERE key=?`);
  const confirmQueuePresence = db.prepare("UPDATE operations SET updated=? WHERE key=?");
  const byReference = db.prepare("SELECT * FROM operations WHERE reference=?");
  const nextReference = db.prepare("UPDATE operation_serial SET value=value+1 WHERE id=1 RETURNING value");
  const allocate = () => "P-" + nextReference.get().value.toString(36).toUpperCase();
  const due = db.prepare(`SELECT *, (${unconfirmedSteer}) AS unconfirmed_steer
    FROM operations WHERE ${nativeOperation} AND next_check<=? AND phase IS NOT 'prepared' ORDER BY next_check LIMIT ?`);
  const lateDue = db.prepare(`SELECT * FROM operations WHERE ${nativeOperation} AND late_check<=? AND outcome IN ('uncertain','applied') ORDER BY late_check LIMIT 1`);
  const healStmts = selfHealStatements(db);
  db.prepare(`UPDATE operations SET late_check=?1 WHERE outcome='uncertain'
    AND wait_reason='${lateReceiptReason}' AND next_check IS NULL AND late_check IS NULL
    AND updated > CASE WHEN dispatch_mode='steer' THEN ?3 ELSE ?2 END
    AND coalesce(json_extract(receipt,'$.queueDisposition'),'')!='skipped'`).run(clock(), clock() - day, clock() - hour);
  db.exec(`UPDATE operations SET next_observation_at=coalesce(next_check,late_check)
    WHERE phase IS NOT 'prepared' AND next_observation_at IS NULL
      AND (next_check IS NOT NULL OR late_check IS NOT NULL)`);
  const priorQueued = db.prepare(`SELECT reference,operation_id FROM operations
    WHERE session_id=? AND dispatch_mode='queue' AND rowid < (SELECT rowid FROM operations WHERE key=?)
    AND (phase='prepared' OR (outcome IN ('accepted','queued')
      AND coalesce(queue_disposition,
        CASE WHEN wait_reason='${lateReceiptReason}' THEN 'released'
             WHEN phase='dispatching' OR outcome='accepted' OR wait_reason='WAITING_FOR_NATIVE_CONFIRMATION' THEN 'awaiting_native'
             WHEN outcome='queued' AND next_check IS NOT NULL THEN 'awaiting_native' END)='awaiting_native'))
    ORDER BY rowid LIMIT 1`);
  const staleAwaitingNative = db.prepare(`SELECT session_id,operation_id FROM operations
    WHERE dispatch_mode='queue' AND outcome IN ('accepted','queued','uncertain')
    AND ${nativeOperation} AND queue_disposition='awaiting_native' AND next_check IS NULL
    AND coalesce(submitted_at,updated)<=? ORDER BY submitted_at LIMIT ?`);
  // Older default sends persisted the native admission alone. Explicit queue dispositions still apply.
  const cancelableNative = `(dispatch_mode IS NULL OR dispatch_mode='queue') AND phase='recorded'
    AND coalesce(queue_disposition,json_extract(receipt,'$.queueDisposition'),'native_queued')='native_queued'
    AND trim(admission_id)!='' AND input_id IS NULL AND turn_id IS NULL AND coalesced_batch_id IS NULL
    AND history_visible_at IS NULL AND outcome IN ('accepted','queued')`;
  const cancelableAdmission = db.prepare(`SELECT admission_id FROM operations WHERE session_id=? AND key=? AND ${cancelableNative}`);
  const hasQueuedForSession = db.prepare(`SELECT 1 FROM operations WHERE session_id=?
    AND ((dispatch_mode='queue' AND phase='prepared') OR (? AND ${cancelableNative})) LIMIT 1`);
  const queuedForSession = db.prepare("SELECT key FROM operations WHERE session_id=? AND dispatch_mode='queue' AND phase='prepared' ORDER BY created,rowid");
  const latestByTurn = db.prepare(`SELECT * FROM operations WHERE session_id=? AND turn_id=?
    AND outcome IN ('applied','queued','completed','accepted') ORDER BY created DESC,rowid DESC LIMIT 1`);
  const prepared = db.prepare("SELECT * FROM operations WHERE phase='prepared' AND dispatch_mode IS NOT 'steer' AND (next_check IS NULL OR next_check<=?) ORDER BY created,rowid LIMIT ?");
  const reschedule = db.prepare("UPDATE operations SET next_check=?1,next_observation_at=?1,checks=coalesce(checks,0)+1 WHERE key=?2");
  const schedulePrepared = db.prepare("UPDATE operations SET next_check=?,checks=coalesce(checks,0)+1,wait_reason=?,waiting_ahead=? WHERE key=? AND phase='prepared'");
  const deferPrepared = (row, at, reason = "INPUT_RECOVERY_MISMATCH", ahead = null) =>
    schedulePrepared.run(at + Math.min(30000, 1000 * 2 ** Math.min(row.checks ?? 0, 5)), reason, ahead, row.key);
  const wakeBlocked = db.prepare("UPDATE operations SET next_check=?,checks=0,wait_reason=NULL,waiting_ahead=NULL WHERE session_id=? AND phase='prepared' AND waiting_ahead=?");
  const batchMembers = db.prepare("SELECT operation_id,reference,input_text,prepared_text,attachment_ids,created FROM operations WHERE coalesced_batch_id=? ORDER BY rowid");
  const wake = (row, at) => {
    touchWake();
    const members = row.coalesced_batch_id ? batchMembers.all(row.coalesced_batch_id) : [row];
    for (const member of members) wakeBlocked.run(at, row.session_id, member.reference ?? row.operation_id);
  };
  const blockedSuccessor = db.prepare("SELECT 1 FROM operations WHERE session_id=? AND phase='prepared' AND waiting_ahead=? LIMIT 1");
  const scheduleLateCheck = db.prepare("UPDATE operations SET late_check=?1,next_observation_at=?1 WHERE key=?2");
  const pauseLateTerminalCheck = db.prepare("UPDATE operations SET late_check=NULL,next_observation_at=NULL,receipt=json_set(receipt,'$.terminalTracking','paused') WHERE key=?");
  const pauseTerminalCheck = db.prepare("UPDATE operations SET next_check=NULL,next_observation_at=NULL,receipt=json_set(receipt,'$.terminalTracking','paused') WHERE key=?");
  const pauseObservationCheck = db.prepare(`UPDATE operations SET next_check=NULL, next_observation_at=NULL,
    receipt=CASE WHEN receipt IS NOT NULL AND json_valid(receipt) THEN json_set(receipt,'$.terminalTracking','paused') ELSE receipt END
    WHERE key=?`);
  const dataVersionQuery = db.prepare("PRAGMA data_version");
  const nextScheduledDue = db.prepare(`SELECT MIN(ts) AS ts FROM (
    SELECT MIN(coalesce(next_check, 0)) AS ts FROM operations WHERE phase='prepared' AND dispatch_mode IS NOT 'steer' AND prepared_text IS NOT NULL
    UNION ALL
    SELECT MIN(next_check) AS ts FROM operations WHERE ${nativeOperation} AND next_check IS NOT NULL AND phase IS NOT 'prepared'
    UNION ALL
    SELECT MIN(late_check) AS ts FROM operations WHERE ${nativeOperation} AND late_check IS NOT NULL AND outcome IN ('uncertain','applied')
    UNION ALL
    SELECT MIN(coalesce(submitted_at, updated)) + ${queueConfirmationWindowMs} AS ts FROM operations
      WHERE dispatch_mode='queue' AND outcome IN ('accepted','queued','uncertain')
        AND ${nativeOperation} AND queue_disposition='awaiting_native' AND next_check IS NULL
  ) WHERE ts IS NOT NULL`);
  let nextWakeAt = 0;
  let lastWakeDataVersion = dataVersionQuery.get().data_version;
  let staleUnsettledUntil = 0;
  const touchWake = () => { nextWakeAt = 0; checkpoint.schedule(); };
  const reconciled = db.prepare(`UPDATE operations SET receipt=?1,outcome=?2,updated=?3,next_check=?4,late_check=?5,
    next_observation_at=coalesce(?4,?5),admission_id=?6,input_id=?7,turn_id=?8,queue_disposition=?9,phase='recorded',
    wait_reason=NULL,waiting_ahead=NULL WHERE key=?10`);
  const oldReference = db.prepare("UPDATE operations SET reference=? WHERE key=? AND reference IS NULL");
  const claim = db.prepare(`INSERT INTO operations
    (key,fingerprint,created,operation_id,session_id,updated,outcome,reference,work,phase,prepared_text,attachment_ids,expected_text_hash,dispatch_mode,requested_mode,fallback_to_queue,model_profile,input_text,isolated) VALUES(?,?,?,?,?,?,'accepted',?,?,'prepared',?,?,?,?,?,?,?,?,?)`);
  const transitionToQueue = db.prepare(`UPDATE operations
    SET dispatch_mode='queue', fallback_reason=?1, phase='prepared',
        prepared_text=coalesce(prepared_text, input_text), outcome='accepted',
        receipt=NULL, next_check=?2, next_observation_at=NULL, submitted_at=NULL,
        observation_offset=NULL, checks=0, wait_reason=NULL, waiting_ahead=NULL,
        queue_disposition=NULL, coalesced_batch_id=NULL, expected_text_hash=?3, updated=?2
    WHERE key=?4 AND phase IN ('prepared','dispatching')
      AND admission_id IS NULL AND input_id IS NULL AND turn_id IS NULL`);
  const associate = db.prepare("UPDATE operations SET operation_id=?,session_id=?,updated=coalesce(updated,created) WHERE key=? AND session_id IS NULL");
  const pinTarget = db.prepare(`UPDATE operations SET native_target=?1 WHERE key=?2 AND phase='prepared'
    AND (native_target IS NULL OR native_target=?1)`);
  const pinExpectedText = db.prepare(`UPDATE operations SET expected_text_hash=?1 WHERE key=?2 AND phase='prepared'
    AND (expected_text_hash IS NULL OR expected_text_hash=?1)`);
  const beginDelivery = db.prepare(`UPDATE operations SET phase='dispatching',input_text=coalesce(input_text,prepared_text),
    prepared_text=NULL,next_check=?1,next_observation_at=?1,submitted_at=?2,observation_offset=?3,checks=0,
    wait_reason=NULL,waiting_ahead=NULL,queue_disposition=CASE WHEN dispatch_mode='queue' THEN 'awaiting_native' END,
    expected_text_hash=coalesce(?5,expected_text_hash),coalesced_batch_id=?6,native_target=coalesce(native_target,?7)
    WHERE key=?4 AND phase='prepared'`);
  const cancel = db.prepare("UPDATE operations SET receipt=?,outcome='rejected',updated=?,next_check=NULL,next_observation_at=NULL,phase='recorded',input_text=coalesce(input_text,prepared_text),prepared_text=NULL,wait_reason=NULL,waiting_ahead=NULL,queue_disposition='cancelled' WHERE key=? AND phase='prepared'");
  const cancelAdmitted = db.prepare(`UPDATE operations SET receipt=?,outcome='rejected',updated=?,next_check=NULL,late_check=NULL,
    next_observation_at=NULL,wait_reason=NULL,waiting_ahead=NULL,queue_disposition='cancelled'
    WHERE key=? AND admission_id=? AND ${cancelableNative}`);
  const waitingForNative = db.prepare("UPDATE operations SET wait_reason='WAITING_FOR_NATIVE_CONFIRMATION' WHERE key=?");
  const markUncertain = db.prepare(`UPDATE operations SET receipt=?1,outcome='uncertain',updated=?2,phase='recorded',
    next_check=NULL,late_check=?3,next_observation_at=?3,wait_reason='${lateReceiptReason}',
    waiting_ahead=NULL,queue_disposition=?4 WHERE key=?5`);
  const upsertProvenance = upsertProvenanceStmt(db);
  const trackingSinceMs = Number(db.prepare("SELECT value FROM provenance_meta WHERE key='tracking_since'").get()?.value ?? 0);
  const syncProvenanceKey = (key, at = clock()) => {
    const row = read.get(key);
    if (row) writeProvenance(upsertProvenance, row, at);
  };
  const expiringRows = db.prepare(`SELECT * FROM operations
    WHERE (updated<=?1 AND outcome IN ('completed','rejected'))
       OR (dispatch_mode='steer' AND outcome='applied' AND updated<=?1)`);
  const save = db.prepare(`UPDATE operations SET receipt=?1,outcome=?2,updated=?3,next_check=?4,
    next_observation_at=?4,admission_id=coalesce(?5,admission_id),input_id=coalesce(?6,input_id),
    turn_id=coalesce(?7,turn_id),queue_disposition=coalesce(?8,queue_disposition),phase='recorded' WHERE key=?9`);
  function finish(detail, outcome, at, nextCheck, key, identity = {}, queueDisposition) {
    touchWake();
    save.run(detail, outcome, at, nextCheck, identity.admissionId ?? null,
      identity.inputId ?? null, identity.turnId ?? null, queueDisposition ?? null, key);
    syncProvenanceKey(key, at);
  }
  const remove = db.prepare("DELETE FROM operations WHERE key=?");
  const expire = db.prepare("DELETE FROM operations WHERE updated<=? AND outcome IN ('completed','rejected')");
  const expireSteering = db.prepare("DELETE FROM operations WHERE dispatch_mode='steer' AND outcome='applied' AND updated<=?");
  const recent = db.prepare(`SELECT * FROM operations WHERE session_id=?
    AND (outcome IS NULL OR NOT (outcome IN ('completed','rejected')
      OR (dispatch_mode IS 'steer' AND outcome='applied')) OR coalesce(updated,created)>?)
    ORDER BY updated DESC,operation_id DESC LIMIT ?`);
  const releasedQueue = `dispatch_mode='queue' AND outcome='uncertain'
    AND wait_reason='${lateReceiptReason}' AND queue_disposition='released'`;
  const hasReleasedQueue = db.prepare(`SELECT 1 FROM operations WHERE session_id=? AND ${releasedQueue} LIMIT 1`);
  const pendingRows = db.prepare(`SELECT *, (${cancelableNative}) AS cancelable_native,
    (?4 IS NOT NULL AND submitted_at IS NOT NULL AND updated>=?4 AND
      (outcome='applied' OR (outcome='completed' AND coalesce(json_extract(receipt,'$.turnOutcome'),'completed')='completed'))) AS awaiting_history,
    (${releasedQueue} AND reference IN (SELECT value FROM json_each(?1))) AS native_pending
    FROM operations WHERE session_id=?2 AND (history_visible_at IS NULL OR (?5 IS NOT NULL AND history_visible_at>=?5))
      AND (native_pending OR awaiting_history OR (
      (outcome IN ('accepted','queued') OR (outcome='uncertain' AND wait_reason IS NOT '${lateReceiptReason}'))
      AND NOT (phase IS NOT 'prepared' AND receipt IS NOT NULL AND next_check IS NULL AND late_check IS NULL
        AND coalesce(updated, created) <= CASE WHEN dispatch_mode='steer' THEN ?8 ELSE ?3 END)))
      AND NOT (coalesce(reference,'') IN (SELECT value FROM json_each(?6)) OR
        coalesce(coalesced_batch_id,'') IN (SELECT value FROM json_each(?7)))
    ORDER BY awaiting_history,(outcome='uncertain' AND NOT native_pending),rowid LIMIT ?9`);
  const usingAttachment = db.prepare(`SELECT 1 FROM operations,json_each(operations.attachment_ids)
    WHERE (phase IN ('prepared','dispatching') OR outcome IN ('queued','applied','uncertain')) AND value=? LIMIT 1`);
  const pending = new Map();
  const sessionTails = new Map();
  const pausedQueues = new Map();
  let nextSweep = 0;
  let nextSelfHeal = clock() + selfHealIntervalMs;

  function retireRow(row, at) {
    const result = row.history_visible_at != null
      ? healStmts.completeHistory.run(row.key, at)
      : healStmts.retireExpired.run(row.key, at);
    if (result.changes) {
      syncProvenanceKey(row.key, at);
      wake(row, at);
    }
    return result.changes > 0;
  }

  function healStale(at, inObservation, { inTransaction = false } = {}) {
    nextSelfHeal = at + selfHealIntervalMs;
    const candidates = healStmts.candidates.all(at - day, at - hour)
      .filter(row => !pending.has(row.key) && !inObservation?.has(row.operation_id));
    if (!candidates.length) return 0;
    const apply = () => applySelfHealRows(healStmts, candidates, at, (row, ts) => {
      syncProvenanceKey(row.key, ts);
      wake(row, ts);
    });
    return inTransaction ? apply() : transaction(db, apply);
  }

  const stateOfAttempt = row => pending.has(row.coalesced_batch_id ? sha(row.coalesced_batch_id) : row.key) ? "accepted" : "uncertain";
  const expired = (row, at) => (terminal.has(row.outcome) || (row.dispatch_mode === "steer" && row.outcome === "applied"))
    && (row.updated ?? row.created) <= at - day;
  function sweep(at, { inTransaction = false } = {}) {
    if (at < nextSweep) return;
    healStale(at, undefined, { inTransaction });
    for (const row of expiringRows.all(at - day)) {
      writeProvenance(upsertProvenance, row, at);
    }
    expire.run(at - day);
    expireSteering.run(at - day);
    nextSweep = at + hour;
  }

  function replay(row, id) {
    const view = receiptView(row, stateOfAttempt(row), id);
    if (["uncertain", "rejected"].includes(view.state)) {
      const saved = row.receipt ? JSON.parse(row.receipt) : {};
      const error = new HttpError(Number.isInteger(saved.status) ? saved.status : 409,
        saved.error ?? failure, saved.message ?? uncertainMessage);
      error.receipt = view;
      throw error;
    }
    return { ok: true, queued: view.state === "queued", ...view };
  }

  function failureDetail(err, attempted) {
    const handled = err instanceof HttpError;
    return {
      status: handled ? err.status : 502,
      error: handled ? err.code : attempted ? failure : "UPSTREAM_UNAVAILABLE",
      message: handled ? err.message : attempted ? uncertainMessage : "本机平台暂不可用",
    };
  }

  function rejectPrepared(row, saved, at) {
    if (cancel.run(JSON.stringify(saved), at, row.key).changes) {
      syncProvenanceKey(row.key, at);
      wake(row, at);
    }
  }

  function saveFailure(key, err, attempted, canReconcile) {
    const saved = failureDetail(err, attempted);
    const at = clock();
    const row = read.get(key);
    if (row.phase === "recorded") return;
    if (attempted) {
      const disposition = row.dispatch_mode === "queue" ? "released" : undefined;
      finish(JSON.stringify(saved), "uncertain", at, canReconcile ? at : null, key, {}, disposition);
      if (disposition) {
        waitingForNative.run(key);
        wake(row, at);
      }
    } else if (row.phase === "prepared") {
      rejectPrepared(row, saved, at);
    } else {
      finish(JSON.stringify(saved), "rejected", at, null, key, {}, "cancelled");
      wake(row, at);
    }
  }

  const writeStep = write => withWriteBudget(() => nonblocking(db, write), busy);
  async function settle(key, id, write) {
    try {
      await writeStep(() => transaction(db, () => {
        if (read.get(key).phase !== "recorded") write();
      }));
    } catch (error) {
      if (!busy(error)) throw error;
      const row = read.get(key);
      if (row.phase === "recorded") return replay(row, id);
      const uncertain = new HttpError(502, failure, uncertainMessage);
      uncertain.receipt = receiptView(row, "uncertain", id);
      throw uncertain;
    }
    return replay(read.get(key), id);
  }

  function queueHead(session,id) {
    const row = priorQueued.get(session,sha(id));
    return row?.reference ?? row?.operation_id;
  }

  function settleUnconfirmed(session, id, windowMs = queueConfirmationWindowMs, disposition) {
    return transaction(db, () => {
      const original = read.get(sha(id));
      const key = original?.coalesced_batch_id ? sha(original.coalesced_batch_id) : sha(id);
      const row = read.get(key), at = clock();
      if (!row || row.session_id !== session || row.phase === "prepared" || pending.has(key)) return false;
      const saved = row.receipt ? JSON.parse(row.receipt) : {};
      const dismissibleSteer = row.dispatch_mode === "steer" && disposition === "skipped" &&
        (row.outcome === "uncertain" || row.unconfirmed_steer);
      const uncertainSteer = row.dispatch_mode === "steer" && !disposition &&
        row.outcome === "uncertain" && row.wait_reason == null &&
        row.admission_id == null && row.input_id == null && row.turn_id == null &&
        !saved.ticket;
      if (row.dispatch_mode !== "queue" && !dismissibleSteer && !uncertainSteer && (!row.unconfirmed_steer || disposition)) return false;
      if (row.admission_id || row.input_id || !["accepted","queued","uncertain"].includes(row.outcome ?? "uncertain")) return false;
      if (row.queue_disposition === "skipped") return false;
      if (!disposition && row.queue_disposition === "native_queued") return false;
      if (!disposition) {
        if (row.wait_reason === lateReceiptReason || at - (row.submitted_at ?? row.updated ?? at) < windowMs) return false;
        if (saved.ticket && !saved.startUnconfirmed && !blockedSuccessor.get(session, row.reference ?? row.operation_id)) return false;
      }
      const queueDisposition = dismissibleSteer ? "skipped" : (row.unconfirmed_steer || uncertainSteer) ? null : disposition ?? "released";
      // The legacy pause covered input observation, so it cannot pause a later proven turn.
      if (row.unconfirmed_steer || uncertainSteer) delete saved.terminalTracking;
      const detail = { ...saved, ok:false, status: saved.status ?? 409, error: saved.error ?? failure,
        message: saved.message ?? uncertainMessage,
        ...(queueDisposition ? { queueDisposition } : {}) };
      markUncertain.run(JSON.stringify(detail), at, dismissibleSteer ? null : at + lateReceiptIntervalMs, queueDisposition, key);
      syncProvenanceKey(key, at);
      wake(row, at);
      touchWake();
      return true;
    });
  }

  function claimDue(select) {
    try { return nonblocking(db, () => transaction(db, select)); }
    catch (error) {
      // Another writer won. The original due timestamps are still durable.
      if (busy(error)) return [];
      throw error;
    }
  }

  function admit(claimInput) {
    try { return nonblocking(db, () => transaction(db, claimInput)); }
    catch (error) {
      if (!busy(error)) throw error;
      throw Object.assign(new HttpError(503, "QUEUE_BUSY", "网关暂时无法登记消息，请用原编号重试"), { admissionBusy: true });
    }
  }

  const echoes = historyReceipts({
    db, byReference, clock, busy, nonblocking, heal: healStmts.completeBatchFromHistory,
    wake, schedule: checkpoint.schedule,
    inFlight: row => pending.has(row.coalesced_batch_id ? sha(row.coalesced_batch_id) : row.key),
  });

  return {
    topology,
    send(session, id, text, validate, dispatch, { work, canReconcile = false, attachmentIds = [], expectedText, mode, requestedMode, fallbackToQueue = false, expectedTurnId, nativeTarget, modelProfile, isolated = false, relation, validateWork, recovery = false, queueFallback } = {}) {
      touchWake();
      const key = sha(id);
      const origMode = requestedMode ?? mode;
      const input = work ? [session, text, work] : [session, text];
      if (attachmentIds.length) input.push(attachmentIds);
      if (origMode || fallbackToQueue) {
        input.push({
          ...(origMode ? { mode: origMode } : {}),
          ...(expectedTurnId ? { expectedTurnId } : {}),
          ...(fallbackToQueue ? { fallbackToQueue: true } : {}),
        });
      }
      if (relation) input.push({ relation });
      if (isolated) input.push({ isolated: true });
      const fingerprint = sha(JSON.stringify(input));
      const inFlight = pending.get(key);
      if (inFlight) {
        if (!recovery && inFlight.fingerprint !== fingerprint) throw conflict();
        return inFlight.promise;
      }
      function verify(row) {
        if (row.fingerprint !== fingerprint || (nativeTarget && row.native_target !== nativeTarget)) throw conflict();
      }
      const existing = read.get(key);
      if (!recovery && existing?.reference && existing.session_id && !expired(existing, clock())) {
        if (existing.phase !== "prepared" || existing.fallback_reason != null || (existing.dispatch_mode === "queue" && mode === "steer")) {
          verify(existing);
          return replay(existing, id);
        }
      }
      let recoveredRow;
      const previous = admit(() => {
        const at = clock();
        sweep(at, { inTransaction: true });
        const row = read.get(key);
        if (recovery) {
          if (!row || row.session_id !== session || row.phase !== "prepared" || row.dispatch_mode === "steer") {
            return row ?? null;
          }
          if (row.next_check !== null && row.next_check > at) return row;
          recoveredRow = row;
          return undefined;
        }
        if (row && !expired(row, at)) {
          verify(row);
          associate.run(id, session, key);
          if (!row.reference) oldReference.run(allocate(),key);
          if (row.phase === "prepared" && row.fallback_reason == null && !(row.dispatch_mode === "queue" && mode === "steer") &&
              (row.next_check === null || row.next_check <= at)) {
            return undefined;
          }
          return read.get(key);
        }
        if (pending.size >= 16) throw new HttpError(503, "QUEUE_BUSY", "有多条消息正在提交，请稍后再试");
        if (row) {
          writeProvenance(upsertProvenance, row, at);
          remove.run(key);
        }
        const reference = allocate();
        claim.run(key, fingerprint, at, id, session, at, reference, work ? JSON.stringify(work) : null, text,
          attachmentIds.length ? JSON.stringify(attachmentIds) : null, expectedText === undefined ? null : sha(expectedText),
          mode ?? null, origMode ?? null, fallbackToQueue ? 1 : null, modelProfile ?? null, text, isolated ? 1 : 0);
        syncProvenanceKey(key, at);
        if (relation) bindRelation.run(JSON.stringify(relation), key);
        topology.observe(session, { text, relation, taskRef: work?.taskId, messageRef: reference, at: new Date(at).toISOString() });
        if (nativeTarget) pinTarget.run(nativeTarget, key);
        return undefined;
      });
      if (previous !== undefined) return previous ? replay(previous, id) : undefined;
      const storedFingerprint = recovery ? (recoveredRow?.fingerprint ?? fingerprint) : fingerprint;
      const laneKey = mode === "steer" && expectedTurnId ? "steer:" + session : session;
      const lane = sessionTails.get(laneKey) ?? Promise.resolve();
      async function executeAttempt(activeMode, activeValidate, activeDispatch, activeCanReconcile, activeExpectedText, allowFallback) {
        let selection;
        const stored = read.get(key);
        if (stored.phase !== "prepared") return replay(stored, id);
        if (activeMode === "queue" && pausedQueues.has(session)) return replay(stored, id);
        if (allowFallback && stored.dispatch_mode === "queue" && activeMode === "steer") return replay(stored, id);
        const pinNativeTarget = async target => {
          if (typeof target !== "string" || !target || !(await writeStep(() => pinTarget.run(target, key))).changes) {
            throw new HttpError(409, "NATIVE_TARGET_CHANGED", "该操作已绑定另一个原生收件目标");
          }
        };
        let checkedText = false;
        const expectText = async value => {
          const hash = sha(value);
          const current = read.get(key);
          const matches = current.expected_text_hash ? current.expected_text_hash === hash : (await writeStep(() => pinExpectedText.run(hash, key))).changes > 0;
          if (!matches) {
            throw Object.assign(new Error("Prepared transport text changed"), { code: "INPUT_RECOVERY_MISMATCH", retryPreparation: true });
          }
          checkedText = true;
        };
        async function tryFallback(error, { duringDispatch = false } = {}) {
          if (!allowFallback || !fallbackToQueue || !queueFallback ||
              !isPreDeliveryFallbackRejection(error, { duringDispatch })) {
            return undefined;
          }
          const transitioned = await writeStep(() => transaction(db, () => {
            const at = clock();
            const hash = queueFallback.expectedText === undefined ? null : sha(queueFallback.expectedText);
            return transitionToQueue.run(error.code, at, hash, key).changes > 0;
          }));
          if (!transitioned) return undefined;
          touchWake();
          const runQueue = () => executeAttempt("queue", queueFallback.validate, queueFallback.dispatch,
            queueFallback.canReconcile, queueFallback.expectedText, false);
          if (laneKey === session) return await runQueue();
          const qPrev = sessionTails.get(session) ?? Promise.resolve();
          const qRun = qPrev.then(runQueue);
          const qTail = qRun.then(() => {}, () => {});
          sessionTails.set(session, qTail);
          void qTail.then(() => { if (sessionTails.get(session) === qTail) sessionTails.delete(session); });
          return await qRun;
        }
        try {
          if (activeExpectedText !== undefined) await expectText(activeExpectedText);
          selection = await activeValidate(stored.model_profile ?? undefined, { nativeTarget: stored.native_target ?? undefined, pinNativeTarget, expectText,
            batchPrefixLength: () => batches.prefix(session, key).length });
          if (read.get(key)?.expected_text_hash && !checkedText) await expectText(text);
          if (selection?.nativeTarget !== undefined) await pinNativeTarget(selection.nativeTarget);
        }
        catch (error) {
          const fb = await tryFallback(error, { duringDispatch: false });
          if (fb !== undefined) return fb;
          if (error?.retryPreparation === true || preparedWaitReasons.has(error?.code)) {
            const row = read.get(key);
            deferPrepared(row, clock(), error.code ?? "WAITING_FOR_NATIVE_PREPARATION", error.waitingAhead ?? null);
            return replay(read.get(key), id);
          }
          return settle(key, id, () => saveFailure(key, error, false));
        }
        // Work bindings are validated individually. A blocked follower stays at
        // the head of the next dispatch and reports its own preparation error.
        const validWork = new Set([null, stored.work]);
        if (selection?.idleQueue) {
          for (const row of batches.prefix(session, key)) {
            if (validWork.has(row.work)) continue;
            try { await validateWork(JSON.parse(row.work)); }
            catch { break; }
            validWork.add(row.work);
          }
        }
        const delivery = await writeStep(() => transaction(db, () => {
          const head = read.get(key);
          if (head.phase !== "prepared" || activeMode === "queue" && pausedQueues.has(session)) return;
          const rows = [];
          if (selection?.idleQueue) {
            for (const row of batches.prefix(session, key)) {
              if (!validWork.has(row.work)) break;
              rows.push(row);
            }
          }
          if (!rows.length) rows.push(head);
          const combined = rows.length > 1 ? batchText(rows) : undefined;
          const transport = combined ?? selection?.dispatchedText;
          const hash = transport === undefined ? null : sha(transport);
          const at = clock();
          for (const row of rows) {
            const claimed = beginDelivery.run(activeCanReconcile ? at + 1000 : null, at, selection?.observationOffset ?? null,
              row.key, hash, combined ? id : null, head.native_target);
            if (!claimed.changes) throw new Error("Queue claim changed during transaction");
          }
          return { combined };
        }));
        if (!delivery) return replay(read.get(key), id);
        const { combined } = delivery;
        let result;
        try { result = await activeDispatch(selection, combined); }
        catch (error) {
          const rejectedByNative = error?.deliveryRejected === true || isDefiniteRejectionError(error);
          if (isPreDeliveryFallbackRejection(error, { duringDispatch: true })) {
            const fb = await tryFallback(error, { duringDispatch: true });
            if (fb !== undefined) return fb;
          }
          return settle(key, id, () => saveFailure(key, error, !rejectedByNative, activeCanReconcile));
        }
        return settle(key, id, () => {
          const saved = { ok: true, queued: true, messageId: randomUUID(), status: "waiting" };
          const identity = nativeIdentity(result);
          const ticket = result?.ticket ?? identity.admissionId ?? identity.inputId ?? identity.turnId;
          if (typeof ticket === "string" && ticket) saved.ticket = ticket;
          if (result?.startUnconfirmed) saved.startUnconfirmed = true;
          if (result?.nativeAccepted || result?.idleAdmissionConfirmed) saved.nativeAccepted = true;
          if (result?.turnOutcome) saved.turnOutcome = result.turnOutcome;
          if (typeof result?.result === "string" && result?.completed) saved.result = result.result.slice(0, 12000);
          const at = clock();
          if (result?.idleStartUnconfirmed) {
            const detail = { ...saved, ok: false, status: 409, error: failure, startUnconfirmed: true,
              message: "原会话同时开始了新一轮。发信已提交，开轮结果待核对，请使用原回执查看。" };
            finish(JSON.stringify(detail), "uncertain", at, activeCanReconcile ? at : null, key, identity);
            return;
          }
          let outcome = result?.completed ? "completed" : result?.deferred ? "accepted" : result?.applied ? "applied" : "queued";
          if (combined && identity.turnId) outcome = "applied";
          const acceptedByNative = result?.nativeAccepted === true || result?.idleAdmissionConfirmed === true ||
            result?.queueDisposition === "accepted" || identity.admissionId || identity.inputId ||
            (!activeCanReconcile && saved.ticket && !saved.startUnconfirmed);
          const disposition = activeMode === "queue"
            ? outcome === "applied" || outcome === "completed" ? "consumed" : acceptedByNative ? "native_queued" : "awaiting_native"
            : activeMode == null ? defaultQueueDisposition(identity, outcome) : undefined;
          const nextCheck = outcome === "completed" ? null : activeCanReconcile ? at : null;
          finish(JSON.stringify(saved), outcome, at, nextCheck, key, identity, disposition);
          if (disposition === "awaiting_native") waitingForNative.run(key);
          else wake(read.get(key), at);
        });
      }
      const promise = lane.then(() => executeAttempt(mode, validate, dispatch, canReconcile, expectedText, true))
        .finally(() => pending.delete(key));
      pending.set(key, { fingerprint: storedFingerprint, promise });
      const tail = promise.then(() => {}, () => {});
      sessionTails.set(laneKey, tail);
      void tail.then(() => { if (sessionTails.get(laneKey) === tail) sessionTails.delete(laneKey); });
      return promise;
    },
    hasCancelableQueue(session, includeNative = false) { return Boolean(hasQueuedForSession.get(session, includeNative ? 1 : 0)); },
    cancelableAdmissionId(session, id) { return cancelableAdmission.get(session, sha(id))?.admission_id; },
    recallFor(id) { return recallInput(read.get(sha(id))); },
    recallForTurn(session, turnId) {
      const row = turnId && latestByTurn.get(session, turnId);
      if (!row) return undefined;
      if (!row.coalesced_batch_id) return recallInput(row);
      const members = batchMembers.all(row.coalesced_batch_id);
      if (!members.length) return recallInput(row);
      const attachmentIds = [];
      const seen = new Set();
      for (const member of members) {
        const ids = member.attachment_ids ? JSON.parse(member.attachment_ids) : [];
        for (const attachmentId of ids) {
          if (typeof attachmentId === "string" && attachmentId && !seen.has(attachmentId)) {
            seen.add(attachmentId);
            attachmentIds.push(attachmentId);
          }
        }
      }
      const normalized = members.map(member => ({
        ...member,
        input_text: member.input_text ?? member.prepared_text ?? "",
      }));
      const text = batchText(normalized);
      if (!text.trim() && !attachmentIds.length) return undefined;
      const head = members[0];
      return {
        operationId: head.operation_id,
        reference: head.reference ?? undefined,
        text,
        attachmentIds,
      };
    },
    cancelNativeWaiting(session, id, admissionId) {
      return transaction(db, () => {
        const row = read.get(sha(id));
        if (!row || row.session_id !== session || !admissionId) return false;
        const at = clock();
        const detail = JSON.stringify({status:409,error:"QUEUE_CLEARED",message:"排队消息已取消"});
        if (!cancelAdmitted.run(detail, at, row.key, admissionId).changes) return false;
        syncProvenanceKey(row.key, at);
        wake(row, at);
        return true;
      });
    },
    cancelPreparedDetailed(session) {
      return transaction(db, () => {
        const rows = queuedForSession.all(session);
        const detail = JSON.stringify({ status: 409, error: "QUEUE_CLEARED", message: "排队消息已取消" });
        const at = clock();
        const cancelled = [];
        for (const { key } of rows) {
          const row = read.get(key);
          if (cancel.run(detail, at, key).changes) {
            syncProvenanceKey(key, at);
            wake(row, at);
            const input = recallInput(row);
            if (input) cancelled.push(input);
          }
        }
        return { count: rows.length, cancelled };
      });
    },
    cancelPrepared(session) {
      return this.cancelPreparedDetailed(session).count;
    },
    waitingAhead(session,id) { return Boolean(queueHead(session,id)); },
    queueHead,
    observationOffset(id) { return read.get(sha(id))?.observation_offset ?? undefined; },
    observationContext(id) {
      const row = read.get(sha(id));
      if (row && unresolvedInlineStart(row, clock())) {
        return { ...storedIdentity(row), nativeTarget:row.native_target ?? undefined,
          checkQueuePresence:true, checkInlineStart:true };
      }
      return row ? { ...storedIdentity(row), nativeTarget: row.native_target ?? undefined,
        ...(tracksNativeAdmission(row) && clock() - (row.updated ?? row.created) >= day - hour
          ? { checkQueuePresence: true } : {}) } : {};
    },
    isLateObservation(id) {
      const row = read.get(sha(id));
      return row?.late_check != null || row?.wait_reason === lateReceiptReason ||
        JSON.parse(row?.receipt ?? "{}").lateObservation === true;
    },
    hasReleasedQueue(session) { return Boolean(hasReleasedQueue.get(session)); },
    confirmHistory: echoes.confirm,
    pendingSnapshot(session, nativeInputs = [], { writable = true, hasCancelNative = false, canSteer = false,
        projectHistory = false, readStartedAt = null, visibleHistory, fullQueueText = false } = {}) {
      visibleHistory = echoes.visible(session, visibleHistory, readStartedAt);
      const confirmed = [];
      for (const { reference, text } of nativeInputs) {
        const row = byReference.get(reference);
        if (row?.session_id === session && (row.expected_text_hash
          ? row.expected_text_hash === sha(text) : row.input_text === text)) {
          if (row.coalesced_batch_id) confirmed.push(...batchMembers.all(row.coalesced_batch_id).map(member => member.reference));
          else confirmed.push(reference);
        }
      }
      // A concurrent reader can first observe the echo after this page's native read began.
      // Keep that operation on this page unless this page contains the echo too.
      const nowAt = clock();
      const maxItems = fullQueueText ? 32 : 12;
      const rows = pendingRows.all(JSON.stringify(confirmed), session, nowAt - day,
        projectHistory ? nowAt - historyProjectionWindowMs : null, readStartedAt,
        JSON.stringify(visibleHistory?.references ?? []), JSON.stringify(visibleHistory?.batches ?? []),
        nowAt - hour, maxItems + 1);
      const pendingOperations = rows.slice(0, maxItems).map(row => {
        const view = receiptView(row, stateOfAttempt(row));
        const original = row.input_text ?? row.prepared_text;
        const text = typeof original === "string"
          ? (fullQueueText ? original : original.slice(0, 600).replace(/[\uD800-\uDBFF]$/, ""))
          : undefined;
        const canCancel = writable && ((row.dispatch_mode === "queue" && row.phase === "prepared") ||
          Boolean(hasCancelNative && row.cancelable_native));
        return { id: view.operationId, operationId: view.operationId, reference: view.reference,
          receiptState: row.awaiting_history ? "applied" : row.native_pending ? "queued" : view.receiptState,
          requestedMode: view.requestedMode,
          ...(view.effectiveMode ? { effectiveMode: view.effectiveMode } : {}),
          ...(view.fallbackReason ? { fallbackReason: view.fallbackReason } : {}),
          ...(row.awaiting_history && row.attachment_ids ? { attachmentIds: JSON.parse(row.attachment_ids) } : {}),
          canCancel, canPromote: canCancel && canSteer && Boolean(recallInput(row)),
          waitReason:row.native_pending ? undefined : view.waitReason, waitingAhead:view.waitingAhead, text, ...(text !== undefined && text.length < original.length ? {textTruncated:true} : {}),
          createdAt:new Date(row.created).toISOString() };
      });
      return { pendingOperations, ...(rows.length > maxItems ? {pendingOperationsTruncated:true} : {}) };
    },
    settleUnconfirmed,
    cancelWaiting(session,id) {
      touchWake();
      return transaction(db, () => {
        const key=sha(id), row=read.get(key), at=clock();
        if (!row || row.session_id !== session || row.phase !== "prepared" || row.dispatch_mode !== "queue") return false;
        const detail=JSON.stringify({status:409,error:"QUEUE_CLEARED",message:"排队消息已取消"});
        if (!cancel.run(detail,at,key).changes) return false;
        syncProvenanceKey(key, at);
        wake(row,at);
        return true;
      });
    },
    pauseQueue(session) {
      pausedQueues.set(session, (pausedQueues.get(session) ?? 0) + 1);
      return () => {
        const remaining = pausedQueues.get(session) - 1;
        if (remaining) pausedQueues.set(session, remaining);
        else { pausedQueues.delete(session); touchWake(); }
      };
    },
    isQueuePaused(session) { return pausedQueues.has(session); },
    hasDueWork() {
      const currentVersion = dataVersionQuery.get().data_version;
      if (currentVersion !== lastWakeDataVersion) {
        lastWakeDataVersion = currentVersion;
        nextWakeAt = 0;
        return true;
      }
      return echoes.pending || clock() >= nextWakeAt;
    },
    scheduleIdleWake() {
      const at = clock();
      lastWakeDataVersion = dataVersionQuery.get().data_version;
      const row = nextScheduledDue.get();
      let earliest = row?.ts;
      if (earliest != null && earliest <= at) {
        // Avoid spinning at 250ms if only held/paused/protected rows have timestamps in the past.
        earliest = Math.max(at + 2000, staleUnsettledUntil);
      }
      nextWakeAt = earliest != null ? Math.min(earliest, at + 10_000) : at + 10_000;
      return nextWakeAt;
    },
    touchWake,
    failRecovery(session, id, error) {
      touchWake();
      const key = sha(id);
      return transaction(db, () => {
        const row = read.get(key);
        if (row?.session_id !== session || row.phase !== "prepared" || pending.has(key)) return;
        if (error?.retryPreparation || preparedWaitReasons.has(error?.code)) {
          deferPrepared(row, clock(), error.code, error.waitingAhead ?? null);
        } else {
          rejectPrepared(row, failureDetail(error, false), clock());
        }
      });
    },
    pendingRecovery(limit) {
      if (pending.size >= 16) return [];
      return prepared.all(clock(), 16 + limit).filter((row) => !pending.has(row.key) && row.prepared_text !== null &&
        !(row.dispatch_mode === "queue" && pausedQueues.has(row.session_id)))
        .slice(0, Math.min(limit,16 - pending.size)).map((row) => ({
          sessionId: row.session_id, clientOpId: row.operation_id, text: row.prepared_text,
          ...(row.work ? { work: JSON.parse(row.work) } : {}),
          ...(row.isolated ? { isolated: true } : {}),
          ...(row.relation ? { relation: JSON.parse(row.relation) } : {}),
          ...(row.dispatch_mode ? { mode: row.dispatch_mode } : {}),
          ...(row.attachment_ids ? { attachmentIds: JSON.parse(row.attachment_ids) } : {}),
        }));
    },
    takeDue(limit, inObservation = new Set()) {
      echoes.retry();
      const at = clock();
      if (at >= nextSelfHeal) healStale(at, inObservation);
      if (at >= staleUnsettledUntil) {
        let anyUnsettled = false;
        for (const row of staleAwaitingNative.all(at - queueConfirmationWindowMs, limit)) {
          if (!settleUnconfirmed(row.session_id, row.operation_id)) anyUnsettled = true;
        }
        if (anyUnsettled) staleUnsettledUntil = at + 5000;
      }
      if (!due.get(at,1) && !lateDue.get(at)) return [];
      return claimDue(() => {
        const work = [];
        for (const row of due.all(at, limit + inObservation.size + pending.size)) {
          if (work.length >= limit) break;
          if (pending.has(row.key) || inObservation.has(row.operation_id)) continue;
          if (row.outcome === "applied" && row.updated <= at - hour) {
            pauseTerminalCheck.run(row.key);
            continue;
          }
          const age = at - (row.updated ?? row.created);
          if (row.outcome === "uncertain" && (row.receipt != null || row.history_visible_at != null) &&
              age >= (row.dispatch_mode === "steer" ? hour : day)) {
            retireRow(row, at);
            continue;
          }
          if (!row.unconfirmed_steer && (row.outcome === "accepted" || row.outcome === "queued")) {
            if (age >= day && (row.receipt != null || row.history_visible_at != null)) {
              retireRow(row, at);
              continue;
            }
            if (row.dispatch_mode === "steer" && age >= hour) {
              pauseObservationCheck.run(row.key);
              continue;
            }
          }
          const interval = Math.min(30000, 1000 * 2 ** Math.min((row.checks ?? 0),5));
          const deadline = row.unconfirmed_steer && row.submitted_at + queueConfirmationWindowMs;
          reschedule.run(deadline > at ? Math.min(at + interval, deadline) : at + interval, row.key);
          work.push(receiptView(row,"uncertain"));
        }
        const late = work.length < limit && lateDue.get(at);
        if (!late || pending.has(late.key) || inObservation.has(late.operation_id)) return work;
        const age = at - late.updated;
        if (age >= (late.outcome === "applied" || late.dispatch_mode === "steer" ? hour : day)) {
          if (late.outcome === "applied") pauseLateTerminalCheck.run(late.key);
          else retireRow(late, at);
        } else {
          const interval = Math.min(15, 2 ** Math.min(Math.max(0, Math.floor(age / lateReceiptIntervalMs)), 4)) * lateReceiptIntervalMs;
          scheduleLateCheck.run(at + interval,late.key);
          work.push(receiptView(late,"uncertain"));
        }
        return work;
      });
    },
    observe(operationId, fact) {
      touchWake();
      const batch = read.get(sha(operationId))?.coalesced_batch_id;
      if (batch) operationId = batch;
      if (fact?.state === "rejected" && fact.reasonCode === "QUEUE_CLEARED") {
        const key = sha(operationId);
        return transaction(db, () => {
          const row = read.get(key);
          if (row?.operation_id !== operationId || row.session_id !== fact.sessionId || fact.operationId !== operationId
            || fact.nativeRef !== operationId || pending.has(key) || !["queued", "accepted", "uncertain"].includes(row.outcome)) return;
          const saved = row.receipt ? JSON.parse(row.receipt) : {};
          if (saved.ticket && saved.ticket !== fact.nativeRef) return;
          finish(JSON.stringify({ ...saved, status: 409, error: "QUEUE_CLEARED", message: "排队消息已取消" }),
            "rejected", clock(), null, key, {}, "cancelled");
          wake(row, clock());
        });
      }
      if (fact?.state === "missed" || fact?.state === "unconfirmed") {
        const key = sha(operationId);
        return transaction(db, () => {
          const row = read.get(key);
          if (row?.operation_id !== operationId || row.session_id !== fact.sessionId ||
              pending.has(key)) return;
          if (fact.state === "unconfirmed" && fact.queueEmpty === true) {
            const at = clock();
            if (fact.operationId !== operationId || fact.admissionId !== row.admission_id ||
                !unresolvedInlineStart(row, at)) return;
            // No queue entry and no native echo. Keep the original ticket for
            // delayed evidence and idempotent replay, never resubmit the input.
            const detail = { ...JSON.parse(row.receipt), ok:false, queued:false, status:409,
              error:failure, message:uncertainMessage };
            markUncertain.run(JSON.stringify(detail), at, at + lateReceiptIntervalMs, null, key);
            syncProvenanceKey(key, at);
            wake(row, at);
            return;
          }
          if (row.outcome !== "accepted") return;
          if (fact.state === "unconfirmed") {
            finish(JSON.stringify({ status: 502, error: failure, message: uncertainMessage }),
              "uncertain", clock(), null, key);
          } else {
            finish(JSON.stringify({ status: 409, error: "TURN_CHANGED", message: "原轮已结束，插队未送达" }),
              "rejected", clock(), null, key);
          }
        });
      }
      if (!fact || !["queued","applied","completed"].includes(fact.state)) return;
      const identity = nativeIdentity(fact);
      const factRef = fact.nativeRef || identity.inputId || identity.admissionId || identity.turnId;
      if (typeof factRef !== "string" || !factRef) return;
      return transaction(db, () => {
        const row = read.get(sha(operationId));
        if (!row || row.phase === "prepared" || pending.has(row.key) || row.session_id !== fact.sessionId ||
            row.operation_id !== fact.operationId || terminal.has(row.outcome)) return;
        const previousIdentity = storedIdentity(row);
        if (fact.state === "queued" && fact.queuePresent === true) {
          if (tracksNativeAdmission(row) && identity.admissionId === previousIdentity.admissionId) {
            confirmQueuePresence.run(clock(), row.key);
          }
          return;
        }
        for (const [key, value] of Object.entries(identity)) {
          if (previousIdentity[key] && previousIdentity[key] !== value) return;
        }
        if (row.native_target && fact.nativeTarget !== undefined && row.native_target !== fact.nativeTarget) return;
        if (typeof fact.observedText === "string") {
          const matches = (text) => {
            if (row.expected_text_hash) return row.expected_text_hash === sha(text);
            const values = row.work ? [row.session_id, text, JSON.parse(row.work)] : [row.session_id, text];
            if (row.attachment_ids) values.push(JSON.parse(row.attachment_ids));
            return row.fingerprint === sha(JSON.stringify(values));
          };
          // A native source may append a terminal line ending to the observed input.
          const withoutTerminator = fact.mayAppendLineEnding
            ? fact.observedText.replace(/\r?\n$/, "") : fact.observedText;
          if (!matches(fact.observedText) && !matches(withoutTerminator)) return;
        }
        const saved = row.receipt ? JSON.parse(row.receipt) : {};
        const exactInput = typeof fact.observedText === "string";
        const matchesDesktopInput = fact.desktopInput === true && (row.dispatch_mode === "queue" ||
          row.dispatch_mode === "steer" && (saved.ticket === fact.nativeTurn || saved.startUnconfirmed));
        // A mode-less first send can have a durable admission before its input and turn are known.
        const firstInput = row.dispatch_mode == null && fact.state !== "queued" && identity.inputId === factRef;
        const matchesAdmittedFirstInput = firstInput && previousIdentity.admissionId && identity.turnId && exactInput;
        const matchesUnconfirmedStart = saved.startUnconfirmed && fact.state !== "queued" &&
          (row.dispatch_mode === "queue" || (firstInput && !previousIdentity.admissionId));
        const linkedNativeInput = Boolean(
          (identity.admissionId && identity.admissionId === previousIdentity.admissionId) ||
          (identity.inputId && identity.inputId === previousIdentity.inputId) ||
          (identity.turnId && identity.turnId === previousIdentity.turnId && exactInput)
        );
        // A delivery ticket and an input ID identify different operations on some platforms.
        if (saved.ticket && saved.ticket !== factRef &&
            !linkedNativeInput && !matchesAdmittedFirstInput && !(exactInput && (matchesDesktopInput || matchesUnconfirmedStart))) return;
        const originalRef = previousIdentity.inputId ?? previousIdentity.admissionId;
        if (originalRef && !linkedNativeInput && factRef !== originalRef && !exactInput) return;
        const late = row.late_check != null || row.wait_reason === lateReceiptReason || saved.lateObservation === true;
        if (fact.state === "queued" && (row.outcome === "applied" || late && !identity.admissionId)) return;
        const appliedLate = late && fact.state === "applied";
        const nativeRef = exactInput && matchesUnconfirmedStart ? factRef : saved.ticket ?? factRef;
        const tracked = { ...previousIdentity, ...identity };
        const disposition = row.dispatch_mode === "queue"
          ? fact.state === "queued" ? "native_queued" : "consumed"
          : row.dispatch_mode == null ? defaultQueueDisposition(tracked, fact.state, row.queue_disposition ?? saved.queueDisposition) : undefined;
        const failedTurn = fact.state === "completed" && fact.turnOutcome === "error" && fact.reasonCode === "NATIVE_TURN_FAILED";
        const failedMessage = failedTurn
          ? (typeof fact.errorDetail?.message === "string" && fact.errorDetail.message.trim()
            ? fact.errorDetail.message.trim().slice(0, 2000)
            : typeof fact.result === "string" && fact.result.trim()
              ? fact.result.trim().slice(0, 2000)
              : "原生会话执行失败，请查看该轮记录")
          : undefined;
        const next = { messageId: saved.messageId ?? randomUUID(), ticket: nativeRef,
          ...(failedTurn ? { status: 502, error: fact.reasonCode, message: failedMessage } : {}),
          ...(failedTurn && fact.errorDetail ? { errorDetail: fact.errorDetail } : {}),
          ...(appliedLate ? { lateObservation: true } : {}),
          ...(appliedLate && saved.terminalTracking ? { terminalTracking: saved.terminalTracking } : {}),
          ...(fact.turnOutcome ? { turnOutcome: fact.turnOutcome } : {}),
          ...(typeof fact.result === "string" && fact.state === "completed" ? { result: fact.result.slice(0,12000) } : {}) };
        if (row.outcome === fact.state && JSON.stringify(saved) === JSON.stringify(next) &&
            JSON.stringify(previousIdentity) === JSON.stringify(tracked) && row.queue_disposition === (disposition ?? null)) return;
        const at = clock();
        const nextCheck = fact.state === "completed" || appliedLate ? null : row.next_check ?? at;
        const lateCheck = appliedLate && saved.terminalTracking !== "paused" ? row.late_check ?? at : null;
        reconciled.run(JSON.stringify(next), failedTurn ? "rejected" : fact.state, at, nextCheck, lateCheck,
          tracked.admissionId ?? null, tracked.inputId ?? null, tracked.turnId ?? null, disposition ?? null, row.key);
        syncProvenanceKey(row.key, at);
        if (disposition !== "awaiting_native") wake(row, at);
      });
    },
    get(id, options) {
      const row = read.get(sha(id));
      if (!row || expired(row, clock())) return undefined;
      return receiptView(row, stateOfAttempt(row), id, options);
    },
    getReference(reference, options) {
      const row = byReference.get(reference);
      return row && !expired(row, clock()) ? receiptView(row, stateOfAttempt(row), undefined, options) : undefined;
    },
    list(session, limit) {
      const at = clock();
      return recent.all(session, at - day, limit)
        .map((row) => receiptView(row, stateOfAttempt(row)));
    },
    sessionOperationsSummary(session, initialOperationId = null, createdAtIso = null) {
      const merged = new Map();
      const persisted = db.prepare(
        `SELECT session_id, operation_id, created, updated, outcome, reason_code,
                has_native_delivery, native_confirmed, pre_delivery_rejected,
                admission_id, input_id, turn_id, history_visible_at, text_sha256
         FROM session_operation_provenance WHERE session_id=? ORDER BY created ASC, operation_id ASC`
      ).all(session);
      for (const row of persisted) {
        if (row.operation_id) merged.set(row.operation_id, row);
      }
      const liveRows = db.prepare(
        `SELECT * FROM operations WHERE session_id=? ORDER BY created ASC, rowid ASC`
      ).all(session);
      const at = clock();
      for (const row of liveRows) {
        const tuple = provenanceTuple(row, at);
        if (!tuple) continue;
        const prev = merged.get(tuple.operation_id);
        merged.set(tuple.operation_id, prev ? {
          ...prev,
          ...tuple,
          has_native_delivery: Math.max(prev.has_native_delivery, tuple.has_native_delivery),
          native_confirmed: Math.max(prev.native_confirmed, tuple.native_confirmed),
          pre_delivery_rejected: Math.max(prev.has_native_delivery, tuple.has_native_delivery) === 1 ? 0 : tuple.pre_delivery_rejected,
          admission_id: tuple.admission_id ?? prev.admission_id,
          input_id: tuple.input_id ?? prev.input_id,
          turn_id: tuple.turn_id ?? prev.turn_id,
          history_visible_at: tuple.history_visible_at ?? prev.history_visible_at,
          text_sha256: tuple.text_sha256 ?? prev.text_sha256,
        } : tuple);
      }
      const effective = [];
      for (const item of [...merged.values()].sort((a, b) => (a.created - b.created) || a.operation_id.localeCompare(b.operation_id))) {
        if (item.pre_delivery_rejected === 1 && item.has_native_delivery === 0) continue;
        effective.push(item.operation_id);
      }
      const extra = initialOperationId
        ? effective.filter(opId => opId !== initialOperationId)
        : effective;
      const createdMs = createdAtIso ? Date.parse(createdAtIso) : NaN;
      const provenanceEvidenceComplete = trackingSinceMs === 0 || (Number.isFinite(createdMs) && createdMs >= trackingSinceMs);
      return {
        totalOperations: effective.length,
        extraOperationCount: extra.length,
        extraOperationIds: extra.slice(0, 10),
        provenanceEvidenceComplete,
      };
    },
    operationProvenance(session, operationId) {
      if (!session || !operationId) return undefined;
      const liveRow = read.get(sha(operationId));
      const persisted = db.prepare(
        `SELECT session_id, operation_id, created, updated, outcome, reason_code,
                has_native_delivery, native_confirmed, pre_delivery_rejected,
                admission_id, input_id, turn_id, history_visible_at, text_sha256
         FROM session_operation_provenance WHERE session_id=? AND operation_id=?`
      ).get(session, operationId);
      const liveMatches = liveRow && liveRow.session_id === session && liveRow.operation_id === operationId;
      const liveTuple = liveMatches ? provenanceTuple(liveRow, clock()) : null;
      const record = liveTuple ? (persisted ? {
        ...persisted,
        ...liveTuple,
        has_native_delivery: Math.max(persisted.has_native_delivery, liveTuple.has_native_delivery),
        native_confirmed: Math.max(persisted.native_confirmed, liveTuple.native_confirmed),
        admission_id: liveTuple.admission_id ?? persisted.admission_id,
        input_id: liveTuple.input_id ?? persisted.input_id,
        turn_id: liveTuple.turn_id ?? persisted.turn_id,
        history_visible_at: liveTuple.history_visible_at ?? persisted.history_visible_at,
        text_sha256: liveTuple.text_sha256 ?? persisted.text_sha256,
      } : liveTuple) : persisted;
      if (!record) return undefined;
      const historyVisibleAt = record.history_visible_at != null ? new Date(record.history_visible_at).toISOString() : undefined;
      const classified = classifyDeliveryReceipt({
        receiptState: record.outcome,
        reasonCode: record.reason_code ?? undefined,
        admissionId: record.admission_id ?? undefined,
        inputId: record.input_id ?? undefined,
        turnId: record.turn_id ?? undefined,
        historyVisibleAt,
      });
      const verified = record.native_confirmed === 1 && record.outcome !== "rejected" && record.outcome !== "uncertain";
      const state = verified
        ? (record.outcome === "completed" ? "completed" : "delivered")
        : (classified.deliveryState ?? record.outcome ?? "unverified");
      return {
        recorded: true,
        expired: !liveMatches || expired(liveRow, clock()),
        verified,
        state,
        sessionId: record.session_id,
        operationId: record.operation_id,
        outcome: record.outcome,
        ...(record.text_sha256 ? { textSha256: record.text_sha256 } : {}),
        ...(record.admission_id ? { admissionId: record.admission_id } : {}),
        ...(record.input_id ? { inputId: record.input_id } : {}),
        ...(record.turn_id ? { turnId: record.turn_id } : {}),
        ...(historyVisibleAt ? { historyVisibleAt } : {}),
        ...(record.reason_code ? { reasonCode: record.reason_code } : {}),
      };
    },
    queueDepth() { return pending.size; },
    hasPendingAttachment(id) { return Boolean(usingAttachment.get(id)); },
    async close() {
      await Promise.allSettled([...pending.values()].map(({ promise }) => promise));
      await checkpoint.close(() => { echoes.close(); topology.flush(); });
    },
  };
}
