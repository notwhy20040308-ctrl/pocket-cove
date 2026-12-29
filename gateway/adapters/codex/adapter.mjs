import { timed } from "../../runtime/request-timing.mjs";
import { versionedRead } from "../shared/versioned-read.mjs";
import { codexSessionReferences } from "./session-references.mjs";
import { codexScheduledTasks } from "./scheduled-tasks.mjs";
import { codexImages, hasCodexImages, imagesNeedDesktop } from "./input.mjs";
import { execFile } from "node:child_process";
import { join } from "node:path";
import { StringDecoder } from "node:string_decoder";
import { setTimeout as delay } from "node:timers/promises";
import { promisify } from "node:util";
import { codexDatabaseSource } from "./database-source.mjs";
import { codexHistoryBases } from "./history-base.mjs";
import { mediaRecords } from "../history/media-record.mjs";
import { HttpError, clip, createInFlightCoalescer, iso, message, summarize } from "../../shared/common.mjs";
import { findEarlierRecord, firstPrompt, logChanges, logCursor, logPage, openLog, validateLogCursor } from "../history/log-feed.mjs";
import { createRawLineMatcher, scanJsonlBackwards } from "../history/log-search.mjs";
import { matchMessageForSearch } from "../../application/session-search.mjs";
import { cleanTitle } from "../history/session-titles.mjs";
import { codexActivityDetail, codexActivityDiff } from "../history/activity-detail.mjs";
import { toolActivity } from "../history/tool-activity.mjs";
import { subagentCall, subagentResult } from "../history/subagent-call.mjs";
import { codexItemActivity, followupTurn, qualifyFollowup } from "./native-activity.mjs";
import { codexToolResult, toolDisplay } from "../history/tool-display.mjs";
import { isCompactionWithinWindow, mergeCompaction } from "../../contracts/compaction-progress.mjs";
import { progressLog, recentCompaction } from "../history/run-trace.mjs";
import { codexProgressMetadata, codexProgressRecord } from "./progress.mjs";
import { resolveCodexLaunchSpec } from "./config.mjs";
import { codexMessageMeta } from "./message-meta.mjs";
import { asyncQuestion, asyncReply, replayAsyncAnswer } from "./async-question.mjs";
import { incompleteMediaSource, nativeUserImageSlots } from "../../contracts/rich-media-source.mjs";
import { incompleteTurnInput } from "../../contracts/turn-actions.mjs";
import { codexUserImages, codexMediaRecordOptions } from "./input-media.mjs";
import { generatedImageId, generatedImageRecord } from "./generated-media.mjs";
import { readTurnTools } from "../history/tool-trace.mjs";
import { boundedStatusProgress } from "../history/status-progress.mjs";
import { cleared, missing, nativeId, registeredBridge, staleRunning, toolName } from "../shared/desktop.mjs";
import { codexDesktop } from "./desktop.mjs";
import { codexPermissions } from "./permissions.mjs";
import { codexRpc } from "./rpc.mjs";
import { interruptOwnedTurn } from "./interrupt.mjs";
import { codexSessionCommands } from "./session-commands.mjs";
import { codexTitles } from "./titles.mjs";
import { activityOwner } from "../../application/run-progress.mjs";
import { codexActiveCounter, codexFamily, codexThreadFamily, familyColumns } from "./session-family.mjs";
import { countSubagents, matchesSessionFamily, sessionFamily } from "../../contracts/session-family.mjs";
import { acceptedNoticeReceipt, codexNoticePrefix, codexNoticeText, codexNoticeTool } from "./notice.mjs";
import {
  canSearchCodexIndex, createCodexReadIndex, indexableCodexRollout, indexedCodexMessage, verifyCodexIndexAnchor,
} from "./read-index-source.mjs";

const exec = promisify(execFile);
const pocketNotice = /^【AgentPocket(?: 协作)? (P-[0-9A-Z]+)】\r?\n/;
const stopPrompt = /^<hook_prompt hook_run_id="stop:[^"\r\n]+">([\s\S]*)<\/hook_prompt>$/;
const xmlText = { amp: "&", lt: "<", gt: ">", quot: '"', apos: "'" };

const injectedKinds = new Set(["agents_md.instructions", "environments.environment_context",
  "permissions.instructions", "collaboration_mode.instructions"]);

function legacySystemBlock(text) {
  const tags = /<(\/?)(environment_context|permissions instructions|collaboration_mode|external_codex_apps_open_page)>/g;
  const open = [];
  let end = 0;
  for (const match of text.matchAll(tags)) {
    if (!open.length && text.slice(end, match.index).trim()) return false;
    if (!match[1]) open.push(match[2]);
    else if (open.pop() !== match[2]) return false;
    end = match.index + match[0].length;
  }
  return end > 0 && !open.length && !text.slice(end).trim();
}

function legacyUserText(text) {
  // Older rollouts can put the project envelope and the request in one content part.
  const body = text.replace(/^# AGENTS\.md instructions[^\r\n]*\r?\n\s*<INSTRUCTIONS>[\s\S]*?<\/INSTRUCTIONS>\s*/, "");
  return legacySystemBlock(body) ? "" : body;
}

function codexImageWrapper(parts, index) {
  const opening = /^<image name=\[Image #\d+\] path="[^"\r\n]+">$/;
  const isWrapper = (offset) => parts[offset]?.type === "input_text" && opening.test(parts[offset].text) &&
    parts[offset + 1]?.type === "input_image" && parts[offset + 2]?.text === "</image>";
  return isWrapper(index) || (parts[index]?.text === "</image>" && isWrapper(index - 2));
}

function originalInput(text) {
  const value = stopPrompt.exec(text)?.[1];
  return value && pocketNotice.test(value)
    ? value.replace(/&(amp|lt|gt|quot|apos);/g, (_, entity) => xmlText[entity]) : text;
}

const FORK_CHILD_MARKER_A = Buffer.from("You are now a newly spawned child agent.");
const FORK_CHILD_MARKER_B = Buffer.from("inherited parent context");
const AGENT_MESSAGE_TOKEN = Buffer.from('"agent_message"');
const PARENT_TURN_TOKEN = Buffer.from('"parent_turn_id"');

async function scanCodexForkStartOffset(reader) {
  const handle = await openLog(reader);
  try {
    const { size } = await handle.stat();
    if (!size) return { offset: 0, final: false };
    const chunk = Buffer.allocUnsafe(Math.min(256 * 1024, size));
    const maxLine = 4 * 1024 * 1024;
    const scanCap = Math.min(size, 64 * 1024 * 1024);
    let pos = 0;
    let lineStart = 0;
    let parts = [];
    let lineLen = 0;
    let discard = false;
    let checkedHeader = false;
    let fallbackStart;

    const inspectLine = (lineBuf, start, end) => {
      if (!checkedHeader) {
        checkedHeader = true;
        try {
          const first = JSON.parse(lineBuf.toString("utf8"));
          if (first?.type !== "session_meta" || typeof first?.payload?.forked_from_id !== "string" || !first.payload.forked_from_id.trim()) {
            return { done: true, offset: 0, final: true };
          }
        } catch {
          return { done: true, offset: 0, final: false };
        }
        return null;
      }
      if (lineBuf.includes(FORK_CHILD_MARKER_A) && lineBuf.includes(FORK_CHILD_MARKER_B)) {
        try {
          const rec = JSON.parse(lineBuf.toString("utf8"));
          if (rec?.type === "response_item" && rec?.payload?.type === "message" && rec?.payload?.role === "developer") {
            return { done: true, offset: end, final: true };
          }
        } catch { /* ignore malformed line */ }
      }
      if (fallbackStart === undefined) {
        if (lineBuf.includes(AGENT_MESSAGE_TOKEN)) {
          try {
            const rec = JSON.parse(lineBuf.toString("utf8"));
            if (rec?.type === "response_item" && rec?.payload?.type === "agent_message") {
              fallbackStart = start;
            }
          } catch { /* ignore */ }
        } else if (lineBuf.includes(PARENT_TURN_TOKEN)) {
          try {
            const rec = JSON.parse(lineBuf.toString("utf8"));
            if (rec?.type === "event_msg" && rec?.payload?.type === "task_started" &&
                typeof rec?.payload?.turn_attribution?.parent_turn_id === "string") {
              fallbackStart = start;
            }
          } catch { /* ignore */ }
        }
      }
      return null;
    };

    while (pos < scanCap) {
      const toRead = Math.min(chunk.length, scanCap - pos);
      const { bytesRead } = await handle.read(chunk, 0, toRead, pos);
      if (!bytesRead) break;
      const slice = chunk.subarray(0, bytesRead);
      let from = 0;
      for (let nl = slice.indexOf(10, from); nl >= 0; nl = slice.indexOf(10, from)) {
        const seg = slice.subarray(from, nl);
        const end = pos + nl + 1;
        if (!discard && lineLen + seg.length <= maxLine) {
          const lineBuf = parts.length ? Buffer.concat([...parts, seg]) : seg;
          const hit = inspectLine(lineBuf, lineStart, end);
          if (hit?.done) return { offset: hit.offset, final: hit.final };
        } else if (!checkedHeader) {
          return { offset: 0, final: true };
        }
        lineStart = end;
        parts = [];
        lineLen = 0;
        discard = false;
        from = nl + 1;
      }
      const rem = slice.subarray(from);
      if (rem.length) {
        lineLen += rem.length;
        if (lineLen > maxLine) {
          discard = true;
          parts = [];
        } else if (!discard) {
          parts.push(Buffer.from(rem));
        }
      }
      pos += bytesRead;
    }
    return fallbackStart !== undefined ? { offset: fallbackStart, final: true } : { offset: 0, final: false };
  } finally {
    await handle.close();
  }
}

async function codexTail(file, limit) {
  const handle = await openLog(file);
  try {
    const size = (await handle.stat()).size;
    const start = Math.max(0, size - limit);
    const buffer = Buffer.alloc(size - start);
    const { bytesRead } = await handle.read(buffer, 0, buffer.length, start);
    const lines = buffer.subarray(0, bytesRead).toString("utf8").split("\n");
    if (start) lines.shift();
    return lines;
  } finally { await handle.close(); }
}

const workFactSources = new WeakMap();
let nextWorkFactSourceId = 1;
const workFactCache = new Map();

function workFactSourceKey(file) {
  if (typeof file === "string") return "p:" + file;
  if (file && typeof file === "object") {
    let id = workFactSources.get(file);
    if (!id) {
      id = "o:" + (nextWorkFactSourceId++);
      workFactSources.set(file, id);
    }
    return id;
  }
  return "u:" + String(file);
}

async function readHandleRange(handle, start, length) {
  if (length <= 0) return Buffer.alloc(0);
  const buffer = Buffer.allocUnsafe(length);
  let offset = 0;
  while (offset < length) {
    const { bytesRead } = await handle.read(buffer, offset, length - offset, start + offset);
    if (!bytesRead) break;
    offset += bytesRead;
  }
  return offset === length ? buffer : buffer.subarray(0, offset);
}

function cloneWorkFact(fact) {
  return fact ? { ...fact } : undefined;
}

function createWorkFactScanner(sessionId, operationId, reference, expectedTurn, expectedInput, offer, nativeDesktop, fromDesktop) {
  const receipt = (inputId, turnId) => ({
    operationId, sessionId, nativeRef: inputId, inputId, state: "applied",
    ...(typeof turnId === "string" && turnId ? { nativeTurn: turnId, turnId } : {}),
  });
  const state = {
    fact: expectedInput && expectedTurn ? receipt(expectedInput, expectedTurn) : undefined,
    turnId: undefined,
    targetFinished: false,
    ambiguous: false,
  };
  function feedLine(line) {
    if (!line || (!line.includes(reference) && !line.includes('"task_started"') &&
        !line.includes('"task_complete"') && !line.includes('"turn_aborted"'))) return;
    let parsed;
    try { parsed = JSON.parse(line); } catch { return; }
    const item = parsed.payload;
    if (parsed.type === "event_msg" && item?.type === "task_started") state.turnId = item.turn_id;
    if (parsed.type === "response_item" && (item?.role === "user" || (fromDesktop && item?.role === "developer"))) {
      const text = item.content?.filter(({ type }, index, parts) => type === "input_text" && !codexImageWrapper(parts, index))
        .map(({ text }) => text).join("\n");
      const matched = fromDesktop ? (text ?? "").split("\n").findIndex((entry) => pocketNotice.test(entry + "\n")) : -1;
      const body = matched >= 0 ? text.split("\n").slice(matched).join("\n") : originalInput(text ?? "");
      const marker = pocketNotice.exec(body);
      if (marker?.[1] === reference && typeof item.id === "string") {
        const metadata = item.internal_chat_message_metadata_passthrough;
        const nativeTurn = metadata?.turn_id ?? state.turnId;
        if ((!expectedTurn || nativeTurn === expectedTurn) && (!expectedInput || item.id === expectedInput)) {
          if (state.fact && state.fact.inputId !== item.id) {
            state.ambiguous = true;
          } else if (state.fact?.state !== "completed") {
            state.fact = {
              ...receipt(item.id, nativeTurn),
              observedText: fromDesktop ? body.slice(marker[0].length).split("\n【协作正文结束】", 1)[0] : body.slice(marker[0].length),
              mayAppendLineEnding: true,
              ...(nativeDesktop && item.role === "user" && metadata?.turn_id &&
                  Array.isArray(metadata.content_item_metadata) &&
                  metadata.content_item_metadata.some((part) => part?.provenance?.type === "user")
                ? { desktopInput: true } : {}),
            };
          }
        }
      }
    }
    if (parsed.type !== "event_msg" || !["task_complete", "turn_aborted"].includes(item?.type)) return;
    if (offer && item.turn_id === offer.turn) state.targetFinished = true;
    if (state.fact?.turnId && item.turn_id === state.fact.turnId) {
      state.fact.state = "completed";
      state.fact.turnOutcome = item.type === "task_complete" ? "completed" : "interrupted";
      if (item.type === "task_complete" && typeof item.last_agent_message === "string") {
        state.fact.result = item.last_agent_message;
      }
    }
    if (item.turn_id === state.turnId) state.turnId = undefined;
  }
  function result() {
    if (state.ambiguous) return undefined;
    if (state.fact) return cloneWorkFact(state.fact);
    if (state.targetFinished) return { operationId, sessionId, state: offer.claimed ? "unconfirmed" : "missed" };
    return undefined;
  }
  function fork() {
    const scanner = createWorkFactScanner(sessionId, operationId, reference, expectedTurn, expectedInput, offer, nativeDesktop, fromDesktop);
    Object.assign(scanner.state, state, { fact: cloneWorkFact(state.fact) });
    return scanner;
  }
  return { state, feedLine, result, fork };
}

function sliceBufferLines(buf, dropLeadingPartial) {
  const firstNl = buf.indexOf(10);
  if (firstNl === -1) {
    return {
      leadingPartial: dropLeadingPartial ? buf.toString("utf8") : "",
      lines: [],
      trailingPartial: dropLeadingPartial ? "" : buf.toString("utf8"),
      committedBytes: 0,
    };
  }
  const lastNl = buf.lastIndexOf(10);
  const leadingPartial = dropLeadingPartial ? buf.subarray(0, firstNl).toString("utf8") : "";
  const bodyStart = dropLeadingPartial ? firstNl + 1 : 0;
  const body = lastNl >= bodyStart ? buf.subarray(bodyStart, lastNl).toString("utf8") : "";
  const lines = bodyStart <= lastNl ? body.split("\n") : [];
  const trailingPartial = lastNl + 1 < buf.length ? buf.subarray(lastNl + 1).toString("utf8") : "";
  return { leadingPartial, lines, trailingPartial, committedBytes: lastNl + 1 };
}

function anchorSlice(buf, committedBytes) {
  if (committedBytes <= 0) return Buffer.alloc(0);
  const len = Math.min(64, committedBytes);
  return Buffer.from(buf.subarray(committedBytes - len, committedBytes));
}

function extendWorkFactAnchor(anchor, bytes) {
  if (bytes.length >= 64) return anchorSlice(bytes, bytes.length);
  return Buffer.concat([anchor.subarray(Math.max(0, anchor.length + bytes.length - 64)), bytes]);
}

async function scanWorkFactDelta(handle, start, end, anchor, scanner) {
  const block = Buffer.allocUnsafe(Math.min(256 * 1024, end - start));
  const decoder = new StringDecoder("utf8");
  let trailingPartial = "", committedEnd = start, tailAnchor = anchor, readTail = anchor;

  for (let position = start; position < end;) {
    const { bytesRead } = await handle.read(block, 0, Math.min(block.length, end - position), position);
    if (!bytesRead) break;
    const bytes = block.subarray(0, bytesRead);
    const committedBytes = bytes.lastIndexOf(10) + 1;
    if (committedBytes) {
      const firstNewline = bytes.indexOf(10);
      scanner.feedLine(trailingPartial + decoder.end(bytes.subarray(0, firstNewline)));
      const { lines } = sliceBufferLines(bytes.subarray(firstNewline + 1, committedBytes), false);
      for (const line of lines) scanner.feedLine(line);
      trailingPartial = "";
      committedEnd = position + committedBytes;
      tailAnchor = extendWorkFactAnchor(readTail, bytes.subarray(0, committedBytes));
    }
    trailingPartial += decoder.write(bytes.subarray(committedBytes));
    readTail = committedBytes === bytesRead ? tailAnchor : extendWorkFactAnchor(readTail, bytes);
    position += bytesRead;
  }

  return { committedEnd, tailAnchor, trailingPartial: trailingPartial + decoder.end() };
}

const staleExecRunningMs = 3 * 60 * 1000;
const staleExecRunning = at => Date.now() - at > staleExecRunningMs;

const activityBlock = 64 * 1024;
const activityBudget = 2 * 1024 * 1024;
const timestampPrefix = /^\s*\{\s*(?:"type"\s*:\s*"[^"\\]*"\s*,\s*)?"timestamp"\s*:\s*"([^"\\]+)"/;

async function rolloutActivityAt(file) {
  const handle = await openLog(file);
  try {
    const { size } = await handle.stat();
    const floor = Math.max(0, size - activityBudget);
    const block = Buffer.allocUnsafe(activityBlock);
    const prefix = Buffer.allocUnsafe(256);
    let lineEnd, checked = 0;
    async function activity(start, end) {
      const length = Math.min(end - start, prefix.length);
      if (length <= 0) return;
      const { bytesRead } = await handle.read(prefix, 0, length, start);
      const header = prefix.toString("utf8", 0, bytesRead);
      const leading = timestampPrefix.exec(header)?.[1];
      if (leading !== undefined) return Date.parse(leading);
      if (end - start !== bytesRead) return;
      try { return Date.parse(JSON.parse(header)?.timestamp); } catch { return; }
    }
    for (let right = size; right > floor;) {
      const left = Math.max(floor, right - block.length);
      const { bytesRead } = await handle.read(block, 0, right - left, left);
      const bytes = block.subarray(0, bytesRead);
      for (let cut = bytes.length; cut > 0;) {
        const newline = bytes.lastIndexOf(10, cut - 1);
        if (newline < 0) break;
        const end = lineEnd;
        lineEnd = left + newline;
        cut = newline;
        // A newline delimits a committed record. Read only its top-level metadata prefix.
        if (end === undefined || end - lineEnd < 2) continue;
        if (++checked > 128) return;
        const stamp = await activity(lineEnd + 1, end);
        if (Number.isFinite(stamp)) return stamp;
      }
      right = left;
    }
    if (floor === 0 && lineEnd > 0) {
      const stamp = await activity(0, lineEnd);
      if (Number.isFinite(stamp)) return stamp;
    }
  } finally { await handle.close(); }
}

function codexBoundaryRecord(row, offset) {
  if (row.type !== "event_msg") return;
  const item = row.payload;
  if (item?.type === "task_started") return { message: { turnId: item.turn_id ?? null, running: true, at: iso(row.timestamp) } };
  if (item?.type === "task_complete" || item?.type === "turn_aborted") {
    return { message: { turnId: item.turn_id ?? null, running: false, at: iso(row.timestamp), offset } };
  }
}

function endsCodexTurn(start, end) {
  return !start.turnId || !end.turnId || start.turnId === end.turnId;
}

export async function codexWorkFact(file, id, operationId, reference, offer, nativeDesktop, late, observation = {}) {
  if (!reference) return;
  const sessionId = "codex:" + id;
  const expectedTurn = observation.turnId ?? offer?.turn;
  const expectedInput = observation.inputId;
  const fromDesktop = operationId.startsWith("pocket-desktop-");
  const deepLimit = (nativeDesktop || expectedTurn) ? 24 * 1024 * 1024 : late ? 8 * 1024 * 1024 : 0;
  const cacheKey = JSON.stringify([
    workFactSourceKey(file), id, operationId, reference,
    expectedTurn ?? "", expectedInput ?? "", offer?.turn ?? "", offer?.claimed ? 1 : 0,
    nativeDesktop ? 1 : 0, deepLimit,
  ]);
  const handle = await openLog(file);
  try {
    const info = await handle.stat({ bigint: true }).catch(() => handle.stat());
    const size = Number(info?.size ?? 0);
    const identity = `${info?.dev ?? ""}:${info?.ino ?? ""}:${info?.birthtimeNs ?? info?.birthtimeMs ?? ""}`;
    const mtimeKey = String(info?.mtimeNs ?? info?.mtimeMs ?? "");
    const cached = workFactCache.get(cacheKey);
    // Case 1: Rollout file is completely unchanged -> 0 bytes read.
    if (cached && cached.identity === identity && cached.size === size && cached.mtimeKey === mtimeKey) {
      workFactCache.delete(cacheKey);
      workFactCache.set(cacheKey, cached);
      return cloneWorkFact(cached.result);
    }
    const saveCache = (entry) => {
      workFactCache.delete(cacheKey);
      workFactCache.set(cacheKey, entry);
      if (workFactCache.size > 64) workFactCache.delete(workFactCache.keys().next().value);
      return cloneWorkFact(entry.result);
    };
    // Case 2: Rollout file grew -> verify 64-byte anchor at cached.nextOffset to distinguish true append
    // from in-place rewrite, then read ONLY the appended delta bytes.
    if (cached && cached.identity === identity && size > cached.size && cached.scanner && cached.nextOffset <= size) {
      const anchor = cached.tailAnchor ?? Buffer.alloc(0);
      const readStart = Math.max(0, cached.nextOffset - anchor.length);
      const check = await readHandleRange(handle, readStart, cached.nextOffset - readStart);
      if (check.equals(anchor)) {
        const scanner = cached.scanner.fork();
        const { committedEnd, tailAnchor, trailingPartial } =
          await scanWorkFactDelta(handle, cached.nextOffset, size, anchor, scanner);
        let result = scanner.result();
        if (!result && trailingPartial) {
          const probe = scanner.fork();
          probe.feedLine(trailingPartial);
          result = probe.result();
        }
        return saveCache({
          identity, size, mtimeKey,
          nextOffset: committedEnd,
          tailAnchor,
          scanner,
          result,
        });
      }
    }
    // Case 3: Cold / truncated / replaced -> read 1 MiB tail once; if deeper scan needed,
    // read ONLY the non-overlapping earlier slice [deepStart, tailStart] and reuse the 1 MiB tail.
    const recentLimit = 1024 * 1024;
    const tailStart = Math.max(0, size - recentLimit);
    const tailBuf = await readHandleRange(handle, tailStart, size - tailStart);
    const tailParts = sliceBufferLines(tailBuf, tailStart > 0);
    const committedEnd = tailStart + tailParts.committedBytes;
    const tailAnchor = anchorSlice(tailBuf, tailParts.committedBytes);

    const tailScanner = createWorkFactScanner(sessionId, operationId, reference, expectedTurn, expectedInput, offer, nativeDesktop, fromDesktop);
    for (const line of tailParts.lines) tailScanner.feedLine(line);
    let tailResult = tailScanner.result();
    if (!tailResult && tailParts.trailingPartial) {
      const probe = createWorkFactScanner(sessionId, operationId, reference, expectedTurn, expectedInput, offer, nativeDesktop, fromDesktop);
      Object.assign(probe.state, {
        fact: tailScanner.state.fact ? { ...tailScanner.state.fact } : undefined,
        turnId: tailScanner.state.turnId,
        targetFinished: tailScanner.state.targetFinished,
        ambiguous: tailScanner.state.ambiguous,
      });
      probe.feedLine(tailParts.trailingPartial);
      tailResult = probe.result();
    }
    if (tailResult || offer || !deepLimit || tailStart === 0) {
      return saveCache({
        identity, size, mtimeKey,
        nextOffset: committedEnd,
        tailAnchor,
        scanner: tailScanner,
        result: tailResult,
      });
    }

    // Non-overlapping earlier slice [deepStart, tailStart] — never re-reads the last 1 MiB.
    const deepStart = Math.max(0, size - deepLimit);
    const earlierBuf = await readHandleRange(handle, deepStart, tailStart - deepStart);
    const earlierParts = sliceBufferLines(earlierBuf, deepStart > 0);
    const joinedBoundary = earlierParts.trailingPartial + tailParts.leadingPartial;

    const deepScanner = createWorkFactScanner(sessionId, operationId, reference, expectedTurn, expectedInput, offer, nativeDesktop, fromDesktop);
    for (const line of earlierParts.lines) deepScanner.feedLine(line);
    if (joinedBoundary) deepScanner.feedLine(joinedBoundary);
    for (const line of tailParts.lines) deepScanner.feedLine(line);
    let deepResult = deepScanner.result();
    if (!deepResult && tailParts.trailingPartial) {
      const probe = createWorkFactScanner(sessionId, operationId, reference, expectedTurn, expectedInput, offer, nativeDesktop, fromDesktop);
      Object.assign(probe.state, {
        fact: deepScanner.state.fact ? { ...deepScanner.state.fact } : undefined,
        turnId: deepScanner.state.turnId,
        targetFinished: deepScanner.state.targetFinished,
        ambiguous: deepScanner.state.ambiguous,
      });
      probe.feedLine(tailParts.trailingPartial);
      deepResult = probe.result();
    }
    return saveCache({
      identity, size, mtimeKey,
      nextOffset: committedEnd,
      tailAnchor,
      scanner: deepScanner,
      result: deepResult,
    });
  } finally { await handle.close(); }
}

const codexCalls = new Set(["function_call", "custom_tool_call"]);
const codexResults = new Set(["function_call_output", "custom_tool_call_output"]);
function projectNotice(item, timestamp, fallback) {
  return async (findEarlier) => {
    const call = await findEarlier(item.call_id, (row) =>
      row.type === "response_item" && codexCalls.has(row.payload?.type) &&
      row.payload.call_id === item.call_id && row.payload.name === codexNoticeTool);
    const text = codexNoticeText(call?.payload);
    if (!text) return fallback;
    return { message: { ...message(codexNoticePrefix + item.call_id, "assistant", text, iso(timestamp)), kind: "notice" } };
  };
}

function codexRecord(record, offset, decorate, threadId, reader) {
  const item = record?.payload;
  if (record?.type === "event_msg") {
    const activity = codexItemActivity(item, threadId);
    if (activity) {
      const entry = { activities: [{ ...activity, at: iso(record.timestamp) }] };
      if (activity.name !== "subagent_interacted") return entry;
      return { ...entry, async resolve(findEarlier) {
        const request = await findEarlier(activity.id, row => row.type === "response_item" &&
          row.payload?.call_id === activity.id && followupTurn(row.payload) === activity.turnId);
        return { activities: [qualifyFollowup(entry.activities[0], followupTurn(request?.payload))] };
      } };
    }
    if (item?.type === "item_completed") return asyncQuestion(record, threadId) ?? generatedImageRecord(record, threadId);
    const state = { task_started: "running", task_complete: "idle", turn_aborted: "idle" }[item?.type];
    return state ? { status: state } : undefined;
  }
  if (record?.type === "response_item" && typeof item?.call_id === "string" &&
    (codexCalls.has(item.type) || codexResults.has(item.type))) {
    const call = codexCalls.has(item.type);
    if (call && item.name === codexNoticeTool) return;
    const { status: state, summary, exitCode } = call ? {} : codexToolResult(item);
    const activity = {
      ...(call ? { status: "running" } : {}),
      activities: [{
        id: item.call_id, kind: "tool",
        ...(call ? {
          ...toolActivity(item.name, item.arguments ?? item.input),
          subagentLink: subagentCall("codex", item.name, item.arguments ?? item.input),
          name: toolName(item.name), title: toolDisplay(item.name, item.arguments ?? item.input), state: "running",
        } : { state, summary, exitCode }),
        ...(typeof item.internal_chat_message_metadata_passthrough?.turn_id === "string"
          ? { turnId: item.internal_chat_message_metadata_passthrough.turn_id } : {}),
        at: iso(record.timestamp)
      }]
    };
    if (!call && acceptedNoticeReceipt(item)) {
      return { ...activity, resolve: projectNotice(item, record.timestamp, activity) };
    }
    const result = !call && state === "returned" && subagentResult(item.output);
    if (result?.agent) return { ...activity, async resolve(findEarlier) {
      const request = await findEarlier(item.call_id, row => row.type === "response_item" &&
        codexCalls.has(row.payload?.type) && row.payload.call_id === item.call_id);
      if (request) activity.activities[0].subagentLink = subagentCall("codex", request.payload.name, request.payload.arguments, result);
      return activity;
    } };
    return activity;
  }
  if (record?.type !== "response_item" || item?.type !== "message"
    || !["user", "assistant"].includes(item.role) || !Array.isArray(item.content)) return;
  const isUser = item.role === "user";
  const kinds = isUser ? item.internal_chat_message_metadata_passthrough?.content_item_kinds : undefined;
  const alignedKinds = Array.isArray(kinds) && kinds.length === item.content.length ? kinds : undefined;
  const rawText = item.content.flatMap((part, index) => {
    if (!["input_text", "output_text"].includes(part?.type) || typeof part.text !== "string") return [];
    if (!isUser) return [part.text];
    const kind = alignedKinds?.[index];
    if (codexImageWrapper(item.content, index) || injectedKinds.has(kind) || isInternalGoalInput(record, index)) return [];
    const text = kind ? part.text : legacyUserText(part.text);
    return text ? [text] : [];
  }).join("\n");
  const original = isUser ? originalInput(rawText) : rawText;
  const reply = isUser && asyncReply(rawText);
  if (reply) {
    const answer = { ...message(String(item.id ?? "codex-" + offset), "user", reply.text, iso(record.timestamp)),
      kind: "question_answer", meta: reply.meta };
    return { message: answer, resolve: findEarlier => replayAsyncAnswer(answer, threadId, findEarlier) };
  }
  const reference = isUser ? pocketNotice.exec(original)?.[1] : undefined;
  const text = reference ? original.replace(pocketNotice, "") : original;
  const media = isUser ? decorate?.(text, reference) : undefined;
  const nativeImages = isUser && !media ? codexUserImages(item.content) : [];
  if (!text.trim() && !media && !nativeImages.length) return;
  const render = displayText => ({
    message: {
      ...message(String(item.id ?? "codex-" + offset), item.role, displayText,
        iso(record.timestamp), item.status === "in_progress" ? "streaming" : "final", codexMessageMeta(item)),
      ...(reference ? { reference } : {}),
      ...(!isUser && ((item.status && !["completed", "final"].includes(item.status)) ||
        (item.phase && !["final_answer", "commentary"].includes(item.phase)) || item.content.some(p => p?.type !== "output_text"))
        ? { [incompleteMediaSource]: true } : {}),
      ...(isUser && item.content.some(part => part?.type !== "input_text") && { [incompleteTurnInput]: true }),
      ...(typeof item.internal_chat_message_metadata_passthrough?.turn_id === "string" &&
        { turnId: item.internal_chat_message_metadata_passthrough.turn_id }),
      ...(media ? { attachments: media.attachments } : {}),
      ...(nativeImages.length ? { [nativeUserImageSlots]: nativeImages } : {}),
    }
  });
  const originalMessage = render(media?.text ?? text);
  const candidate = !isUser && reader && item.phase !== "commentary" && heartbeatCandidate(text, item.status === "in_progress");
  if (candidate) return { resolve: async () => {
    if (!await heartbeatTurn(reader, originalMessage.message.turnId, offset)) return originalMessage;
    return candidate.text ? render(candidate.text) : undefined;
  } };
  return originalMessage;
}

import { heartbeatCandidate, heartbeatTurn } from "./heartbeat.mjs";
import { isInternalGoalInput } from "./internal-input.mjs";
import { nativeTurnInputId } from "../../contracts/turn-actions.mjs";
import { codexTurnFacts, revertCodexHistory } from "./turn-actions.mjs";

export function codexAdapter(config, files, stop, sourcePort, publicSession = id => "codex:" + id, { readIndex } = {}) {
  const data = sourcePort ?? codexDatabaseSource(config);
  const indexed = ["index", "shadow"].includes(readIndex?.mode) && createCodexReadIndex(readIndex);
  const decorateFor = id => files ? (text, reference) => files.desktop(publicSession(id), text, reference) : undefined;
  function ensureReadIndex(row, reader) {
    const decorate = decorateFor(row.id);
    return indexed.ensure(publicSession(row.id), row, reader,
      (record, offset) => codexRecord(record, offset, decorate, row.id)?.message);
  }
  const findParents = codexHistoryBases(config.codexHome);
  const historyParents = row => findParents(row.file, row.id, Boolean(row.archived));
  async function inheritedLookup(row, read) {
    for (const { reader } of await historyParents(row)) {
      const value = await read(reader);
      if (value) return value;
    }
  }
  const mediaRecord = mediaRecords((row, offset) => {
    if (row?.type === "response_item") {
      const item = row.payload;
      if (item?.type === "message") return String(item.id ?? "codex-" + offset);
      if (codexResults.has(item?.type) && typeof item.call_id === "string" && acceptedNoticeReceipt(item)) {
        return codexNoticePrefix + item.call_id;
      }
    }
    return generatedImageId(row);
  }, codexMediaRecordOptions);
  const recordFor = (id, reader) => (record, offset) => codexRecord(record, offset,
    files ? (text, reference) => files.desktop(publicSession(id), text, reference) : undefined, id, reader);
  async function desktopReplyText(row, item, turnId) {
    const candidate = item.phase !== "commentary" && heartbeatCandidate(item.text, true);
    if (candidate && await heartbeatTurn(data.rolloutReader(row.file), turnId)) return candidate.text;
    return item.text;
  }
  const bridge = registeredBridge(config, "codex");
  const managed = config.codexManagedInstance === true;
  const writable = (id, turn) => managed || Boolean(desktop?.has(id) || turn?.desktopRecoverable || bridge.has(id) || config.codexExe);
  const runCli = (args, timeout = 10000) => {
    const launch = resolveCodexLaunchSpec(config.codexExe);
    return exec(launch.command, [...launch.argsPrefix, ...(config.codexCliArgs ?? []), ...args], {
      windowsHide: true, timeout, maxBuffer: 64 * 1024, env: { ...process.env, CODEX_HOME: config.codexHome },
    });
  };
  let cliProbe;
  function queueReady() {
    if (!config.codexExe) return false;
    if (!cliProbe || Date.now() > cliProbe.until) {
      cliProbe = { until: Date.now() + 30_000, ready: runCli(["queue", "--help"], 2000).then(() => true, () => false) };
    }
    return cliProbe.ready;
  }
  let workspaceColumn, metadataColumn, relationshipColumns, familySnapshot, archivedSnapshot, readVersion;
  const activeCountCaches = { readTurns: versionedRead(512), readTail: versionedRead(1024) };
  const titles = codexTitles(join(config.codexHome, "session_index.jsonl"));
  function database() {
    workspaceColumn ??= data.threadColumns().has("cwd") ? ",cwd" : "";
    metadataColumn ??= ["updated_at_ms", "created_at_ms", "created_at", "archived_at_ms", "archived_at", "model"]
      .filter((column) => data.threadColumns().has(column))
      .map((column) => "," + column).join("");
    relationshipColumns ??= familyColumns.filter(column => data.threadColumns().has(column)).map(column => "," + column).join("");
    return data.read();
  }
  function readFamilies(archived = false, fresh = false) {
    const cached = archived ? archivedSnapshot : familySnapshot;
    if (!fresh && cached && Date.now() < cached.expires) return cached;
    const index = database();
    readVersion ??= index.prepare("PRAGMA data_version");
    const version = readVersion.get().data_version;
    if (cached?.version === version) {
      cached.expires = Date.now() + 1000;
      return cached;
    }
    const order = data.threadColumns().has("updated_at_ms") ? "updated_at_ms DESC," : "";
    const archivedFlag = archived ? 1 : 0;
    const rows = index.prepare("SELECT id,updated_at,rollout_path" + relationshipColumns + " FROM threads WHERE archived=" + archivedFlag + " ORDER BY " + order + "updated_at DESC,id").all();
    const edges = new Map();
    try {
      const hasStatus = index.prepare("PRAGMA table_info(thread_spawn_edges)").all().some(col => col.name === "status");
      const fields = hasStatus ? "child_thread_id, parent_thread_id, status" : "child_thread_id, parent_thread_id";
      for (const edge of index.prepare("SELECT " + fields + " FROM thread_spawn_edges").all()) {
        edges.set(edge.child_thread_id, edge);
      }
    } catch (error) {
      // Older native databases expose parentage only in threads.
      if (!/^no such (table|column): /.test(error.message)) throw error;
    }
    const families = new Map(rows.map(row => [row.id, codexFamily(row, edges.get(row.id))]).filter(([, family]) => family));
    const next = { version, directoryRows: new Map(), ids: rows.map(row => row.id), families, edges,
      counts: countSubagents(families.values()),
      activeCount: archived
        ? async () => 0
        : codexActiveCounter(config.codexHome, rows, families, data, codexBoundaryRecord, rolloutActivityAt, activeCountCaches),
      expires: Date.now() + 1000 };
    if (archived) archivedSnapshot = next;
    else familySnapshot = next;
    return next;
  }
  function activeFamilies(fresh = false) {
    return readFamilies(false, fresh);
  }
  async function project(row, title, file, opts, lightweight = false, snapshot = activeFamilies()) {
    const { turn: observedTurn, writable: explicitWritable, historyOnly, ...view } = opts;
    const key = "codex:" + row.id;
    const family = codexFamily(row, snapshot.edges.get(row.id));
    const createdAt = iso(row.created_at_ms > 0 ? row.created_at_ms : row.created_at, null);
    const archived = Boolean(row.archived);
    const archivedAt = archived ? iso(row.archived_at_ms > 0 ? row.archived_at_ms : row.archived_at, null) : null;
    const platformTitle = cleanTitle(family?.subagentMeta.nickname) || title || cleanTitle(row.title);
    const cleanedFirstPrompt = lightweight || platformTitle || !file ? "" : await readFirstPrompt(file, row.id, row).catch(() => "");
    const tracksTurn = Boolean(file && !archived && !historyOnly);
    const turn = tracksTurn ? observedTurn ?? await sessionTurn(row, file, lightweight) : undefined;
    const sessionWritable = !archived && !historyOnly && (explicitWritable === true || (explicitWritable !== false && writable(row.id, turn)));
    const currentTurnId = turn?.turn ?? null;
    const status = turn?.status ?? (opts.status === "running" && file &&
      staleRunning((await data.rolloutReader(file).stat().catch(() => ({}))).mtimeMs) ? "unknown" : opts.status);
    return {
      ...summarize("codex", row.id, "Codex 会话", iso(row.updated_at),
        { preview: row.preview ?? "", ...view, writable: sessionWritable, status }),
      ...sessionFamily(key, family, snapshot.counts, family ? 0 : await snapshot.activeCount(key)),
      ...(createdAt ? { createdAt } : {}),
      archived,
      ...(archivedAt ? { archivedAt } : {}),
      workspace: row.cwd, platformTitle, cleanedFirstPrompt,
      canArchive: !historyOnly && (managed || Boolean(
        (archived ? desktop?.candidate(row.id) : (desktop?.has(row.id) || turn?.desktopRecoverable))
        && (await desktop.lifecycleCapabilities()).canArchive
      )),
      canInterruptTurn: turn?.canInterruptTurn,
      ...(lightweight ? { model: row.model,
        lastEventAt: turn?.lastEventAt ?? iso(row.updated_at_ms ?? row.updated_at) } : {}),
      ...(tracksTurn ? { currentTurnId } : {}),
      ...(config.codexAccount ? { accountRef: "codex:local" } : {}),
      ...(desktopCandidate(row.id) && !archived ? { modelSettings: true } : {}),
      steerConfigured: turn?.steerConfigured, steerSupported: turn?.steerSupported,
      steerOwnerOffline: turn?.steerOwnerOffline, immediateIdle: turn?.immediateIdle, idleQueueStart: turn?.idleQueueStart
    };
  }
  const directoryTail = versionedRead();
  const firstPrompts = versionedRead();
  const forkStarts = new Map();
  async function forkStartOffset(reader, row) {
    if (!reader || !row) return 0;
    const isSubagent = Boolean(codexFamily(row)) ||
      (typeof row.source === "string" && row.source.includes("subagent"));
    if (!isSubagent) return 0;
    const { identity } = await reader.inspect();
    const key = JSON.stringify([row.id, identity]);
    if (forkStarts.has(key)) {
      const value = forkStarts.get(key);
      forkStarts.delete(key);
      forkStarts.set(key, value);
      return value;
    }
    const { offset, final } = await scanCodexForkStartOffset(reader);
    if (final) {
      forkStarts.set(key, offset);
      if (forkStarts.size > 256) forkStarts.delete(forkStarts.keys().next().value);
    }
    return offset;
  }
  const latestPersistedAt = new Map();
  function rememberPersistedAt(id, createdAt) {
    const ms = Date.parse(createdAt);
    if (!Number.isFinite(ms)) return;
    const prev = latestPersistedAt.get(id) ?? -Infinity;
    if (ms > prev) {
      latestPersistedAt.delete(id);
      latestPersistedAt.set(id, ms);
      if (latestPersistedAt.size > 512) latestPersistedAt.delete(latestPersistedAt.keys().next().value);
    }
  }
  async function readFirstPrompt(file, id, row) {
    const reader = data.rolloutReader(file);
    const minOffset = await forkStartOffset(reader, row).catch(() => 0);
    const { stamp, info } = await reader.inspect();
    return firstPrompts(id + ":" + minOffset, stamp + ":" + info.ctimeMs, () => firstPrompt(reader, codexRecord, minOffset));
  }

  async function readDirectoryTail(file, id, row) {
    const reader = data.rolloutReader(file);
    const minOffset = await forkStartOffset(reader, row).catch(() => 0);
    const { stamp, info } = await reader.inspect();
    return directoryTail(id + ":" + minOffset, stamp + ":" + info.ctimeMs, async () => {
      const page = await logPage(reader, "codex:" + id,
        (record, offset) => codexRecord(record, offset, undefined, id, reader), null, 4, 128 * 1024, { minOffset });
      const lastMsg = page.messages.at(-1);
      return { status: page.status, preview: clip(lastMsg?.text ?? "", 120), lastMessageAt: lastMsg?.createdAt };
    });
  }

  async function directoryRow(row, query, snapshot, sessionTitles) {
    const archived = Boolean(row.archived);
    const file = await data.rollout(row.rollout_path, archived).catch(() => undefined);
    let turn;
    if (row.source === "exec" && !query?.includeExec) {
      if (!file || archived) return;
      turn = await sessionTurn(row, file, true);
      if (turn.status !== "running") return;
    }
    const needsSubagentPreview = snapshot.families.has(row.id);
    if (!turn && file && !archived) {
      turn = await sessionTurn(row, file, true);
    }
    const result = file && (needsSubagentPreview || turn?.status === undefined)
      ? await readDirectoryTail(file, row.id, row).catch(() => undefined) : undefined;
    const preview = needsSubagentPreview && result?.preview;
    return project(row, sessionTitles.get(row.id), file, { writable: !archived && file ? undefined : false,
      status: result?.status, turn, ...(preview ? { preview } : {}) }, false, snapshot);
  }
  async function get(id, retainReadError = false) {
    if (!nativeId.test(id)) throw missing();
    const index = database();
    const row = index.prepare("SELECT id,title,updated_at,preview,rollout_path,archived"
      + workspaceColumn + metadataColumn + relationshipColumns + " FROM threads WHERE id=?").get(id);
    if (!row) throw missing();
    const file = await data.rollout(row.rollout_path, Boolean(row.archived))
      .catch(error => { throw retainReadError && error.code !== "ENOENT" ? error : missing(); });
    return { ...row, file, scope: "codex:" + id };
  }
  function validNativeSnapshot(value) {
    return Array.isArray(value.items) && value.items.length <= 64 && value.items.every(item =>
      nativeId.test(item.turnId ?? "") && typeof item.itemId === "string" && item.itemId.length <= 160 &&
      typeof item.text === "string" && item.text.length <= 32768 && Number.isFinite(Date.parse(item.at)));
  }
  const ownerChecks = new Map();
  const ownerGenerations = new Map();
  let globalOwnerGeneration = 0;
  function currentOwnerGeneration(id) {
    return globalOwnerGeneration + (ownerGenerations.get(id) ?? 0);
  }
  function invalidateOwnerCheck(id) {
    if (id === undefined) {
      globalOwnerGeneration++;
      ownerChecks.clear();
      return;
    }
    ownerGenerations.set(id, (ownerGenerations.get(id) ?? 0) + 1);
    ownerChecks.delete(id);
  }
  // Keep the last observed bridge event through the idle edge even when
  // the rollout is still being flushed. Never retain reply content here.
  const bridgeEvents = new Map();
  function rememberCompaction(id, turn, event) {
    if (!event) return;
    const prior = bridgeEvents.get(id);
    const compaction = mergeCompaction(event, prior?.compaction);
    bridgeEvents.delete(id);
    bridgeEvents.set(id, { turn, compaction });
    if (bridgeEvents.size > 64) bridgeEvents.delete(bridgeEvents.keys().next().value);
  }
  const desktop = codexDesktop(config, get, { onInvalidate: invalidateOwnerCheck });
  const permissions = codexPermissions(config, get, desktop);
  const activeWithoutTurn = Symbol("activeWithoutTurn");
  const ownerOffline = Symbol("ownerOffline");
  const readOwnerTurn = (id, endedTurn) => desktop.observeTurn(id, undefined, endedTurn)
    .then(info => ({ ...info, active: info.turn === undefined ? activeWithoutTurn : info.turn }))
    .catch(() => ({ active: ownerOffline }));
  function desktopActiveTurn(id, boundary, lightweight = false, staleIdle = false) {
    const observed = boundary.turn ?? boundary.endedTurn ?? null;
    const generation = currentOwnerGeneration(id);
    let check = ownerChecks.get(id);
    const now = Date.now();
    if (!check || check.generation !== generation || check.observed !== observed || check.endedTurn !== boundary.endedTurn ||
        (!check.pending && check.expires <= now)) {
      const sameGeneration = check?.generation === generation;
      const prior = sameGeneration && check?.observed === observed && check.active !== boundary.endedTurn ? check.result : undefined;
      const next = {
        generation,
        observed,
        endedTurn: boundary.endedTurn,
        active: prior?.active,
        result: prior,
      };
      next.pending = readOwnerTurn(id, boundary.endedTurn).then((info) => {
        if (ownerChecks.get(id) !== next || currentOwnerGeneration(id) !== generation) {
          return ownerChecks.get(id)?.result;
        }
        const active = info.active && info.active === next.endedTurn ? undefined : info.active;
        next.active = active;
        next.result = active === undefined ? undefined : { ...info, active };
        // Idle desktop checks are immediately busted by invalidateOwnerCheck() on desktop events
        // and by boundary.observed changes on rollout writes; avoid firing 300 idle RPCs every 15s.
        const idleTtl = lightweight ? (staleIdle ? 120_000 : 15_000) : 1_500;
        const fastRecheck = (next.active && next.active !== ownerOffline) || next.active === ownerOffline || boundary.status === "running";
        next.expires = Date.now() + (fastRecheck ? 1000 : idleTtl);
        next.pending = undefined;
        return next.result;
      });
      check = next;
      ownerChecks.set(id, check);
      if (ownerChecks.size > 2048) ownerChecks.delete(ownerChecks.keys().next().value);
    }
    // Keep the owner's answer when it arrives after the snapshot's latency budget.
    if (check.pending && boundary.status === "running") {
      return Promise.race([check.pending, delay(200, check.result, { ref: false })]);
    }
    if ((check.active !== undefined && check.active !== ownerOffline) || !check.pending) return check.result;
    return Promise.race([check.pending, delay(200, undefined, { ref: false })]);
  }

  async function sessionTurn(row, file, lightweight = false, fresh = false) {
    const { id } = row;
    const boundary = await boundaryState(row, file, lightweight).catch(() => ({ status: "unknown" }));
    const localSteer = useStop(id);
    const updatedMs = row.updated_at_ms > 0 ? row.updated_at_ms : (Number(row.updated_at) || 0) * 1000;
    const staleIdle = lightweight && boundary.status === "idle" && !desktop?.has(id) && updatedMs > 0 && staleRunning(updatedMs);
    const ownerObservation = desktopCandidate(id) && !localSteer
      ? await (fresh ? readOwnerTurn(id, boundary.endedTurn) : desktopActiveTurn(id, boundary, lightweight, staleIdle))
      : undefined;
    const ownerState = ownerObservation?.active;
    const desktopRecoverable = Boolean(desktopCandidate(id) && !localSteer && ownerState !== undefined && ownerState !== ownerOffline);
    const registered = Boolean(desktop?.has(id) || desktopRecoverable);
    const steerOwnerOffline = registered && ownerState === ownerOffline;
    const active = ownerState === ownerOffline || (ownerState && ownerState === boundary.endedTurn) ? undefined : ownerState;
    let deadDesktopTurn = false;
    if (active === null && boundary.status === "running" && row.source !== "cli" && row.source !== "exec" &&
        Boolean(desktop?.controls(id) || desktopRecoverable)) {
      if (ownerObservation?.status === "idle") {
        deadDesktopTurn = true;
      } else if (ownerObservation?.status === "notLoaded" && Number.isFinite(ownerObservation.ownerReadyAtMs)) {
        const lastActivityMs = await boundary.readActivityMs?.();
        if (Number.isFinite(lastActivityMs) && lastActivityMs > 0 && lastActivityMs < ownerObservation.ownerReadyAtMs) {
          deadDesktopTurn = true;
        }
      }
    }
    const immediateIdle = active === null && (boundary.status !== "running" || deadDesktopTurn) &&
      Boolean(desktop?.controls(id) || desktopRecoverable);
    const status = active ? "running" : immediateIdle ? "idle" : boundary.status;
    const ownerTurn = typeof active === "string" ? active : undefined;
    const turn = active === activeWithoutTurn || immediateIdle ? null : ownerTurn || boundary.turn || null;
    return {
      status, turn, endedTurn: boundary.endedTurn, endedOffset: boundary.endedOffset,
      lastEventAt: boundary.lastEventAt,
      desktopRecoverable,
      canInterruptTurn: managed ? Boolean(boundary.turn && fallbackRpc?.owns(id))
        : Boolean(ownerTurn && (await desktop.lifecycleCapabilities()).canInterrupt),
      steerConfigured: localSteer || registered,
      steerSupported: localSteer || Boolean(ownerTurn) || immediateIdle,
      steerOwnerOffline, immediateIdle, idleQueueStart: status === "idle" && !turn && (managed || bridge.has(id) || await queueReady()),
    };
  }
  const coalesceDiff = createInFlightCoalescer();
  const messagePages = new Map();
  const pageWindowStartMs = Symbol("pageWindowStartMs");
  function pageLowerBoundMs(messages, scannedStartMs) {
    let oldest = Infinity;
    for (const item of messages) {
      const ms = Date.parse(item?.createdAt);
      if (Number.isFinite(ms) && ms < oldest) oldest = ms;
    }
    if (Number.isFinite(oldest)) return oldest;
    return Number.isFinite(scannedStartMs) ? scannedStartMs : Infinity;
  }
  async function readActivity(row, activityId, options) {
    const query = { ...options, threadId: row.id };
    const read = reader => codexActivityDetail(reader, activityId, query);
    const detail = await read(data.rolloutReader(row.file)) ?? await inheritedLookup(row, read);
    return detail && { ...detail, ...activityOwner(codexThreadFamily(database(), row)) };
  }
  async function messagePage(row, before, limit) {
    const active = data.rolloutReader(row.file);
    const minOffset = await forkStartOffset(active, row).catch(() => 0);
    let oldestScannedMs = Infinity;
    const read = (reader, source, cursor, count, floor = 0) => {
      const parse = recordFor(row.id, reader);
      const trackedParse = before == null ? (record, offset) => {
        const ms = Date.parse(record?.timestamp);
        if (Number.isFinite(ms) && ms < oldestScannedMs) oldestScannedMs = ms;
        return parse(record, offset);
      } : parse;
      return logPage(reader, row.scope, trackedParse, cursor, count, undefined,
        { mediaPage:(info, start) => mediaRecord.page(source, info, start), ...codexMediaRecordOptions, minOffset: floor });
    };
    let cacheKey, cacheVer;
    if (before == null) {
      const { info: { size, mtimeMs }, identity } = await active.inspect();
      cacheKey = JSON.stringify([row.id, limit, minOffset]);
      cacheVer = JSON.stringify([row.file, identity, size, mtimeMs]);
      const hit = messagePages.get(cacheKey);
      if (hit && hit.version === cacheVer) {
        messagePages.delete(cacheKey);
        messagePages.set(cacheKey, hit);
        return {
          ...hit.value,
          messages: hit.value.messages.slice(),
          ...(hit.value.activities ? { activities: hit.value.activities.slice() } : {}),
        };
      }
    }
    let page, older;
    try { page = await read(active, row.file, before, limit, minOffset); }
    catch (error) {
      if (minOffset > 0) throw error;
      const { parents, index } = await inheritedCursor(row, before, error);
      const { reader } = parents[index];
      page = await read(reader, reader, before, limit);
      page.latestEventId = await logCursor(active, row.scope, true);
      older = parents.slice(index + 1);
    }
    // Only cache pure child-segment head pages (where nextBefore stays inside active rollout,
    // never touching historyParents or inherited cursors) so parent-chain changes can never serve stale history.
    if (before == null && (page.nextBefore || minOffset > 0) && cacheKey) {
      const cached = { ...page, [pageWindowStartMs]: oldestScannedMs };
      messagePages.delete(cacheKey);
      messagePages.set(cacheKey, { version: cacheVer, value: cached });
      if (messagePages.size > 24) messagePages.delete(messagePages.keys().next().value);
      return {
        ...cached,
        messages: cached.messages.slice(),
        ...(cached.activities ? { activities: cached.activities.slice() } : {}),
      };
    }
    if (page.nextBefore || minOffset > 0) return before == null ? { ...page, [pageWindowStartMs]: oldestScannedMs } : page;
    for (const { reader } of older ?? await historyParents(row)) {
      const free = limit - page.messages.length;
      if (!free) {
        const bounded = { ...page, nextBefore: await logCursor(reader, row.scope, true) };
        return before == null ? { ...bounded, [pageWindowStartMs]: oldestScannedMs } : bounded;
      }
      const part = await read(reader, reader, null, free);
      const activities = [...(part.activities ?? []), ...(page.activities ?? [])].slice(-40);
      page = { ...page, messages: [...part.messages, ...page.messages], nextBefore: part.nextBefore,
        ...(activities.length && { activities }) };
      if (page.nextBefore) break;
    }
    return before == null ? { ...page, [pageWindowStartMs]: oldestScannedMs } : page;
  }
  async function inheritedCursor(row, after, error) {
    if (error.code !== "INVALID_CURSOR") throw error;
    const parents = await historyParents(row);
    for (let index = 0; index < parents.length; index++) {
      try {
        await validateLogCursor(parents[index].reader, row.scope, after);
        return { parents, index };
      } catch (failure) { if (failure.code !== "INVALID_CURSOR") throw failure; }
    }
    throw error;
  }
  const progressSource = progressLog(codexProgressRecord);
  const progressMetadata = codexProgressMetadata(config.codexHome, database);
  const desktopCandidate = id => desktop?.has(id) || (!bridge.has(id) && desktop?.candidate(id));
  const useStop = (id) => !desktop?.controls(id) &&
    (stop?.registered(id) || (config.codexStopDiscover === true && !desktop && !bridge.has(id) && stop?.has(id)));
  const boundaryTurns = new Map();
  async function boundaryState(row, file, lightweight = false) {
    const { id, source } = row;
    const exec = source === "exec";
    const reader = data.rolloutReader(file);
    const { info: { size, mtimeMs }, identity } = await reader.inspect();
    const state = async (entry) => {
      const { last } = await entry.result;
      const observedAt = lightweight || (last?.running && (exec || staleRunning(mtimeMs)))
        ? await (entry.activity ??= rolloutActivityAt(reader).catch(() => undefined)) : undefined;
      const lastEventAt = observedAt === undefined ? last?.at : iso(observedAt);
      if (!last) return { lastEventAt };
      if (!last.running) return { status: "idle", turn: null, endedTurn: last.turnId, endedOffset: last.offset, lastEventAt };
      // An open Windows rollout may append newer events without updating its mtime.
      const stale = exec ? staleExecRunning(observedAt ?? (Date.parse(last.at) || mtimeMs))
        : staleRunning(mtimeMs) && staleRunning(observedAt ?? mtimeMs);
      if (stale) return { status: "unknown", turn: null, lastEventAt };
      const readActivityMs = async () => {
        const at = observedAt ?? await (entry.activity ??= rolloutActivityAt(reader).catch(() => undefined));
        const lastAt = Date.parse(last?.at);
        return Math.max(
          Number.isFinite(mtimeMs) ? mtimeMs : 0,
          Number.isFinite(at) ? at : 0,
          Number.isFinite(lastAt) ? lastAt : 0,
        );
      };
      return { status: "running", turn: last.turnId, lastEventAt, readActivityMs };
    };
    const saved = boundaryTurns.get(id);
    const minOffset = await forkStartOffset(reader, row).catch(() => 0);
    if (saved?.file === file && saved.identity === identity &&
        saved.size === size && saved.mtimeMs === mtimeMs && saved.minOffset === minOffset) return state(saved);
    const scope = "codex-boundary:" + id;
    const result = (async () => {
      if (saved?.file === file && saved.identity === identity && saved.minOffset === minOffset &&
          size > saved.size && size - saved.size <= 1024 * 1024) {
        const previous = await saved.result.catch(() => undefined);
        if (previous) {
          const delta = await logChanges(reader, scope, codexBoundaryRecord, previous.cursor, Infinity);
          let last = previous.last;
          for (const { message: next } of delta.events) {
            if (next.running || !last?.running || endsCodexTurn(last, next)) last = next;
          }
          return { last, cursor: delta.next };
        }
      }
      // Scan only native round boundaries; start with a bounded 256 KB tail read and cap cold/stale
      // directory listings instead of walking multi-dozen-MB rollouts back to byte 0.
      const tailBudget = 256 * 1024;
      const first = await logPage(reader, scope, codexBoundaryRecord, null, 1, tailBudget, { minOffset });
      let page = first;
      const isColdStale = lightweight && staleRunning(mtimeMs);
      let extraHops = 0;
      const maxColdHops = isColdStale ? 1 : 16;
      while (!page.messages.length && page.nextBefore && extraHops < maxColdHops) {
        extraHops++;
        page = await logPage(reader, scope, codexBoundaryRecord, page.nextBefore, 1, isColdStale ? 512 * 1024 : undefined, { minOffset });
      }
      let last = page.messages.at(-1);
      if (last && !last.running && page.nextBefore && !isColdStale) {
        const prior = await logPage(reader, scope, codexBoundaryRecord, page.nextBefore, 1, tailBudget, { minOffset });
        const start = prior.messages.at(-1);
        if (start?.running && !endsCodexTurn(start, last)) last = start;
      }
      return { last, cursor: first.latestEventId };
    })();
    const entry = { file, size, mtimeMs, identity, minOffset, result };
    boundaryTurns.delete(id);
    boundaryTurns.set(id, entry);
    if (boundaryTurns.size > 2048) boundaryTurns.delete(boundaryTurns.keys().next().value);
    try {
      return await state(entry);
    } catch (error) {
      if (boundaryTurns.get(id)?.result === result) boundaryTurns.delete(id);
      throw error;
    }
  }
  let fallbackRpc;
  function ensureRpc() {
    if (!managed) return { call: (method, params) => desktop?.readAccount(method, params) ??
      Promise.reject(new HttpError(503, "CODEX_OWNER_UNAVAILABLE", "等待原 Codex 桌面连接恢复")) };
    if (!fallbackRpc) fallbackRpc = codexRpc(config, publicSession);
    return fallbackRpc;
  }
  const commands = codexSessionCommands({
    ensureRpc, nativeId, get, recordFor, titles, project, bridge, desktop, stop, codexWorkFact, config, runCli, queueReady, permissions,
  });
  return {
    desktop, permissions, scheduledTasks: codexScheduledTasks(config.codexHome, {
      rollout: async id => data.rolloutReader((await get(id)).file),
    }),
    async canClearGoal(id, options) {
      if (managed || !desktopCandidate(id)) return false;
      const row = await get(id).catch(() => undefined);
      return Boolean(row && !row.archived && await desktop?.canClearGoal(id, options));
    },
    async clearGoal(id) {
      if (managed || !desktop || !desktopCandidate(id))
        throw new HttpError(409, "CODEX_GOAL_UNAVAILABLE", "当前会话没有可清除目标的桌面连接");
      const row = await get(id);
      if (row.archived) throw new HttpError(409, "SESSION_READ_ONLY", "会话已归档");
      return desktop.clearGoal(id);
    },
    async turnActionFacts(id, selection = {}, displayedTurnId) {
      if (!(await get(id)).archived) {
        if (managed) {
          const rpc = ensureRpc();
          return { ...await codexTurnFacts(rpc.call.bind(rpc), id, selection, { displayedTurnId }), strictRollback: true };
        }
        if (desktop?.has(id) || (!bridge.has(id) && desktop?.candidate(id))) {
          const facts = await desktop.turnActionFacts(id, selection, displayedTurnId).catch(() => undefined);
          if (facts) return { ...facts, strictRollback: true };
        }
        return { strictRollback: true, rollbackSupported: false, rollbackReason: "当前连接没有开放受保护的历史回滚" };
      }
      return {};
    },
    async persistResetModel(id, settings) {
      if (!managed) return desktop.persistResetModel(id, settings);
      await ensureRpc().exclusiveHistory(id, async call => {
        let { thread } = await call("thread/read", { threadId: id, includeTurns: false });
        if (thread?.id !== id || (thread.model && thread.model !== settings.model) ||
            (thread.reasoningEffort && thread.reasoningEffort !== settings.effort))
          throw new HttpError(409, "RESET_TARGET_CHANGED", "新会话的模型设置已变化，请核对后继续");
        if (thread.status?.type === "notLoaded") {
          await call("thread/resume", { threadId: id, excludeTurns: true });
          ({ thread } = await call("thread/read", { threadId: id, includeTurns: false }));
        }
        if (thread?.id !== id || thread.status?.type !== "idle" ||
            (settings.provider && thread.modelProvider !== settings.provider))
          throw new HttpError(409, "RESET_TARGET_CHANGED", "新会话的状态已变化，请核对后继续");
        await call("thread/settings/update", { threadId: id, model: settings.model, effort: settings.effort });
        const after = (await call("thread/read", { threadId: id, includeTurns: false })).thread;
        if (after?.id !== id || after.model !== settings.model || (after.reasoningEffort ?? null) !== settings.effort)
          throw new HttpError(502, "RESET_MODEL_UNCONFIRMED", "新会话已创建，模型设置待核对");
      });
    },
    async rollbackTurn(id, _expected, _input, { target, head, owner, queueWaiting }) {
      if (!head || !target?.turnId || (await get(id)).archived || queueWaiting()) {
        throw new HttpError(409, "TURN_CHANGED", "会话轮次或队列已变化，请重新打开菜单");
      }
      const messageId = target[nativeTurnInputId] ?? target.id;
      if (!managed) {
        if (!owner || !desktop) throw new HttpError(409, "TURN_ACTION_UNAVAILABLE", "当前连接无法回滚");
        return desktop.rollbackTurn(id, head, target.turnId, owner, queueWaiting, messageId);
      }
      return ensureRpc().exclusiveHistory(id, call => revertCodexHistory(call, id, head, target.turnId, queueWaiting, messageId));
    },
    historyDeliveryReferences: true,
    subagentTitle(id) {
      const columns = ["agent_nickname", "agent_role", "title"].filter(c => data.threadColumns().has(c));
      if (!columns.length) return;
      const row = database().prepare("SELECT " + columns.join(",") + " FROM threads WHERE id=? AND archived=0").get(id);
      return row && columns.map(c => row[c]).find(value => typeof value === "string" && value.trim());
    },
    ...(desktop ? { modelSettings: { supports: desktop.supportsSettings, read: desktop.read, write: desktop.write } } : {}),
    turnControl: stop || desktop ? {
      has: (id) => useStop(id) || desktopCandidate(id),
      async activeTurn(id) {
        const row = await get(id);
        if (row.archived) return null;
        if (useStop(id)) return (await boundaryState(row, row.file)).turn ?? null;
        return desktop?.activeTurn(id);
      },
      async prepareSteer(id, turn) {
        const row = await get(id);
        if (row.archived) throw new HttpError(409, "SESSION_READ_ONLY", "会话已归档");
        if (useStop(id)) {
          if ((await boundaryState(row, row.file)).turn !== turn) {
            throw Object.assign(new HttpError(409, "TURN_CHANGED", "原轮已变化，请刷新后选择发送方式"), { deliveryRejected: true });
          }
          return;
        }
        if (!desktop) throw new HttpError(422, "CODEX_OWNER_UNAVAILABLE", "暂时无法连接这个会话所属的 Codex 进程");
        return desktop.prepareSteer(id);
      },
      canReconcile: (id) => useStop(id) || desktop?.controls(id),
      canStartIdle: (id) => Boolean(desktop?.controls(id)),
      prepareIdle: (id) => desktop.prepareIdle(id),
      startIdle: (id, ...args) => desktop.startIdle(id, ...args),
      prepareImages(id, items, selection, start) {
        if (start ? desktop?.controls(id) : selection) return codexImages(items);
        if (hasCodexImages(items)) throw imagesNeedDesktop();
      },
      steer: (id, turn, text, operation, reference, owner, images) => owner
        ? desktop.steer(id, turn, text, operation, reference, owner, images) : stop.offer(id, turn, text, operation, reference),
    } : undefined,
    ensureRpc,
    async health(options) {
      timed("sqlite.codex", () => database().prepare("SELECT id FROM threads LIMIT 1").get());
      const owner = await timed("desktop.codex", () => desktop?.lifecycleCapabilities(true, options));
      const ready = managed || owner?.initialized === true || await queueReady();
      return { ready, detail: owner?.initialized || managed ? "本机会话索引与原生写入就绪"
        : ready ? "本机会话可读，等待消息可进入原 Codex 队列" : "本机会话可读，等待原 Codex 桌面连接恢复",
        capabilities: { canCreate: managed || owner?.canCreate === true, canArchive: managed || owner?.canArchive === true,
          canInterrupt: managed || owner?.canInterrupt === true } };
    },
    workspaces() {
      if (!workspaceColumn) return [];
      try {
        return database().prepare("SELECT DISTINCT cwd FROM threads WHERE archived=0 AND cwd IS NOT NULL AND cwd != '' ORDER BY updated_at_ms DESC LIMIT 12")
          .all().map((row) => row.cwd).filter((value) => typeof value === "string" && value.trim());
      } catch {
        return [];
      }
    },
    ...commands,
    async prepareSend(id, facts) {
      if (!facts?.nativeTarget) return commands.prepareSend(id, facts);
      const owner = JSON.parse(facts.nativeTarget);
      try {
        const selection = await desktop?.checkQueue(id, owner);
        if (selection) return { kind: "native", acceptsRunningQueue: true, selection };
      } catch { /* The same bound owner will be checked when retrying the delivery. */ }
      return { kind: "owner-wait", acceptsRunningQueue: true };
    },
    async archive(id) {
      await get(id);
      try {
        if (managed) await ensureRpc().withWriter(rpc => rpc.call("thread/archive", { threadId: id }));
        else {
          if (!desktop?.candidate(id)) throw new HttpError(409, "CODEX_OWNER_UNAVAILABLE", "此会话尚未接入原 Codex 桌面");
          await desktop.archive(id, true);
        }
      } catch (error) {
        if (error instanceof HttpError) throw error;
        throw new HttpError(502, "CODEX_ARCHIVE_FAILED", "归档 Codex 会话失败：" + (error?.message || "app-server 拒绝请求"));
      }
      familySnapshot = undefined;
      archivedSnapshot = undefined;
      invalidateOwnerCheck(id);
      return { sessionId: "codex:" + id, archived: true };
    },
    async unarchive(id) {
      if (!nativeId.test(id)) throw missing();
      try {
        if (managed) await ensureRpc().withWriter(rpc => rpc.call("thread/unarchive", { threadId: id }));
        else {
          if (!desktop?.candidate(id)) throw new HttpError(409, "CODEX_OWNER_UNAVAILABLE", "此会话尚未接入原 Codex 桌面");
          await desktop.archive(id, false);
        }
      } catch (error) {
        if (error instanceof HttpError) throw error;
        throw new HttpError(502, "CODEX_UNARCHIVE_FAILED", "恢复 Codex 会话失败：" + (error?.message || "app-server 拒绝请求"));
      }
      familySnapshot = undefined;
      archivedSnapshot = undefined;
      invalidateOwnerCheck(id);
      return { sessionId: "codex:" + id, archived: false };
    },
    ownsNativePin() {
      if (!desktop) return false;
      try { return data.threadColumns().has("thread_section_id"); }
      catch { return true; }
    },
    async pinnedSessions() { return this.ownsNativePin() ? data.pinnedIds().map(publicSession) : []; },
    canWriteNativePin: desktop?.canWriteNativePin,
    setPinned: (id, pinned) => desktop.setPinned(id, pinned),
    listSubagents(limit, query) { return this.list(limit, query); },
    async directoryMember(id, query, { overview = false } = {}) {
      if (!overview) return this.describe(id, { directoryQuery: query });
      if (!nativeId.test(id)) return;
      const row = database().prepare("SELECT id,title,updated_at,preview,rollout_path" + workspaceColumn + metadataColumn +
        relationshipColumns + " FROM threads WHERE archived=0 AND id=?").get(id);
      if (row) return directoryRow(row, query, activeFamilies(), await titles());
    },
    async list(limit, query) {
      const archivedOnly = query?.archivedOnly === true;
      const archivedFlag = archivedOnly ? 1 : 0;
      const snapshot = readFamilies(archivedOnly, true);
      const { ids, families } = snapshot;
      const selected = ids.filter(id => matchesSessionFamily(families.get(id), query));
      if (!selected.length) return [];
      const columns = workspaceColumn + metadataColumn + relationshipColumns;
      const index = database();
      const sessionTitles = await titles();
      const sessions = [];
      for (let i = 0; i < selected.length && sessions.length < limit;) {
        const keys = selected.slice(i, i + Math.min(24, limit - sessions.length));
        i += keys.length;
        const byId = snapshot.directoryRows;
        const missing = keys.filter(id => !byId.has(id));
        if (missing.length) {
          const rows = index.prepare("SELECT id,title,updated_at,preview,rollout_path,archived" + columns
            + " FROM threads WHERE archived=" + archivedFlag + " AND id IN (" + missing.map(() => "?").join(",") + ")").all(...missing);
          for (const row of rows) byId.set(row.id, row);
          if (byId.size > 1024) {
            const keep = new Set(keys);
            for (const id of byId.keys()) {
              if (!keep.has(id)) byId.delete(id);
              if (byId.size <= 1024) break;
            }
          }
        }
        const batch = await Promise.all(keys.map(key => byId.get(key)).filter(Boolean)
          .map(row => directoryRow(row, query, snapshot, sessionTitles)));
        sessions.push(...batch.filter(Boolean));
      }
      return sessions;
    },
    async describe(id, { fresh = false, directoryQuery } = {}) {
      const row = await get(id);
      const turn = fresh && !row.archived ? await sessionTurn(row, row.file, true, true) : undefined;
      const session = await project(row, undefined, row.file, { writable: row.archived ? false : undefined, turn }, true);
      if (directoryQuery && row.source === "exec" && !directoryQuery.includeExec && session.status !== "running") return;
      return session;
    },
    messageReferences: codexSessionReferences(get, titles, publicSession),
    async mediaSource(id, messageId, signal) {
      const row = await get(id, true);
      const session = { id:row.scope, nativeId:id, agent:"codex", workspace:row.cwd, archived:Boolean(row.archived) };
      if (session.archived || !row.file) return { session };
      const active = await mediaRecord.read(row.file, messageId, signal);
      const found = active.record ? active : await inheritedLookup(row, async reader => {
        const found = await mediaRecord.read(reader, messageId, signal);
        if (found.record) return { ...found, reader };
      }) ?? active;
      const { record, offset } = found;
      const reader = found.reader ?? data.rolloutReader(row.file);
      const isNoticeRecord = record?.type === "response_item" && codexResults.has(record.payload?.type) &&
        typeof record.payload?.call_id === "string" && acceptedNoticeReceipt(record.payload);
      const entry = record && codexRecord(record, offset, undefined, row.id, reader);
      let resolved = entry;
      if (entry?.resolve) {
        if (isNoticeRecord) {
          resolved = await entry.resolve((needle, accept) => findEarlierRecord(reader, offset, needle, accept));
        } else if (record?.payload?.role === "assistant") {
          resolved = await entry.resolve();
        }
      }
      return { session, message: resolved?.message };
    },
    async page(id, before, limit) {
      const row = await get(id);
      const historyOnly = before != null;
      // Read the native boundary first so a later message snapshot covers a reported completion.
      const turn = !historyOnly && row.file && !row.archived ? await sessionTurn(row, row.file) : undefined;
      const [result, sessionTitles] = await Promise.all([
        messagePage(row, before, limit), titles()
      ]);
      const { [pageWindowStartMs]: scannedStartMs, ...pageResult } = result;
      if (!historyOnly) {
        for (const item of pageResult.messages) {
          if (item?.kind !== "retained_partial" && item?.status !== "streaming") {
            rememberPersistedAt(id, item?.createdAt);
          }
        }
      }
      const session = await project(row, sessionTitles.get(id), row.file,
        { historyOnly, status: historyOnly ? "unknown" : pageResult.status, turn });
      if (!historyOnly && !row.archived && desktop?.controls(id)) {
        const snapshot = await desktop.previousReply(id);
        if (snapshot?.threadId === id && validNativeSnapshot(snapshot)) {
          const lowerBoundMs = pageResult.nextBefore != null
            ? pageLowerBoundMs(pageResult.messages, scannedStartMs)
            : -Infinity;
          if (lowerBoundMs !== Infinity) {
            const messages = new Set(pageResult.messages.map(item => item.id));
            let added = false;
            for (const item of snapshot.items) {
              if (messages.has(item.itemId)) continue;
              const itemAtMs = Date.parse(item.at);
              if (!Number.isFinite(itemAtMs) || itemAtMs < lowerBoundMs) continue;
              const text = await desktopReplyText(row, item, item.turnId);
              if (!text) continue;
              pageResult.messages.push({ ...message(item.itemId, "assistant", text, iso(item.at)),
                turnId: item.turnId, kind: "retained_partial" });
              messages.add(item.itemId);
              added = true;
            }
            if (added) pageResult.messages.sort((a, b) => a.createdAt.localeCompare(b.createdAt));
          }
        }
      }
      return { ...pageResult, session };
    },
    async searchMessages(
      id,
      query,
      {
        limit = 30,
        sanitize = true,
        maxSnippetLength = 220,
        stopAtFirstMatch = false,
        maxBytes = 128 * 1024 * 1024,
        timeBudgetMs = 8000,
        signal,
      } = {},
    ) {
      signal?.throwIfAborted();
      const row = await get(id);
      if (!row.file) return undefined;
      const reader = data.rolloutReader(row.file);
      let startedAt = performance.now();
      const decorate = decorateFor(id);
      const rawLineMayMatch = createRawLineMatcher(query);
      const matches = [];
      const seenIds = new Set();
      let totalMatched = 0;
      let stoppedEarly = false;
      let hitCap = false;
      let remainingBytes = maxBytes;

      function considerMessage(msg, scrub = sanitize) {
        if (!msg || typeof msg.id !== "string" || seenIds.has(msg.id)) return false;
        seenIds.add(msg.id);
        const hit = matchMessageForSearch(msg, query, { sanitize: scrub, maxSnippetLength });
        if (!hit) return false;
        totalMatched += 1;
        if (matches.length < limit) matches.push(hit);
        if (stopAtFirstMatch && matches.length >= limit) {
          stoppedEarly = true;
          return true;
        }
        return false;
      }

      if (!row.archived && desktop?.controls(id)) {
        const snapshot = await desktop.previousReply(id).catch(() => undefined);
        if (snapshot?.threadId === id && validNativeSnapshot(snapshot)) {
          const items = [...snapshot.items].sort((a, b) => (b.at ?? 0) - (a.at ?? 0));
          for (const item of items) {
            const text = await desktopReplyText(row, item, item.turnId).catch(() => item.text);
            if (!text) continue;
            const msg = {
              ...message(item.itemId, "assistant", text, iso(item.at)),
              turnId: item.turnId,
              kind: "retained_partial",
            };
            if (considerMessage(msg)) break;
          }
        }
      }

      const minOffset = await forkStartOffset(reader, row).catch(() => 0);
      let indexedRows;
      if (indexed && !minOffset && indexableCodexRollout(row)) {
        if (readIndex.mode === "shadow") {
          void ensureReadIndex(row, reader);
        } else if (!stoppedEarly && canSearchCodexIndex(query)) {
          const ingestStartedAt = performance.now();
          const watermark = await ensureReadIndex(row, reader);
          startedAt += performance.now() - ingestStartedAt;
          signal?.throwIfAborted();
          if (watermark) {
            try {
              const key = publicSession(id);
              const current = readIndex.getWatermark(key);
              if (current?.state === "ready" && current.source_stamp === watermark.source_stamp) {
                indexedRows = readIndex.searchSession(key, query, { limit: Number.MAX_SAFE_INTEGER });
              }
            } catch { /* The rollout remains readable when SQLite is unavailable. */ }
          }
        }
      }

      async function scanReader(reader, floor = 0) {
        if (stoppedEarly) return;
        const remainingMs = timeBudgetMs - (performance.now() - startedAt);
        if (remainingMs <= 0 || remainingBytes <= 0) {
          hitCap = true;
          return;
        }
        let hitFloor = false;
        const scan = await scanJsonlBackwards(
          reader,
          {
            maxBytes: remainingBytes,
            maxRecordBytes: Math.max(2 * 1024 * 1024, codexMediaRecordOptions.maxRecordBytes ?? 0),
            timeBudgetMs: remainingMs,
            signal,
          },
          async (lineBuf, offset) => {
            if (floor > 0 && offset < floor) {
              hitFloor = true;
              return true;
            }
            const lineStr = lineBuf.toString("utf8");
            if (!lineStr.includes('"message"') && !lineStr.includes('"item_completed"')) return false;
            const maybeDesktopAttachment = Boolean(files) && lineStr.includes('"user"') && lineStr.includes("AgentPocket");
            if (!maybeDesktopAttachment && !rawLineMayMatch(lineStr)) return false;
            let record;
            try { record = JSON.parse(lineStr); } catch { return false; }
            const entry = codexRecord(record, offset, decorate, row.id, reader);
            let msg = entry?.message;
            if (!msg && entry?.resolve) {
              const resolved = await entry.resolve(() => undefined).catch(() => undefined);
              msg = resolved?.message;
            }
            if (msg && considerMessage(msg)) return true;
            return false;
          },
        );
        remainingBytes = Math.max(0, remainingBytes - scan.bytesScanned);
        if (scan.stoppedEarly && !hitFloor) stoppedEarly = true;
        if (scan.truncated) hitCap = true;
      }

      if (indexedRows) {
        for (const candidate of indexedRows) {
          signal?.throwIfAborted();
          if (candidate.kind !== "tool_label" && considerMessage(indexedCodexMessage(candidate, sanitize), false)) break;
        }
      } else {
        await scanReader(reader, minOffset);
        if (!stoppedEarly && !hitCap && !minOffset) {
          for (const { reader } of await historyParents(row)) {
            signal?.throwIfAborted();
            await scanReader(reader);
            if (stoppedEarly || hitCap) break;
          }
        }
      }

      return {
        totalMatched,
        truncated: !stopAtFirstMatch && (hitCap || totalMatched > limit),
        matches,
      };
    },
    async validateCursor(id, after) {
      const row = await get(id);
      try { await validateLogCursor(data.rolloutReader(row.file), row.scope, after); }
      catch (error) { await inheritedCursor(row, after, error); }
    },
    async changes(id, after) {
      const row = await get(id);
      const activeReader = data.rolloutReader(row.file);
      const read = reader => logChanges(reader, row.scope, recordFor(row.id, reader), after, undefined, codexMediaRecordOptions);
      let result;
      let activeDelta = true;
      try { result = await read(activeReader); }
      catch (error) {
        activeDelta = false;
        const { parents, index } = await inheritedCursor(row, after, error);
        const { reader } = parents[index];
        result = await read(reader);
        if (result.next === await logCursor(reader, row.scope, true)) {
          result.next = await logCursor(parents[index - 1]?.reader ?? activeReader, row.scope);
        }
      }
      if (row.archived) return { ...result, writable: false, canInterruptTurn: false };
      const turnInfo = await sessionTurn(row, row.file);
      const { status, turn, endedTurn, endedOffset, steerConfigured, steerSupported, steerOwnerOffline,
        immediateIdle, idleQueueStart, canInterruptTurn } = turnInfo;
      // The boundary scan can observe task_complete beyond this bounded message batch.
      // Keep the published turn until the content cursor has covered that record.
      const awaitingBoundary = status === "idle" && endedOffset !== undefined &&
        (!activeDelta || Number(result.next.split(".").at(-1)) <= endedOffset);
      const turnEnded = !awaitingBoundary && status === "idle" && endedOffset !== undefined;
      for (const ev of result.events ?? []) {
        if (ev?.message && ev.message.kind !== "retained_partial" && ev.message.status !== "streaming") {
          rememberPersistedAt(id, ev.message.createdAt);
        }
      }
      const snapshot = status === "running" && turn ? await desktop?.liveTurnState(id, turn) : undefined;
      rememberCompaction(id, turn, snapshot?.compaction);
      const items = snapshot?.items;
      const liveMessages = [];
      if (items?.length) {
        let retainedIds;
        if (desktop?.controls(id)) {
          const snapshot = await desktop.previousReply(id).catch(() => undefined);
          if (snapshot?.threadId === id && validNativeSnapshot(snapshot)) {
            retainedIds = new Set(snapshot.items.map(entry => entry.itemId));
          }
        }
        let latestPersistedMs = latestPersistedAt.get(id);
        if (!Number.isFinite(latestPersistedMs) && row.file) {
          const tail = await readDirectoryTail(row.file, id, row).catch(() => undefined);
          if (tail?.lastMessageAt) {
            rememberPersistedAt(id, tail.lastMessageAt);
            latestPersistedMs = latestPersistedAt.get(id);
          }
        }
        for (const item of items) {
          const itemAtMs = Date.parse(item?.at);
          if (typeof item?.itemId !== "string" || !item.itemId || item.itemId.length > 160 ||
              typeof item.text !== "string" || !item.text || !Number.isFinite(itemAtMs)) continue;
          if (retainedIds?.has(item.itemId)) continue;
          if (Number.isFinite(latestPersistedMs) && itemAtMs < latestPersistedMs - 2000) continue;
          const text = await desktopReplyText(row, item, turn);
          if (text) liveMessages.push({ ...message(item.itemId, "assistant", text, iso(item.at), "streaming",
            codexMessageMeta({ role: "assistant", phase: item.phase })), turnId: turn });
        }
      }
      return { ...result, status: awaitingBoundary ? undefined : status ?? result.status,
        ...(awaitingBoundary && { awaitingTerminal: true }),
        ...(!awaitingBoundary && { currentTurnId: turn }),
        ...(turnEnded && { turnEnded, terminalTurnId: endedTurn }), liveMessages,
        ...(snapshot?.compaction && { compaction: snapshot.compaction }),
        writable: writable(id, turnInfo),
        steerConfigured, steerSupported, steerOwnerOffline, immediateIdle, idleQueueStart, canInterruptTurn };
    },
    async progress(id, session) {
      const row = await get(id);
      if (row.archived) return undefined;
      const idle = session?.status && session.status !== "running" && !session.currentTurnId;
      const parse = (record, offset) => codexProgressRecord(record, offset, id);
      const reader = data.rolloutReader(row.file);
      const scope = row.scope + ":progress";
      const trace = idle ? { compaction: await recentCompaction(reader, scope, parse).catch(() => undefined) }
        : (await progressSource(reader, scope, { parse }).catch(() => undefined))?.turn?.snapshot();
      const wrongTurn = session?.currentTurnId && trace?.nativeTurn && session.currentTurnId !== trace.nativeTurn;
      const ended = !trace || trace.ended || wrongTurn;
      if (trace?.userAt) desktop?.cancelPendingCompaction(id, trace.userAt);
      const rollout = wrongTurn ? undefined : trace?.compaction;
      const bridge = await desktop?.compaction(id, session?.currentTurnId, rollout);
      const prior = bridgeEvents.get(id);
      const current = session?.currentTurnId;
      if (prior && (!isCompactionWithinWindow(prior.compaction) || current && prior.turn !== current)) bridgeEvents.delete(id);
      if (prior?.compaction?.state === "active" && idle && prior.turn && !bridge && bridgeEvents.has(id)) {
        const last = await desktop?.liveTurnState(id, prior.turn);
        if (last?.compaction?.state !== "active") bridgeEvents.delete(id);
        if (last?.compaction) rememberCompaction(id, prior.turn, last.compaction);
      }
      if (bridge) rememberCompaction(id, current ?? prior?.turn, bridge);
      const recent = bridgeEvents.get(id)?.compaction;
      const event = mergeCompaction(bridge, rollout, recent);
      const activeEvidence = bridge?.state === "active" || !ended && !idle;
      const compaction = isCompactionWithinWindow(event) && (event.state !== "active" || activeEvidence)
        ? event : undefined;
      if (idle || ended) return compaction ? { compaction } : undefined;
      // A partial tail without a turn boundary cannot prove that an unmatched call is still open.
      if (!trace.active && !trace.nativeTurn) delete trace.waitTimers;
      const goal = progressMetadata.readGoal(id);
      const { at, ...details } = goal ?? {};
      return { ...trace, compaction, goal: details.title ? details : trace.goal,
        lastEventAt: [trace.lastEventAt, at].filter(Boolean).sort().at(-1),
        subagents: progressMetadata.subagents(id, trace),
        extensions: { ...trace.extensions, branch: await progressMetadata.branch(id) } };
    },
    async statusProgress(id, session) {
      if (session.status !== "running") return;
      const row = await get(id);
      return boundedStatusProgress(data.rolloutReader(row.file), row.scope + ":status-progress",
        (record, offset) => codexProgressRecord(record, offset, id), session).catch(() => undefined);
    },
    async activityDetail(id, activityId, options) {
      const row = await get(id);
      return readActivity(row, activityId, options);
    },
    async activitySource(id, activityId, signal, execution) {
      const row = await get(id, true);
      const session = { id:row.scope, nativeId:id, agent:"codex", workspace:row.cwd, archived:Boolean(row.archived) };
      const detail = row.file && await readActivity(row, activityId, { media:!session.archived, signal, execution });
      return { session, detail };
    },
    async activityDiff(id, activityId, options = {}) {
      const key = JSON.stringify([id, activityId, options.childId ?? "", options.includeDiff === true]);
      return coalesceDiff(key, options.signal, async (sharedSignal) => {
        const row = await get(id, true);
        if (!row.file) return undefined;
        const query = { ...options, signal: sharedSignal, threadId: row.id, workspace: row.cwd };
        const read = reader => codexActivityDiff(reader, activityId, query);
        return await read(data.rolloutReader(row.file)) ?? await inheritedLookup(row, read);
      });
    },
    async tools(id, anchor) {
      const row = await get(id);
      const options = { threadId: id, owner: activityOwner(codexThreadFamily(database(), row)) };
      const reader = data.rolloutReader(row.file);
      if (indexed && indexableCodexRollout(row)) {
        if (readIndex.mode === "shadow") {
          void ensureReadIndex(row, reader);
        } else if (await ensureReadIndex(row, reader)) {
          const key = publicSession(id);
          try {
            const range = readIndex.locateTurnRange(key, anchor);
            const locator = readIndex.locateMessage(key, anchor);
            if (range && locator) {
              const tools = await readTurnTools(reader, "codex", anchor, { ...options, range,
                verifyAnchor: (record, offset, info) => verifyCodexIndexAnchor(anchor, locator, record, offset, info) })
                .catch(() => undefined);
              if (tools && tools.availability !== "unavailable") return tools;
              if (readIndex.getWatermark(key)?.source_stamp === locator.source_stamp) readIndex.markStale(key);
            }
          } catch { /* Retry through the native rollout reader. */ }
        }
      }
      const read = reader => readTurnTools(reader, "codex", anchor, options);
      const tools = await read(reader);
      if (tools.availability !== "unavailable") return tools;
      return await inheritedLookup(row, async reader => {
        const result = await read(reader);
        if (result.availability !== "unavailable") return result;
      }) ?? tools;
    },
    async stop(id) { await get(id); return { ...cleared, effective: "queue_only", clearedQueueCount: 0 }; },
    async recallTurnInput(id, turnId) {
      if (typeof turnId !== "string" || !turnId) return undefined;
      const row = await get(id).catch(() => undefined);
      if (!row?.file) return undefined;
      const parse = recordFor(row.id);
      const scanFile = async (file) => {
        let activeTurn;
        const texts = [];
        const attachments = [];
        const attachmentIds = [];
        const seenAttachments = new Set();
        const lines = await codexTail(file, 512 * 1024).catch(() => []);
        for (let i = 0; i < lines.length; i++) {
          let parsed;
          try { parsed = JSON.parse(lines[i]); } catch { continue; }
          const payload = parsed?.payload;
          if (parsed?.type === "event_msg" && payload?.type === "task_started") {
            activeTurn = payload.turn_id;
            continue;
          }
          if (parsed?.type !== "response_item" || payload?.type !== "message" || payload?.role !== "user") continue;
          const messageTurn = payload.internal_chat_message_metadata_passthrough?.turn_id ?? activeTurn;
          if (messageTurn !== turnId) continue;
          const projected = parse(parsed, i)?.message;
          if (!projected) continue;
          if (typeof projected.text === "string" && projected.text.trim()) texts.push(projected.text);
          for (const item of projected.attachments ?? []) {
            if (item?.id && !seenAttachments.has(item.id)) {
              seenAttachments.add(item.id);
              attachmentIds.push(item.id);
              attachments.push(item);
            }
          }
        }
        if (!texts.length && !attachments.length) return undefined;
        return { text: texts.join("\n\n"), attachmentIds, attachments };
      };
      return await scanFile(row.file) ?? await inheritedLookup(row, scanFile);
    },
    async interrupt(id, { expectedTurnId } = {}) {
      const row = await get(id);
      const native = row.archived ? undefined : managed
        ? await interruptOwnedTurn(fallbackRpc, id, expectedTurnId) : await desktop?.interrupt(id, expectedTurnId);
      return native ?? { ...cleared, effective: "queue_only", clearedQueueCount: 0 };
    },
    close() { permissions.close(); progressMetadata.close(); desktop?.close(); fallbackRpc?.close(); fallbackRpc = undefined; if (!sourcePort) data.close(); },
  };
}
