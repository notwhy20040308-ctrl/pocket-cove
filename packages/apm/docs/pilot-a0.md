# A0 隔离入口试点

版本：a0.2，2026-11-02。设计基线：r2.0 / c14f0e92de6645ac1dd3b155705be778ecea2511；原生联动冻结实现61b256f993e9b3b8910256d7442e7669e1bd9da6。

## 采用依据与范围

2026-11-02示例助手经示例项目委派选择A0。两条原人类消息已通过只读SQLite查询核对：

- `chat:100001:900001`，2026-11-01T18:03:30Z，发送者operator-1、入站：`[face]你在定时任务中，就全责代替我来表态吧，如果遇到了需要我选择的问题时。我相信你`。
- `chat:100001:900001`，2026-11-01T18:04:10Z，同一发送者与会话：`嗯，先不删除，付费测试随意了`。

原件入口：./workspace/sampleapp/var/platforms/qq/history.sqlite，history.event_id对应上述ID；查询使用mode=ro。前序原文chat:100001:900001明确对象为本项目夜间跟进；相关五条入站消息与来源指纹保存在./fixtures/sample-data

本轮写域为.，隔离数据与探针为./fixtures/sample-data

## 里程碑与验证

1. 固定本机执行器版本、Hook定义和脚本指纹，探测实际事件、session_id及前置拒绝。最多三次有模型请求的CLI探针，按次保存退出状态、用量和用时；费用以平台实际返回为准。
2. 在独立数据库接通一个change的领取、会话绑定、事实记录、提交及恢复；共享工作目录双会话和重复事件由独立行为判据验证。
3. 对照A0验收表报告已观察能力与仍需测试的入口，再决定A1真实功能GUI/CLI试点。

原生Hook按[官方定义](https://learn.chatgpt.com/docs/hooks)加载与信任。第2、3次隔离自动化使用已审阅源码的单次`--dangerously-bypass-hook-trust`入口，保存脚本与Hook定义指纹，信任参数随该次进程结束；全局信任配置保持原状。此验证与桌面既有窗口的信任状态分别记录。

## 当前状态

阶段为A0真实入口验收：G01受管CLI首段通过；人类06:55批准后已登记trial-1精确9项信任，3/3原生生成补验完成。压缩后同run、业务状态/最新进度上下文与实际中断归属通过；PreCompact/PostCompact两条观察沿既有命令显式恢复，当前待关联0；两轮干净独评完成，阶段验收通过。人类07:09批准阶段验收后继续一个真实功能GUI/CLI隔离闭环，正式生产部署沿后续明确决定。三轮实现独审提出10项问题；末轮R03/R04修复按原场景复核，50项检查与36次演示子进程通过。处置见[修订记录](review-resolution.md)。0.2.0原型继续提供原有CLI；新增`python -m apm.runtime --root <隔离目录>`采用独立schema 201/APM2数据库，提供init/apply/overview/show/events/replay。首候选schema 200保存在冻结源码与旧演示中；修订版演示建立新根目录。`apm.runtime_hook`提供原生事件适配、会话目录映射、apply_patch前置检查和观察事件spool。 2026-11-05对实际采用覆盖重核：上述完成范围为隔离入口；当前SampleApp使用CLI登记业务卡，项目Hook仍位于trial-1/workspace，真实聊天cwd与业务write_root及provider/instance需明确接线。主账本35run中只有1个隔离run有原生观察，业务卡已记.32而项目历史仍.25。现有工具观察、spool与history-sync各自可复用；自动事实投影、交付收口、发布回执消费及负责人路由的固定输入见./fixtures/sample-data

| 验证对象 | 当前证据与结论 |
| --- | --- |
| 原生CLI生命周期和拒绝 | codex-cli 0.164.0-alpha.11.1，第3次收到SessionStart/UserPromptSubmit/PreToolUse/Stop/SessionEnd；apply_patch被Hook明确拒绝，目标文件保持缺席。原件native/attempt-3/result.json、hooks/*.json及stderr.log |
| 加载与信任条件 | 第1次命令行inline配置与ignore-user-config组合、第2次项目配置与ignore-user-config组合均观察到0回调；第3次受信任Git项目、本地配置、正常加载用户配置和单次已审阅信任组合成功。多项条件同时变化，具体最小必要条件保留待分离验证 |
| 首轮执行器策略拒绝 | 第1次命令行命令被执行器policy拒绝，Hook回调0；该结果归入执行器策略，Hook拦截依据为第3次明确的PreToolUse拒绝 |
| 会话与变更绑定 | A0每个change采用单一工作领取，start检查CAS和active_run归属；两个独立change可在同一目录由不同会话推进。补丁检查同时核对当前业务阶段。暂停保存恢复阶段；新的恢复原件通过authorize_resume按当前pause_generation与CAS登记，再按该记录resume |
| 观察与恢复 | 执行前固定tool/turn→run/generation；CLI和Hook共享会话缓存更新。观察在选择在线/离线投递前固定不可变信封，原件保存observations，故障诊断另存delivery-diagnostics。数据库实际写锁及短暂不可用经重放恢复，重复原payload去重。首次绑定失败的观察经replay进入overview的待关联队列，可用correlate_observation明确关联，保持当时业务状态 |
| 原生与适配器覆盖 | 首段原生领域联动2/2通过：原生SessionStart自动绑定、实际补丁写入及PostToolUse/Stop/SessionEnd；外层控制器记录进展与提交后保持waiting；另一原生会话经隔离暂停后补丁被领域paused检查拒绝。共享目录的两个真实session分别绑定自己的change/run。真实压缩/中断与既有桌面窗口继续按实际入口验收 |
| 工具写域 | 当前适配器约束apply_patch的绑定、generation、暂停及补丁路径；Bash/MCP等其他路径沿宿主策略运行。回调异常可能由宿主继续执行，重要采用入口的独立门禁在后续阶段接入 |
| 项目可见性 | [能力索引草案](a0-capability-index.json)保存4个已知项目与研究入口，整体覆盖分母待B阶段按来源盘点；游戏项目沿原归档/暂停状态 |

运行`python examples/a0_demo.py`会生成一个保留全部输入输出的独立演示。最近运行索引为./fixtures/sample-data

authorize_resume接收原人类记录的ref、evidence_ref、核验者和当前暂停关联；原件核验由获授权的来源导入方承担。当前A0的本机CLI采用同用户可信调用方模型，平台来源身份鉴别与正式采用门禁沿后续接入验收。纯会话生命周期保存为会话观察；具备执行前映射的工具结果归入原run，归属信息不足的结果保留待关联。

生命周期去重：有来源event_id时按该ID识别，同ID异正文保存冲突；工具按session/turn/tool_use_id识别。原生生命周期以session、turn、事件种类和完整payload指纹识别，同来源重投复用首个信封，同turn异正文独立保留。缺少原生事件ID且正文完全相同的生命周期观察按相同内容合并；会话接续仍读取实时业务状态。该规则用于观察去重，真实任务推进继续由领域命令记录。

三次原生CLI探针用时合计35.72秒，返回用量合计input_tokens=107162、cached_input_tokens=81280、output_tokens=223。执行器返回用量，金额字段待平台账单核对；按次结果保存在native/attempt-1至attempt-3/result.json。探针次数上限3已达到，后续真实功能验证按独立阶段记录投入。

下一步：等待主人醒来决定独立配置根的正规认证方式，再恢复管理Hook联动验收。A1表格总览/最小阶段图及AI管理CLI真实功能任务保持待决定。当前桌面既有窗口接入方式沿各自采用决定。

G01首段采用本机已验证的Codex CLI、隔离受信任Git目录与冻结领域适配器，新阶段预算2次CLI模型调用、单次110秒、每次一次补丁尝试，失败保留现场。场景为允许写入并记录PostToolUse/提交，以及会话建立后由隔离控制器暂停再拒绝写入；两个会话共享目录，各绑定自己的change。沿原QQ代理选择和付费测试授权执行，产物集中在./fixtures/sample-data

首段结果与当前投影：./fixtures/sample-data

## 真实压缩与中断接续

2026-11-02示例助手沿已核对的原人类夜间代选授权选择：“先补齐真实压缩/中断验收，再决定进入GUI与AI管理CLI真实功能闭环”。委派来源会话01a17806-6031-73f2-993d-7fe5cf6ac6e4。本轮沿现有试点接续，GUI阶段在本轮结果后决定。

隔离目录./fixtures/sample-data

结果：4次生成操作按预算执行。真实压缩产生contextCompaction完成项，耗时3.723秒；同一会话随后正确回传原标识。流式输出后真实turn/interrupt成功，客户端请求至interrupted通知约1.83毫秒，随后2秒自动新回合数0。隔离项目9项Hook显示enabled/untrusted，项目Hook执行通知和载荷0，领域run数0；该入口当前标记“执行器已验、项目管理Hook待接入”。全局hooks.json首尾SHA一致。覆盖卡点见./fixtures/sample-data

前一轮trust-review.json列出9项精确定义、宿主哈希与冻结代码，提议登记隔离项目的持久Hook信任后补验联动。该提案本轮由示例助手拒绝，原件保留作历史。旁路观测到原全局资产Hook引用脚本缺失并返回exit 1，按本轮范围保留原定义、归原维护入口处理。

示例助手随后允许官方独立配置/配置根的受限方案，要求凭据不复制、不规避权限、保留原配置与资产Hook、合成输入、执行前校验冻结代码，最多3次生成测试；前置条件不满足时停止等待主人醒来。

已建立独立CODEX_HOME并采用官方keyring模式作一次实际login status认证检查，返回Not logged in/exit 1，耗时0.075秒；独立根auth.json不存在。原正常入口login status为Logged in using ChatGPT。当前独立根未识别到既有认证，生成前置条件未满足；本轮在此停止，生成测试0/3，凭据复制/链接0，自动后续启动0。原用户config.toml及hooks.json首尾SHA一致。Hook联动明确标为阻塞，GUI继续待决定。报告./fixtures/sample-data


## 人类批准后的精确信任与3次联动补验

人类原批准chat:100001:900001已从原QQ历史只读核验。原生config/batchWrite用expectedVersion CAS增加trial-1冻结9项trusted_hash，保留原2项及全部其余配置语义；文本新增29行、删除0行。新进程读回9项trusted/enabled，定义及33项冻结源码指纹保持。批准原件、config.before.toml、config.diff、原生写回执与读回集中./fixtures/sample-data

本轮seed 5.323秒、真实压缩10.208秒、活跃生成中断6.116秒；中断请求至interrupted 0.361823秒，随后2秒新回合0。压缩后SessionStart实际注入同run和最新进度，Interrupt按原prompt回合归属同run。原生项目完成回调8条，SessionEnd另有原件与落账。独立压缩回合没有UserPromptSubmit映射，PreCompact/PostCompact进入两条needs_correlation；这两条卡点与原件保留，当前已按同session唯一run和原生compact请求显式恢复，原件及旧待办事件保留，第二轮独评通过。3/3操作用尽，追加生成重试0；用量快照与费用待账单状态保存在usage.json。原全局Hook定义保持。

07:09原人类chat:100001:900001已核验，接续范围与原文见a0/gui-cli-1/authorization.json；本阶段证据与独评确认后进入已评审方案的单一真实功能GUI/CLI隔离闭环。


## A1 单一真实功能GUI/CLI接续

人类07:09授权已核验，本阶段在A0独立复验通过后进入实施。真实事项为本管理器的“单一功能GUI/AI CLI同源管理”：采用同一schema201账本，复用既有run/候选/事件/返工与恢复命令；新增验收记录与交付命令，当前源码扩展保持原冻结Hook链原件。GUI采用已评审React/TypeScript+React Flow，本机服务FastAPI/Uvicorn；CLI通过同一服务写入。隔离服务/验收数据集中./fixtures/sample-data

A1当前候选已实现：FastAPI同源服务、React Flow阶段图、负责人/下一步、固定候选/逐项验收、实际事件及业务CLI。59项检查与构建通过；CLI首候选提交在GUI自动可见，实机连线问题经GUI打回、CLI重新领取后修复，原候选保留。服务重启前后完整概览与游标一致；本轮实际功能gui-cli-lifecycle已完成独立评审、三条验收登记及GUI交付；当前done/revision12/candidate2，旧候选保留，交付后重启GUI/CLI与完整31事件逐字段一致。当前服务http://127.0.0.1:8766，启动入口OPEN.cmd，证据./fixtures/sample-data

A1独立验收阻断发现0；独立夹具验证同源读写、真实返工、候选/证据/验收缺项拒绝与交付后重启。作者按原真实实例完成收尾，最终候选及全部证据可读且SHA一致，SQLite integrity_check=ok。固定实现5d989ef011bb380d323bfbd35deb6efc5dd4362c，交付候选68fea5e748b034547950bf4102ad7c63f705ab508ea5a9e7da5f6711fdc9e1f0。独立报告与最终回读见a0/gui-cli-1/review/output/report.md、delivery-readback.json。A0旧冻结33项与原用户全局Hook保持，9项信任及其余配置读回符合原精确差异。GUI阶段追加原生生成0。
