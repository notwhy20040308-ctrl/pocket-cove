export const firewallStatusScript = `  function renderFirewallRow() {
    const port = Number(state.port) || 8899;
    const isLan = state.bindHost === "0.0.0.0" || state.bindHost === "::";
    $("fwTitle").textContent = t("fwTitle", { port });

    const scopeTag = $("scopeTag");
    scopeTag.className = "tag " + (isLan ? "ok" : "neutral");
    scopeTag.textContent = isLan ? t("scopeLanTag") : t("scopeLocalTag");
    $("fwScopeNote").textContent = isLan ? t("fwScopeLan", { port }) : t("fwScopeLocal", { port });

    const fw = state.firewall;
    const fwDot = $("fwDot");
    const fwTag = $("fwStatusTag");
    const allowBtn = $("fwAllowOpenBtn");
    const removeBtn = $("fwRemoveOpenBtn");
    const blockNotice = $("fwBlockNotice");

    allowBtn.textContent = t("fwAllowOpen");
    removeBtn.textContent = t("fwRemoveOpen");
    $("fwAllowConfirmTitle").textContent = t("fwAllowConfirmTitle", { port });
    $("fwAllowConfirmBody").textContent = t("fwAllowConfirmBody", { port });
    $("fwRemoveConfirmTitle").textContent = t("fwRemoveConfirmTitle", { port });
    $("fwRemoveConfirmBody").textContent = t("fwRemoveConfirmBody", { port });

    const fallbackAllowCmd = 'netsh advfirewall firewall add rule name="Pocket Cove Gateway ' + port + '" dir=in action=allow protocol=TCP localport=' + port;
    const fallbackRemoveCmd = 'netsh advfirewall firewall delete rule name="Pocket Cove Gateway ' + port + '"';
    const allowCmd = (fw && fw.command) || fallbackAllowCmd;
    const removeCmd = (fw && fw.removeCommand) || fallbackRemoveCmd;
    $("fwAllowCmdPreview").textContent = allowCmd;
    $("fwRemoveCmdPreview").textContent = removeCmd;

    const infoCmd = $("fwInfoCmd");
    if (fw && fw.supported !== false) {
      infoCmd.textContent = fw.managedRulePresent ? removeCmd : allowCmd;
      infoCmd.classList.remove("hidden");
    } else {
      infoCmd.classList.add("hidden");
    }
    $("fwInfoDrawer").classList.toggle("hidden", !fwInfoOpen);

    if (!fw || fw.supported === false) {
      fwDot.className = "dot neutral";
      fwTag.className = "tag neutral";
      fwTag.textContent = t("fwTagNotApplicable");
      allowBtn.classList.add("hidden");
      removeBtn.classList.add("hidden");
      blockNotice.classList.add("hidden");
      $("fwAllowConfirmPanel").classList.add("hidden");
      $("fwRemoveConfirmPanel").classList.add("hidden");
      $("fwElevationBox").classList.add("hidden");
      return;
    }

    if (fw.portAllowed) {
      fwDot.className = "dot ok";
      fwTag.className = "tag ok";
      fwTag.textContent = t("fwTagAllowed");
    } else if (fw.status === "unknown") {
      fwDot.className = "dot neutral";
      fwTag.className = "tag neutral";
      fwTag.textContent = t("fwTagUnknown");
    } else {
      fwDot.className = "dot warn";
      fwTag.className = "tag warn";
      fwTag.textContent = t("fwTagNotAllowed");
    }

    const blockingRules = Array.isArray(fw.blockingRules) ? fw.blockingRules : [];
    if (blockingRules.length > 0) {
      blockNotice.textContent = "";
      const titleEl = document.createElement("div");
      titleEl.className = "fw-block-title";
      titleEl.textContent = t("fwBlockTitle");
      const descEl = document.createElement("p");
      descEl.className = "fw-block-desc";
      descEl.textContent = t("fwBlockNotice");
      blockNotice.append(titleEl, descEl);

      const list = document.createElement("div");
      list.className = "fw-block-list";
      for (const rule of blockingRules) {
        const item = document.createElement("div");
        item.className = "fw-block-item";

        const nameEl = document.createElement("div");
        nameEl.className = "fw-block-rule-name";
        nameEl.textContent = rule.name || "";
        item.appendChild(nameEl);

        if (rule.disableCommand) {
          const cmdRow = document.createElement("div");
          cmdRow.className = "fw-block-cmd-row";
          const codeEl = document.createElement("div");
          codeEl.className = "mono-code";
          codeEl.textContent = rule.disableCommand;
          const copyBtn = document.createElement("button");
          copyBtn.type = "button";
          copyBtn.className = "mini fw-block-copy-btn";
          copyBtn.textContent = t("fwBlockCopy");
          copyBtn.addEventListener("click", () => void copyText(rule.disableCommand, copyBtn));
          cmdRow.append(codeEl, copyBtn);
          item.appendChild(cmdRow);
        }
        list.appendChild(item);
      }
      blockNotice.appendChild(list);

      if (blockingRules.some(rule => rule.disableCommand)) {
        const steps = document.createElement("ol");
        steps.className = "fw-block-hint";
        for (const key of ["fwBlockStepCopy", "fwBlockStepTerminal", "fwBlockStepRun", "fwBlockStepCheck"]) {
          const step = document.createElement("li");
          step.textContent = t(key);
          steps.appendChild(step);
        }
        blockNotice.appendChild(steps);
      }
      blockNotice.classList.remove("hidden");
    } else {
      blockNotice.textContent = "";
      blockNotice.classList.add("hidden");
    }

    allowBtn.classList.toggle("hidden", Boolean(fw.managedRulePresent));
    removeBtn.classList.toggle("hidden", !fw.managedRulePresent);

    if (lastElevationCommand) {
      $("fwElevationCmd").textContent = lastElevationCommand;
      $("fwElevationBox").classList.remove("hidden");
    }
  }

`;

export const firewallHistoryScript = `  function setHeaderMoreMenu(open) {
    headerMoreOpen = Boolean(open);
    $("moreMenuDropdown").classList.toggle("hidden", !headerMoreOpen);
    $("moreMenuBtn").setAttribute("aria-expanded", headerMoreOpen ? "true" : "false");
  }

  function renderUnreadIndicators() {
    const hasUnread = Boolean(state && state.firewallHistory && state.firewallHistory.hasUnread === true);
    $("moreUnreadDot").classList.toggle("hidden", !hasUnread);
    $("fwHistoryMenuDot").classList.toggle("hidden", !hasUnread);
  }

  function formatObservedAt(iso) {
    if (typeof iso !== "string" || !iso) return "";
    const date = new Date(iso);
    if (Number.isNaN(date.getTime())) return iso;
    try {
      return new Intl.DateTimeFormat(lang === "zh" ? "zh-CN" : "en-US", {
        year: "numeric",
        month: "2-digit",
        day: "2-digit",
        hour: "2-digit",
        minute: "2-digit",
        second: "2-digit",
        hour12: false,
      }).format(date);
    } catch {
      return date.toLocaleString();
    }
  }

  function renderFirewallHistoryModal() {
    const loadingEl = $("fwHistoryLoading");
    const errEl = $("fwHistoryError");
    const emptyEl = $("fwHistoryEmpty");
    const listEl = $("fwHistoryList");
    const noticeEl = $("fwHistoryNotice");
    const tipEl = $("fwHistoryRestoreTip");
    const bannerSlot = $("fwHistoryBannerSlot");
    const footEl = $("fwHistoryFoot");
    const loadMoreBtn = $("fwHistoryLoadMoreBtn");

    loadingEl.textContent = t("fwHistoryLoading");
    tipEl.textContent = t("fwHistoryRestoreTip");
    loadMoreBtn.disabled = fwHistoryLoadingMore;
    loadMoreBtn.textContent = fwHistoryLoadingMore ? t("fwHistoryLoadingMore") : t("fwHistoryLoadMore");

    if (fwHistoryLoading) {
      bannerSlot.classList.add("hidden");
      noticeEl.classList.add("hidden");
      tipEl.classList.add("hidden");
      loadingEl.classList.remove("hidden");
      errEl.classList.add("hidden");
      emptyEl.classList.add("hidden");
      listEl.classList.add("hidden");
      footEl.classList.add("hidden");
      return;
    }

    loadingEl.classList.add("hidden");

    if (fwHistoryUnavailable) {
      bannerSlot.classList.add("hidden");
      noticeEl.classList.add("hidden");
      tipEl.classList.add("hidden");
      errEl.classList.add("hidden");
      emptyEl.textContent = t("fwHistoryUnavailable");
      emptyEl.classList.remove("hidden");
      listEl.textContent = "";
      listEl.classList.add("hidden");
      footEl.classList.add("hidden");
      return;
    }

    if (fwHistoryError) {
      bannerSlot.classList.add("hidden");
      noticeEl.classList.add("hidden");
      tipEl.classList.add("hidden");
      errEl.textContent = fwHistoryError;
      errEl.classList.remove("hidden");
      emptyEl.classList.add("hidden");
      listEl.textContent = "";
      listEl.classList.add("hidden");
      footEl.classList.add("hidden");
      return;
    }

    errEl.classList.add("hidden");

    const showUnobserved = fwHistoryObserved === false;
    if (showUnobserved) {
      noticeEl.textContent = t("fwHistoryUnobserved");
      noticeEl.classList.remove("hidden");
    } else {
      noticeEl.classList.add("hidden");
    }

    const hasRestorable = fwHistoryEntries.some(
      (entry) => typeof entry.restoreCommand === "string" && entry.restoreCommand.trim().length > 0,
    );
    tipEl.classList.toggle("hidden", !hasRestorable);
    bannerSlot.classList.toggle("hidden", !showUnobserved && !hasRestorable);

    listEl.textContent = "";
    if (!fwHistoryEntries.length) {
      emptyEl.textContent = t("fwHistoryEmpty");
      emptyEl.classList.remove("hidden");
      listEl.classList.add("hidden");
      footEl.classList.add("hidden");
      return;
    }

    emptyEl.classList.add("hidden");
    for (const entry of fwHistoryEntries) {
      const card = document.createElement("article");
      card.className = "fw-hist-item";

      const top = document.createElement("div");
      top.className = "fw-hist-top";

      const badges = document.createElement("div");
      badges.className = "fw-hist-badges";

      const kindEl = document.createElement("span");
      kindEl.className = "fw-hist-kind";
      const stateTag = document.createElement("span");
      if (entry.kind === "allow") {
        kindEl.textContent = t("fwHistoryKindAllow");
        stateTag.className = "tag " + (entry.active ? "ok" : "neutral");
        stateTag.textContent = entry.active ? t("fwHistoryStateAllowActive") : t("fwHistoryStateAllowInactive");
      } else if (entry.kind === "block") {
        kindEl.textContent = t("fwHistoryKindBlock");
        stateTag.className = "tag " + (entry.active ? "warn" : "neutral");
        stateTag.textContent = entry.active ? t("fwHistoryStateBlockActive") : t("fwHistoryStateBlockInactive");
      } else {
        kindEl.textContent = String(entry.kind || "");
        stateTag.className = "tag neutral";
        stateTag.textContent = entry.active ? t("fwHistoryStateAllowActive") : t("fwHistoryStateAllowInactive");
      }
      badges.append(kindEl, stateTag);

      if (Number.isInteger(entry.port) && entry.port > 0) {
        const portEl = document.createElement("span");
        portEl.className = "fw-hist-port";
        portEl.textContent = t("fwHistoryPortTag", { port: entry.port });
        badges.appendChild(portEl);
      }

      const timeEl = document.createElement("span");
      timeEl.className = "fw-hist-time";
      timeEl.textContent = formatObservedAt(entry.observedAt);
      if (typeof entry.observedAt === "string" && entry.observedAt) {
        timeEl.title = entry.observedAt;
      }

      top.append(badges, timeEl);
      card.appendChild(top);

      const nameEl = document.createElement("div");
      nameEl.className = "fw-hist-name";
      nameEl.textContent = typeof entry.name === "string" ? entry.name : "";
      card.appendChild(nameEl);

      if (typeof entry.restoreCommand === "string" && entry.restoreCommand.trim().length > 0) {
        const cmdRow = document.createElement("div");
        cmdRow.className = "fw-hist-cmd-row";

        const codeEl = document.createElement("div");
        codeEl.className = "mono-code";
        codeEl.textContent = entry.restoreCommand;

        const copyBtn = document.createElement("button");
        copyBtn.type = "button";
        copyBtn.className = "mini fw-hist-copy-btn";
        copyBtn.textContent = t("fwHistoryCopyRestore");
        copyBtn.addEventListener("click", () => void copyText(entry.restoreCommand, copyBtn));

        cmdRow.append(codeEl, copyBtn);
        card.appendChild(cmdRow);
      }

      listEl.appendChild(card);
    }

    listEl.classList.remove("hidden");
    footEl.classList.toggle("hidden", fwHistoryNextBefore === null || fwHistoryNextBefore === undefined);
  }

  async function markFirewallHistorySeen(revision) {
    if (!Number.isInteger(revision) || revision < 0) return;
    try {
      const seenRes = await api("/__agent_pocket/setup/firewall/history/seen", {
        method: "POST",
        body: { revision },
      });
      if (state) {
        state.firewallHistory = {
          ...(state.firewallHistory || {}),
          available: seenRes.available !== false,
          revision: seenRes.revision ?? revision,
          seenRevision: seenRes.seenRevision ?? revision,
          hasUnread: seenRes.hasUnread === true,
        };
      }
      renderUnreadIndicators();
    } catch {
      /* keep badge state unchanged if acknowledgement fails */
    }
  }

  function closeFwHistoryModal({ restoreFocus = false } = {}) {
    if (!fwHistoryOpen) return;
    fwHistoryOpen = false;
    fwHistoryReqSeq += 1;
    fwHistoryLoading = false;
    fwHistoryLoadingMore = false;
    $("fwHistoryModal").classList.add("hidden");
    document.body.style.overflow = "";
    if (restoreFocus && !$("moreMenuWrap").classList.contains("hidden")) {
      $("moreMenuBtn").focus();
    }
  }

  async function fetchFirewallHistoryPage({ before = null, append = false } = {}) {
    if (append) {
      if (fwHistoryLoadingMore || fwHistoryLoading || before == null) return;
      fwHistoryLoadingMore = true;
      renderFirewallHistoryModal();
    } else {
      fwHistoryLoading = true;
      fwHistoryLoadingMore = false;
      fwHistoryError = "";
      fwHistoryUnavailable = false;
      fwHistoryObserved = true;
      fwHistoryEntries = [];
      fwHistoryNextBefore = null;
      renderFirewallHistoryModal();
    }

    const reqSeq = ++fwHistoryReqSeq;
    const url = before != null
      ? "/__agent_pocket/setup/firewall/history?before=" + encodeURIComponent(before)
      : "/__agent_pocket/setup/firewall/history";

    try {
      const data = await api(url);
      if (!fwHistoryOpen || reqSeq !== fwHistoryReqSeq) return;

      fwHistoryLoading = false;
      fwHistoryLoadingMore = false;

      if (data.available === false) {
        fwHistoryUnavailable = true;
        fwHistoryError = "";
        renderFirewallHistoryModal();
        return;
      }

      fwHistoryUnavailable = false;
      fwHistoryError = "";
      fwHistoryObserved = data.observed !== false;
      const incoming = Array.isArray(data.entries) ? data.entries : [];
      if (append) {
        const seenIds = new Set(fwHistoryEntries.map((item) => item.id));
        for (const item of incoming) {
          if (!seenIds.has(item.id)) {
            fwHistoryEntries.push(item);
            seenIds.add(item.id);
          }
        }
      } else {
        fwHistoryEntries = incoming;
      }
      fwHistoryNextBefore = data.nextBefore ?? null;

      if (state) {
        state.firewallHistory = {
          ...(state.firewallHistory || {}),
          available: true,
          observed: fwHistoryObserved,
          revision: data.revision ?? state.firewallHistory?.revision,
          seenRevision: data.seenRevision ?? state.firewallHistory?.seenRevision,
          hasUnread: Boolean(data.hasUnread),
        };
        renderUnreadIndicators();
      }

      renderFirewallHistoryModal();

      if (fwHistoryOpen && reqSeq === fwHistoryReqSeq && data.hasUnread === true && Number.isInteger(data.revision)) {
        void markFirewallHistorySeen(data.revision);
      }
    } catch (err) {
      if (!fwHistoryOpen || reqSeq !== fwHistoryReqSeq) return;
      fwHistoryLoading = false;
      fwHistoryLoadingMore = false;
      if (err.status === 401) {
        closeFwHistoryModal();
        sessionStorage.removeItem(TOKEN_STORE_KEY);
        token = "";
        $("appMain").classList.add("hidden");
        $("refreshBtn").classList.add("hidden");
        $("moreMenuWrap").classList.add("hidden");
        setHeaderMoreMenu(false);
        $("authCard").classList.remove("hidden");
        showToast($("authErr"), t("authFailed"), "err");
        applyStaticText();
        return;
      }
      if (err.code === "HISTORY_UNAVAILABLE") {
        fwHistoryUnavailable = true;
        fwHistoryError = "";
      } else if (!append) {
        fwHistoryError = localizedError(err);
      }
      renderFirewallHistoryModal();
    }
  }

  function openFwHistoryModal() {
    setHeaderMoreMenu(false);
    if (moreMenuOpen) {
      moreMenuOpen = false;
      if (state) renderAddressPills();
    }
    fwHistoryOpen = true;
    $("fwHistoryModal").classList.remove("hidden");
    document.body.style.overflow = "hidden";
    void fetchFirewallHistoryPage({ append: false });
  }

`;
