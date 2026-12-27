import assert from "node:assert/strict";
import { createHash, randomUUID } from "node:crypto";
import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { test } from "node:test";
import { fixture } from "./fixture.mjs";
import { createGateway } from "../../../gateway/create-gateway.mjs";
import {
  downloadProfile,
  mediaDownload,
  mobileWireRoutes,
  permitted,
  resolveMobileOperation,
} from "../../../gateway/contracts/mobile-routes.mjs";
import { extractHtmlImageRefs } from "../../../gateway/shared/markdown-embedded-media.mjs";
import { richNodes } from "../../../gateway/application/rich-text.mjs";
import { listen } from "../../helpers/listen.mjs";

function sampleMp3Bytes() {
  // Minimal valid ID3v2.3 header (10 bytes, size 0) + MPEG1 Layer III 128kbps 44.1kHz frame (417 bytes)
  const id3 = Buffer.from([0x49, 0x44, 0x33, 0x03, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00]);
  const frame = Buffer.alloc(417, 0);
  frame[0] = 0xff;
  frame[1] = 0xfb;
  frame[2] = 0x90;
  frame[3] = 0x00;
  return Buffer.concat([id3, frame, frame]);
}

test("mp3 mobile route classification uses attachment profile without altering transport contract", () => {
  const target = "/api/agents/sessions/codex%3Afixture/media/AbCdEfGhIjKlMnOpQrStUv/audio";
  assert.equal(permitted("GET", target), true);
  assert.equal(downloadProfile(target), "attachment");
  assert.deepEqual(mediaDownload(target), {
    key: "codex:fixture",
    id: "AbCdEfGhIjKlMnOpQrStUv",
    variant: "audio",
  });
  const op = resolveMobileOperation("GET", target.slice("/api/".length));
  assert.deepEqual(op, { kind: "download", profile: "attachment", target });
  const wireMatch = mobileWireRoutes.find((r) => (!r.method || r.method === "GET") && new RegExp(r.pattern).test(target));
  assert.equal(wireMatch?.kind, "download/attachment");
});

test("mp3 attachments preserve .mp3 extension, audio/mpeg mime, and work over relay download", async (t) => {
  const f = await fixture(t);
  const bytes = sampleMp3Bytes();

  // Direct upload with alias MIME audio/mp3
  const direct = await f.fetcher("/api/attachments", {
    method: "POST",
    body: bytes,
    headers: {
      "content-type": "audio/mp3",
      "x-attachment-name": encodeURIComponent("火苗音效.mp3"),
    },
  });
  assert.equal(direct.status, 201);
  const { attachment: a1 } = await direct.json();
  assert.equal(a1.mediaType, "audio/mpeg");
  assert.equal(a1.name, "火苗音效.mp3");
  const dl1 = await f.fetcher(a1.url);
  assert.equal(dl1.status, 200);
  assert.equal(dl1.headers.get("content-type"), "audio/mpeg");
  assert.deepEqual(Buffer.from(await dl1.arrayBuffer()), bytes);

  // Direct upload with generic octet-stream infers audio/mpeg from .mp3 filename
  const fallback = await f.fetcher("/api/attachments", {
    method: "POST",
    body: bytes,
    headers: {
      "content-type": "application/octet-stream",
      "x-attachment-name": "ambient.mp3",
    },
  });
  assert.equal(fallback.status, 201);
  const { attachment: a2 } = await fallback.json();
  assert.equal(a2.mediaType, "audio/mpeg");

  // Chunked relay upload + /m/v1/download/attachment download
  const opId = randomUUID();
  const sessionId = "codex:" + "11111111-1111-4111-8111-111111111111";
  const sha = createHash("sha256").update(bytes).digest("hex");
  const relay = async (body) => {
    const res = await f.fetcher("/api/attachments/relay", {
      method: "POST",
      body: JSON.stringify({ operationId: opId, ...body }),
    });
    assert.equal(res.status, 200);
    return res.json();
  };
  await relay({
    action: "begin",
    name: "bgm.mp3",
    sessionId,
    mediaType: "application/octet-stream",
    byteLength: bytes.length,
    sha256: sha,
  });
  await relay({ action: "append", offset: 0, data: bytes.toString("base64") });
  const finished = await relay({ action: "finish" });
  assert.equal(finished.attachment.mediaType, "audio/mpeg");
  const mDownload = await f.fetcher("/m/v1/download/attachment/" + finished.attachment.url.slice("/api/".length));
  assert.equal(mDownload.status, 200);
  assert.equal(mDownload.headers.get("content-type"), "audio/mpeg");
  assert.deepEqual(Buffer.from(await mDownload.arrayBuffer()), bytes);
});

test("richNodes and extractHtmlImageRefs recognize .mp3 links and HTML <audio> tags", () => {
  const nodes = richNodes("试听 [火焰.mp3](file:///D:/workspace/demo/.evidence/fire.mp3)");
  const audioNode = nodes.find((n) => typeof n === "object" && n.kind === "audio");
  assert.ok(audioNode);
  assert.equal(audioNode.label, "火焰.mp3");
  assert.equal(audioNode.file, "D:/workspace/demo/.evidence/fire.mp3");

  const doc = "D:\\workspace\\demo\\.evidence\\audition.html";
  const html = '<audio controls src="./sfx/fire.mp3"></audio><script>const clips = ["./sfx/wind.mp3"];</script>';
  const refs = extractHtmlImageRefs(html, doc);
  assert.deepEqual(
    refs.map((r) => r.target),
    ["sfx/fire.mp3", "sfx/wind.mp3"]
  );
});

test("end-to-end Windows rich-media serves valid .mp3 with 200/206/304 and rejects forged .mp3", { skip: process.platform !== "win32" }, async (t) => {
  const baseTmp = join(process.cwd(), ".tmp");
  await mkdir(baseTmp, { recursive: true });
  const root = await mkdtemp(join(baseTmp, "mp3-rich-media-"));
  let gateway;
  t.after(async () => {
    await gateway?.close();
    await rm(root, { recursive: true, force: true });
  });

  const convId = "mp3media1234";
  const sessionKey = `antigravity:${convId}`;
  const brain = join(root, "brain");
  const convDir = join(brain, convId);
  const logs = join(convDir, ".system_generated", "logs");
  await mkdir(logs, { recursive: true });

  const mp3Bytes = sampleMp3Bytes();
  const validMp3 = join(convDir, "fire_sample.mp3");
  const forgedMp3 = join(convDir, "forged.mp3");
  await writeFile(validMp3, mp3Bytes);
  await writeFile(forgedMp3, Buffer.from("not valid mp3 header payload"));

  const auditionHtml = join(convDir, "audition.html");
  await writeFile(
    auditionHtml,
    `<!doctype html><html><body><audio controls src="./fire_sample.mp3"></audio></body></html>`,
    "utf8"
  );

  const msgText = [
    `直链试听 [火焰音效](file:///${validMp3.replaceAll("\\", "/")})`,
    `伪造音频 [假音频](file:///${forgedMp3.replaceAll("\\", "/")})`,
    `页面试听 [audition.html](file:///${auditionHtml.replaceAll("\\", "/")})`,
  ].join("\n");

  const row = JSON.stringify({
    step_index: 101,
    type: "PLANNER_RESPONSE",
    source: "MODEL",
    status: "DONE",
    content: msgText,
    created_at: "2026-12-27T10:00:00.000Z",
  });
  await writeFile(join(logs, "transcript.jsonl"), row + "\n", "utf8");

  const key = "mp3-test-key";
  gateway = await createGateway({
    stateDir: join(root, "state"),
    recapDirectory: join(root, "recap"),
    appReleaseDirectory: join(root, "releases"),
    appKey: key,
    codexHome: join(root, "codex"),
    antigravityBrain: brain,
    antigravityUsageSnapshot: null,
  });
  const port = await listen(gateway.server);
  const baseUrl = `http://127.0.0.1:${port}`;
  const headers = { "x-pocket-app-key": key };

  const pageRes = await fetch(`${baseUrl}/api/agents/sessions/${encodeURIComponent(sessionKey)}/messages`, { headers });
  assert.equal(pageRes.status, 200);
  const page = await pageRes.json();
  const msg = page.messages.at(-1);
  const audioRefs = (msg.richRefs ?? []).filter((r) => r.kind === "audio");
  assert.equal(audioRefs.length, 1, "only valid MP3 should produce an audio richRef; forged MP3 must be rejected");
  assert.equal(audioRefs[0].label, "火焰音效");
  assert.deepEqual(audioRefs[0].variants, ["audio"]);
  assert.equal(audioRefs[0].sizeBytes, mp3Bytes.length);

  // Direct 200 download
  const mediaPath = `/api/agents/sessions/${encodeURIComponent(sessionKey)}/media/${audioRefs[0].mediaId}/audio`;
  const dl = await fetch(baseUrl + mediaPath, { headers });
  assert.equal(dl.status, 200);
  assert.equal(dl.headers.get("content-type"), "audio/mpeg");
  const etag = dl.headers.get("etag");
  assert.ok(etag);
  assert.deepEqual(Buffer.from(await dl.arrayBuffer()), mp3Bytes);

  // Mobile wire /m/v1/download/attachment + HTTP 206 Range
  const mPath = "/m/v1/download/attachment/" + mediaPath.slice("/api/".length);
  const partial = await fetch(baseUrl + mPath, {
    headers: { ...headers, range: "bytes=0-15", "if-range": etag },
  });
  assert.equal(partial.status, 206);
  assert.equal(partial.headers.get("content-type"), "audio/mpeg");
  assert.equal(partial.headers.get("content-range"), `bytes 0-15/${mp3Bytes.length}`);
  assert.deepEqual(Buffer.from(await partial.arrayBuffer()), mp3Bytes.subarray(0, 16));

  // Conditional 304 Not Modified
  const notMod = await fetch(baseUrl + mediaPath, {
    headers: { ...headers, "if-none-match": etag },
  });
  assert.equal(notMod.status, 304);

  // HTML audition document embeddedMedia projects kind=audio + variants=["audio"]
  const docRef = (msg.documentRefs ?? []).find((d) => d.ext === ".html");
  assert.ok(docRef);
  const docRes = await fetch(
    `${baseUrl}/api/agents/sessions/${encodeURIComponent(sessionKey)}/messages?view=document&messageId=${encodeURIComponent(msg.id)}&refIndex=${docRef.refIndex}`,
    { headers }
  );
  assert.equal(docRes.status, 200);
  const docJson = await docRes.json();
  const embeddedAudio = (docJson.embeddedMedia ?? []).find((m) => m.target === "fire_sample.mp3");
  assert.ok(embeddedAudio);
  assert.equal(embeddedAudio.kind, "audio");
  assert.deepEqual(embeddedAudio.variants, ["audio"]);
});
