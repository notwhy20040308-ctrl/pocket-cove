export const pairingCss = `  /* ===== HERO PAIRING STUDIO (ABOVE THE FOLD) ===== */
  .hero-grid {
    display: grid;
    grid-template-columns: 314px minmax(0, 1fr);
    gap: 24px;
    align-items: start;
  }
  @media (max-width: 800px) {
    .hero-grid { grid-template-columns: 1fr; }
  }

  .qr-stage {
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 11px;
    padding: 16px 14px 14px;
    border-radius: calc(var(--radius-card) - 4px);
    background: var(--surface-sub);
    border: 1px solid var(--border);
  }
  .qr-bezel {
    position: relative;
    width: 224px;
    height: 224px;
    padding: 10px;
    border-radius: 20px;
    background: var(--qr-shell);
    box-shadow: var(--shadow-qr);
    display: grid;
    place-items: center;
  }
  :root[data-skin="paper"] .qr-bezel {
    border-radius: 6px;
    border: 1px solid var(--border-strong);
    padding: 9px;
  }
  .qr-tape {
    display: var(--tape-display);
    position: absolute;
    top: -8px;
    left: 50%;
    transform: translateX(-50%) rotate(-1.5deg);
    width: 72px;
    height: 15px;
    background: var(--tape-color);
    border-radius: 2px;
    pointer-events: none;
  }
  .qr-inner {
    position: relative;
    width: 100%;
    height: 100%;
    padding: 4px;
    border-radius: 13px;
    background: #FFFFFF;
    display: grid;
    place-items: center;
  }
  :root[data-skin="paper"] .qr-inner {
    border-radius: 3px;
  }
  :root[data-skin="glass"] .qr-inner::before,
  :root[data-skin="glass"] .qr-inner::after {
    content: "";
    position: absolute;
    width: 16px;
    height: 16px;
    border-color: var(--qr-corner);
    border-style: solid;
    pointer-events: none;
    opacity: 0.72;
  }
  :root[data-skin="glass"] .qr-inner::before {
    top: 5px;
    left: 5px;
    border-width: 2px 0 0 2px;
    border-top-left-radius: 6px;
  }
  :root[data-skin="glass"] .qr-inner::after {
    bottom: 5px;
    right: 5px;
    border-width: 0 2px 2px 0;
    border-bottom-right-radius: 6px;
  }
  .qr-wrap {
    width: 100%;
    height: 100%;
    display: grid;
    place-items: center;
  }
  .qr-wrap svg {
    width: 100%;
    height: 100%;
    display: block;
    border-radius: 3px;
  }

  .qr-endpoint {
    font-family: var(--font-mono);
    font-size: 11px;
    color: var(--text-muted);
    opacity: 0.8;
    max-width: 100%;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  /* Address pills + collapsible "+N" extra popover (subdued metadata under QR) */
  .addr-bar {
    position: relative;
    width: 100%;
    display: flex;
    flex-wrap: wrap;
    justify-content: center;
    gap: 5px;
  }
  .pill {
    padding: 3.5px 8px;
    border-radius: var(--radius-pill);
    font-size: 11px;
    font-weight: 550;
    border: 1px solid var(--border);
    background: transparent;
    color: var(--text-muted);
    gap: 4px;
  }
  :root[data-skin="paper"] .pill {
    border-radius: 6px;
  }
  .pill.active {
    background: var(--surface-elev);
    border-color: var(--border-strong);
    color: var(--text);
    font-weight: 620;
  }
  .pill-rec {
    font-size: 9.5px;
    font-weight: 650;
    padding: 1px 5px;
    border-radius: var(--radius-pill);
    background: var(--accent-soft);
    color: var(--accent);
    line-height: 1.25;
  }
  .more-wrap {
    position: relative;
  }
  .more-menu {
    position: absolute;
    top: calc(100% + 6px);
    right: 0;
    min-width: 218px;
    padding: 6px;
    border-radius: var(--radius-panel);
    background: var(--surface-elev);
    border: 1px solid var(--border-strong);
    box-shadow: var(--shadow-card);
    backdrop-filter: var(--glass-blur);
    -webkit-backdrop-filter: var(--glass-blur);
    z-index: 20;
    display: flex;
    flex-direction: column;
    gap: 3px;
  }
  .more-menu button {
    width: 100%;
    justify-content: space-between;
    border-color: transparent;
    background: transparent;
    padding: 6px 9px;
    font-size: 12px;
    font-family: var(--font-mono);
    color: var(--text);
  }
  .more-menu button:hover {
    background: var(--surface-hover);
  }
  .more-menu button.active {
    background: var(--accent-soft);
    color: var(--accent);
  }
  .more-tag {
    font-family: var(--font-sans);
    font-size: 10.5px;
    color: var(--text-muted);
  }

  .uri-action {
    width: 100%;
    display: flex;
    flex-direction: column;
    gap: 5px;
    padding-top: 2px;
  }
  .uri-copy-btn {
    width: 100%;
    height: 33px;
    border-radius: var(--radius-pill);
    background: var(--surface);
    border: 1px solid var(--border-strong);
    color: var(--text-muted);
    font-size: 12px;
    font-weight: 600;
  }
  .uri-copy-btn:hover {
    background: var(--surface-hover);
    color: var(--text);
  }
  :root[data-skin="paper"] .uri-copy-btn {
    border-radius: var(--radius-ctrl);
  }
  .uri-preview {
    font-family: var(--font-mono);
    font-size: 10.5px;
    color: var(--text-muted);
    text-align: center;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    opacity: 0.92;
    padding: 0 4px;
  }

  /* ===== RIGHT CONTROL STACK ===== */
  .right-stack {
    display: flex;
    flex-direction: column;
    gap: 12px;
    min-width: 0;
  }
  .hero-lead {
    display: flex;
    flex-direction: column;
    gap: 9px;
    padding: 2px 2px 2px;
  }
  .hero-title-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    flex-wrap: wrap;
  }
  .hero-headline {
    margin: 0;
    font-family: var(--font-display);
    font-size: 20px;
    font-weight: 720;
    letter-spacing: -0.02em;
    line-height: 1.25;
  }
  .hero-scan-callout {
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 11px 14px;
    border-radius: var(--radius-panel);
    background: var(--accent-soft);
    border: 1px solid var(--accent-border);
    color: var(--text);
    box-shadow: var(--specular);
  }
  .hero-scan-icon {
    width: 28px;
    height: 28px;
    border-radius: 9px;
    background: var(--accent);
    color: var(--accent-fg);
    display: grid;
    place-items: center;
    flex-shrink: 0;
  }
  :root[data-skin="paper"] .hero-scan-icon {
    border-radius: 6px;
  }
  .hero-scan-icon svg {
    width: 16px;
    height: 16px;
  }
  .hero-tip {
    margin: 0;
    font-size: 13.5px;
    font-weight: 640;
    color: var(--text);
    line-height: 1.4;
  }
  .demo-note {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    padding: 3.5px 9px;
    border-radius: var(--radius-pill);
    background: var(--surface-sub);
    border: 1px solid var(--border);
    font-size: 11px;
    color: var(--text-muted);
    line-height: 1.3;
  }
  :root[data-skin="paper"] .demo-note {
    border-radius: 6px;
  }
  .demo-dot {
    width: 5px;
    height: 5px;
    border-radius: 50%;
    background: var(--text-muted);
    opacity: 0.72;
    flex-shrink: 0;
  }

  /* ===== LIVE PHONE HANDSHAKE BANNER ===== */
  .pair-success-banner {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    flex-wrap: wrap;
    margin-bottom: 18px;
    padding: 12px 15px;
    border-radius: var(--radius-panel);
    background: var(--ok-soft);
    border: 1px solid color-mix(in srgb, var(--ok) 40%, transparent);
    color: var(--ok);
    box-shadow: var(--specular);
  }
  .pair-success-main {
    display: flex;
    align-items: center;
    gap: 10px;
    min-width: 0;
    flex: 1 1 240px;
  }
  .pair-success-icon {
    width: 24px;
    height: 24px;
    border-radius: 50%;
    background: var(--ok);
    color: var(--accent-fg);
    display: grid;
    place-items: center;
    flex-shrink: 0;
  }
  :root[data-skin="paper"] .pair-success-icon {
    border-radius: 6px;
  }
  .pair-success-icon svg {
    width: 14px;
    height: 14px;
  }
  .pair-success-text {
    font-size: 13.5px;
    font-weight: 680;
    line-height: 1.4;
    color: var(--text);
  }

  /* ===== HEADER UPDATE BANNER ===== */
  .update-banner {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    flex-wrap: wrap;
    margin-bottom: 14px;
    padding: 10px 14px;
    border-radius: var(--radius-panel);
    background: var(--surface);
    border: 1px solid var(--border-strong);
    box-shadow: var(--specular);
    backdrop-filter: var(--glass-blur);
    -webkit-backdrop-filter: var(--glass-blur);
    font-size: 12.5px;
    color: var(--text);
  }
  .update-banner.ok {
    background: var(--ok-soft);
    border-color: color-mix(in srgb, var(--ok) 36%, transparent);
  }
  .update-banner.warn {
    background: var(--warn-soft);
    border-color: color-mix(in srgb, var(--warn) 38%, transparent);
  }
  .update-banner.err {
    background: var(--err-soft);
    border-color: color-mix(in srgb, var(--err) 38%, transparent);
  }
  .update-banner-main {
    display: flex;
    align-items: center;
    gap: 10px;
    flex-wrap: wrap;
    min-width: 0;
    flex: 1 1 240px;
    font-weight: 600;
  }

  /* ===== 3-STEP ONBOARDING FLOW HEADINGS ===== */
  .step-group {
    display: flex;
    flex-direction: column;
    gap: 9px;
  }
  .step-heading {
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 2px 2px 0;
  }
  .step-heading-center {
    justify-content: center;
    width: 100%;
    padding: 0 0 2px;
  }
  .step-badge {
    width: 20px;
    height: 20px;
    border-radius: 50%;
    background: var(--accent-soft);
    border: 1px solid var(--accent-border);
    color: var(--accent);
    font-size: 11px;
    font-weight: 740;
    display: inline-grid;
    place-items: center;
    flex-shrink: 0;
    font-variant-numeric: tabular-nums;
  }
  :root[data-skin="paper"] .step-badge {
    border-radius: 5px;
  }
  .step-label {
    font-size: 12px;
    font-weight: 680;
    color: var(--text-muted);
    letter-spacing: 0.01em;
  }

`;
