// Keys are fixed before indexing. A cursor retains only counters, category IDs and pending call IDs.
export const groups = {
  base: "基础指令", developer: "开发者指令", project: "项目规则（AGENTS.md）", skills: "技能目录与说明",
  environment: "运行环境与权限", schema: "工具定义与入口", user: "用户输入", tool: "工具返回",
  assistant: "模型回复与工具调用", subagent: "代理协作", summary: "压缩摘要", unknown: "未归因上下文",
};
export const detail = {
  "environment.runtime": "工作目录与运行环境", "environment.permission": "权限与沙箱",
  "environment.app": "应用上下文", "schema.definitions": "工具参数与定义", "schema.list": "工具与插件目录",
  "schema.core": "通用函数与脚本工具定义", "schema.agent": "代理协作工具定义", "schema.mcp": "MCP 工具定义",
  "developer.mode": "协作模式", "subagent.policy": "多代理协作指令", "subagent.message": "代理间消息",
  "assistant.text": "模型回复正文", "assistant.call": "工具调用参数", "assistant.other": "其余可见输出",
  "tool.terminal": "命令与终端", "tool.script": "脚本编排", "tool.patch": "文件编辑", "tool.web": "网页检索",
  "tool.agent": "代理协作工具", "tool.mcp": "MCP 工具", "tool.other": "其他工具",
  "unknown.initial": "首个可见请求的余量", "unknown.rebase": "重新建立基线的余量",
  "unknown.compaction": "压缩后不可见的摘要与封装余量",
  "unknown.reasoning": "推理内容是否回传不明", "unknown.mixed": "输入变化中无法拆分的部分",
};

export function add(parts, key, n) {
  if (n > 0) parts[key] = (parts[key] ?? 0) + n;
}

function input(state, key, text, count) {
  const pending = state.inputs ??= { weights: {} };
  pending.kind = !pending.kind || pending.kind === key ? key : "mixed";
  if (count && typeof text === "string" && text) add(pending.weights, key, count(text));
}

export function noteBase(state, meta, count) {
  const text = meta.base_instructions?.text ?? meta.base_instructions;
  if (typeof text === "string") input(state, "base", text, count);
}

function messageSource(role, text) {
  if (role === "user") {
    if (/^# AGENTS\.md instructions\b/i.test(text) && text.includes("<INSTRUCTIONS>")) return "project";
    if (/^<environment_context>/.test(text)) return "environment.runtime";
    return "user";
  }
  if (role === "system") return "base";
  if (role !== "developer") return "unknown.mixed";
  if (/^<skills_instructions>/.test(text)) return "skills";
  if (/^<permissions(?:[\s>])/.test(text)) return "environment.permission";
  if (/^<app-context>/.test(text)) return "environment.app";
  if (/^<(?:tools|recommended_plugins)>/.test(text)) return "schema.list";
  if (/^<multi_agent_(?:role|mode)>/.test(text)) return "subagent.policy";
  if (/^<collaboration_mode>/.test(text)) return "developer.mode";
  return "developer";
}

function noteMessage(state, role, text, count) {
  let rest = text;
  while (rest) {
    const key = messageSource(role, rest);
    const tag = key === "project" ? "INSTRUCTIONS" : /^<([\w-]+)(?:\s[^>]*|)>/.exec(rest)?.[1];
    const endTag = tag && "</" + tag + ">";
    const end = endTag && !["user", "developer", "base"].includes(key) ? rest.indexOf(endTag) : -1;
    if (end < 0) return input(state, key, rest, count);
    const next = end + endTag.length;
    input(state, key, rest.slice(0, next), count);
    rest = rest.slice(next).trimStart();
  }
}

function family(item) {
  const name = item.name ?? item.type;
  if (["exec_command", "write_stdin", "local_shell_call", "sandbox_command"].includes(name)) return "terminal";
  if (name === "exec") return "script";
  if (name === "apply_patch") return "patch";
  if (name === "web_search_call" || item.namespace === "web") return "web";
  if (["send_message", "send_message_to_thread", "spawn_agent", "wait_agent"].includes(name)) return "agent";
  if (item.type === "mcp_tool_call" || item.namespace?.startsWith?.("mcp__") || name?.startsWith?.("mcp__")) return "mcp";
  return "other";
}

function blocks(content) {
  return Array.isArray(content) ? content : [content];
}
function visible(block) {
  return typeof block === "string" ? block : block?.text;
}

export function noteContextItem(state, item, generatedTool, count, retained = false) {
  function generated(key, text) {
    if (retained) input(state, key, text, count);
    else if (typeof text === "string" && count) add(state.generated ??= {}, key, count(text));
  }
  if (item.type === "message" || item.type === "agent_message") {
    for (const block of blocks(item.content)) {
      const text = visible(block);
      if (item.role === "assistant") generated("assistant.text", text);
      else if (block && typeof text !== "string") input(state, "unknown.mixed");
      else if (item.type === "agent_message") input(state, "subagent.message", text, count);
      else if (text) noteMessage(state, item.role, text, count);
      else input(state, messageSource(item.role, ""));
    }
  } else if (item.type === "additional_tools") {
    if (!Array.isArray(item.tools)) input(state, "schema.definitions");
    else for (const tool of item.tools) {
      const name = tool?.name;
      const key = name === "functions" ? "schema.core" : name === "collaboration" ? "schema.agent"
        : name?.startsWith?.("mcp__") ? "schema.mcp" : "schema.definitions";
      input(state, key, count && JSON.stringify(tool), count);
    }
  } else if (generatedTool) {
    if (typeof item.call_id === "string" && item.call_id.length <= 200) {
      state.toolRefs = [...(state.toolRefs ?? []).filter(([id]) => id !== item.call_id).slice(-127), [item.call_id, family(item)]];
    }
    generated("assistant.call", item.arguments ?? item.input);
  } else if (["function_call_output", "custom_tool_call_output"].includes(item.type)) {
    const matched = state.toolRefs?.find(([id]) => id === item.call_id);
    const key = "tool." + (matched?.[1] ?? family(item));
    if (matched) state.toolRefs = state.toolRefs.filter(ref => ref !== matched);
    for (const block of blocks(item.output)) {
      const text = visible(block);
      input(state, block && typeof text !== "string" ? "unknown.mixed" : key, text, count);
    }
  } else if (item.type === "compaction" && typeof item.text === "string") {
    input(state, "summary", item.text, count);
  } else if (item.type !== "reasoning") {
    // Encrypted compaction payloads and media have no visible text token cost.
    input(state, "unknown.mixed");
  }
}
