# Pocket Cove

> Control your local **Codex** & **Antigravity** coding agents from your **phone or landscape tablet** — zero cloud relay, dual native Android skins (**Liquid Glass** & **Paper Journal**), resizable dual-pane tablet split view, and a 5-second Offline Demo you can try right now.

[中文说明](#中文简介) · [**Download APK (Releases)**](https://github.com/notwhy20040308-ctrl/pocket-cove/releases/latest) · [Tablet Workbench](#landscape-tablet-command-workbench) · [Quick Start](#quick-start) · [Multi-device setup / 多电脑协作](docs/specs/multi-device-workspace.md) · [Architecture](#architecture) · [Roadmap](ROADMAP.md) · [Security](#security)

---

> **Try in 5 Seconds (No PC or Build Required)**
> Download the latest official signed APK from [**GitHub Releases**](https://github.com/notwhy20040308-ctrl/pocket-cove/releases/latest), install `Pocket Cove` on your Android phone or tablet, and tap **Try Offline Demo** to explore both skins, landscape tablet dual-pane split view, interactive queues & approvals, Engineering Hub edge handle, Active/Past Goals, and `/` slash commands immediately.

<p align="center">
  <img src="docs/assets/hero-showcase.png" alt="Pocket Cove — Phone Liquid Glass & Paper Journal Showcase (Home, Approvals, Goals, Queue, and Slash Commands)" width="100%" />
</p>

## Landscape Tablet Command Workbench

On landscape tablets (`≥ 840 dp`), Pocket Cove automatically switches to a full **Command Workbench** (`PadWorkbenchShell`) across both **Liquid Glass** and **Paper Journal**:

- **Bento Command Dashboard**: Sessions directory on the left alongside live **Codex** & **Antigravity** quota rings, 28-day heatmap entry, and **Project Hub** status cards on the right.
- **Dual-Agent Resizable Split Screen**: Run **Codex** and **Antigravity** side by side with a live draggable center divider (double-tap to snap back to 50/50).
- **Chat + Native 64 KiB Code / Diff Dock**: Keep your agent conversation on the left while docking unified red/green diffs or Markdown specs (`Rendered | Raw`) on the right.

<p align="center">
  <img src="docs/assets/tablet-workbench-showcase.png" alt="Pocket Cove — Landscape Tablet Command Workbench (Bento Dashboard, Dual-Agent Split, Chat + Native 64 KiB Diff Docked, Paper Journal Dual-Pane)" width="100%" />
</p>

<p align="center">
  <img src="docs/assets/tablet-workbench-motion.gif" alt="Pocket Cove Landscape Tablet Motion — Bento Dashboard to Dual-Agent Split Drag and Docked Code Diff" width="82%" />
  <br />
  <sub><em>Live Android tablet recording: Bento Command Dashboard → Dual-Agent Split with draggable divider → Docked 64 KiB Diff</em></sub>
</p>

## Why Pocket Cove

- **Phone & Landscape Tablet Native Android Experience (Jetpack Compose)**
  Switch seamlessly between **Liquid Glass** (GPU backdrop refraction, fingertip touch lumen, fullscreen immersive toggle) and **Paper Journal** (warm cotton-paper stationery, serif ink typography, zero GPU backdrop overhead), on both portrait phones and landscape tablets, in English and Simplified Chinese.
- **Full Mobile & Tablet Control Over Local AI Agents**
  Stream replies, run dual-agent split panes on tablets, steer or queue follow-ups, approve tool actions & structured multi-choice prompts, inspect native 64 KiB Diff / Markdown readers, switch models & permissions, track long-running Goals, and browse `/` slash commands for **Codex** and **Antigravity**.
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

Requires **Node.js 22.13+** and a local **Codex** or **Antigravity** installation.

- **Windows**: Double-click **`START.cmd`** in the repository root.
- **macOS / Linux / CLI**:

```bash
npm run up -- --open
```

The local `/setup` console opens automatically in your browser with a scannable QR code (and auto-enables writable Antigravity & Codex adapters when detected). Open **Pocket Cove → Scan QR Code** to connect and verify.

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

- **手机 & 平板横屏双栏工作台**：平板横屏（`≥ 840 dp`）自动切换为 Bento 总览台与双栏工作台，支持 **Codex + Antigravity 双会话并排实时拖拽分屏**、**左侧对话 + 右侧原生 64 KiB Diff/代码常驻对照**，同样完整支持 **液态玻璃（Liquid Glass）** 与 **纸质手账（Paper Journal）** 双皮肤。
- **5 秒零门槛体验**：直接从 [**GitHub Releases**](https://github.com/notwhy20040308-ctrl/pocket-cove/releases/latest) 下载官方签名 APK 安装，在欢迎页或设置页点 **离线体验**，无需配置电脑即可完整体验手机与平板双皮肤、工程把手与中枢、当前/历史 Goal、`/` 指令集、Diff/Markdown 阅读器及待发队列交互。
- **30 秒扫码连电脑**：Windows 双击根目录 **`START.cmd`**（macOS / Linux 运行 `npm run up -- --open`），自动拉起本机 `/setup` 配置页与配对二维码（检测到本机 Antigravity / Codex 时自动开启可写能力），在 App 内点击 **扫码配对** 即可局域网或 Tailscale 直连。
- **隐私与开源协议**：项目以 **Apache License 2.0 (`Apache-2.0`)** 开源，允许个人与商业自由使用和二次开发；数据、密钥与会话记录全部留在本机，详细架构与安全边界见 [docs/](docs/) 与 [SECURITY.md](SECURITY.md)。

---

## License

Pocket Cove is licensed under the **Apache License, Version 2.0 (`Apache-2.0`)** — see [LICENSE](LICENSE), [NOTICE](NOTICE), and [TRADEMARKS.md](TRADEMARKS.md).
