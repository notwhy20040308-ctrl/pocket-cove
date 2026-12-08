import { FirstMessage } from "./session-commands.mjs";

export function sessionActionSemantics(policy) {
  return {
    createPolicySupported: policy.createPolicySupported === true,
    requiresInitialMessage: policy.requiresInitialMessage ?? (policy.firstMessage === FirstMessage.INLINE),
    archiveMode: policy.archiveMode ?? "hidden_local",
  };
}

export function platformDescriptor(platform, accountRef = null) {
  const policy = platform.capabilities;
  const quotaModel = policy.quotaModel ?? "none";
  return {
    platformMeta: { displayName: platform.label, ...sessionActionSemantics(policy), quotaModel },
    accountQuota: { quotaModel, accountRef },
  };
}
