// Offline Architecture Reader: mobile-first typography, responsive card/table views,
// live TOC drawer, interactive Mermaid node-chain focus, and fullscreen pan/zoom/rotate lightbox.
(function () {
    const chapter = document.getElementById("chapter");
    const source = document.getElementById("source").textContent;
    const isDark = document.documentElement.classList.contains("dark");
    const styles = getComputedStyle(document.documentElement);
    const cssVar = (name, fallback) => (styles.getPropertyValue(name) || "").trim() || fallback;

    const md = window.markdownit({ html: false, linkify: false });
    const template = document.createElement("template");
    template.innerHTML = md.render(source);

    // 1. Style repository file links as clean interactive-looking path chips
    for (const link of template.content.querySelectorAll("a")) {
        const href = (link.getAttribute("href") || "").replace(/^\.\.\/\.\.\//, "");
        const chip = document.createElement("span");
        chip.className = "repo-chip";
        const label = document.createElement("span");
        label.textContent = link.textContent;
        chip.append(label);
        if (href && href !== link.textContent) {
            const path = document.createElement("span");
            path.className = "repo-path";
            path.textContent = href.split("/").slice(-2).join("/");
            chip.append(path);
        }
        link.replaceWith(chip);
    }

    // 2. Upgrade Markdown tables into mobile-readable KV cards + toggleable horizontal table view
    for (const table of template.content.querySelectorAll("table")) {
        const headers = [...table.querySelectorAll("thead th")].map((th) => th.textContent.trim());
        const rows = [...table.querySelectorAll("tbody tr")];
        const useCardsByDefault = headers.length >= 2 && rows.length > 0;

        const shell = document.createElement("div");
        shell.className = "table-shell";

        const toolbar = document.createElement("div");
        toolbar.className = "table-toolbar";
        const countLabel = document.createElement("span");
        countLabel.textContent = `${rows.length} 项 · ${headers.length} 列`;
        const toggleBtn = document.createElement("button");
        toggleBtn.type = "button";
        toggleBtn.className = "pill-btn subtle";

        const cards = document.createElement("div");
        cards.className = "table-cards";
        for (const tr of rows) {
            const cells = [...tr.querySelectorAll("td")];
            if (!cells.length) continue;
            const card = document.createElement("div");
            card.className = "kv-card";
            const title = document.createElement("div");
            title.className = "kv-card-title";
            title.innerHTML = cells[0].innerHTML;
            card.append(title);
            for (let c = 1; c < cells.length; c++) {
                const kv = document.createElement("div");
                kv.className = "kv-row";
                if (headers[c]) {
                    const lbl = document.createElement("div");
                    lbl.className = "kv-label";
                    lbl.textContent = headers[c];
                    kv.append(lbl);
                }
                const val = document.createElement("div");
                val.className = "kv-val";
                val.innerHTML = cells[c].innerHTML;
                kv.append(val);
                card.append(kv);
            }
            cards.append(card);
        }

        const scrollWrap = document.createElement("div");
        scrollWrap.className = "table-scroll";
        table.replaceWith(shell);
        scrollWrap.append(table);

        let cardMode = useCardsByDefault;
        const syncTableMode = () => {
            cards.hidden = !cardMode;
            scrollWrap.hidden = cardMode;
            toggleBtn.textContent = cardMode ? "切换表格" : "切换卡片";
        };
        toggleBtn.onclick = () => {
            cardMode = !cardMode;
            syncTableMode();
        };
        syncTableMode();

        toolbar.append(countLabel, toggleBtn);
        shell.append(toolbar, cards, scrollWrap);
    }

    chapter.replaceChildren(template.content);

    // 3. Build inline quick-jump chips + floating TOC drawer with active section tracking
    const headings = [...chapter.querySelectorAll("h2, h3, h4")].slice(1);
    const tocFab = document.getElementById("toc-fab");
    const tocFabLabel = document.getElementById("toc-fab-label");
    const tocDrawer = document.getElementById("toc-drawer");
    const tocBackdrop = document.getElementById("toc-backdrop");
    const tocList = document.getElementById("toc-list");
    const tocClose = document.getElementById("toc-close");

    function setTocOpen(open) {
        tocDrawer.hidden = !open;
        tocBackdrop.hidden = !open;
    }
    if (headings.length) {
        const inlineCard = document.createElement("div");
        inlineCard.className = "inline-toc";
        const inlineTitle = document.createElement("div");
        inlineTitle.className = "inline-toc-title";
        inlineTitle.textContent = "快速跳转";
        const chips = document.createElement("div");
        chips.className = "inline-toc-chips";

        const drawerButtons = [];
        headings.forEach((h, idx) => {
            h.id = h.id || `sec-h-${idx}`;
            if (h.tagName !== "H4") {
                const chip = document.createElement("button");
                chip.type = "button";
                chip.className = "toc-chip";
                chip.textContent = h.textContent;
                chip.onclick = () => h.scrollIntoView({ behavior: "smooth", block: "start" });
                chips.append(chip);
            }
            const item = document.createElement("button");
            item.type = "button";
            item.className = "toc-item" + (h.tagName === "H4" ? " depth-4" : "");
            item.textContent = h.textContent;
            item.onclick = () => {
                setTocOpen(false);
                h.scrollIntoView({ behavior: "smooth", block: "start" });
            };
            tocList.append(item);
            drawerButtons.push({ heading: h, button: item });
        });

        inlineCard.append(inlineTitle, chips);
        const firstH = chapter.querySelector("h1, h2");
        if (firstH) firstH.after(inlineCard);
        else chapter.prepend(inlineCard);

        tocFab.hidden = false;
        tocFab.onclick = () => setTocOpen(true);
        tocBackdrop.onclick = () => setTocOpen(false);
        tocClose.onclick = () => setTocOpen(false);

        const updateActiveHeading = () => {
            let activeIdx = 0;
            for (let i = 0; i < drawerButtons.length; i++) {
                const rect = drawerButtons[i].heading.getBoundingClientRect();
                if (rect.top <= 96) activeIdx = i;
            }
            drawerButtons.forEach((entry, i) => entry.button.classList.toggle("active", i === activeIdx));
            tocFabLabel.textContent = drawerButtons[activeIdx]?.heading.textContent || "大纲";
        };
        window.addEventListener("scroll", updateActiveHeading, { passive: true });
        updateActiveHeading();
    }

    // Reading progress bar
    const progressFill = document.getElementById("read-progress-fill");
    const updateProgress = () => {
        const doc = document.documentElement;
        const max = Math.max(1, doc.scrollHeight - window.innerHeight);
        const pct = Math.min(100, Math.max(0, (window.scrollY / max) * 100));
        progressFill.style.width = pct.toFixed(1) + "%";
    };
    window.addEventListener("scroll", updateProgress, { passive: true });
    updateProgress();

    // 4. Interactive Mermaid Node-Chain Focus Helper
    function parseGraphEdges(code) {
        const edges = [];
        const lines = code.split(/\r?\n/);
        const edgeRe = /([A-Za-z0-9_-]+)(?:\[[^\]]*\]|\([^)]*\)|\{[^}]*\})?\s*(?:<-->|<->|-->|---|-.->|==>|--[^>]*-->)(?:\s*\|[^|]*\|)?\s*(?=([A-Za-z0-9_-]+))/g;
        for (const raw of lines) {
            const line = raw.trim();
            if (!line || line.startsWith("%%") || /^(?:flowchart|graph|subgraph|end|classDef|class|style|linkStyle)\b/i.test(line)) continue;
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
        // Mermaid v10/v11 node ids look like: flowchart-<nodeId>-<num>
        const m = /^flowchart-([A-Za-z0-9_]+)-\d+$/.exec(id);
        return m ? m[1] : id;
    }

    function bindNodeFocus(svg, edges, onFocusChange) {
        const nodes = [...svg.querySelectorAll(".node")];
        const byKey = new Map();
        for (const n of nodes) {
            const key = extractNodeKey(n);
            byKey.set(key, n);
        }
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
                    pid.includes(`_${key}_0`) ||
                    [...upstream, ...downstream].some((nb) => pid.includes(key) && pid.includes(nb));
                p.classList.toggle("is-linked-edge", linked);
            }
            const label = (byKey.get(key)?.textContent || key).replace(/\s+/g, " ").trim();
            onFocusChange({
                key,
                label,
                upCount: upstream.size,
                downCount: downstream.size,
            });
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
            applyFocus,
            suppressClicks(ms) {
                suppressClicksUntil = Math.max(suppressClicksUntil, Date.now() + ms);
            },
        };
    }

    // 5. Fullscreen Interactive Diagram Lightbox
    //    True focal-point pinch-zoom, smooth 2->1 finger handoff, inertial pan,
    //    double-tap focal zoom, soft bounds, and crisp vector re-rasterization.
    const lb = document.getElementById("lightbox");
    const lbTitle = document.getElementById("lb-title");
    const lbStage = document.getElementById("lb-stage");
    const lbCanvas = document.getElementById("lb-canvas");
    const lbScale = document.getElementById("lb-scale");
    const lbRotateBtn = document.getElementById("lb-rotate");
    const lbFocusBar = document.getElementById("lb-focus-bar");
    const lbFocusText = document.getElementById("lb-focus-text");
    const lbFocusClear = document.getElementById("lb-focus-clear");

    let tx = 0, ty = 0, scale = 1, fitScale = 1, rotated = false;
    let svgW = 600, svgH = 400;
    let lbFocusCtrl = null;
    let inertiaRaf = 0;
    let animateTimer = 0;

    const MIN_SCALE_RATIO = 0.72; // relative to fitScale
    const MAX_SCALE = 5.2;

    function minAllowedScale() {
        return Math.min(0.22, fitScale * MIN_SCALE_RATIO);
    }

    function stopInertia() {
        if (inertiaRaf) {
            cancelAnimationFrame(inertiaRaf);
            inertiaRaf = 0;
        }
    }

    function clampPan() {
        const rw = lbStage.clientWidth || 360;
        const rh = lbStage.clientHeight || 600;
        const visW = (rotated ? svgH : svgW) * scale;
        const visH = (rotated ? svgW : svgH) * scale;
        const maxX = Math.max(60, (visW + rw) / 2 - 72);
        const maxY = Math.max(60, (visH + rh) / 2 - 72);
        tx = Math.max(-maxX, Math.min(maxX, tx));
        ty = Math.max(-maxY, Math.min(maxY, ty));
    }

    function renderTransform(animate) {
        clampPan();
        clearTimeout(animateTimer);
        if (animate) {
            lbCanvas.classList.add("animating");
            animateTimer = setTimeout(() => lbCanvas.classList.remove("animating"), 240);
        } else {
            lbCanvas.classList.remove("animating");
        }
        const rot = rotated ? " rotate(90deg)" : "";
        lbCanvas.style.transform = `translate3d(${tx.toFixed(1)}px, ${ty.toFixed(1)}px, 0) scale(${scale.toFixed(4)})${rot}`;
        const rel = scale / Math.max(0.05, fitScale);
        lbScale.textContent = Math.abs(rel - 1) < 0.06 ? "全览" : `${Math.round(scale * 100)}%`;
        lbRotateBtn.classList.toggle("active", rotated);
    }

    function stagePointFromClient(clientX, clientY) {
        const r = lbStage.getBoundingClientRect();
        return {
            x: clientX - (r.left + r.width / 2),
            y: clientY - (r.top + r.height / 2),
        };
    }

    function zoomAroundPoint(targetScale, focalX, focalY, animate) {
        const next = Math.min(MAX_SCALE, Math.max(minAllowedScale(), targetScale));
        const ratio = next / scale;
        tx = focalX - (focalX - tx) * ratio;
        ty = focalY - (focalY - ty) * ratio;
        scale = next;
        renderTransform(animate);
    }

    function computeFitScale() {
        const rw = Math.max(160, lbStage.clientWidth - 28);
        const rh = Math.max(160, lbStage.clientHeight - 28);
        const targetW = rotated ? svgH : svgW;
        const targetH = rotated ? svgW : svgH;
        fitScale = Math.min(2.0, Math.max(0.18, Math.min(rw / targetW, rh / targetH)));
        return { rw, rh };
    }

    function fitLightboxDiagram(animate, preferReadable) {
        stopInertia();
        const svg = lbCanvas.querySelector("svg");
        if (!svg) return;
        const vb = svg.viewBox && svg.viewBox.baseVal;
        svgW = (vb && vb.width) || svg.getBoundingClientRect().width || 600;
        svgH = (vb && vb.height) || svg.getBoundingClientRect().height || 400;
        svg.style.width = svgW + "px";
        svg.style.height = svgH + "px";
        const { rw } = computeFitScale();
        if (preferReadable && !rotated && fitScale < 0.56) {
            // Wide upright flowcharts open at a comfortable readable scale anchored at the flow start
            scale = Math.min(0.88, Math.max(0.62, fitScale * 2.15));
            const visW = svgW * scale;
            tx = Math.max(0, (visW - rw) / 2 - 18);
            ty = 0;
        } else {
            scale = fitScale;
            tx = 0;
            ty = 0;
        }
        renderTransform(animate);
    }

    function openLightbox(title, svgMarkup, edges) {
        stopInertia();
        document.body.style.overflow = "hidden";
        lbTitle.textContent = title;
        lbCanvas.innerHTML = svgMarkup;
        rotated = false;
        lbFocusBar.hidden = true;
        lb.hidden = false;
        const svg = lbCanvas.querySelector("svg");
        if (svg) {
            lbFocusCtrl = bindNodeFocus(svg, edges, (info) => {
                if (!info) {
                    lbFocusBar.hidden = true;
                } else {
                    lbFocusText.textContent = `聚焦：${info.label}（上游 ${info.upCount} · 下游 ${info.downCount}）`;
                    lbFocusBar.hidden = false;
                }
            });
        }
        requestAnimationFrame(() => fitLightboxDiagram(false, true));
    }

    document.getElementById("lb-close").onclick = () => {
        stopInertia();
        document.body.style.overflow = "";
        lb.hidden = true;
    };
    document.getElementById("lb-zoom-in").onclick = () => {
        stopInertia();
        zoomAroundPoint(scale * 1.38, 0, 0, true);
    };
    document.getElementById("lb-zoom-out").onclick = () => {
        stopInertia();
        zoomAroundPoint(scale / 1.38, 0, 0, true);
    };
    document.getElementById("lb-reset").onclick = () => {
        stopInertia();
        const nearFit = Math.abs(scale - fitScale) / Math.max(0.05, fitScale) < 0.08;
        if (nearFit && fitScale < 0.72) {
            fitLightboxDiagram(true, true);
        } else {
            fitLightboxDiagram(true, false);
        }
    };
    lbRotateBtn.onclick = () => {
        stopInertia();
        rotated = !rotated;
        fitLightboxDiagram(true, false);
    };
    lbFocusClear.onclick = () => lbFocusCtrl?.clearFocus();

    // Native-grade Touch Gesture Engine (authoritative e.touches, focal pinch, inertia, double-tap)
    let mode = "none"; // "pan" | "pinch" | "none"
    let touchStartX = 0, touchStartY = 0, touchStartTime = 0, touchMoved = false, hadMultiTouch = false;
    let lastX = 0, lastY = 0, lastMoveTime = 0;
    let velX = 0, velY = 0;
    let pinchStartDist = 1, pinchStartScale = 1, lastMidX = 0, lastMidY = 0;
    let lastTapTime = 0, lastTapX = 0, lastTapY = 0;

    function startInertia() {
        stopInertia();
        let vx = velX;
        let vy = velY;
        const speed = Math.hypot(vx, vy);
        if (speed < 0.12) return;
        let prevTs = performance.now();
        const step = (now) => {
            const dt = Math.min(32, Math.max(4, now - prevTs));
            prevTs = now;
            const decay = Math.pow(0.915, dt / 16);
            vx *= decay;
            vy *= decay;
            tx += vx * dt;
            ty += vy * dt;
            renderTransform(false);
            if (Math.hypot(vx, vy) > 0.035) {
                inertiaRaf = requestAnimationFrame(step);
            } else {
                inertiaRaf = 0;
            }
        };
        inertiaRaf = requestAnimationFrame(step);
    }

    lbStage.addEventListener("touchstart", (e) => {
        stopInertia();
        lbCanvas.classList.remove("animating");
        const count = e.touches.length;
        if (count === 1) {
            const t = e.touches[0];
            mode = "pan";
            touchStartX = lastX = t.clientX;
            touchStartY = lastY = t.clientY;
            touchStartTime = lastMoveTime = performance.now();
            touchMoved = false;
            hadMultiTouch = false;
            velX = 0;
            velY = 0;
        } else if (count >= 2) {
            e.preventDefault();
            const a = e.touches[0], b = e.touches[1];
            mode = "pinch";
            hadMultiTouch = true;
            touchMoved = true;
            velX = 0;
            velY = 0;
            pinchStartDist = Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY) || 1;
            pinchStartScale = scale;
            lastMidX = (a.clientX + b.clientX) / 2;
            lastMidY = (a.clientY + b.clientY) / 2;
            lbFocusCtrl?.suppressClicks(450);
        }
    }, { passive: false });

    lbStage.addEventListener("touchmove", (e) => {
        const count = e.touches.length;
        if (count >= 2) {
            e.preventDefault();
            const a = e.touches[0], b = e.touches[1];
            const dist = Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY) || 1;
            const midX = (a.clientX + b.clientX) / 2;
            const midY = (a.clientY + b.clientY) / 2;
            if (mode !== "pinch") {
                mode = "pinch";
                hadMultiTouch = true;
                touchMoved = true;
                pinchStartDist = dist;
                pinchStartScale = scale;
                lastMidX = midX;
                lastMidY = midY;
                return;
            }
            const nextScale = Math.min(MAX_SCALE, Math.max(minAllowedScale(), pinchStartScale * (dist / pinchStartDist)));
            const focal = stagePointFromClient(midX, midY);
            const ratio = nextScale / scale;
            tx = focal.x - (focal.x - tx) * ratio + (midX - lastMidX);
            ty = focal.y - (focal.y - ty) * ratio + (midY - lastMidY);
            scale = nextScale;
            lastMidX = midX;
            lastMidY = midY;
            renderTransform(false);
        } else if (count === 1 && mode === "pan") {
            const t = e.touches[0];
            const dx = t.clientX - lastX;
            const dy = t.clientY - lastY;
            if (!touchMoved && Math.hypot(t.clientX - touchStartX, t.clientY - touchStartY) > 7) {
                touchMoved = true;
                lbFocusCtrl?.suppressClicks(400);
            }
            if (touchMoved) {
                e.preventDefault();
                const now = performance.now();
                const dt = Math.max(4, now - lastMoveTime);
                velX = velX * 0.55 + (dx / dt) * 0.45;
                velY = velY * 0.55 + (dy / dt) * 0.45;
                lastMoveTime = now;
                tx += dx;
                ty += dy;
                lastX = t.clientX;
                lastY = t.clientY;
                renderTransform(false);
            }
        }
    }, { passive: false });

    lbStage.addEventListener("touchend", (e) => {
        const remaining = e.touches.length;
        if (remaining === 1) {
            // Seamless 2 -> 1 finger handoff with zero jump
            const t = e.touches[0];
            mode = "pan";
            lastX = t.clientX;
            lastY = t.clientY;
            lastMoveTime = performance.now();
            velX = 0;
            velY = 0;
            return;
        }
        if (remaining === 0) {
            const wasTap = !touchMoved && !hadMultiTouch && (performance.now() - touchStartTime) < 320;
            if (wasTap) {
                const now = performance.now();
                const tapDist = Math.hypot(touchStartX - lastTapX, touchStartY - lastTapY);
                if (now - lastTapTime < 280 && tapDist < 32) {
                    // Double-tap focal zoom toggle
                    e.preventDefault();
                    lbFocusCtrl?.suppressClicks(400);
                    lastTapTime = 0;
                    const focal = stagePointFromClient(touchStartX, touchStartY);
                    const targetZoom = Math.max(1.05, fitScale * 2.35);
                    if (scale < targetZoom * 0.85) {
                        zoomAroundPoint(targetZoom, focal.x, focal.y, true);
                    } else {
                        fitLightboxDiagram(true, false);
                    }
                } else {
                    lastTapTime = now;
                    lastTapX = touchStartX;
                    lastTapY = touchStartY;
                }
            } else if (touchMoved && !hadMultiTouch && (performance.now() - lastMoveTime) < 90) {
                startInertia();
            }
            mode = "none";
        }
    }, { passive: false });

    lbStage.addEventListener("touchcancel", () => {
        stopInertia();
        mode = "none";
    });

    // Mouse / wheel fallback for desktop & emulator testing
    let mouseDragging = false, mouseMoved = false, mX = 0, mY = 0;
    lbStage.addEventListener("mousedown", (e) => {
        if (e.button !== 0) return;
        stopInertia();
        mouseDragging = true;
        mouseMoved = false;
        mX = e.clientX;
        mY = e.clientY;
    });
    window.addEventListener("mousemove", (e) => {
        if (!mouseDragging) return;
        const dx = e.clientX - mX;
        const dy = e.clientY - mY;
        if (!mouseMoved && Math.hypot(dx, dy) > 6) {
            mouseMoved = true;
            lbFocusCtrl?.suppressClicks(350);
        }
        if (mouseMoved) {
            tx += dx;
            ty += dy;
            mX = e.clientX;
            mY = e.clientY;
            renderTransform(false);
        }
    });
    window.addEventListener("mouseup", () => { mouseDragging = false; });
    lbStage.addEventListener("wheel", (e) => {
        e.preventDefault();
        stopInertia();
        const focal = stagePointFromClient(e.clientX, e.clientY);
        const factor = e.deltaY < 0 ? 1.18 : 1 / 1.18;
        zoomAroundPoint(scale * factor, focal.x, focal.y, false);
    }, { passive: false });

    // 6. Render Mermaid Diagrams with Custom Cohesive Theme + Node Focus + Lightbox Launch
    const blocks = [...chapter.querySelectorAll("pre > code.language-mermaid")];
    if (!blocks.length) return;
    const library = document.createElement("script");
    library.src = "mermaid.min.js";
    library.onload = async () => {
        mermaid.initialize({
            startOnLoad: false,
            securityLevel: "strict",
            suppressErrorRendering: true,
            theme: "base",
            themeVariables: {
                darkMode: isDark,
                background: cssVar("--diagram-bg", isDark ? "#101821" : "#f8fbfa"),
                primaryColor: cssVar("--node-fill", isDark ? "#182432" : "#ffffff"),
                primaryTextColor: cssVar("--ink", isDark ? "#edf3f8" : "#16221e"),
                primaryBorderColor: cssVar("--node-stroke", isDark ? "#58d5a8" : "#188668"),
                lineColor: cssVar("--edge-stroke", isDark ? "#7f9bb3" : "#5b7970"),
                secondaryColor: cssVar("--accent-soft", isDark ? "#1c2d3b" : "#ebf5f1"),
                tertiaryColor: cssVar("--card-solid", isDark ? "#151e28" : "#ffffff"),
                fontFamily: '-apple-system, BlinkMacSystemFont, "PingFang SC", "Noto Sans SC", system-ui, sans-serif',
                fontSize: "13.5px",
            },
            flowchart: {
                htmlLabels: false,
                useMaxWidth: false,
                curve: "basis",
                padding: 14,
                nodeSpacing: 34,
                rankSpacing: 46,
                wrappingWidth: 280,
            },
        });

        for (const [index, block] of blocks.entries()) {
            const data = block.textContent;
            const edges = parseGraphEdges(data);
            const pre = block.parentElement;
            try {
                const { svg } = await mermaid.render("diagram-" + index, data);
                const figure = document.createElement("figure");
                figure.className = "diagram-card";

                const head = document.createElement("div");
                head.className = "diagram-head";
                const meta = document.createElement("div");
                meta.className = "diagram-meta";
                const title = document.createElement("span");
                title.className = "diagram-title";
                const diagramTitle = `架构图 ${index + 1}`;
                title.textContent = diagramTitle;
                const sub = document.createElement("span");
                sub.className = "diagram-sub";
                sub.textContent = "点节点聚焦上下游 · 可全屏缩放横看";
                meta.append(title, sub);

                const actions = document.createElement("div");
                actions.className = "diagram-actions";
                const srcBtn = document.createElement("button");
                srcBtn.type = "button";
                srcBtn.className = "pill-btn subtle";
                srcBtn.textContent = "源码";
                const fullBtn = document.createElement("button");
                fullBtn.type = "button";
                fullBtn.className = "pill-btn";
                fullBtn.textContent = "全屏探索 ⤢";
                actions.append(srcBtn, fullBtn);
                head.append(meta, actions);

                const viewport = document.createElement("div");
                viewport.className = "diagram-viewport";
                viewport.innerHTML = svg;
                const graphic = viewport.querySelector("svg");
                if (graphic) {
                    // Round node boxes gently for Liquid Glass visual consistency
                    for (const rect of graphic.querySelectorAll(".node rect")) {
                        rect.setAttribute("rx", "10");
                        rect.setAttribute("ry", "10");
                    }
                }

                const focusStrip = document.createElement("div");
                focusStrip.className = "diagram-focus-strip";
                focusStrip.hidden = true;
                const focusLabel = document.createElement("span");
                const focusReset = document.createElement("button");
                focusReset.type = "button";
                focusReset.className = "pill-btn";
                focusReset.textContent = "重置";
                focusStrip.append(focusLabel, focusReset);

                const sourceWrap = document.createElement("div");
                sourceWrap.className = "diagram-source-wrap";
                sourceWrap.hidden = true;
                pre.replaceWith(figure);
                sourceWrap.append(pre);
                srcBtn.onclick = () => {
                    sourceWrap.hidden = !sourceWrap.hidden;
                    srcBtn.textContent = sourceWrap.hidden ? "源码" : "收起";
                };

                figure.append(head, viewport, focusStrip, sourceWrap);

                // Size SVG cleanly AFTER figure is attached so viewport.clientWidth is accurate
                if (graphic) {
                    const vb = graphic.viewBox && graphic.viewBox.baseVal;
                    const availW = Math.max(280, (viewport.clientWidth || window.innerWidth - 36) - 20);
                    if (vb && vb.width > 0) {
                        const naturalW = vb.width;
                        // Fit compact/vertical diagrams cleanly into the card width; keep wide LR diagrams readable with horizontal scroll
                        const targetW = naturalW <= availW * 1.25
                            ? availW
                            : Math.min(Math.max(availW * 1.65, naturalW * 0.78), 960);
                        graphic.style.width = Math.round(targetW) + "px";
                    } else {
                        graphic.style.width = availW + "px";
                    }
                }
                const styledSvg = viewport.innerHTML;

                if (graphic) {
                    const ctrl = bindNodeFocus(graphic, edges, (info) => {
                        if (!info) {
                            focusStrip.hidden = true;
                        } else {
                            focusLabel.textContent = `已聚焦：${info.label}（上游 ${info.upCount} → 下游 ${info.downCount}）`;
                            focusStrip.hidden = false;
                        }
                    });
                    focusReset.onclick = () => ctrl.clearFocus();
                }

                fullBtn.onclick = () => openLightbox(diagramTitle, styledSvg, edges);

                // Inline shortcut: 2-finger pinch or double-tap on the diagram card opens fullscreen Lightbox directly
                let cardTapTime = 0, cardTapX = 0, cardTapY = 0;
                viewport.addEventListener("touchstart", (ev) => {
                    if (ev.touches.length >= 2) {
                        ev.preventDefault();
                        openLightbox(diagramTitle, styledSvg, edges);
                    }
                }, { passive: false });
                viewport.addEventListener("touchend", (ev) => {
                    if (ev.changedTouches.length === 1 && ev.touches.length === 0) {
                        const t = ev.changedTouches[0];
                        const now = performance.now();
                        if (now - cardTapTime < 280 && Math.hypot(t.clientX - cardTapX, t.clientY - cardTapY) < 32) {
                            cardTapTime = 0;
                            openLightbox(diagramTitle, styledSvg, edges);
                        } else {
                            cardTapTime = now;
                            cardTapX = t.clientX;
                            cardTapY = t.clientY;
                        }
                    }
                }, { passive: true });
            } catch (error) {
                const note = document.createElement("p");
                note.textContent = "这张图未能绘制，以下保留图表原文：";
                pre.before(note);
            }
        }
    };
    document.head.append(library);
})();
