import { watch } from "node:fs";
import { readdir, stat } from "node:fs/promises";
import { basename, dirname, join } from "node:path";
import { nativeId } from "../shared/desktop.mjs";

// Only file dates are reused. Family, visibility, live status and pinning are applied by the caller.
export function directoryInventory(brain, source, native, options = {}) {
  const dates = new Map();
  const watchers = [];
  const observe = options.watch ?? watch;
  const clock = options.clock ?? Date.now;
  let dirty = new Set(), nextSweep = 0, reliable = false, attached = false, closed = false;
  let inFlight;
  function invalidate(path, database) {
    if (!path) { nextSweep = 0; return; }
    const parts = String(path).split(/[\\/]/);
    if (database) {
      const match=/^([A-Za-z0-9_-]+)\.db(?:-wal)?$/.exec(parts[0]);
      if (match && nativeId.test(match[1])) dirty.add(match[1]);
    } else {
      const relative=parts.slice(1).join("/");
      const target=".system_generated/logs/transcript.jsonl";
      if (nativeId.test(parts[0]) && (!relative || relative===target || target.startsWith(relative+"/"))) dirty.add(parts[0]);
    }
  }
  function attach() {
    attached = true;
    try {
      for (const [path, database] of [[brain,false],[join(dirname(brain),"conversations"),true]]) {
        const lost=()=>{reliable=false;nextSweep=0;};
        const watcher = observe(path, {recursive:!database, persistent:false}, (event,name)=>{
          if (event==="rename" && name===basename(path)) lost();
          else invalidate(name,database);
        });
        watchers.push(watcher);
        watcher.on("error",lost);
        watcher.on("close",lost);
      }
      reliable=true;
    } catch { reliable=false; }
    if (!reliable) for (const watcher of watchers.splice(0)) watcher.close();
  }
  async function scan() {
    if (options.enabled!==false && !attached && !closed) attach();
    const full = !reliable || clock() >= nextSweep;
    const changed = dirty;
    dirty = new Set();
    if (full) nextSweep=clock()+30_000;
    try {
      const dirs=await readdir(brain,{withFileTypes:true}).catch(error=>{
        if (error.code==="ENOENT") return [];
        throw error;
      });
      const ids=new Set([...dirs.filter(e=>e.isDirectory()).map(e=>e.name),...native.registeredIds()].filter(id=>nativeId.test(id)));
      for (const id of dates.keys()) if (!ids.has(id)) dates.delete(id);
      const selected=[...ids].filter(id=>full || changed.has(id) || !dates.has(id));
      for (let i=0;i<selected.length;i+=32) {
        await Promise.all(selected.slice(i,i+32).map(async id=>{
          const exported=await stat(source.transcript(id)).catch(()=>undefined);
          if (exported?.size) { dates.set(id,exported.mtimeMs); return; }
          const [db,wal]=await source.nativeStats(id);
          if (db?.isFile()) dates.set(id,Math.max(db.mtimeMs,wal?.mtimeMs ?? 0));
          else if (exported?.isFile()) dates.set(id,exported.mtimeMs);
          else dates.set(id,null);
        }));
      }
      const rows=await Promise.all([...ids].map(async id=>{
        if (dates.get(id)!=null) return {id,date:dates.get(id)};
        const creating=native.hasRegistered(id) && await native.sessionInfo(id);
        return creating ? {id,date:Date.parse(creating.lastModifiedTime) || 0} : null;
      }));
      return rows.filter(Boolean).sort((a,b)=>b.date-a.date);
    } catch (err) { nextSweep=0;throw err; }
  }
  return {
    read() { return inFlight ??= scan().finally(()=>{inFlight=undefined;}); },
    close() {closed=true;for (const watcher of watchers.splice(0)) watcher.close();dates.clear();}
  };
}
