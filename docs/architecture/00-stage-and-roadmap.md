## 开发阶段与演进路线

AgentPocket 由一位用户每天在手机与电脑之间重度使用。真机可用优先。架构收益明确时允许受控的破坏性更新，跨端一同调整契约，验证既有草稿、会话和回执，保留上一稳定版和回退入口。各服务继续独立拥有数据与写域。

| 组件 | 当前采用基线（2026-12-02） | 核对依据 |
| --- | --- | --- |
| AgentPocket | eb9ea3a9；网关 0.1.0-coordination.143 | 主线 4660b558 合入按需文件 Diff、Markdown 文档预览与 304 快路径，eb9ea3a9 落地 94 项交互符号绑定与条目级漂移打标；[HTTP 服务](../../gateway/http/server.mjs)声明版本 0.1.0-coordination.143 |
| Android | 1.0.213（主线 54d0654c；已采纳发布基线 1.0.212 / vc231） | 合入双皮肤 5 秒离线体验沙盒、撤回重编、Codex 工具活动子项展开、按轮上下文双视图、中英文原地切换、原平台权限命名透传与 14 天可配会话缓存保留 |
| APM | 8ebe3a9 | 当前已采纳的工程中枢基线提交 |
| 东京中继 | b091db09 | 统筹交接的部署标识（沿用前次已核对快照） |
| Tailscale / 移动路由 | mobile-v2.4 | [移动路由契约](../../gateway/contracts/mobile-routes.mjs)声明 mobile-v2.4；[中继协议](../../relay/protocol.mjs)及[私有入口](../../infra/tailscale_private_ingress.mjs) |

1. 架构切片、机器目录与 Agent 执行卡已稳定运行，手机端通过 `GET /api/workbench/architecture` 按受众和章节读取同一真相源；代码与文档绑定由 [绑定清单](../doc-code-links.json) 与 [漂移检测脚本](../../scripts/doc_drift_check.py) 维护。
2. 平台权限沿原生边界落地：Codex 提供会话级权限，Antigravity 提供平台全局权限（`GET/PATCH /api/agents/antigravity/permissions`），手机端透传各平台原生命名并以三态风险语义色图标呈现。
3. 纸质手账与液态玻璃双皮肤共用当前会话、草稿、消息订阅和阅读列表状态，已落地应用内中英文原地无重启切换（`AppLanguage`）及默认 14 天可配本地会话缓存保留（`SessionCacheRetention`：7/14/30 天/不限，上限 300 目录头 / 500 正文安全兜底）。
4. 独立更新的插件面板与主题包沿既有内核契约演进，凭据继续由原生内核保管。
