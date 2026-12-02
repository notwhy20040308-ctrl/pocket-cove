## Usage & Troubleshooting Guide

Open a session on your phone, type a message, and tap send. The client stores a local draft and a stable `operationId`, submits the request to your local gateway, and tracks the delivery receipt while streaming live updates over SSE.

### Connecting Safely

| Setup | What to Check | Recovery |
| --- | --- | --- |
| Localhost (dev / emulator) | Gateway running on `127.0.0.1:8899`, matching `X-Pocket-App-Key` | Check `GET /api/health` with your configured `appKey` |
| Home LAN | Both devices on the same network, `lanHost` set to the host's private IPv4 address (e.g. `192.168.x.x`), firewall allows port `8899` | Verify `lanHost` in `gateway.json` and re-run connection test |
| VPN / Private Tunnel | Tunnel reaches `127.0.0.1:8899` and forwards `X-Pocket-App-Key` without buffering SSE | Disable proxy response buffering for `/stream` endpoints |

### Delivery & Recovery Tips

- If the network drops mid-send, poll `GET /api/operations/{operationId}` instead of generating a new ID to avoid duplicate turns.
- When `holdSessionWrites: true` is enabled during maintenance, read endpoints and receipt lookups stay available while new writes return `503`.
- Keep backups of your `~/.agent-pocket/gateway-runtime/` directory before major upgrades.
