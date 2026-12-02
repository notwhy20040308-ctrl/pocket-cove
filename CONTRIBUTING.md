# Contributing to Pocket Cove

Thank you for your interest in contributing to Pocket Cove!

## Development Setup

1. **Gateway (`gateway/`)**:
   - Requires **Node.js 22.13+** (uses built-in `node:sqlite` and `node:test`, zero npm runtime dependencies).
   - Run all gateway tests: `npm test`
   - Run repository hygiene checks: `node scripts/oss-hygiene-check.mjs`
2. **Android Client (`android-compose/`)**:
   - Requires **JDK 21** and **Android SDK** (`compileSdk 36`, `targetSdk 35`, `minSdk 28`).
   - Copy [android-compose/local.properties.example](android-compose/local.properties.example) to `android-compose/local.properties` and configure `sdk.dir`.
   - Run all Android unit tests: `cd android-compose && ./gradlew --no-daemon :app:testDebugUnitTest`
   - Build debug APK: `cd android-compose && ./gradlew --no-daemon :app:assembleDebug`

## Toolchain Versions & Troubleshooting

Exact pinned versions are declared in [android-compose/gradle/libs.versions.toml](android-compose/gradle/libs.versions.toml), [android-compose/gradle/wrapper/gradle-wrapper.properties](android-compose/gradle/wrapper/gradle-wrapper.properties), and [android-compose/app/build.gradle.kts](android-compose/app/build.gradle.kts):

| Component | Pinned Version | Source |
| --- | --- | --- |
| Node.js (Gateway & CI scripts) | `>= 22.13.0` | [package.json](package.json) |
| JDK (Android build & JVM toolchain) | **JDK 21** (`jvmToolchain(21)`) | [android-compose/app/build.gradle.kts](android-compose/app/build.gradle.kts) |
| Gradle Wrapper | `9.1.0` (`distributionSha256Sum` pinned) | [android-compose/gradle/wrapper/gradle-wrapper.properties](android-compose/gradle/wrapper/gradle-wrapper.properties) |
| Android Gradle Plugin (AGP) | `9.0.1` | [android-compose/gradle/libs.versions.toml](android-compose/gradle/libs.versions.toml) |
| Kotlin / Compose Compiler | `2.3.20` | [android-compose/gradle/libs.versions.toml](android-compose/gradle/libs.versions.toml) |
| Jetpack Compose BOM | `2026.03.01` | [android-compose/gradle/libs.versions.toml](android-compose/gradle/libs.versions.toml) |
| Android SDK | `compileSdk 36`, `targetSdk 35`, `minSdk 28` | [android-compose/app/build.gradle.kts](android-compose/app/build.gradle.kts) |

### Common Troubleshooting

- **JDK version mismatch (`Unsupported class file major version` or toolchain errors)**: Point `JAVA_HOME` (and Android Studio's Gradle JDK setting) to **JDK 21**. AGP 9.0.1 and Gradle 9.1.0 will fail on JDK 17 or older.
- **Missing Android SDK 36 (`android-36`)**: Install **Android SDK Platform 36** and matching Build-Tools via Android Studio SDK Manager or `sdkmanager "platforms;android-36"`, then confirm `sdk.dir` in `android-compose/local.properties`.
- **Older Android Studio IDE**: AGP 9.0.1 requires an Android Studio release supporting AGP 9.0+. If your IDE version is older, you can still build and test reliably from the command line using the repository's bundled wrapper (`./gradlew`).
- **Windows file locks, stale Gradle daemons, or constrained RAM**: Always pass `--no-daemon` (for example, `./gradlew --no-daemon :app:testDebugUnitTest`). Default JVM heap is configured in [android-compose/gradle.properties](android-compose/gradle.properties) (`-Xmx2560m`).
- **Pre-PR Verification**: Before opening a pull request, run `npm test`, `node scripts/oss-hygiene-check.mjs`, and (for Android edits) `cd android-compose && ./gradlew --no-daemon :app:testDebugUnitTest`.

## UI & Architecture Guidelines

- **Dual-Skin Parity**: Every user-facing feature in `android-compose/` must work cleanly in both **Liquid Glass** and **Paper Journal** skins.
- **Paper Isolation**: Paper Journal code paths must remain strictly free of `liquidGlass*`, `drawBackdrop`, and `GlassProbe` hits.
- **Zero Feature-Layer Skin Coupling**: `SkinCouplingRatchetTest` enforces zero `LocalPaperJournal.current` reads inside `feature/` and `ui/`. Pass explicit tokens or `paper: Boolean` through theme contracts.
- **Never Commit Secrets or Build Artifacts**: Never commit `gateway.json`, `local.properties`, `*.p12`, `*.pem`, `*.keystore`, `*.sqlite`, `*.apk`, `agent-pocket-update-root.txt`, or personal session logs. [scripts/oss-hygiene-check.mjs](scripts/oss-hygiene-check.mjs) enforces these rules automatically.

## Contributor Licensing

By submitting a pull request or patch to this repository, you confirm that you have the right to contribute the work and agree that your contribution is licensed under the **Apache License, Version 2.0 ([Apache-2.0](LICENSE))** (Section 5).

- Keep new third-party dependencies compatible with **Apache-2.0** (avoid copyleft or proprietary binaries) and document newly added third-party components in [NOTICE](NOTICE).
- Source contributions are licensed under Apache-2.0; official trademarks and brand assets remain subject to [TRADEMARKS.md](TRADEMARKS.md) (Apache-2.0 Section 6).
