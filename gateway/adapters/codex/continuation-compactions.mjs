import { codexHistoryBases } from "./history-base.mjs";
import { largeRecordHeader } from "./telemetry-records.mjs";
import { readCompactionProjection } from "./compaction-projection.mjs";

// Inspect record headers without materializing tool outputs, attachments or whole rollouts.
// Only completed compaction lines need a payload projection to recover their native ID.
async function scan(reader, size, prior, source) {
  const fd = await reader.open();
  const buffer = Buffer.allocUnsafe(256 * 1024);
  const header = Buffer.allocUnsafe(512);
  let start = prior?.offset ?? 0, pos = start, prefix = 0;
  const events = new Map(prior?.events);
  try {
    while (pos < size) {
      const { bytesRead } = await fd.read(buffer, 0, Math.min(buffer.length, size - pos), pos);
      if (!bytesRead) throw new Error("Rollout changed while reading compactions");
      const block = buffer.subarray(0, bytesRead);
      for (let left = 0; left < bytesRead;) {
        const nl = block.indexOf(10, left);
        const end = nl < 0 ? bytesRead : nl;
        const length = Math.min(end - left, header.length - prefix);
        if (length) prefix += block.copy(header, prefix, left, left + length);
        if (nl < 0) break;
        const head = header.toString("utf8", 0, prefix);
        const record = largeRecordHeader(head);
        if (record?.type === "compacted") {
          const value = await readCompactionProjection(fd, start, pos + nl);
          const response = value?.payload.compaction_response_id;
          const ordinal = /"ordinal"\s*:\s*(\d+)/.exec(head)?.[1];
          const key = response ? "rpc:" + response : ordinal ? "ordinal:" + ordinal : source + ":" + start;
          if (!events.has(key)) events.set(key, record.at ?? value?.at);
        }
        left = nl + 1;
        start = pos + left;
        prefix = 0;
      }
      pos += bytesRead;
    }
    return { events, offset: start };
  } finally { await fd.close(); }
}

export function continuationCompactions(home) {
  const findParents = codexHistoryBases(home);
  const cache = new Map();
  async function read(key, reader, appendable) {
    const info = await reader.stat({ bigint: true });
    const identity = [info.dev,info.ino,info.birthtimeNs].join(":");
    const size = Number(info.size);
    const stamp = [identity,size,info.ctimeNs].join(":");
    const prior = cache.get(key);
    if (prior?.stamp === stamp) return prior.result;
    const result = (async () => {
      const resume = appendable && prior?.identity === identity && size > prior.size ? await prior.result : undefined;
      return scan(reader,size,resume,key);
    })();
    const entry = { identity, size, stamp, result };
    cache.delete(key);
    if (cache.size >= 128) cache.delete(cache.keys().next().value);
    cache.set(key,entry);
    try { return await result; }
    catch (error) { if (cache.get(key) === entry) cache.delete(key); throw error; }
  }
  return async (id,file,reader,archived) => {
    const parents = await findParents(file,id,archived);
    if (!parents.length) return;
    const segments = await Promise.all([
      ...parents.toReversed().map(parent => read(parent.file, parent.reader, false)),
      read(file,reader,true),
    ]);
    const events = new Map();
    for (const segment of segments) {
      for (const [key,at] of segment.events) if (!events.has(key)) events.set(key,at);
    }
    return { compactionCount:events.size, lastCompactedAt:[...events.values()].filter(Boolean).sort().at(-1) };
  };
}
