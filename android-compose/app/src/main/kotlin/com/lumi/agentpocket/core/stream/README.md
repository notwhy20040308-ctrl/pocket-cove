# 聊天信息流

`SemanticStreamEngine.kt` 根据会话消息、阅读冻结窗口和运行状态计算实时与显示投影。发送回执与审批状态来自宿主。皮肤负责绘制，列表控制器负责读位、跟随和跳转。主题包的排布提示定义在 [StreamPolicy.kt](../theme/platform/StreamPolicy.kt)。

- [StreamViewportController.kt](StreamViewportController.kt) 持有同一会话的阅读锚点、滚动指令和过程折叠状态。
- [StreamViewportList.kt](StreamViewportList.kt) 装配倒序列表和共用的定位、滚动及分页副作用。
- [StreamViewportPrewarmScheduler.kt](StreamViewportPrewarmScheduler.kt) 调度聊天视口外消息块的空闲预热与按需解析，降低长列表首帧卡顿。
- [StreamViewportRules.kt](StreamViewportRules.kt) 解析过程是否展开、行距和跳转请求的有效期。
