import { open, stat } from "node:fs/promises";
import { dirname, join } from "node:path";
import { safePath } from "../shared/desktop.mjs";
import { defaultAntigravityUsageFile } from "./account.mjs";

export const snapshotStamp = info => info ? [info.dev, info.ino, info.mtimeMs, info.size].join(":") : "-";

export function antigravityTrajectorySource(config, projectBytes) {
  const defaultFile = config.antigravityUsageSnapshot === null ? undefined
    : join(dirname(config.antigravityUsageSnapshot ?? defaultAntigravityUsageFile()), "trajectory_usage_cache.json");
  const telemetryFile = config.antigravityTelemetryCache === null || !defaultFile ? undefined
    : config.antigravityTelemetryCache
      ?? join(dirname(config.antigravityUsageSnapshot || defaultAntigravityUsageFile()), "trajectory_usage_cache.json");
  const snapshots = new Map();
  const brain = config.antigravityBrain;
  const conversations = () => join(dirname(brain), "conversations");

  async function read(file, maxBytes) {
    const info = file && await stat(file).catch(() => undefined);
    if (!info?.isFile() || info.size > maxBytes) return undefined;
    const key = snapshotStamp(info);
    const existing = snapshots.get(file);
    if (existing?.key === key) return existing.promise;
    const promise = (async () => {
      let handle;
      try {
        handle = await open(file, "r");
        const data = Buffer.allocUnsafe(info.size + 1);
        let offset = 0;
        while (offset < data.length) {
          const { bytesRead } = await handle.read(data, offset, data.length - offset, offset);
          if (!bytesRead) break;
          offset += bytesRead;
        }
        if (offset !== info.size || snapshotStamp(await handle.stat()) !== key) return undefined;
        // Index scans project one session at a time. History consumers still
        // need the complete document with the original fields.
        const entries = projectBytes ? projectBytes(data.subarray(0,offset))
          : JSON.parse(data.toString("utf8", 0, offset).replace(/^\uFEFF/, ""));
        if (!entries || typeof entries !== "object" || Array.isArray(entries)) return undefined;
        return { entries, info };
      } catch { return undefined; }
      finally { await handle?.close(); }
    })();
    snapshots.set(file, { key, promise });
    if (!await promise && snapshots.get(file)?.promise === promise) snapshots.delete(file);
    return promise;
  }

  const transcript = id => join(brain, id, ".system_generated", "logs", "transcript.jsonl");
  const native = id => join(conversations(), id + ".db");
  const statMaybe = file => stat(file).catch(() => undefined);
  return {
    defaultFile, telemetryFile, read,
    clear() { snapshots.clear(); },
    transcript, resolveTranscript: id => safePath(transcript(id), brain),
    resolveFullTranscript: id => safePath(join(dirname(transcript(id)), "transcript_full.jsonl"), brain),
    resolveNative: id => safePath(native(id), conversations()),
    nativeStats: id => Promise.all([statMaybe(native(id)), statMaybe(native(id) + "-wal")]),
  };
}
