import { reviewTime } from "../../contracts/review-file.mjs";
import { openLog } from "../history/log-feed.mjs";
import { childDetailLimit, codexExec, nativeToolChildDiff, nativeToolChildren } from "../history/tool-children.mjs";

const calls = new Set(["function_call", "custom_tool_call"]);
const results = new Set(["function_call_output", "custom_tool_call_output"]);
const nativeMarkers = ["item_completed", "task_started", "task_complete", "turn_aborted", ...calls, ...results]
  .map(type => Buffer.from(JSON.stringify(type)));
const turnOf = item => item?.internal_chat_message_metadata_passthrough?.turn_id;
const evidenceBudget = 8 << 20;
const maxOffsetEntries = 512;

// Bounded LRU offset index: key -> verified byte offsets for repeat detail/diff/304 lookups.
const offsetIndex = new Map();

function putOffsetEntry(key, entry) {
  offsetIndex.delete(key);
  offsetIndex.set(key, entry);
  if (offsetIndex.size > maxOffsetEntries) {
    offsetIndex.delete(offsetIndex.keys().next().value);
  }
}

function getOffsetEntry(key) {
  const entry = offsetIndex.get(key);
  if (!entry) return undefined;
  offsetIndex.delete(key);
  offsetIndex.set(key, entry);
  return entry;
}

function fileIdentityOf(info) {
  if (!info || info.dev === undefined || info.ino === undefined) return undefined;
  return `${info.dev}:${info.ino}:${info.birthtimeNs ?? info.birthtimeMs ?? 0}`;
}

// Codex can record native shell and patch receipts without a parent call_id.
// Attribute a bracketed interval only when the turn proves it had one active
// tool. Any overlapping call leaves those receipts unassigned.
function toolInterval(id, result, end, resultAt, threadId, diffChildId, workspace) {
  const turn = turnOf(result);
  const nested = new Map(), settled = new Set();
  let callAt;
  let invalid = typeof turn !== "string" || !turn;
  return {
    get invalid() { return invalid; },
    skip() { invalid = true; },
    limit(offset) { if (end - offset > evidenceBudget) invalid = true; },
    visit(row) {
      const item = row.payload;
      if (row.type === "event_msg") {
        if (item?.type === "task_started") {
          if (callAt !== undefined && item.turn_id === turn) {
            const validReceipts = [...nested.values()].reverse()
              .filter(receipt => Number.isSafeInteger(receipt.start) && Number.isSafeInteger(receipt.end) &&
                receipt.start >= callAt && receipt.end >= receipt.start && receipt.end <= resultAt);
            const all = validReceipts.flatMap(receipt => receipt.rows);
            const children = all.slice(0, childDetailLimit);
            let diff;
            if (diffChildId && children.some(child => child.id === diffChildId)) {
              diff = validReceipts.find(receipt => receipt.diff?.childId === diffChildId)?.diff;
            }
            return { children, childrenTruncated: all.length > childDetailLimit || undefined, ...(diff ? { diff } : {}) };
          }
          invalid = true;
        } else if (["task_complete", "turn_aborted"].includes(item?.type)) invalid = true;
        else if (callAt === undefined && item?.type === "item_completed" && item.turn_id === turn &&
            (!threadId || item.thread_id === threadId)) {
          const receipt = item.item;
          if (!nested.has(receipt?.id)) {
            const rows = nativeToolChildren(receipt);
            if (rows.length) {
              const diff = diffChildId ? nativeToolChildDiff(receipt, diffChildId, workspace) : undefined;
              if (diff && Number.isSafeInteger(item.completed_at_ms)) Object.defineProperty(diff, reviewTime, { value: item.completed_at_ms });
              nested.set(receipt.id, { rows, diff, start: item.started_at_ms, end: item.completed_at_ms });
              // Retain the earliest receipts in rollout order.
              if (nested.size > childDetailLimit + 1) nested.delete(nested.keys().next().value);
            }
          }
        }
        return;
      }
      if (row.type !== "response_item" || typeof item?.call_id !== "string") return;
      if (calls.has(item.type)) {
        if (callAt === undefined && item.call_id === id && codexExec(item) && turnOf(item) === turn && nested.size) {
          callAt = Date.parse(row.timestamp);
        }
        else if (callAt === undefined || !settled.delete(item.call_id)) invalid = true;
      } else if (results.has(item.type)) {
        if (callAt !== undefined && item.call_id !== id) settled.add(item.call_id);
        else invalid = true;
      }
    },
  };
}

// Rollout image results regularly exceed the normal 1 MiB event limit. Only the
// expanded call needs these bytes. Walk line boundaries without accumulating pixels.
export async function readActivityRecords(file, id, signal, { media = false, threadId, diffChildId, workspace } = {}) {
  const fd = await openLog(file);
  const needle = Buffer.from(JSON.stringify(id));
  const blockSize = 256 << 10;
  const recordLimit = (media ? 16 : 2) << 20;

  async function read(at, length) {
    const bytes = Buffer.allocUnsafe(length);
    const count = await fd.read(bytes, 0, length, at);
    if (count.bytesRead !== length) throw new Error("Rollout changed");
    return bytes;
  }

  async function readVerifiedLine(start, end, size) {
    const length = end - start;
    if (start < 0 || length <= 0 || end > size || length > recordLimit) return undefined;
    const readFrom = start > 0 ? start - 1 : 0;
    const readTo = end < size ? end + 1 : size;
    const buf = await read(readFrom, readTo - readFrom);
    if (start > 0 && buf[0] !== 10) return undefined;
    if (end < size && buf[buf.length - 1] !== 10) return undefined;
    const sliceStart = start > 0 ? 1 : 0;
    const lineBytes = buf.subarray(sliceStart, sliceStart + length);
    try {
      return JSON.parse(lineBytes.toString("utf8"));
    } catch {
      return undefined;
    }
  }

  async function scanRange(scanFloor, scanTop, size, trackOffsets) {
    let call, result, interval, evidence, sawResult = false, outputTruncated;
    let callStart, callEnd, resultStart, resultEnd, intervalStart;

    async function match(start, end, block, base) {
      const length = end - start;
      if (!length) return;
      interval?.limit(start);
      const head = block.subarray(start - base, Math.min(end - base, start - base + 8192));
      // Native envelopes carry the item type and call_id before large output bodies.
      const prefix = head.length < Math.min(length, 8192) ? await read(start, Math.min(length, 8192)) : head;
      const targeted = prefix.includes(needle);
      if (!targeted && (!interval || interval.invalid || !nativeMarkers.some(marker => prefix.includes(marker)))) return;
      if (length > recordLimit) {
        if (targeted) {
          sawResult = true;
          outputTruncated ||= [...results].some(type => prefix.includes(Buffer.from(JSON.stringify(type))));
        }
        interval?.skip();
        return;
      }
      const bytes = length <= prefix.length ? prefix : end <= base + block.length
        ? block.subarray(start - base, end - base) : await read(start, length);
      let row;
      try { row = JSON.parse(bytes.toString("utf8")); } catch { interval?.skip(); return; }
      const item = row.payload;
      if (interval && !interval.invalid) {
        evidence = interval.visit(row);
        if (evidence && intervalStart === undefined) intervalStart = start;
      }
      if (row.type !== "response_item" || item?.call_id !== id) return;
      if (!call && calls.has(item.type)) {
        call = item;
        callStart = start;
        callEnd = end;
      }
      if (!call && !sawResult && results.has(item.type)) {
        sawResult = true;
        result = item;
        resultStart = start;
        resultEnd = end;
        if (item.type === "custom_tool_call_output") {
          interval = toolInterval(id, item, start, Date.parse(row.timestamp), threadId, diffChildId, workspace);
        }
      }
    }

    const done = () => call && (evidence || !interval || interval.invalid);
    const build = () => ({
      found: { call, result, outputTruncated, ...evidence },
      meta: trackOffsets && call
        ? {
            callStart,
            callEnd,
            resultStart,
            resultEnd,
            hasInterval: result?.type === "custom_tool_call_output",
            intervalValid: Boolean(evidence),
            windowStart: intervalStart !== undefined ? Math.min(intervalStart, callStart) : callStart,
            windowEnd: resultEnd !== undefined ? Math.max(callEnd, resultEnd) : callEnd,
            turn: turnOf(result ?? call),
          }
        : undefined,
    });

    let right = scanTop;
    let end = scanTop < size ? scanTop : undefined;
    while (right > scanFloor) {
      signal?.throwIfAborted();
      const left = Math.max(scanFloor, right - blockSize);
      const block = await read(left, right - left);
      for (let i = block.lastIndexOf(10); i >= 0; i = i ? block.lastIndexOf(10, i - 1) : -1) {
        if (end !== undefined) {
          await match(left + i + 1, end, block, left);
          if (done()) return build();
        }
        end = left + i;
      }
      if (left === scanFloor && end !== undefined) {
        await match(scanFloor, end, block, scanFloor);
        if (done()) return build();
      }
      right = left;
    }
    return build();
  }

  async function deltaContainsNeedle(from, to) {
    const delta = to - from;
    if (delta <= 0) return false;
    if (delta > (4 << 20)) return true;
    const overlap = needle.length;
    let at = Math.max(0, from - overlap);
    while (at < to) {
      signal?.throwIfAborted();
      const len = Math.min(blockSize, to - at);
      const chunk = await read(at, len);
      if (chunk.includes(needle)) return true;
      if (at + len >= to) break;
      at += len - overlap;
    }
    return false;
  }

  try {
    const info = await fd.stat({ bigint: true });
    const size = Number(info.size);
    const floor = Math.max(0, size - ((media ? 160 : 24) << 20));
    const identity = fileIdentityOf(info);
    const indexKey = identity ? JSON.stringify(["codex", threadId ?? "", identity, id]) : undefined;

    if (indexKey) {
      const cached = getOffsetEntry(indexKey);
      if (
        cached &&
        cached.identity === identity &&
        size >= cached.seenSize &&
        size >= cached.windowEnd &&
        cached.windowStart >= floor &&
        (cached.resultStart !== undefined || size === cached.seenSize)
      ) {
        signal?.throwIfAborted();
        let verified;
        try {
          const superseded = size > cached.seenSize && await deltaContainsNeedle(cached.seenSize, size);
          if (!superseded) {
            if (!cached.hasInterval) {
              const callRow = await readVerifiedLine(cached.callStart, cached.callEnd, size);
              const callItem = callRow?.payload;
              if (
                callRow?.type === "response_item" &&
                calls.has(callItem?.type) &&
                callItem.call_id === id &&
                (cached.turn === undefined || turnOf(callItem) === cached.turn)
              ) {
                if (cached.resultStart === undefined) {
                  verified = { call: callItem, result: undefined };
                } else {
                  const resRow = await readVerifiedLine(cached.resultStart, cached.resultEnd, size);
                  const resItem = resRow?.payload;
                  if (
                    resRow?.type === "response_item" &&
                    results.has(resItem?.type) &&
                    resItem.type !== "custom_tool_call_output" &&
                    resItem.call_id === id &&
                    (cached.turn === undefined || turnOf(resItem) === cached.turn)
                  ) {
                    verified = { call: callItem, result: resItem };
                  }
                }
              }
            } else if (cached.windowEnd - cached.windowStart <= evidenceBudget + blockSize) {
              // Verify window boundaries before scanning just the narrow interval slice.
              const leftOk = cached.windowStart === 0 || (await read(cached.windowStart - 1, 1))[0] === 10;
              const rightOk = cached.windowEnd === size || (await read(cached.windowEnd, 1))[0] === 10;
              if (leftOk && rightOk) {
                const sliceTop = cached.windowEnd < size ? cached.windowEnd + 1 : size;
                const narrowed = await scanRange(cached.windowStart, sliceTop, size, false);
                if (
                  narrowed.found.call?.call_id === id &&
                  narrowed.found.result?.call_id === id &&
                  (cached.turn === undefined || turnOf(narrowed.found.result) === cached.turn) &&
                  (!cached.intervalValid || narrowed.found.children !== undefined || narrowed.found.diff !== undefined)
                ) {
                  verified = narrowed.found;
                }
              }
            }
          }
        } catch {
          verified = undefined;
        }
        if (verified) {
          cached.seenSize = size;
          return verified;
        }
        offsetIndex.delete(indexKey);
      }
    }

    const scanned = await scanRange(floor, size, size, Boolean(indexKey));
    if (indexKey && scanned.meta) {
      putOffsetEntry(indexKey, {
        identity,
        seenSize: size,
        ...scanned.meta,
      });
    }
    return scanned.found;
  } finally {
    await fd.close();
  }
}
