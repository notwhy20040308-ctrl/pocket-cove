import { proseLines } from "../../shared/markdown-lines.mjs";
import { cleanTitle } from "../history/session-titles.mjs";

const prefix = '::created-thread{threadId="';
const directive = /^::created-thread\{threadId="([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})"\}[ \t]*$/i;

export function codexSessionReferences(get, titles, publicSession) {
  return async (sourceId, message) => {
    const text = message.text;
    const streaming = message.status === "streaming";
    if (message.role !== "assistant" || message.kind || message.truncated ||
        (message.meta?.phase && message.meta.phase !== "final_answer") ||
        (!streaming && message.status !== "final") || !text.includes("::")) return;
    let names, pendingFrom;
    const refs = [];
    for (const { line, start, protectedLine } of proseLines(text)) {
      if (protectedLine || !line.startsWith("::")) continue;
      const value = line.replace(/\r$/, "");
      if (streaming && start + line.length === text.length &&
          (prefix.startsWith(value) || value.startsWith(prefix) && /^[0-9a-f-]{0,36}(?:"\}?)?[ \t]*$/i.test(value.slice(prefix.length)))) {
        pendingFrom = start;
        break;
      }
      if (!value.startsWith(prefix)) continue;
      const match = directive.exec(value);
      if (!match) continue;
      const id = match[1].toLowerCase();
      if (id === sourceId) continue;
      const target = await get(id).catch(() => undefined);
      if (!target?.file || target.archived) continue;
      names ??= await titles();
      const label = cleanTitle(names.get(id) || target.title, 120) || "新建会话";
      refs.push({ start, end: start + value.length, sessionId: publicSession(id), label });
    }
    if (refs.length || pendingFrom !== undefined) return { refs, pendingFrom };
  };
}
