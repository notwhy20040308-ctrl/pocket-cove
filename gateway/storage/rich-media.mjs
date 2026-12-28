import { spawn } from "node:child_process";
import { createHash, randomBytes } from "node:crypto";
import { createReadStream } from "node:fs";
import { mkdir, readdir, rename, stat, unlink, utimes } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { Readable } from "node:stream";
import { fileURLToPath } from "node:url";
import { HttpError } from "../shared/common.mjs";

const worker = fileURLToPath(new URL("./rich_media_windows.py", import.meta.url));
const capacity = 2;
const maxBytes = 4 << 20;
const clipPreviewProfile = "m720-v1";
const clipPreviewMaxBytes = 24 << 20;
export const busy = () => new HttpError(429, "MEDIA_BUSY", "图片处理中，请稍后重试");

export function imageStorage({
  python = process.env.AGENT_POCKET_MEDIA_PYTHON || "python",
  timeoutMs = 8000,
  transcodeTimeoutMs = 60000,
  previewCacheDir = join(tmpdir(), "agent-pocket-rich-media-previews"),
  previewCacheMaxBytes = 512 << 20,
} = {}) {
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
  const inFlightTranscodes = new Map();
  let previewDirReady;
  let cachedBytes = 0;
  async function ensurePreviewDir() {
    previewDirReady ??= (async () => {
      await mkdir(previewCacheDir, { recursive: true });
      const entries = await readdir(previewCacheDir).catch(() => []);
      await Promise.all(entries.filter(n => n.endsWith(".part")).map(n => unlink(join(previewCacheDir, n)).catch(() => {})));
    })();
    return previewDirReady;
  }
  async function prunePreviewCache() {
    const entries = await readdir(previewCacheDir).catch(() => []);
    const files = [];
    let total = 0;
    for (const name of entries) {
      if (!name.endsWith(".mp4")) continue;
      const full = join(previewCacheDir, name);
      const info = await stat(full).catch(() => null);
      if (!info?.isFile()) continue;
      total += info.size;
      files.push({ full, size: info.size, mtimeMs: info.mtimeMs });
    }
    if (total <= previewCacheMaxBytes) return;
    files.sort((a, b) => a.mtimeMs - b.mtimeMs);
    for (const item of files) {
      if (total <= previewCacheMaxBytes) break;
      await unlink(item.full).catch(() => {});
      total -= item.size;
    }
  }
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
        const limitMs = request.variant === "transcode-clip" ? transcodeTimeoutMs : timeoutMs;
        const deadline = setTimeout(() => { timedOut = true; abort(); }, limitMs);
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
  async function inspectFiles(session, roots, paths, signal, { documentMedia = false } = {}) {
    const found = new Map();
    if (!paths.length) return found;
    const stats = await Promise.all(paths.map((file) => stat(file).then((info) => (info.isFile() ? file : null), () => null)));
    const existing = stats.filter(Boolean);
    if (!existing.length) return found;
    for (let start = 0; start < existing.length;) {
      const files = [];
      let headerSize = Buffer.byteLength(JSON.stringify({ session, roots, ...(documentMedia ? { document_media: true } : {}) })) + 100;
      while (start < existing.length && files.length < 32) {
        const file = existing[start];
        const item = { file, hint: hints.get(JSON.stringify([session, file]))?.identity };
        const size = Buffer.byteLength(JSON.stringify(item)) + 1;
        if (headerSize + size >= 65000 && files.length) break;
        start++;
        if (headerSize + size >= 65000) continue;
        files.push(item);
        headerSize += size;
      }
      if (!files.length) continue;
      const { bytes } = await run({ session, roots, files, variant: "probe-files", ...(documentMedia ? { document_media: true } : {}) }, signal);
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
  async function inspectInlineBatch(session, roots, entries, signal) {
    const found = new Map();
    if (!Array.isArray(entries) || !entries.length) return found;
    const maxBatchPayloadBytes = 16 << 20;
    const failedEntries = [];
    for (let start = 0; start < entries.length;) {
      signal?.throwIfAborted();
      const batchEntries = [];
      const items = [];
      const buffers = [];
      let headerSize = Buffer.byteLength(JSON.stringify({ session, roots, variant: "probe-inline", items: [] })) + 100;
      let payloadBytes = 0;
      while (start < entries.length) {
        const entry = entries[start];
        const size = entry.bytes.length;
        const meta = { mime: entry.mime, identity: entry.identity, size };
        const metaLen = Buffer.byteLength(JSON.stringify(meta)) + 1;
        if (items.length && (headerSize + metaLen >= 65000 || payloadBytes + size > maxBatchPayloadBytes)) {
          break;
        }
        start++;
        if (headerSize + metaLen >= 65000) continue;
        batchEntries.push(entry);
        items.push(meta);
        buffers.push(entry.bytes);
        headerSize += metaLen;
        payloadBytes += size;
      }
      if (!items.length) continue;
      try {
        const { bytes } = await run(
          { session, roots, items, variant: "probe-inline", bytes: Buffer.concat(buffers) },
          signal
        );
        const results = JSON.parse(bytes.toString("utf8"));
        if (!Array.isArray(results) || results.length !== items.length) {
          throw new Error("Incomplete probe-inline batch");
        }
        for (const [index, item] of items.entries()) {
          const row = results[index];
          const { identity, size, peakBytes, ...details } = row ?? {};
          if (!details.variants || !identity || identity !== item.identity) continue;
          found.set(item.identity, { identity, ...details });
        }
      } catch (error) {
        if (signal?.aborted) throw error;
        failedEntries.push(...batchEntries);
      }
    }
    let incomplete = false;
    if (failedEntries.length) {
      let cursor = 0;
      const workers = Array.from({ length: Math.min(2, failedEntries.length) }, async () => {
        while (cursor < failedEntries.length) {
          if (signal?.aborted) {
            incomplete = true;
            throw signal.reason;
          }
          const entry = failedEntries[cursor++];
          try {
            const hit = await inspect(
              { session, roots, mime: entry.mime, bytes: entry.bytes, identity: entry.identity },
              signal
            );
            if (hit && hit.identity === entry.identity) {
              found.set(entry.identity, hit);
            }
          } catch (error) {
            if (signal?.aborted) {
              incomplete = true;
              throw error;
            }
            incomplete = true;
          }
        }
      });
      await Promise.all(workers);
    }
    if (incomplete) found.incomplete = true;
    return found;
  }
  async function openStream(request, signal, variant = "clip") {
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
    proc.stdin.end(JSON.stringify({ ...request, variant }) + "\n");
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
  const openClip = (request, signal) => openStream(request, signal, "clip");
  const openAudio = (request, signal) => openStream(request, signal, "audio");
  async function prepareClip(request, signal) {
    signal?.throwIfAborted();
    await ensurePreviewDir();
    const keyHash = createHash("sha256").update(clipPreviewProfile + "\0" + request.identity).digest("hex");
    const target = join(previewCacheDir, keyHash + ".mp4");
    const cached = await stat(target).catch(() => null);
    if (cached?.isFile() && cached.size > 0 && cached.size <= clipPreviewMaxBytes) {
      // Always verify live source handle + identity before serving cached preview bytes.
      await run({ ...request, variant: "probe" }, signal);
      const now = new Date();
      await utimes(target, now, now).catch(() => {});
      return { file: target, size: cached.size, profile: clipPreviewProfile };
    }
    let job = inFlightTranscodes.get(keyHash);
    if (!job) {
      const part = join(previewCacheDir, `${keyHash}.${randomBytes(6).toString("hex")}.part`);
      job = (async () => {
        try {
          await run({ ...request, variant: "transcode-clip", output_file: part });
          const built = await stat(part);
          if (!built.isFile() || built.size <= 0 || built.size > clipPreviewMaxBytes) {
            throw new Error("Invalid transcoded clip size");
          }
          await rename(part, target);
          await prunePreviewCache().catch(() => {});
          return { file: target, size: built.size, profile: clipPreviewProfile };
        } catch (error) {
          await unlink(part).catch(() => {});
          throw error;
        } finally {
          inFlightTranscodes.delete(keyHash);
        }
      })();
      inFlightTranscodes.set(keyHash, job);
    }
    if (!signal) return job;
    return await new Promise((resolve, reject) => {
      if (signal.aborted) return reject(signal.reason);
      const onAbort = () => reject(signal.reason);
      signal.addEventListener("abort", onAbort, { once: true });
      job.then(
        value => { signal.removeEventListener("abort", onAbort); resolve(value); },
        err => { signal.removeEventListener("abort", onAbort); reject(err); },
      );
    });
  }
  function openPreparedClip(file, start, end) {
    return createReadStream(file, { start, end });
  }
  return {
    inspect, inspectFiles, inspectInlineBatch, openClip, openAudio, prepareClip, openPreparedClip,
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
