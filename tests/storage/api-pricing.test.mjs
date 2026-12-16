import {test} from "node:test";
import assert from "node:assert/strict";
import { DatabaseSync } from "node:sqlite";
import { estimate, prices } from "../../gateway/storage/api-pricing.mjs";
import {openaiRates, googleRates, claudeRates, euroRates} from "../../gateway/storage/price-sync.mjs";

test("publisher tables discover new models without mixing standard prices, cache writes or unrelated FX",()=>{
  const text="### Standard pricing data\n\n| Model | Short context input | Short context output | Short context cached input | Long context input | Long context output | Long context cached input |\n"+
    "|---|---|---|---|---|---|---|\n| gpt-new | $4 | $20 | $1 | $8 | $30 | $2 |\n\n### Fast\n| gpt-new | $99 | $99 | $99 | $99 | $99 | $99 |";
  const {models,longRates}=openaiRates(text);
  assert.deepEqual(models["gpt-new"],[4,1,20]);
  assert.deepEqual(longRates["gpt-new"],[8,2,30]);
  assert.throws(()=>openaiRates("Service unavailable"));
  assert.equal(googleRates('id="gemini-x" unavailable',"gemini-x"),undefined);
  assert.deepEqual(claudeRates("| Claude Opus 5.5 | $4 / MTok | $5 / MTok | $8 / MTok | $0.20 / MTok<sup>2</sup> | $20 / MTok |")["claude-opus-5-5"],[4,0.2,20]);
  assert.deepEqual(euroRates("<Cube time='2026-12-11'><Cube currency='USD' rate='1.1'/><Cube currency='CNY' rate='7.7'/></Cube>"),
    {date:"2026-12-11",usdPerEur:1.1,cnyPerEur:7.7});
  assert.equal(euroRates("<Cube time='2026-12-11'/>"),undefined);
});

test("per-request long context, exclusive cache, thinking included, missing vs zero and platform filtering",()=>{
  const db=new DatabaseSync(":memory:");
  db.exec(`CREATE TABLE usage_contributions(platform,model,measure_basis,input_tokens,cached_tokens,output_tokens,thinking_tokens,
    session_key,local_date,counted_request,measured_request,time_zone);
    INSERT INTO usage_contributions VALUES
    ('codex','gpt-6.3-astra','includes_cache_read',272000,72000,1000,999,'codex:a','2026-12-14',1,1,'UTC'),
    ('codex','gpt-6.3-astra','includes_cache_read',272001,72001,1000,999,'codex:a','2026-12-14',1,1,'UTC'),
    ('codex','unknown','includes_cache_read',900,200,1,0,'codex:a','2026-12-14',1,1,'UTC'),
    ('codex','gpt-6.2-sol','includes_cache_read',900,NULL,1,0,'codex:a','2026-12-14',1,1,'UTC'),
    ('codex','gpt-6.2-sol','includes_cache_read',900,100,1,0,'codex:a','2026-12-14',0,1,'UTC'),
    ('antigravity','gemini-4-neon','as_reported',1000,2000,250,190,'antigravity:b','2026-12-14',1,1,'UTC'),
    ('codex','gpt-6.2-sol','includes_cache_read',0,0,0,0,'codex:c','2026-12-13',1,1,'UTC');`);
  const c=estimate(db,prices,{sessionId:"codex:a"}).overall;
  assert.equal(c.usd,4.9864008);
  assert.equal(c.priced,2);
  assert.equal(c.total,4);
  assert.equal(c.fxDate,prices.fx.date);
  assert.ok(Math.abs(c.cny-c.usd*prices.fx.cnyPerEur/prices.fx.usdPerEur)<0.000001);
  const day=estimate(db,prices,{from:"2026-12-14",to:"2026-12-14",timeZone:"UTC"});
  assert.equal(day.byPlatform.antigravity.usd,0.00705);
  assert.equal(day.overall.total,5);
  assert.equal(day.overall.priced,3);
  assert.equal(estimate(db,prices,{sessionId:"codex:c"}).overall.usd,0);
  db.close();
});
