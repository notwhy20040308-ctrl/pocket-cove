(() => {
  "use strict";

  const PROMPT_RE = /^(?:\/app)?\/prompts\/([A-Za-z0-9_-]{8,128})$/;

  function currentPrompt() {
    if (location.origin !== "https://aistudio.google.com") return null;
    const m = PROMPT_RE.exec(location.pathname);
    if (!m || m[1] === "new_chat") return null;
    return { id: m[1], url: location.origin + location.pathname };
  }

  function isNewChat() {
    return location.origin === "https://aistudio.google.com" && /^(?:\/app)?\/prompts\/new_chat$/.test(location.pathname);
  }

  function bridgeRequest(method, path, payload) {
    return new Promise((resolve, reject) => {
      try {
        chrome.runtime.sendMessage({ type: "POCKET_BRIDGE_FETCH", method, path, payload }, (res) => {
          if (chrome.runtime.lastError) {
            reject(new Error(chrome.runtime.lastError.message || "扩展后台未响应"));
            return;
          }
          if (res?.ok && res.data) {
            resolve(res.data);
          } else {
            const msg = res?.data?.message || res?.data?.error || res?.error || ("HTTP " + (res?.status ?? 0));
            const err = new Error(msg);
            err.status = res?.status ?? 0;
            reject(err);
          }
        });
      } catch (e) {
        reject(e);
      }
    });
  }

  const slotKey = (id, name) => "agentpocket_studio:" + id + ":" + name;
  function getSlot(id, name, fallback) {
    try {
      const raw = localStorage.getItem(slotKey(id, name));
      return raw === null ? fallback : JSON.parse(raw);
    } catch { return fallback; }
  }
  function setSlot(id, name, value) {
    try {
      if (value === null || value === undefined) localStorage.removeItem(slotKey(id, name));
      else localStorage.setItem(slotKey(id, name), JSON.stringify(value));
    } catch {}
  }

  function isMuted(id) {
    return getSlot(id, "muted", false) === true;
  }
  function setMuted(id, val) {
    setSlot(id, "muted", val ? true : null);
  }

  const manualMode = false;
  const configured = () => true;
  const mayRegister = () => true;
  let explicitOptIn;

  chrome.runtime.onMessage.addListener((msg, sender, respond) => {
    if (msg?.type !== "POCKET_BRIDGE_WAKE" || sender.id !== chrome.runtime.id) return;
    const active = currentPrompt()?.id === msg.id && registeredId === msg.id && !isMuted(msg.id);
    respond({ active, phase });
    if (active) wake();
  });

  // Shared DOM engine for the extension and the userscript.
})();
