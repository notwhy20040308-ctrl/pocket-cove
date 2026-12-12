# `ui/host/` — MainActivity Host Composition Helpers

Cohesive host-layer modules extracted from `MainActivity.kt` (`package com.lumi.agentpocket`), keeping `MainActivity` focused on Activity lifecycle, intent routing, and top-level host composition.

| Member | Responsibility |
| --- | --- |
| `DeviceDeskHome.kt` | Device hub session directory and tablet secondary picker only. Phone and tablet use their original home surfaces. |
| `PocketAppChrome.kt` | `PocketThemeHostState`, skin/pack switching, `PocketIntent` dispatch, `ConfirmSurfacePackEffect`, and root `CompositionLocalProvider` wiring |
| `PocketAppDialogs.kt` | `rememberPocketHostHub` (`HostHubController` wiring) and in-window dialogs/sheets (`PocketAppDialogsHost`) |
| `PocketAppEffects.kt` | Polling runners, motion/resume/foreground/network/notification effects, incoming theme pack import, hub overview prewarm, `PocketLiveSyncHostState`, and `onStop` live-sync policy |
| `PocketAppOverlays.kt` | `PocketHostOverlaysState`, `PocketHubNavigationState`, [adaptive Chat/Home stage](../shell/) (`PocketAppMainStage`), Settings bottom sheet host, pairing QR scanner overlay, and Antigravity permissions host wrapper |
| `SecondaryChatHost.kt` | Tablet split-screen secondary chat pane host wiring, independent reading state, and session lifecycle bridge |
