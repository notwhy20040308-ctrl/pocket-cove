# Android UI 模块化、组件化与皮肤插件化架构规范

> 生效范围：`android-compose/`。所有硬规则由 Gradle 模块依赖与 [check_structure.py](tools/check_structure.py) 自动校验，不再靠人工约定或正则假测试。

## 1. 模块分层与单向依赖（编译器强隔离）

```text
:core:ui-contract          唯一公开设计契约（令牌、表面原语、皮肤注册表、渲染策略；零具体皮肤实现）
       ▲               ▲                ▲
       │               │                │
:core:ui-components  :skins:skin-glass  :skins:skin-paper
(纯通用组件库；        (液态玻璃插件；     (纸质手账插件；
 禁依赖任何皮肤)        独占 kyant 光学)    零 backdrop 依赖)
       ▲               ▲                ▲
       └───────────────┴────────────────┘
                       │
                     :app  (业务页面、壳层与入口装配；按域分子目录，不直接调用皮肤底层细节)
```

- **新增第 3 套皮肤（如 `:skins:skin-nordic`）**：新建 `skins/<skin-name>/` 实现 `UiSkinPlugin` / `PocketSurfaceProvider`，在 `settings.gradle.kts` 与皮肤注册表加 1 行。`:core:ui-components` 与业务页面 **0 改动**。
- **编译器防泄漏**：`:core:ui-components` 仅依赖 `:core:ui-contract`，业务通用组件在编译期即无法 `import` `DreamColors`、`JournalPaper` 或 `LiquidGlass` 内部实现。

## 2. 目录摆放与文件组合硬标准

1. **单目录文件上限**：任何源码或测试目录下 `.kt` 文件 **≤ 15 个**，禁止出现 50~170 个文件堆在同一平铺目录的垃圾桶结构。
2. **目录与 Package 1:1 严格对应**：新模块与重构后目录的 `package` 声明必须与文件路径完全一致，禁止继续往根包 `package com.lumi.agentpocket` 平铺塞文件。
3. **业务域子目录四分法**：超过 10 个文件的业务域按职责固定拆为：
   - `screen/` — 顶层页面与布局装配（单文件 ≤ 500 行）
   - `components/` — 本域专属无状态展示组件（纯消费 `UiSkinTokens` / `PocketSurfaceProvider`）
   - `state/` — 状态模型、控制器、事件处理器与映射
   - `actions/` — 弹窗、菜单、快捷指令与交互动作
4. **单文件体积上限**：新建与重构拆分后的 UI 文件控制在 **≤ 500 行**；禁止在单个文件中混写状态机、排版、动画与皮肤硬分支。
5. **零皮肤硬分支与旧层退场**：
   - 新增/迁入新架构的组件与页面禁止出现 `isPaper` / `LocalPaperJournal` / `DreamColors` / `JournalPaper` 分支，一律由 `UiSkinTokens` 语义令牌和 `UiSkinCapabilities` 能力字段驱动。
   - 每完成一批迁移必须物理删除对应旧层与死文件，严禁“加新层留旧层”。
6. **测试规范**：
   - 测试目录与模块结构一一镜像，禁止所有测试平铺在根目录。
   - 禁止新增 `readText().contains(...)` 源码字符串扫描假测试；测试必须验证真实令牌解析、状态流转、导航数学、光学对比度或第三方皮肤热插拔行为。

## 3. 结构门禁命令

```bash
python -B -X utf8 android-compose/tools/check_structure.py
```

输出当前实时结构指标（模块合规、超大目录清单、平铺包残留、旧皮肤系统引用数、假测试数）并对新模块执行严格零违规校验。
