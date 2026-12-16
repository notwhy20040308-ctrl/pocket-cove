export const networkStatusCss = `  /* Conditional blocking firewall rules card (hidden unless block rule detected) */
  .fw-block-box {
    padding: 11px 13px;
    border-radius: var(--radius-ctrl);
    background: var(--warn-soft);
    border: 1px solid color-mix(in srgb, var(--warn) 34%, transparent);
    display: flex;
    flex-direction: column;
    gap: 9px;
  }
  .fw-block-title {
    font-size: 12.5px;
    font-weight: 680;
    color: var(--warn);
    line-height: 1.35;
  }
  .fw-block-desc {
    margin: 0;
    font-size: 12px;
    color: var(--text);
    line-height: 1.5;
  }
  .fw-block-list {
    display: flex;
    flex-direction: column;
    gap: 8px;
  }
  .fw-block-item {
    padding: 8px 10px;
    border-radius: 9px;
    background: var(--surface);
    border: 1px solid var(--border);
    display: flex;
    flex-direction: column;
    gap: 6px;
  }
  .fw-block-rule-name {
    font-family: var(--font-mono);
    font-size: 11.5px;
    font-weight: 600;
    color: var(--text);
    word-break: break-word;
  }
  .fw-block-cmd-row {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 8px;
  }
  .fw-block-cmd-row .mono-code {
    flex: 1 1 220px;
    min-width: 0;
    font-size: 11px;
    padding: 6px 8px;
  }
  .fw-block-copy-btn {
    flex-shrink: 0;
    min-width: 114px;
  }
  .fw-block-hint {
    margin: 0;
    padding-inline-start: 1.45em;
    font-size: 12px;
    color: var(--text);
    opacity: 0.92;
    line-height: 1.55;
  }
  .fw-block-hint li + li {
    margin-top: 3px;
  }

  /* Compact sleek module tiles */
  .tile {
    padding: 13px 15px;
    border-radius: var(--radius-panel);
    background: var(--surface-sub);
    border: 1px solid var(--border);
    display: flex;
    flex-direction: column;
    gap: 10px;
  }
  #studioOutputPath { overflow-wrap: anywhere; }
  #studioCommands .mini { margin: 4px 0 8px; }
  #studioCommands .field-hint { margin-bottom: 6px; }

  #terminalConsent { overflow-wrap: anywhere; }
  #terminalAccount { font-weight: 600; }
  #terminalImpact { margin-top: 8px; font-size: 13px; }
  #terminalRequests .tile-row { border-top: 1px solid var(--border); margin-top: 12px; padding-top: 12px; }
  #terminalRequests strong { flex: 1 1 200px; }
  #terminalRequests label { display: flex; align-items: center; gap: 6px; cursor: pointer; }
  #terminalRequests input { accent-color: var(--accent); }
  #terminalRequests .banner { flex-basis: 100%; }
  #terminalReverse .tile-row, #peerTerminalActions .tile-row {
    flex-wrap: wrap; margin-top: 12px; padding-top: 12px; border-top: 1px solid var(--border);
  }
  #terminalReverse strong, #peerTerminalActions strong { flex: 1 1 160px; overflow-wrap: anywhere; }

  .tile-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    flex-wrap: wrap;
  }
  .tile-left {
    display: flex;
    align-items: center;
    gap: 9px;
    min-width: 0;
    flex: 1 1 200px;
  }
  .tile-label {
    font-size: 12px;
    font-weight: 660;
    color: var(--text-muted);
    white-space: nowrap;
  }
  .tile-title {
    font-size: 13px;
    font-weight: 660;
    color: var(--text);
    white-space: nowrap;
  }
  .mono-pill {
    flex: 1 1 130px;
    min-width: 0;
    padding: 5px 10px;
    border-radius: var(--radius-ctrl);
    background: var(--surface);
    border: 1px solid var(--border);
    font-family: var(--font-mono);
    font-size: 12px;
    color: var(--text);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .mono-code {
    padding: 8px 10px;
    border-radius: var(--radius-ctrl);
    background: var(--surface);
    border: 1px solid var(--border);
    font-family: var(--font-mono);
    font-size: 11.5px;
    color: var(--text);
    word-break: break-all;
    line-height: 1.45;
  }
  .btn-group {
    display: inline-flex;
    align-items: center;
    gap: 5px;
    flex-wrap: wrap;
  }

  /* Status dot & tag */
  .dot {
    width: 8px;
    height: 8px;
    border-radius: 50%;
    flex-shrink: 0;
    background: var(--text-muted);
  }
  .dot.ok, .dot.ready, .dot.pass { background: var(--ok); box-shadow: 0 0 0 3px var(--ok-soft); }
  .dot.warn { background: var(--warn); box-shadow: 0 0 0 3px var(--warn-soft); }
  .dot.err, .dot.issue, .dot.error { background: var(--err); box-shadow: 0 0 0 3px var(--err-soft); }
  .dot.neutral, .dot.not_configured, .dot.skipped { background: var(--text-muted); opacity: 0.65; }

  .tag {
    display: inline-flex;
    align-items: center;
    padding: 2px 8px;
    border-radius: var(--radius-pill);
    font-size: 11px;
    font-weight: 640;
    white-space: nowrap;
    flex-shrink: 0;
  }
  :root[data-skin="paper"] .tag { border-radius: 5px; }
  .tag.ok, .tag.ready, .tag.pass { background: var(--ok-soft); color: var(--ok); }
  .tag.warn { background: var(--warn-soft); color: var(--warn); }
  .tag.err, .tag.issue, .tag.error { background: var(--err-soft); color: var(--err); }
  .tag.neutral, .tag.not_configured, .tag.skipped { background: var(--muted-soft); color: var(--text-muted); }

  /* Inline confirmation / info sheet inside firewall tile */
  .sheet {
    padding: 11px 13px;
    border-radius: var(--radius-ctrl);
    background: var(--surface-elev);
    border: 1px solid var(--border-strong);
    display: flex;
    flex-direction: column;
    gap: 8px;
  }
  .sheet-title {
    font-size: 12.5px;
    font-weight: 680;
    color: var(--text);
  }
  .sheet-body {
    margin: 0;
    font-size: 12px;
    color: var(--text-muted);
    line-height: 1.5;
  }

  /* Compact adapter grid */
  .adapter-grid {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(195px, 1fr));
    gap: 8px;
  }
  .adapter-chip {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
    padding: 9px 11px;
    border-radius: var(--radius-ctrl);
    background: var(--surface);
    border: 1px solid var(--border);
    min-width: 0;
  }
  .adapter-meta {
    display: flex;
    align-items: center;
    gap: 8px;
    min-width: 0;
  }
  .adapter-text {
    display: flex;
    flex-direction: column;
    min-width: 0;
  }
  .adapter-name {
    font-size: 12.5px;
    font-weight: 660;
    line-height: 1.25;
  }
  .adapter-sub {
    font-size: 11px;
    color: var(--text-muted);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .diag-list {
    display: flex;
    flex-direction: column;
    gap: 6px;
    padding-top: 8px;
    border-top: 1px solid var(--border);
  }
  .diag-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    font-size: 12px;
    padding: 5px 8px;
    border-radius: 8px;
    background: var(--surface);
  }
  .diag-left {
    display: flex;
    align-items: center;
    gap: 8px;
    min-width: 0;
  }
  .diag-summary {
    color: var(--text-muted);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  /* ===== TAILSCALE 3-STEP 5G GUIDE ===== */
  .ts-guide {
    margin-top: 2px;
    padding: 8px 11px;
    border-radius: var(--radius-ctrl);
    background: var(--surface);
    border: 1px solid var(--border);
  }
  .ts-guide summary {
    cursor: pointer;
    font-size: 12px;
    font-weight: 640;
    color: var(--accent);
    user-select: none;
    list-style-position: outside;
    margin-inline-start: 14px;
  }
  .ts-guide[open] summary {
    margin-bottom: 7px;
  }
  .ts-guide-list {
    margin: 0;
    padding-inline-start: 18px;
    font-size: 12px;
    color: var(--text-muted);
    line-height: 1.55;
    display: flex;
    flex-direction: column;
    gap: 4px;
  }

  /* ===== PROGRESSIVE DISCLOSURE: ADVANCED TOOLS DRAWER ===== */
  details.advanced-ops {
    padding: 0;
    overflow: hidden;
  }
  .advanced-ops-summary {
    list-style: none;
    cursor: pointer;
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    padding: 16px 24px;
    user-select: none;
    transition: background var(--transition);
  }
  .advanced-ops-summary::-webkit-details-marker {
    display: none;
  }
  .advanced-ops-summary:hover {
    background: var(--surface-hover);
  }
  .advanced-ops-heading {
    display: inline-flex;
    align-items: center;
    gap: 9px;
    min-width: 0;
  }
  .advanced-ops-heading::before {
    content: "";
    width: 7px;
    height: 7px;
    border-right: 1.8px solid var(--text-muted);
    border-bottom: 1.8px solid var(--text-muted);
    transform: rotate(-45deg);
    transition: transform var(--transition);
    flex-shrink: 0;
  }
  details.advanced-ops[open] .advanced-ops-heading::before {
    transform: rotate(45deg);
  }
  .advanced-ops-body {
    display: flex;
    flex-direction: column;
    gap: 12px;
    padding: 0 24px 20px;
    border-top: 1px solid var(--border);
    padding-top: 16px;
  }
  @media (max-width: 640px) {
    .advanced-ops-summary { padding: 14px 16px; }
    .advanced-ops-body { padding: 12px 16px 16px; }
  }

`;

export const firewallHistoryCss = `  /* ===== FIREWALL HISTORY MODAL ===== */
  .modal-backdrop {
    position: fixed;
    inset: 0;
    z-index: 60;
    display: grid;
    place-items: center;
    padding: 20px;
    background: var(--modal-backdrop);
    backdrop-filter: var(--modal-backdrop-blur);
    -webkit-backdrop-filter: var(--modal-backdrop-blur);
  }
  .modal-card {
    width: min(640px, 100%);
    max-height: min(84vh, 740px);
    display: flex;
    flex-direction: column;
    border-radius: var(--radius-card);
    background: var(--surface-elev);
    border: 1px solid var(--border-strong);
    box-shadow: var(--shadow-card);
    backdrop-filter: var(--glass-blur);
    -webkit-backdrop-filter: var(--glass-blur);
    overflow: hidden;
  }
  .modal-head {
    display: flex;
    align-items: flex-start;
    justify-content: space-between;
    gap: 12px;
    padding: 18px 20px 14px;
    border-bottom: 1px solid var(--border);
  }
  :root[data-skin="paper"] .modal-head {
    border-bottom: 1px solid var(--border-strong);
  }
  .modal-head-text {
    display: flex;
    flex-direction: column;
    gap: 4px;
    min-width: 0;
  }
  .modal-title {
    margin: 0;
    font-family: var(--font-display);
    font-size: 16.5px;
    font-weight: 720;
    letter-spacing: -0.015em;
    color: var(--text);
    line-height: 1.25;
  }
  .modal-subtitle {
    margin: 0;
    font-size: 12px;
    color: var(--text-muted);
    line-height: 1.45;
  }
  .modal-banner-slot {
    padding: 12px 20px 0;
    display: flex;
    flex-direction: column;
    gap: 8px;
  }
  .modal-tip {
    padding: 9px 12px;
    border-radius: var(--radius-ctrl);
    background: var(--surface-sub);
    border: 1px solid var(--border);
    font-size: 12px;
    color: var(--text-muted);
    line-height: 1.5;
  }
  .modal-body {
    flex: 1 1 auto;
    min-height: 0;
    overflow-y: auto;
    padding: 14px 20px 18px;
    display: flex;
    flex-direction: column;
    gap: 10px;
  }
  .modal-empty {
    padding: 28px 16px;
    text-align: center;
    font-size: 12.5px;
    color: var(--text-muted);
    line-height: 1.6;
    border-radius: var(--radius-panel);
    background: var(--surface-sub);
    border: 1px dashed var(--border-strong);
  }
  .modal-foot {
    padding: 12px 20px 16px;
    border-top: 1px solid var(--border);
    display: flex;
    justify-content: center;
  }
  .fw-history-list {
    display: flex;
    flex-direction: column;
    gap: 10px;
  }
  .fw-hist-item {
    padding: 12px 14px;
    border-radius: var(--radius-panel);
    background: var(--surface-sub);
    border: 1px solid var(--border);
    display: flex;
    flex-direction: column;
    gap: 8px;
  }
  .fw-hist-top {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
    flex-wrap: wrap;
  }
  .fw-hist-badges {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    flex-wrap: wrap;
  }
  .fw-hist-kind {
    font-size: 12.5px;
    font-weight: 660;
    color: var(--text);
  }
  .fw-hist-port {
    font-family: var(--font-mono);
    font-size: 11px;
    color: var(--text-muted);
    padding: 1.5px 7px;
    border-radius: var(--radius-pill);
    background: var(--surface);
    border: 1px solid var(--border);
  }
  :root[data-skin="paper"] .fw-hist-port {
    border-radius: 5px;
  }
  .fw-hist-time {
    font-family: var(--font-mono);
    font-size: 11px;
    color: var(--text-muted);
    font-variant-numeric: tabular-nums;
    white-space: nowrap;
  }
  .fw-hist-name {
    font-family: var(--font-mono);
    font-size: 12px;
    font-weight: 600;
    color: var(--text);
    word-break: break-word;
    line-height: 1.4;
  }
  .fw-hist-cmd-row {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 8px;
    padding-top: 2px;
  }
  .fw-hist-cmd-row .mono-code {
    flex: 1 1 240px;
    min-width: 0;
    font-size: 11px;
    padding: 6px 9px;
  }
  .fw-hist-copy-btn {
    flex-shrink: 0;
    min-width: 156px;
  }
  @media (max-width: 640px) {
    .modal-backdrop { padding: 10px; }
    .modal-head, .modal-body, .modal-foot, .modal-banner-slot { padding-left: 14px; padding-right: 14px; }
  }`;
