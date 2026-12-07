import { open, stat } from "node:fs/promises";
import zlib from "node:zlib";
import { HttpError } from "../../shared/common.mjs";
import { statLog } from "../history/log-feed.mjs";

const prefixBudget = 64 * 1024 * 1024;
const prefixes = new Map();
let reserved = 0;
let decodeTail = Promise.resolve();
const identity = info => [info.dev, info.ino, info.birthtimeNs, info.ctimeNs, info.mtimeNs, info.size].join(":");
const stale = () => new HttpError(410, "CURSOR_EXPIRED", "会话记录已更新，请重新读取");

async function decodePrefix(file, expected, end) {
  const fd = await open(file, "r");
  try {
    if (identity(await fd.stat({ bigint: true })) !== expected) throw stale();
    const input = fd.createReadStream({ autoClose: false });
    const decoder = zlib.createZstdDecompress();
    input.on("error", error => decoder.destroy(error));
    const bytes = Buffer.allocUnsafe(end);
    try {
      let at = 0;
      for await (const chunk of input.pipe(decoder)) {
        at += chunk.copy(bytes, at, 0, Math.min(chunk.length, end - at));
        if (at === end) return bytes;
      }
      return undefined;
    } finally {
      input.destroy();
      decoder.destroy();
    }
  } finally {
    await fd.close();
  }
}

function prefix(file, revision, end) {
  const key = JSON.stringify([file, revision, end]);
  let entry = prefixes.get(key);
  if (entry) {
    prefixes.delete(key);
    prefixes.set(key, entry);
    return entry.value;
  }
  const value = decodeTail.then(() => decodePrefix(file, revision, end)).catch(() => undefined);
  decodeTail = value.then(() => {});
  entry = { end, value };
  prefixes.set(key, entry);
  reserved += end;
  while (reserved > prefixBudget) {
    const oldest = prefixes.keys().next().value;
    reserved -= prefixes.get(oldest).end;
    prefixes.delete(oldest);
  }
  return value;
}

// Offsets in the continuation refer to the decompressed JSONL. Serve only
// its verified prefix and keep the Codex-owned archive read-only.
export async function compressedHistoryReader(file, end) {
  if (typeof zlib.createZstdDecompress !== "function" || !Number.isSafeInteger(end) || end < 2 || end > prefixBudget) return;
  const revision = identity(await statLog(file, { bigint: true }));
  const load = () => prefix(file, revision, end);
  if (!await load()) return;

  async function checkedStat(options = {}) {
    const info = await statLog(file, { bigint: true });
    if (identity(info) !== revision) throw stale();
    if (options.bigint) return { ...info, size: BigInt(end) };
    const numeric = await stat(file);
    return { ...numeric, size: end };
  }

  return {
    stat: checkedStat,
    async open() {
      const bytes = await load();
      if (!bytes) throw stale();
      const precise = await checkedStat({ bigint: true });
      return {
        close: async () => {},
        stat: options => options?.bigint ? precise : checkedStat(options),
        async read(buffer, offset, length, at) {
          return { bytesRead: at >= end ? 0 : bytes.copy(buffer, offset, at, Math.min(at + length, end)), buffer };
        },
      };
    },
  };
}
