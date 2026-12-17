(() => {
  "use strict";
  if (window.__AGENTPOCKET_STUDIO_MIRROR_INSTALLED__) return;
  window.__AGENTPOCKET_STUDIO_MIRROR_INSTALLED__ = true;

  const PROMPT_RE = /^(?:\/app)?\/prompts\/([A-Za-z0-9_-]{8,128})$/;
  const SOURCE = "agentpocket-studio-mirror";

  function activePromptId() {
    if (location.origin !== "https://aistudio.google.com") return null;
    const m = PROMPT_RE.exec(location.pathname);
    return m && m[1] !== "new_chat" ? m[1] : null;
  }

  function normalizeChunksToTurns(chunks) {
    if (!Array.isArray(chunks) || !chunks.length) return null;
    const turns = [];
    let pendingThoughts = [];
    const flushPending = (answer) => {
      if (!pendingThoughts.length) {
        if (answer) turns.push(answer);
        return;
      }
      const joined = [...new Set(pendingThoughts)].join("\n\n");
      if (answer) {
        turns.push({ ...answer, thoughts: answer.thoughts ? joined + "\n\n" + answer.thoughts : joined });
      } else {
        turns.push({ role: "model", text: "", thoughts: joined });
      }
      pendingThoughts = [];
    };

    for (const chunk of chunks) {
      if (!chunk || typeof chunk !== "object") continue;
      const rawRole = typeof chunk.role === "string" ? chunk.role.toLowerCase() : "";
      if (rawRole !== "user" && rawRole !== "model") continue;
      let text = typeof chunk.text === "string" ? chunk.text : "";
      if (!text && Array.isArray(chunk.parts)) {
        text = chunk.parts
          .filter((p) => p && typeof p.text === "string" && !p.thought)
          .map((p) => p.text)
          .join("");
      }
      const thoughtFromParts = Array.isArray(chunk.parts)
        ? chunk.parts.filter((p) => p && typeof p.text === "string" && p.thought).map((p) => p.text).join("\n").trim()
        : "";
      const isThought = chunk.isThought === true || chunk.thought === true;
      text = text.replace(/\r\n?/g, "\n").trim();
      if (rawRole === "user") {
        flushPending();
        if (text) turns.push({ role: "user", text });
      } else if (isThought) {
        if (text) pendingThoughts.push(text);
      } else {
        if (thoughtFromParts) pendingThoughts.push(thoughtFromParts);
        if (text) {
          flushPending({ role: "model", text });
        } else if (pendingThoughts.length) {
          // Keep thought buffered for the following model answer chunk.
        }
      }
    }
    flushPending();
    return turns.length ? turns : null;
  }

  function findChunksInValue(value, depth = 0) {
    if (depth > 8 || value == null) return null;
    if (typeof value === "string") {
      if (value.length > 40 && value.includes("chunkedPrompt") && value.includes("chunks")) {
        const start = value.indexOf("{");
        if (start >= 0) {
          try {
            const parsed = JSON.parse(value.slice(start));
            const found = findChunksInValue(parsed, depth + 1);
            if (found) return found;
          } catch {}
        }
      }
      return null;
    }
    if (Array.isArray(value)) {
      let best = null;
      for (const item of value) {
        const found = findChunksInValue(item, depth + 1);
        if (found && (!best || found.length > best.length)) best = found;
      }
      return best;
    }
    if (typeof value === "object") {
      if (Array.isArray(value.chunks) && value.chunks.length) {
        const turns = normalizeChunksToTurns(value.chunks);
        if (turns) return turns;
      }
      if (value.chunkedPrompt && Array.isArray(value.chunkedPrompt.chunks)) {
        const turns = normalizeChunksToTurns(value.chunkedPrompt.chunks);
        if (turns) return turns;
      }
      let best = null;
      for (const key of Object.keys(value)) {
        const found = findChunksInValue(value[key], depth + 1);
        if (found && (!best || found.length > best.length)) best = found;
      }
      return best;
    }
    return null;
  }

  function inspectPayloadText(rawText, urlHint) {
    const promptId = activePromptId();
    if (!promptId || typeof rawText !== "string" || rawText.length < 40) return;
    if (!rawText.includes("chunkedPrompt") && !rawText.includes('"chunks"')) return;
    // Strip Google XSSI prefix )]}'\n if present.
    const cleaned = rawText.replace(/^\)\]\}'\s*\r?\n?/, "");
    let turns = null;
    try {
      const parsed = JSON.parse(cleaned);
      turns = findChunksInValue(parsed, 0);
    } catch {
      // Fallback: extract embedded escaped JSON containing chunkedPrompt.
      const idx = cleaned.indexOf('{\\"chunkedPrompt\\"');
      if (idx >= 0) {
        const end = cleaned.lastIndexOf('\\"}');
        if (end > idx) {
          try {
            const unescaped = JSON.parse('"' + cleaned.slice(idx, end + 3) + '"');
            turns = findChunksInValue(JSON.parse(unescaped), 0);
          } catch {}
        }
      }
    }
    if (!turns || turns.length === 0) return;
    // Only emit when the response belongs to the active prompt (matches ID in URL or payload) or is a direct Drive/MakerSuite load on this prompt page.
    const urlStr = String(urlHint || "");
    const mentionsPrompt = urlStr.includes(promptId) || rawText.includes(promptId);
    if (!mentionsPrompt && turns.length < 2) return;
    try {
      window.postMessage({ source: SOURCE, promptId, turns }, location.origin);
    } catch {}
  }

  function shouldInspectUrl(url) {
    try {
      const parsed = new URL(String(url), location.href);
      return /(?:^|\.)(?:aistudio\.google\.com|clients6\.google\.com|googleapis\.com)$/i.test(parsed.hostname);
    } catch {
      return false;
    }
  }

  // Passive read-only tap on page-initiated fetch responses (zero extra requests).
  const origFetch = window.fetch;
  if (typeof origFetch === "function") {
    window.fetch = function (...args) {
      const reqUrl = typeof args[0] === "string" ? args[0] : args[0]?.url;
      const promise = origFetch.apply(this, args);
      if (shouldInspectUrl(reqUrl)) {
        promise.then((response) => {
          try {
            if (!response || !response.ok) return;
            response.clone().text().then((text) => inspectPayloadText(text, reqUrl)).catch(() => {});
          } catch {}
        }, () => {});
      }
      return promise;
    };
  }

  // Passive read-only tap on page-initiated XHR responses (zero extra requests).
  const origOpen = XMLHttpRequest.prototype.open;
  const origSend = XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.open = function (method, url, ...rest) {
    this.__apUrl = url;
    return origOpen.call(this, method, url, ...rest);
  };
  XMLHttpRequest.prototype.send = function (...args) {
    if (shouldInspectUrl(this.__apUrl)) {
      this.addEventListener("load", () => {
        try {
          if (this.status === 200 && (this.responseType === "" || this.responseType === "text")) {
            inspectPayloadText(this.responseText, this.__apUrl);
          }
        } catch {}
      }, { once: true });
    }
    return origSend.apply(this, args);
  };
})();
