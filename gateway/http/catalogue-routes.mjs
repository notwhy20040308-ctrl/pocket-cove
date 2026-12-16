import { timed } from "../runtime/request-timing.mjs";
import { readTopology } from "../application/session-topology.mjs";
import { HttpError, sha } from "../shared/common.mjs";
import { telemetryReply } from "../application/session-telemetry.mjs";
import { body, number, offsetParam, searchQuery } from "./request.mjs";
import { json, observedAt } from "./json-response.mjs";
import { directoryPath, matchSessionPath, requestLimit, sessionsPath, topologyPath, timelinePath, workspacesPath } from "../contracts/mobile-routes.mjs";

// Bound each slot in the mobile overview; the provider may still fill its own cache.
async function batchAccount([accountRef, reader]) {
  let timer;
  try {
    const deadline = new Promise((_, reject) => {
      timer = setTimeout(() => reject(new Error("Account overview deadline")), 2500);
    });
    return [accountRef, await timed("account."+accountRef.split(":")[0], () => Promise.race([reader(), deadline]))];
  } catch {
    return [accountRef, { accountRef, platform: accountRef.split(":")[0], source: "gateway",
      status: "unavailable", observedAt: new Date().toISOString() }];
  } finally {
    clearTimeout(timer);
  }
}

function parseArchivedOnly(raw) {
  if (raw === null || raw === "" || raw === "0" || raw === "false" || raw === "exclude") return false;
  if (raw === "only" || raw === "1" || raw === "true") return true;
  throw new HttpError(400, "INVALID_ARCHIVED_FILTER", "归档筛选参数有误");
}

export function catalogueRoutes({ gatewayId, coordination, topology, accountReaders, telemetry, heatmap, sessionCommands, projectDirectoryPage }) {
  const generationTimes = new Map();
  return async (req, res, url, runtime, executionOnly) => {
    const path = url.pathname;
    if (!runtime && req.method === "GET" && path === topologyPath) {
      const now = new Date();
      const hours = number(url.searchParams, "windowHours", 72, 24 * 365);
      const cutoff = new Date(now.getTime() - hours * 3600000).toISOString();
      const focusSessionId = url.searchParams.get("focusSessionId");
      const projectId = url.searchParams.get("projectId");
      const includeSubagents = url.searchParams.get("includeSubagents") === "true";
      const result = await readTopology(coordination, topology, {
        focusSessionId, projectId, includeSubagents, cutoff, now: now.toISOString(),
      });
      const revision = sha(JSON.stringify([result.version, result.nodes, result.edges]));
      if (generationTimes.has(revision)) result.generatedAt = generationTimes.get(revision);
      else {
        if (generationTimes.size >= 64) generationTimes.delete(generationTimes.keys().next().value);
        generationTimes.set(revision, result.generatedAt);
      }
      json(res, 200, result, { validator: true });
      return true;
    }
    if (req.method === "GET" && path === workspacesPath) {
      json(res, 200, { ok: true, workspaces: await coordination.workspaces({ includeProject: !executionOnly }) });
      return true;
    }
    if (req.method === "POST" && path === sessionsPath) {
      await sessionCommands.create(req, res, runtime, executionOnly);
      return true;
    }
    const pin = matchSessionPath(path);
    if (!runtime && req.method === "GET" && pin?.action === "pin") {
      json(res, 200, { ok: true, ...await coordination.readPin(pin.key, true) }, { validator: true });
      return true;
    }
    if (!runtime && req.method === "PATCH" && pin?.action === "pin") {
      const result = await coordination.setPin(pin.key, await body(req, requestLimit(req.method, path)));
      json(res, 200, { ok: true, ...result });
      return true;
    }
    if (req.method === "GET" && (path === sessionsPath || (!runtime && path === directoryPath))) {
      const agent = (runtime ? url.searchParams.get("platform") : null) ?? url.searchParams.get("agent") ?? "all";
      const limit = number(url.searchParams, "limit", 60, 300);
      const offset = offsetParam(url.searchParams, "offset", 0, 10000);
      const q = searchQuery(url.searchParams, { required: false, maxLength: 200 });
      const parseEpochMs = (param) => {
        const raw = url.searchParams.get(param);
        if (raw === null || raw === "") return undefined;
        if (!/^\d{1,15}$/.test(raw)) throw new HttpError(400, "INVALID_WINDOW", "时间窗口参数有误");
        const val = Number(raw);
        if (!Number.isSafeInteger(val) || val < 0) throw new HttpError(400, "INVALID_WINDOW", "时间窗口参数有误");
        return val > 0 ? val : undefined;
      };
      const archivedOnly = parseArchivedOnly(url.searchParams.get("archived"));
      const updatedAfterMs = q || archivedOnly ? undefined : parseEpochMs("updatedAfterMs");
      const hotAfterMs = q || archivedOnly ? undefined : parseEpochMs("hotAfterMs");
      const query = { includeSubagents: url.searchParams.get("includeSubagents") === "true",
        includeExec: url.searchParams.get("includeExec") === "true",
        parentSessionId: url.searchParams.get("parentSessionId") ?? undefined,
        ...(archivedOnly ? { archivedOnly: true } : {}) };
      const filter = url.searchParams.get("projectId");
      let page;
      if (q) {
        const closed = new AbortController();
        const abort = () => closed.abort();
        res.once("close", abort);
        try {
          page = executionOnly
            ? await coordination.runtimeListPage(agent, limit, query, { offset, q, updatedAfterMs, hotAfterMs, signal: closed.signal })
            : await coordination.listPage(agent, limit, query, filter === null ? undefined : filter || null, {
                offset, q, updatedAfterMs, hotAfterMs, signal: closed.signal,
                directoryOnly: url.searchParams.get("scope") === "directory",
              });
        } finally { res.off("close", abort); }
        if (res.destroyed) return true;
      } else {
        const foreground = !runtime && !archivedOnly && agent === "all" && offset === 0 && filter === null &&
          !query.includeSubagents && !query.includeExec && query.parentSessionId === undefined;
        page = executionOnly ? await coordination.runtimeListPage(agent, limit, query, { offset, q, updatedAfterMs, hotAfterMs })
          : await coordination.listPage(agent, limit, query, filter === null ? undefined : filter || null,
              { offset, q, updatedAfterMs, hotAfterMs, foreground });
      }
      const result = !runtime && projectDirectoryPage ? projectDirectoryPage(page) : page;
      json(res, 200, { ok: true, gatewayId, updatedAt: observedAt(page.sessions), ...result }, { validator: true });
      return true;
    }
    if (req.method === "GET" && path === timelinePath && url.searchParams.get("view") === "usage-heatmap") {
      json(res, 200, { ok: true, ...await timed("heatmap", () => heatmap.read(number(url.searchParams, "days", 28, 90))) }, { validator: true });
      return true;
    }
    const accountView = path === timelinePath && url.searchParams.get("view") === "account";
    const directAccountMatch = /^\/api\/agents\/accounts\/([^/]+)$/.exec(path);
    if (req.method === "GET" && (accountView || directAccountMatch)) {
      let ref = accountView ? (url.searchParams.get("accountRef") ?? "") : "";
      if (!accountView && directAccountMatch) {
        try { ref = decodeURIComponent(directAccountMatch[1]); }
        catch { throw new HttpError(400, "INVALID_ACCOUNT", "账号编号格式有误"); }
      }
      if (accountView && ref === "all") {
        const entries = await Promise.all(Object.entries(accountReaders).map(batchAccount));
        json(res, 200, { ok: true, accounts: Object.fromEntries(entries) });
        return true;
      }
      const reader = Object.hasOwn(accountReaders, ref) ? accountReaders[ref] : undefined;
      if (!reader) throw new HttpError(404, "ACCOUNT_NOT_FOUND", "此账号的额度尚未接入");
      json(res, 200, { ok: true, ...await timed("account", () => reader()) });
      return true;
    }
    const view = path === timelinePath ? url.searchParams.get("view") : undefined;
    const session = matchSessionPath(path);
    const detailMatch = session?.action === "context" || session?.action === "telemetry";
    if (req.method === "GET" && (view === "context" || view === "session-telemetry" || detailMatch)) {
      let sid;
      try { sid = detailMatch ? decodeURIComponent(session.key) : url.searchParams.get("sessionId"); }
      catch { throw new HttpError(400, "INVALID_SESSION", "会话编号格式有误"); }
      const detail = view === "session-telemetry" || session?.action === "telemetry";
      const query = url.searchParams;
      const include = (query.get("include") ?? "overview,buckets,steps").split(",");
      const roundsOnly = include.every(part => part === "rounds" || part === "roundAgents");
      const compact = Boolean(req.headers["x-pocket-edge"]) || query.get("compact") === "1";
      const rawTz = query.get("tzOffsetMinutes");
      let tzOffsetMinutes;
      if (rawTz !== null) {
        if (!/^-?\d{1,4}$/.test(rawTz)) throw new HttpError(400, "INVALID_TZ_OFFSET", "时区偏移参数有误");
        const parsedTz = Number(rawTz);
        if (!Number.isSafeInteger(parsedTz) || parsedTz < -840 || parsedTz > 840) {
          throw new HttpError(400, "INVALID_TZ_OFFSET", "时区偏移超出范围");
        }
        tzOffsetMinutes = parsedTz;
      }
      const value = await timed("telemetry", () => detail ? telemetry.readL2(sid, {
        include,
        agentScope: query.get("agentScope") ?? (roundsOnly ? "main" : "all"),
        limit: number(query, "limit", 20, compact ? 20 : 50),
        beforeStep: query.get("beforeStep"), beforeRound: query.get("beforeRound"),
        beforeAgent: query.get("beforeAgent"), compact, tzOffsetMinutes,
      }) : telemetry.readL1(sid));
      telemetryReply(req, res, query, value);
      return true;
    }
    return false;
  };
}
