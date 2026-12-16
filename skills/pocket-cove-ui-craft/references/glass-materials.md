# 液态玻璃材质分级与四套主题

本手册以 `android-compose/skins/skin-glass/src/main/kotlin/com/lumi/agentpocket/skin/glass/surface/LiquidGlass.kt`、`android-compose/skins/skin-glass/src/main/kotlin/com/lumi/agentpocket/skin/glass/backdrop/DreamTheme.kt` 及相关皮肤实现为准，统一使用五级 `GlassMaterialTier`（通过 `Modifier.liquidGlassTier` 或 `resolveGlassMaterialSpec` 读取）。

## 一、四套主题名与画布底座

四套主题在代码中的标识、注释命名、界面显示标签与核心色值如下（`DreamColors`、`SilkMeshBackdropShader`）：

| 主题键 (`palette` / `nightMode`) | 代码注释名 | 界面显示标签 (`paletteLabel`) | 主题强调色 (`themeAccent`) | 画布底座 (`baseColor`) |
| --- | --- | --- | --- | --- |
| `mint`（日间） | 晨雾翡翠 | 薄荷琉璃 | `#188668` | `#BBEEDC` |
| `sky`（日间） | 晴空丝绸 | 晴空琉璃 | `#1A6CF0` | `#C5E1FC` |
| `cream`（日间） | 暖瓷杏光 | 暖阳琥珀 | `#C86442` | `#F8E0C5` |
| `nightMode = true` | 极夜深蓝 | 暗夜琉璃 | `#3B82F6` | `#02040A`（三套日间色板夜间共用极夜底座与极光色锚） |

画布渲染分两路（`DreamyStaticBackdrop`）：
- **Android 13+（API ≥ 33）**：单帧缓存静态 AGSL 丝绸折光网格（`SilkMeshBackdropShader`，零帧循环、零待机耗电），含 3 层非对称三角函数域扭曲、4 个丝绸光锚、2 条缎面高光带，以及 `±1.5 / 255.0` 三角概率密度微抖动（`tpdfDither`）消除 OLED 8-bit 色带。
- **API < 33 与 JVM 单测回落**：Canvas 对角渐变 + 柔光球（`BackdropOrbSpec`）+ 主/辅/对角三点光机（`BackdropLightRigSpec`）+ 贝塞尔丝带（`BackdropSilkRibbonSpec`）。

## 二、五级 `GlassMaterialTier` 参数表

除 `CONTENT_CARD` 与 `INLAY_CONTROL` 外，悬浮层通过 `LocalContentBackdrop` / `LocalBgBackdrop` 实时采样底层滚动内容；所有级别均强制 `allowsSecondLayerBlur = false`。

| 级别 (`GlassMaterialTier`) | 典型使用表面 | 实时采样 (`usesBackdropSampling`) | 模糊半径 `blurRadiusDp`（日 / 夜） | 折射高度 `refractionHeightDp` | 折射偏移 `refractionAmountDp` | 色散 (`chromaticAberration`) | 描边 `borderWidthDp` / 阴影 `elevationDp` | 核心底色 `surfaceCore` | 代表源文件 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `FLOATING_ISLAND` | 聊天顶栏、聊天输入栏、主页底部悬浮导航栏、实时进度条、排队托盘、插入冲突横幅 | 是 | `16dp` / `7.5dp` | `14dp` | `22dp` | 否 | `1.05dp` / 日 `14dp` 夜 `12dp`（聊天浮岛 日 `12dp` 夜 `10dp`） | 默认日 `White@0.24` / 夜 `#060A13@(nightDockAlpha+0.04, ≤0.54)`；聊天浮岛日 `lerp(White,accent,0.055)@0.76` / 夜 `lerp(#070C17,accent,0.09)@0.80` | `LiquidGlass.kt`、`GlassSkinPlugin.kt`、`feature/chat/unified/UnifiedChatTopBar.kt`、`feature/chat/unified/UnifiedChatComposer.kt`、`feature/progress/run/WorkbenchRunProgress.kt`、`feature/chat/queue/QueuedOperationsTray.kt` |
| `FLOATING_GEM` | 收栏小耳（R14）、中枢侧边把手与「进中枢」浮标（P14）、底部跳转胶囊、吸顶思考收起条、快记灵感卡、加载更早胶囊、发送模式悬浮胶囊、首页小圆钮 | 是 | 日 `14dp` / 夜 `5.5dp`（`active=true` 切为 日 `12dp` / 夜 `6dp`） | `15dp`（窄边耳签限幅 `min(15dp, minDim×0.44)` ≥ `1px`；`active` 为 `14dp`） | `27dp`（`active` 为 `26dp`） | 是 | `1.15dp` / 日 `5dp` 夜 `6dp` | 默认日 `White@0.18` / 夜 `#060A13@nightDockAlpha`；「进中枢」浮标与吸顶条覆写为日 `White@0.78` / 夜 `#070C17@0.82`；露珠小耳日 `lerp(White,accent,0.09)@0.30` / 夜 `lerp(#0E1B33,accent,0.24)@0.44` | `feature/chat/screen/ImmersiveChromeTuck.kt`、`core/designsystem/sidebar/dock/EdgeArcDock.kt`、`core/designsystem/sidebar/handle/SidebarHandle.kt`、`feature/map/chat/ArchipelagoStreamWidgets.kt`、`feature/chat/stream/StickyThoughtsOverlay.kt`、`feature/ideas/QuickIdeaCaptureCard.kt` |
| `FROSTED_SHEET` | 模态底部抽屉（会话目录、工程中枢、设置、轮次详情等，经 `PocketBottomSheetHost` 统一承接） | 是（1/4 分辨率离线 `BlurEffect` 随抽屉平移） | `20dp`（无外部 backdrop 走 `Dialog` 时由 API 31+ `FLAG_BLUR_BEHIND` 设 `28dp`） | `0dp` | `0dp` | 否 | `1.35dp`（顶部弧面高光 `liquidGlassSheetOverlay`） / `0dp` | 三段霜雾面纱 `frostedSheetTop / Mid / Bottom`（如 `mint` 日 `0.81 / 0.79 / 0.83`、夜 `0.82 / 0.79 / 0.84`） | `LiquidGlass.kt`、`GlassSheetOptics.kt`、`PocketBottomSheetHost.kt`、`feature/chat/unified/UnifiedSheets.kt`、`feature/settings/screen/PocketSettingsSheet.kt`、`feature/hub/screen/ProjectHubSheet.kt` |
| `CONTENT_CARD` | 首页会话卡、项目大卡、平台额度卡、运行中聚焦卡、工程中枢瓷砖、思考卡、目录列表行、AI 回复阅读薄纱（同家族 `chatBubbleGlass`） | 否（120Hz 缓存 `liquidGlassCardLite` 绘制） | 规格参考日 `10.0dp` / 夜 `8.5dp`（实绘走缓存 Canvas） | 规格参考 `10dp` | 规格参考 `18dp` | 否 | `0.90dp`（`chatBubbleGlass` AI `0.5dp`、用户 `1.05dp`、高亮 `1.6dp`） / `0dp` | 日 `White@0.26`（缓存渐变 `White@0.44→0.30→0.38`） / 夜 `#080D18@nightCardAlpha`（默认 `0.48`）；AI 薄纱中段日 `0.36` / 夜 `0.38` | `feature/directory/unified/UnifiedHomeSessions.kt`、`feature/bubble/LiquidBubbleCards.kt`、`feature/directory/cards/HomePlatformQuotaCards.kt`、`feature/chat/stream/ModelThoughtsCard.kt` |
| `INLAY_CONTROL` | 大块玻璃面板内的二级控件底槽（聊天顶栏圆钮、输入栏圆形工具底槽、目录计数胶囊、遥测第二行 `≥ 90%` 上下文危险槽、运行进度内槽） | 否（严格单层 `glassInlay`） | `0dp` | `0dp` | `0dp` | 否 | `0dp` / `0dp` | 闲置 `inlayFill`：日 `inkPrimary@0.055` / 夜 `White@0.08`；激活 `inlayActiveFill`：日 `accent@0.14` / 夜 `accent@0.22` | `GlassMeniscus.kt`、`feature/chat/unified/UnifiedChatTopBar.kt`、`feature/reader/architecture/OutlineContents.kt`、`feature/progress/run/WorkbenchRunProgress.kt` |

补充光学字段（`GlassMaterialSpec` 与 `LiquidGlassOpticalSpec`）：
- **斜角宽度 `bevelWidthDp`**：`FLOATING_ISLAND` 为 `4.0dp`，`FLOATING_GEM` 为 `3.0dp`（激活态 `2.8dp`），`CONTENT_CARD` 规格参考 `3.0dp`，`FROSTED_SHEET` 与 `INLAY_CONTROL` 为 `0dp`。
- **高光规格**：`FLOATING_ISLAND`（`width = 1.05dp, blur = 0.35dp, alpha = 日0.92/夜0.78, falloff = 1.24`）、`FLOATING_GEM`（`width = 1.10dp, blur = 0.30dp, alpha = 日0.96/夜0.84, falloff = 1.18`；激活态 `1.05dp / 0.30dp / 日0.98·夜0.86 / 1.12`）、`FROSTED_SHEET`（`width = 1.35dp, blur = 0.35dp, alpha = 日0.98/夜0.62, falloff = 1.35`）、`CONTENT_CARD`（`width = 0.95dp, blur = 0.35dp, alpha = 日0.88/夜0.68, falloff = 1.30`）。
- **内阴影 `innerShadowRadiusDp`**：`FLOATING_ISLAND` `5.5dp`，`FLOATING_GEM` `5.0dp`，`CONTENT_CARD` `4.5dp`，其余 `0dp`。
- **日间 Beer-Lambert 边缘吸光（`GlassMeniscus.kt`）**：`dayGlassSurface` 按 `tint` 色相提纯后降亮至 `0.46x` 绘制 6 阶斜角吸光带（深度 `0.66f`，激活态 `0.90f`）与 `0.85dp` 掠边高光。
- **渐进滚动边缘（`ProgressiveScrollEdge.kt`）**：聊天顶部在 `statusTopDp` 下延伸 `26dp`（收栏或纯净模式缩至 `18dp`），API 31+ 叠加 `9.5dp`（紧缩 `7.5dp`）RenderEffect 模糊与 6 阶指数遮罩；底部延伸 `24dp`（紧缩 `20dp` + `6.0dp` 模糊）。
- **独立弹窗菜单（`core/designsystem/components/AdaptiveDropdownMenu.kt`）**：Popup 独立窗口无法跨窗采样主窗口 `Backdrop`，菜单容器采用 `20dp` 连续曲率静态晶体渐变（日间极浅主题底、夜间 `#E8172133 → #DE101827`）与 45° 菲涅尔描边。

## 三、旧两级 `GlassSurfaceTier` 与五级对应关系及现状

1. **旧参数含义**：旧版规范里的 `14dp / 22dp` 与 `15dp / 27dp` 分别指 `resolveLiquidGlassOpticalSpec` 中 `LiquidGlassStyle.DOCK` 下的折射高度与折射偏移量（`refractionHeightDp / refractionAmountDp`）：
   - `GlassSurfaceTier.LARGE_PANEL`：`refractionHeightDp = 14f`、`refractionAmountDp = 22f`，`chromaticAberration = false`。
   - `GlassSurfaceTier.GLASS_GEM`：`refractionHeightDp = 15f`、`refractionAmountDp = 27f`，`chromaticAberration = true`。
2. **代码映射关系**：
   - `GlassSurfaceTier` 保留在 `LiquidGlass.kt` 中作为底层光学预设键与旧兼容入口 `Modifier.liquidGlass(style, tier)` 的参数。
   - 调用 `Modifier.liquidGlassTier(tier = GlassMaterialTier.xxx)` 时，内部将 `FLOATING_ISLAND`、`FROSTED_SHEET`、`CONTENT_CARD` 映射到 `GlassSurfaceTier.LARGE_PANEL`，将 `FLOATING_GEM` 映射到 `GlassSurfaceTier.GLASS_GEM`。
   - 仍走旧入口 `Modifier.liquidGlass(...)` 时，函数内部自动反查五级：`CARD -> CONTENT_CARD`，`DOCK/ACTIVE_LENS + LARGE_PANEL -> FLOATING_ISLAND`，其余（含默认 `tier = GLASS_GEM`）`-> FLOATING_GEM`。
3. **当前调用现状**：
   - **已走五级入口 `liquidGlassTier` / `resolveGlassMaterialSpec` 与统一 `UiSurfaceProvider`**：聊天浮岛与输入栏（`GlassSkinPlugin.kt`）、顶栏第二行嵌槽与发送模式悬浮胶囊（`feature/chat/unified/UnifiedChatTopBar.kt`）、收栏小耳（`feature/chat/screen/ImmersiveChromeTuck.kt`）、中枢侧边把手与「进中枢」浮标（`core/designsystem/sidebar/handle/SidebarHandle.kt`、`core/designsystem/sidebar/dock/EdgeArcDock.kt`）、底部跳转胶囊与加载更早胶囊（`feature/map/chat/ArchipelagoStreamWidgets.kt`）、吸顶思考条（`feature/chat/stream/StickyThoughtsOverlay.kt`）、快记灵感卡（`feature/ideas/QuickIdeaCaptureCard.kt`）、首页会话卡（`feature/directory/unified/UnifiedHomeSessions.kt`）、排队托盘（`feature/chat/queue/QueuedOperationsTray.kt`）、运行进度条（`feature/progress/run/WorkbenchRunProgress.kt`）、目录内嵌槽（`feature/reader/architecture/OutlineContents.kt`）。
   - **业务层统一经 `LocalUiSurfaceProvider` 消费**，具体玻璃材质全部收拢在 `:skins:skin-glass` 模块中，不再在 `:app` 内复制 `AdaptiveSheetTokens` 或 `ChatSurfaces`。

## 来源

- `android-compose/skins/skin-glass/src/main/kotlin/com/lumi/agentpocket/skin/glass/surface/LiquidGlass.kt`：`GlassMaterialTier`、`GlassMaterialSpec`、`resolveGlassMaterialSpec`、`AssistantBubbleOpticalTokens`、`Modifier.liquidGlassTier`、`Modifier.chatBubbleGlass`、`Modifier.liquidGlassSheetOverlay`
- `android-compose/skins/skin-glass/src/main/kotlin/com/lumi/agentpocket/skin/glass/surface/UnifiedGlassSurface.kt`：`UnifiedGlassLevel`、`GlassChromeOpticalPreset`、`Modifier.unifiedGlassSurface`
- `android-compose/skins/skin-glass/src/main/kotlin/com/lumi/agentpocket/skin/glass/backdrop/DreamTheme.kt`：`Pocket CoveTheme`、`DreamyStaticBackdrop`、`LocalThemePalette`
- `android-compose/skins/skin-glass/src/main/kotlin/com/lumi/agentpocket/skin/glass/backdrop/DreamBackdropPalettes.kt`：`SilkMeshPaletteSpec`
- `android-compose/skins/skin-glass/src/main/kotlin/com/lumi/agentpocket/skin/glass/backdrop/DreamSilkMeshShader.kt`：`SilkMeshBackdropShader`
- `android-compose/skins/skin-glass/src/main/kotlin/com/lumi/agentpocket/skin/glass/surface/GlassMeniscus.kt`：`Modifier.glassInlay`、`resolveDayGlassEdgeColor`、`Modifier.dayGlassSurface`
- `android-compose/skins/skin-glass/src/main/kotlin/com/lumi/agentpocket/skin/glass/backdrop/ProgressiveScrollEdge.kt`：`ProgressiveScrollEdgeMath`、`ProgressiveScrollEdgeTop`、`ProgressiveScrollEdgeBottom`
- `android-compose/skins/skin-glass/src/main/kotlin/com/lumi/agentpocket/skin/glass/surface/GlassSheetOptics.kt`：`GlassSheetPreset`、`Modifier.dialogGlassSheetSurface`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/glass/StableGlassSheet.kt`：`StableGlassBottomSheet`
- `android-compose/core/ui-components/src/main/kotlin/com/lumi/agentpocket/ui/components/sheet/PocketBottomSheetHost.kt`：`PocketBottomSheetHost`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/components/AdaptiveDropdownMenu.kt`：`AdaptiveMenuTokens`、`AdaptiveDropdownMenu`
