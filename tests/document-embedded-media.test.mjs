import test from "node:test";
import assert from "node:assert/strict";
import { execFile } from "node:child_process";
import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { promisify } from "node:util";
import { createGateway } from "../gateway/create-gateway.mjs";
import {
  externalizeHtmlInlineImages,
  extractHtmlImageRefs,
  extractHtmlTextAssetRefs,
  extractMarkdownImageRefs,
  normalizeHtmlDocumentMediaTarget,
  normalizeHtmlRelativePageTarget,
  resolveLocalImageFile,
} from "../gateway/shared/markdown-embedded-media.mjs";
import { documentMediaRoots } from "../gateway/contracts/rich-media-roots.mjs";
import { richNodes, safeDisplay } from "../gateway/application/rich-text.mjs";
import { extractMarkdownFileRefs, normalizeMarkdownFileTarget } from "../gateway/shared/markdown-file-refs.mjs";
import { resolveAllowedDocumentPath } from "../gateway/contracts/document-roots.mjs";
import { richMedia } from "../gateway/application/rich-media.mjs";
import { fileReview } from "../gateway/application/file-review.mjs";
import { reviewObservations } from "../gateway/storage/review-observations.mjs";
import { listen } from "./helpers/listen.mjs";

const exec = promisify(execFile);

test("extractMarkdownImageRefs extracts prose & carousel images while skipping normal code fences", () => {
  const docFile = "C:\\Users\\Admin\\.gemini\\antigravity\\brain\\sess-1\\report.md";
  const md = [
    "# 锚图对比",
    "",
    "![封面图](C:/Users/Admin/.gemini/antigravity/brain/sess-1/cover.png)",
    "",
    "````carousel",
    "![锚图 1 · 东区工业 (Gustave Doré 1872)](C:/Users/Admin/.gemini/antigravity/brain/sess-1/Anchor_01.jpg)",
    "<!-- slide -->",
    "![锚图 2 · 相对路径](./sub/Anchor_02.webp)",
    "```markdown",
    "![代码块示例不应解析](C:/Users/Admin/.gemini/antigravity/brain/sess-1/ignored_nested.png)",
    "```",
    "<!-- slide -->",
    "![锚图 3 · file URL](file:///C:/Users/Admin/.gemini/antigravity/brain/sess-1/Anchor_03.png \"optional title\")",
    "````",
    "",
    "```python",
    "# ![普通代码块里的假图](C:/Users/Admin/.gemini/antigravity/brain/sess-1/ignored.jpg)",
    "```",
    "",
    "![外链跳过](https://example.com/pic.png)",
    "![非图片跳过](C:/Users/Admin/.gemini/antigravity/brain/sess-1/notes.md)",
  ].join("\n");

  const refs = extractMarkdownImageRefs(md, docFile);
  assert.equal(refs.length, 4);
  assert.deepEqual(
    refs.map((r) => r.file),
    [
      "C:\\Users\\Admin\\.gemini\\antigravity\\brain\\sess-1\\cover.png",
      "C:\\Users\\Admin\\.gemini\\antigravity\\brain\\sess-1\\Anchor_01.jpg",
      "C:\\Users\\Admin\\.gemini\\antigravity\\brain\\sess-1\\sub\\Anchor_02.webp",
      "C:\\Users\\Admin\\.gemini\\antigravity\\brain\\sess-1\\Anchor_03.png",
    ]
  );
  assert.equal(refs[0].target, "C:/Users/Admin/.gemini/antigravity/brain/sess-1/cover.png");
  assert.equal(refs[1].label, "锚图 1 · 东区工业 (Gustave Doré 1872)");
  assert.equal(refs[2].target, "./sub/Anchor_02.webp");
  assert.equal(refs[3].target, "file:///C:/Users/Admin/.gemini/antigravity/brain/sess-1/Anchor_03.png");
});

test("richMedia.projectDocumentMedia enforces roots allowlist and supports read & revocation", async () => {
  const sessionKey = "antigravity:sess-1";
  const root = "C:\\Users\\Admin\\.gemini\\antigravity\\brain\\sess-1";
  const hidden = new Set();
  const session = { id: sessionKey, archived: false, capabilities: ["read"] };
  const fakeBytes = Buffer.from("webp-thumb-bytes");
  let inspectCalls = 0;

  const rm = richMedia({
    gatewayId: "gw-test",
    appKey: "test-key",
    rootsFor: () => [root],
    hidden,
    peer: () => ({
      async mediaSource(messageId) {
        return { session, mediaWorkspace: "D:\\workspace\\dreambubble", message: { id: messageId, text: "see doc" } };
      },
    }),
    storage: {
      async inspect({ file }) {
        inspectCalls++;
        return {
          identity: `id:${file}`,
          aspectRatio: 1.5,
          variants: ["thumb", "full", "lossless"],
          sizeBytes: 12345,
        };
      },
      async probe({ file }) {
        return `id:${file}`;
      },
      async render() {
        return fakeBytes;
      },
    },
  });

  try {
    const content = [
      "![允许图片](C:/Users/Admin/.gemini/antigravity/brain/sess-1/Anchor_01.jpg)",
      "![越界图片](C:/Users/Admin/Desktop/secret.png)",
    ].join("\n");

    const items = await rm.projectDocumentMedia(sessionKey, {
      session,
      workspace: "D:\\workspace\\dreambubble",
      messageId: "msg-1",
      documentFile: `${root}\\plan.md`,
      content,
    });

    assert.equal(items.length, 1);
    assert.equal(inspectCalls, 1);
    assert.equal(items[0].target, "C:/Users/Admin/.gemini/antigravity/brain/sess-1/Anchor_01.jpg");
    assert.equal(items[0].kind, "image");
    assert.equal(items[0].aspectRatio, 1.5);
    assert.ok(items[0].mediaId.length >= 16);
    assert.ok(items[0].revision.length === 64);

    const downloaded = await rm.read({ key: sessionKey, id: items[0].mediaId, variant: "thumb" });
    assert.deepEqual(downloaded.bytes, fakeBytes);

    // Hide session -> existing document media grant is revoked.
    hidden.add(sessionKey);
    await assert.rejects(
      () => rm.read({ key: sessionKey, id: items[0].mediaId, variant: "thumb" }),
      (err) => err?.status === 404
    );
  } finally {
    rm.close();
  }
});

test("fileReview attaches live embeddedMedia on meta & body without persisting ephemeral tokens in SQLite", async () => {
  const storage = reviewObservations(":memory:");
  let enrichCount = 0;
  const review = fileReview({
    gatewayId: "gw-test",
    key: "secret-key",
    storage,
    async grant(source) {
      return {
        file: "C:\\brain\\sess-1\\spec.md",
        evidence: 1000,
        mediaContext: { session: { id: source.key, capabilities: ["read"] }, workspace: "D:\\ws", messageId: source.messageId },
        payload: {
          ok: true,
          sessionId: source.key,
          title: "spec.md",
          docKind: "markdown",
          content: "# Spec\n\n![图1](C:/brain/sess-1/a.png)\n",
          truncated: false,
          mtimeMs: 1000,
        },
      };
    },
    async enrichDocumentMedia({ content }) {
      enrichCount++;
      assert.ok(content.includes("![图1]"));
      return [
        {
          target: "C:/brain/sess-1/a.png",
          kind: "image",
          label: "图1",
          mediaId: `live-token-${enrichCount}-12345678`,
          revision: "a".repeat(64),
          expiresAt: "2099-01-01T00:00:00.000Z",
          variants: ["thumb", "full"],
        },
      ];
    },
  });

  try {
    const source = { key: "antigravity:sess-1", view: "document", messageId: "msg-1", refIndex: 0 };
    const meta1 = await review.read(source, new URLSearchParams("review=meta"));
    assert.equal(meta1.embeddedMedia?.length, 1);
    assert.equal(meta1.embeddedMedia[0].mediaId, "live-token-1-12345678");

    const meta2 = await review.read(source, new URLSearchParams("review=meta"));
    assert.equal(meta2.embeddedMedia?.length, 1);
    assert.equal(meta2.embeddedMedia[0].mediaId, "live-token-2-12345678");

    const body = await review.read(
      source,
      new URLSearchParams(`review=body&event=${meta2.review.eventId}&contentId=${meta2.review.contentId}`)
    );
    assert.equal(body.embeddedMedia?.length, 1);
    assert.equal(body.embeddedMedia[0].mediaId, "live-token-3-12345678");
  } finally {
    review.close();
  }
});

test("end-to-end HTTP review=meta/body & view=document serve embedded carousel images via /media/:id/:variant", { skip: process.platform !== "win32" }, async (t) => {
  const baseTmp = join(process.cwd(), ".tmp");
  await mkdir(baseTmp, { recursive: true });
  const root = await mkdtemp(join(baseTmp, "doc-emb-media-"));
  let gateway;
  t.after(async () => {
    await gateway?.close();
    await rm(root, { recursive: true, force: true });
  });

  const convId = "docmedia1234";
  const sessionKey = `antigravity:${convId}`;
  const brain = join(root, "brain");
  const convDir = join(brain, convId);
  const logs = join(convDir, ".system_generated", "logs");
  await mkdir(logs, { recursive: true });

  const img1 = join(convDir, "Anchor_01.jpg");
  const img2 = join(convDir, "Anchor_02.png");
  const py = process.env.AGENT_POCKET_MEDIA_PYTHON || "python";
  await exec(py, ["-I", "-B", "-c", [
    "import sys; from PIL import Image",
    "Image.new('RGB', (320, 180), '#4a6fa5').save(sys.argv[1], 'JPEG')",
    "Image.new('RGBA', (200, 200), '#d97706').save(sys.argv[2], 'PNG')",
  ].join("\n"), img1, img2], { windowsHide: true });

  const docPath = join(convDir, "arch_comparison.md");
  const docContent = [
    "# 锚图方案对比",
    "",
    "````carousel",
    `![锚图 1 · 工业密实](${img1.replaceAll("\\", "/")})`,
    "<!-- slide -->",
    "![锚图 2 · 相对路径](./Anchor_02.png)",
    "````",
  ].join("\n");
  await writeFile(docPath, docContent, "utf8");

  const msgText = `详见 [arch_comparison.md](file:///${docPath.replaceAll("\\", "/")})`;
  const rows = JSON.stringify({
    step_index: 101,
    type: "PLANNER_RESPONSE",
    source: "MODEL",
    status: "DONE",
    content: msgText,
    created_at: "2026-12-16T01:00:00.000Z",
  }) + "\n";
  await writeFile(join(logs, "transcript.jsonl"), rows, "utf8");

  const appKey = "doc-embedded-e2e-key";
  gateway = await createGateway({
    stateDir: join(root, "state"),
    appKey,
    antigravityBrain: brain,
    antigravityUsageSnapshot: null,
    codexHome: root,
    lumiDatabase: join(root, "unused.sqlite"),
  });
  const port = await listen(gateway.server);
  const req = (path) => fetch(`http://127.0.0.1:${port}${path}`, { headers: { "X-Pocket-App-Key": appKey } });
  const encodedKey = encodeURIComponent(sessionKey);

  const histRes = await req(`/api/agents/sessions/${encodedKey}/messages?limit=5`);
  assert.equal(histRes.status, 200);
  const hist = await histRes.json();
  const msg = hist.messages.find((m) => m.role === "assistant");
  assert.ok(msg?.documentRefs?.length >= 1, "expected documentRef on assistant message");

  const docBase = `/api/agents/sessions/${encodedKey}/messages?view=document&messageId=${encodeURIComponent(msg.id)}&refIndex=0`;
  const metaRes = await req(`${docBase}&review=meta`);
  assert.equal(metaRes.status, 200);
  const meta = await metaRes.json();
  assert.equal(meta.embeddedMedia?.length, 2, "expected 2 embeddedMedia items in review=meta");

  const bodyRes = await req(`${docBase}&review=body&event=${meta.review.eventId}&contentId=${meta.review.contentId}`);
  assert.equal(bodyRes.status, 200);
  const body = await bodyRes.json();
  assert.equal(body.embeddedMedia?.length, 2, "expected 2 embeddedMedia items in review=body");

  for (const item of meta.embeddedMedia) {
    const thumbRes = await req(`/api/agents/sessions/${encodedKey}/media/${item.mediaId}/thumb`);
    assert.equal(thumbRes.status, 200, `thumb download failed for ${item.target}`);
    assert.equal(thumbRes.headers.get("content-type"), "image/webp");
    const thumbBytes = await thumbRes.arrayBuffer();
    assert.ok(thumbBytes.byteLength > 20);
  }

  // Plain view=document also returns embeddedMedia.
  const plainRes = await req(docBase);
  assert.equal(plainRes.status, 200);
  const plain = await plainRes.json();
  assert.equal(plain.embeddedMedia?.length, 2);
});

test("extractHtmlImageRefs & extractHtmlTextAssetRefs extract HTML attrs, CSS url(), script arrays, and sibling assets safely", () => {
  const docFile = "C:\\mock\\workspace\\preview\\index.html";
  const html = `<!doctype html>
<html>
<head>
  <link rel="stylesheet" href="./styles/theme.css?v=2">
  <link rel="stylesheet" href="../outside.css">
  <link rel="stylesheet" href="https://cdn.example.com/app.css">
  <script src="viewer.js"></script>
  <style>.hero { background-image: url("bg/hero_banner.webp#top"); }</style>
</head>
<body>
  <img src="P03_Specimen_Noon.png" srcset="P03_Specimen_Noon.png 1x, sub/P03_HiRes.jpg 2x" alt="Specimen">
  <img src="icons/badge.svg" alt="Badge">
  <img src="https://example.com/remote.png">
  <img src="data:image/png;base64,AAAA">
  <video poster="poster_frame.jpg" src="demo_clip.mp4"></video>
  <a href="P04_Petals_Noon.png">Original</a>
  <script>
    const GROUPS = [
      { id: "petals", shots: [["Noon", "P04_Petals_Noon.png"], ["Dusk", "./shots/P05_Dusk.png"]] },
      { id: "bad", shots: [["Escape", "../../secret.png"], ["Remote", "https://example.com/x.png"]] },
    ];
  </script>
</body>
</html>`;

  const mediaRefs = extractHtmlImageRefs(html, docFile);
  assert.deepEqual(
    mediaRefs.map((r) => r.target),
    [
      "P03_Specimen_Noon.png",
      "poster_frame.jpg",
      "demo_clip.mp4",
      "P04_Petals_Noon.png",
      "sub/P03_HiRes.jpg",
      "bg/hero_banner.webp",
      "shots/P05_Dusk.png",
    ]
  );

  const assetRefs = extractHtmlTextAssetRefs(html, docFile);
  assert.deepEqual(
    assetRefs.map((r) => [r.target, r.mime]),
    [
      ["styles/theme.css", "text/css"],
      ["viewer.js", "text/javascript"],
      ["icons/badge.svg", "image/svg+xml"],
    ]
  );
});

test("end-to-end HTTP review=meta/body & view=document serve HTML embeddedMedia and sibling embeddedAssets", { skip: process.platform !== "win32" }, async (t) => {
  const baseTmp = join(process.cwd(), ".tmp");
  await mkdir(baseTmp, { recursive: true });
  const root = await mkdtemp(join(baseTmp, "html-emb-media-"));
  let gateway;
  t.after(async () => {
    await gateway?.close();
    await rm(root, { recursive: true, force: true });
  });

  const convId = "htmlmedia5678";
  const sessionKey = `antigravity:${convId}`;
  const brain = join(root, "brain");
  const convDir = join(brain, convId);
  const logs = join(convDir, ".system_generated", "logs");
  const previewDir = join(convDir, "Botanical_Preview");
  await mkdir(logs, { recursive: true });
  await mkdir(previewDir, { recursive: true });

  const img1 = join(previewDir, "P03_Specimen_Noon.png");
  const img2 = join(previewDir, "P04_Petals_Noon.png");
  const py = process.env.AGENT_POCKET_MEDIA_PYTHON || "python";
  await exec(py, ["-I", "-B", "-c", [
    "import sys; from PIL import Image",
    "Image.new('RGB', (320, 180), '#2d6a4f').save(sys.argv[1], 'PNG')",
    "Image.new('RGB', (240, 160), '#b56576').save(sys.argv[2], 'PNG')",
  ].join("\n"), img1, img2], { windowsHide: true });

  await writeFile(join(previewDir, "theme.css"), "body { background: #101414; }\n", "utf8");
  await writeFile(join(previewDir, "badge.svg"), "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 8 8\"></svg>\n", "utf8");
  await writeFile(join(convDir, "secret.css"), "/* outside preview dir */\n", "utf8");

  const htmlPath = join(previewDir, "index.html");
  const htmlContent = [
    "<!doctype html><html><head>",
    "<link rel=\"stylesheet\" href=\"theme.css\">",
    "<link rel=\"stylesheet\" href=\"../secret.css\">",
    "</head><body>",
    "<img src=\"P03_Specimen_Noon.png\" alt=\"Specimen\">",
    "<img src=\"badge.svg\" alt=\"Badge\">",
    "<script>const SHOTS = [[\"Petals\", \"P04_Petals_Noon.png\"]];</script>",
    "</body></html>",
  ].join("\n");
  await writeFile(htmlPath, htmlContent, "utf8");

  const msgText = `打开报告 [index.html](file:///${htmlPath.replaceAll("\\", "/")})`;
  const rows = JSON.stringify({
    step_index: 201,
    type: "PLANNER_RESPONSE",
    source: "MODEL",
    status: "DONE",
    content: msgText,
    created_at: "2026-12-17T10:00:00.000Z",
  }) + "\n";
  await writeFile(join(logs, "transcript.jsonl"), rows, "utf8");

  const appKey = "html-embedded-e2e-key";
  gateway = await createGateway({
    stateDir: join(root, "state"),
    appKey,
    antigravityBrain: brain,
    antigravityUsageSnapshot: null,
    codexHome: root,
    lumiDatabase: join(root, "unused.sqlite"),
  });
  const port = await listen(gateway.server);
  const req = (path) => fetch(`http://127.0.0.1:${port}${path}`, { headers: { "X-Pocket-App-Key": appKey } });
  const encodedKey = encodeURIComponent(sessionKey);

  const histRes = await req(`/api/agents/sessions/${encodedKey}/messages?limit=5`);
  assert.equal(histRes.status, 200);
  const hist = await histRes.json();
  const msg = hist.messages.find((m) => m.role === "assistant");
  assert.ok(msg?.documentRefs?.length >= 1, "expected HTML documentRef on assistant message");

  const docBase = `/api/agents/sessions/${encodedKey}/messages?view=document&messageId=${encodeURIComponent(msg.id)}&refIndex=0`;
  const metaRes = await req(`${docBase}&review=meta`);
  assert.equal(metaRes.status, 200);
  const meta = await metaRes.json();
  assert.equal(meta.docKind, "html");
  assert.equal(meta.embeddedMedia?.length, 2, "expected 2 HTML embeddedMedia items in review=meta");
  assert.deepEqual(
    meta.embeddedAssets?.map((a) => [a.target, a.mime]),
    [["theme.css", "text/css"], ["badge.svg", "image/svg+xml"]]
  );

  const bodyRes = await req(`${docBase}&review=body&event=${meta.review.eventId}&contentId=${meta.review.contentId}`);
  assert.equal(bodyRes.status, 200);
  const body = await bodyRes.json();
  assert.equal(body.embeddedMedia?.length, 2, "expected 2 HTML embeddedMedia items in review=body");
  assert.equal(body.embeddedAssets?.length, 2, "expected 2 HTML embeddedAssets items in review=body");

  for (const item of meta.embeddedMedia) {
    const fullRes = await req(`/api/agents/sessions/${encodedKey}/media/${item.mediaId}/full`);
    assert.equal(fullRes.status, 200, `full download failed for ${item.target}`);
    assert.equal(fullRes.headers.get("content-type"), "image/webp");
    const fullBytes = await fullRes.arrayBuffer();
    assert.ok(fullBytes.byteLength > 20);
  }

  const plainRes = await req(docBase);
  assert.equal(plainRes.status, 200);
  const plain = await plainRes.json();
  assert.equal(plain.embeddedMedia?.length, 2);
  assert.equal(plain.embeddedAssets?.length, 2);
});

test("end-to-end HTTP externalizes >512KiB self-contained HTML inline data:image blobs without truncating markup", { skip: process.platform !== "win32" }, async (t) => {
  const baseTmp = join(process.cwd(), ".tmp");
  await mkdir(baseTmp, { recursive: true });
  const root = await mkdtemp(join(baseTmp, "html-inline-datauri-"));
  let gateway;
  t.after(async () => {
    await gateway?.close();
    await rm(root, { recursive: true, force: true });
  });

  const convId = "htmlinline9999";
  const sessionKey = `antigravity:${convId}`;
  const brain = join(root, "brain");
  const convDir = join(brain, convId);
  const logs = join(convDir, ".system_generated", "logs");
  await mkdir(logs, { recursive: true });

  // Generate 2 real high-entropy WebP/PNG data URIs totaling >700 KiB so raw HTML exceeds 512 KiB
  const py = process.env.AGENT_POCKET_MEDIA_PYTHON || "python";
  const { stdout: b64Out } = await exec(py, ["-I", "-B", "-c", [
    "import base64, io, json, os; from PIL import Image",
    "def mk(fmt, size):",
    "  raw = os.urandom(size[0]*size[1]*3)",
    "  im = Image.frombytes('RGB', size, raw)",
    "  buf = io.BytesIO(); im.save(buf, fmt); return base64.b64encode(buf.getvalue()).decode('ascii')",
    "print(json.dumps([mk('WEBP', (640, 480)), mk('PNG', (400, 300))]))",
  ].join("\n")], { windowsHide: true });
  const [webpB64, pngB64] = JSON.parse(b64Out.trim());
  assert.ok(webpB64.length + pngB64.length > 560_000, "fixture inline data URIs should exceed 512 KiB");

  const htmlPath = join(convDir, "self_contained_gallery.html");
  const htmlContent = [
    "<!doctype html><html><head><title>Self Contained</title></head><body>",
    `<img id="shot1" src="data:image/webp;base64,${webpB64}">`,
    `<img id="shot2" src="data:image/png;base64,${pngB64}">`,
    `<img id="shot1_dup" src="data:image/webp;base64,${webpB64}">`,
    "<script>window.__READY__ = true;</script>",
    "</body></html>",
  ].join("\n");
  assert.ok(Buffer.byteLength(htmlContent, "utf8") > 560_000);
  await writeFile(htmlPath, htmlContent, "utf8");

  const { html: rewrittenPreview, inlineImages } = externalizeHtmlInlineImages(htmlContent);
  assert.equal(inlineImages.length, 2, "duplicate inline data URI should be deduplicated");
  assert.ok(rewrittenPreview.length < 1024, "rewritten markup should drop below 1 KiB");

  const msgText = `查看图册 [self_contained_gallery.html](file:///${htmlPath.replaceAll("\\", "/")})`;
  await writeFile(join(logs, "transcript.jsonl"), JSON.stringify({
    step_index: 301,
    type: "PLANNER_RESPONSE",
    source: "MODEL",
    status: "DONE",
    content: msgText,
    created_at: "2026-12-17T11:20:00.000Z",
  }) + "\n", "utf8");

  const appKey = "html-inline-e2e-key";
  gateway = await createGateway({
    stateDir: join(root, "state"),
    appKey,
    antigravityBrain: brain,
    antigravityUsageSnapshot: null,
    codexHome: root,
    lumiDatabase: join(root, "unused.sqlite"),
  });
  const port = await listen(gateway.server);
  const req = (path) => fetch(`http://127.0.0.1:${port}${path}`, { headers: { "X-Pocket-App-Key": appKey } });
  const encodedKey = encodeURIComponent(sessionKey);

  const hist = await (await req(`/api/agents/sessions/${encodedKey}/messages?limit=5`)).json();
  const msg = hist.messages.find((m) => m.role === "assistant");
  const docBase = `/api/agents/sessions/${encodedKey}/messages?view=document&messageId=${encodeURIComponent(msg.id)}&refIndex=0`;

  const metaRes = await req(`${docBase}&review=meta`);
  assert.equal(metaRes.status, 200);
  const meta = await metaRes.json();
  assert.equal(meta.docKind, "html");
  assert.equal(meta.truncated, false, "externalized self-contained HTML must not truncate");
  assert.equal(meta.embeddedMedia?.length, 2);
  assert.ok(meta.embeddedMedia.every((m) => m.target.startsWith("__pocket_inline/")));

  const bodyRes = await req(`${docBase}&review=body&event=${meta.review.eventId}&contentId=${meta.review.contentId}`);
  assert.equal(bodyRes.status, 200);
  const body = await bodyRes.json();
  assert.equal(body.truncated, false);
  assert.ok(body.content.includes("window.__READY__ = true;"), "trailing script must survive intact");
  assert.ok(!body.content.includes("data:image/webp;base64,"), "large inline base64 blob should be externalized");

  for (const item of meta.embeddedMedia) {
    const fullRes = await req(`/api/agents/sessions/${encodedKey}/media/${item.mediaId}/full`);
    assert.equal(fullRes.status, 200, `inline media /full failed for ${item.target}`);
    assert.equal(fullRes.headers.get("content-type"), "image/webp");
    const fullBytes = await fullRes.arrayBuffer();
    assert.ok(fullBytes.byteLength > 100);
  }
});

test("ISS-468: HTML report serves parent-relative worktree media statically and JS-concatenated media on demand via view=document-media within workspace boundary", { skip: process.platform !== "win32" }, async (t) => {
  assert.equal(
    normalizeHtmlDocumentMediaTarget("../../../.worktrees/worker-a/art/renders/Hero_01.png?v=1#top"),
    "../../../.worktrees/worker-a/art/renders/Hero_01.png"
  );
  assert.equal(normalizeHtmlDocumentMediaTarget("../../../.worktrees/worker-a/notes.md"), "");
  assert.equal(normalizeHtmlDocumentMediaTarget("file:///D:/secret.png"), "");
  assert.equal(normalizeHtmlDocumentMediaTarget("../../../.worktrees/a\\b.png"), "");

  const baseTmp = join(process.cwd(), ".tmp");
  await mkdir(baseTmp, { recursive: true });
  const root = await mkdtemp(join(baseTmp, "html-dynamic-media-"));
  let gateway;
  t.after(async () => {
    await gateway?.close();
    await rm(root, { recursive: true, force: true });
  });

  const projectsDir = join(root, "projects");
  const projectDir = join(projectsDir, "sample-world");
  const siblingDir = join(projectsDir, "other-world");
  const htmlDir = join(projectDir, ".evidence", "coordination", "VisualT4");
  const wtStaticDir = join(projectDir, ".worktrees", "worker-a", "art", "renders");
  const wtDynamicDir = join(projectDir, ".worktrees", "worker-b", "art", "walk");
  const evDynamicDir = join(projectDir, ".evidence", "archive", "shots");
  const gitHiddenDir = join(projectDir, ".git");
  const convId = "htmldyn4680";
  const sessionKey = `antigravity:${convId}`;
  const brain = join(root, "brain");
  const logs = join(brain, convId, ".system_generated", "logs");

  await Promise.all([
    mkdir(htmlDir, { recursive: true }),
    mkdir(wtStaticDir, { recursive: true }),
    mkdir(wtDynamicDir, { recursive: true }),
    mkdir(evDynamicDir, { recursive: true }),
    mkdir(gitHiddenDir, { recursive: true }),
    mkdir(siblingDir, { recursive: true }),
    mkdir(logs, { recursive: true }),
  ]);

  const staticImg = join(wtStaticDir, "hero_01.png");
  const dynamicWtImg = join(wtDynamicDir, "EntryHall.png");
  const dynamicEvImg = join(evDynamicDir, "Shot_02.png");
  const gitImg = join(gitHiddenDir, "hidden.png");
  const siblingImg = join(siblingDir, "secret.png");

  const py = process.env.AGENT_POCKET_MEDIA_PYTHON || "python";
  await exec(py, ["-I", "-B", "-c", [
    "import sys; from PIL import Image",
    "for p, col in zip(sys.argv[1:], ['#2a9d8f', '#e76f51', '#264653', '#111111', '#999999']):",
    "  Image.new('RGB', (320, 240), col).save(p, 'PNG')",
  ].join("\n"), staticImg, dynamicWtImg, dynamicEvImg, gitImg, siblingImg], { windowsHide: true });

  const htmlPath = join(htmlDir, "review.html");
  const htmlContent = [
    "<!doctype html><html><body>",
    "<img id=\"hero\">",
    "<script>",
    "const dirs = { t: ['../../../.worktrees/worker-b/art/walk/', '../../../.evidence/archive/shots/'] };",
    "const rows = [['EntryHall', '厅堂'], ['Shot_02', '归档']];",
    "const extra = ['../../../.worktrees/worker-a/art/renders/hero_01.png'];",
    "const dynamicSrc = (i) => dirs.t[i] + rows[i][0] + '.png';",
    "</script>",
    "</body></html>",
  ].join("\n");
  await writeFile(htmlPath, htmlContent, "utf8");

  const summaryPath = join(root, "conversation_summaries.db");
  const { DatabaseSync } = await import("node:sqlite");
  const { pathToFileURL } = await import("node:url");
  const db = new DatabaseSync(summaryPath);
  db.exec("CREATE TABLE conversation_summaries(conversation_id TEXT PRIMARY KEY, workspace_uris TEXT)");
  db.prepare("INSERT INTO conversation_summaries VALUES(?, ?)").run(convId, JSON.stringify([pathToFileURL(projectDir).href]));
  db.close();

  await writeFile(join(logs, "transcript.jsonl"), JSON.stringify({
    step_index: 401,
    type: "PLANNER_RESPONSE",
    source: "MODEL",
    status: "DONE",
    content: `查看评审页 [review.html](file:///${htmlPath.replaceAll("\\", "/")})`,
    created_at: "2026-12-20T00:40:00.000Z",
  }) + "\n", "utf8");

  const appKey = "html-dynamic-media-e2e-key";
  gateway = await createGateway({
    stateDir: join(root, "state"),
    appKey,
    workspaceRoots: [projectsDir],
    antigravityBrain: brain,
    antigravitySummaries: summaryPath,
    antigravityUsageSnapshot: null,
    codexHome: join(root, "empty-codex"),
    lumiDatabase: join(root, "unused.sqlite"),
  });
  const port = await listen(gateway.server);
  const req = (path) => fetch(`http://127.0.0.1:${port}${path}`, { headers: { "X-Pocket-App-Key": appKey } });
  const encodedKey = encodeURIComponent(sessionKey);

  const hist = await (await req(`/api/agents/sessions/${encodedKey}/messages?limit=5`)).json();
  const msg = hist.messages.find((m) => m.role === "assistant");
  assert.ok(msg?.documentRefs?.length === 1);
  const ref = msg.documentRefs[0];
  const docQuery = `messageId=${encodeURIComponent(msg.id)}&refIndex=${ref.refIndex}&rev=${ref.rev}`;

  // 1. Static parent-relative worktree image is pre-projected in embeddedMedia and downloadable
  const docRes = await req(`/api/agents/sessions/${encodedKey}/messages?view=document&${docQuery}`);
  assert.equal(docRes.status, 200);
  const doc = await docRes.json();
  assert.equal(doc.displayPath, ".evidence/coordination/VisualT4/review.html");
  assert.equal(doc.embeddedMedia?.length, 1);
  assert.equal(doc.embeddedMedia[0].target, "../../../.worktrees/worker-a/art/renders/hero_01.png");
  const staticDl = await req(`/api/agents/sessions/${encodedKey}/media/${doc.embeddedMedia[0].mediaId}/full`);
  assert.equal(staticDl.status, 200);
  assert.equal(staticDl.headers.get("content-type"), "image/webp");
  assert.ok((await staticDl.arrayBuffer()).byteLength > 50);

  // 2. Dynamically JS-concatenated worktree & .evidence images resolve on demand via view=document-media
  for (const relTarget of [
    "../../../.worktrees/worker-b/art/walk/EntryHall.png",
    "../../../.evidence/archive/shots/Shot_02.png",
  ]) {
    const dynRes = await req(
      `/api/agents/sessions/${encodedKey}/messages?view=document-media&${docQuery}&target=${encodeURIComponent(relTarget)}`
    );
    assert.equal(dynRes.status, 200, `view=document-media failed for ${relTarget}`);
    const dynJson = await dynRes.json();
    assert.equal(dynJson.media?.target, relTarget);
    assert.ok(dynJson.media?.mediaId?.length >= 16);
    const imgRes = await req(`/api/agents/sessions/${encodedKey}/media/${dynJson.media.mediaId}/full`);
    assert.equal(imgRes.status, 200, `/media/full failed for ${relTarget}`);
    assert.equal(imgRes.headers.get("content-type"), "image/webp");
    assert.ok((await imgRes.arrayBuffer()).byteLength > 50);
  }

  // 3. Sibling project traversal, .git sensitive segment, and non-media extensions fail closed with 404
  for (const blockedTarget of [
    "../../../../other-world/secret.png",
    "../../../.git/hidden.png",
    "../../../.evidence/coordination/VisualT4/review.html",
  ]) {
    const badRes = await req(
      `/api/agents/sessions/${encodedKey}/messages?view=document-media&${docQuery}&target=${encodeURIComponent(blockedTarget)}`
    );
    assert.equal(badRes.status, 404, `expected 404 for blocked target ${blockedTarget}`);
  }
});

test("leading-slash Windows drive paths (/C:/...) resolve cleanly for chat media, embedded images, and documents while blocking traversal and POSIX paths (ISS-488)", () => {
  const msg = [
    "![桥背悬街实机画面](/C:/Users/Sample/outputs/Span/RedDoor.png)",
    "- [手机版实机录像](/C:/Users/Sample/outputs/Span/BridgeWalk.mp4)",
    "- [三种天色对照](/C:/Users/Sample/outputs/Span/BridgeGallery.html)",
    "- [工作流报告](/C:/Users/Sample/outputs/Span/Workflow.md)",
    "- [本机脚本](/D:/workspace/demo/Play.cmd)",
  ].join("\n");

  const mediaNodes = richNodes(msg, true).filter(n => typeof n === "object" && n.kind);
  assert.deepEqual(
    mediaNodes.map(n => [n.kind, n.label, n.file]),
    [
      ["image", "桥背悬街实机画面", "C:/Users/Sample/outputs/Span/RedDoor.png"],
      ["video", "手机版实机录像", "C:/Users/Sample/outputs/Span/BridgeWalk.mp4"],
    ]
  );
  assert.equal(safeDisplay("见 /C:/Users/Sample/outputs/Span/RedDoor.png 截图"), "见 RedDoor.png 截图");

  const docRefs = extractMarkdownFileRefs(msg, { platform: "win32" });
  assert.deepEqual(
    docRefs.map(r => [r.label, r.rawPath, r.docKind]),
    [
      ["三种天色对照", "C:/Users/Sample/outputs/Span/BridgeGallery.html", "html"],
      ["工作流报告", "C:/Users/Sample/outputs/Span/Workflow.md", "markdown"],
    ]
  );

  const allowed = resolveAllowedDocumentPath("/C:/Users/Sample/outputs/Span/Workflow.md", {
    platform: "win32",
    roots: ["C:/Users/Sample/outputs"],
  });
  assert.equal(allowed.file, "C:\\Users\\Sample\\outputs\\Span\\Workflow.md");
  assert.equal(allowed.docKind, "markdown");

  const embedded = resolveLocalImageFile("/C:/Users/Sample/outputs/Span/RedDoor.png", "C:\\Users\\Sample\\outputs\\Span\\Workflow.md");
  assert.deepEqual(embedded, {
    file: "C:\\Users\\Sample\\outputs\\Span\\RedDoor.png",
    fileName: "RedDoor.png",
  });

  // Security invariants: non-drive POSIX paths on Windows, UNC paths, and sensitive segments stay rejected.
  assert.equal(normalizeMarkdownFileTarget("/etc/passwd.md", { platform: "win32" }), undefined);
  assert.equal(normalizeMarkdownFileTarget("//server/share/doc.md", { platform: "win32" }), undefined);
  assert.equal(
    resolveAllowedDocumentPath("/C:/Users/Sample/outputs/.git/config.md", {
      platform: "win32",
      roots: ["C:/Users/Sample/outputs"],
    }).error,
    "FORBIDDEN"
  );
  assert.equal(
    resolveLocalImageFile("//server/share/secret.png", "C:\\Users\\Sample\\outputs\\Workflow.md"),
    null
  );
  assert.equal(
    resolveLocalImageFile("/C:/Users/Sample/outputs/Span/notes.md", "C:\\Users\\Sample\\outputs\\Workflow.md"),
    null
  );
  const parentResolved = resolveLocalImageFile(
    "/C:/Users/Sample/outputs/../secret.png",
    "C:\\Users\\Sample\\outputs\\Workflow.md"
  );
  assert.equal(parentResolved?.file, "C:\\Users\\Sample\\secret.png");
});

test("documentMediaRoots merges documentRoots with non-empty richMediaRoots while respecting explicit empty disable, and subPath serves sibling HTML pages safely", { skip: process.platform !== "win32" }, async (t) => {
  assert.equal(normalizeHtmlRelativePageTarget("moon.html?v=1#top"), "moon.html");
  assert.equal(normalizeHtmlRelativePageTarget("../other/index.htm"), "../other/index.htm");
  assert.equal(normalizeHtmlRelativePageTarget("notes.md"), "");
  assert.equal(normalizeHtmlRelativePageTarget("https://example.com/moon.html"), "");

  const sessId = "codex:backlund-main";
  assert.deepEqual(
    documentMediaRoots({ richMediaRoots: { [sessId]: [] } }, sessId, "D:\\workspace\\Backlund", ["D:\\workspace\\Backlund"]),
    []
  );
  const mergedRoots = documentMediaRoots(
    { richMediaRoots: { [sessId]: ["D:\\workspace\\Backlund\\.evidence"] } },
    sessId,
    "D:\\workspace\\Backlund",
    ["D:\\workspace\\Backlund"]
  );
  assert.ok(mergedRoots.some((r) => r.toLowerCase() === "d:\\workspace\\backlund\\.evidence"));
  assert.ok(mergedRoots.some((r) => r.toLowerCase() === "d:\\workspace\\backlund"));

  const baseTmp = join(process.cwd(), ".tmp");
  await mkdir(baseTmp, { recursive: true });
  const root = await mkdtemp(join(baseTmp, "html-sibling-page-"));
  let gateway;
  t.after(async () => {
    await gateway?.close();
    await rm(root, { recursive: true, force: true });
  });

  const projectsDir = join(root, "projects");
  const projectDir = join(projectsDir, "world");
  const siblingProjectDir = join(projectsDir, "other-world");
  const albumDir = join(projectDir, "Releases", "Album");
  const framesDir = join(albumDir, "frames");
  const convId = "htmlsib0001";
  const sessionKey = `antigravity:${convId}`;
  const brain = join(root, "brain");
  const logs = join(brain, convId, ".system_generated", "logs");
  await Promise.all([
    mkdir(framesDir, { recursive: true }),
    mkdir(siblingProjectDir, { recursive: true }),
    mkdir(logs, { recursive: true }),
  ]);

  const py = process.env.AGENT_POCKET_MEDIA_PYTHON || "python";
  await exec(py, ["-I", "-B", "-c", [
    "import sys; from PIL import Image",
    "Image.new('RGB', (320, 180), '#264653').save(sys.argv[1], 'PNG')",
    "Image.new('RGB', (320, 180), '#e76f51').save(sys.argv[2], 'PNG')",
  ].join("\n"), join(framesDir, "01.png"), join(framesDir, "moon-1.png")], { windowsHide: true });

  const indexHtml = join(albumDir, "index.html");
  const moonHtml = join(albumDir, "moon.html");
  await writeFile(indexHtml, '<!doctype html><html><body><a href="moon.html">月径</a><img src="frames/01.png"></body></html>', "utf8");
  await writeFile(moonHtml, '<!doctype html><html><body><h1>Moon</h1><img src="frames/moon-1.png"></body></html>', "utf8");
  await writeFile(join(projectDir, "README.md"), "# Secret MD\n", "utf8");
  await writeFile(join(siblingProjectDir, "escape.html"), "<html><body>Escape</body></html>", "utf8");

  await writeFile(join(logs, "transcript.jsonl"), JSON.stringify({
    step_index: 501,
    type: "PLANNER_RESPONSE",
    source: "MODEL",
    status: "DONE",
    content: `打开相册 [index.html](file:///${indexHtml.replaceAll("\\", "/")})`,
    created_at: "2026-12-26T14:00:00.000Z",
  }) + "\n", "utf8");

  const appKey = "html-sibling-e2e-key";
  gateway = await createGateway({
    stateDir: join(root, "state"),
    appKey,
    extraDocumentRoots: [projectDir],
    richMediaRoots: { [sessionKey]: [join(projectDir, ".evidence")] },
    antigravityBrain: brain,
    antigravityUsageSnapshot: null,
    codexHome: join(root, "empty-codex"),
    lumiDatabase: join(root, "unused.sqlite"),
  });
  const port = await listen(gateway.server);
  const req = (path) => fetch(`http://127.0.0.1:${port}${path}`, { headers: { "X-Pocket-App-Key": appKey } });
  const encodedKey = encodeURIComponent(sessionKey);

  const hist = await (await req(`/api/agents/sessions/${encodedKey}/messages?limit=5`)).json();
  const msg = hist.messages.find((m) => m.role === "assistant");
  const ref = msg.documentRefs[0];
  const docQuery = `messageId=${encodeURIComponent(msg.id)}&refIndex=${ref.refIndex}&rev=${ref.rev}`;

  // 1. Root Releases/Album/index.html loads frames/01.png even with non-empty richMediaRoots override
  const rootRes = await req(`/api/agents/sessions/${encodedKey}/messages?view=document&${docQuery}`);
  assert.equal(rootRes.status, 200);
  const rootDoc = await rootRes.json();
  assert.equal(rootDoc.embeddedMedia?.length, 1);
  assert.equal(rootDoc.embeddedMedia[0].target, "frames/01.png");

  // 2. Sibling subPath=moon.html serves moon.html + its embeddedMedia & dynamic document-media
  const subRes = await req(`/api/agents/sessions/${encodedKey}/messages?view=document&${docQuery}&subPath=moon.html`);
  assert.equal(subRes.status, 200);
  const subDoc = await subRes.json();
  assert.equal(subDoc.title, "moon.html");
  assert.ok(subDoc.content.includes("<h1>Moon</h1>"));
  assert.equal(subDoc.embeddedMedia?.length, 1);
  assert.equal(subDoc.embeddedMedia[0].target, "frames/moon-1.png");

  const dynSubMedia = await req(
    `/api/agents/sessions/${encodedKey}/messages?view=document-media&${docQuery}&subPath=moon.html&target=${encodeURIComponent("frames/moon-1.png")}`
  );
  assert.equal(dynSubMedia.status, 200);

  // 3. Traversal outside authorized root & non-HTML subPath stay blocked
  const escapeRes = await req(`/api/agents/sessions/${encodedKey}/messages?view=document&${docQuery}&subPath=${encodeURIComponent("../../../other-world/escape.html")}`);
  assert.equal(escapeRes.status, 403);
  const mdSubRes = await req(`/api/agents/sessions/${encodedKey}/messages?view=document&${docQuery}&subPath=${encodeURIComponent("../../README.md")}`);
  assert.equal(mdSubRes.status, 400);
});
