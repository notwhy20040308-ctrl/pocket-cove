export const themeAndLayoutCss = `  :root {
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

`;
