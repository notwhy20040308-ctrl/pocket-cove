import { basename } from "node:path";
import { DAY_MS, dateShift, localDate, localHour } from "../../shared/usage-calendar.mjs";
import { codexTelemetry } from "./telemetry.mjs";

const usageNumbers = [
  ["inputTokens", "promptTokens"], ["cachedInputTokens", "cachedInputTokens"], ["outputTokens", "outputTokens"],
];
const count = (value) => Number.isSafeInteger(value) && value >= 0 ? value : undefined;
const cleanPath = (value) => typeof value === "string" ? value.replace(/^\\\\\?\\/, "") : "";

function sessionFacts(row) {
  const rawTitle = row.name || row.title || "";
  const workspace = cleanPath(row.cwd);
  const normalized = workspace.replace(/\\/g, "/").toLowerCase();
  const projectHint = workspace ? basename(workspace) : "";
  const synthetic = normalized.includes("/tests/.apm-workbench/")
    || /POCKET_CODEX_/i.test(rawTitle)
    || /^【AgentPocket(?: 协作)? P-\d+】\s*(?:Reply only|Run a read-only test)/i.test(rawTitle);
  const cleaned = rawTitle.replace(/^【AgentPocket(?: 协作)?[^】]*】\s*/i, "").replace(/\r?\n+/g, " ").trim();
  const sessionTitle = cleaned.length > 72 ? cleaned.slice(0, 71) + "…" : (cleaned || projectHint || row.id.slice(0, 8));
  return { agent: "codex", sessionId: "codex:" + row.id, sessionTitle, projectHint, synthetic };
}

function pointsFor(records, date, from, to) {
  const days = new Map(), seen = new Set();
  for (const { step, atMs } of records) {
    if (seen.has(step.stepId)) continue;
    if (count(step.promptTokens) === undefined && count(step.outputTokens) === undefined) continue;
    const day = date(atMs);
    if (day < from || day > to) continue;
    seen.add(step.stepId);
    const point = days.get(day) ?? { date: day, measuredRequests: 0 };
    point.measuredRequests++;
    for (const [name, source] of usageNumbers) {
      const value = count(step[source]);
      if (value !== undefined) point[name] = (point[name] ?? 0) + value;
    }
    days.set(day, point);
  }
  return [...days.values()].sort((a, b) => a.date.localeCompare(b.date));
}

function recapFor(records, from, to, timeZone) {
  const events = [], seen = new Set(), family = new Map();
  for (const { row, step, atMs } of records) {
    if (seen.has(step.stepId)) continue;
    const date = localDate(atMs, timeZone);
    if (date < from || date > to) continue;
    const inputTokens = count(step.promptTokens) ?? 0;
    const cachedInputTokens = count(step.cachedInputTokens) ?? 0;
    const outputTokens = count(step.outputTokens) ?? 0;
    if (inputTokens + cachedInputTokens + outputTokens === 0) continue;
    seen.add(step.stepId);
    if (!family.has(row.id)) family.set(row.id, sessionFacts(row));
    events.push({
      ...family.get(row.id), atMs, date, hour: localHour(atMs, timeZone),
      model: step.modelId || row.model || "unknown", effort: step.thinkingEffort || row.reasoning_effort || null,
      inputTokens, cachedInputTokens, outputTokens, thinkingTokens: count(step.thinkingTokens) ?? 0,
    });
  }
  return events;
}

export function createCodexUsage(config, source) {
  const telemetry = source ?? (config.codexHome ? codexTelemetry(config) : undefined);
  return {
    heatmapMeta: { source: "codex.token_usage_record", coverage: "local_measurements", inputBasis: "includes_cache_read" },
    recapInputBasis: "includes_cache_read",
    supportsAsyncIndex: Boolean(telemetry),
    ...(telemetry ? {
      async readHeatmap(from, to, { localDate: date, signal }) {
        const retainFrom = dateShift(to, -89);
        const { records, complete, failed } = await telemetry.readUsage(from, to, { retainFrom, budgetMs: 12_000, budgetBytes: 96 * 1024 * 1024, signal });
        return { points: pointsFor(records, date, retainFrom, to), complete, failed };
      },
    } : {}),
    async readRecapEvents(from, to, timeZone, signal) {
      if (!telemetry) return { events: [], complete: true };
      try {
        const createdBy = Date.parse(to + "T23:59:59Z") + DAY_MS;
        const { records, complete, failed } = await telemetry.readUsage(from, to, { createdBy, budgetMs: 3000, signal });
        return { events: recapFor(records, from, to, timeZone), complete: complete && failed === 0 };
      } catch {
        signal?.throwIfAborted();
        return { events: [], complete: false };
      }
    },
    async close() { if (!source) await telemetry?.close(); },
  };
}
