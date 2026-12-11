import { spawn } from "node:child_process";
import { Readable } from "node:stream";
import { fileURLToPath } from "node:url";
import { HttpError } from "../shared/common.mjs";

const worker = fileURLToPath(new URL("./rich_media_windows.py", import.meta.url));
const capacity = 2;
const maxBytes = 4 << 20;
export const busy = () => new HttpError(429, "MEDIA_BUSY", "图片处理中，请稍后重试");

export function imageStorage({ python = process.env.AGENT_POCKET_MEDIA_PYTHON || "python", timeoutMs = 8000 } = {}) {
  let active = 0;
  const queue = [];
  function wake() {
    while (active < capacity && queue.length) queue.shift().start();
  }
  async function acquire(variant, signal) {
    signal?.throwIfAborted();
    if (active < capacity) { active++; return; }
    if (queue.length >= 16) throw busy();
    await new Promise((resolve, reject) => {
      const entry = { start() {
        active++;
        clearTimeout(timeout);
        signal?.removeEventListener("abort", abort);
        resolve();
      } };
      function cancel(error) {
        queue.splice(queue.indexOf(entry), 1);
        clearTimeout(timeout);
        signal?.removeEventListener("abort", abort);
        reject(error);
      }
      const abort = () => cancel(signal.reason);
      const timeout = setTimeout(() => cancel(busy()), 2500);
      signal?.addEventListener("abort", abort, { once: true });
      if (variant === "full") queue.unshift(entry);
      else queue.push(entry);
    });
  }
  const cache = new Map();
  const hints = new Map();
  let cachedBytes = 0;
  async function run(request, signal) {
    await acquire(request.variant, signal);
    try {
      signal?.throwIfAborted();
      return await new Promise((resolve, reject) => {
        const proc = spawn(python, ["-I", "-B", "-X", "utf8", worker], {
          windowsHide: true, stdio: ["pipe", "pipe", "ignore"],
        });
        const abort = () => proc.kill();
        signal?.addEventListener("abort", abort, { once: true });
        let timedOut = false;
        const deadline = setTimeout(() => { timedOut = true; abort(); }, timeoutMs);
        const chunks = [];
        let size = 0;
        proc.stdout.on("data", chunk => {
          size += chunk.length;
          if (size > (request.variant === "lossless" ? 32 << 20 : maxBytes) + 512) abort();
          else chunks.push(chunk);
        });
        proc.on("error", reject);
        proc.stdin.on("error", () => {});
        proc.on("close", code => {
          signal?.removeEventListener("abort", abort);
          clearTimeout(deadline);
          if (timedOut) return reject(busy());
          if (code !== 0 || signal?.aborted) return reject(new Error("Media unavailable"));
          try {
            const response = Buffer.concat(chunks);
            const newline = response.indexOf(10);
            if (newline < 0 || newline > 512) throw Error();
            const { identity, size: length, peakBytes, ...details } = JSON.parse(response.toString("ascii", 0, newline));
            const bytes = response.subarray(newline + 1);
            if (typeof identity !== "string" || bytes.length !== length) throw Error();
            resolve({ identity, bytes, details });
          } catch { reject(new Error("Media unavailable")); }
        });
        const { bytes, ...header } = request;
        proc.stdin.write(JSON.stringify(header) + "\n");
        proc.stdin.end(bytes);
      });
    } catch (error) {
      hints.delete(JSON.stringify([request.session, request.file]));
      throw error;
    } finally { active--; wake(); }
  }
  async function inspect(request, signal) {
    const key = JSON.stringify([request.session, request.file]);
    const previous = request.file && hints.get(key);
    const { identity, details } = await run({ ...request, hint: previous?.identity, variant: "probe" }, signal);
    const result = details.variants ? { identity, ...details } : previous;
    if (!result || result.identity !== identity) throw new Error("Missing media metadata");
    if (!request.file) return result;
    hints.delete(key);
    hints.set(key, result);
    if (hints.size > 2048) hints.delete(hints.keys().next().value);
    return result;
  }
  async function inspectFiles(session, roots, paths, signal) {
    const found = new Map();
    for (let start = 0; start < paths.length;) {
      const files = [];
      let headerSize = Buffer.byteLength(JSON.stringify({ session, roots })) + 100;
      while (start < paths.length && files.length < 32) {
        const file = paths[start];
        const item = { file, hint: hints.get(JSON.stringify([session, file]))?.identity };
        const size = Buffer.byteLength(JSON.stringify(item)) + 1;
        if (headerSize + size >= 65000 && files.length) break;
        start++;
        if (headerSize + size >= 65000) continue;
        files.push(item);
        headerSize += size;
      }
      if (!files.length) continue;
      const { bytes } = await run({ session, roots, files, variant: "probe-files" }, signal);
      const results = JSON.parse(bytes.toString("utf8"));
      for (const [index, item] of files.entries()) {
        const key = JSON.stringify([session, item.file]);
        const row = results[index];
        const { identity, size, peakBytes, ...details } = row ?? {};
        const result = details.variants ? { identity, ...details } : hints.get(key);
        hints.delete(key);
        if (!result || !identity || identity !== result.identity) continue;
        hints.set(key, result);
        found.set(item.file, result);
        if (hints.size > 2048) hints.delete(hints.keys().next().value);
      }
    }
    return found;
  }
  async function openClip(request, signal) {
    await acquire("full", signal);
    const proc = spawn(python, ["-I", "-B", "-X", "utf8", worker], {
      windowsHide: true, stdio: ["pipe", "pipe", "ignore"],
    });
    const abort = () => {
      proc.kill();
      proc.stdout.destroy();
    };
    const deadline = setTimeout(abort, timeoutMs);
    const exited = new Promise(resolve => {
      proc.on("error", () => {});
      proc.once("close", code => {
        signal?.removeEventListener("abort", abort);
        clearTimeout(deadline);
        active--; wake(); resolve(code);
      });
    });
    signal?.addEventListener("abort", abort, { once:true });
    if (signal?.aborted) abort();
    proc.stdin.on("error", () => {});
    proc.stdin.end(JSON.stringify({ ...request, variant:"clip" }) + "\n");
    const source = proc.stdout[Symbol.asyncIterator]();
    try {
      let head = Buffer.alloc(0);
      while (head.indexOf(10) < 0 && head.length <= 512) {
        const { done, value } = await source.next();
        if (done) throw new Error("Missing clip header");
        head = Buffer.concat([head, value]);
      }
      const newline = head.indexOf(10);
      if (newline < 0 || newline > 512) throw new Error("Invalid clip header");
      const header = JSON.parse(head.toString("ascii", 0, newline));
      const expected = request.end - request.start + 1;
      if (header.identity !== request.identity || header.size !== expected) throw new Error("Clip changed");
      clearTimeout(deadline);
      async function* chunks() {
        let remaining = expected;
        try {
          const first = head.subarray(newline + 1);
          if (first.length > remaining) throw new Error("Invalid clip length");
          remaining -= first.length;
          if (first.length) yield first;
          for await (const chunk of source) {
            if (chunk.length > remaining) throw new Error("Invalid clip length");
            remaining -= chunk.length;
            yield chunk;
          }
          if (remaining || await exited !== 0) throw new Error("Incomplete clip");
        } finally { abort(); }
      }
      const stream = Readable.from(chunks(), { objectMode:false });
      stream.once("close", abort);
      return stream;
    } catch (error) { abort(); throw error; }
  }
  return {
    inspect, inspectFiles, openClip,
    async probe(request, signal) {
      return (await inspect(request, signal)).identity;
    },
    async render(request, signal) {
      const key = request.identity;
      if (request.variant === "thumb" && cache.has(key)) {
        // A cache hit still opens and verifies the current file before returning any bytes.
        await run({ ...request, variant: "probe" }, signal);
        const bytes = cache.get(key);
        if (bytes) {
          cache.delete(key);
          cache.set(key, bytes);
          return bytes;
        }
      }
      const { bytes } = await run(request, signal);
      if (request.variant === "thumb") {
        cachedBytes -= cache.get(key)?.length ?? 0;
        cache.set(key, bytes);
        cachedBytes += bytes.length;
        while (cachedBytes > (16 << 20)) {
          const oldest = cache.keys().next().value;
          cachedBytes -= cache.get(oldest).length;
          cache.delete(oldest);
        }
      }
      return bytes;
    },
  };
}
