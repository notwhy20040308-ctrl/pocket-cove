export const legacyDeliveryOwnerUnavailable = "CODEX_OWNER_UNAVAILABLE";

export function classifyDeliveryReceipt(receipt) {
  const state = receipt?.receiptState ?? receipt?.state;
  if (typeof state !== "string" || !state) return {};
  const hasNativeExecution = Boolean(
    receipt.inputId || receipt.turnId || receipt.historyVisibleAt || receipt.reasonCode === "NATIVE_TURN_FAILED",
  );
  const hasNativeAdmission = Boolean(hasNativeExecution || receipt.admissionId);
  if (state === "rejected") {
    if (hasNativeExecution) {
      return { deliveryState: "failed_after_delivery", safeToResend: false, reconcileAction: "inspect_session" };
    }
    if (receipt.reasonCode === "QUEUE_CLEARED" || receipt.queueDisposition === "cancelled") {
      return { deliveryState: "not_delivered", safeToResend: true, reconcileAction: "none" };
    }
    return {
      deliveryState: "not_delivered",
      safeToResend: !hasNativeAdmission,
      reconcileAction: hasNativeAdmission ? "query_operation" : "none",
    };
  }
  if (state === "accepted" || state === "queued") {
    return { deliveryState: "awaiting_echo", safeToResend: false, reconcileAction: "query_operation" };
  }
  if (state === "uncertain") {
    return { deliveryState: "uncertain", safeToResend: false, reconcileAction: "query_operation_or_check" };
  }
  if (state === "applied") {
    return { deliveryState: "delivered", safeToResend: false, reconcileAction: "none" };
  }
  if (state === "completed") {
    return { deliveryState: "completed", safeToResend: false, reconcileAction: "none" };
  }
  return {};
}

// Keep native identifiers and the legacy mobile aliases alongside the canonical fields.
export function normalizeDeliveryReceipt(receipt) {
  if (!receipt) return receipt;
  const state = receipt.receiptState ?? receipt.state;
  const reference = receipt.nativeRef ?? receipt.ticket;
  const classified = classifyDeliveryReceipt({ ...receipt, receiptState: state });
  return {
    ...receipt,
    ...(typeof state === "string" && state ? { receiptState: state, state: receipt.state ?? state } : {}),
    ...(typeof reference === "string" && reference
      ? { nativeRef: reference, ticket: receipt.ticket ?? reference } : {}),
    ...classified,
  };
}
