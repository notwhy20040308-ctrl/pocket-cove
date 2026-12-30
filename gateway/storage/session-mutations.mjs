import { DatabaseSync } from "node:sqlite";
import { HttpError, sha } from "../shared/common.mjs";
import { validOperationId } from "./operations.mjs";
import { validRuntimeOperationId } from "../contracts/operation-key.mjs";

const retention = 24 * 60 * 60 * 1000;

function canonical(value) {
  if (Array.isArray(value)) return value.map(canonical);
  if (value !== null && typeof value === "object") {
    return Object.fromEntries(Object.keys(value).sort().map(key => [key, canonical(value[key])]));
  }
  return value;
}

export function sessionMutations(file) {
  const db = new DatabaseSync(file);
  db.exec("PRAGMA journal_mode=WAL; PRAGMA synchronous=FULL; PRAGMA busy_timeout=100");
  db.exec("CREATE TABLE IF NOT EXISTS session_mutations (id TEXT PRIMARY KEY, fingerprint TEXT NOT NULL, started INTEGER NOT NULL, result TEXT)");
  db.exec(`CREATE TABLE IF NOT EXISTS session_mutation_digests (id TEXT PRIMARY KEY, fingerprint TEXT NOT NULL);
    CREATE TRIGGER IF NOT EXISTS session_mutation_digest_cleanup AFTER DELETE ON session_mutations
    BEGIN DELETE FROM session_mutation_digests WHERE id=OLD.id; END;`);
  const read = db.prepare("SELECT * FROM session_mutations WHERE id=?");
  const claim = db.prepare("INSERT OR IGNORE INTO session_mutations VALUES(?,?,?,NULL)");
  const readNormalized = db.prepare("SELECT fingerprint FROM session_mutation_digests WHERE id=?");
  const saveNormalized = db.prepare("INSERT INTO session_mutation_digests VALUES(?,?)");
  const finish = db.prepare("UPDATE session_mutations SET result=? WHERE id=?");
  db.exec("CREATE TABLE IF NOT EXISTS slash_command_operations (id TEXT PRIMARY KEY)");
  db.exec(`CREATE TABLE IF NOT EXISTS session_creations (
    session_id TEXT PRIMARY KEY,
    create_operation_id TEXT NOT NULL UNIQUE,
    initial_operation_id TEXT,
    initial_message_sha256 TEXT,
    initial_message_text TEXT,
    agent TEXT NOT NULL,
    cwd TEXT,
    model TEXT,
    title TEXT,
    first_message_mode TEXT,
    created_at TEXT NOT NULL
  )`);
  // Keep the existing retention table so older gateways also preserve these operation IDs.
  const retainMutation = db.prepare("INSERT OR IGNORE INTO slash_command_operations VALUES(?)");
  const releaseClaim = db.prepare("DELETE FROM session_mutations WHERE id=? AND result IS NULL");
  const releaseRetention = db.prepare("DELETE FROM slash_command_operations WHERE id=?");
  const expire = db.prepare("DELETE FROM session_mutations WHERE result IS NOT NULL AND started<? AND id NOT IN (SELECT id FROM slash_command_operations)");
  const saveCreation = db.prepare(`INSERT OR IGNORE INTO session_creations (
    session_id, create_operation_id, initial_operation_id, initial_message_sha256, initial_message_text,
    agent, cwd, model, title, first_message_mode, created_at
  ) VALUES (?,?,?,?,?,?,?,?,?,?,?)`);
  const readCreationBySession = db.prepare("SELECT * FROM session_creations WHERE session_id=?");
  const readCreationByOp = db.prepare("SELECT * FROM session_creations WHERE create_operation_id=?");
  const pending = new Map();

  function formatCreation(row) {
    if (!row) return undefined;
    return {
      sessionId: row.session_id,
      createOperationId: row.create_operation_id,
      initialOperationId: row.initial_operation_id ?? null,
      initialMessageSha256: row.initial_message_sha256 ?? null,
      initialMessageText: row.initial_message_text ?? null,
      agent: row.agent,
      cwd: row.cwd ?? null,
      model: row.model ?? null,
      title: row.title ?? null,
      firstMessageMode: row.first_message_mode ?? null,
      createdAt: row.created_at,
    };
  }

  function recordCreation(record) {
    if (!record?.sessionId || !record?.createOperationId || !record?.agent) return;
    saveCreation.run(
      record.sessionId,
      record.createOperationId,
      record.initialOperationId ?? null,
      record.initialMessageSha256 ?? null,
      record.initialMessageText ?? null,
      record.agent,
      record.cwd ?? null,
      record.model ?? null,
      record.title ?? null,
      record.firstMessageMode ?? null,
      record.createdAt ?? new Date().toISOString(),
    );
  }

  function fingerprints(scope, input) {
    const { operationId, clientOpId, ...payload } = input;
    return {
      fingerprint: sha(JSON.stringify([scope, payload])),
      normalized: sha(JSON.stringify([scope, canonical(payload)])),
    };
  }

  function releaseUncommittedClaim(id) {
    db.exec("BEGIN IMMEDIATE");
    try {
      const removed = releaseClaim.run(id).changes;
      if (removed) releaseRetention.run(id);
      db.exec("COMMIT");
    } catch (error) {
      db.exec("ROLLBACK");
      throw error;
    }
  }

  function run(scope, input, execute, replayAliases = []) {
    const id = input?.operationId ?? input?.clientOpId;
    if (id === undefined) return execute();
    if (!(validOperationId(id) || validRuntimeOperationId(id)) || (input.clientOpId !== undefined && input.clientOpId !== id)) {
      throw new HttpError(400, "INVALID_OPERATION", "请沿用同一个操作编号");
    }
    const { fingerprint, normalized } = fingerprints(scope, input);
    const at = Date.now();
    const slashCommand = scope.endsWith(":slash-commands/execute");
    let priorCheckpoint;
    db.exec("BEGIN IMMEDIATE");
    let claimed;
    try {
      expire.run(at - retention);
      claimed = claim.run(id, fingerprint, at).changes;
      if (claimed) saveNormalized.run(id, normalized);
      if (claimed && (slashCommand || scope.endsWith(":goal/clear") || scope === "create")) retainMutation.run(id);
      db.exec("COMMIT");
    } catch (error) {
      db.exec("ROLLBACK");
      throw error;
    }
    if (!claimed) {
      const prior = read.get(id);
      const priorNormalized = readNormalized.get(id)?.fingerprint;
      const sameInput = prior.fingerprint === fingerprint || priorNormalized === normalized ||
        replayAliases.some(alias => {
          const previous = fingerprints(alias.scope, alias.input);
          return prior.fingerprint === previous.fingerprint || priorNormalized === previous.normalized;
        });
      if (!sameInput) {
        throw new HttpError(409, "OP_CONFLICT", "该操作编号已用于另一条请求");
      }
      if (pending.has(id)) return pending.get(id).then(value => ({ ...value, replayed: true }));
      if (!prior.result) throw new HttpError(409, "SESSION_CHANGE_UNCERTAIN", "请刷新会话列表核对上次操作");
      const saved = JSON.parse(prior.result);
      if (saved.error) throw Object.assign(new HttpError(saved.error.status, saved.error.code, saved.error.message), saved.error);
      if (!saved.checkpoint) return { ...saved.value, replayed: true };
      priorCheckpoint = saved.value;
    }
    let nativeRecorded = Boolean(priorCheckpoint);
    let deferred = false;
    const provision = {
      previous: priorCheckpoint,
      checkpoint(value) {
        finish.run(JSON.stringify({ value, checkpoint: true }), id);
        nativeRecorded = true;
      },
      recordCreation(record) {
        recordCreation({ ...record, createOperationId: record?.createOperationId ?? id });
      },
      defer() { deferred = true; },
    };
    const job = Promise.resolve().then(() => execute(provision)).then((value) => {
      if (!deferred) finish.run(JSON.stringify({ value }), id);
      return value;
    }, (error) => {
      if (error instanceof HttpError && !nativeRecorded && error.preSideEffect === true) {
        if (pending.get(id) === job) pending.delete(id);
        releaseUncommittedClaim(id);
      } else if (error instanceof HttpError && ((!nativeRecorded && error.status < 500) || slashCommand)) {
        finish.run(JSON.stringify({ error: { status: error.status, code: error.code, message: error.message,
          ...(error.catalogRevision && { catalogRevision: error.catalogRevision }) } }), id);
      }
      throw error;
    }).finally(() => {
      if (pending.get(id) === job) pending.delete(id);
    });
    pending.set(id, job);
    return priorCheckpoint ? job.then(value => ({ ...value, replayed: true })) : job;
  }

  function receipt(operationId) {
    const row = read.get(operationId);
    if (!row) return;
    if (!row.result) return { operationId, receiptState: pending.has(operationId) ? "accepted" : "uncertain" };
    const saved = JSON.parse(row.result);
    if (saved.error) return { operationId, receiptState: "rejected", error: saved.error.code, message: saved.error.message,
      ...(saved.error.catalogRevision && { catalogRevision: saved.error.catalogRevision }) };
    if (saved.checkpoint) {
      if (saved.value.commandId) return { operationId, receiptState: "uncertain", result: saved.value };
      if (saved.value.deliveryOperationId) return { operationId, sessionId: saved.value.sessionId,
        receiptState: pending.has(operationId) ? "accepted" : "uncertain", result: saved.value };
      const { session, initialOperationId } = saved.value;
      const inFlight = pending.has(operationId);
      return {
        operationId, receiptState: inFlight ? "accepted" : "uncertain", canResume: !inFlight,
        sessionId: session.id, ...(initialOperationId ? { initialOperationId } : {}), result: saved.value,
      };
    }
    return { operationId, receiptState: saved.value?.commandId ? saved.value.receiptState : "completed", result: saved.value };
  }

  function creationBySession(sessionId) {
    return formatCreation(readCreationBySession.get(sessionId));
  }

  function creationByOperation(createOperationId) {
    return formatCreation(readCreationByOp.get(createOperationId));
  }

  async function close() {
    await Promise.allSettled(pending.values());
    db.close();
  }

  return { run, receipt, recordCreation, creationBySession, creationByOperation, close };
}
