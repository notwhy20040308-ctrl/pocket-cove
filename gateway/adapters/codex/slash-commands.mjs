import { execFile } from "node:child_process";
import { join, normalize } from "node:path";
import { promisify } from "node:util";
import { stat } from "node:fs/promises";
import { HttpError, sha } from "../../shared/common.mjs";
import { promptsIn, skillsIn } from "../shared/slash-files.mjs";

const exec = promisify(execFile);
const disabledCache = new Map();
export const pathKey = path => {
  const normalized = normalize(path).replace(/[\\/]+$/, "");
  return process.platform === "win32" ? normalized.toLowerCase() : normalized;
};

// The local Desktop composer registers these even when its optional integrations are absent.
// Their actions open Desktop UI. The App Server has no equivalent session command.
export const desktopMenuCommands = [
  ["status", "在 Codex 桌面查看会话状态"],
  ["mcp", "在 Codex 桌面查看 MCP 服务"],
  ["pet", "在 Codex 桌面显示或收起桌面宠物"],
].map(([name, description]) => ({ id: "desktop." + name, name, description, source: "builtin",
  executionKind: "discovery_only" }));

export const compactMenuEntry = {
  id: "session.compact", name: "compact", description: "压缩当前会话上下文",
  executionKind: "discovery_only",
};
export const compactUnavailable = "压缩当前会话上下文。当前桌面连接无法执行，请在 Codex 桌面操作。";

async function disabledSkills(home) {
  const file = join(home, "config.toml");
  let metadata;
  try { metadata = await stat(file, { bigint: true }); }
  catch (error) { if (error.code === "ENOENT") return new Set(); throw error; }
  const version = [metadata.ino, metadata.mtimeNs, metadata.size].join("/");
  const cached = disabledCache.get(file);
  if (cached?.version === version) return cached.paths;
  const script = "import json,sys,tomllib;from pathlib import Path;" +
    "cfg=tomllib.loads(Path(sys.argv[1]).read_text(encoding='utf-8-sig'));" +
    "print(json.dumps([s['path'] for s in cfg.get('skills',{}).get('config',[]) if s.get('enabled') is False]))";
  const pythonCmd = process.platform === "win32" ? "python" : "python3";
  const paths = exec(pythonCmd, ["-B", "-c", script, file], { windowsHide: true, timeout: 2000, killSignal: "SIGKILL" })
    .then(({ stdout }) => new Set(JSON.parse(stdout).map(pathKey)))
    .catch(error => {
      if (disabledCache.get(file)?.paths === paths) disabledCache.delete(file);
      throw error;
    });
  disabledCache.set(file, { version, paths });
  return paths;
}

function promptText(body, args) {
  const parts = (args.match(/(?:[^\s"]+|"[^"]*")+/g) ?? []).map(part => part.replaceAll('"', ""));
  const values = new Map(parts.filter(part => part.includes("=")).map(part => {
    const at = part.indexOf("=");
    return [part.slice(0, at), part.slice(at + 1)];
  }));
  return body.replace(/\$\$|\$(ARGUMENTS|[1-9]|[A-Z_][A-Z_0-9]*)\b/g, (match, key) => {
    if (match === "$$") return "$";
    if (key === "ARGUMENTS") return args;
    if (/^\d$/.test(key)) return parts[Number(key) - 1] ?? "";
    if (!values.has(key)) throw new HttpError(422, "INVALID_COMMAND_ARGS", "请填写 " + key + "=…");
    return values.get(key);
  });
}

export async function codexFileCommands(home, ownerRevision, dispatch, nativeSkills) {
  if (!home) return [];
  const [installed, prompts, disabled] = await Promise.all([skillsIn(join(home, "skills")),
    promptsIn(join(home, "prompts")), disabledSkills(home)]);
  const nativePaths = new Set((nativeSkills ?? []).filter(skill => skill.path).map(skill => pathKey(skill.path)));
  const skills = [...(nativeSkills ?? []), ...installed.filter(skill => !nativePaths.has(pathKey(skill.path)))];
  const rows = [];
  function add(file, source, name, input, idPrefix = source) {
    if (rows.some(row => row.name === name)) return;
    rows.push({ id: idPrefix + "." + sha(file.path), name, description: file.description || name, source,
      argsSpec: "text", executionKind: dispatch ? "rpc_action" : "discovery_only",
      definition: [ownerRevision, file.revision, file.path], ...(dispatch && {
        execute: (text, checkpoint, operationId) => dispatch(input(text), checkpoint, operationId),
      }) });
  }
  for (const file of skills) {
    if (!file.path || !file.name || file.enabled === false || disabled.has(pathKey(file.path))) continue;
    add(file, "skill", file.name, text => [{ type: "skill", name: file.name, path: file.path },
      ...(text ? [{ type: "text", text, text_elements: [] }] : [])]);
  }
  for (const file of prompts) {
    if (file.body.trim()) add(file, "prompt", "prompts:" + file.name, text => [
      { type: "text", text: promptText(file.body, text), text_elements: [] },
    ], "workflow"); // Keep the ID used in persisted prompt selections and receipts.
  }
  return rows;
}
