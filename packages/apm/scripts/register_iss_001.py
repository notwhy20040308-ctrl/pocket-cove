"""Idempotent verification/seed script to register a sample issue once APM HTTP service is running."""

from __future__ import annotations

import argparse
import json
from pathlib import Path
import urllib.request

DEFAULT_EVIDENCE = Path(__file__).resolve().parents[1] / "examples" / "repro-evidence.json"


def build_iss_001_payload(evidence_path: Path) -> dict:
    raw = json.loads(evidence_path.read_text(encoding="utf-8-sig"))
    total = raw.get("totalSessions", 0)
    ghost = raw.get("ghostSubagentCount", 0)
    return {
        "project": raw.get("project") or "sample-project",
        "title": "Sample subagent entries appear as empty sessions without message preview",
        "description": (
            f"Out of {total} sessions, {ghost} subagent entries lack titles and previews."
        ),
        "severity": "p1",
        "module": "gateway/adapter",
        "evidence_ref": str(evidence_path).replace("\\", "/"),
        "source_ref": raw.get("sourceRef") or "ISS-SAMPLE-1",
    }


def register_iss_001(connection: dict, evidence_path: Path = DEFAULT_EVIDENCE, *, opener=None) -> dict:
    payload = build_iss_001_payload(evidence_path)
    headers = {"Authorization": "Bearer " + connection["token"], "Content-Type": "application/json"}
    base_url = connection["url"].rstrip("/")
    _open = opener or urllib.request.urlopen

    project = payload["project"]
    list_req = urllib.request.Request(f"{base_url}/api/issues?project={project}", headers=headers, method="GET")
    with _open(list_req, timeout=10) as resp:
        existing = json.load(resp).get("items", [])
    for item in existing:
        if item.get("evidence_ref") == payload["evidence_ref"] or item.get("title") == payload["title"]:
            return {"ok": True, "created": False, "issue": item}

    create_req = urllib.request.Request(
        base_url + "/api/issues",
        data=json.dumps(payload, ensure_ascii=False).encode("utf-8"),
        headers=headers,
        method="POST",
    )
    with _open(create_req, timeout=10) as resp:
        data = json.load(resp)
    return {"ok": True, "created": True, "issue": data["issue"]}


def main() -> None:
    parser = argparse.ArgumentParser(description="Register a sample Issue idempotently via APM HTTP API")
    parser.add_argument("--connection", required=True, help="Path to APM connection.json")
    parser.add_argument("--evidence", default=str(DEFAULT_EVIDENCE), help="Path to repro-evidence.json")
    args = parser.parse_args()
    connection = json.loads(Path(args.connection).read_text(encoding="utf-8"))
    print(json.dumps(register_iss_001(connection, Path(args.evidence)), ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
