import { createHash, randomUUID } from "node:crypto";
import { createReadStream } from "node:fs";
import { mkdir, open, readdir, rename, stat, unlink } from "node:fs/promises";
import { basename, join } from "node:path";
import { pipeline } from "node:stream/promises";
import { DatabaseSync } from "node:sqlite";
import { HttpError, sha } from "../shared/common.mjs";
import { fileTransferLimits } from "../contracts/transport-contract.mjs";

const maxBytes = fileTransferLimits.regularBytes;
const limitError = () => new HttpError(413, "ATTACHMENT_TOO_LARGE", "单个附件上限为 20 MB");
const missing = () => new HttpError(404, "ATTACHMENT_NOT_FOUND", "找不到这个附件");
const types = new Map([
  ["image/jpeg", ".jpg"], ["image/png", ".png"], ["image/webp", ".webp"],
  ["image/gif", ".gif"], ["image/bmp", ".bmp"], ["image/avif", ".avif"], ["application/pdf", ".pdf"],
  ["text/plain", ".txt"], ["application/zip", ".zip"], ["video/mp4", ".mp4"],
  ["audio/mpeg", ".mp3"], ["audio/wav", ".wav"], ["audio/mp4", ".m4a"],
  ["audio/ogg", ".ogg"], ["audio/flac", ".flac"], ["audio/aac", ".aac"], ["audio/webm", ".weba"],
  ["application/vnd.openxmlformats-officedocument.wordprocessingml.document", ".docx"],
]);
const audioExtToMime = new Map([
  [".mp3", "audio/mpeg"], [".wav", "audio/wav"], [".m4a", "audio/mp4"],
  [".ogg", "audio/ogg"], [".flac", "audio/flac"], [".aac", "audio/aac"], [".weba", "audio/webm"],
]);
const raster = (type) => types.has(type) && type.startsWith("image/");
const mime = (value, name = "") => {
  const type = value?.split(";")[0].trim().toLowerCase();
  if (type === "image/jpg") return "image/jpeg";
  if (type === "audio/mp3" || type === "audio/x-mpeg" || type === "audio/mpeg3" || type === "audio/x-mpeg-3") return "audio/mpeg";
  if (type === "audio/x-wav" || type === "audio/wave" || type === "audio/vnd.wave") return "audio/wav";
  if (type === "audio/x-m4a") return "audio/mp4";
  const normalized = /^[a-z0-9.+-]+\/[a-z0-9.+-]+$/.test(type ?? "") ? type : "application/octet-stream";
  if (normalized === "application/octet-stream" && typeof name === "string") {
    const ext = /\.([a-z0-9]{2,5})$/i.exec(name.trim())?.[0]?.toLowerCase();
    if (ext && audioExtToMime.has(ext)) return audioExtToMime.get(ext);
  }
  return normalized;
};

function fileName(value) {
  const name = basename((value ?? "").replaceAll("\\", "/")).replace(/[\p{Cc}\p{Cf}]/gu, "").trim();
  if (!name || name === "." || name === "..") throw new HttpError(400, "ATTACHMENT_NAME_REQUIRED", "请提供附件文件名");
  return [...name].slice(0, 140).join("");
}

export function attachmentSummaries(items) {
  return items.map(({ id, name, mediaType, kind, byteLength, url, thumbUrl }) =>
    ({ id, name, mediaType, kind, byteLength, url, thumbUrl }));
}

export function attachmentIdentities(items) {
  return items.map((item) => {
    if (item.missing) return { id: item.id, missing: true };
    const { id, name, mediaType, kind, byteLength, sha256, url, thumbUrl } = item;
    return {
      id, name, mediaType, kind, byteLength,
      ...(typeof sha256 === "string" && sha256 ? { sha256 } : {}),
      url,
      ...(thumbUrl ? { thumbUrl } : {}),
    };
  });
}

export function filePrompt(text, items) {
  return items.length ? [text || "请看这份附件。", "附件", ...items.map((item) =>
    item.name + " " + item.localPath)].join("\n") : text;
}

async function multipart(req) {
  let size = 0;
  const chunks = [];
  for await (const chunk of req.iterator({ destroyOnReturn: false })) {
    size += chunk.length;
    if (size > maxBytes + 65536) throw limitError();
    chunks.push(chunk);
  }
  let value;
  try {
    value = (await new Response(Buffer.concat(chunks), {
      headers: { "content-type": req.headers["content-type"] },
    }).formData()).get("file");
  } catch { throw new HttpError(400, "INVALID_ATTACHMENT", "表单需要一个 file 附件"); }
  if (!value || typeof value === "string") throw new HttpError(400, "INVALID_ATTACHMENT", "表单需要一个 file 附件");
  if (value.size > maxBytes) throw limitError();
  const safeName = fileName(value.name);
  return { name: safeName, mediaType: mime(value.type, safeName), input: value.stream() };
}

function raw(req) {
  let name;
  try { name = decodeURIComponent((req.headers["x-attachment-name"] ?? "").replaceAll("+", " ")); }
  catch { throw new HttpError(400, "INVALID_ATTACHMENT_NAME", "附件名称编码有误"); }
  const safeName = fileName(name);
  return { name: safeName, mediaType: mime(req.headers["content-type"], safeName),
    input: req.iterator({ destroyOnReturn: false }) };
}

export async function attachmentStorage(root, {
  registry, nativeMappingTable = "native_attachment_map",
  hasPendingReference = () => false, quotaBytes = 2 * 1024 * 1024 * 1024, clock = Date.now,
} = {}) {
  if (typeof nativeMappingTable !== "string" || !/^[a-z][a-z0-9_]{1,63}$/.test(nativeMappingTable)) {
    throw new Error("Invalid native attachment mapping table");
  }
  await mkdir(root, { recursive: true });
  // A service restart can leave a partially written upload.
  await Promise.all((await readdir(root)).filter((name) => /^\.upload-[a-f0-9-]+$/.test(name))
    .map((name) => unlink(join(root, name)).catch((error) => { if (error.code !== "ENOENT") throw error; })));
  const db = new DatabaseSync(join(root, "index.sqlite"));
  db.exec("PRAGMA journal_mode=WAL; PRAGMA busy_timeout=100");
  db.exec("CREATE TABLE IF NOT EXISTS attachments(id TEXT PRIMARY KEY, meta TEXT NOT NULL)");
  db.exec("CREATE TABLE IF NOT EXISTS desktop_map (session TEXT, digest TEXT, ids TEXT, body_chars INTEGER, PRIMARY KEY(session,digest))");
  db.exec("CREATE TABLE IF NOT EXISTS desktop_inline_media (session TEXT, digest TEXT, ids TEXT, body TEXT, PRIMARY KEY(session,digest))");
  db.exec(`CREATE TABLE IF NOT EXISTS ${nativeMappingTable} (conversation TEXT, native TEXT, id TEXT, PRIMARY KEY(conversation,native))`);
  const rememberDesktop = db.prepare("INSERT OR IGNORE INTO desktop_map VALUES(?,?,?,?)");
  const findDesktop = db.prepare("SELECT ids,body_chars FROM desktop_map WHERE session=? AND digest=?");
  const rememberInline = db.prepare("INSERT OR IGNORE INTO desktop_inline_media VALUES(?,?,?,?)");
  const findInline = db.prepare("SELECT ids,body FROM desktop_inline_media WHERE session=? AND digest=?");
  const rememberNative = db.prepare(`INSERT OR IGNORE INTO ${nativeMappingTable} VALUES(?,?,?)`);
  const findNative = db.prepare(`SELECT id FROM ${nativeMappingTable} WHERE conversation=? AND native=?`);
  db.exec("CREATE TABLE IF NOT EXISTS retained_attachment(id TEXT PRIMARY KEY)");
  db.exec(`CREATE TABLE IF NOT EXISTS artifact_delivery (
    seq INTEGER PRIMARY KEY, operation TEXT NOT NULL UNIQUE, session TEXT NOT NULL,
    task TEXT NOT NULL, fingerprint TEXT NOT NULL, message TEXT NOT NULL
  ); CREATE INDEX IF NOT EXISTS artifact_delivery_session ON artifact_delivery(session,seq);
  CREATE INDEX IF NOT EXISTS artifact_delivery_task ON artifact_delivery(session,task,seq);`);
  const published = db.prepare("SELECT fingerprint,message FROM artifact_delivery WHERE operation=?");
  const publish = db.prepare("INSERT INTO artifact_delivery(operation,session,task,fingerprint,message) VALUES (?,?,?,?,?)");
  const latestDeliveries = db.prepare("SELECT seq,message FROM artifact_delivery WHERE session=? ORDER BY seq DESC LIMIT ?");
  const taskDeliveries = db.prepare("SELECT seq,message FROM artifact_delivery WHERE session=? AND task=? AND seq<? ORDER BY seq DESC LIMIT ?");
  const newDeliveries = db.prepare("SELECT seq,message FROM artifact_delivery WHERE session=? AND seq>? ORDER BY seq LIMIT 64");
  db.exec("CREATE INDEX IF NOT EXISTS attachment_created ON attachments(json_extract(meta,'$.createdAt'))");
  db.exec("INSERT OR IGNORE INTO retained_attachment SELECT value FROM desktop_map,json_each(desktop_map.ids)");
  db.exec("INSERT OR IGNORE INTO retained_attachment SELECT value FROM desktop_inline_media,json_each(desktop_inline_media.ids)");
  db.exec(`INSERT OR IGNORE INTO retained_attachment SELECT id FROM ${nativeMappingTable}`);
  const pin = db.prepare("INSERT OR IGNORE INTO retained_attachment VALUES (?)");
  const total = db.prepare("SELECT sum(json_extract(meta,'$.byteLength')) AS bytes FROM attachments");
  const old = db.prepare(`SELECT a.id,a.meta FROM attachments a
    WHERE json_extract(a.meta,'$.createdAt')<=?
      AND NOT EXISTS(SELECT 1 FROM retained_attachment r WHERE r.id=a.id)
    ORDER BY json_extract(a.meta,'$.createdAt') LIMIT 64`);
  const remove = db.prepare("DELETE FROM attachments WHERE id=?");
  const save = db.prepare("INSERT INTO attachments VALUES (?,?)");
  const lookup = db.prepare("SELECT meta FROM attachments WHERE id=?");
  db.exec("CREATE TABLE IF NOT EXISTS relay_uploads (operation TEXT PRIMARY KEY, meta TEXT NOT NULL, received INTEGER NOT NULL, updated INTEGER NOT NULL, done INTEGER NOT NULL DEFAULT 0)");
  const uploadRow = db.prepare("SELECT meta,received,done FROM relay_uploads WHERE operation=?");
  const addUpload = db.prepare("INSERT INTO relay_uploads(operation,meta,received,updated) VALUES(?,?,0,?)");
  const updateOffset = db.prepare("UPDATE relay_uploads SET received=?,updated=? WHERE operation=?");
  const finishUpload = db.prepare("UPDATE relay_uploads SET done=1,updated=? WHERE operation=?");
  const expiredUploads = db.prepare("SELECT operation,meta,done FROM relay_uploads WHERE updated<=? LIMIT 32");
  const deleteUpload = db.prepare("DELETE FROM relay_uploads WHERE operation=?");
  const pendingUploads = db.prepare("SELECT count(*) AS count,coalesce(sum(json_extract(meta,'$.byteLength')),0) AS bytes FROM relay_uploads WHERE done=0");
  const attachedUploads = new Set();
  let uploads = 0;
  let stored = total.get().bytes ?? 0, reserved = 0;
  let cleaning;
  const downloads = new Map(), deleting = new Set();
  const quotaError = () => new HttpError(507, "ATTACHMENT_QUOTA_FULL", "附件空间已满，历史已引用的文件保留");
  function prune() {
    if (cleaning) return cleaning;
    const cutoff = new Date(clock() - 24 * 60 * 60 * 1000).toISOString();
    cleaning = (async () => {
      await pruneChunkedUploads();
      for (const { id, meta } of old.all(cutoff)) {
        if (downloads.has(id) || hasPendingReference(id)) continue;
        const item = JSON.parse(meta);
        deleting.add(id);
        try {
          await unlink(item.localPath).catch((err) => { if (err.code !== "ENOENT") throw err; });
          stored -= item.byteLength;
          remove.run(id);
        } catch { /* Opened files remain eligible for the next sweep. */ }
        finally { deleting.delete(id); }
      }
    })().finally(() => { cleaning = undefined; });
    return cleaning;
  }
  const sweeper = setInterval(() => void prune().catch(() => {}), 15 * 60 * 1000);
  sweeper.unref();

  function get(id) {
    const row = /^att-\d{8}-[a-f0-9-]{36}$/.test(id) && !deleting.has(id) && lookup.get(id);
    if (!row) throw missing();
    return JSON.parse(row.meta);
  }

  function resolve(ids, session) {
    return ids.map((id) => {
      const item = get(id);
      if (item.session && item.session !== session) throw missing();
      return item;
    });
  }

  function resolveDetailed(ids, session) {
    return ids.map((id) => {
      try {
        const item = get(id);
        if (item.session && session && item.session !== session) return { id, missing: true };
        return item;
      } catch (error) {
        if (error?.status === 404) return { id, missing: true };
        throw error;
      }
    });
  }

  function chunkedUploadPaths(operation, record) {
    return {
      staged: join(root, ".relay-" + operation),
      target: join(root, record.createdAt.slice(0, 7), record.id + (types.get(record.mediaType) ?? ".bin")),
    };
  }

  async function pruneChunkedUploads() {
    for (const { operation, meta, done } of expiredUploads.all(clock() - 24 * 60 * 60 * 1000)) {
      if (attachedUploads.has(operation)) continue;
      attachedUploads.add(operation);
      try {
        const { staged, target } = chunkedUploadPaths(operation, JSON.parse(meta));
        if (!done) {
          for (const path of [staged, target]) {
            await unlink(path).catch((error) => { if (error.code !== "ENOENT") throw error; });
          }
        }
        deleteUpload.run(operation);
      } catch { /* Retry after the file can be removed. */ }
      finally { attachedUploads.delete(operation); }
    }
  }

  const offsetMismatch = () => new HttpError(409, "UPLOAD_OFFSET", "请从电脑确认的字节位置继续");
  const uploadBusy = () => new HttpError(429, "UPLOAD_BUSY", "附件正在处理，请稍后再试");
  const uploadLost = () => new HttpError(409, "UPLOAD_STAGING_LOST", "附件临时内容已失效，请重新选择文件");
  const validSession = (session) => registry.isValidSessionId(session, "attachments");
  const attachmentView = ({ localPath, session, ...attachment }) => attachment;

  function uploadIdentity(value) {
    if (typeof value.name !== "string" || value.name.length > 600 ||
        (value.mediaType !== undefined && typeof value.mediaType !== "string") ||
        !validSession(value.sessionId) ||
        typeof value.sha256 !== "string" || !/^[a-f0-9]{64}$/.test(value.sha256) ||
        !Number.isSafeInteger(value.byteLength) || value.byteLength < 1) {
      throw new HttpError(422, "INVALID_UPLOAD", "请选择有效的会话与文件");
    }
    const large = value.byteLength > maxBytes;
    if (large && value.asFile !== true) throw limitError();
    if (value.byteLength > fileTransferLimits.maxFileBytes) {
      throw new HttpError(413, "ATTACHMENT_TOO_LARGE", "分块文件上限为 64 MiB");
    }
    const safeName = fileName(value.name);
    return { name: safeName, mediaType: mime(value.mediaType, safeName),
      session: value.sessionId, byteLength: value.byteLength, sha256: value.sha256 };
  }

  async function chunkedUpload(value) {
    const operation = value?.operationId;
    if (typeof operation !== "string" || !/^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(operation) ||
        !["begin", "append", "finish"].includes(value?.action)) {
      throw new HttpError(422, "INVALID_UPLOAD", "附件上传编号或动作有误");
    }
    if (attachedUploads.has(operation)) throw uploadBusy();
    attachedUploads.add(operation);
    try {
      const row = uploadRow.get(operation);
      if (value.action === "begin") {
        const identity = uploadIdentity(value);
        if (row) {
          const { id, createdAt, ...original } = JSON.parse(row.meta);
          if (JSON.stringify(identity) !== JSON.stringify(original)) {
            throw new HttpError(409, "UPLOAD_CONFLICT", "该上传编号已经用于另一个文件");
          }
          if (row.done) return { received: row.received, attachment: attachmentView(get(id)) };
          updateOffset.run(row.received, clock(), operation);
          return { received: row.received };
        }
        if (stored + reserved + pendingUploads.get().bytes + identity.byteLength > quotaBytes ||
            pendingUploads.get().count >= 8) await prune();
        const pending = pendingUploads.get();
        if (pending.count >= 8) throw uploadBusy();
        if (stored + reserved + pending.bytes + identity.byteLength > quotaBytes) throw quotaError();
        const createdAt = new Date(clock()).toISOString();
        const id = "att-" + createdAt.slice(0, 10).replaceAll("-", "") + "-" + randomUUID();
        addUpload.run(operation, JSON.stringify({ id, createdAt, ...identity }), clock());
        return { received: 0 };
      }
      if (!row) throw new HttpError(404, "UPLOAD_EXPIRED", "附件上传已过期，请重新选择");
      const record = JSON.parse(row.meta);
      const { staged, target } = chunkedUploadPaths(operation, record);
      const { received } = row;
      if (value.action === "append") {
        if (!Number.isSafeInteger(value.offset) || value.offset < 0 || typeof value.data !== "string" ||
            value.data.length > 87384 || !value.data) throw offsetMismatch();
        const chunk = Buffer.from(value.data, "base64");
        if (chunk.toString("base64") !== value.data || chunk.length > 65536 ||
            value.offset > received || value.offset + chunk.length > record.byteLength) throw offsetMismatch();
        const replay = value.offset < received;
        if (replay && value.offset + chunk.length > received) throw offsetMismatch();
        const file = await open(row.done ? target : staged, replay ? "r" : "a+").catch((error) => {
          if (error.code === "ENOENT") throw uploadLost();
          throw error;
        });
        try {
          if (replay) {
            const previous = Buffer.alloc(chunk.length);
            const { bytesRead } = await file.read(previous, 0, previous.length, value.offset);
            if (bytesRead !== chunk.length || !previous.equals(chunk)) throw offsetMismatch();
          } else {
            const { size } = await file.stat();
            if (size < received) throw uploadLost();
            if (size > received) await file.truncate(received);
            await file.writeFile(chunk);
            await file.sync();
          }
        } finally { await file.close(); }
        const next = replay ? received : received + chunk.length;
        updateOffset.run(next, clock(), operation);
        return { received: next };
      }
      if (row.done) return { received, attachment: attachmentView(get(record.id)) };
      if (received !== record.byteLength) throw offsetMismatch();
      await mkdir(join(root, record.createdAt.slice(0, 7)), { recursive: true });
      // A restart between the rename and index commit leaves the complete file at its final path.
      const partial = await stat(staged).catch((error) => {
        if (error.code === "ENOENT") return null;
        throw error;
      });
      const candidate = partial ? staged : target;
      const length = partial?.size ?? (await stat(target).catch(() => { throw uploadLost(); })).size;
      if (length !== received) throw uploadLost();
      const hash = createHash("sha256");
      for await (const chunk of createReadStream(candidate)) hash.update(chunk);
      if (hash.digest("hex") !== record.sha256) {
        throw new HttpError(422, "UPLOAD_CHECKSUM", "附件校验失败，请重新选择");
      }
      if (partial) await rename(staged, target);
      const url = "/api/attachments/" + record.id;
      // Large device files are references to the original bytes, never inline image payloads.
      const image = received <= maxBytes && raster(record.mediaType);
      const committed = { ...record, localPath: target, url, kind: image ? "image" : "file",
        ...(image ? { thumbUrl: url + "?thumb=1" } : {}) };
      db.exec("BEGIN IMMEDIATE");
      try {
        save.run(record.id, JSON.stringify(committed));
        finishUpload.run(clock(), operation);
        db.exec("COMMIT");
      } catch (error) { db.exec("ROLLBACK"); throw error; }
      stored += received;
      return { received, attachment: attachmentView(committed) };
    } finally { attachedUploads.delete(operation); }
  }

  return {
    get, resolve, resolveDetailed, chunkedUpload,
    published(operation) {
      const row = published.get(operation);
      return row && JSON.parse(row.message);
    },
    publish({ operationId, sessionId, work, sourceMessageId, ids }) {
      const items = resolve(ids, sessionId);
      const fingerprint = sha(JSON.stringify([sessionId, work.projectId, work.taskId, work.generation,
        sourceMessageId, items.map(({ sha256, name, mediaType }) => [sha256, name, mediaType])]));
      const previous = published.get(operationId);
      if (previous) {
        if (previous.fingerprint !== fingerprint) throw new HttpError(409, "ARTIFACT_CONFLICT", "该交付编号已用于另一份内容");
        return { message: JSON.parse(previous.message), replayed: true };
      }
      const message = { id: "delivery-" + sha(operationId).slice(0, 24), role: "assistant", text: "电脑交付",
        status: "completed", createdAt: new Date(clock()).toISOString(), attachments: attachmentSummaries(items),
        delivery: { ...work, ...(sourceMessageId ? { sourceMessageId } : {}) } };
      db.exec("BEGIN IMMEDIATE");
      try {
        for (const item of items) pin.run(item.id);
        publish.run(operationId, sessionId, work.taskId, fingerprint, JSON.stringify(message));
        db.exec("COMMIT");
      } catch (error) { db.exec("ROLLBACK"); throw error; }
      return { message, replayed: false };
    },
    recentDeliveries(session, limit = 40) { return latestDeliveries.all(session, limit).reverse(); },
    taskDeliveries(session, task, before, limit) { return taskDeliveries.all(session, task, before, limit); },
    newDeliveries(session, after) { return newDeliveries.all(session, after); },
    rememberDesktop(session, transport, text, items, reference) {
      for (const item of items) pin.run(item.id);
      const ids = JSON.stringify(items.map((item) => item.id));
      if (reference) rememberInline.run(session, sha(JSON.stringify([reference, transport])), ids, text);
      else rememberDesktop.run(session, sha(transport), ids, text.length);
    },
    desktop(session, transport, reference) {
      const native = reference && (findInline.get(session, sha(JSON.stringify([reference, transport])))
        ?? findInline.get(session, sha(JSON.stringify([reference, transport.replace(/\r?\n$/, "")]))));
      const row = native ?? (transport.includes("\n附件\n") ? findDesktop.get(session, sha(transport)) : undefined);
      if (!row) return;
      return { text: native ? native.body : transport.slice(0, row.body_chars),
        attachments: attachmentSummaries(resolve(JSON.parse(row.ids), session)) };
    },
    rememberNative(conversation, native, item) {
      pin.run(item.id);
      rememberNative.run(conversation, native, item.id);
    },
    resolveByNativeIds(session, conversation, nativeIds) {
      const ids = nativeIds.map((native) => findNative.get(conversation, native)?.id).filter(Boolean);
      return attachmentSummaries(resolve(ids, session));
    },
    async upload(req) {
      if (uploads >= 2) throw new HttpError(429, "UPLOAD_BUSY", "已有附件正在上传，请稍后再试");
      const multi = mime(req.headers["content-type"]) === "multipart/form-data";
      if (Number(req.headers["content-length"]) > maxBytes + (multi ? 65536 : 0)) throw limitError();
      const session = req.headers["x-attachment-session"];
      if (session !== undefined && !validSession(session)) {
        throw new HttpError(400, "INVALID_SESSION", "附件的会话编号格式有误");
      }
      uploads++;
      const expected = Math.min(maxBytes, Number(req.headers["content-length"]) || maxBytes);
      let admitted = false;
      const createdAt = new Date(clock()).toISOString();
      const uuid = randomUUID();
      const id = "att-" + createdAt.slice(0, 10).replaceAll("-", "") + "-" + uuid;
      const staging = join(root, ".upload-" + uuid);
      let localPath;
      let ready = false;
      try {
        if (stored + reserved + pendingUploads.get().bytes + expected > quotaBytes) await prune();
        if (stored + reserved + pendingUploads.get().bytes + expected > quotaBytes) throw quotaError();
        reserved += expected;
        admitted = true;
        const { name, mediaType, input } = multi ? await multipart(req) : raw(req);
        const month = join(root, createdAt.slice(0, 7));
        await mkdir(month, { recursive: true });
        localPath = join(month, id + (types.get(mediaType) ?? ".bin"));
        const hash = createHash("sha256");
        let byteLength = 0;
        const file = await open(staging, "wx");
        try {
          for await (const chunk of input) {
            byteLength += chunk.length;
            if (byteLength > maxBytes) throw limitError();
            hash.update(chunk);
            await file.writeFile(chunk);
          }
          if (!byteLength) throw new HttpError(400, "EMPTY_ATTACHMENT", "请选择有内容的附件");
          await file.sync();
        } finally { await file.close(); }
        await rename(staging, localPath);
        const url = "/api/attachments/" + id;
        const image = raster(mediaType);
        const record = { id, name, mediaType, kind: image ? "image" : "file", byteLength,
          sha256: hash.digest("hex"), localPath, url, ...(image ? { thumbUrl: url + "?thumb=1" } : {}),
          createdAt, ...(session ? { session } : {}) };
        save.run(id, JSON.stringify(record));
        stored += byteLength;
        ready = true;
        return record;
      } finally {
        uploads--;
        if (admitted) reserved -= expected;
        if (!ready) {
          await unlink(staging).catch(() => {});
          if (localPath) await unlink(localPath).catch(() => {});
        }
      }
    },
    async download(id, req, res) {
      const item = get(id);
      downloads.set(id, (downloads.get(id) ?? 0) + 1);
      try {
        const file = await stat(item.localPath).catch(() => { throw missing(); });
        if (file.size !== item.byteLength) throw missing();
        const name = encodeURIComponent(item.name).replace(/['()*]/g, (c) =>
          "%" + c.charCodeAt(0).toString(16).toUpperCase());
        res.writeHead(200, { "content-type": item.mediaType, "content-length": item.byteLength,
          "content-disposition": (item.kind === "image" ? "inline" : "attachment") + "; filename*=UTF-8''" + name,
          "cache-control": "private, max-age=86400", "x-content-type-options": "nosniff",
          "content-security-policy": "default-src 'none'; sandbox" });
        await pipeline(createReadStream(item.localPath), res);
      } finally {
        const remaining = downloads.get(id) - 1;
        if (remaining) downloads.set(id, remaining);
        else downloads.delete(id);
      }
    },
    async stopSweep() {
      clearInterval(sweeper);
      await cleaning;
    },
    close() { db.close(); },
  };
}
