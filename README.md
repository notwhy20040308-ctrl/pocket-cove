# Pocket Cove

[![License](https://img.shields.io/badge/License-Apache--2.0-blue.svg)](LICENSE) [![Android](https://img.shields.io/badge/Android-10%2B%20%7C%20Jetpack%20Compose-3DDC84.svg)](https://github.com/notwhy20040308-ctrl/pocket-cove/releases/latest) [![Node.js](https://img.shields.io/badge/Gateway-Node.js%2022.13%2B%20(Zero--Dep)-339933.svg)](#quick-start)

> Control your local **Codex** & **Antigravity** coding agents from your **phone or landscape tablet** — zero cloud relay, 3D curved-bevel **Liquid Glass** & **Paper Journal** dual skins (with **Snowglobe** Winter & **Star River** themes), rich Markdown & offline sandboxed HTML report reader, 1-tap archived session recovery, resizable dual-pane tablet split view, and a 5-second Offline Demo you can try right now.

[中文说明](#中文简介) · [**Download APK & Portable Gateway (Releases)**](https://github.com/notwhy20040308-ctrl/pocket-cove/releases/latest) · [What's New (v0.1.15)](#whats-new-in-v0114--v0115) · [Quick Start](#quick-start) · [5G Remote Access (Tailscale)](docs/guides/remote-access-tailscale.md) · [Tablet Workbench](#landscape-tablet-command-workbench) · [Multi-device setup / 多电脑协作](docs/specs/multi-device-workspace.md) · [Architecture](#architecture) · [Security](#security)

---

> **Try in 5 Seconds (No PC or Build Required)**
> Download the latest official signed APK from [**GitHub Releases**](https://github.com/notwhy20040308-ctrl/pocket-cove/releases/latest), install `Pocket Cove` on your Android phone or tablet, and tap **Try Offline Demo** to explore both **Liquid Glass** (including **Snowglobe** Winter optics) & **Paper Journal** skins, landscape tablet dual-pane split view, rich Markdown / HTML preview, interactive queues & approvals, Engineering Hub edge handle, Active/Past Goals, and `/` slash commands immediately.

<p align="center">
  <img src="docs/assets/hero-showcase.png" alt="Pocket Cove — Phone Liquid Glass & Paper Journal Showcase (Home, Approvals, Goals, Queue, and Slash Commands)" width="100%" />
</p>

## Landscape Tablet Command Workbench

On landscape tablets (`≥ 840 dp`), Pocket Cove automatically switches to a full **Command Workbench** (`PadWorkbenchShell`) across both **Liquid Glass** and **Paper Journal**:

- **Bento Command Dashboard**: Sessions directory (with 1-tap **Archived** toggle) on the left alongside live **Codex** & **Antigravity** quota rings, 28-day heatmap entry, and **Project Hub** status cards on the right.
- **Dual-Agent Resizable Split Screen**: Run **Codex** and **Antigravity** side by side with a live draggable center divider (double-tap to snap back to 50/50).
- **Chat + Native Code / Diff / Markdown / Offline HTML Dock**: Keep your agent conversation on the left while docking unified red/green diffs, rich Markdown specs (with embedded images, `carousel` pagers, & GitHub Alerts), or offline sandboxed HTML reports (`Rendered | Raw | Diff`) on the right.

<p align="center">
  <img src="docs/assets/tablet-workbench-showcase.png" alt="Pocket Cove — Landscape Tablet Command Workbench (Bento Dashboard, Dual-Agent Split, Chat + Native 64 KiB Diff Docked, Paper Journal Dual-Pane)" width="100%" />
</p>

<p align="center">
  <img src="docs/assets/tablet-workbench-motion.gif" alt="Pocket Cove Landscape Tablet Motion — Bento Dashboard to Dual-Agent Split Drag and Docked Code Diff" width="82%" />
  <br />
  <sub><em>Live Android tablet recording: Bento Command Dashboard → Dual-Agent Split with draggable divider → Docked 64 KiB Diff</em></sub>
</p>

## What's New in v0.1.14 – v0.1.15

- **Liquid Glass Zero-Cascade Perf, Continuous Snowfall & 3D Chrome Lens (`v0.1.15`)**:
  Split `ViewportBackdropHost` via `rememberCombinedBackdrop` so **Snowglobe** & **Star River** particles render outside all blur captures inside isolated zero-FBO `graphicsLayer {}` RenderNodes (cutting idle GPU in half while letting snowfall keep flowing during scroll), pooled `RuntimeShader` instances (`GlassCurvedBevelNode` & `FrozenGlassIceShader`) to bring main-thread `draw` down to `~1 ms`, and upgraded Chat TopBar & Bottom Composer to crisp `4.2–4.8 dp` blur + `24 dp / 44 dp` 3D convex perimeter lens (`depthEffect` + corner prism dispersion).
- **Reliable Consecutive Edit & Resend + Hardened Portable Gateway CI (`v0.1.15`)**:
  Accepted/queued resends settle cleanly so consecutive edits never lock the input box, append-only edits remain editable while streaming, and CI now live-boots the portable gateway ZIP on both Ubuntu and Windows alongside enforced R8 release minification.
- **60fps Snowglobe GPU Overhaul & ~60% Smaller R8-Optimized APK (`v0.1.14`)**:
  Decoupled static offscreen Snowglobe sky from lightweight particles (pausing ticks during phone scroll), optimized AGSL ice & bevel shaders (`FrozenGlassIceShader` / `glassCurvedBevelFinish`), and enabled R8 release minification (`~72 MB → ~27 MB` APK) for full parity and faster cold starts.
- **Streamlined 3-Step Onboarding, Live Phone Handshake & Instant Archived Cache (`v0.1.14`)**:
  Android Home empty states adapt cleanly across Fresh Unpaired, Paired Offline (with 5G Tailscale guidance), and Connected Empty (ready engine chips + 1-tap **Start First Session**); PC `/setup` focuses above the fold on a 3-step flow with a live **"Phone Connected!"** celebration banner, collapsible advanced ops drawer, and editable **Project & Media Workspaces**; Archived Sessions now cache for 60s with instant 0ms revisit and pull-to-refresh.
- **Zero-Install Windows Standalone Bundle, 2 MB Self-Updater & 5G Tailscale Guide (`v0.1.14`)**:
  Releases ship both a **Windows Zero-Install Standalone ZIP (`~35 MB`, bundled official signed `node.exe` — double-click `START.cmd`, no Node.js install required)** and a **Lite Gateway ZIP (`~2 MB`)** that powers 1-click SHA-256 verified updates via `/setup` or `START.cmd --update`. See the bilingual [**3-Step 5G Remote Access Guide (Tailscale)**](docs/guides/remote-access-tailscale.md).

- **Liquid Glass 3D Curved-Bevel Optics, Snowglobe Winter Theme & Paper Journal Parity**:
  Android 13+ phones combine live GPU curved-lens refraction across bars, bottom dock, floating orbs, cards, and crystal-drop chat bubbles with a continuous `C∞` AGSL curved-bevel shader (`glassCurvedBevelFinish`) and zero-FBO 3D float elevation (eliminating flat card edges and harsh white borders), alongside the pure-code **Snowglobe** Winter crystal theme, **Star River** interactive backdrop, and zero-backdrop **Paper Journal** stationery parity.
- **Rich Markdown Renderer & Immersive Image/Video Gallery**:
  Native GitHub Alerts (`NOTE` / `TIP` / `IMPORTANT` / `WARNING` / `CAUTION`), Antigravity multi-image `carousel` swipe pagers, and inline **Codex** / **Antigravity** local image previews across chat replies, commentary/async notices, and documents — opening into a pure-black full-screen lightbox with 6× zoom, lossless PNG toggle, on-demand 720p video preview transcoding, and split persistent Image & Video LRU cache pools.
- **Offline Sandboxed HTML Report Reader**:
  Inspect agent-generated interactive HTML reports directly inside `Rendered | Raw | Diff` via a strict zero-network sandboxed WebView with bundled **Mermaid** & **Tailwind** (mobile fit / desktop panorama toggle, outline drawer, and zoomable Mermaid/SVG lightbox).
- **Archived Sessions Browser & 1-Tap Cross-Device Recovery**:
  Search archived **Codex** & **Antigravity** sessions, filter by paired computer, read history in read-only mode, and unarchive cleanly in one tap from the Phone Home footer, All Sessions topbar, or Tablet directory header.
- **Multi-Project Local Engineering Hub & Persistent Project Switcher**:
  Switch across all registered projects with alias normalization and automatic last-project memory, paired with bidirectional native session pin sync and deep full-history outline search.
- **Zero-Dependency Portable PC Gateway ZIP & Identity-Preserving QR Pairing**:
  Download the standalone portable PC Gateway ZIP from Releases (`START.cmd` on Windows or `node gateway/tools/setup/up.mjs --open` on macOS/Linux), enable optional **Start on Login** in `/setup`, and re-scan QR codes without creating duplicate PC profiles (`gid` + Tailscale preservation).

## Why Pocket Cove

- **Phone & Landscape Tablet Native Android Experience (Jetpack Compose)**
  Switch seamlessly between **Liquid Glass** (Android 13+ curved-lens refraction, `C∞` curved-bevel optics, Snowglobe Winter & Star River themes, fingertip touch lumen, fullscreen immersive toggle) and **Paper Journal** (warm cotton-paper stationery, serif ink typography, zero GPU backdrop overhead), on both portrait phones and landscape tablets, in English and Simplified Chinese.
- **Full Mobile & Tablet Control Over Local AI Agents**
  Stream replies, run dual-agent split panes on tablets, steer or queue follow-ups, approve tool actions & structured multi-choice prompts, inspect native Diff / rich Markdown / offline HTML report readers, recover archived sessions, switch models & permissions, track long-running Goals, and browse `/` slash commands for **Codex** and **Antigravity**.
- **Local-First & Zero-Cloud Security**
  Your code, sessions, and API keys stay strictly on your own machine. Pair over private LAN or Tailscale in 30 seconds by scanning a QR code with the built-in open-source CameraX + ZXing scanner (zero GMS / zero cloud relay).

## Phone Live Motion Showcase

<table>
  <tr>
    <th width="25%">Liquid Glass</th>
    <th width="25%">Paper Journal</th>
    <th width="25%">Edge Handle &amp; Hub</th>
    <th width="25%">Approvals &amp; Queue</th>
  </tr>
  <tr>
    <td align="center"><img src="docs/assets/liquid-glass-motion.gif" alt="Liquid Glass GPU backdrop refraction motion" width="210" /></td>
    <td align="center"><img src="docs/assets/paper-journal-motion.gif" alt="Paper Journal warm stationery reading motion" width="210" /></td>
    <td align="center"><img src="docs/assets/edge-hub-motion.gif" alt="Frosted Edge Handle pulling out Engineering Hub" width="210" /></td>
    <td align="center"><img src="docs/assets/core-interaction-demo.gif" alt="Interactive approvals, goals, and message queue" width="210" /></td>
  </tr>
  <tr>
    <td align="center"><sub>Real-time backdrop refraction</sub></td>
    <td align="center"><sub>Same session, cotton-paper skin</sub></td>
    <td align="center"><sub>Swipe-out Hub &amp; quick capture</sub></td>
    <td align="center"><sub>Tool approvals &amp; follow-up queue</sub></td>
  </tr>
</table>

---

## Quick Start

### 1. Install Pocket Cove on Android

- **Recommended (Zero Build)**: Download `pocket-cove-oss-release-*.apk` from [**GitHub Releases**](https://github.com/notwhy20040308-ctrl/pocket-cove/releases/latest) and install it on Android 10+.
- Want to explore first without starting the PC gateway? Tap **Try Offline Demo** right on the welcome screen.

### 2. Start & Pair the Local PC Gateway (30 Seconds)

Pick the download that fits your machine from [**GitHub Releases**](https://github.com/notwhy20040308-ctrl/pocket-cove/releases/latest) (zero `git clone` or `npm install` needed):

- **Windows Zero-Install Standalone ZIP (`pocket-cove-gateway-win-x64-standalone-*.zip`, ~35 MB — Recommended for Beginners)**:
  Includes an unmodified official signed `runtime\node.exe` (MIT). Unzip anywhere and double-click **`START.cmd`** — no Node.js installation needed; the console auto-closes cleanly 3 seconds after `/setup` opens.
- **Lite Gateway ZIP (`pocket-cove-gateway-*.zip`, ~2 MB — Already Have Node.js 22.13+ / macOS & Linux)**:
  Pure JS zero-dependency bundle. Windows double-click **`START.cmd`**; macOS / Linux run:

```bash
node gateway/tools/setup/up.mjs --open
# (or from the repository root: npm run up -- --open)
```

- **1-Click 2 MB Updates**: Later upgrades never require re-downloading `node.exe` or cloning the repo — click **Check Update** in `/setup` or run `START.cmd --update` to download and SHA-256 verify only the `~2 MB` lite bundle while preserving your `gateway.json`.

The local `/setup` console opens automatically in your browser with a clean 3-step flow and scannable QR code. Open **Pocket Cove → Scan QR Code** — `/setup` immediately confirms **"Phone Connected!"** and offers 1-click **Start on Login**. Re-scanning the same computer preserves its host identity, alias, and local cache automatically.

### 3. Control Your PC Over 5G / Away From Home (Tailscale, Free & Zero Server)

Pocket Cove has **no central cloud server** — your code and keys stay strictly on your own devices. To control your PC outside home Wi-Fi:

1. Install [**Tailscale**](https://tailscale.com/download) (free personal plan) on both your PC and Android phone and sign into the **same account** (both get a private `100.x.y.z` IP).
2. Open PC `/setup` (`START.cmd`) — Pocket Cove automatically detects and prioritizes **`Tailscale · 100.x.y.z`** above the QR code.
3. Scan the QR code once in Pocket Cove — it **merges automatically into your existing PC profile** (LAN at home, Tailscale automatically over 5G).

Full troubleshooting tips (Windows Firewall `8899`, preventing PC sleep, corporate NAT fallback): [**Remote Access Over 5G with Tailscale (中文 / English)**](docs/guides/remote-access-tailscale.md).

<details>
<summary><strong>Advanced Setup: Build APK from Source, USB Loopback, & Security Details</strong></summary>

#### Build Android APK from Source (JDK 21 + Android SDK)
```bash
cd android-compose
cp local.properties.example local.properties
# Point sdk.dir in local.properties to your Android SDK
./gradlew :app:assembleDebug
```

#### USB-Only Loopback (`adb reverse`) or Manual Start
```bash
npm run init -- --loopback
AGENT_POCKET_CONFIG=~/.agent-pocket/gateway.json npm start
adb reverse tcp:8899 tcp:8899
```
Then enter `http://127.0.0.1:8899` and your `appKey` in **Pocket Cove → Settings → Connection**.

#### Local-First Security & Transport Boundaries
- First run generates `~/.agent-pocket/gateway.json` (`0600`) with a cryptographically random `appKey` (never commit `gateway.json`).
- Android permits plaintext `http://` strictly for verified private LAN / Tailscale / loopback addresses and hard-blocks public `http://` (public endpoints require HTTPS / optional `.p12` mTLS).
- Local `/setup` web UI is loopback-only, protected by per-boot `#token=` authentication, strict Host/Origin guards, and zero external dependencies (uses Node 22 built-in `node:sqlite` and `node:test`).
- Signed `bsdiff4` delta OTA updates verify ECDSA P-384 / P-256 publisher grants against an embedded release trust root.

</details>

<details>
<summary><strong>Optional Modules: Codex Desktop Bridge Launcher, Engineering Hub, & AI Studio</strong></summary>

#### Codex Desktop Bridge Launcher (`gateway/tools/codex-desktop-control/`)
On Windows, install and open Codex Desktop once. With Python 3 (`pythonw`) and the .NET Framework 4.x compiler present, double-clicking **`START.cmd`** configures the native desktop bridge and creates a **Codex（Pocket Cove）** desktop shortcut. In `/setup`, choose **More → Open Codex** or **Restore Codex desktop shortcut**. Phone pairing also works without Codex Desktop.

#### Optional Engineering Hub
After pairing, tap **Settings → Engineering Hub** to start a private ledger on the paired computer. The switch turns on after the gateway can read its issue list. Issues, ideas and release batches survive restarts. Hiding the hub on one phone leaves the ledger available to other paired devices. Offline Demo Mode uses separate sample data.

The default ledger runs inside the gateway with Node's bundled SQLite (note: mission execution routes return `501` in minimal built-in ledger mode). For full Issue/Idea/Batch workflows, Swarm Mission orchestration, and the local Web Workbench, start the bundled standalone companion [packages/apm](packages/apm/README.md) via `npm run apm:up` (no Docker required; switch back with `npm run apm:local`), use the [optional Docker deployment](deploy/workbench/README.md), or point `apmConnectionFile` at any external APM service.

#### Advanced / Experimental: AI Studio Browser Integration
Unlike **Codex** and **Antigravity** (ready out of the box), the built-in AI Studio UI (`feature/aistudio/`) is an optional experimental browser-bridge integration for power users.

</details>

---

## Architecture

```text
pocket-cove/
├── gateway/               # Node.js 22 local gateway (HTTP/SSE, contracts, Codex & Antigravity adapters, /setup UI)
├── android-compose/       # Jetpack Compose dual-skin Android client (Liquid Glass & Paper Journal)
├── packages/apm/          # Decoupled Python/React Engineering Hub & Swarm Mission companion (`npm run apm:up`)
├── skills/                # Companion Agent Skills (Engineering Hub SOP, Doc-Code Sync, Dual-Skin UI Charter)
├── scripts/               # Drift guard (doc_drift_check.py) & OSS hygiene tooling
├── config/                # Example configuration templates (zero secrets)
├── docs/                  # Protocol schema, design language, interaction inventory, architecture notes
└── tests/                 # Node.js unit & contract test suite
```

### Companion Agent Skills (`skills/`)

Install or point your coding agent (**Codex**, **Antigravity**, **Claude Code**) to the bundled open-source SOP skills:

- **[`skills/pocket-cove-workbench`](skills/pocket-cove-workbench/SKILL.md)** — Engineering Hub SOP for separated Issues (`ISS-*`) & Ideas (`IDEA-*`), L1/L2/L3 Batch release trains, and guard-header `/api/workbench/*` workflows.
- **[`skills/doc-code-sync`](skills/doc-code-sync/SKILL.md)** — Declarative symbol-level code-to-doc drift detection powered by [`scripts/doc_drift_check.py`](scripts/doc_drift_check.py) (reusable in any Git repo).
- **[`skills/pocket-cove-ui-craft`](skills/pocket-cove-ui-craft/SKILL.md)** — Liquid Glass 5-tier optical system & Paper Journal stationery guardrails for UI contributors.

### Running Tests

```bash
# Gateway tests (Node.js 22.13+)
npm test

# Android JVM unit tests (JDK 21)
cd android-compose && ./gradlew :app:testDebugUnitTest
```

---

## Security

- Never commit personal `gateway.json` files, signing keystores, update root keys, or `.p12` client certificates.
- See [SECURITY.md](SECURITY.md) for vulnerability disclosure and transport security guidelines.
- Pocket Cove is an independent, unofficial open-source client running locally on your own machine and accounts; it is not affiliated with or endorsed by OpenAI, Google, or Anthropic.

---

## 中文简介

**Pocket Cove** 是一款开源、本地优先的手机与平板端 AI 编程助手工作台，让你在 Android 手机或横屏平板上直接遥控本机运行的 **Codex** 与 **Antigravity**，全程零云端中转：

- **液态玻璃 3D 曲边光学 + 纸质手账双皮肤 + 冬日水晶球 & 平板横屏驾驶舱**：Android 13+ 手机搭载真实 GPU 曲边透镜折射、`C∞` 连续曲边倒角光学与零 FBO 3D 悬浮层次，内置纯代码 **冬日水晶球（Snowglobe）** 与 **梦幻星河** 主题，并完整保留零模糊开销的 **纸质手账（Paper Journal）** 皮肤；平板横屏（`≥ 840 dp`）自动切入 Bento 总览台、**Codex + Antigravity 双会话可拖拽分屏**与右侧阅读停靠栏。
- **富媒体 Markdown、离线沙盒 HTML 报告与沉浸式图影画廊**：聊天与文档原生支持 **GitHub Alerts** 语义提示卡、多图 **`carousel`** 轮播、Codex / Antigravity 原位本地图片预览、纯黑全屏灯箱与视频按需转码（图片/视频双池独立 LRU 缓存），以及内置离线 **Mermaid + Tailwind** 的零外网沙盒 HTML 报告预览（`渲染 | 源码 | 变更`）。
- **已归档会话一触找回与多项目本地工程中枢**：手机首页与平板目录均支持一键查看、搜索、按电脑筛选、只读回看与跨机恢复已归档会话；内置多项目工程中枢顶部项目切换器（别名归一化 + 自动记忆上次项目）与双向原生置顶同步。
- **5 秒零电脑离线体验 + 双档便携网关 + 出门 5G 远程直连**：从 [**GitHub Releases**](https://github.com/notwhy20040308-ctrl/pocket-cove/releases/latest) 下载 R8 瘦身官方签名 APK（~27 MB）点 **离线体验** 即可 5 秒全场景试用；连接电脑提供 **Windows 免装 Node 绿色包（~35 MB，内嵌官方签名 `node.exe`，解压双击 `START.cmd` 即出码并自动收起黑框）** 与 **2 MB 轻量网关包**（支持 `/setup` 与 `START.cmd --update` 一键 2 MB SHA-256 校验热更）；电脑和手机同登免费个人版 **Tailscale** 再扫一次码即可合并入原电脑档案，在家走局域网、出门 5G 自动直连（详见 [5G 远程访问指南](docs/guides/remote-access-tailscale.md)）。
- **隐私与开源协议**：项目以 **Apache License 2.0 (`Apache-2.0`)** 开源，允许个人与商业自由使用和二次开发；数据、密钥与会话记录全部留在本机，详细架构与安全边界见 [docs/](docs/) 与 [SECURITY.md](SECURITY.md)。

---

## License

Pocket Cove is licensed under the **Apache License, Version 2.0 (`Apache-2.0`)** — see [LICENSE](LICENSE), [NOTICE](NOTICE), and [TRADEMARKS.md](TRADEMARKS.md).
