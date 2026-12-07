# `feature/directory/` — 首页目录、会话列表与平台额度卡

承载首页工作台（玻璃/手账共用目录与搜索入口）、会话目录控制器、平台分组筛选、额度圆环与新建会话入口。

| 成员 | 说明 |
| --- | --- |
| `AdaptivePollingPolicy.kt` | 领域组件/逻辑 |
| `CodexCreateSessionPolicyModels.kt` | 领域组件/逻辑 |
| `CreateSessionDialog.kt` | 领域组件/逻辑 |
| `GlassHomeSearchAndPaging.kt` | 领域组件/逻辑 |
| `HomeAccountQuotaPanel.kt` | 领域组件/逻辑 |
| `HomeDirectoryPack.kt` | 将宿主的目录投影接到首页、搜索与结果槽位，玻璃与手账共用搜索入口 |
| `HomeDirectoryWidgets.kt` | 领域组件/逻辑 |
| `HomePlatformQuotaCards.kt` | 平台额度双环/单环视觉卡片 |
| `HomePositionMemory.kt` | 领域组件/逻辑 |
| `HomeRecentSessionsCard.kt` | 领域组件/逻辑 |
| `HomeRunningSpotlightCard.kt` | 领域组件/逻辑 |
| `HomeSessionList.kt` | 领域组件/逻辑 |
| `HomeSessionsTabsModel.kt` | 领域组件/逻辑 |
| `HomeUiLayoutMountProof.kt` | 领域组件/逻辑 |
| `ListFastScroller.kt` | 领域组件/逻辑 |
| `PlatformWorkbenchScreen.kt` | 工作台首页主屏与滚动锚点编排 |
| `ProjectClassification.kt` | 领域组件/逻辑 |
| `ProjectSessionMenu.kt` | 领域组件/逻辑 |
| `SessionCapabilities.kt` | 领域组件/逻辑 |
| `SessionDirectorySearchAndPaging.kt` | 领域组件/逻辑 |
| `SessionDisplayFormatters.kt` | 领域组件/逻辑 |
| `SessionDisplayStatus.kt` | 领域组件/逻辑 |
| `SessionPinMenu.kt` | 领域组件/逻辑 |
| `WorkbenchDirectoryAccounts.kt` | 账号额度同步、候选会话上下文遥测与时间线变更/计划解析 |
| `WorkbenchDirectoryCards.kt` | 会话条目卡片与状态徽章 |
| `WorkbenchDirectoryController.kt` | 会话目录、项目分组、账号额度与离线演示主门面及连接生命周期 |
| `WorkbenchDirectoryMutations.kt` | 工作区拉取、项目归属变更、置顶读写合并、归档与重命名 |
| `WorkbenchDirectoryProjections.kt` | 目录缓存、解析查找、远程搜索、夹具与离线演示状态投影 |
| `WorkbenchDirectoryRefresh.kt` | 目录轮询刷新、ETag 条件读取、代际并发保护与渐进分页 |
| `WorkbenchFixtures.kt` | 领域组件/逻辑 |
| `WorkbenchHomeHeader.kt` | 领域组件/逻辑 |
| `WorkbenchModelParsers.kt` | 领域组件/逻辑 |
| `WorkbenchModels.kt` | 领域组件/逻辑 |
| `WorkbenchSessionDirectory.kt` | 领域组件/逻辑 |
| `WorkbenchSubroutes.kt` | 领域组件/逻辑 |
