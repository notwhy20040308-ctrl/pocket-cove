# Android 原生主题接手说明

IDEA-002 阶段 1。基线为 v1.0.106 的本地提交 `64d479f`，验收代码位于本地 `main` 的 `caeaa90`。两套内置主题已接入同一条最近会话、聊天、过程详情和设置路径。

## 聊天信息流

作者通过 `manifest.host.optional` 或 `required` 声明 `stream.policy.v1`，再在 `manifest.streamPolicy` 填写偏好。工坊使用合成会话挂载正式聊天列表和过程详情，采用与桌面相同的验证方式。原生收发、审批、轮次动作、读位和文件还原确认归宿主。[字段与兼容向量](../theme-kit/host-abi.md#chat-stream-policy) · [流控制器](app/src/main/kotlin/com/lumi/agentpocket/core/stream/README.md) · [交互回归](app/src/androidTest/kotlin/com/lumi/agentpocket/stream/README.md)

## 视觉开发入口

| 要改的部分 | 接口与归属 |
| --- | --- |
| 独立页面骨架 | 在 [NativePages.kt](app/src/main/kotlin/com/lumi/agentpocket/core/theme/NativePages.kt) 覆盖 Directory、Chat、Process 或 Settings，在 [NativeThemeEngine.kt](app/src/main/kotlin/com/lumi/agentpocket/core/theme/NativeThemeEngine.kt) 将页面实现和组件实现注册给对应主题。两套主题当前沿用已有页面作为默认实现 |
| 标题栏、页底输入容器和消息气泡 | [ChatSurfaces.kt](app/src/main/kotlin/com/lumi/agentpocket/core/theme/ChatSurfaces.kt) 提供 bar 和 message。纸质主题已经走独立表面。地图沿用原有玻璃外观 |
| 可展示的数据 | [DirectoryProjection](app/src/main/kotlin/com/lumi/agentpocket/core/theme/DirectoryProjection.kt)、[ChatProjection](app/src/main/kotlin/com/lumi/agentpocket/core/theme/ChatProjection.kt)、[TurnProcessProjection](app/src/main/kotlin/com/lumi/agentpocket/core/theme/TurnProcessPage.kt)、[SettingsProjection](app/src/main/kotlin/com/lumi/agentpocket/core/theme/SettingsProjection.kt) 按页面提供数据。[SessionProjection](app/src/main/kotlin/com/lumi/agentpocket/core/theme/SessionProjection.kt) 只公开呈现所需的会话字段。目录只取工程摘要，输入区只取附件显示信息 |
| 点击、文件选择与发送 | [PocketIntent 和 PocketDispatch](app/src/main/kotlin/com/lumi/agentpocket/core/theme/PocketIntent.kt) 定义动作。[宿主派发器](app/src/main/kotlin/com/lumi/agentpocket/ui/themehost/ThemeControllerDispatch.kt) 接现有控制器。目录按 ID 回查，聊天校验当前会话。文件选择结果交给 Activity，发送时控制器重新核对能力、连接、附件和发送方式 |
| 过程与返回 | OpenProcess 携带消息 ID，CloseProcess 回原聊天。宿主保存打开的详情并读取工具记录。主题收到只读的加载状态与结果 |
| 阅读、编辑和运行中投递 | [ChatContinuity](app/src/main/kotlin/com/lumi/agentpocket/core/theme/ChatContinuity.kt) 保存消息、段落、跟随状态和输入选区。[ThemeHandoff](app/src/main/kotlin/com/lumi/agentpocket/core/theme/ThemeHandoff.kt) 记录切换时的路由、草稿版本和操作号。恢复先核对当前会话与草稿修订号。回执与队列一直由同一组控制器消费 |
| 缺项和崩溃回退 | 注册表检查 ThemeSurface 清单，返回具体缺项。每次挂载使用独立的 [Compose 渲染边界](app/src/main/kotlin/com/lumi/agentpocket/ui/themehost/ThemeMount.kt)。正常页面在提交组合作业后登记为可用主题。候选渲染失败后恢复上一套完整主题，最终回退到内置玻璃 |

## 纸质主路径实测

Android 15 模拟器使用 Debug APK，从最近会话和完整目录进入聊天，切换等待与即时、打开长文编辑器、本轮过程、会话菜单和设置，再返回原聊天。连续三次快速输入逐字回读一致。另在玻璃设置里注入一次纸质挂载异常，原进程恢复玻璃设置，关闭后草稿仍在原会话。

**已经分开的表面**包括最近会话纸质列表、聊天标题栏容器、页底输入容器、消息气泡。消息表面测试对同一输入分别调用两套实现，玻璃命中 chatBubbleGlass，纸质为零。纸质实际运行也没有命中 chatBubbleGlass。

**仍需重绘的部位**包括首页顶栏按钮、额度卡、运行中会话卡、底部导航、聊天加载或空态卡、跳转胶囊、长文编辑器与设置卡片，以及本轮过程和设置共用的玻璃弹层。发送方式滑块、聊天菜单和输入框还使用页面内的边线、透明底色或渐变。[发送方式控件](app/src/main/kotlin/com/lumi/agentpocket/feature/chat/WorkbenchChatChrome.kt) 和 [会话菜单及输入框](app/src/main/kotlin/com/lumi/agentpocket/feature/map/ArchipelagoChatScreen.kt) 可由主题页面逐项替换。

下表由模拟器调用栈按路由、组件和源码位置去重。弹层出现时，底下的页面可能同时重绘。FloatingJumpPill 在判断是否显示前就记录调用。表中保留这些命中，原始栈可在本机证据目录回查。

| 发生调用时的路由 | 命中的玻璃入口 | 调用文件及行号 |
| --- | --- | --- |
| Recent | liquidGlass | [PlatformWorkbenchScreen.kt](app/src/main/kotlin/com/lumi/agentpocket/feature/directory/PlatformWorkbenchScreen.kt) 472, 613, 693, 715；[WorkbenchDirectoryCards.kt](app/src/main/kotlin/com/lumi/agentpocket/feature/directory/WorkbenchDirectoryCards.kt) 466, 1047；[WorkbenchSessionDirectory.kt](app/src/main/kotlin/com/lumi/agentpocket/feature/directory/WorkbenchSessionDirectory.kt) 644, 665 |
| Recent | liquidGlassCardLite | [LiquidGlass.kt](app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/LiquidGlass.kt) 255；[WorkbenchDirectoryCards.kt](app/src/main/kotlin/com/lumi/agentpocket/feature/directory/WorkbenchDirectoryCards.kt) 466, 1047 |
| Chat | FloatingJumpPill | [ArchipelagoMessageStream.kt](app/src/main/kotlin/com/lumi/agentpocket/feature/map/ArchipelagoMessageStream.kt) 633 |
| Chat | liquidGlass | [ArchipelagoMessageStream.kt](app/src/main/kotlin/com/lumi/agentpocket/feature/map/ArchipelagoMessageStream.kt) 122 |
| Chat | liquidGlassCardLite | [ArchipelagoMessageStream.kt](app/src/main/kotlin/com/lumi/agentpocket/feature/map/ArchipelagoMessageStream.kt) 122 |
| Process | SheetCloseButton | [TurnProcessPage.kt](app/src/main/kotlin/com/lumi/agentpocket/core/theme/TurnProcessPage.kt) 26 |
| Process | StableGlassBottomSheet | [StableGlassSheet.kt](app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/StableGlassSheet.kt) 100；[TurnProcessPage.kt](app/src/main/kotlin/com/lumi/agentpocket/core/theme/TurnProcessPage.kt) 22 |
| Process | liquidGlassSheetOverlay | [StableGlassSheet.kt](app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/StableGlassSheet.kt) 321 |
| DraftEditor | GlassEditorActionPill | [WorkbenchDraftEditorSheet.kt](app/src/main/kotlin/com/lumi/agentpocket/feature/chat/WorkbenchDraftEditorSheet.kt) 319, 348 |
| DraftEditor | SheetCloseButton | [WorkbenchDraftEditorSheet.kt](app/src/main/kotlin/com/lumi/agentpocket/feature/chat/WorkbenchDraftEditorSheet.kt) 159 |
| DraftEditor | StableGlassBottomSheet | [StableGlassSheet.kt](app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/StableGlassSheet.kt) 100；[WorkbenchDraftEditorSheet.kt](app/src/main/kotlin/com/lumi/agentpocket/feature/chat/WorkbenchDraftEditorSheet.kt) 108 |
| DraftEditor | liquidGlass | [WorkbenchDraftEditorSheet.kt](app/src/main/kotlin/com/lumi/agentpocket/feature/chat/WorkbenchDraftEditorSheet.kt) 249, 304 |
| DraftEditor | liquidGlassCardLite | [WorkbenchDraftEditorSheet.kt](app/src/main/kotlin/com/lumi/agentpocket/feature/chat/WorkbenchDraftEditorSheet.kt) 249, 304 |
| DraftEditor | liquidGlassSheetOverlay | [StableGlassSheet.kt](app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/StableGlassSheet.kt) 321 |
| SessionMenu | StableGlassBottomSheet | [PocketSettingsSheet.kt](app/src/main/kotlin/com/lumi/agentpocket/feature/settings/PocketSettingsSheet.kt) 100 |
| Settings | SheetCloseButton | [PocketSettingsSheet.kt](app/src/main/kotlin/com/lumi/agentpocket/feature/settings/PocketSettingsSheet.kt) 126 |
| Settings | StableGlassBottomSheet | [PocketSettingsSheet.kt](app/src/main/kotlin/com/lumi/agentpocket/feature/settings/PocketSettingsSheet.kt) 100；[StableGlassSheet.kt](app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/StableGlassSheet.kt) 100 |
| Settings | liquidGlass | [PlatformWorkbenchScreen.kt](app/src/main/kotlin/com/lumi/agentpocket/feature/directory/PlatformWorkbenchScreen.kt) 613, 693；[PocketSettingsSheet.kt](app/src/main/kotlin/com/lumi/agentpocket/feature/settings/PocketSettingsSheet.kt) 231, 291, 381；[WorkbenchDirectoryCards.kt](app/src/main/kotlin/com/lumi/agentpocket/feature/directory/WorkbenchDirectoryCards.kt) 466, 1047；[WorkbenchSessionDirectory.kt](app/src/main/kotlin/com/lumi/agentpocket/feature/directory/WorkbenchSessionDirectory.kt) 644, 665 |
| Settings | liquidGlassCardLite | [PocketSettingsSheet.kt](app/src/main/kotlin/com/lumi/agentpocket/feature/settings/PocketSettingsSheet.kt) 231, 291, 381；[WorkbenchDirectoryCards.kt](app/src/main/kotlin/com/lumi/agentpocket/feature/directory/WorkbenchDirectoryCards.kt) 466, 1047 |
| Settings | liquidGlassSheetOverlay | [StableGlassSheet.kt](app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/StableGlassSheet.kt) 321 |

## 验证和复跑

- 从 android-compose 运行 gradlew.bat testDebugUnitTest assembleDebug。运行前清除继承的 GRADLE_USER_HOME，本机缓存用 --gradle-user-home 指定。最终 JUnit 记录为 153 项执行通过，0 失败，0 跳过。新增 6 项覆盖缺项、故障回退、段落与邻近消息降级、同号去重、渲染落后时的连续输入、真实玻璃入口与干净路径。
- 两项既有差分测试使用稳定频道已存在的 122 → 125 签名材料。POCKET_UPDATE_FIXTURE 指向 build/idea002-stage1/apk-fixture，POCKET_UPDATE_BASE_VERSION 为 122。Release 额外执行 :app:compileReleaseKotlin，产出的 Kotlin 调用方 class 对 GlassProbe 的引用数为 0。
- Debug 追踪可用 adb shell setprop log.tag.PocketGlass DEBUG 打开，用 INFO 关闭。故障复现可用同样方式打开 PocketSkinFault，在设置里选择纸质主题后恢复为 INFO。
- 本机证据位于 android-compose/build/idea002-stage1。glass-final.log 保存主路径原始栈，mount-fault.log 保存故障回退，path.json 记录交互断言，checks.json 和 gradle.log 保存构建结果。实屏核对覆盖模拟器昼夜界面。物理手机帧率与全机型像素一致性尚未测量。
