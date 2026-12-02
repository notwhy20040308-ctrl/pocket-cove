import { parameterCapabilities } from "../../contracts/session-parameters.mjs";
import { FirstMessage } from "../../contracts/session-commands.mjs";
import { unsupportedPending } from "../../contracts/pending-interactions.mjs";
import { antigravityTrajectorySource } from "./trajectory-source.mjs";
import { antigravityAdapter } from "./adapter.mjs";
import { antigravityAccount } from "./account.mjs";
import { createAntigravityUsage } from "./usage.mjs";
import { antigravityTelemetry } from "./telemetry.mjs";

const scopedId = /^[A-Za-z0-9_-]{1,128}$/;
export const antigravityPlatform = {
  id: "antigravity", label: "Antigravity", sessionIdPattern: /^[A-Za-z0-9_-][A-Za-z0-9_.-]{0,159}$/,
  sessionScopes: { attachments: scopedId, configuration: scopedId, workChanges: scopedId, workEvidence: /^[A-Za-z0-9_-]{8,128}$/ },
  capabilities: {
    parameterCapabilities: parameterCapabilities.antigravity,
    commentaryInProgress: true,
    canArchive: true, canCreate: true, canSteer: false, canInterrupt: false, supportsModelSwitch: false, firstMessage: FirstMessage.INLINE, attachmentMode: "local_path", supportsWorkChanges: true, modelSettingsScope: "gateway",
    isTransientError: (error) => ["ANTIGRAVITY_BRIDGE_OFFLINE", "ANTIGRAVITY_BRIDGE_AMBIGUOUS"].includes(error?.code),
  },
  telemetry: { supported: true, source: "antigravity.sqlite", inputBasis: "excludes_cache_read" },
  usage: { heatmapMeta: { source: "antigravity.usage_monitor", coverage: "local_measurements", inputBasis: "as_reported" }, recapInputBasis: "as_reported" },
};

export function createAntigravityPlatform(config, { files, hidden, modelProfiles }) {
  const trajectory = antigravityTrajectorySource(config);
  const session = antigravityAdapter(config, files, hidden, modelProfiles, trajectory);
  const account = config.antigravityUsageSnapshot !== null ? antigravityAccount(config.antigravityUsageSnapshot) : null;
  return {
    ...antigravityPlatform, session, pendingInteractions: session.pendingInteractions,
    capabilities: { ...antigravityPlatform.capabilities, canSteer: Boolean(config.antigravityAgentApi),
      pendingInteractions: { ...unsupportedPending,
        approval: { observe: Boolean(session.pendingInteractions), answer: session.pendingInteractions?.writeEnabled === true },
        question: { observe: Boolean(session.pendingInteractions), answer: session.pendingInteractions?.writeEnabled === true } },
      supportsModelSwitch: Boolean(config.antigravityAgentApi),
      ...(config.antigravityAgentApi?.connectionFile || config.antigravityAgentApi?.createIdeVersion
        ? { firstMessage: FirstMessage.AFTER_CREATE } : {}) },
    telemetry: { ...antigravityPlatform.telemetry, read: antigravityTelemetry(config, trajectory, session.activityOwner, session.telemetryFamilies, session.permissions, session.modelLabels) },
    usage: createAntigravityUsage(config, trajectory),
    account: account ? { ref: "antigravity:local", read: () => account.read() } : null,
    close: () => session.close?.(),
  };
}
