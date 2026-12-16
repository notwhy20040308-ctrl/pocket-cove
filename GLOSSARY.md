# AgentPocket Glossary

## 项目协作

以下术语描述约定的协作分工。普通会话可以独立使用，无需开启协作。

- **项目统筹关系** 记录项目中各统筹的职责和承接职责的**统筹会话**。接入 APM 的项目以 APM 的登记为准，未接入的项目沿用本地模式。 _Avoid_: 常用联系人、分组成员
- **项目主统筹** 是项目默认的对接角色，每个项目同时至多一位，负责汇总进展并提出需要用户决定的问题。用户可指定、更换或取消这一角色的承接会话。 _Avoid_: 分组领衔、当前聊天窗口
- **具名统筹** 是用户按职责命名的项目统筹角色，例如“架构复审”。同一项目可有多位具名统筹，各自可以交接，角色不绑定平台或模型。 _Avoid_: 平台名称、固定窗口
- **统筹会话** 是当前承接统筹职责的对话。用户可以直接找它讨论工作，也可以查看和干预具体**工蜂**的执行。 _Avoid_: 永久项目身份
- **统筹交接** 指更换承接**项目主统筹**职责的会话，保留交接记录并说明未完工作。新旧会话各自保留对话历史。 _Avoid_: 合并会话、切换聊天窗口
- **任务带队者** 负责一次具体编队的分工和结果汇总。同一个项目可以有多支编队，各自的带队者可以不同。 _Avoid_: 项目主统筹
- **工蜂** 在一次具体分工中负责执行任务，默认先向统筹汇报结果和阻塞。该角色只描述这次分工。 _Avoid_: 固定下属、分组内的所有会话
- **分组领衔** 是会话分组中选出的代表会话。它可以同时担任**项目主统筹**，仅凭分组位置无法确定项目职责。 _Avoid_: 项目负责人

## 多设备协作

以下是约定的目标分工。各台电脑独立保存本机的会话历史与文件原件，按需交换消息和成果。

- **协作中心** 是优先承接项目协调的电脑。它离线时，手机和平板仍可直接使用其他可达电脑的本地能力。 _Avoid_: 必经中转站、全量数据副本
- **网关身份** 是电脑上某个网关持久保存的唯一编号。切换网络线路、修改名称或换用另一部手机时，仍用它识别同一个网关。 _Avoid_: 手机本地编号、硬件序列号、网络地址
- **设备短码** 是供人输入和辨认的简短英文或数字编号，例如 W1。程序将其解析为唯一的**网关身份**后再定位目标。 _Avoid_: 手机本地序号、网关 UUID
- **设备别名** 是人们给设备起的展示名称，可用中文，例如“工位”。改名不改变**网关身份**或既有链接的目标。 _Avoid_: 设备短码、统筹名称
- **目标网关** 是承接本次操作的电脑网关。重试时可以换到同一网关的其他线路，目标仍然不变。 _Avoid_: 前台电脑、最近在线设备
- **跨设备会话** 由所属网关和该网关内的会话共同定位。手机与平板可以各自保留不同的本地配对编号。 _Avoid_: 电脑别名、裸会话编号
- **跨设备委托** 是发起会话将事项及选定文件交给指定的**跨设备会话**处理，并接收本次结果。接收方可以是普通事项会话。 _Avoid_: 统筹交接、远程终端操作
- **远程终端操作** 指人或 Agent 直接在另一台电脑上运行命令或使用交互式终端。两类操作者分别配置，普通协作关系不自动授予终端权限。 _Avoid_: 跨设备委托、远程桌面
- **完全访问** 允许使用所选系统账户已有的资源与操作权限。涉及管理员权限时，还需单独启用**管理员操作**。 _Avoid_: 自动提权、所有设备通用授权
- **管理员操作** 是在指定电脑上以实际具备管理员权限的身份进行的**远程终端操作**。用户和 Agent 的可用范围分别配置。 _Avoid_: 普通文件访问、应用内角色

## 消息送达

- **网关已保存** 指**目标网关**已持久记录操作及编号，断线后能沿原编号查询。 _Avoid_: 已执行、已回复
- **目标已接收** 指目标平台返回接收证据或原生记录已可核实，任务仍可能排队。 _Avoid_: 已完成
- **历史已可见** 指指定会话已能读到与该操作对应的原生输入，展示时应与同一操作的本地气泡合并。 _Avoid_: 回复已完成
- **结果待核对** 指目标可能已接收，现有证据不足以判断最终状态。继续按原编号核对。 _Avoid_: 离线、已失败

## UI & Theme

- **Skin**: A concrete visual material implementation (`liquid_glass`, `paper_journal`, `brushed_metal`, or `v3:*` dynamic theme) that renders surfaces, borders, elevation, and optical effects behind `UiSurfaceProvider`.
- **Theme**: The active combination of a Skin, lighting mode (`night`), and Palette resolved into immutable `UiSkinTokens` at runtime.
- **Palette**: A named semantic color accent set (e.g., `mint`, `sky`, `cream`) that parameterizes a Skin's ink, accent, and status hues without changing surface material rules.
- **UiSurfaceProvider**: The authoritative `:core:ui-contract` interface (`LocalUiSurfaceProvider`) that owns all surface, backdrop, overlay, and input-field modifiers so features never branch on concrete skin identities.
- **UiSurfaceRole**: The four-tier semantic surface taxonomy (`CHROME`, `CARD`, `INSET`, `MODAL`) consumed by `PocketSurface` and feature widgets to request skin-native material without knowing how a skin draws it.
- **MaterialRatchet**: The automated high-water-mark and zero-ceiling gate in `android-compose/tools/check_structure.py` (wired into `:app:check` and `build_android_compose.py`) that blocks raw Material3 controls, hardcoded hex colors, skin-branching leaks, and legacy `PocketSurfaceProvider` API expansion.
