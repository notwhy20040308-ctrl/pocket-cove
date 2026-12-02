import { homedir } from "node:os";
import { isAbsolute, join } from "node:path";

export function antigravityConfig(raw, bridge) {
  const brain = raw.antigravityBrain ?? join(homedir(), ".gemini/antigravity/brain");
  if (typeof brain !== "string" || !isAbsolute(brain)) throw new Error("Configure antigravityBrain as an absolute path");
  return {
    antigravityBrain: brain,
    antigravityStateDb: raw.antigravityStateDb,
    antigravityUsageSnapshot: raw.antigravityUsageSnapshot,
    antigravityTelemetryCache: raw.antigravityTelemetryCache,
    antigravityBridge: bridge(raw.antigravityBridge),
    antigravityAgentApi: raw.antigravityAgentApi
      ? { ...raw.antigravityAgentApi, geminiHome: join(homedir(), ".gemini"), sessions: new Set(raw.antigravityAgentApi.sessions ?? []) }
      : undefined,
  };
}
