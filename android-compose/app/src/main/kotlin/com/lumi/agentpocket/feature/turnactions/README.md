# 轮次详情与操作

[TurnInspectorPolicy.kt](TurnInspectorPolicy.kt) 依据消息、联机状态与平台能力给出操作。[NativeTurnInspector.kt](NativeTurnInspector.kt) 持有共用详情内容和动作入口，玻璃与手账负责绘制。[TurnActionClient.kt](TurnActionClient.kt) 获取原生轮次动作快照。[TurnActionController.kt](TurnActionController.kt) 处理加载、重试、确认和提交标识。[TurnActionMenu.kt](TurnActionMenu.kt) 展示禁用原因、多个候选输入、文件还原和回滚确认。

[TurnInspectorSelection.kt](TurnInspectorSelection.kt) 按会话和投递标识在当前消息中定位详情。队列项改写或消失后，入口跟随最新投递事实。

[SessionTurnOperations.kt](SessionTurnOperations.kt) 按网关连接、凭据、账户与会话隔离已提交操作。退出再进入时保留原编号及只读回查入口，页面状态重新建立。

原生操作查询遇到网关 `OPERATION_NOT_FOUND` 时，宿主同时检查写请求是否已结束、是否曾被登记、每次尝试能否证明未转发，以及 24 小时查询窗口。满足条件且旧授权已失效时，恢复可写后允许使用者重新选择并确认。其余未决操作继续按原编号查询。

[TurnActionAnchor.kt](TurnActionAnchor.kt) 定义宿主和网关间的轮次定位键。原生 `turnId` 定位一轮，`messageId` 标识用户选中的那条输入。两者与快照的并发校验值 `expectedTurnId` 分别保留。

点击 (Tap) 消息打开双皮共用详情。已知原生轮次先按 `turnId` 读动作，同轮多个输入时按服务端候选点选一项，再读并提交 `turnId` 与候选 `messageId`。候选名称使用当前会话可见的同轮文本，缺正文时使用输入序号和编号。查找及消歧由动作接口处理。无原生键的已知用户消息沿用精确 `messageId`，会话顶栏沿用末轮语义。

同路由验证网关 .176 后才开放原生轮次写入。提交前按原定位键重新核对动作能力、原输入、原消息归属、并发校验值和服务端文件预览。快照缓存跟随会话操作状态，按会话与完整定位键索引。重挂载后缓存用于显示，最新读取才能授予菜单操作。

通用 POST 从原确认传递实时授权至已核验路由，在连接和获取输出流后再次核对。会话退出、进入代次变化或授权撤回会废弃原确认。已登记的原操作编号仍可回查，发送明确被拦且网关查无时可以重新选择。双皮端到端回归入口为 [GuardedTurnActionInteractionTest.kt](../../../../../../../androidTest/kotlin/com/lumi/agentpocket/GuardedTurnActionInteractionTest.kt)。

原生操作状态、失败原因和确认文案由 Android 资源提供。[默认文案](../../../../../../res/values/strings_remote_turn.xml) · [简体中文](../../../../../../res/values-zh/strings_remote_turn.xml)

通用轮次快照保留宿主发布的授权修订。末轮菜单、原生轮次和原输入选择在同一修订下核对动作与文件预览。短暂撤权后即使恢复成相同的可写值，旧快照仍需重新确认。
