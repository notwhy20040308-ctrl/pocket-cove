import { createHash } from "node:crypto";
import { existsSync, watch } from "node:fs";
import { open, readFile } from "node:fs/promises";
import { basename, dirname, join, resolve } from "node:path";
import { pipeline } from "node:stream/promises";
import { matchesEtag } from "../http/json-response.mjs";
import { HttpError } from "../shared/common.mjs";

const digest = /^[a-f0-9]{64}$/;
const androidPackage = /^[a-z][a-z0-9_]*(?:\.[a-z][a-z0-9_]*)+$/;
const maxApkBytes = 200 * 1024 * 1024;
const missing = () => new HttpError(404, "APP_RELEASE_NOT_FOUND", "当前频道暂无可下载的安装包");

function matchesPackage(value, expected) {
  if (typeof value !== "string" || !androidPackage.test(value)) return false;
  return !expected || value === expected;
}

// Android verifies the signatures. Also refuse a misplaced stable grant or descriptor in the dev store.
function devPayload(envelope, expectedPackage) {
  if (!envelope?.signature || typeof envelope.payload !== "string") return;
  try {
    const value = JSON.parse(Buffer.from(envelope.payload, "base64url").toString("utf8"));
    if (value.channel === "dev" && matchesPackage(value.packageName, expectedPackage)) return value;
  } catch { /* An incomplete envelope is unavailable. */ }
}

function watchUiConfig(directory, invalidate) {
  const root = resolve(directory);
  let watcher, debounce, retry;
  let closed = false;
  function changed() {
    clearTimeout(debounce);
    if (!closed) debounce = setTimeout(invalidate, 15);
  }
  function attach() {
    if (closed) return;
    watcher?.close();
    let target = root, entry = "ui-config.json";
    let missing;
    for (;;) {
      try {
        watcher = watch(target, { persistent: false }, (event, name) => {
          const directoryRenamed = target === root && event === "rename" && name === basename(target);
          if (!name || name === entry || directoryRenamed) {
            if (target !== root || directoryRenamed) attach();
            changed();
          }
        });
        break;
      } catch (error) {
        const parent = dirname(target);
        if (parent === target || !["ENOENT", "ENOTDIR"].includes(error.code)) {
          retry = setTimeout(() => { if (attach()) changed(); }, 2000);
          retry.unref();
          return;
        }
        missing = error.code === "ENOENT" ? target : undefined;
        entry = basename(target);
        target = parent;
      }
    }
    watcher.on("error", () => { attach(); changed(); });
    // A first publish can create a missing channel while we install its parent watcher.
    if (missing && existsSync(missing)) return attach();
    return true;
  }
  attach();
  return () => {
    closed = true;
    watcher?.close();
    clearTimeout(debounce);
    clearTimeout(retry);
  };
}

export function appReleases(directory, channel = "stable", expectedPackage) {
  if (!directory) return;
  const suffix = channel === "dev" ? "?channel=dev" : "";
  let current;
  let nextPoll = 0;
  let currentUiConfig;
  let stopWatching;
  const listeners = new Set();
  function deliver(listener, snapshot) {
    snapshot.then(value => {
      if (value && currentUiConfig === snapshot && listeners.has(listener)) listener(value);
    });
  }
  function invalidate() {
    currentUiConfig = readUiConfig();
    for (const listener of listeners) deliver(listener, currentUiConfig);
  }
  function stop() {
    stopWatching?.();
    stopWatching = undefined;
    currentUiConfig = undefined;
    listeners.clear();
  }
  async function readUiConfig() {
    try {
      const value = JSON.parse(await readFile(join(directory, "ui-config.json"), "utf8"));
      if ((value?.channel ?? "stable") === channel && value?.schema === 1 && Number.isSafeInteger(value.revision) && value.revision > 0
        && value.grant?.payload && value.grant?.signature
        && value.config?.payload && value.config?.signature
        && (channel !== "dev" || (devPayload(value.grant, expectedPackage) && devPayload(value.config, expectedPackage)?.revision === value.revision))) {
        return value;
      }
    } catch (error) {
      if (error.code !== "ENOENT") { /* ignore transient or invalid file */ }
    }
    return undefined;
  }
  async function record(versionCode) {
    const path = versionCode ? join(directory, versionCode + ".json") : join(directory, "current.json");
    let value;
    try { value = JSON.parse(await readFile(path, "utf8")); }
    catch (error) { if (error.code === "ENOENT") throw missing(); throw error; }
    if (channel === "dev") {
      const signed = devPayload(value.signedUpdate?.release, expectedPackage);
      const fields = ["versionCode", "versionName", "bytes", "sha256", "signerSha256", "publishedAt"];
      if (!devPayload(value.signedUpdate?.grant, expectedPackage) || !signed || fields.some(key => signed[key] !== value[key]) ||
          signed.downloadPath !== "/api/app/updates/" + value.versionCode + "/apk" + suffix) {
        throw new HttpError(503, "APP_RELEASE_INVALID", "开发频道安装包与签名清单不一致");
      }
    }
    if ((value.channel ?? "stable") !== channel
      || !matchesPackage(value.packageName, expectedPackage) || !Number.isSafeInteger(value.versionCode) || value.versionCode <= 0
      || (versionCode && String(value.versionCode) !== versionCode)
      || !Number.isSafeInteger(value.bytes) || value.bytes < 1 || value.bytes > maxApkBytes || !digest.test(value.sha256)
      || !digest.test(value.signerSha256) || typeof value.versionName !== "string" || typeof value.publishedAt !== "string") {
      throw new HttpError(503, "APP_RELEASE_INVALID", "安装包发布记录校验失败");
    }
    return value;
  }

  async function manifest(versionCode, configForManifest = readUiConfig) {
    const value = await record(versionCode);
    const uiConfig = versionCode ? undefined : await configForManifest();
    const { packageName, versionName, bytes, sha256, signerSha256, publishedAt } = value;
    return {
      packageName, versionName, versionCode: value.versionCode, bytes, sha256, signerSha256, publishedAt,
      downloadPath: "/api/app/updates/" + value.versionCode + "/apk" + suffix,
      ...(channel === "dev" ? { channel } : {}),
      ...(value.signedUpdate ? { signedUpdate: value.signedUpdate } : {}),
      ...(uiConfig ? { uiConfig } : {})
    };
  }

  return {
    manifest,
    uiConfig: readUiConfig,
    subscribeUiConfig(listener) {
      stopWatching ??= watchUiConfig(directory, invalidate);
      listeners.add(listener);
      currentUiConfig ??= readUiConfig();
      deliver(listener, currentUiConfig);
      return () => {
        if (listeners.delete(listener) && !listeners.size) stop();
      };
    },
    close: stop,
    announcement() {
      if (Date.now() >= nextPoll) {
        nextPoll = Date.now() + 2000;
        current = manifest(undefined, () => currentUiConfig ?? readUiConfig()).catch(() => undefined);
      }
      return current;
    },
    async downloadTheme(hash, req, res) {
      const file = await open(join(directory, "themes", "objects", hash + ".json"), "r").catch(error => {
        if (error.code === "ENOENT") throw new HttpError(404, "THEME_NOT_FOUND", "本频道没有这份主题文件");
        throw error;
      });
      try {
        const info = await file.stat();
        if (!info.isFile() || info.size < 1 || info.size > 65536)
          throw new HttpError(503, "THEME_INVALID", "主题文件大小与发布记录不符");
        const bytes = Buffer.alloc(info.size);
        const { bytesRead } = await file.read(bytes, 0, bytes.length, 0);
        if (bytesRead !== info.size || createHash("sha256").update(bytes).digest("hex") !== hash)
          throw new HttpError(503, "THEME_INVALID", "主题文件与发布摘要不符");
        const etag = '"' + hash + '"';
        const headers = { etag, "cache-control": "private, max-age=31536000, immutable",
          "content-type": "application/json; charset=utf-8", "x-content-type-options": "nosniff" };
        if (matchesEtag(req.headers["if-none-match"], etag)) res.writeHead(304, headers).end();
        else res.writeHead(200, { ...headers, "content-length": bytes.length }).end(bytes);
      } finally { await file.close(); }
    },
    async download(versionCode, req, res, deltaHash) {
      const release = await record(versionCode);
      const delta = digest.test(deltaHash ?? "") && Array.isArray(release.deltas)
        ? release.deltas.find((item) => item?.sha256 === deltaHash) : undefined;
      if (deltaHash && (!delta || !Number.isSafeInteger(delta.bytes) || delta.bytes < 1 || delta.bytes >= release.bytes))
        throw missing();
      const artifact = delta || release;
      const filename = delta ? versionCode + "." + deltaHash + ".bsdiff" : versionCode + ".apk";
      const file = await open(join(directory, filename), "r")
        .catch((error) => { if (error.code === "ENOENT") throw missing(); throw error; });
      try {
        const info = await file.stat();
        if (!info.isFile() || info.size !== artifact.bytes) {
          throw new HttpError(503, "APP_RELEASE_INVALID", "安装包大小与发布记录不符");
        }
        const etag = '"' + artifact.sha256 + '"';
        const headers = {
          "content-type": delta ? "application/octet-stream" : "application/vnd.android.package-archive", "accept-ranges": "bytes",
          "cache-control": "private, no-store", etag, "x-content-type-options": "nosniff"
        };
        if (matchesEtag(req.headers["if-none-match"], etag)) {
          res.writeHead(304, headers).end();
          return;
        }
        const range = req.headers.range && (!req.headers["if-range"] || req.headers["if-range"] === etag)
          ? req.headers.range : undefined;
        const match = range && /^bytes=(\d+)-(\d*)$/.exec(range);
        const start = match ? Number(match[1]) : 0;
        const end = match?.[2] ? Math.min(Number(match[2]), info.size - 1) : info.size - 1;
        if ((range && !match) || !Number.isSafeInteger(start) || start > end) {
          res.writeHead(416, { ...headers, "content-range": "bytes */" + info.size }).end();
          return;
        }
        if (match) headers["content-range"] = `bytes ${start}-${end}/${info.size}`;
        headers["content-length"] = end - start + 1;
        res.writeHead(match ? 206 : 200, headers);
        if (req.method === "HEAD") res.end();
        else await pipeline(file.createReadStream({ start, end, autoClose: false }), res);
      } finally { await file.close(); }
    },
  };
}
