import { createHash } from "node:crypto";
import { posix, win32 } from "node:path";

const MAX_DOCUMENT_EMBEDDED_IMAGES = 64;
const MAX_HTML_EMBEDDED_TEXT_ASSETS = 12;
export const INLINE_HTML_MEDIA_PREFIX = "__pocket_inline/";
const SUPPORTED_IMAGE_EXT = /\.(?:png|jpe?g|webp|gif|bmp)$/i;
const SUPPORTED_HTML_MEDIA_EXT = /\.(?:png|jpe?g|webp|gif|bmp|mp4|mp3)$/i;
const SUPPORTED_HTML_PAGE_EXT = /\.(?:html|htm)$/i;
const HTML_TEXT_ASSET_MIME = Object.freeze({
  ".css": "text/css",
  ".js": "text/javascript",
  ".mjs": "text/javascript",
  ".svg": "image/svg+xml",
});
const CONTROL_CHARS = /[\x00-\x1f\x7f\u202a-\u202e\u2066-\u2069]/;
const FORBIDDEN_PATH_CHARS = /[%<>|"?*]/;
const FENCE_OPEN = /^\s{0,3}(`{3,}|~{3,})(.*)$/;

function isWinPath(value) {
  return typeof value === "string" && /^[a-z]:[\\/]/i.test(value);
}

function stripDrivePrefix(value) {
  return value.replace(/^\\\\\?\\(?=[a-z]:\\)/i, "");
}

function cleanLabel(alt, fallbackName) {
  const trimmed = typeof alt === "string" ? alt.replace(/\s+/g, " ").trim() : "";
  if (trimmed && !CONTROL_CHARS.test(trimmed)) {
    return trimmed.length > 240 ? trimmed.slice(0, 239).trimEnd() + "…" : trimmed;
  }
  return fallbackName || "图片";
}

function parseDestination(raw) {
  if (typeof raw !== "string") return "";
  let s = raw.trim();
  if (!s) return "";
  if (s.startsWith("<")) {
    const close = s.indexOf(">");
    if (close <= 1) return "";
    return s.slice(1, close).trim();
  }
  // Optional Markdown title suffix: path "title" or path 'title'
  const titleMatch = /\s+(?:"[^"]*"|'[^']*')\s*$/.exec(s);
  if (titleMatch) {
    s = s.slice(0, titleMatch.index).trim();
  }
  return s;
}

export function resolveLocalImageFile(rawTarget, documentFile, { baseDir, allowVideo = false } = {}) {
  const raw = parseDestination(rawTarget);
  if (!raw) return null;
  if (/^(?:https?:|data:|blob:|mailto:|javascript:|#)/i.test(raw)) return null;

  let decoded;
  try {
    decoded = decodeURIComponent(raw.replace(/\\([()])/g, "$1"));
  } catch {
    decoded = raw.replace(/\\([()])/g, "$1");
  }
  decoded = stripDrivePrefix(decoded.trim());
  if (!decoded || CONTROL_CHARS.test(decoded)) return null;

  if (/^file:/i.test(decoded)) {
    if (/[?#]/.test(decoded)) return null;
    if (/^file:\/\/\/[a-z]:\//i.test(decoded)) {
      decoded = decoded.slice(8);
    } else if (/^file:\/\/\/[^/]/i.test(decoded)) {
      decoded = decoded.slice(7);
    } else {
      return null;
    }
  } else {
    const qIdx = decoded.search(/[?#]/);
    if (qIdx >= 0) decoded = decoded.slice(0, qIdx).trim();
    if (!decoded) return null;
  }

  if (decoded.startsWith("//") || decoded.startsWith("\\\\")) return null;
  if (/^\/[a-z]:[\\/]/i.test(decoded)) {
    decoded = decoded.slice(1);
  }
  let resolved;
  let winMode = false;
  if (isWinPath(decoded)) {
    winMode = true;
    resolved = win32.normalize(decoded);
  } else if (decoded.startsWith("/") && !decoded.startsWith("//") && !decoded.includes("\\")) {
    resolved = posix.normalize(decoded);
  } else if (typeof baseDir === "string" && baseDir.trim()) {
    const cleanBase = stripDrivePrefix(baseDir.trim());
    if (isWinPath(cleanBase)) {
      winMode = true;
      resolved = win32.resolve(cleanBase, decoded);
    } else if (cleanBase.startsWith("/")) {
      resolved = posix.resolve(cleanBase, decoded);
    } else {
      return null;
    }
  } else if (typeof documentFile === "string" && documentFile.trim()) {
    const baseDoc = stripDrivePrefix(documentFile.trim());
    if (isWinPath(baseDoc)) {
      winMode = true;
      resolved = win32.resolve(win32.dirname(baseDoc), decoded);
    } else if (baseDoc.startsWith("/")) {
      resolved = posix.resolve(posix.dirname(baseDoc), decoded);
    } else {
      return null;
    }
  } else {
    return null;
  }

  if (!resolved || CONTROL_CHARS.test(resolved) || FORBIDDEN_PATH_CHARS.test(resolved)) return null;
  const extRe = allowVideo ? SUPPORTED_HTML_MEDIA_EXT : SUPPORTED_IMAGE_EXT;
  if (!extRe.test(resolved)) return null;

  const rest = winMode ? resolved.slice(3) : resolved.slice(1);
  const segments = rest.split(/[/\\]/);
  if (!segments.length || segments.some((seg) => !seg || seg === "." || seg === ".." || seg.includes(":"))) {
    return null;
  }
  const fileName = segments.at(-1) || "图片";
  return { file: resolved, fileName };
}

function scanImagesInLine(line, onMatch) {
  let i = 0;
  while (i < line.length) {
    const idx = line.indexOf("![", i);
    if (idx < 0) break;
    // Skip escaped \![
    let slashCount = 0;
    for (let k = idx - 1; k >= 0 && line[k] === "\\"; k--) slashCount++;
    if (slashCount % 2 === 1) {
      i = idx + 2;
      continue;
    }
    // Find closing ] respecting escaped \] and balanced [...]
    let altEnd = -1;
    let bracketDepth = 0;
    for (let j = idx + 2; j < line.length; j++) {
      const ch = line[j];
      if (ch === "\\") {
        j++;
        continue;
      }
      if (ch === "[") {
        bracketDepth++;
      } else if (ch === "]") {
        if (bracketDepth === 0) {
          altEnd = j;
          break;
        }
        bracketDepth--;
      }
    }
    if (altEnd < 0 || line[altEnd + 1] !== "(") {
      i = idx + 2;
      continue;
    }
    // Find closing ) respecting balanced (...) and <...>
    let destEnd = -1;
    let parenDepth = 0;
    let inAngle = false;
    for (let j = altEnd + 2; j < line.length; j++) {
      const ch = line[j];
      if (ch === "\\") {
        j++;
        continue;
      }
      if (j === altEnd + 2 && ch === "<") {
        inAngle = true;
        continue;
      }
      if (inAngle) {
        if (ch === ">") inAngle = false;
        continue;
      }
      if (ch === "(") {
        parenDepth++;
      } else if (ch === ")") {
        if (parenDepth === 0) {
          destEnd = j;
          break;
        }
        parenDepth--;
      }
    }
    if (destEnd < 0) {
      i = altEnd + 2;
      continue;
    }
    const alt = line.slice(idx + 2, altEnd);
    const rawTarget = line.slice(altEnd + 2, destEnd);
    onMatch(alt, rawTarget);
    i = destEnd + 1;
  }
}

/**
 * Extracts local image references `![alt](target)` from Markdown prose AND
 * fenced `carousel` slide blocks (ignoring regular code fences).
 */
export function extractMarkdownImageRefs(content, documentFile, { maxImages = MAX_DOCUMENT_EMBEDDED_IMAGES } = {}) {
  if (typeof content !== "string" || !content.includes("![")) return [];
  const lines = content.replace(/\r\n/g, "\n").replace(/\r/g, "\n").split("\n");
  const out = [];
  const seenTargets = new Set();

  let outerCarouselFence = null; // { char, len }
  let codeFence = null; // { char, len }

  for (const line of lines) {
    if (out.length >= maxImages) break;
    const trimmed = line.trimStart();

    if (codeFence) {
      const len = trimmed.match(new RegExp(`^${codeFence.char === "`" ? "`" : "~"}+`))?.[0]?.length ?? 0;
      if (len >= codeFence.len && trimmed.slice(len).trim() === "") {
        codeFence = null;
      }
      continue;
    }

    if (outerCarouselFence) {
      const len = trimmed.match(new RegExp(`^${outerCarouselFence.char === "`" ? "`" : "~"}+`))?.[0]?.length ?? 0;
      if (len >= outerCarouselFence.len && trimmed.slice(len).trim() === "") {
        outerCarouselFence = null;
        continue;
      }
      const nested = FENCE_OPEN.exec(line);
      if (nested) {
        const fence = nested[1];
        const info = nested[2];
        if (fence[0] !== "`" || !info.includes("`")) {
          codeFence = { char: fence[0], len: fence.length };
          continue;
        }
      }
    } else {
      const open = FENCE_OPEN.exec(line);
      if (open) {
        const fence = open[1];
        const info = open[2];
        if (fence[0] !== "`" || !info.includes("`")) {
          const lang = info.trim().split(/\s+/, 1)[0].toLowerCase();
          if (lang === "carousel") {
            outerCarouselFence = { char: fence[0], len: fence.length };
          } else {
            codeFence = { char: fence[0], len: fence.length };
          }
          continue;
        }
      }
    }

    if (!line.includes("![")) continue;
    scanImagesInLine(line, (alt, rawTarget) => {
      if (out.length >= maxImages) return;
      const target = parseDestination(rawTarget);
      if (!target || seenTargets.has(target)) return;
      const resolved = resolveLocalImageFile(rawTarget, documentFile);
      if (!resolved) return;
      seenTargets.add(target);
      out.push({
        target,
        label: cleanLabel(alt, resolved.fileName),
        file: resolved.file,
      });
    });
  }

  return out;
}

const MAX_HTML_PARENT_DEPTH = 12;

function normalizeHtmlRelativeTarget(rawTarget, { allowParent = false } = {}) {
  if (typeof rawTarget !== "string") return "";
  let s = rawTarget.trim().replaceAll("&amp;", "&");
  if (!s || s.length > 512) return "";
  if (/^(?:https?:|data:|blob:|mailto:|javascript:|file:|\/\/|#)/i.test(s)) return "";
  if (s.includes("${") || CONTROL_CHARS.test(s)) return "";
  const qIdx = s.search(/[?#]/);
  if (qIdx >= 0) s = s.slice(0, qIdx).trim();
  if (!s) return "";
  if (isWinPath(s) || s.startsWith("/") || s.includes("\\")) return "";
  while (s.startsWith("./")) s = s.slice(2);
  if (!s) return "";
  let decoded;
  try {
    decoded = decodeURIComponent(s);
  } catch {
    return "";
  }
  if (!decoded || CONTROL_CHARS.test(decoded) || decoded.includes("\\") || decoded.includes(":")) {
    return "";
  }
  const rawSegments = decoded.split("/");
  if (!allowParent) {
    if (rawSegments.some(seg => !seg || seg === "." || seg === "..")) {
      return "";
    }
    return s;
  }
  if (rawSegments.some(seg => !seg)) return "";
  const normalized = posix.normalize(decoded);
  if (!normalized || normalized === "." || normalized === ".." || normalized.startsWith("/") || normalized.endsWith("/")) {
    return "";
  }
  const normSegments = normalized.split("/");
  let parentCount = 0;
  let seenRegular = false;
  for (const seg of normSegments) {
    if (!seg || seg === "." || seg.includes("\\") || seg.includes(":")) return "";
    if (seg === "..") {
      if (seenRegular) return "";
      parentCount++;
      if (parentCount > MAX_HTML_PARENT_DEPTH) return "";
    } else {
      seenRegular = true;
    }
  }
  if (!seenRegular) return "";
  return normalized;
}

/**
 * Normalizes a relative image/video target requested on demand by an HTML document
 * (including bounded parent-relative `../` paths that remain within the session's
 * authorized document/media roots).
 */
export function normalizeHtmlDocumentMediaTarget(rawTarget) {
  const clean = normalizeHtmlRelativeTarget(rawTarget, { allowParent: true });
  if (!clean) return "";
  if (clean.toLowerCase().startsWith(INLINE_HTML_MEDIA_PREFIX)) return "";
  if (!SUPPORTED_HTML_MEDIA_EXT.test(clean)) return "";
  return clean;
}

/**
 * Normalizes a relative sibling/child `.html` / `.htm` navigation target requested
 * from an already-authorized HTML document (bounded parent traversal, no scheme/drive).
 */
export function normalizeHtmlRelativePageTarget(rawTarget) {
  const clean = normalizeHtmlRelativeTarget(rawTarget, { allowParent: true });
  if (!clean) return "";
  if (clean.toLowerCase().startsWith(INLINE_HTML_MEDIA_PREFIX)) return "";
  if (!SUPPORTED_HTML_PAGE_EXT.test(clean)) return "";
  return clean;
}

/**
 * Extracts local image/video references from an HTML document, covering both
 * static HTML/CSS attributes (`src`, `poster`, `href`, `srcset`, `url(...)`)
 * and quoted relative media filenames inside inline `<script>` / JSON blocks.
 */
export function extractHtmlImageRefs(
  content,
  documentFile,
  { maxImages = MAX_DOCUMENT_EMBEDDED_IMAGES, allowParent = false } = {}
) {
  if (typeof content !== "string" || !content || typeof documentFile !== "string" || !documentFile.trim()) {
    return [];
  }
  const out = [];
  const seenTargets = new Set();

  const tryAdd = (rawTarget, labelHint = "") => {
    if (out.length >= maxImages) return;
    const cleanTarget = normalizeHtmlRelativeTarget(rawTarget, { allowParent });
    if (!cleanTarget || cleanTarget.toLowerCase().startsWith(INLINE_HTML_MEDIA_PREFIX)) return;
    const key = cleanTarget.toLowerCase();
    if (seenTargets.has(key)) return;
    const resolved = resolveLocalImageFile(cleanTarget, documentFile, { allowVideo: true });
    if (!resolved) return;
    seenTargets.add(key);
    out.push({
      target: cleanTarget,
      label: cleanLabel(labelHint, resolved.fileName),
      file: resolved.file,
    });
  };

  // 1. HTML attributes: src / poster / href / srcset
  const attrRe = /\b(?:src|poster|href)\s*=\s*(?:"([^"\r\n<>]{1,512})"|'([^'\r\n<>]{1,512})'|([^\s"'<>`]{1,512}))/gi;
  for (const m of content.matchAll(attrRe)) {
    tryAdd(m[1] ?? m[2] ?? m[3] ?? "");
    if (out.length >= maxImages) return out;
  }
  const srcsetRe = /\bsrcset\s*=\s*(?:"([^"\r\n<>]{1,2048})"|'([^'\r\n<>]{1,2048})')/gi;
  for (const m of content.matchAll(srcsetRe)) {
    const raw = m[1] ?? m[2] ?? "";
    for (const part of raw.split(",")) {
      const candidate = part.trim().split(/\s+/)[0];
      if (candidate) tryAdd(candidate);
      if (out.length >= maxImages) return out;
    }
  }

  // 2. CSS url(...)
  const cssUrlRe = /url\(\s*(?:"([^"\r\n<>]{1,512})"|'([^'\r\n<>]{1,512})'|([^)"'\s\r\n<>]{1,512}))\s*\)/gi;
  for (const m of content.matchAll(cssUrlRe)) {
    tryAdd(m[1] ?? m[2] ?? m[3] ?? "");
    if (out.length >= maxImages) return out;
  }

  // 3. Quoted relative media filenames/paths inside inline scripts/JSON galleries
  const quotedMediaRe = /["']([^"'\r\n<>]{1,512}?\.(?:png|jpe?g|webp|gif|bmp|mp4|mp3)(?:[?#][^"'\r\n<>]{0,128})?)["']/gi;
  for (const m of content.matchAll(quotedMediaRe)) {
    tryAdd(m[1] ?? "");
    if (out.length >= maxImages) return out;
  }

  return out;
}

/**
 * Extracts strictly relative companion text/vector assets (`.css`, `.js`, `.mjs`, `.svg`)
 * referenced inside an HTML document so local stylesheets, scripts and SVG figures resolve
 * inside the offline sandbox without network access.
 */
export function extractHtmlTextAssetRefs(content, documentFile, { maxAssets = MAX_HTML_EMBEDDED_TEXT_ASSETS } = {}) {
  if (typeof content !== "string" || !content || typeof documentFile !== "string" || !documentFile.trim()) {
    return [];
  }
  const baseDoc = stripDrivePrefix(documentFile.trim());
  const winMode = isWinPath(baseDoc);
  if (!winMode && !baseDoc.startsWith("/")) return [];
  const baseDir = winMode ? win32.dirname(baseDoc) : posix.dirname(baseDoc);

  const out = [];
  const seen = new Set();
  const tryAdd = (rawTarget) => {
    if (out.length >= maxAssets) return;
    const cleanTarget = normalizeHtmlRelativeTarget(rawTarget);
    if (!cleanTarget) return;
    const extMatch = /\.(css|mjs|js|svg)$/i.exec(cleanTarget);
    if (!extMatch) return;
    const ext = "." + extMatch[1].toLowerCase();
    const mime = HTML_TEXT_ASSET_MIME[ext];
    if (!mime) return;
    const key = cleanTarget.toLowerCase();
    if (seen.has(key)) return;

    let decoded;
    try {
      decoded = decodeURIComponent(cleanTarget);
    } catch {
      return;
    }
    const resolved = winMode ? win32.resolve(baseDir, decoded) : posix.resolve(baseDir, decoded);
    if (!resolved || CONTROL_CHARS.test(resolved) || FORBIDDEN_PATH_CHARS.test(resolved)) return;
    const rel = winMode ? win32.relative(baseDir, resolved) : posix.relative(baseDir, resolved);
    if (!rel || rel === ".." || rel.startsWith("..") || (winMode ? win32.isAbsolute(rel) : posix.isAbsolute(rel))) {
      return;
    }
    seen.add(key);
    out.push({ target: cleanTarget, file: resolved, ext, mime });
  };

  const tagAttrRe = /\b(?:src|href)\s*=\s*(?:"([^"\r\n<>]{1,512})"|'([^'\r\n<>]{1,512})'|([^\s"'<>`]{1,512}))/gi;
  for (const m of content.matchAll(tagAttrRe)) {
    tryAdd(m[1] ?? m[2] ?? m[3] ?? "");
    if (out.length >= maxAssets) return out;
  }
  const cssSvgRe = /url\(\s*(?:"([^"\r\n<>]{1,512}\.svg(?:[?#][^"\r\n<>]{0,128})?)"|'([^'\r\n<>]{1,512}\.svg(?:[?#][^'\r\n<>]{0,128})?)'|([^)"'\s\r\n<>]{1,512}\.svg(?:[?#][^)"'\s\r\n<>]{0,128})?))\s*\)/gi;
  for (const m of content.matchAll(cssSvgRe)) {
    tryAdd(m[1] ?? m[2] ?? m[3] ?? "");
    if (out.length >= maxAssets) return out;
  }
  return out;
}

const INLINE_IMAGE_DATA_URI_RE = /data:image\/(png|jpe?g|webp|gif|bmp)\s*;\s*base64\s*,([A-Za-z0-9+/=\s]{1024,})/gi;

function isValidInlineImageMagic(bytes, ext) {
  if (!Buffer.isBuffer(bytes) || bytes.length < 16) return false;
  if (ext === "webp") {
    return bytes[0] === 0x52 && bytes[1] === 0x49 && bytes[2] === 0x46 && bytes[3] === 0x46 &&
      bytes[8] === 0x57 && bytes[9] === 0x45 && bytes[10] === 0x42 && bytes[11] === 0x50;
  }
  if (ext === "png") {
    return bytes[0] === 0x89 && bytes[1] === 0x50 && bytes[2] === 0x4e && bytes[3] === 0x47;
  }
  if (ext === "jpg") {
    return bytes[0] === 0xff && bytes[1] === 0xd8 && bytes[2] === 0xff;
  }
  if (ext === "gif") {
    return bytes[0] === 0x47 && bytes[1] === 0x49 && bytes[2] === 0x46 && bytes[3] === 0x38;
  }
  if (ext === "bmp") {
    return bytes[0] === 0x42 && bytes[1] === 0x4d;
  }
  return false;
}

/**
 * Replaces large inline `data:image/...;base64,...` blobs inside self-contained HTML
 * reports with compact same-origin virtual paths (`__pocket_inline/<hash>.<ext>`) so
 * HTML markup stays well below the 512 KiB text cap while images stream lazily
 * through the existing rich-media WebP & cache pipeline.
 */
export function externalizeHtmlInlineImages(
  rawHtml,
  {
    maxImages = MAX_DOCUMENT_EMBEDDED_IMAGES,
    minBase64Chars = 1024,
    maxImageBytes = 8 * 1024 * 1024,
    maxTotalBytes = 32 * 1024 * 1024,
  } = {}
) {
  if (typeof rawHtml !== "string" || rawHtml.length < minBase64Chars || !/data:image\//i.test(rawHtml)) {
    return { html: rawHtml, inlineImages: [] };
  }
  const inlineImages = [];
  const byTarget = new Map();
  let totalBytes = 0;

  const html = rawHtml.replace(INLINE_IMAGE_DATA_URI_RE, (match, rawFmt, rawB64) => {
    const cleanB64 = rawB64.replace(/\s+/g, "");
    if (cleanB64.length < minBase64Chars) return match;
    const estBytes = Math.floor((cleanB64.length * 3) / 4);
    if (estBytes > maxImageBytes) return match;
    const fmt = String(rawFmt).toLowerCase();
    const ext = fmt === "jpeg" ? "jpg" : fmt;
    const bytes = Buffer.from(cleanB64, "base64");
    if (bytes.length < 16 || bytes.length > maxImageBytes || !isValidInlineImageMagic(bytes, ext)) {
      return match;
    }
    const digest = createHash("sha256").update(bytes).digest("hex");
    const target = `${INLINE_HTML_MEDIA_PREFIX}${digest.slice(0, 16)}.${ext}`;
    if (byTarget.has(target)) return target;
    if (inlineImages.length >= maxImages || totalBytes + bytes.length > maxTotalBytes) {
      return match;
    }
    totalBytes += bytes.length;
    const entry = {
      target,
      label: `inline-${String(inlineImages.length + 1).padStart(2, "0")}.${ext}`,
      ext,
      digest,
      bytes,
    };
    byTarget.set(target, entry);
    inlineImages.push(entry);
    return target;
  });

  return { html, inlineImages };
}
