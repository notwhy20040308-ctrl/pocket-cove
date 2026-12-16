#!/usr/bin/env python3
"""
Pocket Cove Offline Demo Pack Toolkit (Decoupled Data-Driven Mock Sandbox).

Usage:
  python scripts/offline_demo_pack.py --validate
  python scripts/offline_demo_pack.py --sanitize-file input.json --out output.json
  python scripts/offline_demo_pack.py --capture-from-gateway --session <sessionId> --out captured.json

Design:
  All offline demo scenario payloads live in:
    android-compose/app/src/main/assets/offline-demo/pack-en.json
    android-compose/app/src/main/assets/offline-demo/pack-zh.json
  Kotlin code never hardcodes demo sessions, messages, diffs, or queues.
"""
from __future__ import annotations

import argparse
import json
import re
import sys
import urllib.parse
import urllib.request
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parent.parent
ASSETS_DIR = REPO_ROOT / "android-compose" / "app" / "src" / "main" / "assets" / "offline-demo"

FORBIDDEN_TOKENS = [
    "d:/workspace",
    "d:\\workspace",
    "c:/users/",
    "c:\\users\\",
    "/users/",
    "videoworkspace",
]

PATH_SANITIZE_RULES = [
    (re.compile(r"[A-Za-z]:[/\\]workspace[/\\]agent-pocket(?:-oss)?", re.IGNORECASE), "~/workspace/pocket-cove"),
    (re.compile(r"[A-Za-z]:[/\\]workspace[/\\][A-Za-z0-9_.-]+", re.IGNORECASE), "~/workspace/project"),
    (re.compile(r"[A-Za-z]:[/\\]Users[/\\][^/\\\s\"']+", re.IGNORECASE), "~"),
    (re.compile(r"/Users/[^/\s\"']+", re.IGNORECASE), "~"),
    (re.compile(r"/home/[^/\s\"']+", re.IGNORECASE), "~"),
    (re.compile(r"(?i)\b(sk|pk|ghp|gho|xoxb)-[A-Za-z0-9_-]{12,}\b"), "<redacted-token>"),
]

REQUIRED_TOP_KEYS = [
    "schemaVersion",
    "locale",
    "accounts",
    "sessions",
    "messagesBySession",
    "turnProcessesBySession",
    "activityDetailsBySession",
    "fileDiffs",
    "markdownDocs",
    "queuedOperationsBySession",
    "runProgressBySession",
    "pendingInteractions",
    "subagentsByParent",
    "subagentMessagesById",
    "contextBySession",
    "telemetryBySession",
    "roundUsageBySession",
    "usageHeatmap",
    "usageRecapByPeriod",
    "modelSettingsByPlatform",
    "permissions",
    "simulatedReplies",
    "archivedHosts",
    "archivedSessions",
    "archivedMessagesBySession",
]

OFFLINE_ASSET_URI_RE = re.compile(r"file:///android_asset/offline-demo/([A-Za-z0-9._/-]+)")
HTML_EXTERNAL_RESOURCE_RE = re.compile(r"""(?:src|href)\s*=\s*["']https?://""", re.IGNORECASE)


def sanitize_text(text: str) -> str:
    out = text
    for pattern, repl in PATH_SANITIZE_RULES:
        out = pattern.sub(repl, out)
    return out


def sanitize_value(value: Any) -> Any:
    if isinstance(value, str):
        return sanitize_text(value)
    if isinstance(value, list):
        return [sanitize_value(v) for v in value]
    if isinstance(value, dict):
        return {k: sanitize_value(v) for k, v in value.items()}
    return value


def find_leaks(obj: Any, path: str = "$") -> list[str]:
    hits: list[str] = []
    if isinstance(obj, str):
        low = obj.lower()
        for tok in FORBIDDEN_TOKENS:
            if tok in low:
                hits.append(f"{path}: contains forbidden token '{tok}'")
    elif isinstance(obj, list):
        for idx, item in enumerate(obj):
            hits.extend(find_leaks(item, f"{path}[{idx}]"))
    elif isinstance(obj, dict):
        for k, v in obj.items():
            hits.extend(find_leaks(v, f"{path}.{k}"))
    return hits


def validate_pack(pack_path: Path) -> list[str]:
    errors: list[str] = []
    if not pack_path.is_file():
        return [f"Missing pack file: {pack_path}"]
    try:
        data = json.loads(pack_path.read_text(encoding="utf-8"))
    except Exception as exc:
        return [f"{pack_path.name}: invalid JSON ({exc})"]

    for key in REQUIRED_TOP_KEYS:
        if key not in data:
            errors.append(f"{pack_path.name}: missing required top-level key '{key}'")
    if errors:
        return errors

    if data.get("schemaVersion") != 1:
        errors.append(f"{pack_path.name}: expected schemaVersion == 1")

    sessions = data["sessions"]
    if not isinstance(sessions, list) or len(sessions) < 3:
        errors.append(f"{pack_path.name}: expected >= 3 demo sessions")

    session_ids = [s.get("id", "") for s in sessions if isinstance(s, dict)]
    if len(session_ids) != len(set(session_ids)):
        errors.append(f"{pack_path.name}: duplicate session ids")

    statuses = {s.get("status") for s in sessions if isinstance(s, dict)}
    for required_status in ("running", "waiting", "idle"):
        if required_status not in statuses:
            errors.append(f"{pack_path.name}: missing showcase session in status '{required_status}'")

    for sid in session_ids:
        if not sid.startswith("fixture:demo:"):
            errors.append(f"{pack_path.name}: session id '{sid}' must start with 'fixture:demo:'")
        msgs = data["messagesBySession"].get(sid)
        if not isinstance(msgs, list) or len(msgs) < 4:
            errors.append(f"{pack_path.name}: session '{sid}' must have >= 4 messages")
        if sid not in data["contextBySession"]:
            errors.append(f"{pack_path.name}: missing contextBySession for '{sid}'")
        if sid not in data["telemetryBySession"]:
            errors.append(f"{pack_path.name}: missing telemetryBySession for '{sid}'")
        if sid not in data["roundUsageBySession"]:
            errors.append(f"{pack_path.name}: missing roundUsageBySession for '{sid}'")

    # Verify queued operations exist on at least one running session
    total_queued = sum(len(v) for v in data["queuedOperationsBySession"].values() if isinstance(v, list))
    if total_queued < 2:
        errors.append(f"{pack_path.name}: expected >= 2 pre-populated queued operations")

    # Verify pending interactions reference valid sessions
    pending = data["pendingInteractions"]
    kinds = {p.get("kind") for p in pending if isinstance(p, dict)}
    for req_kind in ("approval", "question"):
        if req_kind not in kinds:
            errors.append(f"{pack_path.name}: missing pending interaction of kind '{req_kind}'")
    for p in pending:
        if p.get("sessionId") not in session_ids:
            errors.append(f"{pack_path.name}: pending interaction '{p.get('interactionId')}' references unknown session '{p.get('sessionId')}'")

    # Verify diff children and docRefs resolve cleanly
    diff_keys = set(data["fileDiffs"].keys())
    doc_keys = set(data["markdownDocs"].keys())
    for sid, details in data["activityDetailsBySession"].items():
        if not isinstance(details, dict):
            continue
        for act_id, detail in details.items():
            for child in detail.get("children", []):
                if child.get("hasDiff"):
                    cid = child.get("id", "")
                    target = child.get("target", "")
                    if cid not in diff_keys and target not in diff_keys:
                        errors.append(f"{pack_path.name}: diff child '{cid}'/'{target}' in {sid}/{act_id} missing from fileDiffs")

    for sid, msgs in data["messagesBySession"].items():
        for msg in msgs:
            for ref in msg.get("documentRefs", []):
                fname = ref.get("fileName", "")
                if fname not in doc_keys:
                    errors.append(f"{pack_path.name}: documentRef '{fname}' in {sid}/{msg.get('id')} missing from markdownDocs")

    # Verify v0.1.12-v0.1.13 offline showcase capabilities:
    all_msg_texts = [
        str(m.get("text", ""))
        for msgs in data["messagesBySession"].values()
        for m in msgs
        if isinstance(m, dict)
    ]
    all_doc_texts = [
        str(doc.get("content", ""))
        for doc in data["markdownDocs"].values()
        if isinstance(doc, dict)
    ]
    combined_md = "\n".join(all_msg_texts + all_doc_texts)
    for alert_tag in ("[!NOTE]", "[!TIP]", "[!WARNING]"):
        if alert_tag not in combined_md:
            errors.append(f"{pack_path.name}: missing GitHub Alert showcase '{alert_tag}'")
    if "carousel" not in combined_md or "<!-- slide -->" not in combined_md:
        errors.append(f"{pack_path.name}: missing Markdown carousel showcase block with '<!-- slide -->'")

    asset_refs = sorted(set(OFFLINE_ASSET_URI_RE.findall(combined_md)))
    if len(asset_refs) < 2:
        errors.append(f"{pack_path.name}: expected >= 2 bundled offline-demo asset image URIs in Markdown")
    for rel in asset_refs:
        if ".." in rel.split("/"):
            errors.append(f"{pack_path.name}: illegal traversal in asset URI '{rel}'")
            continue
        asset_file = ASSETS_DIR / rel
        if not asset_file.is_file():
            errors.append(f"{pack_path.name}: referenced offline-demo asset missing on disk: {rel}")

    html_docs = [
        (k, doc)
        for k, doc in data["markdownDocs"].items()
        if isinstance(doc, dict) and (k.lower().endswith(".html") or doc.get("docKind") == "html")
    ]
    if not html_docs:
        errors.append(f"{pack_path.name}: missing offline .html report entry in markdownDocs")
    for k, doc in html_docs:
        content = str(doc.get("content", ""))
        if "<html" not in content.lower() or "<svg" not in content.lower():
            errors.append(f"{pack_path.name}: HTML report '{k}' should be a rich self-contained HTML+SVG document")
        if HTML_EXTERNAL_RESOURCE_RE.search(content):
            errors.append(f"{pack_path.name}: HTML report '{k}' must not reference external http(s) resources")

    archived_hosts = data["archivedHosts"]
    archived_sessions = data["archivedSessions"]
    archived_msgs = data["archivedMessagesBySession"]
    if not isinstance(archived_hosts, list) or len(archived_hosts) < 2:
        errors.append(f"{pack_path.name}: expected >= 2 mock hosts in archivedHosts")
    host_ids = {h.get("hostId", "") for h in archived_hosts if isinstance(h, dict) and h.get("hostId")}
    if not isinstance(archived_sessions, list) or len(archived_sessions) < 3:
        errors.append(f"{pack_path.name}: expected >= 3 mock sessions in archivedSessions")
    archived_agents = {s.get("agent") for s in archived_sessions if isinstance(s, dict)}
    for req_agent in ("codex", "antigravity"):
        if req_agent not in archived_agents:
            errors.append(f"{pack_path.name}: archivedSessions missing platform '{req_agent}'")
    for s in archived_sessions:
        if not isinstance(s, dict):
            continue
        asid = s.get("id", "")
        if not asid.startswith("fixture:demo:"):
            errors.append(f"{pack_path.name}: archived session id '{asid}' must start with 'fixture:demo:'")
        if s.get("hostId") not in host_ids:
            errors.append(f"{pack_path.name}: archived session '{asid}' references unknown hostId '{s.get('hostId')}'")
        if s.get("archived") is not True or s.get("writable") is not False:
            errors.append(f"{pack_path.name}: archived session '{asid}' must have archived=true and writable=false")
        amsgs = archived_msgs.get(asid) if isinstance(archived_msgs, dict) else None
        if not isinstance(amsgs, list) or len(amsgs) < 2:
            errors.append(f"{pack_path.name}: archived session '{asid}' must have >= 2 messages in archivedMessagesBySession")

    # Verify zero personal or local path leaks
    errors.extend(find_leaks(data, pack_path.name))
    return errors


def capture_from_gateway(gateway_url: str, app_key: str, session_id: str, limit: int) -> dict[str, Any]:
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    headers = {"Accept": "application/json"}
    if app_key:
        headers["X-Pocket-App-Key"] = app_key

    def fetch(path: str) -> Any:
        req = urllib.request.Request(f"{gateway_url.rstrip('/')}{path}", headers=headers)
        with opener.open(req, timeout=15) as resp:
            return json.loads(resp.read().decode("utf-8"))

    encoded = urllib.parse.quote(session_id, safe="")
    messages_res = fetch(f"/api/agents/sessions/{encoded}/messages?limit={limit}")
    raw_msgs = messages_res.get("messages", [])
    now_ms = int(datetime.now(timezone.utc).timestamp() * 1000)

    converted_msgs = []
    for idx, m in enumerate(raw_msgs):
        ts = m.get("timestampMs")
        offset_sec = int((ts - now_ms) / 1000) if isinstance(ts, (int, float)) else -(len(raw_msgs) - idx) * 60
        entry: dict[str, Any] = {
            "id": f"captured-m{idx + 1}",
            "role": m.get("role", "assistant"),
            "text": sanitize_text(str(m.get("text", ""))),
            "offsetSec": offset_sec,
            "status": m.get("status", "final"),
        }
        if m.get("kind"):
            entry["kind"] = m["kind"]
        if m.get("meta"):
            entry["meta"] = sanitize_value(m["meta"])
        if m.get("toolStats"):
            entry["toolStats"] = sanitize_value(m["toolStats"])
        if m.get("documentRefs"):
            entry["documentRefs"] = sanitize_value(m["documentRefs"])
        converted_msgs.append(entry)

    return {
        "capturedAt": datetime.now(timezone.utc).isoformat(),
        "sourceSessionId": "<sanitized>",
        "messages": converted_msgs,
        "leaksFound": find_leaks(converted_msgs, "captured"),
    }


API_COVERAGE_RULES = [
    ("GET /api/agents/sessions", "sessions", "Directory sessions & active/waiting/idle states"),
    ("GET /api/agents/sessions?offset=&limit=", "sessions", "Paginated home directory load-more beyond 60 sessions (up to 300)"),
    ("GET /api/agents/sessions?q=", "sessions", "Dual-skin home session search (local instant + remote full search)"),
    ("GET /api/agents/sessions?parentSessionId", "subagentsByParent", "Subagent execution inspector list"),
    ("GET /api/agents/sessions/:id/messages", "messagesBySession", "Conversation history, Q&A cards, documentRefs"),
    ("GET /api/agents/sessions/:id/messages/search", "messagesBySession", "Dual-skin in-chat message search & older history snippet jump"),
    ("GET /api/agents/sessions/:id/messages?view=tools", "turnProcessesBySession", "Turn tool timeline"),
    ("GET /api/agents/sessions/:id/messages?view=activity", "activityDetailsBySession", "Expandable tool children & file diffs"),
    ("GET /api/agents/sessions/:id/messages?view=activity&childId", "fileDiffs", "R19 Native unified diff reader"),
    ("GET /api/agents/sessions/:id/messages?view=document", "markdownDocs", "R19 Native Markdown Rendered/Raw reader"),
    ("GET /api/agents/sessions/:id/telemetry", "telemetryBySession", "Session context buckets & step metrics"),
    ("GET /api/agents/sessions/:id/telemetry?view=rounds", "roundUsageBySession", "P-1Q8 Compact per-round ledger & compaction"),
    ("GET /api/agents/sessions/:id/model-settings", "modelSettingsByPlatform", "Model & thinking effort switcher"),
    ("GET /api/agents/sessions/:id/permissions", "permissions", "Codex session & Antigravity global permissions"),
    ("GET /api/pending-interactions", "pendingInteractions", "Interactive pending approval & Q&A cards"),
    ("GET /api/timeline?view=usage-heatmap", "usageHeatmap", "28-day usage heatmap"),
    ("GET /api/timeline?view=usage-recap", "usageRecapByPeriod", "Day/week/month usage recap"),
    ("GET /api/agents/sessions?archivedOnly=true", "archivedSessions", "Multi-host archived sessions list, search, and one-tap restore"),
    ("GET /api/agents/sessions/:id/messages?view=document (html)", "markdownDocs", "Offline sandboxed HTML report & rich Markdown carousel preview"),
    ("POST /api/agents/sessions/:id/messages (queue/steer/promote/cancel)", "queuedOperationsBySession", "Multi-message queue tray & mid-run submission"),
]


def scan_api_coverage() -> int:
    """Scan Android Kotlin HTTP routes and report contract-driven Offline Demo Pack coverage."""
    kotlin_root = REPO_ROOT / "android-compose" / "app" / "src" / "main" / "kotlin"
    api_pattern = re.compile(r'"(/api/[A-Za-z0-9_./?=&:${}-]+)"')
    discovered: dict[str, set[str]] = {}
    for kt in sorted(kotlin_root.rglob("*.kt")):
        rel = kt.relative_to(REPO_ROOT).as_posix()
        text = kt.read_text(encoding="utf-8", errors="ignore")
        for m in api_pattern.finditer(text):
            endpoint = re.sub(r"\$\{[^}]+\}|\$[A-Za-z0-9_]+", ":param", m.group(1))
            discovered.setdefault(endpoint, set()).add(rel)

    en_pack = json.loads((ASSETS_DIR / "pack-en.json").read_text(encoding="utf-8"))
    print(f"Discovered {len(discovered)} Android client /api/* call patterns.")
    print("\n=== Contract-Driven Offline Demo Coverage Matrix ===")
    missing = 0
    for endpoint, pack_key, desc in API_COVERAGE_RULES:
        val = en_pack.get(pack_key)
        present = bool(val)
        status = "COVERED" if present else "MISSING"
        if not present:
            missing += 1
        print(f"  [{status}] {endpoint:<65} -> pack.{pack_key} ({desc})")
    return 1 if missing else 0


def main() -> int:
    parser = argparse.ArgumentParser(description="Pocket Cove Offline Demo Pack Toolkit")
    parser.add_argument("--validate", action="store_true", help="Validate assets/offline-demo/pack-{en,zh}.json")
    parser.add_argument("--scan-api", action="store_true", help="Scan Android /api/* routes & report Offline Demo coverage")
    parser.add_argument("--sanitize-file", type=Path, help="Sanitize a JSON file and check for leaks")
    parser.add_argument("--capture-from-gateway", action="store_true", help="Capture & sanitize a live session from local gateway")
    parser.add_argument("--gateway-url", default="http://127.0.0.1:8899")
    parser.add_argument("--app-key", default="")
    parser.add_argument("--session", default="")
    parser.add_argument("--limit", type=int, default=12)
    parser.add_argument("--out", type=Path)
    args = parser.parse_args()

    if args.scan_api:
        rc = scan_api_coverage()
        if not args.validate:
            return rc
        if rc != 0:
            return rc

    if args.validate:
        all_errors: list[str] = []
        for fname in ("pack-en.json", "pack-zh.json"):
            errs = validate_pack(ASSETS_DIR / fname)
            all_errors.extend(errs)
        if all_errors:
            for e in all_errors:
                print(f"FAIL: {e}", file=sys.stderr)
            return 1
        print("OK: pack-en.json and pack-zh.json passed schema, integrity, and zero-leak checks.")
        return 0

    if args.sanitize_file:
        raw = json.loads(args.sanitize_file.read_text(encoding="utf-8"))
        cleaned = sanitize_value(raw)
        leaks = find_leaks(cleaned, args.sanitize_file.name)
        if args.out:
            args.out.parent.mkdir(parents=True, exist_ok=True)
            args.out.write_text(json.dumps(cleaned, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(f"Sanitized {args.sanitize_file}. Remaining leaks: {len(leaks)}")
        for leak in leaks:
            print(f"  WARN: {leak}", file=sys.stderr)
        return 1 if leaks else 0

    if args.capture_from_gateway:
        if not args.session:
            print("ERROR: --session is required with --capture-from-gateway", file=sys.stderr)
            return 2
        captured = capture_from_gateway(args.gateway_url, args.app_key, args.session, args.limit)
        text = json.dumps(captured, ensure_ascii=False, indent=2) + "\n"
        if args.out:
            args.out.parent.mkdir(parents=True, exist_ok=True)
            args.out.write_text(text, encoding="utf-8")
            print(f"Captured {len(captured['messages'])} sanitized messages -> {args.out}")
        else:
            print(text)
        return 1 if captured["leaksFound"] else 0

    parser.print_help()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
