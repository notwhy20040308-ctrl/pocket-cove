# Pocket Cove

> Your mobile pocket workbench for local AI coding agents — built with Jetpack Compose (Dual-Skin: **Liquid Glass** & **Paper Journal**) and a lightweight Node.js local gateway.
> *(Internal engineering codename: `agent-pocket`)*

[中文说明](#中文简介) · [Quick Start (30-Second Local Pairing)](#quick-start-30-second-local-pairing) · [Architecture](#architecture) · [Roadmap](ROADMAP.md) · [Security](#security)

---

## Highlights

- **Dual-Skin Native Android App (Jetpack Compose)**
  - **Liquid Glass**: Real GPU backdrop glass surfaces, theme-harmonized ambient glow, continuous squircle geometry, and restrained semantic color budgeting.
  - **Paper Journal**: Pure cotton-paper stationery aesthetic with ink typography, seal stamps, and zero GPU backdrop overhead.
- **Built-in Local Agent Adapters**
  - **Codex**: Session list, streaming replies, per-session sandbox & approval policy controls (`read-only / workspace-write / full-access` & `on-request / untrusted / never`), expandable tool command/file history, turn-by-turn context usage & subagent telemetry.
  - **Antigravity**: Native session history, SSE streaming, global terminal/artifact-review permission controls (`Off / Auto / Sandbox / Turbo` & `Request Review / Agent Decides / Always Proceed`), structured multiple-choice (`ask_question`) cards with persistent answered history, subagent telemetry & compaction tracking.
- **Mobile-First Ergonomics**
  - **5-Second Offline Demo Mode**: Tap **Try Offline Demo** on first launch (or in Settings) to experience both skins, interactive chat, tool cards, permissions, and context telemetry with zero desktop setup.
  - Orthogonal edge handle (`Tap` = Quick Note, `Vertical Slide` = Height, `Inward Pull / Long-Press` = Hub), anchored non-modal quick capture, queue recall & interrupt-and-edit, configurable session cache retention (`7d / 14d / 30d / Forever`), immersive chrome tuck, and fast scroller.
- **Local-First Security & Strict Transport Boundaries**
  - One-command setup (`npm run up` / `START.cmd`) binds to your local network for phone pairing (or pass `--bind loopback` for localhost-only / USB `adb reverse` mode) and enforces a cryptographically random `appKey` bearer token (rejecting placeholders on startup). Android allows plaintext `http://` only for verified private LAN / Tailscale / loopback addresses and hard-blocks public `http://`.
  - **PC Local Config Web UI (`GET /setup`)**: Run `npm run up -- --open` (or `START.cmd --open`) to open the loopback-only setup console in your browser for live QR pairing, binding/config editing, one-click key rotation, and adapter diagnostics (protected by per-boot `#token=` auth, strict Host/Origin guards, and zero external dependencies).
- **Bilingual UI (English & Simplified Chinese)**
  - Follows system locale automatically (English default for international systems, Simplified Chinese for `zh` locales), plus an in-app **Language** selector (`System / 中文 / English`) in Settings across both skins.
- **Independent Unofficial Tool**
  - Pocket Cove is an independent, unofficial client that runs locally on your own machine and accounts. It is not affiliated with or endorsed by OpenAI, Google, or Anthropic.

---

## Quick Start (5 Minutes)

### Prerequisites
- **Node.js 22.13+** (uses built-in `node:sqlite` and `node:test`)
- **JDK 21** & **Android SDK** (for building the Android app)
- A local **Codex** or **Antigravity** installation on your desktop

### 1. Start & Pair in One Command (Zero Cloud Relay)

Run one-command setup on Windows, macOS, or Linux (requires **Node.js 22.13+**; never commit your real `gateway.json`):

```bash
npm run up
```

Or on Windows, simply double-click **`START.cmd`** in the repository root (automatically initializes config, resolves port conflicts if `8899` is busy, starts the gateway, and opens the local `/setup` web UI in your browser; pass `--sentinel` for diagnostics).

`npm run up` automatically:
- Creates `~/.agent-pocket/gateway.json` with a cryptographically random `appKey` on first run (preserving existing credentials on re-runs);
- Detects local **Codex** / **Antigravity** installations and your reachable **LAN / Tailscale** IPv4 addresses (skipping WSL/Hyper-V virtual bridges);
- Starts the local gateway, verifies `/api/health` identity, and prints a **scannable terminal QR code** and `agentpocket://pair?...` link.

If you prefer separate init/start steps or USB-only loopback (`adb reverse tcp:8899 tcp:8899`), run `npm run init -- --loopback`, then:

```bash
AGENT_POCKET_CONFIG=~/.agent-pocket/gateway.json npm start
```

Verify health on loopback:

```bash
curl -H "Authorization: Bearer YOUR_APP_KEY" http://127.0.0.1:8899/api/health
```

### 2. Connect the Android App (or Try Offline Demo in 5 Seconds)

```bash
cd android-compose
cp local.properties.example local.properties
# Edit local.properties to point sdk.dir to your Android SDK
./gradlew :app:assembleDebug
```

Then either:
- **One-Tap In-App Camera QR Scanner (30 Seconds)**: Tap **Scan QR Code** inside Pocket Cove (on the home empty screen, Settings, or Connection dialog) to scan the QR code on your PC `/setup` console or terminal using the built-in pure open-source CameraX + ZXing scanner (zero GMS / zero ML Kit), then confirm **Connect & Verify**;
- **Try Offline Demo (No PC Required)**: Tap **Try Offline Demo** on the empty home screen (or toggle **Offline Demo Mode** in Settings) to explore Liquid Glass & Paper Journal immediately; or
- **Paste Link / Manual**: Open **Pocket Cove → Settings → Connection**, paste the `agentpocket://pair?...` / `pocketcove://pair?...` URI (or enter your LAN/Tailscale URL, runtime `appKey`, and optional `.p12` client certificate for public mTLS).

```bash
adb reverse tcp:8899 tcp:8899
```

Open **Pocket Cove → Settings → Connection**, enter `http://127.0.0.1:8899` and your `appKey`, and start chatting with your local agents.

---

## Optional Engineering Hub (APM)

The **Engineering Hub** (issues, ideas, release batches, swarm missions, and project worktree classification backed by a local APM service) is an **optional** module and is **disabled by default**:

- By default (`apmConnectionFile` omitted or `null` in `gateway.json`), the gateway runs with zero APM dependency:
  - `GET /api/health` reports `"capabilities": { "apm": false }`.
  - All core agent features (sessions, streaming, telemetry, attachments, usage heatmap/recaps, and manual `projectPeers` labels) work normally.
  - APM workbench proxy endpoints (`/api/workbench/{issues,ideas,batches,missions}`) return a structured `503 APM_DISABLED` (`enabled: false`) response without crashing or probing missing files.
- To enable it, point `apmConnectionFile` in your private `gateway.json` to a local loopback connection file containing `{"url": "http://127.0.0.1:<port>", "token": "<secret>"}` (you can also set optional `apmProxyTimeoutMs` and `apmIdeaProjectRefs`).
- On Android, the Engineering Hub can also be shown or hidden directly in **Pocket Cove → Settings**.

## Optional: Codex Desktop Bridge Launcher (`gateway/tools/codex-desktop-control/`)

On Windows, install and open Codex Desktop once. With Python 3 (including pythonw) and the .NET Framework 4.x compiler installed, double-click **START.cmd** to set up the bridge and create **Codex（Pocket Cove）** on your desktop. In the local setup page, choose **More → Open Codex** to open the desktop app. Choose **Restore Codex desktop shortcut** to replace a deleted shortcut. Phone pairing also works when Codex Desktop is unavailable. The launcher sources are in [gateway/tools/codex-desktop-control/](gateway/tools/codex-desktop-control/).

- `launcher.cs` — native relay wrapper (`CodexRelay`)
- `stdio-bridge.mjs` / `command-handlers.mjs` / `permission-owner.mjs` — live JSON-RPC desktop bridge & mobile approval routing
- `start-native-desktop.pyw` / `open-native-desktop.pyw` / `desktop_startup.py` — desktop startup helpers (configured via a local `desktop.json`, kept untracked outside git)

## Advanced / Experimental: AI Studio Browser Integration

Unlike **Codex** and **Antigravity** (which work out of the box against local desktop installations), the built-in **AI Studio** client UI (`feature/aistudio/`) is an **advanced / experimental browser-bridge integration** intended for power users willing to configure their own browser bridge and session registration. It is optional and not required for daily Codex / Antigravity workflows.

---

## Architecture

```text
agent-pocket/
├── gateway/               # Node.js loopback gateway (HTTP/SSE, contracts, Codex & Antigravity adapters)
├── android-compose/       # Jetpack Compose dual-skin client (Headless HomePort/ChatPort + Liquid Glass & Paper Journal)
├── config/                # Example configuration templates (no secrets)
├── docs/                  # Protocol schema, versioning, interaction inventory, and architecture slices
└── tests/                 # Node.js unit & contract test suite
```

### Running Tests

```bash
# Gateway tests
npm test

# Android JVM unit tests
cd android-compose && ./gradlew :app:testDebugUnitTest
```

---

## Security

See [SECURITY.md](SECURITY.md) for the local trust model, credential handling, and vulnerability reporting guidelines.

---

## 中文简介

**Pocket Cove** 是面向本机 AI 编程智能体（内置 **Codex** 与 **Antigravity** 适配器）的移动端随身工作台，由轻量化 Node.js 环回网关与 Jetpack Compose 双皮肤 Android 客户端（**液态玻璃 Liquid Glass** 与 **纸质手账 Paper Journal**）组成（对内工程代号 `agent-pocket`）。

- **30 秒本地一键启动 & 应用内一键扫码**：运行 `npm run up`（Windows 可直接双击根目录 `START.cmd`），首次自动生成随机 `appKey`、验证本机 `/api/health` 并在终端与 `/setup` 页面展示配对二维码；在 Pocket Cove 内点「扫码配对」即可调用内置纯开源 CameraX + ZXing 相机一键完成配对；
- **PC 本机 Web 配置台（`GET /setup`）**：运行 `npm run up -- --open`（或 `START.cmd --open`）可直接拉起仅限回环访问的本机可视化配置台，支持扫码配对、修改监听/配置项、一键轮换密钥与上游诊断（每次启动自动签发 `#token=` 鉴权并强制校验 Host/Origin，零外部依赖）；
- **5 秒离线体验模式**：暂不配置电脑也可在手机首页点「先离线体验」（或在设置中切换），零网关即时把玩双皮肤、流式对话、工具过程卡片、选择题、权限面板与上下文遥测；
- **安全与权限边界**：一键启动监听局域网便于手机直连配对（也支持 `--bind loopback` 仅监听本机 `127.0.0.1` 配合 USB `adb reverse`），强制校验高熵 `appKey` 并拦截占位密钥；Android 端仅对私网/回环/Tailscale 放行明文 HTTP 并硬拦截公网明文；内置 Codex 会话级权限与 Antigravity 全局权限管理，工程中心（APM）默认关闭；
- **Codex 桌面启动器**：在 Windows 上安装并打开一次 Codex 桌面版，备好 Python 3（含 pythonw）和 .NET Framework 4.x 编译器，双击 `START.cmd` 即可生成本机桥接配置和「Codex（Pocket Cove）」桌面快捷方式。配置页「更多」可以打开 Codex，也可以恢复误删的快捷方式。
- **进阶折腾类配置（AI Studio 网页桥）**：与开箱即用的本地 **Codex** / **Antigravity** 适配器不同，客户端保留的 **AI Studio** 模块（`feature/aistudio/`）属于面向进阶用户的实验性浏览器桥接能力，需要自行配置浏览器桥接与页面登记，日常使用本地编程智能体无需配置；
- 演进规划见 [ROADMAP.md](ROADMAP.md)，安全模型见 [SECURITY.md](SECURITY.md)。

## License & Commercial Dual-Licensing

- **Open Source License**: Licensed under the **GNU Affero General Public License v3.0 ([AGPL-3.0](LICENSE))**. You are free to self-host, inspect, and modify Pocket Cove; if you distribute modified versions or operate a modified network/hosted service for others, you must make the corresponding source code available under AGPL-3.0.
- **Commercial License**: Alternative commercial licensing (for proprietary distribution, closed-source integrations, or hosted commercial services without AGPL-3.0 obligations) is available directly from the copyright holder.
- **Trademarks & Brand Assets**: The "Pocket Cove" name (and legacy "AgentPocket" name), official E5 Glass Lens app icon, and brand visual assets are **All Rights Reserved** and are not granted under AGPL-3.0 (see [TRADEMARKS.md](TRADEMARKS.md)).
