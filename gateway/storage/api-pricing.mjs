import {readFileSync} from "node:fs";
import {join} from "node:path";
import {DatabaseSync} from "node:sqlite";

export const prices=JSON.parse(readFileSync(new URL("./api-prices.json",import.meta.url),"utf8"));
export const cacheFile=stateDir=>join(stateDir,"api-prices.json");
export function currentPrices(stateDir) {
  try {
    const data=JSON.parse(readFileSync(cacheFile(stateDir),"utf8"));
    if (data.schema===prices.schema && data.models && data.fx && data.checked)
      return {...prices,attemptedAt:data.attemptedAt,checked:{...prices.checked,...data.checked},
        longRates:data.longRates,models:{...prices.models,...data.models},fx:data.fx};
  } catch { /* The packaged rate card works offline on first use. */ }
  return prices;
}

function summarize(totals,card) {
  const {usd,priced,total}=totals;
  if (!total) return;
  const out={priced,total};
  if (priced) {
    out.usd=Number(usd.toFixed(9));
    const fx=card.fx;
    if (fx?.date && fx.usdPerEur>0 && fx.cnyPerEur>0) {
      out.cny=Number((usd*fx.cnyPerEur/fx.usdPerEur).toFixed(9));
      out.fxDate=fx.date;
    }
  }
  return out;
}

// Split before aggregation. A large request changes the price of ALL of its
// tokens. Thinking is already included in output, including on cached calls.
export function estimate(db,card,{sessionId,from,to,timeZone}) {
  const where=sessionId?"session_key=?":"local_date BETWEEN ? AND ? AND time_zone=?";
  const args=sessionId?[sessionId]:[from,to,timeZone];
  const rows=db.prepare(`WITH calls AS (
    SELECT platform,model,cached_tokens AS cached,output_tokens AS output,
    CASE WHEN measure_basis='includes_cache_read' THEN input_tokens-cached_tokens
         WHEN measure_basis='as_reported' THEN input_tokens END AS fresh,
    measured_request AS measured FROM usage_contributions WHERE counted_request=1 AND ${where})
    SELECT platform,model,(fresh+cached>?) AS large,
      (measured=1 AND fresh>=0 AND cached>=0 AND output>=0) AS valid,
      count(*) AS n,sum(fresh) AS fresh,sum(cached) AS cached,sum(output) AS output
    FROM calls GROUP BY platform,model,large,valid`).all(...args,card.longContext.above);
  const empty=()=>({usd:0,priced:0,total:0});
  const overall=empty(), platforms=new Map();
  for (const row of rows) {
    if (!platforms.has(row.platform)) platforms.set(row.platform,empty());
    const model=card.aliases[row.model] ?? row.model;
    const long=row.large && card.longRates?.[model];
    const rates=long || card.models[model];
    const ok=row.valid && Array.isArray(rates) && rates.length===3 && rates.every(n=>Number.isFinite(n)&&n>=0);
    const units=[row.fresh,row.cached,row.output];
    const factors=!long && row.large && typeof model==="string" && model.startsWith(card.longContext.prefix)
      ? card.longContext.multipliers : [1,1,1];
    const usd=ok ? units.reduce((sum,n,i)=>sum+n*rates[i]*factors[i],0)/1e6 : 0;
    for (const out of [overall,platforms.get(row.platform)]) {
      out.total+=row.n;
      if (ok) {out.priced+=row.n;out.usd+=usd;}
    }
  }
  return {overall:summarize(overall,card),
    byPlatform:Object.fromEntries([...platforms].map(([k,v])=>[k,summarize(v,card)]))};
}

// Only called in a worker. Never query turn history on the HTTP thread.
export function estimateReader(stateDir) {
  const cache=new Map();
  return query=>{
    if (!stateDir) return;
    const k=JSON.stringify(query),now=Date.now(),hit=cache.get(k);
    if (hit && now<hit.until) return hit.value;
    let db;
    try {
      db=new DatabaseSync(join(stateDir,"gateway-index.sqlite"),{readOnly:true});
      db.exec("PRAGMA busy_timeout=100; PRAGMA temp_store=MEMORY");
      const card=currentPrices(stateDir);
      const value=estimate(db,card,query);
      if (cache.size>=32) cache.delete(cache.keys().next().value);
      cache.set(k,{value,until:now+(query.sessionId?15000:60000)});
      return value;
    } catch { return; }
    finally {db?.close();}
  };
}
