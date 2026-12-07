# `feature/telemetry/` — 会话遥测、轮次用量、额度上下文与 28 天热图

承载会话遥测总览、轮次消耗明细、上下文窗口配额弹层、28 天用量热图及 `queries/` 持久化/分页查询层。

| 成员 | 说明 |
| --- | --- |
| `CurrentWindowRoundBreakdown.kt` | 领域组件/逻辑 |
| `RoundContext2DBar.kt` | 领域组件/逻辑 |
| `SessionRoundUsageAgents.kt` | 轮次用量代理范围切换、子代理选择列表与空态/加载提示 |
| `SessionRoundUsageBreakdown.kt` | 当前窗口堆叠总览卡、轮次条目整理与快滑预览索引 |
| `SessionRoundUsageCards.kt` | 单轮消耗展开卡片与明细项展示 |
| `SessionRoundUsageTab.kt` | 轮次用量标签页主入口、列表宿主与滚动状态管理 |
| `SessionRoundUsageWindowCards.kt` | 窗口基线卡、未归因缓冲卡、归档折叠条与压缩轮次分隔 |
| `SessionTelemetryCallRow.kt` | 领域组件/逻辑 |
| `SessionTelemetryCallsTab.kt` | 领域组件/逻辑 |
| `SessionTelemetryContextTab.kt` | 领域组件/逻辑 |
| `SessionTelemetryFixtures.kt` | 遥测分页合并与演示 Fixture 构造器 |
| `SessionTelemetryFormatting.kt` | 遥测指标分级、费用/耗时/速率格式化与模型路由徽章 |
| `SessionTelemetryModels.kt` | 会话遥测领域模型与统一对外门面 |
| `SessionTelemetryOverviewTab.kt` | 领域组件/逻辑 |
| `SessionTelemetryParsers.kt` | 遥测纯 Map/JSON 解析器与子代理身份识别 |
| `SessionTelemetrySharedWidgets.kt` | 领域组件/逻辑 |
| `SessionTelemetryTokenUsageCard.kt` | 领域组件/逻辑 |
| `TelemetryCallRange.kt` | 领域组件/逻辑 |
| `TelemetryCallsControls.kt` | 领域组件/逻辑 |
| `UsageHeatmapModels.kt` | 领域组件/逻辑 |
| `UsageHeatmapSheet.kt` | 领域组件/逻辑 |
| `WorkbenchQuotaContextHeader.kt` | 会话状态弹层顶栏、环境与告警徽章条、元数据折条及路由判重逻辑 |
| `WorkbenchQuotaContextModelCard.kt` | 模型与思考强度选择卡片（分组配置、标准选项与保存应用栏） |
| `WorkbenchQuotaContextSheet.kt` | 会话状态与快捷模型切换弹层主入口、页签宿主与权限弹层调度 |
| `WorkbenchQuotaContextTabs.kt` | 遥测页签配置构建、上下文构成/轮次用量容器与概览主体内容 |
| `queries/` | 轮次分页、遥测磁盘缓存与用量查询辅助模块 |
