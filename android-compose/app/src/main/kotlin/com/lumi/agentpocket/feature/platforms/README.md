# 会话平台呈现

[PlatformDescriptor.kt](../../../../../../../../../core/protocol-kmp/src/commonMain/kotlin/com/lumi/agentpocket/PlatformDescriptor.kt) 解析网关的平台目录。首页、平台筛选和新建会话使用描述符中的名称、额度模型与实际能力。当前会话的可写状态仍由会话接口提供。

[ChatPlatformPolicy.kt](ChatPlatformPolicy.kt) 注册平台能力、权限编辑器及可执行的原生轮次动作。[PlatformRenderer.kt](PlatformRenderer.kt) 将消息元数据转成语义标签，并解释遥测与附件能力。两套聊天页面共用注册表。新增平台应覆盖通用回退及不可用动作两个场景。

例如可声明 `mapOf("progress" to StreamMessagePhase.Commentary, "answer" to StreamMessagePhase.FinalAnswer)`。若平台将阶段存在其他原生字段，实现 `nativeMessagePhase(node)` 指向该值即可。宿主继续按消息状态区分流式和已经完成的回答。

原生动作实现 `RemoteTurnPolicy`。平台从自己的字段解析不可变目标，分别声明支持和当前可用的操作，实现历史匹配和提交；有回执查询能力时再实现按原操作编号读取。新平台的按钮、重选、确认和回执状态沿用共享详情。

平台可用 `sameOperationTarget` 声明显示消息 ID 更新后如何识别同一原生目标。尚待回执的同目标同动作再次点选时打开原收据。

使用通用轮次 API 的平台可在注册表声明 `declaresGatewayTurnActions`。这样只读目录快照省略操作能力时，离线菜单仍能说明原因。具体可点选的动作始终取自当前授权下的在线快照。
