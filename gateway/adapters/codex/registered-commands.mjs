import { commandDefinitions } from "../../contracts/desktop-command-pack.mjs";
import { HttpError } from "../../shared/common.mjs";
import { codexInput } from "./input.mjs";
import { compactUnavailable } from "./slash-commands.mjs";

// The pack supplies the menu and argument mapping. Only these host ports can
// perform an action; each port retains its normal session and receipt rules.
export function registeredCommands({ status, goal, compact, dispatch, owner, native }) {
  if (!Array.isArray(status?.commandCatalog)) return;
  const revision = status.commandPackRevision;
  if (revision !== "builtin" && !/^[0-9a-f]{64}$/.test(revision ?? "")) throw new Error("Missing command pack revision");
  const effects = new Map([
    ["goal.create", goal?.execute], ["context.compact", compact?.execute],
    ["message.enqueue", dispatch && ((text, checkpoint, operationId) => dispatch(codexInput(text), checkpoint, operationId, revision))],
  ]);
  const rows = status.commandCatalog.slice(0,40).flatMap(row => {
    try { return commandDefinitions([row]); }
    catch { return []; } // A newer desktop can offer an effect this gateway does not support.
  });
  return rows.map(row => {
    const { id, name, description, argsSpec, requiresArgs, effect, textTemplate } = row;
    const run = effects.get(effect);
    return { id,name,description: effect === "context.compact" && !run ? compactUnavailable : description,
      argsSpec,requiresArgs,executionKind:run ? "rpc_action" : "discovery_only",
      definition:[owner?.pid, owner?.port, owner?.nativePid, revision, row],
      ...(run && { async execute(text, checkpoint, operationId) {
        const input = textTemplate === undefined ? text : textTemplate.replaceAll("{input}", () => text);
        if ([...input].length > 4000 || !input.isWellFormed() || input.includes("\0")) {
          throw new HttpError(422, "INVALID_COMMAND_ARGS", "命令展开后的正文超出限制");
        }
        if ((await native.status(owner)).commandPackRevision !== revision) {
          throw new HttpError(409, "CATALOG_STALE", "命令包已更新，请刷新后重新确认");
        }
        return run(input, checkpoint, operationId);
      } }),
    };
  });
}

export function mergeDesktopMenu(commands, menu) {
  const names = new Set(commands.map(row => row.name));
  return [...commands, ...menu.map(row => row.source === "skill" && names.has(row.name)
    ? { ...row, name: "skills:" + row.name } : row)];
}
