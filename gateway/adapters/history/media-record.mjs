import { openLog, statLog, scanRecentRecords } from "./log-feed.mjs";

const stamp = s => [s.dev, s.ino, s.birthtimeNs, s.ctimeNs, s.mtimeNs, s.size].join(":");

// Index the newest occurrence of each native ID while walking backwards. A
// lookup below the frontier continues from there. Only byte spans are retained.
export function mediaRecords(identify, { maxRecordBytes, acceptLarge, mayAcceptLarge } = {}) {
  const files = new Map();
  function index(file, info) {
    const version = stamp(info);
    let state = files.get(file);
    if (state?.version !== version) state = { version, spans:new Map(), before:Number(info.size), pending:Promise.resolve() };
    files.delete(file);
    files.set(file, state);
    if (files.size > 16) files.delete(files.keys().next().value);
    return state;
  }

  function page(file, info, start) {
    const state = index(file, info);
    // Only extend a contiguous range already examined from the newest end.
    // A jump to an arbitrary cursor cannot establish absence of newer edits.
    if (start < state.before || state.before === 0) return;
    const spans = new Map();
    let before = start;
    return {
      observe(row, offset, length) {
        before = offset;
        const id = identify(row, offset);
        if (id !== undefined && !spans.has(id)) spans.set(id, { offset, length });
      },
      commit(endInfo) {
        if (state.version !== stamp(endInfo) || files.get(file) !== state) return;
        for (const [id, span] of spans) if (!state.spans.has(id)) {
          state.spans.set(id, span);
          state.newest ??= id;
        }
        state.before = Math.min(state.before, before);
      },
    };
  }

  async function read(file, id, signal) {
    const fd = await openLog(file);
    try {
      const state = index(file, await fd.stat({ bigint:true }));
      const scan = async () => {
        signal?.throwIfAborted();
        if (state.spans.has(id) || state.before === 0) return;
        const result = await scanRecentRecords(fd, "media", (row, offset, length) => {
          const key = identify(row, offset);
          if (key !== undefined && !state.spans.has(key)) {
            state.spans.set(key, { offset, length });
            state.newest ??= key;
          }
          return key === id ? { offset } : undefined;
        }, () => true, { beforeOffset:state.before, budget:Infinity, signal, maxRecordBytes, acceptLarge, mayAcceptLarge });
        state.before = Math.min(state.before, result.records[0]?.offset ?? 0);
      };
      const pending = state.pending.then(scan);
      state.pending = pending.catch(() => {});
      await pending;
      signal?.throwIfAborted();
      const span = state.spans.get(id);
      let record;
      if (span) {
        const bytes = Buffer.allocUnsafe(span.length);
        const { bytesRead } = await fd.read(bytes, 0, bytes.length, span.offset);
        if (bytesRead !== bytes.length) throw new Error("Media source changed");
        record = JSON.parse(bytes.toString("utf8"));
        if (identify(record, span.offset) !== id) throw new Error("Media source changed");
      }
      if (stamp(await statLog(file, { bigint:true })) !== state.version) throw new Error("Media source changed");
      return { record, offset:span?.offset, newest:state.newest };
    } finally { await fd.close(); }
  }
  return { page, read };
}
