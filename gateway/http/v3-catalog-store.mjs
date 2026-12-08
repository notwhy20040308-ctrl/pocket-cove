import crypto from "node:crypto";
import { EventEmitter } from "node:events";
import fs from "node:fs";
import path from "node:path";

const ID_RE = /^[a-z0-9][a-z0-9._-]{0,63}$/;
const MAX_GLSL_BYTES = 64 * 1024;
const MAX_JSON_BYTES = 256 * 1024;

function readUtf8Safe(filePath, maxBytes) {
  try {
    const stat = fs.statSync(filePath);
    if (!stat.isFile() || stat.size <= 0 || stat.size > maxBytes) return null;
    return fs.readFileSync(filePath, "utf8");
  } catch {
    return null;
  }
}

function readJsonSafe(filePath, maxBytes = MAX_JSON_BYTES) {
  const raw = readUtf8Safe(filePath, maxBytes);
  if (!raw) return null;
  try {
    const parsed = JSON.parse(raw);
    return parsed && typeof parsed === "object" && !Array.isArray(parsed) ? parsed : null;
  } catch {
    return null;
  }
}

function readGlsl300Safe(filePath) {
  const raw = readUtf8Safe(filePath, MAX_GLSL_BYTES);
  if (!raw) return null;
  const trimmed = raw.trim();
  if (!trimmed || trimmed.includes("\u0000")) return null;
  if (!trimmed.startsWith("#version 300 es")) return null;
  if (!trimmed.includes("void main(") && !trimmed.includes("void main (")) return null;
  return trimmed;
}

/**
 * Scans `<rootDir>/themes/<id>/{theme.json,backdrop.frag,surface.frag}` and
 * `<rootDir>/blocks/<slot>.div.json` into a single deterministic v3 catalog snapshot.
 *
 * Adding, editing, or deleting a theme folder or DivKit block JSON on PC updates the
 * catalog immediately without rebuilding or reinstalling any APK.
 */
export function scanV3Catalog(rootDir) {
  const themes = [];
  const blocks = [];

  const themesDir = path.join(rootDir, "themes");
  if (fs.existsSync(themesDir)) {
    const entries = fs.readdirSync(themesDir, { withFileTypes: true })
      .filter((d) => d.isDirectory())
      .sort((a, b) => a.name.localeCompare(b.name));
    for (const dir of entries) {
      const folder = path.join(themesDir, dir.name);
      const meta = readJsonSafe(path.join(folder, "theme.json"));
      if (!meta) continue;
      const id = String(meta.id || dir.name).trim().toLowerCase();
      if (!ID_RE.test(id)) continue;
      const backdropFrag = readGlsl300Safe(path.join(folder, "backdrop.frag"));
      const surfaceFrag = readGlsl300Safe(path.join(folder, "surface.frag"));
      themes.push({
        schemaVersion: 3,
        id,
        displayName: String(meta.displayName || meta.name || id).trim().slice(0, 64),
        version: String(meta.version || "3.0.0").trim().slice(0, 32),
        day: meta.day && typeof meta.day === "object" ? meta.day : {},
        night: meta.night && typeof meta.night === "object" ? meta.night : {},
        shaders: {
          ...(backdropFrag ? { backdropFrag } : {}),
          ...(surfaceFrag ? { surfaceFrag } : {}),
        },
      });
    }
  }

  const blocksDir = path.join(rootDir, "blocks");
  if (fs.existsSync(blocksDir)) {
    const files = fs.readdirSync(blocksDir, { withFileTypes: true })
      .filter((f) => f.isFile() && f.name.endsWith(".div.json"))
      .sort((a, b) => a.name.localeCompare(b.name));
    for (const file of files) {
      const doc = readJsonSafe(path.join(blocksDir, file.name));
      if (!doc || !doc.card || typeof doc.card !== "object") continue;
      const fallbackSlot = file.name.slice(0, -".div.json".length).toLowerCase();
      const id = String(doc.id || fallbackSlot).trim().toLowerCase();
      const slot = String(doc.slot || fallbackSlot).trim().toLowerCase();
      if (!ID_RE.test(id) || !ID_RE.test(slot)) continue;
      blocks.push({
        id,
        slot,
        version: String(doc.version || "3.0.0").trim().slice(0, 32),
        card: doc.card,
        ...(doc.templates && typeof doc.templates === "object" ? { templates: doc.templates } : {}),
      });
    }
  }

  const contentPayload = JSON.stringify({ schemaVersion: 3, themes, blocks });
  const contentSha256 = crypto.createHash("sha256").update(contentPayload, "utf8").digest("hex");
  const revision = `v3-${contentSha256.slice(0, 12)}`;
  const catalog = {
    schemaVersion: 3,
    revision,
    contentSha256,
    themes,
    blocks,
  };
  return {
    catalog,
    etag: `"${contentSha256.slice(0, 24)}"`,
    json: JSON.stringify(catalog),
  };
}

/**
 * Live file-watching store for the v3 dynamic theme + DivKit block catalog.
 * Emits `'change'` with `{ catalog, etag, json }` whenever any theme or block is added, edited, or deleted.
 */
export function createV3CatalogStore(rootDir, { debounceMs = 60 } = {}) {
  const emitter = new EventEmitter();
  let current = scanV3Catalog(rootDir);
  let timer = null;
  const watchers = [];

  function refresh() {
    const next = scanV3Catalog(rootDir);
    if (next.catalog.contentSha256 !== current.catalog.contentSha256) {
      current = next;
      emitter.emit("change", current);
      return true;
    }
    return false;
  }

  function scheduleRefresh() {
    if (timer) clearTimeout(timer);
    timer = setTimeout(() => {
      timer = null;
      refresh();
    }, debounceMs);
  }

  function startWatch() {
    if (watchers.length > 0) return;
    fs.mkdirSync(path.join(rootDir, "themes"), { recursive: true });
    fs.mkdirSync(path.join(rootDir, "blocks"), { recursive: true });
    try {
      const w = fs.watch(rootDir, { recursive: true }, scheduleRefresh);
      w.on("error", () => {});
      watchers.push(w);
    } catch {
      // Fallback for filesystems without recursive fs.watch
      for (const sub of ["themes", "blocks"]) {
        try {
          const w = fs.watch(path.join(rootDir, sub), scheduleRefresh);
          w.on("error", () => {});
          watchers.push(w);
        } catch {}
      }
    }
  }

  function close() {
    if (timer) {
      clearTimeout(timer);
      timer = null;
    }
    while (watchers.length > 0) {
      try {
        watchers.pop().close();
      } catch {}
    }
    emitter.removeAllListeners();
  }

  return {
    getSnapshot: () => current,
    refresh,
    startWatch,
    close,
    on: (ev, fn) => emitter.on(ev, fn),
    off: (ev, fn) => emitter.off(ev, fn),
  };
}
