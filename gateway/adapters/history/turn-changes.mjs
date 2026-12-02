import { win32 } from "node:path";
import { words } from "../../shared/text-and-date.mjs";
export { dateStamp, words } from "../../shared/text-and-date.mjs";

export function toolArgs(raw) {
  if (raw && typeof raw === "object") return raw;
  if (typeof raw !== "string" || raw.length > 64 * 1024) return {};
  try { return JSON.parse(raw) ?? {}; } catch { return {}; }
}
export const shortName = name => String(name ?? "").split(/__|\./).at(-1);
export function toolText(value) {
  if (typeof value !== "string") return;
  let text = value.trim();
  for (let depth = 0; depth < 3 && text.length >= 2 && text.startsWith('"') && text.endsWith('"'); depth++) {
    try { text = JSON.parse(text).trim(); }
    catch {
      text = text.slice(1, -1).trim();
      break;
    }
  }
  return text;
}

export const dirnameLabel = path => typeof path === "string" ? words(win32.basename(path.replace(/[\\/]+$/, "")), 56) : undefined;

function pathEvidence(raw, op) {
  const value = toolText(raw);
  if (!value || value.length > 260 || /[\x00-\x1f]|:\/\/|(?:^|[/\\])(?:\.env(?:\.|$)|[^/\\]*(?:credential|private[_-]?key|secret)[^/\\]*)(?:[/\\]|$)/i.test(value)) return;
  const path = value.trim().replaceAll("\\", "/").replace(/^\.\//, "");
  if (!path || path === ".") return;
  return { path, basename: win32.basename(path), op };
}

export function changesFromCall(name, raw) {
  const method = shortName(name);
  const args = toolArgs(raw);
  const path = args.path ?? args.Path ?? args.filePath ?? args.AbsolutePath ?? args.TargetFile;
  let files = [];
  if (/^(?:edit_file|replace_file_content|write_file|delete_file)$/.test(method)) {
    files = [pathEvidence(path, method === "write_file" ? "write" : method === "delete_file" ? "delete" : "edit")];
  } else if (method === "apply_patch") {
    const text = typeof args === "string" ? args : args.patch ?? args.input ?? raw;
    if (typeof text === "string") {
      const ops = { Update: "edit", Add: "write", Delete: "delete" };
      files = [...text.slice(0, 64 * 1024).matchAll(/^\*\*\* (Update|Add|Delete) File: (.+)$/gm)]
        .slice(0, 20).map(([,verb,file]) => pathEvidence(file, ops[verb]));
    }
  }
  const command = args.cmd ?? args.command ?? args.CommandLine ?? args.code;
  const commit = typeof command === "string" && /\bcommit\b/.test(command.slice(0, 64 * 1024));
  return { files: files.filter(Boolean), commit };
}

export function commitsFromOutput(raw) {
  const text = typeof raw === "string" ? raw.slice(0, 16384) : raw?.output ?? raw?.text;
  if (typeof text !== "string") return [];
  return [...text.matchAll(/(?:^|\n)\[[^\[\]\r\n]{1,160} ([a-f0-9]{7,40})\] ([^\r\n]{1,200})/gm)].slice(0, 5)
    .map(([,sha,summary]) => ({ sha: sha.slice(0, 12), summary: words(summary, 96) }));
}

export function changeSet() {
  const files = new Map(), commits = new Map(), docs = new Map();
  function put(map, key, item, max) {
    map.delete(key);
    map.set(key, item);
    if (map.size > max) map.delete(map.keys().next().value);
  }
  return {
    files(changed = []) {
      for (const file of changed) {
        const key = /^[A-Za-z]:\//.test(file.path) ? file.path.toLowerCase() : file.path;
        put(files, key, { ...file, count: 1 + (files.get(key)?.count ?? 0) }, 20);
        if (file.op === "delete") docs.delete(key);
        else if (/\.(?:md|mdx)$/i.test(file.path)) {
          put(docs, key, { path: file.path, title: words(file.basename.replace(/\.[^.]+$/, ""), 64) }, 5);
        }
      }
    },
    commits(changed = []) {
      for (const item of changed) {
        const duplicate = [...commits.keys()].find(id => item.sha.startsWith(id) || id.startsWith(item.sha));
        put(commits, duplicate ?? item.sha, item, 5);
      }
    },
    snapshot() {
      if (files.size || commits.size || docs.size) return { files: [...files.values()], commits: [...commits.values()], docs: [...docs.values()] };
    },
  };
}
