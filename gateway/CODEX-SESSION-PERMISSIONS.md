# Codex 会话权限（ISS-252）

`GET /api/agents/sessions/{urlEncodedSessionId}/permissions` 与同路径 `PATCH` 使用常规 AgentPocket App Key。会话键应保留 `codex:` 前缀，包括托管实例前缀（如有）。两个请求均无查询参数，响应使用 `Cache-Control: no-store`。

```json
{
  "scope": "session",
  "sandbox": "workspace-write",
  "approvalPolicy": "on-request",
  "permissionMode": "approval",
  "options": {
    "sandbox": ["read-only", "workspace-write", "danger-full-access"],
    "approvalPolicy": ["on-request", "untrusted", "never"]
  },
  "writable": true,
  "effective": "next_turn",
  "revision": "0123456789abcdef0123456789abcdef",
  "source": "owner",
  "namedProfile": null,
  "reason": null,
  "lastTurn": {
    "turnId": "01a22100-0000-7000-8000-000000000001",
    "observedAt": "2026-12-01T11:23:59.146Z",
    "sandbox": "read-only",
    "approvalPolicy": "never",
    "permissionMode": "readonly"
  }
}
```

- `source=owner` / `effective=next_turn` 表示原会话的 App Server 已确认后续轮默认设置。当前轮继续遵循启动时的策略。桌面选择或下一次桌面 `turn/start` 带显式覆盖时，以原生后续通知为准。
- `source=rollout` / `effective=last_turn` 表示从原生执行记录读出的最近一轮；`source=creation` / `effective=at_creation` 表示线程原生创建回包中的设置；`source=unknown` / `effective=unknown` 表示暂无可用证据。三种视图均只读，`revision=null`。没有执行记录时，`lastTurn=null`。未知字段返回 `null`。
- `permissionMode` 支持 `readonly`、`workspace`、`approval`、`full` 和 `null`。原生历史可能返回 `sandbox=external-sandbox`、`approvalPolicy=granular|on-failure|unless-trusted`；可写值仅来自 `options`。 `namedProfile` 是当前所有者报告的原生配置 ID，可能为空。
- `reason` 供客户端解释禁用状态。旧桥为 `PERMISSIONS_OWNER_UPGRADE_REQUIRED`，桥离线或缺所有者为 `PERMISSIONS_OWNER_UNAVAILABLE`，线程未加载或当前桥尚未收到设置快照为 `PERMISSIONS_OWNER_SNAPSHOT_MISSING`，另有 `SESSION_ARCHIVED` 和 `SESSION_WRITES_HELD`。

## 保存

将 GET 返回的 `revision` 原样放入 `expectedRevision`。沙箱、审批可各自修改，也可一起提交。批准新权限后重新 GET；对于同一次请求的网络重试，保留原操作编号和原请求体。

```json
{
  "operationId": "permissions-qa-20261201-01",
  "expectedRevision": "0123456789abcdef0123456789abcdef",
  "sandbox": "workspace-write",
  "approvalPolicy": "on-request"
}
```

| HTTP | 行为 |
| --- | --- |
| 200 | GET 读取实时或只读视图。PATCH 返回原生确认的视图，幂等重放附 `replayed: true`。通过 GET 读取有并发修改时的最新值。 |
| 400 | 权限接口收到查询参数（INVALID_PERMISSIONS_QUERY）。 |
| 401 | 缺失或无效的 App Key。 |
| 404 | 会话不存在，或平台未提供该接口。 |
| 409 | 原生 revision 已变化（`PERMISSIONS_CHANGED`）、原桥离线、需要升级、会话归档或操作编号冲突（`OP_CONFLICT`）。跨网关重启的未决提交可返回 `SESSION_CHANGE_UNCERTAIN`，此时先回读。 |
| 422 | `INVALID_PERMISSIONS` 表示字段不符合契约。`PERMISSIONS_REJECTED` 表示原生拒绝设置。 |
| 502 | `PERMISSIONS_UNCONFIRMED` 表示原生回执或更新通知未确认。通过 GET 和 `GET /api/operations/{operationId}` 核对。 |
| 503 | 网关切换暂缓写入（`SESSION_WRITES_HELD`）。 |

## 原生来源与采用

- `thread/start`、`thread/resume` 的顶层响应携带权限。`thread/read` 确认会话与加载状态；它的 Thread 结构没有权限。网关建窗后，更新桥取同一新线程的原生设置快照并转给桌面 renderer，使会话设置在首轮前可见。原生 `thread/settings/update` 返回空对象，通过随后同线程的 `thread/settings/updated` 核验并同步给桌面。更新只改变下一轮默认权限。`thread/queue/add` 沿用该默认设置。
- `turn_context` 是实际轮次的记录。`state_5.sqlite` 表示索引快照，首轮前可记录默认权限，未必同步反映一次即时设置。桌面 renderer 的主机权限选择是桌面偏好，`heartbeat-thread-permissions-by-id` 是桌面自己的会话快照。两者都不作为网关执行权限证据。
- 遥测 `environment.permission` 使用同一口径，附 `permissionSource` 与 `permissionEffective`，有可核对的活动轮记录时标为 `active_turn`。修改结果立即在 PATCH 回包可见，移动端据此更新显示。
- 网关更新与 Codex 桌面所有者独立。现役桥没有 `permissionSettingsVersion=1` 时，网关继续读已有执行证据，拒绝写入。启用写入需要原桌面进程下一次正常启动时加载完整网关制品下的 `gateway/tools/codex-desktop-control/stdio-bridge.mjs`，其中包含同目录的 `permission-owner.mjs` 及它依赖的模块。活动 Codex 桌面不因网关采用而重启。
