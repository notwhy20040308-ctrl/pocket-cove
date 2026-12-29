import { join } from "node:path";
import { tmpdir } from "node:os";
import { mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { spawn } from "node:child_process";
import { fileURLToPath } from "node:url";
import { validRuntimeOperationId } from "../contracts/operation-key.mjs";
import { groupAction, requestLimit } from "../contracts/mobile-routes.mjs";
import { body } from "../http/request.mjs";
import { json } from "../http/json-response.mjs";
import { HttpError } from "../shared/common.mjs";
import { classifySessionOperator, cleanPreviewText, resolveSessionProject, sessionGroups } from "../storage/session-groups.mjs";
import { AI_GROUPING_OUTPUT_SCHEMA, buildAiGroupingPrompt, buildEphemeralAiGroupingPrompt, SESSION_GROUPS_PROMPT_RULES, SESSION_GROUPS_PROMPT_VERSION } from "../contracts/session-groups-prompt.mjs";
import { resolveCodexExecutable, resolveCodexLaunchSpec } from "../adapters/codex/config.mjs";
import { groupOverview } from "./session-group-overview.mjs";
import { groupArchive } from "./session-group-archive.mjs";

async function defaultRunEphemeralCodex(config, payload) {
  const dir = await mkdtemp(join(tmpdir(), "pocket-ai-group-"));
  const schemaPath = join(dir, "schema.json");
  const outPath = join(dir, "result.json");
  try {
    await writeFile(schemaPath, JSON.stringify(AI_GROUPING_OUTPUT_SCHEMA), "utf8");
    const exe = config.codexExe || resolveCodexExecutable(undefined, config.codexHome);
    const { command, argsPrefix } = resolveCodexLaunchSpec(exe);
    const args = [
      ...argsPrefix,
      "exec", "--ephemeral", "-s", "read-only", "--skip-git-repo-check",
      "--color", "never", "--output-schema", schemaPath, "-o", outPath, "-",
    ];
    const promptText = buildEphemeralAiGroupingPrompt(payload);
    await new Promise((resolvePromise, rejectPromise) => {
      const child = spawn(command, args, {
        cwd: dir,
        stdio: ["pipe", "pipe", "pipe"],
        windowsHide: true,
        env: { ...process.env, ...(config.codexHome ? { CODEX_HOME: config.codexHome } : {}) },
      });
      let stderr = "";
      const timer = setTimeout(() => {
        try { child.kill(); } catch {}
        rejectPromise(new Error("独立 AI 分组超时（120 秒），请重试"));
      }, 120_000);
      child.stderr.on("data", chunk => { stderr = (stderr + chunk.toString("utf8")).slice(-2000); });
      child.on("error", err => { clearTimeout(timer); rejectPromise(err); });
      child.on("close", code => {
        clearTimeout(timer);
        if (code === 0) resolvePromise();
        else rejectPromise(new Error(stderr.trim() || `独立 AI 分组进程退出 (${code})`));
      });
      child.stdin.end(promptText, "utf8");
    });
    const parsed = JSON.parse(await readFile(outPath, "utf8"));
    return Array.isArray(parsed?.suggestions) ? parsed.suggestions : [];
  } finally {
    await rm(dir, { recursive: true, force: true }).catch(() => {});
  }
}

export function sessionGroupsRoutes(config, { coordination, lifecycle, pendingSessions = () => undefined, ephemeralPlanner }) {
  const store = sessionGroups(join(config.stateDir, "session-groups.sqlite"), config.issuePrefixes);
  const streams = new Set();
  const directory = async snapshot => (await coordination.projectDirectory("all", 300, { includeSubagents: true }, Object.keys(snapshot.assignments))).sessions;
  const archive = groupArchive({ store, coordination, lifecycle, pendingSessions, directory });
  let ephemeralJob = { state: "idle", operationId: null, error: null, updatedAt: null };
  function notify(res, revision) {
    if (res.destroyed || res.writableNeedDrain) { res.destroy(); return; }
    res.write("id: " + revision + "\nevent: sessionGroups\ndata: " + JSON.stringify({ revision }) + "\n\n");
  }
  function buildCandidatePayload(sessions, snapshot) {
    const { groups, assignments, revision } = snapshot;
    return {
      revision,
      existingGroups: groups.map(g => ({ groupId: g.groupId, name: g.name, colorToken: g.colorToken, audience: g.audience ?? "human" })),
      sessions: sessions.map(row => {
        const { operatorKind, signals } = classifySessionOperator(row, config.issuePrefixes?.());
        return {
          sessionId: row.id,
          title: row.title,
          preview: cleanPreviewText(row.summary || row.preview || "", 80),
          platform: row.agent,
          project: resolveSessionProject(row) || null,
          pinned: Boolean(row.pinned),
          operatorKind,
          operatorSignals: signals,
          updatedAt: row.updatedAt,
          status: row.status,
          groupId: assignments[row.id] ?? null,
        };
      }),
    };
  }
  return {
    projectDirectoryPage(page) {
      const { revision, groups, assignments } = store.snapshot();
      const byId = new Map(groups.map(g => [g.groupId, g]));
      return { ...page, groupRevision: revision, sessions: page.sessions.map(row => {
        const groupId = assignments[row.id] ?? null;
        const group = byId.get(groupId);
        return { ...row, groupId, groupName: group?.name ?? null,
          groupRole: !group ? null : group.leadSessionId === row.id ? "lead" : group.workerSessionIds?.includes(row.id) ? "worker" : "member" };
      }) };
    },
    async handle(req, res) {
      const action = groupAction(req.method, req.url);
      if (!action) return false;
    if (action !== "stream") await config.issuePrefixes?.ready();
      if (action === "stream") {
        res.writeHead(200, { "content-type": "text/event-stream", "cache-control": "no-store", "x-accel-buffering": "no" });
        streams.add(res);
        notify(res, store.snapshot().revision);
        const timer = setInterval(() => { if (!res.writableNeedDrain) res.write(": heartbeat\n\n"); }, 15000).unref();
        res.on("close", () => { clearInterval(timer); streams.delete(res); });
      } else if (action === "latest-plan") {
        json(res, 200, { ok: true, plan: store.latestPlan(), job: ephemeralJob });
      } else if (action === "candidates") {
        const { sessions } = await coordination.projectDirectory("all", 300);
        const payload = buildCandidatePayload(sessions, store.snapshot());
        json(res, 200, {
          ok: true,
          promptVersion: SESSION_GROUPS_PROMPT_VERSION,
          promptRules: SESSION_GROUPS_PROMPT_RULES,
          ...payload,
        });
      } else if (action === "list") {
        const snapshot = store.snapshot();
        function approvals() {
          try { return pendingSessions(); } catch { return undefined; }
        }
        const before = approvals();
        const {sessions, incomplete:missing} = await coordination.groupMembers(Object.keys(snapshot.assignments), [...(before?.keys() ?? [])]);
        const pending = approvals();
        const changed = pending && [...pending.keys()].some(id => !before?.has(id));
        const incomplete = pending && !changed ? missing : [...missing,"approvals"];
        const result = groupOverview(snapshot, sessions, pending, config.issuePrefixes?.());
        const partial = incomplete.length > 0;
        json(res, 200, { ok: true, ...result, partial, ...(partial && {incomplete}) }, { validator: !partial });
      } else {
        if (config.holdSessionWrites) throw new HttpError(503, "SESSION_WRITES_HELD", "正在切换网关，请稍后提交");
        const input = await body(req, requestLimit(req.method, req.url));
        if (!input || typeof input !== "object" || Array.isArray(input)) throw new HttpError(400, "INVALID_GROUP_INPUT", "请提交分组参数");
        if (action === "archive-completed") {
          const result = await archive(req.url.split("/").at(-2), input);
          if (result.archived?.length) for (const stream of streams) notify(stream, store.snapshot().revision);
          json(res, 200, { ok: true, ...result });
        } else if (action === "ai-plan") {
          if (input.mode === "ephemeral" || input.agentSessionId === "ephemeral:codex") {
            if (!validRuntimeOperationId(input.operationId)) {
              throw new HttpError(400, "INVALID_PLANNER", "请提供有效的操作编号");
            }
            if (ephemeralJob.state === "running") {
              json(res, 202, { ok: true, mode: "ephemeral", operationId: ephemeralJob.operationId, state: "running" });
              return true;
            }
            const opId = input.operationId;
            ephemeralJob = { state: "running", operationId: opId, error: null, updatedAt: new Date().toISOString() };
            const runner = ephemeralPlanner || (payload => defaultRunEphemeralCodex(config, payload));
            Promise.resolve().then(async () => {
              const { sessions } = await coordination.projectDirectory("all", 300);
              const snapshot = store.snapshot();
              const payload = buildCandidatePayload(sessions, snapshot);
              const rawSuggestions = await runner(payload);
              const knownIds = new Set(sessions.map(r => r.id));
              const seen = new Set();
              const sanitized = [];
              for (const item of rawSuggestions || []) {
                const sid = item?.sessionId;
                const name = typeof item?.name === "string" ? item.name.trim().slice(0, 80) : "";
                if (!sid || !knownIds.has(sid) || seen.has(sid) || !name) continue;
                seen.add(sid);
                sanitized.push({
                  sessionId: sid,
                  name,
                  colorToken: ["mint", "sky", "cream"].includes(item?.colorToken) ? item.colorToken : undefined,
                  audience: ["human", "ai"].includes(item?.audience) ? item.audience : undefined,
                });
              }
              if (!sanitized.length) throw new Error("独立 AI 未返回有效分组建议");
              const plan = store.preview(sessions, sanitized);
              ephemeralJob = { state: "done", operationId: opId, error: null, updatedAt: new Date().toISOString() };
              for (const stream of streams) notify(stream, plan.revision);
            }).catch(err => {
              ephemeralJob = { state: "failed", operationId: opId, error: err?.message || "独立 AI 分组失败", updatedAt: new Date().toISOString() };
            });
            json(res, 202, { ok: true, mode: "ephemeral", operationId: opId, state: "running" });
          } else if (input.agentSessionId !== undefined) {
            if (typeof input.agentSessionId !== "string" || !validRuntimeOperationId(input.operationId)) {
              throw new HttpError(400, "INVALID_PLANNER", "请选择电脑上的代理会话并提供操作编号");
            }
            const peer = coordination.peer(input.agentSessionId);
            if (peer.attachmentMode !== "local_path" || !(await peer.describe()).writable) {
              throw new HttpError(409, "PLANNER_UNAVAILABLE", "请选择可在电脑运行工具的会话");
            }
            const cli = fileURLToPath(new URL("../tools/session-groups-cli.mjs", import.meta.url));
            const prompt = buildAiGroupingPrompt(cli);
            const receipt = await peer.enqueue({ clientOpId: input.operationId, text: prompt });
            json(res, 202, { ok: true, operationId: input.operationId, state: receipt.state });
          } else {
            const { sessions } = await coordination.projectDirectory("all", 300);
            const plan = store.preview(sessions, input.suggestions, input.expectedRevision, input.operationId);
            for (const stream of streams) notify(stream, plan.revision);
            json(res, 200, { ok: true, ...plan });
          }
        } else {
          const result = store.mutate(action, input);
          if (!result.replayed && result.changed !== false) for (const stream of streams) notify(stream, result.revision);
          json(res, action === "create" ? 201 : 200, { ok: true, ...result });
        }
      }
      return true;
    },
    close() {
      for (const stream of streams) stream.destroy();
      store.close();
    },
  };
}
