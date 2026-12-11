import { readdir, readFile, realpath, stat } from "node:fs/promises";
import { join, relative } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { iso, message } from "../../shared/common.mjs";
import { safePath, nativeId } from "../shared/desktop.mjs";
import { toolArgs, toolText } from "../history/turn-changes.mjs";
import { toolActivity } from "../history/tool-activity.mjs";
import { readAgentMessage } from "./sqlite-fallback.mjs";
import { subagentLink } from "../../contracts/subagent-link.mjs";

// The child's first agent_message retains the actual originating tool call, not just its rendered text.
function storedReceipt(file, id) {
  const db = new DatabaseSync(file, { readOnly: true });
  try {
    if (db.prepare("SELECT cascade_id FROM trajectory_meta LIMIT 1").get()?.cascade_id !== id) return;
    const row = db.prepare("SELECT step_payload FROM steps WHERE idx=0 AND step_type=101 AND length(step_payload)<=4194304").get();
    return readAgentMessage(row?.step_payload, true);
  } finally { db.close(); }
}

export function subagentInvocation(receipt, id, parent) {
  const tool = receipt?.sourceMetadata?.tool;
  if (receipt?.recipient !== id || receipt.sender !== parent || tool?.conversationId !== parent ||
      tool.toolCall?.name !== "invoke_subagent") return;
  let args;
  try { args = JSON.parse(tool.toolCall.argumentsJson); } catch { return; }
  const name = value => typeof value === "string" ? value.trim().split(/[\r\n]/, 1)[0].slice(0, 160) : "";
  const role = name(args?.Role) || name(args?.TypeName);
  const prompt = typeof args?.Prompt === "string" ? args.Prompt : "";
  if (role || prompt.trim()) return { role, prompt, parent };
}

export function subagentAssignments(brain, source, options = {}) {
  const maxEntries = options.maxEntries ?? 2048;
  const missTtlMs = options.missTtlMs ?? 30_000;
  const clock = options.clock ?? Date.now;
  const cache = new Map();
  async function read(id, parent) {
    const file = await source.resolveNative(id).catch(() => undefined);
    if (file) {
      try {
        const result = subagentInvocation(storedReceipt(file, id), id, parent);
        if (result) return { result };
      } catch { /* The immutable message receipt also exists in transcript-only exports. */ }
    }
    const mailFiles = [];
    const childMail = join(id, ".system_generated", "messages");
    const root = await realpath(brain);
    const folder = await realpath(join(root, childMail)).catch(() => undefined);
    if (!folder || relative(root, folder) !== childMail) return { result: undefined, mailFiles };
    for (const entry of await readdir(folder, { withFileTypes: true })) {
      if (!entry.isFile() || !entry.name.endsWith(".json") || !nativeId.test(entry.name.slice(0, -5))) continue;
      const path = await safePath(join(folder, entry.name), folder).catch(() => undefined);
      if (!path) continue;
      try {
        const info = await stat(path);
        mailFiles.push([path, info.size, info.mtimeMs]);
        if (info.size > 1024 * 1024) continue;
        const receipt = JSON.parse(await readFile(path, "utf8"));
        if (receipt.id !== entry.name.slice(0, -5)) continue;
        const result = subagentInvocation(receipt, id, parent);
        if (result) return { result };
      } catch { /* A receipt can still be arriving. */ }
    }
    return { result: undefined, mailFiles };
  }
  async function mailUnchanged(mailFiles) {
    if (!mailFiles?.length) return true;
    const checks = await Promise.all(mailFiles.map(([path, size, mtimeMs]) =>
      stat(path).then(info => info.size === size && info.mtimeMs === mtimeMs, () => false)));
    return checks.every(Boolean);
  }
  return async (id, family) => {
    const parent = family?.parentSessionId?.slice("antigravity:".length);
    if (!parent || !nativeId.test(parent) || id === parent) return;
    const key = parent + ":" + id;
    const now = clock();
    const cached = cache.get(key);
    if (cached && cached.expiresAt > now && await mailUnchanged(cached.mailFiles)) {
      cache.delete(key);
      cache.set(key, cached);
      return cached.value;
    }
    const task = read(id, parent).catch(() => ({ result: undefined, mailFiles: [] }));
    const entry = { value: task.then(outcome => outcome.result), expiresAt: Infinity };
    cache.delete(key);
    cache.set(key, entry);
    if (cache.size > maxEntries) cache.delete(cache.keys().next().value);
    const { result, mailFiles } = await task;
    if (cache.get(key) === entry) {
      if (result) {
        entry.value = result;
        entry.expiresAt = Infinity;
      } else if (missTtlMs > 0) {
        entry.value = undefined;
        entry.mailFiles = mailFiles;
        entry.expiresAt = clock() + missTtlMs;
      } else {
        cache.delete(key);
      }
    }
    return result;
  };
}

export function assignmentMessage(dispatch, at) {
  if (dispatch?.prompt.trim()) return { ...message("ag-0", "user", dispatch.prompt, iso(at)),
    subagentLink: subagentLink("antigravity:" + dispatch.parent, "父会话", "spawn", "inbound") };
}

// toolSummary is the public action caption. The native planner's private thinking is never a message source.
export function stepCaption(name, args) {
  const caption = toolText(toolArgs(args).toolSummary);
  if (caption && caption.length <= 160 && !/[\u0000-\u001f\u007f]/.test(caption)) return caption;
  return toolActivity(name, args).detailSummary;
}

export function processMessage(step, at, titles) {
  if (titles.length) return message("ag-" + step, "assistant", [...new Set(titles)].join("；"), iso(at), "final", { phase: "commentary" });
}
