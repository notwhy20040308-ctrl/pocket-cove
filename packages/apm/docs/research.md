# 本机项目与外部实践研究 · 2026-11-02

结论：本机项目已有分工、规则、版本、测试与证据。失败集中在整体体验验证较晚、记录缺少全局覆盖与接续责任、认可结果在组合时退化，以及反复返工时方法有效性缺少及时决策。新设计需把这些事实转换为产品能力、迭代范围、组合证据、待处置事项与可见的异常。

原始输入索引：./fixtures/sample-data selector。聊天摘录保留原始人类消息、对应作者终稿、thread/turn/item标识；文件记录读取时SHA256和原始路径。文件和会话是所列时点的证据，整体代码审计按未来实施需要进行。

## 本机证据与推导

| 证据ID | 已观察事实 | 设计推导 |
| --- | --- | --- |
| M01 | 地图会话中用户追问原负责区域仍未完成、分工过程不可见，并要求混乱时停下 | 每项承诺关联归属和下一步；子任务回传更新所属功能，整体图保留所有活跃及等待分支 |
| L01 | 作者承认安装层同时改写资源、Shader、HUD，认可素材进场后受多处覆盖影响 | 证据关联组件版本与消费组合；认可单项与组合验收分别记录，消费变化使对应组合待重验 |
| L02 | 教程/工作流研究被用于引用和局部技巧，实际成果仍被否决 | 研究交付要关联下一次制作样段及效果验证；重复同类否决形成方法复核事项 |
| L03 | 更换窗口、改用Three.js后，同类形体与构图问题仍存在；作者承认设计与质量判断能力落差 | 能力验证采用小组合样段、明确体验标准和投入上限；换工具/模型后的结果仍沿相同目标验收 |
| L04/F07 | 用户因交付失望及200多G存储负担停项，随后完成最小资源留存 | 成本展示优先复用现有用量、磁盘清单和工时观察；重复包、返工与成本阈值进入例外队列，清理沿独立授权 |
| T01→T02→T03 | 环境0.35有技术检查，角色加入后用户指出风格冲突，再暂停创作并质疑起始方向 | 里程碑采用真实角色/环境/镜头/动作组合；体验状态可以rejected或unknown，同时保存技术检查pass |
| F05 | 39项技术检查通过，0.20仍因材料、道路和动态被否决 | 技术、体验、采用三类结果独立记录，功能达到本轮验收需满足对应必选条件 |
| C01 | 用户询问共同话题；当时已有观看记录，但持续更新、内容理解和聊天使用闭环仍待方案 | 产品能力按用户行为定义，采集工具完成不会自动关闭“形成共同话题”目标 |
| C02 | 普通群消息图片未沿已确认要求进入模型历史；引用图路径可用 | 能力验收包含真实入口变体和组合场景；结果关联适用范围，局部通过保留其覆盖范围 |
| F01/F02/F03 | 赛博正式版v0.18.23，状态页同时含r25配置表与多条待处理项；产品目标包含陪伴与探索；工作目标闭环为待决定草案 | 全局快照按精确版本生成，旧事实进入历史；候选要求/待决定/后置分别保留原因与接续条件 |
| F06/F08 | 游戏已有质量问题、局部认可与玩法规划；部分计划明确保持提案状态 | 采用现有证据，提案保持候选身份；新管理器先整理映射，保全原决定和暂停状态 |

反例与判断边界：赛博r53/r54实际完成双审及采用，说明已有交付机制有效；游戏存档也保存了实际认可的法术与素材，说明局部成果有复用价值。以上材料支持“全局覆盖与体验收口需要加强”；所有旧事项是否遗忘、每个项目根因的相对权重，仍需逐项验证。设计据此显示未知和证据冲突，避免把推断写成完成事实。

## 外部一手资料

以下为2026-11-02检索摘要，短摘录用于原意核对。文档和仓库会更新，正式依赖版本在接入试验时锁定。

| ID/来源 | 原始经验或契约 | 本方案采用的推导 |
| --- | --- | --- |
| E01 [Anthropic长期任务harness](https://www.anthropic.com/research/effective-harnesses-for-long-running-agents) | 功能清单、逐项推进、Git/进展交接、真实功能验证；指出过早宣布完成和半成品交接问题 | 能力与验收清单贯穿会话；技术与整体使用分别给证据 |
| E02 [Anthropic长期应用开发harness](https://www.anthropic.com/research/harness-design-long-running-apps) | 规划/制作/评估分工，实际应用交互检查；作者记录评估者会淡化问题、遗漏深层交互，需调校判断 | 独立评审属于一道证据，体验判据及人类否决保留；循环有停止与方法复核条件 |
| E03 [Beads作者实践](https://steve-yegge.medium.com/beads-best-practices-2db636b9760c) | 先规划再导入epics/issues、明确依赖、控制工作集 | 同时维护完整索引与短任务上下文，按阻塞关系接续；旧版命令按当前文档核对 |
| E04 [Entire Hook架构](https://entire.io/blog/agent-hooks-the-integration-layer-between-entire-cli-and-your-agent) | 代理原生Hook映射统一生命周期，再关联Git检查点 | 观察适配器保持小而明确；工具结束记录活动事实，业务交付由独立动作登记 |
| E05 [Claude Code Hook reference](https://code.claude.com/docs/en/hooks) | 触发点、退出码、阻断及超时因事件而异；Windows失败行为有单独约定 | 执行器先做能力探测和失败路径试验，再声明约束覆盖；停止/中断沿用户控制处理 |
| E06 [Git hooks](https://git-scm.com/docs/githooks) | 部分本地提交Hook可通过--no-verify绕过 | 关键采用条件放到实际发布入口；本地Hook用于日常约束和记录 |
| E07 [Microsoft Event Sourcing](https://learn.microsoft.com/en-us/azure/architecture/patterns/event-sourcing) | 事件投影、并发、幂等、schema演进有成本；消费者通常至少一次处理 | 首版复用SQLite事务+追加历史+outbox；外部副作用去重，历史回放采用无副作用模式 |
| E08 [Beads](https://github.com/gastownhall/beads) / [BeadBoard](https://github.com/jordanhindo/beadboard) | CLI任务/依赖和图形工作台可复用；当前Beads为Dolt体系，BeadBoard来源链接已发生重定向 | 借鉴可见交付图和短CLI，不直接叠加第二套任务真相；若试用现成产品，先固定兼容组合 |
| E09 [Vibe Kanban](https://github.com/BloopAI/vibe-kanban) / [MCP接口](https://github.com/BloopAI/vibe-kanban/blob/main/docs/integrations/vibe-kanban-mcp-server.mdx) | GUI开发工作台、事项/关系/工作区管理 | 可作为执行观察/链接对象；用户现有窗口职责与新系统归属分别核对后接入 |
| E10 [React Flow](https://reactflow.dev/) / [XState](https://stately.ai/docs) | 可交互节点图、事件状态转换与guard机制 | UI采用React Flow；状态规则先沿现有Python服务维护唯一实现，XState作为建模参考 |
| E11 [ELAI作者仓库](https://github.com/DITlieD/ELAI-archive) | 作者将其标为harness研究，历史代码与声明需要重新验证 | 框架本身的维护成本进入试点判据，阶段交付以真实项目收益决定后续投入 |
| E12 [OpenAI Hook文档](https://learn.chatgpt.com/docs/hooks) / [插件接入](https://developers.openai.com/plugins/build/plugins) | session_id与cwd分别提供；支持的工具有写前事件，SessionEnd为advisory，插件Hook须先信任 | 会话级run绑定，A0验证目标版本和各事件失败行为；文档支持与本机生效分别记录 |

补充只读本机观察：Codex执行入口报告0.164.0-alpha.11.1，用户Hook文件存在SessionStart/UserPromptSubmit。原件./fixtures/sample-data

选型结论：优先扩展当前SQLite/CLI领域核，以React Flow提供GUI。理由是现有事实/授权/版本记录可沿原入口迁移，用户要求的全局覆盖、体验与采用语义仍需领域实现。Beads/BeadBoard、Vibe Kanban保留为对照和适配候选；在同一真实场景下若现成方案达到验收且成本更低，再经采用决定替换。尚未安装上述框架或改动其他项目。

## 2026-11-03 人类指定文章与本轮采用

[卡兹克：折腾了整整1年，毫无保留地分享一下我这套Agent自动化系统。](https://mp.weixin.qq.com/s/2R9xtPdgYr3kF6L-LGr8aA)，发布于2026-11-02。经浏览器完整读取正文。文章强调事件统一接入、按规则路由、同对象去重、决策集中反馈、决定留存和发布后核实。作者的模型、成本与产能为其自述，采用判断依据本机实际机制与验证。

本机已有事务账本、运行绑定、受管Hook、历史来源、候选验收和GUI/CLI同源入口。当前首页把历史交付排在开放事项之前，等待/暂停合并统计；受管接续上下文已有run、状态、下一步，原始要求与验收可一并复用。overview-r1据此先提供全局阅读与接续摘要，并补齐原受管上下文。自动唤醒按原负责人、事件去重、运行代次与暂停恢复条件评估后接入，方向见design.md第7节。
