import { existsSync } from "node:fs";
import { readdir, readFile, stat } from "node:fs/promises";
import { homedir } from "node:os";
import { dirname, join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { DEFAULT_TAIL_BYTES, readBoundedJsonlTail } from "./codex-probe.mjs";
import {
  DEFAULT_MAX_BODY_BYTES,
  checkSqliteWalReadOnlySafe,
  createListenerVerifier,
  requestLoopbackJson,
} from "./gateway-probe.mjs";
import { aggregateStatus, sanitizeVersion } from "./report.mjs";

const REQUIRED_SUMMARY_COLUMNS = ["conversation_id", "title", "status", "step_count"];
const NATIVE_SERVICE = "/exa.language_server_pb.LanguageServerService/";
const MAX_LS_ENDPOINTS = 4;
const MAX_BRAIN_DIRS_TO_SCAN = 2000;
const BRAIN_STAT_CONCURRENCY = 16;

const KNOWN_TRANSCRIPT_TYPES = new Set([
  "USER_INPUT",
  "PLANNER_RESPONSE",
  "TOOL_CALL",
  "TOOL_RESULT",
  "TASK_BOUNDARY",
  "NOTIFY_USER",
  "SYSTEM",
  "CHECKPOINT",
  "ERROR",
]);

function defaultUsageSnapshotPath() {
  return join(homedir(), ".gemini", "antigravity", "sidecar_data", "usage-monitor", "panel", "data", "cli-status-snapshot.json");
}

function isProcessAlive(pid) {
  if (!Number.isInteger(pid) || pid <= 0) return false;
  try {
    process.kill(pid, 0);
    return true;
  } catch (error) {
    return error?.code === "EPERM";
  }
}

function isValidPercent(value) {
  return typeof value === "number" && Number.isFinite(value) && value >= 0 && value <= 100;
}

function isValidQuotaPool(pool) {
  if (!pool || typeof pool !== "object" || Array.isArray(pool)) return false;
  if (pool.isAvailable === false) return false;
  return (
    isValidPercent(pool.usedPct) ||
    isValidPercent(pool.remainingPct) ||
    isValidPercent(pool.weeklyUsedPct) ||
    isValidPercent(pool.weeklyRemainingPct)
  );
}

async function findLatestTranscript(brainDir, { priorityIds = [], deadlineAt } = {}) {
  let entries;
  try {
    entries = await readdir(brainDir, { withFileTypes: true });
  } catch {
    return { scannedDirs: 0, latest: null };
  }

  const allDirNames = [];
  const seen = new Set();
  for (const id of priorityIds) {
    if (typeof id === "string" && id && !seen.has(id)) {
      seen.add(id);
      allDirNames.push(id);
    }
  }
  for (const entry of entries) {
    if (entry.isDirectory() && !seen.has(entry.name)) {
      seen.add(entry.name);
      allDirNames.push(entry.name);
    }
  }

  const targetDirs = allDirNames.slice(0, MAX_BRAIN_DIRS_TO_SCAN);
  let latest = null;
  let scannedDirs = 0;
  let cursor = 0;

  async function worker() {
    while (cursor < targetDirs.length) {
      if (Number.isFinite(deadlineAt) && Date.now() >= deadlineAt) break;
      const dirName = targetDirs[cursor++];
      scannedDirs += 1;
      const file = join(brainDir, dirName, ".system_generated", "logs", "transcript.jsonl");
      const info = await stat(file).catch(() => null);
      if (info?.isFile() && (!latest || info.mtimeMs > latest.mtimeMs)) {
        latest = { path: file, mtimeMs: info.mtimeMs, sizeBytes: info.size };
      }
    }
  }

  const workerCount = Math.min(BRAIN_STAT_CONCURRENCY, Math.max(1, targetDirs.length));
  await Promise.all(Array.from({ length: workerCount }, () => worker()));
  return { scannedDirs, totalDirs: allDirNames.length, latest };
}

export async function probeAntigravity({
  rawConfig = {},
  timeoutMs = 3000,
  maxBytes = DEFAULT_MAX_BODY_BYTES,
  deadlineAt,
  tailBytes = DEFAULT_TAIL_BYTES,
  fetchImpl,
  processAliveFn = isProcessAlive,
  verifyListenerPidFn,
} = {}) {
  const explicitConfig = Boolean(
    typeof rawConfig?.antigravityBrain === "string" ||
    rawConfig?.antigravityAgentApi ||
    rawConfig?.antigravityBridge ||
    typeof rawConfig?.antigravityUsageSnapshot === "string"
  );

  const brainDir = rawConfig?.antigravityBrain === null
    ? null
    : (typeof rawConfig?.antigravityBrain === "string"
      ? rawConfig.antigravityBrain
      : join(homedir(), ".gemini", "antigravity", "brain"));

  const brainExists = typeof brainDir === "string" && brainDir.length > 0 && existsSync(brainDir);

  const interruptTurn = {
    status: "declared_not_executed",
    declaredSupported: Boolean(rawConfig?.antigravityAgentApi),
    executed: false,
    note: "read-only probe; not executed",
  };

  if (!explicitConfig && !brainExists) {
    return {
      id: "antigravity",
      status: "SKIPPED",
      reason: "platform_not_configured",
      interruptTurn,
      checks: {},
    };
  }

  const missingEvidence = [];
  const degradedLayers = [];
  let brokenLayer = null;
  let action = null;
  const checks = {};
  const recordBroken = (layer, act) => {
    if (!brokenLayer) {
      brokenLayer = layer;
      action = act;
    }
  };

  // 1. Optional conversation_summaries.db schema check (strictly read-only + WAL-without-shm guard + no COUNT(*))
  const priorityConversationIds = [];
  const summariesDbPath = rawConfig?.antigravitySummaries
    ?? (brainDir ? join(dirname(brainDir), "conversation_summaries.db") : null);
  if (!summariesDbPath || !existsSync(summariesDbPath)) {
    checks.summariesDb = { status: "SKIPPED", present: false };
  } else {
    const walGuard = checkSqliteWalReadOnlySafe(summariesDbPath);
    if (!walGuard.safe) {
      checks.summariesDb = {
        status: "DEGRADED",
        present: true,
        coverage: "unverified_wal_readonly_guard",
        reason: walGuard.reason,
      };
      missingEvidence.push("antigravity summaries db skipped: -wal exists without -shm (read-only zero-side-effect guard)");
      degradedLayers.push(walGuard.reason);
    } else {
      let db;
      try {
        db = new DatabaseSync(summariesDbPath, { readOnly: true });
        const tableInfo = db.prepare("PRAGMA table_info(conversation_summaries)").all();
        const found = new Set(tableInfo.map((col) => col.name));
        const missingColumns = REQUIRED_SUMMARY_COLUMNS.filter((col) => !found.has(col));
        if (!tableInfo.length || missingColumns.length > 0) {
          checks.summariesDb = { status: "BROKEN", present: true, missingColumns };
          recordBroken(
            "antigravity.summaries_sqlite_schema",
            `Update gateway/adapters/antigravity/titles.mjs for missing conversation_summaries columns: ${missingColumns.join(", ") || "table missing"}`
          );
        } else {
          const sampleRows = db
            .prepare("SELECT conversation_id FROM conversation_summaries ORDER BY rowid DESC LIMIT 32")
            .all();
          for (const row of sampleRows) {
            if (typeof row?.conversation_id === "string" && row.conversation_id) {
              priorityConversationIds.push(row.conversation_id);
            }
          }
          checks.summariesDb = {
            status: "PASS",
            present: true,
            hasSampleRows: priorityConversationIds.length > 0,
          };
        }
      } catch (error) {
        checks.summariesDb = {
          status: "BROKEN",
          present: true,
          errorKind: error?.code ?? error?.name ?? "sqlite_error",
        };
        recordBroken("antigravity.summaries_sqlite_schema", "Inspect Antigravity conversation_summaries.db integrity");
      } finally {
        try {
          db?.close();
        } catch {
          // Ignore read-only close error.
        }
      }
    }
  }

  // 2. Brain directory and bounded recent transcript JSONL tail (stat ALL dirs with bounded concurrency!)
  if (!brainDir || !brainExists) {
    checks.transcriptTail = { status: "DEGRADED", present: false };
    missingEvidence.push("antigravity brain directory not found");
    degradedLayers.push("antigravity.brain_missing");
  } else {
    const { scannedDirs, latest } = await findLatestTranscript(brainDir, {
      priorityIds: priorityConversationIds,
      deadlineAt,
    });
    if (!latest) {
      checks.transcriptTail = { status: "DEGRADED", present: false, conversationDirsScanned: scannedDirs };
      missingEvidence.push("no antigravity transcript.jsonl found");
      degradedLayers.push("antigravity.no_transcript_sample");
    } else {
      try {
        const tail = await readBoundedJsonlTail(latest.path, tailBytes);
        let parseErrors = 0;
        let contractErrors = 0;
        let parsedLines = 0;
        let unknownCount = 0;

        // Null-prototype allowlisted enum map only (never arbitrary upstream strings as keys).
        const countsMap = Object.create(null);
        for (const known of KNOWN_TRANSCRIPT_TYPES) countsMap[known] = 0;

        for (const line of tail.lines) {
          let obj;
          try {
            obj = JSON.parse(line);
          } catch {
            parseErrors += 1;
            continue;
          }
          const validContract = Boolean(
            obj &&
            typeof obj === "object" &&
            !Array.isArray(obj) &&
            typeof obj.type === "string" &&
            obj.type.length > 0 &&
            (Number.isSafeInteger(obj.step_index) || typeof obj.source === "string" || typeof obj.status === "string")
          );
          if (!validContract) {
            contractErrors += 1;
            continue;
          }
          parsedLines += 1;
          if (KNOWN_TRANSCRIPT_TYPES.has(obj.type)) {
            countsMap[obj.type] += 1;
          } else {
            unknownCount += 1;
          }
        }

        const recordTypeCounts = {};
        for (const known of KNOWN_TRANSCRIPT_TYPES) {
          if (countsMap[known] > 0) recordTypeCounts[known] = countsMap[known];
        }

        if (parseErrors > 0 || contractErrors > 0) {
          checks.transcriptTail = {
            status: "BROKEN",
            present: true,
            conversationDirsScanned: scannedDirs,
            sizeBytes: tail.sizeBytes,
            sampledBytes: tail.sampledBytes,
            parsedLines,
            parseErrors,
            contractErrors,
            unknownCount,
            skippedIncompleteTrailingLine: tail.skippedIncompleteTrailingLine,
            recordTypeCounts,
          };
          recordBroken(
            "antigravity.transcript_contract",
            "Inspect Antigravity transcript.jsonl contract against gateway/adapters/antigravity/adapter.mjs"
          );
        } else if (parsedLines === 0) {
          checks.transcriptTail = {
            status: "DEGRADED",
            present: true,
            conversationDirsScanned: scannedDirs,
            sizeBytes: tail.sizeBytes,
            sampledBytes: tail.sampledBytes,
            parsedLines: 0,
            unknownCount: 0,
            skippedIncompleteTrailingLine: tail.skippedIncompleteTrailingLine,
            recordTypeCounts,
          };
          missingEvidence.push("recent antigravity transcript has no complete JSONL lines");
          degradedLayers.push("antigravity.transcript_empty");
        } else {
          checks.transcriptTail = {
            status: "PASS",
            present: true,
            conversationDirsScanned: scannedDirs,
            sizeBytes: tail.sizeBytes,
            sampledBytes: tail.sampledBytes,
            parsedLines,
            unknownCount,
            skippedIncompleteTrailingLine: tail.skippedIncompleteTrailingLine,
            recordTypeCounts,
          };
        }
      } catch (error) {
        checks.transcriptTail = {
          status: "BROKEN",
          present: true,
          errorKind: error?.code ?? error?.name ?? "read_error",
        };
        recordBroken("antigravity.transcript_read", "Verify read permissions on Antigravity transcript.jsonl");
      }
    }
  }

  // 3. Read-only usage snapshot contract check (NEVER pass empty {} or 0 valid pools as PASS!)
  if (rawConfig?.antigravityUsageSnapshot === null) {
    checks.usageSnapshot = { status: "SKIPPED", configured: false };
  } else {
    const snapPath = typeof rawConfig?.antigravityUsageSnapshot === "string"
      ? rawConfig.antigravityUsageSnapshot
      : defaultUsageSnapshotPath();
    if (!existsSync(snapPath)) {
      checks.usageSnapshot = { status: "DEGRADED", present: false };
      missingEvidence.push("antigravity usage snapshot missing");
      degradedLayers.push("antigravity.usage_unavailable");
    } else {
      try {
        const snap = JSON.parse((await readFile(snapPath, "utf8")).replace(/^\uFEFF/, ""));
        const quotas = snap && typeof snap === "object" && !Array.isArray(snap) ? snap.quotas : undefined;
        const invalidRoot = !snap || typeof snap !== "object" || Array.isArray(snap);
        const invalidQuotas = quotas !== undefined && (!quotas || typeof quotas !== "object" || Array.isArray(quotas));
        if (invalidRoot || invalidQuotas) {
          checks.usageSnapshot = { status: "BROKEN", present: true };
          recordBroken(
            "antigravity.usage_snapshot_contract",
            "Inspect cli-status-snapshot.json structure against gateway/adapters/antigravity/account.mjs"
          );
        } else {
          const rawPools = Array.isArray(quotas?.pools) && quotas.pools.length
            ? quotas.pools
            : (quotas?.activePool ? [quotas.activePool] : []);
          const validPools = rawPools.filter(isValidQuotaPool);
          if (!quotas || validPools.length === 0) {
            checks.usageSnapshot = {
              status: "DEGRADED",
              present: true,
              hasQuotas: Boolean(quotas),
              poolCount: validPools.length,
              coverage: "empty_usage_snapshot",
              isStale: quotas?.meta?.isStale === true,
            };
            missingEvidence.push("antigravity usage snapshot contains no valid quota pools");
            degradedLayers.push("antigravity.usage_empty");
          } else {
            checks.usageSnapshot = {
              status: "PASS",
              present: true,
              hasQuotas: true,
              poolCount: validPools.length,
              isStale: quotas?.meta?.isStale === true,
            };
          }
        }
      } catch {
        checks.usageSnapshot = { status: "BROKEN", present: true };
        recordBroken(
          "antigravity.usage_snapshot_contract",
          "Inspect corrupt Antigravity usage snapshot JSON"
        );
      }
    }
  }

  // 4. Read-only Antigravity Language Server probe (require PID + verified listener + max 4 endpoints + non-empty models)
  const apiCfg = rawConfig?.antigravityAgentApi;
  if (!apiCfg) {
    checks.languageServer = { status: "SKIPPED", configured: false };
  } else {
    let hubFiles = [];
    if (typeof apiCfg.connectionFile === "string" && apiCfg.connectionFile) {
      hubFiles = [apiCfg.connectionFile];
    } else if (typeof apiCfg.daemonDirectory === "string" && apiCfg.daemonDirectory) {
      const names = await readdir(apiCfg.daemonDirectory).catch(() => []);
      hubFiles = names
        .filter((name) => /^hub_[0-9]+\.json$/.test(name))
        .map((name) => join(apiCfg.daemonDirectory, name));
    }

    const liveConnections = [];
    let corruptHubFiles = 0;
    let unverifiedPidHubFiles = 0;

    for (const file of hubFiles) {
      if (!existsSync(file)) continue;
      let info;
      try {
        info = JSON.parse((await readFile(file, "utf8")).replace(/^\uFEFF/, ""));
      } catch {
        corruptHubFiles += 1;
        continue;
      }
      const validShape = Boolean(
        info &&
        typeof info === "object" &&
        Number.isInteger(info.httpPort) &&
        info.httpPort >= 1 &&
        info.httpPort <= 65535 &&
        typeof info.csrfToken === "string" &&
        info.csrfToken.length > 0 &&
        typeof info.lsVersion === "string"
      );
      if (!validShape) {
        corruptHubFiles += 1;
        continue;
      }
      if (!Number.isSafeInteger(info.pid) || info.pid <= 0) {
        unverifiedPidHubFiles += 1;
        continue;
      }
      if (!processAliveFn(info.pid)) {
        continue;
      }
      const st = await stat(file).catch(() => null);
      liveConnections.push({
        httpPort: info.httpPort,
        pid: info.pid,
        csrfToken: info.csrfToken,
        lsVersion: sanitizeVersion(info.lsVersion) ?? "invalid_format",
        registeredAt: st?.mtimeMs ?? 0,
      });
    }

    if (corruptHubFiles > 0 && liveConnections.length === 0 && unverifiedPidHubFiles === 0) {
      checks.languageServer = { status: "BROKEN", configured: true, corruptHubFiles, liveEndpointsCount: 0 };
      recordBroken(
        "antigravity.ls_connection_file",
        "Inspect corrupt Antigravity LS hub_*.json / connectionFile contract"
      );
    } else if (liveConnections.length === 0) {
      checks.languageServer = {
        status: "DEGRADED",
        configured: true,
        liveEndpointsCount: 0,
        ...(unverifiedPidHubFiles > 0 ? { reason: "missing_listener_pid", unverifiedPidHubFiles } : {}),
      };
      missingEvidence.push(
        unverifiedPidHubFiles > 0
          ? "antigravity language server hub file missing listener pid (credentialed probe skipped)"
          : "antigravity language server not running"
      );
      degradedLayers.push("antigravity.transcript_only");
    } else {
      liveConnections.sort((a, b) => b.registeredAt - a.registeredAt || a.httpPort - b.httpPort);
      const boundedConnections = liveConnections.slice(0, MAX_LS_ENDPOINTS);
      const versions = [...new Set(boundedConnections.map((c) => c.lsVersion))];
      const verifier = verifyListenerPidFn ?? createListenerVerifier({ deadlineAt });

      let rpcPassed = false;
      let rpcBroken = false;
      let emptyModels = false;
      let unverifiedListener = false;
      let modelConfigCount = null;
      let lastErrorKind = null;
      let probedCount = 0;

      for (const conn of boundedConnections) {
        if (Number.isFinite(deadlineAt) && Date.now() >= deadlineAt) {
          lastErrorKind = "timeout";
          break;
        }
        const listenerCheck = await verifier(conn.httpPort, [conn.pid]);
        if (!listenerCheck.verified) {
          unverifiedListener = true;
          lastErrorKind = listenerCheck.reason ?? "listener_identity_unverified";
          continue;
        }
        probedCount += 1;
        try {
          const res = await requestLoopbackJson(
            `http://127.0.0.1:${conn.httpPort}${NATIVE_SERVICE}GetCascadeModelConfigData`,
            {
              method: "POST",
              headers: {
                "Content-Type": "application/json",
                "Connect-Protocol-Version": "1",
                "X-Codeium-Csrf-Token": conn.csrfToken,
              },
              body: "{}",
              timeoutMs,
              maxBytes,
              deadlineAt,
              fetchImpl,
            }
          );
          if (!res.ok) {
            rpcBroken = true;
            lastErrorKind = `http_${res.status}`;
            continue;
          }
          const data = res.jsonError ? null : res.json;
          if (!data || typeof data !== "object" || !Array.isArray(data.clientModelConfigs)) {
            rpcBroken = true;
            lastErrorKind = "invalid_rpc_contract";
            continue;
          }
          modelConfigCount = data.clientModelConfigs.length;
          if (modelConfigCount === 0) {
            emptyModels = true;
            lastErrorKind = "empty_model_configs";
            continue;
          }
          rpcPassed = true;
          break;
        } catch (error) {
          lastErrorKind = error?.name === "AbortError" || error?.name === "TimeoutError" || error?.code === "ETIMEDOUT"
            ? "timeout"
            : (error?.code ?? error?.name ?? "network_error");
        }
      }

      if (rpcPassed) {
        checks.languageServer = {
          status: "PASS",
          configured: true,
          liveEndpointsCount: liveConnections.length,
          probedEndpointsCount: probedCount,
          lsVersions: versions,
          modelConfigCount,
        };
      } else if (rpcBroken) {
        checks.languageServer = {
          status: "BROKEN",
          configured: true,
          liveEndpointsCount: liveConnections.length,
          probedEndpointsCount: probedCount,
          lsVersions: versions,
          errorKind: lastErrorKind,
        };
        recordBroken(
          "antigravity.ls_rpc_contract",
          "Inspect Antigravity LanguageServerService GetCascadeModelConfigData RPC contract"
        );
      } else {
        checks.languageServer = {
          status: "DEGRADED",
          configured: true,
          liveEndpointsCount: liveConnections.length,
          probedEndpointsCount: probedCount,
          lsVersions: versions,
          ...(emptyModels ? { modelConfigCount: 0 } : {}),
          errorKind: lastErrorKind,
        };
        if (emptyModels) {
          missingEvidence.push("antigravity language server returned empty clientModelConfigs");
        } else if (unverifiedListener && probedCount === 0) {
          missingEvidence.push(`antigravity language server credentialed probe skipped (${lastErrorKind})`);
        } else {
          missingEvidence.push("antigravity language server RPC unreachable");
        }
        degradedLayers.push("antigravity.transcript_only");
      }
    }
  }

  const checkStatuses = Object.values(checks).map((item) => item.status);
  const status = aggregateStatus(checkStatuses);
  return {
    id: "antigravity",
    status,
    ...(status === "DEGRADED" ? { degradedTo: degradedLayers[0] ?? "antigravity.transcript_only", missingEvidence } : {}),
    ...(status === "BROKEN" ? { brokenLayer, action, ...(missingEvidence.length ? { missingEvidence } : {}) } : {}),
    interruptTurn,
    checks,
  };
}
