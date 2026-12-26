import { fingerprint, validateAnswer } from "../../contracts/pending-interactions.mjs";
import { logChanges, logRecentRecords } from "../history/log-feed.mjs";
import { asyncAnswerRows, asyncProgress, asyncQuestionView } from "./async-question.mjs";

const clientPrefix = "pocket-question-";
const changed = () => Object.assign(new Error("原题已变化"), { code: "PENDING_NATIVE_CHANGED" });

// Only completed, thread-bound native items establish or close an asynchronous question.
function fact(record, offset, threadId) {
  const p = record.payload;
  if (record.type !== "event_msg" || p?.type !== "item_completed" || p.thread_id !== threadId) return;
  const item = p.item;
  const question = asyncQuestionView(item);
  if (question && typeof p.turn_id === "string") return { question, itemId: item.id, turnId: p.turn_id, offset };
  const progress = asyncProgress(item, p.turn_id);
  if (progress) return { ...progress, offset };
}

const bindingKey = b => fingerprint([b.lane, b.sessionId, b.turnId, b.itemId]);

export function asyncPending({ data, sessionKey, canWrite, submit }) {
  const cache = new Map();
  let lastDb, lastDbStamp, cachedLatestIds;
  function latestThreadIds() {
    const db = data.read();
    const stamp = `${db.prepare("PRAGMA data_version").get().data_version}:${db.prepare("SELECT total_changes() AS c").get().c}`;
    if (db === lastDb && stamp === lastDbStamp && cachedLatestIds) return cachedLatestIds;
    cachedLatestIds = db.prepare("SELECT id FROM threads WHERE archived=0 ORDER BY updated_at DESC LIMIT 12").all().map(r => r.id);
    lastDb = db;
    lastDbStamp = stamp;
    return cachedLatestIds;
  }
  async function threadRows(threadId, known, { skipWriteCheck = false } = {}) {
    const row = data.read().prepare("SELECT archived,rollout_path FROM threads WHERE id=?").get(threadId);
    if (row?.archived) return known.map(binding => ({ key: bindingKey(binding), binding, closed: true, terminalReason: "session_archived" }));
    if (!row?.rollout_path) return [];
    const file = await data.rollout(row.rollout_path, false);
    const reader = data.rolloutReader(file);
    const { info, stamp, identity } = await reader.inspect();
    const floor = Math.min(Math.max(0, info.size - 512 * 1024), ...known.map(b => b.offset));
    let entry = cache.get(threadId);
    if (entry?.stamp !== stamp || entry.floor > floor) {
      let records, next;
      if (entry?.identity === identity && entry.floor <= floor && info.size > entry.size && info.size - entry.size < 8 * 1024 * 1024) {
        const delta = await logChanges(reader, threadId, (r, off) => ({ message: fact(r, off, threadId) }), entry.next, Infinity);
        records = [...entry.records, ...delta.events.map(e => e.message)];
        next = delta.next;
      } else {
        const scan = await logRecentRecords(reader, threadId, (r, off) => fact(r, off, threadId),
          () => false, { budget: info.size - floor + 1, accept: line => line.includes('"item_completed"') &&
            (line.includes('"questions"') || line.includes('"UserMessage"') || line.includes('"final_answer"')) });
        records = scan.records;
        next = scan.next;
      }
      entry = { stamp, identity, size: info.size, floor, records: records.filter(r => r.offset >= floor), next };
      cache.delete(threadId);
      cache.set(threadId, entry);
      if (cache.size > 64) cache.delete(cache.keys().next().value);
    }
    const items = new Map();
    for (const f of entry.records) {
      if (f.question) {
        if (items.has(f.itemId)) continue;
        const sessionId = sessionKey(threadId);
        const binding = { lane: "async_rollout", sessionId, threadId, itemId: f.itemId, turnId: f.turnId, offset: f.offset };
        const key = bindingKey(binding);
        items.set(f.itemId, { key, binding, nativeRevision: fingerprint(f.question),
          item: { kind: "question", platform: "codex", sessionId, turnId: f.turnId,
            summary: f.question.items[0].prompt.slice(0, 96), question: f.question } });
        continue;
      }
      if (f.userInput || f.completedTurn) {
        for (const pending of items.values()) {
          if (!pending.closed && (f.userInput || pending.binding.turnId !== f.completedTurn))
            Object.assign(pending, { closed: true, superseded: true, terminalReason: "conversation_advanced" });
        }
        continue;
      }
      const byId = new Map(f.rows.map(r => [r.questionItemId, r]));
      for (const id of new Set(f.rows.map(r => JSON.parse(r.questionItemId)[1]))) {
        const pending = items.get(id);
        if (!pending || pending.closed) continue;
        const questions = pending.item.question.items;
        if (!questions.every(q => byId.get(q.id)?.question === q.prompt)) continue;
        const mobile = typeof f.clientId === "string" && f.clientId.startsWith(clientPrefix);
        const answers = questions.map(q => byId.get(q.id));
        Object.assign(pending, { closed: true, desktop: !mobile, resolvedBy: mobile ? undefined : "desktop",
          confirmedOperationId: mobile ? f.clientId.slice(clientPrefix.length) : undefined, resultHash: fingerprint(answers) });
      }
    }
    const open = [...items.values()].filter(r => !r.closed);
    if (open.length && !skipWriteCheck) {
      const writable = await canWrite(threadId);
      for (const r of open) Object.assign(r.item, { canAnswer: writable, availability: "available" });
    }
    return [...items.values()];
  }
  async function readPending(binding, options) {
    if (binding.sessionId !== sessionKey(binding.threadId)) return;
    return (await threadRows(binding.threadId, [binding], { skipWriteCheck: options?.checkClosedOnly === true })).find(r =>
      r.binding.itemId === binding.itemId && r.binding.turnId === binding.turnId);
  }
  return {
    async observePending(known) {
      const latest = latestThreadIds();
      const ids = new Set([...known.map(b => b.threadId), ...latest]);
      const results = await Promise.allSettled([...ids].map(id => threadRows(id, known.filter(b => b.threadId === id))));
      return { availability: results.some(r => r.status === "rejected") ? "stale" : "available",
        rows: results.flatMap(r => r.status === "fulfilled" ? r.value : []) };
    },
    readPending,
    expectedHash: (current, answer) => fingerprint(asyncAnswerRows(current.item.question, answer)),
    async answerPending(current, answer, operationId) {
      const fresh = await readPending(current.binding);
      if (!fresh || fresh.closed || !fresh.item.canAnswer || fresh.nativeRevision !== current.nativeRevision) throw changed();
      validateAnswer(fresh.item, answer);
      const rows = asyncAnswerRows(fresh.item.question, answer);
      await submit(fresh.binding.threadId, fresh.binding.turnId, "<send_user_message_question_reply>\n" + JSON.stringify(rows) +
        "\n</send_user_message_question_reply>", clientPrefix + operationId);
      return fingerprint(rows);
    },
  };
}
