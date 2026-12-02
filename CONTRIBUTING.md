# Contributing to Pocket Cove

Thank you for your interest in contributing to Pocket Cove!

## Development Setup

1. **Gateway (`gateway/`)**:
   - Requires Node.js 22.13+.
   - Run all gateway tests: `npm test`
2. **Android Client (`android-compose/`)**:
   - Requires JDK 21 and Android SDK (compileSdk 36, minSdk 28).
   - Copy `android-compose/local.properties.example` to `android-compose/local.properties` and configure `sdk.dir`.
   - Run all Android unit tests: `cd android-compose && ./gradlew :app:testDebugUnitTest`
   - Build debug APK: `cd android-compose && ./gradlew :app:assembleDebug`

## UI & Architecture Guidelines

- **Dual-Skin Parity**: Every user-facing feature in `android-compose/` must work cleanly in both **Liquid Glass** and **Paper Journal** skins.
- **Paper Isolation**: Paper Journal code paths must remain strictly free of `liquidGlass*`, `drawBackdrop`, and `GlassProbe` hits.
- **Zero Feature-Layer Skin Coupling**: `SkinCouplingRatchetTest` enforces zero `LocalPaperJournal.current` reads inside `feature/` and `ui/`. Pass explicit tokens or `paper: Boolean` through theme contracts.
- **Never Commit Secrets**: Never commit `gateway.json`, `local.properties`, `*.p12`, `*.pem`, `*.keystore`, or personal session logs.

## Contributor Licensing

By submitting a pull request or patch to this repository, you confirm that you have the right to contribute the work and agree that your contribution is licensed under the **Apache License, Version 2.0 ([Apache-2.0](LICENSE))** (Section 5).
