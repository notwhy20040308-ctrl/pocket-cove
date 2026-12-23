# Pocket Cove Android Interaction Inventory

This document summarizes the main interactive flows supported by the Android Compose client (`android-compose/`).

[Home](#home) · [Sessions](#sessions) · [Reading](#reading) · [Composer](#composer) · [Settings & Notifications](#settings)

<a id="home"></a>

## Home

| ID | Action | Entry, Gesture & Result |
| --- | --- | --- |
| H01 | Switch views | Switch between platform directory and project view from the bottom bar. |
| H02 | Refresh home | Pull to refresh sessions and timeline on the home screen or platform detail view. Sessions belonging to archived projects drop out of the default lists and counts. Restoring the project brings them back with their original pin state. |
| H03 | Preserve scroll position | Returning from a chat restores the previous view, tab, and scroll offset. |
| H04 | Inspect platforms & quota | Tap a platform card to open its sessions (including per-platform server counts and lazy per-platform history fetch), account quota details, browser-bridge status/launch controls when supported, usage, or create a new session. |
| H05 | Usage heatmap & recap | Open usage from the home heatmap or platform detail to inspect daily activity and periodic recaps. |
| H06 | Connection diagnostics | Tap the connection status pill to inspect active link latency and health (also in Settings). |
| H07 | App update banner | Tap an available update banner to inspect release metadata or dismiss it. |
| H08 | Quick session peek | Long-press a platform card with recent sessions to slide and jump directly into a session. |
| H09 | Onboarding empty state & offline demo sandbox | Home empty state adapts to real connection state (`UnifiedHomeEmptyStateCard`): Fresh Unpaired suppresses empty quota skeletons and focuses on 30-second QR pairing, 5-second Offline Demo, and Manual Setup; Paired Offline offers retry plus 5G Tailscale reconnect guidance; Connected Empty shows ready engine chips and "Start First Session" CTA. Entering Offline Demo loads the data-driven sandbox (`assets/offline-demo/pack-{en,zh}.json`) covering live progress & goals, queued operations, approvals & Q&A cards, subagents, code diffs, rich Markdown (`carousel` + GitHub Alerts), offline `.html` sandboxed reports, multi-host archived session recovery, usage heatmaps, and round breakdowns; tap "Reset Demo" to restore initial mock state or exit back to the live connection. |

<a id="sessions"></a>

## Session List

| ID | Action | Entry, Gesture & Result |
| --- | --- | --- |
| S01 | Browse pinned, recent & active | Switch tabs or swipe horizontally between pinned, recent, and running sessions. |
| S02 | Open session | Tap any session card to open the chat stream. |
| S03 | Pin / unpin session | Long-press a session row or use the chat overflow menu to toggle pin state. |
| S04 | Archive session | Long-press an archivable session row and confirm archive. The host handles individual archives. Project visibility changes leave this state intact. |
| S05 | Create session | Tap the new session button, pick a supported platform and workspace directory, and submit the opening prompt. |
| S06 | Rename display alias | Use the chat overflow menu to assign a custom display title. |
| S07 | Load more sessions | When more sessions exist on the gateway, tap "Load more sessions" at the bottom of the home screen or full session list (Liquid Glass & Paper Journal) to paginate up to 300 sessions with deduplication, cache sync, and loaded/total progress. |
| S08 | Search home sessions | Tap the search icon in the Liquid Glass or Paper Journal home top bar to filter local sessions immediately by title, ID, workspace, project, or preview, and query the gateway after debounce to merge older history past the initial 60 sessions (graceful offline/legacy fallback). |
| S09 | Browse & restore archived sessions | Open "Archived" from the home sessions card or All Sessions view (phone & tablet) to search archived threads by title, filter by paired PC, inspect read-only history, and restore any thread back to its original host with one tap; archived lists are cached for 60s at the host pool level for instant 0ms revisits, with pull-to-refresh and immediate invalidation on archive/unarchive. |

<a id="reading"></a>

## Chat Reading

| ID | Action | Entry, Gesture & Result |
| --- | --- | --- |
| R01 | Scroll & resume position | Scroll freely through history; use floating jump buttons to return to latest or previous user turns. |
| R02 | Load older history | Scroll to the top edge or tap "Load earlier messages" to paginate backward. |
| R03 | Session outline | Open the outline from the chat menu to search turns and jump directly to a message. |
| R04 | Expand / collapse messages | Tap folded messages or swipe horizontally to tuck a message bubble into an inline tab. |
| R05 | Turn details & copy | Tap a message to inspect full text and copy content. |
| R06 | Inspect turn process | Open turn process details to view reasoning, tool calls, and phase progress. |
| R07 | Immersive media lightbox | Tap inline Markdown, Codex/Antigravity, or attachment image/video thumbnails to open the full-screen black-canvas gallery with pinch-to-zoom, swipeable filmstrip, rotation-safe playback, and local disk caching. |
| R08 | Attachments | Open image, PDF, or video previews and save or share via system apps. |
| R09 | Open HTTPS links | Tap links in messages to launch the system browser or copy on fallback. |
| R10 | Distraction-free mode | Toggle clean reading mode from the chat top bar. |
| R11 | 2D conversation map | Switch to 2D map view to pan, zoom, and jump across conversation chapters. |
| R12 | Code block controls | Toggle line wrap or copy full code blocks directly from the code toolbar. |
| R13 | Search in-chat history | Choose "Search chat history" from the chat top bar overflow menu (Liquid Glass & Paper Journal) to open the floating search bar with instant local match counts, up/down cycling with message highlight, and debounced server-side (or offline demo) full-history snippet search with jump-to-message support. |
| R14 | Rich Markdown & offline HTML report reader | Read alerts and swipe through image carousels inline. Tap a document chip to open Rendered, Raw or Diff. Sandboxed HTML reports can request permitted local media on demand, including images selected by a script. |

<a id="composer"></a>

## Composer & Controls

| ID | Action | Entry, Gesture & Result |
| --- | --- | --- |
| C01 | Draft & full-screen editor | Type in the composer or expand the full-screen draft editor while preserving drafts across navigation. |
| C02 | Queue vs. immediate steer | Choose queued delivery or immediate steer (when supported by the active turn) and submit idempotently. |
| C03 | Attachments | Pick images or files, monitor upload progress, preview thumbnails, or remove items before sending. |
| C04 | Slash commands | Type `/` or open the slash menu to search and invoke platform commands. |
| C05 | Quote reply | Long-press an assistant reply to quote text into the composer. |
| C06 | Re-edit & Edit-Resend | Long-press a sent user message to load its text back into the composer or open Edit & Resend; accepted/queued resends settle cleanly so consecutive edits open immediately, append-only edits remain editable while streaming, and uncertain network-drop receipts expose a Discard & Start New escape button. |
| C07 | Manage queued inputs | Expand the queued-operations tray to inspect, promote, recall, or cancel pending items. |
| C08 | Interrupt active turn | Tap interrupt to stop the current turn (and optionally recall queued/interrupted text). |
| C09 | Live progress & pending approvals | Expand the progress bar to view active steps, tool details, and pending confirmations. |
| C10 | Inspect subagents | Tap the subagent badge in the chat header to jump into child sessions. |
| C11 | Session telemetry | Open context/usage from the chat header to inspect overview, token buckets, and per-step usage. |
| C12 | Model & thinking settings | Tap the model indicator to inspect and update session model or reasoning level. |

<a id="settings"></a>

## Settings & Notifications

| ID | Action | Entry, Gesture & Result |
| --- | --- | --- |
| T01 | Open settings | Access connection, appearance, updates, diagnostics, and cache controls from the top bar or chat menu. |
| T02 | Configure connection | Enter gateway URL and App Key, then run a connection probe. |
| T03 | Theme & appearance | Switch light/dark mode, accent palette, Snowglobe Winter backdrop, fullscreen immersive mode, and visual skin (3D curved-bevel Liquid Glass / Paper Journal). |
| T04 | Streaming cadence | Adjust streaming text cadence for comfortable reading. |
| T05 | Split image & video cache | Inspect storage usage, adjust independent image and video cache quotas, or clear either cache pool directly from Settings. |
| T06 | Task notifications | Toggle completion notifications and tap notifications to jump back to the relevant session. |
| T07 | Diagnostics | View, copy, share, or clear local diagnostic logs. |
| T13 | One-command startup, Start on Login & QR pairing | Run `npm run up` (or double-click `START.cmd` on Windows) to verify `/api/health`, toggle Start on Login in `/setup`, and display the QR code (`pocketcove://pair`); tap **Scan QR Code** inside Pocket Cove to launch the CameraX + ZXing scanner, re-inheriting existing host identity and caches automatically via persistent `gatewayId`. |
