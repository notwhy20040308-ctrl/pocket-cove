import { apmServiceProjectSource } from "./project-source.mjs";
import { createWorktreeIndex, projectRoots } from "./project-worktrees.mjs";
import { splitSessionKey } from "../../contracts/session-key.mjs";
import { HttpError, sha } from "../../shared/common.mjs";
import { posix, win32 } from "node:path";
import { containsWorkspace, workspaceKey } from "../../shared/workspace-path.mjs";

// Retired worktrees can already be gone. Compare their recorded paths without
// resolving links, looking for repositories or adding them to the live index.
function recordedPath(value) {
  const key = workspaceKey(value);
  if (/^[a-z]:\/|^\/\//.test(key)) return workspaceKey(win32.normalize(key));
  return key.startsWith("/") ? workspaceKey(posix.normalize(key)) : "";
}

function archivedMembership(state, projects, assignments) {
  if (!Array.isArray(state.archivedProjects)) return;
  const archived = state.archivedProjects.filter(p => typeof p?.id === "string" && p.id && !projects.has(p.id));
  if (!archived.length) return;
  const ids = new Set(archived.map(p => p.id));
  // Longest root wins. A live registration wins a tie when an old root is reused.
  const roots = [...state.projects, ...archived].flatMap(p =>
    projectRoots(p).map(path => ({ root: recordedPath(path), archived: ids.has(p.id) })))
    .sort((a, b) => b.root.length - a.root.length);
  return ({ id, workspace, cwd }) => {
    const manual = state.manual.get(id);
    if (manual) return ids.has(manual.id); // An explicit clear also overrides the path.
    if (assignments.has(id)) return false;
    const path = recordedPath(workspace || cwd);
    return roots.find(({ root }) => containsWorkspace(root, path))?.archived === true;
  };
}

function add(map, key, value) {
  if (!map.has(key)) map.set(key, new Set());
  map.get(key).add(value);
}

export function createProjectContext(config, overrides, projectState = apmServiceProjectSource(config.apmConnectionFile)) {
  const paths = createWorktreeIndex();

  function withManual(state) {
    const { manual, revision } = overrides?.snapshot() ?? { manual: new Map(), revision: 0 };
    const projectRevision = sha(JSON.stringify([state.bindingRevision, revision, [...manual]])).slice(0, 24);
    return { ...state, manual, projectRevision };
  }

  async function snapshot(options) {
    const state = await projectState.snapshot(options);
    const pathIndex = await paths(state.projects);
    const bindingRevision = sha(JSON.stringify([state.projects, state.bindings, state.tasks.map(t => [t.id, t.projectId, t.generation]),
      state.sessionProjectBindings, pathIndex.signature, state.archivedProjects]));
    return withManual({ ...state, pathIndex, bindingRevision });
  }

  function metadata(state) {
    const tasks = new Map(state.tasks.map(task => [task.id, task]));
    const projects = new Map(state.projects.map(project => [project.id, project]));
    const assignments = new Map();
    const taskBindings = new Map();
    for (const { sessionId, taskId, generation } of state.bindings) {
      const task = tasks.get(taskId);
      if (!task || !splitSessionKey(sessionId) || generation != null && task.generation != null && generation !== task.generation) continue;
      add(taskBindings, sessionId, taskId);
      if (!Array.isArray(state.sessionProjectBindings) && projects.has(task.projectId) &&
          !["verified", "done", "cancelled", "paused"].includes(task.stage)) add(assignments, sessionId, task.projectId);
    }
    for (const row of state.sessionProjectBindings ?? []) {
      if (splitSessionKey(row.sessionId) && projects.has(row.projectId) && row.active !== false && row.valid !== false) {
        add(assignments, row.sessionId, row.projectId);
      }
    }
    const pathResults = new Map();
    function classify({ id, workspace, cwd }) {
      const manual = state.manual.get(id);
      if (manual) return { projectId: manual.id, projectSource: "manual" };
      const ids = assignments.get(id);
      if (ids?.size === 1) return { projectId: [...ids][0], projectSource: "apm_mission" };
      if (ids?.size > 1) return { projectId: null, projectSource: "unassigned", projectReason: "binding_conflict" };
      const path = workspace || cwd;
      if (!pathResults.has(path)) pathResults.set(path, state.pathIndex.resolve(path));
      return pathResults.get(path);
    }
    function describe(session) {
      const taskIds = taskBindings.get(session.id);
      const task = taskIds?.size === 1 ? tasks.get([...taskIds][0]) : undefined;
      const fields = classify(session);
      const project = fields.projectId && (projects.get(fields.projectId) ?? state.manual.get(session.id));
      return {
        workTitle: task?.title,
        fields: { ...fields, projectRevision: state.projectRevision,
          ...(project ? { project: { id: project.id, name: project.name ?? project.id, color: project.color ?? "#31675C" } } : {}),
          ...(task ? { apm: { taskId: task.id, taskTitle: task.title, stage: task.stage, updatedAt: task.updatedAt } } : {}),
        },
      };
    }
    describe.inArchivedProject = archivedMembership(state, projects, assignments);
    return describe;
  }

  async function workspaces({refresh = true, registeredOnly = false} = {}) {
    const state = await projectState.snapshot({refresh});
    return state.projects.filter(p => p.selectable !== false && !p.archived &&
      (!registeredOnly || p.registered === true)).flatMap(projectRoots);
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
    const prior = overrides.replay(key, input);
    if (prior) return prior;
    const [state, session] = await Promise.all([snapshot({ fresh: action === "set" }), readSession(key)]);
    if (action === "set" && !state.available) throw new HttpError(503, "PROJECT_STATE_UNAVAILABLE", "项目目录暂不可用");
    const project = state.projects.find(p => p.id === projectId && p.selectable !== false);
    if (action === "set" && !project) throw new HttpError(404, "PROJECT_NOT_FOUND", "项目目录已更新，请重新选择");
    return overrides.commit(key, input, project?.name, () => {
      const updated = withManual(state);
      return { sessionId: key, ...metadata(updated)(session).fields, revision: updated.projectRevision };
    });
  }

  async function validateWork(work, peer) {
    const state = await projectState.snapshot({ fresh: true });
    if (!state.available) {
      throw new HttpError(503, "PROJECT_STATE_UNAVAILABLE", "正等待项目状态回读");
    }
    const task = state.tasks.find(({ id }) => id === work.taskId);
    if (!task || task.projectId !== work.projectId || !["in_progress", "waiting"].includes(task.stage)) {
      throw new HttpError(409, "TASK_CONTEXT_CHANGED", "任务已更新，请沿当前事项接续");
    }
    const generation = task.generation ?? state.bindings.find(({ taskId }) => taskId === task.id)?.generation;
    if (generation !== work.generation) {
      throw new HttpError(409, "TASK_CONTEXT_CHANGED", "任务执行代次已更新，请核对当前负责人");
    }
    if (peer && !state.bindings.some(({ sessionId, taskId }) => sessionId === peer && taskId === task.id)) {
      throw new HttpError(409, "ARTIFACT_TASK_SESSION", "请选择原任务登记的会话");
    }
  }

  let closed = false;
  return {
    projectState, snapshot, metadata, workspaces, validateWork, update,
    async projects(options) {
      return (await snapshot(options)).projects;
    },
    async classify(session, options) {
      const state = await snapshot(options);
      return metadata(state)(session).fields;
    },
    async summary(options) {
      const state = await snapshot(options);
      return {
        available: Boolean(state.available),
        stale: Boolean(state.stale),
        projectCount: state.projects.length,
        projectRevision: state.projectRevision,
      };
    },
    async available(options) {
      return Boolean((await snapshot(options)).available);
    },
    close() {
      if (closed) return;
      closed = true;
      projectState.close();
      overrides?.close();
    },
  };
}
