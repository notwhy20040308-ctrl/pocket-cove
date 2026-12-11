import { posix, win32 } from "node:path";
import { countLines, redactTextForPreview } from "../../shared/document-redaction.mjs";
import { fileLabel } from "./command-summary.mjs";
import { shortName, toolText } from "./turn-changes.mjs";
import { reviewFile } from "../../contracts/review-file.mjs";

function attachFile(diff, raw, workspace) {
  raw = toolText(raw);
  if (!diff || typeof raw !== "string" || typeof workspace !== "string") return diff;
  const paths = win32.isAbsolute(workspace) && /^[A-Za-z]:/.test(workspace) ? win32 : posix;
  if (!paths.isAbsolute(workspace) || (!paths.isAbsolute(raw) && /^[A-Za-z]:|^[/\\]/.test(raw))) return diff;
  const file = paths.resolve(workspace, raw);
  const rel = paths.relative(workspace, file);
  if (rel && !paths.isAbsolute(rel) && !rel.split(paths.sep).includes("..")) {
    Object.defineProperty(diff, reviewFile, { value: paths === win32 ? file.toLowerCase() : file });
  }
  return diff;
}

const MAX_DIFF_OUTPUT_BYTES = 65536;
const MAX_DIFF_INPUT_BYTES = 256 * 1024;
const MAX_DIFF_COUNT_SCAN_CHARS = 512 * 1024;
const MAX_RAW_ARGS_STRING = MAX_DIFF_INPUT_BYTES + 16384;

const SENSITIVE_PATH =
  /(?:^|[\\/])(?:\.git|\.ssh|\.aws|\.system_generated|keys|secrets?|credentials?|node_modules|\.env(?:\.|$)|id_(?:rsa|ed25519)|[^\\/]*\.(?:pem|p12|pfx|key))(?:[\\/]|$)/i;

function parseBoundedArgs(raw) {
  if (raw && typeof raw === "object" && !Array.isArray(raw)) return raw;
  if (typeof raw !== "string" || raw.length > MAX_RAW_ARGS_STRING) return {};
  try {
    const parsed = JSON.parse(raw);
    return parsed && typeof parsed === "object" && !Array.isArray(parsed) ? parsed : {};
  } catch {
    return {};
  }
}

function isJsonQuotedString(value) {
  if (typeof value !== "string" || value.length < 2 || !value.startsWith('"') || !value.endsWith('"')) return false;
  try {
    return typeof JSON.parse(value) === "string";
  } catch {
    return false;
  }
}

function unwrapArgString(value, jsonEncoded) {
  if (typeof value !== "string") return undefined;
  if (!jsonEncoded) return value;
  if (value.startsWith('"') && value.endsWith('"')) {
    try {
      const parsed = JSON.parse(value);
      if (typeof parsed === "string") return parsed;
    } catch {
      return value;
    }
  }
  return value;
}

export function safeDiffPath(rawPath, workspace) {
  const value = toolText(rawPath);
  if (!value || value.length > 500 || /[\x00-\x1f]/.test(value) || SENSITIVE_PATH.test(value)) return undefined;
  const base = fileLabel(value);
  if (!base) return undefined;

  if (typeof workspace === "string" && /^[A-Za-z]:[\\/]/.test(workspace) && /^[A-Za-z]:[\\/]/.test(value)) {
    const ws = win32.normalize(workspace).replace(/[\\]+$/, "");
    const target = win32.normalize(value);
    const rel = win32.relative(ws.toLowerCase(), target.toLowerCase());
    if (rel && rel !== ".." && !rel.startsWith("..\\") && !win32.isAbsolute(rel)) {
      const preserved = win32.relative(ws, target).replaceAll("\\", "/");
      if (preserved && preserved.length <= 240 && !SENSITIVE_PATH.test(preserved)) {
        return preserved;
      }
    }
  } else if (
    typeof workspace === "string" &&
    workspace.startsWith("/") && !workspace.startsWith("//") && !workspace.includes("\\") &&
    value.startsWith("/") && !value.startsWith("//") && !value.includes("\\")
  ) {
    const ws = posix.normalize(workspace).replace(/\/+$/, "");
    const target = posix.normalize(value);
    const rel = posix.relative(ws, target);
    if (rel && rel !== ".." && !rel.startsWith("../") && !posix.isAbsolute(rel)) {
      if (rel.length <= 240 && !SENSITIVE_PATH.test(rel)) {
        return rel;
      }
    }
  } else if (!/^[A-Za-z]:[\\/]/.test(value) && !value.startsWith("/") && !value.startsWith("\\")) {
    const cleaned = value.replaceAll("\\", "/").replace(/^\.\//, "");
    if (cleaned && cleaned.length <= 240 && !cleaned.split("/").some((part) => !part || part === "." || part === "..") && !SENSITIVE_PATH.test(cleaned)) {
      return cleaned;
    }
  }
  return base;
}

function boundedDiffCounts(diff, maxScanChars = MAX_DIFF_COUNT_SCAN_CHARS) {
  if (typeof diff !== "string") return { added: 0, removed: 0 };
  let added = 0;
  let removed = 0;
  let inHunk = false;
  let pos = 0;
  const limit = Math.min(diff.length, maxScanChars);
  while (pos < limit) {
    let end = diff.indexOf("\n", pos);
    if (end < 0 || end > limit) {
      if (end < 0 && limit === diff.length) end = limit;
      else break;
    }
    if (diff.startsWith("@@ ", pos)) {
      inHunk = true;
    } else if (inHunk && end > pos) {
      const code = diff.charCodeAt(pos);
      if (code === 43) added++;
      else if (code === 45) removed++;
    }
    pos = end + 1;
  }
  return { added, removed };
}

/**
 * Append prefixed diff lines directly from raw content without allocating a
 * full normalized copy or full `.split()` array. Stops at a safe line boundary
 * once `maxBytes` UTF-8 bytes are reached.
 */
function appendPrefixedBoundedLines(out, content, prefix, maxBytes) {
  if (typeof content !== "string" || !content.length) {
    return { linesAdded: 0, truncated: false };
  }
  const maxRawScan = maxBytes * 2 + 64;
  const wasPreSliced = content.length > maxRawScan;
  const work = wasPreSliced ? content.slice(0, maxRawScan) : content;
  const workLen = work.length;
  let pos = 0;
  let usedBytes = 0;
  let linesAdded = 0;
  let truncated = false;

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

    const rawSpanLen = lineEnd - pos;
    if ((!hasBreak && wasPreSliced) || rawSpanLen > maxBytes - usedBytes) {
      truncated = true;
      if (linesAdded > 0) break;
      let head = work.slice(pos, pos + Math.max(0, maxBytes - usedBytes));
      if (head.length && /[\uD800-\uDBFF]$/.test(head)) head = head.slice(0, -1);
      out.push(prefix + head);
      linesAdded++;
      break;
    }

    const line = work.slice(pos, lineEnd);
    const lineBytes = Buffer.byteLength(line, "utf8") + 2; // prefix + newline
    if (usedBytes + lineBytes > maxBytes) {
      truncated = true;
      if (linesAdded === 0) {
        out.push(prefix + line);
        linesAdded++;
      }
      break;
    }

    out.push(prefix + line);
    usedBytes += lineBytes;
    linesAdded++;
    pos = nextPos;

    if (usedBytes >= maxBytes && pos < content.length) {
      truncated = true;
      break;
    }
  }

  return { linesAdded, truncated };
}

export function hasCodexFileChangeDiff(rawPath, change, state) {
  if (state !== "returned" || !change || !safeDiffPath(rawPath)) return false;
  if (change.move_path && !safeDiffPath(change.move_path)) return false;
  if (change.type === "update") {
    return typeof change.unified_diff === "string" && change.unified_diff.length > 0;
  }
  if (change.type === "add" || change.type === "delete") {
    return typeof change.content === "string";
  }
  return false;
}

export function buildCodexFileChangeDiff(rawPath, change, state, options = {}) {
  if (change?.move_path && !safeDiffPath(change.move_path, options.workspace)) return undefined;
  return attachFile(codexDiff(rawPath, change, state, options), rawPath, options.workspace);
}

function codexDiff(rawPath, change, state, { childId, workspace } = {}) {
  if (state !== "returned" || !change || typeof childId !== "string" || !childId) return undefined;
  const displayPath = safeDiffPath(rawPath, workspace);
  if (!displayPath) return undefined;

  if (change.type === "update") {
    if (typeof change.unified_diff !== "string" || !change.unified_diff.length) return undefined;
    const { added, removed } =
      Number.isSafeInteger(change.added) && Number.isSafeInteger(change.removed)
        ? { added: change.added, removed: change.removed }
        : boundedDiffCounts(change.unified_diff);
    const op = change.move_path ? "move" : "update";
    const redacted = redactTextForPreview(change.unified_diff, {
      maxBytes: MAX_DIFF_OUTPUT_BYTES,
      maxInputBytes: MAX_DIFF_INPUT_BYTES,
      stripAbsolutePathHeaders: true,
      fileLabel: displayPath,
    });
    return {
      childId,
      path: displayPath,
      op,
      diffScope: "unified",
      added,
      removed,
      diff: redacted.text,
      truncated: redacted.truncated,
      byteLength: redacted.byteLength,
    };
  }

  if (change.type === "add" || change.type === "delete") {
    if (typeof change.content !== "string") return undefined;
    const isAdd = change.type === "add";
    const totalLines = countLines(change.content, MAX_DIFF_COUNT_SCAN_CHARS);
    const header = isAdd
      ? `--- /dev/null\n+++ b/${displayPath}`
      : `--- a/${displayPath}\n+++ /dev/null`;
    const bodyLines = [];
    const { linesAdded, truncated: bodyTruncated } = appendPrefixedBoundedLines(
      bodyLines,
      change.content,
      isAdd ? "+" : "-",
      MAX_DIFF_INPUT_BYTES
    );
    const body = linesAdded
      ? `${header}\n@@ ${isAdd ? `-0,0 +1,${linesAdded}` : `-1,${linesAdded} +0,0`} @@\n${bodyLines.join("\n")}`
      : header;
    const redacted = redactTextForPreview(body, {
      maxBytes: MAX_DIFF_OUTPUT_BYTES,
      maxInputBytes: MAX_DIFF_INPUT_BYTES + 4096,
      stripAbsolutePathHeaders: true,
      fileLabel: displayPath,
    });
    return {
      childId,
      path: displayPath,
      op: change.type,
      diffScope: "unified",
      added: isAdd ? totalLines : 0,
      removed: isAdd ? 0 : totalLines,
      diff: redacted.text,
      truncated: bodyTruncated || redacted.truncated,
      byteLength: redacted.byteLength,
    };
  }

  return undefined;
}

function extractAntigravityFileArgs(name, raw) {
  const method = shortName(name);
  if (method !== "edit_file" && method !== "write_file" && method !== "replace_file_content") {
    return undefined;
  }
  const args = parseBoundedArgs(raw);
  const rawPath = args.Path ?? args.path ?? args.TargetFile ?? args.AbsolutePath ?? args.filePath;
  if (typeof rawPath !== "string") return undefined;
  const jsonEncoded = isJsonQuotedString(rawPath);

  if (method === "write_file") {
    const content = unwrapArgString(args.Content ?? args.content ?? args.CodeContent, jsonEncoded);
    if (typeof content !== "string") return undefined;
    return { kind: "write", rawPath, content };
  }

  const target = unwrapArgString(args.Target ?? args.target ?? args.TargetContent, jsonEncoded);
  const replacement = unwrapArgString(args.Replacement ?? args.replacement ?? args.ReplacementContent, jsonEncoded);
  if (typeof target !== "string" || typeof replacement !== "string") return undefined;
  return { kind: "edit", rawPath, target, replacement };
}

/**
 * Lightweight capability probe for emitting `hasDiff: true` in run-trace lists
 * without re-parsing full JSON payloads or unwrapping large body strings.
 */
export function canAntigravityFileDiffCall(name, raw, preParsedArgs) {
  const method = shortName(name);
  if (method !== "edit_file" && method !== "write_file" && method !== "replace_file_content") {
    return false;
  }
  let args;
  if (preParsedArgs && typeof preParsedArgs === "object" && !Array.isArray(preParsedArgs) && Object.keys(preParsedArgs).length > 0) {
    args = preParsedArgs;
  } else if (raw && typeof raw === "object" && !Array.isArray(raw)) {
    args = raw;
  } else {
    args = parseBoundedArgs(raw);
  }
  const rawPath = args.Path ?? args.path ?? args.TargetFile ?? args.AbsolutePath ?? args.filePath;
  if (typeof rawPath !== "string" || !safeDiffPath(rawPath)) return false;
  if (method === "write_file") {
    return typeof (args.Content ?? args.content ?? args.CodeContent) === "string";
  }
  return (
    typeof (args.Target ?? args.target ?? args.TargetContent) === "string" &&
    typeof (args.Replacement ?? args.replacement ?? args.ReplacementContent) === "string"
  );
}

export function hasAntigravityFileDiff(name, raw, state, preParsedArgs) {
  return state === "returned" && canAntigravityFileDiffCall(name, raw, preParsedArgs);
}

export function buildAntigravityFileDiff(name, raw, state, { childId, includeDiff = false, workspace } = {}) {
  if (state !== "returned") return undefined;
  // Single-file Antigravity tools accept omitted childId (with includeDiff=1) or childId="0".
  if (childId !== undefined) {
    if (childId !== "0") return undefined;
  } else if (!includeDiff) {
    return undefined;
  }

  const parsed = extractAntigravityFileArgs(name, raw);
  if (!parsed) return undefined;
  return attachFile(agDiff(parsed, workspace), parsed.rawPath, workspace);
}

function agDiff(parsed, workspace) {
  const displayPath = safeDiffPath(parsed.rawPath, workspace);
  if (!displayPath) return undefined;

  if (parsed.kind === "write") {
    // Never fake every line as `+` added when create vs overwrite is unknown.
    const redacted = redactTextForPreview(parsed.content, {
      maxBytes: MAX_DIFF_OUTPUT_BYTES,
      maxInputBytes: MAX_DIFF_INPUT_BYTES,
      stripAbsolutePathHeaders: false,
    });
    return {
      childId: "0",
      path: displayPath,
      op: "write",
      diffScope: "snapshot",
      added: 0,
      removed: 0,
      diff: redacted.text,
      truncated: redacted.truncated,
      byteLength: redacted.byteLength,
    };
  }

  // edit_file / replace_file_content -> snippet diff
  const removed = countLines(parsed.target, MAX_DIFF_COUNT_SCAN_CHARS);
  const added = countLines(parsed.replacement, MAX_DIFF_COUNT_SCAN_CHARS);
  const halfBudget = Math.floor(MAX_DIFF_INPUT_BYTES / 2);
  const diffLines = [`--- a/${displayPath}\n+++ b/${displayPath}\n@@ -1,${removed} +1,${added} @@`];
  const targetPart = appendPrefixedBoundedLines(diffLines, parsed.target, "-", halfBudget);
  const replacementPart = appendPrefixedBoundedLines(diffLines, parsed.replacement, "+", halfBudget);
  const redacted = redactTextForPreview(diffLines.join("\n"), {
    maxBytes: MAX_DIFF_OUTPUT_BYTES,
    maxInputBytes: MAX_DIFF_INPUT_BYTES + 4096,
    stripAbsolutePathHeaders: true,
    fileLabel: displayPath,
  });
  return {
    childId: "0",
    path: displayPath,
    op: "edit",
    diffScope: "snippet",
    added,
    removed,
    diff: redacted.text,
    truncated: targetPart.truncated || replacementPart.truncated || redacted.truncated,
    byteLength: redacted.byteLength,
  };
}
