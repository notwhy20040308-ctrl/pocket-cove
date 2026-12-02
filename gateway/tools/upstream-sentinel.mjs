import { existsSync } from "node:fs";
import { readFile } from "node:fs/promises";
import { homedir } from "node:os";
import { resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { probeAntigravity } from "./sentinel/antigravity-probe.mjs";
import { probeCodex } from "./sentinel/codex-probe.mjs";
import { createListenerVerifier, probeGateway } from "./sentinel/gateway-probe.mjs";
import { buildReport, formatHumanReport } from "./sentinel/report.mjs";

const DEFAULT_TIMEOUT_MS = 3000;
const DEFAULT_TOTAL_DEADLINE_MS = 15_000;
const VALID_PLATFORMS = new Set(["codex", "antigravity", "all"]);

export function defaultGatewayConfigPath() {
  if (process.env.AGENT_POCKET_CONFIG) return resolve(process.env.AGENT_POCKET_CONFIG);
  const envData = process.env.AGENT_POCKET_DATA_DIR?.trim();
  if (envData) {
    const envCfg = resolve(envData, "gateway.json");
    if (existsSync(envCfg)) return envCfg;
  }
  if (process.platform === "win32") {
    for (const legacy of [join(homedir(), ".agent-pocket", "gateway.json"), join(homedir(), ".agent-pocket", "gateway.json")]) {
      if (existsSync(legacy)) return legacy;
    }
  }
  return resolve(homedir(), ".agent-pocket", "gateway.json");
}

export function parseArgs(argv) {
  const options = {
    json: false,
    config: null,
    timeoutMs: DEFAULT_TIMEOUT_MS,
    totalDeadlineMs: DEFAULT_TOTAL_DEADLINE_MS,
    platform: "all",
    help: false,
  };

  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (arg === "--sentinel") {
      // Allow START.cmd --sentinel to forward %* directly.
      continue;
    }
    if (arg === "--json") {
      options.json = true;
    } else if (arg === "--help" || arg === "-h") {
      options.help = true;
    } else if (arg === "--config") {
      const value = argv[++i];
      if (!value) throw new Error("--config requires a file path");
      options.config = resolve(value);
    } else if (arg.startsWith("--config=")) {
      const value = arg.slice("--config=".length);
      if (!value) throw new Error("--config requires a file path");
      options.config = resolve(value);
    } else if (arg === "--timeout-ms") {
      const value = Number(argv[++i]);
      if (!Number.isInteger(value) || value < 50 || value > 60_000) {
        throw new Error("--timeout-ms must be an integer between 50 and 60000");
      }
      options.timeoutMs = value;
    } else if (arg.startsWith("--timeout-ms=")) {
      const value = Number(arg.slice("--timeout-ms=".length));
      if (!Number.isInteger(value) || value < 50 || value > 60_000) {
        throw new Error("--timeout-ms must be an integer between 50 and 60000");
      }
      options.timeoutMs = value;
    } else if (arg === "--deadline-ms" || arg === "--total-timeout-ms") {
      const value = Number(argv[++i]);
      if (!Number.isInteger(value) || value < 100 || value > 120_000) {
        throw new Error("--deadline-ms must be an integer between 100 and 120000");
      }
      options.totalDeadlineMs = value;
    } else if (arg.startsWith("--deadline-ms=")) {
      const value = Number(arg.slice("--deadline-ms=".length));
      if (!Number.isInteger(value) || value < 100 || value > 120_000) {
        throw new Error("--deadline-ms must be an integer between 100 and 120000");
      }
      options.totalDeadlineMs = value;
    } else if (arg === "--platform") {
      const value = (argv[++i] ?? "").toLowerCase();
      if (!VALID_PLATFORMS.has(value)) {
        throw new Error("--platform must be one of: codex, antigravity, all");
      }
      options.platform = value;
    } else if (arg.startsWith("--platform=")) {
      const value = arg.slice("--platform=".length).toLowerCase();
      if (!VALID_PLATFORMS.has(value)) {
        throw new Error("--platform must be one of: codex, antigravity, all");
      }
      options.platform = value;
    } else {
      throw new Error(`Unknown option: ${arg}`);
    }
  }
  return options;
}

export async function runSentinel({
  configPath,
  rawConfig,
  codexHome,
  timeoutMs = DEFAULT_TIMEOUT_MS,
  totalDeadlineMs = DEFAULT_TOTAL_DEADLINE_MS,
  platform = "all",
  fetchImpl,
  processAliveFn,
  verifyListenerPidFn,
} = {}) {
  let loadedConfig = rawConfig;
  let configFound = Boolean(rawConfig);

  if (loadedConfig === undefined) {
    const targetPath = configPath ? resolve(configPath) : defaultGatewayConfigPath();
    if (existsSync(targetPath)) {
      configFound = true;
      try {
        loadedConfig = JSON.parse((await readFile(targetPath, "utf8")).replace(/^\uFEFF/, ""));
      } catch {
        return buildReport({
          configFound: true,
          timeoutMs,
          totalDeadlineMs,
          platformFilter: platform,
          gateway: {
            status: "BROKEN",
            brokenLayer: "gateway.config_json",
            action: "Fix JSON syntax in gateway.json",
            sessionWritesHeld: null,
            checks: { configJson: "BROKEN" },
          },
          platforms: [],
        });
      }
    } else if (configPath) {
      return buildReport({
        configFound: false,
        timeoutMs,
        totalDeadlineMs,
        platformFilter: platform,
        gateway: {
          status: "BROKEN",
          brokenLayer: "gateway.config_missing",
          action: "Verify the path passed to --config exists",
          sessionWritesHeld: null,
          checks: { configFile: "BROKEN" },
        },
        platforms: [],
      });
    } else {
      loadedConfig = null;
    }
  }

  const deadlineAt = Date.now() + totalDeadlineMs;
  const sharedListenerVerifier = verifyListenerPidFn ?? createListenerVerifier({ deadlineAt });

  const gatewayPromise = probeGateway({
    rawConfig: loadedConfig,
    timeoutMs,
    deadlineAt,
    fetchImpl,
  });
  const platformPromises = [];

  if (platform === "all" || platform === "codex") {
    platformPromises.push(probeCodex({
      rawConfig: loadedConfig ?? {},
      codexHome,
      timeoutMs,
      deadlineAt,
      fetchImpl,
      verifyListenerPidFn: sharedListenerVerifier,
      ...(processAliveFn ? { processAliveFn } : {}),
    }));
  }
  if (platform === "all" || platform === "antigravity") {
    platformPromises.push(probeAntigravity({
      rawConfig: loadedConfig ?? {},
      timeoutMs,
      deadlineAt,
      fetchImpl,
      verifyListenerPidFn: sharedListenerVerifier,
      ...(processAliveFn ? { processAliveFn } : {}),
    }));
  }

  const [gateway, ...platforms] = await Promise.all([gatewayPromise, ...platformPromises]);

  return buildReport({
    configFound,
    timeoutMs,
    totalDeadlineMs,
    platformFilter: platform,
    gateway,
    platforms,
  });
}

async function main() {
  let options;
  try {
    options = parseArgs(process.argv.slice(2));
  } catch (error) {
    console.error(`upstream-sentinel error: ${error.message}`);
    process.exit(1);
  }

  if (options.help) {
    console.log(
      "Usage: node gateway/tools/upstream-sentinel.mjs [--json] [--config <path>] [--timeout-ms <ms>] [--deadline-ms <ms>] [--platform <codex|antigravity|all>]"
    );
    process.exit(0);
  }

  const report = await runSentinel({
    configPath: options.config,
    timeoutMs: options.timeoutMs,
    totalDeadlineMs: options.totalDeadlineMs,
    platform: options.platform,
  });

  if (options.json) {
    console.log(JSON.stringify(report, null, 2));
  } else {
    console.log(formatHumanReport(report));
  }
  process.exit(report.exitCode);
}

const isMain = process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url));
if (isMain) {
  await main();
}
