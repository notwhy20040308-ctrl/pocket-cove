# 手账聊天呈现

列表和气泡消费宿主投影。会话状态、回执和业务动作由宿主管理。

| 文件 | 职责 |
| --- | --- |
| [JournalMessageStream.kt](JournalMessageStream.kt) | 纸页列表、装帧边影和读位书签 |
| [JournalMessageBubble.kt](JournalMessageBubble.kt) | 手记、回答、日期印记和纸上流式正文 |
| [JournalTurnInspectSheet.kt](JournalTurnInspectSheet.kt) | 消息详情、附件和轮次操作入口 |
| [JournalOutlineSheet.kt](JournalOutlineSheet.kt) | 会话目录和原消息跳转 |
| [JournalChatTopBar.kt](JournalChatTopBar.kt) | 聊天报头与菜单 |
| [JournalTelemetryRuleBar.kt](JournalTelemetryRuleBar.kt) | 状态、上下文和子代理计数 |
| [JournalChatComposer.kt](JournalChatComposer.kt) | 草稿输入、排队与发送 |
| [JournalChatSheets.kt](JournalChatSheets.kt) | 模型、进度及会话弹层 |
