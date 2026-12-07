# `feature/groups/` — 会话分组卡组与主机配对

承载首页会话分组卡组（Deck）、分组管理与智能整理弹层、多主机切换与配对引导。

| 成员 | 说明 |
| --- | --- |
| `GroupManagementSheets.kt` | 分组新建/编辑、成员移动、归档与智能整理弹层 |
| `GroupsHome.kt` | 分组与主机状态的宿主包装层，同步 `LocalSessionDeck` 与 `LocalGroupMove` |
| `HostConnectionDialog.kt` | 挂载配对导入回调的主机连接设置弹窗包装器 |
| `MastheadIdentityWithHost.kt` | 首页顶栏品牌区与内联主机切换入口 |
| `PairHostSheet.kt` | 主机配对 URI 解析与配对保存底栏 |
| `SessionDeck.kt` | 首页分组卡组入口、`DeckActions` 状态持有者、派生快照与单卡滚动外壳 |
| `SessionDeckChrome.kt` | 卡组 Canvas 图标（`DeckSparkleIcon`/`DeckExpandIcon`）、顶底栏与全屏底栏 |
| `SessionDeckFolioSection.kt` | 可折叠分组 Folio 卡片（领队优先排序、待机折叠与行内操作） |
| `SessionDeckSections.kt` | 分组卡组主体编排（活跃/置顶速览、人工分组、AI 后台抽屉与未分组收件箱） |
| `SessionDeckSessionRow.kt` | 分组内单条会话行（角色图标、运行态圆点、树状缩进与手账侧边条） |
| `SessionGroups.kt` | 分组目录数据模型（`SessionGroup`/`DeckMember`/`GroupDirectory`）与网关 API |
