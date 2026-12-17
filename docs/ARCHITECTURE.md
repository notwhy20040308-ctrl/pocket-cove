<!-- GENERATED FROM docs/architecture/manifest.json -->

# Pocket Cove 系统架构唯一真相源

## 开发阶段与演进路线

Pocket Cove（开源代号 `agent-pocket`）遵循本地优先、零云中转的务实演进节奏：手机与平板端直接连向用户本机运行的 Node.js 22 网关，凭据、会话历史与工作区文件全程留在用户自有设备，各服务继续独立拥有数据与写域。

| 组件 | 当前开源基线（v0.1.14） | 核对依据 |
| --- | --- | --- |
| Gateway | `0.1.14`（协议版本 `0.1.0-coordination.277`） | [HTTP 服务](../gateway/http/server.mjs)；零外部 npm 依赖，支持 Lite（~2 MB）与 Windows 免装独立便携包及 `/setup` 一键热更 |
| Android Client | `com.pocketcove.app`（`androidMinifyRelease: true`） | `android-compose/`；R8 瘦身发布、液态玻璃（Android 13+ 曲边折射 + `C∞` 倒角 + 60fps Snowglobe）与纸质手账双皮肤、平板横屏双栏驾驶舱 |
| 移动路由与 5G 远程访问 | `mobile-v2.6` | [移动路由契约](../gateway/contracts/mobile-routes.mjs) 与 [Tailscale 5G 远程访问指南](guides/remote-access-tailscale.md) |
| 可选工程中枢（APM） | 内置轻量 SQLite 账本 / 独立伴生服务 `packages/apm/` | 默认关闭、按需启用；可通过 `npm run apm:up` 启动完整 Issue/Idea/Batch 与蜂群编排 |

1. 架构切片与机器清单由 `docs/architecture/manifest.json` 维护，手机端通过 `GET /api/workbench/architecture` 按受众与章节读取同一真相源；代码与文档绑定由 [绑定清单](doc-code-links.json) 与 [漂移检测脚本](../scripts/doc_drift_check.py) 守卫。
2. 平台权限沿原生边界透传：Codex 提供会话级 `sandbox` / `approvalPolicy`，Antigravity 提供平台全局 `terminalAutoExecution` / `artifactReviewMode`（`GET/PATCH /api/agents/antigravity/permissions`），客户端以三态风险语义色呈现。
3. 液态玻璃与纸质手账双皮肤共享统一业务契约与会话状态，支持 3 态首页新手引导、60s 已归档会话秒开缓存、5 秒离线体验沙盒、应用内中英文原地切换（`AppLanguage`）及可配本地会话缓存保留（`SessionCacheRetention`）。
4. 插件与主题沿 SPI（`UiSkinPluginProvider` / `PocketFeatureExtension`）与 v3 动态主题 / DivKit 积木契约演进，凭据与执行授权继续由原生宿主保管。

## Layers & Network Topology

The gateway binds to loopback (`127.0.0.1:8899`) by default and optionally exposes an authenticated private LAN listener (`lanHost`) or a separate loopback AgentBus (`agentBusUrl`).

```mermaid
flowchart LR
  app["Android Client"] <--> lan["LAN / VPN / Tunnel"]
  lan <--> bff["Mobile BFF (:8899)"]
  cli["Local Tooling"] --> bus["Loopback AgentBus (optional)"]
  bus --> core["Session & Receipt Application Layer"]
  bff --> core
  core <--> ports["Platform Adapters (Codex / Antigravity)"]
```

On Android, `MainActivity` hosts Compose screens wired to a ViewModel and domain controllers (`SessionSendController`, history, updates, and settings) backed by HTTP/SSE and local SQLite persistence. [Host assembly](../gateway/host.mjs)

```mermaid
flowchart TD
  ui["Compose Screens & Skins"] --> vm["ViewModel / UiState"]
  vm --> c["Domain Controllers"]
  c --> io["HTTP / SSE / Local SQLite"]
```

## Directory Layout & Ownership

```text
agent-pocket/
  android-compose/         Android Compose client (Kotlin UI/controllers, Java transport/storage).
  config/                  gateway.example.json sample configuration.
  gateway/
    main.mjs               Starts the combined gateway host.
    host.mjs               Process ownership lock and HTTP listener lifecycle.
    http/                  Auth, route dispatch, JSON responses, and SSE streaming.
    bff/                   Mobile BFF routes (timeline, recaps, notifications, updates, architecture).
    application/           Session coordination, delivery, run progress, telemetry, model settings, media.
    contracts/             Platform ports, session keys, operation keys, and route policies.
    core/                  Platform registry.
    adapters/              Built-in platform adapters (codex, antigravity) and shared history projections.
    recap/                 Background usage recap worker and store.
    storage/               SQLite ledgers, attachments, pins, and rich-media rendering.
    tools/                 Optional local desktop helper utilities.
  tests/                   Node.js unit and integration test suite.
  docs/                    Data schema, interaction inventory, and architecture slices.
```

### Runtime State Outside Git

Keep `gateway.json`, signing keystores, runtime SQLite files (`gateway-runtime/`), uploaded attachments (`attachments/`), and usage recaps (`recaps/`) outside the repository (default: `~/.agent-pocket/`).

## Module Dependencies & Write Boundaries

Arrows point from caller to dependency. Generic layers (`http`, `application`, `storage`, `recap`, `shared`) never import concrete platform adapters directly.

```mermaid
flowchart LR
  phone["Android Client"] --> mobile["Mobile BFF (:8899)"]
  local["Local Client"] --> bus["Loopback AgentBus"]
  mobile --> app["application/"]
  bus --> app
  app --> contract["contracts/ Platform Ports"]
  adapters["adapters/ (Codex, Antigravity)"] --> contract
  adapters --> native["Native Sessions & Logs"]
```

- HTTP/BFF parses requests and enforces auth; `application/` coordinates sessions through `contracts/platform-port.mjs`; concrete adapters are wired at startup in [create-gateway.mjs](../gateway/create-gateway.mjs). Layering is verified by [gateway-layering-boundaries.test.mjs](../tests/gateway-layering-boundaries.test.mjs).
- The mobile listener (`:8899`) rejects `/api/runtime/v1/*`; the optional AgentBus listener accepts loopback requests with a dedicated Bearer `runtimeToken` ([runtime-routes.mjs](../gateway/http/runtime-routes.mjs)).
- Ordinary JSON requests are capped at 128 KiB and SSE reconnects resume from `Last-Event-ID`.

## 平台能力矩阵与扩展契约

平台发现返回 capabilities，会话还要看 writable、当前轮、sendModes 和模型设置的 revision。目录可见、桌面所有者在线、当前允许插队分别是不同事实。[平台发现](../gateway/http/runtime-routes.mjs) · [即时与等待](../gateway/application/send-modes.mjs)

| 能力 | Codex | Antigravity | AI Studio |
| --- | --- | --- | --- |
| 建会话 | 桌面所有者支持或受管实例，创建后投首条；支持首轮预设审批与沙盒 | IDE 或 CLI 创建，首条随创建方式决定 | 选择已登记网页 |
| queue / steer | 队列；所有者可用且轮次匹配时插队，空闲按 new_turn；支持中断重编、排队撤回回填（不误清队列），以及原生队列实证排空后自动结算未确认开轮的滞留票据 | 队列；原生 Agent API 与轮次决定即时可用性 | 浏览器桥排队发文字 |
| 图片与文档预览 | localImage 指向本地文件；支持授权工作区内 Markdown 文档按需预览与脱敏 | media[].inlineData；支持授权工作区内 Markdown 文档按需预览与脱敏 | attachmentMode=none |
| 进度与步骤 | rollout 工具、工具活动子项展开与按需文件 Diff（512 项偏移索引 + 有界扫描）、update_plan、子代理 | trajectory 工具、按需文件 Diff 与 update_steps | 页面忙闲与回复片段 |
| 子代理 / 蜂群 | 原生父子线程 | 原生父子轨迹 | 无父子目录 |
| 待办审批与答题 | 原 stdio 所有者接命令、文件和阻塞答题；桌面需握手确认桥能力，支持独立桌面命令按能力热重载并保留在途审批 | 已绑定 LS 读取 WAITING 原生交互，答题可独立附言，审批按具体资源和原生范围 | unsupported |
| 权限控制 | 会话级权限（`GET/PATCH S/permissions`），透传原生 `sandbox` 与 `approvalPolicy` 命名，支持手机确认后设置原生目标 | 平台全局权限（`GET/PATCH /api/agents/antigravity/permissions`），控制 `terminalAutoExecution`（off/auto/sandbox/eager）与 `artifactReviewMode`（always/auto/turbo），支持 `followIde` 回退 IDE 基线 | unsupported |
| 模型与推理 | 会话目录与强度按所有者能力；修复跨窗切模型后短暂只读并经 SSE 恢复可写态 | IDE 原生模型档位与网关选择按会话回读，超缓存上限会话自动回退目录与标签解析 | 页面快照可读，切换在网页 |
| 上下文构成 | 总量取最近请求的模型回执。按消息角色、指令块和调用 ID 区分基础指令、项目规则、技能、工具定义与返回、用户输入、模型输出和代理协作。可见正文用 o200k_base 本地分词，结合相邻回执推算，各项之和等于实际输入。支持按原生交互轮次统计与分页回读，缓存独立统计，续写会话按跨日志真实压缩事件数重建并保留调用口径 | 原生分项快照、按交互轮次统计与后续请求用量，支持重启翻页 | 暂无用量回执 |
| 额度 | 桌面账号额度与观测时间 | 本机额度监测快照 | 无接入的额度源 |

APM 的 /swarm 任务与原生子代理关系分开读取。跨平台蜂群的归属看 missions，打开子会话看 parentSessionId。指标保留 available、stale、unavailable、unsupported 及来源时间。手机端双皮肤在聊天顶栏统一透传 Codex 与 Antigravity 原生权限命名，采用三态风险语义色图标（只读锁 / 平衡盾 / 高权限警示盾）；同时提供中英文原地无重启切换（`AppLanguage`）、双皮肤 5 秒离线体验脱敏沙盒、`npm run up` 跨平台一键健康核验配对与默认 14 天可配本地会话缓存保留（7/14/30 天/不限）。开源版内置 Codex 与 Antigravity 适配器（AI Studio 仅为可选实验性客户端桥接）。[Codex](../gateway/adapters/codex/index.mjs) · [Antigravity](../gateway/adapters/antigravity/index.mjs) · [Antigravity 权限](../gateway/adapters/antigravity/permissions.mjs)

### 平台专属动作（设计契约）

拟由适配器提供 actions 数组，每项声明 id、label、scope（session、account 或 runtime）、kind（read 或 command）、availability、reason、inputSchema 和 revision。手机按声明绘制控件；写入提交 actionId、revision、operationId、参数，按原操作号取回执并回读新状态。未声明的动作不展示。服务端按注册表分派并复核授权，客户端只提交已声明字段。

| 平台 | 拟声明的动作 | 作用范围与回读 |
| --- | --- | --- |
| Codex | quota.reset、skills.list/select、mcp.list/select、desktop.status/reconnect | 额度须由账号原生服务确认实际可重置的对象并返回新窗口；配置读取当前选择与修订；桌面重连回读所有者状态 |
| Antigravity | subagents.list/select、workflow.steps、media.budget | 按父会话读取可切换子会话、工作流步骤与本次剩余媒体预算 |

上述 ID 为二期设计名。现行交互继续使用会话目录、模型设置与遥测入口。

### v0.1.12–v0.1.13 开源能力增量
- **已归档会话检索与跨设备恢复**：Codex 与 Antigravity 均支持 `GET /api/agents/sessions?archivedOnly=true` 与 `POST S/unarchive`，客户端可按标题检索、按电脑筛选、只读回看历史并一键恢复至原主机。
- **性能与大库隔离**：SQLite 读索引采用后台发布线程 + Node 22 空 `BLOB` 安全绑定（`COALESCE(?, X'')`），独立索引 Worker 内存与慢读隔离，避免主请求循环阻塞。
- **开机自启与统一配置页（v0.1.14）**：`START.cmd` 优先识别免装绿色包内嵌 `runtime/node.exe`、支持 `--update` 2 MB 轻量热更与装完 Node 自动续跑；`/setup` 收敛为 3 步信息流（含手机扫码成功实时回执、`defaultWorkspaces` 工作区授权、折叠高阶运维抽屉与跨平台开机自启），配套 [Tailscale 5G 远程指南](guides/remote-access-tailscale.md)。
- **外挂扩展发现钩子（v0.1.15+）**：网关适配器与 BFF 目录支持通过 `AGENT_POCKET_OVERLAY_DIR` 可选挂载外部扩展目录并自动回落解析核心模块；默认留空时仅加载开源仓内建模块。

## 核心 API、SSE 与参数契约

下文 S 表示 /api/agents/sessions/{key}，key 是整体 URL 编码的平台键（如 codex%3A…）。W 表示 /api/workbench。表内方法与相对后缀合读。版本口径为模块 00 的固定快照。

### 健康与认证

| 入口 | 认证与可见范围 |
| --- | --- |
| GET /api/health、GET /api/agents/platforms | 8899 的移动 API 包括环回请求都验证 X-Pocket-App-Key 或 Bearer App Key。健康回传 version、adapters 和写入冻结状态 |
| GET /api/runtime/v1/health、GET /api/runtime/v1/platforms | 8898 只接受本机环回及独立 Bearer runtimeToken。8899 对同一路径返回 404；8898 缺凭据返回 401 |

[监听器](../gateway/http/server.mjs) · [执行路由白名单](../gateway/http/runtime-routes.mjs)

### 会话目录与生命周期

| 入口 | 请求与响应 |
| --- | --- |
| GET /api/agents/workspaces、GET /api/agents/sessions | 列表用 agent、limit（默认 30，上限 100）、includeSubagents=true、parentSessionId；会话目录支持 ETag 条件读取 |
| POST /api/agents/sessions | agent 或 platform、cwd、title、initialMessage、operationId。首条随创建或在创建后发送由平台决定 |
| GET S、GET S/status | 详情与当前状态；状态带排队投递快照 |
| Antigravity 子代理 | 从该子代理的原生派工凭据读取 Role，缺值时取 TypeName。详情的 subagentRole、subagentMeta.role 和平台标题共享这一名称。S/messages 按原生步骤分页返回派工正文、工具动作摘要（commentary）和模型终稿（final_answer），S/stream 使用相同的消息 ID。 |
| POST S/archive、POST S/unarchive | 能力门控，带操作号便于重试 |
| GET/PATCH S/model-settings | revision 加 modelId 或 thinking；冲突回读后再改 |
| GET/PATCH S/permissions | Codex 原生会话权限（同时兼容 Antigravity 会话路径路由至平台全局权限）。GET 返回权限来源和 revision。PATCH 用 expectedRevision 与 operationId 比对并保存下轮设置。旧桥提供只读视图。详见 [权限契约](../gateway/CODEX-SESSION-PERMISSIONS.md) |
| GET/PATCH /api/agents/antigravity/permissions | Antigravity 平台全局权限（`scope=platform`，`Cache-Control: no-store`）。GET 返回 `terminalAutoExecution`（off/auto/sandbox/eager）、`artifactReviewMode`（always/auto/turbo）、派生 `permissionMode`、`source`（`ide_global` 或 `gateway_global`）、`ideBaseline` 与 32 位 hex `revision`。PATCH 校验 `expectedRevision` 与 `operationId`，写入网关覆写档位或传 `followIde=true` 恢复跟随 IDE `state.vscdb` 基线，变更下轮生效并失效平台遥测缓存。见 [Antigravity 权限](../gateway/adapters/antigravity/permissions.mjs) |

[目录](../gateway/http/catalogue-routes.mjs) · [创建](../gateway/application/session-creation.mjs)

### 消息、回执与控制

| 入口 | 请求与恢复 |
| --- | --- |
| GET S/messages | before、limit（20/最多 50）；返回 messages、nextBefore、latestEventId。正式回复的 text 与 richRefs 同版替换，偏移为 UTF-16 左闭右开；非 runtime 读者同时附加按需文档引用 `documentRefs[]`（无引用时省略），对非敏感目录路径仅输出安全末两级标签且不开放打开 |
| 已答选择题 | Antigravity 已完成的原生问答步骤以原步骤 ID 进入历史和 SSE。消息字段为 role=user、kind=question_answer、status=final，text 包含题干、实际选项及补充。meta.questionAnswer 携带 version=1、cancelled 及 items，每题包含 prompt、mode、selectedLabels、writeInText、skipped。等待答复的步骤仍由待办接口承载。 |
| 会话引用 | 历史和 SSE 正式消息沿用 `richRefs[]`。每个 `kind=session` 条目携带 `sessionId`（含平台及原生实例作用域）、目录标题或可读回退 `label`，以及最终手机正文的 UTF-16 半开区间 `[start,end)`。源消息 ID 和桌面原文保留。原生适配器提交已解析的位置和目标，公共投影统一处理图片、链接和会话引用的偏移。点击（Tap）从消息进入该会话，返回（Tap）恢复原会话和阅读位置。 |
| GET S/media/{mediaId}/thumb、GET S/media/{mediaId}/full | mobile-v2.2。已认证会话读者使用 128 位随机引用，15 分钟有效。thumb 为最长边 640px、最多 64 KiB 的 WebP，点按读取的 full 为最长边 2560px、最多 4 MiB 的 WebP。条件读取先复核源消息和文件身份，200/206/304 带强 ETag 和 private 缓存策略 |
| 图片来源 | richMediaRoots 按完整会话键配置产物子目录，空列表关闭该会话图片。默认取原生工作区与 defaultWorkspaces 匹配项下的 artifacts、outputs，以及 Antigravity 当前 brain 会话的 artifacts。Windows 端使用本机 Python 3 和[固定 Pillow 版本](../gateway/storage/rich-media-requirements.txt)，通过同一只读句柄验证和解码。消息、错误和变体见[合成契约](../tests/fixtures/rich-media-p0.json) |
| GET S/messages?view=activity&activityId={id} | 实时、历史共用原调用 ID。展开具体行才读详情（支持 Codex 子项列表 `tool-children.mjs`）。加 `childId={childId}` 或 `includeDiff=1` 按需读取文件差异，返回 `childId`、`path`、`op`、`diffScope`、`added`、`removed`、`diff`、`truncated`、`byteLength`，无差异返回 404 `DIFF_UNAVAILABLE`（服务端采用 512 项可失效偏移索引、并发合并与有界逐行扫描）。可选 activity.media 每项含 slot、role（input/output）、label、availability（available）、mediaId、revision、expiresAt；空槽省略。折叠、滚动及仅查看历史列表均为 0 张图。展开只取该行首图 thumb，再点该图取 full。沿用上述会话媒体路由、缓存和错误码。 |
| GET S/messages?view=document&messageId={id}&refIndex={n}[&rev=…] | 非 runtime 读者按需读取消息 `documentRefs[]` 指向的授权工作区 Markdown 文档预览（`runtime` 入口返回 404 `DOCUMENT_NOT_FOUND`）。经 `safe-document.mjs` / `safe_document_windows.py` 有界常驻 worker 池与 NTFS USN `handleIdentity` 复核并脱敏后返回，内置并发合并、4 MiB 脱敏 LRU 缓存及鉴权与句柄核验后的 `If-None-Match` 304 快路径。见[文档预览](../gateway/application/document-preview.mjs) · [文件差异](../gateway/adapters/history/file-diff.mjs) |
| 工具图片来源 | Codex 和 Antigravity 内建图片/文件读取调用只取结构化输入，限允许的图片目录。Codex 原生 exec 的同 call_id 返回数组中，input_image 是该调用的输出；服务端从原生图块重读并压缩。脚本文字、命令输出里的路径及普通字符串不签发。每次图片 GET/304 复查当前会话与调用。 |
| 回复和工具图片目录 | 两者使用同一份目录清单。已登记工作区及指定的直接子工作树使用自身的 `artifacts`、`outputs`、`var/previews`。按 `defaultWorkspaces` 的项目键在 `toolMediaWorkspaces` 登记 `{worktreeParent,roots}` 可授权额外的只读图片目录。Antigravity 可读配置的 `antigravityBrain` 下本会话的图片。会话级 `richMediaRoots` 优先，空数组关闭图片。读取器按文件句柄复核目录、文件身份与图像格式，排除私有日志、链接和重解析点。原生工具返回的图块绑定调用与会话。 |
| POST S/messages | text、operationId、mode=queue 或 steer。线上字段是 attachments（最多 8 个 ID 或带 id 的对象）；attachmentIds 是服务内部名称 |
| POST S/steer | 运行中带匹配的 expectedTurnId，空闲且 immediate.target=new_turn 时省略该字段。按 sendModes 决定可用性 |
| GET /api/operations/{operationId}、GET S/operations | 重连用原操作号查回执。同号不同载荷冲突。收到 accepted 后仍需跟踪投递结果；若 Codex 已获票据但长期未确认开轮且实证原生队列已排空，则自动移出 `pendingOperations` 并保留原票据为待核对，避免永久卡在等待发送 |
| POST S/interrupt、POST S/stop | mode=interrupt_turn 或 emergency_stop；可带 expectedTurnId、clearQueue，按能力分别呈现，支持中断重编与排队撤回回填且不误清其余队列 |
| 编辑历史并重发 | Android 有能力门控的 POST S/turns/{messageId}/edit 调用方；当前会话路由尚未注册 edit 处理器。手机在能力出现前保持入口关闭 |

[线上载荷](../gateway/http/session-commands.mjs) · [路由匹配](../gateway/http/session-routes.mjs) · [Android 发送控制器](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/chat/screen/SessionSendController.kt)

### 附件与媒体预算

| 入口 | 载荷与限制 |
| --- | --- |
| POST /api/attachments | 二进制或 multipart，文件上限 20 MiB；成功返回 attachment.id |
| POST /api/attachments/relay | 同一 UUID operationId 依次 begin（sessionId、name、mediaType、byteLength、sha256）、append（offset、base64 data，解码最多 64 KiB）、finish。重试 begin 返回 received 或已完成的 attachment |
| GET /api/attachments/{id} | 取原件；手机复用已上传附件缓存实现秒传。跨新操作号的全局摘要查询没有对外入口 |
| 桌面原生图片 | PNG/JPEG/WebP/GIF 校验文件头，单次总预算 512 KiB；未入选项保留附件引用。AI Studio 仅文字 |

[上传账本](../gateway/storage/attachments.mjs) · [图片预算](../gateway/adapters/native-images.mjs) · [客户端复用](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/chat/attachments/AttachmentDedupCache.kt)

### 流与历史回读

| 入口 | 客户端语义 |
| --- | --- |
| GET S/stream | text/event-stream。Last-Event-ID 优先于 after。delta 追加正文，message 交付消息（非 runtime 附带 `documentRefs[]`），messageCorrection 修正文，status 更新轮次、`writable`（含跨窗切模型后恢复与 `holdSessionWrites` 冻结态）及可发送方式，progress/plan 更新步骤，支持独立桌面命令热重载同步 `slashCatalog` |
| 发布与空闲 | Mobile BFF 发布 uiConfig、appUpdate 变动提示，再 GET 对应资源。idle 是 status 的状态值；保活帧为 ping。reset 带 cursorExpired 时重新读取历史和最新游标 |
| GET S/messages?view=tools&messageId=…、GET S/turns/{messageId}/tools | 按实际消息 ID 回读该轮工具与步骤；先看归档可用状态再展示 |
| GET S/context、GET S/telemetry | 从目录摘要到上下文、再到细项按需加载；telemetry 支持 include、agentScope、beforeStep、limit 与 compact，并支持 Codex 与 Antigravity 按原生交互轮次统计与分页回读；续写会话跨日志使用真实压缩事件数并保留调用口径 |
| Antigravity 遥测 | 调用与 Token 总量沿原生父子关系聚合，agents 列出每个代理。上下文占用、窗口、分桶和 compactionCount 属于所查会话自身。SQLite 从原生 CHECKPOINT 读取已完成的压缩与内嵌用量。中继紧凑响应保留各代理的调用和 Token 总量，必要时用 agentsTotalCount 标出完整代理数。 |

[SSE 生产端](../gateway/http/sse.mjs) · [会话历史](../gateway/http/session-routes.mjs)

### 会话置顶

`GET /api/agents/sessions` 与 `GET /api/workbench/directory` 使用同一个会话列表查询。两端均在限量前补回可见的置顶会话，按置顶、置顶时间、会话更新时间降序，再按会话 ID 稳定排序。每条会话携带 `pinned`、`pinnedAt`（UTC 时间或 null）和 `pinSource`（native、mobile 或 none）。

两套皮肤的会话行通过 `pin`、`archive` 能力提供长按菜单，归档沿用确认框。聊天页打开「更多」时通过 `GET /api/agents/sessions/{id}/pin` 按 ID 读取置顶投影和 `canPin`，直接打开目录窗口外的会话也能切换同一份状态。`PATCH /api/agents/sessions/{id}/pin` 接受布尔值 `pinned` 与 `operationId`。网关 SQLite 原子保存选择和回执。相同操作号重放原回执，换载荷返回 409。重复置顶保留首次置顶时间。手机显式置顶和取消均优先于后续桌面变化，首次手机操作前跟随原生状态。

Codex 对本机已迁移的会话读取线程索引 `is_pinned`，旧版桌面 ID 列表补充尚未迁移的置顶。Antigravity 读取摘要中的 `annotations.pinned`，在线 LS 注解优先于本地摘要。原生置顶时间为 null。手机端各接入平台统一写网关，列表能力 `pin` 表示支持手机置顶。平台能力 `sessionPin` 分别声明手机写入、网关原生读取、网关原生写入和原生时间。

### 工程中枢与架构读取

| 入口 | 归属与限制 |
| --- | --- |
| GET/POST W/issues、W/ideas、W/batches | 移动网关按方法和资源转发 APM。PATCH W/issues/{id}、W/ideas/{id} 更新条目 |
| POST W/ideas/{id}/promote | 将灵感转入问题流程，结果由 APM 回传 |
| POST W/batches/{id}/{action} | issues、l1、freeze、verify、release 进入各自批次动作 |
| GET W/missions | 支持 project、state、include_ended、include_native、after、limit，代理 APM 蜂群列表 |
| POST W/missions/{id}/settle、W/missions/{id}/halt | 结算或普通停止，手机提交 force=true 被拒绝 |

本机配置 `apmIdeaProjectRefs` 以手机项目目录的 ID 为键，值为该项目在 APM 灵感账本中的其他引用数组。已登记项目的灵感在列表和写入回执中以 `project` 返回目录 ID，以 `apmProjectRef` 保留原值。按任一登记引用查询时，网关保留其余筛选条件，合并同项目的记录并按灵感 ID 去重排序。

[工程代理](../gateway/bff/apm/workbench-proxy.mjs)

**架构读取接口**　`GET /api/workbench/architecture?project=agent-pocket`，可加 `section` 和 `audience=all`、`human` 或 `agent`（默认 `all`）。目录模式返回 `{ok:true,manifest}`，manifest 保留 schemaVersion、stage、baseline、syncTargets，sections 按 order 排序。human 与 agent 均包含 both。单节返回 `{ok:true,section,markdown}`，section 为该节 manifest 项，markdown 为 UTF-8 切片原文。客户端按 renderKind 选展示组件，按 sha256 校验正文。

沿用移动鉴权；无凭据 401，缺项目或非法受众 400，未知项目、未知节或受众筛除该节 404。使用 ETag / If-None-Match 支持 304。只从清单按 id 查文件，已纳入 `mobile-v2.6` 路由白名单与 [架构读取路由](../gateway/bff/architecture-routes.mjs)。

### 客户端本地配置与缓存策略

| 能力 | 行为与边界 |
| --- | --- |
| 中英文原地切换 | 支持 `system` / `zh` / `en` 三档配置（持久化键 `app_language`），通过更新 Compose `LocalConfiguration`、`LocalContext` 与 `LocalResources` 在应用内原地生效，保留当前页面与会话阅读位置。见 [语言切换](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/theme/prefs/AppLanguage.kt) |
| 会话本地缓存保留 | 支持 7 天、14 天（默认）、30 天与不限（`0`）四档未打开清理窗口（持久化键 `session_cache_retention_days`），目录头上限 300 条、正文与骨架安全上限 500 条；保留窗口内打开过的会话按时长免清理，超出安全上限时再淘汰最久未打开项。见 [缓存保留策略](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/theme/prefs/SessionCacheRetention.kt) |
| 原生权限命名与风险图标 | 聊天顶栏和权限面板透传 Codex 与 Antigravity 平台原生命名，统一按只读锁 / 平衡盾 / 高权限警示盾三态语义色呈现。见 [权限胶囊](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/chat/chrome/ComposerPermissionPill.kt) |

### OTA 与热配置

| 入口 | 校验与恢复 |
| --- | --- |
| GET /api/app/updates/current | 默认 stable，dev 清单、APK 与差分 URL 带 ?channel=dev。两频道独立签发且鉴权相同。客户端先核对包名、版本和签名证书指纹，再按已安装基线选择下载 |
| GET/HEAD /api/app/updates/{versionCode}/apk、/api/app/updates/{versionCode}/delta/{sha256} | Range、ETag、If-Range 支持续传。差分还原后校验完整 APK 的摘要、包信息与签名证书；差分不可用时走全量 |
| GET /api/app/ui-config | 获取选定频道的签名配置（dev 带 ?channel=dev），按频道独立修订应用。客户端用 ETag 条件读取，内容未变返回 304 空正文，尚未发布返回 404 |
| GET /api/app/themes/{sha256}.json | 已签 UI 的 layout.themeFile 引用本频道不可变主题文件。dev 带 ?channel=dev；沿用 App Key 和设备签名，200 返回最多 65536 字节的原始 UTF-8 JSON，ETag 为带双引号的文件 SHA-256，304 正文为空 |

[移动路由](../gateway/bff/routes.mjs) · [下载处理](../gateway/bff/app-releases.mjs) · [端侧更新](../android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/update)

### v0.1.13 – v0.1.14 接口补充
- `GET /api/agents/sessions?archivedOnly=true`：返回已归档会话分页列表，支持 `q` 标题搜索与跨主机聚合（端侧主机池层缓存 60s 秒开，支持下拉强刷与归档/恢复即时失效）。
- `GET S/messages?view=document`：同步支持 Markdown 内嵌本地图片与离线 `.html` 沙盒报告读取，预览子目录放行 `exports` / `review_bundle` 且支持在 `/setup` 常规设置直接增配 `defaultWorkspaces`；图片/视频预览采用独立 LRU 缓存池并支持大视频自动转码流式透传。
- `GET /api/agents/sessions/:id/messages`：支持 Codex 回复内联图片引用与 Antigravity `carousel` 多图/GitHub Alerts 富文本投影。
- `GET /__agent_pocket/setup/status`、`GET /__agent_pocket/setup/update-check`、`POST /__agent_pocket/setup/update-apply`：环回 `/setup` 专属状态与便携包 2 MB 轻量更新接口，提供手机首次扫码连上实时回执与 SHA-256 校验原地热更新（保留 `runtime/` 与 `gateway.json`）。

## Usage & Troubleshooting Guide

Open a session on your phone, type a message, and tap send. The client stores a local draft and a stable `operationId`, submits the request to your local gateway, and tracks the delivery receipt while streaming live updates over SSE.

### Connecting Safely

| Setup | What to Check | Recovery |
| --- | --- | --- |
| Localhost (dev / emulator) | Gateway running on `127.0.0.1:8899`, matching `X-Pocket-App-Key` | Check `GET /api/health` with your configured `appKey` |
| Home LAN | Both devices on the same network, `lanHost` set to the host's private IPv4 address (e.g. `192.168.x.x`), firewall allows port `8899` | Verify `lanHost` in `gateway.json` and re-run connection test |
| VPN / Private Tunnel | Tunnel reaches `127.0.0.1:8899` and forwards `X-Pocket-App-Key` without buffering SSE | Disable proxy response buffering for `/stream` endpoints |

### Delivery & Recovery Tips

- If the network drops mid-send, poll `GET /api/operations/{operationId}` instead of generating a new ID to avoid duplicate turns.
- When `holdSessionWrites: true` is enabled during maintenance, read endpoints and receipt lookups stay available while new writes return `503`.
- Keep backups of your `~/.agent-pocket/gateway-runtime/` directory before major upgrades.

## Contributor Quick Reference

- Run commands from the repository root (`package.json`).
- Core gateway assembly: `gateway/main.mjs`, `gateway/host.mjs`, `gateway/create-gateway.mjs`, `gateway/create-agent-control.mjs`.
- HTTP and auth layer: `gateway/http/server.mjs`, `gateway/http/runtime-routes.mjs`, `gateway/http/session-commands.mjs`, `gateway/http/session-routes.mjs`.
- Platform contracts & adapters: `gateway/contracts/platform-port.mjs`, `gateway/adapters/codex/`, `gateway/adapters/antigravity/`.
- Run all gateway tests: `npm test` (or `node --test tests/gateway-layering-boundaries.test.mjs`).
- Start the gateway with a custom config: set `AGENT_POCKET_CONFIG` to your `gateway.json` and run `npm start`.
- Keep personal secrets, `gateway.json`, and runtime SQLite files outside the Git repository.

## App 主题与插件架构

Pocket Cove Android 客户端采用**单份业务组件 + SPI 皮肤注入 + v3 动态主题与 DivKit 扩展**的分层架构，原生内置 **液态玻璃（Liquid Glass）** 与 **纸质手账（Paper Journal）** 两套完整皮肤，同时支持零发版热推的 v3 动态主题与积木块。

```mermaid
flowchart TD
  host["原生宿主 · 凭据、草稿、投递、权限与路由"] --> contract[":core:ui-contract · UiSurfaceProvider / UiSkinTokens"]
  contract --> components[":core:ui-components · 单份皮肤无关业务原语"]
  contract --> spi["ServiceLoader SPI · UiSkinPluginProvider / PocketFeatureExtension"]
  spi --> glass[":skins:skin-glass · Haze 1.7.2 + Android 13+ kyant-backdrop + C∞ 曲边光学"]
  spi --> paper[":skins:skin-paper · 零模糊棉纸手账材质"]
  host --> v3[":core:material-engine · UiDesignTokensV3 + GLES 3.0 + DivKit"]
  v3 --> catalog["网关 v3-catalog · GET /api/app/v3/catalog + SSE v3Catalog"]
```

### 1. SPI 模块解耦与单一契约边界

- **单份组件铁律（ADR-0001）**：`feature/` 与 `:core:ui-components` 统一消费 `:core:ui-contract` 提供的 `UiSurfaceProvider`（四层语义角色 `CHROME` / `CARD` / `INSET` / `MODAL`）与 `UiSkinTokens`，严禁在业务页面编写皮肤分支或裸 Material3 越界控件，由 `android-compose/tools/check_structure.py` 与 `SkinCouplingRatchetTest` 自动门禁守护。
- **ServiceLoader 插件发现**：启动期自动发现内置皮肤提供者 `UiSkinPluginProvider`（`:skins:skin-glass`、`:skins:skin-paper`）与可选功能扩展槽位 `PocketFeatureExtension`（私有扩展可通过 `-PexcludePrivateExtensions=true` 在开源构建中完全剥离）。
- **声明式品牌与 R8 瘦身发布**：`config/brand.json` 统一声明包名（`com.pocketcove.app`）、品牌文案与 `androidMinifyRelease: true`，确保开源正式包默认开启 R8 压缩优化并由 `scripts/oss-hygiene-check.mjs` 强门禁防回归。

### 2. 双皮肤视觉管线与 60fps 性能优化

| 皮肤模块 | 核心材质与渲染管线 | 性能与隔离约束 |
| --- | --- | --- |
| **液态玻璃（`:skins:skin-glass`）** | Android 12（API 31–32）与平板使用 `Haze 1.7.2` 实时模糊；Android 13+（API 33+）手机端以 `rememberCombinedBackdrop` 拆分静态天空与透明内容捕获层，浮层顶底栏与胶囊启用通透 `4.2–4.8dp` 光学模糊 + `24dp/44dp` 3D 凸透镜折射（开启 `depthEffect` 与四角棱镜色散）、对象池化 `C∞` 曲边倒角着色器（`GlassMeniscus.kt` · `GlassCurvedBevelNode` 与 `GlassEdgeOpticsShader.kt`，上限 48）、零 FBO `exteriorDropShadow` 与 `AppliedGlassWindowBlur` 实证窗口模糊 | 滚动列表卡片与聊天气泡走零 `drawBackdrop` FBO 直绘通道，消除主线程 SkSL 重复编译与多 FBO 掉帧；跨窗 Dialog 未获实证模糊时自动回退防透字高密底材 |
| **冬日水晶球 & 梦幻星河（`Snowglobe` / `Star River`）** | 静态离屏缓存天空（`SnowglobeAtmosphereSky` / `RiverStaticSky`）与轻量粒子层（`SnowglobeParticleOverlay` / `RiverCurrentOverlay`）彻底解耦，粒子严格绘制于全部模糊捕获层之外并独立挂载零 FBO `graphicsLayer {}` RenderNode，冰霜着色器走对象池与 `drawWithCache` 缓存 | 彻底消除 30fps 静止级联与发热降频；列表滚动期间雪花与星河照常自然飘落，仅在后台（`RESUMED` 门禁）、窗口/键盘缩放（`UiSurfaceMotionGovernor`）与减少动画档位暂停或静态回退 |
| **纸质手账（`:skins:skin-paper`）** | 暖白宣纸与夜读黑纸材质层级、衬线排印与朱砂/松烟克制印泥体系，完整覆盖首页、聊天、过程、设置、长文编辑、工程中枢与横屏平板双栏 | 严格保持 `0 GlassProbe`、`0 backdrop`、`0 AGSL` 与 `0` 装饰粒子加载，低端机零 GPU 模糊开销 |

### 3. v3 动态主题与零发版 DivKit 积木

- **统一语义 Token 表**：`:core:material-engine` 的 `UiDesignTokensV3` 同时驱动 Compose 表面令牌、GLES 3.0 `.frag` 着色器 Uniform 与 Yandex DivKit 全局变量，实现材质参数与积木布局同源联动。
- **网关热同步与离线缓存**：网关 `v3-catalog`（`themes/<id>/{theme.json,backdrop.frag,surface.frag}` 与 `blocks/*.div.json`）通过 `GET /api/app/v3/catalog` 与 SSE `event: v3Catalog` 实时下发变更；端侧 `V3DynamicHost` 持久化缓存至 `v3-catalog-cache.json`，增删改主题与积木块均无需重装 APK。
- **白名单动作路由**：DivKit 积木通过 `V3DivBlockHost` / `PocketDivSlots` 渲染并仅可触发宿主白名单动作；凭据、发送操作号、权限确认与系统返回栈始终归原生宿主独享。

### 4. 新手引导、已归档缓存与离线沙盒

- **首页三态空态信息流（`UnifiedHomeEmptyStateCard`）**：
  1. **未配对首次进入**：隐藏空额度骨架，聚焦 30 秒扫码配对与 5 秒离线体验入口；
  2. **已配对但主机离线**：提供一键重试与 Tailscale 5G 远程访问指引；
  3. **已连接但 0 会话**：直接展示本机已就绪引擎徽标与「发起首条对话」主按钮。
- **60s 已归档会话秒开缓存**：已归档列表在主机池层维护 60 秒缓存，支持零转圈重进、下拉强制刷新以及归档/恢复操作后的即时乐观失效。
- **5 秒离线体验与多端一致能力**：脱敏数据包（`assets/offline-demo/pack-{en,zh}.json`）内置 GitHub Alerts、`carousel` 多图轮播、零联网 `.html` 沙盒报告与跨机已归档恢复样本；应用内支持原地零闪屏中英文切换（`AppLanguage`）、可配会话缓存保留（`SessionCacheRetention`）及横屏平板 `PadWorkbenchShell` 双栏驾驶舱。

### 5. 宿主边界与自动化门禁

| 门禁与测试 | 入口 | 守卫目标 |
| --- | --- | --- |
| 结构与材质棘轮 | `android-compose/tools/check_structure.py` | ADR-0001 单契约边界、禁止裸 Material3 与皮肤分支回流、禁止假报 `hasWindowBlur` |
| 皮肤耦合与光学验证 | `SkinCouplingRatchetTest` · `LiquidGlassOpticalTest` · `LiquidGlassShaderAndLumenTest` | `feature/` 零皮肤耦合、Paper 零 `GlassProbe`、WCAG 对比度与 `C∞` 曲边光学边界 |
| v3 动态引擎与 DivKit 集成 | `MaterialEngineV3Test` · `BlockHostV3Test` · `V3DynamicHostIntegrationTest` | `UiDesignTokensV3` 变量导出、DivKit 安全解析及动态主题/积木增删热卸载 |
| 开源发布与卫生门禁 | `scripts/oss-hygiene-check.mjs` · `scripts/smoke_portable_gateway.mjs` | `config/brand.json` R8 瘦身开关与包名校验、零历史废文件与个人路径泄漏、便携网关实启验证 |
