import { subscribeCompaction, pendingCompaction, clearCompaction } from "../application/compaction-wakeup.mjs";
import timers from "node:timers/promises";
import { queuedStartState } from "../contracts/session-commands.mjs";
import { projectSendModes } from "../application/send-modes.mjs";

const eventPacket = (type, value, id) =>
  (id ? "id: " + id + "\n" : "") + "event: " + type + "\ndata: " + JSON.stringify(value) + "\n\n";

function writable(res, text, ms, metrics) {
  if (res.destroyed || res.writableEnded) return Promise.resolve(false);
  if (res.write(text)) return Promise.resolve(true);
  metrics?.pressured();
  return new Promise((resolve) => {
    const finish = (value) => {
      clearTimeout(timer);
      res.off("drain", drained);
      res.off("close", closed);
      resolve(value);
    };
    const drained = () => finish(true);
    const closed = () => finish(false);
    const timer = setTimeout(() => {
      metrics?.dropped();
      res.destroy();
      finish(false);
    }, ms);
    res.once("drain", drained);
    res.once("close", closed);
  });
}

function structuralProgress(snapshot) {
  return JSON.stringify(snapshot && [snapshot.status, snapshot.turnId, snapshot.goal, snapshot.pastGoals, snapshot.focus, snapshot.steps, snapshot.pendingApproval, snapshot.compaction, snapshot.waitTimers]);
}

export async function stream(req, res, opts) {
  const { after, change, latest, initialState, initialTurnId, initialProgress, initialExtensions, progress, ping = 12000, backpressure = 1500,
    sessionId, metrics, queueDepth, activeStreams, deliveries, native, publications = [], context, writable: initialWritable, holdSessionWrites = false, capabilities = [], initialSendModes, cancelQueued } = opts;
  const copyEvents = new Set(["progress", "plan", "activity", "status"]);
  const packet = (type, value, id) => eventPacket(type, opts.copies && copyEvents.has(type) ? opts.copies(value) : value, id);
  const project = opts.project ?? (message => message);
  const closed = new AbortController();
  const onClose = () => closed.abort();
  res.once("close", onClose);
  const signal = opts.signal ? AbortSignal.any([opts.signal, closed.signal]) : closed.signal;
  let output = Promise.resolve(true);
  const write = text => output = output.then(open => open && !signal.aborted && writable(res, text, backpressure, metrics));
  let heartbeatQueued = false;
  const heartbeat = setInterval(() => {
    if (signal.aborted || heartbeatQueued) return;
    heartbeatQueued = true;
    void write(packet("ping", { t: Date.now() })).finally(() => { heartbeatQueued = false; }).catch(() => {});
  }, ping);
  heartbeat.unref();
  res.writeHead(200, {
    ...(opts.gatewayId ? { "X-Pocket-Gateway-Id": opts.gatewayId } : {}),
    "Content-Type": "text/event-stream; charset=utf-8",
    "Cache-Control": "no-cache, no-transform",
    "Connection": "keep-alive",
    "X-Accel-Buffering": "no",
  });
  res.flushHeaders();
  metrics?.opened();
  let state = initialState;
  let sessionWritable = Boolean(initialWritable && !holdSessionWrites);
  let sentWritable = sessionWritable;
  const interval = opts.interval ?? 200;
  const maxIdleInterval = Math.max(interval, opts.maxIdleInterval ?? 1000);
  let pollInterval;
  let errorDelay = 0;
  let cursor = after;
  let deliveryCursor;
  let sentState = false;
  let acceptsRunningQueue = initialSendModes?.wait?.acceptsRunningQueue;
  const published = new Map();
  const unsubscribe = [];
  const stopSubscriptions = () => { for (const stop of unsubscribe.splice(0)) stop(); };
  signal.addEventListener("abort", stopSubscriptions, { once: true });
  const polled = publications.filter(item => !item.subscribe);
  let sources = publications;
  function publish(event, value, revision) {
    if (!value || signal.aborted) return;
    const seen = revision(value);
    if (published.get(event) === seen) return;
    published.set(event, seen);
    return write(packet(event, value));
  }
  const partials = new Map();
  const finalized = new Set((opts.initialReplies ?? []).map(message => message.id));
  const activeTools = new Map();
  const seenNativeTools = new Set();
  let sentDetail = "";
  let extensions = initialExtensions;
  let sentExtensions = JSON.stringify(extensions);
  let sentTurnId = null;
  let knownTurnId = initialTurnId ?? null;
  let endedTurnId;
  let sentSteerSupported;
  let sentSteerConfigured;
  let sentSteerOwnerOffline = initialSendModes?.immediate.reasonCode === "OWNER_OFFLINE";
  let sentImmediateIdle;
  let idleQueueStart = opts.initialSendModes?.immediate.target === "new_turn";
  let sentIdleQueueStart = idleQueueStart;
  let sentCanInterrupt = capabilities.includes("interruptTurn");
  let sentCanCancel = capabilities.includes("cancelQueued");
  let turn;
  let contextInFlight = false;
  let pendingContext;
  let sentContextRevision;
  let lastContextRead = -Infinity;
  let contextWanted = true;
  let contextIndexing = false;
  let finalContextAt;
  let emittedProgress = initialProgress;
  let progressWire = initialProgress ? JSON.stringify(initialProgress) : "";
  let progressShape = structuralProgress(initialProgress);
  let emittedAt = Date.now();
  let checkingProgress = false;
  let staleProgressNeeded = false;
  let pendingProgress;
  let progressKey;
  let checkedAt = -Infinity;
  unsubscribe.push(subscribeCompaction(sessionId, () => { staleProgressNeeded = true; }));

  function nextProgress(nextState, turnId, live, hasNewEvents = false) {
    if (!progress) return "";
    const key = nextState + ":" + (turnId ?? "") + ":" + JSON.stringify(extensions);
    const keyChanged = progressKey !== key;
    if (keyChanged) {
      progressKey = key;
      pendingProgress = undefined;
      checkedAt = -Infinity;
    }
    const active = ["running", "waiting", "queued"].includes(nextState);
    const backgroundCleared = !active && !extensions?.backgroundActive &&
      (emittedProgress?.extensions?.backgroundActive === true || Number(emittedProgress?.backgroundTaskCount) > 0);
    const settling = !active && (["running", "waiting", "queued"].includes(emittedProgress?.status) || backgroundCleared);
    const idleFrame = () => ({ schemaVersion: 2, sessionId,
        platform: emittedProgress.platform, turnId: emittedProgress.turnId, status: nextState,
        ...(emittedProgress.goal ? { goal: emittedProgress.goal } : {}),
        ...(emittedProgress.pastGoals?.length ? { pastGoals: emittedProgress.pastGoals } : {}),
        ...(extensions ? { extensions } : {}) });
    const now = Date.now();
    const shouldCheckIdle = !active && (keyChanged || hasNewEvents);
    const recheck = !active && (emittedProgress?.compaction || pendingCompaction(sessionId)) && now - checkedAt >= 1000;
    const wantCheck = active || shouldCheckIdle || staleProgressNeeded || recheck;
    if (wantCheck && checkingProgress && (keyChanged || hasNewEvents)) {
      staleProgressNeeded = true;
    } else if (wantCheck && !checkingProgress && (shouldCheckIdle || staleProgressNeeded || now - checkedAt >= 175) && res.writableLength <= 16 * 1024) {
      checkingProgress = true;
      staleProgressNeeded = false;
      checkedAt = now;
      const readKey = key;
      Promise.resolve().then(() => progress(nextState, turnId, live, extensions, emittedProgress?.goal)).then(view => {
        if (signal.aborted) return;
        if (progressKey !== readKey) {
          staleProgressNeeded = true;
          return;
        }
        if (view?.compaction?.completedAt) clearCompaction(sessionId, view.compaction.completedAt);
        if (view) pendingProgress = view;
        else if (settling || (!active && emittedProgress?.compaction)) pendingProgress = idleFrame();
      }).catch(() => {
        if (progressKey === readKey && settling) pendingProgress = idleFrame();
      }).finally(() => { checkingProgress = false; });
    }
    if (!pendingProgress) return "";
    const wire = JSON.stringify(pendingProgress);
    if (progressWire === wire) { pendingProgress = undefined; return ""; }
    const shape = structuralProgress(pendingProgress);
    if (active && shape === progressShape && now - emittedAt < 400) return "";
    if (res.writableLength > 16 * 1024 && active) return "";
    const next = pendingProgress;
    pendingProgress = undefined;
    const plan = JSON.stringify(next.steps) !== JSON.stringify(emittedProgress?.steps)
      ? packet("plan", { sessionId, steps: next.steps ?? [] }) : "";
    emittedProgress = next;
    progressWire = wire;
    progressShape = shape;
    emittedAt = now;
    return packet("progress", next) + plan;
  }

  function refreshContext(nextState, batch, now) {
    if (!context) return;
    if (state === "running" && nextState !== "running") finalContextAt ??= now + 400;
    if (nextState === "running") finalContextAt = undefined;
    if (batch.events.length || batch.next !== cursor || nextState === "running" || contextIndexing) contextWanted = true;
    const final = finalContextAt !== undefined && now >= finalContextAt;
    if (contextInFlight || res.writableLength > 16 * 1024 ||
        (!final && (finalContextAt !== undefined || !contextWanted || now - lastContextRead < 3000))) return;
    contextInFlight = true;
    contextWanted = false;
    lastContextRead = now;
    if (final) finalContextAt = undefined;
    Promise.resolve().then(context).then(view => {
      if (!view || signal.aborted) return;
      contextIndexing = view.indexing === true;
      if (view.telemetryRevision !== sentContextRevision) pendingContext = view;
      else pendingContext = undefined;
    }).catch(() => { contextWanted = true; }).finally(() => { contextInFlight = false; });
  }
  if (initialState === "running") turn = { started:performance.now(), chunks:0, chars:0, last:0 };
  function measure(phase, readMs) {
    const elapsed = performance.now() - turn.started;
    const ttfbMs = turn.first === undefined ? null : Math.round(turn.first);
    const span = (turn.lastChunk ?? 0) - (turn.first ?? 0);
    const charsPerSec = turn.chunks > 1 && span > 0 ? Math.round(turn.chars * 10000 / span) / 10 : null;
    if (phase === "final") metrics.observed(ttfbMs, charsPerSec);
    turn.last = performance.now();
    return packet("telemetry",{ sessionId, phase, basis:"gateway", ttfbMs, elapsedMs:Math.round(elapsed),
      chars:turn.chars, charsPerSec, chunkRateHz:elapsed > 0 ? Math.round(turn.chunks * 10000 / elapsed) / 10 : null,
      coalesceMs:interval, queueDepth:queueDepth(), droppedChunks:0, upstreamLatencyMs:Math.round(readMs),
      gatewayRssMb:metrics.rss(), activeStreams:activeStreams() });
  }
  try {
    for (const message of opts.unexportedMessages ?? []) {
      if (!(await write(packet("message", await project(message))))) return;
      finalized.add(message.id);
    }
    let first = "";
    if (initialProgress) {
      const compat = initialProgress.activities ?? [];
      for (const item of compat) {
        if (item.name || item.title) activeTools.set(item.id, item.title ?? item.name);
        seenNativeTools.add(item.id + ":" + item.state);
      }
      first = packet("progress", initialProgress) + packet("activity", { sessionId, items: compat });
      if (initialProgress.steps) first += packet("plan", { sessionId, steps: initialProgress.steps });
      emittedAt = Date.now();
    }
    if (initialSendModes && (!opts.replaying || ["running", "streaming", "waiting", "queued"].includes(initialState))) {
      first += packet("status", { status: state, writable: sessionWritable, gatewayId: opts.gatewayId, sendModes: initialSendModes, extensions, capabilities,
        ...(opts.slashCatalog ? { slashCatalog: opts.slashCatalog, slashCatalogRevision: opts.slashCatalog.catalogRevision } : {}),
        currentTurnId: knownTurnId, steerAvailable: initialSendModes.immediate.available });
      sentState = true;
      sentWritable = sessionWritable;
      if (opts.slashCatalog) published.set("slashCatalogChanged", JSON.stringify(opts.slashCatalog));
      sentTurnId = knownTurnId;
      sentSteerSupported = sessionWritable && capabilities.includes("steer");
      sentSteerConfigured = initialSendModes.immediate.supported;
      sentImmediateIdle = initialSendModes.immediate.target === "new_turn";
    }
    if (first && !(await write(first))) return;
    while (!signal.aborted) {
      const started = Date.now();
      let changed = false;
      for (const { event, read, revision, subscribe } of sources) {
        if (signal.aborted) return;
        if (subscribe) {
          unsubscribe.push(subscribe(value => {
            publish(event, value, revision)?.catch(() => res.destroy());
          }));
          continue;
        }
        const value = await Promise.resolve().then(read).catch(() => undefined);
        const pending = publish(event, value, revision);
        if (!pending) continue;
        if (!(await pending)) return;
        changed = true;
      }
      sources = polled;
      if (deliveries) {
        const rows = deliveries(deliveryCursor);
        if (rows.length) changed = true;
        for (const row of rows) {
          if (!(await write(packet("message", await project(JSON.parse(row.message), { delivery: true }))))) return;
        }
        deliveryCursor = rows.at(-1)?.seq ?? deliveryCursor ?? 0;
      }
      let batch;
      const readStart = performance.now();
      try {
        batch = await change(cursor);
        if (errorDelay) changed = true;
        errorDelay = 0;
      } catch (error) {
        if (latest && (error.code === "INVALID_CURSOR" || error.code === "CURSOR_EXPIRED")) {
          await write(packet("reset", { cursorExpired: true, latestEventId: await latest() }));
          break;
        }
        const detail = "等待本机服务恢复";
        if (!errorDelay) {
          if (!(await write(packet("status", { status: "error", gatewayId: opts.gatewayId, detail }) + nextProgress("error", null)))) break;
          // The next successful batch can omit status. Keep the last provider state for recovery.
          sentState = false;
        }
        errorDelay = errorDelay ? Math.min(errorDelay * 2, Math.max(interval, 4000)) : Math.max(interval, 500);
        await timers.setTimeout(errorDelay, undefined, { signal });
        continue;
      }
      const readMs = performance.now() - readStart;
      if (batch) {
        if (Object.hasOwn(batch, "extensions")) extensions = batch.extensions ?? undefined;
        const observed = native?.snapshot();
        const terminalTurnId = batch.terminalTurnId;
        const active = batch.currentTurnId ?? knownTurnId;
        const terminal = batch.turnEnded === true && (!terminalTurnId || !active || terminalTurnId === active);
        if (terminal) endedTurnId = terminalTurnId ?? knownTurnId ?? sentTurnId ?? observed?.activeTurnId ?? endedTurnId;
        const staleObservation = Boolean(endedTurnId && observed?.activeTurnId === endedTurnId);
        const live = terminal || staleObservation ? undefined : observed;
        const terminalMessages = terminal ? batch.terminalMessages ?? [] : [];
        const fileEvents = batch.events.map(item => live?.joined && live.tools.length
          ? { ...item, activities: item.activities?.filter(row => row.subagentLink) } : item);
        const fileMessages = new Set(fileEvents.map(({ message }) => message?.id));
        const liveMessages = (live?.messages ?? (terminal ? [] : batch.liveMessages) ?? []).filter(message => {
          const { id, status, text } = message;
          if (fileMessages.has(id) || finalized.has(id)) return false;
          const prior = partials.get(id);
          const phase = message.meta?.phase;
          return status === "streaming" ? !prior || prior.nativeText !== text || prior.phase !== phase || prior.turnId !== message.turnId
            : Boolean(prior) || phase === "commentary";
        });
        const terminalReplies = terminalMessages.filter(({ id, status }) =>
          status === "final" && !fileMessages.has(id) && !finalized.has(id));
        for (const event of fileEvents) for (const row of event.activities ?? []) {
          if (row.subagentLink) seenNativeTools.add(row.id + ":" + row.state);
        }
        const liveTools = live?.tools.filter(({ id, state }) => !seenNativeTools.has(id + ":" + state)) ?? [];
        for (const { id, state } of liveTools) seenNativeTools.add(id + ":" + state);
        while (seenNativeTools.size > 64) seenNativeTools.delete(seenNativeTools.values().next().value);
        const events = [
          ...fileEvents,
          ...liveMessages.map((message) => ({ message })),
          ...terminalReplies.map((message) => ({ message })),
          ...(liveTools.length ? [{ activities: liveTools }] : []),
        ];
        if (terminal) knownTurnId = null;
        else if (Object.hasOwn(batch, "currentTurnId")) knownTurnId = batch.currentTurnId;
        else if (batch.status && batch.status !== "running") knownTurnId = null;
        const reportedEnded = Boolean(endedTurnId && knownTurnId === endedTurnId);
        const currentTurnId = live?.activeTurnId ?? (reportedEnded ? null : knownTurnId) ?? null;
        const priorState = state === "error" ? initialState : state;
        const publishStatus = !batch.awaitingTerminal || priorState === "running";
        const nextState = currentTurnId ? "running" : terminal ? batch.status ?? "idle"
          : reportedEnded && batch.status === "running" ? priorState : batch.status ?? priorState;
        const nextWritable = !holdSessionWrites && (typeof batch.writable === "boolean" ? batch.writable : sessionWritable);
        const steerSupported = nextWritable && (batch.steerSupported ?? capabilities.includes("steer"));
        const steerConfigured = batch.steerConfigured ?? batch.steerSupported ?? initialSendModes?.immediate.supported;
        const steerOwnerOffline = batch.steerOwnerOffline === true;
        const immediateIdle = batch.immediateIdle === true;
        idleQueueStart = batch.idleQueueStart ?? (nextState === state && queuedStartState(nextState, currentTurnId) && idleQueueStart);
        if (metrics && nextState === "running" && !turn) {
          turn = { started:readStart, chunks:0, chars:0, last:readStart };
        }
        const lastMessage = new Map(events.filter((item) => item.message).map((item) => [item.message.id, item]));
        let buffer = "";
        let detail = nextState === "running" ? sentDetail : "";
        for (const item of events) {
          if (buffer.length >= 32768) {
            if (!(await write(buffer))) return;
            buffer = "";
          }
          const emitsMessage = item.message && lastMessage.get(item.message.id) === item;
          const message = emitsMessage && await project(item.message, { provisional: item.provisional });
          if (item.activities?.length) {
            // Only the last frame from a native record advances the resume cursor.
            buffer += packet("activity", { sessionId, items: item.activities.map(row => ({ ...row, ...opts.activityOwner })) }, emitsMessage ? undefined : item.id);
            for (const activity of item.activities) {
              if (activity.title || activity.name) {
                activeTools.set(activity.id, activity.title || activity.name);
                if (activeTools.size > 32) activeTools.delete(activeTools.keys().next().value);
              }
              if (nextState === "running") {
                detail = activity.state === "failed" ? "工具执行失败"
                  : activity.state === "returned" ? "工具已返回" : "正在调用工具";
                const name = activeTools.get(activity.id);
                if (name) detail += " · " + name;
              }
              if (activity.state === "returned" || activity.state === "failed") activeTools.delete(activity.id);
            }
          }
          if (!emitsMessage) continue;
          const prior = partials.get(message.id);
          const phase = message.meta?.phase;
          const text = message.text ?? "";
          const streaming = message.role === "assistant" && message.status === "streaming";
          if (streaming && !prior && !text.trim() && !message.attachments?.length) continue;
          // Changes in phase or turn ownership need a fresh snapshot, even when the text is unchanged.
          const suffix = prior && prior.phase === phase && prior.turnId === message.turnId && text.startsWith(prior.text)
            ? text.slice(prior.text.length) : undefined;
          if (item.correction) {
            buffer += packet("messageCorrection", message, item.id);
            continue;
          } else if (streaming && suffix && !message.attachments?.length) {
            buffer += packet("delta", { id:message.id, role:message.role, turnId:message.turnId, append:suffix,
              seq:prior.seq + 1, status:message.status, updatedAt:new Date().toISOString() }, item.id);
          } else {
            buffer += packet("message",message,item.id);
          }
          if (streaming) {
            partials.delete(message.id);
            partials.set(message.id,{ text, phase, turnId:message.turnId, nativeText:item.message.text, seq:(prior?.seq ?? 0) + 1 });
            if (partials.size > 8) partials.delete(partials.keys().next().value);
          } else {
            partials.delete(message.id);
            if (message.role === "assistant" && !item.provisional) {
              finalized.add(message.id);
              if (finalized.size > 128) finalized.delete(finalized.values().next().value);
            }
          }
          const added = suffix ?? text;
          if (turn && phase !== "commentary" && message.role === "assistant" && message.kind !== "notice" && added) {
            const relative = performance.now() - turn.started;
            turn.first ??= relative;
            turn.lastChunk = relative;
            turn.chunks++;
            turn.chars += [...added].length;
          }
        }
        if (metrics && turn) {
          if (nextState !== "running") {
            buffer += measure("final",readMs);
            turn = undefined;
          } else if (performance.now() - turn.last >= 1500) {
            buffer += measure("streaming",readMs);
          }
        }
        if (publishStatus) buffer += nextProgress(nextState, currentTurnId, live, events.length > 0 || batch.next !== cursor);
        refreshContext(nextState, batch, Date.now());
        const nextExtensions = JSON.stringify(extensions);
        const canInterrupt = Boolean(nextWritable && currentTurnId && batch.canInterruptTurn === true);
        const canCancel = Boolean(nextWritable && cancelQueued?.());
        const nextRunningQueue = batch.acceptsRunningQueue ?? acceptsRunningQueue;
        if (publishStatus && (!sentState || nextWritable !== sentWritable || nextRunningQueue !== acceptsRunningQueue || state !== nextState || detail !== sentDetail || nextExtensions !== sentExtensions ||
            sentTurnId !== currentTurnId || sentSteerSupported !== steerSupported || sentSteerConfigured !== steerConfigured ||
            sentSteerOwnerOffline !== steerOwnerOffline || sentImmediateIdle !== immediateIdle || sentIdleQueueStart !== idleQueueStart || sentCanInterrupt !== canInterrupt || sentCanCancel !== canCancel)) {
          const actions = capabilities.filter(capability => !["send", "steer", "interruptTurn", "cancelQueued"].includes(capability));
          if (nextWritable) actions.push("send");
          if (steerSupported) actions.push("steer");
          if (canInterrupt) actions.push("interruptTurn");
          if (canCancel) actions.push("cancelQueued");
          const sendModes = projectSendModes(nextWritable, actions, nextState, currentTurnId, {
            immediate: steerConfigured, steerOwnerOffline, immediateIdle, idleQueueStart,
            acceptsRunningQueue: nextRunningQueue,
          });
          buffer += packet("status", { status: nextState, writable: nextWritable, gatewayId: opts.gatewayId, ...(detail ? { detail } : {}), sendModes, extensions, capabilities: actions,
            ...(native || Object.hasOwn(batch, "currentTurnId")
              ? { currentTurnId, steerAvailable: sendModes.immediate.available } : {}) });
          sessionWritable = nextWritable;
          sentWritable = nextWritable;
          sentExtensions = nextExtensions;
          acceptsRunningQueue = nextRunningQueue;
          sentSteerSupported = steerSupported;
          sentSteerConfigured = steerConfigured;
          sentSteerOwnerOffline = steerOwnerOffline;
          sentImmediateIdle = immediateIdle;
          sentIdleQueueStart = idleQueueStart;
          sentCanInterrupt = canInterrupt;
          sentCanCancel = canCancel;
          sentDetail = detail;
          sentTurnId = currentTurnId;
          state = nextState;
          sentState = true;
        }
        if (pendingContext && res.writableLength + Buffer.byteLength(buffer) <= 16 * 1024) {
          const { ok, ...view } = pendingContext;
          buffer += packet("context", view);
          sentContextRevision = view.telemetryRevision;
          pendingContext = undefined;
        }
        if (buffer && !(await write(buffer))) break;
        if (buffer || events.length || batch.next !== cursor) changed = true;
        cursor = batch.next;
      }
      pollInterval = pollInterval === undefined || changed || ["running", "streaming", "waiting", "queued"].includes(state)
        ? interval : Math.min(maxIdleInterval, pollInterval * 2);
      await timers.setTimeout(Math.max(0, pollInterval - (Date.now() - started)), undefined, { signal });
    }
  } catch (error) {
    if (error.name !== "AbortError" && !res.destroyed) res.destroy();
  } finally {
    signal.removeEventListener("abort", stopSubscriptions);
    stopSubscriptions();
    clearInterval(heartbeat);
    res.off("close", onClose);
    if (!res.destroyed) res.end();
  }
}
