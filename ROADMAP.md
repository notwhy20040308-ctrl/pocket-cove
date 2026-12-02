# AgentPocket Roadmap

AgentPocket follows a pragmatic, local-first release cadence. **v1.0** delivers a complete dual-skin Android workbench and local Node.js gateway for **Codex** and **Antigravity** with 30-second QR pairing and zero cloud dependencies.

## Shipped in v1.0

- **Dual-Skin Native Android UI (Jetpack Compose)**: Liquid Glass (GPU backdrop glass) and Paper Journal (cotton-paper stationery, zero GPU backdrop overhead) with instant in-place skin switching.
- **Native Bilingual Support (EN / ZH)**: Automatic system locale detection plus in-app live language switching (`System / English / 中文`) without Activity restarts.
- **5-Second Offline Demo Mode**: Explore both skins, interactive chats, process cards, structured question cards, permissions, and context telemetry with zero gateway setup.
- **30-Second Local Pairing (`npm run up` / `START.cmd`)**: Automatic key generation, LAN/Tailscale IPv4 detection, health verification, and terminal QR code.
- **Codex & Antigravity Adapters**:
  - Streaming replies, attachments, slash commands, model & thinking-level selection, and native subagent discovery.
  - Unified blocking interactions (command/file approvals & structured `ask_question` cards with persistent answered history).
  - Native permission controls (Codex per-session sandbox/approval policy & Antigravity global execution/artifact-review policy) with clear risk-tinted indicators.
  - Turn-by-turn context usage views, subagent fast drag, and expandable Codex tool child commands/files.
  - Queue recall & interrupt-and-edit workflow (`clearQueue: false` preserves unrelated queued prompts).
  - Configurable mobile session cache retention (`7d / 14d / 30d / Forever`).
- **Optional Engineering Hub (APM)**: Disabled by default for zero-dependency operation; cleanly enabled via configuration.

---

## Planned for v1.1

- **On-Demand Mobile Diff Review**: Inspect agent edits to key files/rules from mobile with cross-session deduplicated transfer and zero-prefetch bandwidth budgeting.
- **Cross-Platform Action Abstraction**: Unified turn rollback / re-roll / workspace action registry declared per adapter.
- **Additional Local Agent Adapters**: Community-contributed adapters (e.g., Claude Code, OpenCode) built on `gateway/contracts/platform-port.mjs`.
- **Desktop Packaging**: Signed one-click desktop tray installers for Windows, macOS, and Linux.

## Exploring for v1.2+

- **Independent Quick-Note Memory System**: Lightweight floating capture cards inside chat with automatic expiry and non-blocking keyboard focus.
- **Core / Plugins / Skills Ecosystem**: Modular packaging for optional extensions (Engineering Hub, usage heatmaps, theme packs, and architecture viewers).

---

Have a suggestion or want to build an adapter? Open an issue or check [CONTRIBUTING.md](CONTRIBUTING.md).
