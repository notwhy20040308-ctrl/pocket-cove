import { readdir, readFile } from "node:fs/promises";
import { basename, join } from "node:path";
import { sha } from "../../shared/common.mjs";

export const validSlashName = value => typeof value === "string" && /^[\p{L}\p{N}_][\p{L}\p{N}_.-]{0,127}$/u.test(value);

export async function optionalFile(path) {
  try { return await readFile(path, "utf8"); }
  catch (error) { if (!["ENOENT", "ENOTDIR"].includes(error.code)) throw error; }
}

export async function children(path) {
  try { return (await readdir(path, { withFileTypes: true })).sort((a, b) => a.name.localeCompare(b.name, "en")); }
  catch (error) { if (["ENOENT", "ENOTDIR"].includes(error.code)) return []; throw error; }
}

// Read the display fields only. Execution uses the original file or its unmodified body.
async function markdown(path, fallback, skill) {
  const raw = await optionalFile(path);
  if (!raw) return;
  const text = raw.replace(/^\uFEFF/, "");
  const header = /^---\r?\n([\s\S]*?)\r?\n---[ \t]*(?:\r?\n|$)/.exec(text);
  const body = text.slice(header?.[0].length ?? 0);
  function field(name) {
    const lines = header?.[1].split(/\r?\n/) ?? [];
    const index = lines.findIndex(line => line.startsWith(name + ":"));
    if (index < 0) return "";
    let value = lines[index].slice(name.length + 1).trim();
    if (/^[|>][-+]?$/.test(value)) value = "";
    for (let i = index + 1; i < lines.length && /^\s/.test(lines[i]); i++) value += " " + lines[i].trim();
    return value.trim().replace(/^(["'])(.*)\1$/, "$2");
  }
  const name = (skill && field("name")) || fallback;
  if (!validSlashName(name)) return;
  return { name, path, description: field("description") || name, revision: sha(raw), ...(skill ? {} : { body }) };
}

export async function skillsIn(root) {
  const entries = await children(root);
  const files = entries.filter(e => !e.name.startsWith(".") && (e.isDirectory() || e.isSymbolicLink()))
    .map(e => markdown(join(root, e.name, "SKILL.md"), e.name, true));
  return (await Promise.all(files)).filter(Boolean);
}

export async function promptsIn(root) {
  const entries = (await children(root)).filter(e => e.isFile() && e.name.endsWith(".md"));
  return (await Promise.all(entries.map(e => markdown(join(root, e.name), basename(e.name, ".md"), false)))).filter(Boolean);
}
