// Keep dimensions low-cardinality. Do not retain query strings, user input,
// operation IDs or per-session resource identifiers in the metrics window.
const views = new Set(["messages","activity","tools","document","review","context",
  "session-telemetry","usage-recap","usage-heatmap","account","sessions","outline"]);
const round = n => Math.round(n * 10) / 10;

function routeFor(target) {
  const question = target.indexOf("?");
  let path = question < 0 ? target : target.slice(0,question);
  let view;
  if (question >= 0) {
    const value = new URLSearchParams(target.slice(question+1)).get("view");
    if (value) view = views.has(value) ? value : "other";
  }
  path = path.replace(/^\/api\/runtime\/v1\//,"/api/")
    .replace(/(\/sessions\/)[^/]+/,"$1:id")
    .replace(/(\/(?:operations|attachments|accounts|turns|media|documents|projects|missions|updates)\/)[^/]+/g,"$1:id")
    .replace(/\/[a-f0-9-]{12,}(?=\/|$)/ig,"/:id");
  return {path:path.slice(0,160),view};
}

function distribution(samples) {
  samples.sort((a,b)=>a-b);
  return {
    avgLatencyMs:samples.length ? Math.round(samples.reduce((sum,n)=>sum+n,0)/samples.length) : null,
    p95LatencyMs:samples.length ? Math.round(samples[Math.ceil(samples.length*.95)-1]) : null,
  };
}

export function requestStats() {
  const interactive = new Float64Array(512);
  const recent = [];
  let count=0, errors=0, measured=0, polls=0;
  function add(ms,failed,meta={}) {
    const longPoll = meta.longPoll && !failed && meta.status===200;
    const sample = {
      method:meta.method ?? "GET",...routeFor(meta.path ?? ""),
      kind:longPoll ? "long_poll" : "request", ms, failed,
      phasesMs:meta.phasesMs ?? {}, loopDelayMaxMs:meta.loopDelayMaxMs ?? 0,
    };
    recent[count++ % interactive.length]=sample;
    if (failed) errors++;
    if (longPoll) polls++;
    else interactive[measured++ % interactive.length]=ms;
    return sample;
  }
  function snapshot() {
    const byRoute=new Map();
    for (const row of recent) {
      const {method,path,view,kind}=row;
      const key=JSON.stringify([method,path,view,kind]);
      let group=byRoute.get(key);
      if (!group) {
        group={method,path,view,kind,durations:[],errorCount:0,phasesMs:{},loopDelayMaxMs:0};
        byRoute.set(key,group);
      }
      group.durations.push(row.ms);
      if (row.failed) group.errorCount++;
      group.loopDelayMaxMs=Math.max(group.loopDelayMaxMs,row.loopDelayMaxMs);
      for (const [k,v] of Object.entries(row.phasesMs)) group.phasesMs[k]=Math.max(group.phasesMs[k] ?? 0,v);
    }
    return {
      totalRequests:count,errorCount:errors,interactiveRequests:measured,
      ...distribution([...interactive.slice(0,Math.min(measured,interactive.length))]),
      longPoll:{totalRequests:polls}, routeSampleSize:recent.length,
      routes:Array.from(byRoute.values(),({durations,...group})=>({
        ...group,totalRequests:durations.length,...distribution(durations),maxLatencyMs:round(durations.at(-1)),
      })),
    };
  }
  return {add,snapshot};
}
