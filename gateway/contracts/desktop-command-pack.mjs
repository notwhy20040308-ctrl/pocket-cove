// Capability names describe operations that the host can authorize on the current thread.
// Command authors can bind any number of names to an existing capability.
export const commandEffects = Object.freeze(["context.compact", "goal.create", "message.enqueue"]);
const reserved = new Map([
  ["session.goal", ["goal", "goal.create"]],
  ["session.compact", ["compact", "context.compact"]],
]);
const string = (value, limit) => typeof value === "string" && value.isWellFormed() &&
  value.length <= limit && !value.includes("\0");

export function commandDefinitions(rows) {
  if (!Array.isArray(rows) || rows.length > 40) throw new Error("Expected at most 40 command definitions");
  const names = new Set(["model", "outline", "status", "mcp", "pet"]);
  const ids = new Set();
  return rows.map(row => {
    if (!row || typeof row !== "object") throw new Error("Invalid command definition");
    const { id, name, description, effect, argsSpec = "none", requiresArgs = false, textTemplate } = row;
    const native = reserved.get(id);
    if (!string(name, 64) || !/^[a-z][a-z0-9-]*$/.test(name) ||
        (native ? name !== native[0] || effect !== native[1] :
          id !== "pack." + name || name === "goal" || name === "compact") ||
        !string(description, 240) || !description.trim() || !commandEffects.includes(effect) ||
        !["none", "text"].includes(argsSpec) || typeof requiresArgs !== "boolean" ||
        (requiresArgs && argsSpec === "none") || ids.has(id) || names.has(name)) throw new Error("Invalid or conflicting command: " + id);
    if (Object.keys(row).some(k => !["id","name","description","effect","argsSpec","requiresArgs","textTemplate"].includes(k))) {
      throw new Error("Unknown command field");
    }
    if (textTemplate !== undefined && (!string(textTemplate, 4000) || !textTemplate.trim())) throw new Error("Invalid command template");
    if (effect === "context.compact" && (argsSpec !== "none" || textTemplate !== undefined)) throw new Error("Compact takes no arguments");
    if (effect !== "context.compact" && !requiresArgs && !textTemplate?.replaceAll("{input}", "").trim()) throw new Error("Missing command input");
    if (argsSpec === "text" && textTemplate !== undefined && !textTemplate.includes("{input}")) throw new Error("Template drops supplied input");
    ids.add(id); names.add(name);
    return { id,name,description,effect,argsSpec,requiresArgs,...(textTemplate !== undefined && {textTemplate}) };
  });
}
