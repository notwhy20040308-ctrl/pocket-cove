export { toolDisplay } from "./tool-activity.mjs";

export function codexToolResult(item) {
  const output = item?.output;
  if (item?.type === "custom_tool_call_output") {
    // The exec envelope reports the script's outcome. Subsequent blocks can be
    // printed tool receipts, whose exit codes belong to the child commands.
    const first = Array.isArray(output) ? output[0] : undefined;
    const header = first?.type === "input_text" ? first.text : output;
    if (typeof header === "string") {
      if (/^Script completed(?=$|\r?\nWall time )/.test(header)) return { status: "returned" };
      if (/^Script error:/.test(header)) return { status: "failed", summary: "脚本执行失败" };
    }
  }
  return toolResult(output);
}

function payload(value) {
  if (value && typeof value === "object") return value;
  if (typeof value !== "string" || value.length > 32768) return {};
  try { return JSON.parse(value) ?? {}; } catch { return {}; }
}

export function toolResult(raw) {
  const blocks = Array.isArray(raw) ? raw.slice(0, 16).map(block => block?.text) : [raw];
  let code;
  for (const block of blocks) {
    const text = typeof block === "string" ? block.slice(0, 32768) : "";
    const data = typeof block === "object" ? block : payload(text);
    const explicit = data?.exit_code ?? data?.exitCode ?? data?.metadata?.exit_code;
    const match = /(?:^|\n)(?:Process exited with code|Exit code:|Command exited with code)\s*(-?\d+)\b/.exec(text.slice(0, 2400));
    const value = Number.isSafeInteger(explicit) ? explicit : match ? Number(match[1]) : undefined;
    if (value !== undefined) code = value;
    if (code || /^Script error:\s/m.test(text)) {
      if (!code) return { status: "failed", summary: "脚本执行失败" };
      break;
    }
  }
  return Number.isInteger(code) ? {
    status: code === 0 ? "returned" : "failed", exitCode: code,
    summary: code === 0 ? "执行成功" : "执行失败 · 退出码 " + code,
  } : { status: "returned" };
}
