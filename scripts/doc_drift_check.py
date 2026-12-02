"""Detect code-to-doc drift, validate projections, and maintain auto-clearing drift marks."""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
from typing import Any

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_CONFIG = "docs/doc-code-links.json"
DEFAULT_MARKS_PATH = "./.agent-pocket/doc-drift-marks.json"
DEFAULT_COMMITS_AHEAD_THRESHOLD = 1
DEFAULT_MAX_CHANGED_FILES = 25

DEFAULT_VALIDATORS = [
    {
        "id": "architecture-sync",
        "script": "scripts/sync_architecture.py",
        "args": ["--check"],
        "docPath": "docs/ARCHITECTURE.md",
        "description": "Validate architecture manifest, section digests, and compiled projections",
    },
    {
        "id": "ui-docs-check",
        "script": "scripts/check_ui_docs.py",
        "args": [],
        "docPath": "docs/interaction-inventory.md",
        "description": "Validate doc index links, interaction inventory counts, and Kotlin references",
    },
]

_TEMP_GIT_CONFIG_EXACT = frozenset({"GIT_CONFIG_COUNT", "GIT_CONFIG_PARAMETERS"})
_TEMP_GIT_CONFIG_PREFIXES = ("GIT_CONFIG_KEY_", "GIT_CONFIG_VALUE_")


def _is_temp_git_config_key(key: str) -> bool:
    upper = key.upper()
    return upper in _TEMP_GIT_CONFIG_EXACT or upper.startswith(_TEMP_GIT_CONFIG_PREFIXES)


def clean_git_env(base_env: dict[str, str] | None = None) -> dict[str, str]:
    """Strip only temporary injected GIT_CONFIG_* env vars while preserving proxy/CA settings."""
    source = os.environ if base_env is None else base_env
    return {k: v for k, v in source.items() if not _is_temp_git_config_key(k)}


def run_git(
    repo: Path,
    args: list[str],
    *,
    check: bool = True,
    env: dict[str, str] | None = None,
) -> subprocess.CompletedProcess[str]:
    cmd = ["git", "-C", str(repo), "-c", "safe.directory=*", "-c", "core.quotepath=false", *args]
    result = subprocess.run(
        cmd,
        env=clean_git_env(env),
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    if check and result.returncode != 0:
        detail = (result.stderr or result.stdout or "").strip()
        raise RuntimeError(f"git {' '.join(args)} failed (rc={result.returncode}): {detail}")
    return result


def is_git_repo(path: Path) -> bool:
    if not path.is_dir():
        return False
    res = run_git(path, ["rev-parse", "--is-inside-work-tree"], check=False)
    return res.returncode == 0 and res.stdout.strip().lower() == "true"


def normalize_posix(path_str: str) -> str:
    return path_str.replace("\\", "/").lstrip("./")


def is_glob_pattern(pattern: str) -> bool:
    return any(ch in pattern for ch in "*?[")


def compile_glob(pattern: str) -> re.Pattern[str]:
    """Compile a POSIX glob supporting '**', '*', and '?'."""
    norm = normalize_posix(pattern)
    parts: list[str] = ["^"]
    i = 0
    length = len(norm)
    while i < length:
        ch = norm[i]
        if ch == "*":
            if i + 1 < length and norm[i + 1] == "*":
                if i + 2 < length and norm[i + 2] == "/":
                    parts.append("(?:[^/]+/)*")
                    i += 3
                else:
                    parts.append(".*")
                    i += 2
            else:
                parts.append("[^/]*")
                i += 1
        elif ch == "?":
            parts.append("[^/]")
            i += 1
        else:
            parts.append(re.escape(ch))
            i += 1
    parts.append("$")
    return re.compile("".join(parts))


def matches_any(path_str: str, compiled_patterns: list[re.Pattern[str]]) -> bool:
    norm = normalize_posix(path_str)
    return any(regex.match(norm) for regex in compiled_patterns)


def _unique_object_pairs(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
    obj: dict[str, Any] = {}
    for key, value in pairs:
        if key in obj:
            raise ValueError(f"config: duplicate field {key!r}")
        obj[key] = value
    return obj


def load_config(path: Path) -> dict[str, Any]:
    data = json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=_unique_object_pairs)
    if not isinstance(data, dict):
        raise ValueError("config: expected JSON object")
    if data.get("schemaVersion") != 1:
        raise ValueError("config: expected schemaVersion == 1")
    links = data.get("links")
    if not isinstance(links, list):
        raise ValueError("config: expected 'links' array")
    for idx, rule in enumerate(links):
        _validate_rule(rule, f"links[{idx}]")
    external = data.get("externalLinks", [])
    if not isinstance(external, list):
        raise ValueError("config: expected 'externalLinks' array")
    for idx, rule in enumerate(external):
        _validate_rule(rule, f"externalLinks[{idx}]")
    validators = data.get("validators")
    if validators is not None and not isinstance(validators, list):
        raise ValueError("config: expected 'validators' array")
    return data


def _validate_rule(rule: Any, where: str) -> None:
    if not isinstance(rule, dict):
        raise ValueError(f"{where}: expected object")
    if not isinstance(rule.get("id"), str) or not rule["id"].strip():
        raise ValueError(f"{where}.id: expected non-empty string")
    doc_paths = rule.get("docPaths")
    if not isinstance(doc_paths, list) or not doc_paths or not all(isinstance(p, str) and p.strip() for p in doc_paths):
        raise ValueError(f"{where}.docPaths: expected non-empty array of strings")
    code_patterns = rule.get("codePatterns")
    if not isinstance(code_patterns, list) or not code_patterns or not all(isinstance(p, str) and p.strip() for p in code_patterns):
        raise ValueError(f"{where}.codePatterns: expected non-empty array of strings")


class RepoGitCache:
    """Caches git ls-files and git log queries for a single repository."""

    def __init__(self, repo: Path):
        self.repo = repo
        self._tracked: list[str] | None = None
        self._tracked_set: set[str] | None = None
        self._last_commit: dict[str, tuple[str | None, str | None]] = {}
        self._commits_since: dict[str, list[dict[str, Any]]] = {}
        self._diff_ranges: dict[tuple[str, str], list[tuple[int, int]]] = {}
        self._symbol_spans: dict[str, dict[str, list[tuple[int, int]]]] = {}

    def tracked_files(self) -> list[str]:
        if self._tracked is None:
            res = run_git(self.repo, ["ls-files", "-z"])
            items = [normalize_posix(item) for item in res.stdout.split("\0") if item]
            self._tracked = items
            self._tracked_set = set(items)
        return self._tracked

    def tracked_set(self) -> set[str]:
        if self._tracked_set is None:
            self.tracked_files()
        assert self._tracked_set is not None
        return self._tracked_set

    def latest_commit(self, rel_path: str) -> tuple[str | None, str | None]:
        norm = normalize_posix(rel_path)
        if norm not in self._last_commit:
            res = run_git(self.repo, ["log", "-n", "1", "--format=%H%x1f%cI", "--", norm], check=False)
            line = res.stdout.strip() if res.returncode == 0 else ""
            if line and "\x1f" in line:
                sha, iso_ts = line.split("\x1f", 1)
                self._last_commit[norm] = (sha.strip(), iso_ts.strip())
            else:
                self._last_commit[norm] = (None, None)
        return self._last_commit[norm]

    def latest_commit_for_paths(self, rel_paths: list[str]) -> tuple[str | None, str | None]:
        if not rel_paths:
            return None, None
        res = run_git(self.repo, ["log", "-n", "1", "--format=%H%x1f%cI", "--", *rel_paths[:200]], check=False)
        line = res.stdout.strip() if res.returncode == 0 else ""
        if line and "\x1f" in line:
            sha, iso_ts = line.split("\x1f", 1)
            return sha.strip(), iso_ts.strip()
        return None, None

    def commits_since(self, base_commit: str) -> list[dict[str, Any]]:
        """Return commits reachable from HEAD after base_commit, with --name-status -M entries."""
        if base_commit in self._commits_since:
            return self._commits_since[base_commit]
        res = run_git(
            self.repo,
            [
                "log",
                "--no-merges",
                "--name-status",
                "-M",
                "--format=COMMIT:%H%x1f%cI",
                f"{base_commit}..HEAD",
            ],
            check=False,
        )
        commits: list[dict[str, Any]] = []
        if res.returncode == 0:
            current: dict[str, Any] | None = None
            for raw_line in res.stdout.splitlines():
                line = raw_line.strip()
                if not line:
                    continue
                if line.startswith("COMMIT:"):
                    payload = line[len("COMMIT:"):]
                    sha, iso_ts = payload.split("\x1f", 1)
                    current = {"sha": sha, "updatedAt": iso_ts, "changes": []}
                    commits.append(current)
                elif current is not None and "\t" in raw_line:
                    parts = raw_line.split("\t")
                    status = parts[0].strip()
                    if status.startswith(("R", "C")) and len(parts) >= 3:
                        current["changes"].append({
                            "status": status,
                            "oldPath": normalize_posix(parts[1]),
                            "newPath": normalize_posix(parts[2]),
                        })
                    elif len(parts) >= 2:
                        current["changes"].append({
                            "status": status,
                            "path": normalize_posix(parts[1]),
                        })
        self._commits_since[base_commit] = commits
        return commits

    def changed_line_ranges(self, base_commit: str, rel_path: str) -> list[tuple[int, int]]:
        """Return 1-indexed inclusive line ranges changed in HEAD relative to base_commit."""
        norm = normalize_posix(rel_path)
        key = (base_commit, norm)
        if key in self._diff_ranges:
            return self._diff_ranges[key]
        res = run_git(
            self.repo,
            ["diff", "-U0", "--no-color", f"{base_commit}..HEAD", "--", norm],
            check=False,
        )
        ranges: list[tuple[int, int]] = []
        if res.returncode == 0:
            for line in res.stdout.splitlines():
                m = _HUNK_HEADER_RE.match(line)
                if not m:
                    continue
                new_start = int(m.group(1))
                new_count = int(m.group(2)) if m.group(2) is not None else 1
                if new_count > 0:
                    ranges.append((new_start, new_start + new_count - 1))
                else:
                    anchor_line = max(1, new_start)
                    ranges.append((anchor_line, anchor_line + 1))
        self._diff_ranges[key] = ranges
        return ranges

    def symbol_spans(self, rel_path: str) -> dict[str, list[tuple[int, int]]]:
        norm = normalize_posix(rel_path)
        if norm not in self._symbol_spans:
            target = self.repo / norm
            self._symbol_spans[norm] = extract_symbol_spans(target) if target.is_file() else {}
        return self._symbol_spans[norm]


_HUNK_HEADER_RE = re.compile(r"^@@ -\d+(?:,\d+)? \+(\d+)(?:,(\d+))? @@")
_KT_DECL_RE = re.compile(
    r"\b(?:class|interface|object|fun|val|var|typealias)\s+(?:<[\w ,:?.]+>\s*)?([\w.]+)"
)
_JS_DECL_RE = re.compile(
    r"^\s*(?:export\s+)?(?:default\s+)?(?:async\s+)?(?:function|class|const|let|var)\s+([A-Za-z_$][\w$]*)"
)
_PY_DECL_RE = re.compile(r"^(\s*)(?:async\s+)?(?:def|class)\s+([A-Za-z_]\w*)\b")
_INTENT_MEMBER_RE = re.compile(r"^\s*(?:data\s+)?(?:object|class)\s+([A-Za-z_]\w*)\b")


def _strip_line_comments_and_strings(lines: list[str]) -> list[str]:
    """Preserve line count while blanking out block/line comments and string literals."""
    text = "\n".join(lines)
    pattern = re.compile(r'/\*[\s\S]*?\*/|//[^\n]*|"""[\s\S]*?"""|"(?:\\.|[^"\\\n])*"|\'(?:\\.|[^\'\\\n])*\'')

    def _blank(match: re.Match[str]) -> str:
        return "\n" * match.group(0).count("\n")

    return pattern.sub(_blank, text).splitlines()


def _find_brace_block_end(cleaned_lines: list[str], start_idx: int) -> int:
    """Find 1-indexed end line of a declaration starting at 0-indexed start_idx."""
    total = len(cleaned_lines)
    depth = 0
    saw_brace = False
    paren_depth = 0
    for idx in range(start_idx, total):
        line = cleaned_lines[idx]
        for ch in line:
            if ch == "(":
                paren_depth += 1
            elif ch == ")" and paren_depth > 0:
                paren_depth -= 1
            elif ch == "{":
                depth += 1
                saw_brace = True
            elif ch == "}" and depth > 0:
                depth -= 1
                if saw_brace and depth == 0:
                    return idx + 1
        if not saw_brace and idx > start_idx and paren_depth == 0:
            # One-line or expression-bodied declaration without braces
            prev = cleaned_lines[idx - 1].strip()
            curr = line.strip()
            if not prev.endswith(("=", ":", ",", "->", "(")) and curr and not curr.startswith((".", "?", ":")):
                return idx
        if not saw_brace and idx == start_idx and paren_depth == 0:
            stripped = line.strip()
            if stripped.endswith(";") or (
                "=" not in stripped
                and not stripped.endswith((",", "(", ":", "->"))
                and idx + 1 < total
                and not cleaned_lines[idx + 1].lstrip().startswith(("{", ":", "=", "->"))
            ):
                return idx + 1
    return total


def extract_symbol_spans(path: Path) -> dict[str, list[tuple[int, int]]]:
    """Map declared symbol names (and short suffixes) to 1-indexed (start, end) line spans."""
    raw_lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
    spans: dict[str, list[tuple[int, int]]] = {}
    suffix = path.suffix.lower()

    def _record(name: str, start: int, end: int) -> None:
        spans.setdefault(name, []).append((start, end))
        if "." in name:
            short = name.rsplit(".", 1)[-1]
            spans.setdefault(short, []).append((start, end))

    if suffix == ".py":
        total = len(raw_lines)
        for idx, line in enumerate(raw_lines):
            m = _PY_DECL_RE.match(line)
            if not m:
                continue
            indent = len(m.group(1))
            name = m.group(2)
            end = idx + 1
            for j in range(idx + 1, total):
                s = raw_lines[j]
                if not s.strip() or s.lstrip().startswith("#"):
                    continue
                if len(s) - len(s.lstrip()) <= indent:
                    break
                end = j + 1
            _record(name, idx + 1, end)
        return spans

    cleaned = _strip_line_comments_and_strings(raw_lines)
    if suffix == ".kt":
        for idx, line in enumerate(cleaned):
            for m in _KT_DECL_RE.finditer(line):
                name = m.group(1)
                end = _find_brace_block_end(cleaned, idx)
                _record(name, idx + 1, end)
    elif suffix in {".mjs", ".js", ".ts", ".tsx"}:
        for idx, line in enumerate(cleaned):
            m = _JS_DECL_RE.match(line)
            if not m:
                continue
            name = m.group(1)
            end = _find_brace_block_end(cleaned, idx)
            _record(name, idx + 1, end)
    return spans


def extract_intent_spans(path: Path, interface_name: str = "PocketIntent") -> dict[str, tuple[int, int]]:
    """Map member intent names inside a Kotlin sealed interface to their 1-indexed line spans."""
    raw_lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
    cleaned = _strip_line_comments_and_strings(raw_lines)
    header_re = re.compile(rf"\binterface\s+{re.escape(interface_name)}\b")
    in_block = False
    depth = 0
    found: dict[str, tuple[int, int]] = {}
    for idx, line in enumerate(cleaned):
        if not in_block:
            if header_re.search(line):
                in_block = True
                depth += line.count("{") - line.count("}")
            continue
        if depth == 1:
            m = _INTENT_MEMBER_RE.match(line)
            if m:
                name = m.group(1)
                end = _find_brace_block_end(cleaned, idx)
                found[name] = (idx + 1, end)
        depth += line.count("{") - line.count("}")
        if depth <= 0:
            break
    return found


def _ranges_intersect(a: tuple[int, int], b: tuple[int, int]) -> bool:
    return a[0] <= b[1] and b[0] <= a[1]


def evaluate_item_map(
    repo: Path,
    cache: RepoGitCache,
    rule: dict[str, Any],
    item_map_rel: str,
    *,
    id_prefix: str = "",
    external_repo_name: str | None = None,
) -> tuple[list[dict[str, Any]], dict[str, Any]]:
    """Evaluate per-interaction symbol bindings and intent coverage for granular drift marks."""
    map_path = repo / normalize_posix(item_map_rel)
    if not map_path.is_file():
        return [], {"itemMapPath": normalize_posix(item_map_rel), "status": "missing"}

    data = json.loads(map_path.read_text(encoding="utf-8"))
    if not isinstance(data, dict) or data.get("schemaVersion") != 1 or not isinstance(data.get("items"), list):
        raise ValueError(f"{item_map_rel}: expected schemaVersion == 1 and 'items' array")

    doc_path = normalize_posix(data.get("docPath") or rule["docPaths"][0])
    doc_commit, doc_updated_at = cache.latest_commit(doc_path)

    # Index commits and changed files since doc_commit
    file_commits: dict[str, list[dict[str, Any]]] = {}
    if doc_commit:
        for commit in cache.commits_since(doc_commit):
            seen_in_commit: set[str] = set()
            for change in commit["changes"]:
                for p in (change.get("path"), change.get("oldPath"), change.get("newPath")):
                    if p and p not in seen_in_commit:
                        seen_in_commit.add(p)
                        file_commits.setdefault(p, []).append(commit)

    intent_cfg = data.get("intentCoverage") if isinstance(data.get("intentCoverage"), dict) else None
    intent_rel: str | None = None
    intent_spans: dict[str, tuple[int, int]] = {}
    ignored_intents: set[str] = set()
    if intent_cfg and isinstance(intent_cfg.get("file"), str):
        intent_rel = normalize_posix(intent_cfg["file"])
        ignored_intents = {str(x) for x in intent_cfg.get("ignoredIntents", []) if isinstance(x, str)}
        intent_full = repo / intent_rel
        if intent_full.is_file():
            intent_spans = extract_intent_spans(intent_full, intent_cfg.get("interfaceName") or "PocketIntent")

    intent_hunks: list[tuple[int, int]] = []
    if intent_rel and doc_commit and intent_rel in file_commits:
        intent_hunks = cache.changed_line_ranges(doc_commit, intent_rel)

    marks: list[dict[str, Any]] = []
    bound_intents: set[str] = set()
    flagged_items = 0

    for item in data["items"]:
        item_id = str(item.get("id", "")).strip()
        if not item_id:
            continue
        item_title = str(item.get("title", "")).strip()
        item_intents = [str(i).strip() for i in item.get("intents", []) if isinstance(i, str) and i.strip()]
        bound_intents.update(item_intents)

        matched_symbols: list[str] = []
        matched_files: list[str] = []
        matched_files_seen: set[str] = set()
        missing_anchors: list[str] = []
        item_commit_shas: dict[str, dict[str, Any]] = {}

        def _record_file_hit(rel_f: str, sym_label: str | None) -> None:
            if rel_f not in matched_files_seen:
                matched_files_seen.add(rel_f)
                matched_files.append(rel_f)
            if sym_label and sym_label not in matched_symbols:
                matched_symbols.append(sym_label)
            for c in file_commits.get(rel_f, []):
                item_commit_shas[c["sha"]] = c

        for anchor in item.get("anchors", []):
            if not isinstance(anchor, dict) or not isinstance(anchor.get("file"), str):
                continue
            rel_f = normalize_posix(anchor["file"])
            full_f = repo / rel_f
            syms = [str(s).strip() for s in anchor.get("symbols", []) if isinstance(s, str) and s.strip()]
            if not full_f.is_file():
                missing_anchors.append(rel_f)
                continue
            file_spans = cache.symbol_spans(rel_f)
            hunks = cache.changed_line_ranges(doc_commit, rel_f) if (doc_commit and rel_f in file_commits) else []
            if not syms:
                if rel_f in file_commits:
                    _record_file_hit(rel_f, None)
                continue
            for sym in syms:
                sym_ranges = file_spans.get(sym)
                if not sym_ranges:
                    missing_anchors.append(f"{rel_f}#{sym}")
                    continue
                if hunks and any(_ranges_intersect(sr, hr) for sr in sym_ranges for hr in hunks):
                    _record_file_hit(rel_f, f"{Path(rel_f).name}#{sym}")

        # Check bound intents in PocketIntent.kt
        if intent_rel and item_intents:
            for intent_name in item_intents:
                span = intent_spans.get(intent_name)
                if span is None:
                    missing_anchors.append(f"{intent_rel}#{intent_name}")
                elif intent_hunks and any(_ranges_intersect(span, hr) for hr in intent_hunks):
                    _record_file_hit(intent_rel, f"{Path(intent_rel).name}#{intent_name}")

        reason: str | None = None
        if missing_anchors:
            reason = "symbol_missing"
        elif matched_files:
            reason = "code_ahead"

        if reason is not None:
            flagged_items += 1
            ordered_commits = sorted(item_commit_shas.values(), key=lambda c: c["updatedAt"], reverse=True)
            code_commit = ordered_commits[0]["sha"] if ordered_commits else None
            code_updated_at = ordered_commits[0]["updatedAt"] if ordered_commits else None
            target_desc = ", ".join(matched_symbols[:5]) if matched_symbols else ", ".join(missing_anchors[:5] or matched_files[:5])
            title_part = f" ({item_title})" if item_title else ""
            mark: dict[str, Any] = {
                "id": f"{id_prefix}interaction-item:{item_id}",
                "ruleId": "interaction-item",
                "parentRuleId": rule["id"],
                "itemId": item_id,
                "itemTitle": item_title,
                "docPath": doc_path,
                "status": "needs_review",
                "reason": reason,
                "docCommit": doc_commit,
                "docUpdatedAt": doc_updated_at,
                "codeCommit": code_commit,
                "codeUpdatedAt": code_updated_at,
                "commitsAhead": len(ordered_commits),
                "changedCodeFiles": matched_files,
                "matchedSymbols": matched_symbols,
                "missingAnchors": missing_anchors,
                "renamedOrDeletedFiles": [],
                "suggestedAction": (
                    f"Review changes in {target_desc} and update interaction {item_id}{title_part} in {doc_path}."
                ),
            }
            if external_repo_name:
                mark["repoName"] = external_repo_name
            marks.append(mark)

    # Check for newly declared PocketIntents that are not bound to any interaction item
    unmapped_intents = sorted(set(intent_spans.keys()) - bound_intents - ignored_intents)
    for intent_name in unmapped_intents:
        intent_commits = file_commits.get(intent_rel or "", [])
        mark = {
            "id": f"{id_prefix}interaction-intent:{intent_name}",
            "ruleId": "interaction-intent",
            "parentRuleId": rule["id"],
            "intentName": intent_name,
            "docPath": doc_path,
            "status": "needs_review",
            "reason": "unmapped_intent",
            "docCommit": doc_commit,
            "docUpdatedAt": doc_updated_at,
            "codeCommit": intent_commits[0]["sha"] if intent_commits else None,
            "codeUpdatedAt": intent_commits[0]["updatedAt"] if intent_commits else None,
            "commitsAhead": len(intent_commits),
            "changedCodeFiles": [intent_rel] if intent_rel else [],
            "matchedSymbols": [f"{Path(intent_rel).name}#{intent_name}"] if intent_rel else [],
            "renamedOrDeletedFiles": [],
            "suggestedAction": (
                f"Bind new intent {intent_name} to an interaction in {doc_path} and {normalize_posix(item_map_rel)} "
                f"(or list it in ignoredIntents if purely internal)."
            ),
        }
        if external_repo_name:
            mark["repoName"] = external_repo_name
        marks.append(mark)

    summary = {
        "itemMapPath": normalize_posix(item_map_rel),
        "totalItems": len(data["items"]),
        "flaggedItems": flagged_items,
        "unmappedIntents": unmapped_intents,
    }
    return marks, summary


def evaluate_rule(
    repo: Path,
    cache: RepoGitCache,
    rule: dict[str, Any],
    *,
    default_threshold: int,
    default_max_files: int,
    id_prefix: str = "",
    external_repo_name: str | None = None,
) -> tuple[list[dict[str, Any]], dict[str, Any]]:
    rule_id = rule["id"]
    doc_paths = [normalize_posix(p) for p in rule["docPaths"]]
    code_patterns = [normalize_posix(p) for p in rule["codePatterns"]]
    compiled = [compile_glob(p) for p in code_patterns]
    threshold = int(rule.get("commitsAheadThreshold", default_threshold))
    max_files = int(rule.get("maxChangedFiles", default_max_files))
    suggested_action = rule.get("suggestedAction") or (
        f"Review changes in bound code files and update {', '.join(doc_paths)}."
    )

    tracked = cache.tracked_files()
    tracked_set = cache.tracked_set()
    matched_code_files = [p for p in tracked if matches_any(p, compiled)]

    # Explicit non-glob code paths that disappeared from git and disk
    missing_literal_refs: list[dict[str, str]] = []
    for pattern in code_patterns:
        if not is_glob_pattern(pattern) and pattern not in tracked_set and not (repo / pattern).exists():
            missing_literal_refs.append({"status": "MISSING_REF", "path": pattern})

    marks: list[dict[str, Any]] = []
    doc_results: list[dict[str, Any]] = []

    for doc_path in doc_paths:
        mark_id = f"{id_prefix}{rule_id}:{doc_path}"
        full_doc = repo / doc_path
        if not full_doc.is_file():
            mark: dict[str, Any] = {
                "id": mark_id,
                "ruleId": rule_id,
                "docPath": doc_path,
                "status": "needs_review",
                "reason": "missing_doc",
                "docCommit": None,
                "docUpdatedAt": None,
                "codeCommit": None,
                "codeUpdatedAt": None,
                "commitsAhead": 0,
                "changedCodeFiles": [],
                "renamedOrDeletedFiles": list(missing_literal_refs),
                "suggestedAction": f"Restore or update binding for missing doc {doc_path}.",
            }
            if external_repo_name:
                mark["repoName"] = external_repo_name
            marks.append(mark)
            doc_results.append({"docPath": doc_path, "status": "needs_review", "reason": "missing_doc"})
            continue

        doc_commit, doc_updated_at = cache.latest_commit(doc_path)
        commits_ahead = 0
        code_commit: str | None = None
        code_updated_at: str | None = None
        changed_files: list[str] = []
        changed_seen: set[str] = set()
        renamed_or_deleted: list[dict[str, str]] = list(missing_literal_refs)
        rd_seen: set[tuple[str, str, str]] = {
            (item["status"], item.get("path", ""), item.get("newPath", "")) for item in renamed_or_deleted
        }

        if doc_commit:
            for commit in cache.commits_since(doc_commit):
                commit_matched = False
                for change in commit["changes"]:
                    status = change["status"]
                    if status.startswith(("R", "C")):
                        old_p = change["oldPath"]
                        new_p = change["newPath"]
                        if matches_any(old_p, compiled) or matches_any(new_p, compiled):
                            commit_matched = True
                            display_path = new_p if matches_any(new_p, compiled) else old_p
                            if display_path not in changed_seen:
                                changed_seen.add(display_path)
                                changed_files.append(display_path)
                            if status.startswith("R"):
                                rd_key = (status, old_p, new_p)
                                if rd_key not in rd_seen:
                                    rd_seen.add(rd_key)
                                    renamed_or_deleted.append({
                                        "status": status,
                                        "oldPath": old_p,
                                        "newPath": new_p,
                                    })
                    else:
                        path_p = change["path"]
                        if matches_any(path_p, compiled):
                            commit_matched = True
                            if path_p not in changed_seen:
                                changed_seen.add(path_p)
                                changed_files.append(path_p)
                            if status == "D":
                                rd_key = ("D", path_p, "")
                                if rd_key not in rd_seen:
                                    rd_seen.add(rd_key)
                                    renamed_or_deleted.append({"status": "D", "path": path_p})
                if commit_matched:
                    commits_ahead += 1
                    if code_commit is None:
                        code_commit = commit["sha"]
                        code_updated_at = commit["updatedAt"]

        if code_commit is None and matched_code_files:
            code_commit, code_updated_at = cache.latest_commit_for_paths(matched_code_files)

        reason: str | None = None
        if renamed_or_deleted:
            reason = "renamed_or_deleted"
        elif commits_ahead >= threshold:
            reason = "code_ahead"

        if reason is not None:
            mark = {
                "id": mark_id,
                "ruleId": rule_id,
                "docPath": doc_path,
                "status": "needs_review",
                "reason": reason,
                "docCommit": doc_commit,
                "docUpdatedAt": doc_updated_at,
                "codeCommit": code_commit,
                "codeUpdatedAt": code_updated_at,
                "commitsAhead": commits_ahead,
                "changedCodeFiles": changed_files[:max_files],
                "renamedOrDeletedFiles": renamed_or_deleted,
                "suggestedAction": suggested_action,
            }
            if len(changed_files) > max_files:
                mark["changedCodeFilesTotal"] = len(changed_files)
            if external_repo_name:
                mark["repoName"] = external_repo_name
            marks.append(mark)
            doc_results.append({
                "docPath": doc_path,
                "status": "needs_review",
                "reason": reason,
                "commitsAhead": commits_ahead,
            })
        else:
            doc_results.append({
                "docPath": doc_path,
                "status": "clean",
                "commitsAhead": commits_ahead,
                "docCommit": doc_commit,
                "codeCommit": code_commit,
            })

    summary = {
        "ruleId": rule_id,
        "matchedCodeFileCount": len(matched_code_files),
        "docs": doc_results,
    }
    if external_repo_name:
        summary["repoName"] = external_repo_name
    return marks, summary


def run_validators(
    repo: Path,
    validators_cfg: list[dict[str, Any]],
) -> tuple[list[dict[str, Any]], list[dict[str, Any]]]:
    results: list[dict[str, Any]] = []
    marks: list[dict[str, Any]] = []
    env = clean_git_env()

    for entry in validators_cfg:
        vid = entry["id"]
        script_rel = normalize_posix(entry["script"])
        script_path = repo / script_rel
        args = [str(a) for a in entry.get("args", [])]
        doc_path = normalize_posix(entry.get("docPath", script_rel))

        if not script_path.is_file():
            results.append({
                "id": vid,
                "script": script_rel,
                "args": args,
                "ok": True,
                "skipped": True,
                "reason": "script_not_found",
            })
            continue

        proc = subprocess.run(
            [sys.executable, "-B", "-X", "utf8", str(script_path), *args],
            cwd=str(repo),
            env=env,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        stdout = proc.stdout.strip()
        stderr = proc.stderr.strip()
        ok = proc.returncode == 0
        results.append({
            "id": vid,
            "script": script_rel,
            "args": args,
            "ok": ok,
            "skipped": False,
            "returncode": proc.returncode,
            "stdout": stdout,
            "stderr": stderr,
        })
        if not ok:
            detail_lines = [line for line in (stderr or stdout).splitlines() if line.strip()]
            marks.append({
                "id": f"validator:{vid}",
                "ruleId": f"validator:{vid}",
                "docPath": doc_path,
                "status": "needs_review",
                "reason": "validator_failed",
                "docCommit": None,
                "docUpdatedAt": None,
                "codeCommit": None,
                "codeUpdatedAt": None,
                "commitsAhead": 0,
                "changedCodeFiles": [],
                "renamedOrDeletedFiles": [],
                "validatorOutput": detail_lines[:20],
                "suggestedAction": f"Resolve validation errors reported by {script_rel}.",
            })
    return results, marks


def resolve_external_repo(repo: Path, entry: dict[str, Any]) -> Path | None:
    env_key = entry.get("repoEnv")
    if isinstance(env_key, str) and env_key.strip():
        env_val = os.environ.get(env_key.strip())
        if env_val:
            return Path(env_val).expanduser().resolve()
    raw_path = entry.get("repoPath")
    if isinstance(raw_path, str) and raw_path.strip():
        candidate = Path(raw_path)
        return candidate.resolve() if candidate.is_absolute() else (repo / candidate).resolve()
    return None


def _now_iso() -> str:
    return datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds")


def update_marks_file(
    marks_path: Path,
    report: dict[str, Any],
) -> tuple[list[dict[str, Any]], int, list[str]]:
    now_iso = _now_iso()
    previous_marks: dict[str, dict[str, Any]] = {}
    if marks_path.is_file():
        try:
            existing = json.loads(marks_path.read_text(encoding="utf-8"))
            if isinstance(existing, dict) and isinstance(existing.get("marks"), list):
                for item in existing["marks"]:
                    if isinstance(item, dict) and isinstance(item.get("id"), str):
                        previous_marks[item["id"]] = item
        except (OSError, ValueError):
            previous_marks = {}

    updated_marks: list[dict[str, Any]] = []
    active_ids: set[str] = set()
    for mark in report["marks"]:
        enriched = dict(mark)
        mid = enriched["id"]
        active_ids.add(mid)
        prev = previous_marks.get(mid)
        enriched["firstDetectedAt"] = (
            prev["firstDetectedAt"]
            if prev and isinstance(prev.get("firstDetectedAt"), str) and prev["firstDetectedAt"]
            else now_iso
        )
        enriched["lastCheckedAt"] = now_iso
        updated_marks.append(enriched)

    resolved_ids = sorted(mid for mid in previous_marks if mid not in active_ids)
    resolved_count = len(resolved_ids)

    payload = {
        "schemaVersion": 1,
        "repo": report["repo"],
        "configPath": report["configPath"],
        "updatedAt": now_iso,
        "activeCount": len(updated_marks),
        "resolvedCount": resolved_count,
        "resolvedIds": resolved_ids,
        "validators": report["validators"],
        "marks": updated_marks,
    }

    marks_path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(
        mode="w",
        encoding="utf-8",
        dir=marks_path.parent,
        prefix=".doc-drift-marks.",
        suffix=".tmp",
        delete=False,
    ) as handle:
        temp_path = Path(handle.name)
        handle.write(json.dumps(payload, ensure_ascii=False, indent=2) + "\n")
    try:
        temp_path.replace(marks_path)
    finally:
        temp_path.unlink(missing_ok=True)

    return updated_marks, resolved_count, resolved_ids


def run_drift_check(
    repo: Path,
    config_path: Path,
    *,
    skip_external: bool = False,
) -> dict[str, Any]:
    repo = repo.resolve()
    if not is_git_repo(repo):
        raise RuntimeError(f"Not a git repository: {repo}")

    config = load_config(config_path)
    defaults = config.get("defaults", {})
    default_threshold = int(defaults.get("commitsAheadThreshold", DEFAULT_COMMITS_AHEAD_THRESHOLD))
    default_max_files = int(defaults.get("maxChangedFiles", DEFAULT_MAX_CHANGED_FILES))

    validators_cfg = config["validators"] if "validators" in config else DEFAULT_VALIDATORS
    validator_results, validator_marks = run_validators(repo, validators_cfg)

    cache = RepoGitCache(repo)
    marks: list[dict[str, Any]] = list(validator_marks)
    rule_summaries: list[dict[str, Any]] = []

    for rule in config["links"]:
        rule_marks, summary = evaluate_rule(
            repo,
            cache,
            rule,
            default_threshold=default_threshold,
            default_max_files=default_max_files,
        )
        marks.extend(rule_marks)
        item_map_rel = rule.get("itemMapPath")
        if isinstance(item_map_rel, str) and item_map_rel.strip():
            item_marks, item_summary = evaluate_item_map(
                repo,
                cache,
                rule,
                item_map_rel,
            )
            marks.extend(item_marks)
            summary["itemBindings"] = item_summary
        rule_summaries.append(summary)

    external_summaries: list[dict[str, Any]] = []
    external_caches: dict[Path, RepoGitCache] = {}
    for entry in config.get("externalLinks", []):
        if skip_external:
            external_summaries.append({
                "ruleId": entry["id"],
                "repoName": entry.get("repoName"),
                "status": "skipped",
                "reason": "skipped_by_flag",
            })
            continue
        ext_repo = resolve_external_repo(repo, entry)
        if ext_repo is None or not is_git_repo(ext_repo):
            if entry.get("optional", True):
                external_summaries.append({
                    "ruleId": entry["id"],
                    "repoName": entry.get("repoName"),
                    "status": "skipped",
                    "reason": "external_repo_missing",
                })
                continue
            for doc_path in entry["docPaths"]:
                marks.append({
                    "id": f"external:{entry['id']}:{normalize_posix(doc_path)}",
                    "ruleId": entry["id"],
                    "repoName": entry.get("repoName"),
                    "docPath": normalize_posix(doc_path),
                    "status": "needs_review",
                    "reason": "missing_doc",
                    "docCommit": None,
                    "docUpdatedAt": None,
                    "codeCommit": None,
                    "codeUpdatedAt": None,
                    "commitsAhead": 0,
                    "changedCodeFiles": [],
                    "renamedOrDeletedFiles": [],
                    "suggestedAction": f"Ensure external repository {entry.get('repoName', entry['id'])} is available.",
                })
            continue

        ext_cache = external_caches.setdefault(ext_repo, RepoGitCache(ext_repo))
        ext_marks, ext_summary = evaluate_rule(
            ext_repo,
            ext_cache,
            entry,
            default_threshold=default_threshold,
            default_max_files=default_max_files,
            id_prefix="external:",
            external_repo_name=entry.get("repoName") or ext_repo.name,
        )
        marks.extend(ext_marks)
        external_summaries.append(ext_summary)

    return {
        "schemaVersion": 1,
        "checkedAt": _now_iso(),
        "repo": repo.as_posix(),
        "configPath": config_path.resolve().as_posix(),
        "ok": len(marks) == 0,
        "activeCount": len(marks),
        "resolvedCount": 0,
        "resolvedIds": [],
        "validators": validator_results,
        "rules": rule_summaries,
        "externalRules": external_summaries,
        "marks": marks,
    }


def format_summary(report: dict[str, Any]) -> str:
    lines: list[str] = []
    v_total = len(report["validators"])
    v_failed = sum(1 for v in report["validators"] if not v.get("ok", True))
    status_word = "CLEAN" if report["activeCount"] == 0 else "DRIFT"
    lines.append(
        f"doc-drift {status_word}: {report['activeCount']} active mark(s), "
        f"{report['resolvedCount']} resolved, {v_total - v_failed}/{v_total} validators passed"
    )
    for mark in report["marks"]:
        extra = ""
        if mark.get("ruleId") == "interaction-item":
            syms = mark.get("matchedSymbols") or mark.get("missingAnchors") or []
            sym_str = f" -> {', '.join(syms[:4])}" if syms else ""
            title = f" {mark['itemTitle']}" if mark.get("itemTitle") else ""
            lines.append(
                f"  - [{mark['reason']}] {mark['itemId']}{title} in {mark['docPath']}{sym_str}"
            )
            continue
        if mark.get("ruleId") == "interaction-intent":
            lines.append(
                f"  - [{mark['reason']}] PocketIntent.{mark.get('intentName')} not mapped in {mark['docPath']}"
            )
            continue
        if mark["reason"] == "code_ahead":
            extra = f" ({mark['commitsAhead']} commit(s) ahead, {len(mark['changedCodeFiles'])} file(s))"
        elif mark["reason"] == "renamed_or_deleted":
            extra = f" ({len(mark['renamedOrDeletedFiles'])} renamed/deleted ref(s))"
        lines.append(f"  - [{mark['reason']}] {mark['docPath']} (rule={mark['ruleId']}){extra}")
    if report.get("marksFile"):
        lines.append(f"marks file updated: {report['marksFile']}")
    return "\n".join(lines)


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="Run drift detection and print report")
    parser.add_argument("--json", action="store_true", help="Emit full JSON report to stdout")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--advisory", action="store_true", help="Always exit 0 when checks complete (default)")
    mode.add_argument("--strict", action="store_true", help="Exit 2 if any active drift marks exist")
    parser.add_argument(
        "--write-marks",
        nargs="?",
        const=DEFAULT_MARKS_PATH,
        default=None,
        metavar="PATH",
        help=f"Atomically update persistent drift marks JSON (default: {DEFAULT_MARKS_PATH})",
    )
    parser.add_argument(
        "--config",
        default=DEFAULT_CONFIG,
        help=f"Path to doc-code binding manifest (default: {DEFAULT_CONFIG})",
    )
    parser.add_argument(
        "--repo",
        default=str(ROOT),
        help="Target git repository root (default: current repository root)",
    )
    parser.add_argument(
        "--skip-external",
        action="store_true",
        help="Skip externalLinks entries",
    )
    return parser


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    repo = Path(args.repo).resolve()
    cfg = Path(args.config)
    config_path = cfg if cfg.is_absolute() else (repo / cfg)

    try:
        report = run_drift_check(repo, config_path, skip_external=args.skip_external)
        if args.write_marks is not None:
            marks_path = Path(args.write_marks)
            if not marks_path.is_absolute():
                marks_path = (repo / marks_path).resolve()
            updated_marks, resolved_count, resolved_ids = update_marks_file(marks_path, report)
            report["marks"] = updated_marks
            report["activeCount"] = len(updated_marks)
            report["resolvedCount"] = resolved_count
            report["resolvedIds"] = resolved_ids
            report["marksFile"] = marks_path.as_posix()
    except (OSError, ValueError, RuntimeError) as exc:
        print(f"doc-drift error: {exc}", file=sys.stderr)
        return 1

    if args.json:
        print(json.dumps(report, ensure_ascii=False, indent=2))
    else:
        print(format_summary(report))

    if args.strict and report["activeCount"] > 0:
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
