const SEVERITY = {
  SKIPPED: 0,
  PASS: 1,
  DEGRADED: 2,
  BROKEN: 3,
};

const SAFE_VERSION_RE = /^[\w.+\- ]{1,64}$/;

const FORBIDDEN_KEYS = new Set([
  "appkey",
  "runtimetoken",
  "token",
  "csrftoken",
  "browserkey",
  "invite",
  "connectortoken",
  "secret",
  "password",
  "authorization",
  "cookie",
  "messages",
  "content",
  "text",
  "prompt",
  "command",
  "commandbody",
  "body",
  "rawline",
  "raw",
  "preview",
]);

export function sanitizeVersion(value) {
  if (typeof value !== "string") return null;
  const trimmed = value.trim();
  if (!trimmed || !SAFE_VERSION_RE.test(trimmed)) return null;
  return trimmed;
}

export function aggregateStatus(statuses) {
  const valid = statuses.filter((s) => Object.hasOwn(SEVERITY, s));
  if (!valid.length) return "SKIPPED";
  let current = "SKIPPED";
  for (const status of valid) {
    if (SEVERITY[status] > SEVERITY[current]) {
      current = status;
    }
  }
  return current;
}

export function exitCodeForStatus(status, { allSkipped = false } = {}) {
  if (status === "BROKEN") return 1;
  if (status === "DEGRADED" || allSkipped) return 2;
  return 0;
}

export function sanitizeValue(value) {
  if (value === null || value === undefined) return value;
  if (typeof value === "boolean" || typeof value === "number" || typeof value === "string") {
    return value;
  }
  if (Array.isArray(value)) {
    return value.map((item) => sanitizeValue(item));
  }
  if (typeof value === "object") {
    const out = {};
    for (const [key, val] of Object.entries(value)) {
      if (FORBIDDEN_KEYS.has(key.toLowerCase())) continue;
      if (val === undefined) continue;
      out[key] = sanitizeValue(val);
    }
    return out;
  }
  return String(value);
}

export function buildReport({
  checkedAt = new Date().toISOString(),
  configFound = false,
  timeoutMs = 3000,
  totalDeadlineMs = 15000,
  platformFilter = "all",
  gateway,
  platforms = [],
}) {
  const allStatuses = [gateway?.status, ...platforms.map((p) => p.status)].filter(Boolean);
  const allPlatformsSkipped = platforms.length > 0 && platforms.every((p) => p.status === "SKIPPED");
  const allComponentsSkipped = allStatuses.length > 0 && allStatuses.every((s) => s === "SKIPPED");
  const allSkipped = allPlatformsSkipped || allComponentsSkipped;

  let status = aggregateStatus(allStatuses);
  if (allSkipped && status === "PASS") {
    status = "DEGRADED";
  }
  const exitCode = exitCodeForStatus(status, { allSkipped });

  const counts = { PASS: 0, SKIPPED: 0, DEGRADED: 0, BROKEN: 0 };
  for (const s of allStatuses) {
    if (Object.hasOwn(counts, s)) counts[s] += 1;
  }

  return sanitizeValue({
    schemaVersion: 2,
    checkedAt,
    readOnly: true,
    status,
    exitCode,
    allSkipped,
    timeoutMs,
    totalDeadlineMs,
    platformFilter,
    configFound: Boolean(configFound),
    summary: counts,
    gateway,
    platforms,
  });
}

export function formatHumanReport(report) {
  const lines = [];
  const skipNote = report.allSkipped ? " allSkipped=true" : "";
  lines.push(
    `[upstream-sentinel] status=${report.status} exitCode=${report.exitCode}${skipNote} ` +
    `(PASS=${report.summary.PASS} SKIPPED=${report.summary.SKIPPED} DEGRADED=${report.summary.DEGRADED} BROKEN=${report.summary.BROKEN})`
  );

  if (report.gateway) {
    const gw = report.gateway;
    const extras = [];
    if (gw.version) extras.push(`version=${gw.version}`);
    if (typeof gw.sessionWritesHeld === "boolean") extras.push(`sessionWritesHeld=${gw.sessionWritesHeld}`);
    if (typeof gw.adapterCount === "number") extras.push(`adapters=${gw.readyAdapterCount ?? 0}/${gw.adapterCount}`);
    if (gw.degradedTo) extras.push(`degradedTo=${gw.degradedTo}`);
    if (gw.brokenLayer) extras.push(`brokenLayer=${gw.brokenLayer}`);
    lines.push(`  gateway: ${gw.status}${extras.length ? " (" + extras.join(", ") + ")" : ""}`);
    if (gw.action) lines.push(`    action: ${gw.action}`);
    if (Array.isArray(gw.missingEvidence) && gw.missingEvidence.length) {
      lines.push(`    missingEvidence: ${gw.missingEvidence.join("; ")}`);
    }
  }

  for (const platform of report.platforms ?? []) {
    const extras = [];
    if (platform.degradedTo) extras.push(`degradedTo=${platform.degradedTo}`);
    if (platform.brokenLayer) extras.push(`brokenLayer=${platform.brokenLayer}`);
    if (platform.interruptTurn) {
      extras.push(
        `interruptTurn=${platform.interruptTurn.status ?? (platform.interruptTurn.declaredSupported ? "declared_not_executed" : "unsupported")}/executed=${platform.interruptTurn.executed}`
      );
    }
    lines.push(`  ${platform.id}: ${platform.status}${extras.length ? " (" + extras.join(", ") + ")" : ""}`);
    if (platform.action) lines.push(`    action: ${platform.action}`);
    if (Array.isArray(platform.missingEvidence) && platform.missingEvidence.length) {
      lines.push(`    missingEvidence: ${platform.missingEvidence.join("; ")}`);
    }
  }

  return lines.join("\n");
}
