import { localDate, localHour } from "../../shared/usage-calendar.mjs";
import { canonicalModel, normalizeEffort } from "../../recap/aggregate.mjs";

export const coverageStates = Object.freeze(["complete", "partial", "stale"]);
export function nonempty(value, name) {
  if (typeof value !== "string" || !value.length) throw new TypeError(name);
  return value;
}
export function integer(value, name) {
  if (!Number.isSafeInteger(value) || value < 0) throw new TypeError(name);
  return value;
}
function flag(value, name) {
  if (typeof value !== "boolean") throw new TypeError(name);
  return Number(value);
}
export function sourceSpec(input) {
  const { platform, sourceKey, scopeKey = sourceKey, generation, timeZone = "Asia/Shanghai",
    rulesVersion = 1, coverage = "complete", basis, parserRevision = 1, fileIdentity = null } = input;
  for (const v of [platform, sourceKey, scopeKey]) nonempty(v, "source identity");
  if (scopeKey === "__GLOBAL__") throw new TypeError("reserved scope");
  if (!coverageStates.includes(coverage)) throw new TypeError("coverage");
  if (!["as_reported", "includes_cache_read", "excludes_cache_read"].includes(basis)) throw new TypeError("basis");
  integer(generation, "generation");
  integer(rulesVersion, "rulesVersion");
  localDate(0, timeZone);
  return { platform, sourceKey, scopeKey, generation, timeZone, rulesVersion, coverage, basis, parserRevision, fileIdentity };
}
export function contribution(source, event) {
  const time = integer(event.atMs, "atMs");
  const row = {
    contrib_key: nonempty(event.key, "logical contribution key"), platform: source.platform,
    source_key: source.sourceKey, scope_key: source.scopeKey, generation: source.generation,
    session_key: nonempty(event.sessionId, "sessionId"), session_title: event.sessionTitle ?? null,
    project_hint: event.projectHint ?? null, synthetic: flag(event.synthetic ?? false, "synthetic"),
    occurred_at_ms: time, local_date: localDate(time, source.timeZone), local_hour: localHour(time, source.timeZone),
    model: canonicalModel(event.model), effort: normalizeEffort(event.effort), measure_basis: source.basis,
    visible_in_branch: flag(event.visibleInBranch ?? true, "visibleInBranch"),
    counted_request: flag(event.billableCall ?? true, "billableCall"),
    measured_request: flag(event.measured ?? [event.inputTokens,event.cachedInputTokens,event.outputTokens].some(n => n != null), "measured"),
    time_zone: source.timeZone, rules_version: source.rulesVersion,
    cost_usd: event.costUsd ?? null, cost_basis: event.costBasis ?? null,
  };
  if (row.cost_usd !== null && (!Number.isFinite(row.cost_usd) || row.cost_usd < 0)) throw new TypeError("costUsd");
  for (const [field, name] of Object.entries({
    input_tokens:"inputTokens", cached_tokens:"cachedInputTokens", output_tokens:"outputTokens",
    thinking_tokens:"thinkingTokens", duration_ms:"durationMs", ttft_ms:"ttftMs",
  })) row[field] = event[name] == null ? null : integer(event[name], name);
  return row;
}

// Only caller-supplied native observations own these fields. Usage cannot infer window occupancy.
export const observationFields = new Set(["occupied_tokens","window_tokens","compaction_limit","latest_status","model_label",
  "actual_model_id","thinking_effort","main_calls","compaction_calls","compaction_count","last_compacted_at",
  "models_json","buckets_json","env_json"]);

export function observations(value = {}) {
  const fields = observationFields;
  for (const k of Object.keys(value)) if (!fields.has(k)) throw new TypeError("unknown session observation: " + k);
  return value;
}

const inserts = new WeakMap();
export function insert(db, table, row, replace = false) {
  const keys = Object.keys(row);
  const sql = `INSERT ${replace ? "OR REPLACE" : ""} INTO ${table} (${keys.join(",")}) VALUES (${keys.map(() => "?").join(",")})`;
  let cache = inserts.get(db);
  if (!cache) {cache = new Map(); inserts.set(db,cache);}
  let statement = cache.get(sql);
  if (!statement) {
    if (cache.size >= 128) cache.delete(cache.keys().next().value);
    statement = db.prepare(sql);
    cache.set(sql,statement);
  }
  statement.run(...Object.values(row));
}
export function transaction(db, fn) {
  db.exec("BEGIN IMMEDIATE");
  try {
    const result = fn();
    db.exec("COMMIT");
    return result;
  } catch (error) {
    db.exec("ROLLBACK");
    throw error;
  }
}
