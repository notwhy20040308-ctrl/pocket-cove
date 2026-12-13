import { posix, win32 } from "node:path";
import { needsFullContent } from "./full-transcript.mjs";

const maxUserImages = 16;
const imageExtensions = new Set([".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp"]);
const imageMimes = new Set(["image/png", "image/jpeg", "image/jpg", "image/webp", "image/gif", "image/bmp"]);
const control = /[\x00-\x1f\x7f]/;
const closedMetadata = /^<USER_REQUEST>(\r?\n)(?:[\s\S]*\1)?<\/USER_REQUEST>\r?\n<ADDITIONAL_METADATA>\r?\n([\s\S]*?)\r?\n<\/ADDITIONAL_METADATA>(?:\r?\n<USER_SETTINGS_CHANGE>[\s\S]*<\/USER_SETTINGS_CHANGE>)?\s*$/;
const truncatedMetadata = /^<USER_REQUEST>(\r?\n)(?:[\s\S]*\1)?<\/USER_REQUEST>\r?\n<ADDITIONAL_METADATA>\r?\n([\s\S]*)$/;

function parseWindowsPath(value) {
  if (!/^[A-Za-z]:[/\\]/.test(value) || value.length > 2048 || control.test(value)) return undefined;
  const parts = value.slice(3).split(/[/\\]/);
  if (!parts.length || parts.some(part => !part || part === "." || part === ".." ||
      /["<>|?*:%]/.test(part) || /[. ]$/.test(part))) return undefined;
  if (!imageExtensions.has(win32.extname(value).toLowerCase())) return undefined;
  const file = win32.normalize(value);
  return { file, key: file.toLowerCase() };
}

function parsePosixPath(value) {
  if (!value.startsWith("/") || value.startsWith("//") || value.length > 2048 || control.test(value) || value.includes("\\")) return undefined;
  const parts = value.slice(1).split("/");
  if (!parts.length || parts.some(part => !part || part === "." || part === "..")) return undefined;
  if (!imageExtensions.has(posix.extname(value).toLowerCase())) return undefined;
  const file = posix.normalize(value);
  return { file, key: file };
}

export function parseLocalImagePath(raw) {
  if (typeof raw !== "string") return undefined;
  const trimmed = raw.trim();
  if (!trimmed || trimmed.length > 2048 || control.test(trimmed)) return undefined;
  if (/^file:/i.test(trimmed)) {
    if (/[?#]/.test(trimmed)) return undefined;
    let url;
    try { url = new URL(trimmed); } catch { return undefined; }
    if (url.protocol !== "file:" || (url.hostname && url.hostname.toLowerCase() !== "localhost")) return undefined;
    const rawPath = trimmed.slice(trimmed.indexOf(":") + 1).replace(/^\/\/(?:localhost)?/i, "");
    let rawDecoded;
    try { rawDecoded = decodeURIComponent(rawPath); } catch { return undefined; }
    if (rawDecoded.includes("\\") || rawDecoded.split("/").some(part => part === "." || part === "..")) return undefined;
    let decoded;
    try { decoded = decodeURIComponent(url.pathname); } catch { return undefined; }
    if (/^\/[A-Za-z]:\//.test(decoded)) return parseWindowsPath(decoded.slice(1));
    return parsePosixPath(decoded);
  }
  if (/^[A-Za-z]:[/\\]/.test(trimmed)) return parseWindowsPath(trimmed);
  if (trimmed.startsWith("/")) return parsePosixPath(trimmed);
  return undefined;
}

function metadataImagePaths(record) {
  const content = record?.content;
  if (typeof content !== "string" || !content.startsWith("<USER_REQUEST>")) return [];
  const closed = closedMetadata.exec(content);
  const meta = closed ? closed[2]
    : (needsFullContent(record) ? truncatedMetadata.exec(content)?.[2] : undefined);
  if (!meta || meta.includes("</USER_REQUEST>")) return [];
  const paths = [];
  const lines = meta.split(/\r?\n/);
  for (let i = 0; i < lines.length; i++) {
    if (!/^The user has uploaded \d+ image\(s\):[ \t]*$/.test(lines[i])) continue;
    for (let j = i + 1; j < lines.length; j++) {
      const bullet = /^- (.+)$/.exec(lines[j]);
      if (!bullet) break;
      paths.push(bullet[1].trim());
      i = j;
    }
  }
  return paths;
}

// Desktop turns store uploaded user images as local files under brain/<id>/.user_uploaded/.
export function antigravityUserImages(record) {
  const seen = new Set();
  const slots = [];
  function add(rawPath, mimeType) {
    if (slots.length >= maxUserImages) return;
    if (typeof mimeType === "string" && mimeType.trim()) {
      const normalizedMime = mimeType.split(";")[0].trim().toLowerCase();
      if (!imageMimes.has(normalizedMime)) return;
    }
    const parsed = parseLocalImagePath(rawPath);
    if (!parsed || seen.has(parsed.key)) return;
    seen.add(parsed.key);
    slots.push({ slot: slots.length, file: parsed.file });
  }
  if (Array.isArray(record?.media)) {
    for (const item of record.media) {
      if (!item || typeof item !== "object") continue;
      const uri = typeof item.uri === "string" ? item.uri
        : typeof item.file_uri === "string" ? item.file_uri
        : typeof item.path === "string" ? item.path : undefined;
      if (uri) add(uri, item.mime_type ?? item.mimeType);
    }
  }
  for (const path of metadataImagePaths(record)) add(path);
  return slots;
}
