import { createHash } from "node:crypto";
import { posix, win32 } from "node:path";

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
export function extractMarkdownImageRefs(content, documentFile, { maxImages = Number.POSITIVE_INFINITY } = {}) {
  if (typeof content !== "string" || !content.includes("![")) return [];
  const hasLimit = Number.isFinite(maxImages);
  const lines = content.replace(/\r\n/g, "\n").replace(/\r/g, "\n").split("\n");
  const out = [];
  const seenTargets = new Set();

  let outerCarouselFence = null; // { char, len }
  let codeFence = null; // { char, len }

  for (const line of lines) {
    if (hasLimit && out.length >= maxImages) break;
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
      if (hasLimit && out.length >= maxImages) return;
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
  { maxImages = Number.POSITIVE_INFINITY, allowParent = false, includeScriptLiterals = true } = {}
) {
  if (typeof content !== "string" || !content || typeof documentFile !== "string" || !documentFile.trim()) {
    return [];
  }
  const hasLimit = Number.isFinite(maxImages);
  const out = [];
  const seenTargets = new Set();

  const tryAdd = (rawTarget, labelHint = "") => {
    if (hasLimit && out.length >= maxImages) return;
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
    if (hasLimit && out.length >= maxImages) return out;
  }
  const srcsetRe = /\bsrcset\s*=\s*(?:"([^"\r\n<>]{1,2048})"|'([^'\r\n<>]{1,2048})')/gi;
  for (const m of content.matchAll(srcsetRe)) {
    const raw = m[1] ?? m[2] ?? "";
    for (const part of raw.split(",")) {
      const candidate = part.trim().split(/\s+/)[0];
      if (candidate) tryAdd(candidate);
      if (hasLimit && out.length >= maxImages) return out;
    }
  }

  // 2. CSS url(...)
  const cssUrlRe = /url\(\s*(?:"([^"\r\n<>]{1,512})"|'([^'\r\n<>]{1,512})'|([^)"'\s\r\n<>]{1,512}))\s*\)/gi;
  for (const m of content.matchAll(cssUrlRe)) {
    tryAdd(m[1] ?? m[2] ?? m[3] ?? "");
    if (hasLimit && out.length >= maxImages) return out;
  }

  // 3. Quoted relative media filenames/paths inside inline scripts/JSON galleries (opt-in; static callers skip to avoid probing bogus JSON literals)
  if (includeScriptLiterals) {
    const quotedMediaRe = /["']([^"'\r\n<>]{1,512}?\.(?:png|jpe?g|webp|gif|bmp|mp4|mp3)(?:[?#][^"'\r\n<>]{0,128})?)["']/gi;
    for (const m of content.matchAll(quotedMediaRe)) {
      tryAdd(m[1] ?? "");
      if (hasLimit && out.length >= maxImages) return out;
    }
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

const INLINE_MEDIA_DATA_URI_PREFIX_RE =
  /^data:(image\/(png|jpe?g|webp|gif|bmp)|video\/(mp4)|audio\/(mpeg|mp3))\s*;\s*base64\s*$/i;
const MEDIA_TAG_NAME_RE = /^(img|video|audio|source)$/i;
const MEDIA_ATTR_RE = /\b(src|poster)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))/gi;

function validateAndMeasureBase64(rawPayload, minChars, maxChars) {
  let cleanLen = 0;
  let trailingPad = 0;
  let hasWhitespace = false;
  for (let i = 0; i < rawPayload.length; i++) {
    const ch = rawPayload.charCodeAt(i);
    if (
      (ch >= 65 && ch <= 90) ||
      (ch >= 97 && ch <= 122) ||
      (ch >= 48 && ch <= 57) ||
      ch === 43 ||
      ch === 47
    ) {
      trailingPad = 0;
      cleanLen++;
      if (cleanLen > maxChars) return null;
    } else if (ch === 61) {
      trailingPad++;
      cleanLen++;
      if (cleanLen > maxChars) return null;
    } else if (ch === 32 || ch === 9 || ch === 10 || ch === 13 || ch === 12 || ch === 11) {
      hasWhitespace = true;
    } else {
      return null;
    }
  }
  if (cleanLen < minChars) return null;
  const decodedEstimate = Math.floor((cleanLen * 3) / 4) - Math.min(2, trailingPad);
  return { cleanLen, decodedEstimate, hasWhitespace };
}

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

function isValidInlineMp4Magic(bytes) {
  if (!Buffer.isBuffer(bytes) || bytes.length < 16) return false;
  const boxSize = bytes.readUInt32BE(0);
  if (boxSize !== 0 && boxSize !== 1 && (boxSize < 16 || boxSize > bytes.length)) return false;
  return bytes[4] === 0x66 && bytes[5] === 0x74 && bytes[6] === 0x79 && bytes[7] === 0x70; // "ftyp"
}

function isValidInlineMp3Magic(bytes) {
  if (!Buffer.isBuffer(bytes) || bytes.length < 16) return false;
  if (bytes[0] === 0x49 && bytes[1] === 0x44 && bytes[2] === 0x33) return true; // "ID3"
  const limit = Math.min(bytes.length - 4, 4096);
  for (let i = 0; i <= limit; i++) {
    if (bytes[i] !== 0xff) continue;
    const b1 = bytes[i + 1];
    const b2 = bytes[i + 2];
    if ((b1 & 0xe0) !== 0xe0) continue;
    const versionBits = (b1 >> 3) & 0x03;
    const layerBits = (b1 >> 1) & 0x03;
    const bitrateBits = (b2 >> 4) & 0x0f;
    const sampleRateBits = (b2 >> 2) & 0x03;
    if (versionBits !== 1 && layerBits !== 0 && bitrateBits !== 0x0f && sampleRateBits !== 0x03) {
      return true;
    }
  }
  return false;
}

function findTagEnd(html, start) {
  let quote = 0;
  for (let i = start; i < html.length; i++) {
    const ch = html.charCodeAt(i);
    if (quote) {
      if (ch === quote) quote = 0;
    } else if (ch === 34 || ch === 39) {
      quote = ch;
    } else if (ch === 62) {
      return i;
    }
  }
  return -1;
}

function findClosingRawTag(html, lowerHtml, tagName, fromIndex) {
  const needle = `</${tagName}`;
  let idx = lowerHtml.indexOf(needle, fromIndex);
  while (idx >= 0) {
    const after = idx + needle.length;
    const nextCh = lowerHtml.charCodeAt(after);
    if (nextCh === 62 || nextCh === 32 || nextCh === 9 || nextCh === 10 || nextCh === 13 || nextCh === 47) {
      const end = html.indexOf(">", after);
      return end >= 0 ? end + 1 : html.length;
    }
    idx = lowerHtml.indexOf(needle, after);
  }
  return html.length;
}

/**
 * Replaces large inline `data:image/...`, `data:video/mp4`, and `data:audio/mpeg|mp3`
 * attributes inside real HTML media tags (`<img>`, `<video>`, `<audio>`, `<source>`) with
 * compact same-origin virtual paths (`__pocket_inline/<hash>.<ext>`), skipping `<script>`,
 * `<style>`, `<template>`, and comments so script literals and prose stay untouched.
 */
export function externalizeHtmlInlineImages(
  rawHtml,
  {
    maxImages = Number.POSITIVE_INFINITY,
    maxAv = Number.POSITIVE_INFINITY,
    minBase64Chars = 1024,
    minAvBase64Chars = 256,
    maxImageBytes = 8 * 1024 * 1024,
    maxAvBytes = 12 * 1024 * 1024,
    maxTotalBytes = 32 * 1024 * 1024,
    includeAudioVideo = true,
  } = {}
) {
  if (typeof rawHtml !== "string" || rawHtml.length < Math.min(minBase64Chars, minAvBase64Chars)) {
    return { html: rawHtml, inlineImages: [] };
  }
  if (!/data:(?:image|video|audio)\//i.test(rawHtml)) {
    return { html: rawHtml, inlineImages: [] };
  }

  const inlineImages = [];
  const byTarget = new Map();
  let imageCount = 0;
  let avCount = 0;
  let totalBytes = 0;

  const tryExternalizeValue = (tagName, attrName, rawValue) => {
    const trimmed = rawValue.trim();
    if (!trimmed.startsWith("data:") && !trimmed.startsWith("DATA:")) return null;
    const commaIdx = trimmed.indexOf(",");
    if (commaIdx < 16 || commaIdx > 80) return null;
    const m = INLINE_MEDIA_DATA_URI_PREFIX_RE.exec(trimmed.slice(0, commaIdx));
    if (!m) return null;
    const imgFmt = m[2];
    const vidFmt = m[3];
    const audFmt = m[4];

    let kind;
    let ext;
    let maxBytes;
    let minChars;
    if (imgFmt) {
      kind = "image";
      ext = imgFmt.toLowerCase() === "jpeg" ? "jpg" : imgFmt.toLowerCase();
      maxBytes = maxImageBytes;
      minChars = minBase64Chars;
    } else if (vidFmt) {
      if (!includeAudioVideo || attrName === "poster" || tagName === "img") return null;
      kind = "video";
      ext = "mp4";
      maxBytes = maxAvBytes;
      minChars = minAvBase64Chars;
    } else if (audFmt) {
      if (!includeAudioVideo || attrName === "poster" || tagName === "img") return null;
      kind = "audio";
      ext = "mp3";
      maxBytes = maxAvBytes;
      minChars = minAvBase64Chars;
    } else {
      return null;
    }

    const rawPayload = trimmed.slice(commaIdx + 1);
    const maxB64Chars = Math.ceil(maxBytes / 3) * 4;
    const checked = validateAndMeasureBase64(rawPayload, minChars, maxB64Chars);
    if (!checked || checked.decodedEstimate > maxBytes) return null;
    const cleanB64 = checked.hasWhitespace ? rawPayload.replace(/\s+/g, "") : rawPayload;
    const bytes = Buffer.from(cleanB64, "base64");
    if (bytes.length < 16 || bytes.length > maxBytes) return null;
    const validMagic = kind === "image"
      ? isValidInlineImageMagic(bytes, ext)
      : kind === "video"
        ? isValidInlineMp4Magic(bytes)
        : isValidInlineMp3Magic(bytes);
    if (!validMagic) return null;

    const digest = createHash("sha256").update(bytes).digest("hex");
    const target = `${INLINE_HTML_MEDIA_PREFIX}${digest.slice(0, 16)}.${ext}`;
    if (byTarget.has(target)) return target;

    if (kind === "image" && Number.isFinite(maxImages) && imageCount >= maxImages) return null;
    if (kind !== "image" && Number.isFinite(maxAv) && avCount >= maxAv) return null;
    if (totalBytes + bytes.length > maxTotalBytes) return null;

    totalBytes += bytes.length;
    if (kind === "image") imageCount++;
    else avCount++;
    const idx = inlineImages.length + 1;
    const entry = {
      target,
      kind,
      label: `inline-${String(idx).padStart(2, "0")}.${ext}`,
      ext,
      digest,
      bytes,
    };
    byTarget.set(target, entry);
    inlineImages.push(entry);
    return target;
  };

  const lower = rawHtml.toLowerCase();
  const out = [];
  let cursor = 0;
  let i = 0;
  while (i < rawHtml.length) {
    const lt = rawHtml.indexOf("<", i);
    if (lt < 0) break;
    if (lower.startsWith("<!--", lt)) {
      const endComment = rawHtml.indexOf("-->", lt + 4);
      i = endComment >= 0 ? endComment + 3 : rawHtml.length;
      continue;
    }
    const nameMatch = /^<([a-z][a-z0-9-]*)(?=[\s/>])/i.exec(rawHtml.slice(lt, lt + 24));
    if (!nameMatch) {
      i = lt + 1;
      continue;
    }
    const tagName = nameMatch[1].toLowerCase();
    const tagEnd = findTagEnd(rawHtml, lt + nameMatch[0].length);
    if (tagEnd < 0) break;

    if (tagName === "script" || tagName === "style" || tagName === "template") {
      i = findClosingRawTag(rawHtml, lower, tagName, tagEnd + 1);
      continue;
    }

    if (MEDIA_TAG_NAME_RE.test(tagName)) {
      const tagStr = rawHtml.slice(lt, tagEnd + 1);
      if (/data:(?:image|video|audio)\//i.test(tagStr)) {
        let changed = false;
        const rewrittenTag = tagStr.replace(MEDIA_ATTR_RE, (full, attrName, dq, sq, bare) => {
          const val = dq ?? sq ?? bare ?? "";
          const replaced = tryExternalizeValue(tagName, attrName.toLowerCase(), val);
          if (!replaced) return full;
          changed = true;
          const quote = dq !== undefined ? '"' : sq !== undefined ? "'" : '"';
          return `${attrName}=${quote}${replaced}${quote}`;
        });
        if (changed) {
          out.push(rawHtml.slice(cursor, lt), rewrittenTag);
          cursor = tagEnd + 1;
        }
      }
    }
    i = tagEnd + 1;
  }

  if (!out.length) {
    return { html: rawHtml, inlineImages };
  }
  out.push(rawHtml.slice(cursor));
  return { html: out.join(""), inlineImages };
}

export const externalizeHtmlInlineMedia = externalizeHtmlInlineImages;
