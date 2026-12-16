import { execFile } from "node:child_process";
import { lstat, opendir } from "node:fs/promises";
import { join } from "node:path";
import { promisify } from "node:util";
import { emptyTaskSnapshot } from "../../contracts/scheduled-tasks.mjs";
import { taskRunReceipts } from "./heartbeat.mjs";

const exec = promisify(execFile);
const pythonCmd = process.platform === "win32" ? "python" : "python3";
const readTimeoutMs = process.platform === "win32" && process.env.CI ? 15_000 : 8_000;
async function readIndex(home) {
  const { stdout } = await exec(pythonCmd, ["-I", "-B", join(import.meta.dirname, "scheduled-tasks.py"), home],
    { windowsHide: true, timeout: readTimeoutMs, maxBuffer: 1024 * 1024 });
  const index = new Map();
  for (const [owner, task] of JSON.parse(stdout)) {
    if (!index.has(owner)) index.set(owner, []);
    index.get(owner).push(task);
  }
  return index;
}

function metadata(info) {
  return [info.dev, info.ino, info.size, info.ctimeNs, info.mtimeNs].join(":");
}

function automationRevision(home) {
  const root = join(home, "automations");
  let directoryVersion, files;
  return async () => {
    try {
      const directory = await lstat(root, { bigint: true });
      if (!directory.isDirectory()) return "invalid-root";
      const version = metadata(directory);
      if (directoryVersion !== version) {
        const candidates = [];
        let count = 0;
        for await (const entry of await opendir(root)) {
          if (++count > 256) break;
          if (entry.isDirectory()) candidates.push(join(root, entry.name, "automation.toml"));
        }
        files = count > 256 ? undefined : candidates.sort();
        directoryVersion = version;
      }
      if (!files) return "entry-limit:" + version;
      // Keep paths for definition files that haven't been written yet. Only read their metadata.
      const stamps = [version];
      for (let at = 0; at < files.length; at += 16) {
        const batch = await Promise.all(files.slice(at, at + 16).map(async file => {
          try { return metadata(await lstat(file, { bigint: true })); }
          catch (error) { return error.code ?? "stat-error"; }
        }));
        stamps.push(...batch);
      }
      return stamps.join("|");
    } catch (error) {
      directoryVersion = undefined;
      return error.code ?? "directory-error";
    }
  };
}

export function codexScheduledTasks(home, { read = readIndex, now = Date.now, revision = automationRevision(home), rollout } = {}) {
  const receipts = new Map(), projected = new WeakMap();
  async function enrich(id, tasks) {
    const key = t => JSON.stringify([id,t.id,t.lastRun.triggeredAt]);
    const missing = tasks.filter(t => t.lastRun && !receipts.has(key(t)));
    if (missing.length) {
      const results = await taskRunReceipts(await rollout(id), missing);
      for (const task of missing) {
        if (results.has(task.id)) receipts.set(key(task),results.get(task.id));
        else if (now()-Date.parse(task.lastRun.triggeredAt)>86400000) receipts.set(key(task),null);
      }
      while (receipts.size>256) receipts.delete(receipts.keys().next().value);
    }
    return tasks.map(task => task.lastRun && receipts.get(key(task))
      ? {...task,lastRun:{...task.lastRun,...receipts.get(key(task))}} : task);
  }
  let index, indexedVersion, pending, expires = 0;
  async function refresh() {
    let version = await revision();
    if (version === indexedVersion && now() < expires) return index;
    for (let attempt = 0; attempt < 2; attempt++) {
      const result = await read(home).catch(() => undefined);
      const after = await revision();
      if (version === after) {
        indexedVersion = version;
        expires = now() + (result ? 30_000 : 10_000);
        index = result;
        return index;
      }
      version = after;
    }
    // Continuous writes crossed both reads. The next status poll can retry.
    indexedVersion = undefined;
  }
  return async id => {
    pending ??= refresh().finally(() => { pending = undefined; });
    const result = await pending;
    if (!result) return emptyTaskSnapshot("unavailable");
    const tasks = result.get(id) ?? [];
    if (!rollout || !tasks.some(t => t.lastRun)) return {availability:"available",tasks};
    if (!projected.has(tasks)) projected.set(tasks,enrich(id,tasks).catch(()=>tasks));
    return { availability:"available", tasks:await projected.get(tasks) };
  };
}
