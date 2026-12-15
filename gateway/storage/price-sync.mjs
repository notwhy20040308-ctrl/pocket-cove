import {execFile} from "node:child_process";
import {promisify} from "node:util";
import {writeFile,rename,mkdir} from "node:fs/promises";
import {fileURLToPath} from "node:url";
import {prices,cacheFile,currentPrices} from "./api-pricing.mjs";

const run=promisify(execFile);
const day=86400000;
const asRates=values=>values.length===3 && values.every(n=>Number.isFinite(n) && n>0) ? values : undefined;

// Read vendor documents only. Never send model usage, account data or the local database.
async function markdown(url) {
  const source="import sys,urllib.request;sys.stdout.buffer.write(urllib.request.urlopen(sys.argv[1],timeout=10).read(1500000))";
  const {stdout}=await run(process.platform==="win32"?"python":"python3",["-I","-B","-c",source,url],
    {windowsHide:true,timeout:15000,maxBuffer:1600000});
  return stdout;
}
export function openaiRates(s) {
  const table=s.split("### Standard pricing data")[1]?.trim().split(/\r?\n\s*\r?\n/)[0];
  if (!table) throw Error("missing Standard rates");
  const [header,,...lines]=table.split(/\r?\n/).map(line=>line.split("|").map(x=>x.trim().toLowerCase()));
  const columns=prefix=>["input","cached input","output"].map(name=>header.indexOf(prefix+" context "+name));
  const short=columns("short"),long=columns("long");
  const models={},longRates={};
  for (const row of lines) {
    const id=row[1]?.replace(/\s+\(<272k context length\)$/,"");
    if (!/^gpt-[a-z0-9.-]+$/.test(id)) continue;
    const rates=cols=>asRates(cols.map(i=>/^\$[\d.]+$/.test(row[i])?Number(row[i].slice(1)):NaN));
    const a=rates(short),b=rates(long);
    if (a && b) { models[id]=a; longRates[id]=b; }
  }
  return {models,longRates};
}
export function googleRates(s,model) {
  const section=s.split('id="'+model+'"')[1]?.split("\n## ")[0];
  const rows=section?.split('tab title="Standard"')[1]?.split("{% /table")[0]?.split("---");
  if (!rows || !rows[0].includes("per 1M tokens in USD")) return;
  return asRates(["Input price","Context caching price","Output price"].map(label=>{
    const row=rows.find(r=>r.trim().startsWith("* "+label));
    const hits=[...(row ?? "").matchAll(/^\s*\* \$([0-9.]+)\s*$/gm)];
    return hits.length===1 ? Number(hits[0][1]) : NaN;
  }));
}
export function claudeRates(s) {
  const rows={};
  for (const line of s.split(/\r?\n/)) {
    const cells=line.replace(/<sup>.*?<\/sup>/g,"").split("|").map(x=>x.trim());
    const model=cells[1]?.match(/^Claude (Opus|Sonnet|Haiku) (\d+(?:\.\d+)?)$/);
    if (!model) continue;
    const prices=asRates([2,5,6].map(i=>Number(cells[i]?.match(/^\$([\d.]+)\s*\/\s*MTok$/)?.[1])));
    if (prices) rows[model[0].toLowerCase().replace(/[ .]/g,"-")]=prices;
  }
  return rows;
}
export function euroRates(s) {
  const date=s.match(/time=['"](\d{4}-\d\d-\d\d)['"]/)?.[1];
  const get=id=>Number(s.match(new RegExp("currency=['\"]"+id+"['\"]\\s+rate=['\"]([0-9.]+)"))?.[1]);
  const usdPerEur=get("USD"),cnyPerEur=get("CNY");
  if (date && Number.isFinite(Date.parse(date)) && usdPerEur>0 && cnyPerEur>0)
    return {date,usdPerEur,cnyPerEur};
}
async function document(url) {
  const r=await fetch(url,{signal:AbortSignal.timeout(12000)});
  if (!r.ok) throw Error("unavailable");
  return r.text();
}
export async function syncPrices(dir) {
  const old=currentPrices(dir);
  const next={...old,models:{...old.models},checked:{...old.checked},attemptedAt:Date.now()};
  const date=new Date().toISOString().slice(0,10);
  const status={};
  const read=async (key,task)=>{
    try {await task();status[key]="updated";}
    catch {status[key]="retained";}
  };
  await Promise.all([
    read("fx",async()=>{
      const fx=euroRates(await document(prices.sources.fx));
      if (!fx || fx.date<old.fx.date) throw Error();
      next.fx=fx;
    }),
    ...["openai","google","anthropic"].map(provider=>read(provider,async()=>{
      const url=prices.sources[provider];
      const page=await markdown(url);
      let rows;
      if (provider==="openai") {
        const parsed=openaiRates(page);
        if (!parsed.models["gpt-6.3-astra"]) throw Error("incomplete text prices");
        rows=parsed.models;
        next.longRates={...old.longRates,...parsed.longRates};
      } else if (provider==="google") {
        rows={};
        for (const m of page.matchAll(/^## .*?id="(gemini-[a-z0-9.-]+)"/gm)) {
          const rates=googleRates(page,m[1]);
          if (rates) rows[m[1]]=rates;
        }
        if (!rows["gemini-4-neon"]) throw Error("incomplete Gemini prices");
      } else {
        rows=claudeRates(page);
        if (!Object.keys(rows).length) throw Error("no text rates");
      }
      Object.assign(next.models,rows);
      next.checked[provider]=date;
    })),
  ]);
  next.status=status;
  await mkdir(dir,{recursive:true});
  const target=cacheFile(dir),tmp=target+"."+process.pid+".tmp";
  await writeFile(tmp,JSON.stringify(next,null,2)+"\n");
  await rename(tmp,target);
  return {status,fx:next.fx,checked:next.checked};
}

// Refresh off the HTTP path. A cold launch uses the bundled prices immediately.
export function schedulePriceSync(config) {
  if (!config.apiPriceSync || !config.configFile || !config.stateDir) return;
  let timer,stopped=false;
  const plan=ms=>{timer=setTimeout(tick,ms).unref();};
  async function tick() {
    const age=Date.now()-(currentPrices(config.stateDir).attemptedAt || 0);
    if (age>=day || age<0) {
      try {
        await run(process.execPath,[fileURLToPath(import.meta.url),config.stateDir],
          {windowsHide:true,timeout:145000});
      } catch { console.warn("API pricing refresh unavailable, keeping cached prices"); }
    }
    if (!stopped) plan(age>=0 && age<day ? day-age : day);
  }
  plan(60000);
  return ()=>{stopped=true;clearTimeout(timer);};
}
if (process.argv[1]===fileURLToPath(import.meta.url) && process.argv[2]) {
  console.log(JSON.stringify(await syncPrices(process.argv[2])));
}
