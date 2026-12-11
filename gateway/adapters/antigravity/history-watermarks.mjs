import { closeSync, fstatSync, openSync, readSync } from "node:fs";

// Two identical SQLite WAL-index headers identify a published commit, including WAL resets.
// Within a read transaction the history caller checks this stamp again before reusing any facts.
function generation(file) {
  if (!file) return;
  let db, shm;
  try {
    db=openSync(file,"r");
    const stat=fstatSync(db,{bigint:true});
    const header=Buffer.alloc(100);
    if (readSync(db,header,0,100,0)!==100 || header[18]!==2) return;
    shm=openSync(file+"-shm","r");
    const pair=Buffer.alloc(96);
    if (readSync(shm,pair,0,96,0)!==96 || pair[12]!==1 || !pair.subarray(0,48).equals(pair.subarray(48))) return;
    if (pair.readUInt32LE(0)!==3007000 && pair.readUInt32BE(0)!==3007000) return;
    return [stat.dev,stat.ino,stat.birthtimeNs,stat.mtimeNs,header.subarray(24,32).toString("hex"),
      pair.subarray(0,48).toString("hex")].join("/");
  } catch { return; }
  finally { if (shm!==undefined) closeSync(shm); if (db!==undefined) closeSync(db); }
}

export function historyWatermarks() {
  const pages=new Map();
  return {
    generation,
    snapshot(file,id,before) {
      if (!before || generation(file)!==before) return {};
      const key=file+"\0"+id;
      let cell=pages.get(key);
      if (cell?.stamp!==before) cell={stamp:before};
      pages.delete(key);
      pages.set(key,cell);
      if (pages.size>128) pages.delete(pages.keys().next().value);
      return cell;
    },
  };
}
