# ADR 0002: iOS SwiftUI Client in Monorepo Sharing `:core:protocol-kmp`

## Context
AgentPocket needs an iOS companion client with native Apple UI ergonomics (iOS 17+ base with progressive iOS 26 Liquid Glass chrome) without duplicating Gateway wire contracts, DTO serialization, or offline Room SQLite caching already maintained for Android.

## Decision
Keep the iOS client inside this monorepo under `ios-swiftui/` as a 100% native SwiftUI app generated via XcodeGen (`ios-swiftui/project.yml`), consuming `:core:protocol-kmp` compiled to a static `AgentPocketProtocol.xcframework` backed by Ktor's native Apple `Darwin` (`NSURLSession`) engine and Room KMP iOS storage. Automate KMP iOS tests, Simulator compilation, and unsigned ARM64 `.ipa` packaging on GitHub Actions `macos-15` (`.github/workflows/ios-build.yml`) so Windows-first contributors can validate and smoke-test builds without owning a local Mac.

## Consequences
Protocol changes in `:core:protocol-kmp` stay type-checked in one repository across JVM, Android, and iOS (`iosArm64`/`iosSimulatorArm64`) while preserving zero UI-layer coupling between Jetpack Compose and SwiftUI. Windows verification covers `check_structure.py`, JVM/Android compilation, and KMP `MockEngine` tests, while final Kotlin/Native XCFramework linking and SwiftUI compilation are gated on the `macos-15` GitHub Actions runner.
