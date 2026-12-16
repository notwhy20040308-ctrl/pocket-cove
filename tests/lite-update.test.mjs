import assert from "node:assert/strict";
import { execFile } from "node:child_process";
import { createHash } from "node:crypto";
import { once } from "node:events";
import { existsSync } from "node:fs";
import { mkdir, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";
import { promisify } from "node:util";
import { crc32, deflateRawSync } from "node:zlib";
import {
  applyLiteGatewayUpdate,
  checkLiteGatewayUpdate,
  compareSemver,
  extractZipSafe,
  isPortableInstall,
  parseSha256Sums,
} from "../gateway/tools/setup/lite-update.mjs";

const execFileAsync = promisify(execFile);
const liteUpdateCli = fileURLToPath(new URL("../gateway/tools/setup/lite-update.mjs", import.meta.url));

/**
 * Pure-Node synthetic ZIP builder for tests (Store=0 and Deflate=8, optional Unix external attrs).
 */
function buildSyntheticZip(entries) {
  const localParts = [];
  const centralParts = [];
  let offset = 0;

  for (const entry of entries) {
    const nameBuf = Buffer.from(entry.name, "utf8");
    const rawData = Buffer.isBuffer(entry.data) ? entry.data : Buffer.from(entry.data ?? "", "utf8");
    const method = entry.method ?? 8;
    const compressed = method === 0 ? rawData : deflateRawSync(rawData);
    const checksum = entry.corruptCrc ? ((crc32(rawData) ^ 0xffffffff) >>> 0) : (crc32(rawData) >>> 0);
    const externalAttrs = entry.externalAttrs ?? ((entry.name.endsWith("/") ? (0o040755 << 16) : (0o100644 << 16)) >>> 0);
    const versionMadeBy = entry.versionMadeBy ?? ((3 << 8) | 20);
    const flags = entry.flags ?? 0;

    const lfh = Buffer.alloc(30);
    lfh.writeUInt32LE(0x04034b50, 0);
    lfh.writeUInt16LE(20, 4);
    lfh.writeUInt16LE(flags, 6);
    lfh.writeUInt16LE(method, 8);
    lfh.writeUInt16LE(0, 10);
    lfh.writeUInt16LE(0, 12);
    lfh.writeUInt32LE(checksum, 14);
    lfh.writeUInt32LE(compressed.length, 18);
    lfh.writeUInt32LE(rawData.length, 22);
    lfh.writeUInt16LE(nameBuf.length, 26);
    lfh.writeUInt16LE(0, 28);

    localParts.push(lfh, nameBuf, compressed);

    const cdh = Buffer.alloc(46);
    cdh.writeUInt32LE(0x02014b50, 0);
    cdh.writeUInt16LE(versionMadeBy, 4);
    cdh.writeUInt16LE(20, 6);
    cdh.writeUInt16LE(flags, 8);
    cdh.writeUInt16LE(method, 10);
    cdh.writeUInt16LE(0, 12);
    cdh.writeUInt16LE(0, 14);
    cdh.writeUInt32LE(checksum, 16);
    cdh.writeUInt32LE(compressed.length, 20);
    cdh.writeUInt32LE(rawData.length, 24);
    cdh.writeUInt16LE(nameBuf.length, 28);
    cdh.writeUInt16LE(0, 30);
    cdh.writeUInt16LE(0, 32);
    cdh.writeUInt16LE(0, 34);
    cdh.writeUInt16LE(0, 36);
    cdh.writeUInt32LE(externalAttrs, 38);
    cdh.writeUInt32LE(offset, 42);

    centralParts.push(cdh, nameBuf);
    offset += lfh.length + nameBuf.length + compressed.length;
  }

  const centralBuf = Buffer.concat(centralParts);
  const eocd = Buffer.alloc(22);
  eocd.writeUInt32LE(0x06054b50, 0);
  eocd.writeUInt16LE(0, 4);
  eocd.writeUInt16LE(0, 6);
  eocd.writeUInt16LE(entries.length, 8);
  eocd.writeUInt16LE(entries.length, 10);
  eocd.writeUInt32LE(centralBuf.length, 12);
  eocd.writeUInt32LE(offset, 16);
  eocd.writeUInt16LE(0, 20);

  return Buffer.concat([...localParts, centralBuf, eocd]);
}

function sha256Hex(buf) {
  return createHash("sha256").update(buf).digest("hex");
}

test("compareSemver handles v-prefix, numeric patches, and prerelease precedence cleanly", () => {
  assert.equal(compareSemver("v0.1.14", "0.1.13"), 1);
  assert.equal(compareSemver("0.1.13", "v0.1.13"), 0);
  assert.equal(compareSemver("v0.1.12", "0.1.13"), -1);
  assert.equal(compareSemver("v0.2.0", "0.1.99"), 1);
  assert.equal(compareSemver("v0.1.14", "0.1.0-coordination.276"), 1);
  assert.equal(compareSemver("0.1.0", "0.1.0-coordination.276"), 1);
  assert.equal(compareSemver("0.1.0-coordination.277", "0.1.0-coordination.276"), 1);
  assert.equal(compareSemver("0.1.0-coordination.99", "0.1.0-coordination.276"), -1);
  assert.equal(compareSemver("not-a-version", "0.1.13"), null);
});

test("extractZipSafe supports Store & Deflate and rejects path traversal, absolute paths, symlinks, and CRC tampering", async (t) => {
  const work = await mkdtemp(join(tmpdir(), "pocket-cove-zip-safe-"));
  t.after(() => rm(work, { recursive: true, force: true }).catch(() => {}));

  const validZip = buildSyntheticZip([
    { name: "gateway/", data: "", method: 0 },
    { name: "gateway/main.mjs", data: "console.log('store');\n", method: 0 },
    { name: "gateway/sub/util.mjs", data: "export const ok = true;\n".repeat(40), method: 8 },
  ]);
  const okDir = join(work, "ok");
  const result = await extractZipSafe(validZip, okDir);
  assert.deepEqual(result.files.sort(), ["gateway/main.mjs", "gateway/sub/util.mjs"]);
  assert.equal(await readFile(join(okDir, "gateway", "main.mjs"), "utf8"), "console.log('store');\n");
  assert.equal(await readFile(join(okDir, "gateway", "sub", "util.mjs"), "utf8"), "export const ok = true;\n".repeat(40));

  for (const [label, badEntries, pattern] of [
    ["dotdot posix", [{ name: "../escape.txt", data: "boom" }], /unsafe path/i],
    ["nested dotdot", [{ name: "gateway/../../escape.txt", data: "boom" }], /unsafe path/i],
    ["dotdot windows", [{ name: "..\\escape.txt", data: "boom" }], /unsafe path/i],
    ["absolute posix", [{ name: "/etc/passwd", data: "boom" }], /absolute path/i],
    ["absolute drive", [{ name: "C:/Windows/evil.txt", data: "boom" }], /absolute path/i],
    ["unix symlink", [{ name: "gateway/link", data: "/etc/passwd", externalAttrs: (0o120777 << 16) >>> 0 }], /symlink/i],
    ["crc tampered", [{ name: "gateway/main.mjs", data: "tampered", corruptCrc: true }], /CRC-32/i],
    ["encrypted entry", [{ name: "gateway/main.mjs", data: "secret", flags: 0x01 }], /Encrypted/i],
  ]) {
    const badDir = join(work, "bad-" + label.replace(/\s+/g, "-"));
    await assert.rejects(
      extractZipSafe(buildSyntheticZip(badEntries), badDir),
      pattern,
      `extractZipSafe must reject ${label}`,
    );
  }
  assert.equal(existsSync(join(work, "escape.txt")), false);
});

test("checkLiteGatewayUpdate parses GitHub release, selects ~2MB lite ZIP over win-x64 standalone, and compares versions", async () => {
  const calls = [];
  const fakeFetch = async (url) => {
    calls.push(url);
    return {
      ok: true,
      status: 200,
      json: async () => ({
        tag_name: "v0.1.14",
        html_url: "https://github.com/notwhy20040308-ctrl/pocket-cove/releases/tag/v0.1.14",
        published_at: "2026-12-16T12:00:00Z",
        assets: [
          {
            name: "pocket-cove-gateway-v0.1.14-win-x64.zip",
            size: 33_500_000,
            browser_download_url: "https://example.invalid/pocket-cove-gateway-v0.1.14-win-x64.zip",
          },
          {
            name: "pocket-cove-gateway-v0.1.14.zip",
            size: 2_100_000,
            browser_download_url: "https://example.invalid/pocket-cove-gateway-v0.1.14.zip",
          },
          {
            name: "SHA256SUMS-v0.1.14.txt",
            size: 512,
            browser_download_url: "https://example.invalid/SHA256SUMS-v0.1.14.txt",
          },
        ],
      }),
    };
  };

  const newer = await checkLiteGatewayUpdate({ currentVersion: "0.1.13", fetchImpl: fakeFetch });
  assert.equal(calls[0], "https://api.github.com/repos/notwhy20040308-ctrl/pocket-cove/releases/latest");
  assert.equal(newer.ok, true);
  assert.equal(newer.currentVersion, "0.1.13");
  assert.equal(newer.latestVersion, "0.1.14");
  assert.equal(newer.updateAvailable, true);
  assert.equal(newer.tagName, "v0.1.14");
  assert.equal(newer.zipUrl, "https://example.invalid/pocket-cove-gateway-v0.1.14.zip");
  assert.equal(newer.zipSize, 2_100_000);
  assert.equal(newer.sha256Url, "https://example.invalid/SHA256SUMS-v0.1.14.txt");

  const same = await checkLiteGatewayUpdate({ currentVersion: "v0.1.14", fetchImpl: fakeFetch });
  assert.equal(same.ok, true);
  assert.equal(same.updateAvailable, false);

  const ahead = await checkLiteGatewayUpdate({ currentVersion: "0.1.15", fetchImpl: fakeFetch });
  assert.equal(ahead.ok, true);
  assert.equal(ahead.updateAvailable, false);

  const failed = await checkLiteGatewayUpdate({
    currentVersion: "0.1.13",
    fetchImpl: async () => ({ ok: false, status: 503 }),
  });
  assert.equal(failed.ok, false);
  assert.equal(failed.error, "GITHUB_HTTP_503");
});

test("applyLiteGatewayUpdate verifies SHA-256 via HTTP stub, rejects tampering, preserves runtime/user config, backs up, and rolls back on swap failure", async (t) => {
  const work = await mkdtemp(join(tmpdir(), "pocket-cove-lite-apply-"));
  t.after(() => rm(work, { recursive: true, force: true }).catch(() => {}));

  const installRoot = join(work, "portable-install");
  await mkdir(join(installRoot, "gateway"), { recursive: true });
  await mkdir(join(installRoot, "runtime"), { recursive: true });
  await mkdir(join(installRoot, "config"), { recursive: true });
  await mkdir(join(installRoot, "docs", "guides"), { recursive: true });
  await writeFile(join(installRoot, "gateway", "main.mjs"), "// old v0.1.13\n", "utf8");
  await writeFile(join(installRoot, "package.json"), JSON.stringify({ name: "pocket-cove", version: "0.1.13" }), "utf8");
  await writeFile(join(installRoot, "START.cmd"), "@echo off\r\necho old\r\n", "utf8");
  await writeFile(join(installRoot, "config", "brand.json"), JSON.stringify({ name: "OldBrand" }), "utf8");
  await writeFile(join(installRoot, "runtime", "node.exe"), "BUNDLED-NODE-BINARY-DO-NOT-TOUCH", "utf8");
  await writeFile(join(installRoot, "gateway.json"), JSON.stringify({ appKey: "user-secret-stay-untouched" }), "utf8");

  assert.equal(isPortableInstall(installRoot), true);

  const goodZip = buildSyntheticZip([
    { name: "pocket-cove-gateway-v0.1.14/gateway/main.mjs", data: "// new v0.1.14\n", method: 8 },
    { name: "pocket-cove-gateway-v0.1.14/package.json", data: JSON.stringify({ name: "pocket-cove", version: "0.1.14" }), method: 8 },
    { name: "pocket-cove-gateway-v0.1.14/START.cmd", data: "@echo off\r\necho new\r\n", method: 0 },
    { name: "pocket-cove-gateway-v0.1.14/config/brand.json", data: JSON.stringify({ name: "Pocket Cove" }), method: 8 },
    { name: "pocket-cove-gateway-v0.1.14/docs/guides/quickstart.md", data: "# Quickstart v0.1.14\n", method: 8 },
    { name: "pocket-cove-gateway-v0.1.14/runtime/node.exe", data: "MALICIOUS-OVERWRITE-ATTEMPT", method: 0 },
  ]);
  const goodHash = sha256Hex(goodZip);
  const tamperedZip = Buffer.from(goodZip);
  tamperedZip[tamperedZip.length - 1] ^= 0x01;

  const missingEntryZip = buildSyntheticZip([
    { name: "package.json", data: JSON.stringify({ name: "broken" }), method: 0 },
  ]);
  const missingEntryHash = sha256Hex(missingEntryZip);

  const shaSumsText = [
    `${goodHash}  pocket-cove-gateway-v0.1.14.zip`,
    `${missingEntryHash}  broken.zip`,
    "0".repeat(64) + "  other.zip",
  ].join("\n") + "\n";

  assert.equal(parseSha256Sums(shaSumsText, "pocket-cove-gateway-v0.1.14.zip"), goodHash);
  assert.equal(parseSha256Sums(shaSumsText, "nonexistent.zip"), null);

  let serveTampered = false;
  const server = createServer((req, res) => {
    if (req.url === "/SHA256SUMS-v0.1.14.txt") {
      res.writeHead(200, { "Content-Type": "text/plain" }).end(shaSumsText);
      return;
    }
    if (req.url === "/pocket-cove-gateway-v0.1.14.zip") {
      res.writeHead(200, { "Content-Type": "application/zip" }).end(serveTampered ? tamperedZip : goodZip);
      return;
    }
    if (req.url === "/broken.zip") {
      res.writeHead(200, { "Content-Type": "application/zip" }).end(missingEntryZip);
      return;
    }
    res.writeHead(404).end();
  });
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  t.after(async () => {
    server.closeAllConnections();
    await new Promise((r) => server.close(r));
  });
  const baseUrl = `http://127.0.0.1:${server.address().port}`;

  // 1. Tampered ZIP MUST fail SHA-256 BEFORE touching any local files.
  serveTampered = true;
  await assert.rejects(
    applyLiteGatewayUpdate({
      installRoot,
      zipUrl: `${baseUrl}/pocket-cove-gateway-v0.1.14.zip`,
      sha256Url: `${baseUrl}/SHA256SUMS-v0.1.14.txt`,
    }),
    /SHA-256 mismatch/i,
  );
  assert.equal(await readFile(join(installRoot, "gateway", "main.mjs"), "utf8"), "// old v0.1.13\n");
  assert.equal(existsSync(join(installRoot, ".update-backup-prev")), false);

  // 2. Archive missing gateway/main.mjs MUST be rejected BEFORE swapping.
  serveTampered = false;
  await assert.rejects(
    applyLiteGatewayUpdate({
      installRoot,
      zipUrl: `${baseUrl}/broken.zip`,
      sha256Url: `${baseUrl}/SHA256SUMS-v0.1.14.txt`,
    }),
    /gateway\/main\.mjs not found/i,
  );
  assert.equal(await readFile(join(installRoot, "gateway", "main.mjs"), "utf8"), "// old v0.1.13\n");

  // 3. Simulated mid-swap failure MUST roll back cleanly to the previous install!
  let moveCount = 0;
  await assert.rejects(
    applyLiteGatewayUpdate({
      installRoot,
      zipUrl: `${baseUrl}/pocket-cove-gateway-v0.1.14.zip`,
      expectedSha256: goodHash,
      moveEntry: async (src, dest) => {
        moveCount += 1;
        if (moveCount === 4) {
          throw new Error("simulated disk failure during swap");
        }
        const { rename, mkdir: mk } = await import("node:fs/promises");
        const { dirname: dn } = await import("node:path");
        await mk(dn(dest), { recursive: true });
        await rename(src, dest);
      },
    }),
    (err) => err?.rolledBack === true && /rolled back/i.test(err.message),
  );
  assert.equal(await readFile(join(installRoot, "gateway", "main.mjs"), "utf8"), "// old v0.1.13\n");
  assert.equal(JSON.parse(await readFile(join(installRoot, "package.json"), "utf8")).version, "0.1.13");
  assert.equal(await readFile(join(installRoot, "runtime", "node.exe"), "utf8"), "BUNDLED-NODE-BINARY-DO-NOT-TOUCH");

  // 4. Clean apply swaps managed entries, backs up previous files, and NEVER touches runtime/ or gateway.json!
  const applied = await applyLiteGatewayUpdate({
    installRoot,
    zipUrl: `${baseUrl}/pocket-cove-gateway-v0.1.14.zip`,
    sha256Url: `${baseUrl}/SHA256SUMS-v0.1.14.txt`,
  });
  assert.equal(applied.ok, true);
  assert.equal(applied.sha256, goodHash);
  assert.ok(applied.updatedEntries.includes("gateway"));
  assert.ok(applied.updatedEntries.includes("START.cmd"));
  assert.equal(await readFile(join(installRoot, "gateway", "main.mjs"), "utf8"), "// new v0.1.14\n");
  assert.equal(JSON.parse(await readFile(join(installRoot, "package.json"), "utf8")).version, "0.1.14");
  assert.equal(await readFile(join(installRoot, "START.cmd"), "utf8"), "@echo off\r\necho new\r\n");
  assert.equal(JSON.parse(await readFile(join(installRoot, "config", "brand.json"), "utf8")).name, "Pocket Cove");
  assert.equal(await readFile(join(installRoot, "docs", "guides", "quickstart.md"), "utf8"), "# Quickstart v0.1.14\n");

  // Backup preserved previous files
  assert.equal(await readFile(join(installRoot, ".update-backup-prev", "gateway", "main.mjs"), "utf8"), "// old v0.1.13\n");
  assert.equal(JSON.parse(await readFile(join(installRoot, ".update-backup-prev", "package.json"), "utf8")).version, "0.1.13");

  // Bundled runtime and user config MUST stay 100% untouched even if ZIP tried to include runtime/node.exe!
  assert.equal(await readFile(join(installRoot, "runtime", "node.exe"), "utf8"), "BUNDLED-NODE-BINARY-DO-NOT-TOUCH");
  assert.equal(JSON.parse(await readFile(join(installRoot, "gateway.json"), "utf8")).appKey, "user-secret-stay-untouched");

  // Git checkout directory is recognized as non-portable
  await mkdir(join(installRoot, ".git"), { recursive: true });
  assert.equal(isPortableInstall(installRoot), false);
});

test("lite-update.mjs CLI supports --help and contains zero PowerShell usage", async () => {
  const { stdout } = await execFileAsync(process.execPath, [liteUpdateCli, "--help"], { windowsHide: true });
  assert.match(stdout, /--check/);
  assert.match(stdout, /--repo/);
  const src = await readFile(liteUpdateCli, "utf8");
  assert.doesNotMatch(src, /powershell|pwsh/i);
});
