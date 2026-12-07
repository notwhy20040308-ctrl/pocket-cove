# `feature/hub/` — 工程中枢与待办看板

承载 APM 工程中枢（工单/版本/任务总览）、全局变更流及 `backlog/` 待办看板。

| 成员 | 说明 |
| --- | --- |
| `BacklogController.kt` | 领域组件/逻辑 |
| `BacklogModels.kt` | 领域组件/逻辑 |
| `GlobalChangeEntries.kt` | 领域组件/逻辑 |
| `HubBatchesSection.kt` | 领域组件/逻辑 |
| `HubCommonComponents.kt` | 领域组件/逻辑 |
| `HubComposerPrimitives.kt` | 领域组件/逻辑 |
| `HubCoordinatorPickerSheet.kt` | 领域组件/逻辑 |
| `HubDetailCards.kt` | 领域组件/逻辑 |
| `HubEditorForm.kt` | 领域组件/逻辑 |
| `HubIdeaPool.kt` | 领域组件/逻辑 |
| `HubIdeasSection.kt` | 领域组件/逻辑 |
| `HubIssueEditorSheets.kt` | 领域组件/逻辑 |
| `HubIssuesSection.kt` | 领域组件/逻辑 |
| `HubMissionMembers.kt` | 领域组件/逻辑 |
| `HubMissionsSection.kt` | 领域组件/逻辑 |
| `HubOverviewCache.kt` | 领域组件/逻辑 |
| `HubOverviewSection.kt` | 领域组件/逻辑 |
| `ProjectHubDialogs.kt` | 工程中枢二级弹窗、编辑器与统筹选择器挂载层 |
| `ProjectHubHeaderAndTabs.kt` | 工程中枢顶栏导航、创建菜单与四页签内容路由 |
| `ProjectHubSheet.kt` | 工程中枢主壳层、保活浮层入口与返回栈定义 |
| `ProjectHubSheetChrome.kt` | 工程中枢窗内抽屉嵌套滚动手势与手账/玻璃外壳 |
| `ProjectHubState.kt` | 工程中枢页签枚举、访问快照存储与弹层状态模型 |
| `backlog/` | 工程待办筛选、列表与详情编辑组件 |
