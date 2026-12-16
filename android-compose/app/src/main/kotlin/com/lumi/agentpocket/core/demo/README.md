# `core/demo/` — 离线演示数据包加载器

承载离线体验模式下的静态演示数据包读取、解析映射、遥测投影与展示数据供给。

| 成员 | 说明 |
| --- | --- |
| `OfflineDemoPackRepository.kt` | 离线数据包缓存、语言解析、资产加载与统一对外门面 |
| `OfflineDemoArchivedStore.kt` | 离线体验模式已归档会话内存态存储、搜索筛选、一键恢复与重置 |
| `OfflineDemoSessionParser.kt` | 演示会话、子代理、目标、运行进度、队列与待处理卡片解析 |
| `OfflineDemoWorkbenchFixtures.kt` | 账号配额、消息流、工具明细、Diff/Markdown 阅读、模型/权限、搜索与模拟回复 |
| `OfflineDemoTelemetryProjections.kt` | 上下文快照、会话遥测、轮次用量、热力图与用量总结投影 |
| `OfflineDemoShowcaseData.kt` | 双语离线展示数据（工程中枢、斜杠命令目录、工作区与指标摘要） |
