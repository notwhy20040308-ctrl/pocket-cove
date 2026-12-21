import assert from "node:assert/strict";
import { link, mkdir, mkdtemp, rm, symlink, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import vm from "node:vm";
import { createGateway } from "../../gateway/create-gateway.mjs";
import { readConfig } from "../../gateway/config.mjs";
import { MAX_HTML_DOCUMENT_BYTES, documentPreview } from "../../gateway/application/document-preview.mjs";
import { documentStorage } from "../../gateway/storage/safe-document.mjs";
import { readActivityRecords } from "../../gateway/adapters/codex/activity-records.mjs";
import { redactTextForPreview } from "../../gateway/shared/document-redaction.mjs";
import { extractMarkdownFileRefs, mayContainMarkdownFileRefs } from "../../gateway/shared/markdown-file-refs.mjs";
import { documentRoots, resolveAllowedDocumentPath } from "../../gateway/contracts/document-roots.mjs";
import { LINE_DELTA_FORMAT, applyLineDelta, createLineDelta } from "../../gateway/shared/line-delta.mjs";
import { sha } from "../../gateway/shared/common.mjs";
import { permitted } from "../../gateway/contracts/mobile-routes.mjs";

const EVIDENCE_BASE = process.env.AGENT_POCKET_EVIDENCE ?? tmpdir();
const pemBegin = (kind = "") => ["-----" + "BEGIN", kind, "PRIVATE KEY" + "-----"].filter(Boolean).join(" ");
const pemEnd = (kind = "") => ["-----" + "END", kind, "PRIVATE KEY" + "-----"].filter(Boolean).join(" ");
const APP_KEY = "synthetic-p3-diff-doc-preview-key";
const toFileUri = (p) => "file://" + (p.startsWith("/") ? "" : "/") + p.replaceAll("\\", "/");

async function listen(server) {
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  return "http://127.0.0.1:" + server.address().port;
}

function when(offsetSec) {
  return new Date(Date.UTC(2026, 11, 1, 10, 0, offsetSec)).toISOString();
}

function codexRow(type, payload, offsetSec) {
  return JSON.stringify({ type, payload, timestamp: when(offsetSec) });
}

function agRow(stepIndex, type, offsetSec, extra = {}) {
  return JSON.stringify({
    step_index: stepIndex,
    type,
    source: extra.source ?? "MODEL",
    status: extra.status ?? "DONE",
    created_at: when(offsetSec),
    ...extra,
  });
}

test("redactTextForPreview redacts multi-line PEM blocks in diffs and markdown, strips absolute headers, and redacts before UTF-8 truncation", () => {
  const diffWithPemAndSecrets = [
    "diff --git a/D:/private-user/repo/src/auth.ts b/D:/private-user/repo/src/auth.ts",
    "--- a/D:/private-user/repo/src/auth.ts",
    "+++ b/D:/private-user/repo/src/auth.ts",
    "@@ -1,10 +1,12 @@",
    " const header = 'Authorization: Bearer super-secret-jwt-token-12345';",
    "-api_key=sk-proj-oldSecretKey99887766",
    "+api_key=sk-proj-newSecretKey11223344",
    "+const gh = 'ghp_1234567890abcdef1234';",
    "+const goog = 'AIzaSyD-ExampleSecretKey1234567890';",
    "+const aws = 'AKIAIOSFODNN7EXAMPLE';",
    "+OPENAI_API_KEY=sk-live-envsecret9999",
    "+DB_PASSWORD=hunter2-very-secret",
    "-token=old_tok_secret_value",
    " secret=context_secret_value",
    "+" + pemBegin("RSA"),
    "+MIIEpAIBAAKCAQEAsuperSecretPemLineOne1234567890",
    " MIIEpAIBAAKCAQEAsuperSecretPemContextLine234567",
    "-MIIEpAIBAAKCAQEAsuperSecretPemRemovedLine345678",
    "+" + pemEnd("RSA"),
    " export const ok = true;",
  ].join("\n");

  const result = redactTextForPreview(diffWithPemAndSecrets, {
    maxBytes: 65536,
    stripAbsolutePathHeaders: true,
    fileLabel: "src/auth.ts",
  });

  assert.equal(result.truncated, false);
  assert.equal(result.byteLength, Buffer.byteLength(result.text, "utf8"));
  assert.match(result.text, /^diff --git a\/src\/auth\.ts b\/src\/auth\.ts/m);
  assert.match(result.text, /^--- a\/src\/auth\.ts$/m);
  assert.match(result.text, /^\+\+\+ b\/src\/auth\.ts$/m);
  assert.match(result.text, /^\+\[REDACTED PRIVATE KEY\]$/m);
  assert.match(result.text, /export const ok = true;/);
  assert.doesNotMatch(
    result.text,
    /private-user|super-secret-jwt|oldSecretKey|newSecretKey|ghp_1234|AIzaSyD|AKIAIOSF|envsecret9999|hunter2|old_tok_secret|context_secret_value|superSecretPem/
  );

  // Redact FIRST, then truncate by UTF-8 byte boundary (no partial secret leak, no broken UTF-8).
  const prefix = "安全中文段落".repeat(12) + "\n";
  const boundarySecret = `Authorization: Bearer boundary-secret-token-xyz987\n${pemBegin()}\nSECRET_PEM_BODY_XYZ\n${pemEnd()}\n`;
  const maxBytes = Buffer.byteLength(prefix, "utf8") + 28;
  const truncated = redactTextForPreview(prefix + boundarySecret + "尾部内容".repeat(40), { maxBytes });
  assert.equal(truncated.truncated, true);
  assert.ok(truncated.byteLength <= maxBytes);
  assert.equal(truncated.byteLength, Buffer.byteLength(truncated.text, "utf8"));
  assert.ok(!truncated.text.includes("\uFFFD"));
  assert.doesNotMatch(truncated.text, /boundary-secret|SECRET_PEM_BODY/);

  // Unclosed PEM block truncated by maxInputBytes still leaks zero key body lines.
  const hugePem = `${pemBegin("OPENSSH")}\n` + "SECRET_KEY_BODY_LINE\n".repeat(400) + `${pemEnd("OPENSSH")}\n`;
  const capped = redactTextForPreview(hugePem, { maxInputBytes: 512, maxBytes: 256 });
  assert.equal(capped.truncated, true);
  assert.doesNotMatch(capped.text, /SECRET_KEY_BODY_LINE/);
  assert.match(capped.text, /\[REDACTED PRIVATE KEY\]/);
});

test("redactTextForPreview preserves HTML script/style/JSON syntax and code calls while still redacting real secrets", () => {
  const html = [
    "<!doctype html>",
    "<html><head>",
    "<style>:root { --accent-key: var(--theme-accent); }</style>",
    "</head><body>",
    "<!-- <script> commented tag must not disable redaction below -->",
    "<pre>DB_PASSWORD=hunter2-unquoted-env</pre>",
    '<script id="preview-data" type="application/json">{"levels":[{"id":0,"token":42}],"api_key":"secret-json-val"}</script>',
    "<script",
    '  id="viewer-main">',
    "  function vecNorm(v) { return v; }",
    "  var defaultKey = 1;",
    "  var L_KEY = vecNorm([-0.72, -0.45, 0.78]);",
    "  var SORT_KEY = defaultKey;",
    '  var api_key = "sk-live-secret998877";',
    '  var db_password = "quoted-js-password";',
    "  // Authorization: Bearer inline-comment-jwt-9999",
    "</script>",
    "<div> token=plain_outside_token </div>",
    "</body></html>",
  ].join("\n");

  const result = redactTextForPreview(html, {
    maxBytes: 65536,
    maxInputBytes: 65536,
    htmlCodeSafe: true,
  });

  assert.equal(result.truncated, false);
  // Valid JS & JSON expressions inside <script> must NOT be mangled into [REDACTED] syntax errors.
  assert.ok(result.text.includes("var L_KEY = vecNorm([-0.72, -0.45, 0.78]);"));
  assert.ok(result.text.includes("var SORT_KEY = defaultKey;"));
  assert.ok(result.text.includes("--accent-key: var(--theme-accent);"));
  // Real quoted secrets, known tokens, auth headers, and outside unquoted secrets MUST be redacted.
  assert.ok(result.text.includes('var api_key = "[REDACTED]";'));
  assert.ok(result.text.includes('var db_password = "[REDACTED]";'));
  assert.ok(result.text.includes('"api_key":"[REDACTED]"'));
  assert.ok(result.text.includes("token=[REDACTED]"));
  assert.doesNotMatch(
    result.text,
    /sk-live-secret998877|quoted-js-password|secret-json-val|inline-comment-jwt-9999|plain_outside_token/
  );

  // Every <script> block in the redacted HTML must remain syntactically valid JS / JSON.
  const jsonMatch = /<script id="preview-data"[^>]*>([\s\S]*?)<\/script>/.exec(result.text);
  assert.ok(jsonMatch);
  const parsed = JSON.parse(jsonMatch[1]);
  assert.equal(parsed.levels[0].token, 42);
  assert.equal(parsed.api_key, "[REDACTED]");

  const jsMatch = /<script[\s\S]*?id="viewer-main">([\s\S]*?)<\/script>/.exec(result.text);
  assert.ok(jsMatch);
  assert.doesNotThrow(() => new vm.Script(jsMatch[1]));

  // Even outside HTML mode (e.g. diffs/markdown), function calls like `vecNorm([-0.72, ...])` must not be mangled.
  const codeDiff = [
    "+var L_KEY = vecNorm([-0.72, -0.45, 0.78]);",
    "+DB_PASSWORD=hunter2-very-secret",
  ].join("\n");
  const diffRes = redactTextForPreview(codeDiff, { maxBytes: 4096 });
  assert.ok(diffRes.text.includes("+var L_KEY = vecNorm([-0.72, -0.45, 0.78]);"));
  assert.ok(diffRes.text.includes("+DB_PASSWORD=[REDACTED]"));
});

test("extractMarkdownFileRefs and documentRoots parse cleanly and stay separate from mediaRoots", () => {
  const raw = [
    "Read [Project Guide](docs/guide.md#L10-L20), [Spec](file:///D:/repo/docs/api%20spec.markdown),",
    "backtick `docs/notes.md`, abs `D:\\repo\\README.md`, and bare file:///D:/repo/CHANGELOG.md.",
    "Skip web [Web](https://example.com/README.md), image ![img](D:/repo/pic.png), and fenced code:",
    "```md",
    "[Ignored](docs/inside-fence.md)",
    "`D:/repo/ignored.md`",
    "```",
  ].join("\n");

  const winOpts = { platform: "win32" };
  const refs = extractMarkdownFileRefs(raw, winOpts);
  assert.deepEqual(
    refs.map((r) => [r.refIndex, r.rawPath, r.label, r.ext]),
    [
      [0, "docs/guide.md", "Project Guide", ".md"],
      [1, "D:/repo/docs/api spec.markdown", "Spec", ".markdown"],
      [2, "docs/notes.md", "notes.md", ".md"],
      [3, "D:\\repo\\README.md", "README.md", ".md"],
      [4, "D:/repo/CHANGELOG.md", "CHANGELOG.md", ".md"],
    ]
  );

  // documentRoots stays separate from richMediaRoots, while allowing own-session brain dir & paired toolMediaWorkspaces roots.
  const cfg = {
    defaultWorkspaces: ["D:/workspace/demo"],
    richMediaRoots: { "codex:s1": ["D:/sandbox/RichOnly"], "antigravity:a1": ["D:/sandbox/RichOnly"] },
    toolMediaWorkspaces: {
      "D:/workspace/demo": {
        worktreeParent: "D:/workspace/.worktrees/demo",
        roots: ["D:/sandbox/Artifacts"],
      },
    },
    antigravityBrain: "D:/brain-dir",
  };
  assert.deepEqual(documentRoots(cfg, "codex:s1", "D:/workspace/demo", winOpts), ["D:\\workspace\\demo", "D:\\sandbox\\Artifacts"]);
  assert.deepEqual(
    documentRoots(cfg, "codex:s1", "D:/workspace/.worktrees/demo/feat-a", winOpts),
    ["D:\\workspace\\.worktrees\\demo\\feat-a", "D:\\sandbox\\Artifacts"]
  );
  assert.deepEqual(
    documentRoots(cfg, "antigravity:a1", "D:/workspace/demo", winOpts),
    ["D:\\workspace\\demo", "D:\\sandbox\\Artifacts", "D:\\brain-dir\\a1"]
  );
  assert.deepEqual(documentRoots(cfg, "antigravity:a1", "D:/other-unregistered", winOpts), ["D:\\brain-dir\\a1"]);
  assert.deepEqual(documentRoots(cfg, "antigravity:a2", "D:/other-unregistered", winOpts), ["D:\\brain-dir\\a2"]);
  assert.deepEqual(documentRoots(cfg, "codex:s1", "D:/other-unregistered", winOpts), []);
  assert.deepEqual(documentRoots(cfg, "antigravity:../escape", "D:/other-unregistered", winOpts), []);
  assert.ok(!documentRoots(cfg, "codex:s1", "D:/workspace/demo", winOpts).some((r) => r.includes("RichOnly")));
  assert.ok(!documentRoots(cfg, "antigravity:a1", "D:/workspace/demo", winOpts).some((r) => r.includes("RichOnly")));
  assert.deepEqual(documentRoots({ ...cfg, documentRoots: [] }, "codex:s1", "D:/workspace/demo", winOpts), []);
  assert.deepEqual(documentRoots({ ...cfg, documentRoots: [] }, "antigravity:a1", "D:/workspace/demo", winOpts), []);
  assert.deepEqual(
    documentRoots({ ...cfg, documentRoots: ["D:/workspace/demo/docs"] }, "codex:s1", "D:/workspace/demo", winOpts),
    ["D:\\workspace\\demo\\docs"]
  );
  assert.deepEqual(
    documentRoots({ ...cfg, documentRoots: { "codex:s1": [] } }, "codex:s1", "D:/workspace/demo", winOpts),
    []
  );
});

test("extraDocumentRoots add only the configured Markdown directories and honor explicit overrides", () => {
  const workspace = "D:/workspace/demo";
  const reviews = "D:/sandbox/AgentPocket/reviews";
  const designs = "D:/sandbox/AgentPocket/designs";
  const config = {
    defaultWorkspaces: [workspace],
    extraDocumentRoots: [reviews, reviews + "/", designs, "D:/", "D:/sandbox/AgentPocket/keys"],
  };
  const pathOpts = { platform: "win32" };
  const sessionId = "codex:s1";
  const roots = documentRoots(config, sessionId, workspace, pathOpts);
  assert.equal(roots.length, 3);
  const check = (file) => resolveAllowedDocumentPath(file, { workspace, roots, ...pathOpts });
  for (const [file, name] of [
    [reviews + "/review.md", "review.md"],
    [designs + "/design.markdown", "design.markdown"],
    ["README.md", "README.md"],
  ]) {
    assert.equal(check(file).displayPath, name);
  }
  for (const file of [
    reviews + "-sibling/review.md",
    reviews + "/../escape.md",
    reviews + "/.git/../review.md",
    reviews + "/keys/key.md",
    reviews + "/secrets/secret.md",
    designs + "/.env.md",
  ]) {
    assert.equal(check(file).error, "FORBIDDEN", file);
  }
  assert.equal(check(designs + "/program.js").error, "UNSUPPORTED_TYPE");
  assert.deepEqual(documentRoots({ ...config, documentRoots: [] }, sessionId, workspace, pathOpts), []);
  assert.deepEqual(documentRoots({ ...config, documentRoots: { [sessionId]: [] } }, sessionId, workspace, pathOpts), []);
  const narrowed = documentRoots({ ...config, documentRoots: [workspace + "/docs"] }, sessionId, workspace, pathOpts);
  assert.equal(narrowed.length, 3);
  assert.equal(resolveAllowedDocumentPath("README.md", { workspace, roots: narrowed, ...pathOpts }).error, "FORBIDDEN");
  assert.equal(resolveAllowedDocumentPath(reviews + "/review.md", { roots: narrowed, ...pathOpts }).title, "review.md");
});

async function setupFixture(t) {
  await mkdir(EVIDENCE_BASE, { recursive: true });
  const root = await mkdtemp(join(EVIDENCE_BASE, "p3-diff-doc-"));
  let gateway;
  t.after(async () => {
    try {
      gateway?.server?.closeAllConnections?.();
      gateway?.runtimeServer?.closeAllConnections?.();
      await gateway?.close();
    } finally {
      await rm(root, { recursive: true, force: true });
    }
  });

  const workspace = join(root, "proj");
  const docsDir = join(workspace, "docs");
  const srcDir = join(workspace, "src");
  const mediaOutsideDir = join(root, "media-artifacts");
  const outsideDir = join(root, "outside-workspace");
  const reviewsDir = join(root, "reviews");
  const designsDir = join(root, "designs");
  const codexHome = join(root, "codex-home");
  const agBrain = join(root, "ag-brain");
  const agLogs = join(agBrain, "ag-sess", ".system_generated", "logs");
  const stateDir = join(root, "gateway-state");

  await Promise.all([
    mkdir(docsDir, { recursive: true }),
    mkdir(srcDir, { recursive: true }),
    mkdir(mediaOutsideDir, { recursive: true }),
    mkdir(outsideDir, { recursive: true }),
    mkdir(join(reviewsDir, "secrets"), { recursive: true }),
    mkdir(designsDir, { recursive: true }),
    mkdir(join(codexHome, "sessions"), { recursive: true }),
    mkdir(agLogs, { recursive: true }),
    mkdir(stateDir, { recursive: true }),
    mkdir(join(workspace, ".git"), { recursive: true }),
    mkdir(join(workspace, "keys"), { recursive: true }),
    mkdir(join(workspace, "secrets"), { recursive: true }),
    mkdir(join(workspace, "node_modules", "pkg"), { recursive: true }),
  ]);

  // Create Markdown fixtures inside and outside workspace.
  const readmePath = join(docsDir, "README.md");
  const markdownExtPath = join(docsDir, "design.markdown");
  const bigDocPath = join(docsDir, "large.md");
  const missingDocPath = join(docsDir, "missing.md");
  const mediaDocPath = join(mediaOutsideDir, "artifact.md");
  const outsideDocPath = join(outsideDir, "escape.md");
  const brainDocPath = join(agBrain, "ag-sess", "brain-note.md");
  const gitDocPath = join(workspace, ".git", "info.md");
  const envDocPath = join(workspace, ".env.md");
  const keysDocPath = join(workspace, "keys", "key-notes.md");
  const secretsDocPath = join(workspace, "secrets", "runbook.md");
  const nodeModulesDocPath = join(workspace, "node_modules", "pkg", "README.md");
  const txtFilePath = join(docsDir, "plain.txt");
  const hardlinkTarget = join(docsDir, "hardlink-src.md");
  const hardlinkAlias = join(docsDir, "hardlink-alias.md");
  const junctionDir = join(workspace, "linked-outside");

  await writeFile(
    readmePath,
    [
      "# Project README",
      "",
      "Authorization: Bearer readme-secret-token-999",
      "OPENAI_API_KEY=sk-proj-readmeSecretKey12345",
      pemBegin("EC"),
      "MHcCAQEEIPrivateMarkdownPemBodyLine1234567890",
      pemEnd("EC"),
      "Visible markdown paragraph.",
    ].join("\n"),
    "utf8"
  );
  await writeFile(markdownExtPath, "# Design Spec\n\nAll good.\n", "utf8");
  await writeFile(mediaDocPath, "# Media Root Doc\nShould NOT be readable via document preview.\n", "utf8");
  await writeFile(outsideDocPath, "# Outside Doc\n", "utf8");
  await writeFile(brainDocPath, "# Brain Doc\n", "utf8");
  await writeFile(gitDocPath, "# Git Doc\n", "utf8");
  await writeFile(envDocPath, "# Env Doc\n", "utf8");
  await writeFile(keysDocPath, "# Keys Doc\n", "utf8");
  await writeFile(secretsDocPath, "# Secrets Doc\n", "utf8");
  await writeFile(nodeModulesDocPath, "# NM Doc\n", "utf8");
  await writeFile(txtFilePath, "Not markdown\n", "utf8");
  await writeFile(hardlinkTarget, "# Hardlink source\n", "utf8");
  await link(hardlinkTarget, hardlinkAlias);
  await symlink(outsideDir, junctionDir, "junction");

  // ~148 KiB UTF-8 markdown file with multi-byte Chinese chars and a secret near 128 KiB.
  const chunkLine = "这是一行用于测试文档预览截断边界的中文内容 0123456789\n";
  const prefixBytesTarget = 131072 - 120;
  const repeatCount = Math.ceil(prefixBytesTarget / Buffer.byteLength(chunkLine, "utf8"));
  const bigDocContent =
    chunkLine.repeat(repeatCount) +
    "Authorization: Bearer near-boundary-secret-token-123456\n" +
    `${pemBegin()}\nNEAR_BOUNDARY_PEM_BODY\n${pemEnd()}\n` +
    chunkLine.repeat(400);
  await writeFile(bigDocPath, bigDocContent, "utf8");

  // Build Codex SQLite state_5.sqlite + rollout JSONL.
  const rolloutPath = join(codexHome, "sessions", "codex-s1.jsonl");
  const codexDb = new DatabaseSync(join(codexHome, "state_5.sqlite"));
  codexDb.exec(`
    CREATE TABLE threads (
      id TEXT PRIMARY KEY,
      title TEXT,
      updated_at INTEGER,
      updated_at_ms INTEGER,
      created_at INTEGER,
      created_at_ms INTEGER,
      preview TEXT,
      rollout_path TEXT,
      archived INTEGER DEFAULT 0,
      cwd TEXT,
      source TEXT DEFAULT 'cli'
    );
  `);
  const nowSec = Math.floor(Date.now() / 1000);
  codexDb
    .prepare("INSERT INTO threads (id, title, updated_at, updated_at_ms, created_at, created_at_ms, preview, rollout_path, archived, cwd) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, ?)")
    .run("s1", "P3 Codex", nowSec, nowSec * 1000, nowSec - 60, (nowSec - 60) * 1000, "hello", rolloutPath, workspace);
  codexDb.close();

  const turnId = "turn-diff-1";
  const meta = { turn_id: turnId };
  const itemCompleted = (item, offsetSec) =>
    codexRow(
      "event_msg",
      {
        type: "item_completed",
        turn_id: turnId,
        thread_id: "s1",
        started_at_ms: Date.parse(when(offsetSec)),
        completed_at_ms: Date.parse(when(offsetSec)),
        item,
      },
      offsetSec
    );

  const review = join(reviewsDir, "review.md").replaceAll("\\", "/");
  const design = join(designsDir, "design.markdown").replaceAll("\\", "/");
  const privateDoc = join(reviewsDir, "secrets", "private.md").replaceAll("\\", "/");
  await writeFile(review, "# Review\n\nReview complete.\n");
  await writeFile(design, "# External design\n\nDesign complete.\n");
  await writeFile(privateDoc, "# Private document\n");

  const codexDocMsgText = [
    "Review these docs:",
    `[README](docs/README.md)`,
    `[Design](${toFileUri(markdownExtPath)})`,
    `[Large](docs/large.md)`,
    `[MediaDoc](${toFileUri(mediaDocPath)})`,
    `[Outside](../outside-workspace/escape.md)`,
    `[BrainDoc](${toFileUri(brainDocPath)})`,
    `[GitDoc](.git/info.md)`,
    `[EnvDoc](.env.md)`,
    `[KeysDoc](keys/key-notes.md)`,
    `[SecretsDoc](secrets/runbook.md)`,
    `[NMDoc](node_modules/pkg/README.md)`,
    `[JunctionDoc](linked-outside/escape.md)`,
    `[HardlinkDoc](docs/hardlink-alias.md)`,
    `[MissingDoc](docs/missing.md)`,
    `[TxtFile](docs/plain.txt)`,
    `[External review](${review})`,
    `[External design](${toFileUri(design)})`,
    `[Private file](${privateDoc})`,
  ].join("\n");

  const codexRolloutLines = [
    codexRow("event_msg", { type: "task_started", turn_id: turnId }, 1),
    codexRow("response_item", { type: "message", role: "user", id: "u-1", content: [{ type: "input_text", text: "apply patch" }] }, 2),
    codexRow(
      "response_item",
      {
        type: "custom_tool_call",
        name: "exec",
        call_id: "exec-applied",
        input: 'text("done")',
        internal_chat_message_metadata_passthrough: meta,
      },
      3
    ),
    itemCompleted(
      {
        type: "CommandExecution",
        id: "cmd-1",
        command: ["cmd.exe", "/c", "git status"],
        status: "completed",
        exit_code: 0,
      },
      4
    ),
    itemCompleted(
      {
        type: "FileChange",
        id: "fc-applied",
        status: "completed",
        changes: {
          [join(srcDir, "app.kt")]: {
            type: "update",
            unified_diff: [
              `diff --git a/${join(srcDir, "app.kt").replaceAll("\\", "/")} b/${join(srcDir, "app.kt").replaceAll("\\", "/")}`,
              `--- a/${join(srcDir, "app.kt").replaceAll("\\", "/")}`,
              `+++ b/${join(srcDir, "app.kt").replaceAll("\\", "/")}`,
              "@@ -1,4 +1,6 @@",
              " fun main() {",
              '-    val oldKey = "sk-proj-removedSecret123456"',
              '+    val newKey = "ghp_addedSecretToken987654321"',
              "+    // " + pemBegin(),
              "+    // SUPER_SECRET_CODEX_PEM_BODY",
              "+    // " + pemEnd(),
              " }",
            ].join("\n"),
          },
          [join(srcDir, "created.kt")]: {
            type: "add",
            content: "val addedLine = 1\nval token = \"secret-added-val\"\n",
          },
          [join(srcDir, "deleted.kt")]: {
            type: "delete",
            content: "val oldLine = 1\n",
          },
          [join(workspace, ".env")]: {
            type: "add",
            content: "APP_KEY=super-secret-env\n",
          },
          [join(srcDir, "empty-update.kt")]: {
            type: "update",
            unified_diff: "",
          },
        },
      },
      5
    ),
    itemCompleted(
      {
        type: "FileChange",
        id: "fc-failed",
        status: "failed",
        changes: {
          [join(srcDir, "failed.kt")]: {
            type: "update",
            unified_diff: "--- a/failed.kt\n+++ b/failed.kt\n@@ -1 +1 @@\n-a\n+b\n",
          },
        },
      },
      6
    ),
    itemCompleted(
      {
        type: "FileChange",
        id: "fc-declined",
        status: "declined",
        changes: {
          [join(srcDir, "declined.kt")]: {
            type: "add",
            content: "declined content\n",
          },
        },
      },
      7
    ),
    codexRow(
      "response_item",
      {
        type: "custom_tool_call_output",
        call_id: "exec-applied",
        internal_chat_message_metadata_passthrough: meta,
        output: [{ type: "input_text", text: "Script completed" }],
      },
      8
    ),
    codexRow(
      "response_item",
      {
        type: "message",
        role: "assistant",
        id: "a-docs",
        status: "completed",
        phase: "final_answer",
        content: [{ type: "output_text", text: codexDocMsgText }],
      },
      9
    ),
    codexRow("event_msg", { type: "task_complete", turn_id: turnId }, 10),
  ];
  await writeFile(rolloutPath, codexRolloutLines.join("\n") + "\n", "utf8");

  // Build Antigravity transcript + conversation_summaries.db (workspace registration).
  const agDb = new DatabaseSync(join(root, "conversation_summaries.db"));
  agDb.exec(`
    CREATE TABLE conversation_summaries (
      conversation_id TEXT PRIMARY KEY,
      title TEXT,
      workspace_uris TEXT
    );
  `);
  agDb
    .prepare("INSERT INTO conversation_summaries (conversation_id, title, workspace_uris) VALUES (?, ?, ?)")
    .run("ag-sess", "AG P3 Session", JSON.stringify([toFileUri(workspace)]));
  agDb.close();

  const agTranscript = join(agLogs, "transcript.jsonl");
  const agLines = [
    agRow(1, "USER_INPUT", 1, { source: "USER_EXPLICIT", content: "edit and write files" }),
    agRow(2, "PLANNER_RESPONSE", 2, {
      tool_calls: [
        {
          id: "ag-edit-ok",
          name: "edit_file",
          args: {
            Path: join(srcDir, "viewer.kt"),
            Target: "val oldToken = \"sk-proj-agTargetSecret1234\"\nval keep = 1",
            Replacement: "val newToken = \"AIzaSyAgReplacementSecret12345\"\nval keep = 2\nval extra = 3",
          },
        },
        {
          id: "ag-write-ok",
          name: "write_file",
          args: {
            Path: join(srcDir, "snapshot.kt"),
            Content: "package demo\n\nconst val greeting = \"hello\"\nval password = \"write-secret-pw\"\n",
          },
        },
        {
          id: "ag-edit-failed",
          name: "edit_file",
          args: {
            Path: join(srcDir, "broken.kt"),
            Target: "old",
            Replacement: "new",
          },
        },
        {
          id: "ag-edit-pending",
          name: "edit_file",
          args: {
            Path: join(srcDir, "pending.kt"),
            Target: "old",
            Replacement: "new",
          },
        },
      ],
    }),
    agRow(3, "CODE_ACTION", 3, { call_id: "ag-edit-ok", status: "DONE", output: "Edited" }),
    agRow(4, "CODE_ACTION", 4, { call_id: "ag-write-ok", status: "DONE", output: "Written" }),
    agRow(5, "CODE_ACTION", 5, { call_id: "ag-edit-failed", status: "ERROR", output: "Failed to apply" }),
    agRow(6, "PLANNER_RESPONSE", 6, { content: "All done, see `docs/README.md`." }),
  ];
  await writeFile(agTranscript, agLines.join("\n") + "\n", "utf8");

  const config = {
    stateDir,
    appKey: APP_KEY,
    defaultWorkspaces: [workspace],
    richMediaRoots: {
      "codex:s1": [mediaOutsideDir],
      "antigravity:ag-sess": [mediaOutsideDir],
    },
    codexHome,
    antigravityBrain: agBrain,
    antigravitySummaries: join(root, "conversation_summaries.db"),
    antigravityUsageSnapshot: null,
    lumiDatabase: join(root, "unused.sqlite"),
    lumiBaseUrl: "http://127.0.0.1:1",
    fridgeBaseUrl: "http://127.0.0.1:1",
    streamWindowMs: 50,
  };

  gateway = await createGateway(config);
  let origin = await listen(gateway.server);
  const get = (path, headers = {}, includeAuth = true) =>
    fetch(origin + path, {
      signal: AbortSignal.timeout(8000),
      headers: { connection: "close", ...(includeAuth ? { "x-pocket-app-key": APP_KEY } : {}), ...headers },
    });

  async function restart() {
    await gateway.close();
    gateway = await createGateway(config);
    origin = await listen(gateway.server);
  }
  return { config, workspace, docsDir, reviewsDir, designsDir, get, restart };
}

test("tool file diffs resolve on demand for Codex FileChange and Antigravity edit_file/write_file with strict 404s and zero collapsed diff bytes", async (t) => {
  const { get } = await setupFixture(t);
  const codexBase = "/api/agents/sessions/" + encodeURIComponent("codex:s1") + "/messages";
  const agBase = "/api/agents/sessions/" + encodeURIComponent("antigravity:ag-sess") + "/messages";

  // Verify whitelisted mobile route permits both view=activity diff and view=document.
  assert.equal(permitted("GET", codexBase + "?view=activity&activityId=exec-applied&childId=fc-applied%3A0"), true);
  assert.equal(permitted("GET", agBase + "?view=activity&activityId=ag-edit-ok&includeDiff=1"), true);
  assert.equal(permitted("GET", codexBase + "?view=document&messageId=a-docs&refIndex=0"), true);

  // 1. Collapsed activity detail (no childId / includeDiff): ZERO diff body bytes, accurate hasDiff flags.
  const collapsedRes = await get(codexBase + "?view=activity&activityId=exec-applied");
  assert.equal(collapsedRes.status, 200);
  const collapsedText = await collapsedRes.text();
  assert.doesNotMatch(collapsedText, /fun main|addedLine|oldLine|SUPER_SECRET_CODEX_PEM_BODY|removedSecret|addedSecretToken/);
  const collapsed = JSON.parse(collapsedText).activity;
  const byId = new Map(collapsed.children.map((c) => [c.id, c]));
  assert.equal(byId.get("cmd-1").hasDiff, undefined);
  assert.equal(byId.get("fc-applied:0").hasDiff, true); // update with unified_diff
  assert.equal(byId.get("fc-applied:1").hasDiff, true); // add with content
  assert.equal(byId.get("fc-applied:2").hasDiff, true); // delete with content
  assert.equal(byId.get("fc-applied:3").hasDiff, undefined); // .env sensitive path
  assert.equal(byId.get("fc-applied:4").hasDiff, undefined); // update with empty unified_diff
  assert.equal(byId.get("fc-failed:0").hasDiff, undefined); // failed FileChange
  assert.equal(byId.get("fc-declined:0").hasDiff, undefined); // declined FileChange

  // 2. Codex FileChange update diff + ETag / 304 + redaction + stripped host headers.
  const updateUrl = codexBase + "?view=activity&activityId=exec-applied&childId=" + encodeURIComponent("fc-applied:0");
  const updateRes = await get(updateUrl);
  assert.equal(updateRes.status, 200);
  const updateEtag = updateRes.headers.get("etag");
  assert.ok(updateEtag);
  assert.equal(updateRes.headers.get("cache-control"), "private, no-cache");
  assert.equal(updateRes.headers.get("vary"), "Accept-Encoding");
  const updateBody = await updateRes.json();
  assert.equal(updateBody.sessionId, "codex:s1");
  assert.equal(updateBody.activityId, "exec-applied");
  assert.equal(updateBody.childId, "fc-applied:0");
  assert.equal(updateBody.path, "src/app.kt");
  assert.equal(updateBody.op, "update");
  assert.equal(updateBody.diffScope, "unified");
  assert.equal(updateBody.added, 4);
  assert.equal(updateBody.removed, 1);
  assert.equal(updateBody.truncated, false);
  assert.equal(updateBody.byteLength, Buffer.byteLength(updateBody.diff, "utf8"));
  assert.match(updateBody.diff, /^--- a\/src\/app\.kt$/m);
  assert.match(updateBody.diff, /^\+\+\+ b\/src\/app\.kt$/m);
  assert.match(updateBody.diff, /\+\[REDACTED PRIVATE KEY\]/);
  assert.doesNotMatch(updateBody.diff, /removedSecret|addedSecretToken|SUPER_SECRET_CODEX_PEM_BODY|p3-diff-doc-/);

  const update304 = await get(updateUrl, { "if-none-match": updateEtag });
  assert.equal(update304.status, 304);
  assert.equal(update304.headers.get("etag"), updateEtag);
  assert.equal((await update304.arrayBuffer()).byteLength, 0);

  // 3. Codex FileChange add & delete synthesized unified diffs.
  const addBody = await (await get(codexBase + "?view=activity&activityId=exec-applied&childId=" + encodeURIComponent("fc-applied:1"))).json();
  assert.equal(addBody.op, "add");
  assert.equal(addBody.diffScope, "unified");
  assert.equal(addBody.path, "src/created.kt");
  assert.equal(addBody.added, 2);
  assert.equal(addBody.removed, 0);
  assert.match(addBody.diff, /^--- \/dev\/null$/m);
  assert.match(addBody.diff, /^\+val addedLine = 1$/m);
  assert.doesNotMatch(addBody.diff, /secret-added-val/);

  const delBody = await (await get(codexBase + "?view=activity&activityId=exec-applied&childId=" + encodeURIComponent("fc-applied:2"))).json();
  assert.equal(delBody.op, "delete");
  assert.equal(delBody.diffScope, "unified");
  assert.equal(delBody.path, "src/deleted.kt");
  assert.equal(delBody.added, 0);
  assert.equal(delBody.removed, 1);
  assert.match(delBody.diff, /^\+\+\+ \/dev\/null$/m);
  assert.match(delBody.diff, /^-val oldLine = 1$/m);

  // 4. Multi-file tool without childId and all mismatch cases MUST return 404.
  for (const invalidUrl of [
    codexBase + "?view=activity&activityId=exec-applied&includeDiff=1",
    codexBase + "?view=activity&activityId=exec-applied&childId=cmd-1",
    codexBase + "?view=activity&activityId=exec-applied&childId=" + encodeURIComponent("fc-applied:3"),
    codexBase + "?view=activity&activityId=exec-applied&childId=" + encodeURIComponent("fc-applied:4"),
    codexBase + "?view=activity&activityId=exec-applied&childId=" + encodeURIComponent("fc-failed:0"),
    codexBase + "?view=activity&activityId=exec-applied&childId=" + encodeURIComponent("fc-declined:0"),
    codexBase + "?view=activity&activityId=exec-applied&childId=nonexistent",
    codexBase + "?view=activity&activityId=unknown-act&childId=" + encodeURIComponent("fc-applied:0"),
    agBase + "?view=activity&activityId=exec-applied&childId=" + encodeURIComponent("fc-applied:0"),
  ]) {
    const res = await get(invalidUrl);
    await res.body?.cancel();
    assert.equal(res.status, 404, "expected 404 for " + invalidUrl);
  }

  // 5. Antigravity collapsed tools list: ZERO diff bytes, hasDiff ONLY on applied edit_file / write_file.
  const agToolsRes = await get(agBase + "?view=tools&messageId=ag-1");
  assert.equal(agToolsRes.status, 200);
  const agToolsWire = await agToolsRes.text();
  assert.doesNotMatch(agToolsWire, /agTargetSecret|AgReplacementSecret|write-secret-pw|package demo/);
  const agTools = new Map(JSON.parse(agToolsWire).tools.map((tool) => [tool.id, tool]));
  assert.equal(agTools.get("ag-edit-ok").hasDiff, true);
  assert.equal(agTools.get("ag-write-ok").hasDiff, true);
  assert.equal(agTools.get("ag-edit-failed").hasDiff, undefined);
  assert.equal(agTools.get("ag-edit-pending").hasDiff, undefined);

  // 6. Antigravity edit_file -> diffScope: "snippet" via includeDiff=1 AND childId=0.
  const agEditRes = await get(agBase + "?view=activity&activityId=ag-edit-ok&includeDiff=1");
  assert.equal(agEditRes.status, 200);
  const agEdit = await agEditRes.json();
  assert.equal(agEdit.sessionId, "antigravity:ag-sess");
  assert.equal(agEdit.activityId, "ag-edit-ok");
  assert.equal(agEdit.childId, "0");
  assert.equal(agEdit.path, "src/viewer.kt");
  assert.equal(agEdit.op, "edit");
  assert.equal(agEdit.diffScope, "snippet");
  assert.equal(agEdit.added, 3);
  assert.equal(agEdit.removed, 2);
  assert.match(agEdit.diff, /^-val keep = 1$/m);
  assert.match(agEdit.diff, /^\+val keep = 2$/m);
  assert.doesNotMatch(agEdit.diff, /agTargetSecret|AgReplacementSecret/);

  const agEditByChild = await (await get(agBase + "?view=activity&activityId=ag-edit-ok&childId=0")).json();
  assert.deepEqual(agEditByChild, agEdit);

  // 7. Antigravity write_file -> diffScope: "snapshot", neutral lines (NO fake '+' prefix), added=0, removed=0.
  const agWriteRes = await get(agBase + "?view=activity&activityId=ag-write-ok&includeDiff=1");
  assert.equal(agWriteRes.status, 200);
  const agWrite = await agWriteRes.json();
  assert.equal(agWrite.diffScope, "snapshot");
  assert.equal(agWrite.op, "write");
  assert.equal(agWrite.childId, "0");
  assert.equal(agWrite.path, "src/snapshot.kt");
  assert.equal(agWrite.added, 0);
  assert.equal(agWrite.removed, 0);
  assert.match(agWrite.diff, /^package demo$/m);
  assert.ok(!agWrite.diff.split("\n").every((l) => l.startsWith("+")));
  assert.doesNotMatch(agWrite.diff, /write-secret-pw/);

  // 8. Unapplied / failed / wrong childId on AG tools -> 404.
  for (const invalidAgUrl of [
    agBase + "?view=activity&activityId=ag-edit-ok&childId=1",
    agBase + "?view=activity&activityId=ag-edit-failed&includeDiff=1",
    agBase + "?view=activity&activityId=ag-edit-pending&includeDiff=1",
    codexBase + "?view=activity&activityId=ag-edit-ok&includeDiff=1",
  ]) {
    const res = await get(invalidAgUrl);
    await res.body?.cancel();
    assert.equal(res.status, 404, "expected 404 for " + invalidAgUrl);
  }
});

test("message documentRefs and view=document use the same extra roots and honor revocation before 304", async (t) => {
  const { config, get, reviewsDir, designsDir } = await setupFixture(t);
  const base = "/api/agents/sessions/codex%3As1/messages";
  const docs = async () => {
    const response = await get(base);
    assert.equal(response.status, 200);
    return (await response.json()).messages.find((m) => m.id === "a-docs").documentRefs;
  };
  const labels = (refs) => refs.map((ref) => ref.label);
  const before = await docs();
  assert.ok(labels(before).includes("README"));
  assert.ok(!labels(before).includes("External review"));

  const configFile = join(reviewsDir, "gateway.json");
  await writeFile(configFile, JSON.stringify({
    appKey: APP_KEY,
    extraDocumentRoots: [reviewsDir, designsDir],
  }));
  config.extraDocumentRoots = (await readConfig(configFile)).extraDocumentRoots;
  const refs = await docs();
  assert.deepEqual(labels(refs), [...labels(before), "External review", "External design"]);
  const etags = [];
  for (const [label, expected] of [["External review", /Review complete/], ["External design", /Design complete/]]) {
    const ref = refs.find((doc) => doc.label === label);
    const url = base + "?view=document&messageId=a-docs&refIndex=" + ref.refIndex + "&rev=" + ref.rev;
    const response = await get(url);
    assert.equal(response.status, 200);
    assert.match((await response.json()).content, expected);
    const etag = response.headers.get("etag");
    assert.ok(etag);
    const cached = await get(url, { "if-none-match": etag });
    assert.equal(cached.status, 304);
    assert.equal((await cached.arrayBuffer()).byteLength, 0);
    etags.push([url, etag]);
  }
  const blocked = await get(base + "?view=document&messageId=a-docs&refIndex=16");
  assert.equal(blocked.status, 403);
  await blocked.body?.cancel();

  delete config.extraDocumentRoots;
  assert.deepEqual(labels(await docs()), labels(before));
  for (const [url, etag] of etags) {
    const revoked = await get(url, { "if-none-match": etag });
    assert.equal(revoked.status, 403);
    await revoked.body?.cancel();
  }
});

test("view=document enforces documentRoots separation, Windows handle verification, 128 KiB UTF-8 truncation, and auth-first 304 on revoked roots", async (t) => {
  const { config, docsDir, get } = await setupFixture(t);
  const codexBase = "/api/agents/sessions/" + encodeURIComponent("codex:s1") + "/messages";

  // 1. GET /messages exposes lightweight documentRefs with zero host paths and zero prefetched file contents.
  const pageRes = await get(codexBase + "?limit=10");
  assert.equal(pageRes.status, 200);
  const pageText = await pageRes.text();
  assert.doesNotMatch(pageText, /Visible markdown paragraph|MHcCAQEEIPrivateMarkdown/);
  const page = JSON.parse(pageText);
  const docMsg = page.messages.find((m) => m.id === "a-docs");
  assert.ok(docMsg?.documentRefs?.length >= 3);
  const readmeRef = docMsg.documentRefs.find((r) => r.refIndex === 0);
  assert.equal(readmeRef.label, "README");
  assert.equal(readmeRef.ext, ".md");
  assert.ok(readmeRef.rev);
  // Out-of-root / forbidden refs are NOT advertised in documentRefs.
  assert.ok(!docMsg.documentRefs.some((r) => r.label === "MediaDoc" || r.label === "Outside" || r.label === "SecretsDoc"));

  // 2. Valid .md preview inside workspace documentRoots + redaction + ETag + 304.
  const doc0Url = codexBase + "?view=document&messageId=a-docs&refIndex=0&rev=" + readmeRef.rev;
  const doc0Res = await get(doc0Url);
  assert.equal(doc0Res.status, 200);
  const etag0 = doc0Res.headers.get("etag");
  assert.ok(etag0);
  assert.equal(doc0Res.headers.get("cache-control"), "private, no-cache");
  assert.equal(doc0Res.headers.get("vary"), "Accept-Encoding");
  const doc0 = await doc0Res.json();
  assert.equal(doc0.sessionId, "codex:s1");
  assert.equal(doc0.messageId, "a-docs");
  assert.equal(doc0.refIndex, 0);
  assert.equal(doc0.title, "README.md");
  assert.equal(doc0.displayPath, "docs/README.md");
  assert.equal(doc0.sourceKind, "current_file");
  assert.equal(doc0.truncated, false);
  assert.equal(doc0.byteLength, Buffer.byteLength(doc0.content, "utf8"));
  assert.ok(Number.isSafeInteger(doc0.mtimeMs) && doc0.mtimeMs > 0);
  assert.match(doc0.content, /# Project README/);
  assert.match(doc0.content, /\[REDACTED PRIVATE KEY\]/);
  assert.match(doc0.content, /Visible markdown paragraph\./);
  assert.doesNotMatch(doc0.content, /readme-secret-token|readmeSecretKey12345|MHcCAQEEIPrivateMarkdown/);

  // Matching If-None-Match returns 304 with ETag, Cache-Control, Vary.
  const doc0Cached = await get(doc0Url, { "if-none-match": etag0 });
  assert.equal(doc0Cached.status, 304);
  assert.equal(doc0Cached.headers.get("etag"), etag0);
  assert.equal(doc0Cached.headers.get("cache-control"), "private, no-cache");
  assert.equal(doc0Cached.headers.get("vary"), "Accept-Encoding");
  assert.equal((await doc0Cached.arrayBuffer()).byteLength, 0);

  // Unauthenticated request with valid ETag MUST return 401 (never 304!).
  const unauth = await get(doc0Url, { "if-none-match": etag0 }, false);
  await unauth.body?.cancel();
  assert.equal(unauth.status, 401);

  // Mismatched revision MUST return 409.
  const badRev = await get(codexBase + "?view=document&messageId=a-docs&refIndex=0&rev=0000000000000000");
  await badRev.body?.cancel();
  assert.equal(badRev.status, 409);

  // Valid .markdown extension (refIndex=1).
  const doc1Res = await get(codexBase + "?view=document&messageId=a-docs&refIndex=1");
  assert.equal(doc1Res.status, 200);
  const doc1 = await doc1Res.json();
  assert.equal(doc1.title, "design.markdown");
  assert.equal(doc1.displayPath, "docs/design.markdown");

  // 3. Large ~148 KiB UTF-8 Markdown file truncates cleanly <= 131072 bytes with redaction before truncation.
  const bigRes = await get(codexBase + "?view=document&messageId=a-docs&refIndex=2");
  assert.equal(bigRes.status, 200);
  const bigDoc = await bigRes.json();
  assert.equal(bigDoc.truncated, true);
  assert.ok(bigDoc.byteLength > 0 && bigDoc.byteLength <= 131072);
  assert.equal(bigDoc.byteLength, Buffer.byteLength(bigDoc.content, "utf8"));
  assert.ok(!bigDoc.content.includes("\uFFFD"));
  assert.doesNotMatch(bigDoc.content, /near-boundary-secret-token|NEAR_BOUNDARY_PEM_BODY/);

  // 4. Security blocks: mediaRoots outside workspace (3), ../outside (4), brain (5), .git (6), .env (7),
  //    keys (8), secrets (9), node_modules (10), Windows junction (11), hardlink (12).
  for (const [refIndex, label] of [
    [3, "mediaRoots outside workspace"],
    [4, "../outside workspace"],
    [5, "antigravityBrain outside workspace"],
    [6, ".git"],
    [7, ".env.md"],
    [8, "keys/"],
    [9, "secrets/"],
    [10, "node_modules/"],
    [11, "Windows directory junction"],
    [12, "hardlink"],
  ]) {
    const res = await get(codexBase + `?view=document&messageId=a-docs&refIndex=${refIndex}`);
    await res.body?.cancel();
    assert.equal(res.status, 403, `expected 403 for refIndex=${refIndex} (${label}), got ${res.status}`);
  }

  // Missing .md file inside workspace (refIndex=13) -> 404 DOCUMENT_FILE_MISSING, and NOT projected in documentRefs.
  assert.ok(!docMsg.documentRefs.some((r) => r.label === "MissingDoc"), "non-existent file must not be projected in documentRefs");
  assert.ok(!docMsg.text.includes("pocket-doc://ref/13"), "non-existent file must not be rewritten to pocket-doc://ref/13");
  const missingRes = await get(codexBase + "?view=document&messageId=a-docs&refIndex=13");
  assert.equal(missingRes.status, 404);
  const missingBody = await missingRes.json();
  assert.equal(missingBody.error, "DOCUMENT_FILE_MISSING");
  assert.equal(missingBody.message, "文件不存在（可能尚未生成、已删除或只是示例路径）");

  // Out-of-root path (refIndex=3 mediaRoots outside workspace, refIndex=4 ../outside) -> 403 DOCUMENT_OUTSIDE_ROOT.
  for (const outsideIdx of [3, 4, 5]) {
    const outRes = await get(codexBase + `?view=document&messageId=a-docs&refIndex=${outsideIdx}`);
    assert.equal(outRes.status, 403);
    const outBody = await outRes.json();
    assert.equal(outBody.error, "DOCUMENT_OUTSIDE_ROOT");
    assert.equal(outBody.message, "该文件不在网关允许预览的文档目录范围内");
  }

  // Forbidden segment (.env.md at refIndex=7, secrets at refIndex=9) -> 403 DOCUMENT_FORBIDDEN.
  for (const forbiddenIdx of [7, 9]) {
    const forbRes = await get(codexBase + `?view=document&messageId=a-docs&refIndex=${forbiddenIdx}`);
    assert.equal(forbRes.status, 403);
    const forbBody = await forbRes.json();
    assert.equal(forbBody.error, "DOCUMENT_FORBIDDEN");
    assert.equal(forbBody.message, "当前会话未开放该文档预览");
  }

  // Non-.md file (plain.txt) is NOT parsed as a markdown ref -> out-of-range refIndex=17 -> 404 DOCUMENT_NOT_FOUND.
  const txtRes = await get(codexBase + "?view=document&messageId=a-docs&refIndex=17");
  assert.equal(txtRes.status, 404);
  const txtBody = await txtRes.json();
  assert.equal(txtBody.error, "DOCUMENT_NOT_FOUND");
  assert.equal(txtBody.message, "该消息中未找到对应的文档引用");

  // 5. CRITICAL COUNTEREXAMPLE: Revoked permission + old valid ETag MUST return 403 (NEVER 304!).
  config.documentRoots = [];
  const afterDisable = await get(doc0Url, { "if-none-match": etag0 });
  await afterDisable.body?.cancel();
  assert.equal(afterDisable.status, 403);

  // Narrowing documentRoots to a different subdir also rejects old ETag with 403 (NEVER 304!).
  config.documentRoots = [join(docsDir, "other-subdir")];
  const afterNarrow = await get(doc0Url, { "if-none-match": etag0 });
  await afterNarrow.body?.cancel();
  assert.equal(afterNarrow.status, 403);

  // Re-enabling documentRoots restores 304 behavior.
  config.documentRoots = [docsDir];
  const restored304 = await get(doc0Url, { "if-none-match": etag0 });
  await restored304.body?.cancel();
  assert.equal(restored304.status, 304);

  // 6. In-place same-length overwrite MUST invalidate the cached handle identity immediately (NTFS USN) -> 200 with new ETag.
  const designPath = join(docsDir, "design.markdown");
  const designUrl = codexBase + "?view=document&messageId=a-docs&refIndex=1";
  const d1 = await get(designUrl);
  assert.equal(d1.status, 200);
  const designEtag1 = d1.headers.get("etag");
  assert.match((await d1.json()).content, /All good\./);

  const d1Cached = await get(designUrl, { "if-none-match": designEtag1 });
  assert.equal(d1Cached.status, 304);
  assert.equal((await d1Cached.arrayBuffer()).byteLength, 0);

  await writeFile(designPath, "# Design Spec\n\nAll fine.\n", "utf8"); // Exact same byte length!
  const d2 = await get(designUrl, { "if-none-match": designEtag1 });
  assert.equal(d2.status, 200);
  assert.notEqual(d2.headers.get("etag"), designEtag1);
  assert.match((await d2.json()).content, /All fine\./);
});

test("review metadata deduplicates across authorized sessions and preserves A→B→A snapshots across restart", async t => {
  const { config, docsDir, get, restart } = await setupFixture(t);
  const c = "/api/agents/sessions/codex%3As1/messages?view=document&messageId=a-docs&refIndex=0";
  const ag = "/api/agents/sessions/antigravity%3Aag-sess/messages";
  const messages = await (await get(ag+"?limit=10")).json();
  const linked = messages.messages.find(m => m.documentRefs?.length);
  assert.ok(linked);
  const a = ag+"?view=document&messageId="+encodeURIComponent(linked.id)+"&refIndex="+linked.documentRefs[0].refIndex;
  const json = async (path, request=get) => {
    const response = await request(path);
    const body = await response.json();
    assert.equal(response.status,200,JSON.stringify(body));
    return body;
  };
  const path = join(docsDir,"README.md");
  await writeFile(path,"# A\n");
  assert.ok(permitted("GET",c+"&review=meta"));
  const one = await json(c+"&review=meta");
  const other = await json(a+"&review=meta");
  assert.equal(one.content,undefined);
  assert.equal(one.review.contentId,other.review.contentId);
  assert.equal(one.review.fileId,other.review.fileId);
  assert.notEqual(one.review.eventId,other.review.eventId);
  await writeFile(path,"# B\n");
  const two = await json(c+"&review=meta");
  await writeFile(path,"# A\n");
  const three = await json(c+"&review=meta");
  assert.equal(one.review.contentId,three.review.contentId);
  assert.notEqual(three.review.eventId,one.review.eventId);
  const history = await json(a+"&review=history");
  assert.ok(history.events.some(e => e.eventId === two.review.eventId));
  const historical = a+"&review=body&event="+two.review.eventId+"&contentId="+two.review.contentId;
  await restart();
  assert.equal((await json(historical)).content,"# B\n");
  assert.equal((await get(historical,{},false)).status,401);
  assert.equal((await get(c+"&review=body&contentId="+"f".repeat(64))).status,410);
  const foreign = c.replace("refIndex=0","refIndex=1");
  assert.equal((await get(foreign+"&review=body&event="+two.review.eventId)).status,410);
  config.documentRoots = { "codex:s1":[], "antigravity:ag-sess":[docsDir] };
  assert.equal((await get(historical)).status,410);
  assert.ok(!(await json(a+"&review=history")).events.some(e=>e.eventId===two.review.eventId));
  const diff = "/api/agents/sessions/codex%3As1/messages?view=activity&activityId=exec-applied&childId=fc-applied%3A0";
  const diffMeta = await json(diff+"&review=meta");
  assert.equal(diffMeta.diff,undefined);
  assert.equal(diffMeta.review.kind,"diff");
  assert.ok(diffMeta.review.changedAt > 0);
  assert.match((await json(diff+"&review=body&event="+diffMeta.review.eventId)).diff,/@@/);
});

test("document preview 304 fast-path skips body read/redaction, coalesces concurrent reads, and cleans middle-path captions", async (t) => {
  await mkdir(EVIDENCE_BASE, { recursive: true });
  const root = await mkdtemp(join(EVIDENCE_BASE, "p3-perf-"));
  const workspace = join(root, "proj");
  const docsDir = join(workspace, "docs");
  await mkdir(docsDir, { recursive: true });
  const docPath = join(docsDir, "guide.md");
  await writeFile(docPath, "# Guide\n" + "内容段落 0123456789\n".repeat(120), "utf8");

  const realStorage = documentStorage();
  let fullReads = 0;
  let fastNotModified = 0;
  const wrappedStorage = {
    async read(req, signal) {
      const res = await realStorage.read(req, signal);
      if (res.notModified) fastNotModified++;
      else fullReads++;
      return res;
    },
    close() {
      realStorage.close();
    },
  };
  t.after(async () => {
    wrappedStorage.close();
    await rm(root, { recursive: true, force: true });
  });

  const msg = { id: "m-perf", role: "assistant", status: "final", text: "See [Guide](docs/guide.md)" };
  const session = { id: "codex:perf", capabilities: ["read"] };
  const preview = documentPreview({
    config: { defaultWorkspaces: [workspace] },
    coordination: {
      peer: () => ({
        async mediaSource() {
          return { session, mediaWorkspace: workspace, message: msg };
        },
      }),
    },
    storage: wrappedStorage,
  });

  // First cold read populates cache (1 full read).
  const first = await preview.readDocument("codex:perf", { messageId: "m-perf", refIndex: 0 });
  assert.equal(first.notModified, false);
  assert.equal(fullReads, 1);

  // Repeat conditional read with matching ETag hits 304 fast-path without reading body or serializing JSON!
  const t0 = performance.now();
  const second = await preview.readDocument("codex:perf", {
    messageId: "m-perf",
    refIndex: 0,
    ifNoneMatch: first.etag,
  });
  const elapsed304 = performance.now() - t0;
  assert.equal(second.notModified, true);
  assert.equal(second.payload, undefined);
  assert.equal(second.etag, first.etag);
  if (process.platform === "win32") {
    assert.equal(fullReads, 1, "repeat 304 must not re-read file body");
    assert.ok(fastNotModified >= 1, "warm worker should return handle-verified notModified");
    assert.ok(elapsed304 < 40, `expected fast warm 304, got ${elapsed304.toFixed(2)}ms`);
  }

  // Concurrent reads coalesce into a single storage call, and cancelling one caller does not abort the other.
  let slowCalls = 0;
  let releaseSlow;
  const slowGate = new Promise((r) => { releaseSlow = r; });
  const slowPreview = documentPreview({
    config: { defaultWorkspaces: [workspace] },
    coordination: {
      peer: () => ({
        async mediaSource() {
          return { session, mediaWorkspace: workspace, message: msg };
        },
      }),
    },
    storage: {
      async read(req, signal) {
        slowCalls++;
        await slowGate;
        signal?.throwIfAborted();
        return realStorage.read(req, signal);
      },
    },
  });
  const c1 = new AbortController();
  const c2 = new AbortController();
  const p1 = slowPreview.readDocument("codex:perf", { messageId: "m-perf", refIndex: 0 }, c1.signal);
  const p2 = slowPreview.readDocument("codex:perf", { messageId: "m-perf", refIndex: 0 }, c2.signal);
  await new Promise((r) => setTimeout(r, 15));
  c1.abort(new Error("observer-1-cancelled"));
  releaseSlow();
  await assert.rejects(p1, /observer-1-cancelled/);
  const r2 = await p2;
  assert.equal(r2.notModified, false);
  assert.equal(slowCalls, 1);

  // Caption cleaning strips host absolute paths appearing ANYWHERE in caption, and percent-encoded .md still works.
  assert.equal(mayContainMarkdownFileRefs("plain chat without docs"), false);
  assert.equal(mayContainMarkdownFileRefs("check docs/a%2emd"), true);
  const captionRefs = extractMarkdownFileRefs([
    "[report D:/secret/a.md](docs/a.md)",
    "[see file:///D:/secret/b.md](docs/b.md)",
    "[unc \\\\host\\share\\c.md](docs/c.md)",
    "[Encoded](docs/api%20spec%2emd)",
  ].join("\n"));
  assert.deepEqual(
    captionRefs.map((r) => [r.rawPath, r.label]),
    [
      ["docs/a.md", "a.md"],
      ["docs/b.md", "b.md"],
      ["docs/c.md", "c.md"],
      ["docs/api spec.md", "Encoded"],
    ]
  );
  for (const ref of captionRefs) {
    assert.doesNotMatch(ref.label, /D:|secret|file:|host|share/i);
  }
});

test("activity offset index skips full rollout re-scan on repeat lookup and invalidates on file change", async (t) => {
  await mkdir(EVIDENCE_BASE, { recursive: true });
  const root = await mkdtemp(join(EVIDENCE_BASE, "p3-idx-"));
  t.after(() => rm(root, { recursive: true, force: true }));

  const rollPath = join(root, "rollout.jsonl");
  const padding = "x".repeat(4000);
  const lines = [
    codexRow("event_msg", { type: "task_started", turn_id: "t-old" }, 1),
    codexRow("response_item", { type: "function_call", name: "shell", call_id: "old-call-1", arguments: '{"cmd":"ls"}' }, 2),
    codexRow("response_item", { type: "function_call_output", call_id: "old-call-1", output: "ok-v1" }, 3),
    ...Array.from({ length: 400 }, (_, i) =>
      codexRow("response_item", { type: "message", role: "assistant", id: "pad-" + i, content: [{ type: "output_text", text: padding }] }, 10 + i)
    ),
  ];
  await writeFile(rollPath, lines.join("\n") + "\n", "utf8");

  let readCalls = 0;
  let bytesRead = 0;
  const { open } = await import("node:fs/promises");
  const instrumented = {
    async open() {
      const fd = await open(rollPath, "r");
      return {
        stat: (opts) => fd.stat(opts),
        close: () => fd.close(),
        async read(buf, off, len, pos) {
          readCalls++;
          const res = await fd.read(buf, off, len, pos);
          bytesRead += res.bytesRead;
          return res;
        },
      };
    },
  };

  const cold = await readActivityRecords(instrumented, "old-call-1");
  assert.equal(cold.call?.call_id, "old-call-1");
  assert.equal(cold.result?.output, "ok-v1");
  const coldBytes = bytesRead;
  assert.ok(coldBytes > 1_000_000, "cold scan should traverse the rollout");

  readCalls = 0;
  bytesRead = 0;
  const warm = await readActivityRecords(instrumented, "old-call-1");
  assert.equal(warm.call?.call_id, "old-call-1");
  assert.equal(warm.result?.output, "ok-v1");
  assert.ok(readCalls <= 3, `warm indexed lookup should do <=3 reads, got ${readCalls}`);
  assert.ok(bytesRead < 4096, `warm indexed lookup should read <4KB, got ${bytesRead}B`);

  // Truncating/rewriting the file invalidates the cached offset automatically.
  await writeFile(
    rollPath,
    [
      codexRow("response_item", { type: "function_call", name: "shell", call_id: "old-call-1", arguments: '{"cmd":"pwd"}' }, 1),
      codexRow("response_item", { type: "function_call_output", call_id: "old-call-1", output: "ok-v2" }, 2),
    ].join("\n") + "\n",
    "utf8"
  );
  const refreshed = await readActivityRecords(instrumented, "old-call-1");
  assert.equal(refreshed.result?.output, "ok-v2");
});

test("line-delta reconstructs LF, CRLF, missing trailing newline, unicode, edits, full rewrite and >4000-line fallback byte-for-byte", () => {
  const cases = [
    ["", ""],
    ["", "hello"],
    ["hello", ""],
    ["same\nlines\n", "same\nlines\n"],
    ["a\nb\nc", "a\nb\nc\n"],
    ["a\nb\nc\n", "a\nb\nc"],
    ["a\r\nb\r\nc\r\n", "a\r\nb2\r\nc\r\n"],
    ["line1\nline2\r\nline3", "line1\n插入中文🚀\r\nline2\r\nline3\n尾行"],
    ["alpha\nbeta\ngamma\ndelta\n", "alpha\nBETA\ngamma\ninserted\ndelta\n"],
    ["old-1\nold-2\nold-3\n", "new-A\nnew-B\n"],
  ];
  for (const [base, target] of cases) {
    const ops = createLineDelta(base, target);
    assert.equal(applyLineDelta(base, ops), target);
  }

  // Deterministic fuzz across 50 multi-hunk edits with mixed line endings.
  let seed = 0x51a7c0de;
  const nextInt = (max) => {
    seed = (Math.imul(seed, 1664525) + 1013904223) >>> 0;
    return seed % max;
  };
  for (let round = 0; round < 50; round++) {
    const count = 10 + nextInt(40);
    const eol = round % 2 === 0 ? "\n" : "\r\n";
    const baseLines = Array.from({ length: count }, (_, i) => `行-${i}-内容-${nextInt(7)}${eol}`);
    if (round % 3 === 0) baseLines[baseLines.length - 1] = baseLines.at(-1).trimEnd();
    const targetLines = [...baseLines];
    const edits = 1 + nextInt(6);
    for (let e = 0; e < edits; e++) {
      const pos = nextInt(Math.max(1, targetLines.length));
      const action = nextInt(3);
      if (action === 0 && targetLines.length > 0) targetLines.splice(pos, 1);
      else if (action === 1) targetLines.splice(pos, 0, `新增-${round}-${e}${eol}`);
      else if (targetLines.length > 0) targetLines[pos] = `修改-${round}-${e}${eol}`;
    }
    const base = baseLines.join("");
    const target = targetLines.join("");
    const ops = createLineDelta(base, target);
    assert.equal(applyLineDelta(base, ops), target, `fuzz round ${round}`);
  }

  // >4000-line diff with changes at both ends hits bounded fallback cleanly & fast (<50ms).
  const hugeBase = Array.from({ length: 4200 }, (_, i) => `line-${i}\n`).join("");
  const hugeTarget = "changed-head\n" + Array.from({ length: 4198 }, (_, i) => `line-${i + 1}\n`).join("") + "changed-tail\n";
  const t0 = performance.now();
  const hugeOps = createLineDelta(hugeBase, hugeTarget);
  const elapsed = performance.now() - t0;
  assert.equal(applyLineDelta(hugeBase, hugeOps), hugeTarget);
  assert.ok(elapsed < 50, `expected bounded fallback <50ms, got ${elapsed.toFixed(2)}ms`);

  // Invalid ops fail closed.
  assert.throws(() => applyLineDelta("a\nb\n", [["eq", 5]]));
  assert.throws(() => applyLineDelta("a\nb\n", [["eq", 1]]));
  assert.throws(() => applyLineDelta("a\nb\n", [["bad", 1]]));
});

test("ISS-388 Break A & C: own brain & paired artifact markdown links become pocket-doc://ref/<n> with zero host path leak in history & SSE, and disallowed paths stay stripped + 403", async (t) => {
  await mkdir(EVIDENCE_BASE, { recursive: true });
  const root = await mkdtemp(join(EVIDENCE_BASE, "p3b3-links-"));
  let gateway;
  t.after(async () => {
    try {
      gateway?.server?.closeAllConnections?.();
      gateway?.runtimeServer?.closeAllConnections?.();
      await gateway?.close();
    } finally {
      await rm(root, { recursive: true, force: true });
    }
  });

  const workspace = join(root, "proj");
  const docsDir = join(workspace, "docs");
  const pairedArtifacts = join(root, "paired-artifacts");
  const agBrain = join(root, "ag-brain");
  const ownBrainDir = join(agBrain, "own-sess");
  const otherBrainDir = join(agBrain, "other-sess");
  const ownLogs = join(ownBrainDir, ".system_generated", "logs");
  const stateDir = join(root, "gateway-state");

  await Promise.all([
    mkdir(docsDir, { recursive: true }),
    mkdir(pairedArtifacts, { recursive: true }),
    mkdir(ownLogs, { recursive: true }),
    mkdir(otherBrainDir, { recursive: true }),
    mkdir(stateDir, { recursive: true }),
  ]);

  const ownPlanPath = join(ownBrainDir, "mattpocock_skills_audit_and_plan.md");
  const pairedReportPath = join(pairedArtifacts, "report.md");
  const wsDocPath = join(docsDir, "guide.md");
  const wsChipDocPath = join(docsDir, "notes.md");
  const otherPlanPath = join(otherBrainDir, "plan.md");
  await Promise.all([
    writeFile(ownPlanPath, "# Own Brain Plan\n\nScoped to own-sess.\n", "utf8"),
    writeFile(pairedReportPath, "# Paired Artifact Report\n\nFrom toolMediaWorkspaces.\n", "utf8"),
    writeFile(wsDocPath, "# Workspace Guide\n\nInside repo.\n", "utf8"),
    writeFile(wsChipDocPath, "# Notes\n\nBackticked chip.\n", "utf8"),
    writeFile(otherPlanPath, "# Other Session Secret Plan\n", "utf8"),
  ]);

  const agDb = new DatabaseSync(join(root, "conversation_summaries.db"));
  agDb.exec("CREATE TABLE conversation_summaries (conversation_id TEXT PRIMARY KEY, title TEXT, workspace_uris TEXT);");
  agDb
    .prepare("INSERT INTO conversation_summaries (conversation_id, title, workspace_uris) VALUES (?, ?, ?)")
    .run("own-sess", "Own Session", JSON.stringify([toFileUri(workspace)]));
  agDb.close();

  const transcript = join(ownLogs, "transcript.jsonl");
  const outsideSystemUri = process.platform === "win32" ? "file:///C:/Windows/win.ini.md" : "file:///etc/hosts.md";
  const outsideSystemLabel = process.platform === "win32" ? "win.ini.md" : "hosts.md";
  const initialMsg = [
    `请看 [mattpocock_skills_audit_and_plan.md](${toFileUri(ownPlanPath)})、`,
    `[report.md](${toFileUri(pairedReportPath)})、`,
    `[Workspace Guide](docs/guide.md) 和 \`docs/notes.md\`。`,
    `禁止：[other-plan.md](${toFileUri(otherPlanPath)})、`,
    `[${outsideSystemLabel}](${outsideSystemUri})、`,
    `[env.md](.env.md)、[raw.txt](docs/raw.txt)。`,
    `外链 [文档](https://example.org/docs) 与 [会话](conversation://codex:Known.Id)。`,
  ].join("\n");
  const spoofMsg = "不要伪造 [fake.md](pocket-doc://ref/0) 链接";

  await writeFile(
    transcript,
    [
      agRow(1, "USER_INPUT", 1, { source: "USER_EXPLICIT", content: "show plan" }),
      agRow(2, "PLANNER_RESPONSE", 2, { content: initialMsg }),
      agRow(3, "PLANNER_RESPONSE", 3, { content: spoofMsg }),
    ].join("\n") + "\n",
    "utf8"
  );

  gateway = await createGateway({
    stateDir,
    appKey: APP_KEY,
    defaultWorkspaces: [workspace],
    toolMediaWorkspaces: { [workspace]: { roots: [pairedArtifacts] } },
    codexHome: root,
    antigravityBrain: agBrain,
    antigravitySummaries: join(root, "conversation_summaries.db"),
    antigravityUsageSnapshot: null,
    lumiDatabase: join(root, "unused.sqlite"),
    lumiBaseUrl: "http://127.0.0.1:1",
    fridgeBaseUrl: "http://127.0.0.1:1",
    streamWindowMs: 40,
  });
  const origin = await listen(gateway.server);
  const get = (path, headers = {}) =>
    fetch(origin + path, {
      signal: AbortSignal.timeout(8000),
      headers: { connection: "close", "x-pocket-app-key": APP_KEY, ...headers },
    });

  const prefix = "/api/agents/sessions/" + encodeURIComponent("antigravity:own-sess");
  const pageRes = await get(prefix + "/messages?limit=10");
  assert.equal(pageRes.status, 200);
  const page = await pageRes.json();

  const shown = page.messages.find((m) => m.id === "ag-2");
  assert.ok(shown);
  // Allowed markdown links become clickable pocket-doc://ref/<n> with ZERO raw host path leaked!
  assert.ok(shown.text.includes("[mattpocock_skills_audit_and_plan.md](pocket-doc://ref/0)"), shown.text);
  assert.ok(shown.text.includes("[report.md](pocket-doc://ref/1)"), shown.text);
  assert.ok(shown.text.includes("[Workspace Guide](pocket-doc://ref/2)"), shown.text);
  assert.ok(shown.text.includes("`docs/notes.md`"), shown.text);
  assert.doesNotMatch(shown.text, /(?<![a-z0-9])[A-Za-z]:[\\/]|file:\/\/\/|ag-brain|paired-artifacts|Windows|\/etc\//i);

  // Disallowed links are stripped to plain text and omitted from documentRefs.
  assert.ok(shown.text.includes("other-plan.md"));
  assert.ok(!shown.text.includes("other-plan.md]("));
  assert.ok(shown.text.includes(outsideSystemLabel));
  assert.ok(!shown.text.includes(`${outsideSystemLabel}](`));
  assert.ok(!shown.text.includes("env.md]("));
  assert.ok(!shown.text.includes("raw.txt]("));

  assert.deepEqual(
    shown.documentRefs.map((r) => [r.refIndex, r.label, r.ext]),
    [
      [0, "mattpocock_skills_audit_and_plan.md", ".md"],
      [1, "report.md", ".md"],
      [2, "Workspace Guide", ".md"],
      [3, "notes.md", ".md"],
    ]
  );

  // Existing richRefs (https:// and conversation://) keep exact UTF-16 offsets after inline link rewriting.
  assert.equal(shown.richRefs.length, 2);
  for (const ref of shown.richRefs) {
    assert.equal(shown.text.slice(ref.start, ref.end), ref.label);
  }

  // Raw LLM spoofing of pocket-doc://ref/0 is stripped to plain text when no allowed ref exists.
  const spoof = page.messages.find((m) => m.id === "ag-3");
  assert.equal(spoof.text, "不要伪造 fake.md 链接");
  assert.equal(spoof.documentRefs, undefined);

  // Allowed docs resolve HTTP 200 with exact rev matching raw message text.
  for (const [refIndex, expectedContent] of [
    [0, /Own Brain Plan/],
    [1, /Paired Artifact Report/],
    [2, /Workspace Guide/],
    [3, /Backticked chip/],
  ]) {
    const ref = shown.documentRefs.find((r) => r.refIndex === refIndex);
    const res = await get(`${prefix}/messages?view=document&messageId=ag-2&refIndex=${refIndex}&rev=${ref.rev}`);
    assert.equal(res.status, 200);
    const body = await res.json();
    assert.match(body.content, expectedContent);
    assert.doesNotMatch(JSON.stringify(body), /ag-brain|paired-artifacts/);
  }

  // Disallowed docs (other session's brain at refIndex=4, Windows outside root at refIndex=5, .env.md at refIndex=6) -> 403!
  for (const blockedIndex of [4, 5, 6]) {
    const res = await get(`${prefix}/messages?view=document&messageId=ag-2&refIndex=${blockedIndex}`);
    await res.body?.cancel();
    assert.equal(res.status, 403, `expected 403 for refIndex=${blockedIndex}`);
  }

  // SSE stream also projects allowed links to pocket-doc://ref/<n> + documentRefs with zero local path leak!
  const { appendFile } = await import("node:fs/promises");
  await appendFile(
    transcript,
    agRow(4, "PLANNER_RESPONSE", 4, {
      content: `SSE 推送 [plan.md](${toFileUri(ownPlanPath)}) 与禁止 [bad.md](${toFileUri(otherPlanPath)})`,
    }) + "\n",
    "utf8"
  );
  const controller = new AbortController();
  let sseMsg;
  try {
    const streamRes = await fetch(origin + prefix + "/stream", {
      headers: { "x-pocket-app-key": APP_KEY, "last-event-id": page.latestEventId },
      signal: AbortSignal.any([controller.signal, AbortSignal.timeout(8000)]),
    });
    assert.equal(streamRes.status, 200);
    let wire = "";
    for await (const chunk of streamRes.body.pipeThrough(new TextDecoderStream())) {
      wire += chunk;
      const m = /event: message\ndata: (.+)\n\n/.exec(wire);
      if (m) {
        const parsed = JSON.parse(m[1]);
        if (parsed.id === "ag-4") {
          sseMsg = parsed;
          break;
        }
      }
    }
  } finally {
    controller.abort();
  }
  assert.ok(sseMsg, "expected ag-4 message over SSE");
  assert.equal(sseMsg.text, "SSE 推送 [plan.md](pocket-doc://ref/0) 与禁止 bad.md");
  assert.equal(sseMsg.documentRefs?.length, 1);
  assert.equal(sseMsg.documentRefs[0].refIndex, 0);
});

test("ISS-388 P-3B3: review=meta exposes previous version and review=body&baseContentId streams byte-exact delta with fallback guards", async (t) => {
  const { docsDir, get } = await setupFixture(t);
  const base = "/api/agents/sessions/codex%3As1/messages";
  const readmeUrl = base + "?view=document&messageId=a-docs&refIndex=0";
  const designUrl = base + "?view=document&messageId=a-docs&refIndex=1";
  const readmePath = join(docsDir, "README.md");
  const designPath = join(docsDir, "design.markdown");

  const getJson = async (url) => {
    const res = await get(url);
    const body = await res.json();
    assert.equal(res.status, 200, JSON.stringify(body));
    return body;
  };

  // 1. Write ~22 KB Markdown document (v1) and observe via review=meta + review=body.
  const v1Lines = Array.from({ length: 400 }, (_, i) => `## 第 ${i + 1} 节：架构与测试说明 line-${i} 0123456789\n`);
  const v1Text = v1Lines.join("");
  await writeFile(readmePath, v1Text, "utf8");
  await writeFile(designPath, "# Other File\n" + "other-file-body-line\n".repeat(40), "utf8");

  const meta1 = await getJson(readmeUrl + "&review=meta");
  assert.equal(meta1.review.previousEventId, undefined);
  assert.equal(meta1.review.previousContentId, undefined);
  const body1 = await getJson(readmeUrl + "&review=body");
  assert.equal(body1.review.transfer, "full");
  assert.equal(body1.content, v1Text);
  assert.equal(body1.contentSha256, sha(v1Text));

  // Observe design.markdown so we have a valid contentId from a DIFFERENT fileId.
  const designMeta = await getJson(designUrl + "&review=meta");
  assert.notEqual(designMeta.review.fileId, meta1.review.fileId);

  // 2. Edit 5 lines in README.md (v2) -> review=meta exposes previousEventId/previousContentId/previousSha256.
  const v2Lines = [...v1Lines];
  v2Lines[10] = "## 第 11 节：已更新的架构说明 (v2)\n";
  v2Lines[100] = "## 第 101 节：补充灰度回滚策略 (v2)\n";
  v2Lines[200] = "## 第 201 节：新增增量补丁协议 (v2)\n";
  v2Lines[300] = "## 第 301 节：安全边界核查 (v2)\n";
  v2Lines.splice(350, 0, "- 新增验收条目：byte-exact delta round-trip\n");
  const v2Text = v2Lines.join("");
  await writeFile(readmePath, v2Text, "utf8");

  const meta2 = await getJson(readmeUrl + "&review=meta");
  assert.notEqual(meta2.review.contentId, meta1.review.contentId);
  assert.equal(meta2.review.previousEventId, meta1.review.eventId);
  assert.equal(meta2.review.previousContentId, meta1.review.contentId);
  assert.equal(meta2.review.previousSha256, meta1.contentSha256);

  // 3. Request review=body&baseContentId=<v1.contentId> -> returns compact delta!
  const deltaUrl = readmeUrl + "&review=body&baseContentId=" + meta1.review.contentId;
  assert.equal(permitted("GET", deltaUrl), true);
  const deltaRes = await getJson(deltaUrl);
  assert.equal(deltaRes.ok, true);
  assert.equal(deltaRes.content, undefined);
  assert.equal(deltaRes.review.mode, "body");
  assert.equal(deltaRes.review.transfer, "delta");
  assert.equal(deltaRes.review.baseContentId, meta1.review.contentId);
  assert.equal(deltaRes.review.baseSha256, meta1.contentSha256);
  assert.equal(deltaRes.review.fullBytes, Buffer.byteLength(v2Text, "utf8"));
  assert.ok(deltaRes.review.patchBytes > 0 && deltaRes.review.patchBytes < Math.floor(deltaRes.review.fullBytes * 0.65));
  assert.equal(deltaRes.delta.format, LINE_DELTA_FORMAT);
  const reconstructed = applyLineDelta(body1.content, deltaRes.delta.ops);
  assert.equal(reconstructed, v2Text);
  assert.equal(sha(reconstructed), deltaRes.contentSha256);
  t.diagnostic(
    `measured delta savings: fullBytes=${deltaRes.review.fullBytes}, patchBytes=${deltaRes.review.patchBytes}, saved=${(
      (1 - deltaRes.review.patchBytes / deltaRes.review.fullBytes) * 100
    ).toFixed(1)}%`
  );

  // 4. Cross-file baseContentId (design.markdown's contentId on README.md) MUST fall back to transfer: "full"!
  const crossFile = await getJson(readmeUrl + "&review=body&baseContentId=" + designMeta.review.contentId);
  assert.equal(crossFile.review.transfer, "full");
  assert.equal(crossFile.delta, undefined);
  assert.equal(crossFile.content, v2Text);

  // 5. Non-existent baseContentId falls back to transfer: "full"!
  const unknownBase = await getJson(readmeUrl + "&review=body&baseContentId=" + "a".repeat(64));
  assert.equal(unknownBase.review.transfer, "full");
  assert.equal(unknownBase.delta, undefined);
  assert.equal(unknownBase.content, v2Text);

  // 6. Malformed baseContentId returns 400 INVALID_REVIEW.
  const badBase = await get(readmeUrl + "&review=body&baseContentId=not-a-valid-hex");
  await badBase.body?.cancel();
  assert.equal(badBase.status, 400);

  // 7. Full rewrite (>= 65% patch size) falls back cleanly to transfer: "full"!
  const v3Text = Array.from({ length: 400 }, (_, i) => `完全重写的段落内容 #${i} ${"XYZ".repeat(12)}\n`).join("");
  await writeFile(readmePath, v3Text, "utf8");
  const rewriteRes = await getJson(readmeUrl + "&review=body&baseContentId=" + meta2.review.contentId);
  assert.equal(rewriteRes.review.transfer, "full");
  assert.equal(rewriteRes.delta, undefined);
  assert.equal(rewriteRes.content, v3Text);

  // 8. Small document (<512 chars) always uses transfer: "full".
  await writeFile(readmePath, "# Small v1\nshort text\n", "utf8");
  const small1 = await getJson(readmeUrl + "&review=meta");
  await writeFile(readmePath, "# Small v2\nshort text\n", "utf8");
  const smallDelta = await getJson(readmeUrl + "&review=body&baseContentId=" + small1.review.contentId);
  assert.equal(smallDelta.review.transfer, "full");
  assert.equal(smallDelta.delta, undefined);
  assert.equal(smallDelta.content, "# Small v2\nshort text\n");
});

test("P-3BF #2: projectMessage skips non-existent placeholder refs, caches existence for 3s TTL, and exposes file after creation", async (t) => {
  await mkdir(EVIDENCE_BASE, { recursive: true });
  const root = await mkdtemp(join(EVIDENCE_BASE, "p3bf-exists-"));
  t.after(() => rm(root, { recursive: true, force: true }));

  const workspace = join(root, "repo");
  const docsDir = join(workspace, "docs");
  const adrDir = join(docsDir, "adr");
  await mkdir(adrDir, { recursive: true });
  const existingPath = join(docsDir, "guide.md");
  const placeholderPath = join(adrDir, "NNNN-slug.md");
  await writeFile(existingPath, "# Real Guide\n", "utf8");

  let fakeNow = 10_000;
  let existsCalls = 0;
  const fsFiles = new Set([existingPath.toLowerCase()]);
  const mockStorage = {
    exists(file) {
      existsCalls += 1;
      return fsFiles.has(file.toLowerCase());
    },
    async read() {
      const err = new Error("ENOENT");
      err.code = "ENOENT";
      throw err;
    },
  };

  const session = { id: "codex:p3bf", capabilities: ["read"] };
  const msg = {
    id: "m-placeholder",
    role: "assistant",
    status: "final",
    text: "Template [ADR Template](docs/adr/NNNN-slug.md) and real [Guide](docs/guide.md).",
  };
  const preview = documentPreview({
    config: { defaultWorkspaces: [workspace] },
    coordination: {
      peer: () => ({
        async mediaSource() {
          return { session, mediaWorkspace: workspace, message: msg };
        },
      }),
    },
    storage: mockStorage,
    existsTtlMs: 3000,
    clock: () => fakeNow,
  });

  // 1. Initial projection: non-existent placeholder is skipped, existing guide.md is projected with its raw refIndex=1.
  const first = preview.projectMessage("codex:p3bf", session, msg, workspace);
  assert.deepEqual(
    first.refs.map((r) => [r.refIndex, r.label]),
    [[1, "Guide"]],
  );
  assert.equal(first.resolveLink("docs/adr/NNNN-slug.md", "ADR Template"), undefined);
  assert.deepEqual(first.resolveLink("docs/guide.md", "Guide"), { refIndex: 1, label: "Guide" });
  assert.equal(existsCalls, 2);

  // 2. File is created on disk, but within 3s TTL cache still returns cached result without extra stat probes.
  await writeFile(placeholderPath, "# ADR 0001\n", "utf8");
  fsFiles.add(placeholderPath.toLowerCase());
  fakeNow += 1500;
  const withinTtl = preview.projectMessage("codex:p3bf", session, msg, workspace);
  assert.deepEqual(
    withinTtl.refs.map((r) => [r.refIndex, r.label]),
    [[1, "Guide"]],
  );
  assert.equal(existsCalls, 2, "must reuse bounded 3s TTL cache within window");

  // 3. After 3s TTL expires, the very next refresh projects BOTH refs cleanly!
  fakeNow += 1600;
  const afterTtl = preview.projectMessage("codex:p3bf", session, msg, workspace);
  assert.deepEqual(
    afterTtl.refs.map((r) => [r.refIndex, r.label]),
    [
      [0, "ADR Template"],
      [1, "Guide"],
    ],
  );
  assert.deepEqual(afterTtl.resolveLink("docs/adr/NNNN-slug.md", "ADR Template"), { refIndex: 0, label: "ADR Template" });
  assert.equal(existsCalls, 4);

  // 4. Real filesystem default storage (without mock exists) also skips missing file and exposes once created.
  const realMissing = join(adrDir, "later.md");
  const realMsg = { id: "m-real", role: "assistant", status: "final", text: "See [Later](docs/adr/later.md) and [Guide](docs/guide.md)" };
  let realNow = 50_000;
  const realPreview = documentPreview({
    config: { defaultWorkspaces: [workspace] },
    coordination: {
      peer: () => ({
        async mediaSource() {
          return { session, mediaWorkspace: workspace, message: realMsg };
        },
      }),
    },
    existsTtlMs: 3000,
    clock: () => realNow,
  });
  t.after(() => realPreview.close());

  const beforeCreate = realPreview.projectMessage("codex:p3bf", session, realMsg, workspace);
  assert.deepEqual(beforeCreate.refs.map((r) => r.label), ["Guide"]);
  assert.equal(beforeCreate.resolveLink("docs/adr/later.md", "Later"), undefined);

  await writeFile(realMissing, "# Created Later\n", "utf8");
  realNow += 3001;
  const afterCreate = realPreview.projectMessage("codex:p3bf", session, realMsg, workspace);
  assert.deepEqual(afterCreate.refs.map((r) => r.label), ["Later", "Guide"]);
  assert.deepEqual(afterCreate.resolveLink("docs/adr/later.md", "Later"), { refIndex: 0, label: "Later" });

  // 5. Direct readDocument ENOENT throws exact DOCUMENT_FILE_MISSING error.
  await assert.rejects(
    () => preview.readDocument("codex:p3bf", { messageId: "m-placeholder", refIndex: 0 }),
    (err) => err.status === 404 && err.code === "DOCUMENT_FILE_MISSING" && err.message === "文件不存在（可能尚未生成、已删除或只是示例路径）",
  );
});

test("IDEA-052: HTML report preview enforces temp-dir whitelist, docKind=html, explicit error codes, ETag 304, line-ops-v1 delta, and 4 MiB cap", async () => {
  await mkdir(EVIDENCE_BASE, { recursive: true });
  const root = await mkdtemp(join(EVIDENCE_BASE, "idea052-html-"));
  let gw;
  try {

  const workspace = join(root, "repo");
  const artifactsDir = join(root, "artifacts");
  const fakeTempDir = join(root, "os-temp");
  const fakeTempSubDir = join(fakeTempDir, "nested");
  const outsideDir = join(root, "outside");
  const codexHome = join(root, "codex-home");
  const stateDir = join(root, "state");

  await mkdir(workspace, { recursive: true });
  await mkdir(artifactsDir, { recursive: true });
  await mkdir(fakeTempSubDir, { recursive: true });
  await mkdir(outsideDir, { recursive: true });
  await mkdir(join(codexHome, "sessions"), { recursive: true });
  await mkdir(stateDir, { recursive: true });

  // 1. Valid HTML reports: artifacts root + whitelisted top-level temp reports
  const artifactReport = join(artifactsDir, "summary-report.html");
  const tempArchReport = join(fakeTempDir, "architecture-review-20261210-1720.html");
  const tempPerfReport = join(fakeTempDir, "perf-report-20261210.htm");
  const tempMissingReport = join(fakeTempDir, "architecture-review-missing.html");
  const tempUnlistedHtml = join(fakeTempDir, "secrets.html");
  const tempNestedReport = join(fakeTempSubDir, "architecture-review-nested.html");
  const tempTraversalReport = join(fakeTempDir, "nested", "..", "architecture-review-20261210-1720.html");
  const outsideTarget = join(outsideDir, "escaped.html");
  const tempEscapingLink = join(fakeTempDir, "architecture-review-escape.html");
  const bigTempReport = join(fakeTempDir, "architecture-review-oversized.html");
  const largeInteractiveReport = join(artifactsDir, "interactive-3d-preview.html");

  const initialHtml = [
    "<!doctype html>",
    "<html><head><title>Architecture Review</title></head>",
    "<body>",
    ...Array.from({ length: 80 }, (_, idx) => `<section id="c-${idx}"><p>Candidate row ${idx}: deep module leverage</p></section>`),
    "</body></html>",
  ].join("\n");

  await writeFile(artifactReport, "<!doctype html><html><body><h1>Artifact HTML</h1></body></html>\n", "utf8");
  await writeFile(tempArchReport, initialHtml, "utf8");
  await writeFile(tempPerfReport, "<!doctype html><html><body><h1>Perf HTM</h1></body></html>\n", "utf8");
  await writeFile(tempUnlistedHtml, "<!doctype html><html><body>SECRET</body></html>\n", "utf8");
  await writeFile(tempNestedReport, "<!doctype html><html><body>NESTED</body></html>\n", "utf8");
  await writeFile(outsideTarget, "<!doctype html><html><body>ESCAPED</body></html>\n", "utf8");

  let symlinkCreated = false;
  try {
    await symlink(outsideTarget, tempEscapingLink, "file");
    symlinkCreated = true;
  } catch {
    // On non-elevated Windows without Developer Mode, test directory junction escape inside temp dir too.
    try {
      await symlink(outsideDir, join(fakeTempDir, "junction-escape"), "junction");
    } catch {}
  }

  // Large (~800 KiB > 512 KiB) self-contained interactive 3D-style HTML with single-line JSON + JS L_KEY
  const meshPayload = JSON.stringify({
    title: "LampShop",
    levels: [{ id: 0, token: 4, vertices: "0.123456,".repeat(82000) }],
    api_key: "sk-live-embedded-json-secret",
  });
  const largeInteractiveHtml = [
    "<!doctype html>",
    "<html><head><meta charset=\"utf-8\"><title>Interactive 3D Preview</title></head><body>",
    "<canvas id=\"viewport\"></canvas>",
    `<script id="preview-data" type="application/json">${meshPayload}</script>`,
    "<script>",
    "(function(){",
    "  function vecNorm(v){ return v; }",
    "  var defaultKey = 1;",
    "  var L_KEY = vecNorm([-0.72, -0.45, 0.78]);",
    "  var SORT_KEY = defaultKey;",
    '  var api_key = "sk-live-inline-js-secret";',
    "  window.__ok = L_KEY.length + SORT_KEY;",
    "})();",
    "</script>",
    "</body></html>\n",
  ].join("\n");
  await writeFile(largeInteractiveReport, largeInteractiveHtml, "utf8");

  // > MAX_HTML_DOCUMENT_BYTES (4 MiB) HTML report with secret right near the cap
  const htmlChunk = "<div>这是一段超长交互式架构报告测试文本 0123456789 abcdefghij</div>\n";
  const repeatCount = Math.ceil((MAX_HTML_DOCUMENT_BYTES - 100) / Buffer.byteLength(htmlChunk, "utf8"));
  const oversizedHtml =
    "<!doctype html><html><body>\n" +
    htmlChunk.repeat(repeatCount) +
    "<div>Authorization: Bearer html-boundary-secret-token-987654</div>\n" +
    htmlChunk.repeat(200) +
    "</body></html>\n";
  await writeFile(bigTempReport, oversizedHtml, "utf8");

  // Direct pure-contract checks: unsupported extensions & temp traversal/unlisted rules
  assert.equal(resolveAllowedDocumentPath(join(workspace, "app.exe"), { workspace, roots: [workspace], tempReportDir: fakeTempDir }).error, "UNSUPPORTED_TYPE");
  assert.equal(resolveAllowedDocumentPath(join(workspace, "data.json"), { workspace, roots: [workspace], tempReportDir: fakeTempDir }).error, "UNSUPPORTED_TYPE");
  assert.deepEqual(
    resolveAllowedDocumentPath(tempUnlistedHtml, { workspace, roots: [workspace], tempReportDir: fakeTempDir }),
    { error: "FORBIDDEN", reason: "OUTSIDE_ROOT" }
  );
  assert.deepEqual(
    resolveAllowedDocumentPath(tempNestedReport, { workspace, roots: [workspace], tempReportDir: fakeTempDir }),
    { error: "FORBIDDEN", reason: "OUTSIDE_ROOT" }
  );
  assert.deepEqual(
    resolveAllowedDocumentPath(join(fakeTempDir, "nested", "..", "architecture-review-20261210-1720.html").replaceAll("\\", "/") === tempTraversalReport.replaceAll("\\", "/") ? `${fakeTempDir}/nested/../architecture-review-20261210-1720.html` : tempTraversalReport, {
      workspace,
      roots: [workspace],
      tempReportDir: fakeTempDir,
    }),
    { error: "FORBIDDEN", reason: "OUTSIDE_ROOT" }
  );
  const okResolved = resolveAllowedDocumentPath(tempArchReport, { workspace, roots: [workspace], tempReportDir: fakeTempDir });
  assert.equal(okResolved.docKind, "html");
  assert.equal(okResolved.ext, ".html");
  assert.equal(okResolved.isTempReport, true);
  assert.equal(okResolved.displayPath, "architecture-review-20261210-1720.html");

  // Set up live Codex session + HTTP gateway
  const rolloutPath = join(codexHome, "sessions", "codex-html.jsonl");
  const codexDb = new DatabaseSync(join(codexHome, "state_5.sqlite"));
  codexDb.exec(`
    CREATE TABLE threads (
      id TEXT PRIMARY KEY,
      title TEXT,
      updated_at INTEGER,
      updated_at_ms INTEGER,
      created_at INTEGER,
      created_at_ms INTEGER,
      preview TEXT,
      rollout_path TEXT,
      archived INTEGER DEFAULT 0,
      cwd TEXT,
      source TEXT DEFAULT 'cli'
    );
  `);
  const nowSec = Math.floor(Date.now() / 1000);
  codexDb
    .prepare("INSERT INTO threads (id, title, updated_at, updated_at_ms, created_at, created_at_ms, preview, rollout_path, archived, cwd) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, ?)")
    .run("h1", "IDEA-052 HTML", nowSec, nowSec * 1000, nowSec - 60, (nowSec - 60) * 1000, "html", rolloutPath, workspace);
  codexDb.close();

  const msgText = [
    `0: [Artifact HTML](${toFileUri(artifactReport)})`,
    `1: [Arch Review](${toFileUri(tempArchReport)})`,
    `2: [Perf Report](${toFileUri(tempPerfReport)})`,
    `3: [Missing HTML](${toFileUri(tempMissingReport)})`,
    `4: [Temp Secret](${toFileUri(tempUnlistedHtml)})`,
    `5: [Temp Nested](${toFileUri(tempNestedReport)})`,
    `6: [Temp Traversal](${toFileUri(fakeTempDir)}/nested/../architecture-review-20261210-1720.html)`,
    `7: [Oversized Report](${toFileUri(bigTempReport)})`,
    `8: [Interactive 3D Preview](${toFileUri(largeInteractiveReport)})`,
    ...(symlinkCreated ? [`9: [Temp Symlink Escape](${toFileUri(tempEscapingLink)})`] : []),
  ].join("\n");

  await writeFile(
    rolloutPath,
    [
      codexRow("event_msg", { type: "task_started", turn_id: "turn-html-1" }, 1),
      codexRow(
        "response_item",
        {
          type: "message",
          role: "user",
          id: "u-html",
          content: [{ type: "input_text", text: "show architecture report" }],
        },
        2
      ),
      codexRow(
        "response_item",
        {
          type: "message",
          role: "assistant",
          id: "a-html",
          status: "completed",
          phase: "final_answer",
          content: [{ type: "output_text", text: msgText }],
        },
        3
      ),
      codexRow("event_msg", { type: "task_complete", turn_id: "turn-html-1" }, 4),
    ].join("\n") + "\n",
    "utf8"
  );

  const config = {
    stateDir,
    appKey: APP_KEY,
    codexHome,
    antigravityBrain: join(root, "ag-brain"),
    antigravitySummaries: join(root, "conversation_summaries.db"),
    antigravityUsageSnapshot: null,
    lumiDatabase: join(root, "unused.sqlite"),
    lumiBaseUrl: "http://127.0.0.1:1",
    fridgeBaseUrl: "http://127.0.0.1:1",
    defaultWorkspaces: [workspace],
    toolMediaWorkspaces: {
      [workspace]: { roots: [artifactsDir] },
    },
    tempReportDir: fakeTempDir,
    streamWindowMs: 50,
  };

  gw = await createGateway(config);
  const baseUrl = await listen(gw.server);

  const get = (path, headers = {}) =>
    fetch(baseUrl + path, {
      signal: AbortSignal.timeout(8000),
      headers: { connection: "close", "x-pocket-app-key": APP_KEY, ...headers },
    });

  const sessionBase = `/api/agents/sessions/${encodeURIComponent("codex:h1")}/messages`;

  // 1. Messages projection: ONLY existing allowed HTML files (0, 1, 2, 7) are projected as pocket-doc://ref/<n> with docKind="html"
  const listRes = await get(sessionBase);
  assert.equal(listRes.status, 200);
  const listBody = await listRes.json();
  const htmlMsg = listBody.messages.find((m) => m.id === "a-html");
  assert.ok(htmlMsg, "expected a-html message");

  const projectedIndices = htmlMsg.documentRefs.map((r) => r.refIndex);
  assert.deepEqual(projectedIndices, [0, 1, 2, 7, 8]);
  for (const r of htmlMsg.documentRefs) {
    assert.equal(r.docKind, "html");
    assert.ok(r.ext === ".html" || r.ext === ".htm");
  }
  assert.ok(htmlMsg.text.includes("[Artifact HTML](pocket-doc://ref/0)"));
  assert.ok(htmlMsg.text.includes("[Arch Review](pocket-doc://ref/1)"));
  assert.ok(htmlMsg.text.includes("[Perf Report](pocket-doc://ref/2)"));
  assert.ok(!htmlMsg.text.includes("pocket-doc://ref/3"), "missing html must not become clickable");
  assert.ok(!htmlMsg.text.includes("pocket-doc://ref/4"), "unlisted temp html must not become clickable");
  assert.ok(!htmlMsg.text.includes("pocket-doc://ref/5"), "nested temp html must not become clickable");
  assert.ok(!htmlMsg.text.includes("pocket-doc://ref/6"), "traversal temp html must not become clickable");
  assert.ok(!htmlMsg.text.includes(fakeTempDir.replaceAll("\\", "/")), "host temp path must never leak");

  // 2. Direct preview of allowed artifact & temp HTML reports -> 200 + docKind="html" + zero temp dir path leak
  const artRes = await get(`${sessionBase}?view=document&messageId=a-html&refIndex=0`);
  assert.equal(artRes.status, 200);
  const artBody = await artRes.json();
  assert.equal(artBody.docKind, "html");
  assert.equal(artBody.ext, ".html");
  assert.match(artBody.content, /<h1>Artifact HTML<\/h1>/);

  const tempUrl = `${sessionBase}?view=document&messageId=a-html&refIndex=1`;
  const tempRes1 = await get(tempUrl);
  assert.equal(tempRes1.status, 200);
  const tempEtag1 = tempRes1.headers.get("etag");
  assert.ok(tempEtag1, "expected ETag on HTML report preview");
  const tempBody1 = await tempRes1.json();
  assert.equal(tempBody1.docKind, "html");
  assert.equal(tempBody1.ext, ".html");
  assert.equal(tempBody1.displayPath, "architecture-review-20261210-1720.html");
  assert.equal(tempBody1.truncated, false);
  assert.equal(tempBody1.content, initialHtml);

  // 3. ETag / 304 fast-path on second open
  const tempRes304 = await get(tempUrl, { "if-none-match": tempEtag1 });
  assert.equal(tempRes304.status, 304);
  assert.equal(await tempRes304.text(), "");

  // 4. Missing HTML -> 404 DOCUMENT_FILE_MISSING
  const missRes = await get(`${sessionBase}?view=document&messageId=a-html&refIndex=3`);
  assert.equal(missRes.status, 404);
  assert.equal((await missRes.json()).error, "DOCUMENT_FILE_MISSING");

  // 5. Temp unlisted, nested subdir, traversal, and escaping symlink -> 403 DOCUMENT_OUTSIDE_ROOT
  for (const deniedIdx of symlinkCreated ? [4, 5, 6, 9] : [4, 5, 6]) {
    const deniedRes = await get(`${sessionBase}?view=document&messageId=a-html&refIndex=${deniedIdx}`);
    assert.equal(deniedRes.status, 403, `expected 403 for refIndex=${deniedIdx}`);
    const deniedBody = await deniedRes.json();
    assert.equal(deniedBody.error, "DOCUMENT_OUTSIDE_ROOT", `expected DOCUMENT_OUTSIDE_ROOT for refIndex=${deniedIdx}`);
    assert.ok(!JSON.stringify(deniedBody).includes(fakeTempDir), "error payload must not leak host temp dir");
  }

  // 6. Review meta + line-ops-v1 delta sync on revised HTML report with byte-exact SHA-256 verification
  const meta1Res = await get(`${tempUrl}&review=meta`);
  assert.equal(meta1Res.status, 200);
  const meta1 = await meta1Res.json();
  assert.equal(meta1.docKind, "html");
  const baseContentId = meta1.review.contentId;
  const body1Res = await get(`${tempUrl}&review=body&event=${meta1.review.eventId}&contentId=${baseContentId}`);
  assert.equal(body1Res.status, 200);
  const body1 = await body1Res.json();
  assert.equal(body1.content, initialHtml);

  const revisedHtml = initialHtml.replace(
    "Candidate row 12: deep module leverage",
    "Candidate row 12: deep module leverage [REVISED]"
  );
  await writeFile(tempArchReport, revisedHtml, "utf8");

  const meta2Res = await get(`${tempUrl}&review=meta`);
  assert.equal(meta2Res.status, 200);
  const meta2 = await meta2Res.json();
  assert.notEqual(meta2.review.contentId, baseContentId);
  assert.equal(meta2.review.previousContentId, baseContentId);

  const deltaRes = await get(
    `${tempUrl}&review=body&event=${meta2.review.eventId}&contentId=${meta2.review.contentId}&baseContentId=${baseContentId}`
  );
  assert.equal(deltaRes.status, 200);
  const deltaBody = await deltaRes.json();
  assert.equal(deltaBody.docKind, "html");
  assert.equal(deltaBody.review.transfer, "delta");
  assert.equal(deltaBody.delta.format, LINE_DELTA_FORMAT);
  const reconstructed = applyLineDelta(initialHtml, deltaBody.delta.ops);
  assert.equal(reconstructed, revisedHtml);
  assert.equal(sha(reconstructed), meta2.contentSha256);

  // 7a. Large (~800 KiB > 512 KiB) self-contained interactive 3D HTML loads intact without JS mangling (both direct and review=meta/body)
  const largeUrl = `${sessionBase}?view=document&messageId=a-html&refIndex=8`;
  const largeRes = await get(largeUrl);
  assert.equal(largeRes.status, 200);
  const largeBody = await largeRes.json();
  assert.equal(largeBody.docKind, "html");
  assert.equal(largeBody.truncated, false);
  assert.ok(largeBody.byteLength > 700000, `expected >700 KiB intact HTML, got ${largeBody.byteLength}`);
  assert.ok(largeBody.content.includes("var L_KEY = vecNorm([-0.72, -0.45, 0.78]);"));
  assert.ok(largeBody.content.includes("var SORT_KEY = defaultKey;"));
  assert.ok(largeBody.content.includes('var api_key = "[REDACTED]";'));
  assert.doesNotMatch(largeBody.content, /sk-live-inline-js-secret|sk-live-embedded-json-secret/);
  const largeJsonMatch = /<script id="preview-data"[^>]*>([\s\S]*?)<\/script>/.exec(largeBody.content);
  assert.ok(largeJsonMatch, "expected intact single-line JSON script block");
  const largeJson = JSON.parse(largeJsonMatch[1]);
  assert.equal(largeJson.title, "LampShop");
  assert.equal(largeJson.levels[0].token, 4);
  assert.equal(largeJson.api_key, "[REDACTED]");
  const largeJsMatch = /<script>\n([\s\S]*?)\n<\/script>/.exec(largeBody.content);
  assert.ok(largeJsMatch, "expected intact viewer script block");
  assert.doesNotThrow(() => new vm.Script(largeJsMatch[1]));

  const largeMetaRes = await get(`${largeUrl}&review=meta`);
  assert.equal(largeMetaRes.status, 200);
  const largeMeta = await largeMetaRes.json();
  const largeReviewBodyRes = await get(
    `${largeUrl}&review=body&event=${largeMeta.review.eventId}&contentId=${largeMeta.review.contentId}`
  );
  assert.equal(largeReviewBodyRes.status, 200);
  const largeReviewBody = await largeReviewBodyRes.json();
  assert.equal(largeReviewBody.truncated, false);
  assert.equal(largeReviewBody.content, largeBody.content);

  // 7b. Oversized (> MAX_HTML_DOCUMENT_BYTES = 4 MiB) HTML report enforces cap, redacts boundary secret, preserves valid UTF-8
  const bigRes = await get(`${sessionBase}?view=document&messageId=a-html&refIndex=7`);
  assert.equal(bigRes.status, 200);
  const bigBody = await bigRes.json();
  assert.equal(bigBody.docKind, "html");
  assert.equal(bigBody.truncated, true);
  assert.ok(
    bigBody.byteLength <= MAX_HTML_DOCUMENT_BYTES,
    `expected <= ${MAX_HTML_DOCUMENT_BYTES} bytes, got ${bigBody.byteLength}`
  );
  assert.ok(
    bigBody.byteLength > MAX_HTML_DOCUMENT_BYTES - 1024 * 1024,
    `expected near 4 MiB cap before truncation, got ${bigBody.byteLength}`
  );
  assert.ok(!bigBody.content.includes("\uFFFD"), "must not split UTF-8 codepoint");
  assert.doesNotMatch(bigBody.content, /html-boundary-secret-token/);

  // 8. Global documentRoots=[] disables temp HTML report access immediately (403, never 304)
  config.documentRoots = [];
  const revokedRes = await get(tempUrl, { "if-none-match": tempEtag1 });
  assert.equal(revokedRes.status, 403);
  await revokedRes.body?.cancel();
  } finally {
    await gw?.close();
    await rm(root, { recursive: true, force: true, maxRetries: 6, retryDelay: 50 }).catch(() => {});
  }
});
