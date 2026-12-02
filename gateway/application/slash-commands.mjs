import { clip, HttpError, sha } from "../shared/common.mjs";
import { validRuntimeOperationId } from "../contracts/operation-key.mjs";

function canonical(value) {
  if (Array.isArray(value)) return value.map(canonical);
  if (value && typeof value === "object") {
    return Object.fromEntries(Object.keys(value).sort().map(key => [key, canonical(value[key])]));
  }
  return value;
}
const revision = value => sha(JSON.stringify(canonical(value)));
const local = (id, name, description) => ({ id, name, description, executionKind: "client_local" });
const outline = local("chat.outline", "outline", "打开对话目录");
const model = local("session.model", "model", "选择会话模型");

function snapshot(scopeId, session, native = []) {
  const bindings = new Map();
  const slashCommands = [];
  for (const item of [outline, ...(session.modelSettings ? [model] : []), ...native]) {
    if (bindings.has(item.id)) throw new HttpError(503, "CATALOG_AMBIGUOUS", "命令目录包含重复标识");
    const entry = { id: item.id, name: item.name, description: clip(item.description, 2048), source: item.source ?? "builtin",
      kind: item.executionKind, executionKind: item.executionKind, argsSpec: item.argsSpec ?? "none",
      requiresArgs: item.requiresArgs === true, confirmNeeded: Boolean(item.execute) };
    if (Array.isArray(item.aliases) && item.aliases.length) entry.aliases = item.aliases.filter(alias => typeof alias === "string");
    entry.entryRevision = revision([scopeId, entry, item.definition]);
    bindings.set(item.id, item);
    slashCommands.push(entry);
  }
  slashCommands.sort((a, b) => a.id < b.id ? -1 : a.id > b.id ? 1 : 0);
  const catalogRevision = revision([1, scopeId, slashCommands]);
  const pages = [];
  let page, size = 0;
  for (const entry of slashCommands) {
    const bytes = Buffer.byteLength(JSON.stringify(entry)) + 1;
    if (!page || size + bytes > 128 * 1024) {
      page = [];
      pages.push(page);
      size = 0;
    }
    page.push(entry);
    size += bytes;
  }
  return { bindings, pages, body: { schemaVersion: 1, scopeId, catalogRevision, slashCommands } };
}

export function slashCatalogs(registry, refreshMs = 60_000) {
  const states = new Map();
  const latestScope = new Map();
  function state(session) {
    const scopeId = revision([session.id, session.workspace ?? session.cwd ?? "", session.accountRef ?? "", session.slashCatalogProfile ?? "",
      Boolean(session.modelSettings), Boolean(session.writable && !session.archived)]);
    let slot = states.get(scopeId);
    if (!slot) {
      const { platform, id } = registry.parse(session.id);
      const discover = session.writable && !session.archived && platform.session.discoverSlashCommands;
      slot = { scopeId, modelSettings: session.modelSettings, value: snapshot(scopeId, session), availability: discover ? "unknown" : "available",
        discover: discover && (() => discover(id)), checkedAt: discover ? 0 : Date.now() };
      states.set(scopeId, slot);
    }
    latestScope.set(session.id, scopeId);
    return slot;
  }
  function refresh(slot) {
    if (!slot.discover) return Promise.resolve(slot.value);
    if (!slot.pending) {
      slot.pending = Promise.resolve().then(slot.discover).then(items => {
        const result = snapshot(slot.scopeId, slot, items);
        slot.value = { pages: result.pages, body: result.body };
        slot.availability = "available";
        slot.known = true;
        return result;
      }).catch(error => {
        slot.availability = slot.known ? "stale" : "unavailable";
        throw error;
      }).finally(() => {
        slot.checkedAt = Date.now();
        slot.pending = undefined;
      });
    }
    return slot.pending;
  }
  function catalogHint(slot, active) {
    if (active && slot.discover && Date.now() - slot.checkedAt >= refreshMs) refresh(slot).catch(() => {});
    const catalogRevision = slot.discover && !slot.known ? null : slot.value.body.catalogRevision;
    return { slashCatalogRevision: catalogRevision, slashCatalog: { scopeId: slot.scopeId, catalogRevision, availability: slot.availability } };
  }
  async function load(session, allowStale) {
    const slot = state(session);
    try { return await refresh(slot); }
    catch (error) {
      if (allowStale && slot.known) return slot.value;
      throw error instanceof HttpError ? error : new HttpError(503, "CATALOG_UNAVAILABLE", "暂时无法取得原生命令目录");
    }
  }
  function hint(session, active = false) { return catalogHint(state(session), active); }
  function activeHint(sessionKey) {
    const slot = states.get(latestScope.get(sessionKey));
    if (!slot) return;
    if (!slot.pending && !slot.poll && Date.now() - slot.checkedAt >= refreshMs) {
      const { platform, id } = registry.parse(sessionKey);
      slot.poll = Promise.resolve().then(() => platform.session.describe(id)).then(session => refresh(state(session)))
        .catch(() => { slot.availability = slot.known ? "stale" : "unavailable"; })
        .finally(() => { slot.checkedAt = Date.now(); slot.poll = undefined; });
    }
    return catalogHint(slot, false).slashCatalog;
  }
  async function read(session, cursor) {
    const { body, pages } = await load(session, true);
    let page = 0;
    if (cursor != null) {
      const match = /^([a-f0-9]{64})\.([1-9]\d*)$/.exec(cursor);
      if (!match) throw new HttpError(400, "INVALID_CURSOR", "命令目录游标格式有误");
      if (match[1] !== body.catalogRevision) throw stale(body);
      page = Number(match[2]);
      if (!pages[page]) throw new HttpError(400, "INVALID_CURSOR", "命令目录页码超出范围");
    }
    return { ...body, slashCommands: pages[page],
      ...(pages[page + 1] && { nextCursor: body.catalogRevision + "." + (page + 1) }) };
  }
  const close = () => Promise.allSettled([...states.values()].flatMap(slot => [slot.pending, slot.poll]));
  return { hint, activeHint, read, close,
    async execute(session, input, provision) {
      const { bindings, body } = await load(session, false);
      const entry = body.slashCommands.find(row => row.id === input.commandId);
      if ((input.scopeId && input.scopeId !== body.scopeId) ||
          (input.expectedEntryRevision ? input.expectedEntryRevision !== entry?.entryRevision
            : input.expectedCatalogRevision && input.expectedCatalogRevision !== body.catalogRevision)) {
        throw stale(body);
      }
      const item = bindings.get(input.commandId);
      if (!item?.execute) throw new HttpError(422, "COMMAND_UNSUPPORTED", "此命令不支持在当前会话远程执行");
      const text = input.args?.text ?? "";
      if ((entry.argsSpec === "none" && Object.hasOwn(input.args ?? {}, "text")) || (entry.requiresArgs && !text.trim())) {
        throw new HttpError(422, "INVALID_COMMAND_ARGS", "请按命令定义填写参数");
      }
      const receipt = { operationId: input.operationId, sessionId: session.id, commandId: item.id, scopeId: body.scopeId,
        catalogRevision: body.catalogRevision, entryRevision: entry.entryRevision, receiptState: "uncertain" };
      const result = await item.execute(text, anchor => provision.checkpoint({ ...receipt, ...anchor }), input.operationId);
      return { ...receipt, ...result };
    } };
}

function stale(body) {
  return Object.assign(new HttpError(409, "CATALOG_STALE", "命令定义已更新，请刷新后重新确认"), { catalogRevision: body.catalogRevision });
}

export function validateSlashInput(input) {
  if (!validRuntimeOperationId(input?.operationId)) throw new HttpError(400, "INVALID_OPERATION", "需要有效的操作编号");
  if (typeof input.commandId !== "string" || !/^[\w.:-]{1,160}$/.test(input.commandId)) {
    throw new HttpError(422, "INVALID_COMMAND", "请选择有效命令");
  }
  const fields = ["commandId", "operationId", "scopeId", "expectedCatalogRevision", "expectedEntryRevision", "args"];
  if (Object.keys(input).some(key => !fields.includes(key)) ||
      ["scopeId", "expectedCatalogRevision", "expectedEntryRevision"].some(key => key in input &&
        (typeof input[key] !== "string" || !/^[a-f0-9]{64}$/.test(input[key]))) ||
      ("args" in input && (!input.args || typeof input.args !== "object" || Array.isArray(input.args) ||
        Object.keys(input.args).some(key => key !== "text" || typeof input.args.text !== "string")))) {
    throw new HttpError(422, "INVALID_COMMAND_ARGS", "命令参数格式有误");
  }
}
