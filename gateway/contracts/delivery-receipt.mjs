export const legacyDeliveryOwnerUnavailable = "CODEX_OWNER_UNAVAILABLE";

// Keep native identifiers and the legacy mobile aliases alongside the canonical fields.
export function normalizeDeliveryReceipt(receipt) {
  if (!receipt) return receipt;
  const state = receipt.receiptState ?? receipt.state;
  const reference = receipt.nativeRef ?? receipt.ticket;
  return {
    ...receipt,
    ...(typeof state === "string" && state ? { receiptState: state, state: receipt.state ?? state } : {}),
    ...(typeof reference === "string" && reference
      ? { nativeRef: reference, ticket: receipt.ticket ?? reference } : {}),
  };
}
