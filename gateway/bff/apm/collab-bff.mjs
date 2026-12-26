import { createHash } from "node:crypto";
import { createReadStream } from "node:fs";
import { stat } from "node:fs/promises";
import { resolve } from "node:path";
import { containsWorkspace, realWorkspace } from "../../shared/workspace-path.mjs";

const MAX_ARTIFACT_HASH_BYTES = 64 * 1024 * 1024;
const SHA256_RE = /^[a-f0-9]{64}$/i;

async function hashLocalFile(filePath) {
  const info = await stat(filePath);
  if (!info.isFile() || info.size > MAX_ARTIFACT_HASH_BYTES) return null;
  return new Promise((done, fail) => {
    const hash = createHash("sha256");
    const stream = createReadStream(filePath);
    stream.on("data", chunk => hash.update(chunk));
    stream.on("error", fail);
    stream.on("end", () => done(hash.digest("hex")));
  });
}

function cleanPath(raw) {
  if (typeof raw !== "string") return "";
  const trimmed = raw.trim().replace(/^\\\\\?\\/, "").replace(/^\/\/\?\//, "");
  return trimmed ? resolve(trimmed) : "";
}

function normalizeLiveSession(row) {
  if (!row || typeof row !== "object") return null;
  return {
    platform: typeof row.agent === "string" ? row.agent : typeof row.platform === "string" ? row.platform : "",
    status: typeof row.status === "string" ? row.status : "unknown",
    writable: row.writable === true,
    title: typeof row.displayTitle === "string" && row.displayTitle.trim()
      ? row.displayTitle.trim()
      : typeof row.title === "string" ? row.title.trim() : "",
  };
}

export function createCollabEnricher({ config = {}, coordination, projectContext } = {}) {
  async function loadSessionMap(routeContext) {
    const activeCoord = routeContext?.coordination ?? coordination;
    if (!activeCoord) return new Map();
    const map = new Map();
    try {
      const listFn = typeof activeCoord.list === "function"
        ? () => activeCoord.list(200, { includeSubagents: true })
        : typeof activeCoord.sessions === "function"
          ? () => activeCoord.sessions(200)
          : null;
      if (listFn) {
        const res = await listFn();
        const rows = Array.isArray(res) ? res : Array.isArray(res?.sessions) ? res.sessions : [];
        for (const row of rows) {
          if (typeof row?.id === "string") map.set(row.id, normalizeLiveSession(row));
        }
      }
    } catch { /* Best-effort live projection; missing sessions degrade honestly to offline/unknown. */ }
    return map;
  }

  async function lookupSession(sessionId, sessionMap, routeContext) {
    if (typeof sessionId !== "string" || !sessionId || sessionId === "mobile:director") return null;
    if (sessionMap.has(sessionId)) return sessionMap.get(sessionId);
    const activeCoord = routeContext?.coordination ?? coordination;
    if (typeof activeCoord?.rawSession === "function") {
      try {
        const raw = await activeCoord.rawSession(sessionId);
        const live = normalizeLiveSession(raw);
        if (live) {
          sessionMap.set(sessionId, live);
          return live;
        }
      } catch { /* Session not currently available on this gateway. */ }
    }
    sessionMap.set(sessionId, null);
    return null;
  }

  async function allowedArtifactRoots(routeContext) {
    const roots = [];
    const ctx = routeContext?.projectContext ?? projectContext;
    if (typeof ctx?.workspaces === "function") {
      try {
        for (const ws of await ctx.workspaces()) {
          const r = realWorkspace(ws);
          if (r) roots.push(r);
        }
      } catch { /* Ignore workspace scan failures. */ }
    }
    for (const raw of [...(config.defaultWorkspaces ?? []), ...(config.documentMediaRoots ?? [])]) {
      const r = realWorkspace(raw);
      if (r && !roots.includes(r)) roots.push(r);
    }
    return roots;
  }

  async function enrichArtifacts(artifacts, roots, cache) {
    if (!Array.isArray(artifacts) || !artifacts.length) return artifacts;
    const out = [];
    for (const art of artifacts) {
      if (!art || typeof art !== "object") {
        out.push(art);
        continue;
      }
      const expected = typeof art.sha256 === "string" && SHA256_RE.test(art.sha256) ? art.sha256.toLowerCase() : null;
      const cleaned = cleanPath(art.path);
      if (!expected || !cleaned) {
        out.push({ ...art, sha256_status: "unavailable" });
        continue;
      }
      const real = realWorkspace(cleaned);
      const permitted = Boolean(real && roots.length > 0 && roots.some(root => containsWorkspace(root, real)));
      if (!permitted) {
        out.push({ ...art, sha256_status: "unavailable" });
        continue;
      }
      if (!cache.has(cleaned)) {
        const actual = await hashLocalFile(cleaned).catch(() => null);
        cache.set(cleaned, actual);
      }
      const actual = cache.get(cleaned);
      const status = !actual ? "unavailable" : actual === expected ? "verified" : "changed_on_disk";
      out.push({ ...art, sha256_status: status });
    }
    return out;
  }

  async function enrichTopic(topic, sessionMap, roots, hashCache, routeContext, includeEntries) {
    if (!topic || typeof topic !== "object") return topic;
    const localGateway = routeContext?.gatewayId ?? null;
    const next = { ...topic };

    if (Array.isArray(topic.members)) {
      next.members = await Promise.all(topic.members.map(async member => {
        if (!member || typeof member !== "object") return member;
        const remote = localGateway && member.gateway_id && member.gateway_id !== localGateway;
        const live = remote ? null : await lookupSession(member.session_id, sessionMap, routeContext);
        return {
          ...member,
          live_status: live ? live.status : (remote ? "remote" : "offline"),
          live_writable: live ? live.writable : false,
          platform: live?.platform || (typeof member.session_id === "string" && member.session_id.includes(":")
            ? member.session_id.split(":", 1)[0] : ""),
          title: live?.title || member.role_label || "",
        };
      }));
    }

    if (Array.isArray(topic.handoffs)) {
      next.handoffs = await Promise.all(topic.handoffs.map(async handoff => {
        if (!handoff || typeof handoff !== "object") return handoff;
        const remote = localGateway && handoff.assignee_gateway_id && handoff.assignee_gateway_id !== localGateway;
        const live = remote ? null : await lookupSession(handoff.assignee_session_id, sessionMap, routeContext);
        const artifacts = await enrichArtifacts(handoff.artifacts, roots, hashCache);
        return {
          ...handoff,
          artifacts,
          live_assignee: handoff.assignee_session_id
            ? (live ?? {
                platform: handoff.assignee_session_id.includes(":") ? handoff.assignee_session_id.split(":", 1)[0] : "",
                status: remote ? "remote" : "offline",
                writable: false,
                title: handoff.assignee_role || "",
              })
            : null,
        };
      }));
    }

    if (includeEntries && Array.isArray(topic.entries)) {
      next.entries = await Promise.all(topic.entries.map(async entry => {
        if (!entry || typeof entry !== "object" || !Array.isArray(entry.artifacts) || !entry.artifacts.length) return entry;
        return { ...entry, artifacts: await enrichArtifacts(entry.artifacts, roots, hashCache) };
      }));
    }

    return next;
  }

  return async function enrichCollab(body, routeContext = {}) {
    if (!body || typeof body !== "object" || body.ok !== true) return body;
    const sessionMap = await loadSessionMap(routeContext);
    const roots = await allowedArtifactRoots(routeContext);
    const hashCache = new Map();
    if (Array.isArray(body.items)) {
      const items = await Promise.all(
        body.items.map(topic => enrichTopic(topic, sessionMap, roots, hashCache, routeContext, false)),
      );
      return { ...body, items };
    }
    if (body.topic && typeof body.topic === "object") {
      const topic = await enrichTopic(body.topic, sessionMap, roots, hashCache, routeContext, true);
      return { ...body, topic };
    }
    return body;
  };
}
