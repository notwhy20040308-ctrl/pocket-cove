import { execFile } from "node:child_process";
import { lstat, opendir } from "node:fs/promises";
import { join } from "node:path";
import { promisify } from "node:util";
import { emptyTaskSnapshot } from "../../contracts/scheduled-tasks.mjs";

const exec = promisify(execFile);
const pythonCmd = process.platform === "win32" ? "python" : "python3";
async function readIndex(home) {
  const { stdout } = await exec(pythonCmd, ["-I", "-B", join(import.meta.dirname, "scheduled-tasks.py"), home],
    { windowsHide: true, timeout: 3500, maxBuffer: 1024 * 1024 });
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

export function codexScheduledTasks(home, { read = readIndex, now = Date.now, revision = automationRevision(home) } = {}) {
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
    return result ? { availability: "available", tasks: result.get(id) ?? [] } : emptyTaskSnapshot("unavailable");
  };
}
