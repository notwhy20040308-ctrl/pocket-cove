# AgentPocket Android (`android-compose`)

Jetpack Compose 客户端，独立维护全部端侧 UI、状态控制、本地存储、网络传输与增量更新逻辑。`android-compose/app/src/main/java` 与 `kotlin` 为源码真源，默认内置零密钥配置（`BuildConfigLocal.java`，默认指向本机回环 `http://127.0.0.1:8899`），可在新机器上直接构建与运行测试。

## 目录结构

### Java 底层通信与存储 (`app/src/main/java/com/lumi/agentpocket/`)

| 模块 | 职责 |
| --- | --- |
| `PocketHttp.java` | 核心 mTLS / LAN / Relay HTTP 传输、路由选择、请求诊断与 SHA-256 工具 |
| `PocketAttachmentClient.java` | 分片/直传附件上传、64 MiB 磁盘 LRU 缓存与采样位图加载 |
| `PocketUpdateDownloader.java` | 签名 APK / bsdiff 差分包断点续传下载与摘要校验 |
| `PocketStreamClient.java` | SSE 实时流、断线退避重连、路由故障转移与 `cursorExpired` 重置 |
| `PocketStore.java` | SQLite Schema v2 本地缓存（会话、消息、草稿、操作回执） |
| `PocketModels.java` / `TimelineModel.java` | 会话、消息、2D 群岛地图、时间线项目组解析模型 |
| `PocketRelay.java` / `PocketDiagnostics.java` | 云中继端到端签名鉴权与端侧链路诊断记录 |

### Kotlin 核心层与业务域 (`app/src/main/kotlin/com/lumi/agentpocket/`)

| 目录 | 模块 | 职责 |
| --- | --- | --- |
| 根入口 | `MainActivity.kt`、`AppUpdateCheckJob.kt`、`TaskNotifications.kt` | Activity 宿主、后台更新检查任务、通知轮询 |
| `ui/` | `AgentPocketViewModel.kt`、`AgentPocketUiState.kt` | 顶层协调 ViewModel（只做状态汇总与委托）与不可变 UI 状态定义 |
| `core/designsystem/` | `DreamTheme.kt`、`LiquidGlass.kt`、`SoapBubbleShader.kt`、`PocketBrandIcons.kt`、`StableGlassSheet.kt`、`theme/` | 配色主题、液态玻璃特效、共享弹层容器与品牌图标 |
| `core/extension/` | `PocketExtensionHost.kt`、`PocketExtensionRegistry.kt`、`AppExtensionBridges.kt` | 基于 `ServiceLoader` 的可选特性扩展宿主、诊断路由/图标注册表与 `ExtensionHttpClient`/`ExtensionKeyValueStore` 适配桥 |
| `core/update/` | `AppUpdateController.kt`、`AppUpdater.kt`、`UpdateDelta.kt`、`UiConfigStore.kt`、`AppUpdateUi.kt` | 签名增量 OTA、bsdiff 还原、签名 `ui-config` 热配置校验与更新弹窗 |
| `feature/workbench/` | `WorkbenchDirectoryController.kt`、`SessionHistoryController.kt`、`SessionSendController.kt`、`AttachmentController.kt`、`SessionAuxController.kt` | 会话目录、历史分页/SSE、草稿与即时/等待发送、附件上传、模型设置/热图/指标 |
| `feature/workbench/` | `WorkbenchModels.kt`、`WorkbenchModelParsers.kt`、`WorkbenchFixtures.kt`、`SessionCapabilities.kt`、`MessageReconcile.kt`、`HistoryWalk.kt`、`UsageHeatmapModels.kt` | 领域模型、JSON 解析器、联调夹具与消息/历史对账纯逻辑 |
| `feature/workbench/` | `PlatformWorkbenchScreen.kt`、`WorkbenchDirectoryCards.kt`、`WorkbenchSessionDirectory.kt`、`WorkbenchChatChrome.kt`、`WorkbenchQuotaContextSheet.kt`、`WorkbenchDraftEditorSheet.kt`、`UsageHeatmapSheet.kt`、`AttachmentPreview.kt`、`PocketSettingsSheet.kt`、`PocketDiagnosticsSheet.kt`、`Dialogs.kt` | 平台工作台首页、账号额度面板、28 天用量热图、会话顶栏/草稿/设置/诊断抽屉 |
| `feature/map/` | `ArchipelagoChatScreen.kt`、`ArchipelagoCanvas.kt`、`ArchipelagoMessageStream.kt` | 会话主屏、2D 群岛画布与纵向 Markdown 消息流 |
| `feature/bubble/` | `LiquidBubbleScreen.kt`、`LiquidBubbleCards.kt` | 液态气泡发现页与卡片组件 |

## 本地测试与构建

1. 复制 `local.properties.example` 为 `local.properties` 并填写本机 Android SDK 路径（`sdk.dir=...`）。
2. 运行全量 JVM 单元测试与 Debug APK 构建（无需任何私有密钥或证书）：

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

如需构建自签名 Release APK，可通过环境变量或 Gradle 属性提供签名配置：`AGENT_POCKET_KEYSTORE_PATH`、`AGENT_POCKET_KEYSTORE_PASSWORD`、`AGENT_POCKET_KEY_ALIAS`、`AGENT_POCKET_KEY_PASSWORD`。

## 项目架构阅读器

正文由 `docs/architecture/manifest.json` 登记，并通过现有架构读取接口获取。APK 在 `app/src/main/assets/architecture-reader/` 内置 markdown-it 14.3.3 和 Mermaid 11.17.2 的 npm 浏览器发行文件及许可证。升级渲染器时，从对应版本的 npm tarball 核对 dist.integrity，取 dist 下的同名 min.js 和 LICENSE。阅读器只从本地来源加载这些资源。
