// Native metadata distinguishes a harness note from an identical user quotation.
export function isInternalGoalInput(record, index) {
  const item = record.payload;
  const parts = item?.content;
  if (item?.role !== "user" || !Array.isArray(parts)) return false;
  const meta = item.internal_chat_message_metadata_passthrough;
  const kinds = meta?.content_item_kinds;
  const kind = kinds?.length === parts.length ? kinds[index] : undefined;
  if (kind === "user.text") return false;
  if (kind === "goal.internal_context") return true;
  const info = meta?.content_item_metadata;
  const harness = info?.length === parts.length && info[index]?.provenance?.type === "harness";
  if (!harness && record.metadata?.client_authored !== false) return false;
  const text = parts[index]?.text;
  return typeof text === "string" && /^\s*<codex_internal_context\s+source=["'](?:goal|user_goal)["']\s*>[\s\S]*<\/codex_internal_context>\s*$/u.test(text);
}
