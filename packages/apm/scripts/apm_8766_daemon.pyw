"""Background launcher for local standalone APM HTTP service."""

import os
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[1]
os.chdir(ROOT)
sys.path.insert(0, str(ROOT))

ledger_root = Path(os.environ.get("APM_LEDGER_ROOT", str(ROOT / "var" / "ledger"))).resolve()
ledger_root.mkdir(parents=True, exist_ok=True)
default_gw = Path(os.environ.get("AGENT_POCKET_CONFIG", "") or (Path.home() / ".agent-pocket" / "gateway.json"))
if not os.environ.get("APM_RUNTIME_BUS_CONFIG") and default_gw.is_file():
    os.environ["APM_RUNTIME_BUS_CONFIG"] = str(default_gw)

port = os.environ.get("APM_PORT", "8766")
log = open(ledger_root / "apm-service.log", "a", encoding="utf-8", buffering=1)
sys.stdout = log
sys.stderr = log
sys.argv = ["apm.service", "--root", str(ledger_root), "--port", str(port)]

from apm.service import main

main()
