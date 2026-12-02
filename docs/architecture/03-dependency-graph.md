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

- HTTP/BFF parses requests and enforces auth; `application/` coordinates sessions through `contracts/platform-port.mjs`; concrete adapters are wired at startup in [create-gateway.mjs](../../gateway/create-gateway.mjs). Layering is verified by [gateway-layering-boundaries.test.mjs](../../tests/gateway-layering-boundaries.test.mjs).
- The mobile listener (`:8899`) rejects `/api/runtime/v1/*`; the optional AgentBus listener accepts loopback requests with a dedicated Bearer `runtimeToken` ([runtime-routes.mjs](../../gateway/http/runtime-routes.mjs)).
- Ordinary JSON requests are capped at 128 KiB and SSE reconnects resume from `Last-Event-ID`.
