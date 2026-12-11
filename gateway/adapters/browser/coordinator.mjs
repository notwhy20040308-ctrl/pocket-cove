import { createHash, randomBytes } from "node:crypto";
import { viewportJpeg } from "./jpeg.mjs";
import { HttpError } from "../../shared/common.mjs";
import { inactiveViewport } from "../../contracts/browser-viewport.mjs";
import { codexBrowserAdapter } from "./codex-browser-adapter.mjs";
import { antigravityBrowserAdapter } from "./antigravity-browser-adapter.mjs";

const invalid = () => new HttpError(400, "INVALID_VIEWPORT", "浏览器观察数据无效");
const forbidden = () => new HttpError(403, "VIEWPORT_BINDING_REQUIRED", "浏览器绑定已失效");
const key = () => randomBytes(32).toString("base64url");
const adapters = new Map([codexBrowserAdapter, antigravityBrowserAdapter].map(adapter => [adapter.platform, adapter]));
const actions = new Set(["open", "scroll", "click", "refresh"]);
const maxBytes = 192 * 1024;

// Only a local operator can grant access to one exact public document. Keep path, title and
// query out of phone state. Use an operator-supplied display label.
export function approvedPage(raw) {
  let page;
  try { page = new URL(raw); } catch { throw invalid(); }
  if (page.protocol !== "https:" || !page.hostname.includes(".") || page.username || page.password ||
      page.port || page.search || page.hash || /(?:^|\.)(?:google\.com|google\.cn|googleapis\.com|googleusercontent\.com|ai\.studio|makersuite\.google|localhost|local|internal)$/i.test(page.hostname) ||
      /[:\[\]]|^\d+\.\d+\.\d+\.\d+$/.test(page.hostname) || page.hostname.endsWith(".")) throw invalid();
  return page;
}

export function browserCoordinator({ clock = Date.now, hidden, adaptersByPlatform = adapters } = {}) {
  const sessions = new Map(), tokens = new Map();
  let sequence = 0, cleanup;
  function forget(item) {
    if (!item) return;
    tokens.delete(item.token);
    sessions.delete(item.sessionId);
    if (!sessions.size) { clearInterval(cleanup); cleanup = undefined; }
  }
  function sweep() {
    for (const item of sessions.values()) {
      if (item.deadline <= clock() || hidden?.has(item.sessionId)) forget(item);
      else if (item.visibleUntil <= clock()) item.frame = null;
    }
  }
  function issue(sessionId, raw, label) {
    sweep();
    const adapter = adaptersByPlatform.get(sessionId.split(":")[0]);
    if (!adapter || !/^(?:antigravity|codex):[a-zA-Z0-9_-]{1,128}$/.test(sessionId) || hidden?.has(sessionId)) throw forbidden();
    const page = approvedPage(raw);
    if (typeof label !== "string" || label.length > 80 || /[\u0000-\u001f]/.test(label)) throw invalid();
    forget(sessions.get(sessionId));
    if (sessions.size >= 32) throw new HttpError(429, "VIEWPORT_LIMIT", "浏览器观察数量已达上限");
    const item = { sessionId, adapter, token: key(), page, label, deadline: clock() + 60_000,
      paired: false, lastOrder: 0, visibleUntil: 0, frame: null };
    sessions.set(sessionId, item);
    cleanup ??= setInterval(sweep, 3000).unref();
    tokens.set(item.token, item);
    return item.token;
  }
  function binding(token, paired) {
    sweep();
    const item = tokens.get(token);
    if (!item || item.paired !== paired) throw forbidden();
    return item;
  }
  function claim(ticket) {
    const item = binding(ticket, false);
    tokens.delete(ticket);
    item.token = key();
    tokens.set(item.token, item);
    item.paired = true;
    item.deadline = clock() + 15 * 60_000;
    return { token: item.token, page: item.page.href, mode: item.adapter.modes[0] };
  }
  function publish(token, data) {
    const item = binding(token, true);
    if (!Number.isSafeInteger(data?.order) || data.order < 1) throw invalid();
    if (data.order <= item.lastOrder) return;
    item.lastOrder = data.order;
    if (data.kind === "close") { forget(item); return; }
    if (data.kind === "hidden" || data.page !== item.page.href) { item.frame = null; return; }
    if (data.kind === "snapshot" && item.frame && clock() - item.capturedAt <= 30_000) {
      item.frame.state = { ...item.frame.state, sourceKind: "artifact_snapshot" };
      item.visibleUntil = clock() + 9000;
      return;
    }
    const bytes = typeof data.jpeg === "string" && data.jpeg.length <= maxBytes * 4 / 3
      ? Buffer.from(data.jpeg, "base64") : null;
    const size = viewportJpeg(bytes);
    if (data.kind !== "frame" || !size || size.width !== data.width || size.height !== data.height || !actions.has(data.action)) {
      item.frame = null;
      throw invalid();
    }
    const hash = createHash("sha256").update(size.bytes).digest("hex");
    const etag = '"' + hash + '"';
    const old = item.frame;
    const frameSeq = old?.etag === etag ? old.state.frameSeq : ++sequence;
    const sourceKind = item.adapter.modes[0];
    const title = typeof data.title === "string" && /^[\p{L}\p{M}\p{N} ()·—–_-]{1,80}$/u.test(data.title) ? data.title : item.page.hostname;
    const pageTitle = item.label || title;
    const changed = old?.etag !== etag || old.state.lastAction !== data.action || old.state.sourceKind !== sourceKind || old.state.pageTitle !== pageTitle;
    const at = new Date(clock()).toISOString();
    const timeline = old?.state.lastAction === data.action ? old.state.timeline :
      [...(old?.state.timeline ?? []), { action: data.action, at }].slice(-6);
    item.capturedAt = clock();
    item.frame = { bytes: size.bytes, etag, state: { sessionId: item.sessionId, active: true, sourceKind,
      pageTitle, pageUrlRedacted: item.page.origin, viewportSize: { width: data.width, height: data.height },
      frameSeq, timeline, updatedAt: changed ? at : old.state.updatedAt,
      lastAction: data.action, capabilities: ["view", "refresh"] } };
    item.visibleUntil = clock() + 9000;
  }
  function frame(id) { sweep(); return sessions.get(id)?.frame; }
  function state(id) { return frame(id)?.state ?? inactiveViewport(id); }
  return { issue, claim, publish, state, frame, clear() { clearInterval(cleanup); sessions.clear(); tokens.clear(); } };
}
