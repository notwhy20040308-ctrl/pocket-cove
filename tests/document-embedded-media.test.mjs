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
} from "../gateway/shared/markdown-embedded-media.mjs";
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
