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

On Android, `MainActivity` hosts Compose screens wired to a ViewModel and domain controllers (`SessionSendController`, history, updates, and settings) backed by HTTP/SSE and local SQLite persistence. [Host assembly](../../gateway/host.mjs)

```mermaid
flowchart TD
  ui["Compose Screens & Skins"] --> vm["ViewModel / UiState"]
  vm --> c["Domain Controllers"]
  c --> io["HTTP / SSE / Local SQLite"]
```
