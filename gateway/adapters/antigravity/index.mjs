import { dirname, join } from "node:path";
import { unsupportedPending } from "../../contracts/pending-interactions.mjs";
import { parameterCapabilities } from "../../contracts/session-parameters.mjs";
import { FirstMessage } from "../../contracts/session-commands.mjs";
import { antigravityTrajectorySource } from "./trajectory-source.mjs";
import { antigravityAdapter } from "./adapter.mjs";
import { antigravityAccount } from "./account.mjs";
import { createNativeConnection } from "./native-connection.mjs";
import { createAntigravityUsage } from "./usage.mjs";
import { antigravityTelemetry } from "./telemetry.mjs";
import { linkedSessionReads, namedToolLink, projectToolLinks } from "../history/subagent-call.mjs";

const scopedId = /^[A-Za-z0-9_-]{1,128}$/;
import { antigravityIdentity } from "../../contracts/platform-identities.mjs";

export const antigravityPlatform = {
  ...antigravityIdentity, sessionIdPattern: /^[A-Za-z0-9_-][A-Za-z0-9_.-]{0,159}$/,
  observesTicketlessSteer: true,
  sessionScopes: { attachments: scopedId, configuration: scopedId, workChanges: scopedId, workEvidence: /^[A-Za-z0-9_-]{8,128}$/ },
  capabilities: {
    turnActions: { retryTurn: true, editAndResend: true, rollbackTurn: true, resetSession: "新建会话需要首条消息" },
    requiresInitialMessage: true, quotaModel: "bucketed",
    parameterCapabilities: parameterCapabilities.antigravity,
    commentaryInProgress: true,
    canArchive: true, canCreate: true, canSteer: false, canInterrupt: false, supportsModelSwitch: false, firstMessage: FirstMessage.INLINE, attachmentMode: "local_path", supportsWorkChanges: true, modelSettingsScope: "gateway",
    isTransientError: (error) => ["ANTIGRAVITY_BRIDGE_OFFLINE", "ANTIGRAVITY_BRIDGE_AMBIGUOUS"].includes(error?.code),
  },
  telemetry: { supported: true, supportsTurnUsage: true, source: "antigravity.sqlite", inputBasis: "excludes_cache_read", supportsMainOnly: true },
  usage: { heatmapMeta: { source: "antigravity.usage_monitor", coverage: "local_measurements", inputBasis: "as_reported" }, recapInputBasis: "as_reported" },
};

export function createAntigravityPlatform(config, { files, hidden, modelProfiles }) {
  const trajectory = antigravityTrajectorySource(config);
  const session = antigravityAdapter(config, files, hidden, modelProfiles, trajectory);
  for (const name of linkedSessionReads) {
    const read = session[name].bind(session);
    session[name] = async (...args) => projectToolLinks(await read(...args), link => namedToolLink(link, session.subagentTitle));
  }
  const accountQuotaClient = config.antigravityAgentApi
    ? session.quotaClient
    : (config.antigravityBrain
      ? (() => {
          const fallbackConn = createNativeConnection({ daemonDirectory: join(dirname(config.antigravityBrain), "daemon") });
          return { endpoints: fallbackConn.endpoints, nativeRequest: fallbackConn.nativeRequest };
        })()
      : null);
  const account = config.antigravityUsageSnapshot !== null
    ? antigravityAccount({
        quotaClient: accountQuotaClient,
        ...(typeof config.antigravityUsageSnapshot === "string" ? { snapshotFile: config.antigravityUsageSnapshot } : {}),
      })
    : null;
  const usage = createAntigravityUsage(config, trajectory);
  return {
    ...antigravityPlatform, session, pendingInteractions: session.pendingInteractions,
    capabilities: { ...antigravityPlatform.capabilities, canSteer: Boolean(config.antigravityAgentApi),
      pendingInteractions: { ...unsupportedPending,
        approval: { observe: Boolean(session.pendingInteractions), answer: session.pendingInteractions?.writeEnabled === true },
        question: { observe: Boolean(session.pendingInteractions), answer: session.pendingInteractions?.writeEnabled === true } },
      supportsModelSwitch: Boolean(config.antigravityAgentApi),
      ...(config.antigravityAgentApi?.connectionFile || config.antigravityAgentApi?.createIdeVersion
        ? { firstMessage: FirstMessage.AFTER_CREATE } : {}) },
    telemetry: { ...antigravityPlatform.telemetry, read: antigravityTelemetry(config, trajectory, session.activityOwner, session.telemetryFamilies, session.permissions, session.modelLabels, usage) },
    usage,
    account: account ? { ref: "antigravity:local", read: () => account.read() } : null,
    close() {
      usage.close();
      return session.close?.();
    },
  };
}
