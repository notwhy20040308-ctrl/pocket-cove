// Increment when preview eligibility or redaction becomes more restrictive.
export const previewPolicyRevision = 1;

const DEFAULT_MAX_INPUT_BYTES = 256 * 1024;
const DEFAULT_MAX_OUTPUT_BYTES = 64 * 1024;

const PEM_BEGIN = /^([ +-]?)(.*)-----BEGIN [A-Z0-9 ]*PRIVATE KEY(?: BLOCK)?-----/i;
const PEM_END = /^([ +-]?)(.*)-----END [A-Z0-9 ]*PRIVATE KEY(?: BLOCK)?-----/i;
const DIFF_BOUNDARY = /^(?:diff --git |--- |\+\+\+ |@@ -\d+)/;

const AUTH_HEADER = /(\bAuthorization\s*:\s*)(?:(?:Bearer|Basic|Token|Digest|ApiKey)\s+)?([^\s"'`,;)\]}]+)/gi;
const BEARER_TOKEN = /(\bBearer\s+)(?!\[REDACTED\])([^\s"'`,;)\]}]{4,})/gi;
const KNOWN_TOKENS = /\b(?:sk-(?:proj-|live-|test-|ant-api\d+-)?[A-Za-z0-9_-]{6,}|gh[pousr]_[A-Za-z0-9_]{8,}|github_pat_[A-Za-z0-9_]{12,}|AIza[A-Za-z0-9_-]{12,}|(?:AKIA|ASIA)[0-9A-Z]{12,}|xox[baprs]-[A-Za-z0-9-]{10,}|glpat-[A-Za-z0-9_-]{10,})/g;

// Match secret-looking assignments in .env, JSON, YAML, query-like and code literals.
const SECRET_KEY_PATTERN =
  "(?:[A-Z0-9_]+_KEY|[A-Za-z0-9_.-]*(?:api[_-]?key|app[_-]?key|access[_-]?token|refresh[_-]?token|auth[_-]?token|id[_-]?token|bearer[_-]?token|client[_-]?secret|session[_-]?secret|webhook[_-]?secret|jwt[_-]?secret|signing[_-]?key|encryption[_-]?key|private[_-]?key|secret[_-]?key|password|passwd|credential|secret|token))";

const QUOTED_ASSIGNMENT = new RegExp(
  `(^|[ +-]|[\\s{,;(\\[])(["']?${SECRET_KEY_PATTERN}["']?\\s*(?:(?<![!=<>])=(?![=>])|:(?!:))\\s*)(["'\`])((?:\\\\.|(?!\\3)[^\\\\\\r\\n])+)\\3`,
  "gi"
);

const UNQUOTED_ASSIGNMENT = new RegExp(
  `(^|[ +-]|[\\s{,;(\\[])(${SECRET_KEY_PATTERN}\\s*(?:(?<![!=<>])=(?![=>])|:(?!:))\\s*)(?!["'\`\\[{])([^\\s#;,\\)\\]}>]+)`,
  "gi"
);

const BENIGN_LITERALS = new Set(["true", "false", "null", "undefined", "none", "[redacted]", "[redacted_value]"]);

export function countLines(text, maxScanChars = Infinity) {
  if (typeof text !== "string" || !text.length) return 0;
  const limit = Math.min(text.length, maxScanChars);
  let count = 1;
  let pos = 0;
  while (pos < limit) {
    const nl = text.indexOf("\n", pos);
    const cr = text.indexOf("\r", pos);
    let br = -1;
    if (nl >= 0 && nl < limit) br = nl;
    if (cr >= 0 && cr < limit && (br < 0 || cr < br)) br = cr;
    if (br < 0) break;
    pos = text.charCodeAt(br) === 13 && br + 1 < limit && text.charCodeAt(br + 1) === 10 ? br + 2 : br + 1;
    if (pos < limit) count++;
  }
  return count;
}

function sliceUtf8Buffer(buf, maxBytes, preferLineBoundary) {
  if (buf.length <= maxBytes) {
    return { text: buf.toString("utf8"), truncated: false, byteLength: buf.length };
  }
  let end = maxBytes;
  while (end > 0 && (buf[end] & 0xc0) === 0x80) end--;
  let cut = end;
  if (preferLineBoundary && end > 0) {
    const nl = buf.lastIndexOf(10, end - 1);
    if (nl > 0 && nl >= Math.floor(end * 0.5)) {
      cut = nl;
    }
  }
  const sliced = buf.subarray(0, cut).toString("utf8");
  return { text: sliced, truncated: true, byteLength: Buffer.byteLength(sliced, "utf8") };
}

export function capUtf8Input(text, maxInputBytes = DEFAULT_MAX_INPUT_BYTES) {
  if (typeof text !== "string") return { text: "", truncated: false, byteLength: 0 };
  const limit = Math.max(0, Math.floor(maxInputBytes));
  if (text.length * 3 <= limit) {
    return { text, truncated: false, byteLength: Buffer.byteLength(text, "utf8") };
  }
  // At most `limit` UTF-16 code units are needed to cover `limit` UTF-8 bytes.
  const preSlice = text.length > limit ? text.slice(0, limit) : text;
  const wellFormed = preSlice.length && /[\uD800-\uDBFF]$/.test(preSlice) ? preSlice.slice(0, -1) : preSlice;
  const buf = Buffer.from(wellFormed, "utf8");
  const wasPreSliced = text.length > limit;
  if (!wasPreSliced && buf.length <= limit) {
    return { text: wellFormed, truncated: false, byteLength: buf.length };
  }
  const result = sliceUtf8Buffer(buf, limit, true);
  return { ...result, truncated: true };
}

export function truncateUtf8(text, maxBytes = DEFAULT_MAX_OUTPUT_BYTES, { preferLineBoundary = true } = {}) {
  if (typeof text !== "string") return { text: "", truncated: false, byteLength: 0 };
  const limit = Math.max(0, Math.floor(maxBytes));
  const buf = Buffer.from(text, "utf8");
  return sliceUtf8Buffer(buf, limit, preferLineBoundary);
}

function safeHeaderPath(rawPath, fallbackLabel) {
  const trimmed = rawPath.trim().replace(/^"(.*)"$/, "$1");
  if (trimmed === "/dev/null") return "/dev/null";
  if (fallbackLabel) return fallbackLabel;
  const stripped = trimmed.replace(/^[ab]\//, "").replaceAll("\\", "/");
  const base = stripped.split("/").filter(Boolean).at(-1);
  if (!base || base === "." || base === "..") return "file";
  return base;
}

function normalizeDiffHeaderLine(line, fileLabel) {
  if (line.startsWith("diff --git ")) {
    const match = /^diff --git\s+("?[^"\s]+"?|\S+)\s+("?[^"\s]+"?|\S+)(.*)$/.exec(line);
    if (!match) return line;
    const left = safeHeaderPath(match[1], fileLabel);
    const right = safeHeaderPath(match[2], fileLabel);
    return `diff --git a/${left} b/${right}`;
  }
  if (line.startsWith("--- ")) {
    const rest = line.slice(4).split("\t", 1)[0].trim();
    if (rest === "/dev/null") return "--- /dev/null";
    return `--- a/${safeHeaderPath(rest, fileLabel)}`;
  }
  if (line.startsWith("+++ ")) {
    const rest = line.slice(4).split("\t", 1)[0].trim();
    if (rest === "/dev/null") return "+++ /dev/null";
    return `+++ b/${safeHeaderPath(rest, fileLabel)}`;
  }
  if (line.startsWith("rename from ")) {
    return `rename from ${safeHeaderPath(line.slice(12), fileLabel)}`;
  }
  if (line.startsWith("rename to ")) {
    return `rename to ${safeHeaderPath(line.slice(10), fileLabel)}`;
  }
  return line;
}

export function redactInlineSecrets(line, { skipUnquotedAssignments = false } = {}) {
  let out = line;
  out = out.replace(AUTH_HEADER, "$1[REDACTED]");
  out = out.replace(BEARER_TOKEN, "$1[REDACTED]");
  out = out.replace(KNOWN_TOKENS, "[REDACTED]");
  if (!/[=:]/.test(out)) return out;
  out = out.replace(QUOTED_ASSIGNMENT, (full, lead, keyOp, quote, val) => {
    if (BENIGN_LITERALS.has(val.trim().toLowerCase())) return full;
    return `${lead}${keyOp}${quote}[REDACTED]${quote}`;
  });
  if (!skipUnquotedAssignments) {
    out = out.replace(UNQUOTED_ASSIGNMENT, (full, lead, keyOp, val) => {
      if (BENIGN_LITERALS.has(val.trim().toLowerCase())) return full;
      // Do not mangle code call/index expressions like `vecNorm([-0.72` into broken `[REDACTED]`.
      if (val.includes("(") || val.includes("[")) return full;
      return `${lead}${keyOp}[REDACTED]`;
    });
  }
  return out;
}

const HTML_RAW_TAG_OPEN = /<!--|<(script|style)(?=[\s>/]|$)/gi;
const HTML_SCRIPT_CLOSE = /<\/script\b[^>]*>/gi;
const HTML_STYLE_CLOSE = /<\/style\b[^>]*>/gi;

function redactHtmlLine(line, state) {
  let out = "";
  let pos = 0;
  while (pos < line.length) {
    if (state.inComment) {
      const end = line.indexOf("-->", pos);
      if (end < 0) {
        out += redactInlineSecrets(line.slice(pos));
        break;
      }
      out += redactInlineSecrets(line.slice(pos, end)) + "-->";
      pos = end + 3;
      state.inComment = false;
      continue;
    }
    if (state.pendingRawTag) {
      const gt = line.indexOf(">", pos);
      if (gt < 0) {
        out += redactInlineSecrets(line.slice(pos), { skipUnquotedAssignments: true });
        break;
      }
      const attrChunk = line.slice(pos, gt + 1);
      out += redactInlineSecrets(attrChunk, { skipUnquotedAssignments: true });
      const tag = state.pendingRawTag;
      state.pendingRawTag = null;
      if (!/\/\s*>$/.test(attrChunk)) {
        state.rawTag = tag;
      }
      pos = gt + 1;
      continue;
    }
    if (state.rawTag) {
      const closeRe = state.rawTag === "script" ? HTML_SCRIPT_CLOSE : HTML_STYLE_CLOSE;
      closeRe.lastIndex = pos;
      const m = closeRe.exec(line);
      if (!m) {
        out += redactInlineSecrets(line.slice(pos), { skipUnquotedAssignments: true });
        break;
      }
      if (m.index > pos) {
        out += redactInlineSecrets(line.slice(pos, m.index), { skipUnquotedAssignments: true });
      }
      out += m[0];
      pos = m.index + m[0].length;
      state.rawTag = null;
      continue;
    }
    HTML_RAW_TAG_OPEN.lastIndex = pos;
    const m = HTML_RAW_TAG_OPEN.exec(line);
    if (!m) {
      out += redactInlineSecrets(line.slice(pos));
      break;
    }
    if (m.index > pos) {
      out += redactInlineSecrets(line.slice(pos, m.index));
    }
    out += m[0];
    pos = m.index + m[0].length;
    if (m[0] === "<!--") {
      state.inComment = true;
    } else {
      state.pendingRawTag = m[1].toLowerCase();
    }
  }
  return out;
}

/**
 * Multi-line stateful secret redactor + bounded UTF-8 truncation.
 * Scans line-by-line within bounded input/output budgets without full-string
 * normalization or full split arrays. Preserves multi-line PEM state up to the
 * byte cutoff and never emits an uncertain trailing partial line.
 */
export function redactTextForPreview(
  text,
  {
    maxBytes = DEFAULT_MAX_OUTPUT_BYTES,
    maxInputBytes = DEFAULT_MAX_INPUT_BYTES,
    stripAbsolutePathHeaders = false,
    fileLabel,
    htmlCodeSafe = false,
    preserveCodeSyntax = false,
  } = {}
) {
  if (typeof text !== "string" || !text.length) {
    return { text: "", truncated: false, byteLength: 0 };
  }
  const inputLimit = Math.max(0, Math.floor(maxInputBytes));
  const outputLimit = Math.max(0, Math.floor(maxBytes));
  if (inputLimit === 0 || outputLimit === 0) {
    return { text: "", truncated: true, byteLength: 0 };
  }

  const htmlState = htmlCodeSafe ? { rawTag: null, pendingRawTag: null, inComment: false } : null;
  const redactLine = (value) => {
    if (preserveCodeSyntax) return redactInlineSecrets(value, { skipUnquotedAssignments: true });
    if (htmlState) return redactHtmlLine(value, htmlState);
    return redactInlineSecrets(value);
  };

  // Bound raw scanning window before any regex/newline search on giant inputs.
  // Even worst-case all-CRLF input needs at most 2*inputLimit UTF-16 code units.
  const maxRawScan = inputLimit * 2 + 64;
  const wasPreSliced = text.length > maxRawScan;
  const work = wasPreSliced ? text.slice(0, maxRawScan) : text;
  const workLen = work.length;

  const out = [];
  let inPem = false;
  let pos = 0;
  let inputBytesUsed = 0;
  let outputBytesUsed = 0;
  let truncated = false;
  let endedWithNewline = false;

  while (pos < workLen) {
    const nl = work.indexOf("\n", pos);
    const cr = work.indexOf("\r", pos);
    let lineEnd = workLen;
    if (nl >= 0) lineEnd = nl;
    if (cr >= 0 && cr < lineEnd) lineEnd = cr;

    const hasBreak = lineEnd < workLen;
    let nextPos = workLen;
    if (hasBreak) {
      nextPos = work.charCodeAt(lineEnd) === 13 && lineEnd + 1 < workLen && work.charCodeAt(lineEnd + 1) === 10
        ? lineEnd + 2
        : lineEnd + 1;
    }

    const remainingInput = inputLimit - inputBytesUsed;
    const rawSpanLen = lineEnd - pos;
    const hitSliceEndMidLine = !hasBreak && wasPreSliced;

    if (hitSliceEndMidLine || rawSpanLen > remainingInput) {
      truncated = true;
      if (inPem || out.length > 0) break;
      // Very first line alone exceeds input budget: bound, redact, then slice cleanly.
      const prefixLen = Math.min(rawSpanLen, Math.min(inputLimit, outputLimit + 4096));
      let head = work.slice(pos, pos + prefixLen);
      if (head.length && /[\uD800-\uDBFF]$/.test(head)) head = head.slice(0, -1);
      head = head.toWellFormed();
      const beginMatch = PEM_BEGIN.exec(head);
      if (beginMatch) {
        const diffPrefix = stripAbsolutePathHeaders && beginMatch[1] ? beginMatch[1] : "";
        const marker = `${diffPrefix}[REDACTED PRIVATE KEY]`;
        const markerBytes = Buffer.byteLength(marker, "utf8");
        if (markerBytes <= outputLimit) {
          out.push(marker);
          outputBytesUsed = markerBytes;
        }
        break;
      }
      let line = stripAbsolutePathHeaders ? normalizeDiffHeaderLine(head, fileLabel) : head;
      line = redactLine(line);
      const sliced = sliceUtf8Buffer(Buffer.from(line, "utf8"), outputLimit, false);
      return { text: sliced.text, truncated: true, byteLength: sliced.byteLength };
    }

    let rawLine = work.slice(pos, lineEnd).toWellFormed();
    const rawLineBytes = Buffer.byteLength(rawLine, "utf8");
    const nlBytes = hasBreak ? 1 : 0;

    if (inputBytesUsed + rawLineBytes > inputLimit) {
      truncated = true;
      if (inPem || out.length > 0) break;
      const beginMatch = PEM_BEGIN.exec(rawLine);
      if (beginMatch) {
        const diffPrefix = stripAbsolutePathHeaders && beginMatch[1] ? beginMatch[1] : "";
        const marker = `${diffPrefix}[REDACTED PRIVATE KEY]`;
        const markerBytes = Buffer.byteLength(marker, "utf8");
        if (markerBytes <= outputLimit) {
          out.push(marker);
          outputBytesUsed = markerBytes;
        }
        break;
      }
      const capped = capUtf8Input(rawLine, Math.min(inputLimit, outputLimit + 4096));
      let line = stripAbsolutePathHeaders ? normalizeDiffHeaderLine(capped.text, fileLabel) : capped.text;
      line = redactLine(line);
      const sliced = sliceUtf8Buffer(Buffer.from(line, "utf8"), outputLimit, false);
      return { text: sliced.text, truncated: true, byteLength: sliced.byteLength };
    }

    inputBytesUsed += rawLineBytes + nlBytes;
    endedWithNewline = hasBreak;

    if (inPem) {
      if (PEM_END.test(rawLine)) {
        inPem = false;
        pos = nextPos;
        if (inputBytesUsed >= inputLimit && pos < text.length) {
          truncated = true;
          break;
        }
        continue;
      }
      if (stripAbsolutePathHeaders && DIFF_BOUNDARY.test(rawLine)) {
        inPem = false;
      } else {
        pos = nextPos;
        if (inputBytesUsed >= inputLimit && pos < text.length) {
          truncated = true;
          break;
        }
        continue;
      }
    }

    const beginMatch = PEM_BEGIN.exec(rawLine);
    if (beginMatch) {
      const diffPrefix = stripAbsolutePathHeaders && beginMatch[1] ? beginMatch[1] : "";
      const marker = `${diffPrefix}[REDACTED PRIVATE KEY]`;
      const markerBytes = Buffer.byteLength(marker, "utf8");
      const sepBytes = out.length > 0 ? 1 : 0;
      if (outputBytesUsed + sepBytes + markerBytes > outputLimit) {
        truncated = true;
        break;
      }
      out.push(marker);
      outputBytesUsed += sepBytes + markerBytes;
      if (!PEM_END.test(rawLine)) {
        inPem = true;
      }
      pos = nextPos;
      if (inputBytesUsed >= inputLimit && pos < text.length) {
        truncated = true;
        break;
      }
      continue;
    }

    let line = stripAbsolutePathHeaders ? normalizeDiffHeaderLine(rawLine, fileLabel) : rawLine;
    line = redactLine(line);
    const lineBytes = Buffer.byteLength(line, "utf8");
    const sepBytes = out.length > 0 ? 1 : 0;
    if (outputBytesUsed + sepBytes + lineBytes > outputLimit) {
      truncated = true;
      if (out.length === 0) {
        const sliced = sliceUtf8Buffer(Buffer.from(line, "utf8"), outputLimit, false);
        return { text: sliced.text, truncated: true, byteLength: sliced.byteLength };
      }
      break;
    }

    out.push(line);
    outputBytesUsed += sepBytes + lineBytes;
    pos = nextPos;

    if (inputBytesUsed >= inputLimit && pos < text.length) {
      truncated = true;
      break;
    }
  }

  if (!truncated && endedWithNewline) {
    if (outputBytesUsed + 1 <= outputLimit) {
      out.push("");
      outputBytesUsed += 1;
    } else {
      truncated = true;
    }
  }

  return {
    text: out.join("\n"),
    truncated,
    byteLength: outputBytesUsed,
  };
}
