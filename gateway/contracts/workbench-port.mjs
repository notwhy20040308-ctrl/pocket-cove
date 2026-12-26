import { basename, resolve } from "node:path";
import { matchWorkbenchRoute } from "./mobile-routes.mjs";
import { HttpError, sha } from "../shared/common.mjs";
import { containsWorkspace, realWorkspace, workspaceKey } from "../shared/workspace-path.mjs";

export const WORKBENCH_CAPABILITY_KEYS = Object.freeze(["projects", "issues", "ideas", "batches", "missions"]);
export const WORKBENCH_OPTIONAL_CAPABILITY_KEYS = Object.freeze(["collab"]);
export const WORKBENCH_PROVIDER_HOP = "workbench_provider";
const DEFAULT_PROJECT_COLOR = "#31675C";
const VALID_PROVIDER_ID = /^[a-z][a-z0-9_-]{0,63}$/;

export function hasConfiguredApmConnection(config) {
  return typeof config?.apmConnectionFile === "string" && config.apmConnectionFile.trim().length > 0;
}

export function validateWorkbenchCapabilities(capabilities, providerId = "unknown") {
  if (!capabilities || typeof capabilities !== "object" || Array.isArray(capabilities)) {
    throw new TypeError(`WorkbenchProvider(${providerId}) capabilities must be a plain object`);
  }
  const normalized = {};
  for (const key of WORKBENCH_CAPABILITY_KEYS) {
    if (typeof capabilities[key] !== "boolean") {
      throw new TypeError(`WorkbenchProvider(${providerId}) capabilities.${key} must be boolean`);
    }
    normalized[key] = capabilities[key];
  }
  for (const key of WORKBENCH_OPTIONAL_CAPABILITY_KEYS) {
    if (capabilities[key] === undefined) {
      normalized[key] = false;
    } else if (typeof capabilities[key] !== "boolean") {
      throw new TypeError(`WorkbenchProvider(${providerId}) capabilities.${key} must be boolean`);
    } else {
      normalized[key] = capabilities[key];
    }
  }
  return normalized;
}

export function validateWorkbenchProvider(provider) {
  if (!provider || typeof provider !== "object") {
    throw new TypeError("WorkbenchProvider must be an object");
  }
  if (typeof provider.id !== "string" || !VALID_PROVIDER_ID.test(provider.id)) {
    throw new TypeError("WorkbenchProvider requires a valid lowercase id");
  }
  if (typeof provider.capabilities !== "function") {
    throw new TypeError(`WorkbenchProvider(${provider.id}) is missing capabilities()`);
  }
  validateWorkbenchCapabilities(provider.capabilities(), provider.id);
  const ctx = provider.projectContext;
  for (const method of ["snapshot", "metadata", "workspaces", "validateWork", "update", "projects", "classify", "summary", "available", "close"]) {
    if (typeof ctx?.[method] !== "function") {
      throw new TypeError(`WorkbenchProvider(${provider.id}) is missing projectContext.${method}`);
    }
  }
  if (typeof provider.handleRoute !== "function") {
    throw new TypeError(`WorkbenchProvider(${provider.id}) is missing handleRoute()`);
  }
  return provider;
}

export function unsupportedCapabilityPayload(capability, providerId, message) {
  return {
    ok: false,
    code: "WORKBENCH_CAPABILITY_UNSUPPORTED",
    error: "WORKBENCH_CAPABILITY_UNSUPPORTED",
    hop: WORKBENCH_PROVIDER_HOP,
    phase: "workbench_dispatch",
    provider: providerId,
    capability,
    upstreamStatus: null,
    retryable: false,
    message: message ?? `当前工作台提供方（${providerId}）未启用 ${capability} 能力`,
  };
}

export function sendWorkbenchJson(res, status, data) {
  if (res.destroyed || res.writableEnded) return;
  let payload = data;
  const headers = {
    "content-type": "application/json; charset=utf-8",
    "cache-control": "no-store",
    "x-content-type-options": "nosniff",
  };
  if (status >= 400 && payload?.ok === false) {
    const code = payload.code ?? payload.error ?? "REQUEST_FAILED";
    const hop = payload.hop ?? WORKBENCH_PROVIDER_HOP;
    payload = {
      ...payload,
      code,
      error: code,
      hop,
      phase: payload.phase ?? "workbench_dispatch",
      upstreamStatus: payload.upstreamStatus ?? null,
      retryable: payload.retryable ?? (status === 429 || status >= 500),
    };
    headers["x-pocket-hop"] = hop;
    headers["x-pocket-error-code"] = code;
  }
  const bytes = Buffer.from(JSON.stringify(payload));
  headers["content-length"] = bytes.length;
  res.writeHead(status, headers).end(bytes);
}

function cleanWorkspacePath(raw) {
  if (typeof raw !== "string") return "";
  const trimmed = raw.trim().replace(/^\\\\\?\\/, "").replace(/^\/\/\?\//, "");
  return trimmed ? resolve(trimmed) : "";
}

function slugifyWorkspace(name, rawPath, usedIds) {
  const cleaned = name
    .toLowerCase()
    .replace(/[^a-z0-9_-]+/g, "-")
    .replace(/^[-_]+|[-_]+$/g, "")
    .slice(0, 48);
  const base = cleaned || ("ws-" + sha(rawPath.toLowerCase()).slice(0, 8));
  if (!usedIds.has(base)) {
    usedIds.add(base);
    return base;
  }
  const unique = `${base.slice(0, 55)}-${sha(rawPath.toLowerCase()).slice(0, 6)}`;
  usedIds.add(unique);
  return unique;
}

export function buildLocalWorkspaceProjects(config = {}) {
  const projects = [];
  const usedIds = new Set();
  const seenRoots = new Set();

  for (const raw of config.defaultWorkspaces ?? []) {
    const cleaned = cleanWorkspacePath(raw);
    if (!cleaned) continue;
    const key = realWorkspace(cleaned) ?? cleaned.toLowerCase();
    if (seenRoots.has(key)) continue;
    seenRoots.add(key);
    const normalized = cleaned.replaceAll("\\", "/");
    const label = basename(cleaned) || normalized;
    const id = slugifyWorkspace(label, normalized, usedIds);
    projects.push({
      id,
      name: label,
      color: DEFAULT_PROJECT_COLOR,
      workspace: normalized,
      workspaceRoots: [normalized],
      selectable: true,
      source: "local_workspace",
    });
  }

  for (const peer of Object.values(config.projectPeers ?? {})) {
    if (!peer || typeof peer.id !== "string" || !peer.id || usedIds.has(peer.id)) continue;
    usedIds.add(peer.id);
    projects.push({
      id: peer.id,
      name: typeof peer.name === "string" && peer.name.trim() ? peer.name.trim() : peer.id,
      color: DEFAULT_PROJECT_COLOR,
      selectable: true,
      source: "project_peer",
    });
  }

  return projects;
}

function defaultLocalPathIndex(projects) {
  const roots = projects
    .flatMap(project => {
      const list = Array.isArray(project.workspaceRoots)
        ? project.workspaceRoots
        : [project.workspace].filter(Boolean);
      return list.map(root => [realWorkspace(root), project.id]);
    })
    .filter(([root]) => Boolean(root));

  return {
    signature: roots,
    resolve(workspace) {
      const key = realWorkspace(workspace);
      if (key) {
        let bestLength = -1;
        let winner;
        for (const [root, id] of roots) {
          if (root.length < bestLength || !containsWorkspace(root, key)) continue;
          if (root.length > bestLength) {
            bestLength = root.length;
            winner = id;
          } else if (winner !== id) {
            winner = null;
          }
        }
        if (bestLength >= 0) {
          return winner
            ? { projectId: winner, projectSource: "cwd_prefix" }
            : { projectId: null, projectSource: "unassigned", projectReason: "root_conflict" };
        }
      }
      return {
        projectId: null,
        projectSource: "unassigned",
        projectReason: workspace ? "unregistered_path" : "missing_workspace",
      };
    },
  };
}

export function createLocalWorkspaceProjectContext({ config = {}, overrides, createPathIndex } = {}) {
  const configuredProjects = buildLocalWorkspaceProjects(config);
  function currentProjects() {
    const registered = overrides?.localProjects?.() ?? [];
    if (!registered.length) return configuredProjects;
    const roots = new Set(registered.map(row=>workspaceKey(row.workspace)));
    const ids = new Set(registered.map(row=>row.id));
    return [
      ...configuredProjects.filter(p => !ids.has(p.id) && !roots.has(workspaceKey(p.workspace))),
      ...registered.map(({id,name,workspace,archived,coordinator}) => ({
        id,name,workspace,workspaceRoots:[workspace],selectable:!archived,registered:true,
        source:"local_workspace",color:DEFAULT_PROJECT_COLOR,coordinator,
      })),
    ];
  }
  const pathBuilder = createPathIndex ? createPathIndex() : async projects => defaultLocalPathIndex(projects);
  let closed = false;

  const baseState = () => ({
    schemaVersion: 1,
    available: true,
    stale: false,
    projects: currentProjects(),
    tasks: [],
    bindings: [],
    sessionProjectBindings: [],
  });

  const projectState = {
    async snapshot() { return baseState(); },
    cached() { return baseState(); },
    close() {},
  };

  function withManual(state) {
    const { manual, revision } = overrides?.snapshot() ?? { manual: new Map(), revision: 0 };
    const projectRevision = sha(JSON.stringify([state.bindingRevision, revision, [...manual]])).slice(0, 24);
    return { ...state, manual, projectRevision };
  }

  async function snapshot() {
    const state = baseState();
    const pathIndex = await pathBuilder(state.projects);
    const bindingRevision = sha(JSON.stringify([state.projects, pathIndex.signature]));
    return withManual({ ...state, pathIndex, bindingRevision });
  }

  function metadata(state) {
    const projects = new Map(state.projects.map(project => [project.id, project]));
    const pathResults = new Map();
    function classify({ id, workspace, cwd }) {
      const manual = state.manual.get(id);
      if (manual) return { projectId: manual.id, projectSource: "manual" };
      const path = workspace || cwd;
      if (!pathResults.has(path)) pathResults.set(path, state.pathIndex.resolve(path));
      return pathResults.get(path);
    }
    return session => {
      const fields = classify(session);
      const project = fields.projectId && (projects.get(fields.projectId) ?? state.manual.get(session.id));
      return {
        workTitle: undefined,
        fields: {
          ...fields,
          projectRevision: state.projectRevision,
          ...(project ? { project: { id: project.id, name: project.name ?? project.id, color: project.color ?? DEFAULT_PROJECT_COLOR } } : {}),
        },
      };
    };
  }

  async function workspaces() {
    return currentProjects().filter(p=>p.selectable!==false).flatMap(project =>
      Array.isArray(project.workspaceRoots) ? project.workspaceRoots : [project.workspace].filter(Boolean));
  }

  const pending = new Map();
  function update(key, input, readSession) {
    const next = (pending.get(key) ?? Promise.resolve()).catch(() => {}).then(() => apply(key, input, readSession));
    pending.set(key, next);
    return next.finally(() => { if (pending.get(key) === next) pending.delete(key); });
  }

  async function apply(key, input, readSession) {
    const { operationId, action, projectId } = input ?? {};
    if (typeof operationId !== "string" || !/^[A-Za-z0-9._:-]{1,128}$/.test(operationId) ||
        !["set", "clear", "auto"].includes(action) ||
        (action === "set" ? typeof projectId !== "string" || !projectId : projectId != null)) {
      throw new HttpError(400, "INVALID_PROJECT_OVERRIDE", "请提供归类操作编号和有效的项目选择");
    }
    if (!overrides) {
      throw new HttpError(503, "PROJECT_STATE_UNAVAILABLE", "项目归类存储暂不可用");
    }
    const prior = overrides.replay(key, input);
    if (prior) return prior;
    const [state, session] = await Promise.all([snapshot(), readSession(key)]);
    const project = state.projects.find(item => item.id === projectId && item.selectable !== false);
    if (action === "set" && !project) {
      throw new HttpError(404, "PROJECT_NOT_FOUND", "项目目录已更新，请重新选择");
    }
    return overrides.commit(key, input, project?.name, () => {
      const updated = withManual(state);
      return { sessionId: key, ...metadata(updated)(session).fields, revision: updated.projectRevision };
    });
  }

  async function validateWork() {
    throw new HttpError(503, "PROJECT_STATE_UNAVAILABLE", "当前工作台未接入任务账本");
  }

  return {
    projectState,
    snapshot,
    metadata,
    workspaces,
    validateWork,
    update,
    async projects() {
      return (await snapshot()).projects;
    },
    async classify(session) {
      const state = await snapshot();
      return metadata(state)(session).fields;
    },
    async summary() {
      const state = await snapshot();
      return {
        available: Boolean(state.available),
        stale: Boolean(state.stale),
        projectCount: state.projects.length,
        projectRevision: state.projectRevision,
      };
    },
    async available() {
      return Boolean((await snapshot()).available);
    },
    close() {
      if (closed) return;
      closed = true;
      projectState.close();
      overrides?.close();
    },
  };
}

function emptyNativeMissionsResponse() {
  return {
    ok: true,
    source: "gateway_native",
    missions: [],
    summary: {
      total_missions: 0,
      active_missions: 0,
      ended_missions: 0,
      total_members: 0,
      working_members: 0,
      standby_members: 0,
      attention_members: 0,
      ended_members: 0,
      total_tokens: 0,
      total_calls: 0,
    },
    alerts: [],
    next_cursor: 0,
  };
}

export function createLocalWorkspaceProvider({
  config = {},
  coordination,
  overrides,
  createPathIndex,
  readNativeMissions,
  respond = sendWorkbenchJson,
} = {}) {
  const id = "local-workspace";
  const caps = Object.freeze({
    projects: true,
    issues: false,
    ideas: false,
    batches: false,
    missions: true,
    collab: false,
  });
  const projectContext = createLocalWorkspaceProjectContext({ config, overrides, createPathIndex });

  return validateWorkbenchProvider({
    id,
    async readCoordinators() {
      const projects = await projectContext.projects();
      return {available:true,items:projects.filter(p=>p.selectable && p.coordinator).map(p=>({
        project:p.name,sessionId:p.coordinator,label:p.name,aliases:[],roles:[],
      }))};
    },
    capabilities() {
      return { ...caps };
    },
    projectContext,
    async handleRoute(req, res, url, routeContext = {}) {
      const match = matchWorkbenchRoute(req.method, url.pathname + url.search);
      if (!match?.proxy) return false;
      if (match.area === "missions" && match.kind === "collection" && req.method === "GET") {
        const activeCoordination = routeContext.coordination ?? coordination;
        const payload = readNativeMissions
          ? await readNativeMissions({ coordination: activeCoordination, config, searchParams: url.searchParams })
          : emptyNativeMissionsResponse();
        respond(res, 200, payload);
        return true;
      }
      const capability = match.area;
      const detail = match.area === "missions"
        ? "本机轻量工作台仅提供原生子代理实时编队视图，未启用远程结项或急停控制"
        : `当前未配置外部工程账本，${capability} 功能已自动隐藏`;
      respond(res, 501, unsupportedCapabilityPayload(capability, id, detail));
      return true;
    },
    close() {
      projectContext.close();
    },
  });
}
