## 核心 API、SSE 与参数契约

下文 S 表示 /api/agents/sessions/{key}，key 是整体 URL 编码的平台键（如 codex%3A…）。W 表示 /api/workbench。表内方法与相对后缀合读。版本口径为模块 00 的固定快照。

### 健康与认证

| 入口 | 认证与可见范围 |
| --- | --- |
| GET /api/health、GET /api/agents/platforms | 8899 的移动 API 包括环回请求都验证 X-Pocket-App-Key 或 Bearer App Key。健康回传 version、adapters 和写入冻结状态 |
| GET /api/runtime/v1/health、GET /api/runtime/v1/platforms | 8898 只接受本机环回及独立 Bearer runtimeToken。8899 对同一路径返回 404；8898 缺凭据返回 401 |

[监听器](../../gateway/http/server.mjs) · [执行路由白名单](../../gateway/http/runtime-routes.mjs)

### 会话目录与生命周期

| 入口 | 请求与响应 |
| --- | --- |
| GET /api/agents/workspaces、GET /api/agents/sessions | 列表用 agent、limit（默认 30，上限 100）、includeSubagents=true、parentSessionId；会话目录支持 ETag 条件读取 |
| POST /api/agents/sessions | agent 或 platform、cwd、title、initialMessage、operationId。首条随创建或在创建后发送由平台决定 |
| GET S、GET S/status | 详情与当前状态；状态带排队投递快照 |
| Antigravity 子代理 | 从该子代理的原生派工凭据读取 Role，缺值时取 TypeName。详情的 subagentRole、subagentMeta.role 和平台标题共享这一名称。S/messages 按原生步骤分页返回派工正文、工具动作摘要（commentary）和模型终稿（final_answer），S/stream 使用相同的消息 ID。 |
| POST S/archive、POST S/unarchive | 能力门控，带操作号便于重试 |
| GET/PATCH S/model-settings | revision 加 modelId 或 thinking；冲突回读后再改 |
| GET/PATCH S/permissions | Codex 原生会话权限（同时兼容 Antigravity 会话路径路由至平台全局权限）。GET 返回权限来源和 revision。PATCH 用 expectedRevision 与 operationId 比对并保存下轮设置。旧桥提供只读视图。详见 [权限契约](../../gateway/CODEX-SESSION-PERMISSIONS.md) |
| GET/PATCH /api/agents/antigravity/permissions | Antigravity 平台全局权限（`scope=platform`，`Cache-Control: no-store`）。GET 返回 `terminalAutoExecution`（off/auto/sandbox/eager）、`artifactReviewMode`（always/auto/turbo）、派生 `permissionMode`、`source`（`ide_global` 或 `gateway_global`）、`ideBaseline` 与 32 位 hex `revision`。PATCH 校验 `expectedRevision` 与 `operationId`，写入网关覆写档位或传 `followIde=true` 恢复跟随 IDE `state.vscdb` 基线，变更下轮生效并失效平台遥测缓存。见 [Antigravity 权限](../../gateway/adapters/antigravity/permissions.mjs) |

[目录](../../gateway/http/catalogue-routes.mjs) · [创建](../../gateway/application/session-creation.mjs)

工程中枢可在项目快照中提供 `archivedProjects: [{id, workspaceRoots}]`。手机默认目录、分组和时间线在分页前隐藏这些项目的会话。手动归类、手动清空和有效任务绑定优先于目录推断。退役工作树按记录的路径段匹配，重用同一目录时优先显示在用项目。项目归档不改原生会话、置顶或 RuntimeBus 读写。未提供该字段时沿用原有列表行为。

项目归档后，工作台先排除所属会话，再计算平台数量和当前页。若首批原生记录被过滤，继续向同一来源读取。设备手动归属与原生置顶均保留。恢复项目会刷新目录版本，原生会话归档列表仍单独计算。

### 消息、回执与控制

| 入口 | 请求与恢复 |
| --- | --- |
| GET S/messages | before、limit（20/最多 50）；返回 messages、nextBefore、latestEventId。正式回复的 text 与 richRefs 同版替换，偏移为 UTF-16 左闭右开；非 runtime 读者同时附加按需文档引用 `documentRefs[]`（无引用时省略），对非敏感目录路径仅输出安全末两级标签且不开放打开 |
| 已答选择题 | Antigravity 已完成的原生问答步骤以原步骤 ID 进入历史和 SSE。消息字段为 role=user、kind=question_answer、status=final，text 包含题干、实际选项及补充。meta.questionAnswer 携带 version=1、cancelled 及 items，每题包含 prompt、mode、selectedLabels、writeInText、skipped。等待答复的步骤仍由待办接口承载。 |
| 会话引用 | 历史和 SSE 正式消息沿用 `richRefs[]`。每个 `kind=session` 条目携带 `sessionId`（含平台及原生实例作用域）、目录标题或可读回退 `label`，以及最终手机正文的 UTF-16 半开区间 `[start,end)`。源消息 ID 和桌面原文保留。原生适配器提交已解析的位置和目标，公共投影统一处理图片、链接和会话引用的偏移。点击（Tap）从消息进入该会话，返回（Tap）恢复原会话和阅读位置。 |
| GET S/media/{mediaId}/thumb、GET S/media/{mediaId}/full | mobile-v2.2。已认证会话读者使用 128 位随机引用，15 分钟有效。thumb 为最长边 640px、最多 64 KiB 的 WebP，点按读取的 full 为最长边 2560px、最多 4 MiB 的 WebP。条件读取先复核源消息和文件身份，200/206/304 带强 ETag 和 private 缓存策略 |
| 图片来源 | richMediaRoots 按完整会话键配置产物子目录，空列表关闭该会话图片。默认取原生工作区与 defaultWorkspaces 匹配项下的 artifacts、outputs，以及 Antigravity 当前 brain 会话的 artifacts。Windows 端使用本机 Python 3 和[固定 Pillow 版本](../../gateway/storage/rich-media-requirements.txt)，通过同一只读句柄验证和解码。消息、错误和变体见[合成契约](../../tests/fixtures/rich-media-p0.json) |
| GET S/messages?view=activity&activityId={id} | 实时、历史共用原调用 ID。展开具体行才读详情（支持 Codex 子项列表 `tool-children.mjs`）。加 `childId={childId}` 或 `includeDiff=1` 按需读取文件差异，返回 `childId`、`path`、`op`、`diffScope`、`added`、`removed`、`diff`、`truncated`、`byteLength`，无差异返回 404 `DIFF_UNAVAILABLE`（服务端采用 512 项可失效偏移索引、并发合并与有界逐行扫描）。可选 activity.media 每项含 slot、role（input/output）、label、availability（available）、mediaId、revision、expiresAt；空槽省略。折叠、滚动及仅查看历史列表均为 0 张图。展开只取该行首图 thumb，再点该图取 full。沿用上述会话媒体路由、缓存和错误码。 |
| GET S/messages?view=document&messageId={id}&refIndex={n}[&rev=…] | 非 runtime 读者按需读取消息 `documentRefs[]` 指向的授权工作区 Markdown 文档预览（`runtime` 入口返回 404 `DOCUMENT_NOT_FOUND`）。经 `safe-document.mjs` / `safe_document_windows.py` 有界常驻 worker 池与 NTFS USN `handleIdentity` 复核并脱敏后返回，内置并发合并、4 MiB 脱敏 LRU 缓存及鉴权与句柄核验后的 `If-None-Match` 304 快路径。见[文档预览](../../gateway/application/document-preview.mjs) · [文件差异](../../gateway/adapters/history/file-diff.mjs) |
| 工具图片来源 | Codex 和 Antigravity 内建图片/文件读取调用只取结构化输入，限允许的图片目录。Codex 原生 exec 的同 call_id 返回数组中，input_image 是该调用的输出；服务端从原生图块重读并压缩。脚本文字、命令输出里的路径及普通字符串不签发。每次图片 GET/304 复查当前会话与调用。 |
| 回复和工具图片目录 | 两者使用同一份目录清单。已登记工作区及指定的直接子工作树使用自身的 `artifacts`、`outputs`、`var/previews`。按 `defaultWorkspaces` 的项目键在 `toolMediaWorkspaces` 登记 `{worktreeParent,roots}` 可授权额外的只读图片目录。Antigravity 可读配置的 `antigravityBrain` 下本会话的图片。会话级 `richMediaRoots` 优先，空数组关闭图片。读取器按文件句柄复核目录、文件身份与图像格式，排除私有日志、链接和重解析点。原生工具返回的图块绑定调用与会话。 |
| POST S/messages | text、operationId、mode=queue 或 steer。线上字段是 attachments（最多 8 个 ID 或带 id 的对象）；attachmentIds 是服务内部名称 |
| POST S/steer | 运行中带匹配的 expectedTurnId，空闲且 immediate.target=new_turn 时省略该字段。按 sendModes 决定可用性 |
| GET /api/operations/{operationId}、GET S/operations | 重连用原操作号查回执。同号不同载荷冲突。收到 accepted 后仍需跟踪投递结果；若 Codex 已获票据但长期未确认开轮且实证原生队列已排空，则自动移出 `pendingOperations` 并保留原票据为待核对，避免永久卡在等待发送 |
| POST S/interrupt、POST S/stop | mode=interrupt_turn 或 emergency_stop；可带 expectedTurnId、clearQueue，按能力分别呈现，支持中断重编与排队撤回回填且不误清其余队列 |
| 编辑历史并重发 | Android 有能力门控的 POST S/turns/{messageId}/edit 调用方；当前会话路由尚未注册 edit 处理器。手机在能力出现前保持入口关闭 |

[线上载荷](../../gateway/http/session-commands.mjs) · [路由匹配](../../gateway/http/session-routes.mjs) · [Android 发送控制器](../../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/chat/screen/SessionSendController.kt)

### 附件与媒体预算

| 入口 | 载荷与限制 |
| --- | --- |
| POST /api/attachments | 二进制或 multipart，文件上限 20 MiB；成功返回 attachment.id |
| POST /api/attachments/relay | 同一 UUID operationId 依次 begin（sessionId、name、mediaType、byteLength、sha256）、append（offset、base64 data，解码最多 64 KiB）、finish。重试 begin 返回 received 或已完成的 attachment |
| GET /api/attachments/{id} | 取原件；手机复用已上传附件缓存实现秒传。跨新操作号的全局摘要查询没有对外入口 |
| 桌面原生图片 | PNG/JPEG/WebP/GIF 校验文件头，单次总预算 512 KiB；未入选项保留附件引用。AI Studio 仅文字 |

[上传账本](../../gateway/storage/attachments.mjs) · [图片预算](../../gateway/adapters/native-images.mjs) · [客户端复用](../../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/chat/attachments/AttachmentDedupCache.kt)

HTML 文档预览上限为 4 MiB。报告内动态选取的本地媒体也按需校验和读取。带前导斜杠的 Windows 盘符路径在文档与媒体入口使用同一解析方式。

### 流与历史回读

| 入口 | 客户端语义 |
| --- | --- |
| GET S/stream | text/event-stream。Last-Event-ID 优先于 after。delta 追加正文，message 交付消息（非 runtime 附带 `documentRefs[]`），messageCorrection 修正文，status 更新轮次、`writable`（含跨窗切模型后恢复与 `holdSessionWrites` 冻结态）及可发送方式，progress/plan 更新步骤，支持独立桌面命令热重载同步 `slashCatalog` |
| 发布与空闲 | Mobile BFF 发布 uiConfig、appUpdate 变动提示，再 GET 对应资源。idle 是 status 的状态值；保活帧为 ping。reset 带 cursorExpired 时重新读取历史和最新游标 |
| GET S/messages?view=tools&messageId=…、GET S/turns/{messageId}/tools | 按实际消息 ID 回读该轮工具与步骤；先看归档可用状态再展示 |
| GET S/context、GET S/telemetry | 从目录摘要到上下文、再到细项按需加载；telemetry 支持 include、agentScope、beforeStep、limit 与 compact，并支持 Codex 与 Antigravity 按原生交互轮次统计与分页回读；续写会话跨日志使用真实压缩事件数并保留调用口径 |
| Antigravity 遥测 | 调用与 Token 总量沿原生父子关系聚合，agents 列出每个代理。上下文占用、窗口、分桶和 compactionCount 属于所查会话自身。SQLite 从原生 CHECKPOINT 读取已完成的压缩与内嵌用量。中继紧凑响应保留各代理的调用和 Token 总量，必要时用 agentsTotalCount 标出完整代理数。 |

[SSE 生产端](../../gateway/http/sse.mjs) · [会话历史](../../gateway/http/session-routes.mjs)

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

[工程代理](../../gateway/bff/apm/workbench-proxy.mjs)

**架构读取接口**　`GET /api/workbench/architecture?project=agent-pocket`，可加 `section` 和 `audience=all`、`human` 或 `agent`（默认 `all`）。目录模式返回 `{ok:true,manifest}`，manifest 保留 schemaVersion、stage、baseline、syncTargets，sections 按 order 排序。human 与 agent 均包含 both。单节返回 `{ok:true,section,markdown}`，section 为该节 manifest 项，markdown 为 UTF-8 切片原文。客户端按 renderKind 选展示组件，按 sha256 校验正文。

沿用移动鉴权；无凭据 401，缺项目或非法受众 400，未知项目、未知节或受众筛除该节 404。使用 ETag / If-None-Match 支持 304。只从清单按 id 查文件，已纳入 `mobile-v2.6` 路由白名单与 [架构读取路由](../../gateway/bff/architecture-routes.mjs)。

### 客户端本地配置与缓存策略

| 能力 | 行为与边界 |
| --- | --- |
| 中英文原地切换 | 支持 `system` / `zh` / `en` 三档配置（持久化键 `app_language`），通过更新 Compose `LocalConfiguration`、`LocalContext` 与 `LocalResources` 在应用内原地生效，保留当前页面与会话阅读位置。见 [语言切换](../../android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/theme/prefs/AppLanguage.kt) |
| 会话本地缓存保留 | 支持 7 天、14 天（默认）、30 天与不限（`0`）四档未打开清理窗口（持久化键 `session_cache_retention_days`），目录头上限 300 条、正文与骨架安全上限 500 条；保留窗口内打开过的会话按时长免清理，超出安全上限时再淘汰最久未打开项。见 [缓存保留策略](../../android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/theme/prefs/SessionCacheRetention.kt) |
| 原生权限命名与风险图标 | 聊天顶栏和权限面板透传 Codex 与 Antigravity 平台原生命名，统一按只读锁 / 平衡盾 / 高权限警示盾三态语义色呈现。见 [权限胶囊](../../android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/chat/chrome/ComposerPermissionPill.kt) |

### OTA 与热配置

| 入口 | 校验与恢复 |
| --- | --- |
| GET /api/app/updates/current | 默认 stable，dev 清单、APK 与差分 URL 带 ?channel=dev。两频道独立签发且鉴权相同。客户端先核对包名、版本和签名证书指纹，再按已安装基线选择下载 |
| GET/HEAD /api/app/updates/{versionCode}/apk、/api/app/updates/{versionCode}/delta/{sha256} | Range、ETag、If-Range 支持续传。差分还原后校验完整 APK 的摘要、包信息与签名证书；差分不可用时走全量 |
| GET /api/app/ui-config | 获取选定频道的签名配置（dev 带 ?channel=dev），按频道独立修订应用。客户端用 ETag 条件读取，内容未变返回 304 空正文，尚未发布返回 404 |
| GET /api/app/themes/{sha256}.json | 已签 UI 的 layout.themeFile 引用本频道不可变主题文件。dev 带 ?channel=dev；沿用 App Key 和设备签名，200 返回最多 65536 字节的原始 UTF-8 JSON，ETag 为带双引号的文件 SHA-256，304 正文为空 |

[移动路由](../../gateway/bff/routes.mjs) · [下载处理](../../gateway/bff/app-releases.mjs) · [端侧更新](../../android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/update/)

### v0.1.13 – v0.1.15 接口补充
- `GET /api/agents/sessions?archivedOnly=true`：返回已归档会话分页列表，支持 `q` 标题搜索与跨主机聚合（端侧主机池层缓存 60s 秒开，支持下拉强刷与归档/恢复即时失效）。
- `GET /api/agents/sessions`：响应补充 `platformCounts`（截断 `limit` / `updatedAfterMs` 之前的全量非归档按平台计数），避免低频平台被首页时间窗/页数截断后误显示 0 会话；端侧进入单平台页或平板平台筛选时按 `agent=<platform>` 懒加载该平台完整近期历史。
- `GET /api/agents/platforms`、`POST /api/agents/platforms/{id}/launch-bridge` 与 `/setup` `POST /__agent_pocket/setup/browser-bridge/launch`：平台描述符透传通用 `browserBridge`（`supported` / `configured` / `connected` / `launchable`）状态，并在电脑 `/setup` 步骤 3 与手机/平板平台详情页提供一键拉起已配置专用浏览器的无参受控入口（纳入移动路由白名单，支持局域网与 Tailscale）；Windows 端拉起专用浏览器与桌面端应用时统一通过 `CREATE_BREAKAWAY_FROM_JOB` 脱离父网关内存 Job 围栏。
- `GET S/messages?view=document`：同步支持 Markdown 内嵌本地图片与离线 `.html` 沙盒报告读取，预览子目录放行 `exports` / `review_bundle` 且支持在 `/setup` 常规设置直接增配 `defaultWorkspaces`；HTML 同目录相对引用的图片与配套 CSS/JS/SVG 资产自动签发随单 `embeddedMedia` / `companionAssets` 授权，大于 512 KiB 的自包含 HTML 内联 `data:image/...;base64,...` 自动外置为 `__pocket_inline/<hash>.<ext>` 避免正文截断；图片/视频预览采用独立 LRU 缓存池并支持大视频自动转码流式透传。
- `GET /api/agents/sessions/:id/messages`：支持 Codex 回复内联图片引用与 Antigravity `carousel` 多图/GitHub Alerts 富文本投影。
- `GET /__agent_pocket/setup/status`、`GET /__agent_pocket/setup/update-check`、`POST /__agent_pocket/setup/update-apply`：环回 `/setup` 专属状态与便携包 2 MB 轻量更新接口，提供手机首次扫码连上实时回执与 SHA-256 校验原地热更新（保留 `runtime/` 与 `gateway.json`）。
