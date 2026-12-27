import { conversationLinkPrefix, conversationReference } from "../contracts/session-key.mjs";
import { proseLines } from "../shared/markdown-lines.mjs";

// Offsets below are JavaScript string indexes, as used by Android String (UTF-16).
const localStart = /(?:(?<![a-z0-9:/\\])\/[a-z](?::|%(?:25)*3a)(?:[/\\]|%(?:25)*(?:2f|5c))|(?<![a-z0-9])[a-z](?::|%(?:25)*3a)(?:[/\\]|%(?:25)*(?:2f|5c))|(?<![a-z0-9])file:(?:\/\/|\/|%(?:25)*2f)|\\\\|(?<![:/])\/\/(?=[\w.-]+[/\\])|data:image\/)/i;
const starts = new RegExp("!\\[|\\[|`+|https://|" + localStart.source, "ig");
const control = /[\x00-\x1f\x7f\u202a-\u202e\u2066-\u2069]/;

const userHomeRoots = new Set(["users", "documents and settings"]);
const sensitiveDirNames = new Set([
  "users",
  "documents and settings",
  "appdata",
  "programdata",
  "windows",
  "system32",
  ".git",
  ".env",
  ".ssh",
  ".aws",
  ".gnupg",
  ".kube",
  ".system_generated",
  "secrets",
  "secret",
  "keys",
  "key",
  "credentials",
  "credential",
  "private",
  "tokens",
]);
const sensitiveDirPattern = /^(?:\.env(?:\.|$)|(?:id_rsa|id_ed25519)$)|(?:^|[-_.])(?:secret|credential|private|passwd|token|key)s?(?:$|[-_.])/i;
const bareStopChars = /[\n，。；！？】》」”’<>`"]/;

function safeLabel(label, fallback) {
  label = label?.trim();
  return label && label.length <= 120 && !localStart.test(label) && !control.test(label) &&
    !/[<>[\]`]/.test(label) ? label : fallback;
}

function escapedMarker(line, index) {
  let at = index;
  while (at > 0 && line[at - 1] === "\\") at--;
  return (index - at) % 2 !== 0;
}

function isSensitiveDirSegment(part) {
  const lower = part.toLowerCase();
  return sensitiveDirNames.has(lower) || sensitiveDirPattern.test(lower);
}

function safeDirectoryLabel(segments, hasTrailingSep) {
  if (!segments.length) return "本地目录";
  const suffix = hasTrailingSep ? "/" : "";
  const underUserHome = userHomeRoots.has(segments[0].toLowerCase());
  for (let idx = 0; idx < segments.length; idx++) {
    if (underUserHome && (idx === 0 || idx === 1)) continue;
    if (isSensitiveDirSegment(segments[idx])) return "本地目录";
  }
  if (underUserHome) {
    if (segments.length <= 2) return "本地目录";
    return safeLabel(segments.at(-1) + suffix, "本地目录");
  }
  if (segments.length >= 2) {
    return safeLabel(`${segments.at(-2)}/${segments.at(-1)}${suffix}`, "本地目录");
  }
  return safeLabel(segments[0] + suffix, "本地目录");
}

function parseLocalTarget(raw) {
  let value;
  try { value = decodeURIComponent(raw.replace(/\\([()])/g, "$1")); } catch { return; }
  if (/^file:/i.test(value)) {
    if (/[?#]/.test(value)) return;
    if (/^file:\/\/\/[a-z]:\//i.test(value)) {
      value = value.slice(8);
    } else if (/^file:\/\/\/[^/]/i.test(value)) {
      value = value.slice(7);
    } else {
      return;
    }
  } else if (/^\/[a-z]:[\\/]/i.test(value)) {
    value = value.slice(1);
  }
  const isWin = /^[a-z]:[\\/]/i.test(value);
  const isPosix = !isWin && value.startsWith("/") && !value.startsWith("//") && !value.includes("\\");
  if ((!isWin && !isPosix) || control.test(value) || /[%<>|"?*]/.test(value)) return;
  const rawRest = isWin ? value.slice(3) : value.slice(1);
  const hasTrailingSep = /[\\/]$/.test(rawRest);
  const body = hasTrailingSep ? rawRest.slice(0, -1) : rawRest;
  if (!body) {
    return hasTrailingSep ? undefined : { path: value, segments: [], hasTrailingSep: true, isDir: true };
  }
  const segments = body.split(/[/\\]/);
  if (segments.some(p => !p || p === "." || p === ".." || /[:]/.test(p) || /[. ]$/.test(p))) return;
  const last = segments.at(-1);
  const hasFileExtension = Boolean(last && /^[^.].*\.[a-z0-9]{1,10}$/i.test(last));
  const isDir = hasTrailingSep || (!hasFileExtension && segments.length >= 2 && !segments.some((p) => /\s/.test(p)));
  return { path: value, segments, hasTrailingSep, isDir };
}

function reference(raw, caption, enabled) {
  raw = raw.trim();
  if (/^https:\/\//i.test(raw)) {
    try {
      if (control.test(raw) || /[\s\\]/.test(raw) || control.test(decodeURIComponent(raw))) throw Error();
      const u = new URL(raw);
      const destination = decodeURIComponent(u.pathname + u.search + u.hash);
      if (u.protocol !== "https:" || u.username || u.password || localStart.test(destination) ||
          raw.slice(8).split(/[/?#]/, 1)[0].includes("@")) throw Error();
      const domain = u.host + (u.pathname === "/" ? "" : u.pathname);
      const label = safeLabel(caption, domain);
      return { label, ...(enabled && { kind: "link", href: u.href }) };
    } catch { return { label: "链接" }; }
  }
  const target = parseLocalTarget(raw);
  if (target?.isDir) {
    const dirLabel = safeDirectoryLabel(target.segments, target.hasTrailingSep);
    return { label: safeLabel(caption, dirLabel) };
  }
  const file = target?.path;
  const fallback = safeLabel(target?.segments.at(-1), "本地文件");
  // Plain local file links lose their destination in the mobile projection.
  // Keep the author's caption and a recognizable suffix without granting file access.
  if (caption && file && /\.[a-z0-9]{1,10}$/i.test(file) && !/\.(?:png|jpe?g|webp|gif|bmp|mp4|mp3|md|markdown|html?)$/i.test(file) &&
      !target.segments.some(isSensitiveDirSegment)) {
    const suffix = safeLabel(target.segments.slice(-2).join("/"));
    const label = safeLabel(caption);
    if (suffix && label && label !== fallback && label !== suffix) {
      return { label: `${label}（${suffix}）` };
    }
  }
  return { label: safeLabel(caption, fallback),
    ...(enabled && file && /\.(?:png|jpe?g|webp|gif|bmp|mp4|mp3)$/i.test(file) && {
      kind: /\.mp4$/i.test(file) ? "video" : /\.mp3$/i.test(file) ? "audio" : "image", file,
    }) };
}

// Scan a bare local target while respecting balanced ASCII () and fullwidth （）
// inside file/directory names, stopping before unmatched closing punctuation.
function scanBareDelimiter(rest) {
  let paren = 0;
  let fwParen = 0;
  let end = 0;
  while (end < rest.length) {
    const ch = rest[end];
    if (bareStopChars.test(ch)) break;
    if (ch === "(") paren++;
    else if (ch === ")") {
      if (paren === 0) break;
      paren--;
    } else if (ch === "（") fwParen++;
    else if (ch === "）") {
      if (fwParen === 0) break;
      fwParen--;
    }
    end++;
  }
  return rest.slice(0, end);
}

function stripImageTitle(raw) {
  return raw.replace(/\s+(?:"[^"]*"|'[^']*')\s*$/, "");
}

// Keep ordinary Markdown intact. For an ambiguous local target, consume the
// remainder of the line instead of exposing the suffix or opening a guessed file.
function lineNodes(line, enabled, streaming, openLine, sessionTarget, protectedLine = false, documentTarget = undefined, imageTarget = undefined) {
  const nodes = [];
  let pos = 0;
  const scan = new RegExp(starts);
  while (pos < line.length) {
    scan.lastIndex = pos;
    const hit = scan.exec(line);
    if (!hit) break;
    const i = hit.index, marker = hit[0];
    nodes.push(line.slice(pos, i));
    pos = i + marker.length;
    if (marker.endsWith("[")) {
      const end = line.indexOf("](", pos);
      const next = line.indexOf("[", pos);
      if (end < 0 || next >= 0 && next < end) {
        if (openLine && end < 0 && line.indexOf("]", pos) < 0) return nodes;
        nodes.push(marker);
        continue;
      }
      let tail = end + 2, depth = 1;
      while (tail < line.length && depth) {
        const ch = line[tail++];
        if (ch === "\\" && /[()]/.test(line[tail] ?? "")) tail++;
        else if (ch === "(") depth++;
        else if (ch === ")") depth--;
      }
      if (depth && openLine) return nodes;
      const raw = line.slice(end + 2, depth ? tail : tail - 1).replace(/^<(.+)>$/, "$1");
      const targetRaw = marker === "![" ? stripImageTitle(raw) : raw;
      const sessionRef = marker === "[" && !depth ? conversationReference(raw) : undefined;
      // Old clients auto-link bare platform IDs. A rejected link must not become a local jump.
      const invalidTargetLabel = () => {
        const label = safeLabel(line.slice(pos, end), "会话");
        return /(?:conversation:\/\/|[a-z][a-z0-9_-]*:[0-9a-f]{8}-[0-9a-f-]{27})/i.test(label) ? "会话" : label;
      };
      const docRef = marker === "[" && !depth && enabled && !protectedLine && !escapedMarker(line, i)
        ? documentTarget?.(raw, line.slice(pos, end))
        : undefined;
      const relImage = marker === "![" && !depth && enabled && !protectedLine && !escapedMarker(line, i) &&
        !localStart.test(targetRaw) && !/^https:\/\//i.test(targetRaw) && !/^\/(?!\/)/.test(targetRaw)
        ? imageTarget?.(targetRaw, line.slice(pos, end))
        : undefined;
      if (docRef && Number.isSafeInteger(docRef.refIndex) && docRef.refIndex >= 0 && docRef.refIndex <= 63) {
        nodes.push(`[${safeLabel(docRef.label, "文档")}](pocket-doc://ref/${docRef.refIndex})`);
      } else if (relImage?.file) {
        nodes.push({ label: safeLabel(line.slice(pos, end), safeLabel(relImage.fileName, "图片")), kind: "image", file: relImage.file });
      } else if (localStart.test(targetRaw) || /^https:\/\//i.test(targetRaw) ||
          (/^\/(?!\/)/.test(targetRaw) && /\.(?:png|jpe?g|webp|gif|bmp|mp4|mp3)$/i.test(targetRaw))) {
        nodes.push(reference(targetRaw, line.slice(pos, end), enabled && !depth));
      } else if (sessionRef && (protectedLine || escapedMarker(line, i))) {
        nodes.push(line.slice(i, tail));
      } else if (sessionRef) {
        const allowed = enabled && sessionTarget(sessionRef.sessionId, sessionRef.gatewayId);
        nodes.push(allowed ? { label: safeLabel(line.slice(pos, end), "会话"), kind: "link", href: sessionRef.href }
          : { label: invalidTargetLabel() });
      } else if (raw.toLowerCase().startsWith(conversationLinkPrefix + "gateway/")) {
        nodes.push(invalidTargetLabel());
      } else {
        nodes.push(safeLabel(line.slice(pos, end), "链接"));
      }
      pos = tail;
      continue;
    }
    if (marker.startsWith("`")) {
      const closing = /`+/g;
      closing.lastIndex = pos;
      let run;
      while ((run = closing.exec(line)) && run[0] !== marker) {}
      const close = run?.index ?? -1;
      if (openLine && close < 0) return nodes;
      const content = line.slice(pos, close < 0 ? line.length : close);
      if (localStart.test(content)) {
        const node = reference(content, null, enabled && close >= 0 && !/[;&|]/.test(content));
        nodes.push(node);
      } else nodes.push(line.slice(i, close < 0 ? line.length : close + marker.length));
      pos = close < 0 ? line.length : close + marker.length;
      continue;
    }
    if (marker.toLowerCase() === "https://") {
      const raw = line.slice(i).match(/^https:\/\/[^\s<>"`，。；！？）】》」”’]+/i)?.[0];
      if (openLine && (!raw || i + raw.length === line.length)) return nodes;
      if (!raw) { nodes.push("链接"); continue; }
      let target = raw.replace(/[.,;!]+$/, "");
      while (target.endsWith(")") && target.split(")").length > target.split("(").length) target = target.slice(0,-1);
      const web = reference(target, null, true);
      if (streaming && web.href && !/[?#]/.test(target)) nodes.push("https://" + web.label);
      else nodes.push(enabled ? web : web.label);
      pos = i + target.length;
      continue;
    }
    const rest = line.slice(i);
    const delimiter = scanBareDelimiter(rest);
    const delimited = delimiter.trimEnd();
    const first = delimited.split(/\s/, 1)[0];
    const imageMatch = /^(?:[^\r\n]*?\.(?:png|jpe?g|webp|gif|bmp|mp4|mp3))(?=$|[\s),.;!?])/i.exec(delimited)?.[0];
    let raw = /\.(?:png|jpe?g|webp|gif|bmp|mp4|mp3)(?:[),.;!?]*$)/i.test(first) || /[\\/]$/.test(first)
      ? first
      : imageMatch ?? delimited;
    raw = raw.replace(/[.,;!?]+$/, "");
    let unbalanced = raw.split(")").length - raw.split("(").length;
    while (unbalanced-- > 0 && raw.endsWith(")")) raw = raw.slice(0,-1);
    const boundary = i === 0 || /[\s(\[<"“（【《「：:]/.test(line[i - 1]);
    const exact = boundary && (!/\s/.test(raw) || !line.slice(0, i).trim());
    if (openLine && i + delimiter.length === line.length &&
        (first === delimited || raw === delimited)) return nodes;
    nodes.push(reference(raw, null, enabled && exact));
    pos = i + Math.max(raw.length, marker.length);
  }
  nodes.push(openLine ? settledTail(line.slice(pos)) : line.slice(pos));
  return nodes;
}

export function richNodes(text, enabled = true, streaming = false, sessionTarget = () => true, documentTarget = undefined, imageTarget = undefined) {
  const out = [];
  for (const {line, start, protectedLine: code, last} of proseLines(text)) {
    const openLine = streaming && last;
    if (start) out.push("\n");
    if (code) {
      if (localStart.test(line)) out.push(...lineNodes(line, false, streaming, openLine, sessionTarget, true));
      else out.push(openLine ? settledTail(line) : line);
    } else out.push(...lineNodes(line, enabled, streaming, openLine, sessionTarget, false, documentTarget, imageTarget));
  }
  return out;
}

export function safeDisplay(text) {
  if (typeof text !== "string") return text;
  const lower = text.toLowerCase();
  if (!localStart.test(text) &&
      !(text.includes("](") && (lower.includes(conversationLinkPrefix) || lower.includes("pocket-doc://")))) return text;
  return richNodes(text, false).map(n => typeof n === "string" ? n : n.label).join("");
}

// Only scrub human-readable copies. Identifiers, command parameters, workspace
// bindings and native tool payloads retain their own contracts.
const copyFields = new Set(["text", "preview", "title", "displayTitle", "headline", "runHeadline", "focus",
  "summary", "detail", "detailSummary", "target", "waitDetail", "note", "result"]);
export function safeCopies(value) {
  if (Array.isArray(value)) return value.map(safeCopies);
  if (!value || typeof value !== "object") return value;
  return Object.fromEntries(Object.entries(value).map(([key, item]) =>
    [key, typeof item === "string" && copyFields.has(key) ? safeDisplay(item) : safeCopies(item)]));
}

function settledTail(text) {
  // This suffix has not matched a complete token. Retain possible prefixes
  // only at its end; a closed link never holds back subsequent prose.
  return text.replace(/(?<![a-z0-9])(?:[a-z](?::|%(?:25)*3a?)?(?:%(?:25)*(?:2|5)?)?|[a-z]%(?:25)*(?:3a?)?|fi(?:l(?:e(?::(?:\/{0,2}|%(?:25)*(?:2f?)?)?)?)?)?|da(?:ta?)?(?::(?:i(?:m(?:a(?:ge?)?)?)?)?)?|ht(?:t(?:ps?)?)?(?::\/?)?|[\\/])$/i, "");
}

export function streamingText(text) {
  return richNodes(text, false, true).map(node => typeof node === "string" ? node : node.label).join("");
}
