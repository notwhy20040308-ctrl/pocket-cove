# AgentPocket Model Settings Contract

A unified session API exposes per-session model and reasoning settings across adapters. Each platform adapter reports its available options, current selection, and write capability; the gateway normalizes fields and error semantics.

## Mobile Response Fields

`GET /api/agents/sessions/:id/model-settings` returns:

| Field | Meaning |
| --- | --- |
| `current {modelId, thinking}` | Native saved configuration (`null` when unknown). |
| `options [{id, label, thinking, defaultThinking?}]` | Native model or profile choices with optional `inputTypes` and `contextWindowTokens`. |
| `scope` | `session` affects the current session; `runtime` affects subsequent replies of that runtime instance. |
| `effective` | `next_turn` saves for upcoming turns; `native` delegates application to the underlying platform. |
| `controls.model` | `select`, `read_only`, or `unsupported`. |
| `controls.thinking` | `select` (independent), `profile` (bundled with model profile), `read_only`, or `unsupported`. |
| `availability` | `available`, `read_only`, `unavailable`, or `unsupported`. |
| `revision` & `writable` | Optimistic concurrency revision returned by the adapter; `writable` indicates whether `PATCH` is allowed. |
| `lastExecution` | Included when `?observed=1` is passed and native telemetry recorded the last executed model. |

`PATCH /api/agents/sessions/:id/model-settings` accepts `{ revision, modelId?, thinking? }` with at least one change. Switching models preserves a compatible thinking level or falls back to the model default. Stale revisions return `409`; invalid combinations return `422`.

## Built-in Adapters

| Platform | Behavior |
| --- | --- |
| Codex | Reads native `model/list` and thread configuration from the desktop App Server owner; allows saving while idle and verifies via read-back. |
| Antigravity | Reads native IDE model profiles and current session selection; writes are supported when the native IDE session accepts updates. |
