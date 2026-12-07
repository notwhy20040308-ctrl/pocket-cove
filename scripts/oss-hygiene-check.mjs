#!/usr/bin/env node
/**
 * Zero-dependency OSS & CI hygiene gate for Pocket Cove (Node.js 22+).
 *
 * Checks:
 *   1. Required root files exist and are non-empty.
 *   2. Unified Apache-2.0 license consistency (zero stray legacy copyleft license identifiers).
 *   3. Zero forbidden secret/artifact files committed.
 *   4. Zero private key PEM headers (except documented test fixture AppLogManagerTest.kt).
 *   5. START.cmd uses CRLF line endings and contains zero PowerShell invocations.
 *
 * Exit codes:
 *   0 — all checks passed
 *   1 — one or more hygiene violations detected (with actionable file:line output)
 */

import { execFileSync } from "node:child_process";
import { existsSync, readdirSync, readFileSync, statSync } from "node:fs";
import { basename, dirname, extname, join, relative, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const SCRIPT_DIR = dirname(fileURLToPath(import.meta.url));
const REPO_ROOT = resolve(process.argv[2] ? resolve(process.argv[2]) : join(SCRIPT_DIR, ".."));

const REQUIRED_ROOT_FILES = [
  "LICENSE",
  "NOTICE",
  "TRADEMARKS.md",
  "README.md",
  "SECURITY.md",
  "CONTRIBUTING.md",
  "package.json",
];

const FORBIDDEN_BASENAMES = new Set([
  "gateway.json",
  "local.properties",
  "agent-pocket-update-root.txt",
]);

const FORBIDDEN_EXTENSIONS = new Set([
  ".p12",
  ".keystore",
  ".pem",
  ".sqlite",
  ".apk",
]);

const PEM_ALLOWLIST = new Set([
  "android-compose/app/src/test/kotlin/com/lumi/agentpocket/diagnostics/AppLogManagerTest.kt",
]);

const SKIP_WALK_DIRS = new Set([
  ".git",
  "node_modules",
  ".gradle",
  "build",
]);

const BINARY_EXTENSIONS = new Set([
  ".png", ".jpg", ".jpeg", ".gif", ".webp", ".ico", ".bmp",
  ".woff", ".woff2", ".ttf", ".otf", ".eot",
  ".zip", ".gz", ".tar", ".tgz", ".jar", ".aar", ".so", ".dll", ".exe",
  ".pdf", ".mp4", ".mov", ".webm", ".mp3", ".wav", ".ogg",
  ".p12", ".pfx", ".keystore", ".jks", ".apk", ".aab", ".sqlite", ".db",
]);

// Construct patterns without embedding literal forbidden tokens in this script.
const STRAY_AGPL_RE = new RegExp("\\bAGPL" + "-3\\.0\\b", "i");
const PRIVATE_KEY_PEM_RE = new RegExp("-----" + "BEGIN (?:[A-Z0-9 ]+ )?PRIVATE KEY" + "-----");
const POWERSHELL_RE = /\b(?:powershell(?:\.exe)?|pwsh(?:\.exe)?)\b/i;

function toPosix(relPath) {
  return relPath.split("\\").join("/");
}

function cleanGitEnv() {
  const env = { ...process.env };
  for (const key of Object.keys(env)) {
    if (key.startsWith("GIT_CONFIG")) {
      delete env[key];
    }
  }
  return env;
}

function listRepoFiles(root) {
  try {
    const raw = execFileSync(
      "git",
      ["-C", root, "ls-files", "--cached", "--others", "--exclude-standard", "-z"],
      {
        env: cleanGitEnv(),
        encoding: "utf8",
        maxBuffer: 64 * 1024 * 1024,
        stdio: ["ignore", "pipe", "pipe"],
      },
    );
    const seen = new Set();
    const out = [];
    for (const entry of raw.split("\0")) {
      if (!entry) continue;
      const posix = toPosix(entry);
      if (seen.has(posix)) continue;
      seen.add(posix);
      const fullPath = join(root, posix);
      if (!existsSync(fullPath)) continue;
      const st = statSync(fullPath);
      if (st.isFile()) out.push(posix);
    }
    return { files: out, source: "git" };
  } catch {
    const out = [];
    function walk(dir) {
      for (const entry of readdirSync(dir, { withFileTypes: true })) {
        if (entry.isDirectory()) {
          if (SKIP_WALK_DIRS.has(entry.name)) continue;
          walk(join(dir, entry.name));
        } else if (entry.isFile()) {
          out.push(toPosix(relative(root, join(dir, entry.name))));
        }
      }
    }
    walk(root);
    return { files: out, source: "fs" };
  }
}

function isLikelyText(relPath, buffer) {
  const ext = extname(relPath).toLowerCase();
  if (BINARY_EXTENSIONS.has(ext)) return false;
  const sampleLen = Math.min(buffer.length, 8192);
  for (let i = 0; i < sampleLen; i++) {
    if (buffer[i] === 0) return false;
  }
  return true;
}

function findMatchingLines(text, regex) {
  const lines = text.split(/\r?\n/);
  const hits = [];
  for (let i = 0; i < lines.length; i++) {
    if (regex.test(lines[i])) {
      hits.push({ line: i + 1, snippet: lines[i].trim().slice(0, 120) });
    }
  }
  return hits;
}

function main() {
  const startedAt = Date.now();
  const failures = [];
  const fail = (check, file, line, message) => {
    failures.push({ check, file, line, message });
  };

  // 1. Required root files exist and are non-empty
  for (const name of REQUIRED_ROOT_FILES) {
    const fullPath = join(REPO_ROOT, name);
    if (!existsSync(fullPath) || !statSync(fullPath).isFile()) {
      fail("required-root-files", name, 1, "required root file is missing");
      continue;
    }
    if (statSync(fullPath).size === 0) {
      fail("required-root-files", name, 1, "required root file is empty");
    }
  }

  // Enumerate repo files once for checks 2-4
  const { files, source } = listRepoFiles(REPO_ROOT);

  // 2. Unified Apache-2.0 license consistency (zero stray legacy license tokens)
  const licensePath = join(REPO_ROOT, "LICENSE");
  if (existsSync(licensePath)) {
    const licenseText = readFileSync(licensePath, "utf8");
    if (!/Apache License/i.test(licenseText) || !/Version 2\.0,\s*January 2004/i.test(licenseText)) {
      fail("license-consistency", "LICENSE", 1, "LICENSE does not appear to be Apache License, Version 2.0");
    }
  }

  const pkgPath = join(REPO_ROOT, "package.json");
  if (existsSync(pkgPath)) {
    try {
      const pkgText = readFileSync(pkgPath, "utf8");
      const pkg = JSON.parse(pkgText);
      if (pkg.license !== "Apache-2.0") {
        const lineHit = findMatchingLines(pkgText, /"license"\s*:/)[0]?.line ?? 1;
        fail(
          "license-consistency",
          "package.json",
          lineHit,
          `expected "license": "Apache-2.0", found ${JSON.stringify(pkg.license)}`,
        );
      }
    } catch (error) {
      fail("license-consistency", "package.json", 1, `invalid JSON: ${error.message}`);
    }
  }

  const trademarksPath = join(REPO_ROOT, "TRADEMARKS.md");
  if (existsSync(trademarksPath)) {
    const tmText = readFileSync(trademarksPath, "utf8");
    if (!/Apache-2\.0/i.test(tmText) && !/Apache License,?\s*Version 2\.0/i.test(tmText)) {
      fail("license-consistency", "TRADEMARKS.md", 1, "TRADEMARKS.md does not reference Apache-2.0");
    }
  }

  // 3 & 4. Forbidden committed secret/artifact files + text scans (legacy license tokens & private key PEM headers)
  const pemHits = [];
  const agplHits = [];

  for (const relPath of files) {
    const base = basename(relPath).toLowerCase();
    const ext = extname(relPath).toLowerCase();
    if (FORBIDDEN_BASENAMES.has(base)) {
      fail("forbidden-artifacts", relPath, 1, `forbidden secret/config file committed (${base})`);
    } else if (FORBIDDEN_EXTENSIONS.has(ext)) {
      fail("forbidden-artifacts", relPath, 1, `forbidden secret/artifact extension committed (${ext})`);
    }

    const fullPath = join(REPO_ROOT, relPath);
    let buffer;
    try {
      buffer = readFileSync(fullPath);
    } catch {
      continue;
    }
    if (!isLikelyText(relPath, buffer)) continue;
    const text = buffer.toString("utf8");

    if (STRAY_AGPL_RE.test(text)) {
      for (const hit of findMatchingLines(text, STRAY_AGPL_RE)) {
        agplHits.push({ relPath, line: hit.line, snippet: hit.snippet });
      }
    }

    if (!PEM_ALLOWLIST.has(relPath) && PRIVATE_KEY_PEM_RE.test(text)) {
      for (const hit of findMatchingLines(text, PRIVATE_KEY_PEM_RE)) {
        pemHits.push({ relPath, line: hit.line, snippet: hit.snippet });
      }
    }
  }

  for (const hit of agplHits) {
    fail("license-consistency", hit.relPath, hit.line, `stray legacy license reference (${hit.snippet})`);
  }

  for (const hit of pemHits) {
    fail("private-key-pem", hit.relPath, hit.line, `private key PEM header found (${hit.snippet})`);
  }

  // 5. START.cmd uses CRLF line endings and contains zero PowerShell invocations
  const startCmdPath = join(REPO_ROOT, "START.cmd");
  if (!existsSync(startCmdPath) || !statSync(startCmdPath).isFile()) {
    fail("start-cmd", "START.cmd", 1, "START.cmd is missing");
  } else {
    const raw = readFileSync(startCmdPath, "utf8");
    const hasCrlf = raw.includes("\r\n");
    if (!hasCrlf) {
      fail("start-cmd", "START.cmd", 1, "START.cmd must use CRLF (\\r\\n) line endings");
    } else {
      let lineNo = 1;
      for (let i = 0; i < raw.length; i++) {
        const ch = raw[i];
        if (ch === "\r") {
          if (raw[i + 1] === "\n") {
            i++;
            lineNo++;
          } else {
            fail("start-cmd", "START.cmd", lineNo, "standalone CR line ending found (expected CRLF)");
            lineNo++;
          }
        } else if (ch === "\n") {
          fail("start-cmd", "START.cmd", lineNo, "LF-only line ending found (expected CRLF)");
          lineNo++;
        }
      }
    }
    for (const hit of findMatchingLines(raw, POWERSHELL_RE)) {
      fail("start-cmd", "START.cmd", hit.line, `PowerShell invocation is forbidden in START.cmd (${hit.snippet})`);
    }
  }

  const elapsedMs = Date.now() - startedAt;
  const checkNames = [
    "required-root-files",
    "license-consistency",
    "forbidden-artifacts",
    "private-key-pem",
    "start-cmd",
  ];
  const summaryRows = checkNames.map((name) => [name, !failures.some((item) => item.check === name)]);

  if (failures.length === 0) {
    console.log(`PASS oss-hygiene-check (${files.length} files via ${source}, ${elapsedMs}ms)`);
    for (const [name] of summaryRows) {
      console.log(`  [PASS] ${name}`);
    }
    process.exit(0);
  }

  console.error(`FAIL oss-hygiene-check (${failures.length} issue(s) across ${files.length} files via ${source}, ${elapsedMs}ms)`);
  for (const [name, ok] of summaryRows) {
    console.error(`  [${ok ? "PASS" : "FAIL"}] ${name}`);
  }
  console.error("");
  for (const item of failures) {
    console.error(`${item.file}:${item.line}: [${item.check}] ${item.message}`);
  }
  process.exit(1);
}

main();
