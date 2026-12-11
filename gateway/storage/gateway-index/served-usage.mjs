import { DatabaseSync } from "node:sqlite";
import { join } from "node:path";

// Open lazily: the host and recap worker can both start while the ingest worker is still creating the file.
export function indexedUsageReads(config) {
  let db;
  let retryAt=0;
  function read(fn) {
    if (config.usageIndexMode==="legacy" || config.usageIndexMode==="shadow" || Date.now()<retryAt) return;
    try {
      if (!db) {
        db=new DatabaseSync(join(config.stateDir,"gateway-index.sqlite"),{readOnly:true});
        db.exec("PRAGMA query_only=ON; PRAGMA busy_timeout=100");
      }
      db.exec("BEGIN");
      try {return fn(db);} finally {db.exec("ROLLBACK");}
    } catch (error) {
      if (error.code!=="ERR_SQLITE_ERROR" && error.code!=="ERR_SQLITE_BUSY") throw error;
      db?.close();db=undefined;retryAt=Date.now()+500;
    }
  }
  function coverage(db,platform,zone,from,to,domain) {
    const state=db.prepare("SELECT ready_json,observed_ms,checked_ms,stale FROM ingest_state WHERE platform=? AND zone=?").get(platform,zone);
    if (!state?.observed_ms) return;
    const ready=JSON.parse(state.ready_json);
    if (!ready[domain]) return;
    const lo=ready[domain+"From"] ?? ready.from, hi=ready[domain+"To"] ?? ready.to;
    if (lo && from<lo || hi && to>hi) return;
    const checked=Math.max(state.checked_ms ?? 0,ready.legacyHeatmapAt ?? 0);
    if (Date.now()-checked>120_000) state.stale=1;
    return {ready,state};
  }
  function gapsFor(ready,platform,from,to,domain) {
    return (ready[domain+"Gaps"] ?? []).filter(([lo,hi])=>from<=hi && lo<=to)
      .map(([lo,hi])=>({agent:platform,from:lo<from ? from : lo,to:hi>to ? to : hi}));
  }
  function partialFields(ready,platform,from,to,domain) {
    const coverageGaps=gapsFor(ready,platform,from,to,domain);
    if (!coverageGaps.length) return {};
    const indexing=(ready[domain+"Pending"] ?? []).some(([lo,hi])=>from<=hi && lo<=to);
    return {complete:false,coverageGaps,...(indexing ? {indexing:true} : {})};
  }
  function heatmap(platform,from,to,zone,meta) {
    return read(db=>{
      const covered=coverage(db,platform,zone,from,to,"heatmap");
      if (!covered) {
        const prior=db.prepare(`SELECT checked_ms,points FROM ingest_heatmap_progress
          WHERE platform=? AND zone=? AND first_day<=? AND last_day>=?`).get(platform,zone,from,to);
        if (!prior) return;
        return {agent:platform,...meta,status:"stale",indexing:true,observedAt:new Date(prior.checked_ms).toISOString(),
          points:JSON.parse(prior.points).filter(p=>p.date>=from && p.date<=to).sort((a,b)=>a.date.localeCompare(b.date))};
      }
      const rows=db.prepare(`SELECT * FROM daily_platform_rollup WHERE platform=? AND date BETWEEN ? AND ? AND time_zone=?
        ORDER BY date`).all(platform,from,to,zone);
      const points=rows.map(row=>{
        const p={date:row.date};
        if (meta.coverage==="source_days" && row.requests!=null) p.requests=row.requests;
        for (const [wire,column] of [["measuredRequests","measured_requests"],["inputTokens","input_tokens"],
          ["cachedInputTokens","cached_tokens"],["outputTokens","output_tokens"]]) if (row[column]!=null) p[wire]=row[column];
        return p;
      });
      const preserved=covered.ready.fallbackDates?.some(day=>from<=day && day<=to);
      return {agent:platform,...meta,...(preserved ? {fallbackObservedAt:new Date(covered.ready.fallbackChecked).toISOString()} : {}),
        status:preserved || covered.state.stale || (covered.ready.legacyHeatmapAt && Date.now()-covered.ready.legacyHeatmapAt>=120_000) ? "stale" : "available",
        ...partialFields(covered.ready,platform,from,to,"heatmap"),observedAt:new Date(covered.state.observed_ms).toISOString(),points};
    });
  }
  function recapRows(db,platform,from,to,zone) {
      let covered=coverage(db,platform,zone,from,to,"recap");
      if (!covered || covered.state.stale || gapsFor(covered.ready,platform,from,to,"recap").length) {
        // A complete result from the original range collector also proves empty days.
        const dates=db.prepare(`SELECT COUNT(*) n,MIN(checked_ms) oldest,MAX(checked_ms) newest
          FROM ingest_recap_days WHERE platform=? AND zone=? AND date BETWEEN ? AND ?`).get(platform,zone,from,to);
        const length=(Date.parse(to)-Date.parse(from))/86_400_000+1;
        if (dates?.oldest && dates.n===length && Date.now()-dates.oldest<90_000) {
          covered={ready:{},state:{observed_ms:dates.newest}};
        } else if (!covered || covered.state.stale) return;
      }
      const excludedPrefix=covered.ready.recapExcludeSessionPrefix;
      const events=db.prepare(`SELECT platform agent,date,hour,model,effort,session_key sessionId,session_title sessionTitle,
        project_hint projectHint,synthetic,requests,input_tokens inputTokens,cached_tokens cachedInputTokens,
        output_tokens outputTokens,thinking_tokens thinkingTokens,latest_at_ms atMs FROM daily_rollup_buckets
        WHERE platform=? AND date BETWEEN ? AND ? AND time_zone=?
        ${excludedPrefix ? "AND instr(session_key,?)<>1" : ""}
        ORDER BY date,${covered.ready.recapNewestFirst ? "latest_at_ms DESC," : ""}rowid`).all(platform,from,to,zone,...(excludedPrefix ? [excludedPrefix] : []))
        .map(row=>({...row,synthetic:Boolean(row.synthetic)}));
      return {events,complete:true,...partialFields(covered.ready,platform,from,to,"recap"),observedAt:covered.state.observed_ms};
  }
  function recapRange(platform,from,to,zone) {
    return read(db=>recapRows(db,platform,from,to,zone));
  }
  function recapPlatforms(platforms,from,to,zone) {
    return read(db=>{
      if (!platforms.length) return;
      const batches=platforms.map(id=>recapRows(db,id,from,to,zone));
      if (batches.some(b=>!b)) return;
      const coverageGaps=batches.flatMap(b=>b.coverageGaps ?? []);
      return {events:batches.flatMap(b=>b.events),...(coverageGaps.length ? {coverageGaps,complete:false} : {}),
        ...(batches.some(b=>b.indexing) ? {indexing:true} : {}),observedAt:Math.max(...batches.map(b=>b.observedAt))};
    });
  }
  function context(sessionId) {
    return read(db=>{
      const row=db.prepare(`SELECT s.context_json,s.context_checked_ms,i.observed_ms,i.stale
        FROM session_summary s LEFT JOIN ingest_state i ON i.platform=s.platform WHERE s.session_key=?`).get(sessionId);
      return row?.context_json ? {wire:JSON.parse(row.context_json),checked:row.context_checked_ms,generation:row.observed_ms,stale:Boolean(row.stale)} : undefined;
    });
  }
  return {heatmap,recapRange,recapPlatforms,context,close(){db?.close();db=undefined;}};
}
