# AgentPocket iOS (SwiftUI + Shared KMP Protocol)

Native Apple SwiftUI client for AgentPocket (iOS 17+ base, with progressive `#available(iOS 26.0, *)` Liquid Glass chrome when compiled with the iOS 26 SDK). All gateway HTTP wire logic, DTOs, and Room SQLite caching are shared with Android via `:core:protocol-kmp` (`AgentPocketProtocol.xcframework`, backed by Ktor's native Apple `Darwin` / `NSURLSession` engine).

## 1. Cloud Build on GitHub Actions (`macos-15`)

No local Mac is required to verify compilation or produce an unsigned `.ipa`:

1. Trigger **Actions -> `iOS SwiftUI Build (KMP XCFramework)`** (`workflow_dispatch`), or push changes touching `android-compose/core/protocol-kmp/**`, `ios-swiftui/**`, or `.github/workflows/ios-build.yml`.
2. The `macos-15` runner executes:
   - `python3 android-compose/tools/check_structure.py`
   - `./gradlew :core:protocol-kmp:jvmTest :core:protocol-kmp:iosSimulatorArm64Test :core:protocol-kmp:assembleAgentPocketProtocolReleaseXCFramework`
   - `xcodegen generate` in `ios-swiftui/`
   - `xcodebuild -sdk iphonesimulator` compile check against the generated `AgentPocketProtocol.xcframework`
   - Unsigned ARM64 `iphoneos` archive packaged into `AgentPocket-ios-unsigned.ipa`
3. Download `AgentPocket-ios-unsigned.ipa` and `AgentPocketProtocol.xcframework.zip` from the workflow run artifacts.

## 2. Zero-Cost Smoke Testing on `tiann/iDroid` (ARM64 Android)

You can smoke-test the unsigned ARM64 `.ipa` directly on an ARM64 Android device running `tiann/iDroid` without an Apple Developer certificate:

1. Download `AgentPocket-ios-unsigned.ipa` from the GitHub Actions run artifact.
2. Transfer the `.ipa` to your Android device and install/launch it inside `iDroid` (no code signing required for unsigned iDroid sideloading).
3. Open **连接设置** (gear icon), enter your LAN Gateway URL (e.g. `http://10.0.0.x:8899`) and `X-Pocket-App-Key`, tap **测试 /api/health**, and save.
4. Verify the 4 MVP flows: session list sync -> conversation messages -> Markdown document review sheet (Rendered/Raw toggle + 1-tap "通过此方案" / "写审阅意见") -> sending a follow-up message.

## 3. Local Xcode & TestFlight Signed Builds (macOS)

Once a Mac with Xcode 16+ is available:

```bash
# 1. Build the KMP XCFramework
cd android-compose
./gradlew :core:protocol-kmp:assembleAgentPocketProtocolReleaseXCFramework

# 2. Generate the Xcode project via XcodeGen
cd ../ios-swiftui
brew install xcodegen
xcodegen generate

# 3. Open in Xcode, select your Apple Development Team, and Run / Archive for TestFlight
open AgentPocket.xcodeproj
```
