export function aiStudioConfig(raw) {
  return { aiStudio: raw.aiStudio ?? raw.aiStudioBridge };
}
