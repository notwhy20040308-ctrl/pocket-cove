import { createHash } from "node:crypto";
import { posix, win32 } from "node:path";
import { toolArgs, toolText } from "./turn-changes.mjs";

import { fileLabel } from "./command-summary.mjs";

const digest = value => createHash("sha256").update(value).digest("hex");
const formats = new Set([".png", ".jpg", ".jpeg", ".webp"]);

function inputFile(call, args, names) {
  if (!names.includes(call?.name)) return [];
  const path = toolText(args.path ?? args.Path ?? args.AbsolutePath ?? args.filePath ?? args.file_path);
  const isWin = typeof path === "string" && /^[A-Za-z]:[/\\]/.test(path);
  const isPosix = typeof path === "string" && path.startsWith("/") && !path.startsWith("//") && !path.includes("\\");
  if (!path || path.length > 2048 || (!isWin && !isPosix)) return [];
  const ext = (isWin ? win32.extname(path) : posix.extname(path)).toLowerCase();
  if (!formats.has(ext)) return [];
  return [{ slot:"input-0", role:"input", label:fileLabel(path) ?? "图片", file:path,
    source:digest(JSON.stringify([call.name, args])) }];
}



export function agImageSlots(call, raw) {
  return inputFile(call, toolArgs(raw), ["read_file", "view_file", "view_image"]);
}

export function codexImageSlots(call, result) {
  const raw = call.arguments ?? call.input ?? "";
  if (call.namespace && call.namespace !== "functions") return [];
  const slots = call.type === "function_call" ? inputFile(call, toolArgs(raw), ["view_image", "functions.view_image", "read_file", "functions.read_file"]) : [];
  // A result block is already a part of this session. Never dereference a script literal,
  // an image_url on the network, or text that happens to contain base64.
  const wrapper = call.type === "custom_tool_call" && ["exec", "functions.exec"].includes(call.name);
  const resultType = call.type === "custom_tool_call" ? "custom_tool_call_output" : "function_call_output";
  if ((!wrapper && !slots.length) || result?.type !== resultType || !Array.isArray(result.output)) return slots;
  const literal = typeof raw === "string" && raw.length <= 4096 &&
    /^\s*image\(\(await tools\.view_image\(\{\s*path\s*:\s*("[^"\r\n]{1,2048}")\s*\}\)\)\.image_url\)\s*;?\s*$/.exec(raw);
  let label;
  if (literal) {
    try { label = fileLabel(JSON.parse(literal[1])); } catch { /* Generic result label. */ }
  }
  const source = digest(JSON.stringify([call.type, call.name, call.id, raw]));
  let count = 0;
  for (const [index, part] of result.output.entries()) {
    if (part?.type !== "input_image" || typeof part.image_url !== "string") continue;
    const url = part.image_url;
    const header = /^data:image\/(png|jpeg|webp);base64,/.exec(url);
    if (!header || url.length > 12 * 1024 * 1024) continue;
    const b64 = url.slice(header[0].length);
    if (b64.length % 4 || /[^A-Za-z0-9+/=]/.test(b64)) continue;
    const bytes = Buffer.from(b64, "base64");
    if (!bytes.length || bytes.toString("base64") !== b64) continue;
    count++;
    slots.push({ slot:"output-" + index, role:"output", label:label && count === 1 ? label : "返回图片 " + count,
      mime:header[1], bytes, digest:digest(bytes), source });
    if (count === 8) break;
  }
  return slots;
}
