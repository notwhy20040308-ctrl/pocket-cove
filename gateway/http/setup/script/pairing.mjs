export const pairingScript = `  function applyStaticText() {
    document.documentElement.lang = lang === "zh" ? "zh-CN" : "en";
    document.title = t("pageTitle");
    $("skinGlassLbl").textContent = t("skinGlass");
    $("skinPaperLbl").textContent = t("skinPaper");
    applyAppearance();
    $("langBtn").textContent = lang === "zh" ? "EN" : "中";
    $("refreshBtn").title = t("refresh");
    $("refreshBtn").setAttribute("aria-label", t("refresh"));
    $("checkUpdateBtn").title = t("checkUpdate");
    $("checkUpdateBtn").setAttribute("aria-label", t("checkUpdate"));
    $("checkUpdateLbl").textContent = updateBusy ? t("checkingUpdate") : t("checkUpdate");
    $("updateReleaseLink").textContent = t("updateReleaseNotes");
    $("updateApplyOpenBtn").textContent = t("updateApplyOpen");
    $("updateConfirmBtn").textContent = t("updateApplyConfirm");
    $("updateCancelBtn").textContent = t("cancel");
    $("updateDismissBtn").title = t("close");
    $("updateDismissBtn").setAttribute("aria-label", t("close"));
    $("step1Label").textContent = t("step1Label");
    $("step2Label").textContent = t("step2Label");
    $("step3Label").textContent = t("step3Label");
    $("pairSuccessText").textContent = t("pairSuccessText");
    $("pairSuccessAutostartBtn").textContent = t("pairSuccessAutostart");
    $("tsGuideSummary").textContent = t("tsGuideSummary");
    $("tsGuideStep1").textContent = t("tsGuideStep1");
    $("tsGuideStep2").textContent = t("tsGuideStep2");
    $("tsGuideStep3").textContent = t("tsGuideStep3");
    $("advancedOpsTitle").textContent = t("advancedOpsTitle");
    $("stopGatewayBtn").title = t("stopGateway");
    $("stopGatewayBtn").setAttribute("aria-label", t("stopGateway"));
    $("stopGatewayLbl").textContent = t("stopGateway");
    $("stopConfirmTitle").textContent = t("stopConfirmTitle");
    $("stopConfirmDesc").textContent = t("stopConfirmDesc", { port: Number(state?.port) || stoppedPort || 8899 });
    $("stopConfirmBtn").textContent = t("stopConfirmBtn");
    $("stopCancelBtn").textContent = t("cancel");
    $("stoppedTitle").textContent = t("stoppedTitle");
    $("stoppedSubtitle").textContent = t("stoppedSubtitle", { port: stoppedPort || Number(state?.port) || 8899 });
    $("stoppedRestartLabel").textContent = t("stoppedRestartLabel");
    $("stoppedRestartHint").textContent = t("stoppedRestartHint");
    $("recheckGatewayBtn").textContent = t("recheckGateway");
    if (gatewayStopped) {
      $("liveBadgeText").textContent = t("stoppedBadge", { port: stoppedPort || 8899 });
    }
    $("moreMenuBtn").title = t("moreMenu");
    $("moreMenuBtn").setAttribute("aria-label", t("moreMenu"));
    $("openFwHistoryLbl").textContent = t("fwHistoryMenu");
    $("openDesktopBtn").textContent = t("desktopOpen");
    $("restoreDesktopBtn").textContent = t("desktopShortcut");
    $("fwHistoryTitle").textContent = t("fwHistoryTitle");
    $("fwHistorySubtitle").textContent = t("fwHistorySubtitle");
    $("fwHistoryCloseBtn").title = t("close");
    $("fwHistoryCloseBtn").setAttribute("aria-label", t("close"));
    $("fwHistoryRestoreTip").textContent = t("fwHistoryRestoreTip");
    $("fwHistoryLoadMoreBtn").textContent = fwHistoryLoadingMore ? t("fwHistoryLoadingMore") : t("fwHistoryLoadMore");
    $("authTitle").textContent = t("authTitle");
    $("authHint").textContent = t("authHint");
    $("tokenLabel").textContent = t("tokenLabel");
    $("unlockBtn").textContent = t("unlock");
    $("pairTitle").textContent = t("pairTitle");
    $("pairTip").textContent = t("pairTip");
    $("demoText").textContent = t("demoText");
    $("copyUriLbl").textContent = t("copyUri");
    $("keyLabel").textContent = t("keyLabel");
    $("toggleKeyBtn").textContent = keyRevealed ? t("hide") : t("reveal");
    $("copyKeyBtn").textContent = t("copy");
    $("rotateKeyBtn").textContent = t("rotateKey");
    $("rotateConfirmBtn").textContent = t("confirmRotate");
    $("rotateCancelBtn").textContent = t("cancel");
    $("fwAllowCancelBtn").textContent = t("cancel");
    $("fwRemoveCancelBtn").textContent = t("cancel");
    $("fwAllowConfirmBtn").textContent = t("fwAllowConfirmBtn");
    $("fwRemoveConfirmBtn").textContent = t("fwRemoveConfirmBtn");
    $("fwElevationTitle").textContent = t("fwElevationTitle");
    $("fwElevationHint").textContent = t("fwElevationHint");
    $("fwCopyAdminCmdBtn").textContent = t("fwCopyAdminCmd");
    $("healthTitle").textContent = t("healthTitle");
    $("runDiagBtn").textContent = t("runDiag");
    $("cfgTitle").textContent = t("cfgTitle");
    $("bindLabel").textContent = t("bindLabel");
    $("bindLanBtn").textContent = t("bindLan");
    $("bindLocalBtn").textContent = t("bindLocal");
    $("portLabel").textContent = t("portLabel");
    $("advancedSummary").textContent = t("advanced");
    $("saveBtn").textContent = t("save");
  }

  function updateQrCaption() {
    const found = (state?.addresses || []).find((a) => a.ip === selectedAddress);
    if (found) {
      const lbl = lang === "zh" ? (found.labelZh || found.ip) : (found.labelEn || found.ip);
      $("qrCaption").textContent = t("routePrefix") + lbl;
    } else {
      $("qrCaption").textContent = t("routePrefix") + (selectedAddress || "127.0.0.1");
    }
  }

  function renderAddressPills() {
    const wrap = $("addrPills");
    wrap.textContent = "";
    const all = state.addresses || [];
    const primaryList = all.filter((a) => a.primary !== false);
    const extraList = all.filter((a) => a.primary === false);

    // If user selected a secondary address, surface it cleanly in the primary row too
    const visiblePrimary = [...primaryList];
    const activeExtra = extraList.find((a) => a.ip === selectedAddress);
    if (activeExtra) visiblePrimary.push(activeExtra);

    for (const item of visiblePrimary) {
      const btn = document.createElement("button");
      btn.type = "button";
      const active = item.ip === selectedAddress;
      btn.className = "pill" + (active ? " active" : "");
      btn.title = item.url || item.ip;

      const txt = document.createElement("span");
      const shortLbl = lang === "zh" ? (item.shortLabelZh || item.labelZh || item.ip) : (item.shortLabelEn || item.labelEn || item.ip);
      txt.textContent = item.kind === "loopback" ? "127.0.0.1" : shortLbl;
      btn.appendChild(txt);

      if (item.recommended) {
        const rec = document.createElement("span");
        rec.className = "pill-rec";
        rec.textContent = t("recTag");
        btn.appendChild(rec);
      }

      btn.addEventListener("click", () => {
        moreMenuOpen = false;
        void selectAddress(item.ip);
      });
      wrap.appendChild(btn);
    }

    if (extraList.length > 0) {
      const holder = document.createElement("div");
      holder.className = "more-wrap";

      const moreBtn = document.createElement("button");
      moreBtn.type = "button";
      moreBtn.className = "pill" + (moreMenuOpen ? " active" : "");
      moreBtn.textContent = t("moreAddr", { n: extraList.length }) + " ▾";
      moreBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        setHeaderMoreMenu(false);
        moreMenuOpen = !moreMenuOpen;
        renderAddressPills();
      });
      holder.appendChild(moreBtn);

      if (moreMenuOpen) {
        const menu = document.createElement("div");
        menu.className = "more-menu";
        for (const item of extraList) {
          const opt = document.createElement("button");
          opt.type = "button";
          if (item.ip === selectedAddress) opt.classList.add("active");
          const ipSpan = document.createElement("span");
          ipSpan.textContent = item.ip;
          const kindSpan = document.createElement("span");
          kindSpan.className = "more-tag";
          kindSpan.textContent = lang === "zh" ? (item.shortLabelZh || "其他") : (item.shortLabelEn || "Other");
          opt.append(ipSpan, kindSpan);
          opt.addEventListener("click", () => {
            moreMenuOpen = false;
            void selectAddress(item.ip);
          });
          menu.appendChild(opt);
        }
        holder.appendChild(menu);
      }
      wrap.appendChild(holder);
    }

    updateQrCaption();
  }

  async function selectAddress(ip) {
    selectedAddress = ip;
    renderAddressPills();
    try {
      const res = await api("/__agent_pocket/setup/qr?address=" + encodeURIComponent(ip));
      currentPairUri = res.pairUri;
      $("pairUriText").textContent = res.pairUri;
      $("pairUriText").title = res.pairUri;
      mountSafeSvg($("qrSlot"), res.svg);
    } catch (err) {
      showToast($("pairToast"), localizedError(err), "err");
    }
  }

  function renderKeyDisplay() {
    $("appKeyBox").textContent = keyRevealed ? currentAppKey : currentAppKeyMasked;
    $("toggleKeyBtn").textContent = keyRevealed ? t("hide") : t("reveal");
  }

`;

export const tailscaleScript = `  function renderTailscaleRow() {
    const ts = state?.tailscale;
    const tile = $("tsTile");
    if (!ts || !tile) {
      if (tile) tile.classList.add("hidden");
      return;
    }
    tile.classList.remove("hidden");
    $("tsTitle").textContent = t("tsTitle");
    const dot = $("tsDot");
    const tag = $("tsStatusTag");
    const copyBtn = $("tsCopyCmdBtn");
    const dlLink = $("tsDownloadLink");
    const hintSheet = $("tsHintSheet");
    const hintBody = $("tsHintBody");
    const cmdBox = $("tsInstallCmd");

    if (ts.status === "connected") {
      dot.className = "dot ready";
      tag.className = "tag ready";
      tag.textContent = t("tsTagReady", { ip: ts.primaryIp || "100.x" });
      copyBtn.classList.add("hidden");
      dlLink.classList.add("hidden");
      hintSheet.classList.add("hidden");
      cmdBox.classList.add("hidden");
    } else if (ts.status === "installed_offline") {
      dot.className = "dot warn";
      tag.className = "tag warn";
      tag.textContent = t("tsTagOffline");
      copyBtn.classList.add("hidden");
      dlLink.classList.add("hidden");
      hintBody.textContent = t("tsHintOffline");
      cmdBox.classList.add("hidden");
      hintSheet.classList.remove("hidden");
    } else {
      dot.className = "dot neutral";
      tag.className = "tag neutral";
      tag.textContent = t("tsTagMissing");
      copyBtn.textContent = t("tsCopyInstall");
      copyBtn.classList.toggle("hidden", !ts.installCommand);
      dlLink.textContent = t("tsDownload");
      dlLink.href = ts.downloadUrl || "https://tailscale.com/download";
      dlLink.classList.remove("hidden");
      hintBody.textContent = t("tsHintMissing");
      cmdBox.textContent = ts.installCommand || "";
      cmdBox.classList.toggle("hidden", !ts.installCommand);
      hintSheet.classList.remove("hidden");
    }
  }

`;
