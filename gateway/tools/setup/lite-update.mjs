import { createHash, timingSafeEqual } from "node:crypto";
import { existsSync, readFileSync } from "node:fs";
import { cp, lstat, mkdir, mkdtemp, readdir, readFile, rename, rm, stat, writeFile } from "node:fs/promises";
import { basename, dirname, isAbsolute, join, relative, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { crc32, inflateRawSync } from "node:zlib";

export const DEFAULT_RELEASE_REPO = "notwhy20040308-ctrl/pocket-cove";
export const MANAGED_UPDATE_ENTRIES = Object.freeze([
  "gateway",
  "relay",
  "themes",
  "config/brand.json",
  "package.json",
  "START.cmd",
  "docs/guides",
]);

const REPO_RE = /^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/;
const SHA256_HEX_RE = /^[a-f0-9]{64}$/;
const SEMVER_RE = /^v?(\d+)\.(\d+)\.(\d+)(?:-([0-9A-Za-z.-]+))?(?:\+[0-9A-Za-z.-]+)?$/;
const MAX_ZIP_BYTES = 64 * 1024 * 1024;
const MAX_ZIP_ENTRIES = 10_000;
const MAX_UNCOMPRESSED_BYTES = 128 * 1024 * 1024;

const EOCD_SIG = 0x06054b50;
const CD_SIG = 0x02014b50;
const LFH_SIG = 0x04034b50;

const S_IFMT = 0o170000;
const S_IFLNK = 0o120000;
const S_IFREG = 0o100000;
const S_IFDIR = 0o040000;

export function defaultInstallRoot() {
  return resolve(dirname(fileURLToPath(import.meta.url)), "..", "..", "..");
}

export function isPortableInstall(installRoot = defaultInstallRoot()) {
  const root = resolve(installRoot);
  return existsSync(join(root, "gateway", "main.mjs")) && !existsSync(join(root, ".git"));
}

export function readInstalledGatewayVersion(installRoot = defaultInstallRoot()) {
  const root = resolve(installRoot);
  try {
    const meta = JSON.parse(readFileSync(join(root, "gateway", "release-version.json"), "utf8"));
    const candidate = typeof meta?.releaseVersion === "string" && meta.releaseVersion.trim()
      ? meta.releaseVersion.trim()
      : typeof meta?.tagName === "string" && meta.tagName.trim()
        ? meta.tagName.trim()
        : "";
    if (candidate) return normalizeVersion(candidate);
  } catch {
    /* fall through to package.json */
  }
  try {
    const pkg = JSON.parse(readFileSync(join(root, "package.json"), "utf8"));
    if (typeof pkg?.version === "string" && pkg.version.trim()) return normalizeVersion(pkg.version);
  } catch {
    /* fall through to server.mjs */
  }
  try {
    const serverSrc = readFileSync(join(root, "gateway", "http", "server.mjs"), "utf8");
    const match = /\bconst\s+gatewayVersion\s*=\s*["']([^"']+)["']/.exec(serverSrc);
    if (match?.[1]) return match[1].trim();
  } catch {
    /* ignore */
  }
  return "0.0.0";
}

export function normalizeVersion(raw) {
  const trimmed = String(raw ?? "").trim();
  return trimmed.startsWith("v") || trimmed.startsWith("V") ? trimmed.slice(1) : trimmed;
}

export function parseSemver(raw) {
  const trimmed = String(raw ?? "").trim();
  const match = SEMVER_RE.exec(trimmed);
  if (!match) return null;
  const major = Number(match[1]);
  const minor = Number(match[2]);
  const patch = Number(match[3]);
  const prerelease = match[4] ? match[4].split(".") : [];
  return { major, minor, patch, prerelease };
}

export function compareSemver(a, b) {
  const pa = parseSemver(a);
  const pb = parseSemver(b);
  if (!pa || !pb) return null;
  if (pa.major !== pb.major) return pa.major > pb.major ? 1 : -1;
  if (pa.minor !== pb.minor) return pa.minor > pb.minor ? 1 : -1;
  if (pa.patch !== pb.patch) return pa.patch > pb.patch ? 1 : -1;

  const aPre = pa.prerelease;
  const bPre = pb.prerelease;
  if (aPre.length === 0 && bPre.length === 0) return 0;
  if (aPre.length === 0) return 1;
  if (bPre.length === 0) return -1;

  const len = Math.max(aPre.length, bPre.length);
  for (let i = 0; i < len; i++) {
    if (i >= aPre.length) return -1;
    if (i >= bPre.length) return 1;
    const segA = aPre[i];
    const segB = bPre[i];
    if (segA === segB) continue;
    const numA = /^\d+$/.test(segA);
    const numB = /^\d+$/.test(segB);
    if (numA && numB) {
      const nA = Number(segA);
      const nB = Number(segB);
      if (nA !== nB) return nA > nB ? 1 : -1;
    } else if (numA !== numB) {
      return numA ? -1 : 1;
    } else {
      return segA > segB ? 1 : -1;
    }
  }
  return 0;
}

function validateSafeZipEntryPath(rawName, resolvedDest) {
  if (typeof rawName !== "string" || rawName.length === 0) {
    throw new Error("ZIP entry has an empty file name");
  }
  if (rawName.includes("\0")) {
    throw new Error("ZIP entry contains NUL byte");
  }
  const normalized = rawName.replaceAll("\\", "/");
  if (normalized.startsWith("/") || normalized.startsWith("//") || /^[A-Za-z]:/.test(normalized)) {
    throw new Error(`ZIP entry uses absolute path: ${rawName}`);
  }
  const isDirectory = normalized.endsWith("/");
  const trimmed = isDirectory ? normalized.slice(0, -1) : normalized;
  const segments = trimmed.split("/").filter((s) => s.length > 0);
  if (segments.length === 0 && !isDirectory) {
    throw new Error(`ZIP entry resolves to empty path: ${rawName}`);
  }
  for (const seg of segments) {
    if (seg === "." || seg === ".." || seg.includes(":")) {
      throw new Error(`ZIP entry contains unsafe path segment: ${rawName}`);
    }
  }
  const targetPath = resolve(resolvedDest, ...segments);
  const rel = relative(resolvedDest, targetPath);
  if (rel.startsWith("..") || isAbsolute(rel)) {
    throw new Error(`ZIP entry escapes destination directory: ${rawName}`);
  }
  return { segments, relPath: segments.join("/"), targetPath, isDirectory };
}

async function assertNoSymlinkAncestors(destRoot, targetPath) {
  const rel = relative(destRoot, targetPath);
  if (!rel || rel === ".") return;
  const parts = rel.split(/[\\/]+/).filter(Boolean);
  let cursor = destRoot;
  for (const part of parts) {
    cursor = join(cursor, part);
    try {
      const info = await lstat(cursor);
      if (info.isSymbolicLink()) {
        throw new Error(`Refusing to extract through symlink: ${cursor}`);
      }
    } catch (err) {
      if (err?.code === "ENOENT") break;
      throw err;
    }
  }
}

function findEocdOffset(buf) {
  if (buf.length < 22) return -1;
  const minOffset = Math.max(0, buf.length - 22 - 65535);
  for (let offset = buf.length - 22; offset >= minOffset; offset--) {
    if (buf.readUInt32LE(offset) !== EOCD_SIG) continue;
    const commentLen = buf.readUInt16LE(offset + 20);
    if (offset + 22 + commentLen === buf.length) return offset;
  }
  return -1;
}

/**
 * Pure-Node minimal ZIP extractor supporting Store (0) and Deflate (8).
 * Strictly rejects path traversal, absolute paths, symlinks, encrypted entries, and CRC mismatches.
 */
export async function extractZipSafe(buffer, destDir) {
  const buf = Buffer.isBuffer(buffer) ? buffer : Buffer.from(buffer);
  const resolvedDest = resolve(destDir);
  await mkdir(resolvedDest, { recursive: true });

  const eocdOffset = findEocdOffset(buf);
  if (eocdOffset < 0) {
    throw new Error("Invalid ZIP archive: end of central directory not found");
  }

  const diskNumber = buf.readUInt16LE(eocdOffset + 4);
  const cdDisk = buf.readUInt16LE(eocdOffset + 6);
  const totalEntries = buf.readUInt16LE(eocdOffset + 10);
  const cdSize = buf.readUInt32LE(eocdOffset + 12);
  const cdOffset = buf.readUInt32LE(eocdOffset + 16);

  if (diskNumber !== 0 || cdDisk !== 0) {
    throw new Error("Multi-disk ZIP archives are not supported");
  }
  if (totalEntries === 0xffff || cdSize === 0xffffffff || cdOffset === 0xffffffff) {
    throw new Error("ZIP64 archives are not supported");
  }
  if (totalEntries > MAX_ZIP_ENTRIES) {
    throw new Error(`ZIP archive exceeds maximum entry count (${MAX_ZIP_ENTRIES})`);
  }
  if (cdOffset + cdSize > eocdOffset) {
    throw new Error("Invalid ZIP archive: central directory bounds exceed file");
  }

  const extractedFiles = [];
  let totalUncompressed = 0;
  let pos = cdOffset;

  for (let i = 0; i < totalEntries; i++) {
    if (pos + 46 > cdOffset + cdSize) {
      throw new Error("Invalid ZIP archive: truncated central directory entry");
    }
    if (buf.readUInt32LE(pos) !== CD_SIG) {
      throw new Error("Invalid ZIP archive: bad central directory header signature");
    }

    const flags = buf.readUInt16LE(pos + 8);
    const method = buf.readUInt16LE(pos + 10);
    const expectedCrc = buf.readUInt32LE(pos + 16);
    const compressedSize = buf.readUInt32LE(pos + 20);
    const uncompressedSize = buf.readUInt32LE(pos + 24);
    const nameLen = buf.readUInt16LE(pos + 28);
    const extraLen = buf.readUInt16LE(pos + 30);
    const commentLen = buf.readUInt16LE(pos + 32);
    const externalAttrs = buf.readUInt32LE(pos + 38);
    const localHeaderOffset = buf.readUInt32LE(pos + 42);

    const headerEnd = pos + 46 + nameLen + extraLen + commentLen;
    if (headerEnd > cdOffset + cdSize) {
      throw new Error("Invalid ZIP archive: central directory entry overflows table");
    }

    if ((flags & 0x01) !== 0) {
      throw new Error("Encrypted ZIP entries are not supported");
    }

    const rawName = buf.subarray(pos + 46, pos + 46 + nameLen).toString("utf8");
    pos = headerEnd;

    const unixMode = (externalAttrs >>> 16) & 0xffff;
    const unixFileType = unixMode & S_IFMT;
    if (unixFileType === S_IFLNK) {
      throw new Error(`ZIP archive contains forbidden symlink entry: ${rawName}`);
    }
    if (unixFileType !== 0 && unixFileType !== S_IFREG && unixFileType !== S_IFDIR) {
      throw new Error(`ZIP archive contains unsupported special file entry: ${rawName}`);
    }

    const { relPath, targetPath, isDirectory } = validateSafeZipEntryPath(rawName, resolvedDest);
    await assertNoSymlinkAncestors(resolvedDest, targetPath);

    if (isDirectory || unixFileType === S_IFDIR) {
      if (relPath) await mkdir(targetPath, { recursive: true });
      continue;
    }

    if (localHeaderOffset + 30 > buf.length || buf.readUInt32LE(localHeaderOffset) !== LFH_SIG) {
      throw new Error(`Invalid ZIP archive: bad local file header for ${rawName}`);
    }
    const localNameLen = buf.readUInt16LE(localHeaderOffset + 26);
    const localExtraLen = buf.readUInt16LE(localHeaderOffset + 28);
    const dataStart = localHeaderOffset + 30 + localNameLen + localExtraLen;
    const dataEnd = dataStart + compressedSize;
    if (dataEnd > buf.length) {
      throw new Error(`Invalid ZIP archive: truncated entry data for ${rawName}`);
    }

    totalUncompressed += uncompressedSize;
    if (totalUncompressed > MAX_UNCOMPRESSED_BYTES) {
      throw new Error(`ZIP archive exceeds maximum uncompressed size (${MAX_UNCOMPRESSED_BYTES} bytes)`);
    }

    const compressedSlice = buf.subarray(dataStart, dataEnd);
    let data;
    if (method === 0) {
      data = compressedSlice;
    } else if (method === 8) {
      data = inflateRawSync(compressedSlice);
    } else {
      throw new Error(`Unsupported ZIP compression method ${method} for ${rawName}`);
    }

    if (data.length !== uncompressedSize) {
      throw new Error(`ZIP entry uncompressed size mismatch for ${rawName}`);
    }
    const actualCrc = crc32(data) >>> 0;
    if (actualCrc !== expectedCrc) {
      throw new Error(`ZIP entry CRC-32 mismatch for ${rawName}`);
    }

    await mkdir(dirname(targetPath), { recursive: true });
    await writeFile(targetPath, data);
    extractedFiles.push(relPath);
  }

  return { files: extractedFiles, totalBytes: totalUncompressed };
}

export function parseSha256Sums(text, targetFileName = "") {
  const cleanTarget = basename(String(targetFileName ?? "").trim()).toLowerCase();
  const entries = [];
  for (const rawLine of String(text ?? "").split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line || line.startsWith("#")) continue;
    const match = /^([A-Fa-f0-9]{64})\s+\*?(.+)$/.exec(line);
    if (!match) continue;
    const hash = match[1].toLowerCase();
    const rawFile = match[2].trim().replace(/^\.\//, "");
    entries.push({ hash, fileName: rawFile, baseName: basename(rawFile).toLowerCase() });
  }
  if (cleanTarget) {
    const exact = entries.find((e) => e.baseName === cleanTarget || e.fileName.toLowerCase() === cleanTarget);
    if (exact) return exact.hash;
    return null;
  }
  return entries.length === 1 ? entries[0].hash : null;
}

function selectLiteZipAsset(assets, tagName, latestVersion) {
  const list = Array.isArray(assets) ? assets : [];
  const exactNames = [
    `pocket-cove-gateway-${tagName}.zip`,
    `pocket-cove-gateway-v${latestVersion}.zip`,
    `pocket-cove-gateway-${latestVersion}.zip`,
  ].map((s) => s.toLowerCase());

  for (const wanted of exactNames) {
    const found = list.find((a) => String(a?.name ?? "").toLowerCase() === wanted);
    if (found) return found;
  }

  return list.find((a) => {
    const name = String(a?.name ?? "").toLowerCase();
    return (
      name.startsWith("pocket-cove-gateway-") &&
      name.endsWith(".zip") &&
      !/(?:win-x64|win-arm64|x64|arm64|standalone|portable-node)/i.test(name)
    );
  }) ?? null;
}

function selectSha256Asset(assets, tagName) {
  const list = Array.isArray(assets) ? assets : [];
  const exact = list.find((a) => String(a?.name ?? "").toLowerCase() === `sha256sums-${tagName}.txt`.toLowerCase());
  if (exact) return exact;
  return list.find((a) => /^sha256sums.*\.txt$/i.test(String(a?.name ?? ""))) ?? null;
}

export async function checkLiteGatewayUpdate({
  currentVersion,
  repo = DEFAULT_RELEASE_REPO,
  fetchImpl = fetch,
  timeoutMs = 8000,
} = {}) {
  const cleanCurrent = normalizeVersion(currentVersion ?? readInstalledGatewayVersion());
  if (typeof repo !== "string" || !REPO_RE.test(repo.trim())) {
    return {
      ok: false,
      error: "INVALID_REPO",
      currentVersion: cleanCurrent,
      latestVersion: null,
      updateAvailable: false,
      tagName: null,
      zipName: null,
      zipUrl: null,
      zipSize: null,
      sha256Url: null,
      releaseUrl: null,
      publishedAt: null,
    };
  }
  const cleanRepo = repo.trim();
  const apiUrl = `https://api.github.com/repos/${cleanRepo}/releases/latest`;

  try {
    const res = await fetchImpl(apiUrl, {
      method: "GET",
      headers: {
        Accept: "application/vnd.github+json",
        "User-Agent": "PocketCove-Gateway-Updater",
      },
      signal: AbortSignal.timeout(timeoutMs),
    });
    if (!res.ok) {
      return {
        ok: false,
        error: `GITHUB_HTTP_${res.status}`,
        currentVersion: cleanCurrent,
        latestVersion: null,
        updateAvailable: false,
        tagName: null,
        zipName: null,
        zipUrl: null,
        zipSize: null,
        sha256Url: null,
        releaseUrl: null,
        publishedAt: null,
      };
    }
    const release = await res.json();
    const tagName = String(release?.tag_name ?? "").trim();
    const latestVersion = normalizeVersion(tagName);
    if (!tagName || !parseSemver(latestVersion)) {
      return {
        ok: false,
        error: "INVALID_RELEASE_TAG",
        currentVersion: cleanCurrent,
        latestVersion: latestVersion || null,
        updateAvailable: false,
        tagName: tagName || null,
        zipName: null,
        zipUrl: null,
        zipSize: null,
        sha256Url: null,
        releaseUrl: release?.html_url ?? null,
        publishedAt: release?.published_at ?? null,
      };
    }

    const zipAsset = selectLiteZipAsset(release.assets, tagName, latestVersion);
    const shaAsset = selectSha256Asset(release.assets, tagName);
    const cmp = compareSemver(latestVersion, cleanCurrent);
    const updateAvailable = Boolean(zipAsset?.browser_download_url && cmp !== null && cmp > 0);

    return {
      ok: true,
      currentVersion: cleanCurrent,
      latestVersion,
      updateAvailable,
      tagName,
      zipName: zipAsset?.name ?? null,
      zipUrl: zipAsset?.browser_download_url ?? null,
      zipSize: Number.isFinite(Number(zipAsset?.size)) ? Number(zipAsset.size) : null,
      sha256Url: shaAsset?.browser_download_url ?? null,
      releaseUrl: release?.html_url ?? `https://github.com/${cleanRepo}/releases/tag/${tagName}`,
      publishedAt: release?.published_at ?? null,
    };
  } catch (err) {
    return {
      ok: false,
      error: err?.name === "TimeoutError" ? "UPDATE_CHECK_TIMEOUT" : (err?.message || "UPDATE_CHECK_FAILED"),
      currentVersion: cleanCurrent,
      latestVersion: null,
      updateAvailable: false,
      tagName: null,
      zipName: null,
      zipUrl: null,
      zipSize: null,
      sha256Url: null,
      releaseUrl: null,
      publishedAt: null,
    };
  }
}

function assertSafeHttpUrl(rawUrl, label) {
  let parsed;
  try {
    parsed = new URL(String(rawUrl ?? ""));
  } catch {
    throw new Error(`Invalid ${label} URL`);
  }
  if (parsed.protocol !== "https:" && parsed.protocol !== "http:") {
    throw new Error(`Unsupported ${label} protocol: ${parsed.protocol}`);
  }
  return parsed;
}

async function fetchBufferWithLimit(url, { fetchImpl, timeoutMs, maxBytes, label }) {
  const res = await fetchImpl(url, {
    method: "GET",
    headers: { "User-Agent": "PocketCove-Gateway-Updater" },
    signal: AbortSignal.timeout(timeoutMs),
  });
  if (!res.ok) {
    throw new Error(`Failed to download ${label} (HTTP ${res.status})`);
  }
  const declaredLen = Number(res.headers?.get?.("content-length") ?? 0);
  if (Number.isFinite(declaredLen) && declaredLen > maxBytes) {
    throw new Error(`${label} exceeds maximum allowed size (${maxBytes} bytes)`);
  }
  const arrayBuf = await res.arrayBuffer();
  const buf = Buffer.from(arrayBuf);
  if (buf.length > maxBytes) {
    throw new Error(`${label} exceeds maximum allowed size (${maxBytes} bytes)`);
  }
  return buf;
}

async function resolvePayloadRoot(stagingDir) {
  if (existsSync(join(stagingDir, "gateway", "main.mjs"))) {
    return stagingDir;
  }
  const entries = await readdir(stagingDir, { withFileTypes: true });
  const dirs = entries.filter((e) => e.isDirectory());
  if (dirs.length === 1) {
    const nested = join(stagingDir, dirs[0].name);
    if (existsSync(join(nested, "gateway", "main.mjs"))) {
      return nested;
    }
  }
  throw new Error("Invalid gateway update archive: gateway/main.mjs not found");
}

async function defaultMoveEntry(src, dest) {
  await mkdir(dirname(dest), { recursive: true });
  try {
    await rename(src, dest);
  } catch (err) {
    if (err?.code === "EXDEV" || err?.code === "EPERM" || err?.code === "EBUSY") {
      const info = await stat(src);
      await cp(src, dest, { recursive: info.isDirectory(), force: true });
      await rm(src, { recursive: true, force: true });
      return;
    }
    throw err;
  }
}

export async function applyLiteGatewayUpdate({
  installRoot = defaultInstallRoot(),
  zipUrl,
  sha256Url = "",
  expectedSha256 = "",
  zipName = "",
  fetchImpl = fetch,
  timeoutMs = 30_000,
  moveEntry = defaultMoveEntry,
} = {}) {
  const root = resolve(installRoot);
  const parsedZipUrl = assertSafeHttpUrl(zipUrl, "zipUrl");
  const targetZipName = zipName || basename(parsedZipUrl.pathname);

  let normalizedExpected = String(expectedSha256 ?? "").trim().toLowerCase();
  if (normalizedExpected) {
    if (!SHA256_HEX_RE.test(normalizedExpected)) {
      throw new Error("Invalid expectedSha256 format");
    }
  } else if (sha256Url) {
    assertSafeHttpUrl(sha256Url, "sha256Url");
    const shaBuf = await fetchBufferWithLimit(sha256Url, {
      fetchImpl,
      timeoutMs: Math.min(timeoutMs, 15_000),
      maxBytes: 256 * 1024,
      label: "SHA256SUMS",
    });
    const parsedHash = parseSha256Sums(shaBuf.toString("utf8"), targetZipName);
    if (!parsedHash) {
      throw new Error(`SHA-256 entry for ${targetZipName} not found in SHA256SUMS`);
    }
    normalizedExpected = parsedHash;
  } else {
    throw new Error("SHA-256 verification required: provide expectedSha256 or sha256Url");
  }

  const zipBuf = await fetchBufferWithLimit(zipUrl, {
    fetchImpl,
    timeoutMs,
    maxBytes: MAX_ZIP_BYTES,
    label: "gateway ZIP",
  });

  const actualSha256 = createHash("sha256").update(zipBuf).digest("hex");
  const expectedBytes = Buffer.from(normalizedExpected, "hex");
  const actualBytes = Buffer.from(actualSha256, "hex");
  if (expectedBytes.length !== actualBytes.length || !timingSafeEqual(expectedBytes, actualBytes)) {
    throw new Error(`SHA-256 mismatch: expected ${normalizedExpected}, got ${actualSha256}`);
  }

  await mkdir(root, { recursive: true });
  const stagingDir = await mkdtemp(join(root, ".update-staging-"));
  const backupDir = join(root, ".update-backup-prev");

  try {
    await extractZipSafe(zipBuf, stagingDir);
    const payloadRoot = await resolvePayloadRoot(stagingDir);

    const entriesToApply = MANAGED_UPDATE_ENTRIES.filter((relPath) =>
      existsSync(join(payloadRoot, ...relPath.split("/"))),
    );
    if (!entriesToApply.includes("gateway")) {
      throw new Error("Invalid gateway update archive: missing gateway directory");
    }

    await rm(backupDir, { recursive: true, force: true });
    await mkdir(backupDir, { recursive: true });

    const swapped = [];
    try {
      for (const relPath of entriesToApply) {
        const parts = relPath.split("/");
        const stagedPath = join(payloadRoot, ...parts);
        const targetPath = join(root, ...parts);
        const backupPath = join(backupDir, ...parts);
        const hadExisting = existsSync(targetPath);

        if (hadExisting) {
          await moveEntry(targetPath, backupPath);
        }
        swapped.push({ relPath, targetPath, backupPath, hadExisting, placedNew: false });

        await moveEntry(stagedPath, targetPath);
        swapped[swapped.length - 1].placedNew = true;
      }
    } catch (swapError) {
      for (let i = swapped.length - 1; i >= 0; i--) {
        const item = swapped[i];
        try {
          if (item.placedNew || existsSync(item.targetPath)) {
            await rm(item.targetPath, { recursive: true, force: true });
          }
          if (item.hadExisting && existsSync(item.backupPath)) {
            await defaultMoveEntry(item.backupPath, item.targetPath);
          }
        } catch {
          /* best-effort rollback for remaining entries */
        }
      }
      const wrapped = new Error(`Gateway update swap failed and rolled back: ${swapError?.message || swapError}`);
      wrapped.rolledBack = true;
      wrapped.cause = swapError;
      throw wrapped;
    }

    return {
      ok: true,
      installRoot: root,
      sha256: actualSha256,
      updatedEntries: entriesToApply,
      backupDir,
    };
  } finally {
    await rm(stagingDir, { recursive: true, force: true }).catch(() => {});
  }
}

export function parseLiteUpdateArgs(argv = []) {
  const opts = {
    checkOnly: false,
    repo: DEFAULT_RELEASE_REPO,
    installRoot: defaultInstallRoot(),
    force: false,
    json: false,
    help: false,
  };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === "--update") {
      continue;
    } else if (arg === "--check") {
      opts.checkOnly = true;
    } else if (arg === "--force") {
      opts.force = true;
    } else if (arg === "--json") {
      opts.json = true;
    } else if (arg === "--repo") {
      if (!argv[i + 1]) throw new RangeError("Missing value for --repo");
      opts.repo = argv[++i];
    } else if (arg === "--root") {
      if (!argv[i + 1]) throw new RangeError("Missing value for --root");
      opts.installRoot = resolve(argv[++i]);
    } else if (arg === "--help" || arg === "-h") {
      opts.help = true;
    } else {
      throw new RangeError(`Unknown option: ${arg}`);
    }
  }
  return opts;
}

async function main() {
  const opts = parseLiteUpdateArgs(process.argv.slice(2));
  if (opts.help) {
    console.log(
      "Usage: node gateway/tools/setup/lite-update.mjs [--check] [--force] [--json] [--repo <owner/name>] [--root <dir>]",
    );
    return;
  }

  const currentVersion = readInstalledGatewayVersion(opts.installRoot);
  const check = await checkLiteGatewayUpdate({ currentVersion, repo: opts.repo });

  if (!check.ok) {
    if (opts.json) console.log(JSON.stringify(check, null, 2));
    else console.error(`Update check failed (${check.error}). / 检查更新失败（${check.error}）。`);
    process.exitCode = 1;
    return;
  }

  if (opts.checkOnly) {
    if (opts.json) {
      console.log(JSON.stringify({ ...check, portableInstall: isPortableInstall(opts.installRoot) }, null, 2));
    } else if (check.updateAvailable) {
      const sizeMb = check.zipSize ? ` (~${(check.zipSize / (1024 * 1024)).toFixed(2)} MB)` : "";
      console.log(`Update available: v${check.currentVersion} -> ${check.tagName}${sizeMb}`);
      console.log(`发现新版本：v${check.currentVersion} -> ${check.tagName}${sizeMb}`);
    } else {
      console.log(`Already up to date (v${check.currentVersion}, latest ${check.tagName}).`);
      console.log(`已是最新版本（当前 v${check.currentVersion}，最新 ${check.tagName}）。`);
    }
    return;
  }

  if (!check.updateAvailable && !opts.force) {
    if (opts.json) console.log(JSON.stringify({ ...check, applied: false }, null, 2));
    else {
      console.log(`Already up to date (v${check.currentVersion}).`);
      console.log(`已是最新版本（v${check.currentVersion}），无需更新。`);
    }
    return;
  }

  if (!check.zipUrl || !check.sha256Url) {
    const err = { ok: false, error: "MISSING_RELEASE_ASSETS", ...check };
    if (opts.json) console.log(JSON.stringify(err, null, 2));
    else console.error("Release is missing portable gateway ZIP or SHA256SUMS asset.");
    process.exitCode = 1;
    return;
  }

  if (!isPortableInstall(opts.installRoot) && !opts.force) {
    const err = { ok: false, error: "UPDATE_PORTABLE_ONLY", installRoot: opts.installRoot };
    if (opts.json) console.log(JSON.stringify(err, null, 2));
    else {
      console.error("Git checkout detected (.git present). Use `git pull` instead, or pass --force.");
      console.error("检测到当前为 Git 源码目录（存在 .git），请使用 git pull 更新，或加 --force 强制覆盖。");
    }
    process.exitCode = 1;
    return;
  }

  if (!opts.json) {
    const sizeMb = check.zipSize ? ` (~${(check.zipSize / (1024 * 1024)).toFixed(2)} MB)` : "";
    console.log(`Downloading ${check.zipName || check.tagName}${sizeMb}...`);
    console.log(`正在下载轻量更新包 ${check.zipName || check.tagName}${sizeMb}...`);
  }

  const applied = await applyLiteGatewayUpdate({
    installRoot: opts.installRoot,
    zipUrl: check.zipUrl,
    sha256Url: check.sha256Url,
    zipName: check.zipName || "",
  });

  if (opts.json) {
    console.log(JSON.stringify({ ...applied, tagName: check.tagName, latestVersion: check.latestVersion }, null, 2));
  } else {
    console.log(`Updated to ${check.tagName} (SHA-256 verified). Restart Pocket Cove Gateway (START.cmd) to apply.`);
    console.log(`已更新至 ${check.tagName}（SHA-256 校验通过）。请重新运行 START.cmd 重启网关生效。`);
  }
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main().catch((error) => {
    console.error("Lite update failed:", error.message);
    process.exitCode = 1;
  });
}
