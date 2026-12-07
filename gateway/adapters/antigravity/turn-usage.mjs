import { mkdir, readFile, rename, rm, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { HttpError, cursor, position, sha } from "../../shared/common.mjs";
import { count, revision, time } from "../../application/telemetry-metrics.mjs";
import { projectTurnUsage, turnUsagePage } from "../../application/turn-usage.mjs";
import { nativeId } from "../shared/desktop.mjs";
import { readAgyTurnSqlite } from "./sqlite-fallback.mjs";
import { snapshotStamp } from "./trajectory-source.mjs";
import { subagentInvocation } from "./subagent-dispatch.mjs";

const unknown = Object.freeze({ value: null, basis: "unknown" });
const graphemes = new Intl.Segmenter(undefined, { granularity: "grapheme" });
const measured = value => count(value) === undefined ? unknown : { value, basis: "measured" };
const estimated = text => ({ value: Math.ceil(Buffer.byteLength(text) / 4), basis: "estimated" });
const fileIdentity = info => info?.isFile() ? JSON.stringify([info.dev, info.ino, info.birthtimeMs]) : undefined;
const ownEntry = (cache, id) => cache?.entries && Object.hasOwn(cache.entries, id) ? cache.entries[id] : undefined;
const reportMetrics = (category) => ({
  intermediateTokens: unknown, [category]: unknown,
});

function stepPromptTokens(row) {
  const explicit = count(row?.promptTokens);
  if (explicit !== undefined) return explicit;
  const input = count(row?.inputTokens);
  const cached = count(row?.cacheReadTokens);
  if (input !== undefined && cached !== undefined) return count(input + cached);
  return undefined;
}

function visibleInput(source) {
  const content = source?.replace(/^\[来自手机 AgentPocket · P-[0-9A-Z]+\]\r?\n/, "");
  return content?.replace(/data:image\/[\w.+-]+;base64,[\w+/=\r\n-]+/gi, "");
}

function preview(text) {
  return text?.replace(/(?:file:\/\/\/|[a-z]:[\\/]|\\\\|\/(?:Users|home|private|tmp|mnt|var|etc|opt|root|workspace)\/)[^\s<>"'|]+/gi, "[本机路径]")
    .replace(/\s+/g, " ").trim().slice(0, 256);
}

function generationMetrics(step, final, unattributed) {
  const outputTokens = measured(step.report?.outputTokens);
  if (unattributed && outputTokens.value !== null) outputTokens.basis = "partial";
  if (!final) {
    // An unresolved planner step can still become a final response.
    const processTokens = step.hasTools ? outputTokens : unknown;
    return { outputTokens, processTokens };
  }
  const text = step.content.trim();
  let finalChars = 0;
  for (const _ of graphemes.segment(text)) finalChars++;
  const response = count(step.report?.responseTokens);
  const thinking = count(step.report?.thinkingTokens);
  const aligned = response !== undefined && thinking !== undefined && response + thinking === outputTokens.value;
  return { outputTokens, finalChars: measured(finalChars), finalTokens: aligned ? measured(response) : estimated(text),
    processTokens: aligned ? measured(thinking) : unknown };
}

function project(steps, { id, parent, members, running, incomplete }) {
  const epochs = [{ epochId: "ag-start", startedAt: time(steps[0]?.at) ?? null, inheritedTokens: null }];
  const events = [], anchored = new Map(), turns = new Map();
  let epoch = epochs[0], active, gap, prevGen, pendingIntermediate = [], sawInputSincePrevGen = false;
  function newTurn(id, partial = false) {
    const turn = { id, partial, last: undefined, final: undefined };
    turns.set(id, turn);
    return turn;
  }
  function emit(turn, step, extra) {
    if (turn.last && turn.last.epochId !== epoch.epochId) turn.last.status = "continued";
    const event = { eventId: step.kind + ":" + step.stepIndex, sequence: events.length, turnId: turn.id,
      epochId: epoch.epochId, at: time(step.at), ...extra };
    turn.last = event;
    events.push(event);
    return event;
  }

  for (const step of steps) {
    if (step.kind === "compaction") {
      if (step.applied) {
        epoch = { epochId: "ag-compact-" + (step.rowId ?? step.stepIndex), startedAt: time(step.at) ?? null,
          inheritedTokens: count(step.inheritedTokens) ?? null };
        epochs.push(epoch);
        gap = undefined;
        prevGen = undefined;
        pendingIntermediate = [];
        sawInputSincePrevGen = false;
      }
      continue;
    }
    const assignment = parent && step.stepIndex === 0 && subagentInvocation(step.agentMessage, id, parent);
    if (step.kind === "input" || assignment) {
      const previous = step.runId && anchored.get(step.runId);
      active = previous || newTurn(step.runId ? "ag-run-" + sha(step.runId).slice(0, 24) : "ag-input-" + (step.rowId ?? step.stepIndex));
      if (step.runId) anchored.set(step.runId, active);
      gap = undefined;
      active.final = undefined;
      sawInputSincePrevGen = true;
      pendingIntermediate = [];
      const text = visibleInput(assignment ? assignment.prompt || undefined : step.content);
      const input = text === undefined ? unknown : estimated(text);
      const missingMedia = step.hasMedia || /data:image\//i.test(assignment ? assignment.prompt : step.content ?? "");
      const userTokens = missingMedia && input.value !== null
        ? input.value ? { ...input, basis: "partial" } : unknown : input;
      emit(active, step, { title: preview(text), metrics: { userTokens } });
      continue;
    }
    const turn = step.runId ? anchored.get(step.runId) : active;
    if (step.kind === "tool" || step.kind === "system") {
      if (turn && !turn.final && step.status !== "running") {
        const fromChild = step.agentMessage?.recipient === id && members.has(step.agentMessage?.sender);
        const category = step.kind === "tool" ? "toolTokens" : fromChild ? "agentReportTokens" : "otherInputTokens";
        const ev = emit(turn, step, { metrics: reportMetrics(category) });
        if (prevGen && prevGen.epochId === epoch.epochId && prevGen.turn === turn && !sawInputSincePrevGen) {
          pendingIntermediate.push({ event: ev, category });
        }
      }
      continue;
    }
    if (step.kind === "interruption") {
      if (turn) {
        turn.final = undefined;
        emit(turn, step, { status: "interrupted" });
        if (active === turn) active = undefined;
      }
      prevGen = undefined;
      pendingIntermediate = [];
      sawInputSincePrevGen = false;
      continue;
    }
    if (turn) gap = undefined;
    const owner = turn ?? (gap ??= newTurn("ag-gap-" + step.stepIndex, true));
    const nextPrompt = stepPromptTokens(step.report);
    const nextOutput = count(step.report?.outputTokens);
    const nextThinking = count(step.report?.thinkingTokens);
    if (
      prevGen &&
      prevGen.epochId === epoch.epochId &&
      prevGen.turn === owner &&
      !sawInputSincePrevGen &&
      (pendingIntermediate.length > 0 || prevGen.hasTools === true) &&
      prevGen.promptTokens !== undefined &&
      prevGen.outputTokens !== undefined &&
      nextPrompt !== undefined
    ) {
      // Conservative P2-5 boundary: when upstream strips previous thinkingTokens before re-feeding
      // context into the next call, `nextPrompt - (prevPrompt + prevOutput)` can under-report or go <= 0.
      // Only attribute positive growth unconditionally, and attribute verified zero growth only when
      // prevGen.thinkingTokens === 0; otherwise stay `unknown` rather than fabricating a number.
      const delta = nextPrompt - (prevGen.promptTokens + prevGen.outputTokens);
      const provableZero = delta === 0 && prevGen.thinkingTokens === 0;
      if (delta > 0 || provableZero) {
        const measuredDelta = measured(delta);
        if (pendingIntermediate.length > 0) {
          const categories = new Set(pendingIntermediate.map(item => item.category));
          const soleCategory = categories.size === 1 ? [...categories][0] : undefined;
          if (soleCategory) {
            pendingIntermediate[0].event.metrics = {
              intermediateTokens: measuredDelta,
              [soleCategory]: measuredDelta,
            };
            for (let i = 1; i < pendingIntermediate.length; i++) {
              pendingIntermediate[i].event.metrics = {};
            }
          } else {
            pendingIntermediate[0].event.metrics = {
              intermediateTokens: measuredDelta,
              [pendingIntermediate[0].category]: unknown,
            };
            for (let i = 1; i < pendingIntermediate.length; i++) {
              pendingIntermediate[i].event.metrics = {
                [pendingIntermediate[i].category]: unknown,
              };
            }
          }
        } else if (delta > 0) {
          // Without explicit tool step records between consecutive generations (e.g., monitor-only
          // cache), record the observed net growth as intermediateTokens while keeping toolTokens unknown.
          emit(owner, step, {
            eventId: "intermediate-delta:" + prevGen.step.stepIndex + ":" + step.stepIndex,
            metrics: { intermediateTokens: measuredDelta, toolTokens: unknown },
          });
        }
      }
    }
    pendingIntermediate = [];
    sawInputSincePrevGen = false;
    const final = step.status === "done" && !step.hasTools && Boolean(step.content?.trim());
    const interrupted = ["error", "canceled", "interrupted"].includes(step.status);
    const event = emit(owner, step, {
      status: owner.partial ? "unknown" : interrupted ? "interrupted" : undefined,
      metrics: generationMetrics(step, false, owner.partial),
    });
    owner.final = final ? { step, event } : undefined;
    prevGen = {
      epochId: epoch.epochId,
      turn: owner,
      step,
      promptTokens: nextPrompt,
      outputTokens: nextOutput,
      thinkingTokens: nextThinking,
      hasTools: step.hasTools === true,
    };
  }

  for (const turn of turns.values()) {
    const last = turn.last;
    if (turn.final && turn.final.event === last && !turn.partial) {
      last.status = "completed";
      last.metrics = generationMetrics(turn.final.step, true, false);
    } else if (!last.status) {
      last.status = turn === active && (running || steps.at(-1)?.status === "running") ? "running" : "unknown";
    }
  }
  const items = projectTurnUsage(events);
  return { items, epochs, status: incomplete || [...turns.values()].some(turn => turn.partial) ? "partial" : "ready" };
}

function cachedSteps(entry) {
  const steps = new Map();
  for (const raw of entry.steps ?? []) {
    if (count(raw?.stepIndex) === undefined) continue;
    const step = { stepIndex: raw.stepIndex, at: raw.createdAtMs ?? raw.createdAt };
    if (raw.isCompactionStep) {
      step.kind = "compaction";
      step.applied = raw.status === "done" || (!raw.status && raw.isComplete === true);
      step.inheritedTokens = raw.responseTokens;
    } else {
      step.kind = "generation";
      const promptTokens = stepPromptTokens(raw);
      step.report = {
        outputTokens: raw.outputTokens,
        thinkingTokens: raw.thinkingTokens,
        ...(promptTokens !== undefined ? { promptTokens } : {}),
      };
      step.hasTools = raw.hasToolCalls === true;
    }
    steps.set(step.stepIndex, step);
  }
  return [...steps.values()].sort((a, b) => a.stepIndex - b.stepIndex);
}

function page(session, part, scope, data, limit, before) {
  const { items, status, epochs = [] } = data;
  const generation = data.revision;
  const prefix = revision(["antigravity-turn-usage-v1", session, part, scope]) + ".";
  let start = 0;
  if (before != null) {
    if (typeof before !== "string" || !before.startsWith(prefix) || !/^[a-f0-9]{16}\.\d+$/.test(before.slice(prefix.length))) {
      throw new HttpError(400, "INVALID_CURSOR", "此游标不匹配当前会话，请重新读取");
    }
    try { start = position(generation, before.slice(prefix.length)); }
    catch { throw new HttpError(410, "CURSOR_EXPIRED", "会话索引已更新，请重新读取"); }
    if (start >= items.length) throw new HttpError(410, "CURSOR_EXPIRED", "会话索引已更新，请重新读取");
  }
  const end = Math.min(start + limit, items.length);
  const selected = items.slice(start, end);
  const oldest = end === items.length ? 0 : epochs.findIndex(epoch => epoch.epochId === selected.at(-1)?.epochId);
  const newest = start === 0 ? epochs.length - 1 : epochs.findIndex(epoch => epoch.epochId === selected[0]?.epochId);
  const currentEpochId = part === "rounds" ? epochs.at(-1)?.epochId : undefined;
  return turnUsagePage({
    items: selected,
    status,
    revision: generation,
    epochs: epochs.slice(Math.max(0, oldest), newest + 1),
    currentEpochId,
    next: end < items.length ? prefix + cursor(generation, end) : null,
  });
}

function mirrorReceipts(trace, entry) {
  if (!entry || !Array.isArray(entry.steps)) return;
  const key = (index, at) => JSON.stringify([index, time(at)]);
  const latest = new Map(entry.steps.filter(row => row && !row.isCompactionStep)
    .map(row => [key(row.stepIndex, row.createdAtMs ?? row.createdAt), row]));
  for (const step of trace.steps) {
    if (step.kind !== "generation") continue;
    const match = latest.get(key(step.stepIndex, step.at));
    if (!match || !time(step.at)) continue;
    const promptTokens = stepPromptTokens(match);
    if (step.report?.outputTokens === undefined) {
      step.report = {
        outputTokens: match.outputTokens,
        responseTokens: match.responseTokens,
        thinkingTokens: match.thinkingTokens,
        ...(promptTokens !== undefined ? { promptTokens } : {}),
      };
    } else if (step.report.promptTokens === undefined && promptTokens !== undefined) {
      step.report = { ...step.report, promptTokens };
    }
  }
}

function validPersisted(data, id) {
  if (!data || typeof data !== "object" || data.version !== 1) return false;
  if (data.sessionId !== id) return false;
  if (data.native !== true || typeof data.source !== "string" || !data.source || data.source === "monitor") return false;
  if (typeof data.family !== "string" || typeof data.revision !== "string" || !data.revision) return false;
  if (typeof data.subagent !== "boolean" || data.retiredAgents !== undefined && !Array.isArray(data.retiredAgents)) return false;
  if (data.status !== "ready" && data.status !== "partial") return false;
  if (!Array.isArray(data.items) || !Array.isArray(data.epochs)) return false;
  if (data.roundAgents !== undefined) {
    const agents = data.roundAgents;
    if (!agents || typeof agents !== "object" || !Array.isArray(agents.items)) return false;
    if (typeof agents.revision !== "string" || !agents.revision) return false;
    if (agents.status !== "ready" && agents.status !== "partial") return false;
  }
  return true;
}

function withdrawnAgent(members, retired, agentId) {
  for (let id = agentId; id; id = members.get(id)?.parentAgentId) {
    if (retired.has(id)) return true;
  }
  return false;
}

export function antigravityTurnUsage(trajectories, ownerFor, membersFor, readCache, options = {}) {
  const snapshots = new Map(), inFlight = new Map();
  const cacheDir = typeof options?.stateDir === "string" && options.stateDir
    ? join(options.stateDir, "ag-turn-usage-cache")
    : undefined;
  const fsOps = { mkdir, readFile, rename, rm, writeFile, ...options?.fs };
  const snapshotPath = id => cacheDir ? join(cacheDir, sha(id) + ".json") : undefined;
  let writeSeq = 0;

  async function readPersisted(id) {
    const file = snapshotPath(id);
    if (!file) return { exists: false };
    let raw;
    try {
      raw = await fsOps.readFile(file, "utf8");
    } catch (error) {
      if (error?.code === "ENOENT") return { exists: false };
      return { exists: false };
    }
    try {
      const parsed = JSON.parse(raw);
      return validPersisted(parsed, id)
        ? { exists: true, valid: true, data: parsed }
        : { exists: true, valid: false };
    } catch {
      return { exists: true, valid: false };
    }
  }

  async function deletePersisted(id) {
    const file = snapshotPath(id);
    if (!file) return;
    await fsOps.rm(file, { force: true }).catch(() => {});
  }

  async function writePersisted(id, snapshot) {
    if (!cacheDir || snapshot?.native !== true || !snapshot.source || snapshot.source === "monitor" || snapshot.status === "building") {
      return;
    }
    const target = snapshotPath(id);
    const temp = `${target}.${process.pid}.${Date.now()}.${++writeSeq}.tmp`;
    const payload = JSON.stringify({
      version: 1,
      sessionId: id,
      source: snapshot.source,
      native: true,
      family: snapshot.family,
      subagent: Boolean(snapshot.subagent),
      status: snapshot.status,
      revision: snapshot.revision,
      items: snapshot.items,
      epochs: snapshot.epochs,
      retiredAgents: snapshot.retiredAgents,
      ...(snapshot.roundAgents ? { roundAgents: snapshot.roundAgents } : {}),
    });
    try {
      await fsOps.mkdir(cacheDir, { recursive: true });
      await fsOps.writeFile(temp, payload, "utf8");
      await fsOps.rename(temp, target);
    } catch {
      await fsOps.rm(temp, { force: true }).catch(() => {});
    }
  }

  async function load(id, entry, cache, subagent, { parent, members }, buildRoundAgents) {
    const [file, wal] = await trajectories.nativeStats(id);
    let previous = snapshots.get(id);
    const native = Boolean(file?.isFile());
    if (!native && previous?.native) {
      snapshots.delete(id);
      await deletePersisted(id);
      return;
    }
    if (!native && !Array.isArray(entry?.steps)) {
      snapshots.delete(id);
      await deletePersisted(id);
      return;
    }
    const source = fileIdentity(file) ?? "monitor";
    const cacheStamp = entry && (entry.signature ?? snapshotStamp(cache?.info));
    const isSubagent = Boolean(subagent);
    const family = revision([isSubagent, parent, [...members.keys()].sort()]);
    if (!native) {
      if (!previous) await deletePersisted(id);
    } else if (previous && (!previous.native || previous.source === "monitor" || previous.source !== source || previous.family !== family || previous.subagent !== isSubagent)) {
      snapshots.delete(id);
      await deletePersisted(id);
      previous = undefined;
    }
    const key = JSON.stringify([snapshotStamp(file), snapshotStamp(wal), cacheStamp, family]);
    if (previous?.key === key) return previous;
    const shared = inFlight.get(id);
    if (shared?.key === key) return shared.promise;

    const work = Promise.resolve().then(async () => {
      let fallback;
      if (native) {
        if (previous?.native && previous.source !== "monitor" && previous.source === source && previous.family === family && previous.subagent === isSubagent) {
          fallback = previous;
        } else {
          const persisted = await readPersisted(id);
          if (persisted.exists) {
            if (persisted.valid && persisted.data.source === source && persisted.data.family === family && persisted.data.subagent === isSubagent) {
              fallback = persisted.data;
            } else {
              await deletePersisted(id);
            }
          }
        }
      }

      let trace;
      if (native) {
        try {
          trace = await readAgyTurnSqlite(await trajectories.resolveNative(id), id, isSubagent);
        } catch {
          if (fallback) return { ...fallback, status: "building" };
          return;
        }
        if (trace.mismatch) {
          if (inFlight.get(id)?.key === key) snapshots.delete(id);
          await deletePersisted(id);
          return;
        }
        const current = await trajectories.nativeStats(id);
        if (fileIdentity(current[0]) !== source) {
          if (inFlight.get(id)?.key === key) snapshots.delete(id);
          await deletePersisted(id);
          return;
        }
        if (snapshotStamp(current[0]) !== snapshotStamp(file) || snapshotStamp(current[1]) !== snapshotStamp(wal)) {
          if (fallback) return { ...fallback, status: "building" };
          return;
        }
        mirrorReceipts(trace, entry);
      } else {
        trace = { steps: cachedSteps(entry), incomplete: true };
      }
      const latestNative = Math.max(file?.mtimeMs ?? 0, wal?.mtimeMs ?? 0);
      const running = entry?.wasRunning === true && (!native || entry.diskMtimeMs >= latestNative - 5000);
      const projected = project(trace.steps, { id, parent, members, incomplete: trace.incomplete, running });
      projected.retiredAgents = trace.retiredAgents ?? [];
      const published = {
        ...projected,
        source,
        native,
        subagent: isSubagent,
        key,
        family,
        revision: revision([id, source, family, projected]),
      };
      if (buildRoundAgents) published.roundAgents = buildRoundAgents(published);
      if (inFlight.get(id)?.key === key) {
        snapshots.delete(id);
        if (snapshots.size >= 64) snapshots.delete(snapshots.keys().next().value);
        snapshots.set(id, published);
        await writePersisted(id, published);
      }
      return published;
    });
    inFlight.set(id, { key, promise: work });
    try { return await work; }
    finally { if (inFlight.get(id)?.promise === work) inFlight.delete(id); }
  }

  return async function readTurnUsage(id, { part, agentScope = "main", limit = 20, before = null }) {
    if (!["rounds", "roundAgents"].includes(part)) throw new HttpError(400, "INVALID_INCLUDE", "指定的轮次分片无效");
    if (!nativeId.test(id)) return turnUsagePage({ status: "unavailable" });
    const cache = await readCache();
    const root = ownEntry(cache, id);
    const rootFamily = membersFor(id, cache?.entries);
    const { members, known, mainActivity } = rootFamily;
    const owner = ownerFor(id);
    const mainSubagent = Boolean(owner.isSubagent || rootFamily.parent);
    const size = count(limit) > 0 ? Math.min(50, limit) : 20;
    const buildRoundAgents = (main) => {
      const activity = (agentId, nativeActivity) => time(nativeActivity) ?? time(ownEntry(cache, agentId)?.lastModifiedMs) ?? null;
      const retired = new Set(main.retiredAgents ?? []);
      const children = [...members.values()].filter(agent => !withdrawnAgent(members, retired, agent.agentId)).map(agent => ({
        agentId: agent.agentId, kind: "subagent", label: agent.agentLabel, lastActiveAt: activity(agent.agentId, agent.lastActiveAt),
      })).sort((a, b) => (b.lastActiveAt ?? "").localeCompare(a.lastActiveAt ?? "") || a.agentId.localeCompare(b.agentId, "en"));
      const mainUpdated = main.items.find(row => row.lastActiveAt)?.lastActiveAt;
      const items = [{ agentId: "main", kind: "main", label: owner.subagentRole ?? (mainSubagent ? "子代理" : "主代理"),
        lastActiveAt: activity(id, mainActivity) ?? mainUpdated ?? null }, ...children];
      return {
        items,
        status: known ? "ready" : "partial",
        revision: revision([id, main.source, main.family, items]),
      };
    };
    if (part === "roundAgents") {
      const main = await load(id, root, cache, mainSubagent, rootFamily, buildRoundAgents);
      if (!main) return turnUsagePage({ status: "unavailable" });
      if (main.status === "building" && main.roundAgents) {
        return page(id, part, "main", { ...main.roundAgents, status: "building" }, size, before);
      }
      const agentsData = buildRoundAgents(main);
      if (main.status !== "building" && main.native && main.source !== "monitor" && main.roundAgents?.revision !== agentsData.revision) {
        main.roundAgents = agentsData;
        await writePersisted(id, main);
      }
      return page(id, part, "main", { ...agentsData, status: main.status === "building" ? "building" : agentsData.status }, size, before);
    }
    const agentId = agentScope === "main" ? id : agentScope;
    if (agentScope !== "main" && !members.has(agentId)) {
      throw new HttpError(404, "SESSION_NOT_FOUND", "此代理不属于当前会话");
    }
    if (agentScope !== "main") {
      const main = await load(id, root, cache, mainSubagent, rootFamily, buildRoundAgents);
      if (!main) return turnUsagePage({ status: "unavailable" });
      if (withdrawnAgent(members, new Set(main.retiredAgents ?? []), agentId)) {
        throw new HttpError(404, "SESSION_NOT_FOUND", "此代理不属于当前会话");
      }
    }
    const family = agentScope === "main" ? rootFamily : membersFor(agentId, cache?.entries);
    const value = await load(
      agentId,
      ownEntry(cache, agentId),
      cache,
      agentScope !== "main" || mainSubagent,
      family,
      agentScope === "main" ? buildRoundAgents : undefined,
    );
    return value ? page(id, part, agentScope, value, size, before) : turnUsagePage({ status: "unavailable" });
  };
}
