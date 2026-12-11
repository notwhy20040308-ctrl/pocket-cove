# `feature/map/chat/` — 聊天输入逻辑与流式挂件

聊天顶栏、主输入栏、消息气泡与常用弹层已收拢至统一契约实现（`feature/chat/unified/`），本目录保留输入提交纯逻辑与跨皮肤共用的流式辅助挂件。

| 成员 | 说明 |
| --- | --- |
| `ArchipelagoComposerLogic.kt` | 输入栏横幅提示与发送计划纯逻辑 |
| `ArchipelagoStreamAttachments.kt` | 附件气泡跨皮肤视觉令牌、缩略图异步加载态与矢量加载/图标画布 |
| `ArchipelagoStreamBodyChrome.kt` | 跳转胶囊状态、玻璃规格和平台元信息徽章 |
| `ArchipelagoStreamEmptyOverlay.kt` | 子代理空态卡片规格、实时进度摘要解析与历史空态回退内容 |
| `ArchipelagoStreamWidgets.kt` | 流式挂件门面入口：`HistoryEmptyOverlay`、`PaperBookmarkJumpTab`、`FloatingJumpPill`、`AttachmentBubbleItem` |
