import { HttpError } from "../../shared/common.mjs";
import { json } from "../../http/json-response.mjs";
import { ideaProjects } from "./idea-projects.mjs";
import { readApmConnection } from "./project-source.mjs";

const root = "/api/workbench";
const collections = new Set(["issues", "ideas", "batches"]);
const batchActions = new Set(["issues", "l1", "freeze", "verify", "release"]);
const id = /^[A-Za-z0-9_-]{1,128}$/;
const missionQuery = ["project", "state", "include_ended", "include_native", "after", "limit"];
const missions = "/api/swarm/missions";
const maxBody = 128 * 1024;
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
  const code = [parsed.code, parsed.error, detail.code, detail.error].find(machineCode);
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

function missionList(searchParams) {
  const query = new URLSearchParams(queryFor(searchParams, missionQuery));
  // The deployed APM also accepts the older spelling of the native-member filter.
  if (query.has("include_native")) query.set("include_native_subagents", query.get("include_native"));
  return missions + (query.size ? "?" + query : "");
}

export function workbenchTarget(method, { pathname, search, searchParams }) {
  if (!pathname.startsWith(root + "/") || (method !== "GET" && search)) return;
  const [area, item, action, ...extra] = pathname.slice(root.length + 1).split("/");
  if (extra.length) return;
  if (area === "missions") {
    if (method === "GET" && item === undefined) return missionList(searchParams);
    if (method === "POST" && id.test(item ?? "") && (action === "settle" || action === "halt")) {
      return missions + "/" + item + "/" + action;
    }
    return;
  }
  if (!collections.has(area)) return;
  if (item === undefined && (method === "GET" || method === "POST")) return "/api/" + area + search;
  if (!id.test(item ?? "")) return;
  if (method === "PATCH" && action === undefined && area !== "batches") return "/api/" + area + "/" + item;
  if (method === "POST" && (
    area === "ideas" && action === "promote" || area === "batches" && batchActions.has(action)
  )) return "/api/" + area + "/" + item + "/" + action;
}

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

export function workbenchProxy(config) {
  const projects = ideaProjects(config.apmIdeaProjectRefs);
  return async (req, res, url) => {
    const path = workbenchTarget(req.method, url);
    if (!path) return false;
    if (req.method !== "GET" && config.holdSessionWrites) {
      throw new HttpError(503, "SESSION_WRITES_HELD", "正在切换网关，请稍后提交");
    }
    let payload = req.method === "GET" ? undefined : await requestBody(req);
    const missionWrite = req.method === "POST" && path.startsWith(missions + "/");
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
    let connection;
    try { if (config.apmConnectionFile) connection = await readApmConnection(config.apmConnectionFile); }
    catch { /* An invalid or absent connection file is reported as missing configuration. */ }
    function forward({ status, body, retry }) {
      if (retry !== undefined) res.setHeader("retry-after", retry);
      const validateList = req.method === "GET" && status === 200 && collections.has(url.pathname.slice(root.length + 1));
      json(res, status, body, { validator: validateList });
    }
    if (!connection) {
      forward(failure(503, "APM_NOT_CONFIGURED", "尚未配置本机 APM 服务"));
      return true;
    }
    const signal = AbortSignal.timeout(config.apmProxyTimeoutMs ?? 10000);
    async function call(upstreamPath) {
      let response;
      try {
        response = await fetch(connection.origin + upstreamPath, {
          method: req.method, body: payload, signal, redirect: "error",
          headers: { ...connection.headers, ...(payload !== undefined && { "content-type": "application/json" }),
            ...(missionWrite && { "x-pocket-mobile": "1" }) },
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
    const ideaList = req.method === "GET" && url.pathname === root + "/ideas";
    const group = ideaList && projects.groupFor(url.searchParams.getAll("project").at(-1));
    if (group) {
      const pages = await Promise.all(group.refs.map(ref => {
        const params = new URLSearchParams(url.searchParams);
        params.set("project", ref);
        return call("/api/ideas?" + params);
      }));
      const error = pages.find(page => page.status >= 400);
      if (error) forward(error);
      else if (pages.some(page => page.body.ok !== true || !Array.isArray(page.body.items) ||
          page.body.items.some(idea => !plainObject(idea) || typeof idea.id !== "string")))
        forward(invalidResponse(200));
      else forward({ ...pages[0], body: projects.merge(group, pages.map(page => page.body)) });
      return true;
    }
    const result = await call(path);
    if (result.status < 400) {
      if (ideaList && Array.isArray(result.body.items)) result.body.items = result.body.items.map(projects.projectIdea);
      if ((url.pathname === root + "/ideas" || url.pathname.startsWith(root + "/ideas/")) && result.body.idea)
        result.body.idea = projects.projectIdea(result.body.idea);
    }
    if (req.method === "GET" && (path === missions || path.startsWith(missions + "?")) && result.status < 400) {
      const value = result.body;
      const valid = value.ok === true && Array.isArray(value.missions) && Array.isArray(value.alerts) &&
        value.summary && typeof value.summary === "object" && !Array.isArray(value.summary) &&
        Number.isSafeInteger(value.next_cursor) && value.next_cursor >= 0;
      forward(valid ? result : invalidResponse(result.status));
    } else {
      forward(result);
    }
    return true;
  };
}
