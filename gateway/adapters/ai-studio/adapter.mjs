import { observedSettings } from "./browser.mjs";
import { createHash } from "node:crypto";
import { cursor, HttpError, position, sha, summarize } from "../../shared/common.mjs";

const missing = () => new HttpError(404, "SESSION_NOT_FOUND", "该 AI Studio 会话未登记");
const waitForBrowser = () => new HttpError(503, "STUDIO_SNAPSHOT_UNAVAILABLE", "等已登记的 AI Studio 标签页同步历史");
const expired = () => new HttpError(410, "CURSOR_EXPIRED", "AI Studio 游标已更新，请重新读取");
const turnMessageId = (id, turnIndex) => "studio-" + sha(JSON.stringify([id, turnIndex])).slice(0, 24);

export function aiStudioAdapter(studio, browser) {
  const cache = new Map();

  function snapshot(id) {
    const registration = browser.registration(id);
    if (!registration) throw missing();
    const saved = browser.stored(id) ?? (browser.status(id).liveTurn
      ? { history: [], stamp: "live", updatedAt: "1970-01-01T00:00:00.000Z" } : undefined);
    if (!saved) throw waitForBrowser();
    if (cache.get(id)?.stamp === saved.stamp) return cache.get(id);
    const prefix = [sha("aistudio:" + id)];
    const messages = saved.history.map(({ role, text, turnIndex, thoughts }, index) => {
      const fields = [role, text];
      if (turnIndex !== undefined || thoughts) fields.push(turnIndex ?? index, thoughts ?? "");
      const hash = createHash("sha256").update(prefix[index]).update(JSON.stringify(fields)).digest("hex");
      prefix.push(hash);
      const key = turnIndex === undefined ? "studio-" + hash.slice(0, 24) : turnMessageId(id, turnIndex);
      return { id: key, role: role === "user" ? "user" : "assistant", text, status: "final",
        meta: { turnIndex: turnIndex ?? index, ...(thoughts ? { thoughts } : {}),
          actions: role === "user" ? ["edit", "delete"] : ["rerun", "delete", "edit"] } };
    });
    const title = saved.title || registration.title || "AI Studio 会话";
    const value = { prefix, messages, stamp: saved.stamp, session: {
      ...summarize("aistudio", id, title, saved.updatedAt, { preview: messages.at(-1)?.text }),
      platformTitle: title, sourceKind: "browser_live",
    } };
    cache.delete(id);
    cache.set(id, value);
    if (cache.size > 4) cache.delete(cache.keys().next().value);
    return value;
  }

  function view(value, status = browser.status(value.session.nativeId)) {
    const { online, state, canInterruptTurn, currentTurnId } = status;
    return { ...value.session, writable: online, status: state, canInterruptTurn, currentTurnId,
      browserActivity: status.browserActivity,
      modelSettings: Boolean(browser.stored(value.session.nativeId)?.modelSettings) };
  }
  function transcript(id) {
    const value = snapshot(id);
    const status = browser.status(id);
    const { livePrompt, liveTurn } = status;
    let prompt;
    if (livePrompt) {
      const { operationId, text, turnIndex } = livePrompt;
      const collided = liveTurn?.turnIndex === turnIndex || value.messages.some(row => row.meta.turnIndex === turnIndex);
      prompt = { id: collided ? "studio-op-" + sha(operationId).slice(0, 24) : turnMessageId(id, turnIndex),
        role: "user", status: "final", text, operationId, meta: { turnIndex, actions: ["edit", "delete"] } };
    }
    return { ...value, status, prompt, length: value.messages.length + (prompt ? 1 : 0) };
  }

  const promptTag = message => sha(JSON.stringify([message.operationId, message.id, message.text])).slice(0, 16);
  function mark(value, n) {
    if (n <= value.messages.length) return cursor(value.prefix[n], n);
    // Anchor the provisional row to the committed prefix so settling or
    // withdrawing it does not invalidate a mobile resume/pagination cursor.
    return mark(value, n - 1) + ":" + promptTag(value.prompt);
  }
  function index(value, input) {
    if (input == null || input === "") return;
    const [anchor, live, ...extra] = String(input).split("~");
    const [base, tag, ...trailing] = anchor.split(":");
    if (trailing.length || (tag !== undefined && !/^[a-f0-9]{16}$/.test(tag))) throw expired();
    if (extra.length || (live !== undefined && !/^\d+\.\d{1,6}\.[a-f0-9]{16}\.[a-f0-9]{16}$/.test(live))) throw expired();
    const n = Number(base.split(".")[1]);
    if (!Number.isSafeInteger(n) || !value.prefix[n]) throw expired();
    try { position(value.prefix[n], base); }
    catch { throw expired(); }
    if (tag) {
      const [row] = selected(value.session.nativeId, value, n, n + 1);
      if (row?.operationId && promptTag(row) === tag) return n + 1;
    }
    return n;
  }
  function selected(id, value, from, to) {
    const operations = browser.bindings(id, from, to);
    const rows = value.messages.slice(from, to).map((entry, offset) => {
      const operationId = operations.get(from + offset);
      return operationId ? { ...entry, operationId } : entry;
    });
    if (value.prompt && from <= value.messages.length && to > value.messages.length) rows.push(value.prompt);
    return rows;
  }

  function partial(id, turn, base, after) {
    const { turnIndex, thoughts = "" } = turn;
    const digest = str => sha(str).slice(0, 16);
    const prior = after?.split("~")[1]?.split(".");
    const thoughtsStreaming = Boolean(thoughts && !turn.text.trim());
    const thoughtHash = digest(JSON.stringify([thoughts, thoughtsStreaming]));
    let text = turn.text;
    // SSE deltas carry text only. Publish changed metadata with the prior body first,
    // then let the following poll append new text from the same transcript cursor.
    if (prior && Number(prior[0]) === turnIndex && prior[3] !== thoughtHash) {
      const prefix = text.slice(0, Number(prior[1]));
      if (digest(prefix) === prior[2]) text = prefix;
    }
    const next = base + "~" + [turnIndex, text.length, digest(text), thoughtHash].join(".");
    return { id: next, message: { id: turnMessageId(id, turnIndex), role: "assistant", status: "streaming", text,
      meta: { turnIndex, thoughts, thoughtsStreaming } } };
  }
  async function interrupt(id, { clearQueue, expectedTurnId } = {}) {
    if (!browser.hasSession(id)) throw missing();
    const stopped = browser.requestStop(id, expectedTurnId);
    const cancellations = clearQueue === false ? [] : browser.cancelQueued(id);
    return { effective: stopped ? "browser_stop_requested" : "queue_only",
      clearedQueueCount: cancellations.length, cancellations, stopped };
  }

  return {
    maxStreamIntervalMs: 200,
    turnAction: browser.turnAction,
    patchStudioConfig: browser.patchStudioConfig,
    readStudioConfig(id) {
      if (!browser.hasSession(id)) throw missing();
      const saved = browser.stored(id);
      if (!saved) throw waitForBrowser();
      return { ok: true, sessionId: "aistudio:" + id, writable: browser.status(id).online,
        studioConfig: observedSettings(saved) };
    },
    modelSettings: {
      supports: (id) => browser.hasSession(id) && Boolean(browser.stored(id)?.modelSettings),
      read(id) {
        const current = browser.stored(id)?.modelSettings;
        return { scope: "session", effective: "native", provider: "Google AI Studio",
          current, options: [], availability: "read_only", writable: false };
      }
    },
    async health() {
      const ready = browser.listSessionIds().some(id => browser.status(id).online && browser.metadata(id));
      return { ready, detail: ready ? "已连接登记的 AI Studio 标签页" : "等待浏览器 AI Studio 标签页接入" };
    },
    async list(limit) {
      const sessions = browser.listSessionIds().filter((id) => browser.stored(id)).map((id) => view(snapshot(id)));
      return sessions.sort((a, b) => b.updatedAt.localeCompare(a.updatedAt)).slice(0, limit);
    },
    directoryMember(id) {
      if (browser.stored(id)) return view(snapshot(id));
    },
    async describe(id) {
      const registration = browser.registration(id);
      if (!registration) throw missing();
      const saved = browser.metadata(id);
      const { online, state, canInterruptTurn, currentTurnId, browserActivity } = browser.status(id);
      const title = saved?.title || registration.title || "AI Studio 会话";
      const updatedAt = saved?.updatedAt ?? "1970-01-01T00:00:00.000Z";
      return {
        ...summarize("aistudio", id, title, updatedAt, { status: state, writable: online && Boolean(saved || canInterruptTurn) }),
        platformTitle: title, sourceKind: "browser_live", archived: false, currentTurnId, canInterruptTurn,
        browserActivity,
        modelSettings: Boolean(saved?.model), model: saved?.model ?? undefined, lastEventAt: updatedAt,
      };
    },
    async page(id, before, limit) {
      const value = transcript(id);
      const end = index(value, before) ?? value.length;
      const liveTurn = before ? undefined : value.status.liveTurn;
      const replaced = liveTurn ? value.messages.findIndex(entry => entry.meta.turnIndex === liveTurn.turnIndex) : -1;
      const append = liveTurn && replaced < 0;
      const start = Math.max(0, end + (append ? 1 : 0) - limit);
      const messages = selected(id, value, start, end);
      const latestEventId = mark(value, value.length);
      if (liveTurn && (append || replaced >= start)) {
        const streaming = partial(id, liveTurn, latestEventId).message;
        if (append) messages.push(streaming);
        else messages[replaced - start] = streaming;
      }
      return {
        session: view(value, value.status), messages, nextBefore: start > 0 ? mark(value, start) : null, latestEventId,
      };
    },
    validateCursor(id, after) { index(transcript(id), after); },
    async changes(id, after) {
      const value = transcript(id);
      const start = index(value, after) ?? value.messages.length;
      const messages = selected(id, value, start, start + 100);
      const events = messages.map((entry, i) => ({ id: mark(value, start + i + 1), message: entry }));
      let next = mark(value, start + messages.length);
      const { state, liveTurn, currentTurnId, canInterruptTurn } = value.status;
      if (liveTurn && start + messages.length === value.length) {
        const event = partial(id, liveTurn, next, after);
        if (after !== event.id) events.push(event);
        next = event.id;
      } else if (!liveTurn && !events.length && after?.includes("~")) {
        const turnIndex = Number(after.split("~")[1].split(".")[0]);
        const final = value.messages.find(entry => entry.meta.turnIndex === turnIndex && entry.role === "assistant");
        if (final) events.push({ id: next, message: final });
        else if (!after.split("~")[0].includes(":")) throw expired();
      }
      return {
        events, next, status: state, currentTurnId, canInterruptTurn,
      };
    },
    async validateSend(id) {
      snapshot(id);
      if (!browser.status(id).online) throw new HttpError(409, "WAITING_FOR_ACTIVE_TURN", "等已登记的 AI Studio 标签页返回");
    },
    canReconcile: (id) => browser.hasSession(id),
    acceptsRunningQueue: () => true,
    observe: (id, operationId) => browser.fact(id, operationId),
    send(id, text, operationId) { return browser.enqueue(id, text, operationId); },
    interrupt,
    async stop(id, input) {
      if (browser.status(id).canInterruptTurn) return interrupt(id, input);
      throw new HttpError(409, "STOP_UNAVAILABLE", "当前网页没有正在生成的轮次");
    },
  };
}
