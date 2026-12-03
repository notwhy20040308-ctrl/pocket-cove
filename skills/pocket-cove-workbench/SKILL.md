---
name: pocket-cove-workbench
description: >-
  Standard Operating Procedure (SOP) for AI coding agents using Pocket Cove's built-in Engineering Hub (local SQLite or optional Docker workbench): managing separated Issues & Ideas, running L1/L2/L3 Batch release trains, recording verification evidence, and keeping mobile & PC state safely synchronized via /api/workbench/*.
---

# Pocket Cove Engineering Hub SOP (Issues · Ideas · Batch Trains)

Use this skill whenever an AI agent (Codex, Antigravity, Claude Code, etc.) collaborates with a human through **Pocket Cove**'s built-in **Engineering Hub** — keeping bugs, feature ideas, verification evidence, and release batches structured on the local machine instead of buried in chat scrollback.

## 1. Connect & Guard Binding (Prevent Cross-Host / Mode Drift)

1. Read the local gateway configuration from `~/.agent-pocket/gateway.json` (or `AGENT_POCKET_CONFIG`):
   - Base URL: `http://127.0.0.1:<port>` (default `8899`)
   - Auth header: `X-Pocket-App-Key: <appKey>` (never commit or print `appKey`)
2. Check Engineering Hub status before any write:
   - `GET /api/workbench/hub` → returns `{ gatewayId, mode: "local" | "external", status: "disabled" | "ready" | "unavailable", enabled }`.
   - Only `status == "ready"` confirms a readable ledger (`workbench-local.sqlite` in the gateway runtime directory, or an optional Docker ledger started via `node deploy/workbench/up.mjs`).
   - If `enabled == false` and the user asked to activate Engineering Hub, send `POST /api/workbench/hub/enable` with `{}`.
3. **Always send binding guard headers on `/api/workbench/*` reads & writes**:
   - `X-Pocket-Expected-Gateway-Id: <gatewayId>`
   - `X-Pocket-Expected-Hub-Mode: <mode>`
   - A mismatch returns HTTP `409` so an agent can never silently write into the wrong machine or wrong ledger.

## 2. Issue vs. Idea Separation SOP

Keep **divergent exploration** strictly separated from **convergent bug/delivery tracking**:

- **Idea Pool (`IDEA-*`)** — Lightweight capture for unrefined thoughts, UX sparks, or future features:
  - Lifecycle: `inbox → exploring → planned → shipped | parked`.
  - Endpoints:
    - `GET /api/workbench/ideas?project=<slug>`
    - `POST /api/workbench/ideas` (`{ project, title, notes, tags }`)
    - `PATCH /api/workbench/ideas/{id}` (`{ status, notes }`)
  - **Promote when committed**: `POST /api/workbench/ideas/{id}/promote` atomically creates a tracked `ISS-*` Issue and marks the Idea `planned` with `promoted_to`.
- **Issue Ledger (`ISS-*`)** — Convergent, verifiable work items with severity (`p0` | `p1` | `p2`):
  - Endpoints:
    - `GET /api/workbench/issues?project=<slug>&open=true`
    - `POST /api/workbench/issues` (`{ project, title, severity, module, description }`)
    - `PATCH /api/workbench/issues/{id}` (`{ status, dispatch_state, assignee_session_id, assignee_label, fixed_commit, evidence_ref }`)
  - **Fact-driven status discipline**:
    - Never invent a fake "in progress" status with no active work behind it.
    - Always attach concrete `fixed_commit` (short Git SHA) and `evidence_ref` (test command / verification artifact path) when marking work ready for review or acceptance.

## 3. Batch Release Train SOP (L1 / L2 / L3 Test Decoupling)

Instead of running heavy full-suite regression after every tiny fix, group related issues into a **Batch (`BATCH-*`)** and move through three decoupled quality gates:

1. **Collect (`collecting`)**:
   - `POST /api/workbench/batches` with `{ project, title, issue_ids: ["ISS-1", "ISS-2"] }` (only `open` issues in the same project can join; joined issues automatically transition to `in_batch`).
   - Add/remove issues before freeze via `POST /api/workbench/batches/{id}/issues`.
2. **L1 Targeted Fast Check (`developing`)**:
   - Run focused unit/component checks for each issue and record via `POST /api/workbench/batches/{id}/l1` (`{ issue_id, passed: true, summary, commit }`).
   - Passing L1 moves that issue to `fixed_unverified`.
3. **Freeze Gate (`frozen`)**:
   - `POST /api/workbench/batches/{id}/freeze` locks the batch membership and candidate digest once **every** issue has a passing L1 check (incomplete L1 returns HTTP `409`).
4. **L2 Full Regression & Independent Review (`verifying`)**:
   - Run full regression tests + diff review, then post `POST /api/workbench/batches/{id}/verify` (`{ passed, command, evidence, verdict, failed_issue_ids }`).
   - Passing L2 transitions all issues in the batch to `verified`.
   - Failing L2 resets **only** `failed_issue_ids` so clean fixes in the same batch are preserved.
5. **L3 Release Smoke & Atomic Close (`released`)**:
   - After building/deploying the candidate and running a live smoke check, post `POST /api/workbench/batches/{id}/release` (`{ passed: true, version, await_acceptance, evidence }`).
   - Atomically moves all issues in the batch to `pending_acceptance` (for human verification) or `closed`.

## 4. Concrete API Examples

Ready-to-run `curl` and Node.js examples for every step live in [references/api-examples.md](references/api-examples.md).
