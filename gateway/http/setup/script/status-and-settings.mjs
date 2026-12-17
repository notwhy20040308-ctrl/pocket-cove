export const statusAndSettingsScript = `  function statusLabel(code) {
    if (code === "ready") return t("stReady");
    if (code === "not_configured") return t("stNotConfigured");
    if (code === "issue") return t("stIssue");
    if (code === "pass") return t("stPass");
    if (code === "warn") return t("stWarn");
    if (code === "error") return t("stError");
    return t("stSkipped");
  }

  function renderPeers() {
    const peers = state.peers || [];
    renderOutbound();
    $("peerTile").classList.toggle("hidden", !peers.length);
    if (!peers.length) return;
    $("peerTitle").textContent = t("peerTitle");
    $("peerCount").textContent = String(peers.length);
    $("peerNames").textContent = peers.map(p =>
      peers.some(other => other !== p && other.name === p.name) ? p.name + " · " + p.gatewayId.slice(0, 8) : p.name
    ).join(" · ");
    $("peerHint").textContent = t("peerHint");
  }

  function renderSshSetup() {
    const ssh = terminalSetup?.requests.length ? null : state.sshSetup;
    $("sshSetupTile").classList.toggle("hidden", !ssh);
    if (!ssh) return;
    const missing = ssh.state === "missing";
    $("sshTitle").textContent = t("sshTitle");
    $("sshStatus").textContent = t("ssh_" + ssh.state);
    $("sshWindowsSettings").href = "ms-settings:optionalfeatures";
    $("sshWindowsSettings").textContent = t("sshOpen");
    $("sshWindowsSettings").classList.toggle("hidden", !missing);
    $("sshServicesCopy").textContent = t("sshCopy");
    $("sshServicesCopy").classList.toggle("hidden", missing);
    $("sshSetupHint").textContent = t(missing ? "sshFeatures" : "sshServices");
  }

  function renderStudio() {
    const studio = state.browserBridge;
    $("browserBridgeTile").classList.toggle("hidden", !studio);
    if (!studio) return;
    $("studioTitle").textContent = studio.label;
    const dot = $("studioDot");
    if (dot) {
      dot.className = "dot " + (studio.browserConnected ? "ready" : studio.configured ? "warn" : "neutral");
    }
    const status = studio.browserConnected ? "studioConnected" : studio.adapterLoaded ? "studioLoaded" : "studioStopped";
    $("studioStatus").textContent = t(studio.configured ? "studioConfigured" : "studioDisabled") + " · " + t(status);
    const launchBtn = $("studioLaunchNowBtn");
    if (launchBtn) {
      const canLaunchNow = Boolean(studio.configured && studio.canLaunch);
      launchBtn.classList.toggle("hidden", !canLaunchNow);
      launchBtn.textContent = t("studioLaunchNow", { bridgeName: studio.label });
      launchBtn.disabled = !canLaunchNow;
    }
    $("studioToggleBtn").textContent = t(studio.configured ? "studioOff" : "studioOn");
    $("studioToggleBtn").disabled = !state.configWritable;
    $("studioDynamicBtn").textContent = t("studioDynamic");
    $("studioDynamicBtn").classList.toggle("hidden", !studio.configured || studio.dynamic);
    $("studioDynamicBtn").disabled = !state.configWritable;
    $("studioRestart").textContent = t("studioRestart");
    $("studioRestart").classList.toggle("hidden", !studio.restartRequired);
    $("studioCommands").classList.toggle("hidden", !studio.configured || !studio.commands);
    $("studioCommandsTitle").textContent = t("studioCommandsTitle");
    $("studioLauncher").classList.toggle("hidden", !studio.commands?.launch);
    $("studioCommandHint").textContent = t(studio.commands?.launch ? "studioCommands" : "studioBuildHint", { bridgeName: studio.label });
    $("studioOutputPath").textContent = t("studioOutput", { path: studio.commands?.extensionDirectory || "" });
    $("studioBuildCommand").textContent = studio.commands?.build || "";
    $("studioLaunchCommand").textContent = studio.commands?.launch || "";
    $("studioBuildCopy").textContent = t("studioBuild");
    $("studioLaunchCopy").textContent = t("studioLaunch");
  }

  function renderAutostart() {
    const auto = state?.autostart;
    const supported = Boolean(auto && auto.supported);
    $("autostartTile").classList.toggle("hidden", !supported);
    if (!supported) return;
    const enabled = Boolean(auto.enabled);
    $("autostartDot").className = "dot " + (enabled ? "ready" : "neutral");
    $("autostartTitle").textContent = t("autostartTitle");
    $("autostartStatusTag").className = "tag " + (enabled ? "ready" : "neutral");
    $("autostartStatusTag").textContent = t(enabled ? "autostartOn" : "autostartOff");
    const btn = $("autostartToggleBtn");
    btn.className = "mini " + (enabled ? "danger-soft" : "primary");
    btn.textContent = t(enabled ? "autostartDisableBtn" : "autostartEnableBtn");
    btn.disabled = !state.configWritable;
    $("autostartHint").textContent = t(enabled ? "autostartHintOn" : "autostartHintOff");
    renderPairSuccessBanner();
  }

  function renderPairSuccessBanner() {
    const banner = $("pairSuccessBanner");
    if (!banner) return;
    banner.classList.toggle("hidden", !pairSuccessDetected);
    if (!pairSuccessDetected) return;
    $("pairSuccessText").textContent = t("pairSuccessText");
    const auto = state?.autostart;
    const showQuickAutostart = Boolean(auto && auto.supported && !auto.enabled && state?.configWritable);
    const btn = $("pairSuccessAutostartBtn");
    btn.classList.toggle("hidden", !showQuickAutostart);
    btn.textContent = t("pairSuccessAutostart");
  }

  function renderUpdateBanner() {
    const banner = $("updateBanner");
    if (!banner) return;
    const textEl = $("updateBannerText");
    const linkEl = $("updateReleaseLink");
    const applyOpenBtn = $("updateApplyOpenBtn");
    const confirmBox = $("updateConfirmBox");

    if (updateAppliedResult) {
      banner.className = "update-banner ok";
      banner.classList.remove("hidden");
      textEl.textContent = t("updateAppliedOk", { tag: updateAppliedResult.tagName || ("v" + (updateAppliedResult.latestVersion || "")) });
      linkEl.classList.add("hidden");
      applyOpenBtn.classList.add("hidden");
      confirmBox.classList.add("hidden");
      return;
    }

    if (!lastUpdateCheck) {
      banner.className = "update-banner hidden";
      banner.classList.add("hidden");
      return;
    }

    if (!lastUpdateCheck.ok) {
      banner.className = "update-banner err";
      banner.classList.remove("hidden");
      textEl.textContent = localizedError({ code: lastUpdateCheck.error, message: lastUpdateCheck.error });
      linkEl.classList.add("hidden");
      applyOpenBtn.classList.add("hidden");
      confirmBox.classList.add("hidden");
      return;
    }

    if (!lastUpdateCheck.updateAvailable) {
      banner.className = "update-banner ok";
      banner.classList.remove("hidden");
      textEl.textContent = t("updateUpToDate", { version: lastUpdateCheck.currentVersion || state?.version || "" });
      linkEl.classList.add("hidden");
      applyOpenBtn.classList.add("hidden");
      confirmBox.classList.add("hidden");
      return;
    }

    const sizeMb = lastUpdateCheck.zipSize
      ? " (~" + (lastUpdateCheck.zipSize / (1024 * 1024)).toFixed(1) + " MB)"
      : "";
    const tag = lastUpdateCheck.tagName || ("v" + (lastUpdateCheck.latestVersion || ""));
    banner.className = "update-banner warn";
    banner.classList.remove("hidden");
    if (lastUpdateCheck.portableInstall) {
      textEl.textContent = t("updateAvailable", { tag, size: sizeMb });
      applyOpenBtn.classList.toggle("hidden", !confirmBox.classList.contains("hidden"));
    } else {
      textEl.textContent = t("updateAvailableGit", { tag });
      applyOpenBtn.classList.add("hidden");
      confirmBox.classList.add("hidden");
    }
    if (lastUpdateCheck.releaseUrl) {
      linkEl.href = lastUpdateCheck.releaseUrl;
      linkEl.textContent = t("updateReleaseNotes");
      linkEl.classList.remove("hidden");
    } else {
      linkEl.classList.add("hidden");
    }
  }

  function syncAdvancedOpsDrawer() {
    const details = $("advancedOpsDetails");
    const meta = $("advancedOpsMeta");
    if (!details || !meta) return;
    const hasPendingTerminal = Boolean(terminalSetup?.requests?.some(r => !r.accepted));
    const hasPairToast = !$("pairToast").classList.contains("hidden");
    const needsAttention = hasPendingTerminal || hasPairToast;
    meta.className = "tag " + (needsAttention ? "warn" : "neutral");
    meta.textContent = t(needsAttention ? "advancedOpsMetaAttention" : "advancedOpsMetaDefault");
    if (needsAttention) details.open = true;
  }

  function renderAdapters() {
    const list = $("adapterList");
    list.textContent = "";
    const items = state.adapters || [];
    if (!items.length) {
      const empty = document.createElement("div");
      empty.className = "adapter-chip";
      empty.textContent = t("noAdapters");
      list.appendChild(empty);
      return;
    }
    for (const item of items) {
      const st = item.status || "not_configured";
      const chip = document.createElement("div");
      chip.className = "adapter-chip";

      const meta = document.createElement("div");
      meta.className = "adapter-meta";

      const dot = document.createElement("span");
      dot.className = "dot " + st;

      const textBox = document.createElement("div");
      textBox.className = "adapter-text";

      const name = document.createElement("span");
      name.className = "adapter-name";
      const rawName = lang === "zh" ? (item.labelZh || item.label || item.id) : (item.labelEn || item.label || item.id);
      name.textContent = (lang === "en" && CJK_RE.test(rawName)) ? String(item.id || "Service").toUpperCase() : rawName;

      const sub = document.createElement("span");
      sub.className = "adapter-sub";
      let rawDetail = lang === "zh" ? (item.detailZh || item.detail || "") : (item.detailEn || item.detail || "");
      if (lang === "en" && CJK_RE.test(rawDetail)) rawDetail = statusLabel(st);
      const desktopState = item.desktopBridge?.state;
      sub.textContent = desktopState ? t("desktopState_" + desktopState) : rawDetail || statusLabel(st);
      sub.title = sub.textContent;

      textBox.append(name, sub);
      meta.append(dot, textBox);

      const tag = document.createElement("span");
      tag.className = "tag " + st;
      tag.textContent = statusLabel(st);

      chip.append(meta, tag);
      if (desktopState === "detached" && state.desktopLauncherSupported) {
        const reconnect = document.createElement("button");
        reconnect.type = "button";
        reconnect.className = "mini primary";
        reconnect.textContent = t("desktopReconnect");
        reconnect.addEventListener("click", () => runDesktopAction("open", reconnect));
        chip.appendChild(reconnect);
      }
      list.appendChild(chip);
    }
  }

  function renderDiagnostics() {
    const box = $("diagBox");
    if (!lastDiag || !Array.isArray(lastDiag.checks)) {
      box.classList.add("hidden");
      return;
    }
    box.classList.remove("hidden");
    box.textContent = "";
    for (const chk of lastDiag.checks) {
      const st = chk.status || "skipped";
      const row = document.createElement("div");
      row.className = "diag-row";

      const left = document.createElement("div");
      left.className = "diag-left";
      const dot = document.createElement("span");
      dot.className = "dot " + st;
      const name = document.createElement("strong");
      name.textContent = lang === "zh" ? (chk.nameZh || chk.name || chk.id) : (chk.nameEn || chk.name || chk.id);
      const summary = document.createElement("span");
      summary.className = "diag-summary";
      let sumText = lang === "zh" ? (chk.summaryZh || chk.summary || "") : (chk.summaryEn || chk.summary || "");
      if (lang === "en" && CJK_RE.test(sumText)) sumText = statusLabel(st);
      summary.textContent = sumText;
      left.append(dot, name, summary);

      const tag = document.createElement("span");
      tag.className = "tag " + st;
      tag.textContent = statusLabel(st);

      row.append(left, tag);
      box.appendChild(row);
    }
  }

  function updateBindToggle() {
    const isLan = selectedBindHost === "0.0.0.0" || selectedBindHost === "::";
    $("bindLanBtn").classList.toggle("active", isLan);
    $("bindLocalBtn").classList.toggle("active", !isLan);
    $("bindNote").textContent = isLan ? t("bindNoteLan") : t("bindNoteLocal");
  }

  function renderDynamicFields() {
    const generalWrap = $("generalFields");
    const advWrap = $("advancedFields");
    const advSec = $("advancedSection");
    generalWrap.textContent = "";
    advWrap.textContent = "";
    let advCount = 0;

    for (const field of state.fields || []) {
      const row = document.createElement("div");
      const label = document.createElement("label");
      label.className = "field-label";
      label.setAttribute("for", "field_" + field.key);
      label.textContent = lang === "zh" ? (field.labelZh || field.key) : (field.labelEn || field.key);

      let input;
      const val = state.config ? state.config[field.key] : undefined;
      if (field.kind === "stringArray") {
        input = document.createElement("textarea");
        input.value = Array.isArray(val) ? val.join("\\n") : "";
      } else {
        input = document.createElement("input");
        input.type = "text";
        input.value = typeof val === "string" ? val : "";
      }
      input.id = "field_" + field.key;
      input.dataset.fieldKey = field.key;
      input.dataset.fieldKind = field.kind;
      input.placeholder = field.placeholder || "";
      input.disabled = !state.configWritable;

      const hint = document.createElement("div");
      hint.className = "field-hint";
      hint.textContent = lang === "zh" ? (field.hintZh || "") : (field.hintEn || "");

      row.append(label, input, hint);
      if (field.section === "advanced") {
        advWrap.appendChild(row);
        advCount += 1;
      } else {
        generalWrap.appendChild(row);
      }
    }
    advSec.classList.toggle("hidden", advCount === 0);
  }

  function renderConfigForm() {
    selectedBindHost = state.config?.host || state.bindHost || "127.0.0.1";
    updateBindToggle();
    $("portInput").value = String(state.config?.port ?? state.port ?? 8899);
    $("portInput").disabled = !state.configWritable;
    $("bindLanBtn").disabled = !state.configWritable;
    $("bindLocalBtn").disabled = !state.configWritable;
    $("saveBtn").disabled = !state.configWritable;
    $("configPathText").textContent = state.configPath || t("notWritable");
    renderDynamicFields();
    const restartBanner = $("restartBanner");
    if (state.restartRequired) {
      restartBanner.textContent = t("restartWarn");
      restartBanner.classList.remove("hidden");
    } else {
      restartBanner.classList.add("hidden");
    }
  }

`;

export const renderAllScript = `  function renderAll() {
    applyStaticText();
    if (!state) return;
    const port = Number(state.port) || 8899;
    gatewayStopped = false;
    stoppedPort = port;
    $("stoppedCard").classList.add("hidden");
    $("stoppedStatusBanner").classList.add("hidden");
    $("liveBadgeText").textContent = "v" + state.version + " · :" + port;
    $("refreshBtn").classList.remove("hidden");
    $("checkUpdateBtn").classList.remove("hidden");
    $("stopGatewayBtn").classList.toggle("hidden", state.canShutdown === false);
    $("moreMenuWrap").classList.remove("hidden");
    $("stopConfirmDesc").textContent = t("stopConfirmDesc", { port });
    $("stoppedSubtitle").textContent = t("stoppedSubtitle", { port });
    $("openDesktopBtn").classList.toggle("hidden", !state.desktopLauncherSupported);
    $("restoreDesktopBtn").classList.toggle("hidden", !state.desktopLauncherSupported);
    $("liveDot").classList.remove("offline");
    renderUnreadIndicators();

    currentAppKey = state.pairing?.appKey || "";
    currentAppKeyMasked = state.pairing?.appKeyMasked || "";
    currentPairUri = state.pairing?.pairUri || "";
    if (!selectedAddress || !(state.addresses || []).some((a) => a.ip === selectedAddress)) {
      selectedAddress = state.pairing?.defaultAddress || state.defaultAddress || "127.0.0.1";
    }
    renderAddressPills();
    $("pairUriText").textContent = currentPairUri;
    $("pairUriText").title = currentPairUri;
    mountSafeSvg($("qrSlot"), state.pairing?.svg || "");
    renderKeyDisplay();
    renderFirewallRow();
    renderTailscaleRow();
    renderPeers();
    renderSshSetup();
    renderTerminalRequests();
    renderStudio();
    renderAutostart();
    renderAdapters();
    renderDiagnostics();
    renderConfigForm();
    renderPairSuccessBanner();
    renderUpdateBanner();
    syncAdvancedOpsDrawer();
    if (fwHistoryOpen) renderFirewallHistoryModal();
  }

`;
