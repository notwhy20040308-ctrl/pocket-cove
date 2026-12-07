# Pocket Cove APM (`packages/apm`) Contributor Guide

- **Layering Boundaries (`tests/test_layering_boundaries.py`)**:
  - `apm/domain/` <- `apm/storage/` <- `apm/executors/` <- `apm/api/` (unidirectional imports only).
  - Never hardcode local drive paths, private project names, gateway keys, or platform names inside `apm/domain`, `apm/storage`, or core `apm/executors`.
- **Gateway Decoupling**:
  - `gateway/bff/apm/` remains self-contained and only talks to APM via standard loopback HTTP + Bearer token referenced by `apmConnectionFile` (or falls back to its built-in SQLite ledger when unset).
  - Provisioning is handled cleanly via `packages/apm/up.mjs` (`npm run apm:up` / `npm run apm:local`).
- **Verification**:
  - Run `python -B -X utf8 -m pytest -q` inside `packages/apm`.
  - Keep `var/`, `deliveries/`, SQLite files, logs, and `connection.json` untracked via `.gitignore`.
