import { spawn } from "node:child_process";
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
          if (size > maxBytes + 512) abort();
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
            const { identity, size: length } = JSON.parse(response.toString("ascii", 0, newline));
            const bytes = response.subarray(newline + 1);
            if (typeof identity !== "string" || bytes.length !== length) throw Error();
            resolve({ identity, bytes });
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
  return {
    async probe(request, signal) {
      if (request.bytes) return (await run({ ...request, variant:"probe" }, signal)).identity;
      const key = JSON.stringify([request.session, request.file]);
      const { identity } = await run({ ...request, hint: hints.get(key), variant: "probe" }, signal);
      hints.delete(key);
      hints.set(key, identity);
      if (hints.size > 2048) hints.delete(hints.keys().next().value);
      return identity;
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
