import { DatabaseSync } from "node:sqlite";
import { buildDailySnapshot, buildRollupSnapshot } from "../../recap/aggregate.mjs";
import { isoWeekRange, monthRange } from "../../shared/usage-calendar.mjs";

export function indexReader(file) {
  const db = new DatabaseSync(file, { readOnly: true });
  db.exec("PRAGMA query_only=ON");
  const select = `SELECT platform agent,date,hour,model,effort,session_key sessionId,
    session_title sessionTitle,project_hint projectHint,synthetic,requests,input_tokens inputTokens,
    cached_tokens cachedInputTokens,output_tokens outputTokens,thinking_tokens thinkingTokens,latest_at_ms atMs
    FROM daily_rollup_buckets b WHERE date BETWEEN ? AND ? AND time_zone=?`;
  const buckets = db.prepare(select + " ORDER BY date,rowid");
  const hasIngestion = db.prepare("SELECT 1 FROM sqlite_schema WHERE type='table' AND name='ingest_state'");
  let ordered;
  function readBuckets(from,to,zone) {
    if (!ordered && hasIngestion.get()) {
      ordered = db.prepare(select + ` ORDER BY date, MIN(b.rowid) OVER(PARTITION BY date,platform),
        CASE WHEN EXISTS(SELECT 1 FROM ingest_state s WHERE s.platform=b.platform AND s.zone=b.time_zone
          AND json_extract(s.ready_json,'$.recapNewestFirst')) THEN -latest_at_ms ELSE b.rowid END,b.rowid`);
    }
    return (ordered ?? buckets).all(from,to,zone).map(row => ({...row,synthetic:Boolean(row.synthetic)}));
  }
  const reader = {
    summary: session => db.prepare("SELECT * FROM session_summary WHERE session_key=?").get(session),
    watermark: key => db.prepare("SELECT * FROM source_watermarks WHERE source_key=?").get(key),
    heatmap: (platform,from,to,zone) => db.prepare(`SELECT * FROM daily_platform_rollup
      WHERE platform=? AND date BETWEEN ? AND ? AND time_zone=? ORDER BY date`).all(platform,from,to,zone),
    buckets: readBuckets,
    recap({period,key,timeZone,catalog,status,generatedAt,prevSnapshot}) {
      const opts = {period,key,timeZone,catalog,status,generatedAt,prevSnapshot};
      if (period === "day") return buildDailySnapshot({...opts,dateStr:key,events:readBuckets(key,key,timeZone)});
      if (period !== "week" && period !== "month") throw new TypeError("invalid recap period");
      const {from,to} = period === "week" ? isoWeekRange(key) : monthRange(key);
      return buildRollupSnapshot({...opts,dailySnapshots:[{_rollupBuckets:readBuckets(from,to,timeZone)}]});
    },
    snapshot(read) {
      db.exec("BEGIN");
      try {
        const result = read(reader);
        if (result?.then) throw new TypeError("snapshot callback must be synchronous");
        return result;
      } finally {
        db.exec("ROLLBACK");
      }
    },
    close: () => db.close(),
  };
  return reader;
}
