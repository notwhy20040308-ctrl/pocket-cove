import { existsSync } from "node:fs";
import { open, readdir, readFile, stat } from "node:fs/promises";
import { homedir } from "node:os";
import { isAbsolute, join, relative, resolve, sep } from "node:path";
import { DatabaseSync } from "node:sqlite";
import {
  DEFAULT_MAX_BODY_BYTES,
  checkSqliteWalReadOnlySafe,
  createListenerVerifier,
  requestLoopbackJson,
} from "./gateway-probe.mjs";
import { aggregateStatus, sanitizeVersion } from "./report.mjs";

const REQUIRED_THREAD_COLUMNS = ["id", "title", "updated_at", "preview", "rollout_path", "archived"];
const OPTIONAL_THREAD_COLUMNS = ["updated_at_ms", "cwd", "model", "is_pinned", "source", "attached_thread_parent_id"];
const KNOWN_ROLLOUT_TYPES = new Set([
  "session_meta",
  "token_usage_record",
  "turn_context",
  "event_msg",
  "response_item",
  "compacted",
]);
const MAX_ROLLOUT_CANDIDATES = 8;
export const DEFAULT_TAIL_BYTES = 256 * 1024;

function isWithin(root, target) {
  const rel = relative(resolve(root), resolve(target));
  return rel === "" || (!isAbsolute(rel) && rel !== ".." && !rel.startsWith(".." + sep));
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

export async function readBoundedJsonlTail(filePath, maxBytes = DEFAULT_TAIL_BYTES) {
  const handle = await open(filePath, "r");
  try {
    const info = await handle.stat();
    const size = info.size;
    if (size === 0) {
      return {
        sizeBytes: 0,
        sampledBytes: 0,
        skippedPartialLeadingLine: false,
        skippedIncompleteTrailingLine: false,
        lines: [],
      };
    }

    const start = Math.max(0, size - maxBytes);
    const length = size - start;
    const buffer = Buffer.allocUnsafe(length);
    let offset = 0;
    while (offset < length) {
      const { bytesRead } = await handle.read(buffer, offset, length - offset, start + offset);
      if (!bytesRead) break;
      offset += bytesRead;
    }

    const slice = buffer.subarray(0, offset);
    let skippedPartialLeadingLine = false;
    let skippedIncompleteTrailingLine = false;
    let text = slice.toString("utf8");

    if (start > 0) {
      const prevByte = Buffer.allocUnsafe(1);
      const prevRead = await handle.read(prevByte, 0, 1, start - 1);
      if (prevRead.bytesRead !== 1 || prevByte[0] !== 10) {
        const firstNewline = text.indexOf("\n");
        if (firstNewline < 0) {
          return {
            sizeBytes: size,
            sampledBytes: offset,
            skippedPartialLeadingLine: true,
            skippedIncompleteTrailingLine: !text.endsWith("\n"),
            lines: [],
          };
        }
        text = text.slice(firstNewline + 1);
        skippedPartialLeadingLine = true;
      }
    }

    const endsWithNewline = text.endsWith("\n");
    const rawLines = text.split("\n");
    if (endsWithNewline) {
      rawLines.pop();
    } else if (rawLines.length > 0) {
      const trailing = rawLines.pop();
      if (trailing && trailing.trim().length > 0) {
        skippedIncompleteTrailingLine = true;
      }
    }

    const lines = rawLines
      .map((line) => line.replace(/\r$/, ""))
      .filter((line) => line.trim().length > 0);

    return {
      sizeBytes: size,
      sampledBytes: offset,
      skippedPartialLeadingLine,
      skippedIncompleteTrailingLine,
      lines,
    };
  } finally {
    await handle.close();
  }
}

async function findFallbackRollouts(codexHome, limit = MAX_ROLLOUT_CANDIDATES) {
  const sessionsRoot = join(codexHome, "sessions");
  const candidates = [];

  async function walk(dir, depth) {
    if (depth > 4 || candidates.length >= 64) return;
    let entries;
    try {
      entries = await readdir(dir, { withFileTypes: true });
    } catch {
      return;
    }
    const sorted = entries.sort((a, b) => b.name.localeCompare(a.name));
    for (const entry of sorted) {
      if (candidates.length >= 64) break;
      const full = join(dir, entry.name);
      if (entry.isDirectory()) {
        await walk(full, depth + 1);
      } else if (entry.isFile() && entry.name.endsWith(".jsonl")) {
        const info = await stat(full).catch(() => null);
        if (info?.isFile()) candidates.push({ path: full, mtimeMs: info.mtimeMs });
      }
    }
  }

  await walk(sessionsRoot, 0);
  candidates.sort((a, b) => b.mtimeMs - a.mtimeMs);
  return candidates.slice(0, limit).map((item) => item.path);
}

function validateUsageShape(obj) {
  if (obj.type === "token_usage_record") {
    const usage = obj.payload?.usage;
    if (!usage || typeof usage !== "object" || Array.isArray(usage)) return { observed: true, valid: false };
    const hasNumeric =
      typeof usage.input_tokens === "number" ||
      typeof usage.output_tokens === "number" ||
      typeof usage.total_tokens === "number";
    return { observed: true, valid: hasNumeric };
  }
  if (obj.type === "event_msg" && obj.payload?.type === "token_count" && obj.payload?.info) {
    const last = obj.payload.info.last_token_usage;
    if (last !== undefined && (typeof last !== "object" || last === null || Array.isArray(last))) {
      return { observed: true, valid: false };
    }
    return { observed: true, valid: true };
  }
  return { observed: false, valid: true };
}

export async function probeCodex({
  rawConfig = {},
  codexHome,
  timeoutMs = 3000,
  maxBytes = DEFAULT_MAX_BODY_BYTES,
  deadlineAt,
  tailBytes = DEFAULT_TAIL_BYTES,
  fetchImpl,
  processAliveFn = isProcessAlive,
  verifyListenerPidFn,
} = {}) {
  const explicitConfig = Boolean(
    rawConfig?.codexNativeDesktop ||
    rawConfig?.codexManagedHome ||
    rawConfig?.codexAccount === true ||
    rawConfig?.codexBridge ||
    (Array.isArray(rawConfig?.codexStopSessions) && rawConfig.codexStopSessions.length > 0) ||
    typeof rawConfig?.codexHome === "string"
  );

  const resolvedHome = codexHome !== undefined
    ? codexHome
    : (typeof rawConfig?.codexHome === "string"
      ? rawConfig.codexHome
      : (process.env.CODEX_HOME || join(homedir(), ".codex")));

  const homeExists = typeof resolvedHome === "string" && resolvedHome.length > 0 && existsSync(resolvedHome);

  const interruptTurn = {
    status: "declared_not_executed",
    declaredSupported: Boolean(rawConfig?.codexNativeDesktop || rawConfig?.codexManagedHome),
    executed: false,
    note: "read-only probe; not executed",
  };

  if (!explicitConfig && !homeExists) {
    return {
      id: "codex",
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

  // 1. Zero-side-effect SQLite schema check on state_5.sqlite (WAL-without-shm guard + no COUNT(*))
  let rolloutCandidates = [];
  const dbPath = typeof resolvedHome === "string" ? join(resolvedHome, "state_5.sqlite") : null;
  if (!dbPath || !existsSync(dbPath)) {
    checks.sqliteSchema = { status: "DEGRADED", present: false };
    missingEvidence.push("codex state_5.sqlite not found");
    degradedLayers.push("codex.sqlite_unavailable");
  } else {
    const walGuard = checkSqliteWalReadOnlySafe(dbPath);
    if (!walGuard.safe) {
      checks.sqliteSchema = {
        status: "DEGRADED",
        present: true,
        coverage: "unverified_wal_readonly_guard",
        reason: walGuard.reason,
      };
      missingEvidence.push("codex sqlite check skipped: -wal exists without -shm (read-only zero-side-effect guard)");
      degradedLayers.push(walGuard.reason);
    } else {
      let db;
      try {
        db = new DatabaseSync(dbPath, { readOnly: true });
        const tableInfo = db.prepare("PRAGMA table_info(threads)").all();
        const foundColumns = new Set(tableInfo.map((col) => col.name));
        const missingColumns = REQUIRED_THREAD_COLUMNS.filter((col) => !foundColumns.has(col));
        const presentOptional = OPTIONAL_THREAD_COLUMNS.filter((col) => foundColumns.has(col));
        if (!tableInfo.length || missingColumns.length > 0) {
          checks.sqliteSchema = {
            status: "BROKEN",
            present: true,
            missingColumns,
            optionalColumnsPresent: presentOptional,
          };
          recordBroken(
            "codex.sqlite_schema",
            `Update gateway/adapters/codex/adapter.mjs for missing state_5.sqlite threads columns: ${missingColumns.join(", ") || "threads table missing"}`
          );
        } else {
          const order = foundColumns.has("updated_at_ms") ? "updated_at_ms DESC, updated_at DESC" : "updated_at DESC";
          const rows = db
            .prepare(`SELECT rollout_path FROM threads WHERE archived=0 AND rollout_path IS NOT NULL AND rollout_path <> '' ORDER BY ${order} LIMIT ${MAX_ROLLOUT_CANDIDATES}`)
            .all();
          rolloutCandidates = rows.map((row) => row.rollout_path).filter((p) => typeof p === "string");
          checks.sqliteSchema = {
            status: "PASS",
            present: true,
            sampledRolloutCandidates: rolloutCandidates.length,
            optionalColumnsPresent: presentOptional,
          };
        }
      } catch (error) {
        checks.sqliteSchema = {
          status: "BROKEN",
          present: true,
          errorKind: error?.code ?? error?.name ?? "sqlite_error",
        };
        recordBroken(
          "codex.sqlite_schema",
          "Inspect Codex state_5.sqlite integrity or schema compatibility"
        );
      } finally {
        try {
          db?.close();
        } catch {
          // Read-only close failure ignored.
        }
      }
    }
  }

  // 2. Bounded tail check across up to 8 recent rollout JSONL files (allowlisted enum counts only)
  const resolvedRollouts = [];
  const seenRollouts = new Set();
  if (typeof resolvedHome === "string" && resolvedHome) {
    for (const candidate of rolloutCandidates) {
      if (resolvedRollouts.length >= MAX_ROLLOUT_CANDIDATES) break;
      const full = isAbsolute(candidate) ? candidate : join(resolvedHome, candidate);
      const norm = resolve(full);
      if (isWithin(resolvedHome, norm) && existsSync(norm) && !seenRollouts.has(norm)) {
        seenRollouts.add(norm);
        resolvedRollouts.push(norm);
      }
    }
    if (resolvedRollouts.length < MAX_ROLLOUT_CANDIDATES && homeExists) {
      const fallbacks = await findFallbackRollouts(resolvedHome, MAX_ROLLOUT_CANDIDATES);
      for (const fb of fallbacks) {
        if (resolvedRollouts.length >= MAX_ROLLOUT_CANDIDATES) break;
        const norm = resolve(fb);
        if (isWithin(resolvedHome, norm) && !seenRollouts.has(norm)) {
          seenRollouts.add(norm);
          resolvedRollouts.push(norm);
        }
      }
    }
  }

  if (resolvedRollouts.length === 0) {
    checks.rolloutTail = {
      status: "DEGRADED",
      present: false,
      compactionObserved: false,
      coverage: { rolloutsSampled: 0, compactionObserved: false, usagePayloadObserved: false },
    };
    missingEvidence.push("no recent codex rollout jsonl found");
    degradedLayers.push("codex.rollout_unavailable");
  } else {
    try {
      let parseErrors = 0;
      let contractErrors = 0;
      let usageContractErrors = 0;
      let parsedLines = 0;
      let unknownCount = 0;
      let totalSizeBytes = 0;
      let totalSampledBytes = 0;
      let skippedIncompleteTrailingLine = false;
      let compactionObserved = false;
      let usagePayloadObserved = false;
      let rolloutsSampled = 0;

      // Null-prototype map with ONLY allowlisted enum keys (never upstream-controlled keys).
      const countsMap = Object.create(null);
      for (const known of KNOWN_ROLLOUT_TYPES) countsMap[known] = 0;

      for (const rolloutFile of resolvedRollouts) {
        if (Number.isFinite(deadlineAt) && Date.now() >= deadlineAt) break;
        const tail = await readBoundedJsonlTail(rolloutFile, tailBytes);
        rolloutsSampled += 1;
        totalSizeBytes += tail.sizeBytes;
        totalSampledBytes += tail.sampledBytes;
        if (tail.skippedIncompleteTrailingLine) skippedIncompleteTrailingLine = true;

        for (const line of tail.lines) {
          let obj;
          try {
            obj = JSON.parse(line);
          } catch {
            parseErrors += 1;
            continue;
          }
          if (!obj || typeof obj !== "object" || Array.isArray(obj) || typeof obj.type !== "string" || !obj.type) {
            contractErrors += 1;
            continue;
          }
          parsedLines += 1;
          if (KNOWN_ROLLOUT_TYPES.has(obj.type)) {
            countsMap[obj.type] += 1;
          } else {
            unknownCount += 1;
          }
          const usageCheck = validateUsageShape(obj);
          if (usageCheck.observed) {
            usagePayloadObserved = true;
            if (!usageCheck.valid) usageContractErrors += 1;
          }
        }

        if (countsMap.compacted > 0) compactionObserved = true;
        // Once we have valid lines and observed compaction (or found errors), no need to scan further.
        if (parseErrors > 0 || contractErrors > 0 || usageContractErrors > 0) break;
        if (parsedLines > 0 && compactionObserved) break;
      }

      const recordTypeCounts = {};
      for (const known of KNOWN_ROLLOUT_TYPES) {
        if (countsMap[known] > 0) recordTypeCounts[known] = countsMap[known];
      }

      const coverage = {
        rolloutsSampled,
        compactionObserved,
        usagePayloadObserved,
      };

      if (parseErrors > 0 || contractErrors > 0 || usageContractErrors > 0) {
        checks.rolloutTail = {
          status: "BROKEN",
          present: true,
          sizeBytes: totalSizeBytes,
          sampledBytes: totalSampledBytes,
          parsedLines,
          parseErrors,
          contractErrors,
          usageContractErrors,
          unknownCount,
          skippedIncompleteTrailingLine,
          compactionObserved,
          coverage,
          recordTypeCounts,
        };
        recordBroken(
          "codex.rollout_contract",
          "Inspect Codex rollout JSONL parsing changes against gateway/adapters/codex/telemetry-records.mjs"
        );
      } else if (parsedLines === 0) {
        checks.rolloutTail = {
          status: "DEGRADED",
          present: true,
          sizeBytes: totalSizeBytes,
          sampledBytes: totalSampledBytes,
          parsedLines: 0,
          unknownCount: 0,
          skippedIncompleteTrailingLine,
          compactionObserved: false,
          coverage,
          recordTypeCounts,
        };
        missingEvidence.push("recent codex rollout tails have no complete JSONL records");
        degradedLayers.push("codex.rollout_empty");
      } else {
        // Valid JSONL contract holds -> PASS; expose compactionObserved as explicit coverage metadata.
        checks.rolloutTail = {
          status: "PASS",
          present: true,
          sizeBytes: totalSizeBytes,
          sampledBytes: totalSampledBytes,
          parsedLines,
          unknownCount,
          skippedIncompleteTrailingLine,
          compactionObserved,
          coverage,
          recordTypeCounts,
        };
      }
    } catch (error) {
      checks.rolloutTail = {
        status: "BROKEN",
        present: true,
        errorKind: error?.code ?? error?.name ?? "read_error",
      };
      recordBroken("codex.rollout_read", "Check read permissions and format of Codex rollout JSONL");
    }
  }

  // 3. Read-only Codex Desktop Bridge check (NEVER writes .verified; verifies listener PID before sending token!)
  const bridgeCfg = rawConfig?.codexNativeDesktop;
  if (!bridgeCfg) {
    checks.desktopBridge = { status: "SKIPPED", configured: false };
  } else {
    const controlFile = bridgeCfg.controlFile;
    const tokenFile = bridgeCfg.tokenFile;
    if (typeof controlFile !== "string" || !isAbsolute(controlFile) || typeof tokenFile !== "string" || !isAbsolute(tokenFile)) {
      checks.desktopBridge = { status: "BROKEN", configured: true };
      recordBroken("codex.desktop_config", "Configure absolute controlFile and tokenFile for codexNativeDesktop");
    } else {
      let binding = null;
      let bindingBroken = false;
      let missingPid = false;
      for (const candidate of [controlFile, controlFile + ".verified"]) {
        if (!existsSync(candidate)) continue;
        let parsed;
        try {
          parsed = JSON.parse((await readFile(candidate, "utf8")).replace(/^\uFEFF/, ""));
        } catch {
          bindingBroken = true;
          break;
        }
        if (!parsed || typeof parsed !== "object" || !Number.isInteger(parsed.port) || parsed.port < 1 || parsed.port > 65535) {
          bindingBroken = true;
          break;
        }
        const hasPid = Number.isSafeInteger(parsed.pid) && parsed.pid > 0;
        const hasNativePid = Number.isSafeInteger(parsed.nativePid) && parsed.nativePid > 0;
        if (!hasPid && !hasNativePid) {
          missingPid = true;
          continue;
        }
        const pidOk = !hasPid || processAliveFn(parsed.pid);
        const nativeOk = !hasNativePid || processAliveFn(parsed.nativePid);
        if (pidOk && nativeOk) {
          binding = parsed;
          break;
        }
      }

      if (bindingBroken) {
        checks.desktopBridge = { status: "BROKEN", configured: true };
        recordBroken("codex.desktop_control_file", "Inspect corrupt Codex desktop bridge-ready JSON registration");
      } else if (!binding) {
        checks.desktopBridge = {
          status: "DEGRADED",
          configured: true,
          online: false,
          ...(missingPid ? { reason: "missing_listener_pid" } : {}),
        };
        missingEvidence.push(missingPid ? "codex desktop bridge registration missing listener pid" : "codex desktop native bridge is offline");
        degradedLayers.push(missingPid ? "codex.desktop_listener_unverified" : "codex.desktop_offline");
      } else if (!existsSync(tokenFile)) {
        checks.desktopBridge = { status: "DEGRADED", configured: true, online: false };
        missingEvidence.push("codex desktop bridge token file missing");
        degradedLayers.push("codex.desktop_offline");
      } else {
        const verifier = verifyListenerPidFn ?? createListenerVerifier({ deadlineAt });
        const expectedPids = [binding.pid, binding.nativePid].filter((p) => Number.isSafeInteger(p) && p > 0);
        const listenerCheck = await verifier(binding.port, expectedPids);
        if (!listenerCheck.verified) {
          checks.desktopBridge = {
            status: "DEGRADED",
            configured: true,
            online: false,
            reason: listenerCheck.reason ?? "listener_identity_unverified",
          };
          missingEvidence.push(`codex desktop bridge credentialed probe skipped (${listenerCheck.reason ?? "listener_identity_unverified"})`);
          degradedLayers.push("codex.desktop_listener_unverified");
        } else {
          let probeToken = "";
          try {
            probeToken = (await readFile(tokenFile, "utf8")).trim();
          } catch {
            probeToken = "";
          }
          if (!/^[a-f0-9]{64}$/.test(probeToken)) {
            checks.desktopBridge = { status: "BROKEN", configured: true };
            recordBroken("codex.desktop_token_file", "Repair Codex desktop bridge token file format");
          } else {
            try {
              const res = await requestLoopbackJson(`http://127.0.0.1:${binding.port}/status`, {
                method: "GET",
                headers: { "X-Pocket-Probe": probeToken },
                timeoutMs,
                maxBytes,
                deadlineAt,
                fetchImpl,
              });
              if (!res.ok) {
                checks.desktopBridge = { status: "BROKEN", configured: true, httpStatus: res.status };
                recordBroken("codex.desktop_status_http", `Codex desktop bridge /status returned HTTP ${res.status}`);
              } else {
                const data = res.jsonError ? null : res.json;
                if (!data || typeof data !== "object" || Array.isArray(data) || typeof data.initialized !== "boolean") {
                  checks.desktopBridge = { status: "BROKEN", configured: true };
                  recordBroken("codex.desktop_status_contract", "Codex desktop bridge /status returned unexpected schema");
                } else {
                  const contractErrors = [];
                  if (data.commandPackAbi !== undefined && !Number.isInteger(data.commandPackAbi)) {
                    contractErrors.push("commandPackAbi");
                  }
                  const safePackRevision = data.commandPackRevision !== undefined
                    ? sanitizeVersion(String(data.commandPackRevision))
                    : null;
                  if (data.commandPackRevision !== undefined && !safePackRevision) {
                    contractErrors.push("commandPackRevision");
                  }
                  if (data.commandCatalog !== undefined && !Array.isArray(data.commandCatalog)) {
                    contractErrors.push("commandCatalog");
                  }
                  if (data.permissionSettingsVersion !== undefined && !Number.isInteger(data.permissionSettingsVersion)) {
                    contractErrors.push("permissionSettingsVersion");
                  }
                  if (data.goalCommandVersion !== undefined && !Number.isInteger(data.goalCommandVersion)) {
                    contractErrors.push("goalCommandVersion");
                  }

                  const capabilities = {
                    initialized: data.initialized,
                    canCreate: data.canCreate === true,
                    canArchive: data.canArchive === true,
                    canInterrupt: data.canInterrupt === true,
                    canAnswerPending: data.canAnswerPending === true,
                    canCompact: data.canCompact === true,
                    canResumeThread: data.canResumeThread === true,
                  };
                  const contractFields = {
                    commandPackPresent: data.commandPackRevision !== undefined || data.commandPackAbi !== undefined,
                    commandPackAbi: Number.isInteger(data.commandPackAbi) ? data.commandPackAbi : null,
                    commandPackRevision: safePackRevision,
                    commandCatalogCount: Array.isArray(data.commandCatalog) ? data.commandCatalog.length : null,
                    permissionSettingsVersion: Number.isInteger(data.permissionSettingsVersion)
                      ? data.permissionSettingsVersion
                      : null,
                    goalCommandVersion: Number.isInteger(data.goalCommandVersion) ? data.goalCommandVersion : null,
                  };
                  interruptTurn.bridgeCanInterrupt = capabilities.canInterrupt;

                  if (contractErrors.length > 0) {
                    checks.desktopBridge = {
                      status: "BROKEN",
                      configured: true,
                      online: true,
                      capabilities,
                      contractFields,
                      invalidFields: contractErrors,
                    };
                    recordBroken(
                      "codex.desktop_status_contract",
                      `Codex desktop bridge /status has invalid contract fields: ${contractErrors.join(", ")}`
                    );
                  } else if (!data.initialized) {
                    checks.desktopBridge = {
                      status: "DEGRADED",
                      configured: true,
                      online: true,
                      capabilities,
                      contractFields,
                    };
                    missingEvidence.push("codex desktop bridge connected but not initialized");
                    degradedLayers.push("codex.desktop_uninitialized");
                  } else {
                    checks.desktopBridge = {
                      status: "PASS",
                      configured: true,
                      online: true,
                      capabilities,
                      contractFields,
                    };
                  }
                }
              }
            } catch (error) {
              const timedOut = error?.name === "AbortError" || error?.name === "TimeoutError" || error?.code === "ETIMEDOUT";
              checks.desktopBridge = {
                status: "DEGRADED",
                configured: true,
                online: false,
                errorKind: timedOut ? "timeout" : (error?.code ?? error?.name ?? "network_error"),
              };
              missingEvidence.push(timedOut ? "codex desktop bridge /status timed out" : "codex desktop bridge /status unreachable");
              degradedLayers.push("codex.desktop_offline");
            }
          }
        }
      }
    }
  }

  const checkStatuses = Object.values(checks).map((item) => item.status);
  const status = aggregateStatus(checkStatuses);
  return {
    id: "codex",
    status,
    ...(status === "DEGRADED" ? { degradedTo: degradedLayers[0] ?? "codex.partial_read_only", missingEvidence } : {}),
    ...(status === "BROKEN" ? { brokenLayer, action, ...(missingEvidence.length ? { missingEvidence } : {}) } : {}),
    interruptTurn,
    checks,
  };
}
