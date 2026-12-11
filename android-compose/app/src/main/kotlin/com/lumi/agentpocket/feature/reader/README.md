# `feature/reader/` — 文件差异阅读器与架构书阅读器

承载手机端文件/Diff 审阅弹层，以及 `architecture/` 目录下的项目架构文档与目录大纲阅读器。

| 成员 | 说明 |
| --- | --- |
| `DocumentRefChipsRow.kt` | 消息内联 Markdown 文档引用与 `pocket-doc` 安全链接入口条 |
| `FileAndDiffReaderModels.kt` | 阅读器模式（渲染/源码/Diff）、审阅版本与明确错误归因模型 |
| `FileAndDiffReaderQueries.kt` | 文档与文件 Diff 按需拉取、`line-ops-v1` 省流同步及离线示例构造 |
| `FileAndDiffReaderSheet.kt` | 代码 Diff 与授权 Markdown 审阅弹层主入口及状态编排 |
| `LineDeltaPatcher.kt` | `line-ops-v1` 行级增量补丁应用与版本校验纯函数 |
| `MarkdownOutline.kt` | Markdown 文档标题目录提取与段内快速跳转 |
| `ReaderDiffViewport.kt` | 代码 Diff 行级增删高亮与横向滚动视口 |
| `ReaderDocumentViewports.kt` | Markdown 渲染视图与源码只读视口 |
| `ReaderHeaderControls.kt` | 阅读器紧凑顶栏、类型徽标、模式切换与复制操作 |
| `ReaderReviewActionBar.kt` | 文档审阅版本切换、标记已审与刷新动作栏 |
| `ReaderSheetTokens.kt` | 跨皮肤阅读器颜色与语义令牌映射 |
| `ReaderStatusContent.kt` | 加载、空态与明确错误码原因展示与重试入口 |
| `ReviewVersionControls.kt` | 已记录版本列表与历史版本冻结选择控件 |
| `ReviewedVersions.kt` | 本地已审阅版本标记存储与去重逻辑 |
| `UnifiedDiffBuilder.kt` | 统一 Diff 文本解析与增删行结构化构建 |
| `architecture/` | 项目架构章节阅读器、Mermaid 渲染与跳转大纲 |
| `sandbox/` | 零外网 HTML 报告沙盒策略（`HtmlReportSandboxPolicy.kt`）、通用离线沙盒视口（`OfflineSandboxWebView.kt`）与审阅台 HTML 视口（`ReaderHtmlViewport.kt`） |
