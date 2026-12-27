// AgentPocket HTML Report Mobile Enhancer (Zero-network offline sandbox asset)
// Provides: reading progress bar, scrollable wide-table wrapper, auto-detected TOC drawer,
// and fullscreen pan/pinch-zoom/90-deg rotate lightbox for Mermaid & inline SVG diagrams.
(function () {
  if (window.__pocketReportEnhancerInit) return;
  window.__pocketReportEnhancerInit = true;

  const isDark = document.documentElement.getAttribute("data-pocket-theme") === "dark";
  const viewportMode = document.documentElement.getAttribute("data-pocket-viewport") || "mobile";

  // Route same-origin image window.open() fallbacks (e.g. after requestFullscreen rejection in WebView)
  // through top-level navigation so the Android sandbox opens the native zoomable Lightbox without leaving the page.
  const origWindowOpen = typeof window.open === "function" ? window.open.bind(window) : null;
  window.open = function (url) {
    if (typeof url === "string" && url.trim()) {
      try {
        const resolved = new URL(url, location.href);
        if (resolved.origin === location.origin && /\.(?:png|jpe?g|webp|gif|bmp)$/i.test(resolved.pathname)) {
          location.assign(resolved.href);
          return null;
        }
      } catch (_) {}
    }
    return origWindowOpen ? origWindowOpen.apply(window, arguments) : null;
  };

  function injectEnhancerStyles() {
    if (document.getElementById("pk-enhancer-style")) return;
    const style = document.createElement("style");
    style.id = "pk-enhancer-style";
    style.textContent = `
      .pk-hidden { display: none !important; }
      #pk-progress {
        position: fixed; top: 0; left: 0; right: 0; height: 2.5px;
        z-index: 9990; pointer-events: none; background: transparent;
      }
      #pk-progress-fill {
        height: 100%; width: 0%;
        background: var(--pocket-accent, #188668);
        border-radius: 0 2px 2px 0;
        transition: width 70ms linear;
      }
      .pocket-table-wrap {
        width: 100%; max-width: 100%; overflow-x: auto;
        -webkit-overflow-scrolling: touch; margin: 10px 0;
        border-radius: 10px;
      }
      .pk-diagram-host {
        position: relative !important;
        cursor: zoom-in;
      }
      .pk-diagram-badge {
        position: absolute; top: 6px; right: 6px; z-index: 5;
        display: inline-flex; align-items: center; gap: 3px;
        padding: 3px 8px; border-radius: 999px;
        font: 600 11px/1.2 -apple-system, BlinkMacSystemFont, "PingFang SC", system-ui, sans-serif;
        border: 1px solid rgba(15, 23, 42, 0.14);
        background: ${isDark ? "rgba(15, 23, 42, 0.82)" : "rgba(255, 255, 255, 0.88)"};
        color: ${isDark ? "#e2e8f0" : "#0f172a"};
        box-shadow: 0 2px 8px rgba(0, 0, 0, 0.12);
        pointer-events: auto; cursor: pointer;
        -webkit-tap-highlight-color: transparent;
      }
      #pk-toc-fab {
        position: fixed; right: 12px; bottom: 14px; z-index: 9991;
        display: inline-flex; align-items: center; gap: 6px;
        min-height: 0; min-width: 0;
        max-width: min(70vw, 240px); padding: 8px 13px; border-radius: 999px;
        border: 1px solid ${isDark ? "rgba(255,255,255,0.16)" : "rgba(15,23,42,0.12)"};
        background: ${isDark ? "rgba(15, 23, 42, 0.90)" : "rgba(255, 255, 255, 0.92)"};
        color: ${isDark ? "#f1f5f9" : "#0f172a"};
        box-shadow: 0 6px 20px rgba(0, 0, 0, ${isDark ? "0.42" : "0.14"});
        font: 600 12px/1.2 -apple-system, BlinkMacSystemFont, "PingFang SC", system-ui, sans-serif;
        cursor: pointer; -webkit-tap-highlight-color: transparent;
        backdrop-filter: blur(10px);
      }
      #pk-toc-fab-dot {
        width: 7px; height: 7px; border-radius: 50%; flex-shrink: 0;
        background: var(--pocket-accent, #188668);
      }
      #pk-toc-fab-label {
        overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
      }
      #pk-toc-backdrop {
        position: fixed; inset: 0; z-index: 9992;
        background: rgba(2, 6, 23, 0.45);
      }
      #pk-toc-drawer {
        position: fixed; left: 10px; right: 10px; bottom: 12px; z-index: 9993;
        max-height: 62vh; display: flex; flex-direction: column;
        border-radius: 18px; overflow: hidden;
        border: 1px solid ${isDark ? "rgba(255,255,255,0.14)" : "rgba(15,23,42,0.10)"};
        background: ${isDark ? "#0f172a" : "#ffffff"};
        color: ${isDark ? "#e2e8f0" : "#0f172a"};
        box-shadow: 0 14px 40px rgba(0, 0, 0, 0.34);
        font-family: -apple-system, BlinkMacSystemFont, "PingFang SC", system-ui, sans-serif;
      }
      .pk-toc-head {
        display: flex; align-items: center; justify-content: space-between;
        padding: 12px 14px 10px;
        border-bottom: 1px solid ${isDark ? "rgba(255,255,255,0.10)" : "rgba(15,23,42,0.08)"};
        font-size: 13px; font-weight: 700;
      }
      .pk-toc-close {
        border: none; background: transparent; color: inherit;
        min-height: 0; min-width: 0;
        font-size: 13px; font-weight: 600; padding: 4px 8px; cursor: pointer;
        opacity: 0.78;
      }
      #pk-toc-list {
        overflow-y: auto; padding: 8px; display: flex; flex-direction: column; gap: 4px;
      }
      .pk-toc-item {
        text-align: left; width: 100%; border: none; border-radius: 10px;
        padding: 9px 11px; background: transparent; color: inherit;
        font: 500 13px/1.35 -apple-system, BlinkMacSystemFont, "PingFang SC", system-ui, sans-serif;
        cursor: pointer;
      }
      .pk-toc-item.pk-depth-3 { padding-left: 22px; font-size: 12px; opacity: 0.86; }
      .pk-toc-item.pk-active {
        background: ${isDark ? "rgba(56, 189, 248, 0.16)" : "rgba(24, 134, 104, 0.11)"};
        color: var(--pocket-accent, #188668);
        font-weight: 700;
      }
      #pk-lb {
        position: fixed; inset: 0; z-index: 9998;
        display: flex; flex-direction: column;
        background: ${isDark ? "rgba(6, 10, 16, 0.96)" : "rgba(248, 250, 252, 0.97)"};
        color: ${isDark ? "#f1f5f9" : "#0f172a"};
        font-family: -apple-system, BlinkMacSystemFont, "PingFang SC", system-ui, sans-serif;
        touch-action: none;
      }
      .pk-lb-bar {
        display: flex; align-items: center; gap: 6px; padding: 10px 10px;
        border-bottom: 1px solid ${isDark ? "rgba(255,255,255,0.12)" : "rgba(15,23,42,0.10)"};
        background: ${isDark ? "rgba(15,23,42,0.92)" : "rgba(255,255,255,0.92)"};
        flex-shrink: 0;
      }
      #pk-lb-title {
        flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
        font-size: 12.5px; font-weight: 700;
      }
      .pk-lb-btn {
        border: 1px solid ${isDark ? "rgba(255,255,255,0.16)" : "rgba(15,23,42,0.14)"};
        background: ${isDark ? "rgba(30,41,59,0.85)" : "rgba(241,245,249,0.92)"};
        color: inherit; border-radius: 999px; padding: 5px 10px;
        min-height: 0; min-width: 0;
        font: 600 11.5px/1.2 -apple-system, BlinkMacSystemFont, "PingFang SC", system-ui, sans-serif;
        cursor: pointer; flex-shrink: 0;
      }
      .pk-lb-btn.pk-active {
        border-color: var(--pocket-accent, #188668);
        color: var(--pocket-accent, #188668);
      }
      #pk-lb-stage {
        position: relative; flex: 1; overflow: hidden;
        display: flex; align-items: center; justify-content: center;
        touch-action: none; user-select: none;
      }
      #pk-lb-canvas {
        transform-origin: center center;
        will-change: transform;
        background: ${isDark ? "#0f172a" : "#ffffff"};
        border-radius: 12px;
        padding: 12px;
        box-shadow: 0 8px 28px rgba(0, 0, 0, ${isDark ? "0.45" : "0.10"});
      }
      #pk-lb-canvas.pk-anim { transition: transform 210ms cubic-bezier(0.22, 1, 0.36, 1); }
      #pk-lb-canvas svg { display: block; max-width: none !important; height: auto !important; }
      .pk-lb-hint {
        text-align: center; padding: 6px 10px 10px; font-size: 11px; opacity: 0.65;
        flex-shrink: 0;
      }
    `;
    (document.head || document.documentElement).appendChild(style);
  }

  function setupProgressBar() {
    if (document.getElementById("pk-progress")) return;
    const bar = document.createElement("div");
    bar.id = "pk-progress";
    const fill = document.createElement("div");
    fill.id = "pk-progress-fill";
    bar.appendChild(fill);
    document.body.appendChild(bar);
    const update = () => {
      const doc = document.documentElement;
      const max = Math.max(1, doc.scrollHeight - window.innerHeight);
      const pct = Math.min(100, Math.max(0, (window.scrollY / max) * 100));
      fill.style.width = pct.toFixed(1) + "%";
    };
    window.addEventListener("scroll", update, { passive: true });
    window.addEventListener("resize", update, { passive: true });
    update();
  }

  function wrapWideTables() {
    if (viewportMode !== "mobile") return;
    const tables = document.querySelectorAll("table");
    for (const table of tables) {
      if (table.closest(".pocket-table-wrap") || table.closest("#pk-lb")) continue;
      const wrap = document.createElement("div");
      wrap.className = "pocket-table-wrap";
      table.parentNode.insertBefore(wrap, table);
      wrap.appendChild(table);
    }
  }

  function isVisibleHeading(el) {
    if (!el) return false;
    if (el.closest("dialog:not([open]), [hidden], [aria-hidden='true'], template")) return false;
    try {
      const cs = window.getComputedStyle(el);
      if (cs.display === "none" || cs.visibility === "hidden") return false;
    } catch (_) {}
    const rects = el.getClientRects();
    return rects && rects.length > 0;
  }

  function setupTocDrawer() {
    if (document.getElementById("pk-toc-fab")) return;
    let headings = [...document.querySelectorAll("main h2, article h2, section h2, h2")];
    const seen = new Set();
    headings = headings.filter((h) => {
      const txt = (h.textContent || "").trim();
      if (!txt || seen.has(h) || !isVisibleHeading(h)) return false;
      seen.add(h);
      return true;
    });
    if (headings.length < 2) {
      headings = [...document.querySelectorAll("h1, h2, h3")].filter(
        (h) => (h.textContent || "").trim().length > 0 && isVisibleHeading(h)
      );
    }
    if (headings.length < 2) return;

    const fab = document.createElement("button");
    fab.id = "pk-toc-fab";
    fab.type = "button";
    const dot = document.createElement("span");
    dot.id = "pk-toc-fab-dot";
    const label = document.createElement("span");
    label.id = "pk-toc-fab-label";
    label.textContent = "大纲";
    fab.append(dot, label);

    const backdrop = document.createElement("div");
    backdrop.id = "pk-toc-backdrop";
    backdrop.className = "pk-hidden";

    const drawer = document.createElement("div");
    drawer.id = "pk-toc-drawer";
    drawer.className = "pk-hidden";
    const head = document.createElement("div");
    head.className = "pk-toc-head";
    const title = document.createElement("span");
    title.textContent = `章节目录 (${headings.length})`;
    const closeBtn = document.createElement("button");
    closeBtn.type = "button";
    closeBtn.className = "pk-toc-close";
    closeBtn.textContent = "收起";
    head.append(title, closeBtn);

    const list = document.createElement("div");
    list.id = "pk-toc-list";
    drawer.append(head, list);
    document.body.append(fab, backdrop, drawer);

    const setOpen = (open) => {
      backdrop.classList.toggle("pk-hidden", !open);
      drawer.classList.toggle("pk-hidden", !open);
    };
    fab.onclick = () => setOpen(true);
    backdrop.onclick = () => setOpen(false);
    closeBtn.onclick = () => setOpen(false);

    const entries = [];
    headings.forEach((h, idx) => {
      if (!h.id) h.id = `pk-sec-${idx}`;
      const btn = document.createElement("button");
      btn.type = "button";
      btn.className = "pk-toc-item" + (h.tagName === "H3" ? " pk-depth-3" : "");
      btn.textContent = (h.textContent || "").replace(/\s+/g, " ").trim();
      btn.onclick = () => {
        setOpen(false);
        h.scrollIntoView({ behavior: "smooth", block: "start" });
      };
      list.appendChild(btn);
      entries.push({ heading: h, button: btn, text: btn.textContent });
    });

    const syncActive = () => {
      let activeIdx = 0;
      for (let i = 0; i < entries.length; i++) {
        const rect = entries[i].heading.getBoundingClientRect();
        if (rect.top <= 110) activeIdx = i;
      }
      entries.forEach((e, i) => e.button.classList.toggle("pk-active", i === activeIdx));
      label.textContent = entries[activeIdx]?.text || "大纲";
    };
    window.addEventListener("scroll", syncActive, { passive: true });
    syncActive();
  }

  // Fullscreen pan / focal-pinch / 90-deg rotate lightbox for Mermaid & SVG diagrams
  function setupLightbox() {
    if (document.getElementById("pk-lb")) return null;
    const lb = document.createElement("div");
    lb.id = "pk-lb";
    lb.className = "pk-hidden";
    lb.innerHTML = `
      <div class="pk-lb-bar">
        <span id="pk-lb-title">图表全览</span>
        <button type="button" class="pk-lb-btn" id="pk-lb-rotate">横屏</button>
        <button type="button" class="pk-lb-btn" id="pk-lb-reset">适配</button>
        <button type="button" class="pk-lb-btn" id="pk-lb-out">−</button>
        <button type="button" class="pk-lb-btn" id="pk-lb-in">＋</button>
        <button type="button" class="pk-lb-btn" id="pk-lb-close">关闭</button>
      </div>
      <div id="pk-lb-stage"><div id="pk-lb-canvas"></div></div>
      <div class="pk-lb-hint">双指缩放 · 单指拖动 · 双击放大 · 点「横屏」旋90°看宽图</div>
    `;
    document.body.appendChild(lb);

    const lbTitle = document.getElementById("pk-lb-title");
    const lbStage = document.getElementById("pk-lb-stage");
    const lbCanvas = document.getElementById("pk-lb-canvas");
    const lbRotate = document.getElementById("pk-lb-rotate");
    const lbReset = document.getElementById("pk-lb-reset");
    const lbIn = document.getElementById("pk-lb-in");
    const lbOut = document.getElementById("pk-lb-out");
    const lbClose = document.getElementById("pk-lb-close");

    let tx = 0, ty = 0, scale = 1, fitScale = 1, rotated = false;
    let svgW = 600, svgH = 380;
    let animTimer = 0;

    function clampPan() {
      const rw = lbStage.clientWidth || 360;
      const rh = lbStage.clientHeight || 540;
      const visW = (rotated ? svgH : svgW) * scale;
      const visH = (rotated ? svgW : svgH) * scale;
      const maxX = Math.max(64, (visW + rw) / 2 - 56);
      const maxY = Math.max(64, (visH + rh) / 2 - 56);
      tx = Math.max(-maxX, Math.min(maxX, tx));
      ty = Math.max(-maxY, Math.min(maxY, ty));
    }

    function applyTransform(animate) {
      clampPan();
      clearTimeout(animTimer);
      if (animate) {
        lbCanvas.classList.add("pk-anim");
        animTimer = setTimeout(() => lbCanvas.classList.remove("pk-anim"), 230);
      } else {
        lbCanvas.classList.remove("pk-anim");
      }
      const rot = rotated ? " rotate(90deg)" : "";
      lbCanvas.style.transform = `translate3d(${tx.toFixed(1)}px, ${ty.toFixed(1)}px, 0) scale(${scale.toFixed(4)})${rot}`;
      lbRotate.classList.toggle("pk-active", rotated);
      const rel = scale / Math.max(0.05, fitScale);
      lbReset.textContent = Math.abs(rel - 1) < 0.06 ? "适配" : `${Math.round(scale * 100)}%`;
    }

    function fit(animate) {
      const svg = lbCanvas.querySelector("svg");
      if (!svg) return;
      const vb = svg.viewBox && svg.viewBox.baseVal;
      const rect = svg.getBoundingClientRect();
      svgW = (vb && vb.width > 0 ? vb.width : rect.width) || 600;
      svgH = (vb && vb.height > 0 ? vb.height : rect.height) || 380;
      svg.style.width = svgW + "px";
      svg.style.height = svgH + "px";
      const rw = Math.max(160, lbStage.clientWidth - 32);
      const rh = Math.max(160, lbStage.clientHeight - 32);
      const tw = rotated ? svgH : svgW;
      const th = rotated ? svgW : svgH;
      fitScale = Math.min(2.2, Math.max(0.2, Math.min(rw / tw, rh / th)));
      scale = fitScale;
      tx = 0;
      ty = 0;
      applyTransform(animate);
    }

    function zoomAround(targetScale, fx, fy, animate) {
      const minS = Math.min(0.22, fitScale * 0.7);
      const next = Math.min(5.0, Math.max(minS, targetScale));
      const ratio = next / scale;
      tx = fx - (fx - tx) * ratio;
      ty = fy - (fy - ty) * ratio;
      scale = next;
      applyTransform(animate);
    }

    function open(title, svgEl) {
      lbTitle.textContent = title || "图表全览";
      const clone = svgEl.cloneNode(true);
      clone.removeAttribute("class");
      lbCanvas.innerHTML = "";
      lbCanvas.appendChild(clone);
      rotated = false;
      document.documentElement.style.overflow = "hidden";
      document.body.style.overflow = "hidden";
      lb.classList.remove("pk-hidden");
      requestAnimationFrame(() => fit(false));
    }

    function close() {
      lb.classList.add("pk-hidden");
      document.documentElement.style.overflow = "";
      document.body.style.overflow = "";
    }

    lbClose.onclick = close;
    lbReset.onclick = () => fit(true);
    lbRotate.onclick = () => {
      rotated = !rotated;
      fit(true);
    };
    lbIn.onclick = () => zoomAround(scale * 1.38, 0, 0, true);
    lbOut.onclick = () => zoomAround(scale / 1.38, 0, 0, true);

    let mode = "none";
    let lastX = 0, lastY = 0;
    let pinchDist = 1, pinchScale = 1, lastMidX = 0, lastMidY = 0;
    let lastTapTime = 0, lastTapX = 0, lastTapY = 0;
    let moved = false;

    function stagePt(cx, cy) {
      const r = lbStage.getBoundingClientRect();
      return { x: cx - (r.left + r.width / 2), y: cy - (r.top + r.height / 2) };
    }

    lbStage.addEventListener("touchstart", (e) => {
      if (e.touches.length === 1) {
        const t = e.touches[0];
        mode = "pan";
        lastX = t.clientX;
        lastY = t.clientY;
        moved = false;
      } else if (e.touches.length >= 2) {
        e.preventDefault();
        const a = e.touches[0], b = e.touches[1];
        mode = "pinch";
        moved = true;
        pinchDist = Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY) || 1;
        pinchScale = scale;
        lastMidX = (a.clientX + b.clientX) / 2;
        lastMidY = (a.clientY + b.clientY) / 2;
      }
    }, { passive: false });

    lbStage.addEventListener("touchmove", (e) => {
      if (e.touches.length >= 2) {
        e.preventDefault();
        const a = e.touches[0], b = e.touches[1];
        const dist = Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY) || 1;
        const midX = (a.clientX + b.clientX) / 2;
        const midY = (a.clientY + b.clientY) / 2;
        if (mode !== "pinch") {
          mode = "pinch";
          pinchDist = dist;
          pinchScale = scale;
          lastMidX = midX;
          lastMidY = midY;
          return;
        }
        const pt = stagePt(midX, midY);
        const dx = midX - lastMidX;
        const dy = midY - lastMidY;
        tx += dx;
        ty += dy;
        zoomAround(pinchScale * (dist / pinchDist), pt.x, pt.y, false);
        lastMidX = midX;
        lastMidY = midY;
      } else if (e.touches.length === 1 && mode === "pan") {
        e.preventDefault();
        const t = e.touches[0];
        const dx = t.clientX - lastX;
        const dy = t.clientY - lastY;
        if (Math.hypot(dx, dy) > 3) moved = true;
        tx += dx;
        ty += dy;
        lastX = t.clientX;
        lastY = t.clientY;
        applyTransform(false);
      }
    }, { passive: false });

    lbStage.addEventListener("touchend", (e) => {
      if (e.touches.length === 1) {
        mode = "pan";
        lastX = e.touches[0].clientX;
        lastY = e.touches[0].clientY;
        return;
      }
      if (e.touches.length === 0) {
        if (!moved && mode === "pan") {
          const now = Date.now();
          if (now - lastTapTime < 280 && Math.hypot(lastX - lastTapX, lastY - lastTapY) < 36) {
            const pt = stagePt(lastX, lastY);
            const target = scale > fitScale * 1.4 ? fitScale : Math.min(3.0, fitScale * 2.1);
            zoomAround(target, pt.x, pt.y, true);
            lastTapTime = 0;
          } else {
            lastTapTime = now;
            lastTapX = lastX;
            lastTapY = lastY;
          }
        }
        mode = "none";
      }
    }, { passive: true });

    return { open, close };
  }

  function findDiagramTitle(el) {
    const article = el.closest("article, section");
    const heading = article && article.querySelector("h2, h3, p");
    const text = heading ? (heading.textContent || "").replace(/\s+/g, " ").trim() : "";
    return text.slice(0, 48) || "图表全览";
  }

  function enhanceDiagrams(lightbox) {
    if (!lightbox) return;
    const svgs = [...document.querySelectorAll("svg")];
    for (const svg of svgs) {
      if (svg.closest("#pk-lb") || svg.dataset.pkBound === "1") continue;
      const vb = svg.viewBox && svg.viewBox.baseVal;
      const rect = svg.getBoundingClientRect();
      const w = Math.max(rect.width || 0, (vb && vb.width) || 0);
      const h = Math.max(rect.height || 0, (vb && vb.height) || 0);
      const inMermaid = Boolean(svg.closest(".mermaid"));
      if (!inMermaid && (w < 170 || h < 70)) continue;

      svg.dataset.pkBound = "1";
      const host = svg.closest(".mermaid") || svg.parentElement;
      if (!host) continue;
      host.classList.add("pk-diagram-host");
      if (!host.querySelector(":scope > .pk-diagram-badge")) {
        const badge = document.createElement("button");
        badge.type = "button";
        badge.className = "pk-diagram-badge";
        badge.textContent = "放大查看";
        badge.onclick = (ev) => {
          ev.preventDefault();
          ev.stopPropagation();
          lightbox.open(findDiagramTitle(host), svg);
        };
        host.appendChild(badge);
      }
      svg.style.cursor = "zoom-in";
      svg.addEventListener("click", (ev) => {
        ev.preventDefault();
        ev.stopPropagation();
        lightbox.open(findDiagramTitle(host), svg);
      });
    }
  }

  function closeNativeDialogsAndModals() {
    const dialogs = [...document.querySelectorAll("dialog[open]")];
    if (dialogs.length > 0) {
      const top = dialogs[dialogs.length - 1];
      try {
        if (typeof top.close === "function") top.close();
        else top.removeAttribute("open");
      } catch (_) {
        top.removeAttribute("open");
      }
      return true;
    }
    const candidates = document.querySelectorAll(
      '[role="dialog"][aria-modal="true"], .lightbox.open, .modal.open, .viewer.open'
    );
    for (let i = candidates.length - 1; i >= 0; i--) {
      const el = candidates[i];
      if (!el || el.classList.contains("pk-hidden")) continue;
      try {
        const cs = window.getComputedStyle(el);
        if (cs.display === "none" || cs.visibility === "hidden" || cs.opacity === "0") continue;
      } catch (_) {}
      const closeBtn = el.querySelector(
        '[data-close], .close, .btn-close, button[aria-label*="close" i], button[aria-label*="关闭"]'
      );
      if (closeBtn && typeof closeBtn.click === "function") {
        closeBtn.click();
      } else {
        el.classList.remove("open");
        el.style.display = "none";
      }
      return true;
    }
    return false;
  }

  let activeCloseLightbox = null;
  let activeCloseToc = null;

  window.__pocketCloseTopOverlay = function () {
    const lb = document.getElementById("pk-lb");
    if (lb && !lb.classList.contains("pk-hidden") && typeof activeCloseLightbox === "function") {
      activeCloseLightbox();
      return true;
    }
    const drawer = document.getElementById("pk-toc-drawer");
    if (drawer && !drawer.classList.contains("pk-hidden") && typeof activeCloseToc === "function") {
      activeCloseToc();
      return true;
    }
    return closeNativeDialogsAndModals();
  };

  function boot() {
    if (!document.body) return;
    injectEnhancerStyles();
    setupProgressBar();
    wrapWideTables();
    setupTocDrawer();
    const lightbox = setupLightbox();
    activeCloseLightbox = lightbox && lightbox.close ? lightbox.close : null;
    activeCloseToc = () => {
      const bd = document.getElementById("pk-toc-backdrop");
      const dr = document.getElementById("pk-toc-drawer");
      if (bd) bd.classList.add("pk-hidden");
      if (dr) dr.classList.add("pk-hidden");
    };
    enhanceDiagrams(lightbox);

    let timer = 0;
    const observer = new MutationObserver(() => {
      clearTimeout(timer);
      timer = setTimeout(() => {
        wrapWideTables();
        enhanceDiagrams(lightbox);
      }, 120);
    });
    observer.observe(document.body, { childList: true, subtree: true });
    window.addEventListener("load", () => {
      setTimeout(() => enhanceDiagrams(lightbox), 180);
      setTimeout(() => enhanceDiagrams(lightbox), 650);
    });
  }

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", boot, { once: true });
  } else {
    boot();
  }
})();
