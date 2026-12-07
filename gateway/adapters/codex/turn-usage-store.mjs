import { open, stat } from "node:fs/promises";
import { basename } from "node:path";
import { sha } from "../../shared/common.mjs";
import { rolloutIdentity } from "./rollout-source.mjs";

export const roundParserVersion = 2;

export async function roundRollout(findBase, file, id, archived) {
  const continuation = basename(file).endsWith(".jsonl") && basename(file).includes("-" + id + "_");
  const resolved = continuation ? await findBase(file, id, archived) : undefined;
  const bases = Array.isArray(resolved) ? resolved.slice().reverse() : resolved ? [{ reader: resolved }] : [];
  const segments = await Promise.all(bases.map(async ({ reader, file }) => ({ reader, file, stat: await reader.stat({ bigint: true }) })));
  let start = 0;
  for (const segment of segments) {
    segment.start = start;
    start += Number(segment.stat.size);
    segment.end = start;
  }
  const prefix = segments.map(({ stat }) => [stat.dev, stat.ino, stat.birthtimeNs, stat.ctimeNs, stat.size].join(":")).join("|");
  const describe = info => ({ info: { size: info.size + start, mtimeMs: info.mtimeMs, isFile: () => info.isFile() },
    identity: prefix ? prefix + "|" + rolloutIdentity(info) : rolloutIdentity(info) });
  return {
    incomplete: continuation && bases.length === 0,
    ancestors: segments.flatMap(({ file }) => file ? [file] : []),
    async inspect() { return describe(await stat(file)); },
    async open() {
      const leaf = await open(file, "r");
      const heads = [];
      try {
        for (const segment of segments) heads.push({ ...segment, fd: await segment.reader.open() });
      } catch (error) {
        await Promise.allSettled([...heads.map(({ fd }) => fd.close()), leaf.close()]);
        throw error;
      }
      return {
        async inspect() { return describe(await leaf.stat()); },
        async read(buffer, offset, length, at) {
          let bytesRead = 0;
          for (const segment of heads) {
            if (at >= segment.end) continue;
            const size = Math.min(length - bytesRead, segment.end - at);
            const result = await segment.fd.read(buffer, offset + bytesRead, size, at - segment.start);
            bytesRead += result.bytesRead;
            if (result.bytesRead !== size || bytesRead === length) return { bytesRead };
            at += size;
          }
          const rest = await leaf.read(buffer, offset + bytesRead, length - bytesRead, at - start);
          return { bytesRead: bytesRead + rest.bytesRead };
        },
        async close() { await Promise.all([...heads.map(({ fd }) => fd.close()), leaf.close()]); },
      };
    },
  };
}

export function createRoundTables(db) {
  db.exec("PRAGMA journal_mode=WAL; PRAGMA busy_timeout=1000");
  db.exec([
    "CREATE TABLE IF NOT EXISTS rounds_source(session_id TEXT PRIMARY KEY, checkpoint TEXT, published TEXT)",
    "CREATE TABLE IF NOT EXISTS rounds_facts(session_id TEXT, event_id TEXT, seq INTEGER, turn_id TEXT, epoch_id TEXT, payload TEXT, PRIMARY KEY(session_id,event_id))",
    "CREATE INDEX IF NOT EXISTS rounds_facts_seq ON rounds_facts(session_id,seq)",
    "CREATE INDEX IF NOT EXISTS rounds_facts_turn ON rounds_facts(session_id,turn_id,seq)",
    "CREATE TABLE IF NOT EXISTS rounds_rows(session_id TEXT, ordinal INTEGER, payload TEXT, PRIMARY KEY(session_id,ordinal))",
  ].join(";"));
}

export function roundSource(db, id) {
  const row = db.prepare("SELECT checkpoint,published FROM rounds_source WHERE session_id=?").get(id);
  return { checkpoint: row?.checkpoint && JSON.parse(row.checkpoint), published: row?.published && JSON.parse(row.published) };
}

export async function rolloutAnchor(fd, offset) {
  const first = Buffer.alloc(Math.min(offset, 4096));
  const last = Buffer.alloc(Math.min(Math.max(0, offset - first.length), 4096));
  await fd.read(first, 0, first.length, 0);
  await fd.read(last, 0, last.length, offset - last.length);
  return sha(Buffer.concat([first, last]));
}

export async function sourceChanged(fd, snapshot, identity, stat) {
  if (!snapshot) return;
  if (snapshot.identity !== identity) return "file_replaced";
  if (stat.size < snapshot.size) return "file_truncated";
  if (stat.size === snapshot.size && stat.mtimeMs !== snapshot.mtimeMs) return "file_rewritten";
  if (stat.size > snapshot.size && await rolloutAnchor(fd, snapshot.offset) !== snapshot.anchor) return "prefix_changed";
}
