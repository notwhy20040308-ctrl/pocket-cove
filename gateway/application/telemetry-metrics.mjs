import { createHash } from "node:crypto";

export const count = (x) => Number.isSafeInteger(x) && x >= 0 ? x : undefined;
export const finite = (x) => Number.isFinite(x) && x >= 0 ? x : undefined;
export const round1 = (x) => Math.round(x * 10) / 10;
export const label = (x, max = 96) => typeof x === "string" && x.trim()
  ? Array.from(x.trim()).slice(0, max).join("") : undefined;
export function time(x) {
  const ms = typeof x === "number" ? x : typeof x === "string" ? Date.parse(x) : NaN;
  return Number.isFinite(ms) && Math.abs(ms) <= 8.64e15 ? new Date(ms).toISOString() : undefined;
}

export function revision(value) {
  return createHash("sha256").update(JSON.stringify(value)).digest("hex").slice(0, 16);
}

export function tokens(inputValue, cacheValue, basis) {
  const input = count(inputValue);
  const cached = count(cacheValue);
  const prompt = basis === "excludes_cache_read"
    ? input === undefined || cached === undefined ? undefined : count(input + cached)
    : input;
  return {
    promptTokens: prompt,
    freshInputTokens: basis === "excludes_cache_read" ? input
      : cached !== undefined && prompt !== undefined ? Math.max(0, prompt - cached) : undefined,
    cachedInputTokens: cached,
    cacheHitPct: hitPercent(cached, prompt),
  };
}

export function hitPercent(cached, prompt) {
  if (cached === undefined || prompt === undefined) return undefined;
  return prompt ? round1(Math.min(100, cached / prompt * 100)) : 0;
}

export function measurement({ outputTokens, durationMs, ttftMs, status, purpose, durationNs }) {
  const duration = finite(durationMs);
  const first = finite(ttftMs);
  const terminal = ["canceled", "error", "interrupted"].includes(status);
  const invalidFirst = ttftMs != null && (first === undefined || first > duration);
  const completed = !terminal && status !== "running" && duration !== undefined;
  const ttft = completed && !invalidFirst ? first : undefined;
  const generationMs = ttft === undefined ? undefined : duration - ttft;
  const invalid = terminal ? status
    : !completed || !duration ? "incomplete_or_invalid_timing"
    : count(outputTokens) === undefined ? "invalid_output_tokens"
    : invalidFirst ? "inconsistent_timing"
    : (typeof durationNs === "bigint" ? durationNs < 500_000_000n : duration < 500) ? "short_timing" : undefined;
  const excluded = invalid ?? (ttft === undefined ? "missing_ttft" : generationMs < 1 ? "short_timing" : undefined);
  const tokPerSec = excluded ? undefined : round1(outputTokens * 1000 / generationMs);
  const totalTokPerSec = excluded === "missing_ttft" ? round1(outputTokens * 1000 / duration) : undefined;
  const speedReason = excluded ?? (purpose === "compaction" ? "compaction" : outputTokens < 50 ? "short_sample" : undefined);
  return { tokPerSec, totalTokPerSec, ttftMs: ttft, generationMs,
    speedBasis: tokPerSec !== undefined ? "generation" : totalTokPerSec !== undefined ? "request_total" : undefined,
    speedEligible: speedReason === undefined, speedReason };
}

export function scaleBucketsExact(values, target) {
  if (count(target) === undefined || values.some(x => count(x) === undefined)) return undefined;
  const weights = values.map(BigInt);
  const total = weights.reduce((a, b) => a + b, 0n);
  if (total === 0n) return target === 0 ? values.map(() => 0) : undefined;
  const scaled = weights.map((weight, index) => {
    const product = BigInt(target) * weight;
    return { index, floor: Number(product / total), remainder: product % total };
  });
  const result = scaled.map(x => x.floor);
  const remaining = target - result.reduce((a, b) => a + b, 0);
  scaled.sort((a, b) => a.remainder === b.remainder ? a.index - b.index : a.remainder > b.remainder ? -1 : 1);
  for (const { index } of scaled.slice(0, remaining)) result[index]++;
  return result;
}

const titles = {
  system_prompt: "系统提示词", rules: "运行规则", skills: "技能", tools_schema: "工具定义",
  user_messages: "用户消息", assistant_messages: "模型回复", tool_results: "工具调用与结果",
  subagent: "子代理", memory_summary: "记忆与压缩摘要", shared_overhead: "共享开销",
};
export function alignedBuckets(groups, target) {
  const rows = Object.entries(groups).filter(([key, value]) => titles[key] && count(value.tokens) !== undefined);
  const aligned = scaleBucketsExact(rows.map(([, value]) => value.tokens), target);
  if (!rows.length || !aligned) return undefined;
  return rows.map(([key, value], i) => {
    const size = aligned[i];
    const children = value.children;
    const split = children?.length ? scaleBucketsExact(children.map(row => row.tokens), size) : undefined;
    return { key, label: titles[key], tokens: size, percent: target ? round1(size / target * 100) : 0,
      children: split?.length ? children.map((row, j) => ({ ...row, tokens: split[j] })) : undefined };
  });
}

export function accumulator() {
  return { calls: 0, main: 0, compressionCalls: 0, compactionCount: 0, prompt: 0, cached: 0, output: 0, thinking: 0,
    known: {}, speedTokens: 0, speedMs: 0, speedSamples: 0, ttftTotal: 0, ttftSamples: 0, costUsd: 0, priced: 0 };
}

export function addSample(acc, step, timing = true) {
  acc.calls++;
  if (step.purpose === "compaction") acc.compressionCalls++;
  else acc.main++;
  for (const [key, field] of [["prompt", "promptTokens"], ["cached", "cachedInputTokens"],
    ["output", "outputTokens"], ["thinking", "thinkingTokens"]]) {
    if (count(step[field]) !== undefined) { acc[key] += step[field]; acc.known[key] = (acc.known[key] ?? 0) + 1; }
  }
  if (finite(step.costUsd) !== undefined && step.costBasis) {
    acc.priced++;
    acc.costUsd += step.costUsd;
    if (!acc.costBasis) acc.costBasis = step.costBasis;
    else if (step.costBasis !== acc.costBasis) acc.costBasis = "mixed";
  }
  if (timing) addTiming(acc, step);
}

export function addTiming(acc, step) {
  if (step.speedEligible && step.generationMs > 0) {
    acc.speedTokens += step.outputTokens;
    acc.speedMs += step.generationMs;
    acc.speedSamples++;
  }
  if (finite(step.ttftMs) !== undefined) {
    acc.ttftTotal += step.ttftMs;
    acc.ttftSamples++;
    acc.latestTtft = step.ttftMs;
  }
}

export function aggregate(acc, basis, options = {}) {
  const { partial, subagent, main = acc.main, compactionCount = acc.compactionCount } = options;
  const measured = (key) => acc.known[key] ? acc[key] : undefined;
  const latest = options.latest;
  const prompt = measured("prompt"), output = measured("output"), cached = measured("cached");
  return {
    calls: partial ? undefined : { total: acc.calls, main, subagent, compaction: acc.compressionCalls },
    compactionCount: partial ? undefined : compactionCount,
    lastCompactedAt: acc.lastCompactedAt,
    performance: {
      tokPerSec: latest?.tokPerSec, avgTokPerSec: acc.speedSamples ? round1(acc.speedTokens * 1000 / acc.speedMs) : undefined,
      totalTokPerSec: latest?.totalTokPerSec,
      speedBasis: latest?.tokPerSec !== undefined || acc.speedSamples ? basis : latest?.speedBasis,
      speedSamples: acc.speedSamples || (partial ? undefined : 0),
      ttfbMs: latest?.ttftMs ?? acc.latestTtft,
      avgTtftMs: acc.ttftSamples ? Math.round(acc.ttftTotal / acc.ttftSamples) : undefined,
      ttftBasis: latest?.ttftMs !== undefined || acc.ttftSamples ? options.ttftBasis : undefined,
      acceptLatencyMs: latest?.acceptLatencyMs,
    },
    cache: { latestPct: latest?.cacheHitPct, sessionPct: acc.known.cached === acc.calls && acc.known.prompt === acc.calls ? hitPercent(cached, prompt) : undefined },
    totals: prompt === undefined || output === undefined ? undefined : { prompt, cached, output, thinking: measured("thinking") },
    cost: acc.costBasis && acc.costBasis !== "mixed" ? {
      sessionUsd: Math.round(acc.costUsd * 1e6) / 1e6, latestStepUsd: latest?.costUsd, basis: acc.costBasis,
      unpricedCalls: acc.calls - acc.priced,
    } : latest?.costBasis ? { latestStepUsd: latest.costUsd, basis: latest.costBasis } : undefined,
  };
}

export function addModelSample(models, step) {
  if (!step.modelId) return;
  const key = JSON.stringify([step.modelId, step.responseModel]);
  const current = models.get(key) ?? { modelId: step.modelId, modelLabel: step.modelLabel,
    responseModel: step.responseModel, callCount: 0, speedTokens: 0, speedMs: 0 };
  current.callCount++;
  for (const name of ["promptTokens", "cachedInputTokens", "outputTokens"]) {
    if (count(step[name]) !== undefined) current[name] = (current[name] ?? 0) + step[name];
  }
  if (step.speedEligible && step.generationMs > 0) {
    current.speedTokens += step.outputTokens;
    current.speedMs += step.generationMs;
  }
  models.set(key, current);
}

export function summarizeModels(models) {
  return [...models.values()].sort((a, b) => b.callCount - a.callCount).map(({ speedMs, speedTokens, ...row }) =>
    ({ ...row, avgTokPerSec: speedMs ? round1(speedTokens * 1000 / speedMs) : undefined }));
}

export function normalizeTzOffsetMinutes(value, nowMs = Date.now()) {
  if (typeof value === "number" && Number.isSafeInteger(value) && value >= -840 && value <= 840) return value;
  return -new Date(nowMs).getTimezoneOffset();
}

export function callRangeBounds(nowMs = Date.now(), tzOffsetMinutes) {
  const offset = normalizeTzOffsetMinutes(tzOffsetMinutes, nowMs);
  const offsetMs = offset * 60_000;
  const shifted = new Date(nowMs + offsetMs);
  const todayShifted = Date.UTC(shifted.getUTCFullYear(), shifted.getUTCMonth(), shifted.getUTCDate());
  const daysSinceMonday = (shifted.getUTCDay() + 6) % 7;
  const weekShifted = todayShifted - daysSinceMonday * 86_400_000;
  const year = shifted.getUTCFullYear();
  const month = String(shifted.getUTCMonth() + 1).padStart(2, "0");
  const day = String(shifted.getUTCDate()).padStart(2, "0");
  return {
    tzOffsetMinutes: offset,
    dayKey: `${year}-${month}-${day}`,
    todayStartMs: todayShifted - offsetMs,
    weekStartMs: weekShifted - offsetMs,
    tomorrowStartMs: todayShifted + 86_400_000 - offsetMs,
  };
}

export function rangeBucketAccumulator() {
  return {
    callCount: 0,
    hitSum: 0,
    hitSamples: 0,
    totalDurationMs: 0,
    durationSamples: 0,
    totalCachedInputTokens: 0,
    totalUncachedInputTokens: 0,
    cacheSplitSamples: 0,
    totalInputTokens: 0,
    inputSamples: 0,
    totalOutputTokens: 0,
    outputSamples: 0,
  };
}

export function addRangeSample(bucket, sample) {
  bucket.callCount++;
  const hit = finite(sample.cacheHitPct);
  if (hit !== undefined && hit <= 100) {
    bucket.hitSum += hit;
    bucket.hitSamples++;
  }
  const duration = finite(sample.durationMs);
  if (duration !== undefined) {
    bucket.totalDurationMs += Math.round(duration);
    bucket.durationSamples++;
  }
  const prompt = count(sample.promptTokens ?? sample.inputTokens);
  const cached = count(sample.cachedInputTokens);
  const fresh = count(sample.freshInputTokens ?? sample.uncachedInputTokens);
  const totalInput = prompt ?? (cached !== undefined && fresh !== undefined ? count(cached + fresh) : undefined);
  if (totalInput !== undefined) {
    bucket.totalInputTokens += totalInput;
    bucket.inputSamples++;
    if (cached !== undefined) {
      const effectiveCached = Math.min(cached, totalInput);
      bucket.totalCachedInputTokens += effectiveCached;
      bucket.totalUncachedInputTokens += totalInput - effectiveCached;
      bucket.cacheSplitSamples++;
    } else if (fresh !== undefined) {
      const effectiveUncached = Math.min(fresh, totalInput);
      bucket.totalCachedInputTokens += totalInput - effectiveUncached;
      bucket.totalUncachedInputTokens += effectiveUncached;
      bucket.cacheSplitSamples++;
    }
  }
  const output = count(sample.outputTokens);
  if (output !== undefined) {
    bucket.totalOutputTokens += output;
    bucket.outputSamples++;
  }
}

export function finishRangeBucket(bucket) {
  const result = { callCount: bucket.callCount };
  if (bucket.hitSamples > 0) result.avgCacheHitPct = round1(bucket.hitSum / bucket.hitSamples);
  if (bucket.durationSamples > 0) result.totalDurationMs = bucket.totalDurationMs;
  if (bucket.inputSamples > 0 && bucket.cacheSplitSamples === bucket.inputSamples) {
    result.totalCachedInputTokens = bucket.totalCachedInputTokens;
    result.totalUncachedInputTokens = bucket.totalUncachedInputTokens;
  }
  if (bucket.inputSamples > 0) result.totalInputTokens = bucket.totalInputTokens;
  if (bucket.outputSamples > 0) result.totalOutputTokens = bucket.totalOutputTokens;
  return result;
}

export function summarizeCallRanges(samples, nowMs = Date.now(), tzOffsetMinutes) {
  const bounds = callRangeBounds(nowMs, tzOffsetMinutes);
  const today = rangeBucketAccumulator();
  const week = rangeBucketAccumulator();
  const all = rangeBucketAccumulator();
  for (const sample of samples) {
    addRangeSample(all, sample);
    const ms = typeof sample.createdAtMs === "number" ? sample.createdAtMs : Date.parse(sample.createdAt);
    if (Number.isFinite(ms) && ms < bounds.tomorrowStartMs) {
      if (ms >= bounds.weekStartMs) addRangeSample(week, sample);
      if (ms >= bounds.todayStartMs) addRangeSample(today, sample);
    }
  }
  return {
    today: finishRangeBucket(today),
    week: finishRangeBucket(week),
    all: finishRangeBucket(all),
  };
}
