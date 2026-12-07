# 聊天流设备验收

[StreamReadingInteractionTest.kt](StreamReadingInteractionTest.kt) 用合成会话挂载真实玻璃和手账列表。读者用手势离开底部后，测试向同一会话追加流式文本，比较消息 ID 和像素偏移，并检查手账的玻璃调用计数。

同一入口还从正式加载器导入紧凑和宽松排版，对比相邻两条消息的实测距离，并记录终端和居中阅读两种构图。

[StreamHostFloorInteractionTest.kt](StreamHostFloorInteractionTest.kt) 从真实详情面板检查确认、重试、禁用原因和回执回填。

[StreamProcessInteractionTest.kt](StreamProcessInteractionTest.kt) 核对同一条思考与工具记录在内联、胶囊和详情之间可读，胶囊展开前没有发起工具读取。

[StreamPlatformIntegrationTest.kt](StreamPlatformIntegrationTest.kt) 用同一个新平台注册驱动两套正式聊天和轮次详情，核对原生阶段与推理元数据，并从已绘制的正式聊天页面采集四种构图的昼夜画面。

[TurnProcessChildReaderInteractionTest.kt](TurnProcessChildReaderInteractionTest.kt) 在两套材质的真实过程卡里打开子条目的 Markdown，核对来源并返回原详情。

[AiStudioTurnConfirmationInteractionTest.kt](AiStudioTurnConfirmationInteractionTest.kt) 在双皮真实对话中撤权或替换轮次，再次确认后核对实际提交次数及入参。

[StreamBadgeContrastInteractionTest.kt](StreamBadgeContrastInteractionTest.kt) 在真实绘制的审批标签上取字面和相邻底色，核对两皮肤昼夜下的亮图、深色代码槽与夜幕背景。

[NativePlatformTurnActionInteractionTest.kt](NativePlatformTurnActionInteractionTest.kt) 通过实际消息详情触发新平台原生重跑、编辑与删除，核对自有目标、禁用与撤权路径。

[LegacyApprovalTurnInteractionTest.kt](LegacyApprovalTurnInteractionTest.kt) 在玻璃与手账的默认和详情编排下核对旧审批历史的两条主问题及目录。

[StreamSemanticFreezeInteractionTest.kt](StreamSemanticFreezeInteractionTest.kt) 在正式聊天列表上只改阶段和平台自有思考，检验两皮读位、回底提示和恢复跟随后的可见内容。

[StreamProcessOpticsInteractionTest.kt](StreamProcessOpticsInteractionTest.kt) 从正式聊天开合过程控件，逐张采集两套皮肤、日夜、四种构图下的箭头、标题和计数字面，记录画面坐标与相邻底色。

[NativeTurnTransportInteractionTest.kt](NativeTurnTransportInteractionTest.kt) 在专用配对存储上运行正式 AI Studio 控制器，用两个本机 HTTP 入口核对协议探测超时、备用入口的单次投递，以及正文已发出后回包丢失时的处理。

[NativeTurnLifecycleInteractionTest.kt](NativeTurnLifecycleInteractionTest.kt) 通过正式聊天按钮暂停配对入口的能力协商，在离开重进、撤权恢复及换肤时核对两个入口实际收到的原生写入与回执。
