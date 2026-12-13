export const chromeAndControlsCss = `  /* ===== HEADER ===== */
  .topbar {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    padding: 4px 2px 16px;
    flex-wrap: wrap;
  }
  :root[data-skin="paper"] .topbar {
    padding-bottom: 14px;
    margin-bottom: 16px;
    border-bottom: 2px double var(--border-strong);
  }
  .brand {
    display: flex;
    align-items: center;
    gap: 11px;
    min-width: 0;
  }
  .brand-emblem {
    width: 34px;
    height: 34px;
    flex-shrink: 0;
    display: grid;
    place-items: center;
    border-radius: 9px;
    overflow: hidden;
    box-shadow: 0 2px 8px rgba(0, 0, 0, 0.24), inset 0 0 0 1px rgba(255, 255, 255, 0.14);
  }
  :root[data-theme="light"] .brand-emblem {
    box-shadow: 0 2px 8px rgba(15, 23, 42, 0.12), inset 0 0 0 1px rgba(15, 23, 42, 0.08);
  }
  .brand-emblem img.brand-icon {
    width: 34px;
    height: 34px;
    display: block;
    object-fit: cover;
  }
  :root[data-theme="dark"] .brand-emblem img.brand-icon-day,
  :root[data-theme="light"] .brand-emblem img.brand-icon-night {
    display: none;
  }
  .brand-title {
    display: flex;
    align-items: center;
    gap: 9px;
    flex-wrap: wrap;
  }
  .brand-title h1 {
    margin: 0;
    font-family: var(--font-display);
    font-size: 19px;
    font-weight: 720;
    letter-spacing: -0.02em;
    line-height: 1.15;
  }
  .status-pill {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    padding: 3px 10px;
    border-radius: var(--radius-pill);
    font-size: 11.5px;
    font-weight: 600;
    background: var(--surface);
    color: var(--text-muted);
    border: 1px solid var(--border);
    backdrop-filter: var(--glass-blur);
    -webkit-backdrop-filter: var(--glass-blur);
    font-variant-numeric: tabular-nums;
  }
  .live-dot {
    width: 7px;
    height: 7px;
    border-radius: 50%;
    background: var(--ok);
    box-shadow: 0 0 0 3px var(--ok-soft);
    flex-shrink: 0;
  }
  .live-dot.offline {
    background: var(--err);
    box-shadow: 0 0 0 3px var(--err-soft);
  }

  .header-dock {
    display: flex;
    align-items: center;
    gap: 6px;
    flex-wrap: wrap;
  }
  .skin-switch {
    display: inline-flex;
    align-items: center;
    padding: 3px;
    border-radius: var(--radius-pill);
    background: var(--surface);
    border: 1px solid var(--border);
    backdrop-filter: var(--glass-blur);
    -webkit-backdrop-filter: var(--glass-blur);
    box-shadow: var(--specular);
    gap: 2px;
  }
  :root[data-skin="paper"] .skin-switch {
    border-radius: var(--radius-ctrl);
  }
  .skin-switch button {
    border: 1px solid transparent;
    background: transparent;
    color: var(--text-muted);
    padding: 4px 10px;
    font-size: 12px;
    font-weight: 600;
    border-radius: var(--radius-pill);
    height: 27px;
  }
  :root[data-skin="paper"] .skin-switch button {
    border-radius: 5px;
  }
  .skin-switch button.active {
    background: var(--accent-soft);
    color: var(--accent);
    border-color: var(--accent-border);
  }

  /* ===== BUTTONS ===== */
  a.setup-action { text-decoration: none; }
  button, a.setup-action {
    font-family: var(--font-sans);
    font-size: 12.5px;
    font-weight: 600;
    border-radius: var(--radius-ctrl);
    border: 1px solid var(--border-strong);
    background: var(--surface);
    color: var(--text);
    padding: 6px 12px;
    cursor: pointer;
    transition: background var(--transition), border-color var(--transition), color var(--transition), transform 110ms ease, box-shadow var(--transition);
    display: inline-flex;
    align-items: center;
    justify-content: center;
    gap: 6px;
    white-space: nowrap;
    line-height: 1.2;
  }
  button svg {
    width: 14px;
    height: 14px;
    flex-shrink: 0;
  }
  button:hover:not(:disabled) {
    background: var(--surface-hover);
    transform: translateY(-0.5px);
  }
  button:active:not(:disabled) {
    transform: translateY(0.5px);
  }
  button:disabled {
    opacity: 0.48;
    cursor: not-allowed;
  }
  button.primary, a.setup-action.primary {
    background: var(--accent);
    border-color: var(--accent);
    color: var(--accent-fg);
    box-shadow: 0 6px 18px -8px var(--accent);
  }
  :root[data-skin="paper"] button.primary, :root[data-skin="paper"] a.setup-action.primary {
    box-shadow: 1px 2px 0 rgba(35, 30, 25, 0.16);
  }
  button.primary:hover:not(:disabled), a.setup-action.primary:hover {
    background: var(--accent-hover);
    border-color: var(--accent-hover);
  }
  button.danger-soft {
    color: var(--err);
    border-color: rgba(251, 113, 133, 0.34);
    background: var(--err-soft);
  }
  button.danger-soft:hover:not(:disabled) {
    border-color: var(--err);
  }
  button.danger-solid {
    color: #fff;
    border-color: var(--err);
    background: var(--err);
  }
  button.danger-solid:hover:not(:disabled) {
    filter: brightness(1.06);
  }
  button.ghost {
    border-color: transparent;
    background: transparent;
    color: var(--text-muted);
  }
  button.ghost:hover:not(:disabled) {
    background: var(--surface-hover);
    color: var(--text);
  }
  button.dock-btn {
    height: 33px;
    padding: 0 10px;
    border-radius: var(--radius-pill);
    background: var(--surface);
    border: 1px solid var(--border);
    backdrop-filter: var(--glass-blur);
    -webkit-backdrop-filter: var(--glass-blur);
    box-shadow: var(--specular);
    color: var(--text);
  }
  :root[data-skin="paper"] button.dock-btn {
    border-radius: var(--radius-ctrl);
  }
  button.icon-only {
    width: 32px;
    height: 32px;
    padding: 0;
  }
  button.mini, a.setup-action.mini {
    height: 29px;
    padding: 0 10px;
    font-size: 12px;
  }

  /* ===== SURFACES ===== */
  .stack {
    display: flex;
    flex-direction: column;
    gap: 18px;
  }
  .surface-card {
    background: var(--surface);
    border: 1px solid var(--border);
    border-radius: var(--radius-card);
    box-shadow: var(--shadow-card);
    backdrop-filter: var(--glass-blur);
    -webkit-backdrop-filter: var(--glass-blur);
    padding: 22px 24px;
  }
  @media (max-width: 640px) {
    .shell { padding: 14px 14px 40px; }
    .surface-card { padding: 16px; }
  }

`;

export const settingsAndMenuCss = `  /* ===== SETTINGS CARD (BELOW FOLD) ===== */
  .card-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    margin-bottom: 16px;
    flex-wrap: wrap;
  }
  .card-title {
    margin: 0;
    font-family: var(--font-display);
    font-size: 16px;
    font-weight: 700;
    letter-spacing: -0.015em;
  }
  .path-caption {
    font-family: var(--font-mono);
    font-size: 11px;
    color: var(--text-muted);
    overflow: hidden;
    text-overflow: ellipsis;
    max-width: 100%;
  }
  .form-row-top {
    display: grid;
    grid-template-columns: minmax(0, 1fr) 144px;
    gap: 14px;
    margin-bottom: 14px;
  }
  .fields-grid {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 14px;
  }
  @media (max-width: 680px) {
    .form-row-top, .fields-grid { grid-template-columns: 1fr; }
  }
  .field-label {
    display: block;
    font-size: 12px;
    font-weight: 640;
    color: var(--text-muted);
    margin-bottom: 6px;
  }
  .field-hint {
    font-size: 11.5px;
    color: var(--text-muted);
    margin-top: 4px;
    opacity: 0.85;
  }
  .seg {
    display: inline-grid;
    grid-template-columns: 1fr 1fr;
    gap: 4px;
    padding: 4px;
    border-radius: var(--radius-ctrl);
    background: var(--surface-sub);
    border: 1px solid var(--border);
    width: 100%;
  }
  .seg button {
    border: 1px solid transparent;
    background: transparent;
    color: var(--text-muted);
    padding: 6px 10px;
    border-radius: calc(var(--radius-ctrl) - 3px);
  }
  .seg button.active {
    background: var(--surface-elev);
    color: var(--text);
    border-color: var(--border-strong);
    box-shadow: 0 2px 6px rgba(0, 0, 0, 0.10);
  }
  input[type="text"], input[type="number"], input[type="password"], textarea {
    width: 100%;
    padding: 8px 11px;
    border-radius: var(--radius-ctrl);
    border: 1px solid var(--border-strong);
    background: var(--surface-elev);
    color: var(--text);
    font-family: var(--font-mono);
    font-size: 12.5px;
    outline: none;
    transition: border-color var(--transition), box-shadow var(--transition);
  }
  textarea {
    min-height: 66px;
    resize: vertical;
    line-height: 1.45;
  }
  input:focus, textarea:focus {
    border-color: var(--accent);
    box-shadow: 0 0 0 3px var(--accent-soft);
  }
  details.advanced {
    margin-top: 12px;
    padding: 10px 13px;
    border-radius: var(--radius-ctrl);
    background: var(--surface-sub);
    border: 1px solid var(--border);
  }
  details.advanced summary {
    cursor: pointer;
    font-size: 12px;
    font-weight: 640;
    color: var(--text-muted);
    user-select: none;
  }
  details.advanced[open] summary {
    margin-bottom: 10px;
  }
  .form-foot {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    flex-wrap: wrap;
    margin-top: 14px;
    padding-top: 12px;
    border-top: 1px solid var(--border);
  }

  .banner {
    padding: 8px 12px;
    border-radius: var(--radius-ctrl);
    font-size: 12px;
    border: 1px solid transparent;
    line-height: 1.45;
  }
  .banner.warn { background: var(--warn-soft); color: var(--warn); border-color: color-mix(in srgb, var(--warn) 34%, transparent); }
  .banner.ok { background: var(--ok-soft); color: var(--ok); border-color: rgba(52, 211, 153, 0.26); }
  .banner.err { background: var(--err-soft); color: var(--err); border-color: rgba(251, 113, 133, 0.28); }

  .auth-card {
    max-width: 440px;
    margin: 56px auto 0;
  }
  .hidden { display: none !important; }
  .confirm-inline { display: inline-flex; align-items: center; gap: 5px; }

  /* ===== HEADER MORE MENU & UNREAD DOT ===== */
  .header-more-wrap {
    position: relative;
    display: inline-flex;
  }
  .header-more-btn {
    position: relative;
  }
  .unread-dot {
    position: absolute;
    top: 4px;
    right: 4px;
    width: 8px;
    height: 8px;
    border-radius: 50%;
    background: var(--unread-dot);
    box-shadow: 0 0 0 2px var(--unread-ring);
    pointer-events: none;
  }
  .header-dropdown {
    position: absolute;
    top: calc(100% + 8px);
    right: 0;
    min-width: 204px;
    padding: 6px;
    border-radius: var(--radius-panel);
    background: var(--surface-elev);
    border: 1px solid var(--border-strong);
    box-shadow: var(--shadow-card);
    backdrop-filter: var(--glass-blur);
    -webkit-backdrop-filter: var(--glass-blur);
    z-index: 40;
    display: flex;
    flex-direction: column;
    gap: 2px;
  }
  .header-dropdown-item {
    width: 100%;
    justify-content: space-between;
    border-color: transparent;
    background: transparent;
    color: var(--text);
    padding: 8px 10px;
    font-size: 12.5px;
    font-weight: 600;
    border-radius: calc(var(--radius-panel) - 5px);
  }
  :root[data-skin="paper"] .header-dropdown-item {
    border-radius: 5px;
  }
  .header-dropdown-item:hover:not(:disabled) {
    background: var(--surface-hover);
    transform: none;
  }
  .header-dropdown-label {
    display: inline-flex;
    align-items: center;
    gap: 8px;
    min-width: 0;
  }
  .unread-dot-inline {
    width: 7px;
    height: 7px;
    border-radius: 50%;
    background: var(--unread-dot);
    flex-shrink: 0;
  }

  /* ===== STOP SERVICE CONFIRM & STOPPED STATE ===== */
  .stop-confirm-card {
    margin-bottom: 18px;
    border-color: rgba(251, 113, 133, 0.42);
  }
  .stop-confirm-head {
    display: flex;
    align-items: flex-start;
    gap: 14px;
  }
  .stop-confirm-copy {
    min-width: 0;
    flex: 1;
  }
  .stop-confirm-actions {
    display: flex;
    align-items: center;
    gap: 10px;
    margin-top: 16px;
    flex-wrap: wrap;
  }
  .stop-power-badge {
    width: 40px;
    height: 40px;
    border-radius: 12px;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    flex-shrink: 0;
    border: 1px solid var(--border-strong);
  }
  .stop-power-badge.warn {
    color: var(--err);
    background: var(--err-soft);
    border-color: rgba(251, 113, 133, 0.38);
  }
  .stop-power-badge.warn svg {
    width: 20px;
    height: 20px;
  }
  .stop-power-badge.stopped {
    width: 58px;
    height: 58px;
    border-radius: 18px;
    color: var(--text-muted);
    background: var(--surface-elev);
    border-color: var(--border-strong);
    margin-bottom: 4px;
  }
  .stop-power-badge.stopped svg {
    width: 26px;
    height: 26px;
  }
  .stopped-card {
    max-width: 540px;
    margin: 26px auto 0;
    padding: 32px 28px;
  }
  .stopped-hero {
    display: flex;
    flex-direction: column;
    align-items: center;
    text-align: center;
    gap: 10px;
  }
  .stopped-title {
    margin: 4px 0 0;
    font-family: var(--font-display);
    font-size: 21px;
    font-weight: 700;
    letter-spacing: -0.01em;
    color: var(--text);
  }
  .stopped-subtitle {
    margin: 0;
    max-width: 420px;
    font-size: 13.5px;
    line-height: 1.6;
    color: var(--text-muted);
  }
  .stopped-restart-box {
    margin-top: 8px;
    padding: 12px 16px;
    border-radius: var(--radius-panel);
    background: var(--surface-elev);
    border: 1px solid var(--border);
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 6px;
    width: 100%;
  }
  .stopped-restart-label {
    font-size: 12px;
    font-weight: 600;
    color: var(--text-muted);
  }
  .stopped-restart-cmd {
    font-family: var(--font-mono);
    font-size: 12.5px;
    color: var(--text);
    word-break: break-all;
  }
  .stopped-actions {
    margin-top: 10px;
    display: flex;
    align-items: center;
    justify-content: center;
    gap: 10px;
    flex-wrap: wrap;
  }

`;
