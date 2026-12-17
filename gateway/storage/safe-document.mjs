import { spawn } from "node:child_process";
import { accessSync, constants as fsConstants, lstatSync } from "node:fs";
import { lstat, open, realpath, stat } from "node:fs/promises";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { isForbiddenDocumentSegment } from "../contracts/document-roots.mjs";
import { HttpError, sha } from "../shared/common.mjs";

const workerScript = fileURLToPath(new URL("./safe_document_windows.py", import.meta.url));
const capacity = 4;
const maxQueue = 16;
const queueTimeoutMs = 2500;
const defaultMaxRead = 131072 + 8192;
const defaultIdleMs = 25000;
const maxHeaderBytes = 4096;

const busy = () => new HttpError(429, "DOCUMENT_BUSY", "文档读取繁忙，请稍后重试");
const forbidden = () => new HttpError(403, "DOCUMENT_FORBIDDEN", "当前会话未开放该文档预览");
const outsideRoot = () => new HttpError(403, "DOCUMENT_OUTSIDE_ROOT", "该文件不在网关允许预览的文档目录范围内");
const fileMissing = () => new HttpError(404, "DOCUMENT_FILE_MISSING", "文件不存在（可能尚未生成、已删除或只是示例路径）");
const unavailable = () => new HttpError(503, "DOCUMENT_READER_UNAVAILABLE", "本机文档读取暂不可用");

function regularFileExists(file) {
  if (typeof file !== "string" || !file || file.includes("\0")) return false;
  try {
    const st = lstatSync(file);
    if (st.isSymbolicLink() || !st.isFile()) return false;
    accessSync(file, fsConstants.R_OK);
    return true;
  } catch {
    return false;
  }
}

function stripTrailingSep(value, sep) {
  if (typeof value !== "string") return "";
  let out = value;
  while (out.length > 1 && out.endsWith(sep)) out = out.slice(0, -1);
  return out;
}

function isFilesystemRoot(value, sep) {
  return !value || value === sep || /^[A-Za-z]:[\\/]?$/.test(value);
}

/**
 * Component-by-component no-symlink document reader rooted in verified `realpath(root)`.
 * Fails closed whenever `roots` is empty, any ancestor or leaf is a symlink, any path segment
 * is forbidden, or the opened file descriptor's inode/realpath escapes `realpath(root)`.
 */
export async function posixReadDocument(
  { op = "read", file, roots, maxBytes = defaultMaxRead, topLevelOnly = false },
  signal,
  { fsOps = { lstat, open, realpath, stat }, pathMod = path } = {},
) {
  signal?.throwIfAborted();
  if (typeof file !== "string" || !file || file.includes("\0") || !Array.isArray(roots) || !roots.length) {
    throw forbidden();
  }
  const sep = pathMod.sep;
  const resolvedRoots = [];
  for (const rawRoot of roots) {
    if (typeof rawRoot !== "string" || !rawRoot || rawRoot.includes("\0")) continue;
    try {
      const realRoot = stripTrailingSep(await fsOps.realpath(rawRoot), sep);
      if (isFilesystemRoot(realRoot, sep)) continue;
      const rootInfo = await fsOps.stat(realRoot);
      if (!rootInfo.isDirectory()) continue;
      const lexRoot = stripTrailingSep(pathMod.resolve(rawRoot), sep);
      resolvedRoots.push({ lexRoot, realRoot });
    } catch {
      continue;
    }
  }
  if (!resolvedRoots.length) throw forbidden();

  const normalizedFile = stripTrailingSep(pathMod.resolve(file), sep);
  let matched;
  for (const entry of resolvedRoots) {
    for (const base of [entry.lexRoot, entry.realRoot]) {
      const rel = pathMod.relative(base, normalizedFile);
      if (!rel || rel === "." || rel === ".." || rel.startsWith(".." + sep) || pathMod.isAbsolute(rel)) {
        continue;
      }
      const parts = rel.split(sep);
      if (!parts.length || parts.some((part) => isForbiddenDocumentSegment(part))) {
        throw forbidden();
      }
      if (topLevelOnly && parts.length !== 1) {
        throw outsideRoot();
      }
      matched = { realRoot: entry.realRoot, parts };
      break;
    }
    if (matched) break;
  }
  if (!matched) throw outsideRoot();

  let handle;
  try {
    let cur = matched.realRoot;
    let leafMeta;
    for (let i = 0; i < matched.parts.length; i++) {
      signal?.throwIfAborted();
      const part = matched.parts[i];
      if (isForbiddenDocumentSegment(part)) throw forbidden();
      cur = pathMod.join(cur, part);
      const st = await fsOps.lstat(cur);
      if (st.isSymbolicLink()) throw outsideRoot();
      if (i < matched.parts.length - 1) {
        if (!st.isDirectory()) throw fileMissing();
      } else {
        if (!st.isFile() || st.nlink !== 1) throw forbidden();
        leafMeta = st;
      }
    }

    const flags = fsConstants.O_RDONLY | (fsConstants.O_NOFOLLOW ?? 0);
    handle = await fsOps.open(cur, flags);
    const info = await handle.stat();
    if (!info.isFile() || info.nlink !== 1 || info.ino !== leafMeta.ino || info.dev !== leafMeta.dev) {
      throw forbidden();
    }

    // Re-verify realpath containment and inode identity after opening the descriptor.
    const realLeaf = stripTrailingSep(await fsOps.realpath(cur), sep);
    const realRel = pathMod.relative(matched.realRoot, realLeaf);
    if (
      !realRel ||
      realRel === "." ||
      realRel === ".." ||
      realRel.startsWith(".." + sep) ||
      pathMod.isAbsolute(realRel) ||
      (topLevelOnly && realRel.split(sep).length !== 1) ||
      realRel.split(sep).some((part) => isForbiddenDocumentSegment(part))
    ) {
      throw outsideRoot();
    }
    const verifiedLeaf = await fsOps.lstat(realLeaf);
    if (verifiedLeaf.isSymbolicLink() || verifiedLeaf.ino !== info.ino || verifiedLeaf.dev !== info.dev) {
      throw outsideRoot();
    }

    const mtimeMs = Math.trunc(info.mtimeMs);
    if (op === "probe") {
      return {
        handleIdentity: null,
        mtimeMs,
        fileSize: info.size,
      };
    }
    const buf = Buffer.allocUnsafe(maxBytes + 1);
    const { bytesRead } = await handle.read(buf, 0, maxBytes + 1, 0);
    const hasMore = bytesRead > maxBytes;
    const bytes = buf.subarray(0, hasMore ? maxBytes : bytesRead);
    const identity = `${info.dev}-${info.ino}-${info.size}-${mtimeMs}-${sha(bytes)}`;
    return {
      notModified: false,
      handleIdentity: null,
      bytes,
      hasMore,
      mtimeMs,
      fileSize: info.size,
      identity,
    };
  } catch (error) {
    if (error instanceof HttpError) throw error;
    if (error?.code === "ENOENT" || error?.code === "ENOTDIR") throw fileMissing();
    throw forbidden();
  } finally {
    await handle?.close();
  }
}

async function posixFallback(request, signal) {
  return posixReadDocument(request, signal);
}

export function documentStorage({
  python = process.env.AGENT_POCKET_PYTHON || process.env.AGENT_POCKET_MEDIA_PYTHON || "python",
  timeoutMs = 6000,
  idleMs = defaultIdleMs,
} = {}) {
  let active = 0;
  let closed = false;
  const queue = [];
  const idlePool = [];
  const liveWorkers = new Set();

  function wake() {
    while (!closed && active < capacity && queue.length) {
      queue.shift().start();
    }
  }

  async function acquire(signal) {
    signal?.throwIfAborted();
    if (closed) throw unavailable();
    if (active < capacity) {
      active++;
      return;
    }
    if (queue.length >= maxQueue) throw busy();
    await new Promise((resolve, reject) => {
      const entry = {
        start() {
          active++;
          clearTimeout(timeout);
          signal?.removeEventListener("abort", abort);
          resolve();
        },
        fail(error) {
          clearTimeout(timeout);
          signal?.removeEventListener("abort", abort);
          reject(error);
        },
      };
      function cancel(error) {
        const index = queue.indexOf(entry);
        if (index >= 0) queue.splice(index, 1);
        entry.fail(error);
      }
      const abort = () => cancel(signal.reason);
      const timeout = setTimeout(() => cancel(busy()), queueTimeoutMs);
      signal?.addEventListener("abort", abort, { once: true });
      queue.push(entry);
    });
  }

  function spawnWorker() {
    const idleSec = Math.max(2, Math.ceil(idleMs / 1000));
    const proc = spawn(
      python,
      ["-I", "-B", "-X", "utf8", workerScript, "--worker", "--idle-sec", String(idleSec)],
      {
        windowsHide: true,
        stdio: ["pipe", "pipe", "ignore"],
      }
    );
    proc.unref();
    proc.stdin?.unref?.();
    proc.stdout?.unref?.();

    const worker = {
      proc,
      dead: false,
      idleTimer: null,
      pending: null,
      clearIdle() {
        if (worker.idleTimer) {
          clearTimeout(worker.idleTimer);
          worker.idleTimer = null;
        }
      },
      destroy(error) {
        if (worker.dead) return;
        worker.dead = true;
        worker.clearIdle();
        liveWorkers.delete(worker);
        const idx = idlePool.indexOf(worker);
        if (idx >= 0) idlePool.splice(idx, 1);
        const pending = worker.pending;
        worker.pending = null;
        if (pending) {
          clearTimeout(pending.deadline);
          pending.signal?.removeEventListener("abort", pending.onAbort);
          pending.reject(error ?? forbidden());
        }
        try {
          proc.stdin?.end();
        } catch {}
        try {
          proc.kill();
        } catch {}
      },
      armIdle() {
        worker.clearIdle();
        if (worker.dead || closed) return;
        worker.idleTimer = setTimeout(() => worker.destroy(), idleMs);
        worker.idleTimer.unref();
      },
    };

    liveWorkers.add(worker);

    proc.stdin.on("error", () => {
      if (worker.pending) worker.destroy(forbidden());
      else worker.destroy();
    });

    proc.on("error", () => {
      worker.destroy(unavailable());
    });

    proc.on("close", () => {
      const pending = worker.pending;
      if (pending) {
        const err = pending.timedOut ? busy() : pending.signal?.aborted ? pending.signal.reason : forbidden();
        worker.destroy(err);
      } else {
        worker.destroy();
      }
    });

    proc.stdout.on("data", (chunk) => {
      const pending = worker.pending;
      if (!pending) {
        worker.destroy();
        return;
      }
      pending.chunks.push(chunk);
      pending.totalBytes += chunk.length;
      if (pending.totalBytes > pending.wireCap) {
        worker.destroy(forbidden());
        return;
      }

      if (!pending.header) {
        const combined = pending.chunks.length === 1 ? pending.chunks[0] : Buffer.concat(pending.chunks, pending.totalBytes);
        const nl = combined.indexOf(10);
        if (nl < 0) {
          if (combined.length > maxHeaderBytes) worker.destroy(forbidden());
          return;
        }
        if (nl > maxHeaderBytes) {
          worker.destroy(forbidden());
          return;
        }
        let header;
        try {
          header = JSON.parse(combined.toString("ascii", 0, nl));
        } catch {
          worker.destroy(forbidden());
          return;
        }
        if (!header || typeof header !== "object") {
          worker.destroy(forbidden());
          return;
        }
        const readBytes = header.ok === true ? header.readBytes : 0;
        if (!Number.isSafeInteger(readBytes) || readBytes < 0 || readBytes > pending.maxBytes) {
          worker.destroy(forbidden());
          return;
        }
        pending.header = header;
        pending.bodyStart = nl + 1;
        pending.expectedTotal = nl + 1 + readBytes;
        pending.chunks = [combined];
      }

      if (pending.totalBytes > pending.expectedTotal) {
        worker.destroy(forbidden());
        return;
      }

      if (pending.totalBytes === pending.expectedTotal) {
        const combined = pending.chunks.length === 1 ? pending.chunks[0] : Buffer.concat(pending.chunks, pending.totalBytes);
        const header = pending.header;
        const bytes = combined.subarray(pending.bodyStart, pending.expectedTotal);

        worker.pending = null;
        clearTimeout(pending.deadline);
        pending.signal?.removeEventListener("abort", pending.onAbort);

        if (header.ok !== true) {
          if (header.code === "NOT_FOUND") {
            pending.reject(fileMissing());
          } else if (header.reason === "outside_roots" || header.reason === "reparse_point") {
            pending.reject(outsideRoot());
          } else {
            pending.reject(forbidden());
          }
          return;
        }
        if (pending.op === "probe") {
          pending.resolve({
            handleIdentity: typeof header.handleIdentity === "string" ? header.handleIdentity : null,
            mtimeMs: Number.isSafeInteger(header.mtimeMs) ? header.mtimeMs : 0,
            fileSize: Number.isSafeInteger(header.fileSize) ? header.fileSize : 0,
          });
          return;
        }
        if (header.notModified === true) {
          pending.resolve({
            notModified: true,
            handleIdentity: typeof header.handleIdentity === "string" ? header.handleIdentity : null,
            mtimeMs: Number.isSafeInteger(header.mtimeMs) ? header.mtimeMs : 0,
            fileSize: Number.isSafeInteger(header.fileSize) ? header.fileSize : 0,
          });
          return;
        }
        if (typeof header.identity !== "string" || bytes.length !== header.readBytes) {
          pending.reject(forbidden());
          return;
        }
        pending.resolve({
          notModified: false,
          handleIdentity: typeof header.handleIdentity === "string" ? header.handleIdentity : null,
          bytes,
          hasMore: header.hasMore === true,
          mtimeMs: Number.isSafeInteger(header.mtimeMs) ? header.mtimeMs : 0,
          fileSize: Number.isSafeInteger(header.fileSize) ? header.fileSize : bytes.length,
          identity: header.identity,
        });
      }
    });

    return worker;
  }

  function checkoutWorker() {
    while (idlePool.length) {
      const worker = idlePool.pop();
      worker.clearIdle();
      if (!worker.dead && worker.proc.exitCode === null && !worker.proc.killed) {
        return worker;
      }
    }
    return spawnWorker();
  }

  function releaseWorker(worker) {
    if (!worker || worker.dead) return;
    if (closed || worker.proc.exitCode !== null || worker.proc.killed || idlePool.length >= capacity) {
      worker.destroy();
      return;
    }
    worker.armIdle();
    idlePool.push(worker);
  }

  async function runWindows({ op = "read", file, roots, maxBytes = defaultMaxRead, ifHandleIdentity, topLevelOnly = false, allowHtmlAsset = false }, signal) {
    await acquire(signal);
    let worker;
    let shouldReuse = false;
    try {
      signal?.throwIfAborted();
      if (closed) throw unavailable();
      worker = checkoutWorker();
      const result = await new Promise((resolve, reject) => {
        const pending = {
          op,
          maxBytes: op === "probe" ? 0 : maxBytes,
          wireCap: (op === "probe" ? 0 : maxBytes) + maxHeaderBytes + 64,
          chunks: [],
          totalBytes: 0,
          header: null,
          bodyStart: 0,
          expectedTotal: 0,
          timedOut: false,
          signal,
          resolve,
          reject,
          deadline: null,
          onAbort: null,
        };
        pending.onAbort = () => worker.destroy(signal.reason);
        signal?.addEventListener("abort", pending.onAbort, { once: true });
        pending.deadline = setTimeout(() => {
          pending.timedOut = true;
          worker.destroy(busy());
        }, timeoutMs);

        worker.pending = pending;
        const payload = op === "probe"
          ? { op: "probe", file, roots, ...(topLevelOnly ? { topLevelOnly: true } : {}) }
          : {
              op: "read",
              file,
              roots,
              maxBytes,
              ...(topLevelOnly ? { topLevelOnly: true } : {}),
              ...(allowHtmlAsset ? { allowHtmlAsset: true } : {}),
              ...(typeof ifHandleIdentity === "string" && ifHandleIdentity ? { ifHandleIdentity } : {}),
            };
        try {
          worker.proc.stdin.write(JSON.stringify(payload) + "\n");
        } catch {
          worker.destroy(forbidden());
        }
      });
      shouldReuse = !worker.dead;
      return result;
    } catch (error) {
      // Access rejections (403/404) come from a healthy protocol exchange; keep the worker warm.
      if (worker && !worker.dead && error instanceof HttpError && (error.status === 403 || error.status === 404)) {
        shouldReuse = true;
      } else if (worker && !worker.dead) {
        worker.destroy(error);
      }
      throw error;
    } finally {
      if (shouldReuse) releaseWorker(worker);
      else worker?.destroy();
      active--;
      wake();
    }
  }

  function close() {
    closed = true;
    while (queue.length) {
      queue.shift().fail(unavailable());
    }
    for (const worker of [...liveWorkers]) {
      worker.destroy(unavailable());
    }
    idlePool.length = 0;
  }

  return {
    read(request, signal) {
      return process.platform === "win32"
        ? runWindows({ ...request, op: "read" }, signal)
        : posixFallback({ ...request, op: "read" }, signal);
    },
    probe(request, signal) {
      return process.platform === "win32"
        ? runWindows({ ...request, op: "probe" }, signal)
        : posixFallback({ ...request, op: "probe" }, signal);
    },
    exists: regularFileExists,
    close,
  };
}
