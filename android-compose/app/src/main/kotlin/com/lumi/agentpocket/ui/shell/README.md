# Android 多形态工作台

| 文件 | 职责 |
| --- | --- |
| `WindowLayoutClass.kt` | 定义窗口分档、栏位规划、返回次序和辅栏内容接入契约。 |
| `AdaptiveWorkbenchShell.kt` | 依据窗口宽度摆放目录、中栏和辅栏。中栏在同一个组合位置响应宽度变化，会话目录复用原生 `SessionDirectory`。 |
| `WorkbenchAuxiliaryDock.kt` | 在宽屏承接功能区提供的面板正文。注册跟随调用方生命周期，面板继承入口的 CompositionLocals，顶层面板关闭后露出上一层。 |

会话选择、草稿、流订阅和权限由宿主持有。[主舞台](../host/PocketAppOverlays.kt) 将原有聊天、首页、弹窗和显式导航接到壳层。[聊天视口](../../core/stream/StreamViewportController.kt)在正文宽度改变前记下正在读的段落，布局稳定后恢复读位。

手机与竖屏平板使用单栈。横向可用宽度达到 840dp 且宽大于高时，使用 `PadWorkbenchShell`。单会话用 `PadReadingRail` 排放工作台操作；分屏时工作台操作共用一排，两窗分别挂载原生聊天与各自的阅读位置。右窗经 `SecondaryChatHost` 连接会话历史、输入与流订阅。焦点决定快捷键的目标窗格。布局与设计验收见[聊天阅读与窗格布局](../../../../../../../../../../docs/design-language.md#adaptive-chat)。
