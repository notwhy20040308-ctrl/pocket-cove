# Pocket Cove Android (`android-compose`)

Jetpack Compose 客户端，按 8 个开源 Gradle 模块编译期隔离结构组织（7 个应用模块 + 1 个性能测试模块，[settings.gradle.kts](settings.gradle.kts)），独立维护全部端侧 UI、状态控制、本地存储、网络传输与增量更新逻辑。`android-compose/app/src/main/java`、`kotlin` 及各子模块为唯一源码真源，默认内置零密钥配置（`BuildConfigLocal.java`，默认指向本机回环 `http://127.0.0.1:8899`），可在新机器上直接构建与运行测试。

从 [Android Interaction Inventory](../docs/interaction-inventory.md) 查看完整端侧交互清单与体验路径。

## Gradle 模块拓扑

| 模块 | 职责 |
| --- | --- |
| `:app` | 业务页面、Phone/Pad 双壳层、ViewModel 切片、离线体验沙盒、Haze 实时玻璃宿主、架构与离线 HTML/Markdown 阅读器、Java 网络/SQLite 内核 |
| `:core:ui-contract` | 跨皮肤与扩展唯一契约（`UiSkinTokens`、`UiSurfaceProvider`、`UiSkinPlugin`、`UiSkinRegistry`、`PocketFeatureExtension`、`ExtensionHostServices`） |
| `:core:ui-components` | 皮肤无关的可复用 UI 组件库（仅依赖 `:core:ui-contract`） |
| `:core:material-engine` | 统一 v3 语义 Token 表 `UiDesignTokensV3`、`V3MaterialTheme` 与 `HardwareBuffer` / DivKit 材质引擎 |
| `:core:protocol-kmp` | Android 与 JVM 共享移动路由、平台目录、发布日志、健康与升级 DTO（Ktor + Room 目录缓存） |
| `:benchmarks` | Baseline Profile 与宏观性能测试 APK（覆盖 Offline Demo 冷启动与离线滚动基线） |
| `:skins:skin-glass` | 液态玻璃内置皮肤（API 31–32 / 平板统一 Haze 实时模糊 + Android 13+ 手机真实 `kyant-backdrop` 曲边透镜折射、`GlassEdgeOpticsShader` / `glassCurvedBevelFinish` C∞ 曲边光学、`SnowglobeBackdrop` 冬日水晶球与 `RiverBackdrop`） |
| `:skins:skin-paper` | 纸质手账内置皮肤插件（棉纸纹理、活页印章；零 backdrop 依赖） |

## 核心架构与近期演进（v0.1.12–v0.1.13）

### Java 底层通信与存储 (`app/src/main/java/com/lumi/agentpocket/`)

| 模块 | 职责 |
| --- | --- |
| `PocketHttp.java` | 核心 LAN / Tailscale HTTP 传输、ETag 条件读取、路由选择、请求诊断与 SHA-256 工具 |
| `PocketAttachmentClient.java` | 分片/直传附件上传、独立图片/视频双池 LRU 磁盘缓存与采样位图加载 |
| `PocketUpdateDownloader.java` | 签名 APK / `bsdiff4` 差分包断点续传下载与摘要校验 |
| `PocketStreamClient.java` | SSE 实时流、断线退避重连与 `cursorExpired` 自动重置 |
| `PocketStore.java` | SQLite 本地缓存（会话、消息、草稿、操作回执与通用键值缓存） |
| `PocketModels.java` / `TimelineModel.java` | 会话、消息、2D 群岛地图、时间线项目组解析模型 |

### Kotlin 核心能力 (`app/src/main/kotlin/com/lumi/agentpocket/`)

- **双皮肤与光学系统**：通过 `ServiceLoader` 自动发现 `:skins:skin-glass` 与 `:skins:skin-paper`，统一单份组件加皮肤 Token 注入；Android 13+ 支持无色真实曲边透镜折射与 `C∞` 连续渐变曲边高光（`GlassMeniscus.kt` / `GlassEdgeOpticsShader.kt`），并内置圣诞/冬日水晶球（`SnowglobeBackdrop.kt`）与沉浸全屏切换。
- **富媒体与离线沙盒阅读**：聊天与文档阅读器原生支持 Markdown 内嵌图片、Antigravity `carousel` 多图轮播、GitHub Alerts（`[!NOTE]` / `[!TIP]` / `[!WARNING]`）、Codex 内联图片、纯黑全屏图文视频画廊（支持独立图片 192 MB / 视频 128 MB 缓存池配额），以及内置 `markdown-it` + `Mermaid` 的零联网离线 `.html` 沙盒报告预览。
- **已归档会话找回与多电脑隔离**：`feature/directory/archived/` 提供跨设备已归档会话检索、按电脑过滤、只读回看历史与一键恢复；多主机路由与扫码继承均绑定持久 `gatewayId`，重新扫码同一电脑自动继承主机别名、历史与媒体缓存。
- **5 秒零配置离线体验沙盒**：`core/demo/` 与 `assets/offline-demo/pack-{en,zh}.json` 完整覆盖多状态会话、工具过程、Diff/Markdown/HTML 沙盒报告、`carousel` 轮播、GitHub Alerts、已归档会话恢复、多项目工程中枢、斜杠命令与用量热图。

## 本地测试与构建

1. 复制 `local.properties.example` 为 `local.properties` 并填写本机 Android SDK 路径（`sdk.dir=...`）。
2. 运行结构门禁、全量 JVM/KMP 单元测试与 Debug APK 构建（无需任何私有密钥或证书）：

```bash
python3 android-compose/tools/check_structure.py
cd android-compose
./gradlew :core:protocol-kmp:jvmTest :app:testDebugUnitTest :app:assembleDebug
```

如需构建自签名 Release APK，可通过环境变量或 Gradle 属性提供签名配置：`AGENT_POCKET_KEYSTORE_PATH`、`AGENT_POCKET_KEYSTORE_PASSWORD`、`AGENT_POCKET_KEY_ALIAS`、`AGENT_POCKET_KEY_PASSWORD`。
