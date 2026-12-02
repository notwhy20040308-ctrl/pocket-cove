const PLACEHOLDER_KEY_RE = /^(?:replace[-_]?with(?:[-_]?random[-_]?secret)?|change[-_]?me|your[-_]?app[-_]?key|placeholder|example)/i;

export function isSingleRepeatedChar(value) {
  if (typeof value !== "string" || value.length === 0) return false;
  const lower = value.toLowerCase();
  const first = lower[0];
  for (let i = 1; i < lower.length; i++) {
    if (lower[i] !== first) return false;
  }
  return true;
}

export function isPlaceholderAppKey(value) {
  if (typeof value !== "string") return false;
  const trimmed = value.trim();
  if (!trimmed) return false;
  return PLACEHOLDER_KEY_RE.test(trimmed) || isSingleRepeatedChar(trimmed);
}

export function isUsableAppKey(value) {
  if (typeof value !== "string") return false;
  const trimmed = value.trim();
  return trimmed.length >= 16 && !/\s/.test(trimmed) && !isPlaceholderAppKey(trimmed);
}
