import { queuedStartState } from "../contracts/session-commands.mjs";

export function supportsQueuePromotion({ capabilities, sendModes }) {
  return capabilities.includes("steer") || sendModes.immediate.target === "new_turn";
}

export function projectSendModes(writable, capabilities, status, turnId, {
  immediate = capabilities.includes("steer"), immediateIdle = false, idleQueueStart = false, steerOwnerOffline = false,
  acceptsRunningQueue,
} = {}) {
  const wait = capabilities.includes("send");
  const running = ["running", "streaming", "in_progress"].includes(status);
  const ready = writable && immediate && capabilities.includes("steer") && running && typeof turnId === "string" && turnId.length > 0;
  const idle = queuedStartState(status, turnId) || (!turnId && status === "error" && immediateIdle);
  const queueStart = writable && wait && idle && idleQueueStart;
  const start = writable && wait && idle && (immediate && immediateIdle || queueStart);
  return {
    wait: { wireMode: "queue", supported: wait, available: writable && wait, acceptsRunningQueue,
      ...(writable && wait && running && acceptsRunningQueue ? { queueBehavior: "direct_native" }
        : writable && wait && running && acceptsRunningQueue === false ? { queueBehavior: "wait_turn_end" } : {}),
      ...(!writable ? { reasonCode: "READ_ONLY" } : !wait ? { reasonCode: "UNSUPPORTED" } : {}) },
    immediate: { wireMode: "steer", supported: immediate || queueStart, available: Boolean(ready || start),
      ...(ready ? { expectedTurnId: turnId } : start ? { target: "new_turn" } : {
        reasonCode: !writable ? "READ_ONLY" : !immediate ? "UNSUPPORTED" : ["unknown", "queued"].includes(status) ? "TURN_SYNCING"
          : !running ? "TURN_IDLE" : steerOwnerOffline ? "OWNER_OFFLINE" : "TURN_SYNCING",
      }) },
  };
}
