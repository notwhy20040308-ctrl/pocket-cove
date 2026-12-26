import { HttpError, createInFlightCoalescer } from "../../shared/common.mjs";
import { timed } from "../../runtime/request-timing.mjs";
import { roleCollection, validRoleChange } from "../../contracts/coordinator-roles.mjs";
import { json } from "../../http/json-response.mjs";
import { matchWorkbenchRoute, maxRequest, workbenchCollectionNames, workbenchRoot } from "../../contracts/mobile-routes.mjs";
import { ledgerProjects } from "./ledger-projects.mjs";
import { readApmConnection } from "./project-source.mjs";

const root = workbenchRoot;
const collections = new Set(workbenchCollectionNames);
const missionQuery = ["project", "state", "include_ended", "include_native", "after", "limit"];
const missions = "/api/swarm/missions";
const maxBody = maxRequest;
const maxResponse = 2 * 1024 * 1024;

const failure = (status, error, message, upstreamStatus = null, hop = "gateway_bff") =>
  ({ status, body: { ok: false, code: error, error, message, hop, phase: "apm_fetch", upstreamStatus } });
const invalidResponse = (status) => failure(502, "APM_INVALID_RESPONSE", "APM 返回的数据格式有误", status, "apm");
const machineCode = value => typeof value === "string" && /^[A-Za-z][A-Za-z0-9_-]{0,95}$/.test(value);
const receiptId = value => typeof value === "string" && /^[A-Za-z0-9._:-]{1,128}$/.test(value);
const plainObject = value => value !== null && typeof value === "object" && !Array.isArray(value);

function pickFields(value, fields) {
  if (!plainObject(value)) return {};
  return Object.fromEntries(Object.entries(fields)
    .filter(([key, valid]) => valid(value[key]))
    .map(([key]) => [key, value[key]]));
}

function publicReceipt(value, allowMessage) {
  const result = pickFields(value, {
    operation_id: receiptId, operationId: receiptId, reference: receiptId, mission_id: receiptId,
    status: machineCode, receiptState: machineCode, code: machineCode, phase: machineCode,
    partial: item => typeof item === "boolean", revision: Number.isSafeInteger,
  });
  const memberFields = { member_id: receiptId, code: machineCode, reason: machineCode, outcome: machineCode,
    landed_commit: item => typeof item === "string" && /^[a-f0-9]{7,64}$/i.test(item),
    changed_files_count: Number.isSafeInteger };
  for (const list of ["settled", "failed", "skipped"]) {
    if (!Array.isArray(value[list])) continue;
    result[list] = value[list].slice(0, 128).flatMap(item => {
      const member = pickFields(item, memberFields);
      if (!member.member_id) return [];
      if (allowMessage && typeof item.message === "string") member.message = item.message.slice(0, 240);
      return [member];
    });
  }
  return result;
}

function upstreamFailure(response, parsed) {
  const detail = plainObject(parsed.detail) ? parsed.detail : {};
  const headerCode = [
    response.headers?.get("x-workbench-error-code"),
    response.headers?.get("x-apm-error-code"),
    response.headers?.get("x-pocket-error-code"),
  ].find(machineCode);
  const code = [parsed.code, parsed.error, detail.code, detail.error, headerCode].find(machineCode);
  const serverError = response.status >= 500;
  const businessMessage = parsed.message ?? detail.message;
  const result = failure(response.status, code ?? (serverError ? "APM_INTERNAL_ERROR" : "APM_REQUEST_FAILED"),
    serverError ? "APM 处理请求失败" : typeof businessMessage === "string" ? businessMessage.slice(0, 240)
      : "APM 未接受此请求", response.status, "apm");
  const phase = [parsed.phase, detail.phase].find(machineCode);
  const retryable = [parsed.retryable, detail.retryable].find(value => typeof value === "boolean");
  result.body = { ...publicReceipt({ ...detail, ...parsed }, !serverError), ...result.body,
    phase: phase ?? result.body.phase };
  if (retryable !== undefined) result.body.retryable = retryable;
  const receipt = parsed.receipt ?? detail.receipt;
  if (plainObject(receipt)) {
    const exposed = publicReceipt(receipt, !serverError);
    if (Object.keys(exposed).length) result.body.receipt = exposed;
  }
  return result;
}

function retryAfter(value) {
  if (typeof value !== "string") return;
  if (/^\d{1,16}$/.test(value)) return value;
  if (value.length === 29 && new Date(value).toUTCString() === value) return value;
}

export async function readWorkbenchResponse(response) {
  if (!response.body || !/^application\/(?:json|[^;]+\+json)(?:\s*;|$)/i.test(response.headers.get("content-type") ?? "")) {
    await response.body?.cancel();
    return;
  }
  const chunks = [];
  let size = 0;
  for await (const chunk of response.body) {
    size += chunk.length;
    if (size > maxResponse) return;
    chunks.push(chunk);
  }
  try {
    const data = JSON.parse(Buffer.concat(chunks, size));
    return data && typeof data === "object" && !Array.isArray(data) ? data : undefined;
  } catch { return; }
}

function queryFor(searchParams, names) {
  const params = new URLSearchParams();
  for (const name of names) if (searchParams.has(name)) params.set(name, searchParams.get(name));
  return params.size ? "?" + params : "";
}

function missionList(searchParams, { forceUpstreamIncludeNative } = {}) {
  const query = new URLSearchParams(queryFor(searchParams, missionQuery));
  if (forceUpstreamIncludeNative !== undefined && !query.has("include_native")) {
    query.set("include_native", String(forceUpstreamIncludeNative));
  } else if (forceUpstreamIncludeNative !== undefined && !["false", "0"].includes((query.get("include_native") ?? "").toLowerCase())) {
    query.set("include_native", String(forceUpstreamIncludeNative));
  }
  // The deployed APM also accepts the older spelling of the native-member filter.
  if (query.has("include_native")) query.set("include_native_subagents", query.get("include_native"));
  return missions + (query.size ? "?" + query : "");
}

export function workbenchTarget(method, { pathname, search, searchParams }, options) {
  const match = matchWorkbenchRoute(method, pathname + search);
  if (!match?.proxy) return;
  if (match.area === "missions") {
    return match.kind === "collection" ? missionList(searchParams, options) : missions + "/" + match.item + "/" + match.action;
  }
  if (match.area === "collab") {
    if (match.kind === "collection") return "/api/collab/topics" + search;
    if (match.kind === "item") return "/api/collab/topics/" + match.item + search;
    return "/api/collab/topics/" + match.item + "/" + match.action + (method === "GET" ? search : "");
  }
  if (match.kind === "collection") return "/api/" + match.area + search;
  if (match.kind === "item") return "/api/" + match.area + "/" + match.item;
  return "/api/" + match.area + "/" + match.item + "/" + match.action;
}

const target = workbenchTarget;

async function requestBody(req) {
  const chunks = [];
  let size = 0;
  for await (const chunk of req.iterator({ destroyOnReturn: false })) {
    size += chunk.length;
    if (size > maxBody) throw new HttpError(413, "BODY_TOO_LARGE", "请求正文过大");
    chunks.push(chunk);
  }
  return Buffer.concat(chunks, size);
}

export function workbenchProxy(config, options = {}) {
  const projects = ledgerProjects(config.apmProjectRefs ?? config.apmIdeaProjectRefs);
  let join = createInFlightCoalescer();
  function invalidate() { join = createInFlightCoalescer(); }
  async function handle(req, res, url, routeContext = {}) {
    const path = target(req.method, url, options);
    if (!path) return false;
    if (req.method !== "GET" && config.holdSessionWrites) {
      throw new HttpError(503, "SESSION_WRITES_HELD", "正在切换网关，请稍后提交");
    }
    let payload = req.method === "GET" ? undefined : await requestBody(req);
    if (path === "/api/" + roleCollection) {
      let input;
      try { input = JSON.parse(payload); }
      catch { throw new HttpError(400, "INVALID_ROLE", "请提供有效的统筹信息"); }
      if (input?.gatewayId !== routeContext.gatewayId)
        throw new HttpError(409, "GATEWAY_MISMATCH", "电脑已切换，请刷新项目后重试");
      if (!validRoleChange(input, routeContext.gatewayId))
        throw new HttpError(400, "INVALID_ROLE", "请核对项目、职责和会话");
    }
    const missionWrite = req.method === "POST" && path.startsWith(missions + "/");
    const collabRoute = url.pathname === root + "/collab" || url.pathname.startsWith(root + "/collab/");
    const stopping = missionWrite && path.endsWith("/halt");
    if (stopping && payload.length) {
      let input;
      try { input = JSON.parse(payload); }
      catch { throw new HttpError(400, "INVALID_MISSION_HALT", "请提供有效的停止参数"); }
      if (!input || typeof input !== "object" || Array.isArray(input)) {
        throw new HttpError(400, "INVALID_MISSION_HALT", "请提供有效的停止参数");
      }
      if (Object.hasOwn(input, "force") && input.force !== false) {
        throw new HttpError(403, "FORCE_HALT_FORBIDDEN", "手机端仅可请求普通停止");
      }
      payload = JSON.stringify(input);
    }
    function forward({ status, body, retry }) {
      if (retry !== undefined) res.setHeader("retry-after", retry);
      const validateList = req.method === "GET" && status === 200 && collections.has(url.pathname.slice(root.length + 1));
      json(res, status, body, { validator: validateList });
    }
    const unavailable = () => failure(503, "APM_NOT_CONFIGURED", "尚未配置本机 APM 服务");
    async function connect() {
      if (!config.apmConnectionFile) return;
      return readApmConnection(config.apmConnectionFile).catch(() => undefined);
    }
    async function call(upstreamPath, connection) {
      const signal = AbortSignal.timeout(config.apmProxyTimeoutMs ?? 10000);
      let response;
      try {
        response = await fetch(connection.origin + upstreamPath, {
          method: req.method, body: payload, signal, redirect: "error",
          headers: { ...connection.headers, "x-workbench-client": "mobile",
            ...(payload !== undefined && { "content-type": "application/json" }),
            ...((missionWrite || collabRoute) && { "x-pocket-mobile": "1" }),
            ...(collabRoute && routeContext.gatewayId && { "x-pocket-gateway-id": routeContext.gatewayId }) },
        });
        const parsed = await readWorkbenchResponse(response);
        if (!parsed) return invalidResponse(response.status);
        const retry = retryAfter(response.headers.get("retry-after"));
        const result = response.ok ? { status: response.status, body: parsed } : upstreamFailure(response, parsed);
        return { ...result, retry };
      } catch (error) {
        if (signal.aborted || error.name === "TimeoutError") return failure(504, "APM_TIMEOUT", "等待本机 APM 响应超时");
        if (response) return invalidResponse(response.status);
        return failure(503, "APM_OFFLINE", "本机 APM 服务暂未连通");
      }
    }
    if (req.method === "GET" && (path === missions || path.startsWith(missions + "?"))) {
      // The upstream query can be identical with or without the local native
      // projection. Include the caller's filter in the shared response key.
      const key = JSON.stringify([routeContext.gatewayId, path, url.searchParams.get("include_native")]);
      const result = await timed("missions", () => join(key, undefined, async () => {
        const connection = await connect();
        if (!connection) return unavailable();
        const native = options.readNative?.(url.searchParams, routeContext);
        // A failed APM request still owns the HTTP error and Retry-After.
        const observed = native && Promise.resolve(native).then(value => ({ value }), error => ({ error }));
        const result = await timed("apm", () => call(path, connection));
        if (result.status >= 400) return result;
        const value = result.body;
        if (!(value.ok === true && Array.isArray(value.missions) && Array.isArray(value.alerts) &&
            plainObject(value.summary) && Number.isSafeInteger(value.next_cursor) && value.next_cursor >= 0)) {
          return invalidResponse(result.status);
        }
        if (!options.mergeMissions) return result;
        const snapshot = await observed;
        if (snapshot?.error) throw snapshot.error;
        const body = await options.mergeMissions(value, url.searchParams, routeContext, snapshot?.value);
        return { ...result, body };
      }));
      forward(result);
      return true;
    }
    const connection = await connect();
    if (!connection) { forward(unavailable()); return true; }
    const ledger = ["issues", "ideas"].find(name => url.pathname === root + "/" + name);
    const ledgerList = req.method === "GET" && ledger;
    const group = ledgerList && projects.groupFor(url.searchParams.getAll("project").at(-1));
    if (group) {
      const pages = await Promise.all(group.refs.map(ref => {
        const params = new URLSearchParams(url.searchParams);
        params.set("project", ref);
        return call("/api/" + ledger + "?" + params, connection);
      }));
      const error = pages.find(page => page.status >= 400);
      if (error) forward(error);
      else if (pages.some(page => page.body.ok !== true || !Array.isArray(page.body.items) ||
          page.body.items.some(idea => !plainObject(idea) || typeof idea.id !== "string")))
        forward(invalidResponse(200));
      else forward({ ...pages[0], body: projects.merge(group, pages.map(page => page.body)) });
      return true;
    }
    const result = await call(path, connection);
    if (req.method !== "GET") invalidate();
    if (result.status < 400) {
      if (collabRoute && req.method === "GET" && typeof options.enrichCollab === "function") {
        result.body = await options.enrichCollab(result.body, routeContext);
      }
      if (ledgerList && Array.isArray(result.body.items)) result.body.items = result.body.items.map(projects.projectRecord);
      for (const kind of ["issue", "idea"]) {
        const collection = root + "/" + kind + "s";
        if ((url.pathname === collection || url.pathname.startsWith(collection + "/")) && result.body[kind])
          result.body[kind] = projects.projectRecord(result.body[kind]);
      }
    }
    forward(result);
    return true;
  }
  handle.invalidate = invalidate;
  return handle;
}
