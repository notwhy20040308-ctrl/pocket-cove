import { clip } from "../../shared/common.mjs";

const titleLimit = 180;

export function cleanTitle(value, limit = titleLimit) {
  if (typeof value !== "string") return "";
  let text = value.trim();
  const request = /^<USER_REQUEST>\s*([\s\S]*?)<\/USER_REQUEST>/i.exec(text);
  if (request) text = request[1].trim();
  if (/^(?:# AGENTS\.md|#+ (?:Files mentioned by the user|Referenced chats)|<ADDITIONAL_METADATA>)/i.test(text)) {
    const prompt = /^#{1,3} (?:My request|User request)\s*:?\s*\n([\s\S]+)/im.exec(text);
    if (!prompt) return "";
    text = prompt[1].trim();
  }
  return clip(text.split(/\r?\n|<ADDITIONAL_METADATA>/i, 1)[0].trim(), limit);
}
