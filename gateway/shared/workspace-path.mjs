import { realpathSync } from "node:fs";
import { isAbsolute } from "node:path";

export function workspaceKey(value) {
  if (typeof value !== "string") return "";
  const path = value.replaceAll("\\", "/").replace(/^\/\/\?\/UNC\//i, "//").replace(/^\/\/\?\//, "");
  if (/^[a-z]:\/$/i.test(path) || path === "/") return path.toLowerCase();
  const trimmed = path.replace(/\/+$/, "");
  return /^[a-z]:\//i.test(path) || path.startsWith("//") ? trimmed.toLowerCase() : trimmed;
}

export function realWorkspace(value) {
  if (typeof value !== "string" || !isAbsolute(value)) return "";
  try { return workspaceKey(realpathSync.native(value)); }
  catch { return ""; }
}

export function containsWorkspace(root, path) {
  return root && (root === path || path.startsWith(root.endsWith("/") ? root : root + "/"));
}
