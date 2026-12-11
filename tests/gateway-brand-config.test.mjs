import assert from "node:assert/strict";
import { existsSync } from "node:fs";
import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import { appReleases } from "../gateway/bff/app-releases.mjs";
import { loadBrandConfig } from "../gateway/shared/brand-config.mjs";

const REPO_ROOT = resolve(fileURLToPath(new URL("..", import.meta.url)));

async function makeTempRepo(t) {
  const dir = await mkdtemp(join(tmpdir(), "pocket-brand-config-"));
  t.after(async () => {
    await rm(dir, { recursive: true, force: true });
  });
  return dir;
}

test("loadBrandConfig loads OSS defaults from config/brand.json", async t => {
  const root = await makeTempRepo(t);
  await mkdir(join(root, "config"), { recursive: true });
  await writeFile(
    join(root, "config", "brand.json"),
    JSON.stringify({
      schemaVersion: 1,
      brandName: "Pocket Cove",
      brandNameZh: "Pocket Cove",
      brandShortZh: "Pocket Cove",
      androidPackageName: "com.pocketcove.app",
      androidDefaultVersionCode: 1,
      androidDefaultVersionName: "0.1.0",
      androidMinifyRelease: false,
    }),
  );

  const brand = loadBrandConfig({ repoRoot: root, env: {} });
  assert.equal(brand.schemaVersion, 1);
  assert.equal(brand.brandName, "Pocket Cove");
  assert.equal(brand.brandNameZh, "Pocket Cove");
  assert.equal(brand.brandShortZh, "Pocket Cove");
  assert.equal(brand.androidPackageName, "com.pocketcove.app");
  assert.equal(brand.androidDefaultVersionCode, 1);
  assert.equal(brand.androidDefaultVersionName, "0.1.0");
  assert.equal(brand.androidMinifyRelease, false);
});

test("loadBrandConfig overlays config/brand.internal.json unless POCKET_EXCLUDE_INTERNAL_BRAND=1", async t => {
  const root = await makeTempRepo(t);
  await mkdir(join(root, "config"), { recursive: true });
  await writeFile(
    join(root, "config", "brand.json"),
    JSON.stringify({
      schemaVersion: 1,
      brandName: "Pocket Cove",
      brandNameZh: "Pocket Cove",
      brandShortZh: "Pocket Cove",
      androidPackageName: "com.pocketcove.app",
      androidDefaultVersionCode: 1,
      androidDefaultVersionName: "0.1.0",
      androidMinifyRelease: false,
    }),
  );
  await writeFile(
    join(root, "config", "brand.internal.json"),
    JSON.stringify({
      brandName: "InternalBrand",
      brandNameZh: "InternalBrand",
      brandShortZh: "内测版",
      androidPackageName: "com.example.internalbrand",
      androidDefaultVersionCode: 42,
      androidDefaultVersionName: "1.0.42-dev",
      androidMinifyRelease: true,
    }),
  );

  const internalBrand = loadBrandConfig({ repoRoot: root, env: {} });
  assert.equal(internalBrand.brandName, "InternalBrand");
  assert.equal(internalBrand.brandShortZh, "内测版");
  assert.equal(internalBrand.androidPackageName, "com.example.internalbrand");
  assert.equal(internalBrand.androidDefaultVersionCode, 42);
  assert.equal(internalBrand.androidDefaultVersionName, "1.0.42-dev");
  assert.equal(internalBrand.androidMinifyRelease, true);

  const ossBrand = loadBrandConfig({ repoRoot: root, env: { POCKET_EXCLUDE_INTERNAL_BRAND: "1" } });
  assert.equal(ossBrand.brandName, "Pocket Cove");
  assert.equal(ossBrand.brandShortZh, "Pocket Cove");
  assert.equal(ossBrand.androidPackageName, "com.pocketcove.app");
  assert.equal(ossBrand.androidDefaultVersionCode, 1);
  assert.equal(ossBrand.androidMinifyRelease, false);
});

test("loadBrandConfig applies explicit POCKET_BRAND_FILE and brandFile overrides", async t => {
  const root = await makeTempRepo(t);
  await mkdir(join(root, "config"), { recursive: true });
  await writeFile(
    join(root, "config", "brand.json"),
    JSON.stringify({
      schemaVersion: 1,
      brandName: "Pocket Cove",
      androidPackageName: "com.pocketcove.app",
    }),
  );
  await writeFile(
    join(root, "config", "brand.internal.json"),
    JSON.stringify({
      brandName: "InternalBrand",
      androidPackageName: "com.example.internalbrand",
    }),
  );
  const customPath = join(root, "config", "fork-brand.json");
  await writeFile(
    customPath,
    JSON.stringify({
      brandName: "My Fork",
      brandNameZh: "我的分支",
      brandShortZh: "分支",
      androidPackageName: "org.myfork.pocket",
    }),
  );

  const fromEnv = loadBrandConfig({ repoRoot: root, env: { POCKET_BRAND_FILE: "config/fork-brand.json" } });
  assert.equal(fromEnv.brandName, "My Fork");
  assert.equal(fromEnv.brandNameZh, "我的分支");
  assert.equal(fromEnv.brandShortZh, "分支");
  assert.equal(fromEnv.androidPackageName, "org.myfork.pocket");

  const fromArg = loadBrandConfig({ repoRoot: root, env: {}, brandFile: customPath });
  assert.equal(fromArg.androidPackageName, "org.myfork.pocket");

  assert.throws(
    () => loadBrandConfig({ repoRoot: root, env: { POCKET_BRAND_FILE: "config/does-not-exist.json" } }),
    /Brand config file not found/,
  );
});

test("loadBrandConfig falls back safely to gateway/contracts/app-release.json when config/brand.json is absent", async t => {
  const root = await makeTempRepo(t);
  await mkdir(join(root, "gateway", "contracts"), { recursive: true });
  await writeFile(
    join(root, "gateway", "contracts", "app-release.json"),
    JSON.stringify({ packageName: "org.standalone.custom" }),
  );

  const standalone = loadBrandConfig({ repoRoot: root, env: {} });
  assert.equal(standalone.brandName, "Pocket Cove");
  assert.equal(standalone.androidPackageName, "org.standalone.custom");

  const bareRoot = await makeTempRepo(t);
  const bare = loadBrandConfig({ repoRoot: bareRoot, env: {} });
  assert.equal(bare.brandName, "Pocket Cove");
  assert.equal(bare.androidPackageName, "com.pocketcove.app");
});

test("live repo brand config and appReleases respect internal vs excluded OSS mode", async t => {
  const ossBrand = loadBrandConfig({ repoRoot: REPO_ROOT, env: { POCKET_EXCLUDE_INTERNAL_BRAND: "1" } });
  assert.equal(ossBrand.brandName, "Pocket Cove");
  assert.equal(ossBrand.brandShortZh, "Pocket Cove");
  assert.equal(ossBrand.androidPackageName, "com.pocketcove.app");

  const activeBrand = loadBrandConfig({ repoRoot: REPO_ROOT, env: {} });
  const hasInternal = existsSync(join(REPO_ROOT, "config", "brand.internal.json"));
  assert.equal(
    activeBrand.androidPackageName,
    hasInternal ? "com.lumi.agentpocket" : "com.pocketcove.app",
  );

  const relDir = await makeTempRepo(t);
  const manifestRecord = {
    packageName: activeBrand.androidPackageName,
    versionName: "1.0.0",
    versionCode: 10,
    bytes: 128,
    sha256: "a".repeat(64),
    signerSha256: "b".repeat(64),
    publishedAt: "2026-12-11T00:00:00Z",
  };
  await writeFile(join(relDir, "current.json"), JSON.stringify(manifestRecord));
  const channel = appReleases(relDir, { brandOptions: { repoRoot: REPO_ROOT, env: {} } });
  t.after(channel.close);
  const result = await channel.manifest();
  assert.equal(result.packageName, activeBrand.androidPackageName);
});
