import assert from "node:assert/strict";
import { execFile } from "node:child_process";
import { mkdir, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { test } from "node:test";
import { promisify } from "node:util";
import { createGateway } from "../../../gateway/create-gateway.mjs";
import {
  downloadProfile,
  matchBoardRoute,
  mobileWireRoutes,
  permitted,
  requestLimit,
} from "../../../gateway/contracts/mobile-routes.mjs";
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
