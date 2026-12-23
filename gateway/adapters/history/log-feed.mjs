import { open, stat } from "node:fs/promises";
import { HttpError, cursor, position } from "../../shared/common.mjs";
import { cleanTitle } from "./session-titles.mjs";

const block = 64 * 1024;
const maxLine = 1024 * 1024;
const scanBudget = 8 * 1024 * 1024;
const sparsePageBudget = 3 * scanBudget;
const maxSparseReadBudget = 6 * scanBudget;
const minSparsePageMessages = 10;
const lf = 10;
export const openLog = file => file?.open ? file.open() : open(file, "r");
export const statLog = (file, options) => file?.stat ? file.stat(options) : stat(file, options);

async function read(fd, at, length) {
  const part = Buffer.allocUnsafe(length);
  const { bytesRead } = await fd.read(part, 0, part.length, at);
  return part.subarray(0, bytesRead);
}

function parseLine(line, parse, start, observe, maxRecordBytes = maxLine, acceptLarge, mayAcceptLarge, onRejectedLarge) {
  if (line.length < 2 || line.length > maxRecordBytes) return;
  if (line.length > maxLine && mayAcceptLarge && !mayAcceptLarge(line)) {
    onRejectedLarge?.(line.length);
    return;
  }
  let value;
  try { value = JSON.parse(line.toString("utf8")); }
  catch {
    if (line.length > maxLine) onRejectedLarge?.(line.length);
    return;
  }
  if (line.length > maxLine && !acceptLarge?.(value)) {
    onRejectedLarge?.(line.length);
    return;
  }
  observe?.(value, start, line.length);
  return parse(value, start);
}

// Resolve records that carry a receipt but refer to a previous row in this same log.
async function findEarlier(fd, offset, needle, accept) {
  const left = Math.max(0, offset - 256 * 1024);
  const data = await read(fd, left, offset - left);
  let end = data.length;
  while (end > 0) {
    if (data[end - 1] === lf) end--;
    const split = end > 0 ? data.lastIndexOf(lf, end - 1) : -1;
    if (split < 0 && left > 0) break;
    const line = data.subarray(split + 1, end);
    if (line.includes(needle)) {
      const result = parseLine(line, (record) => accept(record) ? record : undefined, left + split + 1);
      if (result) return result;
    }
    end = split + 1;
  }
}

export async function findEarlierRecord(file, offset, needle, accept) {
  const fd = await openLog(file);
  try {
    return await findEarlier(fd, offset, needle, accept);
  } finally {
    await fd.close();
  }
}

export async function firstPrompt(file, parse, minOffset = 0) {
  const fd = await openLog(file);
  try {
    const floor = Number.isSafeInteger(minOffset) && minOffset > 0 ? minOffset : 0;
    const data = await read(fd, floor, 128 * 1024);
    let start = 0;
    for (;;) {
      const end = data.indexOf(lf, start);
      if (end < 0) return "";
      const message = parseLine(data.subarray(start, end), parse, floor + start)?.message;
      if (message?.role === "user") {
        const title = cleanTitle(message.text, 32);
        if (title) return title;
      }
      start = end + 1;
    }
  } finally { await fd.close(); }
}

function fileScope(scope, info) {
  return scope + ":" + info.dev + ":" + info.ino + ":" + info.birthtimeNs;
}

function filePosition(scope, versioned, before) {
  try { return position(versioned, before); }
  catch (error) {
    if (error.code !== "INVALID_CURSOR") throw error;
    return position(scope, before);
  }
}

export async function logCursor(file, scope, atEnd = false) {
  const info = await statLog(file, { bigint: true });
  return cursor(fileScope(scope, info), atEnd ? Number(info.size) : 0);
}

export async function logPage(file, scope, parser, before, limit, budget = scanBudget, { captureOffsets = false, mediaPage, maxRecordBytes = maxLine, acceptLarge, mayAcceptLarge, minOffset = 0 } = {}) {
  const fd = await openLog(file);
  try {
    const info = await fd.stat({ bigint: true });
    const versioned = fileScope(scope, info);
    const size = Number(info.size);
    const floor = Number.isSafeInteger(minOffset) && minOffset > 0 ? Math.min(size, minOffset) : 0;
    const start = Math.min(size, filePosition(scope, versioned, before) ?? size);
    if (start <= floor) {
      return { messages: [], status: undefined, latestEventId: cursor(versioned, start), nextBefore: null };
    }
    const media = mediaPage?.(info, start);
    const out = [];
    const linked = new Map();
    function keepLinks(entry, offset) {
      for (const activity of entry?.activities ?? []) {
        if (activity.subagentLink && linked.size < 40 && !linked.has(activity.id)) linked.set(activity.id, { offset, activity });
      }
    }
    let status;
    let pos = start, parts = [], length = 0, end = start, discard = false;
    // An EOF without newline may still be receiving a record.
    let complete = start === 0 || (await read(fd, start - 1, 1))[0] === lf;
    let head = complete ? start : undefined;
    const isDefaultBudget = budget === scanBudget;
    const sparseBudget = isDefaultBudget ? sparsePageBudget : budget;
    const hardBudget = isDefaultBudget ? maxSparseReadBudget : budget;
    const sparseTarget = isDefaultBudget ? Math.min(limit, minSparsePageMessages) : 0;
    let pageBudget = budget;
    let skippedLargeBytes = 0;
    const effectiveScanned = (bytes = start - pos) => Math.max(0, bytes - skippedLargeBytes);
    const onRejectedLarge = rejectedLen => { skippedLargeBytes += rejectedLen + 1; };
    while (pos > floor && out.length < limit + 1 &&
        start - pos < hardBudget &&
        (effectiveScanned() < pageBudget || (out.length < sparseTarget && effectiveScanned() < sparseBudget))) {
      const left = Math.max(floor, pos - block);
      const data = await read(fd, left, pos - left);
      let cut = data.length;
      for (let i = data.lastIndexOf(lf); i >= 0; i = i > 0 ? data.lastIndexOf(lf, i - 1) : -1) {
        const offset = left + i + 1;
        head ??= offset;
        if (discard) {
          skippedLargeBytes += (cut - (i + 1)) + 1;
        } else if (complete) {
          const lineBuf = parts.length ? Buffer.concat([data.subarray(i + 1, cut), ...parts.toReversed()]) : data.subarray(i + 1, cut);
          let entry = parseLine(lineBuf, parser, offset, media?.observe, maxRecordBytes, acceptLarge, mayAcceptLarge, onRejectedLarge);
          if (entry?.resolve) entry = await entry.resolve((needle, accept) => findEarlier(fd, offset, needle, accept));
          keepLinks(entry, offset);
          if (entry?.status && status === undefined) status = entry.status;
          if (entry?.message) {
            const scannedToMessage = effectiveScanned(start - offset);
            if (out.length === 0 && scannedToMessage >= budget) {
              pageBudget = Math.min(sparseBudget, scannedToMessage + budget);
            }
            out.push({ message: entry.message, start: offset, end, provisional: entry.provisional });
          }
        }
        if (out.length >= limit + 1) break;
        complete = true;
        cut = i;
        end = left + i + 1;
        parts = [];
        length = 0;
        discard = false;
      }
      const remaining = data.subarray(0, cut);
      length += remaining.length;
      const wasDiscarded = discard;
      discard ||= length > maxRecordBytes;
      if (discard) {
        skippedLargeBytes += wasDiscarded ? remaining.length : length;
      } else if (remaining.length) {
        parts.push(remaining);
      }
      pos = left;
    }
    if (pos === floor && out.length <= limit && complete && !discard) {
      const lineBuf = parts.length === 1 ? parts[0] : Buffer.concat(parts.toReversed());
      let entry = parseLine(lineBuf, parser, floor, media?.observe, maxRecordBytes, acceptLarge, mayAcceptLarge);
      if (entry?.resolve) entry = await entry.resolve((needle, accept) => findEarlier(fd, floor, needle, accept));
      keepLinks(entry, floor);
      if (entry?.status && status === undefined) status = entry.status;
      if (entry?.message) out.push({ message: entry.message, start: floor, end, provisional: entry.provisional });
    }
    const latest = before == null ? head ?? floor : out[0]?.end ?? Math.min(start, end);
    const page = out.slice(0, limit);
    const more = out.length > limit || pos > floor;
    const boundary = !discard && end < start ? end : pos;
    const next = out.length > limit ? page.at(-1).start : boundary;
    if (media) await statLog(file, { bigint:true }).then(media.commit, () => {});
    const activities = [...linked.values()].filter(row => !more || row.offset >= next).reverse().map(row => row.activity);
    return { messages: page.toReversed().map((row) => row.message), ...(activities.length && { activities }),
      ...(captureOffsets ? { messageOffsets: page.map(row => row.start),
        provisionalMessageIds: page.filter(row => row.provisional).map(row => row.message.id) } : {}), status,
      latestEventId: cursor(versioned, latest),
      nextBefore: more && next < start && next > floor ? cursor(versioned, next) : null };
  } finally {
    await fd.close();
  }
}

export async function logChanges(file, scope, parser, after, limit = 100, { maxRecordBytes = maxLine, acceptLarge, mayAcceptLarge } = {}) {
  const fd = await openLog(file);
  try {
    const info = await fd.stat({ bigint: true });
    const versioned = fileScope(scope, info);
    const size = Number(info.size);
    const requested = filePosition(scope, versioned, after) ?? size;
    if (requested > size) throw new HttpError(410, "CURSOR_EXPIRED", "会话记录已更新，请重新读取");
    let at = requested;
    const startAt = at;
    let committed = at, start = at, parts = [], length = 0;
    let discard = at > 0 && (await read(fd, at - 1, 1))[0] !== lf;
    const events = [];
    let status;
    while (at < size && events.length < limit) {
      const data = await read(fd, at, Math.min(size - at, block));
      if (!data.length) break;
      let from = 0;
      for (let i = 0; i < data.length; i++) {
        if (data[i] !== lf) continue;
        if (!discard && length + i - from <= maxRecordBytes) {
          const lineBuf = parts.length ? Buffer.concat([...parts, data.subarray(from, i)]) : data.subarray(from, i);
          let entry = parseLine(lineBuf, parser, start, undefined, maxRecordBytes, acceptLarge, mayAcceptLarge);
          if (entry?.resolve) entry = await entry.resolve((needle, accept) => findEarlier(fd, start, needle, accept));
          if (entry?.message || entry?.activities?.length) {
            events.push({ id: cursor(versioned, at + i + 1),
              ...(entry.message ? { message: entry.message } : {}),
              ...(entry.provisional ? { provisional: true } : {}),
              ...(entry.activities?.length ? { activities: entry.activities } : {}) });
          }
          if (entry?.status) status = entry.status;
        }
        committed = start = at + i + 1;
        from = i + 1;
        parts = [];
        length = 0;
        discard = false;
        if (events.length >= limit) break;
      }
      at += data.length;
      if (events.length >= limit) break;
      const tail = data.subarray(from);
      length += tail.length;
      discard ||= length > maxRecordBytes;
      if (!discard) parts.push(tail);
      // Continue across oversized lines without retaining their contents.
      else committed = at;
      if (at - startAt >= scanBudget) break;
    }
    return { events, status, next: cursor(versioned, committed) };
  } finally {
    await fd.close();
  }
}

// Read the current turn backwards to its boundary, then reuse its complete cursor for appends.
export async function logRecentRecords(file, scope, parser, boundary, options) {
  const fd = await openLog(file);
  try { return await scanRecentRecords(fd, scope, (row, offset) => parser(row, offset), boundary, options); }
  finally { await fd.close(); }
}

export async function scanRecentRecords(fd, scope, parser, boundary, { budget = sparsePageBudget, accept, beforeOffset, signal, maxRecordBytes = maxLine, acceptLarge, mayAcceptLarge } = {}) {
  const info = await fd.stat({ bigint: true });
  const size = Math.min(Number(info.size), beforeOffset ?? Number(info.size));
  const versioned = fileScope(scope, info);
  const events = [];
  let at = size, complete = at === 0 || (await read(fd, at - 1, 1))[0] === lf;
  let latest = complete ? size : undefined;
  let carry = Buffer.alloc(0), discard = false;
  let found = false;
  const keep = signal => {
    if (!signal) return false;
    events.push(signal);
    return boundary(signal);
  };
  const take = (data, offset) => {
    if (accept && !accept(data, offset)) return false;
    const entry = parseLine(data, row => parser(row, offset, data.length), offset, undefined, maxRecordBytes, acceptLarge, mayAcceptLarge);
    return entry?.resolve ? entry.resolve().then(keep) : keep(entry);
  };
  while (at > 0 && size - at < budget && !found) {
    signal?.throwIfAborted();
    const left = Math.max(0, at - block);
    const data = await read(fd, left, at - left);
    let cut = data.length;
    for (let i = data.lastIndexOf(lf); i >= 0; i = i > 0 ? data.lastIndexOf(lf, i - 1) : -1) {
      const offset = left + i + 1;
      latest ??= offset;
      const length = cut - i - 1 + carry.length;
      if (complete && !discard && length <= maxRecordBytes) {
        const match = take(carry.length ? Buffer.concat([data.subarray(i + 1, cut), carry]) : data.subarray(i + 1, cut), offset);
        found = typeof match === "boolean" ? match : await match;
        if (found) break;
      }
      complete = true;
      carry = Buffer.alloc(0);
      discard = false;
      cut = i;
    }
    if (cut + carry.length > maxRecordBytes) discard = true;
    if (!found && !discard) carry = carry.length ? Buffer.concat([data.subarray(0, cut), carry]) : data.subarray(0, cut);
    at = left;
  }
  if (!found && !at && complete && !discard) found = await take(carry, 0);
  return { records: events.reverse(), next: cursor(versioned, latest ?? 0), found };
}

export async function validateLogCursor(file, scope, after) {
  const info = await statLog(file, { bigint: true });
  const offset = filePosition(scope, fileScope(scope, info), after);
  if (offset > Number(info.size)) throw new HttpError(410, "CURSOR_EXPIRED", "会话记录已更新，请重新读取");
}
