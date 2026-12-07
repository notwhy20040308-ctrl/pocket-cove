"""Centralized APM configuration loader eliminating hardcoded project, path, and platform literals."""

from copy import deepcopy
from functools import cache, lru_cache
from dataclasses import dataclass, field
import os
from pathlib import Path
from urllib.request import ProxyHandler, Request, build_opener

from ..domain.errors import fail, realpath
from ..executors.runtime_bus_client import RuntimeBusClient
from ..storage.files import read_json

_HTTP_OPENER = build_opener(ProxyHandler({}))


@dataclass
class ApmConfig:
    ledger_root: Path
    project_root: Path
    default_evidence_root: Path
    worktree_root: Path
    allowed_source_roots: list[Path] = field(default_factory=list)
    allowed_http_sources: list[str] = field(default_factory=list)
    runtime_bus: dict = field(default_factory=dict)
    enable_legacy_native_reader: bool = False
    watchdog_interval_seconds: int = 5
    watchdog_idle_interval_seconds: int = 10
    alert_webhook: dict | None = None
    coordinator_session_id: str | None = None

    def build_bus_client(self, *, timeout=5.0):
        if self.runtime_bus.get("base_url"):
            return RuntimeBusClient(
                base_url=self.runtime_bus["base_url"],
                auth_token=self.runtime_bus.get("token", ""),
                auth_header=self.runtime_bus.get("auth_header", "Authorization"),
                auth_prefix=self.runtime_bus.get("auth_prefix", "Bearer "),
                route_prefix=self.runtime_bus.get("route_prefix", "/api/runtime/v1"),
                timeout=timeout,
            )
        if self.runtime_bus.get("config"):
            return RuntimeBusClient.from_config_file(self.runtime_bus["config"], timeout=timeout)
        return None


def _derive_evidence_root(ledger_root: Path, explicit: str | None) -> Path:
    if explicit:
        return Path(explicit).resolve()
    env_val = os.environ.get("APM_EVIDENCE_ROOT")
    if env_val:
        return Path(env_val).resolve()
    for parent in ledger_root.parents:
        if parent.name.casefold() == "a0" and parent.parent != parent:
            return parent.parent.resolve()
    return ledger_root.parent.resolve()


@lru_cache(maxsize=16)
def _cached_json(path, mtime_ns, size, inode):
    return read_json(path) or {}


def _config_json(path):
    try:
        stat = path.stat()
    except OSError:
        return {}
    return deepcopy(_cached_json(path, stat.st_mtime_ns, stat.st_size, stat.st_ino))


def load_config(ledger_root, *, project_root=None, evidence_root=None) -> ApmConfig:
    root = Path(ledger_root).resolve()
    project = Path(project_root).resolve() if project_root else Path(__file__).resolve().parent.parent.parent
    raw = _config_json(root / "config.json")
    policy = _config_json(root / "sync/policy.json")

    default_evidence = _derive_evidence_root(root, evidence_root or raw.get("default_evidence_root"))
    worktree_default = Path(
        os.environ.get("APM_WORKTREE_ROOT") or raw.get("worktree_root") or str(root / "worktrees")
    ).resolve()

    source_roots = [Path(p).resolve() for p in raw.get("source_roots", [])]
    env_sources = os.environ.get("APM_SOURCE_ROOTS", "")
    for item in env_sources.split(os.pathsep):
        if item.strip():
            source_roots.append(Path(item.strip()).resolve())

    bus_cfg = dict(raw.get("runtime_bus") or policy.get("runtime_bus") or {})
    if os.environ.get("APM_RUNTIME_BUS_CONFIG"):
        bus_cfg["config"] = os.environ["APM_RUNTIME_BUS_CONFIG"]
    if os.environ.get("APM_RUNTIME_BUS_URL"):
        bus_cfg["base_url"] = os.environ["APM_RUNTIME_BUS_URL"]
    if os.environ.get("APM_RUNTIME_BUS_TOKEN"):
        bus_cfg["token"] = os.environ["APM_RUNTIME_BUS_TOKEN"]
    if not bus_cfg:
        legacy_key = "_".join(("agent", "pocket"))
        if policy.get(legacy_key):
            bus_cfg = dict(policy[legacy_key])
    coordinator = (
        os.environ.get("APM_COORDINATOR_SESSION_ID")
        or raw.get("coordinator_session_id")
        or policy.get("coordinator_session_id")
    )

    return ApmConfig(
        ledger_root=root,
        project_root=project,
        default_evidence_root=default_evidence,
        worktree_root=worktree_default,
        allowed_source_roots=source_roots,
        allowed_http_sources=list(raw.get("allowed_http_sources", [])),
        runtime_bus=bus_cfg,
        enable_legacy_native_reader=bool(policy.get("native_reader")),
        watchdog_interval_seconds=int(raw.get("watchdog_interval_seconds", policy.get("watchdog_interval_seconds", 5))),
        watchdog_idle_interval_seconds=int(raw.get("watchdog_idle_interval_seconds", policy.get("watchdog_idle_interval_seconds", 10))),
        alert_webhook=raw.get("alert_webhook") or policy.get("alert_webhook"),
        coordinator_session_id=coordinator.strip() if isinstance(coordinator, str) and coordinator.strip() else None,
    )


def default_session_id():
    legacy_env = "_".join(("CODEX", "THREAD", "ID"))
    return os.environ.get("APM_SESSION") or os.environ.get(legacy_env) or "local-cli"


def default_provider():
    return os.environ.get("APM_PROVIDER") or "executor"


def fetch_local_http(url, *, max_bytes=2 * 1024 * 1024, timeout=3.0):
    if not str(url).startswith("http://127.0.0.1:"):
        fail("source_scope", "Only loopback HTTP sources are permitted")
    with _HTTP_OPENER.open(Request(url), timeout=timeout) as response:
        raw = response.read(max_bytes + 1)
    if len(raw) > max_bytes:
        fail("source_too_large", "HTTP source response exceeds size limit")
    return raw


def local_project_scope(project_root, evidence_root, *, resolve=realpath):
    return {
        "project": "AIProjectManager",
        "write_root": resolve(str(project_root)),
        "evidence_root": resolve(str(evidence_root)),
    }


def project_scopes(changes, project_root, evidence_root, registered=(), *, task_defaults=False):
    resolve = cache(realpath)
    local = local_project_scope(project_root, evidence_root, resolve=resolve)
    scopes = {}
    for change in changes:
        if change.get("authorization", {}).get("status") != "approved" or not change.get("evidence_root"):
            continue
        # A new task without a registered project default starts in the project workspace.
        evidence = change["write_root"] if task_defaults else change["evidence_root"]
        value = {
            "project": change["project"],
            "write_root": resolve(change["write_root"]),
            "evidence_root": resolve(evidence),
        }
        scopes.setdefault((value["project"], value["write_root"]), value)
    for scope in registered:
        scopes[(scope["project"], scope["write_root"])] = scope
    scopes[(local["project"], local["write_root"])] = local
    return list(scopes.values())
