import { readdir } from "node:fs/promises";
import { basename, join } from "node:path";
import { HttpError } from "../../shared/common.mjs";
import { safePath } from "../shared/desktop.mjs";
import { codexRolloutReader } from "./rollout-source.mjs";
import { compressedHistoryReader } from "./compressed-history.mjs";
import { statLog } from "../history/log-feed.mjs";

const uuid = "[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}";
const segmentId = new RegExp("^" + uuid + "$", "i");
const rolloutName = new RegExp("^rollout-[0-9T:-]+-(" + uuid + ")(?:_(" + uuid + "))?\\.jsonl$", "i");
const maxParents = 16;
const accountFields = ["creator_user_id", "creator_account_id", "account_scoped"];
const stale = () => new HttpError(410, "CURSOR_EXPIRED", "会话记录已更新，请重新读取");
const stamp = s => [s.dev, s.ino, s.birthtimeNs, s.ctimeNs, s.mtimeNs, s.size].join(":");

async function header(fd) {
  const buffer = Buffer.allocUnsafe(256 * 1024);
  const { bytesRead } = await fd.read(buffer, 0, buffer.length, 0);
  const end = buffer.subarray(0, bytesRead).indexOf(10);
  if (end < 0) return;
  try {
    const r = JSON.parse(buffer.toString("utf8", 0, end));
    if (r.type === "session_meta" && r.payload?.history_mode === "paginated") return r;
  } catch { /* An incomplete metadata line has no usable source binding. */ }
}

// Check the ordinal on the included side of the byte fence; the parent may
// have kept writing an abandoned turn after the continuation was created.
async function matchesBoundary(fd, end, ordinal) {
  if (!Number.isSafeInteger(end) || end < 2 || !Number.isSafeInteger(ordinal) || ordinal < 1) return false;
  let at = end - 1;
  const buffer = Buffer.allocUnsafe(64 * 1024);
  if ((await fd.read(buffer, 0, 1, at)).bytesRead !== 1 || buffer[0] !== 10) return false;
  while (at > 0 && end - at <= 24 * 1024 * 1024) {
    const start = Math.max(0, at - buffer.length);
    const { bytesRead } = await fd.read(buffer, 0, at - start, start);
    if (bytesRead !== at - start) return false;
    const nl = buffer.subarray(0, bytesRead).lastIndexOf(10);
    if (nl >= 0 || !start) {
      const pos = start + nl + 1;
      const prefix = await fd.read(buffer, 0, Math.min(256, end - pos), pos);
      const m = /^\s*\{\s*(?:"timestamp"\s*:\s*"[^"]+"\s*,\s*)?"ordinal"\s*:\s*(\d+)\s*,/.exec(buffer.toString("utf8", 0, prefix.bytesRead));
      return m && Number(m[1]) === ordinal - 1;
    }
    at = start;
  }
  return false;
}

function bounded(reader, end, revision) {
  function limit(info, options) {
    if ((options?.bigint && stamp(info) !== revision) || Number(info.size) < end) throw stale();
    return { ...info, size: options?.bigint ? BigInt(end) : end };
  }
  return {
    async stat(options) { return limit(await statLog(reader, options), options); },
    async open() {
      const fd = await reader.open();
      try { limit(await fd.stat({ bigint: true }), { bigint: true }); }
      catch (error) { await fd.close(); throw error; }
      return {
        close: fd.close,
        async stat(options) { return limit(await fd.stat(options), options); },
        read(buffer, offset, length, at) { return fd.read(buffer, offset, Math.min(length, Math.max(0, end - at)), at); },
      };
    },
  };
}

function rolloutDays(root, archived, id) {
  if (archived) return [root];
  const millis = Number.parseInt(id.replaceAll("-", "").slice(0, 12), 16);
  return [-1, 0, 1].map(n => join(root, ...new Date(millis + n * 86400000).toISOString().slice(0, 10).split("-")));
}

function missingCandidate(error) {
  return ["ENOENT", "ENOTDIR", "SESSION_NOT_FOUND"].includes(error.code);
}

export function codexHistoryBases(home) {
  const boundedReaders = new Map();
  function boundedSegment(file, reader, end, revision) {
    const key = JSON.stringify([file, end]);
    const entry = boundedReaders.get(key);
    if (entry?.revision === revision) return entry.reader;
    const value = bounded(reader, end, revision);
    if (boundedReaders.size >= 24) boundedReaders.delete(boundedReaders.keys().next().value);
    boundedReaders.set(key, { revision, reader: value });
    return value;
  }

  async function readParent(file, root, id, canonical, pattern, child) {
    try {
      const path = await safePath(file, root);
      if (!pattern.test(basename(path))) return;
      const { end_byte_offset: end, end_ordinal_exclusive: ordinal } = child.payload.history_base;
      const reader = path.toLowerCase().endsWith(".zst")
        ? await compressedHistoryReader(path, end) : codexRolloutReader(path);
      if (!reader) return;
      const fd = await reader.open();
      try {
        const parent = await header(fd);
        const info = await fd.stat({ bigint: true });
        if (parent?.payload.id !== id || accountFields.some(k => parent.payload[k] !== child.payload[k]) ||
            end > Number(info.size)) return;
        if (canonical ? parent.ordinal !== 0 || parent.payload.history_base :
          !Number.isSafeInteger(parent.ordinal) || parent.ordinal < 1 || parent.ordinal >= ordinal) return;
        if (!await matchesBoundary(fd, end, ordinal)) return;
        return { file: path, reader: boundedSegment(path, reader, end, stamp(info)), meta: parent };
      } finally { await fd.close(); }
    } catch (error) { if (!missingCandidate(error)) throw error; }
  }

  async function findParent(root, archived, id, parentId, child) {
    const canonical = parentId === id.toLowerCase();
    const suffix = canonical ? id : id + "_" + parentId;
    const pattern = new RegExp("^rollout-[0-9T:-]+-" + suffix + "\\.jsonl(?:\\.zst)?$", "i");
    let result;
    for (const dir of rolloutDays(root, archived, parentId)) {
      let names;
      try { names = await readdir(dir); } catch (error) { if (missingCandidate(error)) continue; throw error; }
      for (const name of names) {
        if (!pattern.test(name)) continue;
        const parent = await readParent(join(dir, name), root, id, canonical, pattern, child);
        if (!parent) continue;
        if (result) return; // Two files claim the same parent segment and byte fence.
        result = parent;
      }
    }
    return result;
  }

  return async (file, id, archived) => {
    const name = rolloutName.exec(basename(file));
    if (name?.[1] !== id || !name[2]) return [];
    const fd = await codexRolloutReader(file).open();
    let child;
    try { child = await header(fd); } finally { await fd.close(); }
    const root = join(home, archived ? "archived_sessions" : "sessions");
    const seen = new Set([name[2].toLowerCase()]);
    const parents = [];
    // Expose inherited history only after every link reaches the canonical root.
    while (parents.length < maxParents && child?.payload.id === id) {
      const base = child.payload.history_base;
      if (typeof base?.thread_id !== "string" || !segmentId.test(base.thread_id) ||
          child.ordinal !== base.end_ordinal_exclusive) break;
      const parentId = base.thread_id.toLowerCase();
      if (seen.has(parentId)) break;
      const parent = await findParent(root, archived, id, parentId, child);
      if (!parent) break;
      parents.push({ file: parent.file, reader: parent.reader });
      if (parentId === id.toLowerCase()) return parents;
      seen.add(parentId);
      child = parent.meta;
    }
    return [];
  };
}
