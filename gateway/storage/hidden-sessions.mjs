import { mkdir, readFile, rename, writeFile } from "node:fs/promises";
import { dirname } from "node:path";
import { now } from "../shared/common.mjs";

export async function hiddenSessions(file) {
  let entries = {};
  try {
    const parsed = JSON.parse((await readFile(file, "utf8")).replace(/^\uFEFF/, ""));
    if (parsed && typeof parsed.hidden === "object" && !Array.isArray(parsed.hidden)) {
      entries = { ...parsed.hidden };
    }
  } catch { /* No hidden sessions file yet. */ }

  let pending = Promise.resolve();
  function persist() {
    const snapshot = JSON.stringify({ version: 1, hidden: entries }, null, 2) + "\n";
    pending = pending.catch(() => {}).then(async () => {
      await mkdir(dirname(file), { recursive: true });
      const tmp = file + "." + process.pid + "." + Date.now() + ".tmp";
      await writeFile(tmp, snapshot, "utf8");
      await rename(tmp, file);
    });
    return pending;
  }

  return {
    get size() { return Object.keys(entries).length; },
    has(sessionId) {
      return Object.hasOwn(entries, sessionId);
    },
    get(sessionId) {
      return Object.hasOwn(entries, sessionId) ? { sessionId, ...entries[sessionId] } : undefined;
    },
    list() {
      return Object.entries(entries).map(([sessionId, meta]) => ({ sessionId, ...meta }));
    },
    async archive(sessionId) {
      if (!Object.hasOwn(entries, sessionId)) {
        entries[sessionId] = { archivedAt: now() };
        await persist();
      }
      return { sessionId, archived: true, archivedAt: entries[sessionId].archivedAt };
    },
    async unarchive(sessionId) {
      const existed = Object.hasOwn(entries, sessionId);
      if (existed) {
        delete entries[sessionId];
        await persist();
      }
      return { sessionId, archived: false, restored: existed };
    },
    async flush() {
      await pending;
    },
  };
}
