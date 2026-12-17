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
