const PK = "PRIVATE " + "KEY";
import { tmpdir } from "node:os";
import assert from "node:assert/strict";
import { link, mkdir, mkdtemp, rm, symlink, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { pathToFileURL } from "node:url";
import { createGateway } from "../gateway/create-gateway.mjs";
import { documentPreview } from "../gateway/application/document-preview.mjs";
import { documentStorage } from "../gateway/storage/safe-document.mjs";
import { readActivityRecords } from "../gateway/adapters/codex/activity-records.mjs";
import { redactTextForPreview } from "../gateway/shared/document-redaction.mjs";
import { extractMarkdownFileRefs, mayContainMarkdownFileRefs } from "../gateway/shared/markdown-file-refs.mjs";
import { documentRoots } from "../gateway/contracts/document-roots.mjs";
import { gatewayPermitted as permitted } from "../gateway/contracts/mobile-routes.mjs";

const EVIDENCE_BASE = process.env.AGENT_POCKET_EVIDENCE ?? join(tmpdir(), "agent-pocket-evidence");
const APP_KEY = "synthetic-p3-diff-doc-preview-key";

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
    "+-----BEGIN RSA " + PK + "-----",
    "+MIIEpAIBAAKCAQEAsuperSecretPemLineOne1234567890",
    " MIIEpAIBAAKCAQEAsuperSecretPemContextLine234567",
    "-MIIEpAIBAAKCAQEAsuperSecretPemRemovedLine345678",
    "+-----END RSA " + PK + "-----",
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
  assert.match(result.text, new RegExp("^\\+\\[REDACTED " + PK + "\\]$", "m"));
  assert.match(result.text, /export const ok = true;/);
  assert.doesNotMatch(
    result.text,
    /private-user|super-secret-jwt|oldSecretKey|newSecretKey|ghp_1234|AIzaSyD|AKIAIOSF|envsecret9999|hunter2|old_tok_secret|context_secret_value|superSecretPem/
  );

  // Redact FIRST, then truncate by UTF-8 byte boundary (no partial secret leak, no broken UTF-8).
  const prefix = "安全中文段落".repeat(12) + "\n";
  const boundarySecret = "Authorization: Bearer boundary-secret-token-xyz987\n-----BEGIN " + PK + "-----\nSECRET_PEM_BODY_XYZ\n-----END " + PK + "-----\n";
  const maxBytes = Buffer.byteLength(prefix, "utf8") + 28;
  const truncated = redactTextForPreview(prefix + boundarySecret + "尾部内容".repeat(40), { maxBytes });
  assert.equal(truncated.truncated, true);
  assert.ok(truncated.byteLength <= maxBytes);
  assert.equal(truncated.byteLength, Buffer.byteLength(truncated.text, "utf8"));
  assert.ok(!truncated.text.includes("\uFFFD"));
  assert.doesNotMatch(truncated.text, /boundary-secret|SECRET_PEM_BODY/);

  // Unclosed PEM block truncated by maxInputBytes still leaks zero key body lines.
  const hugePem = "-----BEGIN OPENSSH " + PK + "-----\n" + "SECRET_KEY_BODY_LINE\n".repeat(400) + "-----END OPENSSH " + PK + "-----\n";
  const capped = redactTextForPreview(hugePem, { maxInputBytes: 512, maxBytes: 256 });
  assert.equal(capped.truncated, true);
  assert.doesNotMatch(capped.text, /SECRET_KEY_BODY_LINE/);
  assert.match(capped.text, new RegExp("\\[REDACTED " + PK + "\\]"));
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

  const refs = extractMarkdownFileRefs(raw, { platform: "win32" });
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

  // documentRoots must NEVER inherit richMediaRoots or antigravityBrain.
  const cfg = {
    defaultWorkspaces: ["D:/workspace/demo"],
    richMediaRoots: { "codex:s1": ["D:/AI/Artifacts"], "antigravity:a1": ["D:/AI/Artifacts"] },
    antigravityBrain: "D:/brain-dir",
  };
  assert.deepEqual(documentRoots(cfg, "codex:s1", "D:/workspace/demo", { platform: "win32" }), ["D:\\workspace\\demo"]);
  assert.deepEqual(documentRoots(cfg, "antigravity:a1", "D:/workspace/demo", { platform: "win32" }), ["D:\\workspace\\demo"]);
  assert.deepEqual(documentRoots(cfg, "antigravity:a1", "D:/other-unregistered", { platform: "win32" }), []);
  assert.deepEqual(documentRoots({ ...cfg, documentRoots: [] }, "codex:s1", "D:/workspace/demo", { platform: "win32" }), []);
  assert.deepEqual(
    documentRoots({ ...cfg, documentRoots: ["D:/workspace/demo/docs"] }, "codex:s1", "D:/workspace/demo", { platform: "win32" }),
    ["D:\\workspace\\demo\\docs"]
  );
  assert.deepEqual(
    documentRoots({ ...cfg, documentRoots: { "codex:s1": [] } }, "codex:s1", "D:/workspace/demo", { platform: "win32" }),
    []
  );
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
  const codexHome = join(root, "codex-home");
  const agBrain = join(root, "ag-brain");
  const agLogs = join(agBrain, "ag-sess", ".system_generated", "logs");
  const stateDir = join(root, "gateway-state");

  await Promise.all([
    mkdir(docsDir, { recursive: true }),
    mkdir(srcDir, { recursive: true }),
    mkdir(mediaOutsideDir, { recursive: true }),
    mkdir(outsideDir, { recursive: true }),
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
      "-----BEGIN EC " + PK + "-----",
      "MHcCAQEEIPrivateMarkdownPemBodyLine1234567890",
      "-----END EC " + PK + "-----",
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
  await symlink(outsideDir, junctionDir, process.platform === "win32" ? "junction" : "dir");

  // ~148 KiB UTF-8 markdown file with multi-byte Chinese chars and a secret near 128 KiB.
  const chunkLine = "这是一行用于测试文档预览截断边界的中文内容 0123456789\n";
  const prefixBytesTarget = 131072 - 120;
  const repeatCount = Math.ceil(prefixBytesTarget / Buffer.byteLength(chunkLine, "utf8"));
  const bigDocContent =
    chunkLine.repeat(repeatCount) +
    "Authorization: Bearer near-boundary-secret-token-123456\n" +
    "-----BEGIN " + PK + "-----\nNEAR_BOUNDARY_PEM_BODY\n-----END " + PK + "-----\n" +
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

  const codexDocMsgText = [
    "Review these docs:",
    `[README](docs/README.md)`,
    `[Design](${pathToFileURL(markdownExtPath).href})`,
    `[Large](docs/large.md)`,
    `[MediaDoc](${pathToFileURL(mediaDocPath).href})`,
    `[Outside](../outside-workspace/escape.md)`,
    `[BrainDoc](${pathToFileURL(brainDocPath).href})`,
    `[GitDoc](.git/info.md)`,
    `[EnvDoc](.env.md)`,
    `[KeysDoc](keys/key-notes.md)`,
    `[SecretsDoc](secrets/runbook.md)`,
    `[NMDoc](node_modules/pkg/README.md)`,
    `[JunctionDoc](linked-outside/escape.md)`,
    `[HardlinkDoc](docs/hardlink-alias.md)`,
    `[MissingDoc](docs/missing.md)`,
    `[TxtFile](docs/plain.txt)`,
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
              "+    // -----BEGIN " + PK + "-----",
              "+    // SUPER_SECRET_CODEX_PEM_BODY",
              "+    // -----END " + PK + "-----",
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
    .run("ag-sess", "AG P3 Session", JSON.stringify([pathToFileURL(workspace).href]));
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
    streamWindowMs: 50,
  };

  gateway = await createGateway(config);
  const origin = await listen(gateway.server);
  const get = (path, headers = {}, includeAuth = true) =>
    fetch(origin + path, {
      signal: AbortSignal.timeout(8000),
      headers: { connection: "close", ...(includeAuth ? { "x-pocket-app-key": APP_KEY } : {}), ...headers },
    });

  return { config, workspace, docsDir, get };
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
  assert.match(updateBody.diff, new RegExp("\\+\\[REDACTED " + PK + "\\]"));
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
  assert.match(doc0.content, new RegExp("\\[REDACTED " + PK + "\\]"));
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

  // Missing .md file inside workspace (refIndex=13) -> 404.
  const missingRes = await get(codexBase + "?view=document&messageId=a-docs&refIndex=13");
  await missingRes.body?.cancel();
  assert.equal(missingRes.status, 404);

  // Non-.md file (plain.txt) is NOT parsed as a markdown ref -> out-of-range refIndex=14 -> 404.
  const txtRes = await get(codexBase + "?view=document&messageId=a-docs&refIndex=14");
  await txtRes.body?.cancel();
  assert.equal(txtRes.status, 404);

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
