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
