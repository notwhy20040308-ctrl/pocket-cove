import { desktopEntryText } from "../../tools/setup/desktop-entry-text.mjs";

export function renderSetupScript() {
  return `(() => {
  const CJK_RE = /[\\u3400-\\u9fff]/;

  const I18N = {
    zh: {
      pageTitle: "Pocket Cove · 本机配置",
      skinGlass: "玻璃",
      skinPaper: "手账",
      themeToLight: "切换浅色",
      themeToDark: "切换深色",
      refresh: "刷新",
      authTitle: "输入本机配置令牌",
      authHint: "请使用启动终端打印的 #token= 链接，或粘贴 control.json 中的 setupToken。",
      tokenLabel: "配置令牌",
      unlock: "进入配置台",
      authFailed: "令牌无效或已过期",
      pairTitle: "扫码配对手机",
      pairTip: "打开 Pocket Cove App → 点击「扫码配对」直接扫描左侧二维码",
      demoText: "无电脑也可先体验离线演示",
      routePrefix: "线路：",
      recTag: "推荐",
      moreAddr: "+{n}",
      copyUri: "复制配对链接",
      copied: "已复制",
      keyLabel: "App Key",
      reveal: "显示",
      hide: "隐藏",
      copy: "复制",
      rotateKey: "重置",
      confirmRotate: "确认重置",
      cancel: "取消",
      rotatedOk: "密钥已重置并立即生效，请重新扫码",
      fwTitle: "端口 :{port}",
      fwTagAllowed: "已放行",
      fwTagNotAllowed: "需放行入站",
      fwTagUnknown: "状态未知",
      fwTagNotApplicable: "非 Windows",
      scopeLanTag: "0.0.0.0",
      scopeLocalTag: "仅本机",
      fwScopeLan: "当前监听 0.0.0.0:{port}，局域网 / Tailscale 接入均需校验 App Key；本配置页仅限本机访问（127.0.0.1）。",
      fwScopeLocal: "当前仅监听 127.0.0.1:{port}（仅本机或 USB adb reverse）；本配置页仅限本机访问（127.0.0.1）。",
      fwBlockTitle: "检测到可能拦截手机连接的防火墙规则",
      fwBlockNotice: "手机能连上可直接忽略。若连不上，以下规则可能挡住了连接；执行对应命令仅会停用该同名规则（不会删除），随时可恢复。",
      fwBlockCopy: "复制命令",
      fwBlockStepCopy: "核对上面的规则名称，确认不需要保留后，点旁边的「复制命令」。",
      fwBlockStepTerminal: "按 Win 键搜索「命令提示符」，右键选「以管理员身份运行」，在弹窗点「是」。",
      fwBlockStepRun: "在黑色窗口里右键粘贴命令，按回车执行。",
      fwBlockStepCheck: "提示成功后，点右上角刷新图标（↻）或刷新网页，再用手机重试连接。",
      fwAllowOpen: "放行端口",
      fwRemoveOpen: "撤销规则",
      fwAllowConfirmTitle: "放行 TCP 端口 {port} 入站？",
      fwAllowConfirmBody: "仅放行 TCP :{port} 供手机经局域网或 Tailscale 连入；API 仍校验 App Key，本配置页仅限本机访问（127.0.0.1）。",
      fwAllowConfirmBtn: "确认放行",
      fwRemoveConfirmTitle: "撤销端口 {port} 放行规则？",
      fwRemoveConfirmBody: "将删除规则「Pocket Cove Gateway {port}」，撤销后手机可能无法经局域网连入。",
      fwRemoveConfirmBtn: "确认撤销",
      fwWorking: "执行中...",
      fwAllowApplied: "已放行 TCP 端口 {port}",
      fwRemoveApplied: "已撤销端口 {port} 规则",
      fwElevationTitle: "需要管理员权限",
      fwElevationHint: "按 Win 键搜索「命令提示符」，右键选「以管理员身份运行」后执行：",
      fwCopyAdminCmd: "复制命令",
      tsTitle: "Tailscale 异地/5G 组网",
      tsTagReady: "已就绪 · {ip}",
      tsTagOffline: "已安装 · 未连接",
      tsTagMissing: "推荐安装",
      tsHintReady: "已自动作为默认跨网线路并写入配对码，手机在 5G 或公司/家里均可免公网直连。",
      tsHintOffline: "检测到本机已安装 Tailscale 但尚未连接。打开 Tailscale 登录连接后点右上角刷新，即可自动启用。",
      tsHintMissing: "安装 Tailscale（免费个人版）后，手机切 5G 或连接公司电脑均无需路由器映射或云中继，直接稳定直连：",
      tsCopyInstall: "复制安装命令",
      tsDownload: "官网下载",
      healthTitle: "本机服务",
      runDiag: "自检",
      runningDiag: "自检中...",
      stReady: "就绪",
      stNotConfigured: "未配置",
      stIssue: "异常",
      stPass: "正常",
      stWarn: "降级",
      stError: "故障",
      stSkipped: "跳过",
      noAdapters: "未检测到本机服务",
      cfgTitle: "网关设置",
      bindLabel: "监听范围",
      bindLan: "局域网 / Tailscale",
      bindLocal: "仅本机",
      bindNoteLan: "监听 0.0.0.0 · API 校验 App Key · 本配置页仅限本机访问（127.0.0.1）",
      bindNoteLocal: "监听 127.0.0.1 · 仅本机进程或 USB (adb reverse)",
      portLabel: "端口",
      advanced: "高级选项",
      save: "保存配置",
      saving: "保存中...",
      savedOk: "已保存至 gateway.json",
      restartWarn: "已写入磁盘，重启网关后生效",
      notWritable: "只读实例（未绑定配置文件）",
      reqFailed: "请求失败",
      errConfigUnavailable: "当前网关未绑定可写的配置文件",
      errInvalidConfig: "配置项校验未通过",
      errInvalidAddress: "无效的配对地址",
      errConfirmRequired: "请先确认操作",
      errHistoryUnavailable: "防火墙历史库当前不可用",
      moreMenu: "更多",
      ...${JSON.stringify(desktopEntryText.zh)},
      fwHistoryMenu: "防火墙放行历史",
      fwHistoryTitle: "防火墙放行历史",
      fwHistorySubtitle: "记录经本机配置台或手动变更的端口放行与拦截停用，时间以网关首次观察为准。",
      close: "关闭",
      fwHistoryLoading: "正在读取防火墙历史...",
      fwHistoryUnavailable: "防火墙历史库当前不可用，请检查网关状态目录的读写权限后重试。",
      fwHistoryUnobserved: "本次未能读取 Windows 防火墙规则。下方仅展示已有记录，已隐藏恢复命令按钮；恢复访问后重新打开即可刷新。",
      fwHistoryEmpty: "暂无防火墙变更记录。放行端口或调整拦截规则后，记录会自动显示在这里。",
      fwHistoryRestoreTip: "恢复后手机可能暂时断连；按 Win 键搜索「命令提示符」，右键选「以管理员身份运行」，粘贴命令按回车执行即可。",
      fwHistoryKindAllow: "端口放行",
      fwHistoryKindBlock: "拦截规则已停用",
      fwHistoryStateAllowActive: "当前生效",
      fwHistoryStateAllowInactive: "已移除",
      fwHistoryStateBlockActive: "当前停用中",
      fwHistoryStateBlockInactive: "已恢复拦截",
      fwHistoryPortTag: "端口 :{port}",
      fwHistoryCopyRestore: "复制恢复命令",
      fwHistoryLoadMore: "加载更多",
      fwHistoryLoadingMore: "加载中...",
    },
    en: {
      pageTitle: "Pocket Cove · Local Setup",
      skinGlass: "Glass",
      skinPaper: "Paper",
      themeToLight: "Switch to Light",
      themeToDark: "Switch to Dark",
      refresh: "Refresh",
      authTitle: "Unlock Local Setup",
      authHint: "Open the #token= URL printed at startup, or paste setupToken from control.json.",
      tokenLabel: "Setup Token",
      unlock: "Unlock",
      authFailed: "Invalid or expired setup token",
      pairTitle: "Pair Your Phone",
      pairTip: "Open Pocket Cove App → tap Scan to Pair and scan the QR code",
      demoText: "Try Offline Demo without a PC",
      routePrefix: "Route: ",
      recTag: "Rec",
      moreAddr: "+{n}",
      copyUri: "Copy Pair Link",
      copied: "Copied",
      keyLabel: "App Key",
      reveal: "Show",
      hide: "Hide",
      copy: "Copy",
      rotateKey: "Rotate",
      confirmRotate: "Confirm",
      cancel: "Cancel",
      rotatedOk: "Key rotated live. Scan the new QR code.",
      fwTitle: "Port :{port}",
      fwTagAllowed: "Allowed",
      fwTagNotAllowed: "Inbound Closed",
      fwTagUnknown: "Unknown",
      fwTagNotApplicable: "Non-Windows",
      scopeLanTag: "0.0.0.0",
      scopeLocalTag: "Local Only",
      fwScopeLan: "Listening on 0.0.0.0:{port}. LAN & Tailscale require the App Key; this setup page stays local-only (127.0.0.1).",
      fwScopeLocal: "Listening on 127.0.0.1:{port} only (local or USB adb reverse). This setup page stays local-only (127.0.0.1).",
      fwBlockTitle: "Firewall rules may be blocking your phone",
      fwBlockNotice: "Skip this if your phone already connects. Otherwise, the rules below may be blocking access—running the command only disables matching rules (it won't delete them).",
      fwBlockCopy: "Copy command",
      fwBlockStepCopy: "Check the rule name above to make sure you don't need it, then click “Copy command”.",
      fwBlockStepTerminal: "Press the Win key, search for “Command Prompt”, right-click it, choose “Run as administrator”, and click “Yes”.",
      fwBlockStepRun: "Right-click inside the window to paste the command, then press Enter.",
      fwBlockStepCheck: "Once it succeeds, click the refresh icon (↻) at the top right or reload this page, then try connecting again.",
      fwAllowOpen: "Allow Port",
      fwRemoveOpen: "Revoke",
      fwAllowConfirmTitle: "Allow inbound TCP :{port}?",
      fwAllowConfirmBody: "Opens TCP :{port} for LAN/Tailscale pairing only. API requires App Key; this setup page stays local-only (127.0.0.1).",
      fwAllowConfirmBtn: "Allow Port",
      fwRemoveConfirmTitle: "Revoke inbound rule for :{port}?",
      fwRemoveConfirmBody: "Removes 'Pocket Cove Gateway {port}'. Phones on your local network may lose access.",
      fwRemoveConfirmBtn: "Confirm Revoke",
      fwWorking: "Applying...",
      fwAllowApplied: "Inbound TCP :{port} allowed",
      fwRemoveApplied: "Firewall rule removed for :{port}",
      fwElevationTitle: "Admin Privileges Required",
      fwElevationHint: "Press Win, search “Command Prompt”, right-click “Run as administrator”, and run:",
      fwCopyAdminCmd: "Copy Command",
      tsTitle: "Tailscale Mesh (5G / Multi-PC)",
      tsTagReady: "Ready · {ip}",
      tsTagOffline: "Installed · Offline",
      tsTagMissing: "Recommended",
      tsHintReady: "Auto-selected for QR pairing so your phone stays connected across Wi-Fi, 5G, and office PCs with zero port forwarding.",
      tsHintOffline: "Tailscale is installed on this PC but not connected. Launch Tailscale, sign in, and click Refresh to enable it automatically.",
      tsHintMissing: "Install Tailscale (free personal tier) for seamless 5G and multi-PC connections with no router setup or cloud relay:",
      tsCopyInstall: "Copy Install Cmd",
      tsDownload: "Download",
      healthTitle: "Local Services",
      runDiag: "Diagnose",
      runningDiag: "Checking...",
      stReady: "Ready",
      stNotConfigured: "Inactive",
      stIssue: "Issue",
      stPass: "Pass",
      stWarn: "Degraded",
      stError: "Broken",
      stSkipped: "Skipped",
      noAdapters: "No local services reported",
      cfgTitle: "Gateway Settings",
      bindLabel: "Bind Mode",
      bindLan: "LAN / Tailscale",
      bindLocal: "Localhost Only",
      bindNoteLan: "0.0.0.0 · 256-bit App Key required · /setup locked to 127.0.0.1",
      bindNoteLocal: "127.0.0.1 · Local processes or USB adb reverse only",
      portLabel: "Port",
      advanced: "Advanced",
      save: "Save",
      saving: "Saving...",
      savedOk: "Saved to gateway.json",
      restartWarn: "Saved to disk. Restart gateway to apply.",
      notWritable: "Read-only instance (no config file)",
      reqFailed: "Request failed",
      errConfigUnavailable: "No writable gateway.json attached",
      errInvalidConfig: "Invalid configuration value",
      errInvalidAddress: "Invalid pairing address",
      errConfirmRequired: "Confirmation required",
      errHistoryUnavailable: "Firewall history storage is unavailable",
      moreMenu: "More",
      ...${JSON.stringify(desktopEntryText.en)},
      fwHistoryMenu: "Firewall History",
      fwHistoryTitle: "Firewall History",
      fwHistorySubtitle: "Tracks port permits and disabled block rules observed by this gateway, ordered newest first.",
      close: "Close",
      fwHistoryLoading: "Loading firewall history...",
      fwHistoryUnavailable: "Firewall history storage is currently unavailable. Check write permissions for the gateway state directory and try again.",
      fwHistoryUnobserved: "Could not read Windows Firewall rules this time. Saved entries are shown below without restore commands until firewall access is available again.",
      fwHistoryEmpty: "No firewall changes recorded yet. Port permits and disabled block rules will appear here automatically.",
      fwHistoryRestoreTip: "Your phone may disconnect briefly after restoring a rule. Press Win, search “Command Prompt”, right-click “Run as administrator”, paste the command, and press Enter.",
      fwHistoryKindAllow: "Port Allow",
      fwHistoryKindBlock: "Block Rule Disabled",
      fwHistoryStateAllowActive: "Active",
      fwHistoryStateAllowInactive: "Removed",
      fwHistoryStateBlockActive: "Disabled",
      fwHistoryStateBlockInactive: "Restored",
      fwHistoryPortTag: "Port :{port}",
      fwHistoryCopyRestore: "Copy restore command",
      fwHistoryLoadMore: "Load more",
      fwHistoryLoadingMore: "Loading...",
    },
  };

  const TOKEN_STORE_KEY = "pocket_cove_setup_token:" + location.origin;
  const LANG_STORE_KEY = "pocket_cove_setup_lang";
  const SKIN_STORE_KEY = "pocket_cove_setup_skin";
  const THEME_STORE_KEY = "pocket_cove_setup_theme";

  let lang = localStorage.getItem(LANG_STORE_KEY) || (navigator.language.toLowerCase().startsWith("zh") ? "zh" : "en");
  if (lang !== "zh" && lang !== "en") lang = "en";
  let skin = localStorage.getItem(SKIN_STORE_KEY) || "glass";
  if (skin !== "glass" && skin !== "paper") skin = "glass";
  const systemLight = typeof matchMedia === "function" && matchMedia("(prefers-color-scheme: light)").matches;
  let theme = localStorage.getItem(THEME_STORE_KEY) || (systemLight ? "light" : "dark");
  if (theme !== "light" && theme !== "dark") theme = "dark";

  let token = "";
  let state = null;
  let selectedAddress = "";
  let currentPairUri = "";
  let currentAppKey = "";
  let currentAppKeyMasked = "";
  let keyRevealed = false;
  let selectedBindHost = "127.0.0.1";
  let lastDiag = null;
  let lastElevationCommand = "";
  let moreMenuOpen = false;
  let headerMoreOpen = false;
  let fwInfoOpen = false;
  let fwHistoryOpen = false;
  let fwHistoryLoading = false;
  let fwHistoryLoadingMore = false;
  let fwHistoryError = "";
  let fwHistoryUnavailable = false;
  let fwHistoryObserved = true;
  let fwHistoryEntries = [];
  let fwHistoryNextBefore = null;
  let fwHistoryReqSeq = 0;

  const $ = (id) => document.getElementById(id);
  const t = (key, vars) => {
    let text = (I18N[lang] || I18N.en)[key] || key;
    if (vars) {
      for (const [k, v] of Object.entries(vars)) {
        text = text.replaceAll("{" + k + "}", String(v));
      }
    }
    return text;
  };

  function localizedError(err) {
    if (err?.code === "LOCAL_SETUP_AUTH_REQUIRED") return t("authFailed");
    if (err?.code === "CONFIG_PATH_UNAVAILABLE") return t("errConfigUnavailable");
    if (err?.code === "INVALID_CONFIG") return t("errInvalidConfig");
    if (err?.code === "INVALID_ADDRESS") return t("errInvalidAddress");
    if (err?.code === "CONFIRMATION_REQUIRED") return t("errConfirmRequired");
    if (err?.code === "HISTORY_UNAVAILABLE") return t("errHistoryUnavailable");
    const msg = err?.message || "";
    if (!msg || (lang === "en" && CJK_RE.test(msg))) return t("reqFailed");
    return msg;
  }

  function applyAppearance() {
    document.documentElement.setAttribute("data-skin", skin);
    document.documentElement.setAttribute("data-theme", theme);
    const fav = $("faviconLink");
    if (fav) {
      const activeImg = document.querySelector(theme === "dark" ? ".brand-icon-night" : ".brand-icon-day");
      const href = activeImg && activeImg.getAttribute("src");
      if (href) fav.setAttribute("href", href);
    }
    $("skinGlassBtn").classList.toggle("active", skin === "glass");
    $("skinPaperBtn").classList.toggle("active", skin === "paper");
    const themeBtn = $("themeBtn");
    themeBtn.title = theme === "dark" ? t("themeToLight") : t("themeToDark");
    themeBtn.setAttribute("aria-label", themeBtn.title);
    themeBtn.textContent = "";
    const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
    svg.setAttribute("viewBox", "0 0 16 16");
    svg.setAttribute("fill", "none");
    svg.setAttribute("stroke", "currentColor");
    svg.setAttribute("stroke-width", "1.6");
    svg.setAttribute("stroke-linecap", "round");
    svg.setAttribute("stroke-linejoin", "round");
    if (theme === "dark") {
      const c = document.createElementNS("http://www.w3.org/2000/svg", "circle");
      c.setAttribute("cx", "8"); c.setAttribute("cy", "8"); c.setAttribute("r", "3");
      const p = document.createElementNS("http://www.w3.org/2000/svg", "path");
      p.setAttribute("d", "M8 1.5v1.6M8 12.9v1.6M1.5 8h1.6M12.9 8h1.6M3.4 3.4l1.1 1.1M11.5 11.5l1.1 1.1M12.6 3.4l-1.1 1.1M4.5 11.5l-1.1 1.1");
      svg.append(c, p);
    } else {
      const p = document.createElementNS("http://www.w3.org/2000/svg", "path");
      p.setAttribute("d", "M13.2 9.9A5.5 5.5 0 0 1 6.1 2.8a5.5 5.5 0 1 0 7.1 7.1z");
      svg.appendChild(p);
    }
    themeBtn.appendChild(svg);
  }

  function extractHashParams() {
    const rawHash = location.hash || "";
    if (!rawHash.startsWith("#")) return "";
    const params = new URLSearchParams(rawHash.slice(1));
    const foundToken = (params.get("token") || "").trim();
    const hSkin = params.get("skin");
    const hTheme = params.get("theme");
    const hLang = params.get("lang");
    if (hSkin === "glass" || hSkin === "paper") skin = hSkin;
    if (hTheme === "light" || hTheme === "dark") theme = hTheme;
    if (hLang === "zh" || hLang === "en") lang = hLang;
    if (foundToken || hSkin || hTheme || hLang) {
      history.replaceState(null, "", location.pathname + location.search);
    }
    return foundToken;
  }

  function loadStoredToken() {
    const fromHash = extractHashParams();
    if (fromHash) {
      sessionStorage.setItem(TOKEN_STORE_KEY, fromHash);
      return fromHash;
    }
    return (sessionStorage.getItem(TOKEN_STORE_KEY) || "").trim();
  }

  async function api(path, opts = {}) {
    const headers = { ...(opts.headers || {}), "X-Pocket-Setup-Token": token };
    if (opts.body !== undefined) headers["Content-Type"] = "application/json";
    const res = await fetch(path, {
      method: opts.method || "GET",
      headers,
      body: opts.body !== undefined ? JSON.stringify(opts.body) : undefined,
      credentials: "same-origin",
    });
    const data = await res.json().catch(() => ({ ok: false, message: t("reqFailed") }));
    if (!res.ok) {
      const err = new Error(data.message || t("reqFailed"));
      err.status = res.status;
      err.code = data.code || data.error;
      throw err;
    }
    return data;
  }

  function mountSafeSvg(container, svgMarkup) {
    container.textContent = "";
    if (!svgMarkup) return;
    const doc = new DOMParser().parseFromString(svgMarkup, "image/svg+xml");
    const root = doc.documentElement;
    if (!root || root.tagName.toLowerCase() !== "svg") return;
    const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
    for (const attr of ["viewBox", "shape-rendering", "role", "aria-label"]) {
      const val = root.getAttribute(attr);
      if (val) svg.setAttribute(attr, val);
    }
    for (const child of root.children) {
      const tag = child.tagName.toLowerCase();
      if (tag !== "rect" && tag !== "path") continue;
      const el = document.createElementNS("http://www.w3.org/2000/svg", tag);
      for (const attr of ["width", "height", "x", "y", "fill", "d"]) {
        const val = child.getAttribute(attr);
        if (val !== null) el.setAttribute(attr, val);
      }
      svg.appendChild(el);
    }
    container.appendChild(svg);
  }

  async function copyText(text, labelEl) {
    if (!text) return;
    try {
      await navigator.clipboard.writeText(text);
    } catch {
      const area = document.createElement("textarea");
      area.value = text;
      area.style.position = "fixed";
      area.style.opacity = "0";
      document.body.appendChild(area);
      area.select();
      document.execCommand("copy");
      area.remove();
    }
    if (labelEl) {
      const orig = labelEl.dataset.copyOrig || labelEl.textContent;
      labelEl.dataset.copyOrig = orig;
      if (labelEl._copyTimer) clearTimeout(labelEl._copyTimer);
      labelEl.textContent = t("copied");
      labelEl._copyTimer = setTimeout(() => {
        labelEl.textContent = orig;
        delete labelEl.dataset.copyOrig;
        labelEl._copyTimer = 0;
      }, 1200);
    }
  }

  function showToast(el, message, tone = "ok") {
    el.className = "banner " + tone;
    el.textContent = message;
    el.classList.remove("hidden");
  }

  function applyStaticText() {
    document.documentElement.lang = lang === "zh" ? "zh-CN" : "en";
    document.title = t("pageTitle");
    $("skinGlassLbl").textContent = t("skinGlass");
    $("skinPaperLbl").textContent = t("skinPaper");
    applyAppearance();
    $("langBtn").textContent = lang === "zh" ? "EN" : "中";
    $("refreshBtn").title = t("refresh");
    $("refreshBtn").setAttribute("aria-label", t("refresh"));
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

  function renderFirewallRow() {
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

  function statusLabel(code) {
    if (code === "ready") return t("stReady");
    if (code === "not_configured") return t("stNotConfigured");
    if (code === "issue") return t("stIssue");
    if (code === "pass") return t("stPass");
    if (code === "warn") return t("stWarn");
    if (code === "error") return t("stError");
    return t("stSkipped");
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
      sub.textContent = rawDetail || statusLabel(st);
      sub.title = sub.textContent;

      textBox.append(name, sub);
      meta.append(dot, textBox);

      const tag = document.createElement("span");
      tag.className = "tag " + st;
      tag.textContent = statusLabel(st);

      chip.append(meta, tag);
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

  function setHeaderMoreMenu(open) {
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

  function renderTailscaleRow() {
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

  function renderAll() {
    applyStaticText();
    if (!state) return;
    const port = Number(state.port) || 8899;
    $("liveBadgeText").textContent = "v" + state.version + " · :" + port;
    $("refreshBtn").classList.remove("hidden");
    $("moreMenuWrap").classList.remove("hidden");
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
    renderAdapters();
    renderDiagnostics();
    renderConfigForm();
    if (fwHistoryOpen) renderFirewallHistoryModal();
  }

  async function submitFirewallAction(action) {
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

  async function loadState() {
    if (!token) {
      $("authCard").classList.remove("hidden");
      $("appMain").classList.add("hidden");
      $("refreshBtn").classList.add("hidden");
      $("moreMenuWrap").classList.add("hidden");
      setHeaderMoreMenu(false);
      closeFwHistoryModal();
      applyStaticText();
      return;
    }
    try {
      state = await api("/__agent_pocket/setup/state");
      $("authCard").classList.add("hidden");
      $("authErr").classList.add("hidden");
      $("appMain").classList.remove("hidden");
      renderAll();
    } catch (err) {
      if (err.status === 401) {
        sessionStorage.removeItem(TOKEN_STORE_KEY);
        token = "";
        $("appMain").classList.add("hidden");
        $("refreshBtn").classList.add("hidden");
        $("moreMenuWrap").classList.add("hidden");
        setHeaderMoreMenu(false);
        closeFwHistoryModal();
        $("authCard").classList.remove("hidden");
        showToast($("authErr"), t("authFailed"), "err");
        applyStaticText();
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
  async function runDesktopAction(action) {
    const buttons = [$("openDesktopBtn"), $("restoreDesktopBtn")];
    if (buttons.some(button => button.disabled)) return;
    for (const button of buttons) button.disabled = true;
    setHeaderMoreMenu(false);
    $("moreMenuBtn").focus();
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
  $("refreshBtn").addEventListener("click", () => {
    void loadState();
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
    } catch (err) {
      showToast($("pairToast"), localizedError(err), "err");
    } finally {
      $("rotateConfirmBtn").disabled = false;
      $("rotateConfirmBox").classList.add("hidden");
      $("rotateKeyBtn").classList.remove("hidden");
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
})();`;
}
