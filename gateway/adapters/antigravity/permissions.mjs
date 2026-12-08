import { randomUUID } from "node:crypto";
import { mkdirSync, readFileSync, renameSync, rmSync, writeFileSync } from "node:fs";
import { homedir } from "node:os";
import { dirname, join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { HttpError, sha } from "../../shared/common.mjs";
import { field, wire } from "./sqlite-fallback.mjs";

export const terminalAutoExecutions = Object.freeze(["off", "auto", "sandbox", "eager"]);
export const artifactReviewModes = Object.freeze(["always", "auto", "turbo"]);
export const antigravityPermissionOptions = Object.freeze({
  terminalAutoExecution: terminalAutoExecutions,
  artifactReviewMode: artifactReviewModes,
});

const terminalFromProto = Object.freeze({ 1: "off", 2: "auto", 3: "eager", 4: "sandbox" });
const terminalToProto = Object.freeze({ off: 1, auto: 2, eager: 3, sandbox: 4 });
const artifactFromProto = Object.freeze({ 1: "always", 2: "turbo", 3: "auto" });
const artifactToProto = Object.freeze({ always: 1, turbo: 2, auto: 3 });

const agentPreferencesKey = "antigravityUnifiedStateSync.agentPreferences";
const overrideStoreKey = "antigravityUnifiedStateSync.overrideStore";
const terminalSentinel = "terminalAutoExecutionPolicySentinelKey";
const artifactSentinel = "artifactReviewPolicySentinelKey";
const nonWorkspaceSentinel = "allowAgentAccessNonWorkspaceFilesSentinelKey";
const gitignoreSentinel = "allowCascadeAccessGitignoreFilesSentinelKey";
const secureModeSentinel = "secureModeEnabledSentinelKey";

const patchFields = new Set([
  "operationId",
  "expectedRevision",
  "terminalAutoExecution",
  "artifactReviewMode",
  "followIde",
]);

const defaultIdeBaseline = Object.freeze({
  terminalAutoExecution: "off",
  artifactReviewMode: "always",
  secureMode: false,
  allowNonWorkspaceFiles: false,
  allowGitignoreFiles: false,
});

export function antigravityPermissionMode(terminalAutoExecution, artifactReviewMode) {
  if (!terminalAutoExecutions.includes(terminalAutoExecution) || !artifactReviewModes.includes(artifactReviewMode)) return null;
  if (terminalAutoExecution === "off") return artifactReviewMode === "always" ? "readonly" : "approval";
  if (terminalAutoExecution === "auto") return "approval";
  if (terminalAutoExecution === "sandbox") return "workspace";
  if (terminalAutoExecution === "eager") return "full";
  return null;
}

export function decodeUnifiedTopic(base64Value) {
  const entries = new Map();
  if (typeof base64Value !== "string" || !base64Value.trim()) return entries;
  try {
    const raw = Buffer.from(base64Value, "base64");
    for (const [id, entry] of wire(raw)) {
      if (id !== 1 || !(entry instanceof Uint8Array)) continue;
      try {
        const keyBytes = field(entry, 1);
        const rowBytes = field(entry, 2);
        if (!(keyBytes instanceof Uint8Array) || !(rowBytes instanceof Uint8Array)) continue;
        const valueBytes = field(rowBytes, 1);
        if (!(valueBytes instanceof Uint8Array)) continue;
        const key = Buffer.from(keyBytes).toString("utf8");
        const encoded = Buffer.from(valueBytes).toString("utf8");
        entries.set(key, Buffer.from(encoded, "base64"));
      } catch {
        // Ignore a single malformed topic entry without dropping the rest.
      }
    }
  } catch {
    return entries;
  }
  return entries;
}

function sentinelEnum(buffer) {
  if (!buffer?.length) return undefined;
  try {
    const raw = field(buffer, 2);
    return typeof raw === "bigint" && raw <= BigInt(Number.MAX_SAFE_INTEGER) ? Number(raw) : undefined;
  } catch {
    return undefined;
  }
}

function sentinelBool(buffer) {
  if (!buffer?.length) return undefined;
  try {
    const raw = field(buffer, 1);
    return typeof raw === "bigint" ? raw !== 0n : undefined;
  } catch {
    return undefined;
  }
}

export function decodeIdePreferences({ agentPreferences, overrideStore } = {}) {
  const prefs = decodeUnifiedTopic(agentPreferences);
  const overrides = decodeUnifiedTopic(overrideStore);
  const rawTerminal = sentinelEnum(prefs.get(terminalSentinel));
  const rawArtifact = sentinelEnum(prefs.get(artifactSentinel));
  const unknownTerminal = rawTerminal !== undefined && !Object.hasOwn(terminalFromProto, rawTerminal);
  const unknownArtifact = rawArtifact !== undefined && !Object.hasOwn(artifactFromProto, rawArtifact);
  return {
    terminalAutoExecution: rawTerminal === undefined ? defaultIdeBaseline.terminalAutoExecution
      : (terminalFromProto[rawTerminal] ?? "unknown"),
    artifactReviewMode: rawArtifact === undefined ? defaultIdeBaseline.artifactReviewMode
      : (artifactFromProto[rawArtifact] ?? "unknown"),
    secureMode: sentinelBool(overrides.get(secureModeSentinel)) ?? defaultIdeBaseline.secureMode,
    allowNonWorkspaceFiles: sentinelBool(prefs.get(nonWorkspaceSentinel)) ?? defaultIdeBaseline.allowNonWorkspaceFiles,
    allowGitignoreFiles: sentinelBool(prefs.get(gitignoreSentinel)) ?? defaultIdeBaseline.allowGitignoreFiles,
    ...((unknownTerminal || unknownArtifact) ? { unknownBaseline: true } : {}),
  };
}

export function defaultAntigravityStateDbPath() {
  if (process.platform === "win32") {
    const base = process.env.APPDATA || join(homedir(), "AppData", "Roaming");
    return join(base, "Antigravity IDE", "User", "globalStorage", "state.vscdb");
  }
  if (process.platform === "darwin") {
    return join(homedir(), "Library", "Application Support", "Antigravity IDE", "User", "globalStorage", "state.vscdb");
  }
  return join(process.env.XDG_CONFIG_HOME || join(homedir(), ".config"), "Antigravity IDE", "User", "globalStorage", "state.vscdb");
}

export function readIdeBaseline(dbPath) {
  if (!dbPath) return { ...defaultIdeBaseline };
  let db;
  try {
    db = new DatabaseSync(dbPath, { readOnly: true });
    db.exec("PRAGMA busy_timeout=50");
    const rows = db.prepare("SELECT key, value FROM ItemTable WHERE key IN (?, ?)").all(agentPreferencesKey, overrideStoreKey);
    const byKey = Object.fromEntries(rows.map(row => [row.key, row.value]));
    return decodeIdePreferences({
      agentPreferences: byKey[agentPreferencesKey],
      overrideStore: byKey[overrideStoreKey],
    });
  } catch {
    return { ...defaultIdeBaseline };
  } finally {
    try { db?.close(); } catch { /* ignore close error */ }
  }
}

function validOpId(value) {
  return typeof value === "string" &&
    (/^[A-Za-z0-9_-]{1,128}$/.test(value) || /^[A-Za-z0-9._:-]{8,128}$/.test(value));
}

export function parseAntigravityPermissionPatch(input) {
  const invalid = () => new HttpError(422, "INVALID_PERMISSIONS", "请选择有效的 Antigravity 权限并附上版本和操作编号");
  if (!input || typeof input !== "object" || Array.isArray(input)) throw invalid();
  if (Object.keys(input).some(key => !patchFields.has(key))) throw invalid();
  const { expectedRevision, operationId, terminalAutoExecution, artifactReviewMode, followIde } = input;
  if (typeof expectedRevision !== "string" || !/^[a-f0-9]{32}$/.test(expectedRevision) || !validOpId(operationId)) {
    throw invalid();
  }
  if (followIde !== undefined && typeof followIde !== "boolean") throw invalid();
  if (followIde === true) {
    if (terminalAutoExecution !== undefined || artifactReviewMode !== undefined) throw invalid();
    return { expectedRevision, operationId, followIde: true };
  }
  if (terminalAutoExecution === undefined && artifactReviewMode === undefined) throw invalid();
  if (terminalAutoExecution !== undefined && !terminalAutoExecutions.includes(terminalAutoExecution)) throw invalid();
  if (artifactReviewMode !== undefined && !artifactReviewModes.includes(artifactReviewMode)) throw invalid();
  return {
    expectedRevision,
    operationId,
    ...(terminalAutoExecution !== undefined && { terminalAutoExecution }),
    ...(artifactReviewMode !== undefined && { artifactReviewMode }),
  };
}

export function buildAntigravityToolConfig(terminalAutoExecution, artifactReviewMode) {
  const autoExecutionPolicy = terminalToProto[terminalAutoExecution];
  const reviewMode = artifactToProto[artifactReviewMode];
  if (!autoExecutionPolicy || !reviewMode) return undefined;
  return {
    runCommand: {
      autoCommandConfig: {
        autoExecutionPolicy,
      },
    },
    notifyUser: {
      artifactReviewMode: reviewMode,
    },
  };
}

export function antigravityPermissions(config = {}) {
  const overrideFile = config.stateDir ? join(config.stateDir, "antigravity-permissions.json") : undefined;
  const stateDbPath = config.antigravityStateDb === null || config.antigravityStateDb === ""
    ? undefined
    : (config.antigravityStateDb ?? defaultAntigravityStateDbPath());

  function readOverride() {
    if (!overrideFile) return null;
    try {
      const parsed = JSON.parse(readFileSync(overrideFile, "utf8").replace(/^\uFEFF/, ""));
      if (parsed && typeof parsed === "object" &&
        terminalAutoExecutions.includes(parsed.terminalAutoExecution) &&
        artifactReviewModes.includes(parsed.artifactReviewMode)) {
        return {
          terminalAutoExecution: parsed.terminalAutoExecution,
          artifactReviewMode: parsed.artifactReviewMode,
        };
      }
    } catch {
      return null;
    }
    return null;
  }

  function writeOverride({ terminalAutoExecution, artifactReviewMode }) {
    if (!overrideFile) return;
    mkdirSync(dirname(overrideFile), { recursive: true });
    const temp = overrideFile + "." + process.pid + "." + randomUUID() + ".tmp";
    const payload = {
      schemaVersion: 1,
      terminalAutoExecution,
      artifactReviewMode,
      updatedAt: new Date().toISOString(),
    };
    writeFileSync(temp, JSON.stringify(payload, null, 2) + "\n", "utf8");
    renameSync(temp, overrideFile);
  }

  function clearOverride() {
    if (!overrideFile) return;
    rmSync(overrideFile, { force: true });
  }

  function buildView() {
    const ideBaseline = readIdeBaseline(stateDbPath);
    const override = readOverride();
    const source = override ? "gateway_global" : "ide_global";
    const terminalAutoExecution = override ? override.terminalAutoExecution : ideBaseline.terminalAutoExecution;
    const artifactReviewMode = override ? override.artifactReviewMode : ideBaseline.artifactReviewMode;
    const permissionMode = antigravityPermissionMode(terminalAutoExecution, artifactReviewMode);
    const revision = sha(JSON.stringify([
      "antigravity-permissions-v1",
      source,
      terminalAutoExecution,
      artifactReviewMode,
      ideBaseline.terminalAutoExecution,
      ideBaseline.artifactReviewMode,
      ideBaseline.secureMode,
      ideBaseline.allowNonWorkspaceFiles,
      ideBaseline.allowGitignoreFiles,
    ])).slice(0, 32);
    const reason = config.holdSessionWrites ? "SESSION_WRITES_HELD" : null;
    return {
      scope: "platform",
      platform: "antigravity",
      terminalAutoExecution,
      artifactReviewMode,
      permissionMode,
      options: antigravityPermissionOptions,
      writable: reason === null,
      effective: "next_turn",
      revision,
      source,
      ideBaseline,
      reason,
    };
  }

  async function read() {
    return buildView();
  }

  async function write(_id, patch) {
    if (config.holdSessionWrites) {
      throw new HttpError(503, "SESSION_WRITES_HELD", "正在切换网关，原回执可继续查看");
    }
    const before = buildView();
    if (patch.expectedRevision !== before.revision) {
      throw new HttpError(409, "PERMISSIONS_CHANGED", "Antigravity 权限配置已变更，请刷新后重试");
    }
    if (patch.followIde === true) {
      if (before.source !== "ide_global") clearOverride();
      return buildView();
    }
    const nextTerminal = patch.terminalAutoExecution ?? before.terminalAutoExecution;
    const nextArtifact = patch.artifactReviewMode ?? before.artifactReviewMode;
    if (!terminalAutoExecutions.includes(nextTerminal) || !artifactReviewModes.includes(nextArtifact)) {
      throw new HttpError(422, "INVALID_PERMISSIONS", "当前 IDE 权限值不受支持，请同时明确指定终端执行和审查模式");
    }
    if (before.source !== "gateway_global" ||
      nextTerminal !== before.terminalAutoExecution ||
      nextArtifact !== before.artifactReviewMode) {
      writeOverride({ terminalAutoExecution: nextTerminal, artifactReviewMode: nextArtifact });
    }
    return buildView();
  }

  function toolConfig() {
    const override = readOverride();
    if (!override) return undefined;
    return buildAntigravityToolConfig(override.terminalAutoExecution, override.artifactReviewMode);
  }

  function telemetryEnvironment() {
    const view = buildView();
    return {
      permission: view.permissionMode,
      permissionSource: view.source,
      permissionEffective: view.effective,
      permissionScope: view.scope,
      terminalAutoExecution: view.terminalAutoExecution,
      artifactReviewMode: view.artifactReviewMode,
    };
  }

  return {
    scope: "platform",
    parsePatch: parseAntigravityPermissionPatch,
    read,
    write,
    toolConfig,
    telemetryEnvironment,
  };
}
