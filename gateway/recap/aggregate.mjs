import { dateRangeList, dayLabel, isoWeekRange, monthRange } from "../shared/usage-calendar.mjs";

const EFFORT_ORDER = ["xhigh", "high", "medium", "low", "minimal", "none"];
const EFFORT_LABEL = {
  xhigh: "XHigh",
  high: "High",
  medium: "Medium",
  low: "Low",
  minimal: "Minimal",
  none: "Off",
};

export function canonicalModel(raw) {
  const s = String(raw ?? "").trim();
  if (!s || s === "unknown") return "unknown";
  // Strip provider prefixes before the model name
  const stripped = s.includes("/") ? s.slice(s.lastIndexOf("/") + 1) : s;
  return stripped.trim().toLowerCase().replace(/\s+/g, "-");
}

export function formatModelDisplay(modelKey) {
  if (!modelKey || modelKey === "unknown") return "未知模型";
  return modelKey
    .split("-")
    .map((part) => {
      if (part === "gpt") return "GPT";
      if (part === "claude") return "Claude";
      if (part === "gemini") return "Gemini";
      if (part === "o1" || part === "o3" || part === "o4") return part;
      if (/^\d/.test(part)) return part;
      return part.charAt(0).toUpperCase() + part.slice(1);
    })
    .join(" ");
}

export function normalizeEffort(raw) {
  if (!raw) return null;
  const s = String(raw).trim().toLowerCase();
  if (s === "extra_high" || s === "extra-high" || s === "xhigh" || s === "max") return "xhigh";
  if (s === "high") return "high";
  if (s === "medium" || s === "med" || s === "default") return "medium";
  if (s === "low") return "low";
  if (s === "minimal" || s === "min") return "minimal";
  if (s === "none" || s === "off") return "none";
  return null;
}

function round1(value) {
  return Math.round(value * 10) / 10;
}

function round3(value) {
  return Math.round(value * 1000) / 1000;
}

function computeCacheRate(inputTokens, cachedInputTokens, basis) {
  if (basis === "as_reported") {
    const denom = inputTokens + cachedInputTokens;
    return denom > 0 ? round3(Math.min(1, cachedInputTokens / denom)) : null;
  }
  return inputTokens > 0 ? round3(Math.min(1, cachedInputTokens / inputTokens)) : null;
}

function buildFunPersona({
  period,
  totalRequests,
  activeDays,
  totalDays,
  peakHour,
  topModel,
  topEffort,
  highEffortShare,
  platforms,
  cacheHitRate,
  deltaRequestsPct,
  scopeAgent,
  catalog,
}) {
  const periodWord = period === "day" ? "日" : period === "week" ? "周" : "月";
  if (totalRequests === 0) {
    return {
      title: `安静休整${periodWord}`,
      badge: "充电待机",
      oneLiner: `这一${period === "day" ? "天" : period === "week" ? "周" : "个月"}暂无已计量请求，偶尔放空也很好。`,
    };
  }

  let title = `稳步推进${periodWord}`;
  let badge = "节奏平稳";

  const activePlatformCount = platforms.filter((p) => p.requests > 0).length;
  const lateNight = peakHour !== null && (peakHour >= 22 || peakHour <= 4);
  const earlyBird = peakHour !== null && peakHour >= 5 && peakHour <= 8;

  if (period === "day") {
    if (totalRequests >= 220) title = "火力全开日";
    else if (totalRequests >= 100) title = "深度攻坚日";
    else if (totalRequests >= 35) title = "稳步推进日";
    else title = "轻盈巡航日";
  } else if (period === "week") {
    if (activeDays >= 6 && totalRequests >= 500) title = "全勤狂飙周";
    else if (totalRequests >= 300) title = "硬核产出周";
    else title = "从容迭代周";
  } else {
    if (activeDays >= 20) title = "高能马拉松月";
    else if (totalRequests >= 1000) title = "厚积薄发月";
    else title = "稳健耕耘月";
  }

  if (lateNight) badge = "夜猫子冲刺";
  else if (earlyBird) badge = "晨光早鸟";
  else if (highEffortShare !== null && highEffortShare >= 0.65) badge = "重装深思派";
  else if (cacheHitRate !== null && cacheHitRate >= 0.85) badge = "缓存省钱大师";
  else if (!scopeAgent && activePlatformCount >= 3) badge = "三端齐开";
  else if (topEffort === "low" || topEffort === "minimal") badge = "极速轻骑兵";

  const pieces = [];
  if (topModel) pieces.push(`最偏爱 ${topModel.displayName}`);
  if (peakHour !== null) pieces.push(`高峰落在 ${peakHour}:00`);
  if (!scopeAgent && platforms.length > 0) {
    const lead = platforms[0];
    pieces.push(`${catalog.get(lead.agent)?.label ?? lead.agent} 占比 ${Math.round(lead.share * 100)}%`);
  } else if (period !== "day" && totalDays > 1) {
    pieces.push(`活跃 ${activeDays}/${totalDays} 天`);
  }
  if (typeof deltaRequestsPct === "number" && Number.isFinite(deltaRequestsPct)) {
    const sign = deltaRequestsPct >= 0 ? "+" : "";
    const prevName = period === "day" ? "前一日" : period === "week" ? "上周" : "上月";
    pieces.push(`较${prevName} ${sign}${round1(deltaRequestsPct)}%`);
  }

  const oneLiner = pieces.length ? pieces.join("，") + "。" : `共完成 ${totalRequests} 次有效交互。`;
  return { title, badge, oneLiner };
}

function finalizeSlice({
  period,
  totalDays,
  dates,
  events,
  prevTotalRequests,
  scopeAgent,
  catalog,
}) {
  const hourly = new Array(24).fill(0);
  const dailyMap = new Map(dates.map((d) => [d, 0]));
  const platformMap = new Map();
  const modelMap = new Map();
  const effortMap = new Map();
  const sessionMap = new Map();

  let reportedEffortRequests = 0;

  for (const ev of events) {
    const reqCount = ev.requests ?? 1;
    if (ev.hour >= 0 && ev.hour <= 23) hourly[ev.hour] += reqCount;
    if (dailyMap.has(ev.date)) dailyMap.set(ev.date, dailyMap.get(ev.date) + reqCount);

    // Platform stats
    let p = platformMap.get(ev.agent);
    if (!p) {
      p = {
        agent: ev.agent,
        requests: 0,
        inputTokens: 0,
        cachedInputTokens: 0,
        outputTokens: 0,
        thinkingTokens: 0,
        sessionIds: new Set(),
        inputBasis: catalog.get(ev.agent)?.inputBasis ?? "unknown",
      };
      platformMap.set(ev.agent, p);
    }
    p.requests += reqCount;
    p.inputTokens += ev.inputTokens || 0;
    p.cachedInputTokens += ev.cachedInputTokens || 0;
    p.outputTokens += ev.outputTokens || 0;
    p.thinkingTokens += ev.thinkingTokens || 0;
    if (ev.sessionId) p.sessionIds.add(ev.sessionId);

    // Model stats
    const mKey = canonicalModel(ev.model);
    if (mKey !== "unknown") {
      let m = modelMap.get(mKey);
      if (!m) {
        m = { model: mKey, displayName: formatModelDisplay(mKey), requests: 0, outputTokens: 0, agents: new Set() };
        modelMap.set(mKey, m);
      }
      m.requests += reqCount;
      m.outputTokens += ev.outputTokens || 0;
      m.agents.add(ev.agent);
    }

    // Thinking effort stats
    const eff = normalizeEffort(ev.effort);
    if (eff) {
      reportedEffortRequests += reqCount;
      let ef = effortMap.get(eff);
      if (!ef) {
        ef = { effort: eff, label: EFFORT_LABEL[eff] ?? eff, requests: 0, agents: new Set() };
        effortMap.set(eff, ef);
      }
      ef.requests += reqCount;
      ef.agents.add(ev.agent);
    }

    // Session stats
    if (ev.sessionId) {
      let s = sessionMap.get(ev.sessionId);
      if (!s) {
        s = {
          sessionId: ev.sessionId,
          agent: ev.agent,
          title: ev.sessionTitle || ev.sessionId,
          requests: 0,
          outputTokens: 0,
          lastActiveMs: 0,
          projectHint: ev.projectHint || "",
          synthetic: Boolean(ev.synthetic),
          modelCounts: new Map(),
          effortCounts: new Map(),
        };
        sessionMap.set(ev.sessionId, s);
      }
      s.requests += reqCount;
      s.outputTokens += ev.outputTokens || 0;
      if ((ev.atMs || 0) > s.lastActiveMs) {
        s.lastActiveMs = ev.atMs || 0;
        if (ev.sessionTitle) s.title = ev.sessionTitle;
      }
      if (mKey !== "unknown") s.modelCounts.set(mKey, (s.modelCounts.get(mKey) ?? 0) + reqCount);
      if (eff) s.effortCounts.set(eff, (s.effortCounts.get(eff) ?? 0) + reqCount);
    }
  }

  const totalRequests = [...platformMap.values()].reduce((acc, p) => acc + p.requests, 0);
  const platforms = [...platformMap.values()]
    .sort((a, b) => b.requests - a.requests)
    .map((p) => ({
      agent: p.agent,
      requests: p.requests,
      share: totalRequests > 0 ? round3(p.requests / totalRequests) : 0,
      inputTokens: p.inputTokens,
      cachedInputTokens: p.cachedInputTokens,
      outputTokens: p.outputTokens,
      thinkingTokens: p.thinkingTokens,
      cacheHitRate: computeCacheRate(p.inputTokens, p.cachedInputTokens, p.inputBasis),
      activeSessions: p.sessionIds.size,
      inputBasis: p.inputBasis,
    }));

  const topModels = [...modelMap.values()]
    .sort((a, b) => b.requests - a.requests || b.outputTokens - a.outputTokens)
    .slice(0, 6)
    .map((m) => ({
      model: m.model,
      displayName: m.displayName,
      requests: m.requests,
      share: totalRequests > 0 ? round3(m.requests / totalRequests) : 0,
      outputTokens: m.outputTokens,
      agents: [...m.agents].sort(),
    }));

  const thinkingEfforts = [...effortMap.values()]
    .sort((a, b) => EFFORT_ORDER.indexOf(a.effort) - EFFORT_ORDER.indexOf(b.effort))
    .map((e) => ({
      effort: e.effort,
      label: e.label,
      requests: e.requests,
      share: reportedEffortRequests > 0 ? round3(e.requests / reportedEffortRequests) : 0,
      agents: [...e.agents].sort(),
    }));

  let peakHour = null;
  let peakHourRequests = 0;
  for (let h = 0; h < 24; h++) {
    if (hourly[h] > peakHourRequests) {
      peakHourRequests = hourly[h];
      peakHour = h;
    }
  }

  const dailySeries = [...dailyMap.entries()].map(([date, requests]) => ({ date, requests }));
  const activeDays = dailySeries.filter((d) => d.requests > 0).length;

  // Prefer non-synthetic sessions first; fall back to synthetic only if none exist
  const allSessions = [...sessionMap.values()];
  const realSessions = allSessions.filter((s) => !s.synthetic);
  const candidateSessions = realSessions.length > 0 ? realSessions : allSessions;
  const topSessions = candidateSessions
    .sort((a, b) => b.requests - a.requests || b.lastActiveMs - a.lastActiveMs)
    .slice(0, 6)
    .map((s) => {
      const topModelEntry = [...s.modelCounts.entries()].sort((a, b) => b[1] - a[1])[0];
      const topEffortEntry = [...s.effortCounts.entries()].sort((a, b) => b[1] - a[1])[0];
      return {
        sessionId: s.sessionId,
        agent: s.agent,
        title: s.title,
        requests: s.requests,
        outputTokens: s.outputTokens,
        lastActiveAt: s.lastActiveMs > 0 ? new Date(s.lastActiveMs).toISOString() : null,
        topModel: topModelEntry ? formatModelDisplay(topModelEntry[0]) : null,
        topEffort: topEffortEntry ? EFFORT_LABEL[topEffortEntry[0]] ?? topEffortEntry[0] : null,
        projectHint: s.projectHint,
      };
    });

  // Compute weighted cache hit rate across platforms with valid cache rates
  let cacheNum = 0;
  let cacheDen = 0;
  for (const p of platforms) {
    if (p.inputBasis === "as_reported") {
      cacheNum += p.cachedInputTokens;
      cacheDen += p.inputTokens + p.cachedInputTokens;
    } else {
      cacheNum += p.cachedInputTokens;
      cacheDen += p.inputTokens;
    }
  }
  const cacheHitRate = cacheDen > 0 ? round3(Math.min(1, cacheNum / cacheDen)) : null;

  const highEffortReqs = thinkingEfforts
    .filter((e) => e.effort === "high" || e.effort === "xhigh")
    .reduce((acc, e) => acc + e.requests, 0);
  const highEffortShare = reportedEffortRequests > 0 ? highEffortReqs / reportedEffortRequests : null;
  const topEffortObj = [...thinkingEfforts].sort((a, b) => b.requests - a.requests)[0] ?? null;

  const deltaRequestsPct =
    typeof prevTotalRequests === "number" && prevTotalRequests > 0
      ? round1(((totalRequests - prevTotalRequests) / prevTotalRequests) * 100)
      : null;

  const persona = buildFunPersona({
    period,
    totalRequests,
    activeDays,
    totalDays,
    peakHour,
    topModel: topModels[0] ?? null,
    topEffort: topEffortObj?.effort ?? null,
    highEffortShare,
    platforms,
    cacheHitRate,
    deltaRequestsPct,
    scopeAgent,
    catalog,
  });

  return {
    summary: {
      ...persona,
      totalRequests,
      activeSessions: realSessions.length > 0 ? realSessions.length : allSessions.length,
      activeDays,
      totalDays,
      peakHour,
      peakHourRequests,
      cacheHitRate,
      deltaRequestsPct,
    },
    platforms,
    topModels,
    thinkingEfforts,
    thinkingCoverage: {
      reportedRequests: reportedEffortRequests,
      totalRequests,
    },
    hourly,
    dailySeries,
    topSessions,
  };
}

/**
 * Compact raw-bucket representation attached to daily snapshots so weekly & monthly rollups
 * can aggregate accurately without reading platform sources again.
 */
export function buildRollupBuckets(events) {
  const buckets = [];
  const keyMap = new Map();
  for (const ev of events) {
    const mKey = canonicalModel(ev.model);
    const eff = normalizeEffort(ev.effort) || "";
    const k = `${ev.agent}|${ev.date}|${ev.hour}|${mKey}|${eff}|${ev.sessionId}`;
    let b = keyMap.get(k);
    if (!b) {
      b = {
        agent: ev.agent,
        date: ev.date,
        hour: ev.hour,
        model: mKey,
        effort: eff || null,
        sessionId: ev.sessionId,
        sessionTitle: ev.sessionTitle,
        projectHint: ev.projectHint || "",
        synthetic: Boolean(ev.synthetic),
        requests: 0,
        inputTokens: 0,
        cachedInputTokens: 0,
        outputTokens: 0,
        thinkingTokens: 0,
        atMs: 0,
      };
      keyMap.set(k, b);
      buckets.push(b);
    }
    b.requests += ev.requests ?? 1;
    b.inputTokens += ev.inputTokens || 0;
    b.cachedInputTokens += ev.cachedInputTokens || 0;
    b.outputTokens += ev.outputTokens || 0;
    b.thinkingTokens += ev.thinkingTokens || 0;
    if ((ev.atMs || 0) > b.atMs) {
      b.atMs = ev.atMs || 0;
      if (ev.sessionTitle) b.sessionTitle = ev.sessionTitle;
    }
  }
  return buckets;
}

export function buildDailySnapshot({
  dateStr,
  timeZone,
  status,
  events,
  prevSnapshot,
  catalog,
  generatedAt = new Date().toISOString(),
}) {
  const dates = [dateStr];
  const overall = finalizeSlice({
    period: "day",
    totalDays: 1,
    dates,
    events,
    prevTotalRequests: prevSnapshot?.summary?.totalRequests ?? null,
    scopeAgent: null,
    catalog,
  });

  const byPlatform = {};
  for (const agent of catalog.keys()) {
    const filtered = events.filter((e) => e.agent === agent);
    const prevPlatReqs = prevSnapshot?.byPlatform?.[agent]?.summary?.totalRequests ?? null;
    byPlatform[agent] = finalizeSlice({
      period: "day",
      totalDays: 1,
      dates,
      events: filtered,
      prevTotalRequests: prevPlatReqs,
      scopeAgent: agent,
      catalog,
    });
  }

  return {
    schemaVersion: 1,
    period: "day",
    key: dateStr,
    label: dayLabel(dateStr),
    from: dateStr,
    to: dateStr,
    timeZone,
    status,
    generatedAt,
    ...overall,
    byPlatform,
    _rollupBuckets: buildRollupBuckets(events),
  };
}

export function buildRollupSnapshot({
  period,
  key,
  timeZone,
  status,
  dailySnapshots,
  prevSnapshot,
  catalog,
  generatedAt = new Date().toISOString(),
}) {
  const range = period === "week" ? isoWeekRange(key) : monthRange(key);
  const dates = dateRangeList(range.from, range.to);
  const combinedEvents = [];
  for (const daySnap of dailySnapshots) {
    if (!daySnap) continue;
    if (Array.isArray(daySnap._rollupBuckets)) {
      for (const b of daySnap._rollupBuckets) combinedEvents.push(b);
    }
  }

  const overall = finalizeSlice({
    period,
    totalDays: dates.length,
    dates,
    events: combinedEvents,
    prevTotalRequests: prevSnapshot?.summary?.totalRequests ?? null,
    scopeAgent: null,
    catalog,
  });

  const byPlatform = {};
  for (const agent of catalog.keys()) {
    const filtered = combinedEvents.filter((e) => e.agent === agent);
    const prevPlatReqs = prevSnapshot?.byPlatform?.[agent]?.summary?.totalRequests ?? null;
    byPlatform[agent] = finalizeSlice({
      period,
      totalDays: dates.length,
      dates,
      events: filtered,
      prevTotalRequests: prevPlatReqs,
      scopeAgent: agent,
      catalog,
    });
  }

  return {
    schemaVersion: 1,
    period,
    key,
    label: range.label,
    from: range.from,
    to: range.to,
    timeZone,
    status,
    generatedAt,
    ...overall,
    byPlatform,
  };
}

/** Strips internal `_rollupBuckets` before sending over HTTP. */
export function publicSnapshot(snapshot, availableKeys) {
  if (!snapshot) return null;
  const { _rollupBuckets, ...pub } = snapshot;
  return {
    ...pub,
    availableKeys,
  };
}
