---
name: doc-code-sync
description: >-
  Automatically detect and resolve code-to-doc drift after modifying features, API contracts, UI gestures, or architecture slices, or bootstrap declarative code-doc bindings for any Git repository using symbol-level diff scanning.
---

# Doc-Code Sync (Declarative Code-to-Doc Drift Guard)

Keep documentation, API contracts, and UI interaction inventories accurately aligned with code changes through declarative binding manifests (`docs/doc-code-links.json` and optional `docs/interaction-code-map.json`) and symbol-level Git diff inspection.

## When to Use

- After editing feature code, HTTP/SSE contracts, UI interaction handlers, or intent enums (`PocketIntent`) before committing or cutting a release.
- When CI or `scripts/doc_drift_check.py` / `scripts/check_ui_docs.py` reports drift marks.
- When onboarding a new repository to automated code-to-doc drift checks.

## Standard 4-Step Sync Loop

### 1. Run Read-Only Drift Scan
```bash
python3 -B -X utf8 scripts/doc_drift_check.py --check --json --repo .
```
Review the reported `marks[]` entries:
- `ruleId == "interaction-item"` (`code_ahead`): exact interaction IDs and code symbols touched since the doc was last updated.
- `ruleId == "interaction-intent"` (`unmapped_intent`): newly added intent enum/sealed members not yet registered in the interaction map (either document & map them, or add internal-only events to `ignoredIntents`).
- `reason == "symbol_missing"` / `"renamed_or_deleted"`: a bound file or symbol was moved/deleted — update the map and doc links first.
- Document-level `code_ahead`: inspect the incremental diff under `docCommit..HEAD` for `changedCodeFiles` and update the corresponding section.

### 2. Sync Docs & Symbol Anchors
- **Interaction changes**: update the interaction inventory doc and keep `docs/interaction-code-map.json` bound to **stable symbol names** (never fragile line numbers).
- **Architecture slices**: update the matching architecture doc slice and run any configured validator scripts.

### 3. Run Repository Validators & Tests
```bash
python3 -B -X utf8 -m unittest tests/test_doc_drift.py
```

### 4. Verify Strict Zero-Drift Gate After Commit
Because drift detection compares `docCommit..HEAD` in Git history, commit the doc updates and run strict mode:
```bash
python3 -B -X utf8 scripts/doc_drift_check.py --check --strict --repo .
```
Exit code `0` (`doc-drift CLEAN: 0 active mark(s)`) confirms full alignment.

## Bootstrapping Another Repository

Copy `scripts/doc_drift_check.py` into any Git repository and add `docs/doc-code-links.json` (plus optional `docs/interaction-code-map.json` for Kotlin / JS / TS / Python symbol-level tracking). Full JSON schemas and reason codes are documented in [references/templates.md](references/templates.md).
