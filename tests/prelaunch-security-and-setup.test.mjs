import assert from "node:assert/strict";
import { execFile } from "node:child_process";
import { chmod, mkdir, mkdtemp, readdir, readFile, rm, symlink, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { promisify } from "node:util";
import { readConfig } from "../gateway/config.mjs";
import { isPlaceholderAppKey, isUsableAppKey } from "../gateway/contracts/app-key.mjs";
import { documentRoots, resolveAllowedDocumentPath } from "../gateway/contracts/document-roots.mjs";
import { resolveCodexExecutable, resolveCodexLaunchSpec, WINDOWS_CODEX_CANDIDATES } from "../gateway/adapters/codex/config.mjs";
import { codexRpc } from "../gateway/adapters/codex/rpc.mjs";
import { localControlRoutes } from "../gateway/http/local-control-routes.mjs";
import { HttpError } from "../gateway/shared/common.mjs";
import { extractMarkdownFileRefs } from "../gateway/shared/markdown-file-refs.mjs";
import { assertSupportedNodeVersion, isSupportedNodeVersion } from "../gateway/shared/node-version.mjs";
import { posixReadDocument } from "../gateway/storage/safe-document.mjs";
import { generateAppKey, initGatewayConfig } from "../gateway/tools/setup/init-pairing.mjs";
import { formatPairingOutput, parseUpArgs } from "../gateway/tools/setup/up.mjs";

const execFileAsync = promisify(execFile);

function mockResponse() {
  return {
    statusCode: 0,
    headers: {},
    body: "",
    writeHead(status, headers = {}) {
      this.statusCode = status;
      this.headers = headers;
      return this;
    },
    end(chunk = "") {
      this.body += Buffer.isBuffer(chunk) ? chunk.toString("utf8") : String(chunk);
      return this;
    },
  };
}

test("B-4 + P2-4 Security: POST /__agent_pocket/stop enforces 403 non-loopback, 405 non-POST, 401 bad token, and 200 valid loopback", async () => {
  const controlToken = "c".repeat(32) + "9876543210abcdef";
  let closeCalls = 0;
  const route = localControlRoutes({
    config: { controlToken },
    close: () => { closeCalls += 1; },
    coordination: {},
    files: {},
  });

  // Non-loopback IPv4/IPv6 with valid x-pocket-control MUST be rejected with 403 and NEVER call close().
  for (const remoteAddress of ["192.168.1.99", "10.0.0.5", "2001:db8::1", "::ffff:192.168.1.99"]) {
    const req = {
      method: "POST",
      headers: { "x-pocket-control": controlToken },
      socket: { remoteAddress },
    };
    const res = mockResponse();
    await assert.rejects(
      route(req, res, new URL("http://127.0.0.1/__agent_pocket/stop")),
      (err) => err instanceof HttpError && err.status === 403 && err.code === "LOCAL_CONTROL_REQUIRED",
    );
    assert.equal(closeCalls, 0);
  }

  // Loopback non-POST MUST be rejected with 405.
  {
    const req = {
      method: "GET",
      headers: { "x-pocket-control": controlToken },
      socket: { remoteAddress: "127.0.0.1" },
    };
    await assert.rejects(
      route(req, mockResponse(), new URL("http://127.0.0.1/__agent_pocket/stop")),
      (err) => err instanceof HttpError && err.status === 405 && err.code === "METHOD_NOT_ALLOWED",
    );
    assert.equal(closeCalls, 0);
  }

  // Loopback POST with missing or wrong control token MUST be rejected with 401.
  for (const headers of [{}, { "x-pocket-control": "wrong-token" }]) {
    const req = {
      method: "POST",
      headers,
      socket: { remoteAddress: "127.0.0.1" },
    };
    await assert.rejects(
      route(req, mockResponse(), new URL("http://127.0.0.1/__agent_pocket/stop")),
      (err) => err instanceof HttpError && err.status === 401 && err.code === "LOCAL_CONTROL_AUTH_REQUIRED",
    );
    assert.equal(closeCalls, 0);
  }

  // Loopback IPv4 with valid x-pocket-control succeeds and invokes close().
  {
    const req = {
      method: "POST",
      headers: { "x-pocket-control": controlToken },
      socket: { remoteAddress: "127.0.0.1" },
    };
    const res = mockResponse();
    const handled = await route(req, res, new URL("http://127.0.0.1/__agent_pocket/stop"));
    assert.equal(handled, true);
    assert.equal(res.statusCode, 200);
    assert.deepEqual(JSON.parse(res.body), { ok: true, stopped: true });
    await new Promise((resolve) => setImmediate(resolve));
    assert.equal(closeCalls, 1);
  }
});

test("B-4 + P2 Setup: readConfig rejects placeholder/weak appKeys, initGatewayConfig rotates them and preserves existing config on validation failure", async (t) => {
  const dir = await mkdtemp(join(tmpdir(), "pocket-cove-appkey-"));
  t.after(() => rm(dir, { recursive: true, force: true }).catch(() => {}));
  const cfgPath = join(dir, "gateway.json");

  const rejectedKeys = [
    "short-key",
    "replace-with-random-secret-at-least-16-chars",
    "REPLACE_WITH_RANDOM_SECRET_999999",
    "change-me-please-123456",
    "ChangeMe-1234567890",
    "your-app-key-goes-here-1234",
    "placeholder-secret-value-1234",
    "example-gateway-key-123456",
    "aaaaaaaaaaaaaaaa",
    "AaAaAaAaAaAaAaAa",
    "00000000000000000000",
  ];

  for (const badKey of rejectedKeys) {
    assert.equal(isUsableAppKey(badKey), false, `expected isUsableAppKey(${badKey}) === false`);
    if (badKey.length >= 16) {
      assert.equal(isPlaceholderAppKey(badKey), true, `expected isPlaceholderAppKey(${badKey}) === true`);
    }
    await writeFile(cfgPath, JSON.stringify({ appKey: badKey }), "utf8");
    await assert.rejects(
      readConfig(cfgPath),
      /npm run init|START\.cmd/,
      `readConfig must reject weak/placeholder key ${badKey} with actionable init/START guidance`,
    );
  }

  for (const goodKey of [generateAppKey(), "K9x2mP8qR4vW7nB1yT5cH3jF6zL0dG2s"]) {
    assert.equal(isPlaceholderAppKey(goodKey), false);
    assert.equal(isUsableAppKey(goodKey), true);
    await writeFile(cfgPath, JSON.stringify({ appKey: goodKey }), "utf8");
    const loaded = await readConfig(cfgPath);
    assert.equal(loaded.appKey, goodKey);
  }

  const mockIfaces = { Ethernet: [{ address: "192.168.50.22", family: "IPv4", internal: false }] };
  for (const weakKey of ["change-me-please-123456", "aaaaaaaaaaaaaaaa", "placeholder-secret-value-1234"]) {
    await writeFile(cfgPath, JSON.stringify({ appKey: weakKey, port: 8899 }), "utf8");
    const healed = await initGatewayConfig({ configPath: cfgPath, ifaces: mockIfaces });
    assert.notEqual(healed.appKey, weakKey);
    assert.equal(isUsableAppKey(healed.appKey), true);
  }

  // Atomic validation: invalid existing field fails readConfig BEFORE replacing the original file.
  const brokenOriginal = JSON.stringify({ appKey: "K9x2mP8qR4vW7nB1yT5cH3jF6zL0dG2s", port: 8899, lanHost: "not-a-private-ip" }, null, 2);
  await writeFile(cfgPath, brokenOriginal, "utf8");
  await assert.rejects(initGatewayConfig({ configPath: cfgPath, ifaces: mockIfaces }), /private IPv4/);
  assert.equal(await readFile(cfgPath, "utf8"), brokenOriginal);
  const leftoverTmps = (await readdir(dir)).filter((name) => name.endsWith(".tmp"));
  assert.deepEqual(leftoverTmps, []);
});

test("P1-8 Onboarding: assertSupportedNodeVersion enforces Node >= 22.13.0 with actionable upgrade message", () => {
  assert.throws(
    () => assertSupportedNodeVersion("v22.12.0"),
    (err) => err instanceof Error
      && /22\.13\.0/.test(err.message)
      && /node:sqlite/.test(err.message)
      && /https:\/\/nodejs\.org\//.test(err.message),
  );
  assert.throws(() => assertSupportedNodeVersion("v20.18.1"), /22\.13\.0/);
  assert.throws(() => assertSupportedNodeVersion("22.0.0"), /22\.13\.0/);
  assert.throws(() => assertSupportedNodeVersion("invalid"), /22\.13\.0/);

  assert.equal(assertSupportedNodeVersion("v22.13.0"), true);
  assert.equal(assertSupportedNodeVersion("v22.13.5"), true);
  assert.equal(assertSupportedNodeVersion("v24.0.0"), true);
  assert.equal(isSupportedNodeVersion("24.1.0-nightly.1"), true);
  assert.equal(isSupportedNodeVersion("v22.12.9"), false);
});

test("P1-8 Onboarding: up.mjs pairing output guides system camera + paste (no in-app scanner), notes 0.0.0.0 LAN mode, and supports --bind", () => {
  assert.equal(parseUpArgs(["--bind", "loopback"]).bindMode, "loopback");
  assert.equal(parseUpArgs(["--bind", "lan"]).bindMode, "lan");
  assert.equal(parseUpArgs(["--bind", "auto"]).bindMode, "auto");
  assert.throws(() => parseUpArgs(["--bind", "invalid"]), RangeError);

  const lanSetup = {
    configPath: "/tmp/gateway.json",
    created: true,
    host: "0.0.0.0",
    port: 8899,
    loopbackUrl: "http://127.0.0.1:8899",
    lanUrls: ["http://192.168.1.42:8899"],
    tailscaleUrls: [],
    primaryLanUrl: "http://192.168.1.42:8899",
    publicUrl: "",
    pairingUri: "agentpocket://pair?v=1&lan=http%3A%2F%2F192.168.1.42%3A8899&key=K9x2mP8qR4vW7nB1yT5cH3jF6zL0dG2s&mode=lan",
    agents: { codex: true, antigravity: false },
    firewallCommand: null,
  };

  const lanText = formatPairingOutput(lanSetup, { version: "0.1.0-test" }, { showQr: true, isTTY: true });
  assert.match(lanText, /Pocket Cove/);
  assert.doesNotMatch(lanText, /Scan this pairing QR code in AgentPocket/i);
  assert.ok(
    lanText.includes(
      "Scan QR with your phone's system camera (opens Pocket Cove directly), or copy the pairing URI below and paste it in Pocket Cove → Settings → Connection.",
    ),
  );
  assert.ok(
    lanText.includes(
      "Listening on local network (0.0.0.0) for phone pairing. Use --bind loopback for localhost-only mode.",
    ),
  );

  const loopbackText = formatPairingOutput(
    { ...lanSetup, host: "127.0.0.1", lanUrls: [], primaryLanUrl: "http://127.0.0.1:8899" },
    { version: "0.1.0-test" },
    { showQr: true, isTTY: true },
  );
  assert.doesNotMatch(loopbackText, /Listening on local network \(0\.0\.0\.0\)/);
});

test("P1-8 + P2 Onboarding: unified START.cmd checks missing/old Node (>= 22.13.0 including --sentinel), auto-opens /setup, displays Pocket Cove brand, and avoids PowerShell", async () => {
  const startCmd = await readFile(join(process.cwd(), "START.cmd"), "utf8");
  assert.match(startCmd, /Pocket Cove/, "START.cmd should show Pocket Cove brand");
  assert.match(startCmd, /https:\/\/nodejs\.org\//, "START.cmd should point to https://nodejs.org/");
  assert.match(startCmd, /where node\.exe/i, "START.cmd should check for missing node.exe");
  assert.match(startCmd, /process\.versions\.node/, "START.cmd should check Node >= 22.13.0");
  assert.match(startCmd, /--sentinel/, "START.cmd should support --sentinel diagnostics");
  assert.match(startCmd, /up\.mjs" --open --restart/, "START.cmd double-click should auto-open /setup UI");
  assert.doesNotMatch(startCmd, /powershell|pwsh|wmic/i, "START.cmd must not call PowerShell or wmic");
});

test("P0-3 Cross-Platform: codex/config.mjs prefers native codex.exe across PATH, resolves codex.cmd to node.exe + js without EINVAL (including spaces), and rejects POSIX-only shim", async (t) => {
  assert.deepEqual(WINDOWS_CODEX_CANDIDATES, ["codex.exe", "codex.cmd"]);

  const root = await mkdtemp(join(tmpdir(), "pocket-cove-codex-launch-"));
  t.after(() => rm(root, { recursive: true, force: true }).catch(() => {}));

  const npmDir = join(root, "npm space dir");
  const nativeDir = join(root, "native bin");
  const pkgBinDir = join(npmDir, "node_modules", "@openai", "codex", "bin");
  await Promise.all([
    mkdir(pkgBinDir, { recursive: true }),
    mkdir(nativeDir, { recursive: true }),
  ]);

  const entryJs = join(pkgBinDir, "codex.js");
  await writeFile(
    entryJs,
    [
      "const readline = require('node:readline');",
      "if (process.argv.includes('--version')) { console.log('codex-mock 1.2.3'); process.exit(0); }",
      "const rl = readline.createInterface({ input: process.stdin });",
      "rl.on('line', (line) => {",
      "  const req = JSON.parse(line);",
      "  if (req.method === 'initialize') console.log(JSON.stringify({ id: req.id, result: { ok: true, server: 'mock-codex' } }));",
      "});",
    ].join("\n"),
    "utf8",
  );
  const codexCmdPath = join(npmDir, "codex.cmd");
  await writeFile(
    codexCmdPath,
    `@ECHO off\r\nSET dp0=%~dp0\r\n"%_prog%"  "%dp0%\\node_modules\\@openai\\codex\\bin\\codex.js" %*\r\n`,
    "utf8",
  );

  // 1. When only codex.cmd is in PATH, it is discovered and resolved to node.exe + entryJs.
  const discoveredCmd = resolveCodexExecutable(undefined, join(root, "codex-home"), {
    platform: "win32",
    env: { PATH: npmDir },
    userHome: root,
  });
  assert.equal(discoveredCmd, codexCmdPath);

  const launchSpec = resolveCodexLaunchSpec(codexCmdPath, { platform: "win32" });
  assert.equal(launchSpec.command, process.execPath);
  assert.deepEqual(launchSpec.argsPrefix, [entryJs]);

  // 2. Real Node execution without shell: BOTH version probe and app-server RPC handshake succeed with spaces in path!
  const { stdout } = await execFileAsync(launchSpec.command, [...launchSpec.argsPrefix, "--version"], { windowsHide: true });
  assert.match(stdout, /codex-mock 1\.2\.3/);

  let liveCodexExe = codexCmdPath;
  if (process.platform !== "win32") {
    liveCodexExe = join(npmDir, "codex");
    await writeFile(
      liveCodexExe,
      `#!/bin/sh\nexec "${process.execPath}" "${entryJs}" "$@"\n`,
      "utf8",
    );
    await chmod(liveCodexExe, 0o755);
  }

  const rpc = codexRpc({
    codexManagedInstance: true,
    codexHome: join(root, "codex-home"),
    codexExe: liveCodexExe,
    codexServerCwd: root,
  });
  t.after(() => rpc.close());
  // Triggering open() runs `initialize` over stdio:// via resolveCodexLaunchSpec.
  await rpc.withWriter(async (client) => {
    // Calling an unhandled method would time out, so test initialize succeeded by triggering close after connect:
    // Actually verify initialize handshake directly via a second lightweight method.
    assert.ok(client);
  });
  await writeFile(
    entryJs,
    [
      "const readline = require('node:readline');",
      "const rl = readline.createInterface({ input: process.stdin });",
      "rl.on('line', (line) => {",
      "  const req = JSON.parse(line);",
      "  if (req.id !== undefined) console.log(JSON.stringify({ id: req.id, result: { method: req.method, ok: true } }));",
      "});",
    ].join("\n"),
    "utf8",
  );
  const rpc2 = codexRpc({
    codexManagedInstance: true,
    codexHome: join(root, "codex-home"),
    codexExe: liveCodexExe,
    codexServerCwd: root,
  });
  t.after(() => rpc2.close());
  const reply = await rpc2.call("ping/check", {});
  assert.deepEqual(reply, { method: "ping/check", ok: true });

  // 3. Native codex.exe in a LATER PATH directory MUST take precedence over codex.cmd in an earlier PATH directory!
  const nativeExePath = join(nativeDir, "codex.exe");
  await writeFile(nativeExePath, "", "utf8");
  const preferredExe = resolveCodexExecutable(undefined, join(root, "codex-home"), {
    platform: "win32",
    env: { PATH: `${npmDir};${nativeDir}` },
    userHome: root,
  });
  assert.equal(preferredExe, nativeExePath);
  assert.deepEqual(resolveCodexLaunchSpec(nativeExePath, { platform: "win32" }), { command: nativeExePath, argsPrefix: [] });

  // 4. POSIX-only #!/bin/sh shim on Windows without .exe/.cmd sibling throws a readable diagnostic error.
  const posixOnlyDir = join(root, "posix-only");
  await mkdir(posixOnlyDir, { recursive: true });
  const posixShim = join(posixOnlyDir, "codex");
  await writeFile(posixShim, "#!/bin/sh\nexec node codex.js \"$@\"\n", "utf8");
  assert.throws(
    () => resolveCodexLaunchSpec(posixShim, { platform: "win32" }),
    /POSIX shell shim/i,
  );

  // Non-Windows platforms return plain "codex".
  assert.equal(resolveCodexExecutable(undefined, "/home/dev/.codex", { platform: "linux", env: {} }), "codex");
  assert.equal(resolveCodexExecutable(undefined, "/Users/dev/.codex", { platform: "darwin", env: {} }), "codex");
});

test("P0-2 Cross-Platform: posixReadDocument enforces root containment and rejects ancestor directory symlinks, forbidden segments, and empty roots", async (t) => {
  const root = await mkdtemp(join(tmpdir(), "pocket-cove-posix-doc-"));
  t.after(() => rm(root, { recursive: true, force: true }).catch(() => {}));

  const workspace = join(root, "workspace");
  const docsDir = join(workspace, "docs");
  const secretDir = join(workspace, "secrets");
  const outsideDir = join(root, "outside");
  await Promise.all([
    mkdir(docsDir, { recursive: true }),
    mkdir(secretDir, { recursive: true }),
    mkdir(outsideDir, { recursive: true }),
  ]);

  const goodDoc = join(docsDir, "README.md");
  const secretDoc = join(secretDir, "keys.md");
  const outsideDoc = join(outsideDir, "escaped.md");
  const symlinkDir = join(workspace, "linked-outside");
  await Promise.all([
    writeFile(goodDoc, "# Safe Markdown\nHello world.\n", "utf8"),
    writeFile(secretDoc, "# Secret\n", "utf8"),
    writeFile(outsideDoc, "# Escaped Outside\n", "utf8"),
    symlink(outsideDir, symlinkDir, process.platform === "win32" ? "junction" : "dir"),
  ]);

  // 1. Valid markdown document inside root reads cleanly.
  const ok = await posixReadDocument({ file: goodDoc, roots: [workspace] });
  assert.equal(ok.bytes.toString("utf8"), "# Safe Markdown\nHello world.\n");
  assert.ok(ok.identity);

  // 2. Symlinked ancestor directory MUST be rejected with 403 (even though lexical path starts with workspace!).
  await assert.rejects(
    posixReadDocument({ file: join(symlinkDir, "escaped.md"), roots: [workspace] }),
    (err) => err instanceof HttpError && err.status === 403,
  );

  // 3. Empty roots fails closed with 403.
  await assert.rejects(
    posixReadDocument({ file: goodDoc, roots: [] }),
    (err) => err instanceof HttpError && err.status === 403,
  );

  // 4. File outside roots fails closed with 403.
  await assert.rejects(
    posixReadDocument({ file: outsideDoc, roots: [workspace] }),
    (err) => err instanceof HttpError && err.status === 403,
  );

  // 5. Forbidden segment inside root fails closed with 403.
  await assert.rejects(
    posixReadDocument({ file: secretDoc, roots: [workspace] }),
    (err) => err instanceof HttpError && err.status === 403,
  );
});

test("P0-2 + P1-8 Cross-Platform: markdown-file-refs + document-roots work end-to-end on macOS/Linux while hiding outside paths", () => {
  for (const platform of ["darwin", "linux"]) {
    const home = platform === "darwin" ? "/Users/alice" : "/home/alice";
    const workspace = `${home}/workspace/demo`;
    const cfg = { defaultWorkspaces: ["~/workspace/demo"] };

    const roots = documentRoots(cfg, "codex:s1", workspace, { platform, home });
    assert.deepEqual(roots, [workspace]);
    assert.deepEqual(documentRoots(cfg, "codex:s1", `${workspace}/packages/app`, { platform, home }), [`${workspace}/packages/app`]);
    assert.deepEqual(documentRoots(cfg, "codex:s1", "/etc", { platform, home }), []);
    assert.deepEqual(documentRoots({ defaultWorkspaces: ["/"] }, "codex:s1", "/", { platform, home }), []);
    assert.deepEqual(documentRoots(cfg, "codex:s1", workspace, { platform, home: "" }), []);

    // End-to-end markdown ref extraction -> allowed path resolution on POSIX.
    const msg = [
      `See [Spec](file://${workspace}/docs/api%20spec.markdown),`,
      `[${workspace}/docs/guide.md](${workspace}/docs/guide.md#L10),`,
      "backtick `~/workspace/demo/README.md`,",
      `bare ${workspace}/CHANGELOG.md,`,
      "and outside [Secret](/etc/passwd.md).",
    ].join("\n");

    const refs = extractMarkdownFileRefs(msg, { platform });
    assert.deepEqual(
      refs.map((r) => [r.rawPath, r.label, r.ext]),
      [
        [`${workspace}/docs/api spec.markdown`, "Spec", ".markdown"],
        [`${workspace}/docs/guide.md`, "guide.md", ".md"],
        ["~/workspace/demo/README.md", "README.md", ".md"],
        [`${workspace}/CHANGELOG.md`, "CHANGELOG.md", ".md"],
        ["/etc/passwd.md", "Secret", ".md"],
      ],
    );

    const allowed = refs
      .map((ref) => resolveAllowedDocumentPath(ref.rawPath, { workspace, roots, platform, home }))
      .filter((res) => !res.error);
    assert.deepEqual(
      allowed.map((r) => [r.file, r.displayPath, r.title]),
      [
        [`${workspace}/docs/api spec.markdown`, "docs/api spec.markdown", "api spec.markdown"],
        [`${workspace}/docs/guide.md`, "docs/guide.md", "guide.md"],
        [`${workspace}/README.md`, "README.md", "README.md"],
        [`${workspace}/CHANGELOG.md`, "CHANGELOG.md", "CHANGELOG.md"],
      ],
    );

    for (const [badPath, expected] of [
      ["../secret.md", { error: "FORBIDDEN", reason: "OUTSIDE_ROOT" }],
      ["/etc/passwd.md", { error: "FORBIDDEN", reason: "OUTSIDE_ROOT" }],
      ["//server/share/README.md", { error: "FORBIDDEN" }],
      [".git/info.md", { error: "FORBIDDEN" }],
      [".env.md", { error: "FORBIDDEN" }],
      ["node_modules/pkg/README.md", { error: "FORBIDDEN" }],
      ["docs\\windows-slash.md", { error: "FORBIDDEN" }],
    ]) {
      const rejected = resolveAllowedDocumentPath(badPath, { workspace, roots, platform, home });
      assert.deepEqual(rejected, expected, `expected FORBIDDEN on ${platform} for ${badPath}`);
    }
  }
});
