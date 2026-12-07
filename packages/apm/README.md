# Pocket Cove APM (`packages/apm`)

Decoupled, local-first **AI Project Manager (APM)** companion service and CLI for Pocket Cove (`Apache-2.0`).

- **Standalone Mode**: Run `APM.cmd` / `OPEN.cmd` / `AGENTBUS.cmd` directly from `packages/apm` using an isolated local ledger under `var/ledger/` (ignored by Git).
- **Gateway BFF Companion Mode (`npm run apm:up`)**: Connect this APM service to the Pocket Cove gateway (`gateway/bff/apm/`) so the mobile client and gateway `/api/workbench/*` routes switch seamlessly from the built-in minimal ledger to the full APM Issue/Idea/Batch/Swarm engine.

---

## Quick Start with Pocket Cove Gateway

From the repository root (requires Python 3.11+ with dependencies in `packages/apm/requirements-gui.txt`, and an initialized gateway config via `START.cmd` or `npm run init`):

```bash
# Install Python dependencies
python -m pip install -r packages/apm/requirements-gui.txt

# Start APM HTTP service and wire gateway.json (apmConnectionFile)
npm run apm:up
```

Restart the gateway (`START.cmd` or `npm start`) so `workbenchHub` and `workbenchProxy` load the external `apmConnectionFile`.

To switch back to Pocket Cove's built-in lightweight SQLite ledger without deleting your APM data:

```bash
npm run apm:local
```

---

## CLI & Standalone Usage

```bash
# Check service version / health
./APM.cmd version

# Register a project & manage issues/ideas/batches
./APM.cmd projects
./APM.cmd issue list --project sampleapp --open --table
./APM.cmd idea list --project sampleapp
./APM.cmd batch create --project sampleapp --title "Release Train 1" --issue ISS-001

# Open local Web Workbench (defaults to http://127.0.0.1:8766/)
./OPEN.cmd

# Direct zero-ledger RuntimeBus control plane CLI
./AGENTBUS.cmd platforms --text
./AGENTBUS.cmd sessions --limit 20 --text
```

All launchers respect relative paths and environment variables (`PYTHON`, `APM_LEDGER_ROOT`, `APM_PORT`, `APM_CONNECTION`, `AGENTBUS_CONFIG`, `AGENT_POCKET_CONFIG`) with zero hardcoded machine paths.

## Architecture & Tests

- `apm/domain/`: pure rules, FSMs, views, DAG validation (zero SQLite/HTTP/subprocess imports)
- `apm/storage/`: SQLite stores, history/sync stores, outbox, swarm leases
- `apm/executors/`: `RuntimeBusClient`, Git worktree Saga, watchdog, release verification
- `apm/api/`: FastAPI HTTP service & CLI subcommands

Run the full test suite:

```bash
cd packages/apm
python -B -X utf8 -m pytest -q
```
