import {createHash} from "node:crypto";
import {DatabaseSync} from "node:sqlite";
import {createBatch, batchAction} from "./local-ledger-batches.mjs";
import {createIdea, createIssue, ideaFields, invalid, LedgerError, patchIssue, promote} from "./local-ledger-records.mjs";

const prefixes = {issues:"ISS", ideas:"IDEA", batches:"BATCH"};
const entities = /^\/api\/(issues|ideas|batches)(?:\/([A-Z][A-Z0-9]{1,7}-\d+)(?:\/(promote|issues|l1|freeze|verify|release))?)?$/;
const notFound = () => { throw new LedgerError(404, "LEDGER_NOT_FOUND", "Entry or action not found"); };
const ok = (fields, status = 200) => ({status, body:{ok:true, ...fields}});

function fingerprint(method, path, input) {
  // Reordered fields in a retried JSON object have the same meaning.
  const body = JSON.stringify(input, (_key, value) => value && typeof value === "object" && !Array.isArray(value)
    ? Object.fromEntries(Object.keys(value).sort().map(key => [key, value[key]])) : value);
  return createHash("sha256").update(JSON.stringify([method, path, body])).digest("hex");
}

function write(store, method, kind, id, action, input) {
  if (method === "POST" && !id) {
    if (kind === "issues") return ok({issue:createIssue(store, input), notified:false}, 201);
    if (kind === "ideas") return ok({idea:createIdea(store, input)}, 201);
    return ok({batch:createBatch(store, input)}, 201);
  }
  if (!id) notFound();
  const record = store.get(kind, id);
  if (input.expected_revision !== undefined && input.expected_revision !== record.revision) {
    throw new LedgerError(409, "revision_conflict", "Entry has been updated");
  }
  if (method === "PATCH" && !action) {
    if (kind === "issues") return ok({issue:patchIssue(store, record, input), notified:false});
    if (kind === "ideas") return ok({idea:store.update(kind, record, ideaFields(input))});
  }
  if (method === "POST" && kind === "ideas" && action === "promote") return ok(promote(store, record, input));
  if (method === "POST" && kind === "batches" && ["issues","l1","freeze","verify","release"].includes(action)) {
    return ok({batch:batchAction(store, record, action, input)});
  }
  notFound();
}

function integerParam(params, name, fallback) {
  if (!params.has(name)) return fallback;
  const input = params.get(name);
  if (!/^\d+$/.test(input) || !Number.isSafeInteger(Number(input))) invalid("Invalid " + name);
  return Number(input);
}

export function openLocalLedger(filename) {
  const db = new DatabaseSync(filename);
  try {
    db.exec(`PRAGMA busy_timeout=3000;
      CREATE TABLE IF NOT EXISTS hub_records (
        kind TEXT NOT NULL, seq INTEGER NOT NULL, id TEXT NOT NULL UNIQUE,
        project TEXT NOT NULL, data TEXT NOT NULL, PRIMARY KEY(kind,seq)
      );
      CREATE INDEX IF NOT EXISTS hub_records_by_project ON hub_records(project,kind,seq);
      CREATE TABLE IF NOT EXISTS hub_receipts (operation TEXT PRIMARY KEY, digest TEXT NOT NULL, response TEXT NOT NULL);`);
  } catch (error) {
    db.close();
    throw error;
  }
  const sequence = db.prepare("SELECT coalesce(max(seq),0)+1 AS n FROM hub_records WHERE kind=?");
  const insert = db.prepare("INSERT INTO hub_records(kind,seq,id,project,data) VALUES(?,?,?,?,?)");
  const lookup = db.prepare("SELECT data FROM hub_records WHERE kind=? AND id=?");
  const save = db.prepare("UPDATE hub_records SET data=? WHERE kind=? AND id=?");
  const findReceipt = db.prepare("SELECT digest,response FROM hub_receipts WHERE operation=?");
  const saveReceipt = db.prepare("INSERT INTO hub_receipts VALUES(?,?,?)");

  const store = {
    get(kind, id) {
      const row = lookup.get(kind, id);
      if (!row) notFound();
      return JSON.parse(row.data);
    },
    create(kind, fields) {
      const seq = sequence.get(kind).n;
      const id = prefixes[kind] + "-" + String(seq).padStart(3,"0");
      const record = {...fields, id, revision:1, created_at:this.now, updated_at:this.now};
      insert.run(kind, seq, id, record.project, JSON.stringify(record));
      return record;
    },
    update(kind, old, patch) {
      if (Object.entries(patch).every(([k,v]) => JSON.stringify(old[k]) === JSON.stringify(v))) return old;
      const record = {...old, ...patch, revision:old.revision+1, updated_at:this.now};
      save.run(JSON.stringify(record), kind, record.id);
      return record;
    },
  };

  function list(kind, params) {
    const where = ["kind=?"];
    const bindings = [kind];
    for (const field of ["project","status","severity","module","dispatch_state","assignee_session_id","batch_id"]) {
      const value = params.get(field);
      if (!value) continue;
      where.push((field === "project" ? "project" : "json_extract(data,'$."+field+"')") + "=?");
      bindings.push(value);
    }
    if (kind === "issues" && ["1","true"].includes(params.get("open"))) {
      where.push("json_extract(data,'$.status') NOT IN ('closed','wontfix')");
    }
    const q = (params.get("query") ?? params.get("q") ?? "").trim();
    if (q) {
      const fields = ["id","title","description","notes","tags","module"];
      where.push("(" + fields.map(field => "instr(lower(json_extract(data,'$."+field+"')),lower(?))>0").join(" OR ") + ")");
      bindings.push(...fields.map(() => q));
    }
    const from = " FROM hub_records WHERE " + where.join(" AND ");
    const limit = integerParam(params, "limit", -1);
    const offset = integerParam(params, "offset", 0);
    const total = db.prepare("SELECT count(*) AS n" + from).get(...bindings).n;
    const rows = db.prepare("SELECT data" + from + " ORDER BY seq DESC LIMIT ? OFFSET ?").all(...bindings,limit,offset);
    return ok({items:rows.map(row => JSON.parse(row.data)), total});
  }

  function handle(method, upstreamPath, input = {}) {
    try {
      const {pathname,searchParams,search} = new URL(upstreamPath,"http://localhost");
      if (method === "GET" && pathname === "/api/swarm/missions") {
        return ok({missions:[], alerts:[], next_cursor:0, summary:{
          working_members:0, standby_members:0, attention_members:0, ended_missions:0, total_tokens:0,
        }});
      }
      if (method === "POST" && /^\/api\/swarm\/missions\/[^/]+\/(?:settle|halt)$/.test(pathname)) {
        throw new LedgerError(501, "LOCAL_MISSIONS_UNAVAILABLE", "The local ledger has no mission executor");
      }
      const match = entities.exec(pathname);
      if (!match) notFound();
      const [,kind,id,action] = match;
      if (method === "GET" && !id) return list(kind,searchParams);
      if (search || !["POST","PATCH"].includes(method)) notFound();
      if (!input || typeof input !== "object" || Array.isArray(input)) invalid("Expected an object");
      const operation = input.operation_id ?? input.operationId;
      if (operation !== undefined && (typeof operation !== "string" || !/^[\w.:-]{1,128}$/.test(operation))) {
        invalid("Invalid operation_id");
      }
      const digest = operation ? fingerprint(method, pathname, input) : null;
      db.exec("BEGIN IMMEDIATE");
      try {
        const prior = operation && findReceipt.get(operation);
        let response;
        if (prior) {
          if (prior.digest !== digest) throw new LedgerError(409, "OP_CONFLICT", "Operation already has different input");
          response = JSON.parse(prior.response);
          response.body.replayed = true;
        } else {
          store.now = new Date().toISOString();
          response = write(store, method, kind, id, action, input);
          if (operation) saveReceipt.run(operation,digest,JSON.stringify(response));
        }
        db.exec("COMMIT");
        return response;
      } catch (error) {
        db.exec("ROLLBACK");
        throw error;
      }
    } catch (error) {
      if (!(error instanceof LedgerError)) throw error;
      return {status:error.status, body:{ok:false, code:error.code, error:error.code, message:error.message}};
    }
  }

  const projects = db.prepare("SELECT DISTINCT project FROM hub_records ORDER BY project");
  return {
    check() { db.prepare("SELECT id FROM hub_records LIMIT 1").get(); },
    handle,
    snapshot() {
      return {schemaVersion:1, available:true, projects:projects.all().map(({project}) => ({id:project,name:project})),
        tasks:[], bindings:[], sessionProjectBindings:[]};
    },
    close() { db.close(); },
  };
}
