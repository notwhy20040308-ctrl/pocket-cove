import { DatabaseSync } from "node:sqlite";
import { randomUUID } from "node:crypto";
import { clip, HttpError, now, sameSecret, sha } from "../../shared/common.mjs";
import { validOperationId } from "../../storage/operations.mjs";
import { validRuntimeOperationId } from "../../contracts/operation-key.mjs";
import { modelValue } from "../../contracts/model-settings.mjs";

const leaseMs = 180_000;
const idleAppliedMs = 15_000;
const defaultUncertainTtlMs = 45_000;
const promptOrigin = "https://aistudio.google.com";
const promptPath = /^(?:\/app)?\/prompts\/([A-Za-z0-9_-]{8,128})$/;
const err = (status, code, text) => new HttpError(status, code, text);
const offline = () => err(409, "WAITING_FOR_ACTIVE_TURN", "等已登记的 AI Studio 标签页返回");
const queueCleared = () => err(409, "QUEUE_CLEARED", "排队消息已取消");

function parseAuthorizedPromptUrl(url) {
  if (typeof url !== "string") return null;
  let parsed;
  try { parsed = new URL(url); } catch { return null; }
  const id = promptPath.exec(parsed.pathname)?.[1];
  if (!id || id === "new_chat" || url !== promptOrigin + parsed.pathname) return null;
  return { id, url };
}

export function studioConfig(input) {
  if (input === undefined) return;
  const allowDynamicSessions = input?.allowDynamicSessions === true;
  const rawSessions = input?.sessions === undefined && allowDynamicSessions ? [] : input?.sessions;
  if (typeof input?.browserKey !== "string" || input.browserKey.length < 32
      || !Array.isArray(rawSessions) || (!allowDynamicSessions && !rawSessions.length) || rawSessions.length > 32) {
    throw new Error("Configure aiStudio.browserKey and explicit aiStudio.sessions");
  }
  const sessions = new Map();
  for (const entry of rawSessions) {
    const { url, title } = entry ?? {};
    const parsed = parseAuthorizedPromptUrl(url);
    if (!parsed || sessions.has(parsed.id) || (title !== undefined && typeof title !== "string")) {
      throw new Error("Register each authorized AI Studio prompt with its exact saved URL");
    }
    sessions.set(parsed.id, { url: parsed.url, title: title?.trim() });
  }
  const uncertainTtlMs = Number.isFinite(input?.uncertainTtlMs) && input.uncertainTtlMs > 0 ? input.uncertainTtlMs : undefined;
  return { browserKey: input.browserKey, sessions, allowDynamicSessions, ...(uncertainTtlMs ? { uncertainTtlMs } : {}) };
}

const validIndex = value => Number.isSafeInteger(value) && value >= 0;
const isObject = value => value !== null && typeof value === "object" && !Array.isArray(value);
const commandId = value => validOperationId(value) || validRuntimeOperationId(value);
const maxText = 120000;
const maxMessageText = 1_000_000;
const maxHistory = 10_000;
const toolKeys = ["structuredOutputs", "codeExecution", "functionCalling", "googleSearch", "googleMaps", "urlContext"];
const validToolKey = key => typeof key === "string" && /^[A-Za-z][A-Za-z0-9_-]{0,63}$/.test(key)
  && !["__proto__", "constructor", "prototype"].includes(key);

const settingsFields = {
  systemInstructions: value => typeof value === "string" && value.length <= maxText,
  modelId: modelValue, thinkingLevel: modelValue,
  temperature: Number.isFinite, topP: Number.isFinite,
  maxOutputLength: value => Number.isSafeInteger(value) && value > 0,
};

function pageSettings(input, patch = false) {
  const invalid = () => err(422, "STUDIO_CONFIG_INVALID", "请核对页面参数的名称和值");
  if (!isObject(input)) {
    if (patch) throw invalid();
    return {};
  }
  const result = {};
  for (const [key, valid] of Object.entries(settingsFields)) {
    if (!Object.hasOwn(input, key)) continue;
    if (valid(input[key])) result[key] = input[key];
    else if (patch) throw invalid();
  }
  if (isObject(input.tools)) {
    const entries = Object.entries(input.tools);
    const known = new Set(toolKeys);
    const orderedKeys = [
      ...toolKeys.filter(key => Object.hasOwn(input.tools, key)),
      ...entries.map(([key]) => key).filter(key => !known.has(key)).sort(),
    ];
    const tools = {};
    for (const key of orderedKeys) {
      if (!validToolKey(key) || typeof input.tools[key] !== "boolean") continue;
      if (Object.keys(tools).length >= 64) break;
      tools[key] = input.tools[key];
    }
    if (Object.keys(tools).length) result.tools = tools;
    if (patch && (entries.length === 0 || entries.length > 64 || Object.keys(tools).length !== entries.length)) throw invalid();
  }
  if (patch) {
    if (!Object.keys(result).length || Object.keys(input).some(key => !Object.hasOwn(result, key))) throw invalid();
  } else {
    for (const key of ["availableModels", "thinkingLevels"]) {
      if (Array.isArray(input[key])) result[key] = [...new Set(input[key].filter(modelValue))].slice(0, 256);
    }
  }
  return result;
}

// Older page scripts and stored snapshots report only these two observed settings.
export function observedSettings(snapshot) {
  const config = pageSettings(snapshot.studioConfig);
  const legacy = snapshot.modelSettings;
  if (!config.modelId && modelValue(legacy?.modelId)) config.modelId = legacy.modelId;
  if (!config.thinkingLevel && modelValue(legacy?.thinking)) config.thinkingLevel = legacy.thinking;
  return config;
}

function normalized(snapshot, previous, liveTurn) {
  const history = snapshot?.history;
  if (!Array.isArray(history) || history.length > maxHistory || history.some((row) =>
    !["user", "model"].includes(row?.role) || typeof row.text !== "string"
    || (!row.text.trim() && !(row.role === "model" && typeof row.thoughts === "string" && row.thoughts.trim()))
    || row.text.length > maxMessageText || (row.thoughts !== undefined && typeof row.thoughts !== "string")
    || (row.turnIndex !== undefined && !validIndex(row.turnIndex)))) {
    throw err(422, "STUDIO_SNAPSHOT_INVALID", "AI Studio 返回的会话格式有误");
  }
  const config = observedSettings(snapshot);
  const { modelId, thinkingLevel: thinking } = config;
  const historyScope = ["full", "viewport", "mirror"].includes(snapshot.historyScope) ? snapshot.historyScope : undefined;
  return {
    title: typeof snapshot.title === "string" ? clip(snapshot.title.trim(), 120) : "",
    ...(snapshot.transcriptVersion === 2 ? { transcriptVersion: 2 } : {}),
    ...(historyScope ? { historyScope } : {}),
    history: history.map(({ role, text, turnIndex, thoughts }, index) => {
      // Preserve pre-upgrade rows' cursor format. Newly observed rows also need
      // a stable message ID when the bridge uses array positions as turn indices.
      const prior = previous?.history[index];
      const useIndex = !prior || prior.turnIndex !== undefined || liveTurn?.turnIndex === index;
      const sameTurn = liveTurn?.turnIndex === (turnIndex ?? index) && role === "model" && text.startsWith(liveTurn.text);
      const summary = thoughts ?? (sameTurn ? liveTurn.thoughts : undefined) ??
        (prior && sameRow(prior, { role, text }) && (prior.turnIndex ?? index) === (turnIndex ?? index) ? prior.thoughts : undefined);
      return { role, text, ...(turnIndex !== undefined || useIndex ? { turnIndex: turnIndex ?? index } : {}),
        ...(summary ? { thoughts: clip(summary, maxText) } : {}) };
    }),
    studioConfig: config,
    ...(modelValue(modelId) ? { modelSettings: { modelId, thinking: modelValue(thinking) ? thinking : null } } : {}),
  };
}

function rowBodyMatches(oldRow, newRow, previous, incoming, allowGrow = false) {
  if (!oldRow || !newRow || oldRow.role !== newRow.role) return false;
  if (sameRow(oldRow, newRow)) return true;
  const priorText = messageBody(oldRow, previous);
  const nextText = messageBody(newRow, incoming);
  if (priorText === nextText) return true;
  return allowGrow && oldRow.role === "model" && priorText.length > 0 && nextText.startsWith(priorText);
}

// Preserve earlier archived turns when Google AI Studio virtualizes long chats
// and only exposes the visible viewport slice (bottom, middle, or top window).
function mergeViewportHistory(previous, incoming, explicitDelete = false) {
  if (explicitDelete || !previous?.history?.length || !incoming?.history?.length) return incoming;
  const before = previous.history;
  const after = incoming.history;
  const viewport = incoming.historyScope === "viewport";
  if (!viewport && after.length >= before.length) return incoming;

  const mergeRow = (oldRow, freshRow, idx) => ({
    ...freshRow,
    turnIndex: oldRow?.turnIndex ?? idx,
    ...(!freshRow.thoughts && oldRow?.thoughts ? { thoughts: oldRow.thoughts } : {}),
  });

  // 1. Rightmost overlap anchor (bottom viewport slice + optional newly appended turns).
  // Restrict implicit (non-viewport) merge strictly to k >= 1 so genuine tail deletions from index 0 keep their exact semantics.
  const minK = viewport ? 0 : 1;
  for (let k = before.length - 1; k >= minK; k--) {
    const overlap = Math.min(after.length, before.length - k);
    if (overlap <= 0) continue;
    let ok = true;
    for (let j = 0; j < overlap; j++) {
      const isTailGrow = k + j === before.length - 1;
      if (!rowBodyMatches(before[k + j], after[j], previous, incoming, isTailGrow)) {
        ok = false;
        break;
      }
    }
    if (!ok) continue;
    // Matched a top/middle/bottom slice inside previous.history (with optional new turns past the tail).
    const prefix = before.slice(0, k);
    const mergedOverlap = [];
    for (let j = 0; j < overlap; j++) {
      mergedOverlap.push(mergeRow(before[k + j], after[j], k + j));
    }
    const suffix = k + overlap < before.length
      ? before.slice(k + overlap)
      : after.slice(overlap).map((row, offset) => ({
          ...row,
          turnIndex: before.length + offset,
        }));
    const mergedHistory = [...prefix, ...mergedOverlap, ...suffix];
    // Never return a shorter result than previous on an implicit viewport merge.
    if (mergedHistory.length < before.length) continue;
    const { historyScope: _scope, ...rest } = incoming;
    return { ...rest, history: mergedHistory };
  }

  // 2. Explicit viewport slice with zero overlap (e.g. user chatted past a virtualized gap):
  // never discard the locally archived prefix; append newly observed turns after it.
  if (viewport) {
    const appended = after.map((row, offset) => ({
      ...row,
      turnIndex: before.length + offset,
    }));
    const { historyScope: _scope, ...rest } = incoming;
    return { ...rest, history: [...before, ...appended] };
  }
  return incoming;
}

function sameRow(a, b) {
  return a.role === b?.role && a.text === b.text;
}

function comparable(text) {
  return text.replace(/\r\n?/g, "\n").trim();
}

// v0.6.0 sometimes saved a flattened UI heading as the first line of a turn.
function messageBody(row, snapshot) {
  const text = comparable(row.text);
  if (snapshot.transcriptVersion === 2) return text;
  const header = /^(User|Model|用户|模型)(?:[^\S\n]+\d{1,2}:\d{2}(?:[^\S\n]*[ap]m)?)?[^\S\n]*(?:\n+|$)/i.exec(text);
  if (header && (/^(user|用户)$/i.test(header[1]) === (row.role === "user"))) return text.slice(header[0].length).trimStart();
  return text;
}

function replyText(snapshot, start) {
  if (!snapshot || !validIndex(start)) return;
  for (let i = start + 1; snapshot.history[i]?.role === "model"; i++) {
    const answer = snapshot.history[i];
    if (messageBody(answer, snapshot)) return answer.text;
  }
}

// Align the entire saved prefix, including the old append position. Never
// search for the first occurrence of a prompt that the user may have repeated.
function alignHistory(previous, incoming) {
  const before = previous.history;
  const after = incoming.history;
  const positions = [];
  let next = 0;
  for (let i = 0; i < before.length; i++, next++) {
    positions[i] = next;
    let old = before[i];
    const fresh = after[next];
    if (old.role !== fresh?.role) return;
    if (sameRow(old, fresh)) continue;
    if (old.role === "model" && old.thoughts && !messageBody(old, previous) &&
      messageBody(fresh, incoming) && before[i + 1]?.role === "model") {
      positions[++i] = next;
      old = before[i];
    }
    const priorText = messageBody(old, previous);
    const nextText = messageBody(fresh, incoming);
    if (priorText !== nextText && !(i === before.length - 1 && old.role === "model" && nextText.startsWith(priorText))) return;
  }
  positions[before.length] = next;
  // A collapsed panel may not have rendered its summary after the reload.
  // Copy it only after the complete old prefix has been accounted for.
  for (const [i, old] of before.entries()) {
    if (old.thoughts && !after[positions[i]].thoughts) after[positions[i]].thoughts = old.thoughts;
  }
  return positions;
}

function findRelocatedStart(previous, incoming, current) {
  if (!incoming || current?.text == null) return undefined;
  const targetText = comparable(current.text);
  let priorSameCount = 0;
  if (previous && validIndex(current.start_index)) {
    const limit = Math.min(current.start_index, previous.history.length);
    for (let i = 0; i < limit; i++) {
      const item = previous.history[i];
      if (item.role === "user" && (comparable(item.text) === targetText || messageBody(item, previous) === targetText)) {
        priorSameCount++;
      }
    }
  }
  const matches = [];
  for (let i = 0; i < incoming.history.length; i++) {
    const item = incoming.history[i];
    if (item.role === "user" && (comparable(item.text) === targetText || messageBody(item, incoming) === targetText)) {
      matches.push(i);
    }
  }
  if (matches.length <= priorSameCount) return undefined;
  const pool = matches.slice(priorSameCount);
  if (!validIndex(current.start_index)) return pool.at(-1);
  return pool.reduce((best, idx) => (Math.abs(idx - current.start_index) <= Math.abs(best - current.start_index) ? idx : best));
}

function normalizedLive(turn) {
  if (!validIndex(turn?.turnIndex) || turn.role !== "model" || turn.streaming !== true
    || typeof turn.text !== "string" || (turn.thoughts !== undefined && typeof turn.thoughts !== "string")) {
    throw err(422, "STUDIO_LIVE_TURN_INVALID", "请核对正在生成的网页轮次");
  }
  return { turnIndex: turn.turnIndex, role: "model", streaming: true, text: clip(turn.text, maxMessageText),
    ...(turn.thoughts !== undefined ? { thoughts: clip(turn.thoughts, maxText) } : {}) };
}

export function aiStudioBrowser(studio, database, options = {}) {
  if (!studio) return;
  const uncertainTtlMs = Number.isFinite(options?.uncertainTtlMs) && options.uncertainTtlMs > 0
    ? options.uncertainTtlMs
    : (Number.isFinite(studio?.uncertainTtlMs) && studio.uncertainTtlMs > 0 ? studio.uncertainTtlMs : defaultUncertainTtlMs);
  const db = new DatabaseSync(database);
  db.exec("PRAGMA journal_mode=WAL; PRAGMA synchronous=FULL; PRAGMA busy_timeout=1000");
  db.exec(`CREATE TABLE IF NOT EXISTS snapshots (
    session TEXT PRIMARY KEY, body TEXT NOT NULL, updated_at TEXT NOT NULL
  );
  CREATE TABLE IF NOT EXISTS snapshot_archives (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    session TEXT NOT NULL,
    digest TEXT NOT NULL,
    turn_count INTEGER NOT NULL,
    body TEXT NOT NULL,
    saved_at TEXT NOT NULL,
    UNIQUE(session, digest)
  );
  CREATE INDEX IF NOT EXISTS studio_archives_session ON snapshot_archives(session, id DESC);
  CREATE TABLE IF NOT EXISTS registered_sessions (
    id TEXT PRIMARY KEY, url TEXT NOT NULL, title TEXT, updated_at TEXT NOT NULL
  );
  CREATE TABLE IF NOT EXISTS tab_leases (
    session_id TEXT PRIMARY KEY, connection_id TEXT, worker_id TEXT NOT NULL, until_ms INTEGER NOT NULL,
    last_exchange_at INTEGER NOT NULL, last_lease_at INTEGER NOT NULL, page_lifecycle TEXT NOT NULL, last_wake_json TEXT
  );
  CREATE TABLE IF NOT EXISTS outbox (
    id TEXT PRIMARY KEY, session TEXT NOT NULL, digest TEXT NOT NULL, text TEXT, state TEXT NOT NULL,
    worker TEXT, start_index INTEGER, seen INTEGER NOT NULL DEFAULT 0
  );
  CREATE INDEX IF NOT EXISTS studio_outbox_session ON outbox(session,state);
  CREATE TABLE IF NOT EXISTS control_commands (
    id TEXT PRIMARY KEY, session TEXT NOT NULL, body TEXT NOT NULL, state TEXT NOT NULL,
    worker TEXT, target TEXT, error TEXT
  );
  CREATE INDEX IF NOT EXISTS studio_controls_session ON control_commands(session,state);`);
  if (!db.prepare("PRAGMA table_info(outbox)").all().some(column => column.name === "detached_result")) {
    db.exec("ALTER TABLE outbox ADD COLUMN detached_result TEXT");
  }
  if (!db.prepare("PRAGMA table_info(outbox)").all().some(column => column.name === "settlement_reason")) {
    db.exec("ALTER TABLE outbox ADD COLUMN settlement_reason TEXT");
  }
  if (!db.prepare("PRAGMA table_info(outbox)").all().some(column => column.name === "uncertain_since")) {
    db.exec("ALTER TABLE outbox ADD COLUMN uncertain_since INTEGER");
  }
  const readRegistered = db.prepare("SELECT id,url,title,updated_at FROM registered_sessions WHERE id=?");
  const listRegistered = db.prepare("SELECT id,url,title,updated_at FROM registered_sessions ORDER BY updated_at DESC LIMIT 64");
  const upsertRegistered = db.prepare(`INSERT INTO registered_sessions(id,url,title,updated_at) VALUES (?,?,?,?)
    ON CONFLICT(id) DO UPDATE SET url=excluded.url,title=coalesce(NULLIF(excluded.title,''),registered_sessions.title),updated_at=excluded.updated_at`);
  const deleteRegistered = db.prepare("DELETE FROM registered_sessions WHERE id=?");
  const readLatest = db.prepare("SELECT body,updated_at FROM snapshots WHERE session=?");
  const readMetadata = db.prepare("SELECT json_extract(body, '$.title') AS title, json_extract(body, '$.modelSettings.modelId') AS model, updated_at AS updatedAt FROM snapshots WHERE session=?");
  const saveSnapshot = db.prepare(`INSERT INTO snapshots VALUES (?,?,?) ON CONFLICT(session)
    DO UPDATE SET body=excluded.body,updated_at=excluded.updated_at WHERE body<>excluded.body`);
  const saveArchive = db.prepare(`INSERT OR IGNORE INTO snapshot_archives(session,digest,turn_count,body,saved_at)
    VALUES (?,?,?,?,?)`);
  const listArchives = db.prepare(`SELECT id,digest,turn_count AS turnCount,saved_at AS savedAt,body
    FROM snapshot_archives WHERE session=? ORDER BY id DESC LIMIT ?`);
  const lookup = db.prepare("SELECT * FROM outbox WHERE id=?");
  const waiting = db.prepare("SELECT * FROM outbox WHERE session=? AND state='queued' ORDER BY rowid LIMIT 1");
  const active = db.prepare("SELECT * FROM outbox WHERE session=? AND state IN ('dispatching','applied','uncertain') LIMIT 1");
  const insert = db.prepare("INSERT INTO outbox(id,session,digest,text,state) VALUES(?,?,?,?,'queued')");
  const claim = db.prepare("UPDATE outbox SET state='dispatching',worker=?,start_index=? WHERE id=? AND state='queued'");
  const rejectQueued = db.prepare(`UPDATE outbox SET state='rejected',text=NULL
    WHERE session=? AND state='queued' AND worker IS NULL AND start_index IS NULL AND seen=0 RETURNING id`);
  const mark = db.prepare(`UPDATE outbox SET state=?,seen=max(seen,?),uncertain_since=NULL
    WHERE id=? AND state NOT IN ('completed','rejected','unconfirmed')`);
  const markUncertain = db.prepare(`UPDATE outbox SET state='uncertain',uncertain_since=coalesce(uncertain_since,?)
    WHERE id=? AND state NOT IN ('completed','rejected','unconfirmed')`);
  const markUnconfirmed = db.prepare(`UPDATE outbox SET state='unconfirmed',text=NULL,settlement_reason=?,uncertain_since=NULL
    WHERE id=? AND state='uncertain'`);
  const complete = db.prepare("UPDATE outbox SET state='completed',seen=1,text=NULL,settlement_reason=NULL,uncertain_since=NULL WHERE id=?");
  const completeWithReason = db.prepare("UPDATE outbox SET state='completed',seen=1,text=NULL,settlement_reason=?,uncertain_since=NULL WHERE id=?");
  const terminalOutboxStates = new Set(["completed", "rejected", "unconfirmed"]);
  const relocate = db.prepare("UPDATE outbox SET start_index=? WHERE id=?");
  const affectedReplies = db.prepare("SELECT id,start_index FROM outbox WHERE session=? AND state='completed' AND start_index>=?");
  const detach = db.prepare("UPDATE outbox SET detached_result=?,start_index=NULL WHERE id=?");
  const bindings = db.prepare("SELECT id,start_index FROM outbox WHERE session=? AND seen=1 AND start_index>=? AND start_index<?");
  const live = new Map();
  const deleteLease = db.prepare("DELETE FROM tab_leases WHERE session_id=?");
  const saveLease = db.prepare(`INSERT INTO tab_leases
    (session_id,connection_id,worker_id,until_ms,last_exchange_at,last_lease_at,page_lifecycle,last_wake_json)
    VALUES (?,?,?,?,?,?,?,?) ON CONFLICT(session_id) DO UPDATE SET
    connection_id=excluded.connection_id, worker_id=excluded.worker_id, until_ms=excluded.until_ms,
    last_exchange_at=excluded.last_exchange_at, last_lease_at=excluded.last_lease_at,
    page_lifecycle=excluded.page_lifecycle, last_wake_json=excluded.last_wake_json`);
  function persistLease(id, link) {
    saveLease.run(id, link.connectionId ?? null, link.worker, link.until, link.lastExchangeAt, link.lastLeaseAt,
      link.pageLifecycle, link.lastWake ? JSON.stringify(link.lastWake) : null);
  }
  const startupAt = Date.now();
  db.prepare("DELETE FROM tab_leases WHERE until_ms<=?").run(startupAt);
  const unexpired = db.prepare(`SELECT l.*, EXISTS(SELECT 1 FROM registered_sessions WHERE id=l.session_id) AS registered
    FROM tab_leases l WHERE until_ms>?`);
  for (const row of unexpired.all(startupAt)) {
    if (!studio.sessions.has(row.session_id) && !(studio.allowDynamicSessions && row.registered)) {
      deleteLease.run(row.session_id);
      continue;
    }
    live.set(row.session_id, { connectionId: row.connection_id ?? undefined, worker: row.worker_id, until: row.until_ms,
      lastExchangeAt: row.last_exchange_at, lastLeaseAt: row.last_lease_at, pageLifecycle: row.page_lifecycle,
      lastWake: row.last_wake_json ? JSON.parse(row.last_wake_json) : undefined, busy: false, currentTurnId: null });
  }
  const signalEpoch = randomUUID();
  let revision = 0;
  const listeners = new Set();
  const queued = db.prepare(`SELECT EXISTS(SELECT 1 FROM outbox WHERE session=? AND state='queued')
    OR EXISTS(SELECT 1 FROM control_commands WHERE session=? AND state='queued') AS present`);

  function signalPending(id) {
    const link = live.get(id);
    if (!link || link.until <= Date.now() || link.pageLifecycle === "discarded") return;
    link.revision = ++revision;
    for (const listener of listeners) listener(id, link);
  }

  // A new worker rechecks queued rows. Subsequent polls only replay newer enqueues,
  // so a busy page with a draft can leave its command queued without a wake loop.
  function pendingSignal(cursor, owners, timeoutMs, signal) {
    const cursorValue = cursor?.startsWith(signalEpoch + ".") ? Number(cursor.slice(signalEpoch.length + 1)) : NaN;
    const after = Number.isSafeInteger(cursorValue) && cursorValue >= 0 && cursorValue <= revision ? cursorValue : -1;
    const reply = sessionIds => ({ wake: sessionIds.length > 0, sessionIds, cursor: signalEpoch + "." + revision });
    const matches = link => !owners || owners.has(link.connectionId);
    const ids = [];
    if (!signal.aborted && after !== revision) {
      for (const [id, link] of live) {
        if ((link.revision ?? 0) > after && link.until > Date.now() && link.pageLifecycle !== "discarded"
            && matches(link) && (link.stopUntil > Date.now() || queued.get(id, id).present)) ids.push(id);
      }
    }
    if (ids.length || signal.aborted) return Promise.resolve(reply(ids));
    return new Promise(resolve => {
      function finish(ids) {
        clearTimeout(timer);
        listeners.delete(notify);
        signal.removeEventListener("abort", cancel);
        resolve(reply(ids));
      }
      function notify(id, link) {
        if (id === undefined) cancel();
        else if (matches(link)) finish([id]);
      }
      const cancel = () => finish([]);
      const timer = setTimeout(cancel, timeoutMs);
      listeners.add(notify);
      signal.addEventListener("abort", cancel, { once: true });
    });
  }
  const idleObserved = new Map();
  const readControl = db.prepare("SELECT * FROM control_commands WHERE id=?");
  const insertControl = db.prepare("INSERT INTO control_commands(id,session,body,state,target) VALUES(?,?,?,'queued',?)");
  const nextControl = db.prepare("SELECT * FROM control_commands WHERE session=? AND state IN ('queued','dispatching') ORDER BY rowid LIMIT 1");
  const updateControl = db.prepare("UPDATE control_commands SET state=?,worker=?,error=? WHERE id=?");
  const invalidateControls = db.prepare("UPDATE control_commands SET state='failed',error='SESSION_UNREGISTERED' WHERE session=? AND state IN ('queued','dispatching')");
  const snapshotCache = new Map();

  function registration(id) {
    const fixed = studio.sessions.get(id);
    if (fixed) return fixed;
    if (!studio.allowDynamicSessions) return undefined;
    const row = readRegistered.get(id);
    return row ? { url: row.url, title: row.title || undefined, dynamic: true } : undefined;
  }
  function hasSession(id) {
    return Boolean(registration(id));
  }
  function listSessionIds() {
    const ids = new Set(studio.sessions.keys());
    if (studio.allowDynamicSessions) {
      for (const row of listRegistered.all()) ids.add(row.id);
    }
    return [...ids];
  }
  function stored(id) {
    if (snapshotCache.has(id)) return snapshotCache.get(id);
    const row = readLatest.get(id);
    if (!row) return;
    const result = { ...JSON.parse(row.body), updatedAt: row.updated_at, stamp: sha(row.body) };
    snapshotCache.set(id, result);
    if (snapshotCache.size > 4) snapshotCache.delete(snapshotCache.keys().next().value);
    return result;
  }
  function pageLifecycle(payload) {
    return ["active", "frozen", "discarded"].includes(payload?.pageLifecycle) ? payload.pageLifecycle : "unknown";
  }
  function wakeObservation(payload) {
    const wake = payload?.lastWake;
    if (!["active", "inactive", "timeout", "unreachable"].includes(wake?.result)
      || !Number.isSafeInteger(wake.at) || wake.at < 0) return;
    const phase = ["idle", "lock", "register", "exchange", "page"].includes(wake.phase) ? wake.phase : "unknown";
    return { at: wake.at, result: wake.result, phase };
  }
  function expireUncertain(id, nowMs = Date.now()) {
    const current = active.get(id);
    if (current?.state !== "uncertain" || current.uncertain_since == null) return false;
    if (nowMs - current.uncertain_since < uncertainTtlMs) return false;
    if (markUnconfirmed.run("uncertain_timeout", current.id).changes > 0) {
      idleObserved.delete(current.id);
      return true;
    }
    return false;
  }
  function status(id) {
    expireUncertain(id);
    const link = live.get(id);
    const current = active.get(id);
    const online = (link?.until ?? 0) > Date.now();
    const liveTurn = online && link.busy ? link.liveTurn : undefined;
    let livePrompt;
    if (current?.state === "applied" || (current?.state === "dispatching" &&
        (!link?.busy || link.pendingOperationId === current.id))) {
      const saved = stored(id);
      // start_index is the append position at claim time. Earlier identical
      // prompts belong to other turns, even when the last saved row is a user.
      if (saved && current.start_index === saved.history.length) {
        livePrompt = { operationId: current.id, text: current.text,
          turnIndex: liveTurn ? Math.max(0, liveTurn.turnIndex - 1) : saved.history.length };
      }
    }
    return {
      online, canInterruptTurn: online && link.busy, currentTurnId: online ? link.currentTurnId : null,
      ...(link && { browserActivity: {
        lastLeaseAt: link.lastLeaseAt, lastExchangeAt: link.lastExchangeAt, lastWake: link.lastWake,
        pageLifecycle: link.pageLifecycle, waitingForPageResume: online && link.pageLifecycle === "frozen",
      } }),
      liveTurn, livePrompt,
      state: current?.state === "uncertain" ? "waiting" : current || (online && link.busy)
        ? "running" : waiting.get(id) ? "waiting" : "idle",
    };
  }
  const rejectedFact = (id, operationId) => ({ operationId, sessionId: "aistudio:" + id,
    state: "rejected", nativeRef: operationId, reasonCode: "QUEUE_CLEARED" });
  function fact(id, operationId) {
    expireUncertain(id);
    const row = lookup.get(operationId);
    if (row?.session !== id) return;
    if (row.state === "rejected") return rejectedFact(id, operationId);
    if (row.state === "unconfirmed") {
      return {
        operationId, sessionId: "aistudio:" + id, state: "unconfirmed", nativeRef: operationId,
        ...(row.settlement_reason ? { settlementReason: row.settlement_reason } : {}),
      };
    }
    if (!["queued", "applied", "completed"].includes(row.state)) return;
    const result = row.state === "completed"
      ? row.detached_result ?? replyText(stored(id), row.start_index) : undefined;
    return {
      operationId, sessionId: "aistudio:" + id, state: row.state, nativeRef: operationId,
      ...(row.text !== null ? { observedText: row.text } : {}),
      ...(result !== undefined ? { result } : {}),
      ...(row.settlement_reason ? { settlementReason: row.settlement_reason } : {}),
    };
  }
  const command = (row, startIndex) => ({ operationId: row.id, text: row.text, startIndex });

  function targetRow(history, turnIndex) {
    return history?.find((row, index) => (row.turnIndex ?? index) === turnIndex);
  }
  function enqueueControl(id, operationId, content) {
    if (!hasSession(id)) throw err(404, "SESSION_NOT_FOUND", "该会话未登记");
    if (!commandId(operationId)) throw err(422, "INVALID_OPERATION", "请提供有效操作编号");
    const body = JSON.stringify(content);
    const previous = readControl.get(operationId);
    if (previous) {
      if (previous.session !== id || previous.body !== body) throw err(409, "OP_CONFLICT", "该操作编号已用于另一条指令");
      return;
    }
    const saved = stored(id);
    if (!status(id).online || !saved) throw offline();
    let target = null;
    if (content.kind === "turn_action") {
      const row = targetRow(saved.history, content.turnIndex);
      if (!row || (content.action === "rerun" && row.role !== "model")) {
        throw err(409, "STUDIO_TURN_CHANGED", "请刷新并选择可操作的轮次");
      }
      target = sha(JSON.stringify([row.role, row.text]));
    }
    insertControl.run(operationId, id, body, target);
    signalPending(id);
  }

  function acknowledgeControl(id, worker, receipt) {
    if (!commandId(receipt?.operationId) || !["applied", "completed", "failed"].includes(receipt.state)
      || (receipt.error !== undefined && typeof receipt.error !== "string")) {
      throw err(422, "STUDIO_CONTROL_RECEIPT_INVALID", "请核对页面指令回执");
    }
    const row = readControl.get(receipt.operationId);
    if (row?.session !== id || row.worker !== worker) throw err(409, "STUDIO_RECEIPT_MISMATCH", "回执与原页面指令不匹配");
    if (["dispatching", "applied"].includes(row.state)) {
      updateControl.run(receipt.state, worker, receipt.error ? clip(receipt.error, 1024) : null, row.id);
    }
  }

  function claimControl(id, worker, history) {
    const row = nextControl.get(id);
    if (!row) return;
    if (row.worker && row.worker !== worker) {
      updateControl.run("failed", row.worker, "STUDIO_WORKER_CHANGED", row.id);
      return;
    }
    const content = JSON.parse(row.body);
    if (row.target) {
      const target = targetRow(history, content.turnIndex);
      if (!target || row.target !== sha(JSON.stringify([target.role, target.text]))) {
        updateControl.run("failed", worker, "STUDIO_TURN_CHANGED", row.id);
        return;
      }
    }
    if (!row.worker) updateControl.run("dispatching", worker, null, row.id);
    return { operationId: row.id, ...content };
  }

  return {
    authenticate: (key) => sameSecret(key, studio.browserKey),
    allowDynamicSessions: () => studio.allowDynamicSessions,
    registration, hasSession, listSessionIds, pendingSignal,
    registerSession(id, payload) {
      if (!studio.allowDynamicSessions) {
        throw err(403, "STUDIO_DYNAMIC_REGISTRATION_DISABLED", "网关未开启 AI Studio 动态会话接入");
      }
      const parsed = parseAuthorizedPromptUrl(payload?.url);
      if (!parsed || parsed.id !== id) {
        throw err(422, "STUDIO_URL_INVALID", "请先发送并保存 AI Studio 会话，再点击接入");
      }
      const title = typeof payload?.title === "string" ? clip(payload.title.trim(), 120) : "";
      upsertRegistered.run(id, parsed.url, title, now());
      return { id, url: parsed.url, title, registered: true };
    },
    unregisterSession(id) {
      if (!studio.allowDynamicSessions) {
        throw err(403, "STUDIO_DYNAMIC_REGISTRATION_DISABLED", "网关未开启 AI Studio 动态会话接入");
      }
      let removed, cancellations;
      db.exec("BEGIN IMMEDIATE");
      try {
        removed = deleteRegistered.run(id).changes > 0;
        deleteLease.run(id);
        cancellations = rejectQueued.all(id).map(row => rejectedFact(id, row.id));
        invalidateControls.run(id);
        db.exec("COMMIT");
      } catch (error) {
        db.exec("ROLLBACK");
        throw error;
      }
      const curActive = active.get(id);
      if (curActive) idleObserved.delete(curActive.id);
      live.delete(id);
      return { id, unregistered: removed, cancellations };
    },
    updateTabLease(id, payload, closed, observeOnly = false) {
      const link = live.get(id);
      const { connectionId, workerId } = payload ?? {};
      if (!validOperationId(connectionId) || !validOperationId(workerId)) {
        throw err(422, "STUDIO_LEASE_INVALID", "标签页标识无效");
      }
      if (link?.connectionId !== connectionId || link.worker !== workerId) return { renewed: false };
      const observed = { ...link, pageLifecycle: pageLifecycle(payload), lastWake: wakeObservation(payload) ?? link.lastWake };
      const at = Date.now();
      const renewed = !closed && !observeOnly && link.until > at;
      if (closed) {
        deleteLease.run(id);
        live.set(id, { until: 0, pageLifecycle: observed.pageLifecycle, lastWake: observed.lastWake,
          lastExchangeAt: link.lastExchangeAt, lastLeaseAt: link.lastLeaseAt });
      } else {
        if (renewed) {
          observed.lastLeaseAt = at;
          observed.until = at + leaseMs;
        }
        if (observed.until > at) persistLease(id, observed);
        live.set(id, observed);
      }
      if (idleObserved.size && (closed || observed.pageLifecycle === "frozen" || observed.pageLifecycle === "discarded")) {
        const current = active.get(id);
        if (current) idleObserved.delete(current.id);
      }
      return { renewed };
    },
    stored, metadata: (id) => readMetadata.get(id),
    archives: (id, limit = 20) => listArchives.all(id, limit).map(row => ({
      id: row.id, digest: row.digest, turnCount: row.turnCount, savedAt: row.savedAt, snapshot: JSON.parse(row.body),
    })),
    status, fact,
    turnAction(id, input) {
      const { operationId, action, turnIndex, text } = input ?? {};
      if (!validIndex(turnIndex) || !["edit", "delete", "rerun"].includes(action)
        || (action === "edit" && (typeof text !== "string" || !text.trim() || text.length > maxText))) {
        throw err(422, "STUDIO_TURN_ACTION_INVALID", "请核对轮次、操作和编辑内容");
      }
      enqueueControl(id, operationId, { kind: "turn_action", action, turnIndex, ...(action === "edit" ? { text } : {}) });
      return { ok: true, operationId, action, turnIndex, state: "queued" };
    },
    patchStudioConfig(id, input) {
      const { operationId, ...fields } = input ?? {};
      enqueueControl(id, operationId, { kind: "studio_config", patch: pageSettings(fields, true) });
      return { ok: true, operationId, state: "queued" };
    },
    requestStop(id, expectedTurnId) {
      const { currentTurnId } = status(id);
      if (expectedTurnId && expectedTurnId !== currentTurnId) throw err(409, "TURN_CHANGED", "原网页轮次已变化");
      if (!currentTurnId) return false;
      live.get(id).stopUntil = Date.now() + 15000;
      signalPending(id);
      return true;
    },
    cancelQueued(id) {
      return rejectQueued.all(id).map(row => rejectedFact(id, row.id));
    },
    bindings(id, start, end) {
      return new Map(bindings.all(id, start, end).map((row) => [row.start_index, row.id]));
    },
    enqueue(id, text, operationId) {
      const digest = sha(JSON.stringify([id, text]));
      const previous = lookup.get(operationId);
      if (previous) {
        if (previous.digest !== digest) throw err(409, "OP_CONFLICT", "该操作编号已用于另一条消息");
        if (previous.state === "rejected") throw queueCleared();
        return { ticket: operationId };
      }
      if (!hasSession(id) || !stored(id)) throw offline();
      // Keep the unique identity after completion, with the prompt retained in the registered transcript only.
      insert.run(operationId, id, digest, text);
      signalPending(id);
      return { ticket: operationId };
    },
    exchange(id, payload, canDispatch) {
      const { url, workerId, connectionId, snapshot, receipt, busy, draftPresent, pendingOperationId } = payload ?? {};
      const reg = registration(id);
      const parsedUrl = parseAuthorizedPromptUrl(url);
      const urlMatches = reg && parsedUrl && parsedUrl.id === id && (reg.url === url || reg.dynamic);
      if (!reg || !urlMatches || !validOperationId(workerId)) {
        throw err(404, "STUDIO_PROMPT_NOT_REGISTERED", "请选择本机登记的 AI Studio 测试会话");
      }
      if ((connectionId !== undefined && !validOperationId(connectionId))
          || (pendingOperationId !== null && !(validOperationId(pendingOperationId) || validRuntimeOperationId(pendingOperationId)))
          || typeof busy !== "boolean" || typeof draftPresent !== "boolean") {
        throw err(422, "STUDIO_EXCHANGE_INVALID", "请更新本机 AI Studio 桥");
      }
      const link = live.get(id);
      const current = active.get(id);
      let row;
      let receiptState;
      if (receipt !== undefined) {
        const claimed = lookup.get(receipt?.operationId);
        if (!claimed?.worker || claimed.session !== id || pendingOperationId !== claimed.id
            || !["applied", "completed", "uncertain"].includes(receipt.state)) {
          throw err(409, "STUDIO_RECEIPT_MISMATCH", "回执与原 AI Studio 会话操作不匹配");
        }
        // A reconnected page may inherit the previous worker's pending ID.
        // Only the claimant's receipt or a matching snapshot proves delivery.
        if (claimed.worker === workerId || terminalOutboxStates.has(claimed.state)) {
          row = claimed;
          receiptState = receipt.state;
        }
      }
      const liveTurn = busy && payload.liveTurn != null ? normalizedLive(payload.liveTurn) : undefined;
      const previous = stored(id);
      const rawIncoming = snapshot !== undefined ? normalized(snapshot, previous, link?.liveTurn) : undefined;
      let explicitDelete = false;
      if (payload.controlReceipt?.state === "completed" && commandId(payload.controlReceipt?.operationId)) {
        const ctrlRow = readControl.get(payload.controlReceipt.operationId);
        if (ctrlRow?.session === id) {
          try { explicitDelete = JSON.parse(ctrlRow.body)?.action === "delete"; } catch {}
        }
      }
      const incoming = rawIncoming ? mergeViewportHistory(previous, rawIncoming, explicitDelete) : undefined;
      const firstChanged = incoming && previous ? previous.history.findIndex((line, i) => !sameRow(line, incoming.history[i])) : -1;
      const positions = firstChanged >= 0 ? alignHistory(previous, incoming) : undefined;
      if (incoming && busy) {
        throw err(409, "STUDIO_SNAPSHOT_DIVERGED", "等待当前轮结束，并核对同一标签页的完整历史");
      }
      const diverged = Boolean(incoming && firstChanged >= 0 && !positions);
      const history = incoming?.history ?? previous?.history;
      // After reload, localStorage may still hold the old index or have lost the
      // receipt. A fresh idle snapshot or idle heartbeat can verify/settle the active operation.
      if (!row && (incoming || (!busy && current?.state === "applied")) && (!pendingOperationId || pendingOperationId === current?.id)) row = current;
      const relocatedStart = diverged && current ? findRelocatedStart(previous, incoming, current) : undefined;
      if (busy || liveTurn) {
        if (current) idleObserved.delete(current.id);
        if (row) idleObserved.delete(row.id);
      }
      const effectiveStart = (item) => {
        if (!item) return undefined;
        if (positions && item.start_index !== null) return positions[item.start_index];
        if (diverged && current && item.id === current.id) return relocatedStart;
        return item.start_index;
      };
      const start = effectiveStart(row);
      const prompt = start !== undefined && start !== null ? history?.[start] : undefined;
      const snapshotCtx = incoming ?? previous;
      const matched = row?.text != null && prompt?.role === "user" &&
        (comparable(prompt.text) === comparable(row.text) || messageBody(prompt, snapshotCtx) === comparable(row.text));
      let nextCommand;
      let controlCommand;
      const exchangeAt = Date.now();
      const continuing = busy && link?.busy && link.until > exchangeAt && workerId === link.worker
        && !(liveTurn && link.liveTurn && liveTurn.turnIndex !== link.liveTurn.turnIndex);
      const stop = Boolean(canDispatch && continuing && link.stopUntil > exchangeAt);
      const nextLink = { worker: workerId, connectionId, until: exchangeAt + leaseMs,
        revision: link?.revision,
        lastLeaseAt: exchangeAt, lastExchangeAt: exchangeAt, pageLifecycle: pageLifecycle(payload),
        lastWake: wakeObservation(payload) ?? (connectionId && connectionId === link?.connectionId ? link.lastWake : undefined),
        busy, pendingOperationId, liveTurn: liveTurn ?? (continuing ? link.liveTurn : undefined),
        currentTurnId: busy ? (continuing ? link.currentTurnId : randomUUID()) : null,
        stopUntil: continuing && !stop ? link.stopUntil : undefined };
      db.exec("BEGIN IMMEDIATE");
      try {
        if (payload.controlReceipt !== undefined) acknowledgeControl(id, workerId, payload.controlReceipt);
        let activeRow = current;
        if (incoming) {
          // A native edit or deletion can shift every later row. Freeze old send
          // receipts before replacing the transcript so they never point at another answer.
          if (firstChanged >= 0) {
            for (const old of affectedReplies.all(id, firstChanged - 1)) {
              if (positions) {
                if (positions[old.start_index] !== old.start_index) relocate.run(positions[old.start_index], old.id);
              } else detach.run(replyText(previous, old.start_index) ?? null, old.id);
            }
            if (positions && current && positions[current.start_index] !== current.start_index) {
              relocate.run(positions[current.start_index], current.id);
            } else if (diverged && current) {
              if (relocatedStart !== undefined) {
                if (relocatedStart !== current.start_index) relocate.run(relocatedStart, current.id);
              } else {
                detach.run(null, current.id);
                completeWithReason.run("snapshot_diverged", current.id);
                idleObserved.delete(current.id);
                if (row?.id === current.id) row = { ...row, state: "completed", start_index: null };
                activeRow = undefined;
              }
            }
          }
          if (previous?.history?.length && (incoming.history.length < previous.history.length || diverged)) {
            const prevBody = JSON.stringify({
              title: previous.title,
              ...(previous.transcriptVersion === 2 ? { transcriptVersion: 2 } : {}),
              history: previous.history,
              studioConfig: previous.studioConfig,
              ...(previous.modelSettings ? { modelSettings: previous.modelSettings } : {}),
            });
            saveArchive.run(id, sha(prevBody), previous.history.length, prevBody, previous.updatedAt || now());
          }
          const { historyScope: _persistedScope, ...persistedIncoming } = incoming;
          saveSnapshot.run(id, JSON.stringify(persistedIncoming), now());
          if (reg.dynamic && incoming.title && incoming.title !== reg.title) upsertRegistered.run(id, parsedUrl.url, incoming.title, now());
        }
        if (row && !terminalOutboxStates.has(row.state)) {
          const answer = start !== undefined && start !== null ? history?.[start + 1] : undefined;
          let settled = false;
          if (matched && !busy) {
            if (replyText(snapshotCtx, start) !== undefined) {
              complete.run(row.id);
              idleObserved.delete(row.id);
              settled = true;
            } else if (answer?.role === "user" || history.length > start + 2) {
              completeWithReason.run("superseded_by_newer_turn", row.id);
              idleObserved.delete(row.id);
              settled = true;
            } else {
              const thoughts = answer?.thoughts;
              const nowMs = Date.now();
              const prevIdle = idleObserved.get(row.id);
              if (!prevIdle || prevIdle.thoughts !== thoughts || !(link?.until > nowMs)) {
                idleObserved.set(row.id, { since: nowMs, thoughts });
                if (row.state !== "applied" || row.seen < 1) mark.run("applied", 1, row.id);
              } else if (nowMs - prevIdle.since >= idleAppliedMs) {
                completeWithReason.run("idle_empty_answer", row.id);
                idleObserved.delete(row.id);
                settled = true;
              } else if (row.state !== "applied" || row.seen < 1) {
                mark.run("applied", 1, row.id);
              }
            }
          } else if (matched) {
            if (row.state !== "applied" || row.seen < 1) mark.run("applied", 1, row.id);
          } else if (row.state === "uncertain" || receiptState === "uncertain") {
            if (row.state === "uncertain" && row.uncertain_since != null && exchangeAt - row.uncertain_since >= uncertainTtlMs) {
              markUnconfirmed.run("uncertain_timeout", row.id);
              idleObserved.delete(row.id);
              settled = true;
            } else if (row.state !== "uncertain" || row.uncertain_since == null) {
              markUncertain.run(exchangeAt, row.id);
            }
          }
          if (settled && activeRow?.id === row.id) activeRow = undefined;
        }
        if (activeRow?.state === "uncertain") {
          if (activeRow.uncertain_since == null) {
            markUncertain.run(exchangeAt, activeRow.id);
          } else if (exchangeAt - activeRow.uncertain_since >= uncertainTtlMs) {
            markUnconfirmed.run("uncertain_timeout", activeRow.id);
            idleObserved.delete(activeRow.id);
            if (!row) row = activeRow;
            activeRow = undefined;
          }
        }
        if (canDispatch && history && (!activeRow || (!busy && activeRow.state === "applied"))) {
          controlCommand = claimControl(id, workerId, history);
          if (controlCommand && activeRow?.state === "applied" && controlCommand.kind === "turn_action" &&
            (controlCommand.action === "rerun" || controlCommand.action === "delete")) {
            const currentStart = effectiveStart(activeRow);
            const targetPos = history.findIndex((item, idx) => (item.turnIndex ?? idx) === controlCommand.turnIndex);
            const releaseApplied = currentStart !== undefined && currentStart !== null && targetPos >= 0 && (
              controlCommand.action === "delete" ? targetPos <= currentStart + 1 : targetPos >= currentStart && targetPos <= currentStart + 2
            );
            if (releaseApplied) {
              completeWithReason.run("superseded_by_control", activeRow.id);
              idleObserved.delete(activeRow.id);
              if (row?.id === activeRow.id) row = { ...row, state: "completed" };
              activeRow = undefined;
            }
          }
        }
        if (canDispatch && !controlCommand && !busy && !draftPresent && pendingOperationId === null && history) {
          if (activeRow?.state === "dispatching") {
            const claimIndex = effectiveStart(activeRow);
            if (claimIndex !== history.length && !matched) markUncertain.run(exchangeAt, activeRow.id);
          } else if (!current) {
            const next = waiting.get(id);
            if (next && claim.run(workerId, history.length, next.id).changes) nextCommand = command(next, history.length);
          }
        }
        persistLease(id, nextLink);
        db.exec("COMMIT");
      } catch (error) {
        db.exec("ROLLBACK");
        throw error;
      }
      if (incoming) snapshotCache.delete(id);
      live.set(id, nextLink);
      const observed = row && fact(id, row.id);
      return { command: nextCommand ?? null, ...(controlCommand ? { controlCommand } : {}), ...(stop ? { stop } : {}),
        fact: observed, receiptState: observed?.state, needsSnapshot: !history };
    },
    close() {
      for (const notify of listeners) notify();
      db.close();
    },
  };
}
