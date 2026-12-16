# 聊天信息流契约测试

- [StreamHostFloorTest.kt](StreamHostFloorTest.kt) 覆盖确认与投递底线、审批及回执在冻结窗口可见。
- [StreamPlatformActionTest.kt](StreamPlatformActionTest.kt) 覆盖原生能力注册、动作路由和确认恢复。
- [StreamRowPresentationTest.kt](StreamRowPresentationTest.kt) 覆盖消息形态、节奏和无障碍降级。
- [StreamViewportBehaviorTest.kt](StreamViewportBehaviorTest.kt) 覆盖冻结、跟随、定位、融合和布局间距。
- [StreamViewportPrewarmSchedulerTest.kt](StreamViewportPrewarmSchedulerTest.kt) 覆盖视口外消息块空闲预热调度与取消策略。
- [StreamPlatformPhaseTest.kt](StreamPlatformPhaseTest.kt) 核对原生阶段别名、正式回答、跨轮归属、目录、阅读冻结及已有消息适配器的语义回退。
- [TurnProcessChildReaderTest.kt](TurnProcessChildReaderTest.kt) 核对折叠过程中的原文链接取自所属消息与工作区。
- [AiStudioTurnConfirmationTest.kt](AiStudioTurnConfirmationTest.kt) 验证 AI Studio 编辑和删除绑定原消息、当前角色与动作权，旧确认失效后发送次数为零。
- [TurnToolTraceTest.kt](TurnToolTraceTest.kt) 用原始工具响应区分完整、部分、尚无记录与读取失败，核对会话和消息隔离的缓存。
- [SessionTurnOperationStoreTest.kt](SessionTurnOperationStoreTest.kt) 覆盖连接与账户隔离、多页面重叠、会话退出重进和旧确认的只读恢复。
- [LegacyApprovalTurnTest.kt](LegacyApprovalTurnTest.kt) 用旧历史分页核对带正文的审批终答、单独通知、下一条问题和冻结读位。
- [StreamSemanticFreezeTest.kt](StreamSemanticFreezeTest.kt) 覆盖原生阶段、平台思考和状态变化在历史读位下的合并与尾行提示。
- [TurnWritePublicationTest.kt](TurnWritePublicationTest.kt) 核对状态发布和条件更新、恢复旧快照、可变网关模型及纯外观更新时的授权修订。
- [NativeTurnPublicationTest.kt](NativeTurnPublicationTest.kt) 覆盖原生轮次动作状态发布与修订校验。
- [TestRemoteTurnExtension.kt](TestRemoteTurnExtension.kt) 提供 JVM 契约测试专用的伪远程轮次动作扩展（实现 `ChatPlatformExtension` 与 `ExtensionRemoteTurnPolicy`），用于验证动作路由、目标身份核验与回执语义。
