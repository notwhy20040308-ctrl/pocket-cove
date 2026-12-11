import { existsSync, readFileSync } from "node:fs";
import { isAbsolute, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const DEFAULT_REPO_ROOT = resolve(fileURLToPath(new URL("../..", import.meta.url)));
const DEFAULT_APP_RELEASE_FILE = fileURLToPath(new URL("../contracts/app-release.json", import.meta.url));

const DEFAULT_BRAND_CONFIG = Object.freeze({
  schemaVersion: 1,
  brandName: "Pocket Cove",
  brandNameZh: "Pocket Cove",
  brandShortZh: "Pocket Cove",
  androidPackageName: "com.pocketcove.app",
  androidDefaultVersionCode: 1,
  androidDefaultVersionName: "0.1.0",
  androidMinifyRelease: false,
});

function readJsonObject(filePath, required = false) {
  if (!existsSync(filePath)) {
    if (required) {
      throw new Error(`Brand config file not found: ${filePath}`);
    }
    return undefined;
  }
  const parsed = JSON.parse(readFileSync(filePath, "utf8"));
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    throw new Error(`Brand config must be a JSON object: ${filePath}`);
  }
  return parsed;
}

function nonBlankString(value) {
  if (typeof value !== "string") return undefined;
  const trimmed = value.trim();
  return trimmed.length > 0 ? trimmed : undefined;
}

function positiveInteger(value) {
  return typeof value === "number" && Number.isSafeInteger(value) && value > 0 ? value : undefined;
}

function readStandaloneAppReleasePackage(repoRoot) {
  const candidates = [
    join(repoRoot, "gateway", "contracts", "app-release.json"),
    DEFAULT_APP_RELEASE_FILE,
  ];
  for (const candidate of candidates) {
    try {
      const parsed = readJsonObject(candidate, false);
      const pkg = nonBlankString(parsed?.packageName);
      if (pkg) return pkg;
    } catch {
      // Ignore invalid fallback contract and continue to built-in OSS defaults.
    }
  }
  return undefined;
}

function resolveBrandFilePath(repoRoot, rawPath) {
  return isAbsolute(rawPath) ? rawPath : resolve(repoRoot, rawPath);
}

/**
 * Loads the active brand configuration by layering:
 * 1. Built-in OSS defaults (or standalone `gateway/contracts/app-release.json` when `config/brand.json` is absent)
 * 2. `<repoRoot>/config/brand.json` (when present)
 * 3. `<repoRoot>/config/brand.internal.json` (when present and `env.POCKET_EXCLUDE_INTERNAL_BRAND !== "1"`)
 * 4. Explicit `brandFile` or `env.POCKET_BRAND_FILE` override (when specified)
 */
export function loadBrandConfig({ repoRoot = DEFAULT_REPO_ROOT, env = process.env, brandFile } = {}) {
  const root = resolve(repoRoot);
  const merged = { ...DEFAULT_BRAND_CONFIG };

  const basePath = join(root, "config", "brand.json");
  const baseConfig = readJsonObject(basePath, false);
  if (baseConfig) {
    Object.assign(merged, baseConfig);
  } else {
    const standalonePkg = readStandaloneAppReleasePackage(root);
    if (standalonePkg) {
      merged.androidPackageName = standalonePkg;
    }
  }

  const excludeFlag = String(env?.POCKET_EXCLUDE_INTERNAL_BRAND ?? "").trim().toLowerCase();
  const excludeInternal = excludeFlag === "1" || excludeFlag === "true";
  if (!excludeInternal) {
    const internalConfig = readJsonObject(join(root, "config", "brand.internal.json"), false);
    if (internalConfig) {
      Object.assign(merged, internalConfig);
    }
  }

  const explicitBrandPath = nonBlankString(brandFile) ?? nonBlankString(env?.POCKET_BRAND_FILE);
  if (explicitBrandPath) {
    const customConfig = readJsonObject(resolveBrandFilePath(root, explicitBrandPath), true);
    Object.assign(merged, customConfig);
  }

  const brandName = nonBlankString(merged.brandName) ?? DEFAULT_BRAND_CONFIG.brandName;
  const brandNameZh = nonBlankString(merged.brandNameZh) ?? brandName;
  const brandShortZh = nonBlankString(merged.brandShortZh) ?? brandNameZh;
  const androidPackageName = nonBlankString(merged.androidPackageName) ?? DEFAULT_BRAND_CONFIG.androidPackageName;
  const androidDefaultVersionCode = positiveInteger(merged.androidDefaultVersionCode)
    ?? DEFAULT_BRAND_CONFIG.androidDefaultVersionCode;
  const androidDefaultVersionName = nonBlankString(merged.androidDefaultVersionName)
    ?? DEFAULT_BRAND_CONFIG.androidDefaultVersionName;
  const androidMinifyRelease = typeof merged.androidMinifyRelease === "boolean"
    ? merged.androidMinifyRelease
    : DEFAULT_BRAND_CONFIG.androidMinifyRelease;

  return {
    ...merged,
    schemaVersion: positiveInteger(merged.schemaVersion) ?? DEFAULT_BRAND_CONFIG.schemaVersion,
    brandName,
    brandNameZh,
    brandShortZh,
    androidPackageName,
    androidDefaultVersionCode,
    androidDefaultVersionName,
    androidMinifyRelease,
  };
}
