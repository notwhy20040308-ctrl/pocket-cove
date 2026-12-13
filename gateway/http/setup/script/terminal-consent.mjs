export const terminalConsentScript = `  const terminalPath = "/__agent_pocket/setup/terminal";
  let terminalSetup = null;
  let configuring = null;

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
      source.textContent = request.name + " · " + request.ip;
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
      allow.disabled = !!configuring || administrator;
      let checkbox;
      if (administrator) {
        const label = document.createElement("label");
        checkbox = document.createElement("input");
        checkbox.type = "checkbox";
        checkbox.disabled = !!configuring;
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
