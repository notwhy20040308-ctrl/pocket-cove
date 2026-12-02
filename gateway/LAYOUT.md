# Gateway Directory Layout

`main.mjs` starts the combined gateway host (`host.mjs` + `create-gateway.mjs`). Callers that only need session execution, receipts, telemetry, and quota can assemble `create-agent-control.mjs` directly.

- `http/`: Authentication, route dispatch, JSON responses, and SSE streaming.
- `bff/`: Mobile aggregation routes (project timeline, notifications, usage recaps, OTA releases, architecture viewer).
- `application/`: Platform-agnostic session coordination, delivery, run progress, telemetry, model settings, pending interactions, and rich media.
- `contracts/`: Shared contracts for platform ports, session keys, operation keys, mobile routes, and model parameters.
- `core/`: Platform registry (`platform-registry.mjs`).
- `adapters/`: Built-in platform adapters (`codex/`, `antigravity/`), shared history/tool-trace projections (`history/`), and recap source wiring (`recap-sources.mjs`).
- `recap/`: Background usage recap aggregation and storage.
- `storage/`: SQLite stores (operations, session mutations, pins, project overrides, pending interactions, model profiles, host ownership) and attachment/media storage.
- `tools/`: Optional desktop helper tools (`codex-desktop-control/`).

| Responsibility | Primary Entry | Related Modules |
| --- | --- | --- |
| Create, send, receipts | `http/session-commands.mjs` | `application/session-creation.mjs`, `application/session-delivery.mjs`, adapter `session-commands.mjs` |
| Codex adapter | `adapters/codex/adapter.mjs` | Desktop control, RPC, rollout reader, account & telemetry worker |
| Antigravity adapter | `adapters/antigravity/adapter.mjs` | Native API, trajectory source, transcript reader, subagents & usage |
| Persistence & media | `storage/` | Operations ledger, attachments, pins, rich-media worker |
| Mobile BFF | `bff/routes.mjs` | `bff/project-timeline.mjs`, `bff/recap-routes.mjs`, `bff/app-releases.mjs`, `bff/notifications.mjs` |

## AgentBus Loopback API

When `agentBusUrl` and a dedicated `runtimeToken` are configured, the gateway exposes `/api/runtime/v1/*` on loopback (`127.0.0.1`) authenticated via `Authorization: Bearer <runtimeToken>`. Mobile clients connect to the primary listener (`:8899`) with `X-Pocket-App-Key`.
