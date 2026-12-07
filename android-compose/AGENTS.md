# Android Compose 模块规则

> 仅约束 `android-compose/` 写域，补充根 [AGENTS.md](../AGENTS.md)。

- **单一主线签发树（P-1CF）**：废弃 `rel` 独立双轨，统一以单一 `dev` 主线构建签名 APK、bsdiff4 差分与 OTA 清单（默认入口与 `dev` 对齐同一版本），不再按 `rel/dev` 隐藏功能；功能窗只交隔离分支的固定提交，不自带 OTA 制品。
- **深模块设计标准（P-2O7：对外接口极简，复杂收口在模块内）**：
  - **窄语义接口**：所有共享 UI / 表面模块（`:core:ui-contract`、`:core:ui-components`、`PocketSurfaceProvider`）对外只暴露 3~6 个业务/语义参数（如层级 `level`、语义色 `tone`、选中/强调态 `selected/emphasized`、形状槽位），严禁把平台/渲染后端/皮肤实现细节（`sdkInt`、`isPaper`、`floatingChrome`、`hasWindowBlur`、`useGlassRendererV2`、`Backdrop`）泄漏给调用方。
  - **复杂性锁在模块内**：API 29/31/33 分支、GLES 3.0 OES / Kyant AGSL / `RenderEffect` 降级、Beer-Lambert 弯月光学、阴影裁切、手账纤维着色器全部封装在皮肤/渲染模块内部，业务控件只选语义参数，不控制自己的像素长相。
  - **零绕过逃生门**：`feature/` 与 `ui/` 严禁直接导入皮肤内部实现（`GlassMaterialSource`、`DreamColors`、`JournalPaper`、`ContinuousCapsule`），严禁继续复制 `Glass*` / `Paper*` 双份控件。
  - **重构派发与逐文件零残留硬验收标准（P-2O8）**：任何宣称“已解耦”的控件文件，合并前必须经自动化扫描逐文件验收归零——`DreamColors` = 0、`JournalPaper` = 0、`LocalPaperJournal` = 0、`GlassMaterialSource` = 0、`isPaper`/`theme.paper`/`if (paper)` = 0、`journalCard`/`journalStamp`/`JournalBottomSheet` = 0、`StableGlassBottomSheet` = 0、`com.kyant.capsule` = 0；验收通过的文件立刻登记进 `check_structure.py` 零残留锁死名单（永久红灯防回流），未归零严禁放行交付。
- **架构与主题边界**：
  - 数据状态与动作通过 Headless Port / `ChatContinuity` / `UiIntentBus` 传递，避免向子组件层层透传大串回调。
  - 面板根节点统一经 `PocketSurface` / `AmbientSurfaceField` 解析底色与对比度（WCAG AA），禁止在新组件硬编码夜间深蓝底色或按 `themeId == "paper_journal"` 做硬分支（应从材质实现派生）。
  - 主题签名校验实际算法为 **P-256 / SHA256withECDSA**；切皮肤与热换主题包不得丢草稿、光标、读位或重建 SSE 订阅。
- **既定材质与光学采样层级铁律（P-27D）**：
  - 已定稿的液态玻璃材质（`chatFloatingIslandGlass`、`composerTopSpecularRim`、`resolveComposerOrbCore`、透明去框写字区、全局唯一 `SubagentClusterIcon`）及不透明采样层级（静态 Layer A `bgBackdrop` 与 Layer B `contentBackdrop` 合并供浮岛采样，禁止把背景挪出模糊采样层外导致锐利透字）在重构中属只读不变量；平板侧栏/右坞同样必须采用悬浮液态玻璃岛，禁止用纯色方块硬拼或另画重复图标。
- **禁止源码字符串自嗨测试（P-27G / P-27N）**：
  - 单元测试只验证不依赖内部文件/符号名的黑盒逻辑、状态机、协议与运行时切片隔离；严禁新增 `File.readText().contains(...)` 式扫源码字符串测试，严禁拿源码 grep 测试计数充当视觉材质或真机流畅度的验收结论。
- **用户交互原语与步数预算（P-1D4 硬规范）**：
  - 所有交互设计文档与评审必须显式标注用户操作原语：`点击 (Tap)`、`双击 (Double-Tap)`、`长按 (Long-Press)`、`长按后滑动 (Long-Press + Drag)`、`上下滑动 (Vertical Scroll)`、`左右滑动 (Horizontal Swipe)`。
  - **操作步数硬上限**：**上下滑动记作 1 次操作**；设置页及日常核心流程中，**全部操作 ≤ 3 步，大部分高频操作 ≤ 2 步**（例如：点开设置 1 步 → 首屏直点完成 2 步；下滑一次 2 步 → 点选 3 步，严禁再套多层折叠把常用项推到 4 步）。
  - **禁止二级菜单隐藏父级设置页**：从设置打开连接/更新/链路监测等子页时保持设置页底景常驻，关闭子页即原位返回；滚动位置严禁挂在顶层 Activity `State` 上导致每像素全树重组卡顿。
- **构建与验证（禁用 PowerShell）**：
  - 新工作树首编前先在仓根运行 `python -B -X utf8 build_android_compose.py --sync-only`。
  - 运行 Gradle 前执行 `set GRADLE_USER_HOME=`，定向或全量单测：`gradlew.bat :app:testDebugUnitTest --no-daemon`。
  - 项目仅依赖 `material-icons-core`，无 `material-icons-extended`；缺图标时用矢量 `Canvas` 绘制。
- **完工交付**：写入 APM 工单并向静默后台窗发 ≤ 6 行归档回执（分支@短哈希、改动文件、单测计数、实机关注点），严禁反向打扰总指挥。
