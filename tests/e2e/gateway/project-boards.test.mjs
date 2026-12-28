import assert from "node:assert/strict";
import { execFile } from "node:child_process";
import { createServer } from "node:http";
import { mkdir, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { test } from "node:test";
import { promisify } from "node:util";
import { createGateway } from "../../../gateway/create-gateway.mjs";
import { documentPreview } from "../../../gateway/application/document-preview.mjs";
import { richMedia } from "../../../gateway/application/rich-media.mjs";
import { boardRoutes } from "../../../gateway/bff/board-routes.mjs";
import { json } from "../../../gateway/http/json-response.mjs";
import { HttpError } from "../../../gateway/shared/common.mjs";
import {
  downloadProfile,
  matchBoardRoute,
  mobileWireRoutes,
  permitted,
  requestLimit,
} from "../../../gateway/contracts/mobile-routes.mjs";
import {
  externalizeHtmlInlineImages,
  extractHtmlImageRefs,
} from "../../../gateway/shared/markdown-embedded-media.mjs";
import { listen } from "../../helpers/listen.mjs";

const exec = promisify(execFile);

function sampleMp3Bytes(extraZeroBytes = 0) {
  const id3 = Buffer.from([0x49, 0x44, 0x33, 0x03, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00]);
  const frame = Buffer.alloc(417 + extraZeroBytes, 0);
  frame[0] = 0xff;
  frame[1] = 0xfb;
  frame[2] = 0x90;
  frame[3] = 0x00;
  return Buffer.concat([id3, frame]);
}

function sampleMp4Bytes(totalBytes = 1200) {
  const buf = Buffer.alloc(Math.max(32, totalBytes), 0x2a);
  buf.writeUInt32BE(24, 0);
  buf.write("ftypisom", 4, "ascii");
  buf.writeUInt32BE(0x200, 12);
  buf.write("isomiso2", 16, "ascii");
  return buf;
}

async function makePng(filePath, color) {
  const py = process.env.AGENT_POCKET_MEDIA_PYTHON || "python";
  await exec(py, [
    "-I", "-B", "-c",
    "import sys; from PIL import Image; Image.new('RGB', (160, 90), sys.argv[2]).save(sys.argv[1], 'PNG')",
    filePath, color,
  ], { windowsHide: true });
}

test("board route policy permits GET/POST/PATCH/DELETE with 4KiB limit and maps binary media without touching transport-contract", () => {
  const bid = "brd_0123456789abcdef";
  const mid = "AbCdEfGhIjKlMnOpQrStUv";
  assert.equal(permitted("GET", "/api/workbench/boards"), true);
  assert.equal(permitted("POST", "/api/workbench/boards"), true);
  assert.equal(permitted("PATCH", `/api/workbench/boards/${bid}`), true);
  assert.equal(permitted("DELETE", `/api/workbench/boards/${bid}`), true);
  assert.equal(permitted("DELETE", `/api/workbench/boards/${bid}?expectedGatewayId=gw-1`), true);
  assert.equal(permitted("DELETE", "/api/workbench/issues/ISS-1"), false);
  assert.equal(permitted("GET", `/api/workbench/boards/${bid}/document`), true);
  assert.equal(permitted("GET", `/api/workbench/boards/${bid}/document?subPath=detail.html`), true);
  assert.equal(permitted("GET", `/api/workbench/boards/${bid}/media?target=shot.png`), true);
  assert.equal(permitted("GET", `/api/workbench/boards/${bid}/media/${mid}/thumb`), true);
  assert.equal(permitted("GET", `/api/workbench/boards/${bid}/media/${mid}/audio`), true);

  assert.equal(requestLimit("POST", "/api/workbench/boards"), 4096);
  assert.equal(requestLimit("PATCH", `/api/workbench/boards/${bid}`), 4096);
  assert.equal(downloadProfile(`/api/workbench/boards/${bid}/media/${mid}/thumb`), "thumb");
  assert.equal(downloadProfile(`/api/workbench/boards/${bid}/media/${mid}/full`), "inline");
  assert.equal(downloadProfile(`/api/workbench/boards/${bid}/media/${mid}/clip`), "artifact");
  assert.equal(downloadProfile(`/api/workbench/boards/${bid}/media/${mid}/audio`), "attachment");

  const audioWire = mobileWireRoutes.find(
    (r) => (!r.method || r.method === "GET") && new RegExp(r.pattern).test(`/api/workbench/boards/${bid}/media/${mid}/audio`)
  );
  assert.equal(audioWire?.kind, "download/attachment");
  assert.equal(matchBoardRoute("DELETE", `/api/workbench/boards/${bid}?bad=1`), undefined);
});

test("project boards work end-to-end across direct and /m/v1, survive hidden/archived source sessions, enforce root boundaries, re-sign media, and revoke grants on delete", { skip: process.platform !== "win32" }, async (t) => {
  const baseTmp = join(process.cwd(), ".tmp");
  await mkdir(baseTmp, { recursive: true });
  const root = await mkdtemp(join(baseTmp, "project-boards-"));
  let gateway;
  t.after(async () => {
    await gateway?.close();
    await rm(root, { recursive: true, force: true });
  });

  const workspacesRoot = join(root, "workspaces");
  const projectDir = join(workspacesRoot, "Alpha");
  const otherDir = join(workspacesRoot, "OtherSecret");
  const boardDir = join(projectDir, "Releases", "Board");
  const brain = join(root, "brain");
  const convId = "boardconv0001";
  const sessionKey = `antigravity:${convId}`;
  const logs = join(brain, convId, ".system_generated", "logs");
  await mkdir(boardDir, { recursive: true });
  await mkdir(otherDir, { recursive: true });
  await mkdir(logs, { recursive: true });

  const shotPath = join(boardDir, "hero.png");
  const mp3Path = join(boardDir, "cue.mp3");
  const secretHtml = join(otherDir, "secret.html");
  const secretPng = join(otherDir, "secret.png");
  const brainHtml = join(brain, convId, "private.html");
  const boardHtml = join(boardDir, "index.html");
  const subHtml = join(boardDir, "detail.html");

  await makePng(shotPath, "#2b59c3");
  await makePng(secretPng, "#111111");
  await writeFile(mp3Path, sampleMp3Bytes());
  await writeFile(secretHtml, "<!doctype html><html><body>secret</body></html>", "utf8");
  await writeFile(brainHtml, "<!doctype html><html><title>Private</title><body>brain</body></html>", "utf8");
  await writeFile(subHtml, "<!doctype html><html><title>Detail</title><body><img src=\"./hero.png\"></body></html>", "utf8");

  // Generate a real inline PNG (> 1024 base64 chars) so externalizeHtmlInlineImages extracts it into __pocket_inline/...
  const inlineTmpPath = join(root, "inline-source.png");
  const py = process.env.AGENT_POCKET_MEDIA_PYTHON || "python";
  await exec(py, [
    "-I", "-B", "-c",
    "import os, sys; from PIL import Image; Image.frombytes('RGB', (96, 64), os.urandom(96*64*3)).save(sys.argv[1], 'PNG')",
    inlineTmpPath,
  ], { windowsHide: true });
  const inlinePngB64 = (await readFile(inlineTmpPath)).toString("base64");
  const inlineMp4Bytes = sampleMp4Bytes(1200);
  const inlineMp4B64 = inlineMp4Bytes.toString("base64");
  const inlineMp3Bytes = sampleMp3Bytes(700);
  const inlineMp3B64 = inlineMp3Bytes.toString("base64");
  assert.ok(inlinePngB64.length >= 1024, "inline PNG base64 must cross externalize threshold");
  assert.ok(inlineMp4B64.length >= 1024, "inline MP4 base64 must cross externalize threshold");
  assert.ok(inlineMp3B64.length >= 1024, "inline MP3 base64 must cross externalize threshold");
  const makeBoardHtml = (label) => `<!doctype html><html><head><title>Alpha 成果看板</title></head><body>
    <h1>${label}</h1>
    <img src="./hero.png" alt="Hero">
    <img src="data:image/png;base64,${inlinePngB64}" alt="Inline">
    <video controls src="data:video/mp4;base64,${inlineMp4B64}"></video>
    <audio controls src="./cue.mp3"></audio>
    <audio controls src="data:audio/mpeg;base64,${inlineMp3B64}"></audio>
    <a href="./detail.html">Detail</a>
    <script>const untouchedVideo = "data:video/mp4;base64,${inlineMp4B64}"; const fakeScriptPath = "never-probed.png";</script>
  </body></html>`;
  await writeFile(boardHtml, makeBoardHtml("V1"), "utf8");

  const msgText = [
    `看板 [Alpha 看板](file:///${boardHtml.replaceAll("\\", "/")})`,
    `私有 [Private](file:///${brainHtml.replaceAll("\\", "/")})`,
  ].join("\n");
  await writeFile(
    join(logs, "transcript.jsonl"),
    JSON.stringify({
      step_index: 1,
      type: "PLANNER_RESPONSE",
      source: "MODEL",
      status: "DONE",
      content: msgText,
      created_at: "2026-12-27T11:00:00.000Z",
    }) + "\n",
    "utf8"
  );

  const key = "boards-e2e-key";
  gateway = await createGateway({
    stateDir: join(root, "state"),
    recapDirectory: join(root, "recap"),
    appReleaseDirectory: join(root, "releases"),
    appKey: key,
    codexHome: join(root, "codex"),
    antigravityBrain: brain,
    antigravityUsageSnapshot: null,
    defaultWorkspaces: [projectDir],
    extraDocumentRoots: [projectDir],
    // Explicitly no APM configured (local-workspace mode)
  });
  const port = await listen(gateway.server);
  const base = `http://127.0.0.1:${port}`;
  const hdrs = { "x-pocket-app-key": key };

  const health = await (await fetch(`${base}/api/health`, { headers: hdrs })).json();
  const gwId = health.gatewayId;
  assert.ok(gwId);

  // 1. Read session message to get authorized doc ref
  const msgs = await (await fetch(`${base}/api/agents/sessions/${encodeURIComponent(sessionKey)}/messages`, { headers: hdrs })).json();
  const msg = msgs.messages.at(-1);
  assert.equal(msg.documentRefs.length, 2);

  // 2. Reject binding session-private brain HTML (P0)
  const badPrivate = await fetch(`${base}/api/workbench/boards`, {
    method: "POST",
    headers: { ...hdrs, "content-type": "application/json" },
    body: JSON.stringify({ sessionId: sessionKey, messageId: msg.id, refIndex: 1, expectedGatewayId: gwId }),
  });
  assert.equal(badPrivate.status, 403);

  // 3. Reject wrong expectedGatewayId in JSON body (works over /m/v1)
  const wrongGw = await fetch(`${base}/m/v1/json/workbench/boards`, {
    method: "POST",
    headers: { ...hdrs, "content-type": "application/json" },
    body: JSON.stringify({ sessionId: sessionKey, messageId: msg.id, refIndex: 0, expectedGatewayId: "wrong-gw" }),
  });
  assert.equal(wrongGw.status, 409);

  // 4. Bind project board via /m/v1/json/workbench/boards (works without APM!)
  const bindRes = await fetch(`${base}/m/v1/json/workbench/boards`, {
    method: "POST",
    headers: { ...hdrs, "content-type": "application/json" },
    body: JSON.stringify({ sessionId: sessionKey, messageId: msg.id, refIndex: 0, expectedGatewayId: gwId }),
  });
  assert.equal(bindRes.status, 201);
  const { board } = await bindRes.json();
  assert.match(board.boardId, /^brd_[a-f0-9]{16}$/);
  assert.equal(board.title, "Alpha 成果看板");
  assert.equal(board.available, true);
  assert.ok(board.coverMedia?.mediaId);
  assert.ok(board.contentRevision);
  assert.equal(board.filePath, undefined, "must never leak absolute host filePath");

  // 5. List boards returns ETag and 304 on repeat
  const list1 = await fetch(`${base}/m/v1/json/workbench/boards`, { headers: hdrs });
  assert.equal(list1.status, 200);
  const listEtag = list1.headers.get("etag");
  assert.ok(listEtag);
  const list304 = await fetch(`${base}/m/v1/json/workbench/boards`, {
    headers: { ...hdrs, "if-none-match": listEtag },
  });
  assert.equal(list304.status, 304);

  // 6. Read board document + 304 + subPath + block ../ traversal out of project root
  const doc1Res = await fetch(`${base}/m/v1/json/workbench/boards/${board.boardId}/document`, { headers: hdrs });
  assert.equal(doc1Res.status, 200);
  const doc1Etag = doc1Res.headers.get("etag");
  const doc1 = await doc1Res.json();
  assert.equal(doc1.docKind, "html");
  assert.ok(doc1.content.includes("<h1>V1</h1>"));
  const heroRef = doc1.embeddedMedia.find((m) => m.target === "hero.png");
  const audioRef = doc1.embeddedMedia.find((m) => m.target === "cue.mp3");
  const inlineRef = doc1.embeddedMedia.find((m) => m.target.startsWith("__pocket_inline/") && m.kind === "image");
  const inlineMp4Ref = doc1.embeddedMedia.find((m) => m.target.startsWith("__pocket_inline/") && m.kind === "video");
  const inlineMp3Ref = doc1.embeddedMedia.find((m) => m.target.startsWith("__pocket_inline/") && m.kind === "audio");
  assert.ok(heroRef && audioRef && inlineRef && inlineMp4Ref && inlineMp3Ref, "expected image + inline image/mp4/mp3 media");
  assert.ok(doc1.content.includes(`src="${inlineMp4Ref.target}"`), "video tag src must be rewritten to virtual target");
  assert.ok(doc1.content.includes(`src="${inlineMp3Ref.target}"`), "audio tag src must be rewritten to virtual target");
  assert.ok(doc1.content.includes(`const untouchedVideo = "data:video/mp4;base64,`), "script literal must NOT be rewritten");

  // 6b. Ordinary session view=document-media re-signs __pocket_inline/* strictly from manifest and refuses missing virtual target
  const sessionResignOk = await fetch(
    `${base}/api/agents/sessions/${encodeURIComponent(sessionKey)}/messages?view=document-media&messageId=${encodeURIComponent(msg.id)}&refIndex=0&target=${encodeURIComponent(inlineMp4Ref.target)}`,
    { headers: hdrs }
  );
  assert.equal(sessionResignOk.status, 200);
  const sessionResigned = (await sessionResignOk.json()).media;
  assert.equal(sessionResigned.kind, "video");
  assert.ok(sessionResigned.mediaId);
  const sessionResignMiss = await fetch(
    `${base}/api/agents/sessions/${encodeURIComponent(sessionKey)}/messages?view=document-media&messageId=${encodeURIComponent(msg.id)}&refIndex=0&target=${encodeURIComponent("__pocket_inline/does-not-exist.mp4")}`,
    { headers: hdrs }
  );
  assert.equal(sessionResignMiss.status, 404);

  const doc304 = await fetch(`${base}/m/v1/json/workbench/boards/${board.boardId}/document`, {
    headers: { ...hdrs, "if-none-match": doc1Etag },
  });
  assert.equal(doc304.status, 304);

  const subRes = await fetch(`${base}/api/workbench/boards/${board.boardId}/document?subPath=detail.html`, { headers: hdrs });
  assert.equal(subRes.status, 200);
  assert.ok((await subRes.json()).content.includes("Detail"));

  const escapeSub = await fetch(`${base}/api/workbench/boards/${board.boardId}/document?subPath=../../../OtherSecret/secret.html`, { headers: hdrs });
  assert.equal(escapeSub.status, 403);

  // 7. Download image (thumb/full) & audio via /m/v1/download/...
  const thumbRes = await fetch(`${base}/m/v1/download/thumb/workbench/boards/${board.boardId}/media/${heroRef.mediaId}/thumb`, { headers: hdrs });
  assert.equal(thumbRes.status, 200);
  assert.equal(thumbRes.headers.get("content-type"), "image/webp");
  assert.ok((await thumbRes.arrayBuffer()).byteLength > 20);

  const audioRes = await fetch(`${base}/m/v1/download/attachment/workbench/boards/${board.boardId}/media/${audioRef.mediaId}/audio`, { headers: hdrs });
  assert.equal(audioRes.status, 200);
  assert.equal(audioRes.headers.get("content-type"), "audio/mpeg");
  assert.deepEqual(Buffer.from(await audioRes.arrayBuffer()), sampleMp3Bytes());

  // 7b. Download inline MP4 (200 / 206 Range / 304 / 416) & inline MP3 (200 / 206 Range) via /m/v1/download
  const clipUrl = `${base}/m/v1/download/artifact/workbench/boards/${board.boardId}/media/${inlineMp4Ref.mediaId}/clip`;
  const clipFullRes = await fetch(clipUrl, { headers: hdrs });
  assert.equal(clipFullRes.status, 200);
  assert.equal(clipFullRes.headers.get("content-type"), "video/mp4");
  const clipEtag = clipFullRes.headers.get("etag");
  assert.match(clipEtag ?? "", /^"[a-f0-9]{64}"$/);
  assert.deepEqual(Buffer.from(await clipFullRes.arrayBuffer()), inlineMp4Bytes);

  const clipRangeRes = await fetch(clipUrl, { headers: { ...hdrs, range: "bytes=0-31" } });
  assert.equal(clipRangeRes.status, 206);
  assert.equal(clipRangeRes.headers.get("content-range"), `bytes 0-31/${inlineMp4Bytes.length}`);
  assert.deepEqual(Buffer.from(await clipRangeRes.arrayBuffer()), inlineMp4Bytes.subarray(0, 32));

  const clip304 = await fetch(clipUrl, { headers: { ...hdrs, "if-none-match": clipEtag } });
  assert.equal(clip304.status, 304);

  const clip416 = await fetch(clipUrl, { headers: { ...hdrs, range: "bytes=99999-100000" } });
  assert.equal(clip416.status, 416);

  const inlineAudioUrl = `${base}/m/v1/download/attachment/workbench/boards/${board.boardId}/media/${inlineMp3Ref.mediaId}/audio`;
  const inlineAudioRange = await fetch(inlineAudioUrl, { headers: { ...hdrs, range: "bytes=0-15" } });
  assert.equal(inlineAudioRange.status, 206);
  assert.equal(inlineAudioRange.headers.get("content-type"), "audio/mpeg");
  assert.deepEqual(Buffer.from(await inlineAudioRange.arrayBuffer()), inlineMp3Bytes.subarray(0, 16));

  // 8. Archive/hide source session -> board document & media STILL work independently (P0)
  await rm(join(brain, convId), { recursive: true, force: true });
  const afterSourceGone = await fetch(`${base}/api/workbench/boards/${board.boardId}/document`, { headers: hdrs });
  assert.equal(afterSourceGone.status, 200);
  const mediaAfterGone = await fetch(`${base}/api/workbench/boards/${board.boardId}/media/${heroRef.mediaId}/thumb`, { headers: hdrs });
  assert.equal(mediaAfterGone.status, 200);

  // 9. Same-name overwrite of hero.png invalidates 304 and changes contentRevision (P1)
  await new Promise((r) => setTimeout(r, 30));
  await makePng(shotPath, "#d9381e");
  const afterImgChange = await fetch(`${base}/api/workbench/boards/${board.boardId}/document`, {
    headers: { ...hdrs, "if-none-match": doc1Etag },
  });
  assert.equal(afterImgChange.status, 200, "same-name image overwrite must break 304");
  const doc2 = await afterImgChange.json();
  assert.notEqual(doc2.contentRevision, doc1.contentRevision);

  // 10. Silent re-sign via GET /boards/:id/media works for BOTH relative and __pocket_inline targets (P1),
  //     and blocks ../ escape outside authorized root (P0)
  const resignRel = await fetch(`${base}/api/workbench/boards/${board.boardId}/media?target=hero.png`, { headers: hdrs });
  assert.equal(resignRel.status, 200);
  const resignedHero = (await resignRel.json()).media;
  assert.ok(resignedHero.mediaId);
  const resignInline = await fetch(`${base}/api/workbench/boards/${board.boardId}/media?target=${encodeURIComponent(inlineRef.target)}`, { headers: hdrs });
  assert.equal(resignInline.status, 200);
  assert.ok((await resignInline.json()).media.mediaId);
  const resignInlineMp4 = await fetch(`${base}/api/workbench/boards/${board.boardId}/media?target=${encodeURIComponent(inlineMp4Ref.target)}`, { headers: hdrs });
  assert.equal(resignInlineMp4.status, 200);
  const resignedMp4 = (await resignInlineMp4.json()).media;
  assert.equal(resignedMp4.kind, "video");
  assert.ok(resignedMp4.mediaId);
  const escapeMedia = await fetch(`${base}/api/workbench/boards/${board.boardId}/media?target=${encodeURIComponent("../../../OtherSecret/secret.png")}`, { headers: hdrs });
  assert.equal(escapeMedia.status, 404, "out-of-root media target must fail closed");

  // 11. PATCH updates display metadata only, cannot mutate file_path/workspace/root (P0)
  const patchRes = await fetch(`${base}/m/v1/json/workbench/boards/${board.boardId}`, {
    method: "PATCH",
    headers: { ...hdrs, "content-type": "application/json" },
    body: JSON.stringify({
      title: "Alpha 自定义看板",
      feedbackSessionId: "codex:11111111-2222-4333-8444-555555555555",
      filePath: secretHtml,
      workspace: otherDir,
      expectedGatewayId: gwId,
    }),
  });
  assert.equal(patchRes.status, 200);
  const patched = (await patchRes.json()).board;
  assert.equal(patched.title, "Alpha 自定义看板");
  assert.equal(patched.feedbackSessionId, "codex:11111111-2222-4333-8444-555555555555");
  const stillAlpha = await (await fetch(`${base}/api/workbench/boards/${board.boardId}/document`, { headers: hdrs })).json();
  assert.ok(stillAlpha.content.includes("<h1>V1</h1>"), "PATCH must never change authorized file");

  // 12. DELETE unpins board and immediately revokes all existing media grants (P0)
  const delRes = await fetch(`${base}/m/v1/json/workbench/boards/${board.boardId}?expectedGatewayId=${encodeURIComponent(gwId)}`, {
    method: "DELETE",
    headers: hdrs,
  });
  assert.equal(delRes.status, 200);
  const goneDoc = await fetch(`${base}/api/workbench/boards/${board.boardId}/document`, { headers: hdrs });
  assert.equal(goneDoc.status, 404);
  const goneMedia = await fetch(`${base}/api/workbench/boards/${board.boardId}/media/${resignedHero.mediaId}/thumb`, { headers: hdrs });
  assert.equal(goneMedia.status, 404, "deleted board must immediately revoke old media grants");
  const goneInlineMp4 = await fetch(`${base}/api/workbench/boards/${board.boardId}/media/${resignedMp4.mediaId}/clip`, { headers: hdrs });
  assert.equal(goneInlineMp4.status, 404, "deleted board must immediately revoke inline video grants");
});

test("project boards respect global documentRoots: [] disable and revoke prior grants on rebind", { skip: process.platform !== "win32" }, async (t) => {
  const baseTmp = join(process.cwd(), ".tmp");
  await mkdir(baseTmp, { recursive: true });
  const root = await mkdtemp(join(baseTmp, "project-boards-sec-"));
  let gw1;
  let gw2;
  t.after(async () => {
    await gw1?.close();
    await gw2?.close();
    await rm(root, { recursive: true, force: true });
  });

  const projectDir = join(root, "workspaces", "Beta");
  const boardDir = join(projectDir, "Board");
  const brain = join(root, "brain");
  const convId = "boardconv0002";
  const sessionKey = `antigravity:${convId}`;
  const logs = join(brain, convId, ".system_generated", "logs");
  await mkdir(boardDir, { recursive: true });
  await mkdir(logs, { recursive: true });

  const shotPath = join(boardDir, "cover.png");
  const boardHtml = join(boardDir, "index.html");
  await makePng(shotPath, "#3b82f6");
  await writeFile(boardHtml, "<!doctype html><html><title>Beta 看板</title><body><img src=\"./cover.png\"></body></html>", "utf8");
  await writeFile(
    join(logs, "transcript.jsonl"),
    JSON.stringify({
      step_index: 1,
      type: "PLANNER_RESPONSE",
      source: "MODEL",
      status: "DONE",
      content: `[Beta](file:///${boardHtml.replaceAll("\\", "/")})`,
      created_at: "2026-12-27T11:05:00.000Z",
    }) + "\n",
    "utf8"
  );

  const key = "boards-sec-key";
  const stateDir = join(root, "state");
  gw1 = await createGateway({
    stateDir,
    recapDirectory: join(root, "recap"),
    appReleaseDirectory: join(root, "releases"),
    appKey: key,
    codexHome: join(root, "codex"),
    antigravityBrain: brain,
    antigravityUsageSnapshot: null,
    defaultWorkspaces: [projectDir],
    extraDocumentRoots: [projectDir],
  });
  const port1 = await listen(gw1.server);
  const base1 = `http://127.0.0.1:${port1}`;
  const hdrs = { "x-pocket-app-key": key };
  const gwId = (await (await fetch(`${base1}/api/health`, { headers: hdrs })).json()).gatewayId;
  const msg = (await (await fetch(`${base1}/api/agents/sessions/${encodeURIComponent(sessionKey)}/messages`, { headers: hdrs })).json()).messages.at(-1);

  const bind1 = await (await fetch(`${base1}/api/workbench/boards`, {
    method: "POST",
    headers: { ...hdrs, "content-type": "application/json" },
    body: JSON.stringify({ sessionId: sessionKey, messageId: msg.id, refIndex: 0, expectedGatewayId: gwId }),
  })).json();
  const oldMediaId = bind1.board.coverMedia.mediaId;
  const oldThumbOk = await fetch(`${base1}/api/workbench/boards/${bind1.board.boardId}/media/${oldMediaId}/thumb`, { headers: hdrs });
  assert.equal(oldThumbOk.status, 200);

  // Re-POST increments bindingGeneration and invalidates old grant immediately
  const bind2Res = await fetch(`${base1}/api/workbench/boards`, {
    method: "POST",
    headers: { ...hdrs, "content-type": "application/json" },
    body: JSON.stringify({ sessionId: sessionKey, messageId: msg.id, refIndex: 0, expectedGatewayId: gwId }),
  });
  assert.equal(bind2Res.status, 200);
  const oldThumbRevoked = await fetch(`${base1}/api/workbench/boards/${bind1.board.boardId}/media/${oldMediaId}/thumb`, { headers: hdrs });
  assert.equal(oldThumbRevoked.status, 404, "rebind must invalidate previous bindingGeneration grants");

  await gw1.close();
  gw1 = null;

  // Restart with documentRoots: [] -> existing board must fail closed with 403
  gw2 = await createGateway({
    stateDir,
    recapDirectory: join(root, "recap"),
    appReleaseDirectory: join(root, "releases"),
    appKey: key,
    codexHome: join(root, "codex"),
    antigravityBrain: brain,
    antigravityUsageSnapshot: null,
    defaultWorkspaces: [projectDir],
    documentRoots: [],
  });
  const port2 = await listen(gw2.server);
  const base2 = `http://127.0.0.1:${port2}`;
  const blockedDoc = await fetch(`${base2}/api/workbench/boards/${bind1.board.boardId}/document`, { headers: hdrs });
  assert.equal(blockedDoc.status, 403, "documentRoots: [] must block reading previously bound board");
});

test("ISS-535: inline & relative HTML media are bounded by byte/format/root limits rather than fixed 16-AV or 64-item count caps", () => {
  const mkMp4 = (index, totalBytes = 1200) => {
    const buf = sampleMp4Bytes(totalBytes);
    buf.writeUInt32BE(index, 24);
    return buf;
  };
  const mkMp3 = (index, extraZeroBytes = 700) => {
    const buf = sampleMp3Bytes(extraZeroBytes);
    buf.writeUInt32BE(index, 20);
    return buf;
  };

  // 1. 20 distinct inline AV items (17 MP4 + 3 MP3) must ALL externalize — no 16-item truncation!
  const avTags = [];
  for (let i = 1; i <= 17; i++) {
    avTags.push(`<video id="v${i}" controls src="data:video/mp4;base64,${mkMp4(i).toString("base64")}"></video>`);
  }
  for (let i = 18; i <= 20; i++) {
    avTags.push(`<audio id="a${i}" controls src="data:audio/mpeg;base64,${mkMp3(i).toString("base64")}"></audio>`);
  }
  const corruptMp4 = Buffer.alloc(1200, 0x11).toString("base64");
  const html20 = `<!doctype html><html><body>${avTags.join("\n")}<video src="data:video/mp4;base64,${corruptMp4}"></video><script>const s = "data:video/mp4;base64,${mkMp4(999).toString("base64")}";</script></body></html>`;
  const ext20 = externalizeHtmlInlineImages(html20);
  assert.equal(ext20.inlineImages.length, 20, "all 20 valid inline AV items (including #17 and #20) must externalize");
  assert.equal(ext20.inlineImages.filter((x) => x.kind === "video").length, 17);
  assert.equal(ext20.inlineImages.filter((x) => x.kind === "audio").length, 3);
  assert.ok(ext20.html.includes(`data:video/mp4;base64,${corruptMp4}`), "corrupt MP4 without ftyp magic must stay rejected");
  assert.ok(ext20.html.includes(`const s = "data:video/mp4;base64,`), "script literal must stay untouched");

  // 2. Total byte boundary (maxTotalBytes) and single-AV byte boundary (maxAvBytes) stay enforced!
  const byteCapped = externalizeHtmlInlineImages(html20, { maxTotalBytes: 6000 });
  assert.ok(byteCapped.inlineImages.length > 0 && byteCapped.inlineImages.length < 20, "maxTotalBytes must still bound total decoded bytes");
  assert.ok(byteCapped.inlineImages.reduce((s, x) => s + x.bytes.length, 0) <= 6000);
  const singleCapped = externalizeHtmlInlineImages(html20, { maxAvBytes: 1150 });
  assert.equal(singleCapped.inlineImages.filter((x) => x.kind === "video").length, 0, "1200B videos must fail maxAvBytes=1150");
  assert.equal(singleCapped.inlineImages.filter((x) => x.kind === "audio").length, 3, "1127B audios still pass maxAvBytes=1150");

  // 3. Relative HTML media extraction does not truncate at 64 items
  const relHtml = "<!doctype html><html><body>" +
    Array.from({ length: 70 }, (_, idx) => `<video src="./clips/shot_${idx + 1}.mp4"></video>`).join("\n") +
    "</body></html>";
  const relRefs = extractHtmlImageRefs(relHtml, "D:\\mock\\board\\index.html", { allowParent: true, includeScriptLiterals: false });
  assert.equal(relRefs.length, 70, "relative HTML media extraction must not truncate at 64");
  assert.equal(relRefs[16].target, "clips/shot_17.mp4");
  assert.equal(relRefs[69].target, "clips/shot_70.mp4");
});

test("ISS-535 E2E: cold board & session HTML with 40 inline images + 20 inline AV streams #1, #16, #17, and #20 with Range seek, re-sign, and revocation", { skip: process.platform !== "win32" }, async (t) => {
  const baseTmp = join(process.cwd(), ".tmp");
  await mkdir(baseTmp, { recursive: true });
  const root = await mkdtemp(join(baseTmp, "iss535-board-"));
  let gateway;
  t.after(async () => {
    await gateway?.close();
    await rm(root, { recursive: true, force: true });
  });

  const projectDir = join(root, "workspaces", "Gamma");
  const boardDir = join(projectDir, "Board");
  const brain = join(root, "brain");
  const convId = "iss535conv01";
  const sessionKey = `antigravity:${convId}`;
  const logs = join(brain, convId, ".system_generated", "logs");
  await mkdir(boardDir, { recursive: true });
  await mkdir(logs, { recursive: true });

  // Generate 40 distinct real PNGs (>1024 b64 chars each) to exercise cold-start batch inspection without 429 drops
  const py = process.env.AGENT_POCKET_MEDIA_PYTHON || "python";
  const { stdout: imgsOut } = await exec(py, [
    "-I", "-B", "-c",
    [
      "import base64, io, json, os; from PIL import Image",
      "out = []",
      "for i in range(40):",
      "  raw = bytes([i * 6 % 256]) + os.urandom(48 * 32 * 3 - 1)",
      "  im = Image.frombytes('RGB', (48, 32), raw)",
      "  buf = io.BytesIO(); im.save(buf, 'PNG')",
      "  out.append(base64.b64encode(buf.getvalue()).decode('ascii'))",
      "print(json.dumps(out))",
    ].join("\n"),
  ], { windowsHide: true });
  const imgB64List = JSON.parse(imgsOut.trim());
  assert.equal(imgB64List.length, 40);

  const avPayloads = [];
  for (let i = 1; i <= 17; i++) {
    const b = sampleMp4Bytes(2048);
    b.writeUInt32BE(i, 24);
    b.writeUInt32BE(0x55aa0000 + i, 512);
    avPayloads.push({ index: i, kind: "video", ext: "mp4", mime: "video/mp4", bytes: b });
  }
  for (let i = 18; i <= 20; i++) {
    const b = sampleMp3Bytes(1600);
    b.writeUInt32BE(i, 20);
    b.writeUInt32BE(0x77cc0000 + i, 512);
    avPayloads.push({ index: i, kind: "audio", ext: "mp3", mime: "audio/mpeg", bytes: b });
  }

  const boardHtml = join(boardDir, "index.html");
  const html = [
    "<!doctype html><html><head><title>Gamma 20-AV 看板</title></head><body>",
    ...imgB64List.map((b64, i) => `<img id="img-${i + 1}" src="data:image/png;base64,${b64}">`),
    ...avPayloads.map((av) =>
      av.kind === "video"
        ? `<video id="av-${av.index}" controls src="data:video/mp4;base64,${av.bytes.toString("base64")}"></video>`
        : `<audio id="av-${av.index}" controls src="data:audio/mpeg;base64,${av.bytes.toString("base64")}"></audio>`
    ),
    "</body></html>",
  ].join("\n");
  await writeFile(boardHtml, html, "utf8");
  await writeFile(
    join(logs, "transcript.jsonl"),
    JSON.stringify({
      step_index: 1,
      type: "PLANNER_RESPONSE",
      source: "MODEL",
      status: "DONE",
      content: `打开看板 [Gamma](file:///${boardHtml.replaceAll("\\", "/")})`,
      created_at: "2026-12-28T03:30:00.000Z",
    }) + "\n",
    "utf8"
  );

  const key = "iss535-e2e-key";
  gateway = await createGateway({
    stateDir: join(root, "state"),
    recapDirectory: join(root, "recap"),
    appReleaseDirectory: join(root, "releases"),
    appKey: key,
    codexHome: join(root, "codex"),
    antigravityBrain: brain,
    antigravityUsageSnapshot: null,
    defaultWorkspaces: [projectDir],
    extraDocumentRoots: [projectDir],
  });
  const port = await listen(gateway.server);
  const base = `http://127.0.0.1:${port}`;
  const hdrs = { "x-pocket-app-key": key };
  const gwId = (await (await fetch(`${base}/api/health`, { headers: hdrs })).json()).gatewayId;
  const msg = (await (await fetch(`${base}/api/agents/sessions/${encodeURIComponent(sessionKey)}/messages`, { headers: hdrs })).json()).messages.at(-1);

  // Bind board (cold projection of all 40 images + 20 AV!)
  const bindRes = await fetch(`${base}/m/v1/json/workbench/boards`, {
    method: "POST",
    headers: { ...hdrs, "content-type": "application/json" },
    body: JSON.stringify({ sessionId: sessionKey, messageId: msg.id, refIndex: 0, expectedGatewayId: gwId }),
  });
  assert.equal(bindRes.status, 201);
  const { board } = await bindRes.json();

  const docRes = await fetch(`${base}/m/v1/json/workbench/boards/${board.boardId}/document`, { headers: hdrs });
  assert.equal(docRes.status, 200);
  const doc = await docRes.json();
  assert.equal(doc.truncated, false);
  assert.equal(doc.content.toLowerCase().includes("data:video/"), false);
  assert.equal(doc.content.toLowerCase().includes("data:audio/"), false);
  assert.equal(doc.content.toLowerCase().includes("data:image/"), false);
  assert.equal(doc.embeddedMedia.length, 60, "all 40 cold images + 20 AV must project without 429 drops or 16-item cap");
  assert.equal(doc.embeddedMedia.filter((m) => m.kind === "image").length, 40);
  assert.equal(doc.embeddedMedia.filter((m) => m.kind === "video").length, 17);
  assert.equal(doc.embeddedMedia.filter((m) => m.kind === "audio").length, 3);

  // Verify real playable 200 + mid-file Range 206 seek + 304 + 416 + re-sign for #1, #16, #17, and #20 (last)
  const mediaByTarget = new Map(doc.embeddedMedia.map((m) => [m.target, m]));
  for (const idx of [1, 16, 17, 20]) {
    const av = avPayloads[idx - 1];
    const tagMatch = new RegExp(`id="av-${idx}"[^>]*src="(__pocket_inline/[^"]+)"`).exec(doc.content);
    assert.ok(tagMatch, `expected externalized virtual src for item #${idx}`);
    const ref = mediaByTarget.get(tagMatch[1]);
    assert.ok(ref && ref.mediaId, `expected embeddedMedia grant for item #${idx}`);
    const profile = av.kind === "video" ? "artifact" : "attachment";
    const variant = av.kind === "video" ? "clip" : "audio";
    const url = `${base}/m/v1/download/${profile}/workbench/boards/${board.boardId}/media/${ref.mediaId}/${variant}`;

    // Full 200
    const full = await fetch(url, { headers: hdrs });
    assert.equal(full.status, 200, `200 failed for #${idx}`);
    assert.equal(full.headers.get("content-type"), av.mime);
    const etag = full.headers.get("etag");
    assert.deepEqual(Buffer.from(await full.arrayBuffer()), av.bytes);

    // Mid-file Range 206 seek (跳播)
    const seek = await fetch(url, { headers: { ...hdrs, range: "bytes=512-767" } });
    assert.equal(seek.status, 206, `206 seek failed for #${idx}`);
    assert.equal(seek.headers.get("content-range"), `bytes 512-767/${av.bytes.length}`);
    assert.deepEqual(Buffer.from(await seek.arrayBuffer()), av.bytes.subarray(512, 768));

    // 304 + 416
    const notMod = await fetch(url, { headers: { ...hdrs, "if-none-match": etag } });
    assert.equal(notMod.status, 304);
    const badRange = await fetch(url, { headers: { ...hdrs, range: "bytes=99999-100000" } });
    assert.equal(badRange.status, 416);

    // Re-sign via /boards/:id/media?target=
    const resign = await fetch(`${base}/api/workbench/boards/${board.boardId}/media?target=${encodeURIComponent(tagMatch[1])}`, { headers: hdrs });
    assert.equal(resign.status, 200);
    assert.equal((await resign.json()).media.kind, av.kind);
  }

  // Also verify ordinary session preview (`view=document` + `view=document-media`) serves #17 and #20 cleanly
  const sessDocRes = await fetch(
    `${base}/api/agents/sessions/${encodeURIComponent(sessionKey)}/messages?view=document&messageId=${encodeURIComponent(msg.id)}&refIndex=0`,
    { headers: hdrs }
  );
  assert.equal(sessDocRes.status, 200);
  const sessDoc = await sessDocRes.json();
  assert.equal(sessDoc.embeddedMedia.length, 60, "ordinary session HTML preview must also project all 60 items");
  const tag17 = /id="av-17"[^>]*src="(__pocket_inline\/[^"]+)"/.exec(sessDoc.content);
  assert.ok(tag17);
  const sessResign17 = await fetch(
    `${base}/api/agents/sessions/${encodeURIComponent(sessionKey)}/messages?view=document-media&messageId=${encodeURIComponent(msg.id)}&refIndex=0&target=${encodeURIComponent(tag17[1])}`,
    { headers: hdrs }
  );
  assert.equal(sessResign17.status, 200);
  const sessRef17 = (await sessResign17.json()).media;
  const sessSeek17 = await fetch(
    `${base}/api/agents/sessions/${encodeURIComponent(sessionKey)}/media/${sessRef17.mediaId}/clip`,
    { headers: { ...hdrs, range: "bytes=512-767" } }
  );
  assert.equal(sessSeek17.status, 206);
  assert.deepEqual(Buffer.from(await sessSeek17.arrayBuffer()), avPayloads[16].bytes.subarray(512, 768));

  // DELETE board revokes #17 and #20 grants immediately
  const ref17 = mediaByTarget.get(/id="av-17"[^>]*src="(__pocket_inline\/[^"]+)"/.exec(doc.content)[1]);
  const ref20 = mediaByTarget.get(/id="av-20"[^>]*src="(__pocket_inline\/[^"]+)"/.exec(doc.content)[1]);
  const del = await fetch(`${base}/m/v1/json/workbench/boards/${board.boardId}?expectedGatewayId=${encodeURIComponent(gwId)}`, {
    method: "DELETE",
    headers: hdrs,
  });
  assert.equal(del.status, 200);
  assert.equal((await fetch(`${base}/api/workbench/boards/${board.boardId}/media/${ref17.mediaId}/clip`, { headers: hdrs })).status, 404);
  assert.equal((await fetch(`${base}/api/workbench/boards/${board.boardId}/media/${ref20.mediaId}/audio`, { headers: hdrs })).status, 404);
});

test("ISS-535 P-8NX regressions: multi-MB base64 avoids regex RangeError, batch failure preserves prior batches & marks incomplete, and digest pool shares one Buffer across boards with isolated revocation", async () => {
  // 1. Single 5 MiB valid MP4 data URI must externalize linearly with zero regex RangeError
  const bigMp4 = sampleMp4Bytes(5 * 1024 * 1024);
  bigMp4.writeUInt32BE(0x13572468, 1024);
  const bigHtml = `<!doctype html><html><body><video controls src="data:video/mp4;base64,${bigMp4.toString("base64")}"></video></body></html>`;
  const bigExt = externalizeHtmlInlineImages(bigHtml);
  assert.equal(bigExt.inlineImages.length, 1);
  assert.equal(bigExt.inlineImages[0].bytes.length, bigMp4.length);
  assert.equal(bigExt.inlineImages[0].bytes.readUInt32BE(1024), 0x13572468);

  // 2. Partial batch failure: Batch 1 preserved; transient Batch 2 recovers individually; persistent failure preserves Batch 1 + marks incomplete:true; abort propagates
  const mkInlineImg = (n) => {
    const bytes = Buffer.alloc(64, n);
    bytes[0] = 0x89; bytes[1] = 0x50; bytes[2] = 0x4e; bytes[3] = 0x47;
    const digest = String(n).padStart(64, "0");
    return { target: `__pocket_inline/${digest.slice(0, 16)}.png`, kind: "image", label: `img-${n}.png`, ext: "png", digest, bytes };
  };
  const imgs9 = Array.from({ length: 9 }, (_, i) => mkInlineImg(i + 1));
  const imgs9Doc = Array.from({ length: 9 }, (_, i) => mkInlineImg(i + 21));
  const failIds = new Set([`result-${imgs9[8].digest}`, `result-${imgs9Doc[8].digest}`]);
  let persistentFail = false;
  const rmBatch = richMedia({
    gatewayId: "gw-batch",
    appKey: "k-batch",
    rootsFor: () => ["D:\\mock"],
    peer: () => { throw new Error("unused"); },
    storage: {
      async inspectInlineBatch(_session, _roots, entries) {
        const out = new Map();
        // Simulate Batch 1 (8 items) succeeded, Batch 2 (9th item) failed when persistentFail=true
        for (const e of entries) {
          if (persistentFail && failIds.has(e.identity)) {
            out.incomplete = true;
            continue;
          }
          out.set(e.identity, { identity: e.identity, width: 64, height: 64, variants: ["thumb", "full"], sizeBytes: e.bytes.length });
        }
        return out;
      },
      async inspect(req) {
        if (persistentFail && failIds.has(req.identity)) throw new Error("worker crashed");
        return { identity: req.identity, width: 64, height: 64, variants: ["thumb", "full"], sizeBytes: req.bytes.length };
      },
      async render() { return Buffer.from("webp"); },
    },
  });
  try {
    persistentFail = true;
    const partial = await rmBatch.projectBoardMedia(
      { boardId: "brd_1111111111111111", bindingGeneration: 1, subPath: "", allowedRoots: ["D:\\mock"] },
      { documentFile: "D:\\mock\\index.html", content: "<html></html>", inlineImages: imgs9 }
    );
    assert.equal(partial.items.length, 8, "Batch 1 (8/9) must be preserved when Batch 2 fails");
    assert.equal(partial.incomplete, true, "partial result must be marked incomplete so board-routes never caches it");

    const mockSession = { id: "codex:sess-partial", capabilities: ["read"] };
    const partialDoc = await rmBatch.projectDocumentMedia(
      "codex:sess-partial",
      { session: mockSession, workspace: "D:\\mock", messageId: "m1", documentFile: "D:\\mock\\index.html", content: "<html></html>", docKind: "html", inlineImages: imgs9Doc }
    );
    assert.equal(partialDoc.length, 8, "ordinary session document preview must also preserve Batch 1 (8/9)");
    assert.equal(partialDoc.incomplete, true, "ordinary session partial preview must mark incomplete so session-routes omits ETag");

    persistentFail = false;
    const recovered = await rmBatch.projectBoardMedia(
      { boardId: "brd_1111111111111111", bindingGeneration: 2, subPath: "", allowedRoots: ["D:\\mock"] },
      { documentFile: "D:\\mock\\index.html", content: "<html></html>", inlineImages: imgs9 }
    );
    assert.equal(recovered.items.length, 9, "subsequent projection must recover all 9/9");
    assert.equal(recovered.incomplete, false);

    const recoveredDoc = await rmBatch.projectDocumentMedia(
      "codex:sess-partial",
      { session: mockSession, workspace: "D:\\mock", messageId: "m2", documentFile: "D:\\mock\\index.html", content: "<html></html>", docKind: "html", inlineImages: imgs9Doc }
    );
    assert.equal(recoveredDoc.length, 9);
    assert.equal(Boolean(recoveredDoc.incomplete), false);

    // Abort must propagate cleanly
    const ac = new AbortController();
    ac.abort(new Error("caller aborted"));
    await assert.rejects(
      () => rmBatch.projectBoardMedia(
        { boardId: "brd_2222222222222222", bindingGeneration: 1, subPath: "", allowedRoots: ["D:\\mock"] },
        { documentFile: "D:\\mock\\index.html", content: "<html></html>", inlineImages: [mkInlineImg(99)] },
        ac.signal
      ),
      /caller aborted/
    );
  } finally {
    rmBatch.close();
  }

  // 3. Shared digest Buffer deduplication across 3 boards while keeping per-board authorization independent
  const activeBoards = new Set(["brd_aaaaaaaaaaaaaaaa", "brd_bbbbbbbbbbbbbbbb", "brd_cccccccccccccccc"]);
  const seenStreams = [];
  const rmDedup = richMedia({
    gatewayId: "gw-dedup",
    appKey: "k-dedup",
    rootsFor: () => ["D:\\mock"],
    confirmBoard: (grant) => activeBoards.has(grant.boardId),
    peer: () => { throw new Error("unused"); },
  });
  try {
    const templateMp4 = sampleMp4Bytes(4096);
    templateMp4.writeUInt32BE(0xdeadbeef, 32);
    const makeFreshEntry = () => {
      const copy = Buffer.from(templateMp4);
      return {
        target: "__pocket_inline/abcdef0123456789.mp4",
        kind: "video",
        label: "clip.mp4",
        ext: "mp4",
        digest: "a".repeat(64),
        bytes: copy,
      };
    };
    const grantsByBoard = new Map();
    for (const bid of activeBoards) {
      const proj = await rmDedup.projectBoardMedia(
        { boardId: bid, bindingGeneration: 1, subPath: "", allowedRoots: ["D:\\mock"] },
        { documentFile: "D:\\mock\\index.html", content: "<html></html>", inlineImages: [makeFreshEntry()] }
      );
      assert.equal(proj.items.length, 1);
      grantsByBoard.set(bid, proj.items[0].mediaId);
    }
    for (const [bid, mid] of grantsByBoard.entries()) {
      const res = await rmDedup.read({ key: `board:${bid}`, id: mid, variant: "clip" }, undefined, undefined, { range: "bytes=0-63" });
      const chunks = [];
      for await (const ch of res.stream) chunks.push(ch);
      seenStreams.push(chunks[0]);
      assert.deepEqual(Buffer.concat(chunks), templateMp4.subarray(0, 64));
    }
    // Every board's subarray slice must back onto the EXACT same underlying ArrayBuffer!
    assert.equal(seenStreams[0].buffer, seenStreams[1].buffer, "Board 1 & 2 must share one immutable Buffer per digest");
    assert.equal(seenStreams[1].buffer, seenStreams[2].buffer, "Board 2 & 3 must share one immutable Buffer per digest");

    // Revoking Board 1 blocks Board 1 while Board 2 & 3 remain authorized and playable
    activeBoards.delete("brd_aaaaaaaaaaaaaaaa");
    rmDedup.revokeBoard("brd_aaaaaaaaaaaaaaaa");
    await assert.rejects(
      () => rmDedup.read({ key: "board:brd_aaaaaaaaaaaaaaaa", id: grantsByBoard.get("brd_aaaaaaaaaaaaaaaa"), variant: "clip" }),
      (err) => err?.status === 404
    );
    const b2StillOk = await rmDedup.read({ key: "board:brd_bbbbbbbbbbbbbbbb", id: grantsByBoard.get("brd_bbbbbbbbbbbbbbbb"), variant: "clip" }, undefined, undefined, { range: "bytes=0-31" });
    const b2Chunks = [];
    for await (const ch of b2StillOk.stream) b2Chunks.push(ch);
    assert.deepEqual(Buffer.concat(b2Chunks), templateMp4.subarray(0, 32));
  } finally {
    rmDedup.close();
  }
});

test("ISS-535 P-8OP regressions: exact 8 MiB WebP padding boundary and incomplete board list/doc fail closed without ETag/304 or fake revision", async (t) => {
  // 1. P2: exact 8 MiB (8,388,608 B) and 8 MiB - 1 valid WebP must externalize; 8 MiB + 1 must be rejected
  const mkWebp = (len) => {
    const b = Buffer.alloc(len, 0x20);
    b.write("RIFF", 0, "ascii");
    b.writeUInt32LE(Math.max(0, len - 8), 4);
    b.write("WEBP", 8, "ascii");
    return b;
  };
  for (const exactLen of [8 * 1024 * 1024 - 1, 8 * 1024 * 1024]) {
    const html = `<!doctype html><html><body><img src="data:image/webp;base64,${mkWebp(exactLen).toString("base64")}"></body></html>`;
    const ext = externalizeHtmlInlineImages(html);
    assert.equal(ext.inlineImages.length, 1, `WebP of exact ${exactLen} bytes must be accepted`);
    assert.equal(ext.inlineImages[0].bytes.length, exactLen);
  }
  const overHtml = `<!doctype html><html><body><img src="data:image/webp;base64,${mkWebp(8 * 1024 * 1024 + 1).toString("base64")}"></body></html>`;
  assert.equal(externalizeHtmlInlineImages(overHtml).inlineImages.length, 0, "WebP of 8 MiB + 1 must be rejected");

  // 2. P1: board list + board document under unrecovered probe-inline/inspect failure must not emit ETag/304/fake revision or overwrite good client snapshots
  const root = await mkdtemp(join(process.env.AGENT_POCKET_EVIDENCE || join(process.cwd(), ".tmp"), "iss535-p8op-"));
  const projectDir = join(root, "proj");
  await mkdir(projectDir, { recursive: true });
  const png1 = join(projectDir, "a.png");
  const png2 = join(projectDir, "b.png");
  const py = process.env.AGENT_POCKET_MEDIA_PYTHON || "python";
  await exec(py, [
    "-I", "-B", "-c",
    "import os, sys; from PIL import Image\nfor p in sys.argv[1:]: Image.frombytes('RGB', (96, 64), os.urandom(96*64*3)).save(p, 'PNG')",
    png1, png2,
  ], { windowsHide: true });
  const img1B64 = (await readFile(png1)).toString("base64");
  const img2B64 = (await readFile(png2)).toString("base64");
  const avTags = Array.from({ length: 20 }, (_, i) => {
    const mp4 = sampleMp4Bytes(1200 + i * 16);
    mp4.writeUInt32BE(i + 1, 24);
    return `<video src="data:video/mp4;base64,${mp4.toString("base64")}"></video>`;
  }).join("");
  const boardHtml = join(projectDir, "index.html");
  await writeFile(
    boardHtml,
    `<!doctype html><html><head><title>P-8OP Board</title></head><body><img src="data:image/png;base64,${img1B64}"><img src="data:image/png;base64,${img2B64}">${avTags}</body></html>`,
    "utf8"
  );

  let workerFailing = true;
  const config = { defaultWorkspaces: [projectDir], extraDocumentRoots: [projectDir], richMediaRoots: [projectDir], holdSessionWrites: false };
  const docs = documentPreview({ config });
  const media = richMedia({
    gatewayId: "gw-p8op",
    appKey: "k-p8op",
    rootsFor: () => [projectDir],
    peer: () => { throw new Error("unused"); },
    storage: {
      async inspectInlineBatch(_session, _roots, entries) {
        const out = new Map();
        if (workerFailing) {
          out.incomplete = true;
          return out;
        }
        for (const e of entries) {
          out.set(e.identity, { identity: e.identity, width: 32, height: 24, variants: ["thumb", "full"], sizeBytes: e.bytes.length });
        }
        return out;
      },
      async inspect(req) {
        if (workerFailing) throw new Error("probe crashed");
        return { identity: req.identity, width: 32, height: 24, variants: ["thumb", "full"], sizeBytes: req.bytes.length };
      },
      async render() { return Buffer.from("webp"); },
    },
  });
  const shutdown = new AbortController();
  const routes = boardRoutes({
    config,
    gatewayId: "gw-p8op",
    dbPath: join(root, "boards.sqlite"),
    getDocuments: () => docs,
    getMedia: () => media,
    shutdown: shutdown.signal,
  });
  const { board } = routes.store.upsertFromAuthorized({
    projectId: "proj",
    projectName: "Proj",
    title: "P-8OP Board",
    filePath: boardHtml,
    workspace: projectDir,
    authorizedRoot: projectDir,
    sourceSessionId: "antigravity:p8op",
  });
  const srv = createServer(async (req, res) => {
    try {
      const url = new URL(req.url, "http://127.0.0.1");
      if (!(await routes.handle(req, res, url))) {
        json(res, 404, { ok: false, error: "NOT_FOUND" });
      }
    } catch (err) {
      const handled = err instanceof HttpError;
      json(res, handled ? err.status : 503, { ok: false, error: handled ? err.code : "ERROR", message: err.message });
    }
  });
  t.after(async () => {
    shutdown.abort();
    await new Promise((r) => srv.close(r));
    routes.close();
    media.close();
    await rm(root, { recursive: true, force: true }).catch(() => {});
  });
  const port = await listen(srv);
  const base = `http://127.0.0.1:${port}`;

  // Phase 1: Worker failing -> list must mark unavailable/no-store/no-ETag/no-304; doc must return retryable 503
  const listFail1 = await fetch(`${base}/api/workbench/boards`);
  assert.equal(listFail1.status, 200);
  assert.equal(listFail1.headers.get("etag"), null, "incomplete board list must not issue ETag");
  assert.match(listFail1.headers.get("cache-control") || "", /no-store/i);
  const listFail1Json = await listFail1.json();
  assert.equal(listFail1Json.boards.length, 1);
  assert.equal(listFail1Json.boards[0].available, false);
  assert.equal(listFail1Json.boards[0].reason, "MEDIA_PROJECTION_INCOMPLETE");
  assert.equal(listFail1Json.boards[0].contentRevision, "");
  assert.equal(listFail1Json.boards[0].coverMedia, null);

  const listFail2 = await fetch(`${base}/api/workbench/boards`, { headers: { "if-none-match": '"anything"' } });
  assert.equal(listFail2.status, 200, "incomplete board list must never return 304");
  assert.equal(listFail2.headers.get("etag"), null);

  const docFail = await fetch(`${base}/api/workbench/boards/${board.boardId}/document`);
  assert.equal(docFail.status, 503, "incomplete board document must return retryable 503 instead of overwriting client cache");
  assert.equal(docFail.headers.get("etag"), null);
  assert.match(docFail.headers.get("cache-control") || "", /no-store/i);
  const docFailJson = await docFail.json();
  assert.equal(docFailJson.error, "MEDIA_PROJECTION_INCOMPLETE");
  assert.equal(docFailJson.retryable, true);

  // Phase 2: Worker recovers with file unchanged -> list & doc recover completely with cover, 22 items, ETag, and 304
  workerFailing = false;
  const listOk1 = await fetch(`${base}/api/workbench/boards`);
  assert.equal(listOk1.status, 200);
  const listEtag = listOk1.headers.get("etag");
  assert.ok(listEtag, "recovered board list must issue ETag");
  const listOk1Json = await listOk1.json();
  assert.equal(listOk1Json.boards[0].available, true);
  assert.ok(listOk1Json.boards[0].contentRevision);
  assert.ok(listOk1Json.boards[0].coverMedia?.mediaId, "recovered board list must include coverMedia");
  const listOk304 = await fetch(`${base}/api/workbench/boards`, { headers: { "if-none-match": listEtag } });
  assert.equal(listOk304.status, 304);

  const docOk1 = await fetch(`${base}/api/workbench/boards/${board.boardId}/document`);
  assert.equal(docOk1.status, 200);
  const docEtag = docOk1.headers.get("etag");
  assert.ok(docEtag);
  const docOk1Json = await docOk1.json();
  assert.equal(docOk1Json.embeddedMedia.length, 22);
  assert.equal(docOk1Json.contentRevision, listOk1Json.boards[0].contentRevision);
  const docOk304 = await fetch(`${base}/api/workbench/boards/${board.boardId}/document`, { headers: { "if-none-match": docEtag } });
  assert.equal(docOk304.status, 304);
});
