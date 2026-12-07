"""Configurable release receipt verification delegating to project verification scripts."""

import json
import os
from pathlib import Path
import subprocess

from ..domain.errors import fail


def verify_release(repo, primary_path, outcome_path=None, *, expected_app=None, script_path=None):
    script = Path(script_path) if script_path else Path(__file__).resolve().parent.parent / "release_check.mjs"
    args = ["node", str(script), str(repo), str(primary_path), "source-adoption" if outcome_path is None else str(outcome_path)]
    env = dict(os.environ)
    if expected_app:
        env["APM_EXPECTED_APP"] = str(expected_app)
    process = subprocess.run(
        args,
        capture_output=True,
        encoding="utf-8",
        timeout=45,
        env=env,
        creationflags=0x08000000 if os.name == "nt" else 0,
    )
    if process.returncode:
        fail("release_unverified", process.stderr.strip())
    return json.loads(process.stdout)
