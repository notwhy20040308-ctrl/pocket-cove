## Contributor Quick Reference

- Run commands from the repository root (`package.json`).
- Core gateway assembly: `gateway/main.mjs`, `gateway/host.mjs`, `gateway/create-gateway.mjs`, `gateway/create-agent-control.mjs`.
- HTTP and auth layer: `gateway/http/server.mjs`, `gateway/http/runtime-routes.mjs`, `gateway/http/session-commands.mjs`, `gateway/http/session-routes.mjs`.
- Platform contracts & adapters: `gateway/contracts/platform-port.mjs`, `gateway/adapters/codex/`, `gateway/adapters/antigravity/`.
- Run all gateway tests: `npm test` (or `node --test tests/gateway-layering-boundaries.test.mjs`).
- Start the gateway with a custom config: set `AGENT_POCKET_CONFIG` to your `gateway.json` and run `npm start`.
- Keep personal secrets, `gateway.json`, and runtime SQLite files outside the Git repository.
