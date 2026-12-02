import { mkdirSync } from "node:fs";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";

// Only offer inverses for named gateway permits or an observed enable → disable
// transition on a single inbound block. Manual changes have observation times.
export function safeRuleName(name) {
  return typeof name === "string" && name.length <= 256 && name.trim() === name
    && Boolean(name) && !/["%!\x00-\x1f\x7f]/u.test(name) && !name.endsWith("\\") && name.toLowerCase() !== "all";
}

export function historyInventory(rules, port, relevantBlockNames) {
  const entries = [];
  const byName = Map.groupBy(rules, rule => rule.ruleName.toLowerCase());
  for (const [key, group] of byName) {
    const rule = group[0];
    if (!safeRuleName(rule.ruleName)) continue;
    const owned = /^(?:pocket cove gateway|agentpocket gateway) ([1-9]\d{3,4})$/.exec(key);
    if (owned && group.length === 1 && Number(owned[1]) >= 1024 && Number(owned[1]) <= 65535 &&
        group.every(r => r.direction === "in" && r.action === "allow" && ["TCP", "6"].includes(r.protocol) && r.localPort === owned[1])) {
      entries.push({name:rule.ruleName, kind:"allow", port:Number(owned[1]), active:group.some(r => r.enabled)});
    } else if (group.length === 1 && rule.direction === "in" && rule.action === "block") {
      entries.push({name:rule.ruleName, kind:"block", port, active:!rule.enabled,
        binding:JSON.stringify([rule.direction,rule.protocol,rule.localPort]), relevant:relevantBlockNames.has(rule.ruleName)});
    } else {
      entries.push({name:rule.ruleName, kind:"unknown"});
    }
  }
  return entries;
}

function undo(row) {
  if (!row.active || row.uncertain || !safeRuleName(row.name)) return null;
  if (row.kind === "block") return `netsh advfirewall firewall set rule name="${row.name}" dir=in new enable=yes`;
  if (!Number.isInteger(row.port) || ![`pocket cove gateway ${row.port}`, `agentpocket gateway ${row.port}`].includes(row.name.toLowerCase())) return null;
  return `netsh advfirewall firewall delete rule name="${row.name}" dir=in protocol=TCP localport=${row.port}`;
}

export function firewallHistory(stateDir, {inventory, action, port, seen, before, details = false} = {}) {
  mkdirSync(stateDir, {recursive:true});
  const db = new DatabaseSync(join(stateDir, "setup-firewall-history.sqlite"));
  try {
    db.exec(`PRAGMA busy_timeout=2000;
      CREATE TABLE IF NOT EXISTS rules (name TEXT PRIMARY KEY, kind TEXT, port INTEGER, active INTEGER, uncertain INTEGER, binding TEXT);
      CREATE TABLE IF NOT EXISTS events (id INTEGER PRIMARY KEY, name TEXT, kind TEXT, port INTEGER, active INTEGER, observedAt TEXT);
      CREATE INDEX IF NOT EXISTS events_by_name ON events(name,id);
      CREATE TABLE IF NOT EXISTS cursor (seen INTEGER);
      BEGIN IMMEDIATE;`);
    if (!db.prepare("PRAGMA table_info(rules)").all().some(column => column.name === "binding")) {
      db.exec("ALTER TABLE rules ADD COLUMN binding TEXT");
    }
    const known = new Map(db.prepare("SELECT * FROM rules").all().map(row => [row.name.toLowerCase(),row]));
    const put = db.prepare("INSERT OR REPLACE INTO rules VALUES (?,?,?,?,?,?)");
    const event = db.prepare("INSERT INTO events(name,kind,port,active,observedAt) VALUES (?,?,?,?,?)");
    function observe(entry) {
      const key = entry.name.toLowerCase();
      let old = known.get(key);
      if (old && old.kind === "block" && entry.binding !== old.binding) {
        db.prepare("DELETE FROM rules WHERE name=?").run(old.name);
        known.delete(key);
        old = undefined;
      }
      if (!old && !entry.active && entry.kind === "allow") return;
      if (!old && entry.kind === "block" && (entry.active || !entry.relevant)) return;
      const name = old?.name ?? entry.name;
      const active = Number(entry.active);
      const entryPort = old?.port ?? entry.port;
      if (old?.active === active && !old.uncertain) return;
      const binding = entry.binding ?? null;
      put.run(name,entry.kind,entryPort,active,0,binding);
      known.set(key,{name,kind:entry.kind,port:entryPort,active,uncertain:0,binding});
      if ((!old && active) || (old && old.active !== active)) event.run(name,entry.kind,entryPort,active,new Date().toISOString());
    }
    if (action) observe({name:`Pocket Cove Gateway ${port}`,kind:"allow",port,active:action==="allow"});
    if (Array.isArray(inventory)) {
      const present = new Set();
      for (const entry of inventory) {
        const key = entry.name.toLowerCase();
        present.add(key);
        const old = known.get(key);
        if (entry.kind === "unknown" || (old && old.kind !== entry.kind)) {
          if (old) db.prepare("UPDATE rules SET uncertain=1 WHERE name=?").run(old.name);
        } else observe(entry);
      }
      for (const [key,row] of known) {
        if (present.has(key)) continue;
        if (row.kind === "block") {
          // A deleted rule cannot be re-enabled. Forget its baseline so a new
          // disabled rule with the same name is never mistaken for our change.
          db.prepare("DELETE FROM rules WHERE name=?").run(row.name);
        } else observe({...row,active:false});
      }
    }
    const revision = db.prepare("SELECT coalesce(max(id),0) AS n FROM events").get().n;
    let seenRevision = db.prepare("SELECT seen FROM cursor").get()?.seen ?? 0;
    if (Number.isSafeInteger(seen) && seen > seenRevision && seen <= revision) {
      db.exec("DELETE FROM cursor");
      db.prepare("INSERT INTO cursor VALUES (?)").run(seen);
      seenRevision = seen;
    }
    const result = {revision,seenRevision,hasUnread:revision > seenRevision};
    if (details) {
      const rows = db.prepare(`SELECT e.*, r.active AS currentActive,r.uncertain,
        (SELECT max(last.id) FROM events last WHERE last.name=e.name) AS latest
        FROM events e LEFT JOIN rules r ON e.name=r.name
        WHERE e.id < ? ORDER BY e.id DESC LIMIT 51`).all(before ?? Number.MAX_SAFE_INTEGER);
      result.nextBefore = rows.length > 50 ? rows[49].id : null;
      result.entries = rows.slice(0,50).map(row => ({
        id:row.id, name:row.name, kind:row.kind, port:row.port, active:Boolean(row.active), observedAt:row.observedAt,
        restoreCommand:row.latest === row.id && row.currentActive ? undo(row) : null,
      }));
    }
    db.exec("COMMIT");
    return result;
  } finally { db.close(); }
}
