import { openLog } from "./log-feed.mjs";

const BLOCK_BYTES = 128 * 1024;
const DEFAULT_MAX_LINE = 2 * 1024 * 1024;
const DEFAULT_MAX_BYTES = 128 * 1024 * 1024;
const DEFAULT_TIME_BUDGET_MS = 8000;
const LF = 10;

async function readRange(fd, at, length) {
  const part = Buffer.allocUnsafe(length);
  const { bytesRead } = await fd.read(part, 0, part.length, at);
  return part.subarray(0, bytesRead);
}

/**
 * Fast lossless raw-JSONL line pre-filter.
 * Avoids `JSON.parse` on lines that cannot possibly match `query`, while never
 * dropping matches across JSON `\uXXXX` escapes, collapsed whitespace/newlines,
 * or quotes/backslashes.
 */
export function createRawLineMatcher(query) {
  const lower = String(query ?? "").toLowerCase();
  if (!lower) return () => true;
  const hasNonAscii = /[^\x00-\x7f]/.test(lower);
  const hasJsonSpecial = /["\\]/.test(lower);
  const tokens = lower.split(/\s+/).filter(Boolean);
  if (!tokens.length) return () => true;
  return function rawLineMayMatch(lineStr) {
    if (hasJsonSpecial) return true;
    if (hasNonAscii && lineStr.includes("\\u")) return true;
    const lowerLine = lineStr.toLowerCase();
    for (let i = 0; i < tokens.length; i += 1) {
      if (!lowerLine.includes(tokens[i])) return false;
    }
    return true;
  };
}

/**
 * Stream a JSONL log file backwards (newest -> oldest) in a single file open.
 * Calls `onLine(lineBuffer, offset)` for each committed line.
 * Return `true` from `onLine` to stop early without marking the scan truncated.
 */
export async function scanJsonlBackwards(
  file,
  {
    maxBytes = DEFAULT_MAX_BYTES,
    maxRecordBytes = DEFAULT_MAX_LINE,
    timeBudgetMs = DEFAULT_TIME_BUDGET_MS,
    signal,
  } = {},
  onLine,
) {
  signal?.throwIfAborted();
  const startedAt = performance.now();
  const fd = await openLog(file);
  try {
    const info = await fd.stat({ bigint: true });
    const size = Number(info.size);
    if (size <= 0) {
      return { truncated: false, stoppedEarly: false, bytesScanned: 0 };
    }
    let pos = size;
    let complete = (await readRange(fd, size - 1, 1))[0] === LF;
    let parts = [];
    let length = 0;
    let discard = false;
    let bytesScanned = 0;
    let stoppedEarly = false;
    let truncated = false;

    while (pos > 0) {
      signal?.throwIfAborted();
      if (bytesScanned >= maxBytes || (bytesScanned > 0 && performance.now() - startedAt >= timeBudgetMs)) {
        truncated = true;
        break;
      }
      const step = Math.min(BLOCK_BYTES, pos, Math.max(1, maxBytes - bytesScanned));
      const left = pos - step;
      const data = await readRange(fd, left, step);
      if (!data.length) break;
      bytesScanned += data.length;

      let cut = data.length;
      for (let i = data.lastIndexOf(LF); i >= 0; i = i > 0 ? data.lastIndexOf(LF, i - 1) : -1) {
        const offset = left + i + 1;
        if (!discard && complete) {
          const lineLen = (cut - (i + 1)) + length;
          if (lineLen >= 2 && lineLen <= maxRecordBytes) {
            const lineBuf = parts.length
              ? Buffer.concat([data.subarray(i + 1, cut), ...parts.toReversed()], lineLen)
              : data.subarray(i + 1, cut);
            const done = await onLine(lineBuf, offset);
            if (done === true) {
              stoppedEarly = true;
              break;
            }
          }
        }
        complete = true;
        cut = i;
        parts = [];
        length = 0;
        discard = false;
      }
      if (stoppedEarly) break;

      const remaining = data.subarray(0, cut);
      length += remaining.length;
      discard ||= length > maxRecordBytes;
      if (!discard && remaining.length) parts.push(remaining);
      pos = left;
    }

    if (!stoppedEarly && !truncated && pos === 0 && complete && !discard && length >= 2 && length <= maxRecordBytes) {
      const lineBuf = parts.length === 1 ? parts[0] : Buffer.concat(parts.toReversed(), length);
      const done = await onLine(lineBuf, 0);
      if (done === true) stoppedEarly = true;
    }

    return { truncated, stoppedEarly, bytesScanned };
  } finally {
    await fd.close();
  }
}
