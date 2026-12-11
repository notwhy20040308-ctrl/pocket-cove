import { open, stat } from "node:fs/promises";
import { deflateRawSync, inflateRawSync } from "node:zlib";
import { HttpError, sha } from "../../shared/common.mjs";

const newline = 10;
const block = 64 * 1024;
const window = 256 * 1024;
const maxLine = 1024 * 1024;
const maxLive = 256;
const maxHistory = 8 * 50;
const maxRegistrations = 64;
const marker = /<truncated \d+ bytes>/;
const stepPrefix = /^\s*\{\s*"step_index"\s*:\s*(\d+)\s*[,}]/;

export function needsFullContent(record) {
  return record?.status === "DONE" && Number.isSafeInteger(record.step_index) &&
    (record.type === "USER_INPUT" || record.type === "PLANNER_RESPONSE") &&
    (record.truncated_fields?.includes?.("content") || marker.test(record.content ?? ""));
}

function needsAnyFullContent(record) {
  return needsFullContent(record) || (
    record?.status === "DONE" && Number.isSafeInteger(record.step_index) &&
    (record.type === "SYSTEM_MESSAGE" || record.type === "CONTEXT_SUMMARY" || record.type === "CHECKPOINT") &&
    (record.truncated_fields?.includes?.("content") || marker.test(record.content ?? ""))
  );
}

export function needsFullToolCalls(record) {
  return record?.type === "PLANNER_RESPONSE" && Number.isSafeInteger(record.step_index) &&
    record.truncated_fields?.includes?.("tool_calls");
}

export function needsFullMedia(record) {
  return record?.status === "DONE" && Number.isSafeInteger(record.step_index) &&
    record.type === "USER_INPUT" && record.truncated_fields?.includes?.("media");
}

async function bytes(fd, position, length) {
  const buffer = Buffer.allocUnsafe(length);
  const { bytesRead } = await fd.read(buffer, 0, length, position);
  return buffer.subarray(0, bytesRead);
}

async function nextLine(fd, start, size) {
  for (let at = start; at < size;) {
    const part = await bytes(fd, at, Math.min(block, size - at));
    const lf = part.indexOf(newline);
    if (lf >= 0) return at + lf + 1;
    if (!part.length) break;
    at += part.length;
  }
}

function parsePart(part) {
  try { return JSON.parse(part.toString("utf8")); } catch { return undefined; }
}

async function* committedLines(fd, start, size) {
  let pieces = [], length = 0, oversized = false;
  for (let at = start; at < size;) {
    const part = await bytes(fd, at, Math.min(block, size - at));
    if (!part.length) break;
    at += part.length;
    let begin = 0;
    for (let lf = part.indexOf(newline); lf >= 0; lf = part.indexOf(newline, begin)) {
      if (!oversized && length + lf - begin <= maxLine) {
        const last = part.subarray(begin, lf);
        yield pieces.length ? Buffer.concat([...pieces, last]) : last;
      }
      begin = lf + 1;
      pieces = []; length = 0; oversized = false;
    }
    const tail = part.subarray(begin);
    length += tail.length;
    oversized ||= length > maxLine;
    if (!oversized && tail.length) pieces.push(tail);
  }
}
async function atStep(fd, size, original) {
  let low = 0, high = size;
  // Native transcripts write nondecreasing step indexes. Honour whole lines, even for large tool results.
  while (high - low > window) {
    const mid = low + Math.floor((high - low) / 2);
    const start = await nextLine(fd, mid - 1, high);
    if (start === undefined || start >= high) { high = mid; continue; }
    const head = await bytes(fd, start, Math.min(256, size - start));
    const index = stepPrefix.exec(head.toString("utf8"))?.[1];
    if (index === undefined) break;
    if (Number(index) < original.step_index) low = start;
    else high = start;
  }
  for await (const line of committedLines(fd, low, size)) {
    const index = stepPrefix.exec(line.toString("utf8", 0, 256))?.[1];
    if (index !== undefined && Number(index) > original.step_index) break;
    if (index !== undefined && Number(index) < original.step_index) continue;
    const row = parsePart(line);
    const patch = matchingPatch(row, original);
    if (patch) return patch;
  }
}

function matchingPatch(row, original) {
  if (row?.step_index === original.step_index && row.type === original.type && row.source === original.source &&
      row.status === original.status && row.created_at === original.created_at) {
    const patch = {};
    if (needsAnyFullContent(original) && typeof row.content === "string" && !row.truncated_fields?.includes?.("content")) patch.content = row.content;
    if (needsFullToolCalls(original) && Array.isArray(row.tool_calls) && !needsFullToolCalls(row)) patch.tool_calls = row.tool_calls;
    if ((needsFullMedia(original) || (needsAnyFullContent(original) && !Array.isArray(original.media))) &&
        Array.isArray(row.media) && !needsFullMedia(row)) patch.media = row.media;
    if (Object.keys(patch).length) return patch;
  }
}

async function transcriptTail(fd, size, previous) {
  let start = Math.max(0, size - window);
  if (previous && size - previous.start <= 2 * window) start = previous.start;
  let data = await bytes(fd, start, size - start);
  const extended = previous && start === previous.start &&
    data.subarray(0, previous.data.length).equals(previous.data);
  if (!extended && data.length > window) {
    start += data.length - window;
    data = data.subarray(data.length - window);
  }
  const offset = extended ? previous.end : start ? data.indexOf(newline) + 1 : 0;
  if (start && !offset) return;
  const rows = extended ? new Map(previous.rows) : new Map();
  let first = extended ? previous.first : undefined;
  let last = extended ? previous.last : undefined;
  let begin = offset;
  // A step spanning past EOF is reparsed once its newline arrives.
  for (let end = data.indexOf(newline, begin); end >= 0; end = data.indexOf(newline, begin)) {
    let line = data.subarray(begin, end);
    begin = end + 1;
    const index = stepPrefix.exec(line.toString("utf8", 0, 256))?.[1];
    if (index === undefined) return;
    const step = Number(index);
    if (step < last) return;
    first ??= step;
    last = step;
    // Keep incremental rows without pinning the entire verification buffer for each append.
    if (extended) line = Buffer.from(line);
    const group = rows.get(step);
    if (!group) rows.set(step, [{ line }]);
    else if (extended && group === previous.rows.get(step)) rows.set(step, [...group, { line }]);
    else group.push({ line });
  }
  return { start, data, end: begin, first, last, rows };
}

const transcriptIdentity = info => [info.dev, info.ino, info.birthtimeNs].join(":");
export const fullTranscriptStamp = info => [transcriptIdentity(info), info.ctimeNs, info.mtimeNs, info.size].join(":");

async function readSnapshot(file, signature, read) {
  const fd = await open(file, "r");
  try {
    if (fullTranscriptStamp(await fd.stat({ bigint: true })) !== signature) throw new Error("Transcript changed");
    const result = await read(fd);
    if (fullTranscriptStamp(await fd.stat({ bigint: true })) !== signature) throw new Error("Transcript changed");
    return result;
  } finally { await fd.close(); }
}

export function fullTranscriptReader(resolveFile) {
  const sessions = new Map();
  return async (id, original) => {
    try {
      const file = await resolveFile(id);
      const info = await stat(file, { bigint:true });
      const signature = fullTranscriptStamp(info);
      const identity = transcriptIdentity(info), size = Number(info.size);
      const last = sessions.get(id);
      const session = last?.file === file && last.signature === signature
        ? last : { file, signature, identity, size, values: new Map() };
      const { values } = session;
      sessions.delete(id);
      sessions.set(id, session);
      if (sessions.size > 12) sessions.delete(sessions.keys().next().value);
      const key = JSON.stringify([original.step_index, original.type, original.source, original.status, original.created_at,
        needsAnyFullContent(original), needsFullToolCalls(original), needsFullMedia(original)]);
      if (values.has(key)) return values.get(key);
      const tail = await (session.tail ??= (async () => {
        const previous = last?.file === file && last.identity === identity && last.size < size
          ? await last.tail?.catch(() => undefined) : undefined;
        return readSnapshot(file, signature, fd => transcriptTail(fd, size, previous));
      })().catch(error => {
        session.tail = undefined;
        throw error;
      }));
      let patch;
      // A strictly earlier step at the tail boundary leaves duplicates of the target inside the tail.
      if (tail && tail.first < original.step_index) {
        for (const entry of tail.rows.get(original.step_index) ?? []) {
          patch = matchingPatch(entry.row ??= parsePart(entry.line), original);
          if (patch) break;
        }
      }
      if (!patch) patch = await readSnapshot(file, signature, fd => atStep(fd, size, original));
      if (!patch || Buffer.byteLength(JSON.stringify(patch)) <= 65536) {
        values.set(key, patch);
        if (values.size > 128) values.delete(values.keys().next().value);
      }
      return patch;
    } catch { /* The compact transcript remains readable on this iteration. */ }
  };
}

export async function compactRecordAt(file, offset, before) {
  const fd = await open(file, "r");
  try {
    if (offset >= before || offset > 0 && (await bytes(fd, offset - 1, 1))[0] !== newline) return;
    const end = await nextLine(fd, offset, Math.min(before, offset + maxLine));
    if (end !== undefined) return parsePart(await bytes(fd, offset, end - offset));
  } finally { await fd.close(); }
}

const invalidCursor = () => new HttpError(400, "INVALID_CURSOR", "此游标不匹配当前会话，请重新读取");
export const eventOffset = value => Number(value.split(".")[1]);

function parseOffsets(value, end, limit) {
  if (!value) return [];
  const maxBytes = limit * 8;
  const payload = value.slice(1);
  if (!/^[rz][A-Za-z0-9_-]+$/.test(value) || !Number.isSafeInteger(end) || payload.length > Math.ceil(maxBytes * 4 / 3)) throw invalidCursor();
  const packed = Buffer.from(payload, "base64url");
  if (packed.toString("base64url") !== payload) throw invalidCursor();
  let bytes;
  try { bytes = value[0] === "z" ? inflateRawSync(packed, { maxOutputLength: maxBytes }) : packed; }
  catch { throw invalidCursor(); }
  const offsets = [];
  let current = 0, delta = 0, place = 1;
  for (const byte of bytes) {
    delta += (byte & 127) * place;
    if (!Number.isSafeInteger(delta)) throw invalidCursor();
    if (byte & 128) {
      place *= 128;
      if (!Number.isSafeInteger(place)) throw invalidCursor();
      continue;
    }
    current += delta;
    if (!Number.isSafeInteger(current) || current >= end || offsets.length >= limit || offsets.length && !delta) throw invalidCursor();
    offsets.push(current);
    delta = 0; place = 1;
  }
  if (place !== 1) throw invalidCursor();
  return offsets;
}
export function transcriptCursor(value) {
  const [base, live, history, registered, extra] = (value ?? "").split("~");
  if (extra !== undefined) throw invalidCursor();
  const end = eventOffset(base);
  const offsets = parseOffsets(live, end, maxLive);
  const registrations = registered ? registered.split(",") : [];
  if (registrations.length > maxRegistrations || registrations.some(id => !/^[a-f0-9]{16}$/.test(id))) throw invalidCursor();
  const seen = new Set(offsets);
  return { base, offsets, history: parseOffsets(history, end, maxHistory).filter(offset => !seen.has(offset)), registrations };
}

export const repairFingerprint = token => sha(token).slice(0, 16);

function encodeOffsets(values, limit) {
  // Unsigned deltas encoded as varints keep eight page tokens small in the mobile request target.
  const bytes = [];
  let last = 0;
  for (const offset of [...new Set(values)].sort((a, b) => a - b).slice(-limit)) {
    let delta = offset - last;
    while (delta >= 128) {
      bytes.push(delta % 128 + 128);
      delta = Math.floor(delta / 128);
    }
    bytes.push(delta);
    last = offset;
  }
  if (!bytes.length) return "";
  const raw = Buffer.from(bytes);
  const compressed = raw.length >= 48 ? deflateRawSync(raw) : raw;
  return compressed.length < raw.length ? "z" + compressed.toString("base64url") : "r" + raw.toString("base64url");
}
export function withPendingSteps(base, offsets, history = [], registrations = []) {
  const groups = [encodeOffsets(offsets, maxLive), encodeOffsets(history, maxHistory),
    [...new Set(registrations)].slice(-maxRegistrations).join(",")];
  while (!groups.at(-1) && groups.length) groups.pop();
  return [base, ...groups].join("~");
}

export function checkHistoryCapacity(offsets) {
  if (new Set(offsets).size > maxHistory) {
    throw new HttpError(422, "HISTORY_REPAIR_LIMIT", "一次最多接续八页待补历史正文");
  }
}
