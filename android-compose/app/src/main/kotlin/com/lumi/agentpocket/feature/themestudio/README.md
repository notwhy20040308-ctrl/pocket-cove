# 主题工坊

用户在这里预览、编辑、应用和分享主题。当前生效版本与撤销记录由宿主的 [主题控制器](../../ui/themehost/PocketPackController.kt) 持有。

- [工坊面板](PocketPackStudioPanel.kt) 连接编辑操作。[预览](PocketStudioPreview.kt) 和 [样例内容](PocketStudioSampleContent.kt) 使用宿主槽位呈现各页及异常状态。
- [草稿归档](PocketStudioArchive.kt) 组装个人副本，[AI 改稿请求](PocketStudioAuthorRequest.kt) 描述可改字段；[系统文档入口](PocketStudioDocuments.kt) 处理文件选择、读写和分享。

- [PocketStudioStreamEditor.kt](PocketStudioStreamEditor.kt) 编辑消息流的七项排布与节奏偏好。
- [PocketStudioStreamPolicy.kt](PocketStudioStreamPolicy.kt) 写入个人副本清单并保留已有能力声明。
- 声明 `stream.policy.v1` 后，从样例选择器点「聊天」或「信息流」，都进入[同一套宿主消息流](PocketStudioStreamSample.kt)，共享样例输入框、草稿、回复重播和过程详情。聊天样例对老包沿用 ABI 1 气泡、输入和手势演示。

消息流选项的双语文案见[values](../../../../../../res/values/stream_studio.xml) · [values-zh](../../../../../../res/values-zh/stream_studio.xml)。
