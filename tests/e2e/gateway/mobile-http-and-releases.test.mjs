import { platformDirectory } from "../../../gateway/adapters/index.mjs";
import { loadBrandConfig } from "../../../gateway/shared/brand-config.mjs";
const expectedPackageName = loadBrandConfig().androidPackageName;
import { strict as assert } from "node:assert";
import { createHash } from "node:crypto";
import { appendFile, mkdir, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { test } from "node:test";
import { createAgentControl } from "../../../gateway/create-agent-control.mjs";
import { permitted as relayPermitted } from "../../../gateway/contracts/mobile-routes.mjs";
import { existsSync } from "node:fs";
const relayFixture = new URL("../../internal/relay/signed-relay-fixture.mjs", import.meta.url);
const relayEntry = new URL("../../../relay/protocol.mjs", import.meta.url);
import { id, agId, at, key, path, row, jsonl, fixture, subscribe } from "./fixture.mjs";

test("authentication, summaries, paging and truncation on real file and DB boundaries", async (t) => {
  const f=await fixture(t);
  assert.equal((await fetch(f.url()+"/api/health")).status,401);
  assert.equal((await fetch(f.url()+"/api/agents/sessions")).status,401);
  const health=await (await f.fetcher("/api/health")).json();
  assert.equal(health.app,"agent-pocket-gateway");
  assert(Object.values(health.adapters).every((value)=>value.ready));
  const list=await (await f.fetcher("/api/agents/sessions")).json();
  assert.deepEqual(new Set(list.sessions.map((item)=>item.agent)),new Set(["codex", "antigravity", ...(platformDirectory.declaration("lumi") ? ["lumi"] : [])]));
  assert(list.sessions.every((item)=>item.preview.length<=120 && !("messages" in item)));
  const name="codex:"+id;
  const first=await (await f.fetcher(path(name))).json();
  assert.deepEqual(first.messages.map((item)=>item.id),Array.from({length:20},(_,i)=>"m"+(i+7)));
  assert.equal(first.messages.at(-1).text.length,12000);
  assert.equal(first.messages.at(-1).truncated,true);
  const old=await (await f.fetcher(path(name)+"?before="+first.nextBefore)).json();
  assert.deepEqual(old.messages.map((item)=>item.id),Array.from({length:7},(_,i)=>"m"+i));
  assert.equal(old.nextBefore,null);
  assert.equal((await f.fetcher(path("antigravity:"+agId)+"?before="+first.nextBefore)).status,400);
  const ag=await (await f.fetcher(path("antigravity:"+agId))).json();
  assert.deepEqual(ag.messages.map((item)=>item.role),["user","assistant"]);
  assert.equal(ag.session.writable,false);
  if (platformDirectory.declaration("lumi")) {
    const l=await (await f.fetcher(path("lumi:main")+"?limit=1")).json();
    assert.deepEqual(l.messages.map((item)=>item.id),["l2"]);
    const earlier=await (await f.fetcher(path("lumi:main")+"?before="+l.nextBefore)).json();
    assert.deepEqual(earlier.messages.map((item)=>item.id),["l1"]);
  }
});

test("standalone control reads, sends, confirms, and streams with mobile and project config present", { timeout: 12000 }, async t => {
  const f = await fixture(t, { appReleaseDirectory: "unread-releases", apmConnectionFile: "unread-project" }, createAgentControl);
  const session = "codex:" + id;
  const health = await (await f.fetcher("/api/health")).json();
  assert.equal(Object.hasOwn(health.adapters, "fridge"), false);
  for (const route of ["/api/timeline", "/api/timeline?view=notifications", "/api/app/updates/current", "/api/app/ui-config", "/api/ext/fridge/v1/snapshot", path(session,"shared-changes")]) {
    assert.equal((await f.fetcher(route)).status, 404, route);
  }
  const sessions = await (await f.fetcher("/api/agents/sessions")).json();
  assert(sessions.sessions.some(row => row.id === session));
  const first = await (await f.fetcher(path(session))).json();
  assert(first.messages.length > 0);
  const s = await subscribe(f.fetcher,path(session,"stream"),first.latestEventId);
  t.after(s.close);
  await s.next("status");
  await appendFile(f.codexLog,jsonl([row("assistant","standalone update","standalone-frame",30)]));
  assert.equal((await s.next("message")).data.id,"standalone-frame");
  s.close();
  assert.equal((await f.send(session,"standalone dispatch","direct-standalone-fixture")).status,202);
  const receipt = await f.fetcher("/api/operations/direct-standalone-fixture");
  assert.equal(receipt.status,200);
  assert.equal((await receipt.json()).sessionId, session);
});

test("mobile composition still exposes releases, UI config and their SSE events", { timeout: 12000 }, async t => {
  const f = await fixture(t);
  await f.close();
  const snapshots = join(f.root, "app-releases");
  await mkdir(snapshots);
  const version = {
    packageName: expectedPackageName, versionName: "fixture", versionCode: 99, bytes: 3,
    sha256: "a".repeat(64), signerSha256: "b".repeat(64), publishedAt: at(1),
  };
  const ui = { schema: 1, revision: 7, grant: {payload:"x", signature:"y"}, config: {payload:"x", signature:"z"} };
  await Promise.all([
    writeFile(join(snapshots, "current.json"), JSON.stringify(version)),
    writeFile(join(snapshots, "99.json"), JSON.stringify(version)),
    writeFile(join(snapshots, "99.apk"), "apk"),
    writeFile(join(snapshots, "ui-config.json"), JSON.stringify(ui)),
  ]);
  await f.start({ appReleaseDirectory: snapshots });
  const current = await (await f.fetcher("/api/app/updates/current")).json();
  assert.equal(current.versionCode, 99);
  assert.equal(current.uiConfig.revision, 7);
  assert.equal((await f.fetcher(current.downloadPath, {method:"HEAD"})).status, 200);
  const s = await subscribe(f.fetcher, path("codex:"+id,"stream"));
  t.after(s.close);
  await s.next("status");
  assert.equal((await s.next("appUpdate")).data.versionCode, 99);
  assert.equal((await s.next("uiConfig")).data.revision, 7);
  const configPath = "/api/app/ui-config";
  const first = await f.fetcher(configPath);
  assert.equal(first.status, 200);
  assert.deepEqual((await first.json()).config, ui.config);
  const tag = first.headers.get("etag");
  assert.ok(tag, "UI config should support conditional reads");
  const headers = { "If-None-Match": tag };
  const cached = await f.fetcher(configPath, { headers });
  assert.equal(cached.status, 304);
  assert.equal(cached.headers.get("etag"), tag);
  assert.equal((await cached.arrayBuffer()).byteLength, 0);
  await writeFile(join(snapshots, "ui-config.json"), JSON.stringify({ ...ui, revision: 8 }));
  const updated = await f.fetcher(configPath, { headers });
  assert.equal(updated.status, 200);
  assert.notEqual(updated.headers.get("etag"), tag);
  assert.equal((await updated.json()).revision, 8);
});

test("both theme URL forms return the stable object's exact bounded bytes", async t => {
  const f = await fixture(t);
  await f.close();
  const releases = join(f.root, "theme-test");
  const objects = join(releases, "themes", "objects");
  await mkdir(objects, {recursive:true});
  const bytes = Buffer.from(
    JSON.stringify({ schemaVersion: 1, id: "fixture-theme", version: "1.0.0", label: "Fixture Theme" }, null, 2) + "\n",
    "utf8",
  );
  const hash = createHash("sha256").update(bytes).digest("hex");
  const object = join(objects, hash + ".json");
  await writeFile(object, bytes);
  await f.start({appReleaseDirectory:releases});
  const route = "/api/app/themes/" + hash + ".json", dev = route+"?channel=dev";
  const response = await f.fetcher(dev);
  assert.equal(response.status,200);
  assert.equal(response.headers.get("content-type"),"application/json; charset=utf-8");
  assert.equal(Number(response.headers.get("content-length")),bytes.length);
  assert.deepEqual(Buffer.from(await response.arrayBuffer()),bytes);
  const etag = response.headers.get("etag");
  assert.equal(etag,'"'+hash+'"');
  const same = await f.fetcher(dev,{headers:{"If-None-Match":etag}});
  assert.equal(same.status,304);
  assert.equal((await same.arrayBuffer()).byteLength,0);
  assert.equal((await fetch(f.url()+dev)).status,401);
  assert.deepEqual(Buffer.from(await (await f.fetcher(route)).arrayBuffer()), bytes);
  for (const target of [route+"?channel=dev&x=1", dev.replace(hash,hash.toUpperCase())])
    assert.equal((await f.fetcher(target)).status,404);
  assert.equal(relayPermitted("GET",dev),true);
  assert.equal(relayPermitted("GET",route),true);
  assert.equal(relayPermitted("POST",dev),false);
  assert.equal(relayPermitted("GET",route+"?channel=dev&x=1"),false);
  for (const replacement of [Buffer.alloc(bytes.length, 32), Buffer.alloc(65537, 32)]) {
    await writeFile(object,replacement);
    assert.equal((await f.fetcher(dev,{headers:{"If-None-Match":etag}})).status,503);
  }
});

test("legacy release URLs resolve to stable manifests, APKs, deltas and SSE events", async t => {
  const f = await fixture(t);
  await f.close();
  const root = join(f.root, "paired-releases");
  const dev = join(root, "dev");
  await mkdir(dev, { recursive: true });
  const stableHash = "d".repeat(64), devHash = "e".repeat(64);
  const apk = { packageName: expectedPackageName, versionCode: 99, versionName: "99", publishedAt: at(1),
    signerSha256: "a".repeat(64), sha256: "b".repeat(64), bytes: 3, deltas: [{ sha256: stableHash, bytes: 2 }] };
  const envelope = value => ({ payload: Buffer.from(JSON.stringify(value)).toString("base64url"), signature: "fixture" });
  const config = (channel, revision) => {
    const scope = { channel, packageName: apk.packageName };
    return { schema: 1, channel, revision, grant: envelope(scope), config: envelope({ ...scope, revision }) };
  };
  const stableUi = config("stable", 2);
  const devUi = config("dev", 7);
  const devApk = { ...apk, versionCode: 100, channel: "dev", sha256: "c".repeat(64), deltas: [{ sha256: devHash, bytes: 2 }] };
  devApk.signedUpdate = { grant: devUi.grant, release: envelope({ ...devApk, downloadPath: "/api/app/updates/100/apk?channel=dev" }) };
  for (const [dir, record, ui, bytes, delta] of [[root, apk, stableUi, "rel", "rx"], [dev, devApk, devUi, "dev", "dx"]]) {
    const version = record.versionCode;
    await writeFile(join(dir, "current.json"), JSON.stringify(record));
    await writeFile(join(dir, version + ".json"), JSON.stringify(record));
    await writeFile(join(dir, "ui-config.json"), JSON.stringify(ui));
    await writeFile(join(dir, version + ".apk"), bytes);
    await writeFile(join(dir, version + "." + record.deltas[0].sha256 + ".bsdiff"), delta);
  }
  await f.start({ appReleaseDirectory: root });
  const current = "/api/app/updates/current", configPath = "/api/app/ui-config", query = "?channel=dev";
  const apkPath = "/api/app/updates/99/apk", deltaPath = "/api/app/updates/99/delta/" + stableHash;
  for (const target of [current, configPath, apkPath, deltaPath]) {
    const canonical = await f.fetcher(target);
    const alias = await f.fetcher(target + query);
    assert.equal(canonical.status, 200);
    assert.equal(alias.status, 200);
    assert.deepEqual(Buffer.from(await alias.arrayBuffer()), Buffer.from(await canonical.arrayBuffer()));
    const tag = canonical.headers.get("etag");
    assert.ok(tag);
    assert.equal(alias.headers.get("etag"), tag);
    assert.equal((await f.fetcher(target + query, { headers: { "If-None-Match": tag } })).status, 304);
    assert.equal((await fetch(f.url() + target + query)).status, 401);
    assert.equal((await f.fetcher(target + "?channel=typo")).status, 400);
  }
  const manifest = await (await f.fetcher(current + query)).json();
  assert.equal(manifest.channel, "stable");
  assert.equal(manifest.versionCode, 99);
  assert.equal(manifest.downloadPath, apkPath);
  assert.deepEqual(manifest.uiConfig, stableUi);
  const head = await f.fetcher(apkPath + query, { method: "HEAD" });
  assert.equal(head.status, 200);
  const range = await f.fetcher(apkPath + query, { headers: { "If-Range": head.headers.get("etag"), Range: "bytes=1-" } });
  assert.equal(range.status, 206);
  assert.equal(await range.text(), "el");
  assert.equal(await (await f.fetcher(deltaPath + query)).text(), "rx");
  for (const target of ["/api/app/updates/100/apk", "/api/app/updates/100/delta/" + devHash])
    assert.equal((await f.fetcher(target + query)).status, 404);
  const stream = await subscribe(f.fetcher, path("codex:" + id, "stream") + query);
  t.after(stream.close);
  await stream.next("status");
  const announcement = (await stream.next("appUpdate")).data;
  assert.equal(announcement.versionCode, 99);
  assert.equal(announcement.downloadPath, apkPath);
  assert.deepEqual((await stream.next("uiConfig")).data, stableUi);
  stream.close();

  if (!existsSync(relayFixture) || !existsSync(relayEntry)) return;
  const { signedRelay } = await import(relayFixture);
  const phone = await signedRelay(t, f.root, Number(new URL(f.url()).port), key);
  const relayed = await phone(current + query);
  assert.equal(relayed.status, 200);
  assert.deepEqual(await relayed.json(), manifest);
  for (const [target, bytes] of [[apkPath, "rel"], [deltaPath, "rx"]]) {
    const response = await phone(target + query);
    assert.equal(response.status, 200);
    assert.equal(await response.text(), bytes);
  }
});
