# `feature/map/chat/` — 液态玻璃会话栏、消息气泡与流式挂件

承载液态玻璃皮肤（及双皮共用入口）下的会话顶栏、输入框、消息气泡、浮窗目录/轮次面板与流式消息挂件。

| 成员 | 说明 |
| --- | --- |
| `ArchipelagoChatComposer.kt` | 聊天输入栏、附件选择、发送模式胶囊与提交入口 |
| `ArchipelagoChatSheets.kt` | 聊天侧附件与上下文底部浮窗面板 |
| `ArchipelagoChatTopBar.kt` | 聊天顶栏两行浮岛、模型/上下文/子代理摘要与菜单 |
| `ArchipelagoComposerAttachments.kt` | 输入栏待发附件条与移除交互 |
| `ArchipelagoComposerLogic.kt` | 输入栏横幅提示与发送计划纯逻辑 |
| `ArchipelagoMessageBubble.kt` | 用户/助手消息气泡、触控流光与长按操作入口 |
| `ArchipelagoOutlineSheet.kt` | 会话层级目录浮窗与快速定位列表 |
| `ArchipelagoStreamAttachments.kt` | 附件气泡双皮视觉令牌、缩略图异步加载态与矢量加载/图标画布 |
| `ArchipelagoStreamBodyChrome.kt` | 跳转胶囊状态、玻璃规格和平台元信息徽章 |
| `ArchipelagoStreamEmptyOverlay.kt` | 子代理空态卡片规格、实时进度摘要解析与历史空态回退内容 |
| `ArchipelagoStreamWidgets.kt` | 流式挂件门面入口：`HistoryEmptyOverlay`、`PaperBookmarkJumpTab`、`FloatingJumpPill`、`AttachmentBubbleItem` |
| `ArchipelagoTurnSheet.kt` | 单轮对话详情、附件预览与复制/重编辑浮窗 |
