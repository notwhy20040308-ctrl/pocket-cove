import { transaction } from "./transaction.mjs";
import { DatabaseSync } from "node:sqlite";
import { readFileSync, mkdirSync } from "node:fs";
import { join } from "node:path";
import { sourceSpec, contribution, insert, observations, integer, nonempty } from "./gateway-index/rows.mjs";
import { affected, remember, project, nativeFields, writeDayTotal } from "./gateway-index/projections.mjs";
import { localDate, localHour } from "../shared/usage-calendar.mjs";
import { scanStore } from "./gateway-index/scan-store.mjs";
import { indexReader } from "./gateway-index/reader.mjs";

const staging = ["staging_contributions","staging_session_summary","staging_daily_buckets","staging_daily_platform"];
const schema = readFileSync(new URL("./gateway-index/schema.sql",import.meta.url),"utf8");
const filename = config => join(config.stateDir,"gateway-index.sqlite");

function initializeSchema(db) {
  const migrations = [];
  const indexes = db.prepare("SELECT sql FROM sqlite_schema WHERE type='index' AND tbl_name=? AND sql IS NOT NULL");
  for (const table of ["daily_rollup_buckets", "staging_daily_buckets"]) {
    const columns = db.prepare(`PRAGMA table_info(${table})`).all();
    if (!columns.some(column => column.name === "time_zone" && column.pk === 0)) continue;
    const previous = table + "_before_zone_key";
    // Recap readers use rowid as a tie breaker. Keep it along with all existing fields.
    migrations.push({table, previous, indexes:indexes.all(table), fields:["rowid", ...columns.map(column => column.name)].join(",")});
    db.exec(`ALTER TABLE ${table} RENAME TO ${previous}`);
  }
  db.exec(schema);
  for (const {table, previous, indexes, fields} of migrations) {
    db.exec(`INSERT INTO ${table} (${fields}) SELECT ${fields} FROM ${previous}; DROP TABLE ${previous}`);
    for (const {sql} of indexes) db.exec(sql);
  }
}

export function openGatewayIndexReader(config) {
  return indexReader(filename(config));
}

// The lock database contains no data. SQLite releases its reserved writer lock on process exit;
// the index connection remains free to commit short WAL transactions while the coordinator lives.
export function openGatewayIndexWriter(config) {
  mkdirSync(config.stateDir,{recursive:true});
  const file = filename(config);
  const lock = new DatabaseSync(file+".writer");
  let db;
  try {
    lock.exec("PRAGMA busy_timeout=0; BEGIN IMMEDIATE");
    db = new DatabaseSync(file);
    db.exec("PRAGMA journal_mode=WAL; PRAGMA synchronous=NORMAL; PRAGMA busy_timeout=1000");
    transaction(db,() => initializeSchema(db));
  } catch (e) {
    db?.close(); lock.close(); throw e;
  }
  const wm = key => db.prepare("SELECT * FROM source_watermarks WHERE source_key=?").get(key);
  const current = key => db.prepare("SELECT * FROM usage_contributions WHERE contrib_key=?").get(key);
  const getJob = id => {
    const job = db.prepare("SELECT * FROM rebuild_jobs WHERE job_id=?").get(id);
    if (!job) throw new Error("unknown rebuild job");
    return job;
  };
  const clean = id => {
    for (const table of staging) db.prepare(`DELETE FROM ${table} WHERE job_id=?`).run(id);
  };
  function saveWatermark(source, progress, stamp) {
    insert(db,"source_watermarks",{source_key:source.sourceKey,platform:source.platform,file_identity:source.fileIdentity,
      active_generation:source.generation,cursor_primary:integer(progress.primary ?? 0,"primary cursor"),
      cursor_secondary:integer(progress.secondary ?? 0,"secondary cursor"),
      cursor_meta_json:JSON.stringify({sequence:integer(progress.sequence,"sequence"),scope:source.scopeKey,
        coverage:source.coverage,timeZone:source.timeZone,rulesVersion:source.rulesVersion,basis:source.basis,parserRevision:source.parserRevision,extra:progress.meta ?? null}),
      last_verified_ms:stamp,updated_at_ms:stamp},true);
  }
  function checkScope(source) {
    const conflict = db.prepare(`SELECT 1 FROM source_watermarks WHERE source_key<>?
      AND json_extract(cursor_meta_json,'$.scope')=? LIMIT 1`).get(source.sourceKey,source.scopeKey);
    if (conflict) throw new Error("scope already owned by another source");
  }
  function checkOwner(source,row) {
    if (row && (row.scope_key !== source.scopeKey || row.platform !== source.platform))
      throw new Error("contribution belongs to another scope");
  }
  function nativeInputs(summaries) {
    return new Map(summaries.map(({sessionId,fields}) => [nonempty(sessionId,"sessionId"),observations(fields)]));
  }
  const sessionOwner=db.prepare("SELECT scope_key,platform FROM session_summary WHERE session_key=?");
  const oldReceipt=db.prepare("SELECT * FROM usage_contributions WHERE contrib_key=?");
  const stagedReceipt=db.prepare("SELECT * FROM staging_contributions WHERE job_id=? AND contrib_key=?");
  function putEvents(source, events, keys, job) {
    for (const event of events) {
      const row = contribution(source,event);
      checkOwner(source,sessionOwner.get(row.session_key));
      const old=oldReceipt.get(row.contrib_key);
      const prev=job ? stagedReceipt.get(job,row.contrib_key) : old;
      checkOwner(source,old);
      remember(keys,prev); remember(keys,row);
      insert(db,job ? "staging_contributions" : "usage_contributions",job ? {job_id:job,...row} : row,true);
    }
  }
  function applyOne(input,{events=[],remove=[],hide=[],summaries=[],progress}, deferredDates) {
      const source = sourceSpec(input);
      const prior = wm(source.sourceKey);
      checkScope(source);
      const sequence = integer(progress.sequence,"sequence");
      if (prior) {
        const meta = JSON.parse(prior.cursor_meta_json);
        if (prior.active_generation !== source.generation || prior.file_identity !== source.fileIdentity ||
            prior.platform !== source.platform || source.parserRevision !== meta.parserRevision || source.basis !== meta.basis ||
            source.scopeKey !== meta.scope || source.timeZone !== meta.timeZone || source.rulesVersion !== meta.rulesVersion)
          throw new Error("source changed: rebuild required");
        if (sequence === meta.sequence) return {replayed:true};
        if (sequence < meta.sequence) throw new Error("stale increment");
      }
      const native = nativeInputs(summaries);
      const keys = affected();
      for (const session of native.keys()) {
        checkOwner(source,db.prepare("SELECT scope_key,platform FROM session_summary WHERE session_key=?").get(session));
        keys.sessions.add(session);
      }
      if (prior && JSON.parse(prior.cursor_meta_json).coverage !== source.coverage) {
        for (const row of db.prepare("SELECT DISTINCT session_key,platform,local_date,time_zone FROM usage_contributions WHERE scope_key=?").iterate(source.scopeKey))
          remember(keys,row);
      }
      const invalidatedWindow = new Set();
      for (const key of [...remove,...hide]) {
        const row = current(key);
        checkOwner(source,row); remember(keys,row);
        if (row?.visible_in_branch) invalidatedWindow.add(row.session_key);
      }
      for (const key of remove) db.prepare("DELETE FROM usage_contributions WHERE contrib_key=?").run(key);
      for (const key of hide) db.prepare("UPDATE usage_contributions SET visible_in_branch=0 WHERE contrib_key=?").run(key);
      putEvents(source,events,keys);
      for (const session of keys.sessions) {
        const priorSummary = db.prepare("SELECT * FROM session_summary WHERE session_key=?").get(session);
        const survives = db.prepare("SELECT 1 FROM usage_contributions WHERE session_key=? LIMIT 1").get(session);
        if (priorSummary && survives) {
          const retained = nativeFields(priorSummary);
          if (invalidatedWindow.has(session)) {
            retained.occupied_tokens = null;
            retained.window_tokens = null;
            retained.compaction_limit = null;
          }
          native.set(session,{...retained,...native.get(session)});
        }
      }
      const stamp = Date.now();
      saveWatermark(source,progress,stamp);
      if (deferredDates) {
        for (const key of keys.dates) deferredDates.set(key,source);
        keys.dates.clear();
      }
      project(db,keys,source,native,{stamp});
      return {replayed:false,affectedDates:[...keys.dates].map(k=>JSON.parse(k)[1])};
  }
  function apply(source, change) {
    return transaction(db, () => applyOne(source, change));
  }

  function beginRebuild(jobId,input) {
    nonempty(jobId,"jobId");
    const source = sourceSpec(input);
    return transaction(db,() => {
      const prior = wm(source.sourceKey);
      const existing = db.prepare("SELECT * FROM rebuild_jobs WHERE job_id=?").get(jobId);
      if (existing) {
        if (JSON.stringify(JSON.parse(existing.cursor_json).source)!==JSON.stringify(source)) throw new Error("job identity mismatch");
        return existing.status;
      }
      checkScope(source);
      if (prior && (prior.platform !== source.platform || JSON.parse(prior.cursor_meta_json).scope !== source.scopeKey)) throw new Error("source scope changed");
      if (prior && prior.active_generation >= source.generation) throw new Error("rebuild needs a new generation");
      const cursor = {source,prior:prior ?? null,batch:-1};
      insert(db,"rebuild_jobs",{job_id:jobId,scope_key:source.scopeKey,build_generation:source.generation,
        time_zone:source.timeZone,rules_version:source.rulesVersion,cursor_json:JSON.stringify(cursor),
        status:"building",updated_at_ms:Date.now()});
      // A rollback removes a receipt from the visible branch. Its actual usage may only survive here.
      const retained = affected();
      for (const row of db.prepare("SELECT * FROM usage_contributions WHERE scope_key=? AND visible_in_branch=0 AND counted_request=1").iterate(source.scopeKey)) {
        row.generation = source.generation;
        row.time_zone = source.timeZone;
        row.rules_version = source.rulesVersion;
        row.local_date = localDate(row.occurred_at_ms,source.timeZone);
        row.local_hour = localHour(row.occurred_at_ms,source.timeZone);
        insert(db,"staging_contributions",{job_id:jobId,...row});
        remember(retained,row);
      }
      project(db,retained,source,new Map(),{job:jobId,stagingInput:true,stamp:Date.now()});
      return "building";
    });
  }

  function stage(jobId,{batch,events=[],summaries=[]}) {
    return transaction(db,() => {
      const job = getJob(jobId);
      if (job.status !== "building") throw new Error("job is not building");
      const cursor = JSON.parse(job.cursor_json);
      integer(batch,"batch");
      if (batch <= cursor.batch) return {replayed:true};
      if (batch !== cursor.batch+1) throw new Error("missing stage batch");
      const keys = affected();
      putEvents(cursor.source,events,keys,jobId);
      const native = nativeInputs(summaries);
      for (const session of native.keys()) keys.sessions.add(session);
      for (const session of keys.sessions) {
        const prev = db.prepare("SELECT payload_json FROM staging_session_summary WHERE job_id=? AND session_key=?").get(jobId,session);
        if (prev && db.prepare("SELECT 1 FROM staging_contributions WHERE job_id=? AND session_key=? LIMIT 1").get(jobId,session))
          native.set(session,{...nativeFields(JSON.parse(prev.payload_json)),...native.get(session)});
      }
      const stamp = Date.now();
      project(db,keys,cursor.source,native,{job:jobId,stagingInput:true,stamp});
      cursor.batch=batch;
      db.prepare("UPDATE rebuild_jobs SET cursor_json=?,updated_at_ms=? WHERE job_id=?").run(JSON.stringify(cursor),stamp,jobId);
      return {replayed:false};
    });
  }
  function publishOne(jobId,{lastBatch,progress}) {
    const job = getJob(jobId);
    if (job.status === "published") return {replayed:true};
    const {source,prior,batch} = JSON.parse(job.cursor_json);
    if (job.status !== "building" || lastBatch !== batch) throw new Error("incomplete rebuild");
    checkScope(source);
    if (JSON.stringify(wm(source.sourceKey) ?? null) !== JSON.stringify(prior)) throw new Error("source advanced: restart rebuild");
    const keys = affected();
    for (const row of db.prepare("SELECT DISTINCT session_key,platform,local_date,time_zone FROM usage_contributions WHERE scope_key=?").iterate(source.scopeKey)) remember(keys,row);
    for (const row of db.prepare("SELECT DISTINCT session_key,platform,local_date,time_zone FROM staging_contributions WHERE job_id=?").iterate(jobId)) remember(keys,row);
    for (const row of db.prepare("SELECT session_key FROM staging_session_summary WHERE job_id=?").iterate(jobId))
      checkOwner(source,db.prepare("SELECT scope_key,platform FROM session_summary WHERE session_key=?").get(row.session_key));
    db.prepare("DELETE FROM daily_rollup_buckets WHERE session_key IN (SELECT session_key FROM session_summary WHERE scope_key=?)").run(source.scopeKey);
    db.prepare("DELETE FROM usage_contributions WHERE scope_key=?").run(source.scopeKey);
    db.prepare("DELETE FROM session_summary WHERE scope_key=?").run(source.scopeKey);
    copyStaging("usage_contributions","staging_contributions",jobId);
    for (const row of db.prepare("SELECT payload_json FROM staging_session_summary WHERE job_id=?").iterate(jobId))
      insert(db,"session_summary",JSON.parse(row.payload_json));
    copyStaging("daily_rollup_buckets","staging_daily_buckets",jobId);
    const stamp = Date.now();
    saveWatermark(source,progress,stamp);
    for (const key of keys.dates) {
      const [platform,date,zone] = JSON.parse(key);
      // Staged platform totals only cover this scope. Merge sibling sessions at cutover.
      db.prepare("DELETE FROM daily_platform_rollup WHERE platform=? AND date=? AND time_zone=?").run(platform,date,zone);
      const sibling = db.prepare(`SELECT 1 FROM daily_rollup_buckets b JOIN session_summary s USING(session_key)
        WHERE b.platform=? AND b.date=? AND b.time_zone=? AND s.scope_key<>? LIMIT 1`).get(platform,date,zone,source.scopeKey);
      if (sibling) writeDayTotal(db,source,platform,date,zone,stamp);
      else {
        const staged = db.prepare(`SELECT * FROM staging_daily_platform WHERE job_id=? AND platform=? AND date=? AND time_zone=?`)
          .get(jobId,platform,date,zone);
        if (staged) {
          const { job_id, ...row } = staged;
          insert(db,"daily_platform_rollup",row);
        }
      }
    }
    clean(jobId);
    db.prepare("UPDATE rebuild_jobs SET status='published',affected_dates_json=?,updated_at_ms=? WHERE job_id=?")
      .run(JSON.stringify([...keys.dates]),stamp,jobId);
    return {replayed:false,affectedDates:[...keys.dates].map(k=>JSON.parse(k)[1])};
  }
  function publish(jobId, options) {
    return transaction(db,() => publishOne(jobId,options));
  }
  // A time-zone/rules change can prepare each scope independently, then expose all scopes in one commit.
  function publishTogether(jobs) {
    return transaction(db,() => jobs.map(({jobId,lastBatch,progress}) => publishOne(jobId,{lastBatch,progress})));
  }
  function copyStaging(active,staged,id) {
    const columns = db.prepare(`PRAGMA table_info(${active})`).all().map(x=>x.name).join(",");
    db.prepare(`INSERT INTO ${active} (${columns}) SELECT ${columns} FROM ${staged} WHERE job_id=?`).run(id);
  }
  return {apply,beginRebuild,stage,publish,publishTogether,
    ingestion: () => scanStore(db, applyOne, wm),
    abort(jobId) { return transaction(db,() => {
      if (getJob(jobId).status === "building") {
        clean(jobId);
        db.prepare("UPDATE rebuild_jobs SET status='aborted' WHERE job_id=?").run(jobId);
      }
    }); },
    close() { try { db.close(); } finally { lock.close(); } },
  };
}
