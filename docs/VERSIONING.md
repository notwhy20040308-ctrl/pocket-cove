# AgentPocket Versioning

This repository manages the Node.js gateway and the Android Compose client for AgentPocket.

| Module | Source Entry | Versioning |
| --- | --- | --- |
| Gateway | [gateway/](../gateway/) & [package.json](../package.json) | SemVer (`0.1.0`) |
| Android App | [android-compose/](../android-compose/) | `versionName`, `versionCode`, APK SHA-256 |

## Runtime Data & Secrets

- Keep `gateway.json`, signing keystores, runtime SQLite files, and uploaded attachments outside the Git repository (default data directory: `~/.agent-pocket/`).
- Automated tests run in temporary directories and do not modify your local `~/.agent-pocket/` state.
