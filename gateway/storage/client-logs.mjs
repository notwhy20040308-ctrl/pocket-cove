import { createHash, randomUUID } from "node:crypto";
import { appendFile, mkdir, readdir, rename, rm, stat, writeFile } from "node:fs/promises";
import { join, resolve, sep } from "node:path";
import { HttpError } from "../shared/common.mjs";

const streamLimit = 2 * 1024 * 1024;
const reasons = new Set(["manual", "auto_periodic", "jank_or_offline"]);
const invalid = () => new HttpError(400, "INVALID_CLIENT_LOG", "请检查诊断日志的内容和上传参数");

function deviceKey(id = "unknown") {
  if (typeof id !== "string") throw invalid();
  if (/^[A-Za-z0-9._-]{1,64}$/.test(id) && !/^\.{1,2}$/.test(id) &&
      !/^(?:con|prn|aux|nul|com[1-9]|lpt[1-9])(?:\.|$)/i.test(id)) return id;
  return "device-" + createHash("sha256").update(id).digest("hex").slice(0, 24);
}

async function replaceFile(path, bytes) {
  const temp = path + "." + randomUUID() + ".tmp";
  try {
    await writeFile(temp, bytes, { flag: "wx" });
    await rename(temp, path);
  } finally { await rm(temp, { force: true }); }
}

async function saveSnapshot(dir, key, receivedAt, bytes) {
  const prefix = key + "-snapshot-";
  const stamp = receivedAt.slice(0, 19).replace(/[-:]/g, "").replace("T", "-");
  const snapshots = [];
  for (const name of await readdir(dir)) {
    const head = name.slice(0, prefix.length);
    if ((process.platform === "win32" ? head.toLowerCase() !== prefix.toLowerCase() : head !== prefix)) continue;
    const match = /^(\d{8}-\d{6})(?:-(\d+))?\.log$/.exec(name.slice(prefix.length));
    if (match) snapshots.push({ name, stamp: match[1], seq: Number(match[2] ?? 0) });
  }
  snapshots.sort((a, b) => b.stamp.localeCompare(a.stamp) || b.seq - a.seq);
  const prior = snapshots.find(item => item.stamp === stamp);
  const name = prefix + stamp + (prior ? "-" + (prior.seq + 1) : "") + ".log";
  const path = join(dir, name);
  await replaceFile(path, bytes);
  await replaceFile(join(dir, key + "-latest.log"), bytes);
  await Promise.all(snapshots.slice(9).map(item => rm(join(dir, item.name), { force: true })));
  return path;
}

export function clientLogStore(directory, clock = () => new Date()) {
  const dir = resolve(directory);
  const pending = new Map();
  return async input => {
    if (!input || typeof input.content !== "string" || !input.content.trim() ||
        ["appVersion", "deviceModel"].some(field => input[field] !== undefined && typeof input[field] !== "string") ||
        (input.versionCode !== undefined && (!Number.isSafeInteger(input.versionCode) || input.versionCode < 0)) ||
        (input.reason !== undefined && !reasons.has(input.reason))) throw invalid();
    const { mode = "snapshot", content, deviceModel, appVersion, versionCode, reason } = input;
    if (mode !== "snapshot" && mode !== "stream") throw invalid();
    const key = deviceKey(input.deviceId);
    const queueKey = process.platform === "win32" ? key.toLowerCase() : key;
    // Serialize the short file updates for this device so rotation and latest agree with arrival order.
    const save = async () => {
      const receivedAt = clock().toISOString();
      await mkdir(dir, { recursive: true });
      let path, bytes;
      if (mode === "snapshot") {
        bytes = Buffer.from(content);
        path = await saveSnapshot(dir, key, receivedAt, bytes);
      } else {
        const meta = JSON.stringify({ deviceModel, appVersion, versionCode, reason });
        bytes = Buffer.from(`[${receivedAt}] ${meta}\n${content}${content.endsWith("\n") ? "" : "\n"}`);
        path = join(dir, key + "-live.log");
        const size = await stat(path).then(s => s.size, err => {
          if (err.code === "ENOENT") return 0;
          throw err;
        });
        if (size && size + bytes.length > streamLimit) await rename(path, join(dir, key + "-live.prev.log"));
        await appendFile(path, bytes);
      }
      return { ok: true, savedPath: path.split(sep).join("/"), bytes: bytes.length, mode, receivedAt };
    };
    const task = (pending.get(queueKey) ?? Promise.resolve()).then(save, save);
    pending.set(queueKey, task);
    try { return await task; }
    finally { if (pending.get(queueKey) === task) pending.delete(queueKey); }
  };
}
