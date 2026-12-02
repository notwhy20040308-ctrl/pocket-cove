import {nativeGeneratedImageSlots} from "../gateway/contracts/rich-media-source.mjs";
import assert from "node:assert/strict";
import { execFile } from "node:child_process";
import { appendFile, copyFile, link, mkdir, mkdtemp, readFile, rename, rm, symlink, unlink, writeFile } from "node:fs/promises";
import { join, resolve, win32 } from "node:path";
import test from "node:test";
import { promisify } from "node:util";
import { createGateway } from "../gateway/create-gateway.mjs";
import { richMedia } from "../gateway/application/rich-media.mjs";
import { richNodes, streamingText } from "../gateway/application/rich-text.mjs";
import { imageStorage } from "../gateway/storage/rich-media.mjs";
import { permitted } from "../gateway/contracts/mobile-routes.mjs";
import { agImageSlots, codexImageSlots } from "../gateway/adapters/history/tool-media.mjs";
import { antigravityConfig } from "../gateway/adapters/antigravity/config.mjs";
import { mediaRoots } from "../gateway/contracts/rich-media-roots.mjs";
import { slowMediaGateway } from "./fixtures/rich-media-gate.mjs";

const python = process.env.AGENT_POCKET_PYTHON ?? (process.platform === "win32" ? "python" : "python3");
const exec = promisify(execFile);
const sessionId = "antigravity:fixture";
const prefix = "/api/agents/sessions/" + encodeURIComponent(sessionId);
const name = i => "图 (" + i + ").png";
const fixture = JSON.parse(await readFile(new URL("./fixtures/rich-media-p0.json", import.meta.url)));
const formal = text => ({ id: "fixture-final", role: "assistant", status: "final", text });
const display = { id: sessionId, capabilities: ["read"] };
const rows = items => items.map((text, i) => JSON.stringify({ source: "MODEL", type: "PLANNER_RESPONSE", status: "DONE",
  created_at: new Date(1795900000000 + i * 1000).toISOString(), step_index: i, content: text })).join("\n") + "\n";

async function listen(server) {
  await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
  return server.address().port;
}

const makeImagesPy = [
  "import os, sys",
  "from PIL import Image",
  "out = sys.argv[1]",
  "img = Image.new('RGBA', (64, 64), (20, 120, 220, 180))",
  "img.save(os.path.join(out, '透明.png'), 'PNG')",
  "for i in range(4):",
  "  im = Image.new('RGB', (400, 300), (40 * i, 90, 200))",
  "  im.save(os.path.join(out, f'图 ({i}).png'), 'PNG')",
].join("\n");

test("formal message fixture, source scope, current source, expiry and streaming suffix", async t => {
  let now = 0, source = formal("🖼 ![结果图](file:///D:/artifacts/%E5%9B%BE%20(1).png) · https://example.org/guide?q=1#s");
  let visible = true, probed = 0;
  const service = richMedia({ gatewayId: "fixture", appKey: "synthetic", rootsFor: () => ["D:/artifacts"],
    clock: () => now, peer: () => ({ page: async () => ({ session: { ...display, archived: !visible }, messages: [source] }) }),
    storage: { probe: async () => { probed++; return "fixture"; }, render: async () => Buffer.from([1]) } });
  t.after(service.close);
  const project = (message = source, opts) => service.project(sessionId, display, message, opts);
  const result = await project();
  const ref = result.richRefs[0];
  assert.deepEqual({ ...result, richRefs: [{ ...ref, mediaId: fixture.message.richRefs[0].mediaId,
    expiresAt: fixture.message.richRefs[0].expiresAt, revision: fixture.message.richRefs[0].revision }, result.richRefs[1]] }, fixture.message);
  for (const r of result.richRefs) assert.equal(result.text.slice(r.start, r.end), r.label);
  assert.match(ref.mediaId, /^[\w-]{22}$/);
  const path = fixture.variants.thumb.target;
  assert.equal(permitted("GET", path), true);
  for (const invalid of [path + "?thumb=1", path.replace("/thumb", "/text"), path.replace("codex%3A", "unknown%3A")]) {
    assert.equal(permitted("GET", invalid), false);
  }
  assert.equal(permitted("POST", path), false);
  assert.deepEqual(mediaRoots({ defaultWorkspaces: ["D:/project"] }, "codex:fixture", "d:/Project"), ["D:\\project\\artifacts", "D:\\project\\outputs", "D:\\project\\var\\previews"]);
  assert.deepEqual(mediaRoots({ defaultWorkspaces: ["D:/project"] }, "codex:fixture", "d:/other"), []);
  assert.equal((await project()).richRefs[0].mediaId, ref.mediaId);
  const duplicate = await project(formal(source.text + "\n" + source.text));
  assert.equal(duplicate.richRefs[0].mediaId, duplicate.richRefs[2].mediaId);
  const get = (id, key = sessionId) => service.read({ key, id, variant: "thumb" });
  const fresh = (await project()).richRefs[0];
  await assert.rejects(get(ref.mediaId), { status: 404 });
  await assert.rejects(get(fresh.mediaId, "antigravity:other"), { status: 404 });
  assert.equal((await get(fresh.mediaId)).bytes.length, 1);
  now = 900_001;
  await assert.rejects(get(fresh.mediaId), { status: 410 });
  const replacement = (await project()).richRefs[0];
  assert.notEqual(replacement.mediaId, fresh.mediaId);
  assert.equal(replacement.revision, fresh.revision);
  source = formal("removed");
  await assert.rejects(get(replacement.mediaId), { status: 404 });
  const file = formal("![图](D:/artifacts/x.png)");
  source = file;
  const renewed = (await project()).richRefs[0];
  visible = false;
  await assert.rejects(get(renewed.mediaId), { status: 404 });
  const checks = probed;
  for (const m of [{ role: "user" }, { role: "tool" }, { kind: "notice" }, { meta: { phase: "commentary" } }, { status: "streaming" }, { kind: "retained_partial" }]) {
    const v = await project({ ...file, ...m });
    assert.ok(!v.richRefs?.length);
    assert.ok(!v.text.includes("D:/"));
  }
  for (const opts of [{ delivery: true }, { provisional: true }]) assert.ok(!(await project(file, opts)).richRefs?.length);
  assert.equal(probed, checks);
  const fragment = "看 D:/artifacts/file.png";
  for (let i = 2; i <= fragment.length; i++) assert.equal(streamingText(fragment.slice(0, i)), "看 ");
  const code = ["```md", file.text, "```", "", "> " + file.text, "", "echo " + file.text, "", "`copy D:/artifacts/x.png`"].join("\n");
  assert.ok(!richNodes(code).some(x => x.kind));
  assert.ok(!richNodes("[bad](https://username@example.org)").some(x => x.kind));
});

test("verified Windows handles and real mobile history, SSE and media downloads", { timeout: 60000 }, async t => {
  const root = await mkdtemp(join(resolve(import.meta.dirname, ".."), "tmp-media-"));
  let gateway;
  t.after(async () => {
    gateway?.server?.closeAllConnections();
    await gateway?.close();
    await rm(root, { recursive: true, force: true });
  });
  const assets = join(root, "artifacts"), brain = join(root, "brain");
  const logs = join(brain, "fixture", ".system_generated", "logs");
  await Promise.all([mkdir(assets), mkdir(logs, { recursive: true })]);
  await exec(python, ["-B", "-X", "utf8", "-c", makeImagesPy, assets], { windowsHide: true });
  const storage = imageStorage();
  const image = join(assets, "透明.png");
  const probe = file => storage.probe({ roots: [assets], session: sessionId, file });
  assert.ok(await probe(image));
  await assert.rejects(imageStorage({ timeoutMs: 1 }).probe({ file: image, roots: [assets], session: sessionId }), { status: 429 });
  const hard = join(assets, "alias.png");
  await link(image, hard);
  await assert.rejects(probe(hard));
  await assert.rejects(probe(image));
  await unlink(hard);
  const sibling = assets + "-sibling";
  await mkdir(sibling);
  await copyFile(image, join(sibling, "other.png"));
  const junction = join(assets, "junction");
  await symlink(sibling, junction, "junction");
  for (const file of [join(sibling, "other.png"), join(junction, "other.png"), assets,
    image + ":stream", assets + "/../artifacts/透明.png", image + "%2500", String.raw`\\host\missing.png`]) await assert.rejects(probe(file));
  await copyFile(image, join(assets, "wrong.jpg"));
  await assert.rejects(probe(join(assets, "wrong.jpg")));
  await writeFile(join(assets, "bad.png"), "invalid");
  await assert.rejects(probe(join(assets, "bad.png")));
  await mkdir(join(assets, "secrets"));
  await copyFile(image, join(assets, "secrets", "x.png"));
  await assert.rejects(probe(join(assets, "secrets", "x.png")));
  const original = await probe(image);
  const transparent = await storage.render({ file: image, roots: [assets], session: sessionId, identity: original, variant: "thumb" });
  assert.equal(transparent.toString("ascii", 0, 4), "RIFF");
  await rename(image, image + ".old");
  await copyFile(image + ".old", image);
  await assert.rejects(storage.render({ file: image, roots: [assets], session: sessionId, identity: original, variant: "thumb" }));

  const pictures = Array.from({ length: 4 }, (_, i) => join(assets, name(i)));
  const texts = pictures.map((file, i) => "![" + "图 " + i + "](" + file.replaceAll("\\", "/") + ")");
  const transcript = join(logs, "transcript.jsonl");
  await writeFile(transcript, rows(texts));
  const appKey = "local-synthetic-rich-media-key";
  let clock = Date.now();
  gateway = await createGateway({ stateDir: join(root, "gateway"), recapDirectory: join(root, "recaps"), appKey, richMediaClock: () => clock, richMediaRoots: { [sessionId]: [assets] },
    antigravityBrain: brain, antigravityUsageSnapshot: null, codexHome: root, streamWindowMs: 50 });
  const port = await listen(gateway.server);
  const plain = (p, headers) => (target, extra, options = {}) => fetch("http://127.0.0.1:" + p + target,
    { ...options, headers: { ...headers, ...extra } });
  const lan = plain(port, { "x-pocket-app-key": appKey });

  const first = await (await lan(prefix + "/messages?limit=4")).json();
  const cursor = first.latestEventId;
  const refs = first.messages.map(m => m.richRefs?.[0]);
  assert.equal(refs.length, 4);
  assert.ok(refs.every(r => r?.kind === "image"));

  const ref = refs.at(-1);
  const thumb = await lan(prefix + "/media/" + ref.mediaId + "/thumb");
  assert.equal(thumb.status, 200);
  assert.equal(thumb.headers.get("content-type"), "image/webp");
  await thumb.arrayBuffer();
  const etag = thumb.headers.get("etag");
  assert.match(etag, /^"[a-f0-9]{64}"$/);
  const conditional = await lan(prefix + "/media/" + ref.mediaId + "/thumb", { "if-none-match": etag });
  assert.equal(conditional.status, 304);
  await conditional.arrayBuffer();

  const full = await lan(prefix + "/media/" + ref.mediaId + "/full");
  assert.equal(full.status, 200);
  const fullTag = full.headers.get("etag");
  const body = Buffer.from(await full.arrayBuffer());
  const range = await lan(prefix + "/media/" + ref.mediaId + "/full", { range: "bytes=8-31", "if-range": fullTag });
  assert.equal(range.status, 206);
  assert.deepEqual(Buffer.from(await range.arrayBuffer()), body.subarray(8, 32));
  const beyond = await lan(prefix + "/media/" + ref.mediaId + "/full", { range: "bytes=9999999-", "if-range": fullTag });
  assert.equal(beyond.status, 416);
  await beyond.arrayBuffer();
  const cross = await lan(prefix.replace("fixture", "other") + "/media/" + ref.mediaId + "/thumb", { "if-none-match": etag });
  assert.equal(cross.status, 404);
  await cross.arrayBuffer();
  const denied = await lan(prefix + "/media/" + ref.mediaId + "/thumb", { "x-pocket-app-key": "invalid" });
  assert.equal(denied.status, 401);
  await denied.arrayBuffer();

  const after = (await readFile(transcript, "utf8")).trimEnd().split("\n").map(JSON.parse);
  await appendFile(transcript, JSON.stringify({ ...after.at(-1), step_index: 4, content: texts[0] }) + "\n");
  const controller = new AbortController();
  try {
    const event = await lan(prefix + "/stream", { "last-event-id": cursor }, { signal: AbortSignal.any([controller.signal, AbortSignal.timeout(8000)]) });
    let wire = "";
    for await (const chunk of event.body.pipeThrough(new TextDecoderStream())) {
      wire += chunk;
      const msg = /event: message\ndata: (.+)\n\n/.exec(wire);
      if (msg) {
        assert.equal(JSON.parse(msg[1]).richRefs[0].kind, "image");
        break;
      }
    }
    assert.match(wire, /event: message/);
  } finally { controller.abort(); }

  texts[3] = "已删除";
  await writeFile(transcript, rows(texts));
  const revoked = await lan(prefix + "/media/" + ref.mediaId + "/thumb", { "if-none-match": etag });
  assert.equal(revoked.status, 404);
  await revoked.arrayBuffer();
  clock += 900_001;
  const expired = await lan(prefix + "/media/" + refs[1].mediaId + "/thumb");
  assert.ok([404, 410].includes(expired.status));
  await expired.arrayBuffer();
});

test("registered image roots and typed tool slots share session and workspace boundaries", () => {
  const workspace = "D:/work/project", brain = "C:/fixture/brain";
  const config = { ...antigravityConfig({ antigravityBrain: brain }, () => undefined), defaultWorkspaces: [workspace],
    toolMediaWorkspaces: { [workspace]: { roots: ["D:/fixture-tests", "D:/fixture-artifacts"] } } };
  const roots = mediaRoots(config, sessionId, workspace);
  assert.deepEqual(mediaRoots(config,sessionId,"\\\\?\\D:\\work\\project"),roots);
  assert.ok(roots.includes("D:/fixture-tests") && roots.includes("D:/fixture-artifacts"));
  assert.ok(roots.includes(win32.join(brain, "fixture")));
  assert.ok(!mediaRoots(config, "codex:test", "D:/work/other").includes("D:/fixture-tests"));
  assert.deepEqual(mediaRoots({ ...config, richMediaRoots: { [sessionId]: [] } }, sessionId, workspace), []);
  for (const name of ["read_file", "view_image"]) {
    const path = workspace + "/var/previews/sample.png";
    assert.equal(agImageSlots({ name }, { Path: path })[0].file, path);
    assert.equal(codexImageSlots({ type: "function_call", name, arguments: JSON.stringify({ path }) })[0].file, path);
    assert.deepEqual(codexImageSlots({ type: "function_call", namespace: "other", name, arguments: JSON.stringify({ path }) }), []);
  }
});

test("generated image is read from the completed message without granting filesystem access", async t => {
  const key = "codex:generated";
  const session = {id:key, capabilities:["read"]};
  const bytes = Buffer.from([1, 2, 3]);
  const item = {slot:0, mime:"png", identity:"img-A", bytes};
  let current = {id:"generated", role:"assistant", status:"final", text:"生成的图片", [nativeGeneratedImageSlots]:[item]};
  let enabled = true;
  const service = richMedia({gatewayId:"g", appKey:"test", rootsFor:() => [], toolResultAllowed:() => enabled,
    peer:() => ({mediaSource:async () => ({session, message:current})}), storage:{
      async render(request) { assert.deepEqual(request.bytes, bytes); return Buffer.from("webp"); },
      async probe() { assert.fail("native bytes should not probe a file"); }
    }});
  t.after(service.close);
  const projected = await service.project(key, session, current);
  assert.equal(projected[nativeGeneratedImageSlots], undefined);
  const [ref] = projected.richRefs;
  assert.equal(ref.kind, "image");
  assert.equal(projected.text.slice(ref.start,ref.end), ref.label);
  const get = () => service.read({key, id:ref.mediaId, variant:"thumb"});
  assert.equal((await get()).bytes.toString(), "webp");
  assert.ok(!(await service.project(key,session,current,{provisional:true})).richRefs);
  await assert.rejects(service.read({key:"codex:other",id:ref.mediaId,variant:"full"}),{status:404});
  current = {...current,[nativeGeneratedImageSlots]:[{...item,identity:"img-B"}]};
  await assert.rejects(get(),{status:404});
  enabled = false;
  assert.ok(!(await service.project(key,session,current)).richRefs);
});
