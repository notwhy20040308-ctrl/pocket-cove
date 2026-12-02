import { readdir } from "node:fs/promises";
import { basename, join } from "node:path";
import { HttpError } from "../../shared/common.mjs";
import { safePath } from "../shared/desktop.mjs";
import { codexRolloutReader } from "./rollout-source.mjs";

const uuid = "[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}";
const continuation = new RegExp("^rollout-[0-9T:-]+-(" + uuid + ")_(" + uuid + ")\\.jsonl$", "i");
const stale = () => new HttpError(410, "CURSOR_EXPIRED", "会话记录已更新，请重新读取");
const stamp = s => [s.dev, s.ino, s.birthtimeNs, s.ctimeNs, s.size].join(":");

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
    if (options?.bigint && stamp(info) !== revision || Number(info.size) < end) throw stale();
    return { ...info, size: options?.bigint ? BigInt(end) : end };
  }
  return {
    async stat(options) { return limit(await reader.stat(options), options); },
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

export function codexHistoryBases(home) {
  const cached = new Map();
  async function find(file, id, archived) {
    const suffix = continuation.exec(basename(file));
    if (!suffix || suffix[1] !== id) return;
    const leaf = codexRolloutReader(file);
    const stat = await leaf.stat({ bigint: true });
    const identity = stamp(stat);
    const found = cached.get(file);
    if (found?.identity === identity && found.expires > Date.now()) return found.value;
    const handle = await leaf.open();
    let child;
    try { child = await header(handle); } finally { await handle.close(); }
    const meta = child?.payload;
    const base = meta?.history_base;
    if (meta?.id !== id || base?.thread_id !== id || child.ordinal !== base.end_ordinal_exclusive) return;
    const root = join(home, archived ? "archived_sessions" : "sessions");
    const day = new Date(Number.parseInt(id.replaceAll("-", "").slice(0, 12), 16));
    const dirs = archived ? [root] : [-1, 0, 1].map(n => join(root, ...new Date(day.getTime() + n * 86400000).toISOString().slice(0, 10).split("-")));
    const pattern = new RegExp("^rollout-[0-9T:-]+-" + id + "\\.jsonl$","i");
    let value;
    for (const dir of dirs) {
      let names;
      try { names = await readdir(dir); } catch (e) { if (e.code === "ENOENT") continue; throw e; }
      for (const name of names.filter(n => pattern.test(n))) {
        const path = await safePath(join(dir, name), root);
        const reader = codexRolloutReader(path), fd = await reader.open();
        try {
          const parent = await header(fd), info = await fd.stat({ bigint: true });
          if (parent?.ordinal !== 0 || parent.payload.id !== id || parent.payload.history_base ||
              ["creator_user_id", "creator_account_id", "account_scoped"].some(k => parent.payload[k] !== meta[k]) ||
              !await matchesBoundary(fd, base.end_byte_offset, base.end_ordinal_exclusive)) continue;
          if (value) return; // Ambiguous canonical parent.
          value = bounded(reader, base.end_byte_offset, stamp(info));
        } finally { await fd.close(); }
      }
    }
    if (cached.size >= 24) cached.delete(cached.keys().next().value);
    cached.set(file, { identity, value, expires: Date.now() + (value ? 30000 : 1500) });
    return value;
  }
  return find;
}
