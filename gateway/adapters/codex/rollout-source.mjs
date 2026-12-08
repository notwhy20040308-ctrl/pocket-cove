import { open, stat } from "node:fs/promises";

const sharedTailLimit = 512 * 1024;
const minSharedTail = 64 * 1024;
const reverseWindow = 1024 * 1024;

export const rolloutIdentity = info => [info.dev, info.ino, info.birthtimeMs].join(":");

export function codexRolloutReader(file) {
  let inspecting, tail;

  function inspect() {
    inspecting ??= stat(file).then(info => {
      const identity = rolloutIdentity(info);
      return { info, identity, stamp: [identity, info.size, info.mtimeMs].join(":") };
    }).finally(() => { inspecting = undefined; });
    return inspecting;
  }

  return {
    inspect,
    stat: options => options?.bigint ? stat(file, options) : inspect().then(value => value.info),
    async open() {
      const fd = await open(file, "r");
      let numeric, precise, previousStart, reverse;
      const fstat = options => options?.bigint ? (precise ??= fd.stat({ bigint: true })) : (numeric ??= fd.stat());
      return {
        stat: fstat,
        close: () => fd.close(),
        async read(buffer, offset, length, position) {
          if (!length || length > sharedTailLimit || !Number.isSafeInteger(position)) {
            return fd.read(buffer, offset, length, position);
          }
          const info = await fstat({ bigint: true });
          const size = Number(info.size);
          const end = position + length;
          const stamp = [info.dev, info.ino, info.birthtimeNs, info.size, info.ctimeNs, info.mtimeNs].join(":");
          let saved = tail?.stamp === stamp ? tail : undefined;
          if (end <= size && saved && saved.start <= position) {
            const bytes = await saved.bytes;
            if (bytes) return { bytesRead: bytes.copy(buffer, offset, position - saved.start, end - saved.start), buffer };
          }
          if (end !== size || length < minSharedTail) {
            const sequential = previousStart === end && length === minSharedTail;
            previousStart = position;
            if (sequential) {
              if (reverse && reverse.start <= position && end <= reverse.end) {
                return { bytesRead: reverse.bytes.copy(buffer, offset, position - reverse.start, end - reverse.start), buffer };
              }
              const start = Math.max(0, end - reverseWindow);
              const bytes = Buffer.allocUnsafe(end - start);
              const { bytesRead } = await fd.read(bytes, 0, bytes.length, start);
              if (bytesRead === bytes.length) {
                reverse = { start, end, bytes };
                return { bytesRead: bytes.copy(buffer, offset, position - start), buffer };
              }
            } else reverse = undefined;
            return fd.read(buffer, offset, length, position);
          }
          // Only share windows a caller already needs. Incremental SSE appends keep their original small reads.
          previousStart = position;
          const bytes = Buffer.allocUnsafe(length);
          const sampled = fd.read(bytes, 0, length, position).then(result =>
            result.bytesRead === length ? bytes : undefined);
          saved = { stamp, start: position, bytes: sampled };
          tail = saved;
          try {
            if (await sampled) return { bytesRead: bytes.copy(buffer, offset), buffer };
            return fd.read(buffer, offset, length, position);
          } finally {
            if (tail === saved && !await sampled.catch(() => undefined)) tail = undefined;
          }
        },
      };
    },
  };
}
