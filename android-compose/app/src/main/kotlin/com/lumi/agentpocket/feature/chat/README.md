# `feature/chat/` — 会话收发、历史对账、消息交互与辅助控制

承载对话主链全部交互逻辑，按职责下设 `history/`、`send/`、`chrome/`、`slash/`、`auxiliary/` 子目录。

| 成员 | 说明 |
| --- | --- |
| `AgentPresenceIndicator.kt` | 领域组件/逻辑 |
| `AttachmentController.kt` | 领域组件/逻辑 |
| `AttachmentDedupCache.kt` | 领域组件/逻辑 |
| [AuxiliaryContent.kt](AuxiliaryContent.kt) | 让检查器、提纲和阅读器在弹层与侧栏间沿用同一份正文。 |
| `AttachmentPreview.kt` | 领域组件/逻辑 |
| `ChatInChatSearchBar.kt` | 领域组件/逻辑 |
| `ChatMessageSearchModels.kt` | 领域组件/逻辑 |
| `CollapsedCommentaryLabel.kt` | 领域组件/逻辑 |
| `CollapsibleUserMessage.kt` | 领域组件/逻辑 |
| `HierarchicalOutline.kt` | 领域组件/逻辑 |
| `HistoryWalk.kt` | 领域组件/逻辑 |
| `ImmersiveChromeTuck.kt` | 领域组件/逻辑 |
| `MessageReconcile.kt` | 领域组件/逻辑 |
| `MessageSideTuck.kt` | 领域组件/逻辑 |
| `ModelThoughtsCard.kt` | 领域组件/逻辑 |
| `NativeChatScreen.kt` | 领域组件/逻辑 |
| `QuestionAnswerHistoryCard.kt` | 领域组件/逻辑 |
| `QuestionAnswerHistoryModels.kt` | 领域组件/逻辑 |
| `QuestionAnswerHistoryPaperSurface.kt` | 领域组件/逻辑 |
| `QueuedOperationsCards.kt` | 排队托盘紧凑条目行、操作按钮条与全屏展开图标 |
| `QueuedOperationsFullSheet.kt` | 排队消息全屏管理弹层、批量取消确认条与完整条目卡片 |
| `QueuedOperationsLogic.kt` | 排队消息数据模型、操作能力解析与本地/服务端列表对账 |
| `QueuedOperationsTray.kt` | 贴底排队消息托盘入口壳层与全屏弹层转发 |
| `QuoteJumpResolver.kt` | 领域组件/逻辑 |
| `RestoreChatReading.kt` | 领域组件/逻辑 |
| `ReverseStreamExpandEngine.kt` | 领域组件/逻辑 |
| `RichTagParser.kt` | 领域组件/逻辑 |
| `SendModeLiquidPhysics.kt` | 领域组件/逻辑 |
| `SessionHistoryController.kt` | 领域组件/逻辑 |
| `SessionInfoSheet.kt` | 领域组件/逻辑 |
| `SessionReferenceBody.kt` | 领域组件/逻辑 |
| `SessionScheduledTasks.kt` | 会话定时任务只读模型与解析（ISS-327） |
| `SessionScheduledTasksCard.kt` | 双皮肤会话定时任务状态卡（ISS-327） |
| `SessionSendController.kt` | 领域组件/逻辑 |
| `StickyThoughtsOverlay.kt` | 领域组件/逻辑 |
| `StreamingRenderPacer.kt` | 领域组件/逻辑 |
| `TaggedBlockCards.kt` | 领域组件/逻辑 |
| `TurnHierarchy.kt` | 领域组件/逻辑 |
| `TurnSheetChrome.kt` | 领域组件/逻辑 |
| `WorkbenchChatChrome.kt` | 领域组件/逻辑 |
| `WorkbenchDraftEditorSheet.kt` | 领域组件/逻辑 |
| `XmlTagRuleRow.kt` | 领域组件/逻辑 |
| `XmlTagRulesSheet.kt` | 领域组件/逻辑 |
| `auxiliary/` | 会话模型设置状态机与辅助查询控制器 |
| `chrome/` | 会话顶栏、边缘握把与通用外壳 |
| `history/` | 历史分页、冷启动缓存、SSE 流事件处理与待发对账 |
| `send/` | 发信状态机、即时/排队回执与冲突处理 |
| `slash/` | 斜杠命令目录、搜索与快捷插入 |

[ChatScreenController.kt](ChatScreenController.kt) 将当前会话和宿主动作装成两套页面消费的状态。[NativeChatSheets.kt](NativeChatSheets.kt) 显示输入、权限与会话弹层。[StreamRowPresentation.kt](StreamRowPresentation.kt) 将主题偏好转成行内排版。[StreamingMessageBody.kt](StreamingMessageBody.kt) 根据帧、冻结读位和无障碍设置驱动正文显示。

[StreamProcessContent.kt](StreamProcessContent.kt) 安排思考正文和工具记录。内联模式读取当前列表内已完成回复的宿主记录，胶囊模式在点击时读取。普通消息分页可以省略工具计数。查询失败可从原位置重试，详情使用同一会话与消息 ID。

[发送与编辑横幅](send/README.md) 共用轮次宿主的授权与回执。[SessionComposerEdits.kt](send/SessionComposerEdits.kt) 管理已发送输入的编辑、明确追加以及当前草稿恢复。
