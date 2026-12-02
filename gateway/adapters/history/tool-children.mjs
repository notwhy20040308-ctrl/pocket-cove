import { commandReceipt, fileLabel } from "./command-summary.mjs";
import { buildCodexFileChangeDiff, hasCodexFileChangeDiff } from "./file-diff.mjs";

const limit = 32;
const safeId = /^[\w.-]{1,100}$/;
const maxCountScanChars = 512 * 1024;
const states = { completed: "returned", failed: "failed", declined: "declined", in_progress: "running" };

function lineCount(text) {
  if (typeof text !== "string") return;
  if (!text.length) return 0;
  const end = Math.min(text.length, maxCountScanChars);
  let count = 1;
  let pos = 0;
  while ((pos = text.indexOf("\n", pos)) !== -1 && pos < end) {
    pos++;
    if (pos < end) count++;
  }
  return count;
}

function diffCounts(diff) {
  if (typeof diff !== "string") return {};
  const end = Math.min(diff.length, maxCountScanChars);
  let added = 0, removed = 0, inHunk = false, pos = 0;
  while (pos < end) {
    let nl = diff.indexOf("\n", pos);
    if (nl < 0 || nl > end) {
      if (nl < 0 && end === diff.length) nl = end;
      else break;
    }
    if (diff.startsWith("@@ ", pos)) inHunk = true;
    else if (inHunk && nl > pos) {
      const code = diff.charCodeAt(pos);
      if (code === 43) added++;
      else if (code === 45) removed++;
    }
    pos = nl + 1;
  }
  return inHunk ? { added, removed } : {};
}

export function nativeToolChildren(item) {
  if (typeof item?.id !== "string" || !safeId.test(item.id)) return [];
  const state = Object.hasOwn(states, item.status) ? states[item.status] : "unknown";
  if (item.type === "CommandExecution") {
    const exitCode = Number.isSafeInteger(item.exit_code) ? item.exit_code : undefined;
    return [{ id: item.id, kind: "command", ...commandReceipt(item.command),
      state: exitCode === undefined ? state : exitCode === 0 ? "returned" : "failed", exitCode }];
  }
  if (item.type !== "FileChange" || !item.changes || typeof item.changes !== "object" || Array.isArray(item.changes)) return [];
  return Object.entries(item.changes).slice(0, limit + 1).flatMap(([path, change], index) => {
    if (!change || !["add", "update", "delete"].includes(change.type)) return [];
    const id = item.id + ":" + index;
    const target = fileLabel(path);
    if (state !== "returned") return [{ id, kind: "file", target, state: "unknown" }];
    const movedTo = fileLabel(change.move_path);
    const op = change.move_path ? "move" : change.type;
    const counts = Number.isSafeInteger(change.added) && Number.isSafeInteger(change.removed)
      ? { added: change.added, removed: change.removed }
      : change.type === "update" ? diffCounts(change.unified_diff)
        : { added: change.type === "add" ? lineCount(change.content) : 0,
            removed: change.type === "delete" ? lineCount(change.content) : 0 };
    const hasDiff = hasCodexFileChangeDiff(path, change, state);
    return [{ id, kind: "file", op, target, movedTo, state, ...counts, ...(hasDiff ? { hasDiff: true } : {}) }];
  });
}

export function nativeToolChildDiff(item, childId, workspace) {
  if (typeof item?.id !== "string" || !safeId.test(item.id) || typeof childId !== "string") return undefined;
  const prefix = item.id + ":";
  if (!childId.startsWith(prefix)) return undefined;
  const state = Object.hasOwn(states, item.status) ? states[item.status] : "unknown";
  if (state !== "returned" || item.type !== "FileChange" || !item.changes || typeof item.changes !== "object" || Array.isArray(item.changes)) {
    return undefined;
  }
  const indexText = childId.slice(prefix.length);
  if (!/^\d{1,3}$/.test(indexText)) return undefined;
  const targetIndex = Number(indexText);
  const entries = Object.entries(item.changes).slice(0, limit + 1);
  if (targetIndex < 0 || targetIndex >= entries.length) return undefined;
  const [path, change] = entries[targetIndex];
  if (!change || !["add", "update", "delete"].includes(change.type)) return undefined;
  return buildCodexFileChangeDiff(path, change, state, { childId, workspace });
}

export const codexExec = item => item?.type === "custom_tool_call" &&
  (item.name === "exec" || item.name === "functions.exec") && (!item.namespace || item.namespace === "functions");

export const childDetailLimit = limit;
