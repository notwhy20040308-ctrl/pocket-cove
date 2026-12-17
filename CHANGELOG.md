# Changelog

All notable changes to **Pocket Cove** are documented in this file.

## [0.1.15] - 2026-12-17

### Fixed & Hardened
- **Liquid Glass Zero-Cascade Performance, Continuous Snowfall & 3D Chrome Lens Optics**:
  - Split `ViewportBackdropHost` into a static sky `bgKyantBackdrop` + transparent scrolling `contentKyantBackdrop` combined via `rememberCombinedBackdrop`, keeping `SnowglobeParticleOverlay` and `RiverCurrentOverlay` outside all backdrop captures inside isolated zero-FBO `graphicsLayer {}` RenderNodes (cutting idle Snowglobe GPU in half while letting snow & star currents flow continuously during scroll).
  - Replaced per-resize main-thread `new RuntimeShader(...)` recompilation with bounded `RuntimeShader` pooling (cap 48) + `Modifier.Node` uniform reuse (`GlassCurvedBevelNode` & `FrozenGlassIceShader`), dropping main-thread `draw` median from `5–6 ms` down to `1 ms` and eliminating long-session thermal frame drops.
  - Upgraded Chat TopBar & Bottom Composer (`CHROME`) optics from flat `7.5–8.0 dp` blur to crisp `4.2–4.8 dp` crystal blur + `24 dp / 44 dp` 3D convex perimeter lens (`depthEffect=true`, corner `chromaticAberration=true`), while moving scrolling cards & bubbles off per-item `drawBackdrop` FBOs and replacing `ShadowNode` FBOs with zero-FBO `exteriorDropShadow`.
- **Edit & Resend Reliability (`TurnActionClient` / `TurnActionController` / `TurnActionMenu`)**:
  - Accepted/queued resend responses (`ACCEPTED` / `EXECUTING`) now settle cleanly and clear `TurnActionConfirmationState` instead of silently hijacking and freezing the 2nd Edit & Resend tap with a disabled text field.
  - Non-reverting append-only Edit & Resend stays editable while the active AI turn is streaming (using the fresh preflight `expectedTurnId`), while preserving strict rollback/file-revert guards for `rollbackTurn` and reverting edits.
  - Added a **Discard & Start New** escape button on uncertain network-drop receipts so users are never trapped.
- **Hardened OSS Hygiene & Portable Gateway CI Gates**:
  - `scripts/oss-hygiene-check.mjs` now enforces `config/brand.json` `androidMinifyRelease === true`, zero retired v1 theme files, and zero personal path/domain leaks in public docs.
  - Added reusable `scripts/smoke_portable_gateway.mjs` wired into GitHub Actions CI (`ubuntu-latest` & `windows-latest`) to pack, extract outside the repo, and live-boot the portable gateway ZIP verifying `/api/health` and `/setup`.
  - Removed retired v1 `themes/examples/tidal-drawer.theme.json`, cleaned stale historical architecture docs, fixed `tests/local-setup-ui.test.mjs` `START.cmd` regex for `--setup`, and switched experimental `.github/workflows/ios-build.yml` to manual `workflow_dispatch`.

## [0.1.14] - 2026-12-16

### Added & Improved
- **Snowglobe GPU Performance Overhaul & ~60% Smaller R8-Optimized APK**:
  - Split static offscreen-cached Snowglobe sky (`SnowglobeAtmosphereSky`) from lightweight `SnowglobeParticleOverlay` (pausing particle ticks during phone scroll), added early-out 3-octave FBM & corner-safe bevel rasterization, and enabled R8 release minification in `config/brand.json` (`androidMinifyRelease: true`), cutting the signed Release APK from `72 MB` down to `~27 MB` while boosting cold-start and Compose frame times.
- **Streamlined Onboarding Information Flow (Android Home + PC `/setup`)**:
  - Android Home empty states now adapt to real connection state (`UnifiedHomeEmptyStateCard`): **Fresh Unpaired** hides empty quota skeletons and focuses on 30-second QR pairing & 5-second Offline Demo; **Paired Offline** provides 1-tap retry and 5G Tailscale guidance; **Connected Empty** shows detected local engines and a **Start First Session** CTA instead of repeating QR pairing.
  - PC `/setup` console condenses into a calm 3-step onboarding flow (Ready/Firewall/Tailscale with inline 3-step 5G guide → QR pairing with live **"Phone Connected!"** celebration banner & 1-click Start on Login → Local Engines & 2 MB update check), moving secondary ops tiles into a collapsible Advanced Tools drawer and exposing **Project & Media Workspaces (`defaultWorkspaces`)** directly in General settings.
- **Instant Archived Sessions Cache**:
  - Pool-level 60s archived session cache with zero-spinner revisit, pull-to-refresh, and instant optimistic invalidation on archive/unarchive.
- **Zero-Install Windows Portable Bundle, 2 MB Pure-Node Self-Updater & Tailscale 5G Guide**:
  - `START.cmd` detects bundled `runtime\node.exe` first, auto-continues after `winget` Node.js installation, auto-closes cleanly 3 seconds after background launch, and supports `START.cmd --update` (`gateway/tools/setup/lite-update.mjs`, zero npm deps, pure-Node ZIP + SHA-256 verification & rollback).
  - Added deterministic dual-tier release packager (`scripts/package_gateway_release.py` producing both `~2 MB` lite ZIP and `~35 MB` Windows zero-install standalone ZIP with official signed `node.exe`) and bilingual 3-step 5G remote guide (`docs/guides/remote-access-tailscale.md`).

## [0.1.13] - 2026-12-16

### Added
- **Liquid Glass 3D Curved-Bevel Optical Overhaul & Snowglobe Winter Theme**:
  - Android 13+ phones combine live GPU curved-lens refraction across bars, bottom dock, floating orbs, cards, and crystal-drop user bubbles with a per-pixel `C∞` AGSL curved-bevel shader (`glassCurvedBevelFinish`) and zero-FBO 3D float elevation (saving 2 offscreen FBO passes per control while eliminating harsh white wireframes and flat card edges), paired with pure-code **Snowglobe** Winter crystal optics, **Star River** backdrop, and zero-backdrop **Paper Journal** parity.
- **Native Markdown Rich Media, `carousel`, Alerts & Codex Inline Images**:
  - Native embedded local image previews (with collapsible long captions), Antigravity `carousel` (`<!-- slide -->`) multi-image swipe pagers, and GitHub Alerts (`NOTE` / `TIP` / `IMPORTANT` / `WARNING` / `CAUTION`) across both chat replies and the Markdown reader.
  - Inline local image rendering in Codex commentary & async notices (including nested `.worktrees` parent asset roots), opening into a pure-black full-screen immersive image & video lightbox with 6× zoom, lossless PNG view, on-demand 720p video preview transcoding, and split persistent Image & Video LRU cache pools.
- **Archived Sessions Browser & 1-Tap Cross-Device Recovery**:
  - Browse, search, filter by paired computer, inspect read-only history, and unarchive Codex & Antigravity sessions cleanly across Phone (1-tap Home card footer & All Sessions topbar) and Tablet.
- **Multi-Project Engineering Hub Switcher & Multi-PC Setup Polish**:
  - Persistent Engineering Hub project switcher with alias normalization and last-project memory.
  - Stable host identity (`gid`) & Tailscale preservation on QR re-scan (updating existing PC profiles without creating duplicates), `/setup` **Start on Login** toggle, and Windows/Linux Node 22 gateway CI hardening.

## [0.1.12] - 2026-12-11

### Added
- **Offline Sandboxed HTML Report Reader & Bidirectional Pin Sync**:
  - Zero-network sandboxed HTML report preview (bundled Mermaid & Tailwind) inside the unified `Rendered | Raw | Diff` reader, plus bidirectional native session pin sync for Codex & Antigravity.
- **Plugin Decoupling, Unified Brand Config & Portable PC Gateway**:
  - `ServiceLoader` skin & extension SPI decoupling, declarative `config/brand.json`, deep full-history outline search with centered snippet highlights, Antigravity background task status drawer, Codex `notLoaded` self-healing, stale uncertain receipt recovery, and zero-dependency Portable PC Gateway ZIP release bundle.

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
