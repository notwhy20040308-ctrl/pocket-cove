# Pocket Cove Engineering Hub — API Examples

All examples read the local gateway port and `appKey` from `~/.agent-pocket/gateway.json` (never hardcode keys in scripts or commit them to Git).

## 1. Check & Enable Engineering Hub

```bash
# Inspect status and obtain gatewayId + mode
curl -s http://127.0.0.1:8899/api/workbench/hub \
  -H "X-Pocket-App-Key: $POCKET_APP_KEY"

# Enable built-in SQLite ledger if currently disabled
curl -s -X POST http://127.0.0.1:8899/api/workbench/hub/enable \
  -H "X-Pocket-App-Key: $POCKET_APP_KEY" \
  -H "Content-Type: application/json" \
  -d "{}"
```

Store `GATEWAY_ID` and `HUB_MODE` (`local` or `external`) from the response and send them on every ledger request below:
- `X-Pocket-Expected-Gateway-Id: $GATEWAY_ID`
- `X-Pocket-Expected-Hub-Mode: $HUB_MODE`

## 2. Capture an Idea & Promote to an Issue

```bash
# Capture a lightweight idea
curl -s -X POST http://127.0.0.1:8899/api/workbench/ideas \
  -H "X-Pocket-App-Key: $POCKET_APP_KEY" \
  -H "X-Pocket-Expected-Gateway-Id: $GATEWAY_ID" \
  -H "X-Pocket-Expected-Hub-Mode: $HUB_MODE" \
  -H "Content-Type: application/json" \
  -d '{"project":"my-app","title":"Add keyboard shortcut cheatsheet","notes":"Show on ? press","tags":["ux"]}'

# Promote IDEA-1 into a tracked Issue
curl -s -X POST http://127.0.0.1:8899/api/workbench/ideas/IDEA-1/promote \
  -H "X-Pocket-App-Key: $POCKET_APP_KEY" \
  -H "X-Pocket-Expected-Gateway-Id: $GATEWAY_ID" \
  -H "X-Pocket-Expected-Hub-Mode: $HUB_MODE" \
  -H "Content-Type: application/json" \
  -d '{"severity":"p1","module":"ui"}'
```

## 3. List Open Issues & Run a Batch Release Train (L1 → Freeze → L2 → L3)

```bash
# List open issues for a project
curl -s "http://127.0.0.1:8899/api/workbench/issues?project=my-app&open=true" \
  -H "X-Pocket-App-Key: $POCKET_APP_KEY" \
  -H "X-Pocket-Expected-Gateway-Id: $GATEWAY_ID" \
  -H "X-Pocket-Expected-Hub-Mode: $HUB_MODE"

# 1) Create batch
curl -s -X POST http://127.0.0.1:8899/api/workbench/batches \
  -H "X-Pocket-App-Key: $POCKET_APP_KEY" \
  -H "X-Pocket-Expected-Gateway-Id: $GATEWAY_ID" \
  -H "X-Pocket-Expected-Hub-Mode: $HUB_MODE" \
  -H "Content-Type: application/json" \
  -d '{"project":"my-app","title":"v1.2 polish batch","issue_ids":["ISS-1"]}'

# 2) Record L1 targeted check
curl -s -X POST http://127.0.0.1:8899/api/workbench/batches/BATCH-1/l1 \
  -H "X-Pocket-App-Key: $POCKET_APP_KEY" \
  -H "X-Pocket-Expected-Gateway-Id: $GATEWAY_ID" \
  -H "X-Pocket-Expected-Hub-Mode: $HUB_MODE" \
  -H "Content-Type: application/json" \
  -d '{"issue_id":"ISS-1","passed":true,"summary":"Unit tests green","commit":"abc1234"}'

# 3) Freeze batch once all L1 checks pass
curl -s -X POST http://127.0.0.1:8899/api/workbench/batches/BATCH-1/freeze \
  -H "X-Pocket-App-Key: $POCKET_APP_KEY" \
  -H "X-Pocket-Expected-Gateway-Id: $GATEWAY_ID" \
  -H "X-Pocket-Expected-Hub-Mode: $HUB_MODE" \
  -H "Content-Type: application/json" \
  -d '{}'

# 4) Record L2 full regression verification
curl -s -X POST http://127.0.0.1:8899/api/workbench/batches/BATCH-1/verify \
  -H "X-Pocket-App-Key: $POCKET_APP_KEY" \
  -H "X-Pocket-Expected-Gateway-Id: $GATEWAY_ID" \
  -H "X-Pocket-Expected-Hub-Mode: $HUB_MODE" \
  -H "Content-Type: application/json" \
  -d '{"passed":true,"command":"npm test","verdict":"approved","evidence":"CI run #42 green"}'

# 5) Record L3 release smoke & move issues to pending_acceptance (or closed when await_acceptance=false)
curl -s -X POST http://127.0.0.1:8899/api/workbench/batches/BATCH-1/release \
  -H "X-Pocket-App-Key: $POCKET_APP_KEY" \
  -H "X-Pocket-Expected-Gateway-Id: $GATEWAY_ID" \
  -H "X-Pocket-Expected-Hub-Mode: $HUB_MODE" \
  -H "Content-Type: application/json" \
  -d '{"passed":true,"version":"v1.2.0","await_acceptance":true,"evidence":"Smoke checked on device"}'
```
