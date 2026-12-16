## 开发阶段与演进路线

Pocket Cove（开源代号 `agent-pocket`）遵循本地优先、零云中转的务实演进节奏：手机与平板端直接连向用户本机运行的 Node.js 22 网关，凭据、会话历史与工作区文件全程留在用户自有设备，各服务继续独立拥有数据与写域。

| 组件 | 当前开源基线（v0.1.14） | 核对依据 |
| --- | --- | --- |
| Gateway | `0.1.14`（协议版本 `0.1.0-coordination.277`） | [HTTP 服务](../../gateway/http/server.mjs)；零外部 npm 依赖，支持 Lite（~2 MB）与 Windows 免装独立便携包及 `/setup` 一键热更 |
| Android Client | `com.pocketcove.app`（`androidMinifyRelease: true`） | `android-compose/`；R8 瘦身发布、液态玻璃（Android 13+ 曲边折射 + `C∞` 倒角 + 60fps Snowglobe）与纸质手账双皮肤、平板横屏双栏驾驶舱 |
| 移动路由与 5G 远程访问 | `mobile-v2.6` | [移动路由契约](../../gateway/contracts/mobile-routes.mjs) 与 [Tailscale 5G 远程访问指南](../guides/remote-access-tailscale.md) |
| 可选工程中枢（APM） | 内置轻量 SQLite 账本 / 独立伴生服务 `packages/apm/` | 默认关闭、按需启用；可通过 `npm run apm:up` 启动完整 Issue/Idea/Batch 与蜂群编排 |

1. 架构切片与机器清单由 `docs/architecture/manifest.json` 维护，手机端通过 `GET /api/workbench/architecture` 按受众与章节读取同一真相源；代码与文档绑定由 [绑定清单](../doc-code-links.json) 与 [漂移检测脚本](../../scripts/doc_drift_check.py) 守卫。
2. 平台权限沿原生边界透传：Codex 提供会话级 `sandbox` / `approvalPolicy`，Antigravity 提供平台全局 `terminalAutoExecution` / `artifactReviewMode`（`GET/PATCH /api/agents/antigravity/permissions`），客户端以三态风险语义色呈现。
3. 液态玻璃与纸质手账双皮肤共享统一业务契约与会话状态，支持 3 态首页新手引导、60s 已归档会话秒开缓存、5 秒离线体验沙盒、应用内中英文原地切换（`AppLanguage`）及可配本地会话缓存保留（`SessionCacheRetention`）。
4. 插件与主题沿 SPI（`UiSkinPluginProvider` / `PocketFeatureExtension`）与 v3 动态主题 / DivKit 积木契约演进，凭据与执行授权继续由原生宿主保管。
