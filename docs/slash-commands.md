# 手机斜杠命令契约 v1

网关按会话的原生 owner、工作区和能力发现命令。Android 可将完整快照按网关身份、配对身份、`scopeId` 和 `schemaVersion` 保存，输入框键入 `/` 时直接查本地快照。

## 发现与缓存

- `GET /api/agents/sessions/:key/slash-commands` 返回 `{schemaVersion:1, scopeId, catalogRevision, slashCommands, nextCursor?}`。每个条目含 `id`、不带斜杠的 `name`、`description`、`source`、`executionKind`（`kind` 同值）、`argsSpec`、`requiresArgs`、`confirmNeeded` 和 `entryRevision`。
- `client_local` 由客户端响应。`chat.outline` 打开目录，能打开模型设置的会话额外提供 `session.model`。`rpc_action` 可在确认后提交到网关。`discovery_only` 可展示来源，执行控件保持禁用。原生定义、提示及 workflow 路径留在网关。
- `catalogRevision` 表示整个作用域的语义版本，`entryRevision` 表示单条命令的定义与绑定。HTTP `ETag` 对应当前页和编码，客户端按原值（含引号）发送 `If-None-Match`。304 返回零字节正文并沿用本地完整快照。大目录沿 `?cursor=<nextCursor>` 接续，收齐后替换缓存。续页遇到 409 时从首页重取。
- 会话列表携带 `slashCatalogRevision`。详情、消息快照、status 和 SSE 首个 status 另带 `slashCatalog:{scopeId,catalogRevision,availability}`。原生目录首次扫描前版本为 null。活跃会话按 60 秒间隔重新发现，SSE 的 `slashCatalogChanged` 携带同一结构。断流重连从首个 status 比对版本。发现短暂失败时已取得的可信快照保留并标为 `stale`，首次失败标为 `unavailable`。
- 局域网使用现有 App Key，Relay 沿用设备签名。GET 的游标查询串、POST 的原路径、正文和操作编号参与签名。
- AgentBus 在环回入口 `/api/runtime/v1/sessions/:key/slash-commands` 和相应的 `/execute` 提供同一契约，沿用独立 Runtime Bearer。平台发现响应的 `capabilities.slashCatalogSchema` 为 1。

## 执行与回执

`POST /api/agents/sessions/:key/slash-commands/execute` 接受下列正文。两个 expected 版本及 `scopeId` 均为可选字段。附件、原生方法名和自定义结构体会被拒绝。

```json
{
  "operationId": "slash-example-0001",
  "commandId": "session.plan",
  "args": { "text": "先列出迁移步骤" }
}
```

- Codex 的 `session.compact` 需要所属桌面桥声明 `canCompact` 且线程已载入，空闲时执行 `thread/compact/start {threadId}`。旧桥自然重载后可提供新能力。
- Codex 的 `session.goal` 沿用确认弹层和 `args.text`。只有已载入原生线程的桌面桥声明 `goalCommandVersion: 1`、且原生 `thread/goal/get` 可回读时，条目才可执行。打开菜单和重连只读目录。普通消息沿原消息入口处理。
- 手机确认的 `/goal <目标>` 在原桌面 owner 内检查空闲与现有目标，再提交 `thread/goal/set {threadId, objective, status: "active", origin: "user"}`。目标去除首尾空白，最多 4000 个字符，同时受斜杠请求体上限约束。已有目标保留，网关返回 `CODEX_GOAL_EXISTS` 并引导到桌面确认替换。忙时返回 `CODEX_GOAL_BUSY`。Codex 运行时自行起轮，网关回执只确认目标设置，起轮状态从原会话读取。
- Antigravity 从实际 owner 的目录重取定义。`compact` 无参，`plan`、`goal`、`boost` 需要 `args.text`。已支持的 skill 可携正文。网关构造 `items[].item.slashCommand`，另一个 text 项承载原样正文。可见 workflow 与待适配的系统项按 `discovery_only` 发布。
- 新操作优先校验 `expectedEntryRevision`，只传 `expectedCatalogRevision` 时校验整份目录。条目变化或传入的作用域不匹配返回 409 `CATALOG_STALE`，响应含当前 `catalogRevision`。用户刷新并重新确认后生成新操作编号。
- 202 的 `receiptState: "accepted"` 表示对应 owner 已接受该调用。`uncertain` 表示原生写入可能已发生，网关保留命令编号、会话身份与 owner 指纹。Antigravity 同时记录调用前的 `startStepIndex`。客户端用 `GET /api/operations/:operationId` 回读。当前回执记录提交结果，原生压缩完成情况另查该线程的执行记录。
- operationId 使用 8 至 128 个 ASCII 字母、数字或 `._:-`。重试须复用相同的编号与请求参数。相同请求并发、HTTP 断流或重启后重放均沿用原结果。相同编号用于其他请求返回 409 `OP_CONFLICT`。远程执行本地动作或传入无效参数返回 422。

## Codex 桌面桥采用

桌面桥的 `/status` 返回 `commandPackAbi: 2` 和命令目录后，网关按目录生成手机菜单。桌面桥保留连接、在途请求、线程归属、写入互斥和审批回调。每条新请求取一次当前处理模块；已经开始的请求持有原模块直到完成。能力变化随现有 `slashCatalogChanged` 事件刷新手机菜单。

新增一条命令只需一个本地 JSON 文件。命令名决定用户输入的拼写，`effect` 决定确认后交给哪个已有能力处理。可用能力为向当前会话投递文本 `message.enqueue`、创建目标 `goal.create`、压缩上下文 `context.compact`。引入新的底层权限或原生操作时，由宿主实现并测试相应能力。独立命令使用 `pack.<命令名>` 标识。以下文件让用户输入审阅范围，确认后发送到当前会话。

```json
{"id":"pack.review-files","name":"review-files","description":"审阅指定文件","effect":"message.enqueue","argsSpec":"text","requiresArgs":true,"textTemplate":"请审阅这些文件：{input}"}
```

```text
node command-packs.mjs "<bridge-root>" --add review-files.json
node command-packs.mjs "<bridge-root>" --remove pack.review-files
```

同一 ID 再安装会更新该条定义。更换基础处理包时保留独立命令。冲突的名称、未知能力、遗漏输入的模板在发布时拒绝；提交失效的旧菜单项返回 409 并要求重新确认。桌面桥与网关同时支持注册目录时开放扩展；仅提供旧协议的桌面沿用原命令发现。

桌面安装向导自动采用随包模块。单独更新时，在已验证的本地制品的 `gateway/tools/codex-desktop-control` 目录执行下列命令，`<bridge-root>` 是该桌面桥的 `bridge-ready.json` 所在目录。

```text
node command-packs.mjs "<bridge-root>" command-handlers.mjs
node command-packs.mjs "<bridge-root>" --rollback
```

第一条发布经开发者审查的本地 ES 模块，第二条切回上一次指向的模块。发布器核对接口，按 SHA-256 保存代码，再原子替换 `command-packs/active.json`。桌面桥在查询状态或接到命令时检查指针，每秒最多读取一次。损坏或不兼容的包保留当前模块，状态返回 `PACK_REJECTED`。本地模块具有当前用户权限，沿桌面程序的正式制品分发。

首次从旧桥迁移或底层 stdio 协议变化时，备份启动器的 `desktop.json` 并将 `broker` 指向新版宿主。下次用 AgentPocket 启动器打开桌面时生效。宿主回退沿同一备份恢复。
