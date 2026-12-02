import { localDate, localHour } from "../../shared/usage-calendar.mjs";
import { antigravityTrajectorySource } from "./trajectory-source.mjs";

const count = (value) => Number.isSafeInteger(value) && value >= 0;
const nonNegInt = (value) => count(value) ? value : 0;

function cleanSessionTitle(raw, fallback) {
  const text = String(raw ?? "")
    .replace(/^【AgentPocket(?: 协作)?[^】]*】\s*/i, "")
    .replace(/\r?\n+/g, " ")
    .trim();
  if (!text) return fallback;
  return text.length > 72 ? text.slice(0, 71) + "…" : text;
}

function parseAgyEffortFromDisplay(displayName) {
  const m = /\((xhigh|high|medium|low|minimal|none|off)\)\s*$/i.exec(String(displayName ?? "").trim());
  return m ? m[1].toLowerCase() : null;
}

function parseAgyModelName(step) {
  if (typeof step.responseModel === "string" && step.responseModel.trim() && !/^model_placeholder_/i.test(step.responseModel.trim())) {
    return step.responseModel.trim();
  }
  if (typeof step.modelDisplayName === "string" && step.modelDisplayName.trim()) {
    const cleaned = step.modelDisplayName.replace(/\s*\([^)]+\)\s*$/, "").trim();
    if (cleaned && !/^model_placeholder_/i.test(cleaned)) return cleaned;
  }
  if (typeof step.modelKey === "string" && step.modelKey.trim() && !/^model_placeholder_/i.test(step.modelKey.trim())) {
    return step.modelKey.trim();
  }
  return "unknown";
}

async function heatmapPoints(source, from, to, localDate) {
  const cached = await source.read(source.defaultFile, 32 * 1024 * 1024);
  if (!cached) throw Error("Usage monitor cache unavailable");
  const value = cached.entries;
  const days = new Map();
  for (const trajectory of Object.values(value)) {
    if (!Array.isArray(trajectory?.steps)) continue;
    const seen = new Set();
    for (const step of trajectory.steps) {
      if (step?.isComplete !== true || !count(step.stepIndex) || seen.has(step.stepIndex)) continue;
      const at = typeof step.createdAtMs === "number" ? step.createdAtMs : Date.parse(step.createdAt);
      if (!Number.isFinite(at) || at <= 0 || at > 8.64e15) continue;
      const date = localDate(at);
      if (date < from || date > to) continue;
      const fields = [["inputTokens", step.inputTokens], ["cachedInputTokens", step.cacheReadTokens], ["outputTokens", step.outputTokens]];
      if (!fields.some(([,value]) => count(value) && value > 0)) continue;
      seen.add(step.stepIndex);
      const point = days.get(date) ?? { date, measuredRequests: 0 };
      point.measuredRequests++;
      for (const [name, value] of fields) if (count(value)) point[name] = (point[name] ?? 0) + value;
      days.set(date, point);
    }
  }
  return { points: [...days.values()] };
}

async function recapEvents(source, from, to, timeZone) {
  try {
    const cached = await source.read(source.defaultFile, 64 * 1024 * 1024);
    if (!cached) return [];
    const parsed = cached.entries;
    const events = [];
    for (const [trajId, traj] of Object.entries(parsed)) {
      if (!traj || !Array.isArray(traj.steps)) continue;
      const sessionTitle = cleanSessionTitle(traj.title, "Antigravity " + trajId.slice(0, 8));
      const seenSteps = new Set();
      for (const step of traj.steps) {
        if (step?.isComplete !== true || !Number.isSafeInteger(step.stepIndex) || seenSteps.has(step.stepIndex)) continue;
        const atMs = typeof step.createdAtMs === "number" ? step.createdAtMs : Date.parse(step.createdAt);
        if (!Number.isFinite(atMs) || atMs <= 0 || atMs > 8.64e15) continue;
        const date = localDate(atMs, timeZone);
        if (date < from || date > to) continue;
        const inputTokens = nonNegInt(step.inputTokens);
        const cachedInputTokens = nonNegInt(step.cacheReadTokens);
        const outputTokens = nonNegInt(step.outputTokens);
        const thinkingTokens = nonNegInt(step.thinkingTokens);
        if (inputTokens === 0 && cachedInputTokens === 0 && outputTokens === 0) continue;
        seenSteps.add(step.stepIndex);
        events.push({
          agent: "antigravity",
          atMs,
          date,
          hour: localHour(atMs, timeZone),
          model: parseAgyModelName(step),
          effort: parseAgyEffortFromDisplay(step.modelDisplayName),
          inputTokens,
          cachedInputTokens,
          outputTokens,
          thinkingTokens,
          sessionId: "antigravity:" + trajId,
          sessionTitle,
          projectHint: "",
          synthetic: false,
        });
      }
    }
    return events;
  } catch {
    return [];
  }
}

export function createAntigravityUsage(config, source = antigravityTrajectorySource(config)) {
  return {
    heatmapMeta: { source: "antigravity.usage_monitor", coverage: "local_measurements", inputBasis: "as_reported" },
    recapInputBasis: "as_reported",
    ...(source.defaultFile ? { readHeatmap: (from, to, options) => heatmapPoints(source, from, to, options.localDate) } : {}),
    readRecapEvents: (from, to, timeZone) => recapEvents(source, from, to, timeZone),
  };
}
