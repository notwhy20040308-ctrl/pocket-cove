import { createHash } from "node:crypto";
import { open, readdir, stat } from "node:fs/promises";
import { basename, dirname, join } from "node:path";
import { deserialize, serialize } from "node:v8";
import zlib from "node:zlib";
import { localDate } from "../../shared/usage-calendar.mjs";
import { consume, parseRecord, parserVersion, telemetryRevision } from "./telemetry-records.mjs";
import { rolloutAnchor } from "./turn-usage-store.mjs";

const chunkSize = 512 * 1024;
const maxRecord = 4 * 1024 * 1024;
const maxSegments = 64;
const maxAncestorSnapshots = 4;
const maxSnapshotBytes = 1024 * 1024;
const maxPackInputBytes = 16 * maxSnapshotBytes;
const accountFields = ["creator_user_id", "creator_account_id", "account_scoped"];
const uuid = "[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}";
const segmentId = new RegExp("^" + uuid + "$", "i");
const filename = new RegExp("^rollout-[0-9T:-]+-(" + uuid + ")(?:_(" + uuid + "))?\\.jsonl(?:\\.zst)?$", "i");
const stamp = info => [info.dev, info.ino, info.birthtimeNs, info.ctimeNs, info.mtimeNs, info.size].join(":");
const identity = source => source.stamp.split(":").slice(0,3).join(":");
const appendLimit = 2 * 1024 * 1024;
const missing = error => ["ENOENT", "ENOTDIR", "SESSION_NOT_FOUND"].includes(error.code);
export const receiptRevision = [parserVersion, telemetryRevision, 2, Boolean(zlib.createZstdDecompress)].join(":");

export async function locateRollout(path) {
  if (!path) return;
  for (const file of path.toLowerCase().endsWith(".zst") ? [path] : [path, path + ".zst"]) {
    try {
      const info = await stat(file, { bigint: true });
      if (info.isFile()) return { file, size: Number(info.size), stamp: stamp(info) };
    } catch (error) { if (!missing(error)) throw error; }
  }
}

// A large active file must still be checked for edits anywhere in its prefix.
// Reuse one read buffer. scanSegment owns copies of any fragments it retains.
async function* readBlocks(fd, size) {
  const buffer = Buffer.allocUnsafe(Math.min(chunkSize, size));
  for (let offset = 0; offset < size;) {
    const { bytesRead } = await fd.read(buffer, 0, Math.min(buffer.length, size - offset), offset);
    if (!bytesRead) throw new Error("Codex rollout truncated during read");
    yield buffer.subarray(0, bytesRead);
    offset += bytesRead;
  }
}

async function withRollout(source, read, header = false) {
  const compressed = source.file.toLowerCase().endsWith(".zst");
  if (compressed && !zlib.createZstdDecompress) return;
  const fd = await open(source.file);
  const input = compressed || header
    ? fd.createReadStream({ autoClose: false, highWaterMark: compressed ? chunkSize : 16384 })
    : undefined;
  const decoder = compressed ? zlib.createZstdDecompress({ chunkSize }) : null;
  if (decoder) input.on("error", error => decoder.destroy(error));
  try {
    if (stamp(await fd.stat({ bigint: true })) !== source.stamp) return;
    const result = await read(decoder ? input.pipe(decoder) : input ?? readBlocks(fd, source.size));
    if (stamp(await fd.stat({ bigint: true })) !== source.stamp ||
        stamp(await stat(source.file, { bigint: true })) !== source.stamp) return;
    return result;
  } finally {
    input?.destroy();
    decoder?.destroy();
    await fd.close();
  }
}

async function firstRecord(source) {
  return withRollout(source, async stream => {
    const chunks = [];
    let size = 0;
    for await (const chunk of stream) {
      const end = chunk.indexOf(10);
      const piece = end < 0 ? chunk : chunk.subarray(0, end);
      size += piece.length;
      if (size > maxRecord) return;
      chunks.push(piece);
      if (end < 0) continue;
      const head = Buffer.concat(chunks, size).toString("utf8");
      if (!/"type"\s*:\s*"session_meta"/.test(head.slice(0, 240))) return null;
      return JSON.parse(head);
    }
  }, true);
}

async function findPredecessor(paths, home, leaf, id, parent) {
  const ms = parseInt(parent.replaceAll("-", "").slice(0, 12), 16);
  const dirs = new Set([dirname(leaf), join(home, "archived_sessions")]);
  for (const offset of [-1, 0, 1]) {
    dirs.add(join(home, "sessions", ...new Date(ms + offset * 86400000).toISOString().slice(0, 10).split("-")));
  }
  const parents = new Map();
  for (const dir of dirs) {
    let names;
    try { names = await readdir(dir); }
    catch (error) { if (missing(error)) continue; throw error; }
    for (const name of names) {
      const match = filename.exec(name);
      if ((match?.[2] ?? match?.[1])?.toLowerCase() !== parent) continue;
      try {
        const file = await paths.rollout(join(dir, name));
        parents.set(file, match[1].toLowerCase());
      } catch (error) { if (!missing(error)) throw error; }
    }
  }
  const own = [...parents].filter(([, owner]) => owner === id);
  if (own.length === 1) return { source: await locateRollout(own[0][0]) };
  if (own.length === 0 && parents.size === 1) {
    const [[file, owner]] = parents;
    return { foreign:{ source:await locateRollout(file), owner } };
  }
  return {};
}

async function historyChain(home, paths, row, leaf) {
  const chain = [];
  const visited = new Set();
  let source = leaf, child;
  const id = row.id.toLowerCase();
  while (source && !visited.has(source.file) && chain.length < maxSegments) {
    visited.add(source.file);
    const name = filename.exec(basename(source.file));
    const header = await firstRecord(source);
    if (header === undefined || header?.payload?.id && header.payload.id.toLowerCase() !== id) break;
    const meta = header?.payload;
    const fence = child?.payload.history_base;
    if (child && (meta?.id?.toLowerCase() !== id || meta.history_mode !== "paginated" ||
        !Number.isSafeInteger(header?.ordinal) || header.ordinal < 0 || header.ordinal >= fence.end_ordinal_exclusive ||
        accountFields.some(key => meta[key] !== child.payload[key]))) break;
    chain.push({ source, fence });
    const base = meta?.history_base;
    if (!base) {
      const origin = meta?.id?.toLowerCase() === id && meta.history_mode === "paginated" && header.ordinal === 0;
      return { chain, complete:origin || !name?.[2] && !child && meta?.history_mode !== "paginated" };
    }
    if (meta.history_mode !== "paginated" || !segmentId.test(base.thread_id) ||
        !Number.isSafeInteger(base.end_ordinal_exclusive) || base.end_ordinal_exclusive < 1 ||
        header.ordinal !== base.end_ordinal_exclusive || !Number.isSafeInteger(base.end_byte_offset) ||
        base.end_byte_offset < 2) break;
    const parent = await findPredecessor(paths, home, source.file, id, base.thread_id.toLowerCase());
    // A fork begins its own receipt history at its canonical file. The original
    // thread owns the inherited records and is independently present in the catalog.
    if (parent.foreign?.source && name?.[1]?.toLowerCase() === id && !name[2]) {
      const original = await firstRecord(parent.foreign.source);
      if (original?.payload?.id?.toLowerCase() === parent.foreign.owner)
        return { chain, complete:true, proof:parent.foreign.source };
    }
    child = header;
    source = parent.source;
  }
  return { chain, complete: false };
}

function relevant(head) {
  const type = /"type"\s*:\s*"([^"]+)"/.exec(head)?.[1];
  return ["session_meta", "turn_context", "token_usage_record"].includes(type) ||
    type === "event_msg" && /"payload"\s*:\s*\{\s*"type"\s*:\s*"(?:task_started|task_complete|turn_aborted|thread_rolled_back)"/.test(head);
}

async function scanSegment({ source, fence }, state, steps) {
  return withRollout(source, async stream => {
    let position = 0, lineStart = 0, size = 0, chunks = [], head, needed, valid = true;
    let boundary = !fence, detached = false, parser = state;
    const output = {
      step(step) {
        const prior = steps.get(step.stepId);
        if (!prior || prior.detached && !detached) steps.set(step.stepId,{...step,detached});
      },
      start() {},
      complete() {},
    };
    for await (const buf of stream) {
      let start = 0;
      while (start < buf.length) {
        const newline = buf.indexOf(10, start);
        const end = newline < 0 ? buf.length : newline;
        if (needed !== false) {
          const piece = buf.subarray(start, end);
          size += piece.length;
          chunks.push(piece);
        }
        if (needed === undefined && (newline >= 0 || size >= 512)) {
          head = chunks.length === 1 ? chunks[0].toString("utf8", 0, 512)
            : Buffer.concat(chunks, Math.min(size, 512)).toString("utf8");
          needed = relevant(head);
          if (!needed) chunks = [];
        }
        if (needed && size > maxRecord) { valid = false; needed = false; chunks = []; }
        if (newline < 0) {
          if (chunks.length) chunks[chunks.length - 1] = Buffer.from(chunks.at(-1));
          break;
        }
        if (needed) {
          const record = parseRecord((chunks.length === 1 ? chunks[0] : Buffer.concat(chunks, size)).toString("utf8"));
          if (!record) valid = false;
          else {
            consume(record, parser, output, lineStart + 1);
            if (record.type === "token_usage_record" &&
                (!record.at || typeof record.payload.response_id !== "string" || !record.payload.response_id ||
                !record.payload.usage || typeof record.payload.usage !== "object")) valid = false;
          }
        }
        lineStart = position + end + 1;
        if (!boundary && lineStart >= fence.end_byte_offset) {
          const ordinal = /^\s*\{\s*(?:"timestamp"\s*:\s*"[^"]+"\s*,\s*)?"ordinal"\s*:\s*(\d+)\s*,/.exec(head)?.[1];
          if (lineStart !== fence.end_byte_offset || Number(ordinal) !== fence.end_ordinal_exclusive - 1) return;
          // These calls happened, but only the included prefix can advance the child.
          boundary = detached = true;
          parser = structuredClone(state);
        }
        head = needed = undefined; chunks = []; size = 0;
        start = end + 1;
      }
      position += buf.length;
    }
    if (boundary && position > 0) return { complete:valid && position === lineStart };
  });
}

export async function verifyRolloutSources(identities) {
  for (const [file, expected] of identities) {
    try {
      if (stamp(await stat(file, { bigint: true })) !== expected) return false;
    } catch (error) {
      if (!missing(error)) throw error;
      return false;
    }
  }
  return true;
}

export async function rolloutPrefix(source, ancestors) {
  if (!source?.file.toLowerCase().endsWith(".jsonl") || !source.size) return;
  const fd = await open(source.file);
  try {
    if (stamp(await fd.stat({ bigint:true })) !== source.stamp) return;
    const newline = Buffer.alloc(1);
    await fd.read(newline,0,1,source.size-1);
    if (newline[0] !== 10) return;
    const anchor = await rolloutAnchor(fd,source.size);
    if (stamp(await fd.stat({ bigint:true })) !== source.stamp) return;
    return { file:source.file, identity:identity(source), size:source.size, anchor,
      ancestors:ancestors?.filter(([file])=>file !== source.file) };
  } finally { await fd.close(); }
}

export async function appendedRolloutDays(source, prefix, zone) {
  if (!prefix || source?.file !== prefix.file || source.size <= prefix.size || identity(source) !== prefix.identity) return;
  if (!await verifyRolloutSources(prefix.ancestors ?? [])) return;
  const fd = await open(source.file);
  try {
    const info = await fd.stat({ bigint:true });
    if (identity({stamp:stamp(info)}) !== prefix.identity || await rolloutAnchor(fd,prefix.size) !== prefix.anchor) return;
    const size = Number(info.size) - prefix.size;
    if (size <= 0 || size > appendLimit) return;
    const tail = Buffer.allocUnsafe(size);
    const { bytesRead } = await fd.read(tail,0,size,prefix.size);
    if (bytesRead !== size) return;
    let first = Infinity, last = -Infinity;
    for (let at = 0; at < size;) {
      const newline = tail.indexOf(10,at);
      const end = newline < 0 ? size : newline;
      const text = tail.toString("utf8",at,Math.min(end,at+240));
      const captured = Date.parse(/"timestamp"\s*:\s*"([^"]+)"/.exec(text)?.[1]);
      if (!Number.isFinite(captured)) return;
      first = Math.min(first,captured); last = Math.max(last,captured);
      at = end + 1;
    }
    if (stamp(await fd.stat({ bigint:true })) !== stamp(info)) {
      const today = localDate(Date.now(),zone);
      return [localDate(first,zone) < today ? localDate(first,zone) : today,
        localDate(last,zone) > today ? localDate(last,zone) : today];
    }
    return [localDate(first,zone),localDate(last,zone)];
  } finally { await fd.close(); }
}

async function scanSegments(chain, recovery) {
  for (const segment of chain) {
    const next = structuredClone(recovery.state);
    const parsed = new Map();
    const result = await scanSegment(segment, next, parsed);
    if (!result) { recovery.verified = false; continue; }
    recovery.verified &&= result.complete;
    recovery.state = next;
    for (const [key, step] of parsed)
      if (!recovery.steps.has(key) || recovery.steps.get(key).detached && !step.detached)
        recovery.steps.set(key, step);
  }
}

function ancestorKey(seed, ancestors, proof) {
  const segments = ancestors.map(({ source, fence }) => [
    source.file, source.stamp, fence.thread_id, fence.end_ordinal_exclusive, fence.end_byte_offset,
  ]);
  return createHash("sha256").update(serialize([receiptRevision, seed, segments, proof?.file, proof?.stamp])).digest("hex");
}

function snapshotAncestors({ state, steps }) {
  try {
    const raw = serialize({ state, steps });
    if (raw.buffer.byteLength <= maxSnapshotBytes) return { raw };
    // Dense histories repeat field names and session IDs. Avoid raising the
    // resident cap or spending CPU on smaller snapshots.
    if (raw.byteLength > maxPackInputBytes) return;
    const packed = zlib.deflateRawSync(raw, { level: 1 });
    if (packed.buffer.byteLength <= maxSnapshotBytes) return { packed };
  } catch { /* A snapshot is optional even if the parser state cannot be serialized. */ }
}

export function createReceiptRecovery(home, paths) {
  const snapshots = new Map();
  return {
    async recover(row, source) {
      const saved = snapshots.get(row.id);
      snapshots.delete(row.id);
      const file = await paths.rollout(source.file);
      const { chain, complete, proof } = await historyChain(home, paths, row, { ...source, file });
      chain.reverse();
      const ancestors = chain.slice(0, -1);
      const seed = { sessionId: row.id, model: row.model, effort: row.reasoning_effort };
      const fresh = () => ({ state: seed, steps: new Map(), verified: true });
      const key = complete && ancestors.length ? ancestorKey(seed, ancestors, proof) : undefined;
      const reused = key && saved?.key === key;
      let recovery = reused
        ? { ...deserialize(saved.data.raw ?? zlib.inflateRawSync(saved.data.packed)), verified: true }
        : fresh();
      if (!reused) await scanSegments(ancestors, recovery);
      const data = reused ? saved.data : key && recovery.verified ? snapshotAncestors(recovery) : undefined;

      await scanSegments(chain.slice(-1), recovery);
      const identities = chain.map(({ source }) => [source.file, source.stamp]);
      const leaf = identities.at(-1);
      const inherited = identities.slice(0, -1);
      if (proof) {
        identities.push([proof.file, proof.stamp]);
        inherited.push(identities.at(-1));
      }
      // An active append may invalidate the leaf without changing the prefix.
      // Keep the two checks separate so only a stable full chain can be published.
      const parsed = complete && recovery.verified;
      const stableParents = (parsed || reused) && await verifyRolloutSources(inherited);
      const verified = Boolean(parsed && stableParents && await verifyRolloutSources([leaf]));
      if (reused && !stableParents) {
        recovery = fresh();
        await scanSegments(chain, recovery);
      }
      if (stableParents && data) {
        snapshots.set(row.id, { key, data });
        if (snapshots.size > maxAncestorSnapshots) snapshots.delete(snapshots.keys().next().value);
      }
      return { steps: recovery.steps, verified, retired: recovery.state.retiredTurns ?? [], identities };
    },
    clear() { snapshots.clear(); },
  };
}
