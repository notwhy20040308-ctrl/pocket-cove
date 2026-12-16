export const runtimeScript = `  const TOKEN_STORE_KEY = "pocket_cove_setup_token:" + location.origin;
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
  let gatewayStopped = false;
  let stoppedPort = 8899;
  let pairBaselineRequests = null;
  let pairSuccessDetected = false;
  let statusPollTimer = 0;
  let lastUpdateCheck = null;
  let updateAppliedResult = null;
  let updateBusy = false;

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
    if (err?.code === "SHUTDOWN_UNSUPPORTED") return t("errShutdownUnsupported");
    if (err?.code === "AUTOSTART_UNSUPPORTED") return t("errAutostartUnsupported");
    if (err?.code === "UPDATE_PORTABLE_ONLY") return t("errUpdatePortableOnly");
    if (err?.code === "UPDATE_UNSUPPORTED") return t("errUpdateUnsupported");
    if (err?.code === "UPDATE_CHECK_FAILED") return t("errUpdateCheckFailed");
    if (err?.code === "UPDATE_IN_PROGRESS") return t("errUpdateInProgress");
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

`;
