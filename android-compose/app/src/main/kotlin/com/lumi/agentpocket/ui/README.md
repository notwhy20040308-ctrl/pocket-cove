# Android 宿主状态

[AgentPocketViewModel.kt](AgentPocketViewModel.kt) 持有会话与业务控制器。[AgentPocketUiState.kt](AgentPocketUiState.kt) 保存当前读写权限、历史及界面状态。[PocketUiStatePublisher.kt](PocketUiStatePublisher.kt) 在同一次状态提交中更新轮次写入的授权修订；连续撤权和恢复即使落在同一绘制帧里，旧确认也会失效。主题入口和投影见 [themehost](themehost/)。

多形态工作台的窗口分档、目录和辅栏接线见 [shell](shell/)。
