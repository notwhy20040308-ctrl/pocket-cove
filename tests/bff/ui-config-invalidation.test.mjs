import assert from "node:assert/strict";
import { EventEmitter, once } from "node:events";
import fs from "node:fs";
import files, { mkdir, rename, writeFile } from "node:fs/promises";
import { syncBuiltinESMExports } from "node:module";
import { join } from "node:path";
import { test } from "node:test";
import { setTimeout as delay } from "node:timers/promises";
import { appReleases } from "../../gateway/bff/app-releases.mjs";
import { loadBrandConfig } from "../../gateway/shared/brand-config.mjs";
import { fixture, fixtureDirectory, id, path, subscribe } from "../e2e/gateway/fixture.mjs";

const expectedPackageName = loadBrandConfig().androidPackageName;
const envelope = value => ({ payload: Buffer.from(JSON.stringify(value)).toString("base64url"), signature: "fixture" });
function config(channel, revision) {
  const grant = { channel, packageName: expectedPackageName };
  return { schema: 1, channel, revision, grant: envelope(grant), config: envelope({ ...grant, revision }) };
}

async function publish(directory, value) {
  await writeFile(join(directory, "next.json"), JSON.stringify(value));
  await rename(join(directory, "next.json"), join(directory, "ui-config.json"));
}

async function nextConfig(connection) {
  let timer;
  try {
    return (await Promise.race([connection.next("uiConfig"), new Promise((_, reject) => {
      timer = setTimeout(() => reject(new Error("UI config did not wake the existing stream")), 1400);
    })])).data;
  } finally { clearTimeout(timer); }
}

test("an idle session gets successive atomic UI replacements for both URL forms before the next poll", async t => {
  const f = await fixture(t);
  await f.close();
  const stable = join(f.root, "releases"), dev = join(stable, "dev");
  await mkdir(stable);
  await publish(stable, config("stable", 1));
  await f.start({ appReleaseDirectory: stable, streamWindowMs: 20000 });
  const route = path("codex:" + id, "stream");
  const existing = await subscribe(f.fetcher, route);
  t.after(existing.close);
  assert.deepEqual(await nextConfig(existing), config("stable", 1));
  const preview = await subscribe(f.fetcher, route + "?channel=dev");
  t.after(preview.close);
  assert.deepEqual(await nextConfig(preview), config("stable", 1));
  await mkdir(dev);
  await publish(dev, config("dev", 2));
  for (const revision of [2, 3]) {
    await publish(stable, config("stable", revision));
    assert.deepEqual(await nextConfig(existing), config("stable", revision));
    assert.deepEqual(await nextConfig(preview), config("stable", revision));
  }
});

test("clients share the idle UI file read and release their directory watch on disconnect or gateway close",
  { timeout: 7000 }, async t => {
    const directory = await fixtureDirectory("ui-watch-");
    const release = { packageName: expectedPackageName, versionName: "1", versionCode: 1, bytes: 3,
      sha256: "a".repeat(64), signerSha256: "b".repeat(64), publishedAt: "2026-12-01T00:00:00Z" };
    await writeFile(join(directory, "current.json"), JSON.stringify(release));
    await publish(directory, config("stable", 1));
    const read = files.readFile, watch = fs.watch;
    let reads = 0;
    const watchers = [];
    t.mock.method(files, "readFile", (file, ...args) => {
      if (file === join(directory, "ui-config.json")) reads++;
      return read(file, ...args);
    });
    t.mock.method(fs, "watch", (file, ...args) => {
      const watcher = watch(file, ...args);
      if (file === directory) watchers.push(watcher);
      return watcher;
    });
    syncBuiltinESMExports();
    t.after(() => { t.mock.restoreAll(); syncBuiltinESMExports(); });
    const channel = appReleases(directory);
    t.after(channel.close);
    let leave, leaveSecond;
    const first = new Promise(resolve => { leave = channel.subscribeUiConfig(resolve); });
    const second = new Promise(resolve => { leaveSecond = channel.subscribeUiConfig(resolve); });
    assert.deepEqual(await Promise.all([first, second]), [config("stable", 1), config("stable", 1)]);
    assert.equal((await channel.announcement()).uiConfig.revision, 1);
    leave();
    await delay(2050);
    assert.equal((await channel.announcement()).uiConfig.revision, 1);
    assert.equal(reads, 1);
    assert.equal(watchers.length, 1);
    const closed = once(watchers[0], "close");
    leaveSecond();
    await closed;
    await publish(directory, config("stable", 2));
    const reconnected = await new Promise(resolve => channel.subscribeUiConfig(resolve));
    assert.deepEqual(reconnected, config("stable", 2));
    const shutdown = once(watchers[1], "close");
    channel.close();
    await shutdown;
  });

test("UI cache retries sharing violations and keeps the last valid snapshot during a failed refresh", { timeout: 4000 }, async t => {
  const directory = await fixtureDirectory("ui-retry-");
  const release = { packageName: expectedPackageName, versionName: "1", versionCode: 1, bytes: 3,
    sha256: "a".repeat(64), signerSha256: "b".repeat(64), publishedAt: "2026-12-01T00:00:00Z" };
  await writeFile(join(directory, "current.json"), JSON.stringify(release));
  let revision = 1;
  let failures = 0;
  let reads = 0;
  let refreshStarted;
  const change = mockRefresh(t, directory, () => {
    refreshStarted?.resolve();
    reads++;
    if (failures-- > 0) throw Object.assign(new Error("sharing violation"), { code: "EBUSY" });
    return config("stable", revision);
  });
  const channel = appReleases(directory);
  t.after(channel.close);
  const snapshots = new EventEmitter();
  const initial = once(snapshots, "snapshot");
  channel.subscribeUiConfig(value => snapshots.emit("snapshot", value));
  assert.deepEqual(await initial, [config("stable", 1)]);

  failures = 20;
  refreshStarted = Promise.withResolvers();
  change();
  await refreshStarted.promise;
  let disconnect;
  const retained = await new Promise(resolve => { disconnect = channel.subscribeUiConfig(resolve); });
  disconnect();
  assert.deepEqual(retained, config("stable", 1));
  assert.ok(reads > 2 && reads < 21, `refresh total reads: ${reads}`);
  assert.equal((await channel.announcement()).uiConfig.revision, 1);

  revision = 2;
  failures = 1;
  const recovered = once(snapshots, "snapshot");
  change();
  assert.deepEqual(await recovered, [config("stable", 2)]);
});

test("a superseded refresh cannot overwrite a newer snapshot or revive a disconnected subscriber", { timeout: 4000 }, async t => {
  const directory = await fixtureDirectory("ui-refresh-race-");
  let readConfig = () => config("stable", 1);
  const change = mockRefresh(t, directory, () => readConfig());
  const channel = appReleases(directory);
  t.after(channel.close);
  const snapshots = new EventEmitter();
  const events = [];
  const listener = value => {
    events.push(value.revision);
    snapshots.emit("snapshot", value);
  };
  const initial = once(snapshots, "snapshot");
  const disconnect = channel.subscribeUiConfig(listener);
  assert.deepEqual(await initial, [config("stable", 1)]);

  const started = Promise.withResolvers();
  const slow = Promise.withResolvers();
  readConfig = () => {
    started.resolve();
    return slow.promise;
  };
  change();
  await started.promise;
  readConfig = () => config("stable", 3);
  const newest = once(snapshots, "snapshot");
  change();
  assert.deepEqual(await newest, [config("stable", 3)]);

  slow.resolve(config("stable", 2));
  const rejectedRefresh = Promise.withResolvers();
  readConfig = () => {
    rejectedRefresh.resolve();
    return config("dev", 4);
  };
  change();
  await rejectedRefresh.promise;
  assert.deepEqual(await new Promise(resolve => channel.subscribeUiConfig(resolve)), config("stable", 3));
  assert.deepEqual(events, [1, 3]);
  assert.equal(await channel.uiConfig(), undefined);

  channel.close();
  readConfig = () => config("stable", 5);
  const reconnected = once(snapshots, "snapshot");
  channel.subscribeUiConfig(listener);
  disconnect();
  assert.deepEqual(await reconnected, [config("stable", 5)]);
});

test("watch reattachment replaces pending retries and debounce does not keep Node running", async t => {
  const directory = await fixtureDirectory("ui-watch-retry-");
  await publish(directory, config("stable", 1));
  const watcher = Object.assign(new EventEmitter(), { close() {} });
  let onChange;
  let watchAttempts = 0;
  t.mock.method(fs, "watch", (_file, _options, callback) => {
    if (++watchAttempts > 1) throw Object.assign(new Error("watch failed"), { code: "EBUSY" });
    onChange = callback;
    return watcher;
  });
  const pending = new Map();
  const startTimer = globalThis.setTimeout, stopTimer = globalThis.clearTimeout;
  t.mock.method(globalThis, "setTimeout", (callback, ms, ...args) => {
    const timer = startTimer(callback, ms, ...args);
    if (ms === 15 || ms === 2000) pending.set(timer, ms);
    return timer;
  });
  t.mock.method(globalThis, "clearTimeout", timer => {
    pending.delete(timer);
    stopTimer(timer);
  });
  syncBuiltinESMExports();
  t.after(() => { t.mock.restoreAll(); syncBuiltinESMExports(); });
  const channel = appReleases(directory);
  t.after(channel.close);
  await new Promise(resolve => channel.subscribeUiConfig(resolve));

  onChange("rename", "ui-config.json");
  watcher.emit("error", new Error("watch dropped"));
  watcher.emit("error", new Error("queued watch error"));
  assert.deepEqual([...pending.values()].sort(), [15, 2000]);
  assert.ok([...pending.keys()].every(timer => !timer.hasRef()));
  channel.close();
  assert.equal(pending.size, 0);
});

test("appReleases.manifest forwards release notes when present and omits empty notes", async t => {
  const directory = await fixtureDirectory("app-release-notes-");
  const baseRecord = {
    packageName: expectedPackageName,
    versionName: "1.0.392",
    versionCode: 411,
    bytes: 1024,
    sha256: "a".repeat(64),
    signerSha256: "b".repeat(64),
    publishedAt: "2026-12-09T07:00:00Z",
    notes: "版本记录与本地关闭服务页\n• 内置更新日志",
  };
  await writeFile(join(directory, "current.json"), JSON.stringify(baseRecord));
  const channel = appReleases(directory);
  t.after(channel.close);

  const withNotes = await channel.manifest();
  assert.equal(withNotes.notes, baseRecord.notes);

  await writeFile(join(directory, "current.json"), JSON.stringify({ ...baseRecord, notes: "   " }));
  const withoutNotes = await channel.manifest();
  assert.equal("notes" in withoutNotes, false);
});

function mockRefresh(t, directory, readConfig) {
  const read = files.readFile;
  let onChange;
  // Keep a ref'd handle alive while fs.watch is mocked so Node 22's event loop does not exit
  // while awaiting watchUiConfig's intentionally unref'd debounce/retry timers.
  const keepAlive = setInterval(() => {}, 1000);
  t.mock.method(files, "readFile", async (file, ...args) => {
    if (file === join(directory, "ui-config.json")) return JSON.stringify(await readConfig());
    return read(file, ...args);
  });
  t.mock.method(fs, "watch", (_file, _options, callback) => {
    onChange = callback;
    return Object.assign(new EventEmitter(), { close() {} });
  });
  syncBuiltinESMExports();
  t.after(() => {
    clearInterval(keepAlive);
    t.mock.restoreAll();
    syncBuiltinESMExports();
  });
  return () => onChange("rename", "ui-config.json");
}
