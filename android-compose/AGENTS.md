# Android Compose Module Guidelines

> Applies to `android-compose/`. See root [CONTRIBUTING.md](../CONTRIBUTING.md) for repository-wide workflow and licensing.

- **Architecture & Dual-Skin Boundaries**:
  - Pass state and intents through Headless Ports (`core/port/HomePort.kt`, `core/port/ChatPort.kt`), `ChatContinuity`, and `UiIntentBus` rather than drilling long callback chains.
  - Keep `feature/` and `ui/` strictly free of `LocalPaperJournal.current` branches (enforced by `SkinCouplingRatchetTest`). Derive skin differences from `AdaptiveSheetTokens` / `PocketSurface` / `ChatSurfaces`.
  - Keep Paper Journal strictly free of GPU backdrop / `GlassProbe` calls, and never use `MaterialTheme.colorScheme.surfaceVariant` cards.
  - Theme envelope signature verification uses **P-256 / SHA256withECDSA**; switching skins must preserve drafts, cursor position, reading scroll offset, and live SSE subscriptions.
- **Internationalization (i18n)**:
  - Default resources live in `res/values/strings*.xml` (English) with Simplified Chinese in `res/values-zh/strings*.xml`.
  - Never add hardcoded Chinese string literals in `src/main/kotlin` — `I18nRatchetTest` enforces both the literal ceiling and 100% EN/ZH key & format-specifier parity.
- **Interaction Ergonomics**:
  - Core settings and daily flows stay within 2–3 interactions; opening sub-sheets keeps the parent settings context anchored behind.
- **Build & Verification**:
  - Copy `local.properties.example` to `local.properties` and set `sdk.dir` (never commit `local.properties`).
  - Run unit tests and debug APK build: `./gradlew :app:testDebugUnitTest :app:assembleDebug`.
  - The module depends on `material-icons-core` (not `material-icons-extended`); draw custom vector icons with Compose `Canvas`.
