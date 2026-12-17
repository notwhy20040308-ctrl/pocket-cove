// ==UserScript==
// @name         AgentPocket · Google AI Studio 网页会话桥
// @namespace    https://agentpocket.local/ai-studio
// @version      0.7.0
// @description  将本机 Google AI Studio 已保存对话一键接入 AgentPocket 手机端（动态开关、免改配置重启、仅连本机回环）
// @match        https://aistudio.google.com/*
// @connect      127.0.0.1
// @grant        GM_getValue
// @grant        GM_setValue
// @grant        GM_registerMenuCommand
// @grant        GM_xmlhttpRequest
// @run-at       document-idle
// @noframes
// ==/UserScript==

(() => {
  "use strict";

  const PROMPT_RE = /^(?:\/app)?\/prompts\/([A-Za-z0-9_-]{8,128})$/;
  const DEFAULT_PORT = "8899";

  const getGlobal = (name, fallback) => GM_getValue("agent-pocket-studio:global:" + name, fallback);
  const setGlobal = (name, value) => GM_setValue("agent-pocket-studio:global:" + name, value);
  const getSlot = (id, name, fallback) => GM_getValue("agent-pocket-studio:" + id + ":" + name, fallback);
  const setSlot = (id, name, value) => GM_setValue("agent-pocket-studio:" + id + ":" + name, value);

  function currentPrompt() {
    if (location.origin !== "https://aistudio.google.com") return null;
    const m = PROMPT_RE.exec(location.pathname);
    if (!m || m[1] === "new_chat") return null;
    return { id: m[1], url: location.origin + location.pathname };
  }

  function isNewChat() {
    return location.origin === "https://aistudio.google.com" && /^(?:\/app)?\/prompts\/new_chat$/.test(location.pathname);
  }

  function bridgeConfig() {
    const port = String(getGlobal("port", DEFAULT_PORT) || DEFAULT_PORT).trim();
    const key = String(getGlobal("key", "") || "").trim();
    if (!/^\d{1,5}$/.test(port) || Number(port) < 1 || Number(port) > 65535 || key.length < 32) return null;
    return { port, key, base: "http://127.0.0.1:" + port };
  }

  function openConfigDialog() {
    const port = prompt("本机 AgentPocket 网关端口（默认 8899）", getGlobal("port", DEFAULT_PORT));
    if (port === null) return;
    if (!/^\d{1,5}$/.test(port.trim()) || Number(port.trim()) < 1 || Number(port.trim()) > 65535) {
      alert("端口格式不正确，请输入 1-65535 之间的数字。");
      return;
    }
    const key = prompt("本机 AI Studio 桥连接密钥（gateway.json 中的 aiStudioBridge.browserKey）", getGlobal("key", ""));
    if (key === null) return;
    if (key.trim().length < 32) {
      alert("密钥长度不足 32 位，请核对后重试。");
      return;
    }
    setGlobal("port", port.trim());
    setGlobal("key", key.trim());
    registeredId = undefined;
    manualStatus = undefined;
    startSoon();
    refreshBadge();
  }

  function bridgeRequest(method, path, payload) {
    const cfg = bridgeConfig();
    if (!cfg) return Promise.reject(new Error("BRIDGE_UNCONFIGURED"));
    return new Promise((resolve, reject) => GM_xmlhttpRequest({
      method,
      url: cfg.base + path,
      timeout: 6500,
      responseType: "json",
      headers: {
        "Content-Type": "application/json",
        "X-Pocket-Studio-Key": cfg.key,
      },
      data: payload === undefined ? undefined : JSON.stringify(payload),
      onload: (result) => {
        if (result.status === 200 && result.response) resolve(result.response);
        else {
          const msg = result.response?.message || result.response?.error || ("HTTP " + result.status);
          const err = new Error(msg);
          err.status = result.status;
          err.code = result.response?.code || result.response?.error;
          reject(err);
        }
      },
      onerror: () => reject(new Error("无法连接本机 AgentPocket 网关")),
      ontimeout: () => reject(new Error("连接本机 AgentPocket 网关超时")),
    }));
  }

  const manualMode = true;
  const configured = () => !!bridgeConfig();
  const isMuted = (id) => !!getSlot(id, "muted", false);
  const setMuted = (id, flag) => setSlot(id, "muted", flag);
  let explicitOptIn, manualStatus;
  async function mayRegister(cur) {
    if (explicitOptIn === cur.id) return true;
    if (manualStatus?.epoch !== cur.epoch) {
      const result = await bridgeRequest("GET", "/api/local/ai-studio/status");
      assertRoute(cur);
      manualStatus = { epoch: cur.epoch, allowed: result.registeredIds?.includes(cur.id) };
    }
    return manualStatus.allowed;
  }
  GM_registerMenuCommand("配置 AgentPocket AI Studio 桥", openConfigDialog);
  GM_registerMenuCommand("接入 / 断开当前会话", toggleCurrentPrompt);
  GM_registerMenuCommand("复制 DOM 诊断摘要", showDiagnostics);

  // Shared DOM engine for the extension and the userscript.
  const BRIDGE_VERSION = "0.7.0";
  const all = (root, selector) => [...root.querySelectorAll(selector)];
  const visible = (el) => !!el?.getClientRects().length;
  const usable = (el) => visible(el) && !el.disabled && el.getAttribute("aria-disabled") !== "true";
  const wait = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
  const norm = (s) => (typeof s === "string" ? s : "").replace(/\s+/g, " ").trim();
  const buttons = 'button, [role="button"], [role="menuitem"], mat-expansion-panel-header';
  const editors = 'textarea, [contenteditable="true"]';
  const thoughtSelector = "ms-thoughts, ms-model-thoughts, ms-thought-chunk, .thought-container, .thought-panel";
  const chromeNodes = 'button, [role="button"], mat-icon, .material-symbols-outlined, .material-icons, mat-expansion-panel-header, [role="toolbar"], script, style, [aria-hidden="true"].icon';
  const topNodes = (nodes) => nodes.filter((n) => !nodes.some((other) => other !== n && other.contains(n)));
  const turnSelector = "ms-chat-turn, [data-turn-role]";
  const chatTurns = (root = document) => topNodes(all(root, turnSelector));
  const closestTurn = (el) => {
    let found = el?.closest?.(turnSelector) || null;
    while (found?.parentElement) {
      const outer = found.parentElement.closest(turnSelector);
      if (!outer) break;
      found = outer;
    }
    return found;
  };

  function labels(el) {
    return [el.getAttribute("aria-label"), el.title, el.getAttribute("mattooltip"),
      el.getAttribute("data-testid"), el.getAttribute("formcontrolname"), el.getAttribute("placeholder"),
      ...Array.from(el.labels || [], (label) => label.textContent),
      ...(el.getAttribute("aria-labelledby") || "").split(/\s+/).filter(Boolean).map((id) => document.getElementById(id)?.textContent)];
  }

  function matchButton(root, pattern, includeHidden = false) {
    return all(root, buttons).find((el) => (includeHidden || usable(el)) &&
      [...labels(el), el.innerText || el.textContent, ...all(el, "mat-icon, .material-symbols-outlined").map((icon) => icon.textContent)]
        .some((s) => pattern.test(norm(s))));
  }

  function findComposer() {
    return all(document, 'ms-prompt-box textarea, ms-chunk-input textarea, footer textarea, textarea[aria-label*="prompt" i], textarea[placeholder*="prompt" i], ms-prompt-box [contenteditable="true"], textarea[aria-label*="Type something" i], textarea[aria-label*="输入"], ms-autosize-textarea textarea, [contenteditable="true"][role="textbox"]')
      .find((el) => visible(el) && !el.closest(turnSelector + ', [role="dialog"], ms-system-instructions, ' + settingsSelector) &&
        !labels(el).some((s) => /system instruction/i.test(s)));
  }

  function readValue(el) {
    return el ? ("value" in el ? el.value : (el.innerText || el.textContent || "")) : "";
  }

  function writeValue(el, value) {
    if ("value" in el) {
      const setter = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(el), "value")?.set;
      if (setter) setter.call(el, String(value));
      else el.value = String(value);
    } else {
      el.focus();
      el.textContent = value;
    }
    el.dispatchEvent(new Event("input", { bubbles: true }));
    el.dispatchEvent(new Event("change", { bubbles: true }));
  }

  function findRunButtons() {
    return all(document, 'ms-run-button button, ms-run-button [role="button"], ms-run-button[role="button"], button.ctrl-enter-submits, button[type="submit"], button[aria-label*="Run" i], button[aria-label*="Stop" i], button[aria-label*="Cancel" i], button[aria-label*="停止"], button[aria-label*="取消"]')
      .filter((b) => !b.closest(turnSelector + ', [role="dialog"], [hidden], [aria-hidden="true"], ' + settingsSelector));
  }
  const rendered = el => typeof el.checkVisibility === "function" ? el.checkVisibility({ visibilityProperty: true }) : visible(el);
  const runLabelRe = /^(run(?: prompt)?|send(?: message)?|submit|运行|发送)(?:$|\s*\()/i;
  const stopLabelRe = /^(?:stop(?:_circle|_outline)?\b|cancel\b|abort\b|停止|取消)|\b(?:stop generating|cancel generation|停止生成|取消生成)\b/i;
  const isStopButton = (b) => {
    const texts = [...labels(b), b.innerText,
      ...all(b, 'mat-icon, .material-symbols-outlined, .material-icons, [data-icon], [fonticon], svg')
        .filter(rendered).flatMap(icon => [icon.getAttribute("aria-label"), icon.getAttribute("data-icon"), icon.getAttribute("fonticon"), icon.tagName.toLowerCase() === "svg" ? "" : icon.textContent])];
    if (texts.some(s => stopLabelRe.test(norm(s)))) return true;
    if (b.matches('.stoppable, .stop-button, [data-testid*="stop" i]') ||
      all(b, '.stop-icon, .stoppable, mat-progress-spinner, mat-spinner, svg.stop-icon, svg[data-icon*="stop" i]').some(rendered)) return true;
    if (b.closest("ms-run-button") && all(b, "svg rect").some(rendered) && !texts.some(s => runLabelRe.test(norm(s)))) return true;
    return false;
  };
  const isRunButton = (b) => !isStopButton(b) && (b.classList.contains("ctrl-enter-submits") ||
    [...labels(b), b.innerText].some((s) => runLabelRe.test(norm(s))));
  const streamingMarker = '[aria-busy="true"], [data-is-streaming="true"], [data-streaming="true"]';
  const streamingTurn = () => {
    for (const turn of chatTurns(document)) {
      if (turn.matches(streamingMarker) || turn.querySelector(streamingMarker)) return turn;
    }
    return null;
  };
  const busyIndicatorSelector = [
    ':is(' + turnSelector + ') mat-progress-spinner', ':is(' + turnSelector + ') mat-spinner', ':is(' + turnSelector + ') .thinking-indicator',
    'ms-thoughts mat-progress-spinner', 'ms-thoughts mat-spinner', 'ms-thoughts .thinking-indicator',
    'ms-thoughts .loading', 'ms-thoughts .streaming', 'ms-thoughts [role="progressbar"]',
    'ms-run-button mat-progress-spinner', 'ms-run-button mat-spinner', '.thinking-indicator',
  ].join(", ");
  const hasBusyIndicator = () => all(document, busyIndicatorSelector)
    .some((el) => !el.closest('[role="dialog"], [hidden], [aria-hidden="true"], ' + settingsSelector) && rendered(el));
  function isPendingThoughtsOnly() {
    const cur = currentPrompt();
    if (!cur || !getSlot(cur.id, "pending", null)) return false;
    const turns = chatTurns(document);
    let sawThoughts = false;
    for (let i = turns.length - 1; i >= 0; i--) {
      const turn = turns[i];
      if (detectTurnRole(turn) !== "model") break;
      const data = readTurn(turn);
      if (data.text) return false;
      if (data.thoughts) sawThoughts = true;
    }
    return sawThoughts;
  }
  let settleUntil = 0;
  const settleWindowMs = () => (isPendingThoughtsOnly() ? 4500 : 1400);
  const settle = () => { settleUntil = performance.now() + settleWindowMs(); };
  function busyNow() {
    if (streamingTurn() || hasBusyIndicator() ||
      document.querySelector('ms-run-button:is(' + streamingMarker + '), ms-run-button :is(' + streamingMarker + ')') ||
      [...findRunButtons(), ...all(document, "ms-run-button").filter(b => !b.closest(turnSelector + ', [role="dialog"], [hidden], [aria-hidden="true"]'))]
        .some(b => isStopButton(b) && (rendered(b) || all(b, "*").some(rendered)))) settle();
    return performance.now() < settleUntil;
  }

  function detectTurnRole(turn) {
    const role = turn.getAttribute("data-turn-role") || turn.querySelector("[data-turn-role]")?.getAttribute("data-turn-role");
    if (role) return role.toLowerCase() === "user" ? "user" : "model";
    if (turn.matches(".user, .user-turn") || turn.querySelector(".chat-turn-container.user, .user-chunk, .user-prompt-container, [data-is-user='true']")) return "user";
    const heading = turn.querySelector(".turn-role, .turn-label, .role-name");
    return /^(?:user|用户)$/i.test(norm(heading?.textContent)) ? "user" : "model";
  }

  const hiddenUi = '[hidden], [aria-hidden="true"], [inert], script, style, template';
  const thoughtHeader = 'summary, mat-expansion-panel-header, [aria-expanded], .thought-header, button, [role="button"]';
  function activityHeader(label) {
    const text = norm(label).replace(/^[✦✧✩✴✨\s]+|[\s^⌃⌄▾▴▼▲]+$/gu, "");
    if (text.length > 200 || !/^(?:(?:model\s+)?(?:thoughts?|thinking)\b|(?:模型)?思考(?:过程)?)/i.test(text)) return false;
    return !text.replace(/^(?:(?:model\s+)?(?:thoughts?|thinking)|(?:模型)?思考(?:过程)?)/i, "")
      .replace(/expand to view model thoughts|\b(?:expand_more|expand_less|chevron_right)\b|展开|收起/gi, "")
      .replace(/(?:for\s*)?\d+(?:\.\d+)?\s*(?:milliseconds?|ms|seconds?|secs?|s|minutes?|mins?|m|秒|分钟)?/gi, "")
      .replace(/[\s.·…:：()（）-]/g, "");
  }

  function hasAncestor(node, predicate) {
    for (let current = node; current; current = current.parentElement || current.getRootNode()?.host)
      if (predicate(current)) return true;
    return false;
  }

  function turnScopes(turn) {
    const scopes = [turn];
    for (const scope of scopes) {
      for (const host of all(scope, "*")) {
        if (host.shadowRoot && (rendered(host) || getComputedStyle(host).display === "contents") &&
            !host.closest('pre, code, ' + hiddenUi)) scopes.push(host.shadowRoot);
      }
    }
    return scopes;
  }

  function thoughtSections(turn) {
    const sections = [];
    for (const header of all(turn, thoughtHeader)) {
      if (header.closest('pre, code, ' + hiddenUi) || !rendered(header)) continue;
      const owner = header.closest(thoughtSelector);
      if (!owner && header.closest("ms-cmark-node, pre, code")) continue;
      if (![header.getAttribute("aria-label"), header.innerText, ...labels(header),
        cleanText(header, 'mat-icon, svg, [aria-hidden=true], .material-symbols-outlined, .material-icons')].map(norm)
        .some(s => activityHeader(s) || placeholder(s))) continue;
      const controlled = (header.getAttribute("aria-controls") || "").split(/\s+/).filter(Boolean)
        .map(id => turn.querySelector("#" + CSS.escape(id)))
        .filter(el => el && !el.contains(header) && !el.closest('pre, code') &&
          closestTurn(el) === closestTurn(header));
      const wrapper = header.matches("summary") ? header.closest("details") : header.closest("mat-expansion-panel");
      const sibling = header.nextElementSibling;
      let nativePanel = owner || wrapper;
      // Some Studio versions use a plain Thought button in a dedicated component.
      // Its step list may be separated from the button by several header wrappers.
      for (let el = header.parentElement; !nativePanel && el && el !== turn && closestTurn(el) === turn; el = el.parentElement) {
        if (/(?:thought|thinking)/i.test(el.localName) || [...el.classList].some(c =>
          /(?:thought|thinking)[-_]?(?:panel|container|chunk|block|section)|^(?:thoughts|thinking)$/i.test(c))) nativePanel = el;
      }
      let body = controlled.length ? controlled : [nativePanel ||
        (sibling?.matches('[role="region"], .accordion-body, .accordion-content, .thought-body') && sibling)].filter(Boolean);
      if (!body.length && header.matches('button, [role="button"]')) {
        for (let el = header; el && el !== turn && closestTurn(el) === turn; el = el.parentElement) {
          const next = el.nextElementSibling;
          if (!next) continue;
          if (next.matches('div, section, [role="group"], ms-cmark-node, ms-text-chunk') &&
              !next.matches(turnChromeExtra) && !next.closest('pre, code')) body = [next];
          break;
        }
      }
      sections.push({ header, body });
    }
    for (const panel of all(turn, thoughtSelector + ", ms-search-step, ms-search-activity")) {
      if (!panel.closest('pre, code') && !sections.some(section => section.body.some(el => el.contains(panel)) ||
        section.header && panel.contains(section.header))) sections.push({ body: [panel] });
    }
    return sections;
  }

  function panelNodes(sections) {
    return topNodes([...new Set(sections.flatMap(({ header, body }) => header ? [header, ...body] : body))]);
  }

  function thoughtPanels(turn) { return panelNodes(turnScopes(turn).flatMap(thoughtSections)); }

  function cleanText(node, omit) {
    const copy = node.cloneNode(true);
    all(copy, omit).forEach((el) => el.remove());
    // Detached DOM has no layout. Keep Markdown paragraphs and code lines separate.
    all(copy, "br").forEach((el) => el.replaceWith("\n"));
    all(copy, "p, div, li, pre, blockquote, tr, h1, h2, h3, h4").forEach((el) => el.append("\n"));
    return (copy.textContent || "").trim();
  }

  function thoughtText(turn, sections = turnScopes(turn).flatMap(thoughtSections)) {
    const bodies = topNodes([...new Set(sections.filter(({ header }) =>
      header?.getAttribute("aria-expanded") !== "false" && !(header?.matches("summary") && !header.closest("details")?.open))
      .flatMap(section => section.body))]);
    const omit = 'summary, mat-expansion-panel-header, mat-panel-title, mat-panel-description, .thought-header, mat-icon, ' +
      '.material-icons, .material-symbols-outlined, svg, time, [role="progressbar"], .thought-duration, [role="toolbar"]';
    const headers = sections.map(section => section.header).filter(Boolean);
    return bodies.map(body => visibleText(body, headers, omit, true)).join("\n").split("\n")
      .filter(line => !activityHeader(line) && !placeholder(line)).join("\n").trim();
  }
  const placeholder = (s) => /^(?:model(?:\s+\d{1,2}:\d{2}(?:\s*[ap]m)?)?\s+)?(?:thoughts?|thinking|思考)(?:\s+(?:expand to view model thoughts|chevron_right|expand_more|展开))*$/i.test(norm(s)) ||
    /^expand to view model thoughts(?:\s+chevron_right)?$/i.test(norm(s));
  const headerNodes = ".turn-header, .turn-role, .turn-label, .role-name, .turn-timestamp, [data-testid='turn-header']";
  const roleHeader = /^(User|Model|用户|模型)(?:(?:[^\S\r\n]*[•·][^\S\r\n]*|[^\S\r\n]+)\d{1,2}:\d{2}(?:[^\S\r\n]*[ap]m)?)?[^\S\r\n]*(?:\r?\n+|$)/i;
  function stripHeader(text, role) {
    const match = roleHeader.exec(text);
    return match && (/^(user|用户)$/i.test(match[1]) === (role === "user")) ? text.slice(match[0].length).trimStart() : text;
  }

  const primaryTurnSelector = "ms-text-chunk, .turn-content, .user-prompt-container, .user-chunk";
  const errorSelector = 'ms-error-chunk, .error-message, .turn-error, [role="alert"]';
  const fallbackTurnSelector = 'ms-cmark-node, ms-prompt-chunk, .model-prompt-container, ' + errorSelector;
  const turnChromeExtra = 'ms-chat-turn-options, .turn-footer, .actions-container, .turn-actions, [role="toolbar"]';
  const groundingSelector = 'ms-search-grounding, ms-grounding-sources, ms-grounding-chunk, ms-grounding-metadata, ' +
    '.grounding-sources, .search-grounding, [data-testid="grounding-sources"]';
  const querySelector = 'ms-search-queries, ms-search-query, ms-search-suggestions, ms-search-query-chip, ' +
    '.search-queries, .search-query, .query-chip, .search-query-chip, .search-suggestions, [data-testid="search-queries"]';
  const sourceLabel = /^(?:sources?|grounding sources|search sources|来源|参考来源|搜索来源)$/i;
  const queriesLabel = /^(?:(?:google )?search (?:quer(?:y|ies)|suggestions)|搜索查询|搜索建议)$/i;

  function grounding(scopes, panels) {
    const inReply = node => !hasAncestor(node, el => el.matches('pre, code') || panels.includes(el));
    const elements = selector => scopes.flatMap(scope => all(scope, selector));
    const roots = elements(groundingSelector).filter(inReply);
    const queries = elements(querySelector).filter(inReply);
    for (const group of elements('[role="group"], [role="region"], [role="list"][aria-label], ul[aria-label], ol[aria-label], section[aria-label], section[aria-labelledby], aside, footer, details')) {
      if (!inReply(group)) continue;
      const heading = group.querySelector(':scope > :is(summary, h2, h3, h4, [role="heading"])');
      const labelled = group.getAttribute("aria-labelledby")?.split(/\s+/).filter(Boolean)
        .map(id => scopes.find(scope => scope.contains(group))?.querySelector("#" + CSS.escape(id)))
        .filter(el => el && rendered(el) && !el.closest(hiddenUi)).map(el => el.innerText).join(" ");
      const label = norm(group.getAttribute("aria-label") || labelled || (heading && rendered(heading) ? heading.innerText : ""));
      if (sourceLabel.test(label)) roots.push(group);
      if (queriesLabel.test(label)) queries.push(group);
    }
    const excluded = topNodes([...new Set([...roots, ...queries])]);
    const links = new Map();
    if (roots.length) {
      for (const anchor of elements("a[href]")) {
        if (!inReply(anchor) || !hasAncestor(anchor, el => roots.includes(el)) ||
            hasAncestor(anchor, el => queries.includes(el) || el.matches(hiddenUi)) || !rendered(anchor)) continue;
        const href = anchor.getAttribute("href")?.trim();
        if (!href || !/^(?:https?:)?\/\//i.test(href) || /[\u0000-\u0020\u007f\\]/.test(href)) continue;
        let url;
        try { url = new URL(href, document.baseURI); } catch { continue; }
        if (!["http:", "https:"].includes(url.protocol) || url.username || url.password || links.has(url.href)) continue;
        if (/(?:^|\.)google\.[a-z.]+$/i.test(url.hostname) && url.pathname === "/search" && url.searchParams.has("q")) continue;
        const label = norm(anchor.innerText || anchor.getAttribute("aria-label") || anchor.title) || url.hostname;
        links.set(url.href, label.replace(/[\\[\]*_<>~\x60]/g, "\\$&"));
      }
    }
    return { excluded, citations: [...links].map(([href, label]) =>
      "- [" + label + "](" + href.replace(/[()]/g, c => c === "(" ? "%28" : "%29") + ")").join("\n") };
  }
  // The last fallback reads rendered descendants, including an open web
  // component's shadow tree. Slotted children are visited at their display position.
  function isExplicitlyHidden(el) {
    if (!el || el.closest(hiddenUi)) return true;
    const style = getComputedStyle(el);
    return style.display === "none" || style.visibility === "hidden";
  }
  function visibleText(root, exclusions, omit, activity = false, allowOffscreen = false) {
    if (root.closest(hiddenUi)) return "";
    const rootStyle = getComputedStyle(root);
    if (rootStyle.display === "none" || rootStyle.visibility === "hidden") return "";
    if (!allowOffscreen && !rendered(root) && rootStyle.display !== "contents") return "";
    const excluded = new Set(exclusions);
    const parts = [];
    function visit(node) {
      if (node.nodeType === Node.TEXT_NODE) { parts.push(node.data); return; }
      if (node.nodeType !== Node.ELEMENT_NODE || excluded.has(node) || node.matches(omit + ", " + hiddenUi)) return;
      const style = getComputedStyle(node);
      if (style.display === "none" || style.visibility === "hidden") return;
      if (!allowOffscreen && style.contentVisibility === "hidden") return;
      if (node.matches("details:not([open])")) {
        const summary = node.querySelector(":scope > summary");
        if (summary) visit(summary);
        return;
      }
      if (activity && node.matches('button, [role="button"]') &&
          !/(?:\bsearched for\b|搜索了|已搜索)/i.test(norm(node.innerText))) return;
      if (node.tagName === "BR") { parts.push("\n"); return; }
      const block = /^(?:block|list-item|table-row|flex|grid|flow-root)$/.test(style.display);
      if (block && parts.length && !parts.at(-1).endsWith("\n")) parts.push("\n");
      const assigned = node.tagName === "SLOT" ? node.assignedNodes({ flatten: true }) : null;
      for (const child of assigned?.length ? assigned : (node.shadowRoot || node).childNodes) visit(child);
      if (block && parts.length && !parts.at(-1).endsWith("\n")) parts.push("\n");
    }
    visit(root);
    return parts.join("").trim();
  }
  let turnCache = new WeakMap();
  const loadedThoughts = new WeakMap();
  function readTurn(turn) {
    if (turnCache.has(turn)) return turnCache.get(turn);
    const role = detectTurnRole(turn);
    const scopes = role === "model" ? turnScopes(turn) : [turn];
    const sections = role === "model" ? scopes.flatMap(thoughtSections) : [];
    const panels = panelNodes(sections);
    const footer = role === "model" ? grounding(scopes, panels) : { excluded: [], citations: "" };
    const excluded = [...panels, ...footer.excluded];
    const extractFromSources = (sources, extraOmit = "", allowOffscreen = false) => {
      const omit = [chromeNodes, headerNodes, ...(extraOmit ? [extraOmit] : [])].join(", ");
      return sources.map((el, index) => {
        const raw = !allowOffscreen && scopes.length === 1 && !el.querySelector(omit + ", " + hiddenUi) && !excluded.some(node => el.contains(node)) && rendered(el)
          ? el.innerText.trim()
          : visibleText(el, excluded, omit, false, allowOffscreen);
        // Dedicated message chunks contain authored text. Only a containing turn
        // can also include a flattened role/time line before that text.
        if (index !== 0 || el.querySelector(headerNodes)) return raw;
        const body = stripHeader(raw, role);
        if (!body && panels.length) return "";
        const chunk = el.matches("ms-text-chunk") ? el : el.querySelector("ms-text-chunk");
        const chunkText = chunk && !excluded.some(node => node.contains(chunk) || chunk.contains(node)) &&
          (allowOffscreen ? !isExplicitlyHidden(chunk) : rendered(chunk)) && !chunk.closest(hiddenUi)
          ? (allowOffscreen ? visibleText(chunk, excluded, omit, false, true) : chunk.innerText.trim()) : "";
        return chunkText && raw.startsWith(chunkText) ? raw : body;
      }).filter((s) => s && !(role === "model" && placeholder(s))).join("\n");
    };
    const sources = selector => topNodes(all(turn, selector)
      .filter(el => !el.closest(hiddenUi) && !excluded.some(node => node.contains(el))));
    let text = extractFromSources(sources(primaryTurnSelector));
    if (!text) text = extractFromSources(sources(fallbackTurnSelector), turnChromeExtra);
    else if (turn.querySelector(errorSelector)) {
      // A failed stream can leave both its partial answer and a sibling error.
      text = extractFromSources(sources(primaryTurnSelector + ", " + errorSelector), turnChromeExtra);
    }
    if (!text) {
      const raw = visibleText(turn, excluded, [chromeNodes, headerNodes, turnChromeExtra].join(", "));
      const body = stripHeader(raw, role);
      if (body && !(role === "model" && placeholder(body))) text = body;
    }
    // Recover turns whose content is still in the DOM but skipped by content-visibility: auto or offscreen layout.
    if (!text && !isExplicitlyHidden(turn)) {
      text = extractFromSources(sources(primaryTurnSelector), "", true);
      if (!text) text = extractFromSources(sources(fallbackTurnSelector), turnChromeExtra, true);
      if (!text) {
        const raw = visibleText(turn, excluded, [chromeNodes, headerNodes, turnChromeExtra].join(", "), false, true);
        const body = stripHeader(raw, role);
        if (body && !(role === "model" && placeholder(body))) text = body;
      }
    }
    if (footer.citations) text += (text ? "\n\n" : "") + "来源\n" + footer.citations;
    const thoughts = role === "model" ? thoughtText(turn, sections) || loadedThoughts.get(turn) : undefined;
    const row = { role, text, ...(thoughts ? { thoughts } : {}) };
    turnCache.set(turn, row);
    return row;
  }

  // Per-session in-page mirror combining passive MAIN-world prompt captures and scrolled DOM slices.
  const networkMirror = new Map();
  const domMirror = new Map();
  const mirrorBody = (row) => (typeof row?.text === "string" ? row.text.replace(/\r\n?/g, "\n").trim() : "");
  function mirrorRowMatches(a, b, allowGrow = false) {
    if (!a || !b || a.role !== b.role) return false;
    const ta = mirrorBody(a);
    const tb = mirrorBody(b);
    if (ta === tb) return true;
    return allowGrow && a.role === "model" && ta.length > 0 && tb.startsWith(ta);
  }
  function mergeMirrorHistory(base, slice, virtualized) {
    if (!Array.isArray(base) || !base.length) return slice;
    if (!Array.isArray(slice) || !slice.length) return virtualized ? base : slice;
    if (!virtualized && slice.length >= base.length) return slice;
    const mergeRow = (oldRow, freshRow) => ({
      role: freshRow.role,
      text: freshRow.text,
      ...((freshRow.thoughts || oldRow?.thoughts) ? { thoughts: freshRow.thoughts || oldRow.thoughts } : {}),
    });
    const minK = virtualized ? 0 : 1;
    for (let k = base.length - 1; k >= minK; k--) {
      const overlap = Math.min(slice.length, base.length - k);
      if (overlap <= 0) continue;
      let ok = true;
      for (let j = 0; j < overlap; j++) {
        if (!mirrorRowMatches(base[k + j], slice[j], k + j === base.length - 1)) {
          ok = false;
          break;
        }
      }
      if (!ok) continue;
      const prefix = base.slice(0, k);
      const mid = [];
      for (let j = 0; j < overlap; j++) mid.push(mergeRow(base[k + j], slice[j]));
      const tail = k + overlap < base.length ? base.slice(k + overlap) : slice.slice(overlap);
      const merged = [...prefix, ...mid, ...tail];
      if (merged.length >= base.length) return merged;
    }
    return virtualized ? [...base, ...slice] : slice;
  }
  function detectDomVirtualization(rawTurns, extractedRows) {
    if (!rawTurns.length) return false;
    // Empty ms-chat-turn shells before the first extracted turn indicate lazy/virtualized DOM.
    let sawEmptyBeforeContent = false;
    let sawContent = false;
    for (const turn of rawTurns) {
      const data = readTurn(turn);
      const hasAny = Boolean(data.text || data.thoughts);
      if (!hasAny && !sawContent) sawEmptyBeforeContent = true;
      if (hasAny) sawContent = true;
    }
    if (sawEmptyBeforeContent && sawContent) return true;
    // Prompt scrollbar turn indicators exceeding extracted DOM turns indicate virtualized turns.
    const scrollbarItems = all(document, 'ms-prompt-scrollbar button, ms-prompt-scrollbar [role="button"], .prompt-scrollbar button');
    if (scrollbarItems.length > Math.max(extractedRows.length, rawTurns.length)) return true;
    // Virtual scroll viewport spacer above rendered turns.
    const scroller = document.querySelector('cdk-virtual-scroll-viewport, ms-autoscroll-container');
    if (scroller && scroller.scrollTop > 120 && scroller.querySelector('[class*="virtual-scroll-spacer"], .cdk-virtual-scroll-spacer')) {
      return true;
    }
    return false;
  }
  window.addEventListener("message", (event) => {
    if (event.source !== window || event.origin !== location.origin) return;
    const msg = event.data;
    if (msg?.source !== "agentpocket-studio-mirror" || typeof msg.promptId !== "string" || !Array.isArray(msg.turns) || !msg.turns.length) return;
    const cleaned = msg.turns
      .filter((r) => (r?.role === "user" || r?.role === "model") && typeof r.text === "string" && (r.text.trim() || r.thoughts))
      .map((r) => ({ role: r.role, text: r.text, ...(typeof r.thoughts === "string" && r.thoughts.trim() ? { thoughts: r.thoughts } : {}) }));
    if (!cleaned.length) return;
    const prior = networkMirror.get(msg.promptId);
    if (!prior || cleaned.length >= prior.length) {
      networkMirror.set(msg.promptId, cleaned);
      if (currentPrompt()?.id === msg.promptId) startSoon(120);
    }
  });

  function transcript() {
    const rows = [];
    let pending = [];
    function flush(answer) {
      if (!pending.length) {
        if (answer) rows.push(answer);
        return;
      }
      const last = answer || pending.at(-1);
      const summaries = [...new Set([...pending.map(item => item.entry.thoughts), answer?.entry.thoughts].filter(Boolean))];
      rows.push({ turn: last.turn, entry: { ...last.entry, thoughts: summaries.join("\n\n") },
        thoughtTurns: pending.map(item => item.turn) });
      pending = [];
    }
    for (const turn of chatTurns(document)) {
      const data = readTurn(turn);
      if (data.role === "user") {
        flush();
        if (data.text) rows.push({ turn, entry: data });
      } else if (data.text) {
        flush({ turn, entry: data });
      } else if (data.thoughts) {
        pending.push({ turn, entry: data });
      }
    }
    flush();
    return rows;
  }

  let idleModels = new WeakMap();
  function liveTurn() {
    const turns = chatTurns(document);
    const changed = (turn) => {
      if (detectTurnRole(turn) !== "model") return false;
      const previous = idleModels.get(turn);
      const current = readTurn(turn);
      return previous ? previous.text !== current.text || previous.thoughts !== current.thoughts : turn === turns.at(-1);
    };
    const marked = streamingTurn();
    const turn = (rerunTarget?.isConnected && rerunTarget) || marked || turns.findLast(changed);
    if (!turn || detectTurnRole(turn) !== "model") return undefined;
    const row = readTurn(turn);
    if (!row.text && !row.thoughts) return undefined;
    const history = transcript();
    const index = history.findIndex((item) => item.turn === turn || item.thoughtTurns?.includes(turn));
    const entry = history[index]?.entry || row;
    return { turnIndex: index < 0 ? history.length : index, role: "model", text: entry.text, thoughts: entry.thoughts || "", streaming: true };
  }

  const attemptedThoughts = new WeakSet();
  async function captureCollapsed(cur) {
    if (!getSlot(cur.id, "autoExpandThoughts", true)) return;
    for (const turn of chatTurns(document)) {
      if (detectTurnRole(turn) !== "model" || readTurn(turn).thoughts) continue;
      for (const { header } of turnScopes(turn).flatMap(thoughtSections)) {
        const details = header?.matches("summary") && header.closest("details");
        if (!header || (details ? details.open : header.getAttribute("aria-expanded") !== "false")) continue;
        if (!usable(header) || attemptedThoughts.has(header)) continue;
        attemptedThoughts.add(header);
        header.click();
        try {
          const body = await until(cur, () => thoughtText(turn), 500);
          loadedThoughts.set(turn, body);
        } catch {
          // The panel may have no published body.
        } finally {
          if (sameRoute(cur) && header.isConnected && (details ? details.open : header.getAttribute("aria-expanded") === "true")) header.click();
          turnCache.delete(turn);
        }
        return;
      }
    }
  }

  const settingsSelector = 'ms-prompt-run-settings, ms-run-settings, ms-run-settings-panel, ms-settings-panel, .run-settings, .run-settings-panel, [aria-label="Run settings" i]:not(button), [data-testid="run-settings"]';
  const systemSelector = 'ms-system-instructions-panel, ms-system-instructions, ms-system-instruction, ms-system-instructions-editor, [data-testid="system-instructions"], .system-instructions';
  const modelSelector = 'ms-model-selector-v3, ms-model-selector, .model-selector-card, [data-test-id="model-selector"], [aria-label="Model selection" i]';
  const fields = {
    thinkingLevel: /^thinking\s*(?:level|budget)$|^思考级别$/i,
    temperature: /^temperature$|^温度$/i,
    topP: /^top[\s_-]*p$/i,
    maxOutputLength: /^(?:max(?:imum)?\s*output\s*(?:length|tokens)|output length|最大输出长度)$/i,
  };
  const toolLabels = {
    structuredOutputs: /^structured\s*outputs?$/i, codeExecution: /^code\s*execution$/i,
    functionCalling: /^function\s*calling$/i, googleSearch: /^(?:grounding with )?google\s*search$/i,
    googleMaps: /^(?:grounding with )?google\s*maps$/i, urlContext: /^(?:browse the )?url\s*context$/i,
  };
  const validToolKey = (key) => typeof key === "string" && /^[A-Za-z][A-Za-z0-9_-]{0,63}$/.test(key) &&
    !["__proto__", "constructor", "prototype"].includes(key);
  function toolPattern(name) {
    if (Object.hasOwn(toolLabels, name)) return toolLabels[name];
    const parts = name.replace(/([a-z0-9])([A-Z])/g, "$1 $2").split(/[\s_-]+/).filter(Boolean)
      .map((part) => part.replace(/[.*+?^${}()|[\]\\]/g, "\\$&"));
    return new RegExp("^" + parts.join("[\\s_-]*") + "$", "i");
  }
  const numbers = 'input[type="number"], input[type="range"], input[type="text"], input[inputmode="numeric"], input[inputmode="decimal"], input.mat-mdc-input-element, mat-slider input';
  const switches = 'input[type="checkbox"], button[role="switch"], [role="switch"], [role="checkbox"]';
  const selects = 'select, mat-select, [role="combobox"], button[aria-haspopup="listbox"]';
  const compact = (v) => norm(v).replace(/[:：]$/, "");
  const outsideChat = (el) => !el.closest(turnSelector + ', ms-prompt-box, nav, #agentpocket-studio-bridge-pill');
  const labelChrome = 'mat-icon, .material-symbols-outlined, .material-icons, button, [role="button"], svg, .tooltip, [aria-hidden="true"], input, textarea, select, mat-select, mat-slider';
  const isNumericInput = (el) => el.tagName === "INPUT" &&
    (["number", "text"].includes(el.type) || ["numeric", "decimal"].includes(el.getAttribute("inputmode")));
  const isRangeInput = (el) => el.tagName === "INPUT" && el.type === "range";

  function labelText(el) {
    const walker = document.createTreeWalker(el, NodeFilter.SHOW_ELEMENT | NodeFilter.SHOW_TEXT, {
      acceptNode(node) {
        if (node.nodeType === Node.TEXT_NODE) return NodeFilter.FILTER_ACCEPT;
        return node.matches(labelChrome) ? NodeFilter.FILTER_REJECT : NodeFilter.FILTER_SKIP;
      },
    });
    let text = "";
    for (let node = walker.nextNode(); node; node = walker.nextNode()) text += node.data;
    return compact(text);
  }

  function settingsRoots() {
    const roots = all(document, settingsSelector).filter(outsideChat);
    return roots.length ? roots : all(document, 'aside, [role="complementary"], mat-drawer, mat-sidenav').filter(outsideChat);
  }

  function fieldControlGroup(pattern, selector) {
    const roots = settingsRoots();
    const inputs = all(document, selector).filter(outsideChat);
    const direct = inputs.filter((el) => labels(el).some((s) => pattern.test(compact(s))));
    if (direct.length) {
      const primary = direct.find((el) => visible(el) && !isRangeInput(el)) || direct.find(visible) || direct[0];
      const wrap = primary.closest('.setting-item, .setting-row, .control-row, .settings-item, .ms-run-settings-row, .field-group')
        || primary.closest('ms-slider, .slider-container') || primary.parentElement;
      const siblings = wrap ? all(wrap, selector).filter((el) => outsideChat(el) && (isNumericInput(el) || isRangeInput(el))) : [];
      const hasPair = siblings.length >= 2 && siblings.filter(isNumericInput).length === 1 && siblings.some(isRangeInput) &&
        siblings.every((el) => isNumericInput(el) || isRangeInput(el));
      if (hasPair) return [siblings.find(isNumericInput), ...siblings.filter(isRangeInput)];
      return [primary];
    }
    for (const root of roots) {
      const matchedLabels = all(root, 'label, mat-label, span, h2, h3, h4, p, div, legend, [role="heading"]')
        .filter((el) => pattern.test(labelText(el)));
      const innermost = matchedLabels.filter((el) => !matchedLabels.some((other) => other !== el && el.contains(other)));
      for (const label of innermost) {
        for (let group = label; group && group !== root; group = group.parentElement) {
          const groupControls = all(group, selector);
          if (groupControls.length === 1) return groupControls;
          if (groupControls.length > 1) {
            const numeric = groupControls.filter(isNumericInput);
            const ranges = groupControls.filter(isRangeInput);
            if (numeric.length === 1 && ranges.length >= 1 && numeric.length + ranges.length === groupControls.length) {
              return [numeric[0], ...ranges];
            }
            break;
          }
        }
      }
    }
    return [];
  }

  function fieldControl(pattern, selector) {
    const group = fieldControlGroup(pattern, selector);
    if (!group.length) return undefined;
    return group.find((el) => visible(el) && !isRangeInput(el)) || group.find(visible) || group[0];
  }
  function systemEditor() {
    return all(document, editors).filter(outsideChat).find((el) =>
      el.closest(systemSelector) || labels(el).some((s) => /system instructions?|系统指令/i.test(s)) ||
      /system instructions?|系统指令/i.test(el.closest('[role="dialog"]')?.querySelector("h1,h2,h3,[mat-dialog-title]")?.textContent || ""));
  }

  function optionNodes(control) {
    if (!control) return [];
    if (control.tagName === "SELECT") return [...control.options];
    const selector = 'mat-option, [role="option"], option';
    const ids = [control.getAttribute("aria-controls"), control.getAttribute("aria-owns")].filter(Boolean).join(" ");
    const owners = ids.split(/\s+/).filter(Boolean).map(id => document.getElementById(id)).filter(Boolean);
    if (owners.length) return owners.flatMap(root => root.matches(selector) ? [root] : all(root, selector));
    return all(control, selector).filter(visible);
  }
  const optionText = (el) => norm((el.querySelector('[data-test-id="model-name"], .model-name') || el).textContent);
  const selection = (el) => el?.tagName === "SELECT" ? optionText(el.selectedOptions[0] || el) :
    norm(el?.getAttribute("aria-valuetext") || el?.querySelector(".mat-mdc-select-value-text")?.innerText || el?.innerText);
  function toggleValue(el) {
    if (!el) return undefined;
    if (typeof el.checked === "boolean") return el.checked;
    const value = el.getAttribute("aria-checked");
    if (value === "true" || value === "false") return value === "true";
  }

  const settingName = (value) => typeof value === "string" && value.length > 0 && value.length <= 160 &&
    !/[\u0000-\u001f\u007f]/.test(value);
  function optionsWithSelection(previous, options, selected) {
    const found = options.filter(settingName);
    return [...new Set([selected, ...(found.length ? found : previous || [])].filter(settingName))].slice(0, 256);
  }

  const sysPlaceholderRe = /^(?:optional tone and style instructions(?:\s+for the model)?|add system instructions?|enter system instructions?|click to add system instructions?|none|无|添加系统指令)\.?$/i;
  let configCache = {};
  function studioConfig() {
    const config = { ...configCache, tools: { ...configCache.tools } };
    // Angular can replace one settings widget mid-read. Keep the rest of the snapshot.
    function observe(read) {
      try { return read(); } catch { return undefined; }
    }
    const instructions = observe(() => {
      const editor = systemEditor();
      if (editor) return readValue(editor);
      const card = all(document, systemSelector + ', button[aria-label*="System instructions" i], [data-test-id*="system-instructions" i], [data-testid*="system-instructions" i]')
        .find(outsideChat)
        || all(document, 'button, [role="button"], mat-expansion-panel, section').filter(outsideChat)
          .find((el) => (el.textContent?.length || 0) <= 400 && /^(?:system instructions?|系统指令)\b/i.test(labelText(el)));
      if (!card) return undefined;
      const innerEditor = card.querySelector(editors);
      if (innerEditor) return readValue(innerEditor);
      const preview = card.querySelector('.preview, .instructions-preview, .system-instructions-preview, [data-testid="preview"], .subtitle, .description, .content, p');
      let raw = preview ? norm(preview.textContent) : norm(cleanText(card, 'mat-icon, .material-symbols-outlined, .material-icons, svg, [aria-hidden="true"]'));
      raw = raw.replace(/^(?:system instructions?|系统指令)\s*[:：]?\s*/i, "").trim();
      if (!raw || sysPlaceholderRe.test(raw)) return "";
      if (typeof config.systemInstructions === "string" && /[…\.]{1,3}$/.test(raw)) {
        const prefixText = raw.replace(/[…\.]+$/, "").trim();
        if (prefixText && config.systemInstructions.startsWith(prefixText)) return config.systemInstructions;
      }
      return raw;
    });
    if (typeof instructions === "string") {
      if (instructions.length <= 120000) config.systemInstructions = instructions;
      else delete config.systemInstructions;
    }
    const model = observe(() => all(document, modelSelector).find(outsideChat));
    const trigger = observe(() => model?.querySelector('button, [role="combobox"]') || model);
    const modelId = observe(() => {
      const name = model?.querySelector('[data-test-id="model-name"]') || model?.querySelector(".model-name, .title");
      return (name?.textContent || trigger?.innerText?.trim().split("\n")[0] || "").trim();
    });
    if (settingName(modelId)) config.modelId = modelId;
    else if (model) delete config.modelId;
    const models = observe(() => [...optionNodes(trigger), ...all(document, "ms-model-selector mat-option, ms-model-selector-v3 mat-option, ms-model-picker [role='option'], ms-model-selector-dialog .model-name")].map(optionText));
    config.availableModels = optionsWithSelection(config.availableModels, models || [], config.modelId);
    const thinking = observe(() => fieldControl(fields.thinkingLevel, selects));
    const level = observe(() => selection(thinking));
    if (settingName(level)) config.thinkingLevel = level;
    else if (thinking) delete config.thinkingLevel;
    const levels = observe(() => optionNodes(thinking).map(optionText));
    config.thinkingLevels = optionsWithSelection(config.thinkingLevels, levels || [], config.thinkingLevel);
    for (const [key, pattern] of Object.entries(fields)) {
      if (key === "thinkingLevel") continue;
      const value = observe(() => {
        const el = fieldControl(pattern, numbers);
        if (!el) return;
        return typeof el.value === "string" && el.value.trim() && el.validity?.valid !== false ? Number(el.value) : NaN;
      });
      if (value === undefined) continue;
      if (Number.isFinite(value) && (key !== "maxOutputLength" || (Number.isSafeInteger(value) && value > 0))) config[key] = value;
      else delete config[key];
    }
    for (const [key, pattern] of Object.entries(toolLabels)) {
      const value = observe(() => toggleValue(fieldControl(pattern, switches)));
      if (typeof value === "boolean") config.tools[key] = value;
    }
    if (!Object.keys(config.tools).length) delete config.tools;
    configCache = config;
    return config;
  }

  function snapshot() {
    turnCache = new WeakMap();
    const config = studioConfig();
    const rawTurns = chatTurns(document);
    const rows = transcript();
    const liveEntries = rows.map((item) => item.entry);
    const curId = currentPrompt()?.id;
    const virtualized = detectDomVirtualization(rawTurns, rows);
    let history = liveEntries;
    let coveredFull = !virtualized;
    if (curId) {
      const netBase = networkMirror.get(curId);
      const domBase = domMirror.get(curId);
      const seed = netBase && (!domBase || netBase.length >= domBase.length) ? netBase : domBase;
      if (seed && seed.length > 0 && (virtualized || liveEntries.length < seed.length)) {
        const merged = mergeMirrorHistory(seed, liveEntries, virtualized);
        if (merged.length > history.length || (virtualized && merged.length >= seed.length)) {
          history = merged;
          if (netBase && merged.length >= netBase.length) coveredFull = true;
        }
      }
      if (history.length > 0) domMirror.set(curId, history);
    }
    idleModels = new WeakMap(rawTurns.map((turn) => [turn, readTurn(turn)]));
    return {
      title: pageTitle(),
      transcriptVersion: 2,
      ...(virtualized && !coveredFull ? { historyScope: "viewport" } : {}),
      history,
      studioConfig: config,
      ...(config.modelId ? { modelSettings: { modelId: config.modelId } } : {}),
    };
  }

  function assertRoute(cur) {
    if (!sameRoute(cur)) throw new Error("会话已切换");
  }
  async function until(cur, read, timeout = 1500) {
    const deadline = performance.now() + timeout;
    do {
      assertRoute(cur);
      const value = read();
      if (value) return value;
      await wait(30);
    } while (performance.now() < deadline);
    throw new Error("页面未确认操作");
  }

  const actionNames = {
    rerun: /^(?:rerun|re-run|regenerate|refresh|重新生成|重新运行)(?: (?:this )?(?:turn|response|prompt))?$/i,
    delete: /^(?:delete(?:_outline)?|删除)(?: (?:this )?(?:turn|message|prompt))?$/i,
    edit: /^(?:edit|编辑)(?: (?:turn|message|prompt))?$/i,
  };
  const moreName = /^(?:more_vert|more_horiz|open options|(?:view )?more(?: actions| options)?|更多(?:操作)?)$/i;
  const overlays = '[role="menu"], [role="dialog"], [role="alertdialog"], .mat-mdc-menu-panel, .mat-mdc-dialog-container, [role="listbox"]';
  function openedOverlay(button, before, selector) {
    const id = button.getAttribute("aria-controls") || button.getAttribute("aria-owns");
    const related = id && document.getElementById(id);
    if (related?.matches(selector) && visible(related)) return related;
    const opened = topNodes(all(document, selector).filter((el) => visible(el) && !before.has(el)));
    return opened.length === 1 ? opened[0] : undefined;
  }
  let rerunTarget;
  async function turnAction(cur, cmd, baseline, globalTotal) {
    const { action, turnIndex, text } = cmd;
    if (!Object.hasOwn(actionNames, action) || !Number.isInteger(turnIndex) || (action === "edit" && typeof text !== "string"))
      throw new Error("单轮指令参数有误");
    const rows = transcript();
    const domOffset = Number.isInteger(globalTotal) && globalTotal > rows.length ? globalTotal - rows.length : 0;
    const localIndex = turnIndex - domOffset;
    const target = localIndex >= 0 ? rows[localIndex] : undefined;
    if (!target || JSON.stringify(rows.map((r) => r.entry)) !== baseline || busyNow()) throw new Error("对话轮已变化");
    const { turn } = target;
    const guard = () => {
      assertRoute(cur);
      if (!turn.isConnected || transcript()[localIndex]?.turn !== turn || readTurn(turn).text !== target.entry.text) throw new Error("目标对话轮已变化");
    };
    turn.dispatchEvent(new MouseEvent("mouseover", { bubbles: true }));
    turn.dispatchEvent(new MouseEvent("mouseenter"));
    const before = new Set(all(document, overlays).filter(visible));
    let button = await until(cur, () => matchButton(turn, actionNames[action]) || matchButton(turn, moreName));
    guard();
    if (!matchButton(turn, actionNames[action])) {
      button.click();
      button = await until(cur, () => {
        const menu = openedOverlay(button, before, '[role="menu"], .mat-mdc-menu-panel') || turn;
        return matchButton(menu, actionNames[action]);
      });
    }
    guard();
    button.click();
    if (action === "rerun") {
      rerunTarget = turn;
      await until(cur, () => busyNow() || !turn.isConnected || readTurn(turn).text !== target.entry.text);
    } else if (action === "delete") {
      let confirmed = false;
      await until(cur, () => {
        if (transcript().length < rows.length) return true;
        const dialog = openedOverlay(button, before, '[role="dialog"], [role="alertdialog"], .mat-mdc-dialog-container');
        const confirm = dialog && matchButton(dialog, /^(delete|确认删除|删除)$/i);
        if (!confirmed && confirm) { guard(); confirmed = true; confirm.click(); }
      });
    } else {
      const editor = await until(cur, () => all(turn, editors).find(visible) ||
        openedOverlay(button, before, '[role="dialog"], .mat-mdc-dialog-container')?.querySelector(editors));
      writeValue(editor, text);
      const scope = closestTurn(editor) || editor.closest('[role="dialog"], .mat-mdc-dialog-container');
      const save = await until(cur, () => scope && matchButton(scope, /^(?:save(?: changes)?|submit|done|check|保存|提交|完成)$/i));
      save.click();
      await until(cur, () => !visible(editor) && transcript()[turnIndex]?.entry.text.trim() === text.trim());
    }
  }

  async function editConfig(cur, patch) {
    if (!patch || typeof patch !== "object" || Array.isArray(patch)) throw new Error("设置参数有误");
    const keys = Object.keys(patch);
    if (!keys.length || keys.some((k) => !Object.hasOwn(fields, k) && !["systemInstructions", "modelId", "tools"].includes(k))) throw new Error("设置字段不支持");
    if (patch.tools !== undefined && (!patch.tools || typeof patch.tools !== "object" || Array.isArray(patch.tools) ||
      Object.entries(patch.tools).some(([k, v]) => !validToolKey(k) || typeof v !== "boolean"))) throw new Error("工具开关参数有误");
    for (const key of keys) {
      if (key === "tools") continue;
      const valid = ["systemInstructions", "thinkingLevel", "modelId"].includes(key) ? typeof patch[key] === "string" : Number.isFinite(patch[key]);
      if (!valid) throw new Error("设置值类型有误");
    }
    for (const [key, value] of Object.entries(patch)) {
      assertRoute(cur);
      if (key === "modelId") {
        if (studioConfig().modelId === value) continue;
        const model = all(document, modelSelector).find(outsideChat);
        const trigger = model?.querySelector('button, [role="combobox"]') || model;
        if (!usable(trigger)) throw new Error("找不到模型选择器");
        const before = new Set(all(document, overlays).filter(visible));
        trigger.click();
        const option = await until(cur, () => {
          const root = openedOverlay(trigger, before, overlays) || model;
          return all(root, '[role="option"], mat-option, button, .model-selector-card').find((item) =>
            usable(item) && [item.querySelector(".model-name, .title")?.textContent, item.innerText, ...labels(item)].some((s) => norm(s) === value));
        });
        option.click();
        await until(cur, () => studioConfig().modelId === value);
        continue;
      }
      if (key === "systemInstructions") {
        let editor = systemEditor();
        if (!visible(editor)) {
          const open = all(document, buttons).filter(outsideChat).find((b) => usable(b) &&
            [...labels(b), b.innerText].some((s) => /^(?:edit )?system instructions?\b|^系统指令/i.test(norm(s))));
          if (!open) throw new Error("找不到 System Instructions 编辑器");
          open.click();
          editor = await until(cur, () => visible(systemEditor()) && systemEditor());
        }
        writeValue(editor, value);
        const panel = editor.closest('[role="dialog"], ' + systemSelector);
        const save = panel && matchButton(panel, /^(?:save(?: changes)?|apply|done|保存|应用|完成)$/i);
        if (save) save.click();
        await until(cur, () => readValue(systemEditor() || editor) === value);
        configCache.systemInstructions = value;
        continue;
      }
      const find = (name, selector) => fieldControl(fields[name] || toolPattern(name), selector);
      async function getControl(name, selector) {
        let el = find(name, selector);
        if (!el || !visible(el)) {
          const open = all(document, buttons).filter(outsideChat).find((b) => usable(b) &&
            [...labels(b), b.innerText].some((s) => /^(?:open |show )?run settings(?: panel)?$|^运行设置$/i.test(norm(s))));
          if (open && !settingsRoots().some(visible)) open.click();
          el = await until(cur, () => {
            const item = find(name, selector);
            return usable(item) && item;
          });
        }
        if (!usable(el)) throw new Error("设置控件不可用");
        return el;
      }
      if (key === "tools") {
        for (const [name, desired] of Object.entries(value)) {
          const el = await getControl(name, switches);
          if (toggleValue(el) === undefined) throw new Error("工具状态未知");
          if (toggleValue(el) !== desired) el.click();
          await until(cur, () => toggleValue(find(name, switches)) === desired);
        }
      } else if (key === "thinkingLevel") {
        const el = await getControl(key, selects);
        if (selection(el) === value) continue;
        if (el.tagName === "SELECT") {
          const option = [...el.options].find((o) => optionText(o) === value);
          if (!option || option.disabled) throw new Error("思考级别不可用");
          writeValue(el, option.value);
        } else {
          const before = new Set(all(document, overlays).filter(visible));
          el.click();
          const option = await until(cur, () => {
            const menu = openedOverlay(el, before, '[role="listbox"]');
            return (menu ? all(menu, '[role="option"], mat-option') : optionNodes(el)).find((o) => usable(o) && optionText(o) === value);
          });
          option.click();
        }
        await until(cur, () => selection(find(key, selects)) === value);
      } else {
        const el = await getControl(key, numbers);
        const group = fieldControlGroup(fields[key], numbers);
        const targets = group.length ? group : [el];
        for (const target of targets) {
          if (target.disabled || target.getAttribute("aria-disabled") === "true") continue;
          let sawFocus = false;
          const onFocus = () => { sawFocus = true; };
          target.addEventListener("focus", onFocus, { once: true });
          target.focus?.();
          target.removeEventListener("focus", onFocus);
          if (!sawFocus) target.dispatchEvent(new Event("focus", { bubbles: true }));
          const setter = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(target), "value")?.set;
          if (setter) setter.call(target, String(value));
          else target.value = String(value);
          target.dispatchEvent(new Event("input", { bubbles: true }));
          target.dispatchEvent(new Event("change", { bubbles: true }));
          let sawBlur = false;
          const onBlur = () => { sawBlur = true; };
          target.addEventListener("blur", onBlur, { once: true });
          target.blur?.();
          target.removeEventListener("blur", onBlur);
          if (!sawBlur) target.dispatchEvent(new Event("blur", { bubbles: true }));
        }
        await until(cur, () => {
          const field = find(key, numbers);
          return field && field.value !== "" && Math.abs(Number(field.value) - value) < 1e-6 && field.validity?.valid !== false;
        });
      }
    }
  }

  const pageTitle = () => document.title.replace(/\s*\|\s*Google AI Studio$/i, "").trim();
  const browserText = (s) => s.replace(/\r\n?/g, "\n");

  async function runPrompt(cur, text, baseline) {
    const composer = findComposer();
    const ready = () => sameRoute(cur) && composer && composer === findComposer() && !busyNow() &&
      JSON.stringify(transcript().map((r) => r.entry)) === baseline;
    if (!ready() || readValue(composer).trim()) return;
    writeValue(composer, text);
    await wait(60);
    if (!sameRoute(cur) || composer !== findComposer() || readValue(composer) !== text) return;
    if (!ready()) { writeValue(composer, ""); return; }
    const run = findRunButtons().find((b) => isRunButton(b) && usable(b));
    if (run) run.click();
    else {
      composer.focus();
      composer.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", code: "Enter", ctrlKey: true, bubbles: true, cancelable: true }));
      await wait(180);
      if (ready() && readValue(composer) === text) writeValue(composer, "");
    }
  }

  function showDiagnostics() {
    turnCache = new WeakMap();
    const cur = currentPrompt();
    const pending = cur ? getSlot(cur.id, "pending", null) : null;
    const config = studioConfig();
    const turns = all(document, "ms-chat-turn").map((turn) => {
      const role = detectTurnRole(turn);
      const panels = role === "model" ? thoughtPanels(turn) : [];
      const data = readTurn(turn);
      const sources = topNodes(all(turn, primaryTurnSelector).filter((el) => !panels.some((panel) => panel.contains(el))));
      const childTags = [...new Set([
        ...all(turn, "*").map((el) => el.tagName.toLowerCase()).filter((tag) => tag.includes("-")),
        ...Array.from(turn.children, (el) => el.tagName.toLowerCase()),
      ])].slice(0, 6);
      return {
        role,
        hasThoughts: !!data.thoughts,
        hasThoughtPanel: !!panels.length,
        hasRerun: !!matchButton(turn, actionNames.rerun, true),
        hasMenu: !!matchButton(turn, moreName, true),
        textLen: data.text.length,
        thoughtsLen: data.thoughts?.length || 0,
        sourceCount: sources.length,
        rawTextLen: visibleText(turn, [], hiddenUi).length,
        childTags,
      };
    });
    const summary = {
      version: BRIDGE_VERSION,
      phase,
      connected: !!registeredId && registeredId === cur?.id,
      busy: busyNow(),
      hasComposer: !!findComposer(),
      runButtonCount: findRunButtons().length,
      turnCount: turns.length,
      extractedTurns: transcript().length,
      lastSyncError: lastSyncError?.diagnostic ?? "",
      hasPending: !!pending,
      pendingStartIndex: pending?.startIndex ?? null,
      turns,
      studioConfig: {
        ...config,
        systemInstructions: { observed: typeof config.systemInstructions === "string", length: config.systemInstructions?.length || 0 },
      },
    };
    const json = JSON.stringify(summary, null, 2);
    navigator.clipboard?.writeText(json).catch(() => {});
    alert("DOM 诊断摘要\n" + json);
  }

  let registeredId, lastSyncError = "", lastCount = 0, toggling = false;
  function syncFailure(err) {
    return { message: err.message || "同步失败", diagnostic: Number.isInteger(err.status) && err.status > 0
      ? "HTTP " + err.status : "同步失败" };
  }
  let badgeWrap, badgeDot, badgeLabel;
  function ensureBadge() {
    if (badgeWrap && document.body.contains(badgeWrap)) return badgeWrap;
    const wrap = document.createElement("div");
    wrap.id = "agentpocket-studio-bridge-pill";
    wrap.title = "AgentPocket AI Studio v" + BRIDGE_VERSION;
    Object.assign(wrap.style, {
      position: "fixed",
      top: "10px",
      left: "300px",
      zIndex: "2147483640",
      display: "flex",
      alignItems: "center",
      gap: "7px",
      padding: "5px 12px",
      borderRadius: "999px",
      fontFamily: "system-ui, -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif",
      fontSize: "12px",
      fontWeight: "600",
      lineHeight: "1.2",
      color: "#F8FAFC",
      background: "rgba(22, 26, 36, 0.90)",
      border: "1px solid rgba(255, 255, 255, 0.16)",
      boxShadow: "0 4px 14px rgba(0,0,0,0.18)",
      backdropFilter: "blur(10px)",
      cursor: "pointer",
      userSelect: "none",
    });

    const dot = document.createElement("span");
    Object.assign(dot.style, {
      width: "7px",
      height: "7px",
      borderRadius: "50%",
      background: "#94A3B8",
      display: "inline-block",
      flexShrink: "0",
    });

    const label = document.createElement("span");
    label.textContent = "AgentPocket";

    const diag = document.createElement("span");
    diag.textContent = "诊断";
    diag.title = "复制 DOM 诊断信息。按住 Shift 点击可切换自动展开 Thoughts";
    Object.assign(diag.style, {
      marginLeft: "3px",
      opacity: "0.75",
      fontSize: "11px",
      paddingLeft: "5px",
      borderLeft: "1px solid rgba(255,255,255,0.22)",
    });

    diag.addEventListener("click", (e) => {
      e.stopPropagation();
      const cur = currentPrompt();
      if (e.shiftKey && cur) {
        const enabled = !getSlot(cur.id, "autoExpandThoughts", true);
        setSlot(cur.id, "autoExpandThoughts", enabled);
        alert(enabled ? "已开启自动展开 Thoughts" : "已关闭自动展开 Thoughts");
        return;
      }
      showDiagnostics();
    });

    wrap.addEventListener("click", () => {
      void toggleCurrentPrompt();
    });

    wrap.appendChild(dot);
    wrap.appendChild(label);
    wrap.appendChild(diag);
    if (typeof openConfigDialog === "function") {
      const config = document.createElement("span");
      config.textContent = "⚙";
      config.title = "配置网关端口与密钥";
      config.onclick = (e) => { e.stopPropagation(); openConfigDialog(); };
      wrap.appendChild(config);
    }
    document.body.appendChild(wrap);

    badgeWrap = wrap;
    badgeDot = dot;
    badgeLabel = label;
    return wrap;
  }

  function refreshBadge() {
    const el = ensureBadge();
    const cur = currentPrompt();
    const connected = Boolean(cur && registeredId === cur.id);
    const muted = Boolean(cur && isMuted(cur.id));
    let dot = "#94A3B8";
    let text = "";
    if (!configured()) {
      text = "配置 AgentPocket 桥";
    } else if (isNewChat()) {
      dot = "#94A3B8";
      text = manualMode ? "AgentPocket · 保存后可接入" : "AgentPocket · 发一句保存后将自动接入";
    } else if (!cur) {
      el.style.display = "none";
      return;
    } else if (toggling) {
      dot = "#3B82F6";
      text = "AgentPocket · 同步中…";
    } else if (lastSyncError) {
      dot = "#EF4444";
      text = "AgentPocket · " + lastSyncError.message;
    } else if (muted) {
      dot = "#94A3B8";
      text = "AgentPocket · 已暂停此会话（点此恢复）";
    } else if (connected) {
      dot = busyNow() ? "#3B82F6" : "#22C55E";
      const count = lastCount;
      text = busyNow() ? "AgentPocket · 生成中" : `AgentPocket · 已自动接入 (${count}条)`;
    } else {
      dot = "#3B82F6";
      text = manualMode ? "接入 AgentPocket" : "AgentPocket · 自动接入中…";
    }
    el.style.display = "flex";
    if (badgeDot.style.background !== dot) badgeDot.style.background = dot;
    if (badgeLabel.textContent !== text) badgeLabel.textContent = text;
  }

  let routePath, epoch = 0, previousSnapshot, oldTurns = [], routeTurns = [];
  let timer, due = Infinity, running = false, requested = Infinity, lastStart = 0;
  let phase = "idle", recoveryRequested = false, recoveryScheduled = false;

  function wake() {
    if (running) { recoveryRequested = true; return; }
    if (recoveryScheduled) return;
    clearTimeout(timer);
    recoveryScheduled = true;
    queueMicrotask(() => {
      recoveryScheduled = false;
      clearTimeout(timer);
      void tick();
    });
  }
  const sameRoute = (cur) => cur.epoch === epoch && currentPrompt()?.url === cur.url && !isMuted(cur.id);

  function startSoon(delay = 0) {
    const at = Date.now() + delay;
    if (running) { requested = Math.min(requested, at); return; }
    if (due <= at) return;
    clearTimeout(timer);
    due = at;
    timer = setTimeout(tick, Math.max(0, at - Date.now()));
  }

  function detectRoute() {
    if (routePath === location.pathname) return false;
    // Angular can update the URL before replacing the old conversation.
    if (routePath && !routePath.endsWith("/new_chat")) oldTurns = [...new Set([...oldTurns, ...routeTurns])].filter((el) => el.isConnected);
    routeTurns = [];
    explicitOptIn = undefined;
    routePath = location.pathname;
    epoch++;
    registeredId = undefined;
    previousSnapshot = undefined;
    turnCache = new WeakMap();
    idleModels = new WeakMap();
    configCache = {};
    settleUntil = 0;
    const pendingId = currentPrompt()?.id;
    if (pendingId && getSlot(pendingId, "pending", null)) settle();
    rerunTarget = undefined;
    lastCount = 0;
    lastSyncError = "";
    startSoon();
    return true;
  }

  async function register(cur) {
    const path = "/api/local/ai-studio/";
    try {
      await bridgeRequest("POST", path + cur.id + "/register", { url: cur.url });
    } catch (err) {
      if (err.status !== 403) throw err;
      const status = await bridgeRequest("GET", path + "status");
      if (!status.registeredIds?.includes(cur.id)) throw err;
    }
    assertRoute(cur);
    registeredId = cur.id;
    previousSnapshot = undefined;
  }

  async function toggleCurrentPrompt() {
    if (!configured()) { openConfigDialog(); return; }
    const cur = currentPrompt();
    if (!cur || toggling) return;
    toggling = true;
    const pause = !isMuted(cur.id) && registeredId === cur.id;
    epoch++;
    try {
      setMuted(cur.id, pause);
      if (!pause) explicitOptIn = cur.id;
      if (pause) await bridgeRequest("POST", "/api/local/ai-studio/" + cur.id + "/unregister", {});
      registeredId = undefined;
      lastSyncError = "";
    } catch (err) {
      lastSyncError = syncFailure(err);
    } finally { toggling = false; startSoon(); }
  }

  // Keep the receipt across a lost exchange or a tab reload. A browser crash
  // between click and verification must never replay delete on the next turn.
  async function control(cur, cmd, baseline, globalTotal) {
    if (!cmd || typeof cmd.operationId !== "string" || !cmd.operationId) throw new Error("控制指令缺少操作编号");
    const journal = getSlot(cur.id, "controls", []);
    let receipt = journal.find((item) => item.operationId === cmd.operationId);
    if (!receipt) {
      receipt = { operationId: cmd.operationId, state: "failed", error: "上次操作未确认" };
      journal.push(receipt);
      setSlot(cur.id, "controls", journal.slice(-64));
      try {
        assertRoute(cur);
        if (cmd.kind === "turn_action") {
          await turnAction(cur, cmd, baseline, globalTotal);
          if (cmd.action === "delete") {
            domMirror.delete(cur.id);
            networkMirror.delete(cur.id);
          }
        } else if (cmd.kind === "studio_config") await editConfig(cur, cmd.patch);
        else throw new Error("不支持的控制指令");
        receipt.state = "completed";
        delete receipt.error;
      } catch (err) {
        receipt.error = err.message || "页面操作失败";
      }
      setSlot(cur.id, "controls", journal.slice(-64));
    }
    setSlot(cur.id, "controlReceipt", receipt);
    previousSnapshot = undefined;
    startSoon();
  }

  async function exchange(cur) {
    assertRoute(cur);
    if (registeredId !== cur.id) {
      phase = "register";
      if (!await mayRegister(cur)) return;
      assertRoute(cur);
      await register(cur);
    }
    assertRoute(cur);
    routeTurns = chatTurns(document);
    oldTurns = oldTurns.filter((el) => el.isConnected);
    let workerId = getSlot(cur.id, "worker", "");
    if (!workerId) { workerId = crypto.randomUUID(); setSlot(cur.id, "worker", workerId); }
    const path = "/api/local/ai-studio/" + cur.id + "/exchange";
    const pending = getSlot(cur.id, "pending", null);
    phase = "exchange";
    if (oldTurns.length) {
      // Register the new URL immediately. Hold commands until Angular has
      // replaced the old page's turn elements.
      await bridgeRequest("POST", path, { url: cur.url, workerId, busy: false,
        draftPresent: true, pendingOperationId: pending?.operationId ?? null });
      return;
    }
    const busy = busyNow();
    const composer = findComposer();
    const state = busy ? undefined : snapshot();
    const serialized = state && JSON.stringify(state);
    const prompt = pending && state?.history[pending.startIndex];
    const answer = pending && state?.history[pending.startIndex + 1];
    const matched = prompt?.role === "user" && prompt.text.trim() === browserText(pending.text).trim();
    const receipt = pending && !busy ? { operationId: pending.operationId,
      state: matched ? (answer?.role === "model" && answer.text.trim() ? "completed" : "applied") : "uncertain" } : undefined;
    const controlReceipt = getSlot(cur.id, "controlReceipt", null);
    const result = await bridgeRequest("POST", path, {
      url: cur.url, workerId, busy, draftPresent: !composer || !!readValue(composer).trim(),
      pendingOperationId: pending?.operationId ?? null, receipt, controlReceipt: controlReceipt || undefined,
      snapshot: previousSnapshot !== serialized ? state : undefined, liveTurn: busy ? liveTurn() : undefined,
    });
    phase = "page";
    if (controlReceipt) setSlot(cur.id, "controlReceipt", null);
    if (["completed", "rejected", "unconfirmed"].includes(result.receiptState) && pending &&
      getSlot(cur.id, "pending", null)?.operationId === pending.operationId) setSlot(cur.id, "pending", null);
    assertRoute(cur);
    lastSyncError = "";
    previousSnapshot = result.needsSnapshot ? undefined : serialized;
    if (state) lastCount = state.history.length;
    if (result.stop === true) findRunButtons().find((b) => usable(b) && isStopButton(b))?.click();
    if (!busy) rerunTarget = undefined;
    const liveDomBaseline = state ? JSON.stringify(transcript().map((r) => r.entry)) : undefined;
    if (result.controlCommand) await control(cur, result.controlCommand, liveDomBaseline, state?.history.length);
    else if (result.command && !pending && state && composer) {
      const claim = result.command;
      setSlot(cur.id, "pending", claim);
      if (claim.startIndex === state.history.length) await runPrompt(cur, browserText(claim.text), liveDomBaseline);
    } else if (!busy && !busyNow()) await captureCollapsed(cur);
  }

  async function tick() {
    due = Infinity;
    running = true;
    phase = "lock";
    requested = Infinity;
    lastStart = Date.now();
    const target = currentPrompt();
    const cur = target && { ...target, epoch };
    let retry = 0;
    try {
      if (cur && configured() && !toggling && sameRoute(cur)) {
        const run = () => exchange(cur);
        if (navigator.locks) await navigator.locks.request("agent-pocket-studio:" + cur.id + ":exchange", { ifAvailable: true }, (lock) => lock && run());
        else await run();
      }
    } catch (err) {
      if (cur && sameRoute(cur)) {
        lastSyncError = syncFailure(err);
        if (err.status === 404) registeredId = undefined;
        retry = 900;
      }
    } finally {
      running = false;
      phase = "idle";
      refreshBadge();
      const busy = !!(cur && sameRoute(cur) && busyNow());
      const delay = Math.min(requested - Date.now(), busy ? Math.max(0, lastStart + 220 - Date.now()) : 850);
      if (recoveryRequested) {
        recoveryRequested = false;
        wake();
      } else startSoon(cur && cur.epoch !== epoch ? 0 : Math.max(retry, delay, 0));
    }
  }

  for (const name of ["pushState", "replaceState"]) {
    const original = history[name];
    history[name] = function (...args) {
      const result = original.apply(this, args);
      detectRoute();
      return result;
    };
  }
  window.addEventListener("popstate", detectRoute);
  document.addEventListener("scroll", () => {
    if (currentPrompt() && !running) startSoon(300);
  }, { capture: true, passive: true });
  document.addEventListener("visibilitychange", () => { if (document.visibilityState === "visible") wake(); });
  document.addEventListener("resume", wake);
  window.addEventListener("pageshow", wake);
  window.navigation?.addEventListener("currententrychange", detectRoute);
  // Content scripts have an isolated History prototype. The fallback also
  // detects navigations without DOM mutations in that execution world.
  setInterval(detectRoute, 300);
  const observer = new MutationObserver((records) => {
    detectRoute();
    if (!currentPrompt()) return;
    let dirty = false;
    for (const record of records) {
      const el = record.target.nodeType === 1 ? record.target : record.target.parentElement;
      if (!el || badgeWrap?.contains(el)) continue;
      const turn = closestTurn(el);
      if (turn) {
        turnCache.delete(turn);
        if (record.type !== "attributes" && detectTurnRole(turn) === "model" &&
          (settleUntil > performance.now() || getSlot(currentPrompt().id, "pending", null))) settle();
        dirty = true;
        continue;
      }
      const addedTurn = [...record.addedNodes].some(n => n.nodeType === 1 &&
        (n.matches(turnSelector) || n.querySelector(turnSelector)));
      if (addedTurn && getSlot(currentPrompt().id, "pending", null)) settle();
      if (addedTurn || el.closest("ms-autoscroll-container, main, ms-run-button, " + settingsSelector) ||
        [...record.addedNodes, ...record.removedNodes].some((n) => n.nodeType === 1 &&
          (n.matches(turnSelector + ", ms-run-button") || n.querySelector(turnSelector + ", ms-run-button")))) dirty = true;
    }
    if (dirty) startSoon(Math.max(0, lastStart + 220 - Date.now()));
  });
  observer.observe(document.body, { childList: true, subtree: true, characterData: true, attributes: true,
    attributeFilter: ["aria-expanded", "aria-label", "aria-checked", "aria-selected", "aria-busy",
      "aria-controls", "aria-hidden", "open", "hidden", "href", "data-is-streaming", "data-streaming", "disabled", "data-turn-role", "class"] });
  detectRoute();
})();
