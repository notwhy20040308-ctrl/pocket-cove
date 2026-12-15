import { affected, project } from "./projections.mjs";
import { dateRangeList, localDate } from "../../shared/usage-calendar.mjs";
import { changedRecapDays, nativeBuckets } from "./native-rollups.mjs";
import { transaction } from "../transaction.mjs";

// Pending pages and the source cursor share a transaction. Readers use only the last published scan.
export function scanStore(db, applyOne, watermark) {
  db.exec(`CREATE TABLE IF NOT EXISTS ingest_state(
    platform TEXT PRIMARY KEY, cursor_json TEXT, ready_json TEXT, zone TEXT, observed_ms INTEGER, stale INTEGER DEFAULT 0);
    CREATE TABLE IF NOT EXISTS ingest_pending(
    page INTEGER PRIMARY KEY, platform TEXT NOT NULL, payload TEXT NOT NULL);
    CREATE TABLE IF NOT EXISTS ingest_heatmap_progress(
      platform TEXT NOT NULL, zone TEXT NOT NULL, first_day TEXT NOT NULL, last_day TEXT NOT NULL,
      checked_ms INTEGER NOT NULL, points TEXT NOT NULL, PRIMARY KEY(platform,zone));
    CREATE TABLE IF NOT EXISTS ingest_recap_revisions(
      platform TEXT NOT NULL, zone TEXT NOT NULL, date TEXT NOT NULL, revision TEXT NOT NULL,
      PRIMARY KEY(platform,zone,date));
    CREATE TABLE IF NOT EXISTS ingest_recap_days(
      platform TEXT NOT NULL, zone TEXT NOT NULL, date TEXT NOT NULL, checked_ms INTEGER NOT NULL,
      PRIMARY KEY(platform,zone,date));
    CREATE TABLE IF NOT EXISTS ingest_public_receipts(
      platform TEXT NOT NULL, receipt_key TEXT NOT NULL, date TEXT NOT NULL, payload TEXT NOT NULL,
      PRIMARY KEY(platform,receipt_key));
    CREATE INDEX IF NOT EXISTS ingest_receipts_by_date ON ingest_public_receipts(platform,date);
    CREATE INDEX IF NOT EXISTS ingest_pending_platform ON ingest_pending(platform,page);
    CREATE INDEX IF NOT EXISTS idx_source_scope ON source_watermarks(json_extract(cursor_meta_json,'$.scope'));
    CREATE INDEX IF NOT EXISTS idx_contrib_source_key ON usage_contributions(source_key,contrib_key);`);
  const fields=new Set(db.prepare("PRAGMA table_info(session_summary)").all().map(row=>row.name));
  if (!fields.has("context_json")) db.exec("ALTER TABLE session_summary ADD COLUMN context_json TEXT");
  if (!fields.has("context_checked_ms")) db.exec("ALTER TABLE session_summary ADD COLUMN context_checked_ms INTEGER");
  const captures=new Set(db.prepare("PRAGMA table_info(ingest_recap_days)").all().map(row=>row.name));
  if (!captures.has("started_ms")) db.exec("ALTER TABLE ingest_recap_days ADD COLUMN started_ms INTEGER");
  const stateFields=new Set(db.prepare("PRAGMA table_info(ingest_state)").all().map(row=>row.name));
  if (!stateFields.has("checked_ms")) db.exec("ALTER TABLE ingest_state ADD COLUMN checked_ms INTEGER");
  const state = db.prepare("SELECT zone,ready_json,observed_ms,checked_ms,stale FROM ingest_state WHERE platform=?");
  const readCursor=db.prepare("SELECT cursor_json FROM ingest_state WHERE platform=?");
  const resumed=new Map();
  const pending = db.prepare("SELECT page,payload FROM ingest_pending WHERE platform=? AND page>=? ORDER BY page");
  const multiple = db.prepare("SELECT 1 FROM ingest_pending WHERE platform=? LIMIT 1 OFFSET 1");
  // A source can span pages. Find its final page without bringing all event
  // bodies into V8. Works for existing interrupted scans as well as new ones.
  const manifest = db.prepare(`SELECT page,json_extract(payload,'$.reset') AS reset,
      (SELECT json_group_array(json_extract(value,'$.source.sourceKey'))
       FROM json_each(payload,'$.changes')) AS sources
    FROM ingest_pending WHERE platform=? ORDER BY page`);
  const oldKeys = db.prepare("SELECT contrib_key,counted_request,visible_in_branch FROM usage_contributions WHERE source_key=?");
  const scopes = db.prepare("SELECT * FROM source_watermarks WHERE platform=?");
  const lookup = db.prepare("SELECT contrib_key FROM usage_contributions WHERE source_key=? AND contrib_key>? ORDER BY contrib_key LIMIT ?");
  const columns = ["requests","measuredRequests","inputTokens","cachedInputTokens","outputTokens"];
  function nativeDays(platform,zone,snapshot,stamp) {
    db.prepare("DELETE FROM daily_platform_rollup WHERE platform=? AND time_zone=? AND date BETWEEN ? AND ?")
      .run(platform,zone,snapshot.from,snapshot.to);
    const put = db.prepare(`INSERT INTO daily_platform_rollup(platform,date,time_zone,source_name,input_basis,coverage,
      requests,measured_requests,input_tokens,cached_tokens,output_tokens,revision,updated_at_ms)
      VALUES (?,?,?,?,?,'source_days',?,?,?,?,?,?,?)`);
    for (const p of snapshot.points) {
      if (p.date<snapshot.from || p.date>snapshot.to) continue;
      put.run(platform,p.date,zone,platform,snapshot.inputBasis ?? "includes_cache_read",
        ...columns.map(k=>p[k] ?? null),JSON.stringify(p),stamp);
    }
  }
  function retireDuplicateProgress(platform,zone,ready) {
    if (!ready.heatmap || ready.legacyHeatmapAt) return;
    const progress=db.prepare("SELECT first_day,last_day,points FROM ingest_heatmap_progress WHERE platform=? AND zone=?").get(platform,zone);
    if (!progress) return;
    const {first_day:from,last_day:to}=progress;
    if (from<(ready.heatmapFrom ?? ready.from ?? "") || to>(ready.heatmapTo ?? ready.to ?? "9999-12-31") ||
        ready.heatmapGaps?.some(([lo,hi])=>lo<=to && hi>=from)) return;
    const points=JSON.parse(progress.points).filter(p=>p.date>=from && p.date<=to).sort((a,b)=>a.date.localeCompare(b.date));
    const rows=db.prepare(`SELECT date,requests,measured_requests measuredRequests,input_tokens inputTokens,
      cached_tokens cachedInputTokens,output_tokens outputTokens FROM daily_platform_rollup
      WHERE platform=? AND time_zone=? AND date BETWEEN ? AND ? ORDER BY date`).all(platform,zone,from,to);
    // Native local-measurement series omit requests. Compare every published measure, including missing vs zero.
    const keys=points.some(p=>p.requests!==undefined) ? columns : columns.slice(1);
    if (rows.length===points.length && rows.every((r,i)=>r.date===points[i].date &&
        keys.every(k=>(points[i][k] ?? null)===r[k]))) {
      db.prepare("DELETE FROM ingest_heatmap_progress WHERE platform=? AND zone=?").run(platform,zone);
    }
  }
  const receipts=new Set(db.prepare("PRAGMA table_info(ingest_public_receipts)").all().map(row=>row.name));
  if (!receipts.has("captured_digest")) db.exec("ALTER TABLE ingest_public_receipts ADD COLUMN captured_digest TEXT");
  const putReceipt=db.prepare(`INSERT INTO ingest_public_receipts(platform,receipt_key,date,payload,captured_digest) VALUES(?,?,?,?,?)
    ON CONFLICT(platform,receipt_key) DO UPDATE SET date=excluded.date,payload=excluded.payload,captured_digest=excluded.captured_digest
    WHERE payload<>excluded.payload OR captured_digest IS NOT excluded.captured_digest`);
  function commitPages(platform,zone,scan,stamp,saved,protectedDays,release={}) {
    const bySource = new Map();
    let reset = false;
    function add(change) {
      const {source} = change;
      if (platform !== source.platform) throw new Error("source platform mismatch");
      let entry = bySource.get(source.sourceKey);
      if (!entry || change.replace) {
        entry={source,events:new Map(),remove:new Set(),hide:new Set(),summaries:new Map(),replace:!!change.replace};
        bySource.set(source.sourceKey,entry);
      }
      entry.source=source;
      entry.retainBilled=change.retainBilled ?? entry.retainBilled;
      for (const key of change.remove ?? []) {entry.events.delete(key);entry.hide.delete(key);entry.remove.add(key);}
      for (const key of change.hide ?? []) {entry.remove.delete(key);entry.hide.add(key);}
      for (const event of change.events ?? []) {
        entry.hide.delete(event.key);entry.remove.delete(event.key);entry.events.set(event.key,event);
      }
      for (const s of change.summaries ?? []) entry.summaries.set(s.sessionId,s);
    }
    const dates=new Map();
    function publish(key,entry) {
      const prior=watermark(key);
      const meta=prior && JSON.parse(prior.cursor_meta_json);
      const source={...entry.source,timeZone:zone,generation:prior?.active_generation ?? 1};
      if (entry.replace || reset) {
        for (const row of oldKeys.iterate(key)) if (!entry.events.has(row.contrib_key)) {
          if ((entry.retainBilled || !reset && !row.visible_in_branch) && row.counted_request) entry.hide.add(row.contrib_key);
          else entry.remove.add(row.contrib_key);
        }
        if (prior) {db.prepare("DELETE FROM source_watermarks WHERE source_key=?").run(key);source.generation++;}
      }
      applyOne(source,{events:[...entry.events.values()],remove:[...entry.remove],hide:[...entry.hide],
        summaries:[...entry.summaries.values()],progress:{sequence:(meta?.sequence ?? 0)+1}},dates);
    }
    const lastPage = new Map();
    let start = 0;
    if (multiple.get(platform)) {
      for (const row of manifest.iterate(platform)) {
        if (row.reset) {
          start = row.page;
          lastPage.clear();
        }
        for (const key of JSON.parse(row.sources)) lastPage.set(key,row.page);
      }
    }
    for (const row of pending.iterate(platform,start)) {
      const page=JSON.parse(row.payload);
      if (page.reset) reset=true;
      for (const c of page.changes) {
        add(c);
        if (reset && !lastPage.has(c.source.sourceKey)) lastPage.set(c.source.sourceKey,row.page);
      }
      // Preserve first-appearance order across overlapping pages. All writes
      // remain in the original transaction; day totals still publish last.
      for (const [key,entry] of bySource) {
        if (lastPage.get(key)>row.page) break;
        publish(key,entry);
        bySource.delete(key);
      }
    }
    if (reset) for (const old of scopes.all(platform)) {
      if (lastPage.has(old.source_key)) continue;
      const meta=JSON.parse(old.cursor_meta_json);
      const source={platform,sourceKey:old.source_key,scopeKey:meta.scope,basis:meta.basis};
      add({source,replace:true});
      publish(old.source_key,bySource.get(old.source_key));
      bySource.delete(old.source_key);
    }
    const priorDays=saved.fallbackDates ?? (saved.legacyHeatmapAt ? dateRangeList(saved.heatmapFrom,saved.heatmapTo) : []);
    const adoptsLedger=priorDays.length && scan.ready?.heatmap && !scan.heatmapSnapshot;
    if (adoptsLedger) {
      for (const date of priorDays) {
        if (protectedDays.has(date)) continue;
        const key=JSON.stringify([platform,date,zone]);
        if (!dates.has(key)) {
          // Preserve independent recap evidence when only the heatmap changes ownership.
          const previous=db.prepare("SELECT input_basis FROM daily_platform_rollup WHERE platform=? AND date=? AND time_zone=?").get(platform,date,zone);
          const keys=affected(); keys.dates.add(key);
          project(db,keys,{platform,basis:previous?.input_basis ?? "as_reported"},new Map(),{stamp,keepBuckets:true});
        }
      }
    }
    if (release.releaseNativeBuckets) {
      db.prepare("DELETE FROM ingest_recap_revisions WHERE platform=? AND zone=?").run(platform,zone);
      db.prepare("DELETE FROM ingest_public_receipts WHERE platform=?").run(platform);
    }
    if (release.releaseNativePoints || release.releaseNativeBuckets) {
      const adoptDates=new Set();
      for (const {date} of db.prepare("SELECT DISTINCT local_date AS date FROM usage_contributions WHERE platform=? AND time_zone=? AND counted_request=1").all(platform,zone))
        adoptDates.add(date);
      if (release.releaseNativePoints) {
        for (const {date} of db.prepare("SELECT DISTINCT date FROM daily_platform_rollup WHERE platform=? AND time_zone=?").all(platform,zone))
          adoptDates.add(date);
      }
      if (release.releaseNativeBuckets) {
        for (const {date} of db.prepare("SELECT DISTINCT date FROM daily_rollup_buckets WHERE platform=? AND time_zone=?").all(platform,zone))
          adoptDates.add(date);
      }
      const contribBasis=db.prepare("SELECT measure_basis FROM usage_contributions WHERE platform=? AND local_date=? AND time_zone=? AND counted_request=1 LIMIT 1");
      const prevBasis=db.prepare("SELECT input_basis FROM daily_platform_rollup WHERE platform=? AND date=? AND time_zone=?");
      for (const date of adoptDates) {
        const key=JSON.stringify([platform,date,zone]);
        if (dates.has(key)) continue;
        const basis=contribBasis.get(platform,date,zone)?.measure_basis ?? prevBasis.get(platform,date,zone)?.input_basis ?? "as_reported";
        dates.set(key,{platform,basis});
      }
    }
    for (const [date,source] of dates) {
      const keys=affected();keys.dates.add(date);
      const [,day,dateZone]=JSON.parse(date);
      db.prepare("DELETE FROM ingest_recap_days WHERE platform=? AND zone=? AND date=?").run(platform,dateZone,day);
      const covered=(from,to)=>dateZone===zone && day>=from && day<=to;
      const keepDaily=dateZone===zone && protectedDays.has(day) || !adoptsLedger && !release.releaseNativePoints && covered(saved.heatmapFrom,saved.heatmapTo) && saved.nativePoints ||
        scan.heatmapSnapshot && covered(scan.heatmapSnapshot.from,scan.heatmapSnapshot.to);
      const keepBuckets=!release.releaseNativeBuckets && covered(saved.recapFrom,saved.recapTo) && saved.nativeBuckets ||
        scan.recapSnapshot && covered(scan.recapSnapshot.from,scan.recapSnapshot.to);
      if (!keepBuckets) db.prepare("DELETE FROM ingest_recap_revisions WHERE platform=? AND zone=? AND date=?").run(platform,dateZone,day);
      project(db,keys,source,new Map(),{stamp,keepDaily,keepBuckets});
    }
    for (const day of scan.recapSnapshot ? changedRecapDays(db,platform,zone,scan.recapSnapshot) : []) {
      nativeBuckets(db,platform,zone,day);
      const {receipts,from,to}=day;
      if (!receipts) continue;
      const keys=new Set();
      for (const {key,event,capturedDigest} of receipts) {
        keys.add(key);
        putReceipt.run(platform,key,event.date ?? localDate(event.atMs,zone),JSON.stringify(event),capturedDigest ?? null);
      }
      const remove=db.prepare("DELETE FROM ingest_public_receipts WHERE platform=? AND receipt_key=?");
      const prior=db.prepare("SELECT receipt_key FROM ingest_public_receipts WHERE platform=? AND date BETWEEN ? AND ?").all(platform,from,to);
      for (const {receipt_key} of prior) if (!keys.has(receipt_key)) remove.run(platform,receipt_key);
    }
    if (scan.heatmapSnapshot) nativeDays(platform,zone,scan.heatmapSnapshot,stamp);
    db.prepare("DELETE FROM ingest_pending WHERE platform=?").run(platform);
    return dates.size;
  }
  return {
    captureRecap(platform,zone,snapshot) {
      const {from,to,events,started}=snapshot;
      const stamp=Date.now();
      const covered=state.get(platform);
      const ready=JSON.parse(covered?.ready_json ?? "{}");
      if (covered?.zone && covered.zone!==zone || !Number.isSafeInteger(started) || covered?.observed_ms>started) return;
      const days=dateRangeList(from,to).filter(day=>!ready.recap ||
        ready.recapGaps?.some(([lo,hi])=>lo<=day && day<=hi) ||
        day<(ready.recapFrom ?? ready.from ?? "") || day>(ready.recapTo ?? ready.to ?? "9999-12-31"));
      if (!days.length) return;
      const byDate=new Map(days.map(day=>[day,[]]));
      for (const event of events) byDate.get(event.date)?.push(event);
      transaction(db,()=>{
        const current=db.prepare("SELECT started_ms FROM ingest_recap_days WHERE platform=? AND zone=? AND date=?");
        const mark=db.prepare(`INSERT INTO ingest_recap_days(platform,zone,date,checked_ms,started_ms) VALUES(?,?,?,?,?)
          ON CONFLICT(platform,zone,date) DO UPDATE SET checked_ms=excluded.checked_ms,started_ms=excluded.started_ms`);
        for (const [day,rows] of byDate) {
          if (current.get(platform,zone,day)?.started_ms>started) continue;
          db.prepare("DELETE FROM ingest_recap_revisions WHERE platform=? AND zone=? AND date=?").run(platform,zone,day);
          nativeBuckets(db,platform,zone,{from:day,to:day,events:rows});
          mark.run(platform,zone,day,stamp,started);
        }
      });
    },
    captureHeatmap(platform, zone, snapshot) {
      if (snapshot.complete===false) {
        if (!snapshot.points.length) return;
        db.prepare(`INSERT INTO ingest_heatmap_progress VALUES(?,?,?,?,?,?)
          ON CONFLICT(platform,zone) DO UPDATE SET first_day=excluded.first_day,last_day=excluded.last_day,
          checked_ms=excluded.checked_ms,points=excluded.points WHERE excluded.checked_ms>=checked_ms`)
          .run(platform,zone,snapshot.from,snapshot.to,snapshot.started,JSON.stringify(snapshot.points));
        return;
      }
      transaction(db,()=>{
        const prior=state.get(platform);
        const ready=JSON.parse(prior?.ready_json ?? "{}");
        if (prior?.zone && prior.zone!==zone || ready.heatmap && !ready.legacyHeatmapAt ||
            snapshot.started && ready.legacyHeatmapStarted>snapshot.started) return;
        const stamp=Date.now();
        db.prepare("DELETE FROM ingest_heatmap_progress WHERE platform=? AND zone=?").run(platform,zone);
        nativeDays(platform,zone,snapshot,stamp);
        Object.assign(ready,{heatmap:true,nativePoints:true,legacyHeatmapAt:stamp,legacyHeatmapStarted:snapshot.started ?? stamp,heatmapFrom:snapshot.from,heatmapTo:snapshot.to});
        db.prepare(`INSERT INTO ingest_state(platform,zone,ready_json,observed_ms) VALUES(?,?,?,?)
          ON CONFLICT(platform) DO UPDATE SET ready_json=excluded.ready_json,observed_ms=excluded.observed_ms`)
          .run(platform,zone,JSON.stringify(ready),stamp);
      });
    },
    invalidateContext(id,platformWide) {
      const key=platformWide ? "platform" : "session_key";
      db.prepare(`UPDATE session_summary SET context_json=NULL,context_checked_ms=NULL WHERE ${key}=? AND context_json IS NOT NULL`).run(id);
    },
    rememberContext(wire, started) {
      if (!wire?.ok || wire.status!=="available" || wire.indexing || !Number.isSafeInteger(started)) return;
      db.prepare(`UPDATE session_summary SET context_json=?,context_checked_ms=? WHERE session_key=?
        AND freshness_at_ms<=? AND (context_checked_ms IS NULL OR context_checked_ms<=?)`)
        .run(JSON.stringify(wire),started,wire.sessionId,started,started);
    },
    cursor(platform) {return resumed.get(platform) ?? JSON.parse(readCursor.get(platform)?.cursor_json ?? "null");},
    previousPublicReceipts(platform,from,to) {
      return db.prepare("SELECT receipt_key,payload,captured_digest FROM ingest_public_receipts WHERE platform=? AND date BETWEEN ? AND ?")
        .all(platform,from,to).map(row=>({key:row.receipt_key,event:JSON.parse(row.payload),capturedDigest:row.captured_digest}));
    },
    previousKeys(key,after="",limit=256) {return lookup.all(key,after ?? "",limit).map(r=>r.contrib_key);},
    stale(platform) {db.prepare("UPDATE ingest_state SET stale=1 WHERE platform=? AND stale=0").run(platform);},
    page(platform,zone,scan) {

      const ready={...scan.ready};
      if (scan.heatmapSnapshot) {
        ready.heatmapFrom=scan.heatmapSnapshot.from;ready.heatmapTo=scan.heatmapSnapshot.to;
        ready.nativePoints=true;
      }
      const prior=state.get(platform);
      const saved=prior?.zone===zone ? JSON.parse(prior.ready_json ?? "{}") : {};
      const releaseNativePoints=Boolean(saved.nativePoints && !saved.legacyHeatmapAt && !scan.heatmapSnapshot && ready.heatmap && ready.nativePoints===false);
      const releaseNativeBuckets=Boolean(saved.nativeBuckets && !scan.recapSnapshot && ready.recap && ready.nativeBuckets===false);
      if (ready.nativePoints===false) delete ready.nativePoints;
      if (ready.nativeBuckets===false) delete ready.nativeBuckets;
      const protectedDays=new Set();
      if (!scan.heatmapSnapshot && (ready.heatmap || saved.fallbackDates?.length)) {
        const previous=saved.fallbackDates ?? (saved.legacyHeatmapAt ? dateRangeList(saved.heatmapFrom,saved.heatmapTo) : []);
        for (const day of previous) {
          if (!ready.heatmap || day<(ready.heatmapFrom ?? ready.from ?? "") || day>(ready.heatmapTo ?? ready.to ?? "9999-12-31") ||
              ready.heatmapGaps?.some(([lo,hi])=>lo<=day && day<=hi)) protectedDays.add(day);
        }
        if (protectedDays.size) {
          ready.fallbackDates=[...protectedDays];
          ready.fallbackChecked=saved.legacyHeatmapAt ?? saved.fallbackChecked;
        }
      }
      if (saved.nativePoints && !saved.legacyHeatmapAt && !scan.heatmapSnapshot && ready.heatmap && !releaseNativePoints) {
        Object.assign(ready,{nativePoints:true,heatmapFrom:saved.heatmapFrom,heatmapTo:saved.heatmapTo});
      }
      if (scan.recapSnapshot) Object.assign(ready,{nativeBuckets:true,recapFrom:scan.recapSnapshot.from,recapTo:scan.recapSnapshot.to});
      else if (saved.nativeBuckets && ready.recap && !releaseNativeBuckets) Object.assign(ready,{nativeBuckets:true,recapFrom:saved.recapFrom,recapTo:saved.recapTo});
      if (saved.legacyHeatmapAt && !ready.heatmap && !scan.heatmapSnapshot) Object.assign(ready,{heatmap:true,nativePoints:true,legacyHeatmapAt:saved.legacyHeatmapAt,legacyHeatmapStarted:saved.legacyHeatmapStarted,heatmapFrom:saved.heatmapFrom,heatmapTo:saved.heatmapTo});
      const readiness=JSON.stringify(ready);
      if (scan.done && prior && !prior.stale && Date.now()-(prior.checked_ms ?? 0)<60_000 && prior.zone===zone &&
          prior.ready_json===readiness && !scan.reset && !scan.changes?.length && !scan.heatmapSnapshot && !scan.recapSnapshot &&
          !db.prepare("SELECT 1 FROM ingest_pending WHERE platform=? LIMIT 1").get(platform)) {
        // A restart may re-audit an unchanged page. Every actual change and unfinished page is checkpointed.
        resumed.set(platform,scan.cursor);
        return;
      }
      transaction(db,()=>{
        if (scan.changes?.length || scan.reset)
          db.prepare("INSERT INTO ingest_pending(platform,payload) VALUES(?,?)").run(platform,JSON.stringify({reset:scan.reset,changes:scan.changes ?? []}));
        const stamp=Date.now();
        const changed = scan.done && (commitPages(platform,zone,scan,stamp,saved,protectedDays,{releaseNativePoints,releaseNativeBuckets}) || scan.heatmapSnapshot || scan.recapSnapshot || readiness!==prior?.ready_json || prior?.stale);
        db.prepare(`INSERT INTO ingest_state(platform,cursor_json,ready_json,zone,observed_ms,stale) VALUES(?,?,?,?,?,?)
          ON CONFLICT(platform) DO UPDATE SET cursor_json=excluded.cursor_json,ready_json=excluded.ready_json, zone=excluded.zone,
          observed_ms=excluded.observed_ms,stale=excluded.stale`).run(platform,JSON.stringify(scan.cursor ?? null),scan.done ? readiness : prior?.ready_json ?? "{}",
            scan.done ? zone : prior?.zone ?? zone,changed ? stamp : prior?.observed_ms ?? null,scan.done ? 0 : prior?.stale ?? 0);
        if (scan.done && changed) retireDuplicateProgress(platform,zone,ready);
        if (scan.done && stamp-(prior?.checked_ms ?? 0)>=60_000) db.prepare("UPDATE ingest_state SET checked_ms=? WHERE platform=?").run(stamp,platform);
      });
      resumed.set(platform,scan.cursor);
    },
  };
}
