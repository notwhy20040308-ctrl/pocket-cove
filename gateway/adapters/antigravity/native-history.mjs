import { DatabaseSync } from "node:sqlite";
import { HttpError, iso, message, sha } from "../../shared/common.mjs";
import { belongsToSession, isQuestionStep, questionCandidate, questionStep, readQuestionAnswer, terminalQuestionStatuses } from "./question-answer.mjs";
import { plannerMeta } from "./planner-phase.mjs";
import { assignmentMessage, processMessage, stepCaption } from "./subagent-dispatch.mjs";
import { field, wire } from "./sqlite-fallback.mjs";
import { attachMessageTurn, sqliteHistoryTurns, stepCreatedAt } from "./history-turns.mjs";

// The IDE commits Steps to conversations/<cascade>.db independently of its JSONL export.
const input = 14, planner = 15, failure = 17;
const finished = terminalQuestionStatuses;
// For message steps (14/15/17), status 5 marks compacted/CLEARED historical steps,
// whereas for ask_question steps (132) status 5 is still waiting for user input.
const finishedMessage = `${terminalQuestionStatuses},5`;
const terminalStatuses = new Set(finished.split(",").map(Number));
const messageTypes = [input, planner, failure].join(",");
const maxStepBytes = 4 * 1024 * 1024;
const bytes = value => value instanceof Uint8Array ? value : undefined;
const child = (data, key) => bytes(field(data, key));
const string = (data, key) => {
  const value = child(data, key);
  return value ? Buffer.from(value).toString("utf8") : "";
};
const expired = () => new HttpError(410, "CURSOR_EXPIRED", "反重力历史来源已更新，请刷新会话");

export const isNativeCursor = cursor => typeof cursor === "string" && cursor.startsWith("agy-db-");

function history(dbFile, id, read, scanPayloads = false) {
  if (!dbFile) return read(null);
  const db = new DatabaseSync(dbFile, { readOnly: true });
  try {
    db.exec("PRAGMA busy_timeout=150");
    // Latest pages can inspect many older question payloads. SQLite maps clean DB pages in a read-only transaction.
    if (scanPayloads) db.exec("PRAGMA mmap_size=1073741824");
    db.exec("BEGIN");
    if (db.prepare("SELECT cascade_id FROM trajectory_meta LIMIT 1").get()?.cascade_id !== id) {
      throw new HttpError(404, "SESSION_NOT_FOUND", "原生轨迹与请求的会话不符");
    }
    return read(db);
  } finally { db.close(); }
}

export function hasCompletedCompact(file, id, inputIndex) {
  if (!file || !Number.isSafeInteger(inputIndex)) return false;
  return history(file, id, db => {
    const [last, input] = db.prepare("SELECT idx,step_type,status FROM steps ORDER BY idx DESC LIMIT 2").all();
    return input?.idx === inputIndex && input.step_type === 14 && last.idx === inputIndex + 1 &&
      last.step_type === 23 && last.status === 3;
  });
}

// CortexStepPlannerResponse.tool_calls is repeated field 7.
const storedPlannerMeta = response => plannerMeta(child(response, 7), true);

export function restoreCachedPhases(file, id, replies) {
  return history(file, id, db => {
    if (!db) return replies;
    const turn = sqliteHistoryTurns(db, id);
    const step = db.prepare("SELECT idx, step_type, status, metadata, step_payload FROM steps WHERE idx=? AND step_type=? AND length(step_payload)<=?");
    return replies.map(reply => {
      const idx = Number(/^ag-(\d+)$/.exec(reply.id)?.[1]);
      if (!Number.isSafeInteger(idx)) return reply;
      const row = step.get(idx, planner, maxStepBytes);
      if (!row || !belongsToSession(row.metadata, id)) return reply;
      const response = child(row.step_payload, 20);
      const text = string(response, 8) || string(response, 1);
      const turnId = text === reply.text && stepCreatedAt(row.metadata) === Date.parse(reply.createdAt) ? turn(row) : undefined;
      const phased = reply.meta?.phase ? reply : { ...reply, meta: { ...reply.meta, ...storedPlannerMeta(response) } };
      return attachMessageTurn(phased, turnId);
    });
  });
}

function readMessage(row, id, userBody, subagent) {
  if (row.step_type === questionStep) return readQuestionAnswer(row, id);
  if (!belongsToSession(row.metadata, id)) return;
  const raw = row.step_payload, type = row.step_type;
  const createdAt = iso(stepCreatedAt(row.metadata));
  let text, role, meta, reference;
  if (type === 101 && row.idx === 0) return assignmentMessage(subagent?.dispatch, createdAt);
  if (type === input) {
    const content = child(raw, 19);
    const response = string(content, 2) || string(child(content, 3), 1);
    const body = userBody({ content: response });
    const marker = /^\[来自手机 AgentPocket · (P-[0-9A-Z]+)\]\r?\n/.exec(body);
    reference = marker?.[1];
    text = marker ? body.slice(marker[0].length) : body;
    role = "user";
  } else if (type === planner) {
    const response = child(raw, 20);
    text = string(response, 8) || string(response, 1);
    role = "assistant";
    meta = storedPlannerMeta(response);
    if (subagent && !text.trim()) {
      const tools = [];
      for (const [key, call] of wire(response)) {
        if (key !== 7 || !bytes(call)) continue;
        tools.push(stepCaption(string(call, 2), string(call, 3)));
        if (tools.length === 32) break;
      }
      return processMessage(row.idx, createdAt, tools);
    }
  } else {
    const error = child(child(raw, 24), 3);
    text = string(error, 1) || "反重力执行该轮时出错";
    role = "system";
  }
  if (!text.trim()) return;
  return { ...message("ag-" + row.idx, role, text, createdAt, "final", meta),
    ...(reference ? { reference } : {}), ...(type === failure ? { kind: "notice" } : {}) };
}

// Real native databases index status. Terminal message steps can dominate the history by orders of magnitude.
function settledEnd(db) {
  if (!db) return 0;
  if (!db.prepare("SELECT 1 FROM sqlite_master WHERE type='index' AND name='idx_steps_status' AND tbl_name='steps'").get())
    return db.prepare(`SELECT coalesce((SELECT min(idx) FROM steps WHERE step_type IN (${messageTypes})
      AND status NOT IN (${finishedMessage})),max(idx)+1,0) n FROM steps`).get().n;
  let end=db.prepare("SELECT coalesce(max(idx)+1,0) n FROM steps").get().n;
  const first=db.prepare(`SELECT min(idx) n FROM steps INDEXED BY idx_steps_status WHERE status=? AND step_type IN (${messageTypes})`);
  for (const {status} of db.prepare(`SELECT DISTINCT status FROM steps INDEXED BY idx_steps_status
    WHERE status NOT IN (${finishedMessage})`).iterate()) {
    const idx=first.get(status).n;
    if (idx!=null) end=Math.min(end,idx);
  }
  return end;
}

export function nativeHistory(file, id, { before, after, limit = 50, userBody, child: subagent, includeQuestions = true, validateOnly = false } = {}, watermarks) {
  const prefix = "agy-db-" + sha("antigravity:" + id).slice(0, 16) + ".";
  const beforeGeneration = watermarks?.generation(file);
  return history(file, id, db => {
    const facts = watermarks?.snapshot(file,id,beforeGeneration) ?? {};
    const end = facts.settledEnd ??= settledEnd(db);
    const cursor = before ?? after;
    const tracked = new Set();
    let pos = end;
    if (cursor != null) {
      const value = typeof cursor === "string" && cursor.startsWith(prefix) ? cursor.slice(prefix.length) : "";
      const [position, pending, extra] = value.split("~");
      pos = Number(position);
      if (!/^\d+$/.test(position) || !Number.isSafeInteger(pos) || pos > end ||
          extra !== undefined || (pending !== undefined && (before != null || !/^\d+(?:,\d+){0,63}$/.test(pending)))) throw expired();
      for (const n of pending?.split(",") ?? []) {
        const idx = Number(n);
        if (!Number.isSafeInteger(idx) || idx < 0 || idx >= pos) throw expired();
        tracked.add(idx);
      }
    }
    if (validateOnly) return true;
    const token = n => prefix + n + (tracked.size ? "~" + [...tracked].join(",") : "");
    const standard = subagent?.dispatch ? `(step_type IN (${messageTypes}) OR (idx=0 AND step_type=101))` : `step_type IN (${messageTypes})`;
    const remember = idx => {
      if (tracked.size === 64) tracked.delete(tracked.values().next().value);
      tracked.add(idx);
    };
    const forward = after != null;
    const messages = [], events = [];
    let next = end, nextBefore = null;
    if (db) {
      const turn = sqliteHistoryTurns(db, id);
      // A question can finish below the scan position. Keep its idx in the resume token
      // so later messages keep flowing while the question waits.
      if (forward && tracked.size) {
        const step = db.prepare(`SELECT idx,step_type,status,metadata,step_payload FROM steps WHERE idx=? AND ${questionCandidate}`);
        for (const idx of [...tracked]) {
          const row = step.get(idx);
          if (row && !terminalStatuses.has(row.status)) continue;
          tracked.delete(idx);
          const item = readQuestionAnswer(row, id);
          if (item) events.push({ id: token(pos), message: attachMessageTurn(item, turn(row)) });
          if (events.length >= limit) return { events, next: token(pos) };
        }
      }
      if (includeQuestions && !cursor) {
        if (!facts.openQuestions) {
          const open = db.prepare(`SELECT idx,metadata,step_payload FROM steps WHERE idx<? AND ${questionCandidate}
            AND status NOT IN (${finished}) ORDER BY idx`).iterate(end);
          for (const row of open) if (isQuestionStep(row, id)) remember(row.idx);
          facts.openQuestions=[...tracked];
        } else for (const idx of facts.openQuestions) remember(idx);
      }
      const question = !includeQuestions ? "0" : forward ? questionCandidate : `(${questionCandidate} AND status IN (${finished}))`;
      const rows = db.prepare(`SELECT idx,step_type,status,metadata,step_payload FROM steps NOT INDEXED
        WHERE idx>=? AND idx<? AND (${standard} OR (${question})) AND length(step_payload)<=?
        ORDER BY idx ${forward ? "ASC" : "DESC"}`).iterate(forward ? pos : 0, forward ? end : pos, maxStepBytes);
      for (const row of rows) {
        if (forward && row.step_type === questionStep && !terminalStatuses.has(row.status)) {
          if (isQuestionStep(row, id)) remember(row.idx);
          continue;
        }
        const projected = readMessage(row, id, userBody, subagent);
        const item = projected && attachMessageTurn(projected, turn(row));
        if (!item) continue;
        if (forward) {
          if (events.length === limit) { next = row.idx; break; }
          events.push({ id: token(row.idx + 1), message: item });
        } else {
          if (messages.length === limit) { nextBefore = prefix + messages.at(-1).id.slice(3); break; }
          messages.push(item);
        }
      }
    }
    if (forward) return { events, next: token(next) };
    return { messages: messages.reverse(), latestEventId: token(end), nextBefore };
  }, includeQuestions && before == null && after == null && !validateOnly);
}
