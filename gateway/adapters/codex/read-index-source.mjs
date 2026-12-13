import { basename } from "node:path";
import { createSessionIngestor } from "../../storage/read-index/index.mjs";
import { readIndexFileIdentity, readIndexSourceStamp } from "../../storage/read-index/range-fetch.mjs";
import { sanitizeMessageForSearch } from "../../application/session-search.mjs";
import { iso, message } from "../../shared/common.mjs";
import { toolDisplay } from "../history/tool-display.mjs";
import { heartbeatCandidate } from "./heartbeat.mjs";
import { acceptedNoticeReceipt, codexNoticePrefix, codexNoticeText, codexNoticeTool } from "./notice.mjs";

const calls = new Set(["function_call", "custom_tool_call"]);
const results = new Set(["function_call_output", "custom_tool_call_output"]);
const continuedRollout = /_[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}\.jsonl$/i;
const needsReplay = Symbol("Codex read index needs the preceding turns");

export function indexableCodexRollout(row) {
  return row.file && !row.archived && row.file.toLowerCase().endsWith(".jsonl") && !continuedRollout.test(basename(row.file));
}

function normalize(text) {
  return text?.replace(/\s+/g, " ").trim() ?? "";
}

function searchBody(message) {
  const fields = value => [value.text, ...((value.attachments ?? []).map(item => item.name ?? item.title))].map(normalize);
  const cleaned = fields(sanitizeMessageForSearch(message));
  // Each field has a raw and optional display variant. Blank variants reuse the raw field.
  return fields(message).flatMap((raw, i) => [raw, cleaned[i] === raw ? "" : cleaned[i] || " "]).join("\n");
}

export function canSearchCodexIndex(query) {
  return typeof query === "string" && query && normalize(query) === query && !query.includes("\0") &&
    (Array.from(query).length >= 3 || !/[^\x00-\x7f]/.test(query) ||
      query.toLowerCase() === query.toUpperCase());
}

export function indexedCodexMessage(row, sanitize) {
  const fields = row.body.split("\n");
  const value = i => sanitize && fields[i + 1] ? fields[i + 1].trim() : fields[i];
  const attachments = [];
  for (let i = 2; i < fields.length; i += 2) attachments.push({ name: value(i) });
  return { id: row.msg_id, role: row.role, createdAt: new Date(row.created_at_ms).toISOString(),
    text: value(0), attachments };
}

function rangeEdit(turn, partial, end = turn.end) {
  return { turnRange: { turn_id: turn.id, start: turn.start, end, partial } };
}

function rolloutProjection(store, sessionKey, threadId, projectMessage, saved) {
  let initialized = false, historyComplete = true, turn, history, rollbacks = new Set();

  function start(offset, nativeId, nativeBoundary = false, heartbeat = false) {
    const implicitId = (nativeBoundary ? "codex-native-turn-" : "codex-turn-") + offset;
    turn = { id: typeof nativeId === "string" ? nativeId : implicitId, start: offset, end: offset,
      nativeBoundary, heartbeat, notices: new Map(), noticesComplete: true, hasRows: false };
    history = { id: turn.id, previous: history };
  }

  function restore(previous) {
    initialized = true;
    if (!previous) return;
    if (saved?.stamp === previous.source_stamp) {
      history = saved.history;
      historyComplete = saved.historyComplete;
      rollbacks = new Set(saved.rollbacks);
      if (saved.turn) turn = { ...saved.turn, notices: new Map(saved.turn.notices) };
      return;
    }
    const last = store.getLastMessage(sessionKey);
    historyComplete = false;
    if (!last || last.turn_end_offset !== previous.next_offset) throw needsReplay;
    history = { id: last.turn_id };
    if (last.turn_partial) {
      turn = { id: last.turn_id, start: last.turn_start_offset, end: last.turn_end_offset,
        nativeBoundary: last.turn_id !== "codex-turn-" + last.turn_start_offset,
        notices: new Map(), noticesComplete: false, hasRows: true };
    }
  }

  return {
    project(record, { byte_offset: offset, byte_len: length }, previous) {
      if (!initialized) restore(previous);
      const item = record.payload;
      const event = record.type === "event_msg" && (!item?.thread_id || item.thread_id === threadId) ? item : undefined;
      const response = record.type === "response_item" ? item : undefined;
      const end = offset + length + 1;
      const edits = [];
      function close(boundary) {
        if (turn?.hasRows) edits.push(rangeEdit(turn, false, boundary));
        turn = undefined;
      }

      const rollbackCount = event?.num_turns ?? event?.turns;
      if (event?.type === "thread_rolled_back" && Number.isSafeInteger(rollbackCount) && rollbackCount > 0) {
        if (!historyComplete) throw needsReplay;
        const rollbackId = event.id ?? event.operation_id ?? record.timestamp;
        if (rollbackId && rollbacks.has(rollbackId)) return;
        if (rollbackId) rollbacks.add(rollbackId);
        close(offset);
        for (let left = rollbackCount; history && left > 0; left--) {
          edits.push({ hideTurn: history.id });
          history = history.previous;
        }
        return edits;
      }
      if (event?.type === "task_started") {
        close(offset);
        start(offset, event.turn_id, true, event.turn_attribution?.turn_trigger === "automation_heartbeat_scheduled");
      } else if (event?.type === "task_complete" || event?.type === "turn_aborted") {
        close(end);
      } else if (response?.type === "message" && response.role === "user" && !turn?.nativeBoundary) {
        close(offset);
        start(offset);
      }
      if (turn) turn.end = end;

      let projected, label;
      if (calls.has(response?.type) && typeof response.call_id === "string") {
        if (!turn) start(offset);
        if (response.name === codexNoticeTool) {
          const text = codexNoticeText(response);
          if (text) turn.notices.set(response.call_id, text);
        } else {
          label = toolDisplay(response.name, response.arguments ?? response.input);
        }
      } else if (results.has(response?.type) && typeof response.call_id === "string" && acceptedNoticeReceipt(response)) {
        const text = turn?.notices.get(response.call_id);
        if (text) {
          turn.notices.delete(response.call_id);
          projected = { ...message(codexNoticePrefix + response.call_id, "assistant", text, iso(record.timestamp)),
            kind: "notice" };
        } else if (turn?.noticesComplete === false) throw needsReplay;
      } else if (response?.type === "message" || event?.type === "item_completed") {
        projected = projectMessage(record, offset);
        if (projected?.role === "assistant" && projected.turnId && response?.phase !== "commentary") {
          const candidate = heartbeatCandidate(projected.text, response?.status === "in_progress");
          if (candidate && turn && turn.heartbeat === undefined) throw needsReplay;
          if (candidate && turn?.heartbeat && projected.turnId === turn.id) {
            projected = candidate.text ? { ...projected, text: candidate.text } : undefined;
          }
        }
      }
      if (!projected && !label) return edits;
      if (!turn) start(offset);
      turn.end = end;
      turn.hasRows = true;
      edits.push({
        seq: offset * 16,
        msg_id: projected?.id ?? "codex-tool-" + offset,
        turn_id: turn.id,
        role: projected?.role ?? "assistant",
        kind: label ? "tool_label" : projected.kind === "notice" ? "system_notice" : "message",
        created_at_ms: Date.parse(projected?.createdAt ?? iso(record.timestamp)),
        title_label: label,
        body: projected && searchBody(projected),
      });
      return edits;
    },
    finish(emit) {
      if (initialized && turn?.hasRows) emit(rangeEdit(turn, true));
    },
    checkpoint(watermark) {
      if (initialized) return { stamp: watermark.source_stamp, offset: watermark.next_offset,
        turn, history, historyComplete, rollbacks };
      if (saved?.offset === watermark.next_offset) return { ...saved, stamp: watermark.source_stamp };
    },
  };
}

export function createCodexReadIndex(store) {
  const sessions = new Map();
  const pending = new Map();

  async function ingest(sessionKey, row, reader, projectMessage) {
    if (store.getWatermark(sessionKey)?.state === "rebuilding") return;
    async function scan(saved) {
      const projection = rolloutProjection(store, sessionKey, row.id, projectMessage, saved);
      // Flush the open range after all committed records, including tool-only deltas.
      const withRange = publish => (key, produce, options) => publish(key, async emit => {
        const watermark = await produce(emit);
        projection.finish(emit);
        return watermark;
      }, options);
      const ingestor = createSessionIngestor({ store: { ...store,
        applyAppend: withRange(store.applyAppend), rebuildSession: withRange(store.rebuildSession) } });
      const { status } = await ingestor.ingest({ session_key: sessionKey, platform: "codex",
        source_path: row.file, source: reader, project: projection.project });
      if (status === "superseded") return;
      const watermark = store.getWatermark(sessionKey);
      if (watermark?.state !== "ready") return;
      const savedState = status !== "unchanged" && projection.checkpoint(watermark);
      if (savedState) {
        sessions.delete(sessionKey);
        sessions.set(sessionKey, savedState);
        if (sessions.size > 32) sessions.delete(sessions.keys().next().value);
      }
      const info = await reader.stat({ bigint: true });
      if (readIndexFileIdentity(info) === watermark.file_identity && readIndexSourceStamp(info) === watermark.source_stamp) {
        return watermark;
      }
    }
    try {
      return await scan(sessions.get(sessionKey));
    } catch (error) {
      if (error !== needsReplay) throw error;
      return scan();
    }
  }

  return {
    ensure(sessionKey, row, reader, projectMessage) {
      const active = pending.get(sessionKey);
      if (active?.file === row.file) return active.task;
      const task = Promise.resolve(active?.task).then(() => ingest(sessionKey, row, reader, projectMessage))
        .catch(() => undefined).finally(() => {
          if (pending.get(sessionKey)?.task === task) pending.delete(sessionKey);
        });
      pending.set(sessionKey, { file: row.file, task });
      return task;
    },
  };
}

export function verifyCodexIndexAnchor(anchor, locator, record, offset, info) {
  if (offset !== locator.byte_offset || readIndexFileIdentity(info) !== locator.file_identity ||
      readIndexSourceStamp(info) !== locator.source_stamp || record.type !== "response_item") return false;
  const item = record.payload;
  return item?.type === "message" ? ["user", "assistant"].includes(item.role) &&
    String(item.id ?? "codex-" + offset) === anchor : results.has(item?.type) &&
    codexNoticePrefix + item.call_id === anchor && acceptedNoticeReceipt(item);
}
