# 液态玻璃材质分级与四套主题

本手册以 `core/designsystem/LiquidGlass.kt`、`core/designsystem/DreamTheme.kt` 及相关皮肤实现为准，统一使用五级 `GlassMaterialTier`（通过 `Modifier.liquidGlassTier` 或 `resolveGlassMaterialSpec` 读取）。

## 一、四套主题名与画布底座

四套主题在代码中的标识、界面显示标签与核心色值如下（`DreamColors`、`SilkMeshBackdropShader`）：

| 主题键 (`palette` / `nightMode`) | 界面显示标签 (`paletteLabel`) | 主题强调色 (`themeAccent`) | 画布底座 (`baseColor`) |
| --- | --- | --- | --- |
| `mint`（日间） | 薄荷琉璃 / Glacier Mint | `#188668` | `#BBEEDC` |
| `sky`（日间） | 晴空琉璃 / Clear Sky | `#1A6CF0` | `#C5E1FC` |
| `cream`（日间） | 暖阳琥珀 / Warm Amber | `#C86442` | `#F8E0C5` |
| `nightMode = true` | 暗夜琉璃 / Obsidian Glass | `#3B82F6` | `#02040A`（夜间共用极夜底座与极光色锚） |

画布渲染分两路（`DreamyStaticBackdrop`）：
- **Android 13+（API ≥ 33）**：单帧缓存静态 AGSL 丝绸折光网格（`SilkMeshBackdropShader`，零帧循环、零待机耗电），含 3 层非对称三角函数域扭曲、4 个丝绸光锚、2 条缎面高光带，以及 `±1.5 / 255.0` TPDF 微抖动（`tpdfDither`）消除 OLED 8-bit 色带。
- **API < 33 与 JVM 单测回落**：Canvas 对角渐变 + 柔光球（`BackdropOrbSpec`）+ 三点光机（`BackdropLightRigSpec`）+ 贝塞尔丝带（`BackdropSilkRibbonSpec`）。

## 二、五级 `GlassMaterialTier` 参数表

除 `CONTENT_CARD` 与 `INLAY_CONTROL` 外，悬浮层通过 `LocalContentBackdrop` / `LocalBgBackdrop` 实时采样底层滚动内容；所有级别均强制 `allowsSecondLayerBlur = false`。

| 级别 (`GlassMaterialTier`) | 典型使用表面 | 实时采样 | 模糊半径（日 / 夜） | 折射高度 | 折射偏移 | 色散 | 描边 / 阴影 | 核心底色 `surfaceCore` |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `FLOATING_ISLAND` | 聊天顶栏、输入栏、主页底部导航栏、实时进度条、排队托盘 | 是 | `16dp` / `7.5dp` | `14dp` | `22dp` | 否 | `1.05dp` / 日 `14dp` 夜 `12dp` | 聊天浮岛日 `lerp(White,accent,0.055)@0.76` / 夜 `lerp(#070C17,accent,0.09)@0.80` |
| `FLOATING_GEM` | 收栏小耳、中枢侧边把手、跳转胶囊、吸顶思考收起条、快记灵感卡、首页小圆钮 | 是 | 日 `14dp` / 夜 `5.5dp` | `15dp` | `27dp` | 是 | `1.15dp` / 日 `5dp` 夜 `6dp` | 默认日 `White@0.18` / 夜 `#060A13@nightDockAlpha` |
| `FROSTED_SHEET` | 模态底部抽屉（目录、工程中枢、设置等 `StableGlassBottomSheet`） | 是（1/4 分辨率离线 `BlurEffect`） | `20dp` | `0dp` | `0dp` | 否 | `1.35dp` / `0dp` | 三段霜雾面纱 `frostedSheetTop / Mid / Bottom` |
| `CONTENT_CARD` | 首页会话卡、项目大卡、额度卡、运行聚焦卡、思考卡、AI 薄纱气泡 | 否（120Hz 缓存 `liquidGlassCardLite`） | 参考日 `10dp` / 夜 `8.5dp` | 参考 `10dp` | 参考 `18dp` | 否 | `0.90dp`（AI 气泡 `0.5dp`） / `0dp` | 日 `White@0.26` / 夜 `#080D18@nightCardAlpha` |
| `INLAY_CONTROL` | 大块玻璃面板内的二级控件底槽 | 否（单层 `glassInlay`） | `0dp` | `0dp` | `0dp` | 否 | `0dp` / `0dp` | 闲置日 `inkPrimary@0.055` / 夜 `White@0.08`；激活 `accent@0.14 / 0.22` |

## 三、关键源文件

- `core/designsystem/LiquidGlass.kt`：`GlassMaterialTier`、`resolveGlassMaterialSpec`、`Modifier.liquidGlassTier`、`Modifier.liquidGlassCardLite`、`Modifier.chatBubbleGlass`
- `core/designsystem/DreamTheme.kt`：`SilkMeshPaletteSpec`、`SilkMeshBackdropShader`、`DreamColors`、`DreamyStaticBackdrop`
- `core/designsystem/GlassMeniscus.kt`：`Modifier.glassInlay`、`Modifier.dayGlassSurface`
- `core/designsystem/ProgressiveScrollEdge.kt`：`ProgressiveScrollEdgeTop`、`ProgressiveScrollEdgeBottom`
- `core/designsystem/StableGlassSheet.kt`：`StableGlassBottomSheet`、`Modifier.frostedSheetSurface`
- `core/designsystem/AdaptiveDropdownMenu.kt`：`AdaptiveMenuTokens`、`AdaptiveDropdownMenu`
