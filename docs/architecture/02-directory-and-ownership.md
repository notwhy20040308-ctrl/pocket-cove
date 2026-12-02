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
