import { count, round1 } from "../../application/telemetry-metrics.mjs";

import { add, detail, groups } from "./context-sources.mjs";

// Split only the visible share. If the reference tokenizer exceeds the provider budget,
// cap it proportionally and distribute rounding units by largest fractional remainder.
function allocate(parts, weights, budget, remainder) {
  const entries = Object.entries(weights ?? {});
  const total = entries.reduce((sum, [, weight]) => sum + weight, 0);
  const visible = Math.min(total, budget);
  const shares = entries.map(([key, weight]) => {
    const exact = weight * visible / total;
    return { key, tokens: Math.floor(exact), fraction: exact % 1 };
  }).sort((a, b) => b.fraction - a.fraction);
  const extra = visible - shares.reduce((sum, share) => sum + share.tokens, 0);
  shares.forEach(({ key, tokens }, index) => add(parts, key, tokens + Number(index < extra)));
  add(parts, remainder, budget - visible);
}

export function resetContext(state) {
  delete state.postCompactOccupied;
  delete state.composition;
  delete state.inputs;
  delete state.generated;
  delete state.toolRefs;
  delete state.compactedBaseline;
  state.awaitingContext = true;
}

export function measureContext(state, step) {
  const prior = state.composition;
  if (prior?.id === step.stepId) return;
  const prompt = step.promptTokens;
  if (count(prompt) === undefined) {
    resetContext(state);
    return;
  }
  const parts = {};
  const growth = prior ? prompt - prior.prompt : 0;
  const pending = state.inputs;
  const visibleOutput = prior?.output - prior?.thinking;
  if (prior && prior.model === step.modelId && count(prior.output) !== undefined &&
      count(prior.thinking) !== undefined && visibleOutput >= 0 && growth >= visibleOutput) {
    Object.assign(parts, prior.parts);
    allocate(parts, prior.generated, visibleOutput, "assistant.other");
    // The next request can omit some reasoning. Preserve the measured prefix
    // and leave any ambiguous growth unattributed when new inputs also arrived.
    const coveredThinking = Math.min(prior.thinking, growth - visibleOutput);
    add(parts, growth < prior.output && pending ? "unknown.mixed" : "unknown.reasoning", coveredThinking);
    const budget = growth - visibleOutput - coveredThinking;
    if (pending?.kind && pending.kind !== "mixed") add(parts, pending.kind, budget);
    else allocate(parts, pending?.weights, budget, "unknown.mixed");
  } else {
    const remainder = state.compactedBaseline ? "unknown.compaction" : prior || state.awaitingContext ? "unknown.rebase" : "unknown.initial";
    allocate(parts, pending?.weights, prompt, remainder);
  }
  state.composition = { id: step.stepId, model: step.modelId, prompt, output: step.outputTokens,
    thinking: step.thinkingTokens, generated: state.generated, parts };
  delete state.generated;
  delete state.inputs;
  delete state.awaitingContext;
  delete state.compactedBaseline;
}

export function codexContextBuckets(state, latest) {
  const prompt = latest?.promptTokens;
  if (state.awaitingContext || count(prompt) === undefined) return undefined;
  const c = state.composition;
  const matches = c && c.id === latest.stepId && c.prompt === prompt && c.output === latest.outputTokens;
  const rows = new Map();
  for (const [key, n] of Object.entries(matches ? c.parts : { "unknown.initial": prompt })) {
    if (!n) continue;
    const [group] = key.split(".");
    const row = rows.get(group) ?? { key: "codex_" + group, label: groups[group] + (group === "unknown" ? "" : "（推算）"), tokens: 0, children: [] };
    row.tokens += n;
    row.children.push({ id: key, label: detail[key] ?? groups[group], tokens: n });
    rows.set(group, row);
  }
  for (const [group, row] of rows) {
    row.percent = round1(row.tokens / prompt * 100);
    if (row.children.length === 1 && row.children[0].id === group) delete row.children;
  }
  const cached = latest.cachedInputTokens;
  if (rows.size === 1 && rows.has("unknown") && count(cached) !== undefined && cached <= prompt) {
    rows.get("unknown").children = [{ id: "cached", label: "缓存命中（实测）", tokens: cached },
      { id: "fresh", label: "新输入（实测）", tokens: prompt - cached }];
  }
  return [...rows.values()].sort((a, b) => b.tokens - a.tokens);
}
