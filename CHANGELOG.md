# Changelog

All notable changes to **AgentPocket** are documented in this file.

## [1.0.0] - 2026-12-02

### Added
- **Dual-Skin Native Android Client (Jetpack Compose)**:
  - **Liquid Glass** (GPU backdrop refraction, theme-harmonized ambient glow, continuous squircle geometry) and **Paper Journal** (cotton-paper stationery aesthetic, zero GPU backdrop overhead) with instant in-place skin switching.
- **30-Second Local Pairing & One-Command Launcher**:
  - `npm run up` and Windows `START.cmd` automatically initialize `~/.agent-pocket/gateway.json`, preserve credentials across runs, verify loopback `/api/health`, and render a terminal QR code (`agentpocket://pair?v=1&...`).
- **5-Second Offline Demo Mode**:
  - Zero-gateway interactive sandbox accessible directly from the unpaired Home screen and Settings across both skins, showcasing chats, expandable tool children, answered question cards, permissions, and context telemetry.
- **Native Bilingual UI (English & Simplified Chinese)**:
  - Automatic system locale detection plus zero-recreate in-app language switching (`System / English / 中文`).
- **Codex & Antigravity Adapters**:
  - Streaming replies, attachments, slash commands, model & thinking-level controls, subagent discovery, and unified blocking interactions (approvals & structured `ask_question` cards).
  - Authentic native permission controls: Codex per-session sandbox & approval policies (`read-only / workspace-write / full-access` & `on-request / untrusted / never`) and Antigravity global policies (`Off / Auto / Sandbox / Turbo` & `Request Review / Agent Decides / Always Proceed`) with semantic risk-tinted icons.
  - Turn-by-turn context usage views, subagent fast drag, and expandable Codex tool child commands/files.
  - Chronological process timeline (`1 -> N`) and on-demand unified Diff & Markdown (`Rendered | Raw`) reader sheet.
  - Queue recall & interrupt-and-edit workflow (`clearQueue: false` preserves unrelated queued messages).
  - Configurable local session cache retention (`7d / 14d / 30d / Forever`).
- **Optional Engineering Hub (APM)**:
  - Disabled by default (`capabilities.apm: false`) for zero-dependency local use; cleanly opt-in via configuration.
