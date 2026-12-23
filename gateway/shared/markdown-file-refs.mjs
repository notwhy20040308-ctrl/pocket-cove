import { sha } from "./common.mjs";

const MAX_REFS = 32;
const CONTROL = /[\x00-\x1f\x7f\u202a-\u202e\u2066-\u2069]/;
// Match host absolute paths / URIs / UNC paths ANYWHERE inside a caption (not only at start).
const HOST_PATH_ANYWHERE = /(?:(?<![a-z0-9])[a-z](?::|%(?:25)*3a)(?:[/\\]|%(?:25)*(?:2f|5c))|\bfile:(?:\/\/|\/|%2f)|\\\\|(?<![:/])\/\/(?=[\w.-]+[/\\])|(?<![a-z0-9:/\\])(?:\/(?:Users|home|private|tmp|var|etc|opt|root|mnt|Volumes)\/|~\/))/i;
const URL_SCHEME = /^[a-z][a-z0-9+.-]*:/i;
const DOCUMENT_EXT = /\.(md|markdown|html|htm)$/i;
// Sound pre-check covering literal .md/.markdown/.html/.htm and percent-encoded variants.
const MAYBE_DOCUMENT_REF = /(?:\.|%2e)(?:(?:m|%[46]d)(?:d|%[46]4|a|%[46]1)|(?:h|%[46]8)(?:t|%[57]4)(?:m|%[46]d))/i;
const SHELL_METACHAR = /[;&|<>$`]/;
const LEADING_COMMAND = /^(?:cd|cat|type|echo|rm|del|copy|move|mv|cp|git|node|python|py|rg|grep|findstr|dir|ls|curl|open|start)\s+/i;

const TOKEN_SCAN_WIN = /!?\[|`|file:\/\/\/[^\s<>"'`)\]}，。；！？）】》」”’]+|(?:(?<![\w:/\\])\/)?[A-Za-z]:[\\/][^\s<>"'`)\]}，。；！？）】》」”’]+/gi;
const TOKEN_SCAN_POSIX = /!?\[|`|file:\/\/\/[^\s<>"'`)\]}，。；！？）】》」”’]+|[A-Za-z]:[\\/][^\s<>"'`)\]}，。；！？）】》」”’]+|(?<![\w:/\\])(?:~\/|\/(?!\/))[^\s<>"'`)\]}，。；！？）】》」”’]+\.(?:md|markdown|html|htm)(?:(?::\d+(?::\d+)?)?(?:#[^\s<>"'`)\]}，。；！？）】》」”’]*)?)?/gi;

export function documentKindForExt(ext) {
  const lower = typeof ext === "string" ? ext.trim().toLowerCase() : "";
  return lower === ".html" || lower === ".htm" ? "html" : "markdown";
}

export function mayContainMarkdownFileRefs(text) {
  return typeof text === "string" && text.length >= 3 && MAYBE_DOCUMENT_REF.test(text);
}

export function safeDocumentLabel(candidate, fallback) {
  const value = typeof candidate === "string" ? candidate.trim() : "";
  if (
    value &&
    value.length <= 120 &&
    !CONTROL.test(value) &&
    !HOST_PATH_ANYWHERE.test(value) &&
    !/[<>[\]`]/.test(value)
  ) {
    return value;
  }
  return fallback;
}

export function normalizeMarkdownFileTarget(rawInput, { platform = process.platform } = {}) {
  if (typeof rawInput !== "string") return undefined;
  let value = rawInput.trim();
  if (!value || value.length > 2048 || CONTROL.test(value)) return undefined;
  if (value.startsWith("<") && value.endsWith(">")) {
    value = value.slice(1, -1).trim();
  }
  if (!value || SHELL_METACHAR.test(value) || LEADING_COMMAND.test(value)) return undefined;

  // Strip fragment (#L10-L20, #heading) and optional :line(:col) suffix before extension check.
  const hashIdx = value.indexOf("#");
  if (hashIdx >= 0) value = value.slice(0, hashIdx);
  if (value.includes("?")) return undefined;
  value = value.replace(/:\d+(?::\d+)?$/, "");
  value = value.replace(/[.,;!?]+$/, "");

  const isWin = platform === "win32";
  if (/^file:/i.test(value)) {
    if (isWin) {
      if (!/^file:\/\/\/[a-z]:\//i.test(value)) return undefined;
      try {
        value = decodeURIComponent(value.slice(8));
      } catch {
        return undefined;
      }
    } else {
      if (!/^file:\/\/\/[^/]/i.test(value) || /^file:\/\/\/[a-z]:\//i.test(value)) return undefined;
      try {
        value = decodeURIComponent(value.slice(7));
      } catch {
        return undefined;
      }
    }
  } else if (URL_SCHEME.test(value) && !(isWin && /^[a-z]:[\\/]/i.test(value))) {
    return undefined;
  } else {
    // Decode percent-encoded spaces/UTF-8 in markdown link destinations when valid.
    if (value.includes("%")) {
      try {
        value = decodeURIComponent(value);
      } catch {
        return undefined;
      }
    }
  }

  if (!value || CONTROL.test(value) || /[*?"<>|]/.test(value)) return undefined;
  // Reject UNC paths and protocol-relative paths on all platforms; on Windows normalize `/C:/...` (file-URI pathname style) and reject other POSIX paths.
  if (value.startsWith("\\\\") || value.startsWith("//")) return undefined;
  if (isWin && /^\/[a-z]:[\\/]/i.test(value)) value = value.slice(1);
  if (isWin && value.startsWith("/")) return undefined;
  if (!isWin && (/^[a-z]:[\\/]/i.test(value) || value.includes("\\"))) return undefined;

  const extMatch = DOCUMENT_EXT.exec(value);
  if (!extMatch) return undefined;

  const ext = "." + extMatch[1].toLowerCase();
  const docKind = documentKindForExt(ext);
  const base = value.split(/[\\/]/).at(-1);
  if (!base || base === "." || base === "..") return undefined;

  const canonical = value.replaceAll("\\", "/").replace(/^\.\//, "");
  const dedupeKey = isWin ? canonical.toLowerCase() : canonical;
  return { rawPath: value, ext, docKind, base, dedupeKey };
}

export function messageContentRevision(text) {
  return sha(typeof text === "string" ? text : "").slice(0, 16);
}

/**
 * Shared pure parser extracting .md / .markdown file references from raw message text.
 * Single-pass line/cursor scan that exits immediately once MAX_REFS valid refs are collected.
 * Used identically for both message `documentRefs` projection and `view=document` resolution.
 */
export function extractMarkdownFileRefs(text, { platform = process.platform } = {}) {
  if (!mayContainMarkdownFileRefs(text)) return [];
  const tokenScan = platform === "win32" ? TOKEN_SCAN_WIN : TOKEN_SCAN_POSIX;
  const refs = [];
  const seen = new Set();
  const len = text.length;
  let lineStart = 0;
  let fence;

  function addRef(rawTarget, caption) {
    if (refs.length >= MAX_REFS) return;
    const parsed = normalizeMarkdownFileTarget(rawTarget, { platform });
    if (!parsed || seen.has(parsed.dedupeKey)) return;
    seen.add(parsed.dedupeKey);
    refs.push({
      refIndex: refs.length,
      rawPath: parsed.rawPath,
      dedupeKey: parsed.dedupeKey,
      label: safeDocumentLabel(caption, parsed.base),
      ext: parsed.ext,
      docKind: parsed.docKind,
    });
  }

  while (lineStart <= len && refs.length < MAX_REFS) {
    let nl = text.indexOf("\n", lineStart);
    const hasNewline = nl >= 0;
    const rawEnd = hasNewline ? nl : len;
    const lineEnd = rawEnd > lineStart && text.charCodeAt(rawEnd - 1) === 13 ? rawEnd - 1 : rawEnd;
    const line = text.slice(lineStart, lineEnd);
    lineStart = hasNewline ? nl + 1 : len + 1;

    const firstCh = line.charCodeAt(0);
    if (firstCh === 96 || firstCh === 126 || firstCh === 32) {
      const fenceMatch = /^ {0,3}(`{3,}|~{3,})/.exec(line);
      if (fenceMatch) {
        const mark = fenceMatch[1];
        if (!fence) {
          fence = mark;
          continue;
        }
        if (mark[0] === fence[0] && mark.length >= fence.length && line.trim() === mark) {
          fence = undefined;
          continue;
        }
      }
    }
    if (fence || !line.length || !MAYBE_DOCUMENT_REF.test(line)) continue;

    // Monotonic per-line cursors prevent quadratic re-scanning on unmatched delimiters.
    let cachedMid = -2;
    let cachedOpen = -2;
    let exhaustedTickMask = 0;
    let exhaustedLongTicks;

    const nextMid = (from) => {
      if (cachedMid === -1) return -1;
      if (cachedMid < from) cachedMid = line.indexOf("](", from);
      return cachedMid;
    };
    const nextOpen = (from) => {
      if (cachedOpen === -1) return -1;
      if (cachedOpen < from) cachedOpen = line.indexOf("[", from);
      return cachedOpen;
    };

    let pos = 0;
    while (pos < line.length && refs.length < MAX_REFS) {
      tokenScan.lastIndex = pos;
      const hit = tokenScan.exec(line);
      if (!hit) break;
      const idx = hit.index;
      const token = hit[0];

      if (token === "![") {
        // Skip image syntax ![alt](dest) cleanly so its target is not misparsed.
        const mid = nextMid(idx + 2);
        if (mid < 0) {
          pos = idx + 2;
          continue;
        }
        let tail = mid + 2;
        let depth = 1;
        while (tail < line.length && depth > 0) {
          const ch = line[tail++];
          if (ch === "\\" && (line[tail] === "(" || line[tail] === ")")) tail++;
          else if (ch === "(") depth++;
          else if (ch === ")") depth--;
        }
        pos = tail;
        continue;
      }

      if (token === "[") {
        const mid = nextMid(idx + 1);
        if (mid < 0) {
          pos = idx + 1;
          continue;
        }
        const open = nextOpen(idx + 1);
        if (open >= 0 && open < mid) {
          pos = open;
          continue;
        }
        let tail = mid + 2;
        let depth = 1;
        while (tail < line.length && depth > 0) {
          const ch = line[tail++];
          if (ch === "\\" && (line[tail] === "(" || line[tail] === ")")) tail++;
          else if (ch === "(") depth++;
          else if (ch === ")") depth--;
        }
        if (depth === 0) {
          const caption = line.slice(idx + 1, mid).replace(/^`(.+)`$/, "$1");
          const rawDest = line.slice(mid + 2, tail - 1).trim();
          addRef(rawDest, caption);
          pos = tail;
          continue;
        }
        pos = idx + 1;
        continue;
      }

      if (token === "`") {
        let ticks = 1;
        while (line.charCodeAt(idx + ticks) === 96) ticks++;
        const exhausted =
          ticks <= 30
            ? (exhaustedTickMask & (1 << (ticks - 1))) !== 0
            : exhaustedLongTicks?.has(ticks) === true;
        if (exhausted) {
          pos = idx + ticks;
          continue;
        }
        const delim = "`".repeat(ticks);
        const close = line.indexOf(delim, idx + ticks);
        if (close < 0) {
          if (ticks <= 30) exhaustedTickMask |= 1 << (ticks - 1);
          else (exhaustedLongTicks ??= new Set()).add(ticks);
          pos = idx + ticks;
          continue;
        }
        const content = line.slice(idx + ticks, close).trim();
        addRef(content, undefined);
        pos = close + ticks;
        continue;
      }

      // Bare file:///... or Windows absolute path D:/...
      addRef(token, undefined);
      pos = idx + token.length;
    }
  }

  return refs;
}
