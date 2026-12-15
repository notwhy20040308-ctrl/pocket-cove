import { sanitizeMessageForSearch } from "../../application/session-search.mjs";
import { createInFlightCoalescer, sha } from "../../shared/common.mjs";
import { createSessionIngestor, rangeFetchRecord } from "../../storage/read-index/index.mjs";
import { readIndexFileIdentity, readIndexSourceStamp } from "../../storage/read-index/range-fetch.mjs";
import { needsFullContent } from "./full-transcript.mjs";
import { pocketAntigravityInput } from "./native.mjs";

const searchStateId = "antigravity:search-state";
const deferredBody = "antigravity-deferred-search-record";
const maxSearchLine = 2 * 1024 * 1024;
const normalize = text => text.replace(/\s+/g, " ").trim();
const anchorId = (record, offset) => "ag-" + (record.step_index ?? offset);
const nativeStep = record => Number.isSafeInteger(record.step_index) ? record.step_index : null;
// The B0 FTS body is capped and strips these spans. The record still carries the original text.
const requiresOriginal = /data:[^,\s"'<>]*,[^\s"'<>]*|[a-z0-9+/_-]{256,}|\0/i;

function matchesLocator(record, offset, locator) {
  return record && offset === locator.byte_offset && nativeStep(record) === locator.step_index &&
    anchorId(record, offset) === locator.msg_id;
}

function boundary(record) {
  return (record.type === "USER_INPUT" && ["USER_EXPLICIT", "USER"].includes(record.source)) ||
    Boolean(pocketAntigravityInput(record));
}

function createProjection(store, key, projectMessage, hasFiles, child) {
  let turn, doneStep, tailStep, rewind;

  function start(append) {
    const last = append && store.getLastMessage(key);
    turn = last?.turn_id == null
      ? { turn_id: "prefix", start: 0, partial: true }
      : { turn_id: last.turn_id, start: last.turn_start_offset, partial: Boolean(last.turn_partial) };
    const saved = append && store.locateMessage(key, searchStateId);
    [doneStep, rewind] = saved ? JSON.parse(saved.preview_text) : [null, false];
    tailStep = saved?.step_index ?? -1;
  }

  function project(record, { byte_offset, byte_len }) {
    const edits = [];
    const startOfTurn = boundary(record);
    const userOrPlanner = record.type === "USER_INPUT" || record.type === "PLANNER_RESPONSE";
    const planner = record.type === "PLANNER_RESPONSE" && record.source === "MODEL" && record.status === "DONE";
    const childSystem = child?.dispatch && record.type === "SYSTEM_MESSAGE";
    const dispatch = childSystem && record.step_index === 0 && record.source === "SYSTEM" && record.status === "DONE";
    const step = nativeStep(record);
    if (byte_len <= maxSearchLine && (userOrPlanner || childSystem) && step !== null && step >= 0) {
      tailStep = step;
      if (userOrPlanner && record.status === "DONE") {
        rewind ||= doneStep !== null && step <= doneStep;
        doneStep = step;
      }
    }

    if (startOfTurn) {
      if (byte_offset > turn.start) edits.push({ turnRange: { ...turn, end: byte_offset } });
      turn = { turn_id: String(byte_offset), start: byte_offset, partial: false };
    }

    const searchable = byte_len <= maxSearchLine && (userOrPlanner || dispatch);
    const msg = searchable && (planner || dispatch ||
      record.type === "USER_INPUT" && record.source === "USER_EXPLICIT" && record.status === "DONE")
      ? projectMessage(record, byte_offset) : undefined;
    const rawBody = msg?.text ? normalize(msg.text) : "";
    const body = rawBody ? normalize(sanitizeMessageForSearch({ text: msg.text }).text) : "";
    const lossyBody = body !== rawBody || Buffer.byteLength(body) > 16 * 1024 || requiresOriginal.test(body) ||
      /[[^\x00-\x7f]&&\p{Cased}]/v.test(body);
    const dynamicText = dispatch || child && planner && !record.content?.trim?.() ||
      hasFiles && record.type === "USER_INPUT" && /AgentPocket|附件/.test(record.content ?? "");
    const deferred = searchable && (needsFullContent(record) || lossyBody || dynamicText);
    if (msg || deferred || startOfTurn || planner) {
      edits.push({
        seq: byte_offset * 16,
        msg_id: msg?.id ?? anchorId(record, byte_offset),
        step_index: step,
        role: msg?.role,
        kind: msg ? "message" : "system_notice",
        created_at_ms: msg && Date.parse(msg.createdAt),
        title_label: deferred ? deferredBody : undefined,
        preview_text: body,
        body,
        turn_id: turn.turn_id,
        turn_start_offset: turn.start,
        turn_end_offset: byte_offset + byte_len + 1,
        turn_partial: turn.partial,
      });
    }
    return edits;
  }

  function finish(emit, watermark) {
    if (watermark.file_size > turn.start) emit({ turnRange: { ...turn, end: watermark.file_size } });
    // Persist the legacy search cutoff across appends without adding a searchable body.
    emit({
      seq: -1,
      msg_id: searchStateId,
      kind: "system_notice",
      step_index: tailStep,
      preview_text: JSON.stringify([doneStep, rewind]),
    });
  }

  return { start, project, finish };
}

export function createAntigravityReadIndex(store) {
  const coalesce = createInFlightCoalescer();
  return {
    ensure({ scope, file }, { projectMessage, hasFiles, child }) {
      // The dispatch receipt and desktop decoration can change independently of the transcript.
      const parserVersion = parseInt(sha(JSON.stringify([1, hasFiles, Boolean(child), child?.dispatch])).slice(0, 12), 16);
      const sourcePath = typeof file === "string" ? file : file.path;
      return coalesce(JSON.stringify([scope, sourcePath, parserVersion]), undefined, async () => {
        try {
          const projection = createProjection(store, scope, projectMessage, hasFiles, child);
          const publish = (write, append) => (key, produce, options) => write(key, async emit => {
            projection.start(append);
            const watermark = await produce(emit);
            projection.finish(emit, watermark);
            return watermark;
          }, options);
          const ingestor = createSessionIngestor({ store: {
            ...store,
            applyAppend: publish(store.applyAppend, true),
            rebuildSession: publish(store.rebuildSession, false),
          } });
          const { status } = await ingestor.ingest({
            session_key: scope, platform: "antigravity", source_path: sourcePath,
            source: file, parser_version: parserVersion, project: projection.project,
          });
          const watermark = store.getWatermark(scope);
          if (status !== "superseded" && watermark?.state === "ready" && watermark.source_path === sourcePath &&
              watermark.parser_version === parserVersion) return watermark;
        } catch { /* Search and tool reads retain their transcript fallback. */ }
      });
    },
    search(scope, query) {
      const state = store.locateMessage(scope, searchStateId);
      // The legacy reverse pass applies the native step cutoff across branches.
      if (!state || JSON.parse(state.preview_text)[1]) return;
      const options = { limit: Number.MAX_SAFE_INTEGER };
      const candidates = store.searchSession(scope, query, options).filter(row => row.title_label !== deferredBody);
      const deferred = store.searchSession(scope, deferredBody, options).filter(row => row.title_label === deferredBody);
      return { tailStep: state.step_index, candidates: [...candidates, ...deferred].sort((a, b) => b.seq - a.seq) };
    },
    async readCandidate(file, locator) {
      if (locator.title_label !== deferredBody) return {
        message: { id: locator.msg_id, role: locator.role, text: locator.body, createdAt: new Date(locator.created_at_ms).toISOString() },
      };
      return rangeFetchRecord(file, locator, {
        verify: record => matchesLocator(record, locator.byte_offset, locator),
      });
    },
    turn(scope, anchor, info) {
      if (!/^ag-\d+$/.test(anchor)) return;
      const range = store.locateTurnRange(scope, anchor);
      const locator = range && store.locateMessage(scope, anchor);
      if (info && locator && (readIndexFileIdentity(info) !== locator.file_identity ||
          readIndexSourceStamp(info) !== locator.source_stamp)) return;
      if (locator) return { range, verifyAnchor: (record, offset, stat) =>
        matchesLocator(record, offset, locator) &&
        range.start === locator.turn_start_offset && range.end === locator.turn_end_offset &&
        readIndexFileIdentity(stat) === locator.file_identity && readIndexSourceStamp(stat) === locator.source_stamp,
      };
    },
    markStale(scope) {
      try { store.markStale(scope); } catch { /* An unavailable index can no longer serve this request. */ }
    },
  };
}
