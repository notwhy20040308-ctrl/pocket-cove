import assert from "node:assert/strict";
import { mkdir, mkdtemp, rm, symlink, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { createPlatforms, platformDeclarations } from "../../gateway/adapters/index.mjs";
import { createPlatformRegistry } from "../../gateway/core/platform-registry.mjs";
import { createHttpGateway } from "../../gateway/http/server.mjs";
import { MAX_PREVIEW_BYTES } from "../../gateway/http/device-files.mjs";
import { sha } from "../../gateway/shared/common.mjs";

async function listen(server) {
  await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
  return "http://127.0.0.1:" + server.address().port;
}

async function createIsolatedGateway(dir, appKey, extraConfig = {}) {
  const directory = createPlatformRegistry(platformDeclarations);
  const gateway = await createHttpGateway({
    stateDir: join(dir, "state"),
    appKey,
    codexHome: join(dir, "codex"),
    antigravityBrain: join(dir, "brain"),
    antigravityUsageSnapshot: null,
    lumiDatabase: join(dir, "unused.sqlite"),
    lumiBaseUrl: "http://127.0.0.1:1",
    ...extraConfig,
  }, {
    directory,
    assemble: (cfg, ctx) => createPlatforms(cfg, ctx),
  });
  const origin = await listen(gateway.server);
  return { gateway, origin };
}

test("GET /api/device/files roots, list, and bounded preview work independently of delegation and enforce strict containment", async (t) => {
  const base = await mkdtemp(join(tmpdir(), "agentpocket-device-files-"));
  let gateway;
  t.after(async () => {
    if (gateway) {
      gateway.server.closeAllConnections?.();
      gateway.runtimeServer.closeAllConnections?.();
      await gateway.close();
    }
    await rm(base, { recursive: true, force: true });
  });

  const allowedRoot = join(base, "project-alpha");
  const docsDir = join(allowedRoot, "docs");
  const hiddenGitDir = join(allowedRoot, ".git");
  const outsideDir = join(base, "outside-secret");
  await mkdir(docsDir, { recursive: true });
  await mkdir(hiddenGitDir, { recursive: true });
  await mkdir(outsideDir, { recursive: true });

  const readmeText = "# Alpha Design\nRead-only paired-phone preview.\n";
  const readmeBytes = Buffer.from(readmeText, "utf8");
  await writeFile(join(allowedRoot, "README.md"), readmeBytes);
  await writeFile(join(docsDir, "plan.txt"), "Milestone B3\n", "utf8");
  await writeFile(join(allowedRoot, ".env"), "SECRET=do-not-expose\n", "utf8");
  await writeFile(join(hiddenGitDir, "config"), "[core]\n", "utf8");
  await writeFile(join(outsideDir, "secret.txt"), "TOP_SECRET_OUTSIDE\n", "utf8");

  // Large UTF-8 file with multi-byte CJK characters crossing the 64 KiB boundary.
  const largePrefix = "A".repeat(MAX_PREVIEW_BYTES - 1);
  const largeText = largePrefix + "汉" + "Z".repeat(2048);
  await writeFile(join(docsDir, "large.txt"), largeText, "utf8");

  // Binary file with NUL bytes.
  await writeFile(join(docsDir, "blob.bin"), Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x00, 0x01, 0x02]));

  // Directory junction / symlink escape inside allowedRoot pointing to outsideDir.
  const escapeLink = join(allowedRoot, "escape-link");
  await symlink(outsideDir, escapeLink, process.platform === "win32" ? "junction" : "dir");

  const appKey = "device-files-test-app-key-123456";
  const created = await createIsolatedGateway(base, appKey, {
    documentRoots: [allowedRoot],
  });
  gateway = created.gateway;
  const origin = created.origin;
  const headers = { "x-pocket-app-key": appKey };

  // 1. Roots endpoint works with zero PC-to-PC delegation grants configured (T05 independence).
  const rootsRes = await fetch(origin + "/api/device/files/roots", { headers });
  assert.equal(rootsRes.status, 200);
  const rootsBody = await rootsRes.json();
  assert.equal(rootsBody.ok, true);
  assert.equal(rootsBody.permission, "read_only");
  assert.equal(rootsBody.writable, false);
  assert.equal(rootsBody.independentOfDelegation, true);
  assert.equal(rootsBody.maxPreviewBytes, MAX_PREVIEW_BYTES);
  assert.equal(rootsBody.roots.length, 1);
  const root = rootsBody.roots[0];
  assert.equal(root.label, "project-alpha");
  assert.equal(root.permission, "read_only");
  assert.equal(root.writable, false);
  assert.equal(root.independentOfDelegation, true);
  assert.match(root.id, /^r_[a-f0-9]{12}$/);

  // Same roots endpoint via /m/v1/json/ mobile transport.
  const mobileRootsRes = await fetch(origin + "/m/v1/json/device/files/roots", { headers });
  assert.equal(mobileRootsRes.status, 200);
  assert.deepEqual(await mobileRootsRes.json(), rootsBody);

  // 2. List root directory: exposes docs + README.md, filters out .env, .git, and escape-link symlink.
  const listRootRes = await fetch(`${origin}/api/device/files/list?root=${root.id}`, { headers });
  assert.equal(listRootRes.status, 200);
  const listRootBody = await listRootRes.json();
  assert.equal(listRootBody.ok, true);
  assert.equal(listRootBody.permission, "read_only");
  assert.equal(listRootBody.independentOfDelegation, true);
  assert.equal(listRootBody.path, "");
  assert.deepEqual(
    listRootBody.entries.map(e => ({ name: e.name, relativePath: e.relativePath, isDir: e.isDir })),
    [
      { name: "docs", relativePath: "docs", isDir: true },
      { name: "README.md", relativePath: "README.md", isDir: false },
    ],
  );
  const readmeEntry = listRootBody.entries.find(e => e.name === "README.md");
  assert.equal(readmeEntry.size, readmeBytes.length);
  assert.ok(readmeEntry.mtimeMs > 0);

  // 3. List subdirectory via /m/v1/json/ transport.
  const listSubRes = await fetch(`${origin}/m/v1/json/device/files/list?root=${root.id}&path=docs`, { headers });
  assert.equal(listSubRes.status, 200);
  const listSubBody = await listSubRes.json();
  assert.equal(listSubBody.path, "docs");
  assert.deepEqual(
    listSubBody.entries.map(e => e.relativePath),
    ["docs/blob.bin", "docs/large.txt", "docs/plan.txt"],
  );

  // 4. Preview small UTF-8 file: exact content, byteLength, SHA-256, truncated=false.
  const previewRes = await fetch(`${origin}/api/device/files/preview?root=${root.id}&path=README.md`, { headers });
  assert.equal(previewRes.status, 200);
  const previewBody = await previewRes.json();
  assert.equal(previewBody.ok, true);
  assert.equal(previewBody.permission, "read_only");
  assert.equal(previewBody.independentOfDelegation, true);
  assert.equal(previewBody.path, "README.md");
  assert.equal(previewBody.name, "README.md");
  assert.equal(previewBody.content, readmeText);
  assert.equal(previewBody.truncated, false);
  assert.equal(previewBody.byteLength, readmeBytes.length);
  assert.equal(previewBody.previewByteLength, readmeBytes.length);
  assert.equal(previewBody.sha256, sha(readmeBytes));
  assert.equal(previewBody.sha256Scope, "full");

  // 5. Preview large UTF-8 file: bounded <= 64 KiB, cleanly avoids split multi-byte UTF-8 tail, truncated=true.
  const largeRes = await fetch(`${origin}/m/v1/json/device/files/preview?root=${root.id}&path=${encodeURIComponent("docs/large.txt")}`, { headers });
  assert.equal(largeRes.status, 200);
  const largeBody = await largeRes.json();
  assert.equal(largeBody.truncated, true);
  assert.equal(largeBody.byteLength, Buffer.byteLength(largeText, "utf8"));
  assert.equal(largeBody.previewByteLength, MAX_PREVIEW_BYTES - 1);
  assert.equal(largeBody.content, largePrefix);
  assert.equal(largeBody.sha256, sha(Buffer.from(largePrefix, "utf8")));
  assert.equal(largeBody.sha256Scope, "preview");

  // 6. Binary file rejected honestly with 415.
  const binRes = await fetch(`${origin}/api/device/files/preview?root=${root.id}&path=${encodeURIComponent("docs/blob.bin")}`, { headers });
  assert.equal(binRes.status, 415);
  assert.equal((await binRes.json()).error, "BINARY_FILE_NOT_PREVIEWABLE");

  // 7. Traversal `..`, absolute paths, forbidden segments, symlink escapes, and unconfigured roots are all rejected with 403/400.
  const rejectedRequests = [
    ["list .. traversal", `/api/device/files/list?root=${root.id}&path=${encodeURIComponent("../outside-secret")}`, [400, 403]],
    ["preview .. traversal", `/api/device/files/preview?root=${root.id}&path=${encodeURIComponent("../outside-secret/secret.txt")}`, [400, 403]],
    ["preview nested ..", `/api/device/files/preview?root=${root.id}&path=${encodeURIComponent("docs/../../outside-secret/secret.txt")}`, [400, 403]],
    ["list symlink escape", `/api/device/files/list?root=${root.id}&path=escape-link`, [403]],
    ["preview symlink escape", `/api/device/files/preview?root=${root.id}&path=${encodeURIComponent("escape-link/secret.txt")}`, [403]],
    ["preview nonexistent via symlink escape", `/api/device/files/preview?root=${root.id}&path=${encodeURIComponent("escape-link/missing.txt")}`, [403]],
    ["preview forbidden .env", `/api/device/files/preview?root=${root.id}&path=.env`, [403]],
    ["list forbidden .git", `/api/device/files/list?root=${root.id}&path=.git`, [403]],
    ["unconfigured root id", `/api/device/files/list?root=r_deadbeef1234`, [403]],
    ["absolute path rejected", `/api/device/files/preview?root=${root.id}&path=${encodeURIComponent(join(outsideDir, "secret.txt"))}`, [400, 403]],
    ["missing path for preview", `/api/device/files/preview?root=${root.id}`, [400]],
  ];
  for (const [label, urlPath, allowedStatuses] of rejectedRequests) {
    const res = await fetch(origin + urlPath, { headers });
    assert.ok(allowedStatuses.includes(res.status), `${label}: expected ${allowedStatuses.join("/")} got ${res.status}`);
    const body = await res.json();
    assert.equal(body.ok, false, label);
  }

  // 8. Write methods strictly rejected (zero write expansion).
  for (const method of ["POST", "PUT", "PATCH", "DELETE"]) {
    const lanWrite = await fetch(`${origin}/api/device/files/preview?root=${root.id}&path=README.md`, {
      method,
      headers: { ...headers, "content-type": "application/json" },
      body: "{}",
    });
    assert.equal(lanWrite.status, 405, `LAN ${method}`);
    const mobileWrite = await fetch(`${origin}/m/v1/json/device/files/preview?root=${root.id}&path=README.md`, {
      method,
      headers: { ...headers, "content-type": "application/json" },
      body: "{}",
    });
    assert.equal(mobileWrite.status, 404, `m/v1 ${method}`);
  }
});

test("explicit empty documentRoots or allowedFileRoots disables file browser roots cleanly", async (t) => {
  const base = await mkdtemp(join(tmpdir(), "agentpocket-device-files-empty-"));
  let gateway;
  t.after(async () => {
    if (gateway) {
      gateway.server.closeAllConnections?.();
      gateway.runtimeServer.closeAllConnections?.();
      await gateway.close();
    }
    await rm(base, { recursive: true, force: true });
  });

  const workspace = join(base, "ws");
  await mkdir(workspace, { recursive: true });
  const appKey = "device-files-empty-app-key-123456";
  const created = await createIsolatedGateway(base, appKey, {
    defaultWorkspaces: [workspace],
    documentRoots: [],
  });
  gateway = created.gateway;

  const res = await fetch(created.origin + "/api/device/files/roots", {
    headers: { "x-pocket-app-key": appKey },
  });
  assert.equal(res.status, 200);
  const body = await res.json();
  assert.equal(body.ok, true);
  assert.equal(body.permission, "read_only");
  assert.deepEqual(body.roots, []);
});

test("allowedFileRoots overrides defaultWorkspaces and works over Tailscale private ingress", async (t) => {
  const { createPrivateIngress } = await import("../../gateway/http/tailscale-ingress.mjs");
  const base = await mkdtemp(join(tmpdir(), "agentpocket-device-files-ts-"));
  let gateway;
  let ingress;
  t.after(async () => {
    if (ingress) {
      ingress.closeAllConnections?.();
      await new Promise(resolve => ingress.close(resolve));
    }
    if (gateway) {
      gateway.server.closeAllConnections?.();
      gateway.runtimeServer.closeAllConnections?.();
      await gateway.close();
    }
    await rm(base, { recursive: true, force: true });
  });

  const wsDir = join(base, "default-ws");
  const allowedDir = join(base, "allowed-only");
  await mkdir(wsDir, { recursive: true });
  await mkdir(allowedDir, { recursive: true });
  await writeFile(join(wsDir, "ws.txt"), "workspace\n", "utf8");
  await writeFile(join(allowedDir, "notes.txt"), "allowed-root-only\n", "utf8");

  const appKey = "device-files-ts-app-key-12345678";
  const phone = "100.64.0.42";
  const created = await createIsolatedGateway(base, appKey, {
    defaultWorkspaces: [wsDir],
    allowedFileRoots: [allowedDir],
  });
  gateway = created.gateway;
  ingress = createPrivateIngress([phone], gateway.server.address().port);
  const tsOrigin = await listen(ingress);
  const tsHeaders = {
    "x-pocket-app-key": appKey,
    "x-forwarded-for": phone,
    "tailscale-user-login": "operator",
  };

  const rootsRes = await fetch(tsOrigin + "/api/device/files/roots", { headers: tsHeaders });
  assert.equal(rootsRes.status, 200);
  const rootsBody = await rootsRes.json();
  assert.equal(rootsBody.roots.length, 1);
  assert.equal(rootsBody.roots[0].label, "allowed-only");

  const previewRes = await fetch(
    `${tsOrigin}/api/device/files/preview?root=${rootsBody.roots[0].id}&path=notes.txt`,
    { headers: tsHeaders },
  );
  assert.equal(previewRes.status, 200);
  const previewBody = await previewRes.json();
  assert.equal(previewBody.content, "allowed-root-only\n");
  assert.equal(previewBody.permission, "read_only");
  assert.equal(previewBody.independentOfDelegation, true);
});

