// Offline Mermaid Card & Interactive Lightbox Renderer (zero-network sandbox asset)
(function () {
  const root = document.documentElement;
  const isDark = root.getAttribute("data-theme") === "dark";
  const mode = root.getAttribute("data-mode") || "inline";
  const isZh = (root.getAttribute("data-lang") || "zh").toLowerCase().startsWith("zh");
  const styles = getComputedStyle(root);
  const cssVar = (name, fallback) => (styles.getPropertyValue(name) || "").trim() || fallback;

  const I18N = isZh
    ? {
        fit: "全览",
        rotate: "旋转 90°",
        resetFocus: "重置聚焦",
        focusFmt: (label, up, down) => `已聚焦：${label}（上游 ${up} · 下游 ${down}）`,
      }
    : {
        fit: "Fit",
        rotate: "Rotate 90°",
        resetFocus: "Clear",
        focusFmt: (label, up, down) => `Focused: ${label} (in ${up} · out ${down})`,
      };

  const sourceEl = document.getElementById("mermaid-source");
  const rawSource = sourceEl ? sourceEl.textContent : "";

  function notifyRendered(renderedW, renderedH, naturalW, naturalH) {
    try {
      if (window.PocketMermaidBridge && typeof window.PocketMermaidBridge.onRendered === "function") {
        window.PocketMermaidBridge.onRendered(
          Math.round(renderedW),
          Math.round(renderedH),
          Math.round(naturalW),
          Math.round(naturalH)
        );
      }
    } catch (_) {}
  }

  function notifyError(message) {
    try {
      if (window.PocketMermaidBridge && typeof window.PocketMermaidBridge.onError === "function") {
        window.PocketMermaidBridge.onError(String(message || "render_error").slice(0, 260));
      }
    } catch (_) {}
  }

  // Normalize quoted labels so literal `\n` becomes line breaks and placeholder angle brackets
  // like `<SceneName>` stay visible instead of being stripped by Mermaid's HTML sanitizer.
  function normalizeMermaidSource(src) {
    const trimmed = String(src || "").replace(/\r\n/g, "\n").trim();
    if (!trimmed) return "";
    return trimmed.replace(/"([^"\n]*)"/g, (_, inner) => {
      const withBreaks = inner.replace(/\\n/g, "\n");
      const escapedAngles = withBreaks.replace(/<(\/?[A-Za-z_][A-Za-z0-9_-]*)>/g, (match, tag) => {
        const lower = tag.toLowerCase();
        if (lower === "br" || lower === "br/" || lower === "/br") return match;
        return "&lt;" + tag + "&gt;";
      });
      return '"' + escapedAngles + '"';
    });
  }

  function parseGraphEdges(code) {
    const edges = [];
    const lines = code.split(/\r?\n/);
    const edgeRe = /([A-Za-z0-9_-]+)(?:\[[^\]]*\]|\([^)]*\)|\{[^}]*\})?\s*(?:<-->|<->|-->|---|-\.\s*(?:"[^"]*"\s*)?\.->|-.->|==>|--[^>]*-->)(?:\s*\|[^|]*\|)?\s*(?=([A-Za-z0-9_-]+))/g;
    for (const raw of lines) {
      const line = raw.trim();
      if (!line || line.startsWith("%%") || /^(?:flowchart|graph|subgraph|end|classDef|class|style|linkStyle)\b/i.test(line)) {
        continue;
      }
      edgeRe.lastIndex = 0;
      let m;
      while ((m = edgeRe.exec(line)) !== null) {
        if (m[1] && m[2] && m[1] !== m[2]) edges.push([m[1], m[2]]);
      }
    }
    return edges;
  }

  function extractNodeKey(el) {
    const id = el.getAttribute("id") || "";
    const m = /^flowchart-([A-Za-z0-9_-]+)-\d+$/.exec(id);
    return m ? m[1] : id;
  }

  function bindNodeFocus(svg, edges, onFocusChange) {
    const nodes = [...svg.querySelectorAll(".node")];
    if (!nodes.length) return null;
    const byKey = new Map();
    for (const n of nodes) byKey.set(extractNodeKey(n), n);
    const edgePaths = [...svg.querySelectorAll(".flowchart-link, .edgePath path, .edgePaths path")];
    let focusedKey = null;

    const clearFocus = () => {
      focusedKey = null;
      svg.classList.remove("focus-active");
      for (const n of nodes) n.classList.remove("is-focused", "is-neighbor");
      for (const p of edgePaths) p.classList.remove("is-linked-edge");
      onFocusChange(null);
    };

    const applyFocus = (key) => {
      if (focusedKey === key) {
        clearFocus();
        return;
      }
      focusedKey = key;
      const upstream = new Set();
      const downstream = new Set();
      for (const [a, b] of edges) {
        if (a === key) downstream.add(b);
        if (b === key) upstream.add(a);
      }
      svg.classList.add("focus-active");
      for (const n of nodes) {
        const nk = extractNodeKey(n);
        n.classList.toggle("is-focused", nk === key);
        n.classList.toggle("is-neighbor", upstream.has(nk) || downstream.has(nk));
      }
      for (const p of edgePaths) {
        const pid = (p.getAttribute("id") || "") + " " + (p.getAttribute("class") || "");
        const linked =
          pid.includes(`_${key}_`) ||
          pid.includes(`-${key}-`) ||
          pid.includes(`L_${key}_`) ||
          [...upstream, ...downstream].some((nb) => pid.includes(key) && pid.includes(nb));
        p.classList.toggle("is-linked-edge", linked);
      }
      const label = (byKey.get(key)?.textContent || key).replace(/\s+/g, " ").trim();
      onFocusChange({ key, label, upCount: upstream.size, downCount: downstream.size });
    };

    let suppressClicksUntil = 0;
    for (const n of nodes) {
      n.addEventListener("click", (ev) => {
        if (Date.now() < suppressClicksUntil) return;
        ev.stopPropagation();
        applyFocus(extractNodeKey(n));
      });
    }
    svg.addEventListener("click", () => {
      if (Date.now() < suppressClicksUntil) return;
      if (focusedKey) clearFocus();
    });
    return {
      clearFocus,
      suppressClicks(ms) {
        suppressClicksUntil = Math.max(suppressClicksUntil, Date.now() + ms);
      },
    };
  }

  function polishAndMeasureAttachedSvg(svg) {
    if (!svg) return { naturalW: 320, naturalH: 200 };
    for (const rect of svg.querySelectorAll(".node rect")) {
      rect.setAttribute("rx", "10");
      rect.setAttribute("ry", "10");
    }
    for (const rect of svg.querySelectorAll(".cluster rect")) {
      rect.setAttribute("rx", "12");
      rect.setAttribute("ry", "12");
    }
    svg.setAttribute("preserveAspectRatio", "xMidYMid meet");

    // Recompute tight viewBox from actual rendered SVG geometry with clean padding so nothing clips
    let naturalW = 0;
    let naturalH = 0;
    try {
      const bb = svg.getBBox();
      if (bb && bb.width > 4 && bb.height > 4) {
        const pad = 12;
        const vx = bb.x - pad;
        const vy = bb.y - pad;
        naturalW = bb.width + pad * 2;
        naturalH = bb.height + pad * 2;
        svg.setAttribute("viewBox", `${vx.toFixed(1)} ${vy.toFixed(1)} ${naturalW.toFixed(1)} ${naturalH.toFixed(1)}`);
      }
    } catch (_) {}

    if (!naturalW || !naturalH) {
      const vb = svg.viewBox && svg.viewBox.baseVal;
      naturalW = (vb && vb.width > 0 ? vb.width : parseFloat(svg.getAttribute("width"))) || 360;
      naturalH = (vb && vb.height > 0 ? vb.height : parseFloat(svg.getAttribute("height"))) || 220;
      if (!svg.getAttribute("viewBox")) {
        svg.setAttribute("viewBox", `0 0 ${naturalW} ${naturalH}`);
      }
    }
    return { naturalW, naturalH };
  }

  function setupLightbox(svg, edges) {
    const lbRoot = document.getElementById("lb-root");
    const lbStage = document.getElementById("lb-stage");
    const lbCanvas = document.getElementById("lb-canvas");
    const lbScale = document.getElementById("lb-scale");
    const lbRotateBtn = document.getElementById("lb-rotate");
    const lbFocusBar = document.getElementById("lb-focus-bar");
    const lbFocusText = document.getElementById("lb-focus-text");
    const lbFocusClear = document.getElementById("lb-focus-clear");

    lbScale.textContent = I18N.fit;
    lbRotateBtn.textContent = I18N.rotate;
    lbFocusClear.textContent = I18N.resetFocus;
    lbRoot.hidden = false;

    lbCanvas.replaceChildren(svg);
    const { naturalW, naturalH } = polishAndMeasureAttachedSvg(svg);
    svg.removeAttribute("width");
    svg.removeAttribute("height");
    svg.style.width = Math.round(naturalW) + "px";
    svg.style.height = Math.round(naturalH) + "px";

    let tx = 0, ty = 0, scale = 1, fitScale = 1;
    // Auto-orient very wide diagrams on tall portrait screens? Keep upright by default so user
    // isn't disoriented, and 1-tap Rotate 90° fills portrait screen cleanly.
    let rotated = false;
    let inertiaRaf = 0, animateTimer = 0;
    const MAX_SCALE = 5.5;

    const minAllowedScale = () => Math.min(0.18, fitScale * 0.7);
    const stopInertia = () => {
      if (inertiaRaf) {
        cancelAnimationFrame(inertiaRaf);
        inertiaRaf = 0;
      }
    };

    const clampPan = () => {
      const rw = lbStage.clientWidth || 360;
      const rh = lbStage.clientHeight || 600;
      const visW = (rotated ? naturalH : naturalW) * scale;
      const visH = (rotated ? naturalW : naturalH) * scale;
      const maxX = Math.max(60, (visW + rw) / 2 - 72);
      const maxY = Math.max(60, (visH + rh) / 2 - 72);
      tx = Math.max(-maxX, Math.min(maxX, tx));
      ty = Math.max(-maxY, Math.min(maxY, ty));
    };

    const renderTransform = (animate) => {
      clampPan();
      clearTimeout(animateTimer);
      if (animate) {
        lbCanvas.classList.add("animating");
        animateTimer = setTimeout(() => lbCanvas.classList.remove("animating"), 230);
      } else {
        lbCanvas.classList.remove("animating");
      }
      const rot = rotated ? " rotate(90deg)" : "";
      lbCanvas.style.transform = `translate3d(${tx.toFixed(1)}px, ${ty.toFixed(1)}px, 0) scale(${scale.toFixed(4)})${rot}`;
      const rel = scale / Math.max(0.05, fitScale);
      lbScale.textContent = Math.abs(rel - 1) < 0.06 ? I18N.fit : `${Math.round(scale * 100)}%`;
      lbRotateBtn.classList.toggle("active", rotated);
    };

    const stagePoint = (clientX, clientY) => {
      const r = lbStage.getBoundingClientRect();
      return { x: clientX - (r.left + r.width / 2), y: clientY - (r.top + r.height / 2) };
    };

    const zoomAround = (targetScale, fx, fy, animate) => {
      const next = Math.min(MAX_SCALE, Math.max(minAllowedScale(), targetScale));
      const ratio = next / scale;
      tx = fx - (fx - tx) * ratio;
      ty = fy - (fy - ty) * ratio;
      scale = next;
      renderTransform(animate);
    };

    const fitDiagram = (animate, preferReadable) => {
      stopInertia();
      const rw = Math.max(160, (lbStage.clientWidth || window.innerWidth) - 20);
      const rh = Math.max(160, (lbStage.clientHeight || window.innerHeight - 60) - 20);
      const tw = (rotated ? naturalH : naturalW) + 40;
      const th = (rotated ? naturalW : naturalH) + 40;
      fitScale = Math.min(2.2, Math.max(0.14, Math.min(rw / tw, rh / th)));
      if (preferReadable && !rotated && fitScale < 0.52) {
        scale = Math.min(0.95, Math.max(0.62, fitScale * 2.1));
        const visW = naturalW * scale;
        tx = Math.max(0, (visW - rw) / 2 - 20);
        ty = 0;
      } else {
        scale = fitScale;
        tx = 0;
        ty = 0;
      }
      renderTransform(animate);
    };

    const focusCtrl = bindNodeFocus(svg, edges, (info) => {
      if (!info) {
        lbFocusBar.hidden = true;
      } else {
        lbFocusText.textContent = I18N.focusFmt(info.label, info.upCount, info.downCount);
        lbFocusBar.hidden = false;
      }
    });

    lbFocusClear.onclick = () => focusCtrl?.clearFocus();
    document.getElementById("lb-zoom-in").onclick = () => {
      stopInertia();
      zoomAround(scale * 1.38, 0, 0, true);
    };
    document.getElementById("lb-zoom-out").onclick = () => {
      stopInertia();
      zoomAround(scale / 1.38, 0, 0, true);
    };
    document.getElementById("lb-reset").onclick = () => {
      stopInertia();
      const nearFit = Math.abs(scale - fitScale) / Math.max(0.05, fitScale) < 0.08;
      fitDiagram(true, nearFit && fitScale < 0.72);
    };
    lbRotateBtn.onclick = () => {
      stopInertia();
      rotated = !rotated;
      fitDiagram(true, false);
    };

    let touchMode = "none";
    let startX = 0, startY = 0, startT = 0, moved = false, multi = false;
    let lastX = 0, lastY = 0, lastT = 0, velX = 0, velY = 0;
    let pinchDist = 1, pinchScale = 1, midX = 0, midY = 0;
    let lastTapT = 0, lastTapX = 0, lastTapY = 0;

    const startInertia = () => {
      stopInertia();
      let vx = velX, vy = velY;
      if (Math.hypot(vx, vy) < 0.12) return;
      let prev = performance.now();
      const step = (now) => {
        const dt = Math.min(32, Math.max(4, now - prev));
        prev = now;
        const decay = Math.pow(0.915, dt / 16);
        vx *= decay;
        vy *= decay;
        tx += vx * dt;
        ty += vy * dt;
        renderTransform(false);
        if (Math.hypot(vx, vy) > 0.035) inertiaRaf = requestAnimationFrame(step);
        else inertiaRaf = 0;
      };
      inertiaRaf = requestAnimationFrame(step);
    };

    lbStage.addEventListener("touchstart", (e) => {
      stopInertia();
      lbCanvas.classList.remove("animating");
      if (e.touches.length === 1) {
        const t = e.touches[0];
        touchMode = "pan";
        startX = lastX = t.clientX;
        startY = lastY = t.clientY;
        startT = lastT = performance.now();
        moved = false;
        multi = false;
        velX = velY = 0;
      } else if (e.touches.length >= 2) {
        e.preventDefault();
        const a = e.touches[0], b = e.touches[1];
        touchMode = "pinch";
        multi = true;
        moved = true;
        velX = velY = 0;
        pinchDist = Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY) || 1;
        pinchScale = scale;
        midX = (a.clientX + b.clientX) / 2;
        midY = (a.clientY + b.clientY) / 2;
        focusCtrl?.suppressClicks(450);
      }
    }, { passive: false });

    lbStage.addEventListener("touchmove", (e) => {
      if (e.touches.length >= 2) {
        e.preventDefault();
        const a = e.touches[0], b = e.touches[1];
        const dist = Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY) || 1;
        const nx = (a.clientX + b.clientX) / 2;
        const ny = (a.clientY + b.clientY) / 2;
        if (touchMode !== "pinch") {
          touchMode = "pinch";
          multi = true;
          moved = true;
          pinchDist = dist;
          pinchScale = scale;
          midX = nx;
          midY = ny;
          return;
        }
        const nextScale = Math.min(MAX_SCALE, Math.max(minAllowedScale(), pinchScale * (dist / pinchDist)));
        const focal = stagePoint(nx, ny);
        const ratio = nextScale / scale;
        tx = focal.x - (focal.x - tx) * ratio + (nx - midX);
        ty = focal.y - (focal.y - ty) * ratio + (ny - midY);
        scale = nextScale;
        midX = nx;
        midY = ny;
        renderTransform(false);
      } else if (e.touches.length === 1 && touchMode === "pan") {
        const t = e.touches[0];
        const dx = t.clientX - lastX;
        const dy = t.clientY - lastY;
        if (!moved && Math.hypot(t.clientX - startX, t.clientY - startY) > 7) {
          moved = true;
          focusCtrl?.suppressClicks(400);
        }
        if (moved) {
          e.preventDefault();
          const now = performance.now();
          const dt = Math.max(4, now - lastT);
          velX = velX * 0.55 + (dx / dt) * 0.45;
          velY = velY * 0.55 + (dy / dt) * 0.45;
          lastT = now;
          tx += dx;
          ty += dy;
          lastX = t.clientX;
          lastY = t.clientY;
          renderTransform(false);
        }
      }
    }, { passive: false });

    lbStage.addEventListener("touchend", (e) => {
      if (e.touches.length === 1) {
        const t = e.touches[0];
        touchMode = "pan";
        lastX = t.clientX;
        lastY = t.clientY;
        lastT = performance.now();
        velX = velY = 0;
        return;
      }
      if (e.touches.length === 0) {
        const wasTap = !moved && !multi && (performance.now() - startT) < 320;
        if (wasTap) {
          const now = performance.now();
          if (now - lastTapT < 280 && Math.hypot(startX - lastTapX, startY - lastTapY) < 32) {
            e.preventDefault();
            focusCtrl?.suppressClicks(400);
            lastTapT = 0;
            const focal = stagePoint(startX, startY);
            const targetZoom = Math.max(1.05, fitScale * 2.35);
            if (scale < targetZoom * 0.85) zoomAround(targetZoom, focal.x, focal.y, true);
            else fitDiagram(true, false);
          } else {
            lastTapT = now;
            lastTapX = startX;
            lastTapY = startY;
          }
        } else if (moved && !multi && (performance.now() - lastT) < 90) {
          startInertia();
        }
        touchMode = "none";
      }
    }, { passive: false });

    lbStage.addEventListener("touchcancel", () => {
      stopInertia();
      touchMode = "none";
    });

    window.addEventListener("resize", () => fitDiagram(false, false));
    requestAnimationFrame(() => {
      fitDiagram(false, false);
      notifyRendered(lbStage.clientWidth || window.innerWidth, lbStage.clientHeight || window.innerHeight, naturalW, naturalH);
    });
  }

  async function renderDiagram() {
    const code = normalizeMermaidSource(rawSource);
    if (!code) {
      notifyError("empty_mermaid_source");
      return;
    }
    if (!window.mermaid) {
      notifyError("mermaid_library_missing");
      return;
    }
    try {
      window.mermaid.initialize({
        startOnLoad: false,
        securityLevel: "strict",
        suppressErrorRendering: true,
        htmlLabels: false,
        theme: "base",
        themeVariables: {
          darkMode: isDark,
          background: cssVar("--bg", isDark ? "#0f1722" : "#f7faf9"),
          primaryColor: cssVar("--node-fill", isDark ? "#182433" : "#ffffff"),
          primaryTextColor: cssVar("--ink", isDark ? "#edf3f8" : "#16221e"),
          primaryBorderColor: cssVar("--node-stroke", isDark ? "#58d5a8" : "#188668"),
          lineColor: cssVar("--edge-stroke", isDark ? "#88a4bc" : "#5b7970"),
          secondaryColor: cssVar("--accent-soft", isDark ? "#1b2e35" : "#e5f3ee"),
          secondaryTextColor: cssVar("--ink", isDark ? "#edf3f8" : "#16221e"),
          secondaryBorderColor: cssVar("--accent-border", isDark ? "#356f66" : "#7ebba8"),
          tertiaryColor: cssVar("--cluster-bg", isDark ? "#131f2c" : "#edf5f2"),
          tertiaryTextColor: cssVar("--ink", isDark ? "#edf3f8" : "#16221e"),
          tertiaryBorderColor: cssVar("--cluster-border", isDark ? "#36556e" : "#8eb8aa"),
          clusterBkg: cssVar("--cluster-bg", isDark ? "#131f2c" : "#edf5f2"),
          clusterBorder: cssVar("--cluster-border", isDark ? "#36556e" : "#8eb8aa"),
          edgeLabelBackground: cssVar("--edge-label-bg", isDark ? "#162230" : "#f2f7f5"),
          textColor: cssVar("--ink", isDark ? "#edf3f8" : "#16221e"),
          titleColor: cssVar("--ink", isDark ? "#edf3f8" : "#16221e"),
          actorBkg: cssVar("--node-fill", isDark ? "#182433" : "#ffffff"),
          actorBorder: cssVar("--node-stroke", isDark ? "#58d5a8" : "#188668"),
          actorTextColor: cssVar("--ink", isDark ? "#edf3f8" : "#16221e"),
          signalColor: cssVar("--edge-stroke", isDark ? "#88a4bc" : "#5b7970"),
          signalTextColor: cssVar("--ink", isDark ? "#edf3f8" : "#16221e"),
          noteBkgColor: cssVar("--accent-soft", isDark ? "#1b2e35" : "#e5f3ee"),
          noteTextColor: cssVar("--ink", isDark ? "#edf3f8" : "#16221e"),
          noteBorderColor: cssVar("--accent-border", isDark ? "#356f66" : "#7ebba8"),
          fontFamily: '-apple-system, BlinkMacSystemFont, "PingFang SC", "Noto Sans SC", system-ui, sans-serif',
          fontSize: "14px",
        },
        flowchart: {
          htmlLabels: false,
          useMaxWidth: false,
          curve: "basis",
          padding: 12,
          nodeSpacing: 20,
          rankSpacing: 34,
          wrappingWidth: 195,
        },
        sequence: {
          useMaxWidth: false,
          diagramMarginX: 14,
          diagramMarginY: 10,
        },
      });

      const { svg: svgMarkup } = await window.mermaid.render("pocket-mmd-" + Date.now().toString(36), code);
      const parserWrap = document.createElement("div");
      parserWrap.innerHTML = svgMarkup;
      const svg = parserWrap.querySelector("svg");
      if (!svg) {
        notifyError("empty_svg_output");
        return;
      }

      if (mode === "lightbox") {
        const edges = parseGraphEdges(code);
        setupLightbox(svg, edges);
        return;
      }

      const inlineStage = document.getElementById("inline-stage");
      inlineStage.hidden = false;
      inlineStage.replaceChildren(svg);
      const { naturalW, naturalH } = polishAndMeasureAttachedSvg(svg);

      const fitInline = () => {
        const stageW = inlineStage.clientWidth || window.innerWidth || 340;
        const availW = Math.max(180, stageW - 16);
        const targetW = naturalW < availW * 0.72 ? Math.min(availW, Math.max(naturalW * 1.15, availW * 0.72)) : availW;
        const targetH = Math.max(88, Math.round(targetW * (naturalH / Math.max(1, naturalW))));
        svg.removeAttribute("width");
        svg.removeAttribute("height");
        svg.style.width = Math.round(targetW) + "px";
        svg.style.height = targetH + "px";
        notifyRendered(stageW, targetH + 18, naturalW, naturalH);
      };

      requestAnimationFrame(fitInline);
      if (typeof ResizeObserver === "function") {
        let lastW = inlineStage.clientWidth;
        new ResizeObserver(() => {
          if (Math.abs(inlineStage.clientWidth - lastW) > 4) {
            lastW = inlineStage.clientWidth;
            fitInline();
          }
        }).observe(inlineStage);
      }
    } catch (err) {
      notifyError(err && err.message ? err.message : String(err));
    }
  }

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", renderDiagram, { once: true });
  } else {
    renderDiagram();
  }
})();
