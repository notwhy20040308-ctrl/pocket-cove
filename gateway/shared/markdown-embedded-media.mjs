import { posix, win32 } from "node:path";

const MAX_DOCUMENT_EMBEDDED_IMAGES = 48;
const SUPPORTED_IMAGE_EXT = /\.(?:png|jpe?g|webp|gif|bmp)$/i;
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

export function resolveLocalImageFile(rawTarget, documentFile, { baseDir } = {}) {
  const raw = parseDestination(rawTarget);
  if (!raw) return null;
  if (/^(?:https?:|data:|mailto:|javascript:|#)/i.test(raw)) return null;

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
  if (!SUPPORTED_IMAGE_EXT.test(resolved)) return null;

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
