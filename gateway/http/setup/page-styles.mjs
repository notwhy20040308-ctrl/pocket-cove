export const SETUP_PAGE_CSS = `  :root {
    --font-sans: "Segoe UI Variable", "SF Pro Display", -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Hiragino Sans GB", "Microsoft YaHei", sans-serif;
    --font-display: var(--font-sans);
    --font-mono: "Cascadia Code", "JetBrains Mono", ui-monospace, "SFMono-Regular", Menlo, Consolas, monospace;
    --radius-card: 22px;
    --radius-panel: 15px;
    --radius-ctrl: 11px;
    --radius-pill: 999px;
    --glass-blur: blur(26px) saturate(165%);
    --transition: 170ms cubic-bezier(0.22, 1, 0.36, 1);
  }

  /* ===== SKIN 1: LIQUID GLASS · DARK (Nocturnal Cobalt-Cyan-Emerald Aurora) ===== */
  :root[data-skin="glass"][data-theme="dark"] {
    color-scheme: dark;
    --bg: #040812;
    --bg-canvas:
      radial-gradient(ellipse 68% 48% at 12% 8%, rgba(29, 84, 200, 0.30), transparent 64%),
      radial-gradient(ellipse 60% 44% at 88% 18%, rgba(11, 140, 166, 0.25), transparent 62%),
      radial-gradient(ellipse 56% 42% at 78% 88%, rgba(14, 122, 92, 0.22), transparent 64%),
      radial-gradient(ellipse 52% 36% at 18% 86%, rgba(47, 102, 214, 0.18), transparent 64%),
      linear-gradient(155deg, #03060E 0%, #071021 52%, #030710 100%);
    --surface: rgba(12, 20, 36, 0.62);
    --surface-sub: rgba(7, 12, 24, 0.50);
    --surface-elev: rgba(18, 30, 52, 0.84);
    --surface-hover: rgba(255, 255, 255, 0.08);
    --border: rgba(173, 212, 245, 0.15);
    --border-strong: rgba(173, 212, 245, 0.26);
    --specular: inset 0 1px 0 rgba(255, 255, 255, 0.14);
    --shadow-card: var(--specular), 0 24px 60px -22px rgba(0, 4, 14, 0.84);
    --shadow-qr: 0 22px 46px -14px rgba(0, 6, 18, 0.72), 0 0 0 1px rgba(173, 212, 245, 0.22);
    --text: #F1F6FC;
    --text-muted: #93A8C0;
    --accent: #38BDF8;
    --accent-hover: #7DD3FC;
    --accent-soft: rgba(56, 189, 248, 0.15);
    --accent-border: rgba(56, 189, 248, 0.42);
    --accent-fg: #041523;
    --ok: #34D399;
    --ok-soft: rgba(52, 211, 153, 0.14);
    --warn: #F2A650;
    --warn-soft: rgba(242, 166, 80, 0.15);
    --err: #FB7185;
    --err-soft: rgba(251, 113, 133, 0.15);
    --muted-soft: rgba(147, 168, 192, 0.14);
    --qr-shell: rgba(255, 255, 255, 0.08);
    --qr-corner: #38BDF8;
    --tape-display: none;
    --unread-dot: #F43F5E;
    --unread-ring: rgba(12, 20, 36, 0.92);
    --modal-backdrop: rgba(2, 6, 16, 0.68);
    --modal-backdrop-blur: blur(8px);
  }

  /* ===== SKIN 1: LIQUID GLASS · LIGHT (Morning Dew Mint & Aqua Mist) ===== */
  :root[data-skin="glass"][data-theme="light"] {
    color-scheme: light;
    --bg: #E7F4F1;
    --bg-canvas:
      radial-gradient(ellipse 68% 48% at 14% 6%, rgba(66, 199, 153, 0.24), transparent 62%),
      radial-gradient(ellipse 58% 46% at 88% 12%, rgba(74, 210, 228, 0.24), transparent 62%),
      radial-gradient(ellipse 52% 40% at 82% 88%, rgba(107, 190, 226, 0.22), transparent 62%),
      radial-gradient(ellipse 56% 42% at 18% 82%, rgba(156, 243, 194, 0.22), transparent 64%),
      linear-gradient(155deg, #EEF8F5 0%, #E3F3F7 54%, #F2FAF8 100%);
    --surface: rgba(255, 255, 255, 0.66);
    --surface-sub: rgba(255, 255, 255, 0.44);
    --surface-elev: rgba(255, 255, 255, 0.88);
    --surface-hover: rgba(15, 138, 110, 0.08);
    --border: rgba(255, 255, 255, 0.85);
    --border-strong: rgba(15, 76, 86, 0.16);
    --specular: inset 0 1px 0 rgba(255, 255, 255, 0.96);
    --shadow-card: var(--specular), 0 18px 44px -18px rgba(13, 68, 76, 0.16), 0 1px 3px rgba(13, 68, 76, 0.06);
    --shadow-qr: 0 16px 36px -14px rgba(13, 68, 76, 0.18), 0 0 0 1px rgba(15, 76, 86, 0.09);
    --text: #0C2220;
    --text-muted: #4D6A68;
    --accent: #0E8A6E;
    --accent-hover: #0A6F58;
    --accent-soft: rgba(14, 138, 110, 0.12);
    --accent-border: rgba(14, 138, 110, 0.36);
    --accent-fg: #FFFFFF;
    --ok: #107C58;
    --ok-soft: rgba(16, 124, 88, 0.12);
    --warn: #9A4D0B;
    --warn-soft: rgba(154, 77, 11, 0.12);
    --err: #C83E4D;
    --err-soft: rgba(200, 62, 77, 0.11);
    --muted-soft: rgba(77, 106, 104, 0.11);
    --qr-shell: rgba(255, 255, 255, 0.82);
    --qr-corner: #0E8A6E;
    --tape-display: none;
    --unread-dot: #DC2626;
    --unread-ring: rgba(255, 255, 255, 0.96);
    --modal-backdrop: rgba(12, 34, 32, 0.28);
    --modal-backdrop-blur: blur(8px);
  }

  /* ===== SKIN 2: PAPER JOURNAL · LIGHT (Archival Cotton Paper & Vermilion Seal) ===== */
  :root[data-skin="paper"][data-theme="light"] {
    color-scheme: light;
    --font-display: Georgia, "Noto Serif SC", "Songti SC", "STSong", serif;
    --radius-card: 10px;
    --radius-panel: 7px;
    --radius-ctrl: 7px;
    --glass-blur: none;
    --bg: #F6F1E5;
    --bg-canvas:
      radial-gradient(rgba(98, 87, 75, 0.11) 0.9px, transparent 0.9px),
      linear-gradient(180deg, #F8F3E8 0%, #F4EEE0 100%);
    --bg-size: 20px 20px, 100% 100%;
    --surface: #FBF8F1;
    --surface-sub: #F0E8D8;
    --surface-elev: #FFFDF8;
    --surface-hover: #EAE0CC;
    --border: #D5C8B3;
    --border-strong: #B8A58B;
    --specular: inset 0 1px 0 rgba(255, 252, 243, 0.7);
    --shadow-card: 2px 3px 0 rgba(77, 61, 40, 0.08);
    --shadow-qr: 3px 4px 0 rgba(77, 61, 40, 0.13);
    --text: #231E19;
    --text-muted: #62574B;
    --accent: #C4452B;
    --accent-hover: #A43620;
    --accent-soft: rgba(196, 69, 43, 0.10);
    --accent-border: rgba(196, 69, 43, 0.42);
    --accent-fg: #FFFCF3;
    --ok: #1B5E42;
    --ok-soft: rgba(27, 94, 66, 0.11);
    --warn: #8B4E12;
    --warn-soft: rgba(139, 78, 18, 0.11);
    --err: #A82824;
    --err-soft: rgba(168, 40, 36, 0.10);
    --muted-soft: rgba(98, 87, 75, 0.10);
    --qr-shell: #F0E4CD;
    --qr-corner: #C4452B;
    --tape-display: block;
    --tape-color: rgba(213, 177, 118, 0.72);
    --unread-dot: #C4452B;
    --unread-ring: #FBF8F1;
    --modal-backdrop: rgba(35, 30, 25, 0.42);
    --modal-backdrop-blur: none;
  }

  /* ===== SKIN 2: PAPER JOURNAL · DARK (Night Ink Stationery) ===== */
  :root[data-skin="paper"][data-theme="dark"] {
    color-scheme: dark;
    --font-display: Georgia, "Noto Serif SC", "Songti SC", "STSong", serif;
    --radius-card: 10px;
    --radius-panel: 7px;
    --radius-ctrl: 7px;
    --glass-blur: none;
    --bg: #1A1714;
    --bg-canvas:
      radial-gradient(rgba(239, 231, 218, 0.06) 0.9px, transparent 0.9px),
      linear-gradient(180deg, #1C1915 0%, #171411 100%);
    --bg-size: 20px 20px, 100% 100%;
    --surface: #231F1B;
    --surface-sub: #1E1A16;
    --surface-elev: #2B2620;
    --surface-hover: #332D26;
    --border: #3C342B;
    --border-strong: #564B3E;
    --specular: inset 0 1px 0 rgba(255, 252, 243, 0.05);
    --shadow-card: 2px 3px 0 rgba(8, 7, 6, 0.45);
    --shadow-qr: 3px 4px 0 rgba(8, 7, 6, 0.55);
    --text: #EFE7DA;
    --text-muted: #B6A998;
    --accent: #EDA28B;
    --accent-hover: #F5B8A5;
    --accent-soft: rgba(237, 162, 139, 0.14);
    --accent-border: rgba(237, 162, 139, 0.44);
    --accent-fg: #1F1914;
    --ok: #7BC49F;
    --ok-soft: rgba(123, 196, 159, 0.14);
    --warn: #E5BA83;
    --warn-soft: rgba(229, 186, 131, 0.14);
    --err: #F08A8A;
    --err-soft: rgba(240, 138, 138, 0.14);
    --muted-soft: rgba(182, 169, 152, 0.13);
    --qr-shell: #302922;
    --qr-corner: #EDA28B;
    --tape-display: block;
    --tape-color: rgba(166, 127, 82, 0.62);
    --unread-dot: #E05A47;
    --unread-ring: #231F1B;
    --modal-backdrop: rgba(10, 8, 6, 0.68);
    --modal-backdrop-blur: none;
  }

  * { box-sizing: border-box; }
  html, body {
    margin: 0;
    padding: 0;
    min-height: 100%;
    background-color: var(--bg);
    background-image: var(--bg-canvas);
    background-size: var(--bg-size, cover);
    background-attachment: fixed;
    color: var(--text);
    font-family: var(--font-sans);
    font-size: 14px;
    line-height: 1.5;
    -webkit-font-smoothing: antialiased;
  }

  .shell {
    max-width: 980px;
    margin: 0 auto;
    padding: 18px 22px 48px;
  }

  /* ===== HEADER ===== */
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
  button {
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
  button.primary {
    background: var(--accent);
    border-color: var(--accent);
    color: var(--accent-fg);
    box-shadow: 0 6px 18px -8px var(--accent);
  }
  :root[data-skin="paper"] button.primary {
    box-shadow: 1px 2px 0 rgba(35, 30, 25, 0.16);
  }
  button.primary:hover:not(:disabled) {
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
  button.mini {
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

  /* ===== HERO PAIRING STUDIO (ABOVE THE FOLD) ===== */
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

  /* Conditional blocking firewall rules card (hidden unless block rule detected) */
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

  /* ===== SETTINGS CARD (BELOW FOLD) ===== */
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

  /* ===== FIREWALL HISTORY MODAL ===== */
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
