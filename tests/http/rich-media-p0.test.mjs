import { codexUserImages } from "../../gateway/adapters/codex/input-media.mjs";
import { generatedImageRecord } from "../../gateway/adapters/codex/generated-media.mjs";
import assert from "node:assert/strict";
import { execFile } from "node:child_process";

import { link, mkdir, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join, win32 } from "node:path";
import test from "node:test";
import { promisify } from "node:util";
import { createGateway } from "../../gateway/create-gateway.mjs";
import { richMedia } from "../../gateway/application/rich-media.mjs";
import { richNodes, safeDisplay, streamingText } from "../../gateway/application/rich-text.mjs";

import { permitted } from "../../gateway/contracts/mobile-routes.mjs";
import { agImageSlots, codexImageSlots } from "../../gateway/adapters/history/tool-media.mjs";
import { antigravityConfig } from "../../gateway/adapters/antigravity/config.mjs";
import { mediaRoots } from "../../gateway/contracts/rich-media-roots.mjs";
import { nativeGeneratedImageSlots } from "../../gateway/contracts/rich-media-source.mjs";

import { listen } from "../helpers/listen.mjs";

test("Markdown conversation links reject relative targets, path syntax, images and literal code", () => {
  const uuid = "7242AC81-EC9E-4667-B45C-DBB728F34B88";
  const syntax = "[打开](conversation://" + uuid + ")";
  assert.deepEqual(richNodes(syntax).filter(node => node.kind), [
    { kind: "link", label: "打开", href: "conversation://antigravity:" + uuid.toLowerCase() },
  ]);
  assert.deepEqual(richNodes("[打开](conversation://codex:Known.Id)").filter(node => node.kind), [
    { kind: "link", label: "打开", href: "conversation://codex:Known.Id" },
  ]);
  const invalid = [
    "relative-id", "codex:../other", "codex:a..b", "codex:/path", "codex:folder\\id", "codex:a%2fb",
    "codex:other?q=1", "codex:other#part", "codex:other ", " codex:other", "codex:has space", "codex:\tother",
    "codex:other\r", "codex:other\u0000", "codex:other\u202e", "codex:other\u200b",
  ];
  for (const id of invalid) {
    assert.ok(!richNodes("[打开](conversation://" + id + ")").some(node => node.kind), JSON.stringify(id));
  }
  for (const id of [uuid, "codex:Known.Id", "file:secret.txt", "javascript:alert"]) {
    assert.ok(!richNodes("[打开](" + id + ")").some(node => node.kind), id);
  }
  const literal = "``内容 ` " + syntax + " ``";
  const display = text => richNodes(text).map(node => typeof node === "string" ? node : node.label).join("");
  assert.equal(display(literal), literal);
  assert.equal(display("\\" + syntax), "\\" + syntax);
  const fence = "```markdown\n" + syntax + "\n" + syntax + " D:/Private/record.txt\n```";
  assert.ok(!richNodes(fence).some(node => node.kind));
  assert.ok(display(fence).includes(syntax + " record.txt"));
  assert.doesNotMatch(display(fence), /Private/);
  assert.ok(!richNodes("!" + syntax).some(node => node.kind));
  for (let i = syntax.indexOf("](") + 2; i < syntax.length; i++) {
    assert.equal(streamingText("见 " + syntax.slice(0, i)), "见 ");
  }
  assert.equal(streamingText("见 " + syntax), "见 打开");
});

test("qualified conversation links keep the device even when the session id matches", () => {
  const gateway = "ac67927e-6266-46d4-a839-c742f9b63a47";
  const href = "conversation://gateway/" + gateway + "/codex:Known.Id";
  const rawLabel = "codex:11111111-2222-4333-8444-555555555555";
  assert.equal(safeDisplay("[" + rawLabel + "](conversation://gateway/W1/" + rawLabel + ")"), "会话");
  const ref = target => richNodes("[工位](" + target + ")").filter(node => node.kind);
  assert.deepEqual(ref(href.replace(gateway, gateway.toUpperCase())), [{label:"工位",kind:"link",href}]);
  for (const bad of [href.replace(gateway,"W1"), href + "/other", href + "?q", href.replace("Known.Id","..")])
    assert.deepEqual(ref(bad), []);
});

test("gateway projects registered Markdown sessions at UTF-16 offsets and redacts hidden targets", async t => {
  const root = await mkdtemp(join(tmpdir(), "pocket-session-links-"));
  let gateway;
  t.after(async () => {
    await gateway?.close();
    await rm(root, { recursive: true, force: true });
  });
  const brain = join(root, "brain");
  const id = "sess-link-fixture";
  const logs = join(brain, id, ".system_generated", "logs");
  const stateDir = join(root, "state");
  await Promise.all([mkdir(logs, { recursive: true }), mkdir(stateDir)]);
  const bare = "7242ac81-ec9a-4667-b45c-dbb728f34b88";
  const hidden = "codex:19bad678-ab31-42ad-a8d5-dcc4b8ff069b";
  await writeFile(join(stateDir, "hidden-sessions.json"), JSON.stringify({ hidden: { [hidden]: {} } }));
  const localId = "b2030915-b1fa-4039-89bd-d4387e608587";
  const remote = "conversation://gateway/ac67927e-6266-46d4-a839-c742f9b63a47/" + hidden;
  await writeFile(join(stateDir, "gateway-id"), localId);
  const prompt = "🧪 [网页](https://example.org/a) [原始会话](conversation://" + bare + ") [已有会话](conversation://CoDeX:Known.Id) " +
    "[隐藏](conversation://" + hidden.toUpperCase() + ") [D:/Users/Sample/Secret.txt](conversation://" + hidden + ") " +
    "[未知](conversation://fake-platform:somewhere) [伪协议](javascript:alert) [路径](file:secret.txt) " +
    "[工位](" + remote + ") [本地](conversation://gateway/" + localId + "/" + hidden + ")";
  await writeFile(join(logs, "transcript.jsonl"), JSON.stringify({
    step_index: 27730, type: "PLANNER_RESPONSE", source: "MODEL", status: "DONE", content: prompt,
    created_at: "2026-12-04T00:00:00.000Z",
  }) + "\n");
  const appKey = "test-key-session-projection";
  gateway = await createGateway({ stateDir, appKey, antigravityBrain: brain, codexHome: root,
    antigravityUsageSnapshot: null, lumiDatabase: join(root, "unused.sqlite") });
  const port = await listen(gateway.server);
  const response = await fetch("http://127.0.0.1:" + port + "/api/agents/sessions/antigravity%3A" + id + "/messages",
    { headers: { "X-Pocket-App-Key": appKey } });
  assert.equal(response.status, 200);
  const { messages: [shown] } = await response.json();
  assert.equal(shown.id, "ag-27730");
  assert.deepEqual(shown.richRefs.map(ref => [ref.kind, ref.sessionId ?? ref.href, ref.label, ref.start, ref.end]), [
    ["link", "https://example.org/a", "网页", 3, 5],
    ["link", "conversation://antigravity:" + bare, "原始会话", 6, 10],
    ["link", "conversation://codex:Known.Id", "已有会话", 11, 15],
    ["link", remote, "工位", 32, 34],
  ]);
  assert.ok(shown.richRefs.every(ref => !Object.hasOwn(ref, "sessionId")));
  for (const ref of shown.richRefs) assert.equal(shown.text.slice(ref.start, ref.end), ref.label);
  assert.equal(shown.text, "🧪 网页 原始会话 已有会话 隐藏 会话 未知 伪协议 路径 工位 本地");
});

const explicitEvidence = process.env.AGENT_POCKET_EVIDENCE?.trim() || null;
const python = process.env.AGENT_POCKET_MEDIA_PYTHON || (process.platform === "win32" ? "python" : "python3");
const exec = promisify(execFile);
const sessionId = "antigravity:fixture";
const prefix = "/api/agents/sessions/" + encodeURIComponent(sessionId);
const name = i => "图 (" + i + ").png";
const fixture = JSON.parse(await readFile(new URL("../fixtures/rich-media-p0.json", import.meta.url)));
const formal = text => ({ id: "fixture-final", role: "assistant", status: "final", text });
const display = { id: sessionId, capabilities: ["read"] };
test("generated image is read from the completed message without granting filesystem access", async t => {
  const key = "codex:generated";
  const session = {id:key, capabilities:["read"]};
  const bytes = Buffer.from([1, 2, 3]);
  const item = {slot:0, mime:"png", identity:"img-A", bytes};
  let current = {...formal("生成的图片"), [nativeGeneratedImageSlots]:[item]};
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
const rows = items => items.map((text, i) => JSON.stringify({ source: "MODEL", type: "PLANNER_RESPONSE", status: "DONE",
  created_at: new Date(1795900000000 + i * 1000).toISOString(), step_index: i, content: text })).join("\n") + "\n";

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
  for (const r of result.richRefs) assert.equal(result.text.slice(r.start,r.end), r.label);
  assert.match(ref.mediaId, /^[\w-]{22}$/);
  const path = fixture.variants.thumb.target;
  assert.equal(permitted("GET",path),true);
  for (const invalid of [path + "?thumb=1",path.replace("/thumb","/text"),path.replace("codex%3A","aistudio%3A")]) {
    assert.equal(permitted("GET",invalid),false);
  }
  assert.equal(permitted("POST",path),false);
  assert.deepEqual(mediaRoots({defaultWorkspaces:["D:/project"]},"codex:fixture","d:/Project"),["D:\\project\\artifacts","D:\\project\\outputs","D:\\project\\var\\previews","D:\\project\\.evidence","D:\\project\\docs","D:\\project\\assets","D:\\project\\exports","D:\\project\\review_bundle"]);
  assert.deepEqual(mediaRoots({defaultWorkspaces:["D:/project"]},"codex:fixture","d:/other"),[]);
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
  for (const m of [{role:"user"},{role:"tool"},{role:"system",kind:"notice"},{kind:"question"},{status:"streaming"},{kind:"retained_partial"}]) {
    const v = await project({ ...file, ...m });
    assert.ok(!v.richRefs?.length);
    assert.ok(!v.text.includes("D:/"));
  }
  for (const opts of [{ delivery: true }, { provisional: true }]) assert.ok(!(await project(file, opts)).richRefs?.length);
  assert.equal(probed, checks);
  for (const allowedVariant of [{ id: "notice-img", kind: "notice" }, { id: "commentary-img", meta: { phase: "commentary" } }]) {
    const projectedVariant = await project({ ...file, ...allowedVariant });
    assert.equal(projectedVariant.richRefs?.length, 1);
    assert.equal(projectedVariant.richRefs[0].kind, "image");
    assert.equal(projectedVariant.richRefs[0].label, "图");
    assert.ok(!projectedVariant.text.includes("D:/"));
  }
  const fragment = "看 D:/artifacts/file.png";
  for (let i = 2; i <= fragment.length; i++) assert.equal(streamingText(fragment.slice(0,i)), "看 ");
  const code = ["```md",file.text,"```","","> " + file.text,"","echo " + file.text,"","`copy D:/artifacts/x.png`"].join("\n");
  assert.ok(!richNodes(code).some(x => x.kind));
  assert.ok(!richNodes("[bad](https://username@example.org)").some(x => x.kind));
  const posixImg = richNodes("![图 0](/home/runner/artifacts/图 (0).png)").filter(Boolean);
  assert.deepEqual(posixImg, [{ label: "图 0", kind: "image", file: "/home/runner/artifacts/图 (0).png" }]);
  const posixFileUri = richNodes("![图 1](file:///home/runner/artifacts/%E5%9B%BE%20(1).png)").filter(Boolean);
  assert.deepEqual(posixFileUri, [{ label: "图 1", kind: "image", file: "/home/runner/artifacts/图 (1).png" }]);
  assert.deepEqual(richNodes("[API](/api/v1/users)").filter(Boolean), ["API"]);
});

test("registered image roots and typed tool slots share session and workspace boundaries", () => {
  const isWin = process.platform === "win32";
  const workspace = isWin ? "D:/work/project" : "/work/project";
  const otherWorkspace = isWin ? "D:/work/other" : "/work/other";
  const testsRoot = isWin ? "D:/work/tests" : "/work/tests";
  const artifactsRoot = isWin ? "D:/work/artifacts" : "/work/artifacts";
  const brain = isWin ? "C:/fixture/brain" : "/fixture/brain";
  const config = { ...antigravityConfig({antigravityBrain:brain}, () => undefined), defaultWorkspaces:[workspace],
    toolMediaWorkspaces:{[workspace]:{roots:[testsRoot, artifactsRoot]}} };
  const roots = mediaRoots(config, sessionId, workspace);
  assert.ok(roots.includes(testsRoot) && roots.includes(artifactsRoot));
  if (isWin) {
    assert.deepEqual(mediaRoots(config, sessionId, "\\\\?\\D:\\work\\project"), roots);
    assert.ok(mediaRoots(config, "codex:test", "\\\\?\\D:\\work\\other").length === 0);
  }
  assert.ok(roots.includes(isWin ? win32.join(brain, "fixture") : join(brain, "fixture")));
  assert.ok(!mediaRoots(config, "codex:test", otherWorkspace).includes(testsRoot));
  assert.deepEqual(mediaRoots({...config, richMediaRoots:{[sessionId]:[]}}, sessionId, workspace), []);
  for (const name of ["read_file", "view_image"]) {
    const path = workspace + "/var/previews/sample.png";
    assert.equal(agImageSlots({name}, {Path:path})[0].file, path);
    assert.equal(codexImageSlots({type:"function_call",name,arguments:JSON.stringify({path})})[0].file, path);
    assert.deepEqual(codexImageSlots({type:"function_call",namespace:"other",name,arguments:JSON.stringify({path})}), []);
  }
});

test("P-1OK: safe two-segment directory labels preserve Option A/B and punctuation without leaking paths or opening dirs", async (t) => {
  const prompt = "目录选 A（D:/VideoWorkSpace/agent-pocket-promo/）还是 B（D:/workspace/agent-pocket-promo/）？";
  const nodes = richNodes(prompt, true);
  assert.equal(nodes.some((n) => typeof n === "object" && n.kind), false, "directory labels must never emit clickable richRefs");
  const rendered = nodes.map((n) => (typeof n === "string" ? n : n.label)).join("");
  assert.equal(rendered, "目录选 A（VideoWorkSpace/agent-pocket-promo/）还是 B（workspace/agent-pocket-promo/）？");
  assert.equal(safeDisplay(prompt), rendered);
  assert.doesNotMatch(rendered, /[A-Za-z]:[\\/]|\\\\|file:/i);

  // Full richMedia.project also emits zero richRefs and preserves both choices.
  const service = richMedia({
    gatewayId: "p1ok",
    appKey: "synthetic",
    rootsFor: () => ["D:/workspace"],
    peer: () => ({ page: async () => ({ session: display, messages: [] }) }),
    storage: { probe: async () => "x", render: async () => Buffer.from([1]) },
  });
  t.after(service.close);
  const projected = await service.project(sessionId, display, formal(prompt));
  assert.equal(projected.text, rendered);
  assert.ok(!projected.richRefs?.length);

  // User-home & sensitive directories NEVER leak username or sensitive roots.
  for (const sensitive of [
    "看 C:/Users/Alice/secret-dir/ 即可",
    "看 C:/Users/Alice/ 即可",
    "看 C:/Users/Alice/AppData/Local/ 即可",
    "看 C:/Windows/System32/ 即可",
    "看 D:/repo/.git/hooks/ 即可",
    "看 D:/repo/keys/prod/ 即可",
    "看 D:/ 即可",
  ]) {
    const out = safeDisplay(sensitive);
    assert.equal(out, "看 本地目录 即可", `unexpected output for ${sensitive}: ${out}`);
    assert.doesNotMatch(out, /Alice|Users|secret|AppData|Windows|System32|\.git|keys|[A-Za-z]:[\\/]/i);
  }

  // Safe subdirectory under user home emits only basename, never leaking Alice or Users.
  const homeSub = safeDisplay("看 C:/Users/Alice/my-project/ 即可");
  assert.equal(homeSub, "看 my-project/ 即可");
  assert.doesNotMatch(homeSub, /Alice|Users|C:/i);

  // Ordinary code/prose with `file:line` stays intact (not swallowed as a local file).
  assert.equal(safeDisplay("请检查 `file:line` 格式"), "请检查 `file:line` 格式");
  assert.equal(
    richNodes("请检查 `file:line` 格式", true).map((n) => (typeof n === "string" ? n : n.label)).join(""),
    "请检查 `file:line` 格式"
  );

  // Balanced parentheses in valid names and fullwidth parens in dirs stay intact.
  const fwBalanced = "选 A（D:/dir（1）/sub/）还是 B（D:/dir（2）/sub/）？";
  assert.equal(safeDisplay(fwBalanced), "选 A（dir（1）/sub/）还是 B（dir（2）/sub/）？");
  assert.equal(safeDisplay("图 D:/artifacts/图 (1).png 完成"), "图 图 (1).png 完成");

  // Malformed UNC, file://, percent-encoded variants never leak host path or become clickable.
  for (const variant of [
    "看 file:///D:/VideoWorkSpace/agent-pocket-promo/ 完成",
    "看 D%3A%2FVideoWorkSpace%2Fagent-pocket-promo%2F 完成",
    "看 \\\\host\\private\\dir\\ 完成",
  ]) {
    const vNodes = richNodes(variant, true);
    assert.equal(vNodes.some((n) => typeof n === "object" && n.kind), false);
    const out = vNodes.map((n) => (typeof n === "string" ? n : n.label)).join("");
    assert.doesNotMatch(out, /D:|%3A|file:|\\\\|host|private/i);
  }
});

test("JPG aliases and canonical JPEG work in user and tool images", () => {
  const bytes = Buffer.from("ffd8ffe000104a4649460001","hex");
  for (const mime of ["jpg","JPG","jpeg"]) {
    const data = "data:image/"+mime+";base64,"+bytes.toString("base64");
    const part = {type:"input_image",image_url:data};
    assert.equal(codexImageSlots({type:"custom_tool_call", name:"exec"},
      {type:"custom_tool_call_output",output:[part]})[0]?.mime,"jpeg");
    assert.equal(codexUserImages([part])[0]?.mime,"jpeg");
  }
});

test("common images keep original dimensions through the mobile media route", {skip:process.platform !== "win32"}, async t => {
  const uuid = "12345678-0000-4000-8000-0123456789ab";
  const root = await mkdtemp(join(explicitEvidence ?? tmpdir(),"pocket-photo-"));
  let gateway;
  t.after(async () => {
    await gateway?.close();
    await rm(root,{recursive:true,force:true});
  });
  const brain = join(root,"brain"), assets = join(root,"artifacts");
  const logs = join(brain,"fixture",".system_generated","logs");
  await mkdir(logs,{recursive:true});
  await mkdir(assets);
  const names = ["photo.JPG","photo.jpeg","photo.webp","photo.bmp","photo.gif","animated.gif"];
  await exec(python,["-I","-B","-c",[
    "import sys,os",
    "from PIL import Image",
    "i=Image.new('RGB',(2701,12),'#7589ab')",
    "for name in sys.argv[2:-1]: i.save(os.path.join(sys.argv[1],name))",
    "i.save(os.path.join(sys.argv[1],sys.argv[-1]),save_all=True,append_images=[Image.new('RGB',i.size,'red')])",
  ].join("\n"),assets,...names],{windowsHide:true});
  const links = names.map(n=>"["+n+"]("+join(assets,n).replaceAll("\\","/")+")").join("\n");
  await writeFile(join(logs,"transcript.jsonl"),rows([links]));
  const appKey = "common-image-test";
  gateway = await createGateway({stateDir:join(root,"state"), appKey, richMediaRoots:{[sessionId]:[assets]},
    antigravityBrain:brain, antigravityUsageSnapshot:null, codexHome:root});
  const port = await listen(gateway.server);
  const get = path => fetch("http://127.0.0.1:"+port+prefix+path,{headers:{"X-Pocket-App-Key":appKey}});
  const [message] = (await (await get("/messages?limit=1")).json()).messages;
  const refs = message.richRefs.filter(ref=>ref.kind==="image");
  assert.deepEqual(refs.map(ref=>ref.label),names);
  for (const ref of refs) {
    const route="/media/"+ref.mediaId+"/";
    const thumb=await get(route+"thumb");
    assert.equal(thumb.status,200);
    assert.equal(thumb.headers.get("content-type"),"image/webp");
    await thumb.arrayBuffer();
    const source=await readFile(join(assets,ref.label));
    const upload=await fetch("http://127.0.0.1:"+port+"/api/attachments", {
      method:"POST", body:source, headers:{"X-Pocket-App-Key":appKey, "X-Attachment-Session":sessionId,
        "X-Attachment-Name":ref.label, "Content-Type":"image/"+ref.label.split(".")[1] }
    });
    assert.equal(upload.status,201);
    const {attachment}=await upload.json();
    assert.equal(attachment.kind,"image");
    if (/\.jpe?g$/i.test(ref.label)) assert.equal(attachment.mediaType,"image/jpeg");
    const original=await fetch("http://127.0.0.1:"+port+attachment.url,{headers:{"X-Pocket-App-Key":appKey}});
    assert.equal(original.status,200);
    assert.deepEqual(Buffer.from(await original.arrayBuffer()),source);
    if (ref.label==="animated.gif") {
      assert.ok(!ref.variants.includes("lossless"));
      continue;
    }
    assert.ok(ref.variants.includes("lossless"),ref.label);
    const response=await get(route+"lossless");
    assert.equal(response.status,200);
    assert.equal(response.headers.get("content-type"),"image/png");
    const png=Buffer.from(await response.arrayBuffer());
    assert.equal(png.readUInt32BE(16),2701);
    assert.equal(png.readUInt32BE(20),12);
    const output=join(root,ref.label+".png");
    await writeFile(output,png);
    await exec(python,["-I","-B","-c",[
      "from PIL import Image", "import sys",
      "a,b=[Image.open(p).convert('RGBA') for p in sys.argv[1:]]",
      "assert a.size==b.size and a.tobytes()==b.tobytes()",
    ].join("\n"),join(assets,ref.label),output],{windowsHide:true});
    const generated=generatedImageRecord({type:"event_msg",payload:{thread_id:uuid, type:"item_completed",
      item:{type:"Extension",kind:"image_gen.generation",status:"completed",generationId:uuid,result:source.toString("base64")}}},uuid);
    assert.deepEqual(generated.message[nativeGeneratedImageSlots][0].bytes,source);
  }
});
