import { createHash } from "node:crypto";
import { insert, observationFields } from "./rows.mjs";

export function affected() {
  return { sessions: new Set(), dates: new Set() };
}
export function remember(keys, row) {
  if (!row) return;
  keys.sessions.add(row.session_key);
  keys.dates.add(JSON.stringify([row.platform,row.local_date,row.time_zone]));
}

function sessionProjection(db, table, filter, binds, session, source, native, stamp) {
  const where = `session_key=? ${filter}`;
  const args = [session,...binds];
  const last = db.prepare(`SELECT * FROM ${table} WHERE ${where}
    ORDER BY visible_in_branch DESC, occurred_at_ms DESC, contrib_key DESC LIMIT 1`).get(...args);
  if (!last && !native) return null;
  const summary = db.prepare(`SELECT COUNT(*) total_calls,
    SUM(input_tokens) total_prompt,SUM(cached_tokens) total_cached,SUM(output_tokens) total_output,
    SUM(thinking_tokens) total_thinking,SUM(cost_usd) cost_usd,COUNT(cost_usd) priced_calls,
    CASE WHEN COUNT(DISTINCT cost_basis)=1 THEN MIN(cost_basis) END cost_basis,
    COALESCE(SUM(ttft_ms),0) ttft_total_ms,COUNT(ttft_ms) ttft_samples,
    COALESCE(SUM(output_tokens) FILTER(WHERE duration_ms>0),0) speed_tokens,
    COALESCE(SUM(duration_ms) FILTER(WHERE duration_ms>0 AND output_tokens IS NOT NULL),0) speed_ms,
    COUNT(output_tokens) FILTER(WHERE duration_ms>0) speed_samples
    FROM ${table} WHERE ${where} AND counted_request=1`).get(...args);
  const visible = last?.visible_in_branch ? last : null;
  return { session_key:session, platform:last?.platform ?? source.platform, scope_key:source.scopeKey,
    generation:source.generation, coverage_status:source.coverage, freshness_at_ms:stamp,
    latest_input:visible?.input_tokens ?? null, latest_cached:visible?.cached_tokens ?? null,
    latest_output:visible?.output_tokens ?? null, model_id:visible?.model ?? null, ...summary, ...native };
}

function dayProjection(db, table, filter, binds, platform, date, zone) {
  const where = `platform=? AND local_date=? AND time_zone=? AND counted_request=1 ${filter}`;
  const args = [platform,date,zone,...binds];
  // Window order assigns the latest title deterministically, including when two receipts share a timestamp.
  return db.prepare(`WITH ranked AS (
    SELECT *, ROW_NUMBER() OVER (PARTITION BY local_hour,model,effort,session_key
      ORDER BY occurred_at_ms DESC,contrib_key DESC) AS latest
    FROM ${table} WHERE ${where})
    SELECT platform,local_date date,local_hour hour,model,COALESCE(effort,'') effort_key,effort,session_key,
      MAX(CASE WHEN latest=1 THEN session_title END) session_title,
      MAX(CASE WHEN latest=1 THEN project_hint END) project_hint,MAX(synthetic) synthetic,
      MIN(measure_basis) measure_basis,COUNT(*) requests,SUM(measured_request) measured_requests,
      SUM(input_tokens) input_tokens,SUM(cached_tokens) cached_tokens,SUM(output_tokens) output_tokens,
      SUM(thinking_tokens) thinking_tokens,MAX(occurred_at_ms) latest_at_ms,time_zone,MAX(rules_version) rules_version
    FROM ranked GROUP BY platform,local_date,local_hour,model,effort,session_key,time_zone
    ORDER BY MIN(occurred_at_ms),MIN(contrib_key)`).all(...args);
}

export function project(db, keys, source, nativeBySession, { job, stagingInput = false, stamp, keepBuckets = false, keepDaily = false }) {
  const table = stagingInput ? "staging_contributions" : "usage_contributions";
  const filter = stagingInput ? "AND job_id=?" : "";
  const binds = stagingInput ? [job] : [];
  for (const session of keys.sessions) {
    const native = nativeBySession.get(session);
    const row = sessionProjection(db, table, filter, binds, session, source, native, stamp);
    if (job) {
      db.prepare("DELETE FROM staging_session_summary WHERE job_id=? AND session_key=?").run(job,session);
      if (row) insert(db,"staging_session_summary",{job_id:job,session_key:session,payload_json:JSON.stringify(row)});
    } else {
      db.prepare("DELETE FROM session_summary WHERE session_key=?").run(session);
      if (row) insert(db,"session_summary",row);
    }
  }
  for (const key of keys.dates) {
    const [platform,date,zone] = JSON.parse(key);
    if (keepBuckets && keepDaily) continue;
    const buckets = keepBuckets ? [] : dayProjection(db,table,filter,binds,platform,date,zone);
    const bucketTable = job ? "staging_daily_buckets" : "daily_rollup_buckets";
    const dailyTable = job ? "staging_daily_platform" : "daily_platform_rollup";
    const prefix = job ? "job_id=? AND " : "";
    const partition = [...(job ? [job] : []),platform,date,zone];
    for (const target of [...(keepBuckets ? [] : [bucketTable]),...(keepDaily ? [] : [dailyTable])])
      db.prepare(`DELETE FROM ${target} WHERE ${prefix}platform=? AND date=? AND time_zone=?`).run(...partition);
    const tag = job ? {job_id:job} : {};
    if (!keepBuckets) for (const bucket of buckets) insert(db,bucketTable,{...tag,...bucket});
    if (!keepDaily && (buckets.length || keepBuckets)) writeDayTotal(db,source,platform,date,zone,stamp,job,keepBuckets);
  }
}

// Platform totals combine all sessions that still belong to the date after a scope switch.
export function writeDayTotal(db,source,platform,date,zone,stamp,job,fromContributions=false) {
  const bucketTable = job ? "staging_daily_buckets" : "daily_rollup_buckets";
  const dailyTable = job ? "staging_daily_platform" : "daily_platform_rollup";
  const prefix = job ? "job_id=? AND " : "";
  const tag = job ? {job_id:job} : {};
  const partition = [...(job ? [job] : []),platform,date,zone];
  const totals = fromContributions ? db.prepare(`SELECT COUNT(*) requests,SUM(measured_request) measured_requests,
    SUM(input_tokens) input_tokens,SUM(cached_tokens) cached_tokens,SUM(output_tokens) output_tokens,
    SUM(thinking_tokens) thinking_tokens,MAX(rules_version) rules_version FROM usage_contributions
    WHERE platform=? AND local_date=? AND time_zone=? AND counted_request=1 HAVING COUNT(*)>0`).get(platform,date,zone) : db.prepare(`SELECT SUM(requests) requests,SUM(measured_requests) measured_requests,
    SUM(input_tokens) input_tokens,SUM(cached_tokens) cached_tokens,SUM(output_tokens) output_tokens,
    SUM(thinking_tokens) thinking_tokens,MAX(rules_version) rules_version FROM ${bucketTable}
    WHERE ${prefix}platform=? AND date=? AND time_zone=?`).get(...partition);
  if (totals?.requests == null) return;
  // scope is always stored as a JSON string. Unary + drops the TEXT column's
  // affinity so SQLite can probe the existing json_extract expression index.
  const states = job ? [source.coverage] : db.prepare(`
    SELECT DISTINCT json_extract(w.cursor_meta_json,'$.coverage') AS coverage
    FROM daily_rollup_buckets b JOIN session_summary s ON s.session_key=b.session_key
      JOIN source_watermarks w ON json_extract(w.cursor_meta_json,'$.scope') = +s.scope_key
    WHERE b.platform=? AND b.date=? AND b.time_zone=?`).all(platform,date,zone).map(row => row.coverage);
  const coverage = states.includes("stale") ? "stale" : states.includes("partial") ? "partial" : "complete";
  const basis = source.basis;
  const revision = createHash("sha256").update(JSON.stringify([coverage,basis,totals])).digest("hex");
  insert(db,dailyTable,{...tag,platform,date,time_zone:zone,source_name:platform,input_basis:basis,
    coverage,revision,updated_at_ms:stamp,...totals});
}
export function nativeFields(summary) {
  if (!summary) return undefined;
  return Object.fromEntries(Object.entries(summary).filter(([key]) => observationFields.has(key)));
}
