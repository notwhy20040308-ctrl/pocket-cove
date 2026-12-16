export const terminalConsentScript = `  const terminalPath = "/__agent_pocket/setup/terminal";
  let terminalSetup = null;
  let configuring = null;
  const sendingTerminal = new Set();

  async function requestTerminal(peer) {
    if (sendingTerminal.has(peer.gatewayId)) return;
    sendingTerminal.add(peer.gatewayId);
    renderOutbound();
    try {
      const reply = await api(terminalPath, {method:"POST",body:{action:"request",gatewayId:peer.gatewayId}});
      if (!reply.ok) throw reply;
      peer.terminalStatus = reply.status;
    } catch (error) {
      peer.terminalStatus = error?.code === "SSH_CLIENT_REQUIRED" ? "clientMissing" : "requestFailed";
    } finally {
      sendingTerminal.delete(peer.gatewayId);
      renderOutbound();
    }
  }

  function renderOutbound() {
    const actions = $("peerTerminalActions");
    const reverse = $("terminalReverse");
    actions.textContent = "";
    reverse.textContent = "";
    for (const peer of state?.peers || []) {
      const incoming = terminalSetup?.requests.some(r => r.gatewayId === peer.gatewayId);
      const saved = state.terminalOutgoing?.find(r => r.gatewayId === peer.gatewayId);
      const status = peer.terminalStatus || saved?.status || "notRequested";
      const row = document.createElement("div");
      row.className = "tile-row";
      const title = document.createElement("strong");
      const same = state.peers.some(p => p !== peer && peer.name === p.name);
      title.textContent = t("terminalHere") + " → " + peer.name + (same ? " · " + peer.gatewayId.slice(0,8) : "");
      row.appendChild(title);
      const busy = sendingTerminal.has(peer.gatewayId);
      const label = document.createElement("span");
      label.className = "field-hint";
      label.textContent = t("terminal_" + (busy ? "sending" :
        peer.incomingOnly && status !== "configured" ? "incomingOnly" : status));
      row.appendChild(label);
      if (peer.incomingOnly) {
        (incoming ? reverse : actions).appendChild(row);
        continue;
      }
      const button = document.createElement("button");
      button.type = "button";
      button.className = "mini";
      button.disabled = busy;
      button.textContent = t(status === "notRequested" || status === "expired" ? "terminalSend" : "terminalCheck");
      button.setAttribute("aria-label",button.textContent + " · " + title.textContent);
      button.addEventListener("click", () => void requestTerminal(peer));
      row.appendChild(button);
      (incoming ? reverse : actions).appendChild(row);
    }
  }

  async function loadTerminalRequests(current, pendingChecks = 0) {
    if (configuring) return;
    terminalSetup = null;
    let result;
    try {
      result = await api(terminalPath);
    } catch {
      return; // Pairing remains available without terminal support.
    }
    if (current !== state || !result?.ok || !Array.isArray(result.requests)) return;
    current.terminalOutgoing = result.outgoing || [];
    renderOutbound();
    if (!result.requests.length) {
      if (current.sshSetup && pendingChecks < 4 && document.visibilityState === "visible") {
        setTimeout(() => {
          if (state === current && !gatewayStopped) void loadTerminalRequests(current, pendingChecks + 1);
        }, [6000,12000,24000,30000][pendingChecks]);
      }
      return;
    }
    result.requests.sort((a, b) => Number(a.accepted) - Number(b.accepted));
    terminalSetup = result;
    renderSshSetup();
    renderTerminalRequests();
    syncAdvancedOpsDrawer();
  }

  async function allowTerminal(request, administrator) {
    if (configuring || request.accepted || (terminalSetup.administrator && !administrator)) return;
    configuring = request;
    request.error = "";
    renderTerminalRequests();
    try {
      const result = await api(terminalPath, {
        method: "POST",
        body: { gatewayId: request.gatewayId, fingerprint: request.fingerprint, account: terminalSetup.account, administrator },
      });
      if (!result.ok || result.code !== "CONFIGURED") throw result;
      request.accepted = true;
    } catch (error) {
      const key = "terminal_" + error?.code;
      request.error = I18N[lang][key] ? key : "terminal_SETUP_FAILED";
    } finally {
      configuring = null;
      renderTerminalRequests();
    }
  }

  function renderTerminalRequests() {
    renderOutbound();
    $("terminalConsent").classList.toggle("hidden", !terminalSetup);
    if (!terminalSetup) return;
    const { account, administrator, requests } = terminalSetup;
    const pending = requests.some(r => !r.accepted);
    $("terminalTitle").textContent = t(pending ? "terminalTitle" : "terminalGranted");
    $("terminalAccount").textContent = t("terminalAccount") + " · " + account;
    $("terminalImpact").textContent = pending ? t("terminalImpact") : "";
    const list = $("terminalRequests");
    list.textContent = "";
    for (const request of requests) {
      const row = document.createElement("div");
      row.className = "tile-row";
      const source = document.createElement("strong");
      source.textContent = request.name + " → " + t("terminalHere") + " · " + request.ip;
      row.appendChild(source);
      list.appendChild(row);
      if (request.accepted) {
        const status = document.createElement("span");
        status.className = "tag ok";
        status.textContent = t("terminalAccepted");
        row.appendChild(status);
        continue;
      }
      const allow = document.createElement("button");
      allow.type = "button";
      allow.className = "primary";
      allow.textContent = t(request === configuring ? "terminalWorking" : "terminalAllow");
      allow.setAttribute("aria-label", allow.textContent + " · " + source.textContent);
      const restarting = request.error === "terminal_INSTALL_REBOOT_REQUIRED";
      allow.disabled = !!configuring || administrator || restarting;
      let checkbox;
      if (administrator) {
        const label = document.createElement("label");
        checkbox = document.createElement("input");
        checkbox.type = "checkbox";
        checkbox.disabled = !!configuring || restarting;
        checkbox.checked = request === configuring;
        checkbox.addEventListener("change", () => { allow.disabled = !checkbox.checked; });
        const caption = document.createElement("span");
        caption.textContent = t("terminalAdmin");
        label.append(checkbox, caption);
        row.appendChild(label);
      }
      allow.addEventListener("click", () => void allowTerminal(request, !!checkbox?.checked));
      row.appendChild(allow);
      if (request.error) {
        const notice = document.createElement("div");
        showToast(notice, t(request.error), "err");
        row.appendChild(notice);
      }
    }
  }

`;
