# `feature/progress/` — 运行进度、工具时间线、目标卡与子代理检视

承载实时运行进度、露米执行进度、工具活动时间线、目标模式徽标/检视器与子代理关系树。

| 成员 | 说明 |
| --- | --- |
| `GoalInspectorActiveSections.kt` | 目标检视器运行态区块（目标卡、焦点与步骤进度、子代理列表与耗时徽标） |
| `GoalInspectorIdleSections.kt` | 目标检视器空闲态与往期区块（内联 `/goal` 发起卡、折叠/完整往期目标卡与复用列表） |
| `GoalInspectorModels.kt` | 目标检视器指令解析、往期目标合并、时间格式化与双皮肤视觉令牌 |
| `GoalInspectorSheet.kt` | 目标检视器宿主入口、面板壳体、页头、底栏与快速滚动条 |
| `GoalTaskStatusCard.kt` | 领域组件/逻辑 |
| `GoalTopStatusBadge.kt` | 领域组件/逻辑 |
| `LumiRunProgress.kt` | 领域组件/逻辑 |
| `ProgressToolTimeline.kt` | 工具活动时间线入口、LazyColumn 时间线发射器与行容器 |
| `ProgressToolTimelineDetail.kt` | 工具活动行头、详情内容、子项 Diff 入口与文案格式化 |
| `ProgressToolTimelineModels.kt` | 工具时间线状态解析、分组模型、去重副标题与详情加载器 |
| `ProgressToolTimelineRows.kt` | 工具时间线步骤节点、竖轨、分组摘要与卡片头部组件 |
| `RunChangesCapsule.kt` | 领域组件/逻辑 |
| `RunProgressActivityPreview.kt` | 领域组件/逻辑 |
| `RunProgressContent.kt` | 领域组件/逻辑 |
| `RunProgressDetailSheet.kt` | 领域组件/逻辑 |
| `RunProgressModels.kt` | 领域组件/逻辑 |
| `SubagentInspectorCards.kt` | 子代理检视器列表头、筛选搜索栏、任务卡片与骨架屏 |
| `SubagentInspectorDetail.kt` | 子代理只读详情头部、结论卡、任务简报卡、过程步骤与底栏 |
| `SubagentInspectorModels.kt` | 子代理检视器清洗/格式化辅助、LRU 缓存、底栏规格与父计数信号 |
| `SubagentInspectorSheet.kt` | 子代理检视器入口面板与模型门面 |
| `SubagentRatioText.kt` | 领域组件/逻辑 |
| `ToolActivityDetail.kt` | 领域组件/逻辑 |
| `WorkbenchRunProgress.kt` | 领域组件/逻辑 |
