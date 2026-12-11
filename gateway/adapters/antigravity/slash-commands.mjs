import { sha } from "../../shared/common.mjs";
import { join } from "node:path";
import { pathToFileURL } from "node:url";
import { children, optionalFile, skillsIn, validSlashName } from "../shared/slash-files.mjs";

// Desktop-UI-only system commands that cannot be triggered directly from mobile; all other no-arg system commands are open by default.
const desktopOnlySystem = new Set(["browser"]);
const requireTask = new Set(["plan", "goal", "boost", "schedule"]);

export async function installedCommands(home, workspaces) {
  const roots = workspaces.flatMap(cwd => ["skills", ".agents/skills", ".agent/skills"].map(dir => join(cwd, dir)));
  if (home) {
    roots.push(join(home, "antigravity/skills"), join(home, "skills"));
    const plugins = join(home, "config/plugins");
    const settings = JSON.parse((await optionalFile(join(home, "config/config.json"))) || "{}");
    for (const entry of await children(plugins)) {
      if ((entry.isDirectory() || entry.isSymbolicLink()) && settings.plugins?.[entry.name]?.enabled !== false) {
        roots.push(join(plugins, entry.name, "skills"));
      }
    }
  }
  return (await Promise.all(roots.map(skillsIn))).flat().map(skill => ({
    description: skill.description, revision: skill.revision,
    info: { name: skill.name, type: "SLASH_COMMAND_TYPE_SKILL", definitionPath: skill.path,
      modelFacingText: '<SKILL>The user requested you read and use the "' + skill.name +
        '" skill. The path to the skill file is:\n' + skill.path + "</SKILL>" },
  }));
}

export function slashDefinitions(commands, workflows, prompts, ownerRevision, dispatch) {
  const definitions = [];
  const seen = new Set();
  for (const command of commands) {
    const info = command?.info;
    if (!validSlashName(info?.name)) continue;
    const { name } = info;
    const system = /^(?:SLASH_COMMAND_TYPE_)?SYSTEM$/.test(info.type);
    const skill = /^(?:SLASH_COMMAND_TYPE_)?SKILL$/.test(info.type);
    if (!system && !skill) continue;
    const key = (system ? "system:" : "skill:") + name.toLowerCase();
    if (seen.has(key)) continue;
    seen.add(key);
    const systemSupported = !desktopOnlySystem.has(name);
    const runnable = (!system || systemSupported) && !command.arguments?.length;
    const item = { slashCommand: { info, argumentValues: {} } };
    definitions.push({
      id: system ? (systemSupported ? "session." : "system.") + name
        : "skill." + sha(JSON.stringify([info.name, info.definitionPath, info.plugin?.name])),
      name, description: system && name === "browser" ? "请在 IDE 检查浏览器连接后启动浏览器代理" : command.description || name,
      source: system ? "builtin" : "skill",
      aliases: command.aliases ?? (command.title && command.title !== name ? [command.title] : []),
      executionKind: runnable ? "rpc_action" : "discovery_only",
      argsSpec: system && name === "compact" ? "none" : "text", requiresArgs: system && requireTask.has(name),
      definition: [ownerRevision, command],
      ...(runnable && { execute: (text, checkpoint) => dispatch(item, text, checkpoint) }),
    });
  }
  for (const workflow of workflows) {
    if (!validSlashName(workflow?.name) || workflow.disableSlashCommand || !workflow.path || seen.has(workflow.path)) continue;
    seen.add(workflow.path);
    const recipe = { recipeId: workflow.path, title: workflow.name, description: workflow.description ?? "",
      systemPrompt: workflow.content ?? "", uri: pathToFileURL(workflow.path).href };
    const runnable = Boolean(recipe.systemPrompt);
    definitions.push({ id: "workflow." + sha(workflow.path), name: workflow.name, source: "workflow",
      description: workflow.description || workflow.name, argsSpec: "text", executionKind: runnable ? "rpc_action" : "discovery_only",
      definition: [ownerRevision, recipe], ...(runnable && { execute: (text, checkpoint) => dispatch({ recipe }, text, checkpoint) }) });
  }
  for (const prompt of prompts) {
    if (!validSlashName(prompt?.name) || typeof prompt.serverName !== "string" || !prompt.serverName) continue;
    const id = "prompt." + sha(JSON.stringify([prompt.serverName, prompt.name]));
    if (seen.has(id)) continue;
    seen.add(id);
    const name = prompt.serverName + ":" + prompt.name;
    definitions.push({ id, name, source: "prompt", executionKind: "discovery_only",
      description: prompt.description || prompt.name,
      aliases: [prompt.name, "mcp:" + name], definition: [ownerRevision, prompt.arguments] });
  }
  return definitions;
}
