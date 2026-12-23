## 平台能力矩阵与扩展契约

平台发现返回 capabilities，会话还要看 writable、当前轮、sendModes 和模型设置的 revision。目录可见、桌面所有者在线、当前允许插队分别是不同事实。[平台发现](../../gateway/http/runtime-routes.mjs) · [即时与等待](../../gateway/application/send-modes.mjs)

| 能力 | Codex | Antigravity | AI Studio |
| --- | --- | --- | --- |
| 建会话 | 桌面所有者支持或受管实例，创建后投首条；支持首轮预设审批与沙盒 | IDE 或 CLI 创建，首条随创建方式决定 | 选择已登记网页 |
| queue / steer | 队列；所有者可用且轮次匹配时插队，空闲按 new_turn；支持中断重编、排队撤回回填（不误清队列），以及原生队列实证排空后自动结算未确认开轮的滞留票据 | 队列；原生 Agent API 与轮次决定即时可用性 | 浏览器桥排队发文字 |
| 图片与文档预览 | localImage 指向本地文件；支持授权工作区内 Markdown 文档按需预览与脱敏 | media[].inlineData；支持授权工作区内 Markdown 文档按需预览与脱敏 | attachmentMode=none |
| 进度与步骤 | rollout 工具、工具活动子项展开与按需文件 Diff（512 项偏移索引 + 有界扫描）、update_plan、子代理 | trajectory 工具、按需文件 Diff 与 update_steps | 页面忙闲与回复片段 |
| 子代理 / 蜂群 | 原生父子线程 | 原生父子轨迹 | 无父子目录 |
| 待办审批与答题 | 原 stdio 所有者接命令、文件和阻塞答题；桌面需握手确认桥能力，支持独立桌面命令按能力热重载并保留在途审批 | 已绑定 LS 读取 WAITING 原生交互，答题可独立附言，审批按具体资源和原生范围 | unsupported |
| 权限控制 | 会话级权限（`GET/PATCH S/permissions`），透传原生 `sandbox` 与 `approvalPolicy` 命名，支持手机确认后设置原生目标 | 平台全局权限（`GET/PATCH /api/agents/antigravity/permissions`），控制 `terminalAutoExecution`（off/auto/sandbox/eager）与 `artifactReviewMode`（always/auto/turbo），支持 `followIde` 回退 IDE 基线 | unsupported |
| 模型与推理 | 会话目录与强度按所有者能力；修复跨窗切模型后短暂只读并经 SSE 恢复可写态 | IDE 原生模型档位与网关选择按会话回读，超缓存上限会话自动回退目录与标签解析 | 页面快照可读，切换在网页 |
| 上下文构成 | 总量取最近请求的模型回执。按消息角色、指令块和调用 ID 区分基础指令、项目规则、技能、工具定义与返回、用户输入、模型输出和代理协作。可见正文用 o200k_base 本地分词，结合相邻回执推算，各项之和等于实际输入。支持按原生交互轮次统计与分页回读，缓存独立统计，续写会话按跨日志真实压缩事件数重建并保留调用口径 | 原生分项快照、按交互轮次统计与后续请求用量，支持重启翻页 | 暂无用量回执 |
| 额度 | 桌面账号额度与观测时间 | 本机额度监测快照 | 无接入的额度源 |

APM 的 /swarm 任务与原生子代理关系分开读取。跨平台蜂群的归属看 missions，打开子会话看 parentSessionId。指标保留 available、stale、unavailable、unsupported 及来源时间。手机端双皮肤在聊天顶栏统一透传 Codex 与 Antigravity 原生权限命名，采用三态风险语义色图标（只读锁 / 平衡盾 / 高权限警示盾）；同时提供中英文原地无重启切换（`AppLanguage`）、双皮肤 5 秒离线体验脱敏沙盒、`npm run up` 跨平台一键健康核验配对与默认 14 天可配本地会话缓存保留（7/14/30 天/不限）。开源版内置 Codex 与 Antigravity 适配器，以及按需启用的 AI Studio 浏览器桥扩展（默认关闭，可在 `/setup` 或移动平台页一键配置并拉起专用浏览器）。[Codex](../../gateway/adapters/codex/index.mjs) · [Antigravity](../../gateway/adapters/antigravity/index.mjs) · [AI Studio](../../gateway/adapters/ai-studio/index.mjs) · [Antigravity 权限](../../gateway/adapters/antigravity/permissions.mjs)

### 项目归档与平台会话

项目归档由工作台控制目录显示。Codex 桌面、Antigravity 和其他平台继续保有各自的历史、置顶和恢复能力。移动端先看手动归属与在用任务绑定，再比较工作目录。即使工作树已撤下，历史路径仍可用于判断归属。项目恢复后，平台上原本就已归档的会话仍保持归档。

Codex 多个桌面实例并存时按原生会话的所有者路由。历史页只标注当前读取范围内的截断，插队后的旧回复片段不会重回实时列表。支持原生撤回的线程可以撤回中断或失败的轮次。Antigravity 回滚会清理失效的回复修补记录，客户端需要换用回滚后的游标。待处理交互的轮询会给活跃会话留出处理机会。

### 平台专属动作（设计契约）

拟由适配器提供 actions 数组，每项声明 id、label、scope（session、account 或 runtime）、kind（read 或 command）、availability、reason、inputSchema 和 revision。手机按声明绘制控件；写入提交 actionId、revision、operationId、参数，按原操作号取回执并回读新状态。未声明的动作不展示。服务端按注册表分派并复核授权，客户端只提交已声明字段。

| 平台 | 拟声明的动作 | 作用范围与回读 |
| --- | --- | --- |
| Codex | quota.reset、skills.list/select、mcp.list/select、desktop.status/reconnect | 额度须由账号原生服务确认实际可重置的对象并返回新窗口；配置读取当前选择与修订；桌面重连回读所有者状态 |
| Antigravity | subagents.list/select、workflow.steps、media.budget | 按父会话读取可切换子会话、工作流步骤与本次剩余媒体预算 |

上述 ID 为二期设计名。现行交互继续使用会话目录、模型设置与遥测入口。

### v0.1.12–v0.1.13 开源能力增量
- **已归档会话检索与跨设备恢复**：Codex 与 Antigravity 均支持 `GET /api/agents/sessions?archivedOnly=true` 与 `POST S/unarchive`，客户端可按标题检索、按电脑筛选、只读回看历史并一键恢复至原主机。
- **性能与大库隔离**：SQLite 读索引采用后台发布线程 + Node 22 空 `BLOB` 安全绑定（`COALESCE(?, X'')`），独立索引 Worker 内存与慢读隔离，避免主请求循环阻塞。
- **开机自启与统一配置页（v0.1.14）**：`START.cmd` 优先识别免装绿色包内嵌 `runtime/node.exe`、支持 `--update` 2 MB 轻量热更与装完 Node 自动续跑；`/setup` 收敛为 3 步信息流（含手机扫码成功实时回执、`defaultWorkspaces` 工作区授权、折叠高阶运维抽屉与跨平台开机自启），配套 [Tailscale 5G 远程指南](../guides/remote-access-tailscale.md)。
- **外挂扩展发现钩子（v0.1.15+）**：网关适配器与 BFF 目录支持通过 `AGENT_POCKET_OVERLAY_DIR` 可选挂载外部扩展目录并自动回落解析核心模块；默认留空时仅加载开源仓内建模块。
