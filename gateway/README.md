# AgentPocket Gateway

See [LAYOUT.md](LAYOUT.md) for module layout and [MODEL-SETTINGS-CONTRACT.md](MODEL-SETTINGS-CONTRACT.md) for per-session model configuration.

## Connect two computers

Open [the pairing utility](tools/device-handoff/pair.pyw) on the sending computer. Import a pairing link file from the other gateway, or select its gateway configuration and enter a reachable address. Save a contact with the full target session ID. Importing a profile does not send a message. See the [multi-device workspace guide](../docs/specs/multi-device-workspace.md).

## Requirements & Quick Start

- **Runtime**: Node.js `>=22.13.0` (built-in `node:sqlite`). Optional Python 3 + Pillow (`gateway/storage/rich-media-requirements.txt`) for inline image thumbnails.
- **Configuration**: Copy [config/gateway.example.json](../config/gateway.example.json) to `~/.agent-pocket/gateway.json` (or set `AGENT_POCKET_CONFIG=/path/to/gateway.json`) and replace `appKey` with a random secret of at least 16 characters.
- **Start**: `npm start` (runs `node gateway/main.mjs`). Default listener is `127.0.0.1:8899`. You can override the listener via `AGENT_POCKET_HOST` and `AGENT_POCKET_PORT`.
- **Auth**: Every `/api/*` route (including `GET /api/health`) requires `X-Pocket-App-Key` or `Authorization: Bearer <appKey>`.

## Built-in Platform Adapters

| Platform | Source & Behavior |
| --- | --- |
| `codex` | Reads local Codex session index and rollout JSONL logs by byte cursor; dispatches messages through Codex CLI or desktop App Server transport |
| `antigravity` | Reads Antigravity transcripts and trajectory snapshots; supports sending via configured native Agent API or loopback delivery bridge |

## Configuration Reference (`gateway.json`)

- `host` (default `"127.0.0.1"`): Bind address for the mobile API listener. Use `lanHost` (private IPv4) if you want an additional LAN listener restricted to `/api/*`.
- `port` (default `8899`): HTTP listening port.
- `appKey` (required, >=16 chars): Shared secret authenticating API requests.
- `runtimeDirectory`, `attachmentsDirectory`, `recapDirectory`: Relative (resolved next to `gateway.json`) or absolute paths for SQLite state, uploads, and usage recaps.
- `defaultWorkspaces`: Array of local workspace directories offered when creating new sessions and allowed for default rich-media artifact roots.
- `projectPeers`: Optional map of session IDs to project labels, e.g. `{"codex:session-id": {"id": "my-project", "name": "My Project"}}`.
- `customAliases`: Optional map of session IDs to custom display titles.
- `antigravityBridge`: Optional loopback delivery bridge `{ "url": "http://127.0.0.1:PORT", "sessions": ["..."], "key": "..." }`.
- `antigravityAgentApi`: Optional IDE Agent API settings (`daemonDirectory` or `connectionFile`).
- `codexCommandTransport`: `"cli"` (default) or `"app-server"`.
- The paired app reads `GET /api/workbench/hub` and sends `POST /api/workbench/hub/enable` with `{}` to opt in. Both return `gatewayId`, `mode` (local/external), `status` (disabled/ready/unavailable) and `enabled`. Only ready confirms a readable ledger. Send `X-Pocket-Expected-Gateway-Id` and `X-Pocket-Expected-Hub-Mode` with ledger reads and writes to bind them to the intended computer and provider mode. A mismatch returns HTTP 409. Local data lives in `workbench-local.sqlite` in this gateway's runtime directory.
- `apmConnectionFile` (optional, default `null`): select an external APM using a local loopback connection JSON (`{ "url": "http://127.0.0.1:PORT", "token": "..." }`). A configured external APM keeps ownership of its records during outages. To back up a local instance, include its ledger and `workbench-local.enabled` marker in the gateway backup.
- `apmProxyTimeoutMs` (optional): Upstream timeout in milliseconds for APM workbench requests (default `10000`).
- `apmIdeaProjectRefs` (optional): Project-key to APM reference aliases map for idea listing/normalization.

## Core Capabilities

- **History & Streaming**: Paginated history defaults to 20 turns (max 50, up to 12,000 chars per turn). SSE (`GET /api/agents/sessions/:id/stream`) coalesces message updates over a 200ms window, sends 20s heartbeats, and supports `Last-Event-ID` resume and `reset` on cursor expiry (`HTTP 410`).
- **Idempotent Delivery**: Submissions accept `operationId` (or legacy `clientOpId`) and persist receipts in SQLite (`operations.sqlite`). Reusing an operation ID with the same payload replays the receipt; mismatched payloads return `409 Conflict`.
- **Queue & Steer**: `mode: "queue"` persists queued inputs and supports coalescing consecutive plain-text turns when idle. `mode: "steer"` injects into an active turn when supported by the native owner.
- **Attachments & Rich Media**: `POST /api/attachments` uploads files up to 20 MiB; inline images from configured artifact directories are served as WebP thumbnails/full previews with strong ETags.
- **Telemetry & Usage**: Exposes session context/telemetry (`GET /api/agents/sessions/:id/telemetry`), usage heatmap (`GET /api/timeline?view=usage-heatmap`), and background usage recaps.

## Verification

Run the Node test suite from the repository root:

```sh
npm test
```

## Session Command Entrypoints

- HTTP entry: [http/session-commands.mjs](http/session-commands.mjs)
- Delivery & retry ledger: [application/session-delivery.mjs](application/session-delivery.mjs)
- Creation validation: [application/session-creation.mjs](application/session-creation.mjs)
- Platform contracts: [contracts/session-commands.mjs](contracts/session-commands.mjs), [adapters/codex/session-commands.mjs](adapters/codex/session-commands.mjs), [adapters/antigravity/session-commands.mjs](adapters/antigravity/session-commands.mjs)

## 移动端诊断日志

开发者模式通过 `POST /api/diagnostics/client-logs` 上传 JSON，沿用 App Key。直连 LAN 单次上限为 1 MiB，按整个 UTF-8 JSON 请求体计算。实时日志可按完整行分批发送。

`content` 为必填文本。可同时发送 `deviceId`、`deviceModel`、`appVersion`、整数 `versionCode` 和 `reason`（`manual`、`auto_periodic` 或 `jank_or_offline`）。省略设备 ID 时归入 `unknown`。包含路径字符或超长的设备 ID 使用稳定的摘要文件名。

- `mode: "snapshot"` 为默认值。快照按原始 UTF-8 内容写入，更新同设备的 `-latest.log`，保留最近十份。同一秒连续上传时，文件名追加序号。
- `mode: "stream"` 为每个批次加上 UTC 时间和版本头，追加到 `-live.log`。下一批会使文件超过 2 MiB 时，旧文件轮转为 `-live.prev.log`。

HTTP 200 返回 `ok`、`savedPath`、`bytes`、`mode`、`receivedAt`。`bytes` 是本次写入的字节数，实时模式包含批次头。默认目录是网关配置文件同级的 `client-logs/`，可用 `clientLogsDirectory` 指定其他目录。

## 工作区内的图片与文档

在网关配置文件中可用 `workspaceRoots` 列出项目父目录，例如 `"workspaceRoots": ["/srv/projects"]`。Windows 使用本机绝对路径。会话原生工作目录必须正好是父目录的一级子目录。不会遍历所有项目，也不能从消息里的路径选择另一个项目。单独登记的 `defaultWorkspaces` 仍然有效。

匹配的项目支持 `.evidence`、`docs`、`assets`、`artifacts`、`outputs` 和 `var/previews` 下的图片，以及项目内可预览的 Markdown 和 HTML。显式的媒体和文档范围设置仍优先。配置修改后需重启网关。
