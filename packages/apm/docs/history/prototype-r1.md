# AIProjectManager r1 · 可评审设计

阶段：离线原型设计，2026-11-01。工程 .；测试与演示 ./fixtures/sample-data 01a17806-6031-73f2-993d-7fe5cf6ac6e4。

## 目标与职责

让 AI 用一次查询恢复跨项目待处理事项、责任人、等待对象、下一步、授权原文入口、固定版本和证据。管理器维护本地管理记录；项目实际执行、账号操作、部署和发布仍由原项目的获授权会话承担。

工程写域为本工程与上述测试目录。通知渠道由调用参数选择；本轮交付通知接口设计、计划输出与隔离适配器演示。真实渠道发送、常驻进程、自动定时任务、全局规则和项目工作流接入沿原授权决定。CLI 提供人工触发的提醒候选、计划、送达记录及确认。

## 复用调查

已检查 .、.、./workspace 目录及相关工具文件名。./sample-workspace/design 保存 2026-10-17 的交互设计；Projects 目录当前为空。复用 D03 的版本比较、稳定 task_id、事件游标、来源证据和“一项变化一个接续接收者”原则。原设计涉及的模块编排、会话派发、资源租约、写入栅栏留在原设计中。新工程承载当前事项记录原型，引用原资料，保全原有文件。

MonitorSleep 的职责为 Windows 显示器控制。sampleapp 的工作目标闭环草案位于 docs/architecture.md:129，属于生命体运行时业务；本工程使用该事项作为“待人类业务取舍”的样本。

## 任务、事件与提醒

- 任务是当前投影：目标、状态、负责人、下一步和所需证据。版本 revision 随任务内容修改递增。
- 事件是追加历史：谁在何时依据什么执行了哪项管理变更，保存变更后快照；全库 seq 可增量消费。
- 提醒是某次需要注意的事实：候选 → 本地送达已记录 → 已确认。任务关键事实变化后，待送达/待确认的旧提醒标为 superseded，已确认记录作为历史保留。确认提醒表示已阅；任务完成依据完成证据单独登记。

## 状态与合法转换

| 状态 | 意义 | 后续状态 |
| --- | --- | --- |
| ready | 可安排下一步 | active / waiting / paused / cancelled |
| active | 负责人正在处理 | waiting / failed / paused / done / cancelled |
| waiting | 等待具名对象或明确条件 | ready / active / failed / paused / done / cancelled |
| failed | 本次动作失败，记录错误证据与恢复动作 | ready / active / waiting / paused / cancelled |
| paused | 按原指令暂停，保存恢复条件 | resume 操作回到暂停前状态，或 cancelled |
| done | 验收完成，附精确结果证据 | reopen 回到 ready，附原因 |
| cancelled | 已取消，附来源与原因 | reopen 回到 ready，附新授权来源 |

```mermaid
stateDiagram-v2
  [*] --> ready
  ready --> active
  ready --> waiting
  active --> waiting
  active --> failed
  waiting --> active
  waiting --> done
  active --> done
  failed --> ready
  ready --> paused
  active --> paused
  waiting --> paused
  failed --> paused
  paused --> ready: resume 至保存状态（示意）
  done --> ready: reopen
  cancelled --> ready: reopen + 授权来源
```

转换表是完整约束；图展示主要路径。waiting 通过 wait_kind 区分 decision / validation / review / return / adoption / other。一种 waiting 状态覆盖多个真实等待场景，查询按 wait_kind 筛选。进入 waiting 要求 waiting_on；paused 要求 pause_reason 与 resume_condition；failed 要求 failure_evidence；done 要求 completion_evidence 与 result。暂停恢复必须执行显式 resume，附来源引用；管理状态的恢复记录由原项目授权支持。管理器记录授权声明和来源，执行方核对原文后执行。

## 最小字段与缺项

创建必填：id、project、title、state、next_action、source（交接或原始依据）。owner 可以为空；授权 authorization 保存 status（approved/pending/unknown）、scope、ref、basis（human_record/handoff/unknown）和可选原话。缺项在 show/inbox 的 gaps 展示，由统筹补齐；助手建议写入 next_action 时保持建议身份，authorization.status 由原始人类记录或明确转交事实支撑。

条件字段：waiting_on/wait_kind；暂停条件与暂停前 resume_state；失败证据；完成证据。可选字段：固定版本 pinned、evidence、due_at、remind_at。首次输入既有进行中事项时可直接采用事实状态，保留 source 以追溯。

## CLI/JSON 契约（实现前固定）

Python 标准库 + SQLite 单文件，显式 --db 路径选择资料库；离线样本分别使用initial.sqlite3保存前序阶段、current.sqlite3保存当前真实交接、simulation.sqlite3保存模拟流转。入口 `python -m apm --db <path> ...`。

| 命令 | 用途 |
| --- | --- |
| init | 初始化本地库 |
| apply --file <JSON或-> | 单项原子管理写入 |
| show <task_id> | 一项恢复卡、缺项与当前注意代次的提醒；历史沿 events 查询 |
| inbox [--project] [--state] [--wait-kind] [--owner] | 跨项目当前待处理，包含暂停 |
| events --after <seq> [--task] | 增量事件与变更快照 |
| reminders [--at ISO时间] | 当前已到触发时间且尚待送达的本地候选 |
| notify-plan --reminder <id> --channel <适配器> --target-file <JSON> [--config <JSON>] | 渠道无默认值；输出本地通知意图，交由适配层投递 |

apply 信封：`{operation_id, actor, action, task_id, expected_revision, body}`。创建省略 expected_revision；后续任务写入必须匹配最新 revision。action 包含 create / update / transition / reassign / resume / reopen / reminder.record / reminder.ack。所有成功写入与事件、幂等结果在一个事务中提交；相同 operation_id 与相同内容重放返回原结果，变更内容重用键报冲突。JSON stdout；业务错误 JSON stderr；CLI 参数错误输出帮助。退出码 0 成功、2 输入错误、3 冲突。

改派修改 owner，保留来源与旧历史；它记录管理归属。会话派发和实际写域转交沿现有项目流程执行。普通 evidence/note 更新保留现有提醒确认；标题、状态、等待对象、下一步、负责人或固定版本变化形成新注意代次。ready / waiting / failed 默认生成候选；active 通过 due_at/remind_at 到期生成；paused 通过显式 remind_at 生成。due_at 和 remind_at 若同时存在取较早时刻。终态关闭旧提醒。时间均带时区，机器接口存储并输出 UTC。

本地 record 保存展示回执，ack 保存确认人和说明；本地输出的送达记录与外部渠道实际送达分别处理。重启与重复轮询复用同一提醒 ID。提醒确认与任务状态分别更新；时间变化或关键事项变化产生新候选。reminders 返回渠道无关的候选；已有 reminder.record 的 cli-local 是人工本地展示回执入口。通知适配层维护逐渠道投递回执。首版跨项目查询用于同一本机资料库，项目标识与权限来源为资料引用；跨账号共享协作按采用场景设计。JSON 时间采用带时区的 UTC，以保持机器接口一致；人类通知适配器展示 Asia/Shanghai。

本地资料库沿操作系统文件权限访问，同一授权阅读范围使用同一资料库；不同阅读范围使用独立资料库。actor 是管理操作的来源声明，由使用者和原项目负责人按原件核对。外部账户操作继续沿原项目授权入口执行。

## 首批事实样本

1. r53：已实际采用v0.18.22并校验，登记done。R5修复流式大文件指纹与备份，完成顺序双审；正常源码切换四文件指纹保持；批准人格v9采用persona0→1、pipeline40→41、historyPreserved:true。完成证据为./fixtures/sample-data
2. r54：自然技能查找、跨页草稿、按区域保存三项经两阶段独审pass后实际采用v0.18.23，登记done。完成证据为./fixtures/sample-data
3. 工作目标闭环：仍待人类业务取舍，引用 architecture.md r53 草案。登记 waiting/decision，授权 pending，下一步为人类决定触发范围、频率/预算与停止条件。

模拟库后续流转全部标为 offline_simulation，真实初始快照与演示终态分别保存。原项目状态页与交接存在新旧差异时保存对应来源；以本轮转交的新候选事实登记，回读采用由原统筹负责。

r54阶段更新通过 examples/r54-backend-progress.json 追加在首批登记之后。模块进度沿 pinned 保存，整体验收依据 result/completion_evidence 收口。离线演示先应用真实更新，再复制模拟库开展后续演示。

r53前序阶段通过examples/r53-release-r3-progress.json按waiting→failed→active→waiting追加，保存R53-INTEGRATION-001、脚本修复与新候选评审快照。采用完成通过examples/adoption-completed.json沿正常transition追加，completion_evidence关联部署结果，历史事件保全原阶段事实。

2026-11-02统筹交接确认当前正式入口http://127.0.0.1:5188，HEAD/source为3006f2619cb11fdb9ffc68be565a8207f57431b8，QQ100001/Bili200001均ready。当前运行版本v0.18.23与各任务自身采用版本分别登记，整个项目持续开发。current.sqlite3与current-cards.json保存最新交接事实，当前inbox保留工作目标闭环waiting/decision。每次演示使用新目录，已有演示库与冻结输入按原版本保存。

## 验收与待决定

验收：三项恢复卡、跨项目查询、状态条件、暂停显式恢复、完成证据、CAS 冲突、幂等、事务回滚、重启后事件与提醒去重、送达/确认区分、离线样本与管理库路径隔离。自动测试覆盖持久化与失败路径；离线演示通过真实 CLI 子进程走通。

人类待决定：真实渠道的接收目标与对应发送授权；主动提醒的触发与时间偏好；首个实际接入项目/会话与读写范围。接口与隔离演示按下述已确认决定推进。

## 通知解耦决定与接口 r1.1

人类原话（2026-11-01，call_e91f5b11ffa24795ac7a4b2ec213a0e4:0；由来源统筹窗口转交）：“解耦通知方式。设计相关的方法。可以直接作为参数输入。比如参数可选为QQ通知或者Codex通知或者其他方式，多封装一层，加个中间层。”

采用决定：任务/事件/提醒策略负责产生需要注意的事项；通知中间层冻结消息与目标、计算幂等键并协调回执/重试；适配器负责渠道参数校验、调用现有能力和保留原始回执。channel 由每次调用显式传入，QQ、Codex、other 沿同一契约。当前授权为接口/参数设计与隔离演示。

```mermaid
flowchart LR
  T[任务与事件] --> P[提醒策略 / 候选]
  P --> N[通知中间层：冻结意图、去重、回执]
  C[调用参数：channel / target / config] --> N
  N --> Q[QQ适配器]
  N --> X[Codex适配器]
  N --> O[其他适配器]
  Q --> R[逐渠道证据回执]
  X --> R
  O --> R
  R --> N
```

方法：`plan_notification(reminder, *, channel, target, config=None) -> NotificationIntent`；适配器提供 `capabilities()`、`send(intent, attempt)`、`lookup(intent)`。lookup 的实际可用性通过 capabilities 表达。投递后产生 `DeliveryReceipt`，管理器据明确回执更新逐渠道投递状态。当前代码提供纯计划方法、可注入 Adapter 协议和隔离模拟执行器。

| 参数/数据 | 归属与含义 |
| --- | --- |
| reminder_id / generation / task_id | 提醒策略生成，保持渠道无关 |
| channel | 调用参数：qq / codex / other；其他连接器沿other.endpoint_ref选取，新增具名渠道时登记对应目标校验器 |
| target | 调用参数或调用者显式选择的路由配置；QQ用 account_id + kind(private/group) + target_id；Codex用 thread_id及可选host_id；other用endpoint_ref及可选recipient |
| config | 适配器配置，按 channel 分区；含 connection_ref、授权原件引用及 retry.max_attempts/base_delay_seconds；凭据由原项目/连接器持有，配置保存引用 |
| message | 中间层从指定候选冻结 title/text/下一步；适配器沿渠道能力编码 |
| intent_id / idempotency_key | reminder_id + channel + 规范化target 的SHA256；同渠道同目标重放沿同一意图；换目标/渠道形成独立投递 |
| payload_digest | 固定消息及路由的指纹；同键异内容报冲突 |
| receipt | channel、intent_id、attempt、state、external_id、evidence、observed_at、retryable；原件作为 evidence 引用 |

channel和target由调用者显式传入；config按channel选择连接、授权引用与重试参数。任务记录保存目标授权来源和业务状态；通知配置由管理器调用方维护，适配器解析 connection_ref 复用已有项目工具/连接器。真实接入时先解析并冻结实际账号、host_id或连接器目标，再计算投递幂等键。真实发送前核对通知动作自身的接收目标、内容及授权；项目开发批准与通知发送授权分别采用对应原件。

回执状态：planned 表示本地意图；provider_accepted 表示提供方接受请求；platform_confirmed 表示渠道的消息操作已确认；failed 表示有明确失败证据；indeterminate 表示发送结果需要核对。人类已阅沿显式 acknowledgement 记录；上述传输状态各自保持其含义。能力探测分别返回 accepted/platform_confirmed/human_read、lookup、provider_idempotency 的实际支持情况。模拟回执带 mode=offline_simulation，真实回执带 mode=live。

| 渠道 | 复用入口与证据含义 |
| --- | --- |
| QQ | sampleapp注册的qq_send_private/qq_send_group与原PlatformRuntime/outbox；target映射userId/groupId，正文text完整提交，沿原operationId去重与精确externalId/分片状态核对；confirmed映射platform_confirmed，indeterminate沿原核对入口处理。源：./workspace/sample-app/docs/spec.md |
| Codex | 当前send_message_to_thread工具，target映射threadId/hostId；成功调用作为provider_accepted，结果/错误原件引用保存；工具授权要求来自人类的明确发送指令。当前工具资料提供提交/触发接续能力，人类已读通过独立确认记录。 |
| other | 由endpoint_ref解析获授权的具体连接器，适配器声明实际能力；登记与前两者相同的意图/回执字段。 |

重试：明确失败且 retryable=true 时，按同一幂等键和冻结正文生成下一attempt；延迟按base_delay_seconds指数增长，达到max_attempts后转人工处理。indeterminate先lookup；查询确认已受理/送达则复用回执；可安全重放的provider_idempotency能力经实际接口核对后方可重试；其余情况进入reconcile_required。进程中断发生在出站后、本地落回执前时，恢复按indeterminate处理。提供方幂等能力按渠道实际声明；本地幂等账本记录已知结果并提供重入恢复依据。

同一提醒可生成多个渠道意图，各自有回执。单渠道投递成功保留任务状态与人类确认状态；确认提醒和业务完成沿各自记录。首版人工触发；实时适配器与常驻轮询接入采用后续明确授权。

## 人类目标补充与开源选型调研 · 2026-11-02

来源：本项目当前会话人类消息，位于采用完成交接之后。原话：“可以通过GuiI面板直观的看到节点的流转。类似于完善的那种状态流转图。可以直观地感受到项目的迭代。同时又向AI暴露强制的易用的CLI接口。方便AI顺手的就把状态记录好，把事情管理好。同时通过Hook强制触发。”“最重要的是要能实际管理某一项功能或者。某一次规划的实际的进度。真正的实现事件群驱动。”

已确认目标：GUI直观看到节点和状态流转、项目迭代；AI通过易用且受约束的CLI管理状态；Hook强制触发相关记录与检查；管理对象覆盖具体功能或规划的真实进度。当前请求为检索开源框架、帖子和实践经验，以此支持选型。已有CLI记录原型提供事实存储、历史与恢复卡；目标交付还需GUI、真实Hook接入及功能验收证据的核对机制。具体Hook触发点、拦截条件、流程与框架采用由方案评审确定。

调研建议（尚待采用决定）：

| 方向 | 已检索的一手入口 | 适配判断与具体缺口 |
| --- | --- | --- |
| Beads + BeadBoard | [Beads](https://github.com/gastownhall/beads)、[BeadBoard](https://github.com/zenchantlive/beadboard)、[接入文档](https://github.com/gastownhall/beads/blob/main/docs/getting-started/ide-setup.md) | Beads提供JSON CLI、依赖、领取、可执行事项；BeadBoard提供DAG、活动流、跨项目视图和基于bd的操作。优先验证候选。BeadBoard README列v0.1.0，agent liveness的Witness enforcement仍在路线图；当前Beads采用Dolt，需固定CLI/UI兼容组合。 |
| Vibe Kanban | [项目](https://github.com/BloopAI/vibe-kanban)、[官方MCP接口](https://github.com/BloopAI/vibe-kanban/blob/main/docs/integrations/vibe-kanban-mcp-server.mdx) | 已有可视化开发工作台，MCP管理项目/事项/关系/执行。适合优先复用人类工作台；强制CLI和证据驱动状态转换需要按具体版本接入核对。 |
| XState + React Flow | [XState](https://stately.ai/docs)、[状态转换](https://stately.ai/docs/transitions)、[React Flow](https://reactflow.dev/) | XState承载事件/状态/guard，React Flow承载可交互节点图。适合定制功能状态机与迭代视图；任务管理、存储、CLI与Hook由应用集成。XState开源库与Stately托管编辑器的采用分别决定。 |

实践阅读：[Anthropic长期任务harness经验](https://www.anthropic.com/research/effective-harnesses-for-long-running-agents)强调功能清单、逐功能推进、跨会话进展及实际功能验证；[Beads作者实践](https://steve-yegge.medium.com/beads-best-practices-2db636b9760c)讨论任务记录、协作和工作集；[claude-vibekanban作者工作流](https://github.com/ericblue/claude-vibekanban)展示PRD→计划→任务、依赖和漂移检测；[Entire的Hook接入文章](https://entire.io/blog/agent-hooks-the-integration-layer-between-entire-cli-and-your-agent)用于参考会话/工具/Git检查点的自动取证。

建议评估三个关联视图：功能/规划的依赖图、单项功能的状态流转、可回放的迭代事件时间轴。以r53评审失败→修复→重新评审→采用，以及r54后端开发完成→前端收口→组合评审→上线为同一组验收场景。完成判断来自与精确版本关联的评审、验证和部署结果；通用工具执行结束事件用于记录活动事实。Hook在相应运行时支持的启动、工具调用或Git/CI入口触发记录与约束，阻断能力及绕过路径按实际入口验证。

当前调研基于一手文档与作者资料；Windows安装、固定版本兼容和Hook约束强度留待选型试用验证。现有样例、通知解耦决定和原项目执行职责沿原入口接续。
