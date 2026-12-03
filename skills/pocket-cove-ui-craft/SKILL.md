---
name: pocket-cove-ui-craft
description: >-
  Pocket Cove dual-skin (Liquid Glass & Paper Journal) visual optics charter, AI-native interaction principles, and UI craft guardrails. Read before designing, implementing, or reviewing any Android Compose UI, theme material, typography, motion, or interaction change.
---

# Pocket Cove 视觉、光学与 AI 原生交互宪章

本技能沉淀自 Pocket Cove 双皮肤真机打磨共识，保证任何人类贡献者或 AI 智能体在扩展或重构界面时，质感、信息密度与交互直觉不降级、不跑偏。

**配套参考手册**：[玻璃材质与四套主题](references/glass-materials.md) · [贴边组件与边缘占位](references/edge-components.md) · [图标、尺寸与动效刻度](references/icons-motion-scale.md) · [表面 → 材质 → 源码索引](references/surface-index.md)

## 一、AI 原生交互心智（跳出传统 Jira 填表牢笼）

1. **状态归事实，动作归意图**：`推进中 / 已完成` 反映真实执行事实（绑定会话在跑、批次发版收口），**严禁提供让人类空手点出「假进行中」的手动状态下拉框**。人类动作只表达真实意图：`待安排` → `交给统筹 / 搁置 / 已自行解决`；`推进中` → `进会话看进度`；`已搁置/已完成` → `恢复/重开`。
2. **高影响动作防误触**：跨会话派发或交接动作默认**跳转到目标窗口并预填编号与简要草稿，不自动发送**，把最终发送权与反悔权留给人类。
3. **即时响应优先**：单击立即给出反馈，列表卡片**禁止随意挂 `combinedClickable(onDoubleClick = ...)`**（系统会给单击叠加 ~300ms 延迟）；推荐单击 0ms 瞬开/收起 + 长按（轻触感）直达编辑。
4. **激进减负与渐进披露**：
   - 优先动作随当前任务可见，展开态卡片避免平铺 4–6 个按钮（工程中枢采用 1 个最优先主动作 + 右侧 `[⋯]` 自适应菜单）；新建/编辑弹窗压缩次要属性，给正文留足视口空间。
   - **增加任何常驻控件前，先写出仅靠现有入口无法完成的具体用户动作。**

## 二、液态玻璃（Liquid Glass）光学铁律

严格对标 Apple iOS 26 Liquid Glass HIG 与 `AndroidLiquidGlass` 实践（四套主题与完整参数见[玻璃材质与四套主题](references/glass-materials.md)）：

1. **三层清晰主次（画布 → 静默正文 → 浮层玻璃）**：
   - **画布层（`DreamTheme.kt`）**：四套主题为日间 `mint`（薄荷琉璃）/ `sky`（晴空琉璃）/ `cream`（暖阳琥珀）与夜间 `night`（暗夜琉璃）；API 33+ 采用**静态零帧循环 AGSL 丝绸折光网格** + `±1.5/255` TPDF 微抖动消除 OLED 色带，API < 33 回落 Canvas。
   - **正文内容层**：AI 回复气泡去厚框化为 `0.5dp` 发丝轮廓的晶体薄纱阅读层（无厚底影），用户气泡保持宝石液态胶囊。
   - **浮层控件层**：顶栏、输入栏、收栏小耳、中枢侧边把手与跳转胶囊使用实时采样玻璃。
2. **严禁「玻璃叠玻璃（Glass-on-Glass）」**：大块玻璃面板内部的二级控件（模型切换、子代理计数、上下文占比、工具圆钮）**严禁套第二层模糊、厚白描边或投影**，一律走 `GlassMaterialTier.INLAY_CONTROL` 单层着色槽（`ink@0.055–0.06` 或轻语义底色）。
3. **五级材质体系（`GlassMaterialTier`，`LiquidGlass.kt`）**：
   - `FLOATING_ISLAND`（顶栏、输入栏、底部主导航、进度条）：采样 `LocalContentBackdrop`，折射高度/偏移 `14dp / 22dp`，`chromaticAberration = false` 保证贴边文字锐利。
   - `FLOATING_GEM`（收栏小耳、中枢侧边把手、跳转胶囊、吸顶收起条、圆钮）：折射高度/偏移 `15dp / 27dp`，`chromaticAberration = true` 保留水晶棱镜通透感。
   - `FROSTED_SHEET`（目录、设置、中枢等底部抽屉）：1/4 分辨率 `20dp` 霜雾与三段主题面纱，无折射变形。
   - `CONTENT_CARD`（首页大卡、思考卡、列表行）：120Hz 缓存 `liquidGlassCardLite` 绘制，不做每帧 backdrop 采样。
   - `INLAY_CONTROL`（面板内部嵌槽）：纯单层 `glassInlay`，模糊与折射均为 `0`。
4. **渐进滚动边缘与弹窗统一**：聊天页顶部/底部通过 `ProgressiveScrollEdge` 做指数平滑羽化；全端下拉菜单统一走 `AdaptiveDropdownMenu`（玻璃 `20dp` 连续曲率晶体弹层，手账 `8dp` 棉纸索引卡），**严禁裸用原生白底 `DropdownMenu`**。

## 三、纸质手账（Paper Journal）编辑级文具铁律

1. **100% 皮肤隔离**：纸质手账路径**绝不允许触发任何 `GlassProbe`（严格 0 命中）**，严禁混入玻璃模糊、折射或冷色电子外发光。
2. **四级纸品与静态纤维材质（`PaperJournal.kt`）**：
   - **页纸**（`#F6F1E5 / #1A1714`）：AI 正文直接落纸；API 33+ 启用纯静态非平铺 AGSL 棉纸/手工黑卡纤维（振幅硬限昼 `±5/255`、夜 `±4/255`，0 帧循环），**纸纹永远绘制在文字下方**。
   - **正文附页**（`#FBF8F1 / #231F1B`）：思考卡与摘要，`0.5dp` 暖白顶切光 + `1dp` 零模糊实影。
   - **便签/引语/代码**（`#F0E4CD / #332C24`、`#EBE2CE / #201C18`）：靠纸色差、左墨线与 `1px` 活版微压痕区分。
   - **装帧上下栏**（`#EFE9DD / #29241F`）：配 `1dp + 2dp + 1px` 装帧双线；滚动离顶/离底前 `24dp` 浮现 `0–2.5dp` 干爽压纸边影，平贴时零影。
3. **反廉价拟物红线**：严禁皮质纹理、铁环活页孔、撕裂锯齿边、贴纸胶带、大折角、发黄脏斑与花哨 3D 翻书。
4. **纸张动效与触感**：纸耳和书签沿单轴近临界阻尼落位（`ζ = 0.94–0.96`），折痕随纸页收展，印边在手指落点短暂加深；双皮肤动效与贴边让位详见[图标、尺寸与动效刻度](references/icons-motion-scale.md)及[贴边组件与边缘占位](references/edge-components.md)。

## 四、排印、对齐、对比度与语义色预算

1. **可读性门槛与固定取样核验**：
   - 主文字、核心可读内容与功能图标在相邻实际底色上保持 **`≥ 7.0:1`**，次文字 **`≥ 4.5:1`**；**严禁为了凑边框对比度给玻璃内嵌槽画重暗影环或粗黑框**。
   - 彩色/朱砂实底按钮上的文字与图标单独取 `onSeal`（夜间浅色实底严禁硬写 `Color.White`）。
2. **精密对齐与防抖**：
   - 同一行并排胶囊锁定**精确等高**；动态变化数字使用 **`fontFeatureSettings = "tnum"`** 或等宽字体 + 固定宽度槽位防止左右抖动。
3. **克制「文字当图标」（双语友好）**：
   - 通用操作（关闭、置顶/置底、附件、展开/收起、返回/刷新/复制）一律用纯矢量图标配 `contentDescription`，禁止「图标+单字」标签。
4. **聊天页语义色预算（双皮肤统一执行）**：
   - **主题强调色只用于可交互元素和激活态**；聊天正文中的列表符号、序号、行内代码与引用竖线改用墨色层级，保持阅读静默。
   - **运行状态只在一处表达**：保留顶栏标题下运行状态；子代理活跃沿用星芒光流与加粗等宽数字（无绿点、无绿底）。
   - **警告色和危险色只在需要用户处理时出现**：上下文占用 `< 80%` 中性色，`80–90%` 仅文字与圆环改 `Warn`，`≥ 90%` 才抬升轻红底色；一个区域最多一枚带彩色底的胶囊。
   - **发光跟随主题色**：液态玻璃发光由当前主题背景色与 `themeAccent` 派生，禁止与背景冲突的固定杂色；纸质手账严格 `0 GlassProbe` 且无电子发光。

## 五、UI 改造自检清单

1. **先查五级材质与现有 Token**：按[表面索引](references/surface-index.md)定位 `GlassMaterialTier`、`DreamTheme.kt`、`PaperJournal.kt` 与 `AdaptiveDropdownMenu.kt`，**严禁新建灰卡片或原生白框 `DropdownMenu`**。
2. **必跑光学与手账隔离单测**：`cd android-compose && ./gradlew :app:testDebugUnitTest`（覆盖 `LiquidGlassOpticalTest`、`PaperJournalMaterialTest`、`AdaptiveDropdownMenuTest`）。
3. **验收灵魂一问**：**「把阴影或描边再加深，哪个测试会更容易通过，用户又会失去什么？」**
