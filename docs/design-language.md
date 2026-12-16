# AgentPocket 双皮肤设计语言与材质规范

本规范定义 AgentPocket 手机端双皮肤（**Liquid Glass 液态玻璃** / **Paper Journal 纸质手账**）与 PC 本地引导台（`/setup`）的统一视觉材质、光学参数、动态光源与硬性红线。所有参数与代码实现一一对应，调整光学数值或新增浮层时同步更新本文与对应测试棘轮。

---

## 1. Liquid Glass（液态玻璃）

液态玻璃以实时同帧背景模糊、物理曲边折射光学与可读性硬门禁为核心，在 Android 12（API 31–32）与平板上采用 `dev.chrisbanes.haze:1.7.2` 实时模糊管线，在 Android 13+（API 33+）手机端进一步结合 `kyant-backdrop` 真实 GPU 曲边透镜折射与逐像素连续 AGSL 圆角盒 SDF 着色器，并由 [AppliedGlassWindowBlur.kt](../android-compose/skins/skin-glass/src/main/kotlin/com/lumi/agentpocket/skin/glass/surface/AppliedGlassWindowBlur.kt) 与 `check_structure.py` 强制守护窗口级模糊真伪。

### 1.1 光学层级、曲边光学重构与表面原语

主源：[UnifiedGlassSurface.kt](../android-compose/skins/skin-glass/src/main/kotlin/com/lumi/agentpocket/skin/glass/surface/UnifiedGlassSurface.kt)（`UnifiedGlassLevel` / `Modifier.unifiedGlassSurface`）、[LiquidGlass.kt](../android-compose/skins/skin-glass/src/main/kotlin/com/lumi/agentpocket/skin/glass/surface/LiquidGlass.kt)（`GlassMaterialTier` / `resolveGlassMaterialSpec` / `Modifier.liquidGlassTier`）、[GlassMeniscus.kt](../android-compose/skins/skin-glass/src/main/kotlin/com/lumi/agentpocket/skin/glass/surface/GlassMeniscus.kt)（`GlassEdgeTransitionSpec` / `Modifier.glassCurvedBevelFinish` / `resolveSafeGlassBevelPx`）与 [GlassEdgeOpticsShader.kt](../android-compose/skins/skin-glass/src/main/kotlin/com/lumi/agentpocket/skin/glass/surface/GlassEdgeOpticsShader.kt)。

| 风格 (`LiquidGlassStyle`) | 表面层级 (`GlassSurfaceTier`) | 夜间模糊 (`dp`) | 日间模糊 (`dp`) | 折射高度 (`dp`) | 折射幅度 (`dp`) | 色散 (`chromaticAberration`) | 典型载体 |
| --- | --- | ---: | ---: | ---: | ---: | :---: | --- |
| `DOCK` | `LARGE_PANEL` | `9.5` | `16.0` | `14.0` | `22.0` | 关闭 | 首页品牌胶囊、底部导航 Dock、聊天悬浮跳转胶囊 (`FloatingJumpPill`)、聊天顶栏/底栏浮岛 |
| `DOCK` | `GLASS_GEM` | `9.5` | `14.0` | `12.0` | `19.0` | 开启 | 首页 33dp 圆形操作珠 (`WorkbenchOrbButton`)、贴边耳标 (`< \|`) |
| `ACTIVE_LENS` | `LARGE_PANEL` | `9.0` | `14.0` | `13.0` | `20.0` | 关闭 | 选中态大胶囊、活跃分段滑块 |
| `ACTIVE_LENS` | `GLASS_GEM` | `9.0` | `12.0` | `12.0` | `19.0` | 开启 | 选中态紧凑徽章、活跃过滤胶囊 |
| `CARD` | `LARGE_PANEL` | `8.5` | `10.0` | `10.0` | `18.0` | 关闭 | 滚动区 120Hz 缓存玻璃卡片 (`liquidGlassCardLite`) |

设计要点：
- **Android 13+ 真实曲边透镜折射与 C∞ 曲边倒角光学（v1.0.432–1.0.437 / ISS-428）**：
  - **纯透折射与统一规格**：以单份 `GlassEdgeTransitionSpec` 统一驱动全站 `SURFACE`（卡片/额度卡/芯片胶囊）、`CHROME`（顶底栏、底栏 Dock、悬浮跳转胶囊、圆钮与输入框）、`MODAL`（Portal 与 Dialog 弹层）与侧边抽屉，消除“色卡贴在玻璃上”的叠片观感与跨控件割裂；Android 13+（API 33+）手机端恢复 `kyant-backdrop` 真实 GPU 曲边透镜折射（`lens` + `colorControls`，用户消息气泡重构为透光水晶滴质感），平板与 API 31–32 维持轻量 `Haze 1.7.2` 与滚动期模糊暂停以保满帧。
  - **C∞ 连续曲边倒角着色器（`GlassMeniscus.kt` · `glassCurvedBevelFinish` + `GlassEdgeOpticsShader.kt`）**：用逐像素连续 AGSL 圆角盒 SDF 着色器替代 `kyant-backdrop` 过曝纯白线框（`BlendMode.Plus` `HighlightNode` 与 `InnerShadowNode`），每枚玻璃控件同时省去 2 次离屏 FBO 渲染开销。着色器在 9–11.5dp 宽幅曲边内执行 C∞ 指数缓释、基于 `resolveDayGlassEdgeColor` / `resolveAtmosphericGlassEdgeColor` 的轻盈曲面厚度吸收、无折角混合 3D 法线、45°/225° 方向性未裁切菲涅尔高光（未受光侧缘自然隐入折射背景）与 TPDF 去色带抖动，并由 `resolveSafeGlassBevelPx` 守护任意小尺寸控件与 0×0 初始帧不触发越界（v1.0.437）。
  - **零 FBO 3D 悬浮纵深与手账隔离**：首页/额度大卡与用户水晶滴气泡辅以零 FBO 轻盈外悬浮投影找回空间层次，二级内嵌卡与底栏水滴同步收口柔润边框；纸质手账（Paper Journal）全链路保持 0 `GlassProbe`、0 `backdrop` 与 0 AGSL 侵入的对等体验。
- **玻璃珠与品牌胶囊模糊协调**：夜间 `DOCK` 下 `LARGE_PANEL` 与 `GLASS_GEM` 统一为 `9.5dp` 模糊，并将小圆珠折射收敛至 `12dp / 19dp`，消除背后文字被凸透镜过度放大穿透的问题，同时保留物理斜角折射、微弱 RGB 棱镜色散与 45° 高光沿边。
- **反玻璃叠玻璃**：浮岛内部的嵌入态控件统一走 `GlassMaterialTier.INLAY_CONTROL`（单层低透明 tint 填充，零二次模糊、零重描边）。

### 1.2 统一底部弹出页材质（`GlassSheetPreset`）

主源：[StableGlassSheet.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/glass/StableGlassSheet.kt)（`GlassSheetPreset` / `StableGlassBottomSheet` / `Modifier.dialogGlassSheetSurface`）、[AppliedGlassWindowBlur.kt](../android-compose/skins/skin-glass/src/main/kotlin/com/lumi/agentpocket/skin/glass/surface/AppliedGlassWindowBlur.kt)、[AdaptiveThemeBottomSheet.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/theme/sheet/AdaptiveThemeBottomSheet.kt)、[PocketSettingsSheet.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/settings/screen/PocketSettingsSheet.kt)。

| 预设 (`GlassSheetPreset`) | 窗内模糊 (`dp`) | Dialog 背后模糊 (`dp`) | 饱和度增益 (`vibrancy`) | 夜间罩层透明度 (顶/中/底) | 日间罩层透明度 (顶/中/底) | 适用页面 |
| --- | ---: | ---: | ---: | :---: | :---: | --- |
| `LIGHT_ACTION` | `16.0` | `16.0` | 1.24 / 1.18 | `0.66 / 0.62 / 0.68` | `0.72 / 0.69 / 0.74` | 短动作选择器：`添加附件` ([UnifiedSheets.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/chat/unified/UnifiedSheets.kt))、快速切换模型 ([WorkbenchQuotaContextSheet.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/telemetry/sheet/WorkbenchQuotaContextSheet.kt)) |
| `DENSE_READER` | `24.0` | `24.0` | 1.28 / 1.20 | `0.88 / 0.86 / 0.89` | `0.91 / 0.89 / 0.92` | 信息密集页：`会话状态`、`子代理看板`、`本轮过程`、`目标`、`大纲`、`设置`、`项目与中枢`（无真实背景模糊时统一走日间 99%–99.5% / 夜间 97% 防透字底材，ISS-390） |

统一渲染管线：
- **窗内实时采样路径**：通过 `LocalPocketHazeState` 共享同帧 Haze 实时模糊；未挂载实时模糊源时绝不沿用半透明罩层。
- **跨窗 Dialog 与实证模糊判定（ISS-390）**：[AppliedGlassWindowBlur.kt](../android-compose/skins/skin-glass/src/main/kotlin/com/lumi/agentpocket/skin/glass/surface/AppliedGlassWindowBlur.kt) 根据窗口 `FLAG_BLUR_BEHIND` 实际安装回执与系统 `isCrossWindowBlurEnabled` 实时状态判定模糊真伪，禁止任何弹窗假报 `hasWindowBlur = true`；凡未获实证模糊的通用玻璃弹窗与工程中枢统一使用高密底材（日间 99%–99.5% / 夜间 97%），杜绝底层文字透字重影。
- **禁止不透明黑底嵌套**：弹页内部选项行使用半透明玻璃行，禁止直接套用带实心黑底的默认 Material3 `ListItem`。

### 1.3 动态发光源（Dynamic Light Sources）

1. **指尖触碰微光 (`GlassTouchLumen`)**：[GlassTouchLumen.kt](../android-compose/skins/skin-glass/src/main/kotlin/com/lumi/agentpocket/skin/glass/surface/GlassTouchLumen.kt)
   - 在 `PointerEventPass.Initial` 只读监听手指局部坐标（绝不消费事件，完整保留点击、长按、链接、选字与滚动），按下 `110ms` 亮起，抬起 `320ms` 柔缓衰减。
   - **局部径向柔光**（半径 `112dp`）：暖白核心（夜间 `0.14` / 日间 `0.20`，严格低于 `0.24` 易读上限）过渡至主题色光晕（夜间 `0.08` / 日间 `0.10`）。
   - **局部描边高光**（半径 `84dp`，线宽 `1.1dp`）：沿轮廓直接 `drawOutline`，不增加 `clip(shape)`，保障长气泡点击穿透安全。
   - 接入点：统一聊天气泡（[UnifiedMessageBubble.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/chat/unified/UnifiedMessageBubble.kt)）、聊天跳转胶囊（[ArchipelagoStreamWidgets.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/map/chat/ArchipelagoStreamWidgets.kt)）、首页平台配额卡（[HomePlatformQuotaCards.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/directory/cards/HomePlatformQuotaCards.kt)）、首页会话分区（[UnifiedHomeSessions.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/directory/unified/UnifiedHomeSessions.kt)）与目录状态入口（[WorkbenchSessionDirectory.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/directory/state/WorkbenchSessionDirectory.kt)）。
2. **侧边手柄周界流光**：[EdgeArcGoalVisuals.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/sidebar/visuals/EdgeArcGoalVisuals.kt) 与 [SidebarHandle.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/sidebar/handle/SidebarHandle.kt)（6.8s 舒缓极光流转与目标态 4.2s 脉冲，支持系统减弱动态效果静态回退），双皮肤浮标见 [EdgeArcDock.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/sidebar/dock/EdgeArcDock.kt)、[EdgeArcGlassPill.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/sidebar/dock/EdgeArcGlassPill.kt) 与 [EdgeArcPaperPill.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/sidebar/dock/EdgeArcPaperPill.kt)。

### 1.4 悬浮铬件（Floating Chrome）

- **首页顶栏 4 珠韵律**：[WorkbenchHomeHeader.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/directory/cards/WorkbenchHomeHeader.kt) —— 左侧 `40dp` 品牌状态胶囊，右侧精简为 4 枚 `33dp` 玻璃珠：**搜索 / 新建会话 / 昼夜切换 / 设置**（移除冗余铃铛入口，通知开关统一归位设置页）。
- **底部导航 Dock**：[MainActivity.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/MainActivity.kt) 通过 `LocalPocketHazeState` 折射实景列表与流体弹簧滑块。
- **聊天悬浮跳转胶囊 (`↑ | ☰ | ↓`)**：[ArchipelagoStreamWidgets.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/map/chat/ArchipelagoStreamWidgets.kt) + [UnifiedMessageStream.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/chat/unified/UnifiedMessageStream.kt) + [JumpOutlineAction.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/reader/architecture/JumpOutlineAction.kt)。直接通过 Haze 实时模糊采样滚动消息流并叠加 `GlassTouchLumen`；两条内部分隔线柔化为 `0.5dp` 细丝，绿色未读圆点（`5.5dp`）内收至胶囊弧面内部。

### 1.5 复合长列表滚动条与顶部系统状态栏清晰度规范

- **复合界面滚动条选型与边缘互斥（ISS-391）**：主源 [ListFastScroller.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/directory/actions/ListFastScroller.kt) 与 `PocketFastScrollOverlay`（`:core:ui-components`）。
  - **异构复合 `LazyColumn`（顶部摘要卡 + 底部长列表）**：严禁外层 `verticalScroll` 套内层 `LazyColumn`；统一使用单根 `LazyColumn` 平铺发射各区 `item` 与长列表 `items`，挂载 `ListFastScroller` + `showOverflowFastScroller`（参考：[RunProgressDetailSheet.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/progress/run/RunProgressDetailSheet.kt)、[TurnProcessPage.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/theme/engine/TurnProcessPage.kt)、[SubagentInspectorSheet.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/progress/subagent/SubagentInspectorSheet.kt)、[SessionRoundUsageTab.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/telemetry/rounds/SessionRoundUsageTab.kt)）。
  - **多卡纵向堆叠 `verticalScroll(ScrollState)`**：统一挂载 `ScrollStateFastScroller`（参考：[PocketSettingsSheet.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/settings/screen/PocketSettingsSheet.kt)、[GoalInspectorSheet.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/progress/goal/GoalInspectorSheet.kt)、[SessionInfoSheet.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/chat/screen/SessionInfoSheet.kt)、[UsageHeatmapSheet.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/telemetry/sheet/UsageHeatmapSheet.kt)）。
  - **侧边把手互斥与防遮挡**：首页与聊天长列表挂载的边缘快速拖动滚动条通过 `UiFastScrollSide` 严格自动停靠在 `EdgeArcHandle` 对侧，消除贴边手势冲突；内容未溢出时完全隐藏且不占宽，多皮肤均零 `GlassProbe` / 零 `surfaceVariant`。
- **顶部纯透明系统状态栏与全屏沉浸切换（零黑带、零染色罩层、零透字发糊）**：主源 [MainActivity.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/MainActivity.kt)、[FullscreenPreference.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/theme/prefs/FullscreenPreference.kt) 与 [ProgressiveScrollEdge.kt](../android-compose/skins/skin-glass/src/main/kotlin/com/lumi/agentpocket/skin/glass/backdrop/ProgressiveScrollEdge.kt)。
  - 窗口层关闭系统强制对比度蒙层（`window.isStatusBarContrastEnforced = false`），`ProgressiveScrollEdgeTop` 保持完全纯透明（`peakVeilAlpha = 0`、`blurRadiusDp = 0`），并支持通过设置页及聊天右上角 `•••` 菜单一键切换「全屏模式（隐藏系统状态栏）」（滑动呼出瞬态系统栏，全屏时自动绕过顶部 `DstIn` 淡出）；
  - 非全屏时仅在滚动正文层挂载 `statusBarContentFadeMask`（`0dp` 额外裁切 + `8dp` 紧凑羽化），滚动正文在状态栏边缘前柔滑淡出，不与时间/信号图标叠字。

---

### 1.6 梦幻星河（River of Stars）

液态玻璃的日间和夜间配色均可选用 `star_river`。从设置的配色行或聊天菜单切换，离线可用。竖屏的河道自上而下，横屏沿宽边流动。手指点按或划过会拨动星粒，原有点按、选择文本和滚动手势保持有效。

[星河背景](../android-compose/skins/skin-glass/src/main/kotlin/com/lumi/agentpocket/skin/glass/river/RiverBackdrop.kt) 在后台按屏幕比例生成星云和远景。首页显示完整光流，聊天时减速、减少星粒并压低对比度。均衡及画质优先支持动态效果。禁止装饰动画的档位、减少动态效果或系统关闭动画时显示静态星河。

### 1.7 冬日水晶球（Snowglobe / Christmas Winter）

主源：[SnowglobeBackdrop.kt](../android-compose/skins/skin-glass/src/main/kotlin/com/lumi/agentpocket/skin/glass/snowglobe/SnowglobeBackdrop.kt)（`SNOWGLOBE_PALETTE_ID = "snowglobe"` / `SnowFlakeKind` / `SnowglobeSnowProfile`）、[SnowglobeShaders.kt](../android-compose/skins/skin-glass/src/main/kotlin/com/lumi/agentpocket/skin/glass/snowglobe/SnowglobeShaders.kt) 与 [ProceduralSnowCrystalAtlas.kt](../android-compose/skins/skin-glass/src/main/kotlin/com/lumi/agentpocket/skin/glass/snowglobe/ProceduralSnowCrystalAtlas.kt)。

- **双时相纯代码晶体渲染**：离线纯代码生成四类物理雪晶形态（六角星枝 `DENDRITE`、六边形薄冰片 `HEX_PLATE`、蓬松雪绒 `FLURRY`、悬浮微冰尘 `DIAMOND_DUST`），区分夜间「圣诞水晶球」（柔缓液中旋浮雪粒 + 暖色炉火散景与闪烁彩灯）与日间「冬日雪景」（明快斜向北欧冬风 + 暖冬晨光微尘），并与 `glassCurvedBevelFinish` 的无色通透晶壁协同呈现净透玻璃质感。
- **运动节律与省电暂停**：统一接入 `UiSurfaceMotionGovernor` 与 `GlassScrollMotionGate`，在滚动、后台切换、窗口缩放（已修复缩放锁泄漏 `P-3ED`）及设置预览时自动暂停或限帧，系统开启减少动画或低动效档位回退静态雪景；纸质手账与拉丝金属皮肤严格零加载。

## 2. Paper Journal（纸质手账）

主源：[PaperJournal.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/components/PaperJournal.kt)、[PaperStationerySheet.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/theme/engine/PaperStationerySheet.kt)、[JournalDirectoryMasthead.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/journal/directory/JournalDirectoryMasthead.kt)。

- **纸张与墨色层级**：以 `JournalPaper.page` / `card` / `inset` 构成暖白宣纸与夜读黑纸基底，辅以极细分隔线（`JournalPaper.rule`）和印刷体衬线标题。
- **印泥克制色阶**：朱砂印章（`JournalPaper.margin`）、松烟绿（`JournalPaper.pine`）、主题印泥（`JournalPaper.stamp`）按语义分配；正文列表项与行内代码保持沉稳墨色，高饱和印泥严格留给主行动点与危险操作。
- **首页报头 4 钮对齐**：[JournalDirectoryMasthead.kt](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/journal/directory/JournalDirectoryMasthead.kt) 同步移除冗余铃铛，保持 **搜索 / 新建 / 昼夜 / 设置** 4 钮简洁排版。
- **绝对隔离红线**（`feature/journal/`、`PaperSettingsPage.kt`、`PaperStationerySheet.kt` 及所有 `paper = true` 分支）：
  - **0** `GlassProbe` 命中
  - **0** `LiquidGlass` / `drawBackdrop` 调用
  - **0** `glassTouchLumen`（`paper = true` 时立即返回原 `Modifier`，零内存与零绘制开销）
  - **0** `ContinuousCapsule`（改用纸张直角或小圆角 `RoundedCornerShape`）
  - **0** Material `surfaceVariant`
  - **0** 代码内 Emoji 字符

---

## 3. PC 本地引导与配置台（`/setup`）

主源：[local-setup-ui.mjs](../gateway/http/local-setup-ui.mjs)。

- **双皮肤视觉对齐**：网页端与手机端共享 **Liquid Glass**（半透明毛玻璃浮卡、环境极光渐变、微光描边）与 **Paper Journal**（暖纸纹理、细线排印、朱砂印泥点缀）两套皮肤，支持实时无缝切换。
- **Tailscale 优先默认路径**：首次引导优先推荐 Tailscale 直连，弱化无关高级参数噪音，保持单屏清晰的信息层级。
- **显式安全边界**：防火墙规则放行、公网暴露与局域网监听等系统级变更均采用显式状态展示与用户确认交互，不静默越权修改宿主配置。

---

## 4. 自动化验收棘轮

每次修改材质、光学参数、双皮肤组件或文档链接后，必须通过以下全部校验：

| 校验项 | 源码入口 | 守护内容 |
| --- | --- | --- |
| 光学着色器、弹页预设与指尖微光 | [LiquidGlassShaderAndLumenTest.kt](../android-compose/app/src/test/kotlin/com/lumi/agentpocket/LiquidGlassShaderAndLumenTest.kt) | 夜间珠光模糊协调（`>= 9.0dp`）、`GlassSheetPreset` 边界、`GlassTouchLumen` 易读上限与 Paper 零命中、铃铛删除、附件页无黑底 `ListItem`、跳转胶囊升级 |
| 光学对比度与五层材质令牌 | [LiquidGlassOpticalTest.kt](../android-compose/app/src/test/kotlin/com/lumi/agentpocket/LiquidGlassOpticalTest.kt) · [MaterialTokenSystemTest.kt](../android-compose/app/src/test/kotlin/com/lumi/agentpocket/MaterialTokenSystemTest.kt) | WCAG 7.0:1 / 4.5:1 对比度、AGSL 背景、五层令牌契约 |
| 皮肤耦合棘轮 | [SkinCouplingRatchetTest.kt](../android-compose/app/src/test/kotlin/com/lumi/agentpocket/SkinCouplingRatchetTest.kt) | `LocalPaperJournal.current` 全局上限 `<= 10`，`feature/` 层严格为 `0` |
| 语义色彩预算 | [ChatColorBudgetTest.kt](../android-compose/app/src/test/kotlin/com/lumi/agentpocket/ChatColorBudgetTest.kt) | 聊天顶栏色彩节制、上下文阈值、Paper 零 `GlassProbe` |
| 国际化与硬编码文案棘轮 | [I18nRatchetTest.kt](../android-compose/app/src/test/kotlin/com/lumi/agentpocket/I18nRatchetTest.kt) | 新增 UI 文本强制走字符串资源，零中文硬编码回流 |
| 结构与防透字零容忍门禁 | [check_structure.py](../android-compose/tools/check_structure.py) | ADR-0001 单契约边界、禁止假报 `hasWindowBlur`、禁用未登记皮肤硬编码与 Material3 越界 |
| 文档链接与符号一致性 | [check_ui_docs.py](../scripts/check_ui_docs.py) · [doc_drift_check.py](../scripts/doc_drift_check.py) | 本地相对链接、锚点、Kotlin 符号与代码-文档漂移校验 |
