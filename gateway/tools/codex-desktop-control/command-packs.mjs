import { createHash, randomUUID } from "node:crypto";
import { mkdir, readFile, rename, stat, unlink, writeFile } from "node:fs/promises";
import { join, resolve } from "node:path";
import { pathToFileURL } from "node:url";
import { setTimeout as delay } from "node:timers/promises";
import * as builtin from "./command-handlers.mjs";
import { commandDefinitions } from "../../contracts/desktop-command-pack.mjs";

const digest = bytes => createHash("sha256").update(bytes).digest("hex");
const isDigest = value => typeof value === "string" && /^[0-9a-f]{64}$/.test(value);
const builtinId = "builtin";
const builtinPack = packGeneration(builtin, builtinId);
const maxBytes = 256 * 1024;

async function boundedRead(file, limit) {
  if ((await stat(file)).size > limit) throw new Error("Command pack file exceeds byte limit");
  const data = await readFile(file);
  if (data.length > limit) throw new Error("Command pack file exceeds byte limit");
  return data;
}

async function readPointer(folder, file = "active.json") {
  try {
    const { schema, active, previous } = JSON.parse(await boundedRead(join(folder, file), 1024));
    if (schema !== 1 || ![active, previous].every(id => id === builtinId || isDigest(id))) throw new Error("Invalid command pack pointer");
    return { schema, active, previous };
  } catch (error) {
    if (error.code === "ENOENT") return { schema: 1, active: builtinId, previous: builtinId };
    throw error;
  }
}

function packGeneration(module, id) {
  if (module.abi === 2) {
    const definitions = commandDefinitions(module.commands);
    for (const hook of ["goal", "compact"]) {
      if (module[hook] !== undefined && typeof module[hook] !== "function") throw new Error("Invalid native command hook");
    }
    return { id, definitions, module: {
      goalCommandVersion: Number(definitions.some(entry => entry.effect === "goal.create")),
      goal: module.goal ?? builtin.goal, compact: module.compact ?? builtin.compact,
    } };
  }
  if (module.abi !== 1 || ![0, 1].includes(module.goalCommandVersion) || typeof module.compact !== "function" ||
      (module.goalCommandVersion === 1 && typeof module.goal !== "function")) throw new Error("Unsupported command pack ABI");
  return { id, module };
}

async function checkedModule(bytes, id) {
  if (!isDigest(id) || digest(bytes) !== id) throw new Error("Command pack digest mismatch");
  const module = await import("data:text/javascript;base64," + bytes.toString("base64"));
  return packGeneration(module, id);
}

async function loadBase(folder, id) {
  if (id === builtinId) return builtinPack;
  return checkedModule(await boundedRead(join(folder, id + ".mjs"), maxBytes), id);
}

async function composition(folder, id) {
  if (id !== builtinId) {
    let bytes;
    try { bytes = await boundedRead(join(folder, id + ".json"), maxBytes); }
    catch (error) { if (error.code !== "ENOENT") throw error; }
    if (bytes) {
      if (digest(bytes) !== id) throw new Error("Command registry digest mismatch");
      const { base, extras } = JSON.parse(bytes);
      if (base !== builtinId && !isDigest(base)) throw new Error("Invalid base command pack");
      const definitions = commandDefinitions(extras);
      if (definitions.some(row => !row.id.startsWith("pack."))) throw new Error("Extension ID must use pack.*");
      return { base, extras: definitions };
    }
  }
  return { base:id, extras:[] };
}

async function loadPack(folder, id) {
  const { base, extras } = await composition(folder, id);
  const pack = await loadBase(folder, base);
  if (!extras.length) return pack;
  if (!pack.definitions) throw new Error("Independent commands require ABI 2");
  const definitions = commandDefinitions([...pack.definitions, ...extras]);
  return { ...pack, id, definitions, module: { ...pack.module,
    goalCommandVersion: Number(definitions.some(entry => entry.effect === "goal.create")) } };
}

export function commandPacks(root) {
  const folder = join(root, "command-packs");
  let active = builtinPack, first = true, failed, nextCheck = 0, checking;
  async function refresh() {
    try {
      const pointer = await readPointer(folder);
      try {
        if (pointer.active !== active.id) active = await loadPack(folder, pointer.active);
        failed = undefined;
      } catch {
        failed = "PACK_REJECTED";
        if (first) active = await loadPack(folder, pointer.previous);
      }
    } catch {
      failed = "PACK_REJECTED";
      if (first) {
        try { active = await loadPack(folder,(await readPointer(folder,"previous.json")).active); }
        catch { active = builtinPack; }
      }
    }
    first = false;
  }
  return {
    async snapshot() {
      if (!checking && Date.now() >= nextCheck) {
        nextCheck = Date.now() + 1000;
        checking = refresh().finally(() => { checking = undefined; });
      }
      await checking;
      return { ...active, error: failed };
    },
  };
}

async function atomicWrite(file, bytes) {
  const temporary = file + "." + randomUUID() + ".tmp";
  try { await writeFile(temporary, bytes, { flag: "wx" }); await rename(temporary, file); }
  finally { await unlink(temporary).catch(error => { if (error.code !== "ENOENT") throw error; }); }
}

async function updatePointer(folder, source, argument) {
  let prior;
  try { prior = await readPointer(folder); }
  catch (error) {
    if (source !== "--rollback") throw error;
    const saved = await readPointer(folder, "previous.json");
    await loadPack(folder, saved.active);
    await atomicWrite(join(folder, "active.json"), JSON.stringify(saved));
    return saved;
  }
  let id;
  if (source === "--rollback") {
    id = prior.previous;
    await loadPack(folder, id);
  } else {
    let { base, extras } = await composition(folder, prior.active);
    if (source === "--add") {
      const [row] = commandDefinitions([JSON.parse(await boundedRead(argument, 16384))]);
      if (!row.id.startsWith("pack.")) throw new Error("Use pack.* for independent commands");
      extras = [...extras.filter(old => old.id !== row.id), row].sort((a,b) => a.id.localeCompare(b.id,"en"));
    } else if (source === "--remove") {
      extras = extras.filter(row => row.id !== argument);
    } else {
      const bytes = await boundedRead(source, maxBytes);
      base = digest(bytes);
      await checkedModule(bytes, base);
      await atomicWrite(join(folder, base + ".mjs"), bytes);
    }
    id = base;
    if (extras.length) {
      const bytes = Buffer.from(JSON.stringify({ base, extras }));
      if (bytes.length > maxBytes) throw new Error("Command registry too large");
      id = digest(bytes);
      await atomicWrite(join(folder, id + ".json"), bytes);
    }
    await loadPack(folder,id);
  }
  if (id === prior.active) return prior;
  const pointer = { schema: 1, active: id, previous: prior.active };
  await atomicWrite(join(folder, "previous.json"), JSON.stringify(prior));
  await atomicWrite(join(folder, "active.json"), JSON.stringify(pointer));
  return pointer;
}

export async function publishPack(root, source, argument) {
  const folder = join(root, "command-packs");
  await mkdir(folder, { recursive: true });
  // Independent publishers must merge against the last committed pointer. SQLite
  // releases this local writer lock on process exit, including a failed publish.
  const { DatabaseSync } = await import("node:sqlite");
  const db = new DatabaseSync(join(folder,"publisher.sqlite"));
  const deadline = Date.now()+5000;
  try {
    for (;;) {
      try { db.exec("BEGIN IMMEDIATE"); break; }
      catch(error) {
        if (error.errcode !== 5 || Date.now() >= deadline) throw error;
        await delay(50);
      }
    }
    return await updatePointer(folder,source,argument);
  } finally { db.close(); }
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
  const [root, source, argument] = process.argv.slice(2);
  if (!root || !source || (["--add","--remove"].includes(source) !== Boolean(argument))) {
    throw new Error("Usage: node command-packs.mjs <bridge root> <local module | --add file.json | --remove pack.id | --rollback>");
  }
  console.log(JSON.stringify(await publishPack(root, source, argument)));
}
