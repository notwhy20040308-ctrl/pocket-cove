import { safeDisplay } from "./rich-text.mjs";

// Adapter spans refer to the native text. The mobile renderer assigns final UTF-16 offsets
// after projecting the surrounding prose, links and image captions.
export function* referencedNodes(text, refs, projectText, hidden) {
  let pos = 0;
  for (const ref of refs ?? []) {
    if (!Number.isSafeInteger(ref?.start) || !Number.isSafeInteger(ref.end) ||
        ref.start < pos || ref.end <= ref.start || ref.end > text.length ||
        !/^[a-z][a-z0-9_-]*:[A-Za-z0-9_-][A-Za-z0-9_.-]{0,159}$/.test(ref.sessionId) ||
        typeof ref.label !== "string" || !ref.label.trim() || hidden?.has(ref.sessionId)) continue;
    if (ref.start > pos) yield* projectText(text.slice(pos, ref.start));
    yield { kind: "session", label: safeDisplay(ref.label), sessionId: ref.sessionId };
    pos = ref.end;
  }
  if (pos < text.length) yield* projectText(text.slice(pos));
}
