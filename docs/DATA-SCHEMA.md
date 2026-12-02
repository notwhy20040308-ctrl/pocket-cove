# AgentPocket Data Schema & Contracts (v0.3)

Scope: `gateway/` and `android-compose/`  
See [Core API Contracts](architecture/05-core-api-contracts.md) for HTTP endpoints and SSE semantics.

---

## 1. Identifiers & Time Standard

### Canonical Keys
- **Session ID (`sessionId`)**: `<platform>:<nativeSessionId>`, where `platform ∈ {"codex", "antigravity"}`.
- **Project ID (`projectId`)**: Lowercase kebab-case identifier (e.g. `agent-pocket`, `my-app`); workspace paths are normalized with forward slashes `/` and lowercased on Windows.
- **Operation ID (`operationId`)**: Client-generated UUID v4 (legacy alias `clientOpId` accepted when identical), used as the idempotency and receipt lookup key.
- **Attachment ID (`attachmentId`)**: `att-YYYYMMDD-<uuid>`.
- **Timestamps**: Wire format uses ISO-8601 UTC strings (`updatedAt` / `createdAt` / `observedAt`), accompanied by integer milliseconds (`timestampMs`) on timeline/sorted views.

### Display Title Precedence
The gateway computes `displayTitle` (mirrored to `title`) in strict order:
1. `customAlias`: Configured in `gateway.json` (`customAliases`).
2. `platformTitle`: Native session title (Codex session index / desktop title, Antigravity summary title).
3. `cleanedFirstPrompt`: First user message stripped of prompt boilerplate wrappers (truncated to 32 chars).

---

## 2. Core Entities

### `ConnectionStatus`
```json
{
  "online": true,
  "via": "lan",
  "observedAt": "2026-01-01T08:00:00.000Z",
  "stale": false
}
```

### `Project` & `ProjectTimeline`
```json
{
  "id": "agent-pocket",
  "name": "AgentPocket",
  "color": "#26A69A",
  "activeCount": 1,
  "sessionCount": 3,
  "milestoneCount": 0,
  "updatedAt": "2026-01-01T08:00:00.000Z",
  "timestampMs": 1767254400000
}
```
Project grouping uses `projectPeers` in `gateway.json` (and optional manual overrides in `session-projects.sqlite`) for directory organization only; it does not grant write permissions.

### `Session`
```json
{
  "id": "codex:00000000-0000-4000-8000-000000000001",
  "agent": "codex",
  "nativeId": "00000000-0000-4000-8000-000000000001",
  "title": "Example Session",
  "displayTitle": "Example Session",
  "status": "idle",
  "writable": true,
  "capabilities": ["read", "send", "observe"],
  "preview": "Ready for the next step...",
  "updatedAt": "2026-01-01T08:00:00.000Z",
  "timestampMs": 1767254400000,
  "project": { "id": "agent-pocket", "name": "AgentPocket", "color": "#26A69A" }
}
```
- `status ∈ {"running", "waiting", "idle", "error"}`
- `capabilities`: `read | send | observe | steer | interruptTurn | emergencyStop | archive | pin | modelSettings | accountQuota | sessionContext | sessionTelemetry`

### `Attachment`
- Fields: `id`, `name`, `mediaType`, `kind ("image"|"file")`, `byteLength (<= 20MB)`, `sha256`, `url`, `thumbUrl`, `createdAt`.
- **Retention**: Stored under the configured `attachmentsDirectory` (`~/.agent-pocket/attachments/YYYY-MM/` by default). Orphaned uploads older than 24 hours are swept automatically; default total quota is 2 GiB (oldest unreferenced files evicted first).

### `Receipt` (Six-State Idempotent Delivery Machine)
```json
{
  "operationId": "00000000-0000-4000-8000-000000000002",
  "sessionId": "codex:00000000-0000-4000-8000-000000000001",
  "state": "queued",
  "nativeRef": "00000000-0000-4000-8000-000000000003",
  "reasonCode": "",
  "updatedAt": "2026-01-01T08:00:01.000Z"
}
```
| `Receipt.state` | Legacy `status` | Client Meaning |
| --- | --- | --- |
| `accepted` | `waiting` | Received by gateway |
| `queued` | `waiting` | Queued for delivery |
| `applied` | `running` | Picked up by native session |
| `completed` | `final` | Terminal success |
| `uncertain` | `waiting` | Delivery outcome pending reconciliation; poll `GET /api/operations/:operationId` without generating a new ID |
| `rejected` | `error` | Rejected with `reasonCode` (`NODE_OFFLINE`, `READ_ONLY`, `CONFLICT_PAYLOAD`, `UNAUTHORIZED`) |

- **Coalescing**: While a session is busy or idle, consecutive plain-text `queue` submissions sharing the same model profile can be coalesced (2–8 items, max 16 KiB UTF-8) into one native dispatch while preserving individual `operationId` receipts and `coalescedBatchId`.

### `StreamTelemetry` & SSE Cursor Reset
- `GET /api/timeline?view=session-telemetry&include=steps` reports per-call duration (`durationMs`, `durationBasis="codex_request_to_usage"`) alongside turn duration (`turnDurationMs`).
- `GET /api/agents/sessions/:id/stream` emits `message`, `delta`, `status`, `telemetry`, `activity`, `ping`, and `reset` (when a cursor expires with `cursorExpired: true`).

---

## 3. Transport Authentication

- **Loopback / LAN**: Authenticated with `X-Pocket-App-Key` (or `Authorization: Bearer <appKey>`).
- **AgentBus Loopback (`agentBusUrl`)**: Restricted to `127.0.0.1` with a dedicated `runtimeToken` (`Authorization: Bearer <runtimeToken>`).
