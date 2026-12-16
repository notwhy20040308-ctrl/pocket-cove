# 聊天页贴边组件名词表与边缘占位规范

普通聊天阅读页同一屏幕存在三套相互独立的贴边交互组件。本手册统一三者的正式叫法、几何参数、共存让位规则及系统手势避让。

## 一、贴边组件名词表

| 交互总表编号 | 唯一正式名 | 曾用别名（文档统一停用） | 界面按钮真实文案说明 | 核心语义 | 对应源文件 |
| --- | --- | --- | --- | --- | --- |
| `R14` | **收栏小耳**（玻璃细分：**露珠小耳**；纸质细分：**书签小耳**） | 小耳、浮耳、露珠耳、书签耳、收起耳、restore tab | 无可见文字；无障碍标签「展开顶部栏」「展开输入框」 | 收起聊天顶栏或输入栏后的贴边恢复耳 | `feature/chat/screen/ImmersiveChromeTuck.kt`（`ImmersiveChromeEarTab`） |
| `R04` | **消息侧收卡签**（拖拽中：**拖拽预览耳**） | 消息侧标签、侧收耳、收起消息耳 | 轮次详情面板按钮为「收起气泡」/「展开气泡」；卡签正文为「我/助手 · 已收起」 | 被收起的一条消息，在消息流中占行并随列表滚动 | `feature/chat/stream/MessageSideTuck.kt`（`MessageSideTuck`、`DragPreviewSideEar`、`MessageTab`） |
| `P14`、`P16` | **中枢侧边把手**（正交三动作：轻点开/关便签、贴边上下滑调高、向内横拉/静止长按直亮「进中枢」） | 侧签、中枢侧签、把手、把手耳、灵感把手、边耳、快捷灵感把手 | 工程中枢菜单与聊天更多菜单开关项为「显示中枢侧签」「隐藏中枢侧签」「项目聊天侧栏」；设置页「外观与交互」与聊天右上角 `⋯` 菜单提供左侧/右侧切换；向内拉或静止长按直亮单枚「进中枢」胶囊 | 关联项目的快记便签开关、纯本侧调高与直达工程中枢入口 | `core/designsystem/sidebar/handle/SidebarHandle.kt`（`EdgeArcHandle`）、`core/designsystem/sidebar/dock/EdgeArcDock.kt`（`EdgeArcDockOverlay`）、`feature/ideas/ProjectIdeasEdge.kt` |

注：`core/designsystem/sidebar/handle/NativeSidebar.kt` 与 `core/designsystem/sidebar/handle/SidebarHandle.kt` 另含抽屉式 `SidebarHandle`，当前聊天项目入口实际挂载的是 `ProjectIdeasEdge` 内的 `EdgeArcHandle`；目录弹窗与会话列表右侧的 `ListFastScroller` 仅在列表弹窗内部出现，不与聊天主边缘三组件同屏竞争。

## 二、尺寸、形态与边缘占位对比

| 维度 | R14 收栏小耳 | R04 消息侧收卡签 | P14 中枢侧边把手 |
| --- | --- | --- | --- |
| 所在侧 | 左或右（随滑收方向 `LEFT / RIGHT`） | 左或右（随横滑方向；详情面板收起时用户默认右、AI 默认左） | 左或右（默认右 `left = false`；贴边上下滑纯本侧调高度；在设置页「外观与交互」及聊天右上角 `⋯` 菜单切换左侧/右侧） |
| 纵向定位 | 顶栏小耳：`statusBarsPadding + 14dp` 固定；底栏小耳：`navigationBarsPadding + 16dp`（左）/ `56dp`（右） | 不固定在屏幕坐标，随 `LazyColumn` 列表行上下滚动；拖拽预览耳随手指 `pointerY` 在原气泡高度内滑动 | 轨道 `[animatedTopContentPadding, maxHeight - handleBottomInset]` 内自由停靠（`height` 0.0–1.0），`handleBottomInset = max(bottom, navBottom + 116dp)`；便签展开时保留握把并随拖动纵向联动 |
| 视觉尺寸 | 玻璃露珠小耳：`30dp × 50dp`；纸质书签小耳：`28dp × 48dp` | 拖拽预览耳：`26dp × 34dp`；收起卡签：高 `34dp` × 自适应宽（含水平内边距 `11dp`） | 静息微弧耳：`7.5dp × 54dp`（内芯 `2dp × 18dp`）；激活/拖拽态胀大至 `11dp × 62dp`（内芯 `2dp × 24dp`） |
| 触控热区 | 玻璃：`44dp × 54dp`；纸质：`48dp × 48dp` | 整条卡签（高 `34dp`）及原消息水平滑收区 | `64dp × 132dp` 透明共享热区（`siblingSharedPointerInput`），中心 `36dp × 76dp` 窄核响应轻点开/关便签 |
| 材质与造型 | 玻璃：`FLOATING_GEM` + 内侧 `18dp` 连续圆角 + `2.2×15dp` 握持条 + `10dp` 尖括号；纸质：便签纸 + `7dp` 圆角 + `3dp` 印泥边条 + 尖括号 | 玻璃：`liquidGlassCardLite` `18dp` 内侧圆角；纸质：`5dp` 上斜切角便签；均带 `‹/›` 箭头、圆点、`我/助手 · 已收起` 与时间 | 玻璃：`FLOATING_GEM` 晶核 + 随当前主题背景色派生的 `6.8s` 舒缓流光（无固定紫光）；纸质：便签纸 `6dp` 圆角 + 印泥竖芯（严格 `0 GlassProbe`、零电子发光，激活态书签抬起 `+1dp` 实影加深）；向内横拉 `52dp`（滞回 `38dp`）或静止长按在远离拇指 `88~126dp` 处直亮单枚 `104×44dp`「进中枢」胶囊，松手即进 |
| 视觉区分点 | 宽 `28–30dp`、纯图标（竖条+尖括号）、固定贴近顶部或底部角落 | 固定 `34dp` 高且横伸带中文状态文字，行内滚动 | 最细最窄（`7.5dp` 极细贴边耳），无文字无尖括号，位于中部可调轨道 |

## 三、左右边缘占位示意图

```text
┌────────────────────────────────────────────────────────┐ 状态栏 (statusBarsPadding)
│ [R14 顶栏小耳 44×54]               [R14 顶栏小耳 44×54] │ ← 状态栏下 14dp（顶栏收起后出现）
│ ── 轨道上界 top (展开顶栏下 +6~10dp / 收栏后 +8~12dp) ── │
│                                                        │
│ ┌─ 7.5×54 (热区 64×132，窄核 36×76)                     │
│ │ P14 中枢侧边把手（纯本侧上下滑调高，设置/⋯菜单换侧）  │
│ └──────────────────────────────────────────────────────┤
│                                                        │
│ [‹ ● 我 · 已收起 14:20] ← R04 消息侧收卡签（高 34dp，   │
│                           随消息流上下滚动，左右均可收）│
│                                                        │
│ ── 轨道下界 bottom (max(底栏外边距, nav + 116dp)) ──── │
│                                                        │
│ [R14 左底栏小耳]                   [R14 右底栏小耳]     │ ← 右侧距导航栏 56dp（避让右下胶囊）
│ (距导航栏 16dp)        [FloatingJumpPill 跳转胶囊]      │ ← 跳转胶囊底距 = bottomPadding
└────────────────────────────────────────────────────────┘ 系统手势导航栏 (navigationBarsPadding)
```

## 四、同屏共存、互斥与让位规则

所有规则均来自当前源码逻辑：

1. **P14 中枢侧边把手自动隐藏条件**（`feature/ideas/ProjectIdeasEdge.kt`）：
   - 无可选项目，或当前项目关闭把手开关（`!showHandle`）；
   - 当前存在待审批卡片（`state.runProgress?.pendingApproval != null`）；
   - 打开了附件预览（`openedAttachment != null`）、富媒体预览（`openedRichMedia != null`）或本轮过程页（`processTurn != null`）；
   - 可用轨道高度 `< 132dp`（`EDGE_HANDLE_HIT_HEIGHT_DP`）；
   - 注：快记便签展开时（`captureOpen == true`）**保留握把**，方便再次轻点窄核收起便签或贴边上下拖动握把带动便签纵向联动；
   - 纯净阅读或 2D 地图视图打开（`shouldShowProjectIdeasEdge`，ISS-211）。
   - 顶栏小耳收在同侧时，轨道上界下移至状态栏下 `76dp`（`resolveEdgeHandleTopClearance`，ISS-211）。
2. **P14 对下方空间的预留让位**（`core/designsystem/sidebar/handle/SidebarPlacement.kt`、`feature/ideas/ProjectIdeasEdge.kt`）：
   - 轨道下界取 `max(bottom, navigationBottom + 116dp)`，确保把手静息及下移到底时均位于右侧 `FloatingJumpPill`（高 `38–41dp`）与右侧 `R14` 底栏小耳（底距 `56dp` + 高 `54dp`）上方，不发生垂向压盖。
3. **P14 与聊天列表、消息长按的共存避让**（`core/designsystem/sidebar/handle/SidebarHandle.kt`、`feature/chat/unified/UnifiedChatScreen.kt`、`feature/chat/unified/UnifiedChatScreen.kt`）：
   - **正交手势与窄核分流**：`EdgeArcHandle` 在 `64dp × 132dp` 透明热区内优先识别正交三动作——轻点 `36dp × 76dp` 窄核开/关便签，贴边上下滑纯本侧调高度，向内横拉 `52dp/38dp` 或静止长按 `115ms` 在远离拇指 `88~126dp` 处直亮「进中枢」松手即进；非窄核区域的常规聊天竖向滑动平滑让渡给 `LazyColumn`。
   - **消息长按屏蔽**：P14 把手处于长按/内拉触发态时（`continuity.edgeArcActive.value == true`），屏蔽底层消息气泡的重编与引用长按回调。
4. **R14 收栏小耳与输入框/菜单/模式让位**（`feature/chat/screen/ImmersiveChromeTuck.kt`、`feature/chat/unified/UnifiedChatScreen.kt`、`feature/chat/unified/UnifiedChatScreen.kt`）：
   - **底栏锁定与自动弹回**：系统键盘弹出（`imeVisible`）、输入框聚焦（`composerFocused`）或带有引用追问/重编横幅（`hasActiveEditBanner`）时，禁止滑收底栏并自动展开已收起的底栏；点按消息进行重编或引用也会触发 `untuckBottom()`。
   - **顶栏、纯净阅读与 2D 地图**：展开顶栏「更多功能」菜单时禁止滑收顶栏；进入「纯净阅读」或切换「2D 地图视图」时，R14 顶/底小耳隐藏，且开启纯净阅读会自动 `untuckAll()`。
   - **左右不等高避让**：底栏小耳停靠右侧时底距设为 `56dp`（避开右下角 `FloatingJumpPill` / `PaperBookmarkJumpTab`），停靠左侧时底距设为 `16dp`。

## 五、与系统返回手势的避让处理

1. **P14 中枢侧边把手**：在 `EdgeArcHandle` 的 `64dp × 132dp` 容器上显式挂载 `.systemGestureExclusion()`（`feature/ideas/ProjectIdeasEdge.kt`），主动向 Android 系统声明手势排除区域，保护贴边轻点窄核、上下调高、向内横拉与静止长按。
2. **R14 滑收手势与恢复小耳**：
   - 控制栏滑收只在横栏水平中段 `16%–84%`（`CHROME_TUCK_CENTER_START_FRACTION..END_FRACTION`）触发（`feature/chat/screen/ImmersiveChromeTuck.kt`），避开屏幕左右系统返回热区与角部按钮。
   - `ImmersiveChromeEarTab` 自身支持点击恢复与向内横向拖出恢复，触控容器挂载 `.systemGestureExclusion()`（ISS-211）。
3. **R04 消息侧收与恢复卡签**：
   - 普通气泡横滑仅在屏幕宽度 `16%–84%` 中段允许起滑（`feature/chat/stream/MessageSideTuck.kt`）。
   - 收起后的 `MessageTab` 点击任意区域即可展开；若通过向内拖动恢复，代码在 `canStartTabPull` 中通过 `WindowInsetsCompat.Type.systemGestures()` 读取系统手势边距，要求起滑点距屏幕边至少 `max(min(winWidth × 0.16, tabWidth / 2), systemInset + touchSlop)`（`feature/chat/stream/MessageSideTuck.kt`）。

## 六、待定与已拍板（需实屏验收）

`f953517`（ISS-211 / ISS-212）已按下列方案落地 1、2、3、5 条，实屏验收后关单：

1. **已落地：R14 顶栏小耳与同侧 P14 把手让位**。顶栏小耳收在把手同侧时，把手轨道上界下移到状态栏下 `76dp`（小耳 `14..68dp` + `8dp` 间隙），见 `core/designsystem/sidebar/handle/SidebarPlacement.kt` `EdgeHandleTopEarClearance`、`resolveEdgeHandleTopClearance`。
2. **已落地：纯净阅读与 2D 地图隐藏 P14 把手**。`feature/ideas/ProjectIdeasEdge.kt` `shouldShowProjectIdeasEdge` 读取 `pureReadingMode` 与 `useMapMode`，退出后恢复。
3. **已落地：R14 收栏小耳系统手势排除**。`ImmersiveChromeEarTab` 触控容器挂 `.systemGestureExclusion()`。左侧低位 `16dp` 的实际手感仍需实屏确认。
4. **待定：R04 消息卡签与同侧 P14 把手同高共现**。代码未定义经过把手同一纵坐标时的避让规则；需在玻璃与纸质双皮肤日夜截图下检查区分度与叠压观感。
5. **已落地：「进中枢」胶囊选中态白边柔化与正交三动作收口**。`1.5dp` 白边改为 `0.85dp` 珠光发丝边（日 `alpha 0.56` / 夜 `0.44`），P14 把手收敛为轻点窄核开/关便签 + 纯本侧上下滑调高 + 向内横拉 `52dp/38dp` 或静止长按在远离拇指 `88~126dp` 处直亮「进中枢」松手即进，设置页外观与交互及聊天右上角 `⋯` 菜单切换左右侧；液态玻璃发光随主题背景色派生 `6.8s` 舒缓流光，纸质手账严格 `0 GlassProbe`。见 `core/designsystem/sidebar/dock/EdgeArcDock.kt`、`core/designsystem/sidebar/handle/SidebarHandle.kt`、`feature/ideas/ProjectIdeasEdge.kt`。

## 来源

- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/chat/screen/ImmersiveChromeTuck.kt`：`CHROME_TUCK_CENTER_START_FRACTION`、`CHROME_TUCK_CENTER_END_FRACTION`、`isInCenterTuckZone`、`isBottomChromeTuckLocked`、`resolveBottomEarBottomMarginDp`、`ImmersiveTuckableChromeBar`、`ImmersiveChromeEarTab`、`LiquidGlassDewEarSurface`、`PaperBookmarkEarSurface`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/chat/stream/MessageSideTuck.kt`：`MessageSideTuckHintSpec`、`canStartTabPull`、`messageDrag`、`MessageSideTuck`、`DragPreviewSideEar`、`MessageTab`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/sidebar/handle/SidebarHandle.kt`：`siblingSharedPointerInput`、`EdgeArcHandle`、`EdgeHandleEarTab`、`SidebarHandle`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/sidebar/dock/EdgeArcGestures.kt`：`EDGE_HANDLE_VISUAL_WIDTH_DP`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/sidebar/visuals/EdgeArcPlacement.kt`：`resolveEdgeHubPullPillLayout`、`resolveSameSideVerticalHandlePosition`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/sidebar/dock/EdgeArcDock.kt`：`EdgeArcDockOverlay`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/sidebar/dock/EdgeArcGlassPill.kt`：`LiquidGlassEdgeArcPill`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/designsystem/sidebar/handle/SidebarPlacement.kt`：`SidebarJumpCapsuleClearance`、`SidebarMinimumBottomClearance`、`sidebarComposerClearance`、`placeSidebar`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/ideas/ProjectIdeasEdge.kt`：`ProjectIdeasEdge`、`EdgeArcCaptureLayer`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/ideas/ProjectIdeasHost.kt`：`ProjectIdeaHubMenu`、`ProjectIdeaChatMenu`
- `android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/chat/unified/UnifiedChatScreen.kt`：`UnifiedChatScreen`
