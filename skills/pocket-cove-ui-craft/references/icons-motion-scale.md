# 图标品牌符号、尺寸圆角与动效刻度

本手册汇总全局品牌图形、统一尺寸/圆角刻度，以及纸质手账与液态玻璃双皮肤的动效实参。

## 一、品牌符号与图标规范

### 1. 黄金 42% 星芒（`core/designsystem/components/StarburstGlyph.kt`）

- **几何定义**：`STARBURST_SHOULDER_RATIO = 0.43f`、`STARBURST_WING_FULLNESS = 0.035f`。由 `starburstDiagonalWaistRatio()` 算得 45° 对角腰径比 `r_diag / R ≈ 0.4234f`（42%），既保持四芒星尖锐轮廓，又避免过细发刺或菱形臃肿。
- **实现组件**：`Path.addSculptedStarburst` 与 `SculptedStarburstIcon`（默认 `12.dp`，描边模式 `strokeWidth = 1.4.dp`、圆头圆折 `StrokeCap.Round / StrokeJoin.Round`）。纯 Compose `Canvas` 矢量路径，严格零 `GlassProbe` 命中。
- **用途与出现位置（统一替换旧四角星与 `✦` 字符，共 9 处）**：
  - 平台徽标：`core/designsystem/components/PocketBrandIcons.kt`（AI Studio `drawAiStudioTile`）
  - 聊天顶栏模型标签左侧：`feature/chat/unified/UnifiedChatTopBar.kt`（`10.dp`）、`feature/chat/unified/UnifiedChatTopBar.kt`（`10.dp`）
  - 模型思维链卡片与吸顶收起条：`feature/chat/stream/ModelThoughtsCard.kt`（`11.5.dp`）、`feature/chat/stream/StickyThoughtsOverlay.kt`（`11.dp`）
  - 过程折叠提示：`feature/chat/stream/CollapsedCommentaryLabel.kt`（`12.dp`）
  - 交接草稿与弹窗徽标：`ui/HandoffDraftAccessory.kt`、`core/designsystem/components/AdaptiveDropdownMenu.kt`、`feature/directory/unified/UnifiedHomeScreen.kt`

### 2. F2 叠翼主子会话图标（`feature/progress/subagent/SubagentRatioText.kt`）

- **结构与尺寸**：`SubagentClusterIcon` 采用 `34 × 28` 逻辑坐标系，默认渲染尺寸 `20.dp × 16.5.dp`；三枚星芒均使用黄金 42% 星芒路径，通过离屏合成（`CompositingStrategy.Offscreen`）+ `BlendMode.Clear` 挖空裁切遮挡前后叠压边（空闲描边 `1.45` 单位，活跃负空间遮罩 `2.2` 单位）。
- **主/子会话自动区分（`SubagentIconHierarchy`）**：
  - `PRIMARY`（主会话）：中心大型前景星（`cx=17, cy=13, rx/ry=11.4`）+ 左右两枚较小后翼（`cx=10/24, cy=15.6, rx=8.0, ry=7.8`）。
  - `SECONDARY`（子代理/次级会话）：三星等大紧凑叠放（左右 `cx=9.8/24.2, cy=14.6, rx/ry=7.6`；中心 `cx=17, cy=13.4, rx/ry=7.6`）。
- **状态与色板**：
  - 活跃态：三翼采用蓝-绿-紫协调色（`resolveSubagentClusterPalette` 区分玻璃/纸质 × 日/夜）并执行 `1800ms` 零缩放光流；配合加粗等宽墨色活跃数字（`2/128`），严格**无绿点、无彩色底色/外框**（运行状态统一由顶栏标题下表达，ISS-239）。
  - 闲置态：退为单色线框中心星 + 半透明后翼（主 `0.30` / 次 `0.38`），外框完全透明无底色。

### 3. 平台与通用矢量图标（`core/designsystem/components/PocketBrandIcons.kt` 等）

- **平台方圆徽章 `PocketRoleTile`**：默认 `28.dp`（首页项目大卡 `46.dp`、会话行 `34.dp`、聊天顶栏 `26.dp`/`23.dp`、快捷弹窗 `24.dp`、消息头 `17–18.dp`），圆角比例 `w × 0.29f`，玻璃态带 45° 菲涅尔亮边（线宽 `max(w × 0.038f, 1.dp)`）。
- **平台图形**：Antigravity（官方 `96×96` 四色渐变拱形）、Codex（官方 `24×24` 六瓣花）、AI Studio（黄金 42% 星芒）。
- **通用单线图标线宽**：基础手绘工具图标统一采用 `1.4dp–1.7dp` 圆头圆折描边（如 `DayNightLineIcon` `18.dp / 15.5.dp`、`NotificationBellLineIcon` `17.dp / 15.5.dp`、纯净阅读书本 `1.4–1.45.dp`、跳转胶囊 `1.65–1.7.dp`、「进中枢」浮标图标 `15.dp` / `1.55.dp`、输入栏展开 `18.dp` / `1.6.dp`）。

## 二、尺寸与圆角刻度表

| 界面区域 | 控件 / 表面 | 液态玻璃尺寸与圆角 | 纸质手账尺寸与圆角 | 源文件 |
| --- | --- | --- | --- | --- |
| 首页顶栏 | 品牌状态胶囊 / 右侧圆钮 | 主标高 `40.dp`（全胶囊 `ContinuousCapsule`）；圆钮 `33.dp` 圆形；延迟槽宽 `44.dp` | 主标高 `40.dp`（`7.dp` 圆角卡片）；方钮 `33.dp`（`7.dp` 圆角）；延迟槽宽 `44.dp` | `feature/directory/unified/UnifiedHomeScreen.kt` |
| 首页主体卡片 | 项目大卡 / 会话卡 / 额度卡 / 小瓷砖 | 大卡 `28.dp`（内嵌槽 `18.dp` / `14.dp`）；会话卡 `22.dp`；小卡与中枢瓷砖 `18.dp`；会话行 `20.dp` | 项目大卡 `6.dp`；会话卡与账本卡 `5.dp`；额度格 `10.dp`；聚焦卡与中枢瓷砖 `8.dp` | `feature/bubble/LiquidBubbleCards.kt`、`feature/directory/unified/UnifiedHomeSessions.kt`、`feature/directory/cards/HomePlatformQuotaCards.kt`、`feature/hub/components/HubCommonComponents.kt` |
| 首页底部导航 | 主导航栏 | `ContinuousCapsule`（内边距 `6dp / 5dp`） | 贴边文件夹页签（顶 `7.dp` / 底 `3.dp` 圆角） | `feature/directory/state/WorkbenchSessionDirectory.kt` |
| 聊天顶栏 | 第一行按钮 / 第二行遥测条 | 外框 `24.dp` 连续圆角；第一行圆钮 `32.dp`；第二行统一高 `28.dp`（`lineHeight = 14.sp`）、分隔线 `0.75×11.dp` | 装帧平铺栏（双线 `1dp + 2dp + 1px`）；第一行方钮 `30.dp`（`5.dp` 圆角）；第二行分隔线 `1×11.dp` | `feature/chat/unified/UnifiedChatTopBar.kt`、`feature/chat/unified/UnifiedChatTopBar.kt`、`feature/chat/unified/UnifiedChatTopBar.kt`、`feature/chat/unified/UnifiedChatTopBar.kt` |
| 聊天输入栏 | 外框 / 工具按钮 / 模式胶囊 | 外框 `24.dp` 连续圆角；工具钮与发送钮 `38×38.dp` 圆形；加号 `19.dp`、展开 `18.dp`、发送 `18.5.dp`、停止块 `12.dp`；发送模式胶囊高 `38.dp` × 总宽 `102.dp`（40+16+40 槽道 + `3dp` 内距） | 装帧写作台（输入框 `6–8.dp` 圆角）；工具方钮 `38×38.dp`（`7.dp` / `8.dp` 圆角）；发送模式条高 `38.dp` × 总宽 `101.dp`（`2.5dp` 内距） | `feature/chat/unified/UnifiedChatComposer.kt`、`feature/chat/unified/UnifiedChatComposer.kt`、`feature/chat/unified/UnifiedChatTopBar.kt` |
| 聊天阅读元素 | 气泡 / 思考卡 / 吸顶条 / 跳转胶囊 | 用户气泡四角 `20,20,20,6 dp`、AI 气泡 `6,20,20,20 dp`（`0.5.dp` 边）；思考卡 `14.dp`；吸顶条最大宽 `324.dp`；跳转胶囊三钮各 `36×34.dp`（全胶囊） | 用户便签 `4.dp`（AI 直落页纸）；思考卡 `6.dp`；吸顶条最大宽 `328.dp`（外 `8.dp` / 内钮 `6.dp`）；书签跳转条 `5.dp` / `8.dp` 圆角 | `feature/chat/unified/UnifiedMessageBubble.kt`、`feature/chat/stream/ModelThoughtsCard.kt`、`feature/chat/stream/StickyThoughtsOverlay.kt`、`feature/reader/architecture/JumpOutlineAction.kt`、`feature/map/chat/ArchipelagoStreamWidgets.kt` |
| 下拉菜单 | `AdaptiveDropdownMenu` | 容器 `20.dp` 连续圆角，菜单项 `12.dp`；宽 `216..264.dp`，行高 `>= 40.dp` | 容器 `8.dp` 圆角 + 顶部双装帧线，菜单项 `5.dp`；宽 `216..264.dp`，行高 `>= 40.dp` | `core/designsystem/components/AdaptiveDropdownMenu.kt` |
| 底部抽屉与浮卡 | 目录 / 设置 / 中枢 / 快记灵感 | 设置抽屉顶角 `28.dp`（占屏高 `87%`）；中枢抽屉 `30.dp`；目录按钮 `36.dp`、搜索框 `14.dp`、速滚预览 `14.dp`；快记灵感卡 `22.dp`（`✓` 钮 `42.dp`） | 纸页抽屉顶角 `14.dp`（含 `3.dp` 装帧彩条）；目录按钮 `7.dp` / `6.dp`、搜索框 `7.dp`、速滚预览 `7.dp`；快记灵感卡 `10.dp`（`✓` 钮 `42.dp`） | `feature/settings/screen/SettingsSheetNavigation.kt`、`feature/hub/screen/ProjectHubSheet.kt`、`core/theme/engine/PaperStationerySheet.kt`、`feature/reader/architecture/OutlineContents.kt`、`feature/directory/actions/ListFastScroller.kt`、`feature/ideas/QuickIdeaCaptureCard.kt` |
| 贴边组件 | R14 / R04 / P14 | R14 `30×50dp`（`18.dp` 内角，热区 `44×54dp`）；R04 预览 `26×34dp` / 卡签高 `34dp`（`18.dp` 内角）；P14 把手 `7.5×54dp` → `11×62dp`（热区 `64×132dp`、窄核 `36×76dp`）、「进中枢」单胶囊 `104×44dp` | R14 `28×48dp`（`7.dp` 圆角，热区 `48×48dp`）；R04 预览 `26×34dp` / 卡签高 `34dp`（`5.dp` 切角）；P14 把手 `6.dp` 圆角（激活态 `+1dp` 实影加深，严格 `0 GlassProbe`）、「进中枢」胶囊 `10.dp` 圆角 | `feature/chat/screen/ImmersiveChromeTuck.kt`、`feature/chat/stream/MessageSideTuck.kt`、`core/designsystem/sidebar/dock/EdgeArcDock.kt`、`core/designsystem/sidebar/handle/SidebarHandle.kt` |

## 三、双皮肤动效参数表

### 1. 纸质手账动效（`feature/journal/PaperJournalMotion.kt`）

| 动效对象 | 曲线 / 弹簧参数 | 时长 / 阈值 | 物理表现 |
| --- | --- | --- | --- |
| 纸带与书签滑收/进出 (`ribbonSpring`、`paperBookmarkEnter/Exit`) | `spring(dampingRatio = 0.96f, stiffness = 900f, visibilityThreshold = 0.5f)` | 淡入 `120ms` / 淡出 `90ms`；小耳水平进出 `110ms / 90ms`（`4dp` 位移） | 单轴近临界阻尼快速落位，平贴零反弹 |
| 纸张按压印边 (`paperStampClick`、`paperStateInk`) | 按下 `tween(36ms, LinearEasing)`；抬起 `tween(104ms, CubicBezierEasing(0.20f, 0.72f, 0.24f, 1f))`；印边 `144ms` | 下沉 `1.25.dp`、微缩 `0.982`；印边透明峰值 `0.10` | 落指微沉并沿边缘短暂加深墨印 |
| 纸质消息侧收 (`MessageSideTuck`) | `spring(dampingRatio = 0.95f, stiffness = 420f)`；拖拽回弹 `stiffness = 460f`；提示回弹 `spring(0.94f, 360f)` | 折叠折痕 `96ms`（收起延迟 `64ms`）；越阈值阻尼系数 `0.78f` | 干爽翻折收拢，行内折痕随展开收起渐现渐隐 |
| 纸页抽屉 (`JournalBottomSheet`) | 回弹 `spring(DampingRatioNoBouncy, StiffnessMediumLow)`；关闭 `tween(200ms, FastOutSlowInEasing)` | 下滑超 `28%` 高度或速度 `> 1400px/s` 关闭；上甩 `< -900px/s` 吸附 | 稳重滑出与归位 |

### 2. 液态玻璃及交互核心动效

| 动效对象 | 曲线 / 弹簧参数 | 时长 / 数值阈值 | 视觉与物理表现 |
| --- | --- | --- | --- |
| P14 主题色流光与焦散光幕（P-1JF / ISS-239，`core/designsystem/sidebar/dock/EdgeArcDock.kt`、`core/designsystem/sidebar/handle/SidebarHandle.kt`） | 边耳胀大 `spring(dampingRatio = 0.66f, stiffness = 460f)`；主题流光 `tween(6800ms, LinearEasing)`；退场 `tween(160ms, FastOutSlowInEasing)` | 液态玻璃发光随当前主题背景色与 `themeAccent` 派生 `6.8s` 舒缓流光（无固定紫光）；手账纸严格 `0 GlassProbe` 与零发光；触发态焦散细条（`64..116dp × 3..5dp`）与 `105×72dp` 椭圆光晕展开，背景缩放 `0.972f`、渐进散焦 `0..5.5dp`、暗幕日 `0.24f` / 夜 `0.48f` | 贴边静息呼吸柔和且与当前主题色协调融合，不出现固定紫色杂光 |
| P14 正交三动作与「进中枢」直达（P-1JF，`core/designsystem/sidebar/dock/EdgeArcDock.kt`、`core/designsystem/sidebar/handle/SidebarHandle.kt`） | 浮标滑出与缩放 `spring(dampingRatio = 0.62f, stiffness = 420f)`；触发瞬闪 `1.18x` | 轻点 `36×76dp` 窄核开/关便签（展开时保留握把且拖动握把可带便签纵向联动）；贴边上下滑（`≥ 12dp`）纯本侧调高度；向内横拉 `52dp` 武装 / `38dp` 回退滞回，或静止长按 `115ms`，在远离拇指 `88~126dp` 处直亮单枚 `104×44dp`「进中枢」胶囊，松手即进；左右换侧走设置页「外观与交互」与聊天右上角 `⋯` 菜单 | 三项动作完全正交无扇区猜测，拇指不遮挡目标胶囊，松手零误触 |
| 发送模式液态形变（`feature/chat/screen/SendModeLiquidPhysics.kt`、`feature/chat/unified/UnifiedChatTopBar.kt`） | 单 `Animatable(0f)` `LinearEasing` 驱动 120Hz 绘制相曲线；支持飞行途中点击前 `28%` 无缝插值反转 | `QUEUE → STEER`：`260ms`（蓄能缩窄 `0.56x` → 高速拉长 `1.38x` → 撞击 `1.065x` + 闪电 `1.22x`）；`STEER → QUEUE`：`520ms`（黏滞液桥 `1.42x` → 沙漏 `180°` 旋转 + 下沉 `1.2dp`） | 双向差异化物理质感：即时加速脉冲 vs 排队粘稠回流 |
| F2 叠翼光流（ISS-203 / ISS-239，`feature/progress/subagent/SubagentRatioText.kt`） | `rememberInfiniteTransition` `LinearEasing`（光流） | 光流周期 `1800ms`（严格零缩放 `scale = 1f`，主会话双翼相位差 `π`、次会话三星相位差 `2π/3`）；已移除重复绿点与绿底 | 保持图标外框绝对静止不颤动，仅靠明暗光流与加粗墨色数字传递活跃感 |
| R14 滑收控制栏（`feature/chat/screen/ImmersiveChromeTuck.kt`） | 横栏滑收/回弹 `spring(DampingRatioLowBouncy, StiffnessMediumLow)`；小耳进场 `spring(DampingRatioLowBouncy, StiffnessMedium)` | 提交阈值 `width × 0.24`（`56..88dp`）或速度 `520dp/s`；拉回阈值 `0.65×` 距离或 `0.70×` 速度 | 横栏随指跟手轻缩渐隐，松手弹性停靠 |
| R04 消息侧收（`feature/chat/stream/MessageSideTuck.kt`） | 玻璃 `spring(dampingRatio = 0.79f, stiffness = 420f)`（拖拽回弹 `460f`）；全局首条长回复提示 `220ms FastOutSlowInEasing` + `spring(0.72f, 360f)` | 首条长回复延迟 `480ms` 后左推 `14dp` 停 `90ms` 弹回；滑收 `64dp` / `720dp/s`，拉回 `30dp`；拖拽超 `8dp` 现预览耳 | 仅首条长回复克制轻推提示一次，平时零常驻干扰 |
| 主页底部透镜与抽屉 / 主题切换 | 底部 Dock 透镜 `spring(0.72f, 380f)`（位移拉伸 `scaleX +10% / scaleY +5%`）；主题切换 `tween(220–240ms, FastOutSlowInEasing)`；玻璃抽屉 `tween(205ms)` / `spring(NoBouncy, MediumLow)` | 设置抽屉拖离超 `24%` 或速度 `> 1200px/s` 关闭，回弹速度阈值 `-900px/s` | 切页如液滴滑行，跨皮肤切换淡化无闪烁 |

## 来源

- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/components/StarburstGlyph.kt`：`STARBURST_SHOULDER_RATIO`、`STARBURST_WING_FULLNESS`、`starburstDiagonalWaistRatio`、`Path.addSculptedStarburst`、`SculptedStarburstIcon`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/progress/subagent/SubagentRatioText.kt`：`SubagentIconHierarchy`、`SUBAGENT_LIGHT_FLOW_PERIOD_MS`、`resolveSubagentClusterGeometry`、`resolveSubagentClusterPalette`、`resolveSubagentLightFlow`、`SubagentRatioDisplay`、`SubagentClusterIcon`、`SubagentActivePulseDot`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/components/PocketBrandIcons.kt`：`PocketBrandPaths`、`PocketRoleTile`、`DayNightLineIcon`、`NotificationBellLineIcon`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/directory/cards/WorkbenchHomeHeader.kt`：`HomeHeaderMetrics`、`WorkbenchHomeHeader`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/chat/chrome/ChatTopBarPolicy.kt`：`ChatTopBarMetrics`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/chat/chrome/ComposerMicroTooltip.kt`：`ComposerToolbarMetrics`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/chat/chrome/SendModeChrome.kt`：`SendModeMotionSpec`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/chat/screen/SendModeLiquidPhysics.kt`：`SendModeMorphDirection`、`resolveSendModeThumbMorph`、`rememberSendModeThumbMorphState`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/journal/PaperJournalMotion.kt`：`PaperMotion`、`paperBookmarkEnter`、`paperBookmarkExit`、`Modifier.paperStampClick`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/sidebar/dock/EdgeArcGestures.kt`：`EDGE_HANDLE_VISUAL_WIDTH_DP`、`EDGE_ARC_LONG_PRESS_MS`、`EDGE_ARC_PRESS_VISUAL_DELAY_MS`、`resolveEdgeInwardPullToHubState`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/sidebar/visuals/EdgeArcStageVisuals.kt`：`resolveEdgeArcStageVisualSpec`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/sidebar/visuals/EdgeArcPlacement.kt`：`resolveSameSideVerticalHandlePosition`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/sidebar/dock/EdgeArcDock.kt`：`EdgeArcDockOverlay`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/sidebar/dock/EdgeArcGlassPill.kt`：`LiquidGlassEdgeArcPill`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/sidebar/handle/SidebarHandle.kt`：`EdgeArcHandle`、`EdgeHandleEarTab`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/chat/screen/ImmersiveChromeTuck.kt`：`ImmersiveTuckableChromeBar`、`ImmersiveChromeEarTab`、`LiquidGlassDewEarSurface`、`PaperBookmarkEarSurface`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/chat/stream/MessageSideTuck.kt`：`MessageSideTuckHintSpec`、`MessageSideTuck`、`DragPreviewSideEar`、`MessageTab`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/directory/state/WorkbenchSessionDirectory.kt`：`WorkbenchBottomNav`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/settings/screen/SettingsSheetNavigation.kt`：`SettingsSheetSpec`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/theme/engine/PaperStationerySheet.kt`：`JournalBottomSheet`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/components/AdaptiveDropdownMenu.kt`：`AdaptiveMenuTokens`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/chat/stream/ModelThoughtsCard.kt`、`feature/chat/stream/StickyThoughtsOverlay.kt`、`feature/chat/unified/UnifiedMessageBubble.kt`、`feature/map/chat/ArchipelagoStreamWidgets.kt`、`feature/reader/architecture/JumpOutlineAction.kt`、`feature/reader/architecture/OutlineContents.kt`、`feature/directory/actions/ListFastScroller.kt`、`feature/ideas/QuickIdeaCaptureCard.kt`、`feature/hub/screen/ProjectHubSheet.kt`、`feature/bubble/LiquidBubbleCards.kt`、`feature/directory/unified/UnifiedHomeSessions.kt`、`feature/directory/cards/HomePlatformQuotaCards.kt`、`feature/hub/components/HubCommonComponents.kt`
