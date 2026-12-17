import { terminalConsentScript } from "./terminal-consent.mjs";

export const eventsScript = terminalConsentScript + `  async function submitFirewallAction(action) {
    const port = Number(state?.port) || 8899;
    const btn = action === "allow" ? $("fwAllowConfirmBtn") : $("fwRemoveConfirmBtn");
    btn.disabled = true;
    btn.textContent = t("fwWorking");
    $("fwToast").classList.add("hidden");
    try {
      const res = await api("/__agent_pocket/setup/firewall", {
        method: "POST",
        body: { action, confirm: true },
      });
      if (res.firewall) state.firewall = res.firewall;
      if (res.firewallHistory) {
        state.firewallHistory = res.firewallHistory;
        renderUnreadIndicators();
      }
      $("fwAllowConfirmPanel").classList.add("hidden");
      $("fwRemoveConfirmPanel").classList.add("hidden");
      if (res.applied) {
        lastElevationCommand = "";
        $("fwElevationBox").classList.add("hidden");
        showToast($("fwToast"), action === "allow" ? t("fwAllowApplied", { port }) : t("fwRemoveApplied", { port }), "ok");
      } else if (res.needsElevation) {
        lastElevationCommand = res.command || "";
        $("fwElevationCmd").textContent = lastElevationCommand;
        $("fwElevationBox").classList.remove("hidden");
      } else {
        showToast($("fwToast"), localizedError(res), "warn");
      }
      renderFirewallRow();
    } catch (err) {
      showToast($("fwToast"), localizedError(err), "err");
    } finally {
      btn.disabled = false;
      btn.textContent = action === "allow" ? t("fwAllowConfirmBtn") : t("fwRemoveConfirmBtn");
    }
  }

  function stopStatusPoll() {
    if (statusPollTimer) {
      clearTimeout(statusPollTimer);
      statusPollTimer = 0;
    }
  }

  function observeMobileActivity(activity) {
    if (!activity || typeof activity !== "object") return;
    const count = Number(activity.totalAuthenticatedRequests) || 0;
    if (pairBaselineRequests === null) {
      pairBaselineRequests = count;
    } else if (count > pairBaselineRequests) {
      pairSuccessDetected = true;
      stopStatusPoll();
      renderPairSuccessBanner();
    }
  }

  function scheduleStatusPoll() {
    stopStatusPoll();
    if (!token || gatewayStopped || pairSuccessDetected) return;
    if (document.visibilityState !== "visible") return;
    statusPollTimer = setTimeout(async () => {
      statusPollTimer = 0;
      if (!token || gatewayStopped || pairSuccessDetected || document.visibilityState !== "visible") return;
      try {
        const res = await api("/__agent_pocket/setup/status");
        if (state && res?.mobileActivity) {
          state.mobileActivity = res.mobileActivity;
          observeMobileActivity(res.mobileActivity);
        }
      } catch {
        /* ignore transient polling failures */
      } finally {
        if (!pairSuccessDetected) scheduleStatusPoll();
      }
    }, 5000);
  }

  function renderStoppedView(port) {
    stopStatusPoll();
    gatewayStopped = true;
    stoppedPort = Number(port) || Number(state?.port) || stoppedPort || 8899;
    $("appMain").classList.add("hidden");
    $("authCard").classList.add("hidden");
    $("stopConfirmSheet").classList.add("hidden");
    $("stopConfirmErr").classList.add("hidden");
    $("refreshBtn").classList.add("hidden");
    $("checkUpdateBtn").classList.add("hidden");
    $("updateBanner").classList.add("hidden");
    $("stopGatewayBtn").classList.add("hidden");
    $("moreMenuWrap").classList.add("hidden");
    $("desktopFeedback").classList.add("hidden");
    setHeaderMoreMenu(false);
    closeFwHistoryModal();
    $("liveDot").classList.add("offline");
    $("liveBadgeText").textContent = t("stoppedBadge", { port: stoppedPort });
    $("stoppedSubtitle").textContent = t("stoppedSubtitle", { port: stoppedPort });
    $("stoppedCard").classList.remove("hidden");
    applyStaticText();
  }

  async function submitShutdownGateway() {
    const port = Number(state?.port) || stoppedPort || 8899;
    const btn = $("stopConfirmBtn");
    const cancelBtn = $("stopCancelBtn");
    btn.disabled = true;
    cancelBtn.disabled = true;
    btn.textContent = t("stoppingGateway");
    $("stopConfirmErr").classList.add("hidden");
    try {
      const res = await api("/__agent_pocket/setup/shutdown", {
        method: "POST",
        body: { confirm: true },
      });
      renderStoppedView(res?.port || port);
    } catch (err) {
      if (!err?.status) {
        renderStoppedView(port);
      } else {
        showToast($("stopConfirmErr"), localizedError(err), "err");
      }
    } finally {
      btn.disabled = false;
      cancelBtn.disabled = false;
      btn.textContent = t("stopConfirmBtn");
    }
  }

  async function loadState() {
    if (!token) {
      stopStatusPoll();
      pairBaselineRequests = null;
      pairSuccessDetected = false;
      $("authCard").classList.remove("hidden");
      $("stoppedCard").classList.add("hidden");
      $("stopConfirmSheet").classList.add("hidden");
      $("appMain").classList.add("hidden");
      $("refreshBtn").classList.add("hidden");
      $("checkUpdateBtn").classList.add("hidden");
      $("updateBanner").classList.add("hidden");
      $("stopGatewayBtn").classList.add("hidden");
      $("moreMenuWrap").classList.add("hidden");
      setHeaderMoreMenu(false);
      closeFwHistoryModal();
      applyStaticText();
      return;
    }
    try {
      state = await api("/__agent_pocket/setup/state");
      observeMobileActivity(state.mobileActivity);
      $("authCard").classList.add("hidden");
      $("authErr").classList.add("hidden");
      $("stoppedCard").classList.add("hidden");
      $("stoppedStatusBanner").classList.add("hidden");
      $("stopConfirmSheet").classList.add("hidden");
      $("appMain").classList.remove("hidden");
      void loadTerminalRequests(state);
      renderAll();
      scheduleStatusPoll();
      const current = state;
      void api("/__agent_pocket/setup/peers").then(result => {
        if (current !== state || !result.ok || !Array.isArray(result.peers)) return;
        current.peers = result.peers;
        renderPeers();
      }).catch(() => {}); // Discovery is optional and never blocks pairing.
    } catch (err) {
      if (err.status === 401) {
        stopStatusPoll();
        pairBaselineRequests = null;
        pairSuccessDetected = false;
        sessionStorage.removeItem(TOKEN_STORE_KEY);
        token = "";
        gatewayStopped = false;
        $("stoppedCard").classList.add("hidden");
        $("stopConfirmSheet").classList.add("hidden");
        $("appMain").classList.add("hidden");
        $("refreshBtn").classList.add("hidden");
        $("checkUpdateBtn").classList.add("hidden");
        $("updateBanner").classList.add("hidden");
        $("stopGatewayBtn").classList.add("hidden");
        $("moreMenuWrap").classList.add("hidden");
        setHeaderMoreMenu(false);
        closeFwHistoryModal();
        $("authCard").classList.remove("hidden");
        showToast($("authErr"), t("authFailed"), "err");
        applyStaticText();
      } else if (gatewayStopped) {
        $("liveDot").classList.add("offline");
        showToast($("stoppedStatusBanner"), t("stillStopped"), "warn");
      } else {
        $("liveDot").classList.add("offline");
        showToast($("saveBanner"), localizedError(err), "err");
      }
    }
  }

  document.addEventListener("click", () => {
    if (moreMenuOpen) {
      moreMenuOpen = false;
      if (state) renderAddressPills();
    }
    if (headerMoreOpen) {
      setHeaderMoreMenu(false);
    }
  });

  document.addEventListener("keydown", (e) => {
    if (e.key !== "Escape") return;
    if (fwHistoryOpen) {
      e.preventDefault();
      closeFwHistoryModal({ restoreFocus: true });
      return;
    }
    if (!$("stopConfirmSheet").classList.contains("hidden")) {
      e.preventDefault();
      $("stopConfirmSheet").classList.add("hidden");
      $("stopConfirmErr").classList.add("hidden");
      return;
    }
    if (headerMoreOpen) {
      e.preventDefault();
      setHeaderMoreMenu(false);
      $("moreMenuBtn").focus();
      return;
    }
    if (moreMenuOpen) {
      e.preventDefault();
      moreMenuOpen = false;
      if (state) renderAddressPills();
    }
  });

  $("moreMenuBtn").addEventListener("click", (e) => {
    e.stopPropagation();
    if (moreMenuOpen) {
      moreMenuOpen = false;
      if (state) renderAddressPills();
    }
    setHeaderMoreMenu(!headerMoreOpen);
  });
  $("moreMenuDropdown").addEventListener("click", (e) => {
    e.stopPropagation();
  });
  async function runDesktopAction(action, trigger) {
    const buttons = [$("openDesktopBtn"), $("restoreDesktopBtn"), trigger].filter(Boolean);
    if (buttons.some(button => button.disabled)) return;
    for (const button of buttons) button.disabled = true;
    setHeaderMoreMenu(false);
    if (!trigger) $("moreMenuBtn").focus();
    const feedback = $("desktopFeedback");
    showToast(feedback, t("desktopWorking"), "");
    try {
      const result = await api("/__agent_pocket/setup/desktop/" + action, { method:"POST", body:{} });
      showToast(feedback, t(result.code), result.ok ? "ok" : "warn");
    } catch (error) {
      showToast(feedback, localizedError(error), "err");
    } finally {
      for (const button of buttons) button.disabled = false;
    }
  }
  $("openDesktopBtn").addEventListener("click", () => void runDesktopAction("open"));
  $("restoreDesktopBtn").addEventListener("click", () => void runDesktopAction("shortcut"));
  $("openFwHistoryBtn").addEventListener("click", () => {
    openFwHistoryModal();
  });
  $("fwHistoryCloseBtn").addEventListener("click", () => {
    closeFwHistoryModal({ restoreFocus: true });
  });
  $("fwHistoryModal").addEventListener("click", (e) => {
    if (e.target === $("fwHistoryModal")) {
      closeFwHistoryModal({ restoreFocus: true });
    }
  });
  $("fwHistoryLoadMoreBtn").addEventListener("click", () => {
    void fetchFirewallHistoryPage({ before: fwHistoryNextBefore, append: true });
  });

  $("skinGlassBtn").addEventListener("click", () => {
    skin = "glass";
    localStorage.setItem(SKIN_STORE_KEY, skin);
    applyAppearance();
  });
  $("skinPaperBtn").addEventListener("click", () => {
    skin = "paper";
    localStorage.setItem(SKIN_STORE_KEY, skin);
    applyAppearance();
  });
  $("themeBtn").addEventListener("click", () => {
    theme = theme === "dark" ? "light" : "dark";
    localStorage.setItem(THEME_STORE_KEY, theme);
    applyAppearance();
  });
  $("langBtn").addEventListener("click", () => {
    lang = lang === "zh" ? "en" : "zh";
    localStorage.setItem(LANG_STORE_KEY, lang);
    renderAll();
  });
  document.addEventListener("visibilitychange", () => {
    if (document.visibilityState === "visible") scheduleStatusPoll();
    else stopStatusPoll();
  });

  $("refreshBtn").addEventListener("click", () => {
    void loadState();
  });

  $("checkUpdateBtn").addEventListener("click", async () => {
    if (updateBusy || !token) return;
    const btn = $("checkUpdateBtn");
    updateBusy = true;
    btn.disabled = true;
    $("checkUpdateLbl").textContent = t("checkingUpdate");
    updateAppliedResult = null;
    $("updateConfirmBox").classList.add("hidden");
    try {
      lastUpdateCheck = await api("/__agent_pocket/setup/update-check");
    } catch (err) {
      lastUpdateCheck = { ok: false, error: err?.code || err?.message || "UPDATE_CHECK_FAILED" };
    } finally {
      updateBusy = false;
      btn.disabled = false;
      $("checkUpdateLbl").textContent = t("checkUpdate");
      renderUpdateBanner();
    }
  });
  $("updateApplyOpenBtn").addEventListener("click", () => {
    $("updateApplyOpenBtn").classList.add("hidden");
    $("updateConfirmBox").classList.remove("hidden");
  });
  $("updateCancelBtn").addEventListener("click", () => {
    $("updateConfirmBox").classList.add("hidden");
    renderUpdateBanner();
  });
  $("updateConfirmBtn").addEventListener("click", async () => {
    const btn = $("updateConfirmBtn");
    const cancelBtn = $("updateCancelBtn");
    if (btn.disabled) return;
    btn.disabled = true;
    cancelBtn.disabled = true;
    btn.textContent = t("updateApplying");
    try {
      const res = await api("/__agent_pocket/setup/update-apply", {
        method: "POST",
        body: { confirm: true },
      });
      if (res.applied) {
        updateAppliedResult = res;
        lastUpdateCheck = null;
      } else if (res.alreadyUpToDate) {
        lastUpdateCheck = { ok: true, updateAvailable: false, currentVersion: res.currentVersion, latestVersion: res.latestVersion, tagName: res.tagName };
      }
      renderUpdateBanner();
    } catch (err) {
      lastUpdateCheck = { ok: false, error: err?.code || err?.message || "UPDATE_CHECK_FAILED" };
      renderUpdateBanner();
    } finally {
      btn.disabled = false;
      cancelBtn.disabled = false;
      btn.textContent = t("updateApplyConfirm");
      $("updateConfirmBox").classList.add("hidden");
    }
  });
  $("updateDismissBtn").addEventListener("click", () => {
    lastUpdateCheck = null;
    updateAppliedResult = null;
    $("updateConfirmBox").classList.add("hidden");
    renderUpdateBanner();
  });

  $("authForm").addEventListener("submit", (e) => {
    e.preventDefault();
    const val = $("tokenInput").value.trim();
    if (!val) return;
    token = val;
    sessionStorage.setItem(TOKEN_STORE_KEY, token);
    $("tokenInput").value = "";
    void loadState();
  });

  async function setStudioEnabled(enabled) {
    if (!state?.configWritable || $("studioToggleBtn").disabled) return;
    $("studioToggleBtn").disabled = true;
    $("studioDynamicBtn").disabled = true;
    $("studioError").classList.add("hidden");
    try {
      const saved = await api("/__agent_pocket/setup/browser-bridge", { method: "POST", body: { enabled } });
      Object.assign(state.browserBridge, {
        configured: saved.configured, dynamic: saved.dynamic, restartRequired: saved.restartReasons.includes("browserBridge")
      });
      state.restartRequired = saved.restartReasons.length > 0;
      $("restartBanner").textContent = t("restartWarn");
      $("restartBanner").classList.toggle("hidden", !state.restartRequired);
    } catch (error) {
      showToast($("studioError"), localizedError(error), "err");
    } finally {
      renderStudio();
      syncAdvancedOpsDrawer();
    }
  }
  async function launchStudioNow() {
    const btn = $("studioLaunchNowBtn");
    if (!state?.browserBridge?.configured || !state?.browserBridge?.canLaunch || !btn || btn.disabled) return;
    btn.disabled = true;
    btn.textContent = t("studioLaunching");
    $("studioError").classList.add("hidden");
    $("studioToast")?.classList.add("hidden");
    try {
      await api("/__agent_pocket/setup/browser-bridge/launch", { method: "POST", body: {} });
      showToast($("studioToast"), t("studioLaunchOk", { bridgeName: state.browserBridge.label }), "ok");
      setTimeout(() => void loadState(), 2500);
    } catch (error) {
      showToast($("studioError"), localizedError(error), "err");
    } finally {
      renderStudio();
    }
  }
  async function setAutostartEnabled(enabled) {
    const btn = $("autostartToggleBtn");
    if (!state?.configWritable || !state?.autostart?.supported || btn.disabled) return;
    btn.disabled = true;
    btn.textContent = t("autostartWorking");
    $("autostartToast").classList.add("hidden");
    try {
      const res = await api("/__agent_pocket/setup/autostart", {
        method: "POST",
        body: { enabled },
      });
      if (res.autostart) state.autostart = res.autostart;
      renderAutostart();
      if (res.applied) {
        showToast($("autostartToast"), t(enabled ? "autostartEnabledOk" : "autostartDisabledOk"), "ok");
      } else {
        showToast($("autostartToast"), localizedError(res), "warn");
      }
    } catch (error) {
      renderAutostart();
      showToast($("autostartToast"), localizedError(error), "err");
    }
  }
  $("autostartToggleBtn").addEventListener("click", () => void setAutostartEnabled(!state?.autostart?.enabled));
  $("pairSuccessAutostartBtn").addEventListener("click", () => void setAutostartEnabled(true));
  $("sshServicesCopy").addEventListener("click", () => void copyText("services.msc", $("sshServicesCopy")));
  $("studioLaunchNowBtn")?.addEventListener("click", () => void launchStudioNow());
  $("studioToggleBtn").addEventListener("click", () => void setStudioEnabled(!state.browserBridge.configured));
  $("studioDynamicBtn").addEventListener("click", () => void setStudioEnabled(true));
  $("studioBuildCopy").addEventListener("click", () => void copyText(state.browserBridge.commands.build, $("studioBuildCopy")));
  $("studioLaunchCopy").addEventListener("click", () => void copyText(state.browserBridge.commands.launch, $("studioLaunchCopy")));
  $("copyUriBtn").addEventListener("click", () => void copyText(currentPairUri, $("copyUriLbl")));
  $("copyKeyBtn").addEventListener("click", () => void copyText(currentAppKey, $("copyKeyBtn")));
  $("tsCopyCmdBtn").addEventListener("click", () => void copyText($("tsInstallCmd").textContent, $("tsCopyCmdBtn")));
  $("fwCopyAdminCmdBtn").addEventListener("click", () => void copyText($("fwElevationCmd").textContent, $("fwCopyAdminCmdBtn")));
  $("toggleKeyBtn").addEventListener("click", () => {
    keyRevealed = !keyRevealed;
    renderKeyDisplay();
  });

  $("rotateKeyBtn").addEventListener("click", () => {
    $("rotateKeyBtn").classList.add("hidden");
    $("rotateConfirmBox").classList.remove("hidden");
  });
  $("rotateCancelBtn").addEventListener("click", () => {
    $("rotateConfirmBox").classList.add("hidden");
    $("rotateKeyBtn").classList.remove("hidden");
  });
  $("rotateConfirmBtn").addEventListener("click", async () => {
    $("rotateConfirmBtn").disabled = true;
    try {
      const res = await api("/__agent_pocket/setup/rotate-key", {
        method: "POST",
        body: { address: selectedAddress },
      });
      currentAppKey = res.appKey;
      currentAppKeyMasked = res.appKeyMasked;
      currentPairUri = res.pairUri;
      $("pairUriText").textContent = res.pairUri;
      $("pairUriText").title = res.pairUri;
      mountSafeSvg($("qrSlot"), res.svg);
      renderKeyDisplay();
      showToast($("pairToast"), t("rotatedOk"), "ok");
      syncAdvancedOpsDrawer();
    } catch (err) {
      showToast($("pairToast"), localizedError(err), "err");
      syncAdvancedOpsDrawer();
    } finally {
      $("rotateConfirmBtn").disabled = false;
      $("rotateConfirmBox").classList.add("hidden");
      $("rotateKeyBtn").classList.remove("hidden");
    }
  });

  $("stopGatewayBtn").addEventListener("click", () => {
    const sheet = $("stopConfirmSheet");
    const opening = sheet.classList.contains("hidden");
    sheet.classList.toggle("hidden", !opening);
    $("stopConfirmErr").classList.add("hidden");
    if (opening) {
      $("stopConfirmDesc").textContent = t("stopConfirmDesc", { port: Number(state?.port) || stoppedPort || 8899 });
      sheet.scrollIntoView({ behavior: "smooth", block: "nearest" });
    }
  });
  $("stopCancelBtn").addEventListener("click", () => {
    $("stopConfirmSheet").classList.add("hidden");
    $("stopConfirmErr").classList.add("hidden");
  });
  $("stopConfirmBtn").addEventListener("click", () => void submitShutdownGateway());
  $("recheckGatewayBtn").addEventListener("click", async () => {
    const btn = $("recheckGatewayBtn");
    btn.disabled = true;
    btn.textContent = t("recheckingGateway");
    $("stoppedStatusBanner").classList.add("hidden");
    try {
      await loadState();
    } finally {
      btn.disabled = false;
      btn.textContent = t("recheckGateway");
    }
  });

  $("fwInfoBtn").addEventListener("click", () => {
    fwInfoOpen = !fwInfoOpen;
    $("fwInfoDrawer").classList.toggle("hidden", !fwInfoOpen);
  });
  $("fwAllowOpenBtn").addEventListener("click", () => {
    $("fwRemoveConfirmPanel").classList.add("hidden");
    $("fwAllowConfirmPanel").classList.toggle("hidden");
  });
  $("fwAllowCancelBtn").addEventListener("click", () => {
    $("fwAllowConfirmPanel").classList.add("hidden");
  });
  $("fwAllowConfirmBtn").addEventListener("click", () => void submitFirewallAction("allow"));

  $("fwRemoveOpenBtn").addEventListener("click", () => {
    $("fwAllowConfirmPanel").classList.add("hidden");
    $("fwRemoveConfirmPanel").classList.toggle("hidden");
  });
  $("fwRemoveCancelBtn").addEventListener("click", () => {
    $("fwRemoveConfirmPanel").classList.add("hidden");
  });
  $("fwRemoveConfirmBtn").addEventListener("click", () => void submitFirewallAction("remove"));

  $("runDiagBtn").addEventListener("click", async () => {
    const btn = $("runDiagBtn");
    btn.disabled = true;
    btn.textContent = t("runningDiag");
    try {
      lastDiag = await api("/__agent_pocket/setup/sentinel", { method: "POST", body: {} });
      renderDiagnostics();
      if (!pairSuccessDetected) {
        try {
          const st = await api("/__agent_pocket/setup/status");
          if (st?.mobileActivity) {
            pairBaselineRequests = Number(st.mobileActivity.totalAuthenticatedRequests) || pairBaselineRequests || 0;
          }
        } catch { /* ignore */ }
      }
    } catch (err) {
      lastDiag = {
        checks: [{ id: "error", name: "Diagnostics", nameZh: "自检", nameEn: "Diagnostics", status: "error", summary: localizedError(err) }],
      };
      renderDiagnostics();
    } finally {
      btn.disabled = false;
      btn.textContent = t("runDiag");
    }
  });

  $("bindLanBtn").addEventListener("click", () => {
    selectedBindHost = "0.0.0.0";
    updateBindToggle();
  });
  $("bindLocalBtn").addEventListener("click", () => {
    selectedBindHost = "127.0.0.1";
    updateBindToggle();
  });

  $("cfgForm").addEventListener("submit", async (e) => {
    e.preventDefault();
    if (!state?.configWritable) return;
    const btn = $("saveBtn");
    btn.disabled = true;
    btn.textContent = t("saving");
    $("saveBanner").classList.add("hidden");
    try {
      const payload = {
        host: selectedBindHost,
        port: Number($("portInput").value),
      };
      for (const el of document.querySelectorAll("[data-field-key]")) {
        const key = el.dataset.fieldKey;
        if (el.dataset.fieldKind === "stringArray") {
          payload[key] = el.value.split(/\\r?\\n/).map((line) => line.trim()).filter(Boolean);
        } else {
          payload[key] = el.value.trim();
        }
      }
      const res = await api("/__agent_pocket/setup/config", { method: "POST", body: payload });
      state.config = res.config;
      state.restartRequired = Boolean(res.restartRequired);
      renderConfigForm();
      showToast($("saveBanner"), t("savedOk"), "ok");
    } catch (err) {
      showToast($("saveBanner"), localizedError(err), "err");
    } finally {
      btn.disabled = false;
      btn.textContent = t("save");
    }
  });

  token = loadStoredToken();
  applyStaticText();
  void loadState();
`;
