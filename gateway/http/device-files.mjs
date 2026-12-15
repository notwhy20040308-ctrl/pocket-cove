import { lstat, readdir, realpath, stat } from "node:fs/promises";
import path, { basename, join, posix, win32 } from "node:path";
import { isForbiddenDocumentSegment, normalizeDocumentPath, workspaceProject } from "../contracts/document-roots.mjs";
import { deviceFilesPath } from "../contracts/mobile-routes.mjs";
import { HttpError, sha } from "../shared/common.mjs";
import { posixReadDocument } from "../storage/safe-document.mjs";
import { json } from "./json-response.mjs";

export const MAX_PREVIEW_BYTES = 64 * 1024;
const MAX_LIST_ENTRIES = 500;
const CONTROL = /[\x00-\x1f\x7f]/;
const ROOT_ID_PATTERN = /^[a-z0-9_-]{1,64}$/i;

const invalidPath = (msg = "无效的目录或文件路径") => new HttpError(400, "INVALID_FILE_PATH", msg);
const rootForbidden = () => new HttpError(403, "FILE_ROOT_FORBIDDEN", "目标目录未在获准只读目录清单内");
const outsideRoot = () => new HttpError(403, "FILE_OUTSIDE_ROOT", "路径超出获准只读目录范围");
const pathForbidden = () => new HttpError(403, "FILE_FORBIDDEN", "不允许访问受保护的路径");
const notFound = () => new HttpError(404, "FILE_NOT_FOUND", "目录或文件不存在");
const notDirectory = () => new HttpError(400, "NOT_A_DIRECTORY", "目标路径不是目录");
const notFile = () => new HttpError(400, "NOT_A_FILE", "目标路径不是可预览的普通文件");
const binaryNotPreviewable = () => new HttpError(415, "BINARY_FILE_NOT_PREVIEWABLE", "二进制或非 UTF-8 文件不支持文本预览");
const readOnlyDenied = () => new HttpError(405, "READ_ONLY_FILE_BROWSER", "获准目录浏览器仅支持只读操作");

function stripTrailingSep(value, sep) {
  let out = value;
  while (out.length > 1 && out.endsWith(sep)) out = out.slice(0, -1);
  return out;
}

function isFilesystemRoot(value, sep) {
  return !value || value === sep || /^[A-Za-z]:[\\/]?$/.test(value);
}

function isValidConfiguredRootPath(value, platform = process.platform) {
  if (typeof value !== "string" || !value.trim() || value.length > 2048 || CONTROL.test(value)) return false;
  if (platform === "win32") {
    if (!/^[A-Za-z]:[\\/]/.test(value)) return false;
    const normalized = normalizeDocumentPath(value, { platform });
    const rest = normalized.slice(3);
    if (!rest) return false;
    const parts = rest.split("\\");
    return parts.length > 0 && parts.every(part => !isForbiddenDocumentSegment(part));
  }
  const normalized = normalizeDocumentPath(value, { platform });
  if (!normalized.startsWith("/") || normalized.startsWith("//") || normalized.includes("\\")) return false;
  const rest = normalized.slice(1);
  if (!rest) return false;
  const parts = rest.split("/");
  return parts.length > 0 && parts.every(part => !isForbiddenDocumentSegment(part));
}

function rawConfiguredRoots(config) {
  if (Array.isArray(config?.allowedFileRoots)) {
    return config.allowedFileRoots;
  }
  if (Array.isArray(config?.documentRoots)) {
    if (!config.documentRoots.length) return [];
    const extra = Array.isArray(config?.extraDocumentRoots) ? config.extraDocumentRoots : [];
    return [...config.documentRoots, ...extra];
  }
  const workspaces = Array.isArray(config?.defaultWorkspaces) ? config.defaultWorkspaces : [];
  const extra = Array.isArray(config?.extraDocumentRoots) ? config.extraDocumentRoots : [];
  return [...workspaces, ...extra];
}

function canonicalKey(realRoot, platform = process.platform) {
  const normalized = stripTrailingSep(realRoot, platform === "win32" ? "\\" : "/");
  return platform === "win32" ? normalized.toLowerCase() : normalized;
}

function isWithinRealRoot(realRoot, candidateReal, platform = process.platform) {
  const pathMod = platform === "win32" ? win32 : posix;
  const sep = platform === "win32" ? "\\" : "/";
  const baseKey = canonicalKey(realRoot, platform);
  const candKey = canonicalKey(candidateReal, platform);
  if (candKey === baseKey) return true;
  const rel = pathMod.relative(baseKey, candKey);
  return Boolean(rel) && rel !== ".." && !rel.startsWith(".." + sep) && !pathMod.isAbsolute(rel);
}

export async function resolveConfiguredDeviceRoots(config, projectContext, { refresh = false } = {}) {
  const platform = process.platform;
  const sep = path.sep;
  const candidates = [...rawConfiguredRoots(config)];
  const fixed = candidates.length;
  if (!Array.isArray(config.allowedFileRoots) && !Array.isArray(config.documentRoots) &&
      config.workspaceRoots?.length && projectContext?.workspaces) {
    const projects = await projectContext.workspaces({refresh, registeredOnly:true});
    for (const dir of projects) {
      const project = workspaceProject(config,dir,{platform});
      if (project) candidates.push(project);
    }
  }
  const seen = new Map();
  for (const [i,raw] of candidates.entries()) {
    if (!isValidConfiguredRootPath(raw, platform)) continue;
    const normalized = normalizeDocumentPath(raw, { platform });
    try {
      const realRoot = stripTrailingSep(await realpath(normalized), sep);
      if (i >= fixed && path.relative(normalized, realRoot) !== "") continue;
      if (isFilesystemRoot(realRoot, sep) || !isValidConfiguredRootPath(realRoot, platform)) continue;
      const info = await stat(realRoot);
      if (!info.isDirectory()) continue;
      const key = canonicalKey(realRoot, platform);
      if (seen.has(key)) continue;
      const id = "r_" + sha(key).slice(0, 12);
      const label = basename(realRoot) || id;
      seen.set(key, {
        id,
        label,
        path: realRoot,
        realRoot,
        permission: "read_only",
        writable: false,
        independentOfDelegation: true,
      });
    } catch {
      continue;
    }
  }
  return [...seen.values()];
}

function parseRelativeSegments(rawPath, { required = false } = {}) {
  if (rawPath === undefined || rawPath === null || rawPath === "") {
    if (required) throw invalidPath("请指定要预览的文件路径");
    return [];
  }
  if (typeof rawPath !== "string" || rawPath.length > 1024 || CONTROL.test(rawPath)) {
    throw invalidPath();
  }
  if (rawPath.startsWith("/") || rawPath.startsWith("\\") || rawPath.startsWith("~") || /^[A-Za-z]:/.test(rawPath)) {
    throw outsideRoot();
  }
  const parts = rawPath.split(/[\\/]/);
  for (const part of parts) {
    if (!part) throw invalidPath();
    if (part === "." || part === "..") throw outsideRoot();
    if (isForbiddenDocumentSegment(part)) throw pathForbidden();
  }
  return parts;
}

async function resolveContainedDirectory(rootEntry, segments) {
  const platform = process.platform;
  let current = rootEntry.realRoot;
  for (const part of segments) {
    current = join(current, part);
    let st;
    try {
      st = await lstat(current);
    } catch (error) {
      if (error?.code === "ENOENT" || error?.code === "ENOTDIR") throw notFound();
      throw pathForbidden();
    }
    if (st.isSymbolicLink()) throw outsideRoot();
    if (!st.isDirectory()) throw notDirectory();
  }
  let resolved;
  try {
    resolved = stripTrailingSep(await realpath(current), path.sep);
  } catch (error) {
    if (error?.code === "ENOENT" || error?.code === "ENOTDIR") throw notFound();
    throw pathForbidden();
  }
  if (!isWithinRealRoot(rootEntry.realRoot, resolved, platform)) {
    throw outsideRoot();
  }
  return resolved;
}

function trimIncompleteUtf8Tail(buffer) {
  if (!buffer.length) return buffer;
  let end = buffer.length;
  let cont = 0;
  while (end > 0 && cont < 3 && (buffer[end - 1] & 0xc0) === 0x80) {
    end--;
    cont++;
  }
  if (end === 0) return buffer;
  const lead = buffer[end - 1];
  let expected = 1;
  if ((lead & 0x80) === 0x00) expected = 1;
  else if ((lead & 0xe0) === 0xc0) expected = 2;
  else if ((lead & 0xf0) === 0xe0) expected = 3;
  else if ((lead & 0xf8) === 0xf0) expected = 4;
  else return buffer;
  const available = buffer.length - (end - 1);
  return available < expected ? buffer.subarray(0, end - 1) : buffer;
}

function decodeUtf8Preview(rawBytes, truncated) {
  const bytes = truncated ? trimIncompleteUtf8Tail(rawBytes) : rawBytes;
  if (bytes.includes(0)) throw binaryNotPreviewable();
  try {
    const content = new TextDecoder("utf-8", { fatal: true }).decode(bytes);
    return { content, bytes };
  } catch {
    throw binaryNotPreviewable();
  }
}

function publicRoot(entry) {
  return {
    id: entry.id,
    label: entry.label,
    path: entry.path,
    permission: "read_only",
    writable: false,
    independentOfDelegation: true,
  };
}

export function deviceFileRoutes({ config, gatewayId, projectContext }) {
  async function findRoot(rootId) {
    if (typeof rootId !== "string" || !ROOT_ID_PATTERN.test(rootId)) {
      throw invalidPath("请指定有效的目录标识");
    }
    const roots = await resolveConfiguredDeviceRoots(config, projectContext);
    const match = roots.find(item => item.id === rootId);
    if (!match) throw rootForbidden();
    return match;
  }

  async function listDirectory(rootId, rawRelPath) {
    const rootEntry = await findRoot(rootId);
    const segments = parseRelativeSegments(rawRelPath, { required: false });
    const targetDir = await resolveContainedDirectory(rootEntry, segments);
    const dirEntries = await readdir(targetDir, { withFileTypes: true }).catch(error => {
      if (error?.code === "ENOENT" || error?.code === "ENOTDIR") throw notFound();
      throw pathForbidden();
    });

    const prefix = segments.length ? segments.join("/") + "/" : "";
    const items = [];
    for (const dirent of dirEntries) {
      const name = dirent.name;
      if (isForbiddenDocumentSegment(name)) continue;
      if (dirent.isSymbolicLink()) continue;
      const full = join(targetDir, name);
      let st;
      try {
        st = await lstat(full);
      } catch {
        continue;
      }
      if (st.isSymbolicLink()) continue;
      const isDir = st.isDirectory();
      if (!isDir && !st.isFile()) continue;
      items.push({
        name,
        relativePath: prefix + name,
        isDir,
        size: isDir ? 0 : st.size,
        mtimeMs: Math.trunc(st.mtimeMs),
      });
    }

    items.sort((a, b) => {
      if (a.isDir !== b.isDir) return a.isDir ? -1 : 1;
      return a.name.localeCompare(b.name, undefined, { sensitivity: "base" });
    });

    const truncated = items.length > MAX_LIST_ENTRIES;
    return {
      ok: true,
      gatewayId,
      root: publicRoot(rootEntry),
      path: segments.join("/"),
      permission: "read_only",
      writable: false,
      independentOfDelegation: true,
      truncated,
      entries: truncated ? items.slice(0, MAX_LIST_ENTRIES) : items,
    };
  }

  async function previewFile(rootId, rawRelPath, signal) {
    const rootEntry = await findRoot(rootId);
    const segments = parseRelativeSegments(rawRelPath, { required: true });
    const parentDir = await resolveContainedDirectory(rootEntry, segments.slice(0, -1));
    const targetFile = join(parentDir, segments[segments.length - 1]);

    let preStat;
    try {
      preStat = await lstat(targetFile);
    } catch (error) {
      if (error?.code === "ENOENT" || error?.code === "ENOTDIR") throw notFound();
      throw pathForbidden();
    }
    if (preStat.isSymbolicLink()) throw outsideRoot();
    if (preStat.isDirectory()) throw notFile();

    let readResult;
    try {
      readResult = await posixReadDocument(
        { op: "read", file: targetFile, roots: [rootEntry.realRoot], maxBytes: MAX_PREVIEW_BYTES },
        signal,
      );
    } catch (error) {
      if (error instanceof HttpError) {
        if (error.status === 404) throw notFound();
        if (error.code === "DOCUMENT_OUTSIDE_ROOT") throw outsideRoot();
        throw pathForbidden();
      }
      throw pathForbidden();
    }

    const truncated = readResult.hasMore === true;
    const { content, bytes } = decodeUtf8Preview(readResult.bytes, truncated);
    const normalizedRel = segments.join("/");
    return {
      ok: true,
      gatewayId,
      root: publicRoot(rootEntry),
      path: normalizedRel,
      name: segments[segments.length - 1],
      permission: "read_only",
      writable: false,
      independentOfDelegation: true,
      content,
      truncated,
      byteLength: readResult.fileSize,
      previewByteLength: bytes.length,
      maxPreviewBytes: MAX_PREVIEW_BYTES,
      sha256: sha(bytes),
      sha256Scope: truncated ? "preview" : "full",
      mtimeMs: readResult.mtimeMs,
    };
  }

  return async function handleDeviceFiles(req, res, url) {
    const pathname = url.pathname;
    if (pathname !== deviceFilesPath && !pathname.startsWith(deviceFilesPath + "/")) {
      return false;
    }
    if (req.method !== "GET") {
      throw readOnlyDenied();
    }
    const action = pathname.slice(deviceFilesPath.length + 1);
    res.setHeader("Cache-Control", "no-store");
    if (action === "roots") {
      if (url.search) throw invalidPath("目录清单接口不接受查询参数");
      const roots = await resolveConfiguredDeviceRoots(config, projectContext, {refresh:true});
      json(res, 200, {
        ok: true,
        gatewayId,
        permission: "read_only",
        writable: false,
        independentOfDelegation: true,
        maxPreviewBytes: MAX_PREVIEW_BYTES,
        roots: roots.map(publicRoot),
      });
      return true;
    }
    if (action === "list") {
      const rootId = url.searchParams.get("root");
      const relPath = url.searchParams.get("path") ?? "";
      json(res, 200, await listDirectory(rootId, relPath));
      return true;
    }
    if (action === "preview") {
      const rootId = url.searchParams.get("root");
      const relPath = url.searchParams.get("path") ?? "";
      const abort = new AbortController();
      res.once("close", () => { if (!res.writableFinished) abort.abort(); });
      json(res, 200, await previewFile(rootId, relPath, abort.signal));
      return true;
    }
    throw new HttpError(404, "NOT_FOUND", "目录浏览接口不存在");
  };
}
