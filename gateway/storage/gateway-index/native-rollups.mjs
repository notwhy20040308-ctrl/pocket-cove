import { createHash } from "node:crypto";
import { dateRangeList, localDate } from "../../shared/usage-calendar.mjs";
import { canonicalModel, normalizeEffort } from "../../recap/aggregate.mjs";
import { insert } from "./rows.mjs";

// Only changed public days need SQLite writes when the native API supplies a full range.
export function changedRecapDays(db,platform,zone,snapshot) {
  const days=new Map(dateRangeList(snapshot.from,snapshot.to).map(date=>[date,
    {from:date,to:date,events:[],receipts:snapshot.receipts ? [] : undefined,inputBasis:snapshot.inputBasis}]));
  for (const event of snapshot.events) days.get(event.date)?.events.push(event);
  for (const receipt of snapshot.receipts ?? []) {
    const date=receipt.event.date ?? localDate(receipt.event.atMs,zone);
    days.get(date)?.receipts.push(receipt);
  }
  const get=db.prepare("SELECT revision FROM ingest_recap_revisions WHERE platform=? AND zone=? AND date=?");
  const put=db.prepare("INSERT OR REPLACE INTO ingest_recap_revisions VALUES(?,?,?,?)");
  const changed=[];
  for (const [date,day] of days) {
    const revision=createHash("sha256").update(JSON.stringify(day)).digest("base64");
    if (get.get(platform,zone,date)?.revision===revision) continue;
    put.run(platform,zone,date,revision);
    changed.push(day);
  }
  return changed;
}

// The public recap counts delivered monitor receipts; native-only telemetry calls can
// legitimately enlarge session totals without enlarging this projection.
export function nativeBuckets(db,platform,zone,snapshot) {
  db.prepare("DELETE FROM daily_rollup_buckets WHERE platform=? AND time_zone=? AND date BETWEEN ? AND ?")
    .run(platform,zone,snapshot.from,snapshot.to);
  const buckets=new Map();
  for (const ev of snapshot.events) {
    if (ev.agent!==platform || ev.date<snapshot.from || ev.date>snapshot.to) throw new Error("recap snapshot outside source range");
    const model=canonicalModel(ev.model),effort=normalizeEffort(ev.effort);
    const key=JSON.stringify([ev.date,ev.hour,model,effort,ev.sessionId]);
    let row=buckets.get(key);
    if (!row) {
      row={platform,date:ev.date,hour:ev.hour,model,effort_key:effort ?? "",effort,session_key:ev.sessionId,
        session_title:ev.sessionTitle ?? null,project_hint:ev.projectHint ?? "",synthetic:Number(!!ev.synthetic),
        measure_basis:snapshot.inputBasis ?? "as_reported",requests:0,measured_requests:0,input_tokens:null,
        cached_tokens:null,output_tokens:null,thinking_tokens:null,latest_at_ms:0,time_zone:zone};
      buckets.set(key,row);
    }
    row.requests+=ev.requests ?? 1;
    row.measured_requests+=ev.measuredRequests ?? 1;
    for (const [col,field] of [["input_tokens","inputTokens"],["cached_tokens","cachedInputTokens"],
      ["output_tokens","outputTokens"],["thinking_tokens","thinkingTokens"]])
      if (ev[field]!=null) row[col]=(row[col] ?? 0)+ev[field];
    if (ev.atMs>row.latest_at_ms) {row.latest_at_ms=ev.atMs;row.session_title=ev.sessionTitle || row.session_title;}
  }
  for (const row of buckets.values()) insert(db,"daily_rollup_buckets",row);
}
