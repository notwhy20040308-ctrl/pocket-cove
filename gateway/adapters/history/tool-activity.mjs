import { createHash } from "node:crypto";
import { shortSubagentRole } from "../../application/run-progress.mjs";
import { changesFromCall, shortName, toolArgs, toolText } from "./turn-changes.mjs";
import { commandSummary, fileLabel, searchLabel, shellTools, summary } from "./command-summary.mjs";
import { scriptSummary } from "./script-summary.mjs";
import { sleepMs } from "../codex/wait-timers.mjs";

const sensitive = /(?:password|passwd|credential|secret|api[_-]?key|app[_-]?key|access[_-]?token|bearer|private[_-]?key|(?:^|[\\/])\.env(?:\.|$))/i;
const clean = value => typeof value === "string" && !sensitive.test(value) && !/[\x00-\x1f]/.test(value)
  ? value.trim().slice(0, 48) : undefined;
const toolNames = {
  exec_command: "运行本机命令", shell_command: "运行本机命令", shell: "运行本机命令",
  exec: "执行工具流程", commandExecution: "运行本机命令", run_command: "运行本机命令",
  apply_patch: "修改文件", fileChange: "修改文件", replace_file_content: "修改文件",
  view_file: "读取文件", read_file: "读取文件", view_image: "查看图片",
  write_stdin: "读取命令进度", search_query: "搜索资料", webSearch: "搜索资料",
  grep_search: "搜索项目内容", list_dir: "查看目录", browser_subagent: "在浏览器检查",
  send_message_to_thread: "向协作窗口传话", send_message_to_user_async: "发送进度通知",
  update_plan: "更新计划",
  update_steps: "更新计划", update_focus: "调整当前任务"
};

function patchActivity(text) {
  const files = changesFromCall("apply_patch", text).files;
  const target = fileLabel(files[0]?.path);
  const count = files.length > 1 ? " 等 " + files.length + " 个文件" : "";
  const plus = text.match(/^\+/gm)?.length ?? 0, minus = text.match(/^-/gm)?.length ?? 0;
  const result = summary("edit", "修改", target);
  result.detailSummary += count + (plus || minus ? " (+" + plus + "/-" + minus + ")" : "");
  return result;
}

const shortTitle = value => typeof value === "string" && /^[\p{L}\p{N} 、，。·()（）-]{2,48}$/u.test(value) ? clean(value) : undefined;

function genericTitle(short, args) {
  if (short === "sleep") {
    const ms = sleepMs(args);
    if (!Number.isFinite(ms) || ms <= 0) return "休眠等待";
    const duration = ms % 60000 === 0 ? ms / 60000 + "m" : ms % 1000 === 0 ? ms / 1000 + "s" : ms + "ms";
    return "休眠等待 " + duration;
  }
  if (["wait_agent", "wait_agents", "wait_threads"].includes(short)) return "等待子代理";
  if (short === "schedule" || short === "schedule_task") return "定时等待";
  const explicit = shortTitle(args.title);
  if (explicit) return explicit;
  const name = Object.hasOwn(toolNames, short) ? toolNames[short] : fileLabel(short) ? "调用 " + fileLabel(short) : "调用工具";
  const target = fileLabel(toolText(args.path ?? args.filePath ?? args.AbsolutePath ?? args.TargetFile));
  return target ? name + " " + target : name;
}

function nativeSummary(short, args, raw) {
  const path = toolText(args.path ?? args.filePath ?? args.AbsolutePath ?? args.TargetFile ?? args.Path);
  const command = args.cmd ?? args.command ?? args.CommandLine;
  if (short === "apply_patch") return patchActivity(String(args.patch ?? args.input ?? raw ?? "").slice(0, 65536));
  if (/^(?:view_file|read_file|view_image)$/.test(short)) return summary("read", "读取", fileLabel(path));
  if (/^(?:write_file|edit_file|fileChange|replace_file_content|multi_replace_file_content|delete_file)$/.test(short)) return summary("edit", "修改", fileLabel(path));
  if (shellTools.has(short) && typeof command === "string") {
    let source = command;
    // Some Antigravity parameters are themselves JSON strings. Preserve ordinary
    // shell quotes (including a quoted executable) when the entire value isn't JSON.
    if (args.cmd == null && args.command == null && source.startsWith('"') && source.endsWith('"')) {
      try { source = JSON.parse(source); } catch { /* Native shell text. */ }
    }
    return commandSummary(source);
  }
  if (/search|^grep/i.test(short)) return summary("search", "搜索", searchLabel(toolText(args.query ?? args.Query ?? args.pattern ?? args.search_query?.[0]?.q)));
  if (short === "wait_threads" || /agent/i.test(short)) {
    const target = shortSubagentRole(clean(args.task_name), clean(args.nickname), clean(args.target));
    const verb = /spawn|invoke/.test(short) ? "唤起子代理" : /wait/.test(short) ? "等待子代理" : "子代理";
    return summary("agent", verb, target);
  }
  const title = genericTitle(short, args);
  return summary("tool", title);
}

// Live and historical projections request title and detail consecutively. Reuse
// that parse while retaining only a digest and the display-safe result.
let lastScript;
function describe(short, args, raw) {
  if (short !== "exec") return nativeSummary(short, args, raw);
  const source = args.code ?? raw;
  if (typeof source !== "string" || source.length > 32768) return summary("script", "运行工具脚本");
  const digest = createHash("sha256").update(source).digest("base64");
  if (lastScript?.digest !== digest) lastScript = { digest, result: scriptSummary(source, nativeSummary) };
  return lastScript.result;
}

export function toolDisplay(name, raw) {
  const args = toolArgs(raw), short = shortName(name);
  if (short === "exec" || shellTools.has(short)) {
    return describe(short, args, raw).detailSummary;
  }
  return genericTitle(short, args);
}

export function toolActivity(name, raw) {
  return { ...describe(shortName(name), toolArgs(raw), raw), detailAvailable: true };
}
