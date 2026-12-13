import { inlineImage } from "../native-images.mjs";
import { createHash } from "node:crypto";
import { win32 } from "node:path";
import { toolArgs, toolText } from "./turn-changes.mjs";

import { fileLabel } from "./command-summary.mjs";

const digest = value => createHash("sha256").update(value).digest("hex");
const formats = new Set([".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp"]);

function inputFile(call, args, names) {
  if (!names.includes(call?.name)) return [];
  const path = toolText(args.path ?? args.Path ?? args.AbsolutePath ?? args.filePath ?? args.file_path);
  if (!path || path.length > 2048 || !(/^[A-Za-z]:[/\\]/.test(path) || /^\/(?!\/)/.test(path)) || !formats.has(win32.extname(path).toLowerCase())) return [];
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
    if (url.length > 12 * 1024 * 1024) continue;
    const image = inlineImage(url);
    if (!image) continue;
    const { mime, bytes } = image;
    count++;
    slots.push({ slot:"output-" + index, role:"output", label:label && count === 1 ? label : "返回图片 " + count,
      mime, bytes, digest:digest(bytes), source });
    if (count === 8) break;
  }
  return slots;
}
