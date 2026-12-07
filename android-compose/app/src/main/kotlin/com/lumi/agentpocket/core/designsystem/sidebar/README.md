# `core/designsystem/sidebar/` — P14 中枢侧边把手、焦散光幕与双皮肤边耳

承载聊天贴边正交三动作把手（`EdgeArcHandle`）、抽屉式 `SidebarHandle`、`NativeSidebar` 以及双皮肤（液态玻璃 `FLOATING_GEM` / 手账纸 0-Glass）的焦散舞台与浮标胶囊实现。

| 成员 | 说明 |
| --- | --- |
| `EdgeArcDock.kt` | P14 浮层入口与焦散舞台调度（`EdgeArcDockOverlay`） |
| `EdgeArcGestures.kt` | 贴边把手热区尺寸、窄核轻点与拉动/长按手势判定 |
| `EdgeArcGlassPill.kt` | 液态玻璃「进中枢 / 看目标」浮标胶囊 |
| `EdgeArcGoalVisuals.kt` | 目标模式周界流光与双皮肤目标胶囊视觉规范 |
| `EdgeArcHandleMaterial.kt` | 边耳视觉规格与待保存草稿珠规范 |
| `EdgeArcNeon.kt` | 随主题派生的 6.8s 舒缓流光相位与色带计算 |
| `EdgeArcPaperPill.kt` | 纸质手账「进中枢 / 看目标」纯纸感浮标胶囊（0-Glass） |
| `EdgeArcPillContent.kt` | 浮标胶囊图标与文案内容布局 |
| `EdgeArcPlacement.kt` | 浮标避让布局、本侧竖滑高度与边耳贴边定位计算 |
| `EdgeArcStageDrawing.kt` | 暗幕、焦散细条、武装光晕与调高导轨绘制 |
| `EdgeArcStageVisuals.kt` | 舞台背景散焦、焦散与导轨视觉规格及修饰符 |
| `NativeSidebar.kt` | 抽屉式原生侧栏容器与交互封装 |
| `SidebarHandle.kt` | `EdgeArcHandle`、`SidebarHandle` 与手势共享入口（`siblingSharedPointerInput`） |
| `SidebarHandleGestures.kt` | 把手弹簧动效、无障碍语义、预长按轮询与 Hold/Pull 及抽屉手势循环 |
| `SidebarHandleGlassEar.kt` | 液态玻璃边耳本体绘制（流光外缘、琥珀光晕、草稿珠与芯条） |
| `SidebarHandlePaperEar.kt` | 纸质手账纯棉纸书签边耳绘制（0-Glass，印泥周界与草稿点） |
| `SidebarMaterial.kt` | 侧栏材质令牌与对比度表面辅助 |
| `SidebarPlacement.kt` | 侧栏与贴边把手上下安全区避让计算 |
