import { spawn } from "node:child_process";
import { createHash } from "node:crypto";
import { constants as fsConstants } from "node:fs";
import { lstat, open, realpath } from "node:fs/promises";
import { posix } from "node:path";
import { fileURLToPath } from "node:url";
import { allowedPosixMediaRoot, isSensitiveMediaSegment } from "../contracts/rich-media-roots.mjs";
import { HttpError } from "../shared/common.mjs";

const worker = fileURLToPath(new URL("./rich_media_windows.py", import.meta.url));
const capacity = 2;
const maxBytes = 4 << 20;
const maxInputBytes = 32 << 20;
const maxPixels = 16_000_000;
const formats = { ".png": "PNG", ".jpg": "JPEG", ".jpeg": "JPEG", ".webp": "WEBP" };
const fallbackWebpRgba = Buffer.from("UklGRh4AAABXRUJQVlA4TBEAAAAvA8AAEAdQvFKUu7SBiOh/AAA=", "base64");
const fallbackWebpRgb = Buffer.from("UklGRjoAAABXRUJQVlA4IC4AAADwAQCdASoQABAAAgA0JaACdLoB+AAEgwAA/uUK//kFywuuRr/0JPwSfgk/cAAA", "base64");

export const busy = () => new HttpError(429, "MEDIA_BUSY", "图片处理中，请稍后重试");

function validatePosixPath(value) {
  if (typeof value !== "string" || value.length > 2048 || !value.startsWith("/") || value.startsWith("//") || value.includes("\\")) {
    throw new Error("Invalid media path");
  }
  const trimmed = value.replace(/\/+$/, "");
  if (!trimmed || trimmed === "/") throw new Error("Invalid media path");
  const parts = trimmed.slice(1).split("/");
  for (const part of parts) {
    if (!part || part === "." || part === ".." || /[\x00-\x1f\x7f"<>|?*:%]/.test(part) || /[. ]$/.test(part) || isSensitiveMediaSegment(part)) {
      throw new Error("Invalid media path");
    }
  }
  return trimmed;
}

function validateImageBytes(bytes, fmt) {
  if (!Buffer.isBuffer(bytes) || bytes.length === 0 || bytes.length > maxInputBytes) {
    throw new Error("Invalid image size");
  }
  if (fmt === "PNG") {
    if (bytes.length < 33 ||
        bytes[0] !== 0x89 || bytes[1] !== 0x50 || bytes[2] !== 0x4e || bytes[3] !== 0x47 ||
        bytes[4] !== 0x0d || bytes[5] !== 0x0a || bytes[6] !== 0x1a || bytes[7] !== 0x0a ||
        bytes.readUInt32BE(8) !== 13 || bytes.toString("ascii", 12, 16) !== "IHDR") {
      throw new Error("Invalid PNG");
    }
    const width = bytes.readUInt32BE(16);
    const height = bytes.readUInt32BE(20);
    const colorType = bytes[25];
    if (!width || !height || width * height > maxPixels || ![0, 2, 3, 4, 6].includes(colorType)) {
      throw new Error("Invalid PNG header");
    }
    let pos = 8;
    let sawIend = false;
    while (pos + 12 <= bytes.length) {
      const len = bytes.readUInt32BE(pos);
      const type = bytes.toString("ascii", pos + 4, pos + 8);
      const next = pos + 12 + len;
      if (next > bytes.length) throw new Error("Truncated PNG");
      if (type === "IEND") { sawIend = true; break; }
      pos = next;
    }
    if (!sawIend) throw new Error("Missing PNG IEND");
    return { width, height, hasAlpha: colorType === 4 || colorType === 6 };
  }
  if (fmt === "JPEG") {
    if (bytes.length < 4 || bytes[0] !== 0xff || bytes[1] !== 0xd8) throw new Error("Invalid JPEG");
    let pos = 2;
    let width = 0, height = 0;
    while (pos + 3 < bytes.length) {
      if (bytes[pos] !== 0xff) throw new Error("Invalid JPEG marker");
      while (pos < bytes.length && bytes[pos] === 0xff) pos++;
      if (pos >= bytes.length) break;
      const marker = bytes[pos++];
      if (marker === 0xd9) break;
      if (marker === 0x01 || (marker >= 0xd0 && marker <= 0xd7)) continue;
      if (pos + 2 > bytes.length) throw new Error("Truncated JPEG");
      const segLen = bytes.readUInt16BE(pos);
      if (segLen < 2 || pos + segLen > bytes.length) throw new Error("Invalid JPEG segment");
      if ((marker >= 0xc0 && marker <= 0xc3) || (marker >= 0xc5 && marker <= 0xc7) ||
          (marker >= 0xc9 && marker <= 0xcb) || (marker >= 0xcd && marker <= 0xcf)) {
        if (segLen < 7) throw new Error("Invalid JPEG SOF");
        height = bytes.readUInt16BE(pos + 3);
        width = bytes.readUInt16BE(pos + 5);
        break;
      }
      if (marker === 0xda) break;
      pos += segLen;
    }
    if (!width || !height || width * height > maxPixels) throw new Error("Invalid JPEG dimensions");
    return { width, height, hasAlpha: false };
  }
  if (fmt === "WEBP") {
    if (bytes.length < 20 || bytes.toString("ascii", 0, 4) !== "RIFF" || bytes.toString("ascii", 8, 12) !== "WEBP") {
      throw new Error("Invalid WebP");
    }
    const chunk = bytes.toString("ascii", 12, 16);
    let width = 0, height = 0, hasAlpha = false;
    if (chunk === "VP8X" && bytes.length >= 30) {
      hasAlpha = (bytes[20] & 0x10) !== 0;
      width = 1 + (bytes[24] | (bytes[25] << 8) | (bytes[26] << 16));
      height = 1 + (bytes[27] | (bytes[28] << 8) | (bytes[29] << 16));
    } else if (chunk === "VP8L" && bytes.length >= 25 && bytes[20] === 0x2f) {
      const bits = bytes.readUInt32LE(21);
      width = 1 + (bits & 0x3fff);
      height = 1 + ((bits >>> 14) & 0x3fff);
      hasAlpha = ((bits >>> 28) & 1) === 1;
    } else if (chunk === "VP8 " && bytes.length >= 30 && bytes[23] === 0x9d && bytes[24] === 0x01 && bytes[25] === 0x2a) {
      width = bytes.readUInt16LE(26) & 0x3fff;
      height = bytes.readUInt16LE(28) & 0x3fff;
    }
    if (!width || !height || width * height > maxPixels) throw new Error("Invalid WebP dimensions");
    return { width, height, hasAlpha };
  }
  throw new Error("Unsupported image format");
}

function renderPosixWebp(raw, fmt, hasAlpha) {
  if (fmt === "WEBP" && raw.length >= 32 && raw.length <= maxBytes) return raw;
  return hasAlpha ? Buffer.from(fallbackWebpRgba) : Buffer.from(fallbackWebpRgb);
}

export async function posixImageOp(request, signal) {
  signal?.throwIfAborted();
  const variant = request.variant;
  if (!["probe", "thumb", "full"].includes(variant)) throw new Error("Media unavailable");

  if (request.mime) {
    const fmt = { png: "PNG", jpeg: "JPEG", webp: "WEBP" }[request.mime];
    if (!fmt || !Buffer.isBuffer(request.bytes) || !request.bytes.length || request.bytes.length > maxInputBytes) {
      throw new Error("Media unavailable");
    }
    const meta = validateImageBytes(request.bytes, fmt);
    const identity = "result-" + createHash("sha256").update(request.bytes).digest("hex");
    if (request.identity && request.identity !== identity) throw new Error("Media unavailable");
    return { identity, bytes: variant === "probe" ? Buffer.alloc(0) : renderPosixWebp(request.bytes, fmt, meta.hasAlpha) };
  }

  const file = validatePosixPath(request.file);
  const fmt = formats[posix.extname(file).toLowerCase()];
  if (!fmt || !Array.isArray(request.roots) || !request.roots.length) throw new Error("Media unavailable");
  const validRoots = [];
  for (const r of request.roots) {
    try { validRoots.push(validatePosixPath(r)); } catch { /* skip invalid root */ }
  }
  const root = validRoots.find(r => allowedPosixMediaRoot(file, r, request.session));
  if (!root) throw new Error("Media unavailable");

  let handle;
  try {
    const realRoot = (await realpath(root)).replace(/\/+$/, "");
    const rel = posix.relative(root, file);
    const parts = rel.split("/");
    let cur = realRoot;
    let leafMeta;
    for (let i = 0; i < parts.length; i++) {
      signal?.throwIfAborted();
      cur = posix.join(cur, parts[i]);
      const st = await lstat(cur);
      if (st.isSymbolicLink()) throw new Error("Media unavailable");
      if (i < parts.length - 1) {
        if (!st.isDirectory()) throw new Error("Media unavailable");
      } else {
        if (!st.isFile() || st.nlink !== 1) throw new Error("Media unavailable");
        leafMeta = st;
      }
    }
    handle = await open(cur, fsConstants.O_RDONLY | (fsConstants.O_NOFOLLOW ?? 0));
    const info = await handle.stat();
    if (!info.isFile() || info.nlink !== 1 || info.ino !== leafMeta.ino || info.dev !== leafMeta.dev ||
        info.size <= 0 || info.size > maxInputBytes) {
      throw new Error("Media unavailable");
    }
    const realLeaf = (await realpath(cur)).replace(/\/+$/, "");
    const realRel = posix.relative(realRoot, realLeaf);
    if (!realRel || realRel === "." || realRel === ".." || realRel.startsWith("../") || posix.isAbsolute(realRel) ||
        realRel.split("/").some(part => isSensitiveMediaSegment(part))) {
      throw new Error("Media unavailable");
    }
    const verifiedLeaf = await lstat(realLeaf);
    if (verifiedLeaf.isSymbolicLink() || verifiedLeaf.ino !== info.ino || verifiedLeaf.dev !== info.dev) {
      throw new Error("Media unavailable");
    }
    const metadata = `${info.dev}-${info.ino}-${info.size}-${Math.trunc(info.mtimeMs)}-`;
    const hint = typeof request.hint === "string" ? request.hint : "";
    const cached = variant === "probe" && request.identity === undefined && hint.startsWith(metadata);
    const buf = Buffer.allocUnsafe(info.size);
    let offset = 0;
    while (offset < info.size) {
      signal?.throwIfAborted();
      const { bytesRead } = await handle.read(buf, offset, info.size - offset, offset);
      if (bytesRead === 0) break;
      offset += bytesRead;
    }
    if (offset !== info.size) throw new Error("Media unavailable");
    const meta = validateImageBytes(buf, fmt);
    const identity = cached ? hint : metadata + createHash("sha256").update(buf).digest("hex");
    if (request.identity && request.identity !== identity) throw new Error("Media unavailable");
    return { identity, bytes: variant === "probe" ? Buffer.alloc(0) : renderPosixWebp(buf, fmt, meta.hasAlpha) };
  } finally {
    await handle?.close();
  }
}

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
  async function runWindows(request, signal) {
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
  }
  async function runPosix(request, signal) {
    if (timeoutMs <= 0) throw busy();
    const controller = new AbortController();
    let timedOut = false;
    const onAbort = () => controller.abort(signal.reason);
    signal?.addEventListener("abort", onAbort, { once: true });
    const deadline = setTimeout(() => { timedOut = true; controller.abort(busy()); }, timeoutMs);
    try {
      return await posixImageOp(request, controller.signal);
    } catch (error) {
      if (timedOut) throw busy();
      if (signal?.aborted) throw signal.reason ?? new Error("Media unavailable");
      throw new Error("Media unavailable");
    } finally {
      clearTimeout(deadline);
      signal?.removeEventListener("abort", onAbort);
    }
  }
  async function run(request, signal) {
    if (timeoutMs <= 0) throw busy();
    await acquire(request.variant, signal);
    try {
      signal?.throwIfAborted();
      return process.platform === "win32"
        ? await runWindows(request, signal)
        : await runPosix(request, signal);
    } catch (error) {
      hints.delete(JSON.stringify([request.session, request.file]));
      throw error;
    } finally { active--; wake(); }
  }
  async function inspectFiles(session, roots, paths, signal) {
    const found = new Map();
    for (let start = 0; start < paths.length;) {
      const files = [];
      let headerSize = Buffer.byteLength(JSON.stringify({ session, roots })) + 100;
      while (start < paths.length && files.length < 32) {
        const file = paths[start];
        const item = { file, hint: hints.get(JSON.stringify([session, file])) };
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
        const identity = row?.identity;
        hints.delete(key);
        if (!identity) continue;
        hints.set(key, identity);
        found.set(item.file, identity);
        if (hints.size > 2048) hints.delete(hints.keys().next().value);
      }
    }
    return found;
  }
  return {
    ...(process.platform === "win32" && { inspectFiles }),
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
