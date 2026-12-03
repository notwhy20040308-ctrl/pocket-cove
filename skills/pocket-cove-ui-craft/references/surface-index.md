# 表面 → 皮肤 → 材质级 → 源文件索引

所有源文件路径相对于 `android-compose/app/src/main/kotlin/com/lumi/agentpocket/`。

| 表面 | 液态玻璃材质级与形态 | 纸质手账材质与形态 | 源文件 |
| --- | --- | --- | --- |
| 首页顶栏与状态胶囊 | `FLOATING_GEM`；`40dp` 全胶囊主标 + `33dp` 右侧圆钮 + `44dp` 固定延迟槽 | `JournalPaper.card` `7dp` 圆角平铺胶囊与 `33dp` 方钮 + 双装帧线 | `feature/workbench/PlatformWorkbenchScreen.kt`、`feature/journal/JournalDirectoryScreen.kt` |
| 首页项目大卡 | `CONTENT_CARD`；`28dp` 连续圆角晶体主卡 + `18dp/14dp` 内嵌槽 | `journalCard` `6dp` 圆角卷宗主卡 + `3dp` 顶部装帧彩条 | `feature/bubble/LiquidBubbleCards.kt`、`feature/journal/project/JournalProjectHeroCard.kt` |
| 首页会话卡与运行聚焦卡 | `CONTENT_CARD`（`22dp` 会话卡 / `18dp` 运行卡） | `journalCard` `5dp` 圆角与滑动页签栏 | `feature/workbench/directory/HomeRecentSessionsCard.kt`、`HomeRunningSpotlightCard.kt`、`feature/journal/directory/JournalDirectorySessions.kt` |
| 首页平台额度卡与工程中枢瓷砖 | `CONTENT_CARD`（Bento 额度卡与 `18dp` 三格中枢瓷砖） | `journalCard` `5dp / 10dp / 8dp` 账本卡片 | `feature/workbench/directory/HomePlatformQuotaCards.kt`、`feature/workbench/hub/HubCommonComponents.kt`、`feature/journal/directory/JournalPlatformLedger.kt` |
| 首页底部主导航栏 | `FLOATING_ISLAND` 外胶囊 + `ACTIVE_LENS` 液滴弹簧透镜 | 贴底 `JournalPaper.inset` + 文件夹边沿索引页签 | `feature/workbench/WorkbenchSessionDirectory.kt` |
| 聊天顶栏与第二行遥测条 | `FLOATING_ISLAND`（`24dp`）；第二行去框化，仅 `≥ 90%` 上下文危险态抬升单枚 `INLAY_CONTROL` | `journalFolio` 装帧上栏 + `JournalTelemetryRuleBar`（`Monospace` 遥测排印） | `feature/map/chat/ArchipelagoChatTopBar.kt`、`feature/workbench/WorkbenchChatChrome.kt`、`feature/journal/chat/JournalChatTopBar.kt` |
| 聊天输入栏与发送模式胶囊 | `FLOATING_ISLAND`（`24dp`）；`38dp` 单层内圆钮；模式胶囊 `FLOATING_GEM` / `glassInlay` | `journalFolio` 装帧下栏 + `38dp` 方钮 + `PaperSendModeStrip` | `feature/map/chat/ArchipelagoChatComposer.kt`、`feature/journal/chat/JournalChatComposer.kt` |
| 实时进度条与排队托盘 | `FLOATING_ISLAND` 浮条 + `INLAY_CONTROL` 进度内槽 | `journalCard` 便签底条与细线分隔 | `feature/workbench/progress/WorkbenchRunProgress.kt`、`feature/chat/QueuedOperationsTray.kt` |
| 消息气泡与加载更早胶囊 | 用户宝石胶囊；AI `0.5dp` 薄纱阅读层；加载更早 `FLOATING_GEM` | 用户 `4dp` 便签；AI 正文直落 `JournalPaper.page` | `core/designsystem/LiquidGlass.kt`、`feature/map/chat/ArchipelagoMessageBubble.kt`、`feature/journal/chat/JournalMessageStream.kt` |
| 思考展开卡与吸顶收起条 | 展开卡 `CONTENT_CARD`（`14dp`）；吸顶条 `FLOATING_GEM` | 展开卡 `journalCard(6dp)`；吸顶条 `journalCard(8dp)` | `feature/chat/ModelThoughtsCard.kt`、`feature/chat/StickyThoughtsOverlay.kt` |
| 底部跳转胶囊 / 书签跳转条 | `FloatingJumpPill`：`FLOATING_GEM` 全胶囊三钮 | 内嵌三段纸条 + `PaperBookmarkJumpTab` | `feature/map/chat/ArchipelagoStreamWidgets.kt`、`feature/workbench/JumpOutlineAction.kt` |
| 下拉菜单 | `AdaptiveDropdownMenu` `20dp` 晶体弹层 | `AdaptiveDropdownMenu` `8dp` 棉纸索引卡 | `core/designsystem/AdaptiveDropdownMenu.kt` |
| 底部模态抽屉（目录 / 设置 / 中枢） | `FROSTED_SHEET`（`StableGlassBottomSheet` `20dp` 1/4 分辨率霜雾） | `JournalBottomSheet`（`14dp` 顶角 + `3dp` 装帧彩条 + 纤维底） | `core/designsystem/StableGlassSheet.kt`、`core/theme/PaperStationerySheet.kt`、`PocketSettingsSheet.kt`、`ProjectHubSheet.kt` |
| 贴边组件（R14 / R04 / P14） | `FLOATING_GEM` / `liquidGlassCardLite` | 便签纸 + 印泥边条（严格 `0 GlassProbe`） | `ImmersiveChromeTuck.kt`、`MessageSideTuck.kt`、`SidebarHandle.kt`、`EdgeArcDock.kt`、`ProjectIdeasEdge.kt` |
