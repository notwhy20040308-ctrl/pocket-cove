import { open } from "node:fs/promises";
import { cleanTitle } from "../history/session-titles.mjs";

const listWindow = 2500;
const indexBudget = 512 * 1024;

async function indexTitles(file) {
  const handle = await open(file);
  try {
    const size = (await handle.stat()).size;
    const start = Math.max(0, size - indexBudget);
    const bytes = Buffer.alloc(size - start);
    const { bytesRead } = await handle.read(bytes, 0, bytes.length, start);
    const lines = bytes.toString("utf8", 0, bytesRead).split(/\r?\n/);
    if (start) lines.shift();
    const titles = new Map();
    for (const line of lines) {
      if (!line.trim()) continue;
      let row;
      try { row = JSON.parse(line); } catch { continue; }
      const name = cleanTitle(row.thread_name);
      if (typeof row.id === "string" && name) titles.set(row.id, name);
    }
    return titles;
  } finally { await handle.close(); }
}

export function codexTitles(file) {
  let cache;
  return function titles() {
    if (!cache || Date.now() >= cache.expiresAt) {
      cache = { expiresAt: Date.now() + listWindow, value: indexTitles(file).catch(() => new Map()) };
    }
    return cache.value;
  };
}
