## App 主题与插件架构

Pocket Cove Android 客户端采用**单份业务组件 + SPI 皮肤注入 + v3 动态主题与 DivKit 扩展**的分层架构，原生内置 **液态玻璃（Liquid Glass）** 与 **纸质手账（Paper Journal）** 两套完整皮肤，同时支持零发版热推的 v3 动态主题与积木块。

```mermaid
flowchart TD
  host["原生宿主 · 凭据、草稿、投递、权限与路由"] --> contract[":core:ui-contract · UiSurfaceProvider / UiSkinTokens"]
  contract --> components[":core:ui-components · 单份皮肤无关业务原语"]
  contract --> spi["ServiceLoader SPI · UiSkinPluginProvider / PocketFeatureExtension"]
  spi --> glass[":skins:skin-glass · Haze 1.7.2 + Android 13+ kyant-backdrop + C∞ 曲边光学"]
  spi --> paper[":skins:skin-paper · 零模糊棉纸手账材质"]
  host --> v3[":core:material-engine · UiDesignTokensV3 + GLES 3.0 + DivKit"]
  v3 --> catalog["网关 v3-catalog · GET /api/app/v3/catalog + SSE v3Catalog"]
```

### 1. SPI 模块解耦与单一契约边界

- **单份组件铁律（ADR-0001）**：`feature/` 与 `:core:ui-components` 统一消费 `:core:ui-contract` 提供的 `UiSurfaceProvider`（四层语义角色 `CHROME` / `CARD` / `INSET` / `MODAL`）与 `UiSkinTokens`，严禁在业务页面编写皮肤分支或裸 Material3 越界控件，由 `android-compose/tools/check_structure.py` 与 `SkinCouplingRatchetTest` 自动门禁守护。
- **ServiceLoader 插件发现**：启动期自动发现内置皮肤提供者 `UiSkinPluginProvider`（`:skins:skin-glass`、`:skins:skin-paper`）与可选功能扩展槽位 `PocketFeatureExtension`（私有扩展可通过 `-PexcludePrivateExtensions=true` 在开源构建中完全剥离）。
- **声明式品牌与 R8 瘦身发布**：`config/brand.json` 统一声明包名（`com.pocketcove.app`）、品牌文案与 `androidMinifyRelease: true`，确保开源正式包默认开启 R8 压缩优化并由 `scripts/oss-hygiene-check.mjs` 强门禁防回归。

### 2. 双皮肤视觉管线与 60fps 性能优化

| 皮肤模块 | 核心材质与渲染管线 | 性能与隔离约束 |
| --- | --- | --- |
| **液态玻璃（`:skins:skin-glass`）** | Android 12（API 31–32）与平板使用 `Haze 1.7.2` 实时模糊；Android 13+（API 33+）手机端以 `rememberCombinedBackdrop` 拆分静态天空与透明内容捕获层，浮层顶底栏与胶囊启用通透 `4.2–4.8dp` 光学模糊 + `24dp/44dp` 3D 凸透镜折射（开启 `depthEffect` 与四角棱镜色散）、对象池化 `C∞` 曲边倒角着色器（`GlassMeniscus.kt` · `GlassCurvedBevelNode` 与 `GlassEdgeOpticsShader.kt`，上限 48）、零 FBO `exteriorDropShadow` 与 `AppliedGlassWindowBlur` 实证窗口模糊 | 滚动列表卡片与聊天气泡走零 `drawBackdrop` FBO 直绘通道，消除主线程 SkSL 重复编译与多 FBO 掉帧；跨窗 Dialog 未获实证模糊时自动回退防透字高密底材 |
| **冬日水晶球 & 梦幻星河（`Snowglobe` / `Star River`）** | 静态离屏缓存天空（`SnowglobeAtmosphereSky` / `RiverStaticSky`）与轻量粒子层（`SnowglobeParticleOverlay` / `RiverCurrentOverlay`）彻底解耦，粒子严格绘制于全部模糊捕获层之外并独立挂载零 FBO `graphicsLayer {}` RenderNode，冰霜着色器走对象池与 `drawWithCache` 缓存 | 彻底消除 30fps 静止级联与发热降频；列表滚动期间雪花与星河照常自然飘落，仅在后台（`RESUMED` 门禁）、窗口/键盘缩放（`UiSurfaceMotionGovernor`）与减少动画档位暂停或静态回退 |
| **纸质手账（`:skins:skin-paper`）** | 暖白宣纸与夜读黑纸材质层级、衬线排印与朱砂/松烟克制印泥体系，完整覆盖首页、聊天、过程、设置、长文编辑、工程中枢与横屏平板双栏 | 严格保持 `0 GlassProbe`、`0 backdrop`、`0 AGSL` 与 `0` 装饰粒子加载，低端机零 GPU 模糊开销 |

### 3. v3 动态主题与零发版 DivKit 积木

- **统一语义 Token 表**：`:core:material-engine` 的 `UiDesignTokensV3` 同时驱动 Compose 表面令牌、GLES 3.0 `.frag` 着色器 Uniform 与 Yandex DivKit 全局变量，实现材质参数与积木布局同源联动。
- **网关热同步与离线缓存**：网关 `v3-catalog`（`themes/<id>/{theme.json,backdrop.frag,surface.frag}` 与 `blocks/*.div.json`）通过 `GET /api/app/v3/catalog` 与 SSE `event: v3Catalog` 实时下发变更；端侧 `V3DynamicHost` 持久化缓存至 `v3-catalog-cache.json`，增删改主题与积木块均无需重装 APK。
- **白名单动作路由**：DivKit 积木通过 `V3DivBlockHost` / `PocketDivSlots` 渲染并仅可触发宿主白名单动作；凭据、发送操作号、权限确认与系统返回栈始终归原生宿主独享。

### 4. 新手引导、已归档缓存与离线沙盒

- **首页三态空态信息流（`UnifiedHomeEmptyStateCard`）**：
  1. **未配对首次进入**：隐藏空额度骨架，聚焦 30 秒扫码配对与 5 秒离线体验入口；
  2. **已配对但主机离线**：提供一键重试与 Tailscale 5G 远程访问指引；
  3. **已连接但 0 会话**：直接展示本机已就绪引擎徽标与「发起首条对话」主按钮。
- **60s 已归档会话秒开缓存**：已归档列表在主机池层维护 60 秒缓存，支持零转圈重进、下拉强制刷新以及归档/恢复操作后的即时乐观失效。
- **平台全量计数与单组件网页桥控制**：首页双皮肤（Bento 卡片与纸质手账账本）与平板驾驶舱均优先展示服务端 `platformCounts`，进入单平台页或平台筛选时自动拉取该平台历史；支持网页桥的平台通过皮肤无关单组件 `PlatformBrowserBridgeBanner`（`PocketSurface` + `PocketButton`）呈现实时连接状态与一键电脑端拉起入口。
- **5 秒离线体验与多端一致能力**：脱敏数据包（`assets/offline-demo/pack-{en,zh}.json`）内置 GitHub Alerts、`carousel` 多图轮播、零联网 `.html` 沙盒报告与跨机已归档恢复样本；应用内支持原地零闪屏中英文切换（`AppLanguage`）、可配会话缓存保留（`SessionCacheRetention`）及横屏平板 `PadWorkbenchShell` 双栏驾驶舱。

### 5. 宿主边界与自动化门禁

| 门禁与测试 | 入口 | 守卫目标 |
| --- | --- | --- |
| 结构与材质棘轮 | `android-compose/tools/check_structure.py` | ADR-0001 单契约边界、禁止裸 Material3 与皮肤分支回流、禁止假报 `hasWindowBlur` |
| 皮肤耦合与光学验证 | `SkinCouplingRatchetTest` · `LiquidGlassOpticalTest` · `LiquidGlassShaderAndLumenTest` | `feature/` 零皮肤耦合、Paper 零 `GlassProbe`、WCAG 对比度与 `C∞` 曲边光学边界 |
| v3 动态引擎与 DivKit 集成 | `MaterialEngineV3Test` · `BlockHostV3Test` · `V3DynamicHostIntegrationTest` | `UiDesignTokensV3` 变量导出、DivKit 安全解析及动态主题/积木增删热卸载 |
| 开源发布与卫生门禁 | `scripts/oss-hygiene-check.mjs` · `scripts/smoke_portable_gateway.mjs` | `config/brand.json` R8 瘦身开关与包名校验、零历史废文件与个人路径泄漏、便携网关实启验证 |
