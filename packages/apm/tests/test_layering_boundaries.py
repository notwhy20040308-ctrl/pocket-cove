"""Phase 0 static architectural boundary, hardcoding, and module-size guard tests."""

import ast
from pathlib import Path
import re
import unittest

APM_ROOT = Path(__file__).resolve().parents[1] / "apm"
LAYERS = ("domain", "storage", "executors", "api")

FORBIDDEN_IMPORTS = {
    "domain": {"sqlite3", "subprocess", "urllib", "fastapi", "uvicorn", "apm.storage", "apm.executors", "apm.api"},
    "storage": {"subprocess", "urllib", "fastapi", "uvicorn", "apm.executors", "apm.api"},
    "executors": {"fastapi", "uvicorn", "apm.api"},
}

FORBIDDEN_LITERALS = [
    ("project_internal_sample", re.compile("".join(("cyber", "life")), re.I)),
    ("hardcoded_drive_path", re.compile(r"""['"][A-Za-z]:[/\\]""")),
    ("hardcoded_local_port", re.compile(r":(?:5188|8899)\b")),
    ("codex_env", re.compile(r"\b(?:CODEX_HOME|CODEX_THREAD_ID)\b")),
    ("session_uri", re.compile(r"codex://", re.I)),
    ("pocket_header", re.compile(r"X-Pocket-App-Key", re.I)),
    ("pocket_name", re.compile(r"agent[-_]pocket", re.I)),
]

FORBIDDEN_PLATFORM_NAMES = re.compile(r"\b(?:" + "|".join(("codex", "antigravity", "lu" + "mi", "aistudio")) + r")\b", re.I)

MAX_CORE_LINES = 460


def _iter_layer_files(layer, *, exclude_legacy=False):
    base = APM_ROOT / layer
    for path in sorted(base.rglob("*.py")):
        rel = path.relative_to(APM_ROOT).as_posix()
        if exclude_legacy and "/legacy_codex/" in f"/{rel}":
            continue
        yield path, rel


def _imported_targets(path: Path, rel: str):
    tree = ast.parse(path.read_text(encoding="utf-8"), filename=rel)
    pkg_parts = ["apm", *rel[:-3].split("/")[:-1]]
    targets = []
    for node in ast.walk(tree):
        if isinstance(node, ast.Import):
            for alias in node.names:
                targets.append((node.lineno, alias.name))
        elif isinstance(node, ast.ImportFrom):
            if node.level > 0:
                base = pkg_parts[: max(0, len(pkg_parts) - (node.level - 1))]
                resolved = ".".join([*base, *([node.module] if node.module else [])])
                targets.append((node.lineno, resolved))
                for alias in node.names:
                    targets.append((node.lineno, f"{resolved}.{alias.name}" if resolved else alias.name))
            elif node.module:
                targets.append((node.lineno, node.module))
    return targets


class LayeringBoundaryTests(unittest.TestCase):
    def test_required_four_layers_exist(self):
        for layer in LAYERS:
            self.assertTrue((APM_ROOT / layer / "__init__.py").is_file(), f"Missing layer package apm/{layer}")

    def test_unidirectional_layer_dependencies(self):
        violations = []
        for layer, forbidden in FORBIDDEN_IMPORTS.items():
            for path, rel in _iter_layer_files(layer):
                for lineno, target in _imported_targets(path, rel):
                    top = target.split(".")[0]
                    two = ".".join(target.split(".")[:2])
                    if top in forbidden or two in forbidden:
                        violations.append(f"{rel}:{lineno} imports forbidden target '{target}' in layer '{layer}'")
        self.assertEqual(violations, [], "\n".join(violations))

    def test_zero_hardcoded_projects_paths_ports_or_bff_coupling(self):
        violations = []
        for layer in LAYERS:
            for path, rel in _iter_layer_files(layer, exclude_legacy=True):
                if rel == "api/r1_cli.py":
                    continue
                for lineno, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
                    for name, pattern in FORBIDDEN_LITERALS:
                        if pattern.search(line):
                            violations.append(f"{rel}:{lineno} [{name}] {line.strip()[:120]}")
        self.assertEqual(violations, [], "\n".join(violations))

    def test_zero_concrete_platform_names_in_domain_storage_and_core_executors(self):
        violations = []
        for layer in ("domain", "storage", "executors"):
            for path, rel in _iter_layer_files(layer, exclude_legacy=True):
                for lineno, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
                    if FORBIDDEN_PLATFORM_NAMES.search(line):
                        violations.append(f"{rel}:{lineno} [platform_leak] {line.strip()[:120]}")
        self.assertEqual(violations, [], "\n".join(violations))

    def test_core_module_line_budget(self):
        oversized = []
        for layer in ("domain", "storage", "executors"):
            for path, rel in _iter_layer_files(layer, exclude_legacy=True):
                count = len(path.read_text(encoding="utf-8").splitlines())
                if count > MAX_CORE_LINES:
                    oversized.append(f"{rel}: {count} lines (limit {MAX_CORE_LINES})")
        self.assertEqual(oversized, [], "\n".join(oversized))


if __name__ == "__main__":
    unittest.main()
