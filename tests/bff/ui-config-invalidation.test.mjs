import assert from "node:assert/strict";
import { once } from "node:events";
import fs from "node:fs";
import files, { mkdir, rename, writeFile } from "node:fs/promises";
import { syncBuiltinESMExports } from "node:module";
import { join } from "node:path";
import { test } from "node:test";
import { setTimeout as delay } from "node:timers/promises";
import { appReleases } from "../../gateway/bff/app-releases.mjs";
import { fixture, fixtureDirectory, id, path, subscribe } from "../e2e/gateway/fixture.mjs";

const envelope = value => ({ payload: Buffer.from(JSON.stringify(value)).toString("base64url"), signature: "fixture" });
function config(channel, revision) {
  const grant = { channel, packageName: "com.pocketcove.app" };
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
    const release = { packageName: "com.pocketcove.app", versionName: "1", versionCode: 1, bytes: 3,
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

test("appReleases.manifest forwards release notes when present and omits empty notes", async t => {
  const directory = await fixtureDirectory("app-release-notes-");
  const baseRecord = {
    packageName: "com.pocketcove.app",
    versionName: "1.0.392",
    versionCode: 411,
    bytes: 1024,
    sha256: "a".repeat(64),
    signerSha256: "b".repeat(64),
    publishedAt: "2026-12-09T07:00:00Z",
    notes: "版本记录与本地关闭服务页\n• 内置更新日志",
  };
  await writeFile(join(directory, "current.json"), JSON.stringify(baseRecord));
  const channel = appReleases(directory, "com.pocketcove.app");
  t.after(channel.close);

  const withNotes = await channel.manifest();
  assert.equal(withNotes.notes, baseRecord.notes);

  await writeFile(join(directory, "current.json"), JSON.stringify({ ...baseRecord, notes: "   " }));
  const withoutNotes = await channel.manifest();
  assert.equal("notes" in withoutNotes, false);
});
