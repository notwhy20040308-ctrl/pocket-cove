export const codexNoticeTool = "send_message_to_user_async";
export const codexNoticePrefix = "codex-notice-";

function readJson(raw, limit) {
  if (typeof raw !== "string" || raw.length > limit) return;
  try { return JSON.parse(raw); } catch {}
}

export function acceptedNoticeReceipt(item) {
  return readJson(item.output, 256)?.accepted === true;
}

export function codexNoticeText(item) {
  if (item?.name !== codexNoticeTool) return;
  const text = readJson(item.arguments ?? item.input, 65536)?.message;
  if (typeof text === "string" && text.trim()) return text;
}
