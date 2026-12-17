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
